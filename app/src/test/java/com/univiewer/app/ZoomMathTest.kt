package com.univiewer.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.univiewer.app.ui.DOUBLE_TAP_ZOOM
import com.univiewer.app.ui.ZoomViewport
import com.univiewer.app.ui.clamped
import com.univiewer.app.ui.fitWidthContentSize
import com.univiewer.app.ui.pdfRenderQuality
import com.univiewer.app.ui.toggleDoubleTap
import com.univiewer.app.ui.transform
import com.univiewer.app.ui.zoomTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 缩放视口的纯数学部分（PDF / 幻灯片全屏 / 图片全屏共用）：
 * 焦点缩放、边界夹紧、双击切换、按钮缩放、按缩放选清晰度档位。全部是纯函数，直接在 JVM 上断言。
 */
class ZoomMathTest {

    private val content = Size(400f, 800f)
    private val viewport = Size(400f, 600f)

    private fun assertNear(expected: Float, actual: Float, eps: Float = 0.01f, label: String = "") {
        assertEquals(label, expected, actual, eps)
    }

    @Test
    fun clampCentersSmallContentAndBoundsLargeContent() {
        // 内容比视口小：居中
        val (cx, cy) = com.univiewer.app.ui.clampZoomOffset(50f, 50f, 1f, Size(100f, 200f), Size(400f, 600f))
        assertNear(150f, cx, label = "水平居中")
        assertNear(200f, cy, label = "垂直居中")

        // 内容比视口大：不允许拖出空白（offset 只能落在 [viewport - content*zoom, 0]）
        val (ax, ay) = com.univiewer.app.ui.clampZoomOffset(100f, 100f, 2f, content, viewport)
        assertNear(0f, ax, label = "放大后右移越界回弹到 0")
        assertNear(0f, ay, label = "放大后下移越界回弹到 0")
        val (bx, by) = com.univiewer.app.ui.clampZoomOffset(-5000f, -5000f, 2f, content, viewport)
        assertNear(-400f, bx, label = "左边界 = 视口 - 内容宽")
        assertNear(-1000f, by, label = "上边界 = 视口 - 内容高")
    }

    @Test
    fun pinchZoomKeepsPointUnderFingersStill() {
        // 双指中心 (200,300) 放大 2 倍：该点下方的页面内容应仍在 (200,300)
        val next = ZoomViewport().transform(Offset(200f, 300f), Offset.Zero, 2f, content, viewport)
        assertNear(2f, next.zoom)
        assertNear(-200f, next.offsetX)
        assertNear(-300f, next.offsetY)
        // 验证：内容坐标 = (screen - offset) / zoom，放大前后相同
        val beforeContentX = (200f - 0f) / 1f
        val afterContentX = (200f - next.offsetX) / next.zoom
        assertNear(beforeContentX, afterContentX)
        val beforeContentY = (300f - 0f) / 1f
        val afterContentY = (300f - next.offsetY) / next.zoom
        assertNear(beforeContentY, afterContentY)
    }

    @Test
    fun pinchBelowOneClampsToFitAndRecenters() {
        val zoomed = ZoomViewport(2f, -300f, -500f)
        val next = zoomed.transform(Offset(100f, 100f), Offset.Zero, 0.1f, content, viewport)
        assertNear(1f, next.zoom, label = "不允许缩到比适应视口更小")
        // 回到 1x 后内容宽 = 视口宽 → 水平居中为 0；高度 800 > 600 → 夹在 [-200, 0]
        assertNear(0f, next.offsetX)
        assertTrue(next.offsetY in -200f..0f)
        assertFalse(next.isZoomed)
    }

    @Test
    fun pinchCannotExceedMaxZoom() {
        val next = ZoomViewport(6f, -100f, -100f).transform(Offset(10f, 10f), Offset.Zero, 5f, content, viewport, maxZoom = 8f)
        assertNear(8f, next.zoom)
    }

