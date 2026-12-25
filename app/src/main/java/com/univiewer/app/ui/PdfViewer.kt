package com.univiewer.app.ui

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ScreenLockLandscape
import androidx.compose.material.icons.rounded.ScreenLockPortrait
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.univiewer.app.viewmodel.PdfState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

private sealed interface PdfPageRender {
    data object Loading : PdfPageRender
    /** [pageKey] 标记这张位图属于哪一页/哪种渲染参数，避免换页时把旧图当成新页显示 */
    data class Ready(val bitmap: ImageBitmap, val width: Int, val height: Int, val pageKey: String = "") : PdfPageRender
    data class Error(val message: String) : PdfPageRender
}

/** 单页位图面积上限（ARGB_8888 约 48 MB），防止放大重渲染时 OOM */
private const val MAX_PDF_PIXELS = 12_000_000L
private const val MAX_PDF_BITMAP_WIDTH = 3200

/**
 * 根据当前缩放倍数决定重渲染的清晰度档位：100% 时 1:1 屏幕宽度，放大后按档位提高位图分辨率，
 * 避免「放大只是把低分辨率位图拉糊」。档位离散，避免双指缩放过程中每一帧都重渲染。
 */
internal fun pdfRenderQuality(zoom: Float): Float = when {
    zoom >= 3.2f -> 3f
    zoom >= 2.0f -> 2.2f
    zoom >= 1.3f -> 1.5f
    else -> 1f
}

@Composable
fun PdfViewer(
    state: PdfState,
    filePath: String,
    pageIndex: Int,
    onPageChange: (Int) -> Unit,
    onRetry: () -> Unit,
    onOpenAsHex: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (state) {
        is PdfState.Idle -> Box(modifier.fillMaxSize())
        is PdfState.Loading -> {
            Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(12.dp))
                    Text("正在打开 PDF…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        is PdfState.Error -> PdfErrorView(state.message, onRetry, onOpenAsHex, modifier)
        is PdfState.Ready -> {
            if (state.pageCount <= 0) {
                Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("这个 PDF 没有页面", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                PdfPagesView(
                    state = state,
                    filePath = filePath,
                    pageIndex = pageIndex.coerceIn(0, state.pageCount - 1),
                    onPageChange = onPageChange,
                    onOpenAsHex = onOpenAsHex,
                    modifier = modifier
                )
            }
        }
    }
}

@Composable
private fun PdfErrorView(message: String, onRetry: () -> Unit, onOpenAsHex: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.surfaceContainerLow,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f))
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(shape = CircleShape, color = colors.errorContainer, modifier = Modifier.size(52.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = colors.onErrorContainer, modifier = Modifier.size(28.dp))
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text("无法打开这个 PDF", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                Spacer(Modifier.height(18.dp))
                Button(onClick = onOpenAsHex) { Text("以 HEX 查看原始字节") }
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = onRetry) { Text("重试") }
            }
        }
    }
}

