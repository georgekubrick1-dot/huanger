package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.run.ChannelPeer
import ai.xianhuang.agent.core.run.Delivery
import ai.xianhuang.agent.core.run.DeliveryRecord
import ai.xianhuang.agent.core.run.DeliveryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.io.IOException
import org.junit.Test
import java.nio.file.Files

class FileOutboxStoreTest {
    @Test fun attemptingDeliverySurvivesRestartWithoutLosingItsIdentity() {
        val dir = Files.createTempDirectory("huanger-outbox").toFile()
        try {
            val file = dir.resolve("outbox.json")
            val peer = ChannelPeer("local", "owner", "thread")
            val delivery = Delivery.Result("result:1", "thread", "回答", title = "任务完成")
            FileOutboxStore(file).save(DeliveryRecord(peer, delivery, DeliveryState.Attempting))
            val restored = FileOutboxStore(file).get("result:1")
            assertEquals(DeliveryRecord(peer, delivery, DeliveryState.Attempting), restored)
        } finally { dir.deleteRecursively() }
    }

    @Test fun endedDeliveriesAreTrimmedToTheMostRecentWhileUnfinishedOnesStay() {
        val dir = Files.createTempDirectory("huanger-outbox-trim").toFile()
        try {
            val file = dir.resolve("outbox.json")
            val peer = ChannelPeer("local", "owner", "thread")
            val store = FileOutboxStore(file, maxEnded = 2)
            store.save(DeliveryRecord(peer, Delivery.Notice("pending", "thread", "p"), DeliveryState.Pending))
            store.save(DeliveryRecord(peer, Delivery.Notice("attempting", "thread", "a"), DeliveryState.Attempting))
            listOf(DeliveryState.Delivered, DeliveryState.Failed, DeliveryState.Uncertain, DeliveryState.Delivered)
                .forEachIndexed { i, state -> store.save(DeliveryRecord(peer, Delivery.Notice("ended$i", "thread", "e"), state)) }
            val expected = listOf("pending", "attempting", "ended2", "ended3")
            assertEquals(expected, store.all().map { it.delivery.id })
            assertEquals(expected, FileOutboxStore(file).all().map { it.delivery.id })
        } finally { dir.deleteRecursively() }
    }

    // 和运行账本一样先写盘再改内存:写失败时内存仍和盘上一致
    @Test fun failedWriteLeavesMemoryAsOnDisk() {
        val dir = Files.createTempDirectory("huanger-outbox-failure").toFile()
        try {
            val file = dir.resolve("outbox.json")
            val peer = ChannelPeer("local", "owner", "thread")
            val store = FileOutboxStore(file)
            val first = DeliveryRecord(peer, Delivery.Notice("first", "thread", "一"), DeliveryState.Delivered)
            store.save(first)
            val disk = file.readText()
            assertTrue(dir.resolve("outbox.json.tmp").mkdir())
            try {
                store.save(DeliveryRecord(peer, Delivery.Notice("second", "thread", "二"), DeliveryState.Pending))
                fail("写盘失败时保存必须抛出")
            } catch (_: IOException) { }
            assertEquals(listOf(first), store.all())
            assertEquals(disk, file.readText())
        } finally { dir.deleteRecursively() }
    }
}
