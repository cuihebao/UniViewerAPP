package com.univiewer.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.univiewer.app.model.HorizontalAlign
import com.univiewer.app.model.PictureNode
import com.univiewer.app.model.ShapeKind
import com.univiewer.app.model.ShapeNode
import com.univiewer.app.model.SlideCanvas
import com.univiewer.app.model.SlideNode
import com.univiewer.app.model.TableNode
import com.univiewer.app.model.TextBody
import com.univiewer.app.model.TextRun
import com.univiewer.app.model.VerticalAnchor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** 幻灯片版式画布：按原始 EMU 坐标等比缩放后绘制，不做任何重排。 */
@Composable
fun SlideCanvasPage(canvas: SlideCanvas, modifier: Modifier = Modifier) {
    val textMeasurer = rememberTextMeasurer()
    val images = rememberCanvasImages(canvas)
    val background = canvas.background?.let { Color(it) } ?: Color.White
    Canvas(modifier.aspectRatio(canvas.aspectRatio)) {
        val scale = size.width / canvas.widthEmu
        clipRect {
            drawRect(background)
            for (node in canvas.nodes) drawSlideNode(node, scale, textMeasurer, images)
        }
    }
}

/** 幻灯片列表：每页一张按原版式绘制的画布，点击进入全屏并可双指缩放。 */
@Composable
fun CanvasSlidesViewer(canvases: List<SlideCanvas>) {
    val colors = MaterialTheme.colorScheme
    var fullscreen by remember { mutableStateOf<SlideCanvas?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        items(canvases.size, key = { canvases[it].number }) { index ->
            val canvas = canvases[index]
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = CircleShape, color = colors.primary, modifier = Modifier.size(26.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                "${canvas.number}",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onPrimary
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "第 ${canvas.number} 页 · ${canvases.size} 页",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(6.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(canvas.number) { detectTapGestures { fullscreen = canvas } },
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White,
                    shadowElevation = 2.dp,
                    border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f))
                ) {
                    SlideCanvasPage(canvas, Modifier.fillMaxWidth())
                }
            }
        }
    }
    fullscreen?.let { SlideCanvasFullscreen(it) { fullscreen = null } }
}

@Composable
private fun SlideCanvasFullscreen(canvas: SlideCanvas, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        DialogImmersiveEffect()
        var zoom by remember(canvas.number) { mutableStateOf(ZoomViewport()) }
        Box(Modifier.fillMaxSize().background(Color(0xFF141414))) {
            // 与 PDF / 图片共用同一套缩放容器：以双指中心为焦点缩放、拖动带边界约束、双击放大/还原
            ZoomablePane(
                state = zoom,
                onStateChange = { zoom = it },
                contentSize = { vp -> fitWidthContentSize(vp, canvas.aspectRatio) },
                maxZoom = 6f,
                modifier = Modifier.fillMaxSize()
            ) {
                SlideCanvasPage(canvas, Modifier.fillMaxSize())
            }
            Surface(
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp),
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.45f)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = Color.White)
                }
            }
            if (zoom.isZoomed) {
                Text(
                    "${(zoom.zoom * 100).roundToInt()}%",
                    modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start = 16.dp, top = 18.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.8f)
                )
            }
            Text(
                "双指缩放 · 双击放大 · 拖动查看",
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.65f)
            )
        }
    }
}

/* --------------------------------- 绘制 --------------------------------- */

private val DEFAULT_TEXT_COLOR = 0xFF1A1A1A.toInt()

@Composable
private fun rememberCanvasImages(canvas: SlideCanvas): Map<String, ImageBitmap> {
    val state = remember(canvas) { mutableStateMapOf<String, ImageBitmap>() }
    LaunchedEffect(canvas) {
        val paths = canvas.nodes.filterIsInstance<PictureNode>().map { it.path }.distinct()
        if (paths.isEmpty()) return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            paths.mapNotNull { path -> decodeScaled(path)?.let { path to it } }
        }
        for ((path, bitmap) in decoded) state[path] = bitmap
    }
    return state
}

/** 按最大边长 1800px 采样解码图片（幻灯片 / Word 页面画布共用） */
internal fun decodeScaled(path: String): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (bounds.outWidth / sample > 1800 || bounds.outHeight / sample > 1800) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeFile(path, options)?.asImageBitmap()
}.getOrNull()

