package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.Hant

/**
 * 副屏提速规则的选择器(gkd 选择器语法的一个子集,按 gkd 文档的语义自己实现;gkd 是 GPL-3.0,不引入它的代码)。格式见 docs/dev/page-rules.md。
 *
 * - 属性:`text desc id vid name clickable focusable editable checked selected visibleToUser childCount index depth
 *   left top right bottom width height text.length desc.length`;操作符 `= != ^= !^= *= !*= $= !$= ~= !~= > >= < <=`。
 * - 属性组合:`[a][b]`(与)、`[a || b && c]`、`[!(…)]`。
 * - 关系(从右往左读):`A > B` A 是 B 的父节点(`>3` 第 3 层祖先、`>n` 任一层祖先、`>(1,2)` 第 1 或 2 层);`A < B` A 是 B 的子节点;
 *   `A << B` A 是 B 的子孙;`A + B` A 是 B 前面的兄弟;`A - B` A 是 B 后面的兄弟。`@` 标出要点的节点(不写为最右边那个)。
 * - 选择器之间:`S1 || S2`、`!(S)`。
 * - 不支持:成员方法调用、`->` 回溯、`(an+b)` 里 a>0 的无限范围。
 *
 * 遍历上限写死在客户端([Limits]):超限的查询是 [Query.Incomplete],不当成没命中。
 */
sealed interface Selector {
    /** 文件里的原文(日志、命中记录用)。 */
    val source: String

    /** 末尾节点能不能快查(gkd fastQuery):第一个属性表达式是 vid=/id=/text=/text^=/text*=/text$=(可用 || 连)。快查键;不能快查为 null。 */
    val fastKeys: List<FastKey>?

    data class FastKey(val kind: Kind, val value: String) { enum class Kind { Vid, Id, Text } }

    data class Limits(val maxDescendants: Int = MAX_DESCENDANTS, val maxChildren: Int = MAX_CHILDREN, val budgetMs: Long = BUDGET_MS)

    sealed interface Query {
        data class Matched(val targets: List<RuleNode>) : Query
        data object NoMatch : Query
        /** 节点太多、子节点太多或超时:这次没看完,不算没命中。 */
        data class Incomplete(val reason: String, val seen: Int) : Query
    }

    /** [node] 作为最右节点时满足整条选择器的话,返回要点的(@)节点。 */
    fun matchAt(node: RuleNode): RuleNode?

    companion object {
        /** 一次查询最多看的子孙节点数(gkd 同为 4096)。 */
        const val MAX_DESCENDANTS = 4096
        /** 每个节点最多看的子节点数(gkd 同为 512)。 */
        const val MAX_CHILDREN = 512
        const val BUDGET_MS = 250L

        fun parse(text: String): Selector = SelectorParser(text).parseAll()

        fun parseOrNull(text: String?): Selector? = text?.let { runCatching { parse(it) }.getOrNull() }

        /**
         * 在 [root] 下找满足 [sel] 的节点(要点的那个,去重),广度优先。[fast] 给了且选择器可快查时,用它取候选再完整校验一遍。
         */
        fun query(root: RuleNode, sel: Selector, clock: () -> Long = System::currentTimeMillis, limits: Limits = Limits(),
                  fast: FastQuery? = root as? FastQuery, firstOnly: Boolean = false): Query {
            val keys = sel.fastKeys
            if (fast != null && keys != null) {
                val cands = keys.flatMap { k -> runCatching { fast.fastFind(k) }.getOrDefault(emptyList()) }
                val out = cands.mapNotNull(sel::matchAt).distinctBy(::key)
                return if (out.isEmpty()) Query.NoMatch else Query.Matched(if (firstOnly) out.take(1) else out)
            }
            val deadline = clock() + limits.budgetMs
            val q = ArrayDeque<RuleNode>().apply { add(root) }
            val out = mutableListOf<RuleNode>()
            var seen = 0
            while (q.isNotEmpty()) {
                if (seen >= limits.maxDescendants) return Query.Incomplete("max_descendants", seen)
                if (clock() > deadline) return Query.Incomplete("timeout", seen)
                val n = q.removeFirst()
                seen++
                sel.matchAt(n)?.let { t -> if (out.none { key(it) == key(t) }) out += t; if (firstOnly) return Query.Matched(out) }
                val c = n.childCount()
                if (c > limits.maxChildren) return Query.Incomplete("max_children", seen)
                for (i in 0 until c) n.child(i)?.let(q::addLast)
            }
            return if (out.isEmpty()) Query.NoMatch else Query.Matched(out)
        }

        private fun key(n: RuleNode): Any = n.bounds?.let { listOf(it.toList(), n.text, n.desc, n.vid, n.className) } ?: n
    }
}

