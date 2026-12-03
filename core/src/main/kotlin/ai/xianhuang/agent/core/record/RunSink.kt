package ai.xianhuang.agent.core.record

/** 运行记录的接收方。实现方自己吞掉写盘错误:记录失败不能影响任务。 */
interface RunSink {
    fun event(e: RunEvent)

    /** [png] 是第 [mediaId] 张存下的画面。 */
    fun media(mediaId: Int, png: ByteArray) {}

    /** 评测落盘:第 [seq] 次读屏的完整树(JSON 文本),写成 screens/NNNN.tree.json。默认不存。 */
    fun tree(seq: Int, json: String) {}

    companion object {
        val NONE: RunSink = object : RunSink {
            override fun event(e: RunEvent) {}
        }
    }
}
