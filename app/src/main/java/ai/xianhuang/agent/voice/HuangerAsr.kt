package ai.xianhuang.agent.voice

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelHttp
import ai.xianhuang.agent.core.net.FriendlyNetworkErrors
import ai.xianhuang.agent.core.net.NetProxy
import ai.xianhuang.agent.core.net.NetworkTrouble
import ai.xianhuang.agent.core.net.NetworkUnavailable
import ai.xianhuang.agent.i18n.tr
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 把一段 WAV 交给晃儿网关:语音识别 + 口语改写,返回整理后的文字。
 * 使用独立的连接池与 Dispatcher,并走 [NetProxy],不被后台云同步大量 blob 下载占满连接或阻塞队列。
 */
object HuangerAsr {
    private val WAV = "audio/wav".toMediaType()
    private val json = Json { ignoreUnknownKeys = true }

    /** 最近一次语音识别失败的摘要(异常类名、阶段、耗时,不含音频与文本隐私),供日志与诊断查看。 */
    @Volatile
    internal var lastErrorSummary: String? = null

    internal fun recordError(stage: String, detail: String, elapsedMs: Long) {
        val line = "$stage: $detail (+${elapsedMs}ms)"
        lastErrorSummary = line
        runCatching { android.util.Log.w("HgrAsr", line) }
    }

    /** 专供语音整段识别的客户端:独立 Dispatcher 与连接池,经 NetProxy 走用户代理配置。 */
    internal fun newClient(proxy: NetProxy = NetProxy.shared): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 8
        }
        return proxy.client(
            OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
                .connectTimeout(8, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .addInterceptor(HuangerAccount.friendlyNetworkErrors)
                .addInterceptor(HuangerAccount.upgradeWatch)
                .addInterceptor(HuangerAccount.deviceInterceptor)
                .addInterceptor(HuangerAccount.authInterceptor),
        )
    }

    internal val http: OkHttpClient by lazy { newClient() }

    /** 系统此刻是否有具备上网能力的活动网络;无法读取时按在线(true)处理,不误报断网。 */
    internal fun isDeviceOnline(context: Context?): Boolean {
        context ?: return true
        return runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }

    /**
     * 把语音网络异常映射为准确的 [SpeechFailure]:
     * - 走了代理且错在代理那一段 -> [ModelError.Proxy]
     * - 真无网络(系统当前无网,且底层非单纯超时) -> [SpeechFailure.Network]（「网络断了，没能转成文字」）
     * - 手机在线但连接超时、拥塞或连接中断 -> [SpeechFailure.Provider] 带 `net_slow`（「网络不太好，请稍后再试」）
     */
    internal fun classifyFailure(
        e: Throwable,
        online: Boolean,
        slowMessage: () -> String = { runCatching { tr(R.string.net_slow) }.getOrElse { "网络不太好，请稍后再试" } },
    ): SpeechFailure {
        if (e is ModelError && e !is ModelError.Network) return SpeechFailure.Provider(e)
        if (e is ModelError.Network && e.detail.isNotEmpty()) return SpeechFailure.Provider(e)
        val root = if (e is ModelError.Network && e.cause != null) e.cause!! else e
        val io = root as? IOException ?: (e as? IOException)
        val trouble = io?.let { raw ->
            val unwrapped = (raw as? NetworkUnavailable)?.cause as? IOException ?: raw
            FriendlyNetworkErrors.classify(unwrapped)
        }
        if (!online && trouble != NetworkTrouble.Slow) {
            return SpeechFailure.Network
        }
        return SpeechFailure.Provider(ModelError.Network(root, slowMessage()))
    }

    internal fun errorName(t: Throwable): String {
        val unwrapped = when {
            t is ModelError.Network && t.cause != null -> t.cause!!
            t is NetworkUnavailable && t.cause != null -> t.cause!!
            else -> t
        }
        return unwrapped::class.java.simpleName.ifEmpty { unwrapped.javaClass.name }
    }

    suspend fun transcribe(context: Context, wav: ByteArray): String = withContext(Dispatchers.IO) {
        val account = HuangerAccount.get(context)
        if (!account.signedIn) throw ModelError.Auth()
        transcribeWith(
            client = http,
            url = HuangerAccount.base() + "/asr",
            wav = wav,
            online = { isDeviceOnline(context) },
        )
    }

    internal fun transcribeWith(
        client: OkHttpClient,
        url: String,
        wav: ByteArray,
        online: () -> Boolean = { true },
        slowMessage: () -> String = { runCatching { tr(R.string.net_slow) }.getOrElse { "网络不太好，请稍后再试" } },
    ): String {
        val t0 = System.nanoTime()
        fun elapsedMs() = (System.nanoTime() - t0) / 1_000_000
        val req = Request.Builder().url(url)
            .header("User-Agent", "Huanger/${BuildConfig.VERSION_NAME}")
            .post(wav.toRequestBody(WAV)).build()
        var lastIo: IOException? = null
        // 首次遇到超时/断连且设备在线时快速重试一次,躲开瞬时拥塞或陈旧连接
        for (attempt in 1..2) {
            try {
                client.newCall(req).execute().use { r ->
                    val text = r.body?.string().orEmpty()
                    when {
                        r.code == 401 -> {
                            recordError("http-asr", "HTTP 401", elapsedMs())
                            throw ModelError.Auth()
                        }
                        r.code == 407 -> {
                            recordError("http-asr", "HTTP 407 proxy auth", elapsedMs())
                            throw ModelError.Proxy(ai.xianhuang.agent.core.net.ProxyFailure.AuthFailed)
                        }
                        // 网关的拒绝照原话说(额度用完、点数用完、操作太快…);老网关没有错误码时照旧当额度用完
                        !r.isSuccessful -> ModelHttp.policyRefusal(r.code, text)?.let {
                            recordError("http-asr", "HTTP ${r.code} policy=${it.code}", elapsedMs())
                            throw it
                        }
                    }
                    when {
                        r.code == 429 -> ModelHttp.gatewayRateLimit(text).let {
                            recordError("http-asr", "HTTP 429", elapsedMs())
                            throw if (it.isEmpty()) ModelError.PolicyRefused("quota_exceeded", ModelError.PolicyRefused.DAILY_REQUESTS_REACHED) else ModelError.RateLimited(null, it)
                        }
                        r.code in 500..599 -> {
                            recordError("http-asr", "HTTP ${r.code}", elapsedMs())
                            throw ModelError.Server(r.code)
                        }
                        !r.isSuccessful -> {
                            recordError("http-asr", "HTTP ${r.code}", elapsedMs())
                            throw ModelError.BadResponse("语音识别失败（${r.code}）")
                        }
                    }
                    val result = json.parseToJsonElement(text).jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    runCatching { android.util.Log.i("HgrAsr", "http-asr ok attempt=$attempt +${elapsedMs()}ms") }
                    return result
                }
            } catch (e: IOException) {
                lastIo = e
                NetProxy.failure(client, req.url, (e as? NetworkUnavailable)?.cause as? IOException ?: e)?.let { pf ->
                    recordError("http-asr", "proxy=$pf cause=${errorName(e)}", elapsedMs())
                    throw ModelError.Proxy(pf, e)
                }
                val isOnline = online()
                recordError("http-asr", "attempt=$attempt online=$isOnline err=${errorName(e)}", elapsedMs())
                if (attempt == 1 && isOnline) continue
                if (!isOnline) throw ModelError.Network(e)
                throw ModelError.Network(e, slowMessage())
            }
        }
        throw ModelError.Network(lastIo)
    }
}
