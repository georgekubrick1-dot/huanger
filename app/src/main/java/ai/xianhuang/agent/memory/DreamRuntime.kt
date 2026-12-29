package ai.xianhuang.agent.memory

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.core.memory.DreamLog
import ai.xianhuang.agent.core.memory.DreamLogPersistence
import ai.xianhuang.agent.core.memory.DreamRecord
import ai.xianhuang.agent.core.memory.DreamSchedule
import ai.xianhuang.agent.core.memory.DreamStatus
import ai.xianhuang.agent.core.memory.MemoryDream
import ai.xianhuang.agent.core.model.ModelSession
import ai.xianhuang.agent.settings.KeyCipher
import ai.xianhuang.agent.task.TaskEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZoneId
import java.util.UUID

/** 整理记录加密落盘(`files/memory/dream_log.bin`,和记忆同一把钥匙);坏了从空开始。 */
class DreamLogFile(private val file: File, private val cipher: KeyCipher) : DreamLogPersistence {
    private val json = Json { ignoreUnknownKeys = true }
    private val codec = ListSerializer(DreamRecord.serializer())

    @Synchronized override fun load(): List<DreamRecord> =
        if (!file.exists()) emptyList() else runCatching { json.decodeFromString(codec, cipher.decrypt(file.readBytes()).toString(Charsets.UTF_8)) }.getOrDefault(emptyList())

