package ai.xianhuang.agent.ui.components

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.ui.DrawerMemberTagLook
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MemberTierIconTest {
    private val future = System.currentTimeMillis() + 86_400_000L
    private fun points(tier: String?, until: Long? = future) =
        HuangerPoints(1000.0, 0.0, 1000.0, memberUntil = until, memberTier = tier)

    @Test fun wireTiersMapToTheirIcons() {
        assertEquals(MemberTier.Lite, MemberTier.of(points("lite")))
        assertEquals(MemberTier.Plus, MemberTier.of(points("plus")))
        assertEquals(MemberTier.Premium, MemberTier.of(points("premium")))
        assertEquals(R.drawable.ic_member_tier1 to R.drawable.ic_member_tier1_small, MemberTier.Lite.full to MemberTier.Lite.small)
        assertEquals(R.drawable.ic_member_tier2 to R.drawable.ic_member_tier2_small, MemberTier.Plus.full to MemberTier.Plus.small)
        assertEquals(R.drawable.ic_member_tier3 to R.drawable.ic_member_tier3_small, MemberTier.Premium.full to MemberTier.Premium.small)
    }

    @Test fun nonMembersAndUnknownTiersHaveNoIcon() {
        assertNull(MemberTier.of(null))
        assertNull("普通用户", MemberTier.of(points(null, until = null)))
        assertNull("会员已过期", MemberTier.of(points("premium", until = System.currentTimeMillis() - 1)))
        assertNull("老后端没给档位(「高级会员」)保持原样", MemberTier.of(points(null)))
        assertNull("不认识的档位", MemberTier.of(points("ultra")))
        assertNull("档位名大小写不同也不认", MemberTier.fromWire("Premium"))
    }

    @Test fun sizeThresholdPicksSimplifiedBelow32dp() {
        for (t in MemberTier.entries) {
            assertEquals(t.small, t.icon(20.dp))
            assertEquals(t.small, t.icon(31.9.dp))
            assertEquals(t.full, t.icon(32.dp))
            assertEquals(t.full, t.icon(44.dp))
            assertNotEquals(t.full, t.small)
        }
        assertEquals(MemberTier.Lite.full, MemberTier.Lite.icon(MemberIconSize.Row))
        assertEquals(MemberTier.Lite.small, MemberTier.Lite.icon(MemberIconSize.Tag))
    }

    @Test fun premiumTagHasBorderOnlyInDark() {
        assertNotNull(DrawerMemberTagLook.of(MemberTier.Premium, dark = true).border)
        assertNull(DrawerMemberTagLook.of(MemberTier.Premium, dark = false).border)
        for (t in MemberTier.entries) assertNotEquals(DrawerMemberTagLook.of(t, false), DrawerMemberTagLook.of(t, true))
    }
}
