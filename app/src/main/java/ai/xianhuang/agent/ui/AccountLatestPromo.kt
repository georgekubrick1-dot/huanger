package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.uiLocale
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle

/**
 * 账号与会员页「最新活动」(0.6.16):手机号下面两条限时活动,各有各的截止日,各自到期各自隐藏,两条都过了整块隐藏。
 *
 * - 首次注册即送一个月轻享会员(同号注销重注册不送,ADR 0054):至 11 月 30 日。后端 /me 没有给它的字段(活动开关在 promo.signupMember.*,
 *   只有按账号的 /me/signup-promo),文案和截止日用这里的 App 内配置。
 * - 每周首次赠送 N 点:至 12 月 31 日(用户决定发到年底,先写死在 App 里)。数额后端给了 pointsPromos 就按它
 *   (开着扣点且 weekly > 0 才写);后端没给(老后端、/me 还没拿到)时用 App 内配置的 500。
 *
 * 截止日都按北京时间:截止日 23:59:59.999 还显示,次日 0 点起隐藏。纯计算,单测见 LatestPromoCopyTest。
 */
internal object LatestPromoCopy {
    data class Line(val key: String, val title: String, val until: String)

    private val BEIJING: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 注册送会员的截止日(北京日期)。 */
    val SIGNUP_END_DAY: LocalDate = LocalDate.of(2026, 11, 30)

    /** 每周赠送点数的截止日(北京日期)。 */
    val WEEKLY_END_DAY: LocalDate = LocalDate.of(2026, 12, 31)

    /** 后端没给 pointsPromos 时每周赠送的点数(线上 credits.weekly = 500)。 */
    const val WEEKLY_FALLBACK = 500.0

    /** 截止时刻:截止日次日 0 点(北京),这一刻起不显示。 */
    fun endExclusiveMs(day: LocalDate): Long = ZonedDateTime.of(day.plusDays(1).atStartOfDay(), BEIJING).toInstant().toEpochMilli()

    val SIGNUP_END_EXCLUSIVE_MS: Long = endExclusiveMs(SIGNUP_END_DAY)
    val WEEKLY_END_EXCLUSIVE_MS: Long = endExclusiveMs(WEEKLY_END_DAY)

    /** 每周赠送的点数:后端说了算;后端明确关了(没开扣点或 weekly = 0)返回 null,不写这条。 */
    fun weeklyAmount(p: HuangerPoints?): Double? {
        val promo = p?.promos ?: return WEEKLY_FALLBACK
        if (!promo.enforced) return null
        return promo.weekly.takeIf { it > 0 }
    }

    private fun until(day: LocalDate): String =
        tr(R.string.latestpromo_until, tr(R.string.date_month_day, day.monthValue, day.month.getDisplayName(TextStyle.SHORT, uiLocale()), day.dayOfMonth))

    fun lines(p: HuangerPoints?, now: Long = System.currentTimeMillis()): List<Line> = listOfNotNull(
        if (now < SIGNUP_END_EXCLUSIVE_MS) Line("signup-member", tr(R.string.latestpromo_signup_member), until(SIGNUP_END_DAY)) else null,
        if (now < WEEKLY_END_EXCLUSIVE_MS) weeklyAmount(p)?.let { Line("weekly", tr(R.string.latestpromo_weekly, PointsCopy.number(it)), until(WEEKLY_END_DAY)) } else null,
    )
}

/** 手机号下面的「最新活动」一组;两条都过了截止时刻(或都不该显示)时什么都不画。 */
@Composable
internal fun LatestPromoSection(p: HuangerPoints?, now: Long = System.currentTimeMillis()) {
    val lines = LatestPromoCopy.lines(p, now)
    if (lines.isEmpty()) return
    GroupLabel(tr(R.string.latestpromo_label))
    GroupCard(Modifier.testTag("account-latest-promo")) {
        lines.forEachIndexed { i, l ->
            ListRow(if (l.key == "weekly") HuangerIcons.Clock else HuangerIcons.Star, l.title, l.until, first = i == 0)
        }
    }
}

/**
 * 页尾的账号操作:「退出登录」一行卡片,下面「注销账号」降级成一行次要色文字 + 行动箭头(不做红色大按钮)。
 * 点击后的确认流程由调用方保持原样。
 */
@Composable
internal fun AccountExitRows(onSignOut: () -> Unit, onDelete: () -> Unit) {
    GroupCard(Modifier.testTag("account-sign-out")) {
        ListRow(HuangerIcons.Close, tr(R.string.account_sign_out), first = true, onClick = onSignOut) { RowChevron() }
    }
    val c = HuangerTheme.colors
    Row(
        Modifier.fillMaxWidth().testTag("account-delete")
            .clickable(role = Role.Button, onClick = onDelete)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(tr(R.string.account_delete), Modifier.weight(1f), style = HuangerType.Caption, color = c.ink3)
        RowChevron()
    }
}

/**
 * 账号页的骨架:手机号 → 最新活动 → [middle](会员、邀请码、设备等原有内容)→ 退出登录 → 注销账号。
 * 顺序由这里定,真机测试 AccountLatestPromoTest 按位置核对。
 */
@Composable
internal fun AccountPageBody(
    phoneRow: @Composable () -> Unit,
    points: HuangerPoints?,
    onSignOut: () -> Unit,
    onDelete: () -> Unit,
    now: Long = System.currentTimeMillis(),
    middle: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        GroupCard(Modifier.testTag("account-phone")) { phoneRow() }
        LatestPromoSection(points, now)
        middle()
        AccountExitRows(onSignOut, onDelete)
    }
}

/**
 * 注销两步确认:第一步说清后果(与 0.6.15 相同),第二步是最终确认,写明这次会作废的会员、点数、新人礼和「已支付不退款」
 * (0.6.17,数字来自注销预览 [preview],拼法见 [AccountDeleteCopy]);预览取中时不能点确认;提交中不能关。
 */
@Composable
internal fun AccountDeleteDialog(
    step: Int,
    deleting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    preview: DeletePreviewState = DeletePreviewState.Failed,
) {
    AlertDialog(
        onDismissRequest = { if (!deleting) onDismiss() },
        title = { Text(if (step == 1) "注销闲晃账号？" else tr(R.string.account_delete_final_title)) },
        text = {
            if (step == 1) {
                Text(
                    "注销后：\n· 所有设备立即退出登录；\n· 7 天冷静期内用同一手机号重新登录，即可取消注销；\n" +
                        "· 7 天后永久删除账号、手机号、剩余点数和会员权益、邀请码，以及云端备份的记忆、技能和对话，无法恢复。\n\n" +
                        "这台手机上的对话记录不受影响，可以在系统设置里清除闲晃的数据。",
                )
            } else {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(AccountDeleteCopy.warning(preview), Modifier.testTag("account-delete-warning"),
                        color = HuangerTheme.colors.bad)
                    Text(tr(R.string.account_delete_final_tail), Modifier.padding(top = 12.dp))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !deleting && (step == 1 || AccountDeleteCopy.canConfirm(preview)),
                modifier = Modifier.testTag("account-delete-confirm"),
                onClick = onConfirm,
            ) {
                Text(if (step == 1) "继续" else AccountDeleteCopy.confirmLabel(preview))
            }
        },
        dismissButton = { TextButton(onDismiss, enabled = !deleting) { Text("取消") } },
    )
}
