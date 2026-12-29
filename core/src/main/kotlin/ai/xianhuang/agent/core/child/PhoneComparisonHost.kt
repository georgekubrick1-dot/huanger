package ai.xianhuang.agent.core.child

import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec

/**
 * 一个比价目标。[userWords] 是用户这次的原话(开局、插话、追问的回答):子任务和主任务用同一套规则和风控
 * (不可逆拦截、去结算先问、禁购、领券问商家要用户说了才做),所以原话原样交给子任务,确认关卡按它判。
 * [intent]:比价时用户要做到哪一步(同时办为 null);[purchaseBan]:父任务此刻在禁购时定下禁购的那句话,子任务沿用。
 */
data class PhoneComparisonRequest(val packageName: String, val question: String, val userWords: List<String> = emptyList(),
    val purpose: ParallelPurpose = ParallelPurpose.Compare, val intent: ComparisonIntent? = null, val purchaseBan: String? = null) {
    fun goal(): String = ai.xianhuang.agent.core.prompt.Prompts.fill(ai.xianhuang.agent.core.prompt.Prompts.read(purpose.prompt), mapOf("package" to packageName, "question" to question,
        "userWords" to userWords.joinToString(" / ") { "「" + it.take(500) + "」" }.ifEmpty { "(none)" },
        "intent" to (intent ?: ComparisonIntent.Compare).wire))
}

/**
 * 一个任务此刻最多能同时开几块屏比价(第一块是本任务自己的屏,算在里面)。
 * [member]:会员副屏额度(账号权益 benefits.parallelTasks,账号页写的「最多同时启动 N 块后台屏」);没登录、用自己的模型时为 null(不按会员限)。
 * [device]:设备能力给的上限(安卓 14 以下、低内存设备、第二块屏这次建失败过时为 1);不限为 null。
 * 可用内存另由宿主在开屏时再判一次(少开的记 not_run / low_memory)。
 */
data class ComparisonScreenLimit(val member: Int?, val device: Int? = null) {
    /** 两者取小;都不限为 null。 */
    val max: Int? get() = listOfNotNull(member, device).minOrNull()
    /** 是会员额度把这次压小的(要告诉用户、提示升级);设备更小时不是。 */
    val memberBound: Boolean get() = member != null && (device == null || member <= device)

    companion object {
        /** 工具结果里要原样发到正文给用户看的那一句(屏数上限,会员额度或设备上限);执行层发,不靠模型转述。 */
        const val NOTE_KEY = "limitNote"
    }
}

/**
 * 几块屏同时做的是什么:比价(读价格、到手价)或通用的「每个 App 各做一件事」(查快递、查配送费……)。
 * 宿主、规则都一样,只是交给子任务的说明不同。[prompt] 是子任务说明(prompts/child/ 下,F5 B3 从 feedback 挪来)。
 */
enum class ParallelPurpose(val prompt: String) { Compare("child/comparison.md"), General("child/parallel.md") }

/**
 * 一个比价目标的结果。[notRun] 不为空时这个目标没有跑(如 low_memory:可用内存不够再开一块屏),[child] 里是占位;
 * [keptOnParent] 为 true 时这个 App 停在子任务最后那一页,已挪到父任务的屏后面,父任务 phone_launch_app 它就接着这一页做。
 */
