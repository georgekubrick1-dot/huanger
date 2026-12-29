package ai.xianhuang.agent.biz

import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.ride.RideCardPort
import java.io.File

/**
 * 打车结果卡的宿主一侧:裁好的地图存在 [dir](files/biz/ride-maps),卡片批次交给对话的业务卡片([BizCards]),
 * 和业务工具的卡片一样按运行存、重开对话照样显示。地图最多留 [MAX_MAPS] 张。
 */
class RideCardHost(private val cards: BizCards, private val dir: File, private val run: () -> String?) : RideCardPort {
    override fun runId(): String? = run()

    override fun saveMap(png: ByteArray): String? = runCatching {
        dir.mkdirs()
        val f = File(dir, "map-${System.currentTimeMillis()}.png")
        f.writeBytes(png)
        prune()
        f.absolutePath
    }.getOrNull()

    override fun publish(batch: BizCardBatch) = cards.publish(batch)

    private fun prune() {
        val files = dir.listFiles().orEmpty().filter { it.extension == "png" }
        if (files.size > MAX_MAPS) files.sortedBy { it.lastModified() }.take(files.size - MAX_MAPS).forEach { it.delete() }
    }

    companion object {
        const val MAX_MAPS = 200
    }
}
