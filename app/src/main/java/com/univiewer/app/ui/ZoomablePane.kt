package com.univiewer.app.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt

/** 允许的最小缩放：1 表示整页适应视口宽度 */
internal const val MIN_ZOOM = 1f

/** 允许的最大缩放 */
internal const val MAX_ZOOM = 8f

/** 双击放大的目标倍数 */
internal const val DOUBLE_TAP_ZOOM = 2.5f

/**
 * 可缩放画布的视口状态：zoom 为相对「适应视口」的倍数，(offsetX, offsetY) 为内容左上角在视口中的平移（px）。
 * 三个值都是普通 Float，便于用 rememberSaveable 保存，横竖屏切换后缩放位置不丢。
 */
data class ZoomViewport(
    val zoom: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f
) {
    /** 是否处于放大状态（用于显示缩放百分比 / 复位按钮） */
    val isZoomed: Boolean get() = zoom > 1.01f
}

/**
 * 把平移夹回边界：内容比视口大时不允许拖出空白（左/上边最多贴 0，右/下边最多贴视口边），
 * 内容比视口小时居中。
 */
internal fun clampZoomOffset(
    x: Float,
    y: Float,
    zoom: Float,
    content: Size,
    viewport: Size
): Pair<Float, Float> {
    val w = content.width * zoom
    val h = content.height * zoom
    val nx = if (w <= viewport.width) (viewport.width - w) / 2f else x.coerceIn(viewport.width - w, 0f)
    val ny = if (h <= viewport.height) (viewport.height - h) / 2f else y.coerceIn(viewport.height - h, 0f)
    return nx to ny
}

/**
 * 「适应宽度」时的内容尺寸：宽恒等于视口宽，高按纵横比换算（可能高于视口，此时纵向可拖动）。
 * 与 ZoomablePane 内部的排版尺寸保持一致，缩放按钮用它计算边界。
 */
internal fun fitWidthContentSize(viewport: Size, aspect: Float): Size {
    if (viewport.width <= 0f || aspect <= 0f) return Size.Zero
    return Size(viewport.width, viewport.width / aspect)
}

/** 夹紧 zoom 与 offset，使内容始终落在合法范围内 */
internal fun ZoomViewport.clamped(content: Size, viewport: Size, maxZoom: Float = MAX_ZOOM): ZoomViewport {
    if (content.width <= 0f || content.height <= 0f || viewport.width <= 0f || viewport.height <= 0f) return this
    val z = zoom.coerceIn(MIN_ZOOM, maxZoom)
    val (nx, ny) = clampZoomOffset(offsetX, offsetY, z, content, viewport)
    return ZoomViewport(z, nx, ny)
}

/**
 * 双指缩放 + 拖动：以 [centroid]（双指中心）为不动点缩放，再叠加 [pan]，最后夹回边界。
 * 推导：视口坐标 = offset + zoom × 内容坐标，令双指下的内容点缩放前后停在原处，得
 * newOffset = offset × k + centroid × (1 − k) + pan，其中 k = newZoom / zoom。
 */
internal fun ZoomViewport.transform(
    centroid: Offset,
    pan: Offset,
    zoomChange: Float,
    content: Size,
    viewport: Size,
    maxZoom: Float = MAX_ZOOM
): ZoomViewport {
    val newZoom = (zoom * zoomChange).coerceIn(MIN_ZOOM, maxZoom)
    val k = newZoom / zoom
    return ZoomViewport(
        zoom = newZoom,
        offsetX = offsetX * k + centroid.x * (1f - k) + pan.x,
        offsetY = offsetY * k + centroid.y * (1f - k) + pan.y
    ).clamped(content, viewport, maxZoom)
}

/** 双击：已放大时回到适应视口（100%），否则以双击点为中心放大到 [targetZoom] */
internal fun ZoomViewport.toggleDoubleTap(
    tap: Offset,
    targetZoom: Float,
    content: Size,
    viewport: Size,
    maxZoom: Float = MAX_ZOOM
): ZoomViewport {
    if (isZoomed) return ZoomViewport().clamped(content, viewport, maxZoom)
    val z = targetZoom.coerceIn(MIN_ZOOM, maxZoom)
    val k = z / zoom
    return ZoomViewport(
        zoom = z,
        offsetX = offsetX * k + tap.x * (1f - k),
        offsetY = offsetY * k + tap.y * (1f - k)
    ).clamped(content, viewport, maxZoom)
}

