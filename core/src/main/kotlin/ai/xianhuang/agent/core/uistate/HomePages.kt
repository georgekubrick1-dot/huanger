package ai.xianhuang.agent.core.uistate

/**
 * 翻桌面页用的手和眼(端口实现:主屏上的一次横滑、读一屏、按 HOME);[HomePages] 拿着它逐页读、翻到指定的页。
 */
interface HomePager {
    /** 等页面停稳后读一屏(不登记编号);读不到为 null。 */
    suspend fun look(): ScreenSnapshot?
    /** 往后([forward])或往前翻一页。[attempt] 从 0 起:上一次没翻动时换个高度再滑。 */
    suspend fun turn(forward: Boolean, attempt: Int)
    /** 回桌面(收起编辑态、菜单、文件夹)。 */
    suspend fun home()
}

/**
 * 闲晃自己翻桌面页(ADR 0081 第四轮)。两件事,都是纯逻辑,手和眼由 [HomePager] 给:
 * - [survey]:从头到尾逐页读一遍,记进 [HomeLedger](基线、现状、页的顺序),再回到开始的那一页。任务第一次回桌面时做一遍
 *   (模型不用自己翻页找东西,「相对任务开始的变动」也有全桌面的基线);收尾核对前再做一遍(正常状态下重读,不拿编辑态里读到的比)。
 * - [goTo]:翻到某一页(按名字拿别的页上的东西时用)。
 * 只往读得准的方向走:读到的不是正常桌面页(负一屏、编辑态)就按 HOME 回来、不再往那头翻;翻不动、认不出是哪一页就停,
 * 结果里说没翻全([Survey.complete] 为 false),账本照旧只说读到的。
 */
object HomePages {
    class Survey(val complete: Boolean, val pages: Int, val start: String?)

    private const val MAX_PAGES = 12
    private const val LOOKS = 3

    /** 读到一屏正常的桌面页并记账;连读几次都不是为 null。 */
    private suspend fun read(p: HomePager, ledger: HomeLedger): Pair<ScreenSnapshot, String>? {
        repeat(LOOKS) {
            val s = p.look()
            val key = s?.let(ledger::note)
            if (s != null && key != null) return s to key
        }
        return null
    }

    /** 翻一页并读;没翻动(还是 [from])时换个高度再试一次。读到的不是正常桌面页为 null。 */
    private suspend fun step(p: HomePager, ledger: HomeLedger, forward: Boolean, from: String, retry: Boolean = true): Pair<ScreenSnapshot, String>? {
        p.turn(forward, 0)
        val first = read(p, ledger) ?: return null
        if (first.second != from || !retry) return first
        p.turn(forward, 1)
        return read(p, ledger)
    }

    /**
     * 逐页读一遍。[fromHome]:先按 HOME(收尾核对:收起编辑态、菜单、打开着的文件夹,在正常状态下读)。
     * 做完回到开始的那一页(读得到的话)。
     */
    suspend fun survey(p: HomePager, ledger: HomeLedger, fromHome: Boolean): Survey {
        if (fromHome) p.home()
        // 不是正常桌面页(编辑态、开着文件夹、不在桌面):不翻
        var (snap, key) = read(p, ledger) ?: return Survey(false, 0, null)
        val start = key
        var complete = true
        // 之前翻全过:记得哪页是头、哪页是尾。在头上不再往前试;到了尾上只再滑一下(看有没有多出来的页),不换高度重试
        val knownFirst = ledger.order.firstOrNull()?.takeIf { ledger.orderComplete }
        val knownLast = ledger.order.lastOrNull()?.takeIf { ledger.orderComplete }
        // 先到第一页:读得到页码照页码数;读不到的往前翻到翻不动为止(翻出了桌面——负一屏——就按 HOME 回来,按原路再翻回第一页)
        val numbered = HomeGrid.page(snap) != null
        var back = 0
        while (back < MAX_PAGES) {
            if (numbered && (HomeGrid.page(snap)?.number ?: 1) <= 1) break
            if (key == knownFirst) break
            val next = step(p, ledger, forward = false, from = key)
            if (next == null) {
                // 翻出去了:这一页就是第一页。回桌面(落在默认页),照刚才的步数翻回来
                p.home()
                var at = read(p, ledger) ?: return Survey(false, ledger.pagesKnown.size, start)
                var redo = 0
                while (at.second != key && redo++ < back + 1) at = step(p, ledger, forward = false, from = at.second) ?: break
                if (at.second != key) complete = false
                snap = at.first; key = at.second
                break
            }
            if (next.second == key) { if (numbered) complete = false; break }
            snap = next.first; key = next.second; back++
        }
        // 从第一页往后逐页读
        val order = arrayListOf(key)
        while (order.size < MAX_PAGES) {
            val page = HomeGrid.page(snap)
            if (page != null && page.number >= page.total) break
            val next = step(p, ledger, forward = true, from = key, retry = key != knownLast)
            if (next == null) { p.home(); complete = false; read(p, ledger)?.let { snap = it.first; key = it.second }; break }
            // 没翻动:到最后一页了(读得到页码却没到最后一页的,是没翻全);翻回了见过的页:循环滑动的桌面,转完一圈了
            if (next.second == key) { if (page != null) complete = false; break }
            if (next.second in order) { snap = next.first; key = next.second; break }
            snap = next.first; key = next.second
            order += key
        }
        ledger.swept(order, complete)
        goTo(p, ledger, start)
        return Survey(complete, order.size, start)
    }

    /** 翻到 [target] 那一页:返回到了之后读到的那一屏;到不了(不知道要翻几下、翻不动、读不准)为 null。 */
    suspend fun goTo(p: HomePager, ledger: HomeLedger, target: String): ScreenSnapshot? {
        var at = read(p, ledger) ?: run { p.home(); read(p, ledger) } ?: return null
        var moves = 0
        while (at.second != target) {
            val delta = ledger.steps(at.second, target) ?: return null
            if (delta == 0 || moves++ >= MAX_PAGES * 2) return null
            val next = step(p, ledger, forward = delta > 0, from = at.second) ?: return null
            if (next.second == at.second) return null
            at = next
        }
        return at.first
    }
}
