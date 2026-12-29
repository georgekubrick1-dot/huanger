package ai.xianhuang.agent.location

import ai.xianhuang.agent.R

/**
 * 要位置做什么。授权页弹系统授权框之前,按它先说一句用途([LocationRationale.text]):
 * 应用商店审核和用户都要先知道为什么要定位(0.7.3.5 真机回归 R7:发现页一打开,系统的定位授权框就直接弹出来)。
 */
enum class LocationPurpose {
    /** 没说用途:只讲这一步要用位置。 */
    General,
    /** 用户交给晃儿的事要位置(附近、路线、天气这类)。 */
    Task,
    /** 页面自己要位置:发现页定所在的城市、按远近排店和机位,店铺页算离你多远。没人交代、一打开就问,所以说过两次不用就不再主动问。 */
    Places,
}

/** 授权页记着的两件事(本机,[LocationPromptPrefs] 存在 SharedPreferences 里;单测里换成内存的)。 */
interface LocationPromptMemory {
    /** 上一次问系统,框没弹出来就得到了「拒绝过且不会再弹框」。 */
    var blocked: Boolean
    /** 页面自己要位置([LocationPurpose.Places])时,用户说了几次不用(说明框上的「不用」、系统框上的拒绝都算);给了权限就清零。 */
    var pageDeclines: Int
}

/** 说明框写什么、什么时候不再问。纯逻辑,单测覆盖。 */
object LocationRationale {
    /** 页面自己要位置时,用户说过这么多次不用就不再主动问(和系统自己的规矩一样:拒绝两次就不再弹框)。 */
    const val MAX_PAGE_DECLINES = 2

    /** 问系统后不到这么久就有了结果:授权框没弹出来(人点不了这么快)。 */
    const val INSTANT_MS = 400L

    /** 说明框正文:按用途取。 */
    fun text(purpose: LocationPurpose): Int = when (purpose) {
        LocationPurpose.General -> R.string.location_ask_general
        LocationPurpose.Task -> R.string.location_ask_task
        LocationPurpose.Places -> R.string.location_ask_places
    }

    /**
     * 这个用途现在是不是不该再主动问:只有页面自己要位置、而用户已经说过 [MAX_PAGE_DECLINES] 次不用时。
     * 用户交给晃儿的事要位置时每次都问(那是他自己要办的事)。
     */
    fun quiet(purpose: LocationPurpose, memory: LocationPromptMemory): Boolean =
        purpose == LocationPurpose.Places && memory.pageDeclines >= MAX_PAGE_DECLINES
}

/**
 * 授权页的步骤(纯逻辑,单测覆盖):先用一句话说清要位置做什么,用户点「继续」才弹系统授权框;
 * 点「不用」(或按返回关掉说明框)这次按没给算,不弹系统框。已经有权限直接交回;
 * 拒绝过且系统不会再弹框的不再说明(说了也弹不出框),照旧直接问系统、立刻得到 Blocked。
 * [answer] 把结果交回 [LocationPermissionGate];[asking] 是页面重建前系统框是否已经弹出去。
 */
internal class LocationPromptFlow(
    private val purpose: LocationPurpose,
    private val memory: LocationPromptMemory,
    private val screen: Screen,
    asking: Boolean = false,
    private val answer: (PermissionAnswer) -> Unit,
) {
    /** 授权页能做的三件事。 */
    interface Screen {
        /** 弹闲晃自己的说明框。 */
        fun explain(purpose: LocationPurpose)
        /** 弹系统授权框。 */
        fun askSystem()
        /** 关掉授权页,说明框跟着关。 */
        fun close()
    }

    /** 系统授权框已经弹出去、在等它的结果。 */
    var asking: Boolean = asking
        private set

    /** 授权页打开。[systemWouldExplain] 是系统的 shouldShowRequestPermissionRationale(拒绝过一次、还会再弹框时为 true)。 */
    fun start(granted: Boolean, systemWouldExplain: Boolean) {
        when {
            granted -> finish(PermissionAnswer.Granted)
            memory.blocked && !systemWouldExplain -> proceed()
            else -> screen.explain(purpose)
        }
    }

    /** 说明框上点了「继续」:弹系统授权框。 */
    fun proceed() {
        if (asking) return
        asking = true
        screen.askSystem()
    }

    /** 说明框上点了「不用」,或按返回把它关了:这次按没给算,不弹系统框。 */
    fun decline() {
        if (asking) return
        noteDeclined()
        finish(PermissionAnswer.Denied)
    }

    /**
     * 系统授权框有了结果。[interrupted] 是被打断、没有结果(按这次没给算,但不算用户说了不用);
     * [instant] 是一问就有了结果、框根本没弹出来。只有这样得到的 Blocked 才记成「系统不会再弹框」:
     * 框弹出来后被用户关掉的,系统也可能报成 Blocked,可下回它还会弹,所以下回照常先说明。
     */
    fun systemAnswered(result: PermissionAnswer, interrupted: Boolean = false, instant: Boolean = false) {
        when (result) {
            PermissionAnswer.Granted -> { memory.blocked = false; memory.pageDeclines = 0 }
            PermissionAnswer.Blocked -> { memory.blocked = instant; if (!instant) noteDeclined() }
            PermissionAnswer.Denied -> { memory.blocked = false; if (!interrupted) noteDeclined() }
        }
        finish(result)
    }

    /**
     * 在等的那一次请求有了结果而不是这一页交回去的(等到超时、按没给算):说明框还开着就随这一页关掉,不算用户说了不用;
     * 系统框弹着时关不掉它,等它的结果(和原来一样)。
     */
    fun settledElsewhere() {
        if (!asking) screen.close()
    }

    private fun noteDeclined() {
        if (purpose == LocationPurpose.Places) memory.pageDeclines += 1
    }

    private fun finish(result: PermissionAnswer) {
        answer(result)
        screen.close()
    }
}
