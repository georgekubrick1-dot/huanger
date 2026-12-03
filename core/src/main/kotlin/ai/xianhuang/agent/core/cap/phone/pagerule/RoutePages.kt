package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.replay.RouteControl
import ai.xianhuang.agent.core.replay.RouteExit
import ai.xianhuang.agent.core.replay.RoutePage
import ai.xianhuang.agent.core.replay.RoutePageLens
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement

/**
 * 路书挂到页面卡片上(0.7.1.2):录制时认页、认控件,回放时按卡片认页、
 * 按卡片当前的选择器找控件,并套上规则的安全语义(禁区页、禁点控件、提交类控件不由路书点)。
 *
 * 只信核对过的卡片([PageCard.verified]):没核对过的卡认错页的风险太大,回放和录制都当没认出。
 */
object RoutePages {
    /** 宿主给的卡片来源(档位为关、没接卡片时为 null)。 */
    fun cards(port: PageCardsPort?): ((String) -> List<PageCard>)? {
        val p = port ?: return null
        val mode = runCatching { p.mode() }.getOrDefault(CardsMode.Off)
        if (mode == CardsMode.Off) return null
        return { pkg -> runCatching { p.set().cardsFor(pkg) }.getOrDefault(emptyList()) }
    }

    /** 认这一屏(只认核对过的卡)。 */
    fun match(cards: ((String) -> List<PageCard>)?, s: ScreenSnapshot?): PageMatch? {
        if (cards == null || s == null) return null
        val pkg = s.packageName ?: return null
        return runCatching { PageCardMatcher.match(cards(pkg).filter { it.verified }, s) }.getOrNull()
    }

    /** [el] 正好是这一页的哪一个关键控件(按编号比;没编号时按位置相同比)。 */
    fun controlOf(m: PageMatch?, el: UiElement?): CardControl? {
        if (m == null || el == null) return null
        val hit = m.controls.entries.firstOrNull { (_, e) -> e.ref == el.ref || (e.bounds.size == 4 && e.bounds == el.bounds && e.name == el.name) }
            ?: return null
        return m.card.controls.firstOrNull { it.name == hit.key }
    }

    /** 路书不该自己点的控件:禁点名单、提交类、不可逆类。 */
    fun unsafe(c: CardControl?): Boolean = c != null && (c.deny || c.risk != Risk.Reversible)

    /**
     * 卡片上 [control] 此刻对应的元素(卡片当前版本的选择器,卡片升级后老路书自动跟上)。
     * 这一页的卡片不是 [page]、控件不在这页、解析不唯一时为 null(调用方退回录制时的选择器)。
     */
    fun element(m: PageMatch?, page: String?, control: String?): UiElement? {
        if (m == null || page == null || control == null || m.card.id != page) return null
        return m.controls[control]
    }

    /**
     * 读法:按 [region](卡片选择器源码)在这一屏上抄出文字;抄不到、选择器写错为空。
     * 没写 region 时退回卡片的内容区([PageCard.content])。
     */
    fun read(region: String?, m: PageMatch?, s: ScreenSnapshot): List<String> {
        val sel = region?.let { Selector.parseOrNull(it) } ?: m?.card?.content ?: return emptyList()
        return runCatching { PageCardMatcher.readTexts(sel, s) }.getOrDefault(emptyList())
    }

    /** 给核心(录制、回放)用的眼睛;每次认页时看档位(为关时认不出)。没接卡片为 null。 */
    fun lens(port: PageCardsPort?): RoutePageLens? {
        val p = port ?: return null
        val flows: (String) -> List<RuleFlow> = { pkg -> runCatching { p.set().flowsFor(pkg) }.getOrDefault(emptyList()) }
        return RoutePageLens { s -> cards(p)?.let { c -> match(c, s)?.let { CardPage(it, flows, s!!) } } }
    }

