package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.trigger.ConditionNotify
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTriggerStoreTest {
    // #501:sidecar 或主文件写到一半失败,内存和磁盘都还是上一版;去掉障碍后能正常改
    @Test fun failedSidecarWriteKeepsPreviousScheduleInMemoryAndOnDisk() {
        assertInterruptedEditKeepsPreviousSchedule("triggers.json.conditions.tmp")
    }

    @Test fun failedPrimaryWriteKeepsPreviousScheduleInMemoryAndOnDisk() {
        assertInterruptedEditKeepsPreviousSchedule("triggers.json.tmp")
    }

    @Test fun failedGroupSidecarWriteKeepsPreviousScheduleInMemoryAndOnDisk() {
        val dir = Files.createTempDirectory("trigger-interrupted-group").toFile()
        val file = File(dir, "triggers.json")
        val store = FileTriggerStore(file)
        val plan = TriggerDefinition("delivery:o1#check", "thread", "查单", 1_000, group = "delivery:o1")
        store.upsert(plan)
        val blocker = File(dir, "triggers.json.groups.tmp")
        assertTrue(blocker.mkdir())
        assertThrows(IOException::class.java) { store.upsert(plan.copy(goal = "改过")) }
        assertEquals(plan, store.get(plan.id))
        assertEquals(plan, FileTriggerStore(file).get(plan.id))
        assertTrue(blocker.delete())
    }

    private fun assertInterruptedEditKeepsPreviousSchedule(blockedWrite: String) {
        val dir = Files.createTempDirectory("trigger-interrupted-edit").toFile()
        val file = File(dir, "triggers.json")
        val original = TriggerDefinition("multi", "thread", "remind", 1_000,
            calendarTime = "08:00", calendarZone = "UTC", calendarTimes = listOf("08:00", "12:30"))
        val edited = original.copy(nextAtMs = 2_000, calendarTimes = listOf("08:00", "20:00"))
        val store = FileTriggerStore(file)
        store.upsert(original)
        val blocker = File(dir, blockedWrite)
        assertTrue(blocker.mkdir())

        assertThrows(IOException::class.java) { store.edit(edited) }
        assertEquals(original, FileTriggerStore(file).get(original.id))
        assertEquals(original, store.get(original.id))

        assertTrue(blocker.delete())
        assertTrue(store.edit(edited))
        assertEquals(edited, FileTriggerStore(file).get(original.id))
    }

    // #501:新 sidecar 已写好、主文件还没换时进程被杀:旧主文件配上 sidecar 里的上一版,多钟点不退回成单个
    @Test fun crashBetweenSidecarAndPrimaryReadsThePreviousVersion() {
        val dir = Files.createTempDirectory("trigger-crash").toFile()
        val file = File(dir, "triggers.json")
        val original = TriggerDefinition("multi", "thread", "remind", 1_000,
            calendarTime = "08:00", calendarZone = "UTC", calendarTimes = listOf("08:00", "12:30"))
        FileTriggerStore(file).upsert(original)
        val oldPrimary = file.readBytes()
        val edited = original.copy(nextAtMs = 2_000, calendarTime = "09:00", calendarTimes = listOf("09:00", "21:00"))
        FileTriggerStore(file).upsert(edited)
        // 模拟:sidecar 已是新版,主文件还停在旧版
        file.writeBytes(oldPrimary)
        assertEquals(original, FileTriggerStore(file).get(original.id))
    }

    @Test fun changingOnlyAnAdditionalClockCommitsWithIdenticalPrimaryContents() {
        val file = Files.createTempDirectory("trigger-times").resolve("triggers.json").toFile()
        val store = FileTriggerStore(file)
        val original = TriggerDefinition("multi", "thread", "remind", 1_000,
            calendarTime = "08:00", calendarZone = "UTC", calendarTimes = listOf("08:00", "12:30"))
        store.upsert(original)
        val primary = file.readText()
        val edited = original.copy(calendarTimes = listOf("08:00", "20:00"))

        assertTrue(store.edit(edited))
        assertEquals(primary, file.readText())
        assertEquals(edited, FileTriggerStore(file).get(original.id))
    }

    /** 0.6.14:建计划的那一轮(originRun)只进 sidecar,主文件仍是旧版 schema;外卖跟进的组计划连同它一起存。 */
    @Test fun originRunSurvivesReopenWithoutChangingLegacySchema() {
        val file = Files.createTempDirectory("trigger-origin").resolve("triggers.json").toFile()
        val store = FileTriggerStore(file)
        store.upsert(TriggerDefinition("once", "thread", "复查", 1_000L, originRun = "k-order"))
        store.upsert(TriggerDefinition("delivery:me.ele:1#check", "thread", "look", 2_000L, conditionGoal = "check",
            group = "delivery:me.ele:1", originRun = "k-order"))
        store.upsert(TriggerDefinition("plain", "thread", "旧计划", 3_000L))
        val restored = FileTriggerStore(file)
        assertEquals("k-order", restored.get("once")!!.originRun)
        assertEquals("k-order", restored.get("delivery:me.ele:1#check")!!.originRun)
        assertEquals(null, restored.get("plain")!!.originRun)
        assertEquals(false, file.readText().contains("originRun"))
    }

    /** 0.7.2.1 chat-focus:重复计划也记下建它的那一轮(sourceRun),只进 sidecar,重开后还在。 */
    @Test fun sourceRunSurvivesReopenWithoutChangingLegacySchema() {
        val file = Files.createTempDirectory("trigger-source").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("daily", "thread", "提醒交物业费", 1_000L, 86_400_000L, sourceRun = "k-create"))
        assertEquals("k-create", FileTriggerStore(file).get("daily")!!.sourceRun)
        assertEquals(false, file.readText().contains("sourceRun"))
    }

    // 多钟点(上游 PR #479):完整列表存在扩展状态里,主文件仍是旧版 schema 的首个钟点
    @Test fun multipleClocksSurviveClaimsAndReopenWithoutChangingLegacySchema() {
        val file = Files.createTempDirectory("trigger-times").resolve("triggers.json").toFile()
        val now = java.time.Instant.parse("2026-11-10T00:00:00Z").toEpochMilli()
        val store = FileTriggerStore(file)
        store.upsert(TriggerDefinition("multi", "thread", "remind", now, reminderText = "break",
            calendarTime = "08:00", calendarZone = "Asia/Shanghai", calendarTimes = listOf("08:00", "12:30", "20:00")))
        store.claimDue(now)
        val restored = FileTriggerStore(file)
        assertEquals(listOf("08:00", "12:30", "20:00"), restored.get("multi")!!.calendarClocks())
        assertEquals(java.time.Instant.parse("2026-11-10T04:30:00Z").toEpochMilli(), restored.get("multi")!!.nextAtMs)
        assertEquals(1, restored.windows().size)
        assertEquals(false, file.readText().contains("calendarTimes"))
        assertEquals("08:00", Json.decodeFromString<TriggerSnapshot>(file.readText()).triggers.single().calendarTime)
    }

    @Test fun invalidOrStaleClockExtensionFallsBackToTheLegacyClock() {
        val file = Files.createTempDirectory("trigger-times").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("multi", "thread", "check", 1000,
            calendarTime = "08:00", calendarZone = "UTC", calendarTimes = listOf("08:00", "20:00")))
        val sidecar = File(file.parentFile, file.name + ".conditions")
        sidecar.writeText("""{"states":{"multi":{"calendarTimes":["08:00","bad"]}}}""")
        assertEquals(listOf("08:00"), FileTriggerStore(file).get("multi")!!.calendarClocks())
        assertEquals(false, File(file.parentFile, file.name + ".corrupt").exists())
        // 旧版把首个钟点改了(扩展状态对不上):按主文件走
        sidecar.writeText("""{"states":{"multi":{"calendarTimes":["09:00","20:00"]}}}""")
        assertEquals(listOf("08:00"), FileTriggerStore(file).get("multi")!!.calendarClocks())
    }

    @Test fun claimAndLedgerSurviveStoreReopen() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        val first = FileTriggerStore(file)
        first.upsert(TriggerDefinition("hourly", "thread", "check", 1_000, 1_000))
        first.claimDue(3_100)
        val restored = FileTriggerStore(file)
        assertEquals(4_000L, restored.get("hourly")!!.nextAtMs)
        assertEquals(2L, restored.windows().single().missedIntervals)
        assertEquals(TriggerWindowState.Claimed, restored.windows().single().state)
        assertEquals(emptyList<Any>(), restored.claimDue(3_100))
    }

    @Test fun reminderAndCalendarSettingsSurviveStoreReopen() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("daily", "thread", "remind", 1_000,
            reminderText = "该喝水了", calendarTime = "09:00", calendarZone = "Asia/Shanghai",
            calendarDays = listOf(1, 5)))
        val restored = FileTriggerStore(file).get("daily")!!
        assertEquals("该喝水了", restored.reminderText)
        assertEquals("09:00", restored.calendarTime)
        assertEquals(listOf(1, 5), restored.calendarDays)
    }

    @Test fun conditionStateSurvivesStoreReopen() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("price", "thread", "告诉我", 1_000, conditionGoal = "降价超过 50",
            notifyWhen = ConditionNotify.EachTimeMet, cooldownMs = 60_000, lastValue = "¥680",
            baselineValue = "¥700", baselineAtMs = 10, lastFiredAtMs = 10))
        val restored = FileTriggerStore(file).get("price")!!
        assertEquals(ConditionNotify.EachTimeMet, restored.notifyWhen)
        assertEquals(60_000L, restored.cooldownMs)
        assertEquals("¥680", restored.lastValue)
        assertEquals("¥700", restored.baselineValue)
        assertEquals(10L, restored.baselineAtMs)
        assertEquals(10L, restored.lastFiredAtMs)
    }

    // 升级前存下的计划文件没有新字段:照常读,按默认值算
    @Test fun planFileFromBeforeConditionStateStillLoads() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        file.writeText("""{"triggers":[{"id":"old","threadId":"thread","goal":"告诉我","nextAtMs":1000,"conditionGoal":"下雨","lastConditionMet":true}],"windows":[]}""")
        val restored = FileTriggerStore(file).get("old")!!
        assertEquals(true, restored.lastConditionMet)
        assertEquals(ConditionNotify.BecomesMet, restored.notifyWhen)
        assertEquals(null, restored.baselineValue)
        assertEquals(false, File(file.parentFile, file.name + ".corrupt").exists())
    }

    @Test fun oldReaderCanStillReadEveryPlanAfterConditionStateIsSaved() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        val store = FileTriggerStore(file)
        store.upsert(TriggerDefinition("fixed", "thread", "提醒", 1_000, reminderText = "喝水"))
        store.upsert(TriggerDefinition("price", "thread", "告诉我", 2_000, conditionGoal = "降价",
            notifyWhen = ConditionNotify.EachTimeMet, cooldownMs = 60_000, baselineValue = "¥700"))

        // 用旧版同样的严格解码读取主文件；扩展字段必须只在 sidecar 中，不能让旧版清空全部计划。
        val oldSchema = Json.decodeFromString<TriggerSnapshot>(file.readText())
        assertEquals(setOf("fixed", "price"), oldSchema.triggers.map { it.id }.toSet())
        assertEquals(false, file.readText().contains("baselineValue"))
        assertEquals(ConditionNotify.EachTimeMet, FileTriggerStore(file).get("price")!!.notifyWhen)
    }

    @Test fun damagedConditionSidecarDoesNotDamageMainPlans() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("fixed", "thread", "提醒", 1_000, reminderText = "喝水"))
        val sidecar = File(file.parentFile, file.name + ".conditions")
        sidecar.writeText("not json")

        val restored = FileTriggerStore(file)
        assertEquals("fixed", restored.all().single().id)
        assertEquals(true, File(file.parentFile, sidecar.name + ".corrupt").isFile)
        assertEquals(false, File(file.parentFile, file.name + ".corrupt").exists())
    }

    // 带组名的计划(外卖跟进)整条只进 .groups sidecar:旧版严格解码主文件不出错,也看不到、不会去跑这几条
    @Test fun groupedPlansSurviveReopenButStayOutOfMainFile() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        val store = FileTriggerStore(file)
        store.upsert(TriggerDefinition("water", "thread", "提醒", 1_000, reminderText = "喝水"))
        store.upsert(TriggerDefinition("delivery:o1#check", "thread", "查单", 2_000, conditionGoal = "送到了",
            notifyWhen = ConditionNotify.EachTimeMet, lastValue = "骑手 2 公里", group = "delivery:o1"))
        store.upsert(TriggerDefinition("delivery:o1#feedback", "thread", "问反馈", 3_000, group = "delivery:o1"))
        store.claimDue(2_500)

        assertEquals(false, file.readText().contains("\"group\""))
        val oldSchema = Json.decodeFromString<TriggerSnapshot>(file.readText())
        assertEquals(listOf("water"), oldSchema.triggers.map { it.id })
        // 旧版读到这些计划的账本条目也不出错(认不出的计划只做标记)
        assertEquals(true, oldSchema.windows.any { it.triggerId == "delivery:o1#check" })

        val restored = FileTriggerStore(file)
        val check = restored.get("delivery:o1#check")!!
        assertEquals("delivery:o1", check.group)
        assertEquals("送到了", check.conditionGoal)
        assertEquals(ConditionNotify.EachTimeMet, check.notifyWhen)
        assertEquals("骑手 2 公里", check.lastValue)
        assertEquals(null, restored.get("water")!!.group)
        assertEquals(3, restored.all().size)
    }

    // 降级到旧版又升回来:旧版只重写了主文件,sidecar 里的跟进还在
    @Test fun groupedPlansComeBackAfterOldVersionRewritesMainFile() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        FileTriggerStore(file).apply {
            upsert(TriggerDefinition("water", "thread", "提醒", 1_000, reminderText = "喝水"))
            upsert(TriggerDefinition("delivery:o1#feedback", "thread", "问反馈", 3_000, group = "delivery:o1"))
        }
        val old = Json.decodeFromString<TriggerSnapshot>(file.readText())
        file.writeText(Json.encodeToString(TriggerSnapshot.serializer(), old.copy(triggers = old.triggers + TriggerDefinition("new", "t", "旧版建的", 5_000))))
        val restored = FileTriggerStore(file)
        assertEquals(setOf("water", "new", "delivery:o1#feedback"), restored.all().map { it.id }.toSet())
    }

    @Test fun removeGroupAndPrefixDropPlansLedgerAndSidecarEntries() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        val store = FileTriggerStore(file)
        store.upsert(TriggerDefinition("water", "thread", "提醒", 1_000, reminderText = "喝水"))
        listOf("o1", "o2").forEach { o ->
            store.upsert(TriggerDefinition("delivery:$o#check", "thread", "查单", 1_000, group = "delivery:$o"))
            store.upsert(TriggerDefinition("delivery:$o#feedback", "thread", "问反馈", 5_000, group = "delivery:$o"))
        }
        store.claimDue(1_500)

        assertEquals(2, store.removeGroup("delivery:o1"))
        assertEquals(0, store.removeGroup("delivery:o1"))
        val reopened = FileTriggerStore(file)
        assertEquals(setOf("water", "delivery:o2#check", "delivery:o2#feedback"), reopened.all().map { it.id }.toSet())
        assertEquals(true, reopened.windows().none { it.triggerId.startsWith("delivery:o1") })

        assertEquals(2, reopened.removeGroupPrefix("delivery:"))
        assertEquals(0, reopened.removeGroupPrefix(""))
        val last = FileTriggerStore(file)
        assertEquals(listOf("water"), last.all().map { it.id })
        assertEquals(false, File(file.parentFile, file.name + ".groups").readText().contains("delivery"))
    }

    // sidecar 坏了只丢跟进,主计划不受影响
    @Test fun damagedGroupSidecarOnlyLosesGroupedPlans() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        FileTriggerStore(file).apply {
            upsert(TriggerDefinition("water", "thread", "提醒", 1_000, reminderText = "喝水"))
            upsert(TriggerDefinition("delivery:o1#check", "thread", "查单", 1_000, group = "delivery:o1"))
        }
        File(file.parentFile, file.name + ".groups").writeText("not json")
        val restored = FileTriggerStore(file)
        assertEquals(listOf("water"), restored.all().map { it.id })
        assertEquals(true, File(file.parentFile, file.name + ".groups.corrupt").isFile)
        assertEquals(false, File(file.parentFile, file.name + ".corrupt").exists())
    }

    // 本提交前的开发包把 group 写进了主文件:新版照样读得出来
    @Test fun groupWrittenIntoMainFileByEarlierBuildStillLoads() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        file.writeText("""{"triggers":[{"id":"d#check","threadId":"t","goal":"查单","nextAtMs":1000,"group":"delivery:d"}],"windows":[]}""")
        assertEquals("delivery:d", FileTriggerStore(file).get("d#check")!!.group)
    }
}
