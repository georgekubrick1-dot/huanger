package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.cardui.SceneGroup
import ai.xianhuang.agent.account.cardui.SceneItem
import ai.xianhuang.agent.account.cardui.SceneList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 路书广场 / 我的路书共用的场景条(0.7.2.x):固定显示服务端清单里的全部场景,取不到清单就不显示。 */
class RouteSceneBarTest {
    private val list = SceneList(1, listOf(
        SceneGroup("travel", "出行", listOf(SceneItem("ride_hailing", "打车", 3), SceneItem("train", "火车高铁", 0))),
        SceneGroup("food", "吃喝", listOf(SceneItem("food_delivery", "外卖", 0), SceneItem("grocery", "买菜生鲜", 5))),
    ))

    /** 0 张卡的场景也在条上,顺序就是服务端清单的顺序。 */
    @Test fun zeroCountScenesStayInServerOrder() {
        assertEquals(listOf("ride_hailing", "train", "food_delivery", "grocery"), RouteCardCopy.sceneChips(list)?.map { it.code })
        assertEquals(listOf("打车", "火车高铁", "外卖", "买菜生鲜"), RouteCardCopy.sceneChips(list)?.map { it.name })
    }

    /** 没登录、网络失败(清单为 null)或清单是空的:不显示场景条,也不拿写死的场景顶上。 */
    @Test fun noListHidesBar() {
        assertNull(RouteCardCopy.sceneChips(null))
        assertNull(RouteCardCopy.sceneChips(SceneList()))
    }
}
