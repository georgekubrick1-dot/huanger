package ai.xianhuang.agent.core.record

/** 屏图原料:每次手机读屏记一份去隐私的界面骨架。实现负责去隐私、限量、落盘;[NONE] 什么都不做。 */
interface ScreenTraceSink {
    fun screen(seq: Int, treeJson: String)
    companion object { val NONE: ScreenTraceSink = object : ScreenTraceSink { override fun screen(seq: Int, treeJson: String) {} } }
}
