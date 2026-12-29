package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.agent.SpeedFlags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureFlagsSpeedTest {
    @Test fun freshInstallTurnsOnDefaultsButNotReplay() {
        val f = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs()).speedFlags()
        assertTrue(f.inlineScreen && f.batchSteps && f.adaptiveVision)
        // 路线不再照着机械执行:回放默认关(只留在开发者选项里)
        assertFalse(f.replay)
        assertFalse(f.lightSteps)
    }

    @Test fun earlierUpgradeTurnsReplayOffOnce() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        // 上一版(v5)回放开着:这次升级关掉回放,别的不动
        prefs.edit().putString("speed_flags", "inlineScreen,adaptiveVision,replay,parallelTasks,structuredCompaction")
            .putBoolean("speed_defaults_applied_v2", true).putBoolean("speed_defaults_applied_v3", true)
            .putBoolean("speed_defaults_applied_v4", true).putBoolean("speed_defaults_applied_v5", true).commit()
        val flags = FeatureFlags(prefs)
        assertEquals(SpeedFlags(inlineScreen = true, adaptiveVision = true, parallelTasks = true, structuredCompaction = true, screenTrace = true, costTrace = true,
            playwayHint = true, playwayAuto = true, skeleton = true), flags.speedFlags())
        // 升级之后开发者手动打开回放就保持打开
        flags.setSpeed(flags.speedFlags().copy(replay = true))
        assertTrue(FeatureFlags(prefs).speedFlags().replay)
    }

    @Test fun withoutServerOverridesEffectiveEqualsStored() {
        val flags = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        assertEquals(flags.speedFlags(), flags.effectiveSpeed(emptyMap()))
        // 0722 的新开关内置默认全关(costTrace 0.7.2.3 起默认开,见 v8)
        val f = flags.effectiveSpeed(emptyMap())
        assertFalse(f.loopGuard || f.fastSettle || f.pageScore || f.replayBrief || f.screenSlim || f.lightSteps)
        assertTrue(f.costTrace)
        assertTrue(flags.speedManual().isEmpty())
    }

    @Test fun serverOverridesApplyToUntouchedFlags() {
        val flags = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        val f = flags.effectiveSpeed(mapOf("loopGuard" to true, "screenSlim" to true, "lightSteps" to true))
        assertTrue(f.loopGuard && f.screenSlim && f.lightSteps)
        assertFalse(f.fastSettle)
        // 下发的值不落进本机设置:撤了下发就回到默认
        assertFalse(flags.speedFlags().loopGuard)
        assertFalse(flags.effectiveSpeed(emptyMap()).loopGuard)
        // 下发也能把内置默认开着的远程项关掉;本机默认开着的非远程项(分级读屏等)不受影响
        assertTrue(flags.effectiveSpeed(mapOf("inlineScreen" to false)).inlineScreen)
    }

    @Test fun manuallySetFlagWinsOverServer() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val flags = FeatureFlags(prefs)
        // 开发者选项里手动打开又关掉 loopGuard:这一项算手动设过,下发打开也不跟
        flags.setSpeed(flags.speedFlags().copy(loopGuard = true))
        flags.setSpeed(flags.speedFlags().copy(loopGuard = false))
        assertEquals(setOf("loopGuard"), flags.speedManual())
        val f = FeatureFlags(prefs).effectiveSpeed(mapOf("loopGuard" to true, "fastSettle" to true))
        assertFalse(f.loopGuard)
        assertTrue(f.fastSettle)
        // 手动开着的,下发关也不跟
        flags.setSpeed(flags.speedFlags().copy(screenSlim = true))
        assertTrue(flags.effectiveSpeed(mapOf("screenSlim" to false)).screenSlim)
    }

    @Test fun writingSameValuesBackMarksNothingManual() {
        val flags = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        flags.setSpeed(flags.speedFlags())
        assertTrue(flags.speedManual().isEmpty())
        // 只改了并行:只有并行算手动设过
        flags.setSpeed(flags.speedFlags().copy(parallelTasks = false))
        assertEquals(setOf("parallelTasks"), flags.speedManual())
    }

    @Test fun evalFlagsPinEverythingAndRestore() {
        val flags = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        flags.setSpeed(flags.speedFlags().copy(screenSlim = true))
        val saved = flags.speedFlags()
        val savedManual = flags.speedManual()
        // 评测给的整组:没写的键就是关,下发一项也不套(对照组不会被服务端悄悄打开)
        flags.setSpeedPinned(SpeedFlags.parse("inlineScreen,fastSettle"))
        val f = flags.effectiveSpeed(mapOf("loopGuard" to true, "fastSettle" to false, "screenSlim" to true, "lightSteps" to true))
        assertEquals(SpeedFlags(inlineScreen = true, fastSettle = true), f)
        // 跑完恢复:值和手动名单都回到原样,下发重新生效
        flags.restoreSpeed(saved, savedManual)
        assertEquals(saved, flags.speedFlags())
        assertEquals(setOf("screenSlim"), flags.speedManual())
        assertTrue(flags.effectiveSpeed(mapOf("loopGuard" to true)).loopGuard)
    }

    @Test fun defaultUpgradesKeepManualList() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        // 老版本存着的设置(没有手动名单):升级默认值不把任何一项记成手动
        prefs.edit().putString("speed_flags", "inlineScreen").putBoolean("speed_defaults_applied_v2", true).commit()
        val flags = FeatureFlags(prefs)
        flags.speedFlags()
        assertTrue(flags.speedManual().isEmpty())
        assertTrue(flags.effectiveSpeed(mapOf("loopGuard" to true)).loopGuard)
    }

    @Test fun screenTraceIsOnByDefaultAndFollowsTheSameOrder() {
        val flags = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        // 内置默认开(v7);服务端下发能关;手动设过就不跟下发;评测参数最优先
        assertTrue(flags.effectiveSpeed(emptyMap()).screenTrace)
        assertTrue(flags.speedManual().isEmpty())
        assertFalse(flags.effectiveSpeed(mapOf("screenTrace" to false)).screenTrace)
        flags.setSpeed(flags.speedFlags().copy(screenTrace = false))
        flags.setSpeed(flags.speedFlags().copy(screenTrace = true))
        assertTrue(flags.effectiveSpeed(mapOf("screenTrace" to false)).screenTrace)
        flags.setSpeedPinned(SpeedFlags.parse("none"))
        assertFalse(flags.effectiveSpeed(mapOf("screenTrace" to true)).screenTrace)
        flags.setSpeedPinned(SpeedFlags.parse("screenTrace=on"))
        assertTrue(flags.effectiveSpeed(mapOf("screenTrace" to false)).screenTrace)
    }


    @Test fun existingInstallGetsScreenTraceOnOnce() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString("speed_flags", "inlineScreen").putBoolean("speed_defaults_applied_v2", true).putBoolean("speed_defaults_applied_v3", true)
            .putBoolean("speed_defaults_applied_v4", true).putBoolean("speed_defaults_applied_v5", true).putBoolean("speed_defaults_applied_v6", true).commit()
        val flags = FeatureFlags(prefs)
        assertTrue(flags.speedFlags().screenTrace)
        // 之后手动关掉就保持关
        flags.setSpeed(flags.speedFlags().copy(screenTrace = false))
        assertFalse(FeatureFlags(prefs).effectiveSpeed(mapOf("screenTrace" to true)).screenTrace)
    }

    @Test fun costTraceIsOnByDefaultAndServerCanTurnItOff() {
        // v8(小明 2026-11-23 定):正式包默认记成本分解;服务端下发 costTrace=false 可以关
        val flags = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        assertTrue(flags.speedFlags().costTrace)
        assertTrue(flags.effectiveSpeed(emptyMap()).costTrace)
        assertFalse(flags.effectiveSpeed(mapOf("costTrace" to false)).costTrace)
    }

    @Test fun assistFlagsAreOnByDefaultAndServerCanTurnEachOff() {
        // v9(用户 2026-11-23 定):四步法路书提示、引擎照着点、骨架默认开;服务端能各自下发 false 关掉
        val flags = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        val f = flags.effectiveSpeed(emptyMap())
        assertTrue(f.playwayHint && f.playwayAuto && f.skeleton)
        val off = flags.effectiveSpeed(mapOf("playwayHint" to false, "playwayAuto" to false, "skeleton" to false))
        assertFalse(off.playwayHint || off.playwayAuto || off.skeleton)
        assertTrue(flags.effectiveSpeed(mapOf("playwayAuto" to false)).playwayHint)
        // 已经做过 v8 的老安装升级一次;之后手动关掉就保持关
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString("speed_flags", "costTrace").apply {
            (2..8).forEach { putBoolean("speed_defaults_applied_v$it", true) }
        }.commit()
        val old = FeatureFlags(prefs)
        assertTrue(old.speedFlags().playwayHint)
        old.setSpeed(old.speedFlags().copy(playwayAuto = false))
        assertFalse(FeatureFlags(prefs).effectiveSpeed(mapOf("playwayAuto" to true)).playwayAuto)
    }
}