/** 根节点能按资源名或文字直接取候选(安卓无障碍的 findAccessibilityNodeInfosByViewId/ByText;ByText 是「包含」且也查描述)。 */
interface FastQuery {
    fun fastFind(key: Selector.FastKey): List<RuleNode>
}

// ---------- 语法树 ----------

private sealed interface Cond { fun test(n: RuleNode): Boolean }
private class And(val a: Cond, val b: Cond) : Cond { override fun test(n: RuleNode) = a.test(n) && b.test(n) }
private class Or(val a: Cond, val b: Cond) : Cond { override fun test(n: RuleNode) = a.test(n) || b.test(n) }
private class Not(val a: Cond) : Cond { override fun test(n: RuleNode) = !a.test(n) }

private class Prop(val name: String, val op: String, val value: Any?) : Cond {
    private val regex: Regex? = if (op.endsWith("~=")) Regex(value as String) else null
    override fun test(n: RuleNode): Boolean {
        val v = valueOf(n, name)
        if (op == "=" && value == null) return v == null
        if (op == "!=" && value == null) return v != null
        return when (v) {
            null -> op.startsWith("!")
            is String -> str(v)
            is Boolean -> when (op) { "=" -> v == value; "!=" -> v != value; else -> false }
            is Int -> num(v)
            else -> false
        }
    }

    private fun str(raw: String): Boolean {
        val s = Hant.fold(raw)
        val w = (value as? String)?.let(Hant::fold) ?: return op == "!="
        return when (op) {
            "=" -> s == w; "!=" -> s != w
            "^=" -> s.startsWith(w); "!^=" -> !s.startsWith(w)
            "*=" -> s.contains(w); "!*=" -> !s.contains(w)
            "$=" -> s.endsWith(w); "!$=" -> !s.endsWith(w)
            "~=" -> regex!!.matches(s); "!~=" -> !regex!!.matches(s)
            else -> false
        }
    }

    private fun num(v: Int): Boolean {
        val w = (value as? Int) ?: return op == "!="
        return when (op) { "=" -> v == w; "!=" -> v != w; ">" -> v > w; ">=" -> v >= w; "<" -> v < w; "<=" -> v <= w; else -> false }
    }

    companion object {
        val NAMES = setOf("text", "desc", "id", "vid", "name", "clickable", "focusable", "editable", "checked", "selected", "visibleToUser",
            "childCount", "index", "depth", "left", "top", "right", "bottom", "width", "height", "text.length", "desc.length")

        fun valueOf(n: RuleNode, name: String): Any? = when (name) {
            "text" -> n.text
            "desc" -> n.desc
            "id" -> n.vid
            "vid" -> n.vid?.substringAfter(":id/")
            "name" -> n.className
            "clickable" -> n.clickable
            "focusable" -> n.focusable
            "editable" -> n.editable
            "checked" -> n.checked
            "selected" -> n.selected
            "visibleToUser" -> n.visibleToUser
            "childCount" -> n.childCount()
            "index" -> indexOf(n)
            "depth" -> generateSequence(n.parent()) { it.parent() }.take(256).count()
            "text.length" -> n.text?.length
            "desc.length" -> n.desc?.length
            else -> n.bounds?.let { b ->
                when (name) { "left" -> b[0]; "top" -> b[1]; "right" -> b[2]; "bottom" -> b[3]; "width" -> b[2] - b[0]; "height" -> b[3] - b[1]; else -> null }
            }
        }
    }
}

/** 类名:写短名时 `TextView` 等价于 `name='TextView' || name$='.TextView'`;`*` 不限。 */
private class Unit(val target: Boolean, val cls: String?, val cond: Cond?) {
    fun test(n: RuleNode): Boolean {
        if (cls != null) {
            val c = n.className ?: return false
            if (c != cls && !c.endsWith(".$cls")) return false
        }
        return cond?.test(n) ?: true
    }
}

/** 关系:[kind] 是 > < << + -;[range] 为 null 时不限层数 / 位置(上限 [ANY_MAX])。 */
private class Rel(val kind: String, val range: Set<Int>?) {
    /** 从右边的节点 [r] 出发,按关系取得到的左边节点。 */
    fun from(r: RuleNode): Sequence<RuleNode> = when (kind) {
        ">" -> generateSequence(r.parent()) { it.parent() }.take(range?.maxOrNull() ?: ANY_MAX)
            .withIndex().filter { range == null || (it.index + 1) in range }.map { it.value }
        "<" -> (0 until minOf(r.childCount(), Selector.MAX_CHILDREN)).asSequence()
            .filter { range == null || (it + 1) in range }.mapNotNull { r.child(it) }
        "<<" -> descendants(r)
        "+", "-" -> siblings(r, if (kind == "+") -1 else 1)
        else -> emptySequence()
    }

