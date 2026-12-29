package ai.xianhuang.agent.core.cap.phone.pagerule

/** 测试用的界面节点:建树时挂好父子关系。 */
class FakeNode(
    override val text: String? = null,
    override val desc: String? = null,
    override val vid: String? = null,
    override val className: String? = "android.widget.TextView",
    override val clickable: Boolean = false,
    override val bounds: IntArray? = null,
    vararg kids: FakeNode,
) : RuleNode {
    private var up: FakeNode? = null
    val children: List<FakeNode> = kids.toList().onEach { it.up = this }
    override fun parent(): RuleNode? = up
    override fun childCount() = children.size
    override fun child(index: Int): RuleNode? = children.getOrNull(index)
}

fun node(
    text: String? = null, desc: String? = null, vid: String? = null, cls: String = "android.widget.TextView",
    click: Boolean = false, bounds: IntArray? = null, vararg kids: FakeNode,
) = FakeNode(text, desc, vid, cls, click, bounds, *kids)

fun group(vararg kids: FakeNode, click: Boolean = false, vid: String? = null, bounds: IntArray? = null) =
    FakeNode(null, null, vid, "android.widget.FrameLayout", click, bounds, *kids)
