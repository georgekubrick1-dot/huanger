package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 一块可滚动区是不是只能左右滚;数据来自农场记录和真机控件树。挑哪一块见 core 的 ScrollSpanTest。 */
class ScrollPickTest {
    @Test fun stripsAndPagersAreSideways() {
        // vivo-ume-5 航旅纵横的日期条、红米闲鱼首页的翻页容器、闲鱼筛选条(一行十一列)
        assertTrue(ScrollPick.sideways("android.widget.HorizontalScrollView", upDown = false, leftRight = false, rows = null, columns = null))
        assertTrue(ScrollPick.sideways("androidx.viewpager.widget.ViewPager", upDown = false, leftRight = false, rows = null, columns = null))
        assertTrue(ScrollPick.sideways("androidx.recyclerview.widget.RecyclerView", upDown = false, leftRight = false, rows = 1, columns = 11))
        assertTrue(ScrollPick.sideways("android.view.View", upDown = false, leftRight = true, rows = null, columns = null))
    }

    @Test fun listsAndMapsAreNot() {
        assertFalse(ScrollPick.sideways("androidx.recyclerview.widget.RecyclerView", upDown = false, leftRight = false, rows = 40, columns = 1))
        assertFalse(ScrollPick.sideways("androidx.recyclerview.widget.RecyclerView", upDown = false, leftRight = false, rows = 1, columns = 1))
        assertFalse(ScrollPick.sideways("android.view.View", upDown = true, leftRight = true, rows = null, columns = null))
        assertFalse(ScrollPick.sideways("android.widget.ScrollView", upDown = false, leftRight = false, rows = null, columns = null))
    }
}