    private fun descendants(r: RuleNode): Sequence<RuleNode> = sequence {
        val q = ArrayDeque<RuleNode>().apply { add(r) }
        var seen = 0
        while (q.isNotEmpty() && seen < Selector.MAX_DESCENDANTS) {
            val n = q.removeFirst()
            for (i in 0 until minOf(n.childCount(), Selector.MAX_CHILDREN)) n.child(i)?.let { seen++; yield(it); q.addLast(it) }
        }
    }

    private fun siblings(r: RuleNode, dir: Int): Sequence<RuleNode> {
        val p = r.parent() ?: return emptySequence()
        val i = indexOf(r) ?: return emptySequence()
        val max = range?.maxOrNull() ?: ANY_MAX
        return (1..max).asSequence().filter { range == null || it in range }.map { i + dir * it }
            .filter { it in 0 until p.childCount() }.mapNotNull { p.child(it) }
    }

    companion object { const val ANY_MAX = 32 }
}

/** 节点在父节点下的序号(从 0 起);安卓每次取子节点是新对象,按位置和属性认。 */
private fun indexOf(n: RuleNode): Int? {
    val p = n.parent() ?: return null
    for (i in 0 until minOf(p.childCount(), Selector.MAX_CHILDREN)) {
        val c = p.child(i) ?: continue
        if (c === n || (c.bounds != null && c.bounds.contentEquals(n.bounds) && c.text == n.text && c.desc == n.desc && c.vid == n.vid && c.className == n.className)) return i
    }
    return null
}

/** 一条关系链:[units] 从左到右,[rels][i] 连接 units[i] 和 units[i+1]。 */
private class Chain(override val source: String, val units: List<Unit>, val rels: List<Rel>) : Selector {
    private val targetIndex = units.indexOfFirst { it.target }.takeIf { it >= 0 } ?: units.lastIndex

    override val fastKeys: List<Selector.FastKey>? = fastKeysOf(units.last())

    override fun matchAt(node: RuleNode): RuleNode? {
        if (!units.last().test(node)) return null
        return walk(units.lastIndex, node, if (targetIndex == units.lastIndex) node else null)
    }

    private fun walk(i: Int, node: RuleNode, target: RuleNode?): RuleNode? {
        if (i == 0) return target ?: node
        val left = units[i - 1]
        for (cand in rels[i - 1].from(node)) {
            if (!left.test(cand)) continue
            walk(i - 1, cand, target ?: cand.takeIf { targetIndex == i - 1 })?.let { return it }
        }
        return null
    }
}

private class AnyOf(override val source: String, val parts: List<Selector>) : Selector {
    override val fastKeys: List<Selector.FastKey>? = parts.map { it.fastKeys ?: return@map null }.let { l -> if (l.any { it == null }) null else l.flatMap { it!! } }
    override fun matchAt(node: RuleNode): RuleNode? = parts.firstNotNullOfOrNull { it.matchAt(node) }
}

private class NoneOf(override val source: String, val inner: Selector) : Selector {
    override val fastKeys: List<Selector.FastKey>? = null
    override fun matchAt(node: RuleNode): RuleNode? = if (inner.matchAt(node) == null) node else null
}

/** gkd 的快查条件:末尾节点第一个属性表达式(或 || 连起来的几个)是 vid= / id= / text= ^= *= $=。 */
private fun fastKeysOf(u: Unit): List<Selector.FastKey>? {
    fun keys(c: Cond?): List<Selector.FastKey>? = when (c) {
        is Prop -> when {
            c.value !is String || (c.value as String).isEmpty() -> null
            c.name == "vid" && c.op == "=" -> listOf(Selector.FastKey(Selector.FastKey.Kind.Vid, c.value))
            c.name == "id" && c.op == "=" -> listOf(Selector.FastKey(Selector.FastKey.Kind.Id, c.value))
            c.name == "text" && c.op in setOf("=", "^=", "*=", "$=") -> listOf(Selector.FastKey(Selector.FastKey.Kind.Text, c.value))
            else -> null
        }
        is Or -> keys(c.a)?.let { a -> keys(c.b)?.let { b -> a + b } }
        is And -> keys(c.a)
        else -> null
    }
    return keys(u.cond)
}

// ---------- 解析 ----------

private class SelectorParser(val s: String) {
    var i = 0

    fun parseAll(): Selector {
        require(s.length <= MAX_LEN) { "selector too long" }
        val sel = selector()
        ws()
        require(i == s.length) { "unexpected '${s.substring(i).take(10)}' at $i" }
        return sel
    }

    private fun selector(): Selector {
        val start = i
        val parts = mutableListOf(term())
        while (true) {
            ws()
            if (s.startsWith("||", i)) { i += 2; parts += term() } else break
        }
        return if (parts.size == 1) parts[0] else AnyOf(s.substring(start, i).trim(), parts)
    }

