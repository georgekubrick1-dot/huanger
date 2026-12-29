package ai.xianhuang.agent.safety

import ai.xianhuang.agent.R
import androidx.annotation.StringRes

/**
 * 安全中心(0.7.0.2 重排,0.7.1.2 付款保护合并两个开关,0.7.2.1 去掉运行记录、加删除前先问):六条安全与隐私能力,
 * 页面分四个模块([Module]):付款安全、操作安全、数据安全、应用安全(应用安全只有「应用权限」一行,不计入页头)。只说真的:每一条都对应代码里正在生效的限制,
 * 对应的锁见 docs/dev/safety-center.md;开关在用户手里的(付款保护两个开关、副屏隔离、端到端加密、密码箱)按此刻真实状态显示。
 *
 * 证据只用本机已有的数(运行记录里的拦下事件、密码箱条数);数不到或为 0 不显示数字。
 * 运行记录不在安全中心列(0.7.2.1 用户要求),入口只在 设置 › 运行记录。
 * 纯数据,不碰界面,单测直接测([SafetyCenterTest])。
 */
object SafetyCenter {
    enum class Item(val module: Module) {
        Payment(Module.Pay), Isolation(Module.Operation), AskDelete(Module.Operation),
        Privacy(Module.Data), E2e(Module.Data), Vault(Module.Data),
    }

    /** 页面上的四个模块,顺序固定(0.7.2.1)。[App] 只放「应用权限」一行,没有计数项。 */
    enum class Module { Pay, Operation, Data, App }

    /** 需要跳出安全中心处理时去哪儿(例如未登录或未开通高级会员时去账号与会员页)。 */
    enum class Fix { Account }

    /** 此刻的真实状态;读不到的按「没开」算,不往好里说。 */
    data class Facts(
        /** 付款保护 ›「帮你下单」(0.7.1.2,默认开):关着时晃儿不点下单,交给用户接管。 */
        val placeOrder: Boolean = true,
        /** 付款保护 ›「推进到付款」(默认开):关着时订单生成后晃儿不点去支付。 */
        val advanceToPay: Boolean = true,
        /** 「删除前也先问我」(默认开,`FeatureFlags.askBeforeDelete`,0.7.2.1 从设置搬来):关着时删了找不回的一步不再先问。 */
        val askBeforeDelete: Boolean = true,
        /** 前台模式开着:晃儿直接在主屏操作,副屏隔离不生效(默认关,即开启副屏隔离)。 */
        val foregroundPhone: Boolean = false,
        /** 端到端加密已开通且本机有钥匙(`E2eSync.State.Ready`)。 */
        val e2eReady: Boolean = false,
        /** 密码箱能用(本机文件读得出,或还没建);钥匙没了、文件坏了为 false。 */
        val vaultUsable: Boolean = true,
        /** 密码箱里存了几项。 */
        val vaultCount: Int = 0,
        /** 本机运行记录份数(只用于加载日志;0.7.2.1 起安全中心不再列运行记录)。 */
        val runCount: Int = 0,
        /** 最近 30 天付款这一步交给用户的次数(运行记录里 `payment_auth_required` 的结果)。 */
        val payments30d: Int = 0,
        /**
         * 最近 30 天花钱(下单、付款)前先停下等同意的次数:运行记录里 required / mismatch 的确认事件中动作是花钱的那些。
         * 删除、发送、提交、取消订单、电话先问不算(0.7.3.5 红米回归 R16:只出过一张删除确认卡,「帮你下单」下却写
         * 「花钱前先停下等你同意：1 次」)。数的仍是拦下的次数,不是确认卡的张数。
         */
        val spend30d: Int = 0,
    )

    /** 一个证据:一句带数字的话。 */
    data class Evidence(@StringRes val text: Int, val count: Int)

    data class Row(
        val item: Item,
        @StringRes val title: Int,
        @StringRes val line: Int,
        @StringRes val explain: Int,
        val on: Boolean,
        /** 没开时那一句为什么(灰色行下面);开着为 null。 */
        @StringRes val offNote: Int? = null,
        /** 没开时「去开启」去哪儿;在本页直接开关或没有开关的为 null。 */
        val fix: Fix? = null,
        val evidence: List<Evidence> = emptyList(),
    )

    const val WINDOW_MS = 30L * 24 * 60 * 60 * 1000

    /** 「帮你下单」下面:最近 30 天下单、扣款前停下等你同意的次数(只数花钱的,删除等别的确认不算,见 [Facts.spend30d])。 */
    fun orderEvidence(f: Facts): Evidence? = f.spend30d.takeIf { it > 0 }?.let { Evidence(R.string.safety_block_evidence, it) }

    /** 「推进到付款」下面:最近 30 天停在付款验证这一步交给你的次数。 */
    fun payEvidence(f: Facts): Evidence? = f.payments30d.takeIf { it > 0 }?.let { Evidence(R.string.safety_pay_evidence, it) }

    fun rows(f: Facts): List<Row> = listOf(
        // 付款保护(0.7.1.2,合并原「自主模式」):永远不替你付款(PaymentAuth 程序拦截,没有开关);
        // 下面两个开关管下单、推进到付款(ActionExecutor 按 PaySwitches 拦),证据按两层归属放在各自开关下(见 [payEvidence])
        // 这一行一直算开启、不随两个开关变(docs/dev/safety-center.md、ADR 0057):开关关掉只会更严,页头计数不因此减少
        Row(Item.Payment, R.string.safety_pay_title, R.string.safety_pay_line, R.string.safety_pay_explain, on = true),
        // 副屏隔离:本页直接开关(开启=副屏隔离默认,关闭=前台模式)
        Row(Item.Isolation, R.string.safety_iso_title, R.string.safety_iso_line, R.string.safety_iso_explain, on = !f.foregroundPhone,
            offNote = R.string.safety_iso_off.takeIf { f.foregroundPhone }),
        // 删除前也先问我(0.7.2.1 从 设置 › 任务运行 搬来):本页直接开关,关掉算灰;副标题按此刻开没开写
        Row(Item.AskDelete, R.string.settings_ask_delete,
            if (f.askBeforeDelete) R.string.settings_ask_delete_on else R.string.settings_ask_delete_off,
            R.string.safety_askdel_explain, on = f.askBeforeDelete),
        // 本地去隐私:读屏不读密码框、记录里密钥本机遮掉,没有开关
        Row(Item.Privacy, R.string.safety_pii_title, R.string.safety_pii_line, R.string.safety_pii_explain, on = true),
        Row(Item.E2e, R.string.safety_e2e_title, R.string.safety_e2e_line, R.string.safety_e2e_explain, on = f.e2eReady,
            offNote = R.string.safety_e2e_off.takeIf { !f.e2eReady }, fix = Fix.Account.takeIf { !f.e2eReady }),
        // 密码箱:填写时值不经过模型(VaultTools 只给名字);入口在安全中心本页直接管理与清空
        Row(Item.Vault, R.string.safety_vault_title, R.string.safety_vault_line, R.string.safety_vault_explain, on = f.vaultUsable,
            offNote = R.string.safety_vault_off.takeIf { !f.vaultUsable },
            evidence = listOfNotNull(f.vaultCount.takeIf { it > 0 }?.let { Evidence(R.string.safety_vault_evidence, it) })),
    )
}