/** 以视口中心为焦点缩放到指定倍数（缩放按钮 − / ＋ / 适应 用） */
internal fun ZoomViewport.zoomTo(
    targetZoom: Float,
    content: Size,
    viewport: Size,
    maxZoom: Float = MAX_ZOOM
): ZoomViewport = transform(
    centroid = Offset(viewport.width / 2f, viewport.height / 2f),
    pan = Offset.Zero,
    zoomChange = targetZoom.coerceIn(MIN_ZOOM, maxZoom) / zoom,
    content = content,
    viewport = viewport,
    maxZoom = maxZoom
)

/**
 * 通用缩放容器：内容按 [contentSize] 给出的固定画幅排一次版，之后所有缩放/平移都走 graphicsLayer
 * （不重新布局），支持双指缩放（以双指中心为焦点）、单指拖动（带边界约束）、双击放大/还原（以双击点为焦点）。
 *
 * 固定画幅有两种用法：
 * - 页面类（PDF / 幻灯片 / 图片 / Word 页）：`contentSize = { fitWidthContentSize(it, aspect) }`，
 *   宽恒等于视口宽、高按纵横比换算，横屏下也铺满宽度、上下拖动阅读；
 * - 整表类（Excel 网格）：按表格自身尺寸（dp → px）给出，内容比视口小时居中，放大后可双向拖动。
 *
 * @param state 由调用方持有（可 rememberSaveable），内联与全屏两个视图可以共享同一缩放状态
 * @param contentSize 由视口尺寸计算内容画幅（px）；随 composition 重新计算，可直接依赖当前数据
 * @param content 内容；用 Modifier.fillMaxSize() 即可，容器已经按 [contentSize] 给好尺寸
 */
@Composable
internal fun ZoomablePane(
    state: ZoomViewport,
    onStateChange: (ZoomViewport) -> Unit,
    contentSize: (Size) -> Size,
    modifier: Modifier = Modifier,
    maxZoom: Float = MAX_ZOOM,
    doubleTapZoom: Float = DOUBLE_TAP_ZOOM,
    content: @Composable BoxScope.() -> Unit
) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val current by rememberUpdatedState(state)
    val change by rememberUpdatedState(onStateChange)
    val sizeOf by rememberUpdatedState(contentSize)

    val viewportSize = Size(viewport.width.toFloat(), viewport.height.toFloat())
    val contentBox = sizeOf(viewportSize)
    val widthPx = contentBox.width.roundToInt()
    val heightPx = contentBox.height.roundToInt()
    val ready = viewport.width > 0 && viewport.height > 0 && widthPx > 0 && heightPx > 0

    // 视口或内容尺寸变化（旋转屏幕、翻页换了纵横比、切换工作表、进出全屏）后，把缩放与平移夹回边界内
    LaunchedEffect(viewport, contentBox) {
        if (ready) {
            val clamped = current.clamped(contentBox, viewportSize, maxZoom)
            if (clamped != current) change(clamped)
        }
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoomChange, _ ->
                    if (!ready) return@detectTransformGestures
                    change(current.transform(centroid, pan, zoomChange, contentBox, viewportSize, maxZoom))
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { tap ->
                    if (!ready) return@detectTapGestures
                    change(current.toggleDoubleTap(tap, doubleTapZoom, contentBox, viewportSize, maxZoom))
                })
            }
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = state.zoom
                    scaleY = state.zoom
                    translationX = state.offsetX
                    translationY = state.offsetY
                }
                .then(if (ready) Modifier.exactSize(widthPx, heightPx) else Modifier),
            content = content
        )
    }
}

/** 忽略父约束，按精确像素尺寸测量并放置子内容（缩放容器的内容是「适应宽度」的固定画幅） */
private fun Modifier.exactSize(widthPx: Int, heightPx: Int): Modifier = layout { measurable, _ ->
    val placeable = measurable.measure(Constraints.fixed(widthPx, heightPx))
    layout(widthPx, heightPx) { placeable.place(0, 0) }
}

/**
 * 在 Dialog 里隐藏状态栏 / 导航栏（沉浸式全屏），离开时恢复。
 * Dialog 是独立窗口，Activity 上的 insets controller 管不到它，必须用 DialogWindowProvider 拿到自己的 window。
 */
@Composable
internal fun DialogImmersiveEffect() {
    val view = LocalView.current
    DisposableEffect(view) {
        val provider = (view as? DialogWindowProvider) ?: (view.parent as? DialogWindowProvider)
        val window = provider?.window
        if (window != null) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (window != null) {
                WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}