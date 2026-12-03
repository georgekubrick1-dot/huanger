package ai.xianhuang.agent.core.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.0.0 真机回归 g1-D2:同号两台机各记一条,合并后两条都要在;忘掉的不能被另一台并回来。 */
class MemorySyncTest {
    private val src = MemorySource(type = "user_said", atMs = 1L)
    private fun item(id: String, content: String, updatedAt: Long = 100L, useCount: Int = 0, lastUsedAt: Long? = null) =
        MemoryItem(id = id, kind = MemoryKind.preference, content = content, keywords = emptyList(), source = src,
            status = MemoryStatus.active, createdAt = 100L, updatedAt = updatedAt, lastUsedAt = lastUsedAt, useCount = useCount)

    private val now = 10_000L
    private fun merge(local: List<MemoryItem>, lm: Map<String, Long>, remote: List<MemoryItem>, rm: Map<String, Long>, limit: Int = 500) =
        MemorySync.merge(local, lm, remote, rm, now, limit)

    @Test fun twoDevicesEachRememberOne_bothKept() {
        val tea = item("s23", "用户喜欢茶")
        val seat = item("vivo", "用户偏好靠窗的座位")
        val onS23 = merge(listOf(tea), emptyMap(), listOf(seat), emptyMap())
        val onVivo = merge(listOf(seat), emptyMap(), listOf(tea), emptyMap())
        assertEquals(listOf("s23", "vivo"), onS23.items.map { it.id })
        assertEquals(setOf(tea, seat), onVivo.items.toSet())
    }

    @Test fun oldClientBlobWithoutMarks_stillMerges() {
        // 老版本(0.7.0.0)推上来的包没有 tombstones
        val m = merge(listOf(item("a", "一")), emptyMap(), listOf(item("b", "二")), emptyMap())
        assertEquals(2, m.items.size)
        assertTrue(m.marks.isEmpty())
    }

    @Test fun sameId_newerUpdateWins_usageTakesMax() {
        val local = item("a", "旧", updatedAt = 100, useCount = 5, lastUsedAt = 900)
        val remote = item("a", "新", updatedAt = 200, useCount = 2, lastUsedAt = 300)
        val m = merge(listOf(local), emptyMap(), listOf(remote), emptyMap()).items.single()
        assertEquals("新", m.content)
        assertEquals(5, m.useCount)
        assertEquals(900L, m.lastUsedAt)
        // 反过来合结果一样
        assertEquals(m, merge(listOf(remote), emptyMap(), listOf(local), emptyMap()).items.single())
    }

    @Test fun forgottenOnOneDevice_notResurrectedByTheOther() {
        val a = item("a", "忘掉的", updatedAt = 100)
        // 本机忘了 a(标记 500),云端那份还带着 a
        val here = merge(emptyList(), mapOf("a" to 500L), listOf(a), emptyMap())
        assertTrue(here.items.isEmpty())
        assertEquals(500L, here.marks["a"])
        // 另一台:本机还有 a,云端带来了标记 → 也去掉
        val there = merge(listOf(a), emptyMap(), emptyList(), mapOf("a" to 500L))
        assertTrue(there.items.isEmpty())
    }

    @Test fun editedAfterForget_survives() {
        val edited = item("a", "后来又改过", updatedAt = 600)
        assertEquals(listOf(edited), merge(listOf(edited), emptyMap(), emptyList(), mapOf("a" to 500L)).items)
    }

    @Test fun undoForget_revivalBeatsOlderTombstone_onBothSides() {
        val a = item("a", "撤销忘掉", updatedAt = 100)
        // A:500 忘掉、700 撤销(标记 -700);B:早先同步到了 500 的忘掉标记,本机已没有 a
        val onB = merge(emptyList(), mapOf("a" to 500L), listOf(a), mapOf("a" to -700L))
        assertEquals(listOf(a), onB.items)
        assertEquals(-700L, onB.marks["a"])
        val onA = merge(listOf(a), mapOf("a" to -700L), emptyList(), mapOf("a" to 500L))
        assertEquals(listOf(a), onA.items)
        // 放回之后又忘掉:新的忘掉压过放回
        assertTrue(merge(listOf(a), mapOf("a" to -700L), emptyList(), mapOf("a" to 800L)).items.isEmpty())
    }

    @Test fun overLimit_dropsOldestUpdated_keepsOrder() {
        val local = listOf(item("a", "一", updatedAt = 300), item("b", "二", updatedAt = 100))
        val remote = listOf(item("c", "三", updatedAt = 200))
        assertEquals(listOf("a", "c"), merge(local, emptyMap(), remote, emptyMap(), limit = 2).items.map { it.id })
    }

    @Test fun marksExpireAndAreCapped() {
        val now = MemorySync.MARK_KEEP_MS + 10_000L
        val old = now - MemorySync.MARK_KEEP_MS
        val m = MemorySync.merge(emptyList(), mapOf("old" to old, "oldRevive" to -old, "fresh" to now - 1), emptyList(), emptyMap(), now)
        assertEquals(setOf("fresh"), m.marks.keys)
        val many = (1..MemorySync.MAX_MARKS + 10).associate { "t$it" to (now - it) }
        val capped = MemorySync.merge(emptyList(), many, emptyList(), emptyMap(), now).marks
        assertEquals(MemorySync.MAX_MARKS, capped.size)
        assertTrue("t1" in capped)
        assertFalse("t${MemorySync.MAX_MARKS + 10}" in capped)
    }
}
