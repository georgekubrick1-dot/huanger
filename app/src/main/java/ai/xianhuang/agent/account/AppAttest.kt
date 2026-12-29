package ai.xianhuang.agent.account

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 正版校验(后端 ADR 0062):登录后向后端取挑战值,在安卓 Keystore 里生成带这个挑战值的密钥,把证书链交给后端。
 * 证书链由手机安全芯片签名,里面有本安装包的包名和签名证书摘要;后端核对是闲晃官方签名后发「正版凭证」,
 * 之后发往自己后端的请求在 [HEADER] 带上它。别人改代码重新打包只能用自己的证书签名,拿不到凭证。
 *
 * 不阻塞任何请求:没有凭证时照常发,后端按运营档位(off / log / enforce)决定是否放行。
 */
object AppAttest {
    const val HEADER = "X-Huanger-Attest"
    private const val TAG = "AppAttest"
    private const val KEY_ALIAS = "huanger_app_attest"

    internal val cache = AttestTokenCache()
    private val running = AtomicBoolean(false)

    /** 当前账号的有效凭证;快过期或没有时在后台补一次(不等它)。 */
    fun header(): String? {
        val now = System.currentTimeMillis()
        if (cache.needsRefresh(now)) refreshAsync()
        return cache.valid(now)
    }

    /** 登录后、回到前台时调:需要时在后台取一次凭证。 */
    fun refreshAsync() {
        if (!running.compareAndSet(false, true)) return
        Thread {
            try { refresh() } finally { running.set(false) }
        }.apply { name = TAG; isDaemon = true }.start()
    }

    fun clear() = cache.clear()

    private fun refresh() {
        val now = System.currentTimeMillis()
        if (!cache.needsRefresh(now)) return
        cache.attempted(now)
        runCatching {
            val http = HuangerAccount.http
            val base = HuangerAccount.base()
            val ch = post(http, "$base/app/attest/challenge", JsonObject(emptyMap()))["challenge"]?.jsonPrimitive?.contentOrNull
                ?: error("no challenge")
            val chain = certificateChain(ch.toByteArray(Charsets.UTF_8))
            val o = post(http, "$base/app/attest", buildJsonObject {
                put("challenge", ch)
                putJsonArray("chain") { chain.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
            })
            val token = o["token"]?.jsonPrimitive?.contentOrNull ?: error("no token")
            val expires = o["expiresAt"]?.jsonPrimitive?.contentOrNull
                ?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: (now + 3_600_000)
            cache.store(token, expires)
        }.onFailure { Log.w(TAG, "attest failed: ${it.message}") }
    }

    /** 生成(覆盖)带挑战值的 EC 密钥,返回证书链(base64 DER,叶子在前)。 */
    private fun certificateChain(challenge: ByteArray): List<String> {
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(challenge)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val chain = ks.getCertificateChain(KEY_ALIAS) ?: error("no certificate chain")
        return chain.map { Base64.encodeToString(it.encoded, Base64.NO_WRAP) }
    }

    private fun post(http: OkHttpClient, url: String, body: JsonObject): JsonObject {
        val req = Request.Builder().url(url).header("User-Agent", HuangerAccount.USER_AGENT)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) error("HTTP ${r.code} $text".take(300))
            return Json.parseToJsonElement(text).jsonObject
        }
    }
}

/** 凭证缓存(只在内存;换账号、退出时清掉)。过期前 [REFRESH_BEFORE_MS] 开始补取,失败后 [RETRY_MS] 内不再试。 */
internal class AttestTokenCache {
    @Volatile private var token: String? = null
    @Volatile private var expiresAt = 0L
    @Volatile private var lastAttempt: Long? = null

    fun valid(now: Long): String? = token?.takeIf { now < expiresAt }

    fun needsRefresh(now: Long): Boolean =
        (token == null || now >= expiresAt - REFRESH_BEFORE_MS) && lastAttempt.let { it == null || now - it >= RETRY_MS }

    fun attempted(now: Long) { lastAttempt = now }

    fun store(token: String, expiresAt: Long) { this.token = token; this.expiresAt = expiresAt }

    fun clear() { token = null; expiresAt = 0; lastAttempt = null }

    companion object {
        const val REFRESH_BEFORE_MS = 2 * 3_600_000L
        const val RETRY_MS = 10 * 60_000L
    }
}
