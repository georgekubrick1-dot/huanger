package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedFlagsTest {
    @Test fun parseNoneIsOff() {
        assertEquals(SpeedFlags.OFF, SpeedFlags.parse("none"))
        assertEquals(SpeedFlags.OFF, SpeedFlags.parse(""))
        assertEquals("none", SpeedFlags.OFF.describe())
    }

    @Test fun parseRoundTripsDescribe() {
        val f = SpeedFlags.parse("replay=on,inlineScreen=on,batchSteps=off")
        assertEquals(SpeedFlags(inlineScreen = true, replay = true), f)
        assertEquals("inlineScreen,replay", f.describe())
        assertEquals(f, SpeedFlags.parse(f.describe()))
        val all = SpeedFlags(true, true, true, true, true, true, true)
        assertEquals(all, SpeedFlags.parse(all.describe()))
        assertEquals(SpeedFlags(adaptiveVision = true), SpeedFlags.parse("adaptiveVision"))
    }

    @Test fun unknownKeyRejected() {
        assertThrows(IllegalArgumentException::class.java) { SpeedFlags.parse("warpSpeed=on") }
        assertThrows(IllegalArgumentException::class.java) { SpeedFlags.parse("replay=maybe") }
    }

    @Test fun retiredKeyIgnored() {
        // 阶梯式裁剪已转正,存着的旧设置照样读得出其余开关
        assertEquals(SpeedFlags(replay = true), SpeedFlags.parse("cacheFriendlyPrune,replay"))
    }

    @Test fun everyKeyRoundTripsOnAndOff() {
        // 每个开关单独打开都读得回来、别的不受影响;全关就是 OFF(关 = 基线)
        for (key in SpeedFlags.KEYS) {
            val one = SpeedFlags.parse("$key=on")
            assertEquals(key, one.describe())
            assertEquals(mapOf(key to true), one.toMap().filterValues { it })
            assertEquals(SpeedFlags.OFF, SpeedFlags.parse("$key=off"))
        }
        assertTrue(SpeedFlags.REMOTE.all { it in SpeedFlags.KEYS })
    }

    @Test fun noOverridesLeavesFlagsAlone() {
        val f = SpeedFlags(inlineScreen = true, loopGuard = true)
        assertEquals(f, f.withOverrides(emptyMap()))
        assertEquals(f, f.withOverrides(emptyMap(), manual = setOf("loopGuard")))
    }

    @Test fun overridesTurnRemoteFlagsOnAndOff() {
        val f = SpeedFlags(inlineScreen = true, screenSlim = true)
        val got = f.withOverrides(mapOf("loopGuard" to true, "fastSettle" to true, "lightSteps" to true, "screenSlim" to false))
        assertEquals(SpeedFlags(inlineScreen = true, loopGuard = true, fastSettle = true, lightSteps = true), got)
    }

    @Test fun manualKeysAreNotOverridden() {
        // 本机手动关着的不被下发打开,手动开着的不被下发关掉;没动过的照下发
        val f = SpeedFlags(screenSlim = true)
        val got = f.withOverrides(mapOf("loopGuard" to true, "screenSlim" to false, "costTrace" to true), manual = setOf("loopGuard", "screenSlim"))
        assertEquals(SpeedFlags(screenSlim = true, costTrace = true), got)
    }

    @Test fun overridesCannotTouchLocalOnlyOrUnknownFlags() {
        // 直达链接、回放、并行这些只认本机设置;不认识的键略过不报错(服务端先加了名字、App 还没跟上)
        val f = SpeedFlags(parallelTasks = true)
        val got = f.withOverrides(mapOf("deepLinks" to true, "replay" to true, "parallelTasks" to false, "notYetKnown" to true, "warp" to true))
        assertEquals(f, got)
    }

    @Test fun engineReadIsOffByDefaultAndCanBeDispatched() {
        assertFalse(SpeedFlags.OFF.engineRead)
        assertTrue("engineRead" in SpeedFlags.KEYS && "engineRead" in SpeedFlags.REMOTE)
        assertTrue(SpeedFlags.parse("engineRead=on").engineRead)
        assertEquals("engineRead", SpeedFlags(engineRead = true).describe())
        // 下发能开;本机手动设过的不跟
        assertTrue(SpeedFlags.OFF.withOverrides(mapOf("engineRead" to true)).engineRead)
        assertFalse(SpeedFlags.OFF.withOverrides(mapOf("engineRead" to true), manual = setOf("engineRead")).engineRead)
    }

    @Test fun assistFlagsCanBeTurnedOffRemotely() {
        assertTrue(listOf("playwayHint", "playwayAuto", "skeleton").all { it in SpeedFlags.REMOTE })
        val on = SpeedFlags(playwayHint = true, playwayAuto = true, skeleton = true)
        assertFalse(on.withOverrides(mapOf("skeleton" to false)).skeleton)
        assertTrue(on.withOverrides(mapOf("skeleton" to false), manual = setOf("skeleton")).skeleton)
    }

    @Test fun legacyRouteAliasesMapToPlaywayFlags() {
        assertEquals(SpeedFlags(playwayHint = true, playwayAuto = true), SpeedFlags.parse("routeHint,routeAuto=on"))
        assertEquals(SpeedFlags(playwayHint = true), SpeedFlags.parse("routeHint=on,routeAuto=off"))
        assertEquals(SpeedFlags.OFF, SpeedFlags.parse("routeHint=off"))
        // 服务端下发兼容旧键名,同表并存时新名优先,manual 里写旧名也认
        assertEquals(SpeedFlags(playwayHint = true, playwayAuto = true), SpeedFlags.OFF.withOverrides(mapOf("routeHint" to true, "routeAuto" to true)))
        assertEquals(SpeedFlags(playwayHint = false), SpeedFlags.OFF.withOverrides(mapOf("routeHint" to true, "playwayHint" to false)))
        assertFalse(SpeedFlags.OFF.withOverrides(mapOf("playwayHint" to true), manual = setOf("routeHint")).playwayHint)
        assertFalse(SpeedFlags.OFF.withOverrides(mapOf("routeAuto" to true), manual = setOf("playwayAuto")).playwayAuto)
    }

    @Suppress("DEPRECATION")
    @Test fun deprecatedDisprovenFlagsAreDefaultOffAndPinnedOffByHelper() {
        assertEquals(
            setOf("lightSteps", "screenSlim", "loopGuard", "fastSettle", "pageScore", "replayBrief", "engineRead"),
            SpeedFlags.DEPRECATED_OFF,
        )
        assertTrue(SpeedFlags.DEPRECATED_OFF.none { it in SpeedFlags.ACTIVE_REMOTE })
        assertTrue(listOf("costTrace", "screenTrace", "playwayHint", "playwayAuto", "skeleton").all { it in SpeedFlags.ACTIVE_REMOTE })
        val dirty = SpeedFlags(
            inlineScreen = true, lightSteps = true, screenSlim = true, loopGuard = true,
            fastSettle = true, pageScore = true, replayBrief = true, engineRead = true, playwayHint = true,
        )
        assertEquals(SpeedFlags(inlineScreen = true, playwayHint = true), dirty.withoutDeprecated())
    }
}