private fun DrawScope.drawSlideNode(
    node: SlideNode,
    scale: Float,
    measurer: TextMeasurer,
    images: Map<String, ImageBitmap>
) {
    val left = node.frame.left * scale
    val top = node.frame.top * scale
    val width = node.frame.width * scale
    val height = node.frame.height * scale
    if (width <= 0.5f || height <= 0.5f) return
    rotate(node.rotation, Offset(left + width / 2f, top + height / 2f)) {
        when (node) {
            is ShapeNode -> drawShapeNode(node, left, top, width, height, scale, measurer)
            is PictureNode -> {
                val image = images[node.path]
                if (image != null) {
                    drawImage(
                        image = image,
                        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                        dstSize = IntSize(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1))
                    )
                }
            }
            is TableNode -> drawTableNode(node, scale, measurer)
        }
    }
}

private fun DrawScope.drawShapeNode(
    node: ShapeNode,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    scale: Float,
    measurer: TextMeasurer
) {
    val strokeWidth = (node.strokeWidthEmu * scale).coerceIn(0.8f, 12f)
    when (node.kind) {
        ShapeKind.ELLIPSE -> {
            node.fillColor?.let { drawOval(Color(it), Offset(left, top), Size(width, height)) }
            node.strokeColor?.let {
                drawOval(Color(it), Offset(left, top), Size(width, height), style = Stroke(strokeWidth))
            }
        }
        ShapeKind.ROUND_RECT -> {
            val radius = CornerRadius(minOf(width, height) * 0.1f)
            node.fillColor?.let { drawRoundRect(Color(it), Offset(left, top), Size(width, height), radius) }
            node.strokeColor?.let {
                drawRoundRect(Color(it), Offset(left, top), Size(width, height), radius, style = Stroke(strokeWidth))
            }
        }
        else -> {
            node.fillColor?.let { drawRect(Color(it), Offset(left, top), Size(width, height)) }
            node.strokeColor?.let {
                drawRect(Color(it), Offset(left, top), Size(width, height), style = Stroke(strokeWidth))
            }
        }
    }
    node.text?.let { drawTextBody(it, left, top, width, height, scale, measurer) }
}

private fun DrawScope.drawTableNode(node: TableNode, scale: Float, measurer: TextMeasurer) {
    if (node.columnWidths.isEmpty() || node.rowHeights.isEmpty()) return
    val totalWidth = node.columnWidths.sum()
    val totalHeight = node.rowHeights.sum()
    if (totalWidth <= 0f || totalHeight <= 0f) return
    val fitX = node.frame.width / totalWidth
    val fitY = node.frame.height / totalHeight
    val originX = node.frame.left * scale
    val originY = node.frame.top * scale

    val columns = FloatArray(node.columnWidths.size + 1)
    var acc = 0f
    node.columnWidths.forEachIndexed { index, w ->
        acc += w * fitX
        columns[index + 1] = acc
    }
    val rows = FloatArray(node.rowHeights.size + 1)
    acc = 0f
    node.rowHeights.forEachIndexed { index, h ->
        acc += h * fitY
        rows[index + 1] = acc
    }

    val gridColor = Color(0x33000000)
    for (cell in node.cells) {
        val c1 = cell.col.coerceIn(0, columns.size - 2)
        val c2 = (c1 + cell.colSpan).coerceAtMost(columns.size - 1)
        val r1 = cell.row.coerceIn(0, rows.size - 2)
        val r2 = (r1 + cell.rowSpan).coerceAtMost(rows.size - 1)
        val x = originX + columns[c1] * scale
        val y = originY + rows[r1] * scale
        val w = (columns[c2] - columns[c1]) * scale
        val h = (rows[r2] - rows[r1]) * scale
        if (w <= 0f || h <= 0f) continue
        cell.fillColor?.let { drawRect(Color(it), Offset(x, y), Size(w, h)) }
        drawRect(gridColor, Offset(x, y), Size(w, h), style = Stroke(0.9f))
        cell.text?.let { drawTextBody(it, x, y, w, h, scale, measurer) }
    }
}