data class PhoneComparisonResult(val packageName: String, val displayId: Int, val child: ChildResult,
    val notRun: String? = null, val keptOnParent: Boolean = false) {
    /** 这块屏真比完了:跑了、正常结束、不是出错收场。只有这时窗口才标「已完成」,否则标「这家没比完」。 */
    val finished: Boolean get() = notRun == null && child.phase == ChildPhase.Completed && child.failed == null

    companion object {
        /** [notRun] 的取值:这块屏跑了但没跑完([child] 为 null,如整个任务被停下);如实报「这家没比完」。副屏本身不设总时长。 */
        const val TIMED_OUT = "timed_out"
        /** [notRun] 的取值:这块屏跑了,但中途出错结束(模型服务报错等),[child] 的 text 是出错原因;同样是「这家没比完」。 */
        const val FAILED = "failed"
        /** 跑完一块屏后的结果:[child] 为 null 表示到总时限没跑完;子任务出错结束记 [FAILED]。 */
        fun of(packageName: String, displayId: Int, childId: RunId, child: ChildResult?): PhoneComparisonResult = when {
            child == null -> PhoneComparisonResult(packageName, displayId, ChildResult(childId, ChildPhase.Interrupted, ""), notRun = TIMED_OUT)
            child.failed != null || child.phase == ChildPhase.Interrupted -> PhoneComparisonResult(packageName, displayId, child, notRun = FAILED)
            else -> PhoneComparisonResult(packageName, displayId, child)
        }
        /** 跑过了但没比完(超时或出错):工具结果里照样带上子任务留下的话。 */
        fun startedButUnfinished(notRun: String?) = notRun == TIMED_OUT || notRun == FAILED
    }
}

/** 宿主同时保有各目标的独立屏幕，全部就绪后才并行执行；失败不得伪装成串行结果。 */
fun interface PhoneComparisonHost {
    suspend fun compare(parent: RunSpec, requests: List<PhoneComparisonRequest>): List<PhoneComparisonResult>

    /** 这次最多同时开几块屏(会员额度、设备能力);工具按它截断目标,超出的如实写 skipped。默认不限。 */
    fun screenLimit(): ComparisonScreenLimit = ComparisonScreenLimit(null)
}

/**
 * 子任务停在登录、验证码、权限一类需要用户本人的页面上(提示词要它如实返回 limitation):按它交回的话判断,
 * 父任务据此告诉用户,不在副屏上接管。
 */
object ComparisonBlock {
    /** 子任务说自己被挡住了:要先登录才能看/继续、停在登录页、要验证码或滑块、要开权限。 */
    private val VERIFY = Regex("验证码|短信验证|人机验证|滑块|安全验证|captcha|verification code", RegexOption.IGNORE_CASE)
    private val LOGIN = Regex(
        "(需要|要求|必须|得|要)(先)?(登录|登陆)|(需要|要求|必须|得|要)[^,，。；]{0,10}完成[^,，。；]{0,8}(登录|登陆)|(登录|登陆)(后|之后)才|" +
            "停在[^,，。；]{0,12}(登录|登陆)(页|弹窗|框|界面)|(登录|登陆)(页|界面|弹窗)[^,，。；]{0,8}(挡|拦|无法|不能|关不掉)|" +
            "requires? (a )?(log ?in|sign ?in)|(log|sign) ?in (is )?required|must (log|sign) ?in",
        RegexOption.IGNORE_CASE,
    )
    private val PERMISSION = Regex("(需要|要求|必须)(先)?(开启|打开|授予)[^,，。；]{0,6}权限|permission (is )?required|requires? [a-z ]{0,12}permission", RegexOption.IGNORE_CASE)
    /** 页面上的推广字样不算:「立即登录」「登录得红包」「未登录」只说明没登录,不说明看不了价。 */
    private val PROMO = Regex("立即登录|登录(最高)?(得|领|享)|登录有礼|新人登录|未登录|没登录|没有登录|不(需要|用|必)(先)?登录|无需登录")
    /** 猜测的话不算:「可能需要登录」「也许停在登录页」不是子任务看到的。 */
    private val GUESS = Regex("(可能|也许|或许|maybe|might|possibly)[^,，。；;.\\n]{0,20}", RegexOption.IGNORE_CASE)

    /** 返回挡住子任务的那一类(login、verification、permission);只是提到页面上有登录入口时为 null。 */
    fun of(text: String): String? {
        val t = GUESS.replace(PROMO.replace(text, ""), "")
        // 登录页上本来就有「获取短信验证码」按钮:子任务说停在登录页时按登录算,不按验证算
        return when {
            LOGIN.containsMatchIn(t) -> "login"
            VERIFY.containsMatchIn(t) -> "verification"
            PERMISSION.containsMatchIn(t) -> "permission"
            else -> null
        }
    }
}