@Composable
private fun PdfPagesView(
    state: PdfState.Ready,
    filePath: String,
    pageIndex: Int,
    onPageChange: (Int) -> Unit,
    onOpenAsHex: () -> Unit,
    modifier: Modifier
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val activity = LocalContext.current.findActivity()
    val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }.coerceAtLeast(1)

    var reloadToken by remember { mutableIntStateOf(0) }
    var showJump by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    var landscape by remember { mutableStateOf(false) }

    // 缩放与平移：普通 Float 状态，rememberSaveable 让横竖屏切换后仍停在原来的放大位置
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    var offX by rememberSaveable { mutableFloatStateOf(0f) }
    var offY by rememberSaveable { mutableFloatStateOf(0f) }
    // 换了文件才重置缩放；旋转屏幕（配置变化重建界面）不算换文件
    var lastPath by rememberSaveable { mutableStateOf(filePath) }
    LaunchedEffect(filePath) {
        if (lastPath != filePath) {
            lastPath = filePath
            zoom = 1f
            offX = 0f
            offY = 0f
        }
    }
    val zoomState = ZoomViewport(zoom, offX, offY)
    val applyZoom: (ZoomViewport) -> Unit = { next ->
        zoom = next.zoom
        offX = next.offsetX
        offY = next.offsetY
    }

    // 内联视图的视口尺寸（bp 像素），缩放按钮用它算边界
    var viewportPx by remember { mutableStateOf(IntSize.Zero) }

    // 全屏：隐藏系统栏并退出时还原；横屏只在全屏时生效
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(fullscreen, activity, view) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, view)
        if (fullscreen) {
            controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            landscape = false
        }
    }
    LaunchedEffect(landscape, fullscreen, activity) {
        val act = activity ?: return@LaunchedEffect
        act.requestedOrientation = if (fullscreen && landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.window?.let { w ->
                androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
                    .show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // 位图渲染：换页 / 换宽度 / 清晰度档位变化都会触发；升级清晰度失败（如内存不足）时继续用旧图不报错
    val pageKey = "$filePath|$pageIndex|$reloadToken|$screenWidthPx"
    val quality = pdfRenderQuality(zoomState.zoom)
    var render by remember { mutableStateOf<PdfPageRender>(PdfPageRender.Loading) }
    LaunchedEffect(pageKey, quality) {
        val current = render
        val hasCurrentPage = current is PdfPageRender.Ready && current.pageKey == pageKey
        if (!hasCurrentPage) render = PdfPageRender.Loading
        val targetWidth = (screenWidthPx * quality).roundToInt()
        val result = withContext(Dispatchers.IO) { renderPdfPage(filePath, pageIndex, targetWidth) }
        if (result is PdfPageRender.Ready) {
            render = result.copy(pageKey = pageKey)
        } else if (!hasCurrentPage) {
            // 只有当前页还没有任何可用位图时才展示错误；已有旧清晰度的图就忽略这次失败
            val latest = render
            if (latest !is PdfPageRender.Ready || latest.pageKey != pageKey) render = result
        }
    }

    val ready = render as? PdfPageRender.Ready
    val pageAspect = ready?.let { it.width.toFloat() / it.height.coerceAtLeast(1) }
    val contentSize = remember(pageAspect, viewportPx) {
        if (pageAspect != null) fitWidthContentSize(Size(viewportPx.width.toFloat(), viewportPx.height.toFloat()), pageAspect) else Size.Zero
    }
    val viewportSize = remember(viewportPx) { Size(viewportPx.width.toFloat(), viewportPx.height.toFloat()) }
    val canZoomByButton = contentSize.width > 0f && viewportSize.width > 0f
    val stepZoom: (Float) -> Unit = { delta ->
        if (canZoomByButton) {
            applyZoom(zoomState.zoomTo(zoomState.zoom + delta, contentSize, viewportSize))
        }
    }
    val resetZoom: () -> Unit = {
        if (canZoomByButton) applyZoom(ZoomViewport().clamped(contentSize, viewportSize))
    }

    Column(modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(colors.surfaceContainerHigh.copy(alpha = 0.55f))
        ) {
            when (val r = render) {
                is PdfPageRender.Loading -> PdfRenderPlaceholder(pageIndex, null, onRetry = { reloadToken++ }, onOpenAsHex = onOpenAsHex)
                is PdfPageRender.Error -> PdfRenderPlaceholder(pageIndex, r, onRetry = { reloadToken++ }, onOpenAsHex = onOpenAsHex)
                is PdfPageRender.Ready -> {
                    ZoomablePane(
                        state = zoomState,
                        onStateChange = applyZoom,
                        contentSize = { vp -> fitWidthContentSize(vp, r.width.toFloat() / r.height.coerceAtLeast(1)) },
                        modifier = Modifier.fillMaxSize().onSizeChanged { viewportPx = it }
                    ) {
                        PdfPageImage(r, pageIndex)
                    }
                    // 放大时右下角显示百分比，点一下回到 100%
                    if (zoomState.isZoomed) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(12.dp)
                                .clickable(onClick = resetZoom),
                            shape = RoundedCornerShape(50),
                            color = Color.Black.copy(alpha = 0.55f)
                        ) {
                            Text(
                                "${(zoomState.zoom * 100).roundToInt()}% · 点此复位",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }
        Surface(color = colors.surfaceContainer, tonalElevation = 2.dp, shadowElevation = 4.dp) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 2.dp, bottom = 2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "第 ${pageIndex + 1} / ${state.pageCount} 页",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface
                        )
                        Text(
                            "双指缩放 · 双击放大 · 拖动查看",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = { showJump = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) { Text("跳转页码") }
                    IconButton(onClick = { onPageChange(pageIndex - 1) }, enabled = pageIndex > 0) {
                        Icon(Icons.Rounded.ChevronLeft, contentDescription = "上一页")
                    }
                    IconButton(onClick = { onPageChange(pageIndex + 1) }, enabled = pageIndex < state.pageCount - 1) {
                        Icon(Icons.Rounded.ChevronRight, contentDescription = "下一页")
                    }
                    IconButton(onClick = { fullscreen = true }) {
                        Icon(Icons.Rounded.Fullscreen, contentDescription = "全屏查看")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { stepZoom(-0.5f) }, enabled = canZoomByButton && zoomState.zoom > MIN_ZOOM + 0.01f) {
                        Icon(Icons.Rounded.Remove, contentDescription = "缩小")
                    }
                    Text(
                        "${(zoomState.zoom * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (zoomState.isZoomed) colors.primary else colors.onSurface,
                        modifier = Modifier
                            .clickable(onClick = resetZoom)
                            .padding(horizontal = 6.dp, vertical = 8.dp)
                    )
                    IconButton(onClick = { stepZoom(0.5f) }, enabled = canZoomByButton && zoomState.zoom < MAX_ZOOM - 0.01f) {
                        Icon(Icons.Rounded.Add, contentDescription = "放大")
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        when {
                            zoomState.zoom >= 1.3f -> "已按放大倍数重渲染高清位图"
                            else -> "100% 即页面适应屏宽"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (fullscreen) {
        PdfFullscreenDialog(
            render = render,
            pageIndex = pageIndex,
            pageCount = state.pageCount,
            zoomState = zoomState,
            onZoom = applyZoom,
            onPageChange = onPageChange,
            onRetry = { reloadToken++ },
            onOpenAsHex = onOpenAsHex,
            landscape = landscape,
            onToggleLandscape = { landscape = !landscape },
            onExit = { fullscreen = false }
        )
    }

    if (showJump) {
        PdfJumpDialog(
            pageCount = state.pageCount,
            onDismiss = { showJump = false },
            onConfirm = { target ->
                showJump = false
                onPageChange(target)
            }
        )
    }
}

/** 页面位图：尺寸由 ZoomablePane 按「适应宽度」固定画幅给出，缩放走 graphicsLayer，不触发布局 */
@Composable
private fun PdfPageImage(render: PdfPageRender.Ready, pageIndex: Int) {
    Image(
        bitmap = render.bitmap,
        contentDescription = "PDF 第 ${pageIndex + 1} 页",
        contentScale = ContentScale.FillBounds,
        modifier = Modifier.fillMaxSize().background(Color.White)
    )
}

@Composable
private fun BoxScope.PdfRenderPlaceholder(
    pageIndex: Int,
    error: PdfPageRender.Error?,
    onRetry: () -> Unit,
    onOpenAsHex: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    if (error == null) {
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(10.dp))
            Text("正在渲染第 ${pageIndex + 1} 页…", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    } else {
        Column(
            modifier = Modifier.align(Alignment.Center).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("这一页渲染失败", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(error.message, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Button(onClick = onRetry) { Text("重新渲染") }
            TextButton(onClick = onOpenAsHex) { Text("以 HEX 查看原始字节") }
        }
    }
}

/** PDF 全屏查看：沉浸式黑底、双指缩放、双击放大，悬浮横竖屏切换/退出与底部翻页条 */
@Composable
private fun PdfFullscreenDialog(
    render: PdfPageRender,
    pageIndex: Int,
    pageCount: Int,
    zoomState: ZoomViewport,
    onZoom: (ZoomViewport) -> Unit,
    onPageChange: (Int) -> Unit,
    onRetry: () -> Unit,
    onOpenAsHex: () -> Unit,
    landscape: Boolean,
    onToggleLandscape: () -> Unit,
    onExit: () -> Unit
) {
    Dialog(onDismissRequest = onExit, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        DialogImmersiveEffect()
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when (render) {
                is PdfPageRender.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp, color = Color.White)
                        Spacer(Modifier.height(10.dp))
                        Text("正在渲染第 ${pageIndex + 1} 页…", color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelMedium)
                    }
                }
                is PdfPageRender.Error -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("这一页渲染失败", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Spacer(Modifier.height(6.dp))
                        Text(render.message, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.75f), textAlign = TextAlign.Center)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onRetry) { Text("重新渲染") }
                        TextButton(onClick = onOpenAsHex) { Text("以 HEX 查看原始字节", color = Color.White.copy(alpha = 0.85f)) }
                    }
                }
                is PdfPageRender.Ready -> ZoomablePane(
                    state = zoomState,
                    onStateChange = onZoom,
                    contentSize = { vp -> fitWidthContentSize(vp, render.width.toFloat() / render.height.coerceAtLeast(1)) },
                    modifier = Modifier.fillMaxSize()
                ) {
                    PdfPageImage(render, pageIndex)
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 10.dp, end = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.5f)) {
                    IconButton(onClick = onToggleLandscape) {
                        Icon(
                            if (landscape) Icons.Rounded.ScreenLockPortrait else Icons.Rounded.ScreenLockLandscape,
                            contentDescription = if (landscape) "退出横屏" else "横屏查看",
                            tint = Color.White
                        )
                    }
                }
                Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.5f)) {
                    IconButton(onClick = onExit) {
                        Icon(Icons.Rounded.Close, contentDescription = "退出全屏", tint = Color.White)
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp),
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.55f)
            ) {
                Row(modifier = Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onPageChange(pageIndex - 1) }, enabled = pageIndex > 0) {
                        Icon(Icons.Rounded.ChevronLeft, contentDescription = "上一页", tint = if (pageIndex > 0) Color.White else Color.White.copy(alpha = 0.35f))
                    }
                    Text(
                        "${pageIndex + 1} / $pageCount",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    )
                    IconButton(onClick = { onPageChange(pageIndex + 1) }, enabled = pageIndex < pageCount - 1) {
                        Icon(
                            Icons.Rounded.ChevronRight,
                            contentDescription = "下一页",
                            tint = if (pageIndex < pageCount - 1) Color.White else Color.White.copy(alpha = 0.35f)
                        )
                    }
                }
            }

            if (zoomState.isZoomed) {
                Text(
                    "${(zoomState.zoom * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(start = 14.dp, top = 14.dp)
                )
            }
        }
    }
}