    @Test
    fun panIsBoundedToContent() {
        // 放大 2 倍后单指拖动 1000px：最多拖到内容边缘，不会把页面拖出屏幕
        val next = ZoomViewport(2f, -100f, -100f).transform(Offset(0f, 0f), Offset(1000f, 1000f), 1f, content, viewport)
        assertNear(0f, next.offsetX)
        assertNear(0f, next.offsetY)
    }

    @Test
    fun doubleTapZoomsAtTapPointAndSecondTapResets() {
        val next = ZoomViewport().toggleDoubleTap(Offset(100f, 100f), DOUBLE_TAP_ZOOM, content, viewport)
        assertNear(2.5f, next.zoom)
        assertTrue(next.isZoomed)
        // 双击点下的内容不动：newOffset = 0 + 100 × (1 − 2.5) = -150（x、y 相同）
        assertNear(-150f, next.offsetX)
        assertNear(-150f, next.offsetY)
        assertNear((100f - 0f) / 1f, (100f - next.offsetX) / next.zoom, label = "双击点下的内容仍在原处")
        // 再双击：回到适应视口（宽贴满、高度溢出时顶边对齐）
        val reset = next.toggleDoubleTap(Offset(10f, 10f), DOUBLE_TAP_ZOOM, content, viewport)
        assertNear(1f, reset.zoom)
        assertNear(0f, reset.offsetX)
        assertNear(0f, reset.offsetY)
    }

    @Test
    fun zoomButtonsScaleAroundViewportCenter() {
        val up = ZoomViewport().zoomTo(1.5f, content, viewport)
        assertNear(1.5f, up.zoom)
        // 视口中心 (200,300) 不动：x = 200 × (1 − 1.5) = -100，y = 300 × (1 − 1.5) = -150
        assertNear(-100f, up.offsetX)
        assertNear(-150f, up.offsetY)
        // 视口中心下的内容点在缩放前后一致
        assertNear((200f - 0f) / 1f, (200f - up.offsetX) / up.zoom)
        assertNear((300f - 0f) / 1f, (300f - up.offsetY) / up.zoom)
        // 再缩回 100%
        val down = up.zoomTo(1f, content, viewport)
        assertNear(1f, down.zoom)
        assertNear(0f, down.offsetX)
        // 缩到 1 以下被夹住
        val floor = down.zoomTo(0.2f, content, viewport)
        assertNear(1f, floor.zoom)
    }

    @Test
    fun pdfQualityStepsUpWithZoom() {
        assertEquals(1f, pdfRenderQuality(1f), 0f)
        assertEquals(1f, pdfRenderQuality(1.2f), 0f)
        assertEquals(1.5f, pdfRenderQuality(1.5f), 0f)
        assertEquals(2.2f, pdfRenderQuality(2.5f), 0f)
        assertEquals(3f, pdfRenderQuality(4f), 0f)
        assertEquals(3f, pdfRenderQuality(8f), 0f)
    }

    @Test
    fun fitWidthAlwaysFillsViewportWidth() {
        // 竖屏手机：视口 1080×1900，A4 比例 → 铺满宽度，高度按比例
        val portrait = fitWidthContentSize(Size(1080f, 1900f), 0.707f)
        assertNear(1080f, portrait.width, label = "宽 = 视口宽")
        assertNear(1527.58f, portrait.height, eps = 0.2f, label = "高 = 宽 ÷ 比例")

        // 横屏：视口 1900×1080，页面比视口高也照样铺满宽度（上下拖动阅读），不会缩成屏幕中间一小条
        val landscape = fitWidthContentSize(Size(1900f, 1080f), 0.707f)
        assertNear(1900f, landscape.width)
        assertTrue(landscape.height > 1080f)

        // 异常比例返回零尺寸，由调用方继续显示加载占位
        assertEquals(Size.Zero, fitWidthContentSize(Size(100f, 100f), 0f))
    }

    @Test
    fun clampedKeepsZoomWithinLimits() {
        val c = ZoomViewport(99f, -10f, -10f).clamped(content, viewport)
        assertNear(8f, c.zoom)
        val z = ZoomViewport(0.1f, 0f, 0f).clamped(content, viewport)
        assertNear(1f, z.zoom)
    }
}