    private fun term(): Selector {
        ws()
        if (s.startsWith("!(", i)) { val st = i; i += 2; val inner = selector(); ws(); expect(')'); return NoneOf(s.substring(st, i), inner) }
        if (peek() == '(') { i++; val inner = selector(); ws(); expect(')'); return inner }
        val start = i
        val units = mutableListOf(unit())
        val rels = mutableListOf<Rel>()
        while (true) {
            val save = i
            ws()
            val rel = rel()
            if (rel == null) { i = save; break }
            ws()
            rels += rel
            units += unit()
        }
        require(units.count { it.target } <= 1) { "more than one @" }
        return Chain(s.substring(start, i).trim(), units, rels)
    }

    private fun rel(): Rel? {
        val kind = when {
            s.startsWith("<<", i) -> "<<"
            peek() in setOf('>', '<', '+', '-') -> peek().toString()
            else -> return null
        }
        i += kind.length
        // 关系后面紧跟的范围:数字、n、(1,2)
        val range: Set<Int>? = when {
            peek() == 'n' -> { i++; null }
            peek()?.isDigit() == true -> setOf(int())
            peek() == '(' -> { i++; val out = mutableSetOf<Int>(); do { ws(); out += int(); ws() } while (s.getOrNull(i) == ',' && i++ >= 0); expect(')'); out }
            kind == "<<" -> null
            else -> setOf(1)
        }
        range?.let { r -> require(r.all { it in 1..Rel.ANY_MAX }) { "relation range out of bounds" } }
        return Rel(kind, range)
    }

    private fun unit(): Unit {
        val target = if (peek() == '@') { i++; true } else false
        val st = i
        while (i < s.length && (s[i].isLetterOrDigit() || s[i] in "._*$")) i++
        val name = s.substring(st, i).takeIf { it.isNotEmpty() && it != "*" }
        var cond: Cond? = null
        while (peek() == '[') {
            i++
            val c = orExpr()
            ws(); expect(']')
            cond = cond?.let { And(it, c) } ?: c
        }
        require(name != null || cond != null || s.substring(st, i) == "*") { "empty node at $st" }
        return Unit(target, name, cond)
    }

    private fun orExpr(): Cond {
        var c = andExpr()
        while (true) { ws(); if (s.startsWith("||", i)) { i += 2; c = Or(c, andExpr()) } else return c }
    }

    private fun andExpr(): Cond {
        var c = atom()
        while (true) { ws(); if (s.startsWith("&&", i)) { i += 2; c = And(c, atom()) } else return c }
    }

    private fun atom(): Cond {
        ws()
        if (s.startsWith("!(", i)) { i += 2; val c = orExpr(); ws(); expect(')'); return Not(c) }
        if (peek() == '(') { i++; val c = orExpr(); ws(); expect(')'); return c }
        val st = i
        while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '.')) i++
        val name = s.substring(st, i)
        require(name in Prop.NAMES) { "unknown property '$name'" }
        ws()
        val op = OPS.firstOrNull { s.startsWith(it, i) } ?: throw IllegalArgumentException("bad operator at $i")
        i += op.length
        ws()
        val value: Any? = when {
            peek() == '\'' || peek() == '"' -> string()
            s.startsWith("true", i) -> { i += 4; true }
            s.startsWith("false", i) -> { i += 5; false }
            s.startsWith("null", i) -> { i += 4; null }
            else -> int()
        }
        if (op.endsWith("~=")) {
            require(value is String && value.length <= MAX_REGEX) { "regex too long" }
            Regex(value)
        }
        return Prop(name, op, value)
    }

    private fun string(): String {
        val q = s[i++]
        val sb = StringBuilder()
        while (i < s.length && s[i] != q) {
            if (s[i] == '\\' && i + 1 < s.length) { i++; sb.append(when (s[i]) { 'n' -> '\n'; 't' -> '\t'; else -> s[i] }) } else sb.append(s[i])
            i++
        }
        expect(q)
        return sb.toString()
    }

    private fun int(): Int {
        val st = i
        if (peek() == '-') i++
        while (i < s.length && s[i].isDigit()) i++
        return s.substring(st, i).toIntOrNull() ?: throw IllegalArgumentException("number expected at $st")
    }

    private fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
    private fun peek(): Char? = s.getOrNull(i)
    private fun expect(c: Char) { require(peek() == c) { "'$c' expected at $i" }; i++ }

    companion object {
        // 长的在前
        val OPS = listOf("!^=", "!*=", "!$=", "!~=", "^=", "*=", "$=", "~=", "!=", ">=", "<=", "=", ">", "<")
        const val MAX_LEN = 1000
        const val MAX_REGEX = 200
    }
}
