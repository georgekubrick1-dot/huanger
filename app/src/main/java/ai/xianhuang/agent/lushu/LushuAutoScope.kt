package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.core.lushu.UiSteps
import ai.xianhuang.agent.core.replay.Route

/**
 * 自动发布路书的授权范围(0.7.3.9,授权版本 lushu-v5)。
 *
 * 能不能分享、能不能进路书广场只看路书本身(办成、方向核对判达成、存下了路线、在 App 界面上至少有一步实际操作,
 * 见 [LushuShareOffer]),不设步数门槛,所有账号一样;这里只管「不问用户、直接发」这一种:
 * - 同意过 lushu-v5 的账号(重新同意弹窗里点了同意,或在开启确认框里确认打开自动发布):办成的路书都自动发。
 * - 没同意过 v5 的(默认开的 lushu-v3、0.7.3.7/0.7.3.8 同意的 lushu-v4):只自动发旧授权说明覆盖的那部分——
 *   旧版自动发布本来就会发的([coveredByOldConsent]);v4 的说明里还写着「步数少的不会出现在路书广场」。
 *   其余照常在结果下面给「去分享」,用户看过预览、自己点了分享才发(手动分享每次都是本人确认,不受这里限制)。
 *
 * 旧授权的范围只用在这一处,不是分享门槛;等这些账号在重新同意弹窗里同意了 v5 就不再看它。
 * 重新同意弹窗由服务端开关 [SWITCH] 控制(随页面规则 `speed.rules` 下发,见 docs/dev/page-rules.md),**默认关**:
 * 后端认了 lushu-v5、放开发布步数门槛之后再打开。
 */
object LushuAutoScope {
    /** 服务端开关名(`speed.rules` 里的 flag):打开才弹 lushu-v5 的重新同意弹窗(见 [LushuReconsent])。 */
    const val SWITCH = "lushuReconsent"

    /** 服务端下发的开关表里 [SWITCH] 明确为 true。 */
    fun switchOn(overrides: Map<String, Boolean>): Boolean = overrides[SWITCH] == true

    /**
     * 旧授权(lushu-v3 / v4)下自动发布本来就会发的路线:界面步数不少于 3、整条不少于 6
     * (0.7.3.8 及以前的分享门槛和服务端发布门槛,原样留在这里只为不超出这些账号当初同意的范围)。
     */
    fun coveredByOldConsent(route: Route): Boolean = UiSteps.count(route) >= OLD_UI_STEPS && route.steps.size >= OLD_STEPS

    private const val OLD_UI_STEPS = 3
    private const val OLD_STEPS = 6

    /** 运行记录里写的「这一条没自动发」的原因(`lushu_share` 的 `why=`):没同意 v5、旧授权又没覆盖,留在结果下面问。 */
    const val NOT_COVERED = "needs_consent_v5"
}
