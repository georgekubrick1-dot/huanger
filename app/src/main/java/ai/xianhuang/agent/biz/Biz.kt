package ai.xianhuang.agent.biz

import android.content.Context
import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.core.biz.BizApi
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.biz.BizCardSink
import ai.xianhuang.agent.core.biz.BizHttp
import ai.xianhuang.agent.core.biz.BizJson
import ai.xianhuang.agent.core.cap.biz.BizToolCatalog
import ai.xianhuang.agent.core.cap.biz.BizTools
import ai.xianhuang.agent.core.cap.biz.HttpBizToolPort
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 业务层的进程单例(HuangerApp 持有):业务接口客户端 [api]、远程业务工具 [tools](清单缓存在 files/biz/)、
 * 对话里的卡片 [cards]。令牌、刷新都在 [HuangerAccount.http] 里。
 */
class Biz(context: Context, private val account: HuangerAccount) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val http = BizHttp(HuangerAccount.endpoints, HuangerAccount.http, HuangerAccount.USER_AGENT)
    val api = BizApi(http)

    /** 有业务令牌(登录着)。 */
    val signedIn: StateFlow<Boolean> = account.user.map { it != null && account.session.signedIn }
        .stateIn(scope, SharingStarted.Eagerly, account.signedIn && account.session.signedIn)

    val cards = BizCards(File(app.filesDir, "biz/cards"))

    val catalog = BizToolCatalog(http, File(app.filesDir, "biz/tools-manifest.json"), BuildConfig.VERSION_NAME, scope)

    private val tools = BizTools(HttpBizToolPort(http, BuildConfig.VERSION_NAME), { catalog.manifest.value },
        { account.session.signedIn }, catalog::noteVersion, cards, identity = { account.user.value?.accountId })

    /**
     * 这次任务的业务工具:只在官方模型(闲晃账号登录着、没换成自己的模型)且有业务令牌时给;否则为 null。
     */
    fun toolsForTask(): BizTools? =
        if (account.signedIn && !account.ownModels.value && account.session.signedIn && catalog.manifest.value != null) tools else null

    /** 冷启动时调一次:后台问清单变了没有。 */
    fun start() {
        catalog.refreshInBackground()
        // 换账号或退出登录:活跃日、庆祝时间都从头记
        scope.launch {
            var last: String? = account.user.value?.accountId
            account.user.collect { u -> if (u?.accountId != last) { last = u?.accountId; membership.reset() } }
        }
        // 刚登录完(此时界面一定在前台):补一次活跃日,不等下次回前台
        scope.launch {
            var was = signedIn.value
            signedIn.collect { now -> if (now && !was) membership.onForeground(); was = now }
        }
    }

    /** 会员:回前台计活跃日、升级庆祝(含离线补弹)。 */
    val membership = MembershipPulse(app, { api }, scope)

    /** 界面回到前台:登录着就计一次活跃日(当天只发一次)。 */
    fun onAppForeground() {
        if (signedIn.value) membership.onForeground()
    }

    companion object {
        fun of(context: Context): Biz = (context.applicationContext as Owner).biz
    }

    interface Owner { val biz: Biz }
}

/**
 * 业务工具结果的卡片:按运行(对话里一轮的 `Turn.runId`)存,内存一份、文件一份(files/biz/cards/<runId>.json),
 * 重开对话照样显示。最多留 [MAX_RUNS] 个运行的文件。
 */
class BizCards(private val dir: File) : BizCardSink {
    private val byRun = ConcurrentHashMap<String, MutableStateFlow<List<BizCardBatch>>>()
    private val _latest = MutableSharedFlow<BizCardBatch>(extraBufferCapacity = 16)
    /** 实时事件:每次业务工具出卡片。 */
    val latest: SharedFlow<BizCardBatch> = _latest.asSharedFlow()
    private val serializer = ListSerializer(BizCardBatch.serializer())

    /** 某次运行产出的全部批次(按时间)。 */
    fun forRun(runId: String): StateFlow<List<BizCardBatch>> = flow(runId).asStateFlow()

    override fun publish(batch: BizCardBatch) {
        val f = flow(batch.runId)
        synchronized(f) {
            f.value = f.value + batch
            runCatching {
                dir.mkdirs()
                File(dir, safe(batch.runId) + ".json").writeText(BizJson.encodeToString(serializer, f.value))
                prune()
            }
        }
        _latest.tryEmit(batch)
    }

    private fun flow(runId: String) = byRun.getOrPut(runId) {
        MutableStateFlow(runCatching { BizJson.decodeFromString(serializer, File(dir, safe(runId) + ".json").readText()) }.getOrDefault(emptyList()))
    }

    private fun prune() {
        val files = dir.listFiles().orEmpty().filter { it.extension == "json" }
        if (files.size <= MAX_RUNS) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_RUNS).forEach { it.delete() }
    }

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)

    companion object {
        const val MAX_RUNS = 300
    }
}