private fun DrawScope.drawTextBody(
    body: TextBody,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    scale: Float,
    measurer: TextMeasurer
) {
    if (body.paragraphs.isEmpty()) return
    val padLeft = body.insetLeft * scale
    val padRight = body.insetRight * scale
    val padTop = body.insetTop * scale
    val padBottom = body.insetBottom * scale
    val innerWidth = width - padLeft - padRight
    val innerHeight = height - padTop - padBottom
    if (innerWidth <= 2f || innerHeight <= 2f) return

    val originX = left + padLeft
    val originY = top + padTop
    val layouts = ArrayList<TextLayoutResult>(body.paragraphs.size)
    val gaps = ArrayList<Float>(body.paragraphs.size)

    var prevAfter = 0f
    for (paragraph in body.paragraphs) {
        val annotated = buildAnnotatedString {
            // 项目符号（buChar）：PowerPoint 的符号画在段落文字左侧，这里直接拼在段首、沿用首个 run 的样式
            if (paragraph.bullet) {
                val first = paragraph.runs.firstOrNull()
                val bulletPx = (first?.sizePt ?: 16f) * 12700f * scale
                withStyle(runStyle(first, bulletPx, scale)) { append("• ") }
            }
            for (run in paragraph.runs) {
                withStyle(runStyle(run, run.sizePt * 12700f * scale, scale)) { append(run.text) }
            }
        }
        val maxRunPx = paragraph.runs.maxOfOrNull { it.sizePt * 12700f * scale } ?: 0f
        // 行距：lnSpc 的绝对磅值优先；否则按百分比 ×（1.2 × 字号）—— PowerPoint 的单倍行距约为 1.2 倍字号
        val lineHeightPx = when {
            paragraph.lineSpacingExactPt > 0f -> paragraph.lineSpacingExactPt * 12700f * scale
            maxRunPx > 0f -> canvasLineHeightPx(maxRunPx, paragraph.lineSpacing)
            else -> 0f
        }
        val style = TextStyle(
            textAlign = when (paragraph.align) {
                HorizontalAlign.CENTER -> TextAlign.Center
                HorizontalAlign.RIGHT -> TextAlign.End
                HorizontalAlign.JUSTIFY -> TextAlign.Justify
                HorizontalAlign.LEFT -> TextAlign.Start
            },
            lineHeight = if (lineHeightPx > 0f) {
                TextUnit(canvasFontSp(lineHeightPx, density, fontScale), TextUnitType.Sp)
            } else {
                TextUnit.Unspecified
            }
        )
        layouts.add(
            measurer.measure(
                text = annotated,
                style = style,
                // wrap="none" 不折行：不给最大宽度约束，让文本按单行排开
                constraints = if (body.wrap) Constraints(maxWidth = innerWidth.toInt().coerceAtLeast(1)) else Constraints()
            )
        )
        gaps.add((prevAfter + paragraph.spaceBeforePt) * 12700f * scale)
        prevAfter = paragraph.spaceAfterPt
    }

    val totalHeight = layouts.sumOf { it.size.height.toDouble() }.toFloat() + gaps.sum()
    var y = when (body.anchor) {
        VerticalAnchor.TOP -> originY
        VerticalAnchor.MIDDLE -> originY + (innerHeight - totalHeight) / 2f
        VerticalAnchor.BOTTOM -> originY + innerHeight - totalHeight
    }
    val clipWidth = if (body.wrap) {
        innerWidth
    } else {
        maxOf(innerWidth, layouts.maxOfOrNull { it.size.width.toFloat() } ?: innerWidth)
    }
    clipRect(originX, originY, originX + clipWidth, originY + innerHeight) {
        for (index in layouts.indices) {
            val layout = layouts[index]
            y += gaps[index]
            val align = body.paragraphs[index].align
            val x = when (align) {
                HorizontalAlign.CENTER -> originX + (innerWidth - layout.size.width) / 2f
                HorizontalAlign.RIGHT -> originX + innerWidth - layout.size.width
                else -> originX
            }
            drawText(layout, topLeft = Offset(x, y))
            y += layout.size.height
        }
    }
}


/** 单个文本 run 的 Compose 样式：字号必须同时除 density 与 fontScale（TextMeasurer 按 sp × density × fontScale 换算像素） */
private fun DrawScope.runStyle(run: TextRun?, px: Float, scale: Float): SpanStyle = SpanStyle(
    color = run?.color?.let { Color(it) } ?: Color(DEFAULT_TEXT_COLOR),
    fontSize = TextUnit(canvasFontSp(px, density, fontScale), TextUnitType.Sp),
    fontWeight = if (run?.bold == true) FontWeight.Bold else FontWeight.Normal,
    fontStyle = if (run?.italic == true) FontStyle.Italic else FontStyle.Normal,
    textDecoration = if (run?.underline == true) TextDecoration.Underline else TextDecoration.None
)

/**
 * 画布字号换算：把幻灯片里的绝对像素（pt × 12700 EMU/pt × canvas scale）换成 Compose 的 sp。
 * TextMeasurer 内部按 sp × density × fontScale 得到像素，只除 fontScale 会把字号按设备密度放大 2~4 倍，
 * 导致文字大量折行、溢出文本框而被裁切（表现为「字都挤在一起」）。
 */
internal fun canvasFontSp(px: Float, density: Float, fontScale: Float): Float {
    val unit = density * fontScale
    return if (unit > 0f) px / unit else px
}

/** PowerPoint 百分比行距换算为像素高度：单倍行距约为 1.2 × 字号，lineSpacing 为 1.25 即 125% */
internal fun canvasLineHeightPx(fontPx: Float, lineSpacing: Float): Float =
    fontPx * 1.2f * lineSpacing.coerceIn(0.5f, 3f)