    /**
     * 列表控件(规则流在这页上 `pick … match:first` 用的那个,如滴滴终点联想 sug_item):此刻的第一项。
     * 只认规则流写明「取第一项」的列表(别的列表录到的是哪一项说不清,不替换);不是这种列表为 null。
     */
    fun firstOfList(m: PageMatch, control: String?, s: ScreenSnapshot, flows: List<RuleFlow>): UiElement? {
        val ctl = pickFirstList(m, control, flows) ?: return null
        return runCatching { PageCardMatcher.elementsFor(ctl, s).firstOrNull() }.getOrNull()
    }

    /** [el] 正好是这页「取第一项」列表的第一项时,给出那个列表控件(录制时认控件用)。 */
    fun listControlOf(m: PageMatch, el: UiElement?, s: ScreenSnapshot, flows: List<RuleFlow>): CardControl? {
        if (el == null) return null
        for (f in flows) {
            val st = f.stepFor(m.card)?.takeIf { it.action == "pick" && it.match == "first" } ?: continue
            val ctl = m.card.controls.firstOrNull { it.name == st.list } ?: continue
            val first = runCatching { PageCardMatcher.elementsFor(ctl, s).firstOrNull() }.getOrNull() ?: continue
            if (first.ref == el.ref || (first.bounds.size == 4 && first.bounds == el.bounds)) return ctl
        }
        return null
    }

    private fun pickFirstList(m: PageMatch, control: String?, flows: List<RuleFlow>): CardControl? {
        if (control == null) return null
        if (control == RoutePage.FIRST_OF_LIST) {
            val names = flows.mapNotNull { f -> f.stepFor(m.card)?.takeIf { it.action == "pick" && it.match == "first" }?.list }.distinct()
            return names.singleOrNull()?.let { n -> m.card.controls.firstOrNull { it.name == n } }
        }
        val ok = flows.any { f -> f.stepFor(m.card)?.let { it.action == "pick" && it.match == "first" && it.list == control } == true }
        return if (ok) m.card.controls.firstOrNull { it.name == control } else null
    }

    /** 同上,直接给卡片来源(测试、离线评测用);[flows] 给规则流时,读法最后退回流在这页的 read。 */
    fun lens(cards: (String) -> List<PageCard>, flows: (String) -> List<RuleFlow> = { emptyList() }): RoutePageLens =
        RoutePageLens { s -> match(cards, s)?.let { CardPage(it, flows, s!!) } }

    private class CardPage(val m: PageMatch, val flows: (String) -> List<RuleFlow>, val snap: ScreenSnapshot) : RoutePage {
        private fun pageFlows() = runCatching { flows(m.card.packageName).filter { it.enabled } }.getOrDefault(emptyList())
        override val id get() = m.card.id
        override val forbidden get() = m.card.isForbidden
        override val contentSource get() = m.card.content?.source
        override val name get() = m.card.name.ifBlank { m.card.id }
        // 只列此刻解析到了元素、路书自己也敢点的控件(和 unsafe 同一把尺)
        override val exits get() = m.card.controls.filter { it.to != null && !unsafe(it) && m.controls.containsKey(it.name) }
            .map { RouteExit(it.label.ifBlank { it.name }, it.to!!) }
        override fun controlOf(el: UiElement?) = (controlOf(m, el) ?: listControlOf(m, el, snap, pageFlows()))
            ?.let { RouteControl(it.name, it.deny, it.risk.wire) }
        override fun element(page: String?, control: String?) = element(m, page, control)
            ?: if (page == m.card.id) firstOfList(m, control, snap, pageFlows()) else null
        override fun read(region: String?, s: ScreenSnapshot): List<String> = read(region, m, s).ifEmpty {
            val sel = runCatching { flows(m.card.packageName).firstNotNullOfOrNull { f -> f.stepFor(m.card)?.read } }.getOrNull()
            sel?.let { runCatching { PageCardMatcher.readTexts(it, s) }.getOrNull() }.orEmpty()
        }
    }
}