    @Synchronized override fun save(records: List<DreamRecord>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeBytes(cipher.encrypt(json.encodeToString(codec, records).toByteArray(Charsets.UTF_8)))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}

/**
 * 定期整理在 App 里的一份(docs/dev/memory-dream.md):调度(JobScheduler,约束见 [DreamSchedule.CONSTRAINTS])、
 * 每天一次(持久化 lastRunDay)、点数核对、整理、按会话号取回后端实际扣的点数。
 */
class DreamRuntime(context: Context, private val memory: MemoryRuntime) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("memory_dream", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var log: DreamLog? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    @Synchronized fun log(): DreamLog = log ?: DreamLog(
        DreamLogFile(File(app.filesDir, "memory/dream_log.bin"), ai.xianhuang.agent.settings.KeystoreKeyCipher(MemoryRuntime.KEY_ALIAS)),
        memory.store(), memory.profile(),
    ).also { log = it }

    fun profileStore() = memory.profile()

    val lastRunDay: String? get() = prefs.getString(KEY_LAST_DAY, null)

    /** 按开关排上或取消周期任务。开关、登录、同意隐私政策变化时调。
     *  应用商店精简包不排系统周期任务(退出后被 JobScheduler 拉起会被小米隐私检测判「自启动」,见 docs/dev/store-build.md),
     *  只留「立即整理」手动跑;老版本排过的也在这里取消。还没同意隐私政策时也不排(排过的取消,见 PrivacyGate)。 */
    fun reschedule() {
        val js = app.getSystemService(JobScheduler::class.java) ?: return
        val on = memory.settings().switches.value.let { it.useMemory && it.dream }
        if (!wantsPeriodicJob(ai.xianhuang.agent.BuildConfig.STORE, on, ai.xianhuang.agent.account.PrivacyGate.granted(app))) { js.cancel(JOB_ID); return }
        if (js.getPendingJob(JOB_ID) != null) return
        js.schedule(jobInfo(ComponentName(app, DreamJobService::class.java)))
    }

    /**
     * 跑一次。[auto] 为 true 时(系统调度)今天跑过就不跑;手动「立即整理」不限次数。每次的结果都记一条 [DreamRecord]。
     * 返回这次的记录;今天已跑、开关关着、正在跑为 null。
     */
    suspend fun runOnce(trigger: String, auto: Boolean): DreamRecord? = mutex.withLock {
        val sw = memory.settings().switches.value
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        if (auto && !autoRunAllowed(ai.xianhuang.agent.account.PrivacyGate.granted(app), sw.useMemory && sw.dream, lastRunDay, now, zone)) return null
        if (!sw.useMemory) return null
        _running.value = true
        try {
            if (auto) prefs.edit().putString(KEY_LAST_DAY, DreamSchedule.dayOf(now, zone)).apply()
            val account = HuangerAccount.get(app)
            val official = !account.ownModels.value
            // 官方模型:先刷一次余额,不够就跳过本次(不调模型);自己的模型不扣点数
            val hasPoints = if (!official) true else {
                runCatching { account.refreshPoints() }
                val p = account.points.value
                account.signedIn && (p == null || p.enforced == false || p.remaining > MIN_POINTS)
            }
            val session = ModelSession.fresh()
            val env = TaskEnvironment.of(app)
            val model = runCatching { env.lightModelFactory(app, session) ?: env.modelFactory(app, session) }.getOrNull()
            val tasks = runCatching { memory.taskMemory().items.value }.getOrDefault(emptyList())
            val titles = runCatching { ai.xianhuang.agent.chat.ConversationStore.shared(app).list().map { it.title to it.updatedAt } }.getOrDefault(emptyList())
            val record = MemoryDream(model, memory.store(), memory.profile(), log(), { UUID.randomUUID().toString() }, System::currentTimeMillis)
                .run(tasks, titles, trigger, hasPoints, session = session.id.takeIf { official })
            if (official && record.status == DreamStatus.done) scope.launch { fillPoints(record.id, session.id) }
            record
        } finally {
            _running.value = false
        }
    }

    /** 后端记账是异步的:按会话号取这次实际扣的点数,取不到隔几秒再试几次。 */
    private suspend fun fillPoints(recordId: String, session: String) {
        val account = HuangerAccount.get(app)
        repeat(6) { i ->
            delay(if (i == 0) 1_500 else 4_000)
            val items = account.conversationPoints(session)
            if (!items.isNullOrEmpty()) {
                log().update(recordId) { it.copy(points = items.sumOf { p -> p.second }) }
                runCatching { account.refreshPoints() }
                return
            }
        }
        log().update(recordId) { it.copy(points = 0.0) }
    }

    fun launchManual(): Job = scope.launch { runCatching { runOnce("manual", auto = false) }.onFailure { Log.w(TAG, "dream failed", it) } }

    companion object {
        const val JOB_ID = 0x6d72_6d64
        private const val KEY_LAST_DAY = "last_run_day"
        private const val TAG = "MemoryDream"
        /** 余额低于这个数就不整理(一次整理通常一两点)。 */
        const val MIN_POINTS = 2.0

        /** 要不要排系统周期任务:精简商店包不排;开关开着、且已同意隐私政策才排。 */
        fun wantsPeriodicJob(storeLite: Boolean, switchOn: Boolean, consented: Boolean): Boolean =
            !storeLite && switchOn && consented

        /** 系统拉起的这次整不整理:没同意隐私政策不整理(也不记「今天跑过」),其余照 [DreamSchedule.shouldRunAuto]。手动「立即整理」不走这里。 */
        fun autoRunAllowed(consented: Boolean, switchOn: Boolean, lastRunDay: String?, now: Long, zone: ZoneId): Boolean =
            consented && DreamSchedule.shouldRunAuto(switchOn, lastRunDay, now, zone)

        fun jobInfo(component: ComponentName): JobInfo {
            val c = DreamSchedule.CONSTRAINTS
            return JobInfo.Builder(JOB_ID, component)
                .setRequiresCharging(c.requiresCharging)
                .setRequiresDeviceIdle(c.requiresDeviceIdle)
                .setRequiredNetworkType(if (c.requiresNetwork) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_NONE)
                .setPeriodic(c.periodMs)
                .setPersisted(true)
                .build()
        }
    }
}

/** 系统在充电、空闲、有网时拉起;每天至多整理一次(同一天再拉起直接结束)。 */
class DreamJobService : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        // 个人数据还在后台解开:这次不整理,让系统稍后再拉起
        if (!ai.xianhuang.agent.account.AccountData.ready) return false
        val dream = runCatching { MemoryRuntime.of(this).dream }.getOrNull() ?: return false
        job = CoroutineScope(Dispatchers.IO).launch {
            runCatching { dream.runOnce("auto", auto = true) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return false
    }
}