@Composable
private fun PdfJumpDialog(pageCount: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("跳转到页") },
        text = {
            Column {
                Text(
                    "输入页码（1 – $pageCount）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; error = null },
                    singleLine = true,
                    isError = error != null,
                    supportingText = { Text(error ?: "当前共 $pageCount 页") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val n = input.trim().toIntOrNull()
                if (n == null || n !in 1..pageCount) {
                    error = "请输入 1 – $pageCount 之间的页码"
                } else {
                    onConfirm(n - 1)
                }
            }) { Text("跳转") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/**
 * 渲染单页为位图：目标宽度按「视口宽度 × 清晰度档位」传入，总像素超过 [MAX_PDF_PIXELS] 时等比缩小。
 */
private fun renderPdfPage(path: String, pageIndex: Int, desiredWidthPx: Int): PdfPageRender {
    return try {
        val file = File(path)
        if (!file.exists()) return PdfPageRender.Error("找不到临时文件，请重新打开文档")
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (pageIndex !in 0 until renderer.pageCount) return PdfPageRender.Error("页码超出范围")
                renderer.openPage(pageIndex).use { page ->
                    val pageW = page.width.coerceAtLeast(1)
                    val pageH = page.height.coerceAtLeast(1)
                    var targetW = desiredWidthPx.coerceIn(480, MAX_PDF_BITMAP_WIDTH)
                    var targetH = (targetW.toFloat() * pageH / pageW).roundToInt().coerceAtLeast(1)
                    val pixels = targetW.toLong() * targetH
                    if (pixels > MAX_PDF_PIXELS) {
                        val k = sqrt(MAX_PDF_PIXELS.toFloat() / pixels)
                        targetW = (targetW * k).roundToInt().coerceAtLeast(1)
                        targetH = (targetH * k).roundToInt().coerceAtLeast(1)
                    }
                    val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(AndroidColor.WHITE)
                    val matrix = Matrix().apply {
                        setScale(targetW.toFloat() / pageW, targetH.toFloat() / pageH)
                    }
                    page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    PdfPageRender.Ready(bitmap.asImageBitmap(), targetW, targetH)
                }
            }
        }
    } catch (e: SecurityException) {
        PdfPageRender.Error("这个 PDF 可能受密码保护，无法读取页面")
    } catch (e: Exception) {
        PdfPageRender.Error(e.message ?: "PDF 渲染失败")
    } catch (e: OutOfMemoryError) {
        PdfPageRender.Error("页面过大，内存不足")
    }
}