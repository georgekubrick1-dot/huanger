package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.RewardCard
import ai.xianhuang.agent.ui.RewardDialog
import ai.xianhuang.agent.ui.RewardLook
import ai.xianhuang.agent.ui.drawShine
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag

/**
 * 会员升级弹窗的文案与取图(纯计算,单测见 LevelUpCopyTest)。
 * 一次来了几条(实时推送合并、离线补弹)时:有总等级就以总等级为主角(大图用 total-level-l*.webp),
 * 否则取第一条成长线;其余写在说明里「同时升级:…」。
 */
internal object LevelUpCopy {
    fun hero(list: List<UpgradeItem>): UpgradeItem? = list.firstOrNull { it.code == null } ?: list.firstOrNull()

    fun displayName(u: UpgradeItem): String = if (u.code == null) tr(R.string.levelup_total) else u.name

    fun name(u: UpgradeItem): String = tr(R.string.levelup_name, displayName(u), u.toLevel)

    fun description(list: List<UpgradeItem>): String {
        val hero = hero(list) ?: return ""
        val others = list.filter { it !== hero }
        if (others.isEmpty()) return tr(R.string.levelup_desc)
        return tr(R.string.levelup_also, others.joinToString(tr(R.string.levelup_separator)) { name(it) })
    }

    /** 左边描边次按钮:「好的」,只关弹窗。 */
    fun secondaryLabel(): String = tr(R.string.levelup_ok)

    /** 右边实底主按钮:「去看看」,关弹窗后进会员中心。 */
    fun primaryLabel(): String = tr(R.string.levelup_open)

    /**
     * 总等级徽章(侧栏、我的、别人主页、路线发起人)的读屏文字:「总等级 L10」,按 App 语言写,等级跟着实际值走。
     * 不能拿勋章图名当读屏文字(0.7.1 r2:画面 L10 读成「闲晃总等级 L7，已点亮」)。
     */
    fun badgeDescription(level: Int): String = "${tr(R.string.levelup_total)} ${ai.xianhuang.agent.core.biz.LevelLabel.of(level)}"

    /** 主视觉的图:总等级 `membership/total-level-l{1..10}-lit.webp`,成长线用各自点亮的勋章;认不出的线为 null。 */
    fun art(u: UpgradeItem): String? = MedalArt.path(u.code ?: "TOTAL", u.toLevel, lit = true)
}

/**
 * 升级庆祝弹窗(全局,0.6.16 重做,0.6.18.3 换成里程纪念卡 [RewardLook.Milestone]):和注册送会员到账同一套 [RewardDialog]。
 * 按钮(用户 2026-11-16 定):左边描边次按钮「好的」(只关弹窗),右边实底主按钮「去看看」(关弹窗后进会员中心)。
 * 深色稿 4898:21507 是「去看看」实底在左,这里按用户要求主按钮放右边。
 */
@Composable
fun CelebrationDialog(upgrades: List<UpgradeItem>, onDismiss: () -> Unit, onOpen: () -> Unit) {
    val hero = LevelUpCopy.hero(upgrades) ?: return
    RewardDialog(
        eyebrow = tr(R.string.levelup_eyebrow), title = tr(R.string.levelup_title),
        name = LevelUpCopy.name(hero), description = LevelUpCopy.description(upgrades),
        secondary = LevelUpCopy.secondaryLabel(), primary = LevelUpCopy.primaryLabel(),
        onDismiss = onDismiss, onPrimary = { onDismiss(); onOpen() }, onSecondary = onDismiss,
        modifier = Modifier.testTag("levelup"), look = RewardLook.Milestone,
    ) { shine -> LevelArt(hero, shine) }
}

/** [RewardCard] 版本,截图测试用。 */
@Composable
internal fun LevelUpCard(upgrades: List<UpgradeItem>, animate: Boolean, modifier: Modifier = Modifier) {
    val hero = LevelUpCopy.hero(upgrades) ?: return
    RewardCard(
        eyebrow = tr(R.string.levelup_eyebrow), title = tr(R.string.levelup_title),
        name = LevelUpCopy.name(hero), description = LevelUpCopy.description(upgrades),
        secondary = LevelUpCopy.secondaryLabel(), primary = LevelUpCopy.primaryLabel(),
        onSecondary = {}, onPrimary = {}, modifier = modifier, animate = animate, look = RewardLook.Milestone,
    ) { shine -> LevelArt(hero, shine) }
}

/** 208 见方的勋章图(稿上同尺寸),高光只扫在圆形勋章内。 */
@Composable
private fun LevelArt(u: UpgradeItem, shine: Float) {
    val context = LocalContext.current.applicationContext
    val path = LevelUpCopy.art(u)
    // produceState 的 value 跨 key 保留:换 path(换等级 / 亮灰)时要先换成新图的缓存或清空,否则一直显示上一张
    val bmp by produceState(path?.let(MedalArt::cached), path) {
        value = path?.let(MedalArt::cached)
        if (path != null && value == null) value = MedalArt.load(context, path)
    }
    Box(Modifier.fillMaxSize().testTag("levelup-art"), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        Canvas(Modifier.fillMaxSize(0.78f).clip(CircleShape)) { drawShine(shine, 0.45f) }
    }
}
