package com.univiewer.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.ParagraphStyle
import com.univiewer.app.model.SheetData
import com.univiewer.app.model.SlideData
import com.univiewer.app.model.Span
import com.univiewer.app.model.StructuredDoc
import com.univiewer.app.viewmodel.DocState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_TABLE_ROWS = 200
private const val MAX_SHEET_COLUMNS = 80

@Composable
fun DocumentViewer(
    state: DocState,
    onRetry: () -> Unit,
    onOpenAsHex: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (state) {
        is DocState.Idle -> Box(modifier.fillMaxSize())
        is DocState.Loading -> {
            Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(12.dp))
                    Text("正在解析文档内容…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        is DocState.Error -> DocErrorView(state.message, onRetry, onOpenAsHex, modifier)
        is DocState.Ready -> DocContent(state.doc, modifier)
    }
}

@Composable
private fun DocErrorView(message: String, onRetry: () -> Unit, onOpenAsHex: () -> Unit, modifier: Modifier) {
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
                Text("无法解析这个文档", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(18.dp))
                Button(onClick = onOpenAsHex) {
                    Text("以 HEX 查看原始字节")
                }
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = onRetry) { Text("重试") }
            }
        }
    }
}

/**
 * 结构化文档正文：
 * - 原版式（默认）：PPTX 幻灯片画布 / DOCX 页面流（分页排版）/ XLSX 网格画布，像 WPS 一样按原排版绘制；
 * - 重排：保留旧的「文字 / 表格」视图，通过顶部「原版式 / 文字（表格）」切换，解析退化时可手动切换。
 */
@Composable
private fun DocContent(doc: StructuredDoc, modifier: Modifier) {
    val hasSlides = doc.canvasSlides.isNotEmpty()
    val hasWord = doc.wordCanvas != null && doc.blocks.isNotEmpty()
    val hasSheet = doc.sheetGrids.isNotEmpty()
    var layoutMode by remember(doc) { mutableStateOf(hasSlides || hasWord || hasSheet) }
    val reflowLabel = when {
        hasSheet -> "表格"
        else -> "文字"
    }
    val showChips = (hasSlides && doc.slides.isNotEmpty()) ||
        (hasWord && doc.blocks.isNotEmpty()) ||
        (hasSheet && doc.sheets.isNotEmpty())
    Column(modifier.fillMaxSize()) {
        val notice = doc.notice
        if (!notice.isNullOrBlank()) {
            DocNotice(notice)
        }
        if (showChips && (hasSlides || hasWord || hasSheet)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(selected = layoutMode, onClick = { layoutMode = true }, label = { Text("原版式") })
                FilterChip(selected = !layoutMode, onClick = { layoutMode = false }, label = { Text(reflowLabel) })
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                layoutMode && hasSlides -> CanvasSlidesViewer(doc.canvasSlides)
                layoutMode && hasWord -> WordPagesView(doc.wordCanvas!!)
                layoutMode && hasSheet -> SheetGridView(doc.sheetGrids)
                doc.sheets.isNotEmpty() -> SheetViewer(doc.sheets)
                doc.slides.isNotEmpty() -> SlidesViewer(doc.slides)
                else -> BlockList(doc)
            }
        }
    }
}

@Composable
private fun DocNotice(text: String) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 2.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.secondaryContainer.copy(alpha = 0.7f)
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Rounded.Info, contentDescription = null, tint = colors.onSecondaryContainer, modifier = Modifier.size(18.dp).padding(top = 1.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, color = colors.onSecondaryContainer, modifier = Modifier.weight(1f))
        }
    }
}

/* ------------------------------- 重排文档正文 ------------------------------- */

@Composable
private fun BlockList(doc: StructuredDoc) {
    val blocks = doc.blocks
    val colors = MaterialTheme.colorScheme
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!doc.title.isNullOrBlank() || !doc.author.isNullOrBlank()) {
            item {
                Column(Modifier.padding(bottom = 2.dp)) {
                    if (!doc.title.isNullOrBlank()) {
                        Text(doc.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = colors.onSurface)
                    }
                    if (!doc.author.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(doc.author, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(2.dp))
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                }
            }
        }
        if (blocks.isEmpty()) {
            item {
                Text(
                    "文档里没有可提取的正文内容，可以切换到 HEX 查看原始字节。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            }
        }
        items(blocks.size) { index ->
            DocBlockView(blocks[index])
        }
    }
}

@Composable
private fun DocBlockView(block: DocBlock) {
    val colors = MaterialTheme.colorScheme
    when (block) {
        is DocBlock.Heading -> {
            val style = when (block.level) {
                1 -> MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                2 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
                3 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                else -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
            }
            Text(
                text = remember(block.spans, colors.surfaceVariant) { block.spans.toAnnotatedString(colors.surfaceVariant) },
                style = style,
                color = colors.onSurface,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
        is DocBlock.Paragraph -> ParagraphView(block)
        is DocBlock.Table -> DocTable(block)
        is DocBlock.Image -> ImageView(block)
        is DocBlock.Divider -> {
            if (block.pageBreak) {
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    HorizontalDivider(Modifier.weight(1f), color = colors.outlineVariant.copy(alpha = 0.6f))
                    Text("分页", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 10.dp))
                    HorizontalDivider(Modifier.weight(1f), color = colors.outlineVariant.copy(alpha = 0.6f))
                }
            } else {
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = colors.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
}

@Composable
private fun ParagraphView(block: DocBlock.Paragraph) {
    val colors = MaterialTheme.colorScheme
    val annotated = remember(block.spans, colors.surfaceVariant) { block.spans.toAnnotatedString(colors.surfaceVariant) }
    val body = TextStyle(
        fontSize = 16.sp,
        lineHeight = 27.sp,
        color = colors.onSurface
    )
    if (annotated.isEmpty()) {
        Spacer(Modifier.height(4.dp))
        return
    }
    when (block.style) {
        ParagraphStyle.LIST_ITEM -> {
            val indent = (block.level.coerceIn(0, 4) * 16).dp
            Row(Modifier.fillMaxWidth().padding(start = indent), verticalAlignment = Alignment.Top) {
                Text(
                    "•",
                    style = body.copy(fontWeight = FontWeight.Bold, color = colors.primary),
                    modifier = Modifier.width(18.dp).padding(top = 1.dp)
                )
                Text(annotated, style = body, modifier = Modifier.weight(1f))
            }
        }
        ParagraphStyle.QUOTE -> {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(start = 4.dp), verticalAlignment = Alignment.Top) {
                Box(
                    Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.primary.copy(alpha = 0.55f))
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    annotated,
                    style = body.copy(color = colors.onSurfaceVariant, fontStyle = FontStyle.Italic),
                    modifier = Modifier.weight(1f).padding(vertical = 2.dp)
                )
            }
        }
        ParagraphStyle.NORMAL -> {
            val indent = (block.level.coerceIn(0, 4) * 16).dp
            Text(
                annotated,
                style = body,
                modifier = Modifier.fillMaxWidth().padding(start = indent)
            )
        }
    }
}

@Composable
private fun DocTable(block: DocBlock.Table) {
    val colors = MaterialTheme.colorScheme
    val rows = block.rows
    if (rows.isEmpty()) return
    var dialogCell by remember { mutableStateOf<String?>(null) }
    val shownRows = remember(rows) { if (rows.size > MAX_TABLE_ROWS) rows.subList(0, MAX_TABLE_ROWS) else rows }
    val colCount = remember(shownRows) { shownRows.maxOfOrNull { it.size } ?: 0 }
    if (colCount == 0) return
    val colWidths: List<Dp> = remember(shownRows, colCount) {
        List(colCount) { c ->
            var maxLen = 4
            for ((idx, r) in shownRows.withIndex()) {
                if (idx > 40) break
                val cell = r.getOrNull(c) ?: continue
                val text = cell.text
                val longest = text.split('\n').maxOfOrNull { it.length } ?: 0
                if (longest > maxLen) maxLen = longest
            }
            (maxLen.coerceAtMost(36) * 8.2f + 24f).dp
        }
    }
    val hScroll = rememberScrollState()
    SelectionContainer {
        Column {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f))
            ) {
                Column(Modifier.horizontalScroll(hScroll)) {
                    shownRows.forEachIndexed { r, row ->
                        val isHeader = block.headerRow && r == 0
                        Row(Modifier.height(IntrinsicSize.Min)) {
                            for (c in 0 until colCount) {
                                val cell = row.getOrNull(c)
                                val text = cell?.text ?: ""
                                val annotated = remember(cell, colors.surfaceVariant) { cell?.spans?.toAnnotatedString(colors.surfaceVariant) ?: AnnotatedString("") }
                                val bg = if (isHeader) colors.primaryContainer else Color.Transparent
                                val lineColor = colors.outlineVariant.copy(alpha = 0.5f)
                                Box(
                                    modifier = Modifier
                                        .width(colWidths[c])
                                        .fillMaxHeight()
                                        .background(bg)
                                        .drawBehind {
                                            drawLine(lineColor, Offset(size.width - 0.5f, 0f), Offset(size.width - 0.5f, size.height), 1f)
                                            if (r < shownRows.lastIndex) drawLine(lineColor, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1f)
                                        }
                                        .clickable(enabled = text.isNotEmpty()) { dialogCell = text }
                                        .padding(horizontal = 9.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        annotated,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            lineHeight = 21.sp,
                                            fontWeight = if (isHeader) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isHeader) colors.onPrimaryContainer else colors.onSurface
                                        ),
                                        maxLines = 6,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (rows.size > MAX_TABLE_ROWS) {
                Text(
                    "表格共 ${rows.size} 行，仅显示前 $MAX_TABLE_ROWS 行",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, top = 6.dp)
                )
            }
        }
    }
    dialogCell?.let { full ->
        CellTextDialog(title = "单元格内容", text = full, onDismiss = { dialogCell = null })
    }
}

/* ------------------------------- 图片 ------------------------------- */

private sealed interface ImageLoad {
    data object Loading : ImageLoad
    data class Ready(val bitmap: ImageBitmap) : ImageLoad
    data object Failed : ImageLoad
}

@Composable
private fun ImageView(block: DocBlock.Image) {
    val colors = MaterialTheme.colorScheme
    var fullScreen by remember { mutableStateOf(false) }
    var load by remember(block.path) { mutableStateOf<ImageLoad>(ImageLoad.Loading) }
    LaunchedEffect(block.path) {
        load = withContext(Dispatchers.IO) {
            val bmp = decodeSampledBitmap(block.path)
            if (bmp != null) ImageLoad.Ready(bmp.asImageBitmap()) else ImageLoad.Failed
        }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        when (val l = load) {
            is ImageLoad.Loading -> {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().height(140.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.dp)
                    }
                }
            }
            is ImageLoad.Failed -> {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("图片无法解码", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        block.caption?.takeIf { it.isNotBlank() }?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
            is ImageLoad.Ready -> {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        androidx.compose.foundation.Image(
                            bitmap = l.bitmap,
                            contentDescription = block.caption ?: "文档内嵌图片",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { fullScreen = true }
                                .padding(4.dp)
                        )
                    }
                }
                if (!block.caption.isNullOrBlank()) {
                    Spacer(Modifier.height(5.dp))
                    Text(block.caption, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                }
                if (fullScreen) {
                    ImageFullScreenDialog(bitmap = l.bitmap, onDismiss = { fullScreen = false })
                }
            }
        }
    }
}

@Composable
private fun ImageFullScreenDialog(bitmap: ImageBitmap, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        DialogImmersiveEffect()
        var zoom by remember(bitmap) { mutableStateOf(ZoomViewport()) }
        Box(Modifier.fillMaxSize().background(Color(0xFF000000))) {
            ZoomablePane(
                state = zoom,
                onStateChange = { zoom = it },
                contentSize = { vp -> fitWidthContentSize(vp, bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)) },
                maxZoom = 6f,
                modifier = Modifier.fillMaxSize()
            ) {
                androidx.compose.foundation.Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Surface(
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(10.dp),
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.45f)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭图片", tint = Color.White)
                }
            }
            Text(
                if (zoom.isZoomed) "${(zoom.zoom * 100).toInt()}% · 双击复位" else "双指缩放 · 双击放大",
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 22.dp),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.65f)
            )
        }
    }
}

private fun decodeSampledBitmap(path: String, maxDim: Int = 2048): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeFile(path, opts)
}.getOrNull()

/* ------------------------------- 表格工作簿 ------------------------------- */

@Composable
private fun SheetViewer(sheets: List<SheetData>) {
    val colors = MaterialTheme.colorScheme
    var selected by remember(sheets) { mutableStateOf(0) }
    var dialogCell by remember { mutableStateOf<Pair<String, String>?>(null) }
    val sheet = sheets[selected.coerceIn(0, sheets.lastIndex)]
    val hScroll = rememberScrollState()
    val sheetListState = remember(selected) { LazyListState() }
    LaunchedEffect(selected) { hScroll.scrollTo(0) }
    val rows = sheet.rows
    val maxRowCells = remember(rows) { rows.maxOfOrNull { it.size } ?: 0 }
    val rawCols = maxOf(sheet.colCount, maxRowCells)
    val colCount = rawCols.coerceAtMost(MAX_SHEET_COLUMNS)
    val colWidths: List<Dp> = remember(sheet, colCount) {
        List(colCount) { c ->
            var maxLen = 4
            for ((idx, r) in rows.withIndex()) {
                if (idx > 60) break
                val text = r.getOrNull(c) ?: continue
                val longest = text.split('\n').maxOfOrNull { it.length } ?: 0
                if (longest > maxLen) maxLen = longest
            }
            (maxLen.coerceAtMost(42) * 7.8f + 22f).dp
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            sheets.forEachIndexed { idx, s ->
                FilterChip(
                    selected = idx == selected,
                    onClick = {
                        selected = idx
                    },
                    label = { Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = if (idx == selected) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null
                )
            }
        }
        val info = buildString {
            append("${rows.size} 行 × $rawCols 列")
            if (rawCols > colCount) append(" · 仅显示前 $colCount 列")
            if (sheet.truncated) append(" · 内容已截断")
        }
        Text(
            info,
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp)
        )
        val rowHeaderWidth = 46.dp
        // 列号表头（与数据行共享同一个横向 ScrollState）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(hScroll)
                .background(colors.surfaceContainerLow)
                .height(IntrinsicSize.Min)
        ) {
            Box(
                modifier = Modifier
                    .width(rowHeaderWidth)
                    .fillMaxHeight()
                    .background(colors.surfaceContainerLow)
                    .padding(horizontal = 6.dp, vertical = 7.dp)
            ) {
                Text("#", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
            }
            for (c in 0 until colCount) {
                Box(Modifier.width(colWidths[c]).padding(horizontal = 8.dp, vertical = 7.dp)) {
                    Text(columnLetter(c), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = colors.primary)
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (rows.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text("这个工作表是空的", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            } else {
                LazyColumn(state = sheetListState, modifier = Modifier.fillMaxSize()) {
                    items(rows.size, key = { it }) { r ->
                        val row = rows[r]
                        val rowBg = if (r % 2 == 1) colors.surfaceContainerLow.copy(alpha = 0.5f) else Color.Transparent
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(hScroll)
                                .background(rowBg)
                                .height(IntrinsicSize.Min)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(rowHeaderWidth)
                                    .fillMaxHeight()
                                    .background(colors.surfaceContainerLow.copy(alpha = 0.85f))
                                    .padding(horizontal = 6.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    (r + 1).toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            for (c in 0 until colCount) {
                                val text = row.getOrNull(c).orEmpty()
                                Box(
                                    modifier = Modifier
                                        .width(colWidths[c])
                                        .fillMaxHeight()
                                        .clickable(enabled = text.isNotEmpty()) {
                                            dialogCell = (columnLetter(c) + (r + 1)) to text
                                        }
                                        .padding(horizontal = 8.dp, vertical = 7.dp)
                                ) {
                                    Text(
                                        text,
                                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp, color = colors.onSurface),
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.35f))
                    }
                }
            }
        }
    }
    dialogCell?.let { (ref, text) ->
        CellTextDialog(title = "单元格 $ref", text = text, onDismiss = { dialogCell = null })
    }
}

@Composable
private fun CellTextDialog(title: String, text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            SelectionContainer {
                Box(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(text, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

private fun columnLetter(index: Int): String {
    var n = index
    val sb = StringBuilder()
    while (n >= 0) {
        sb.append(('A' + n % 26))
        n = n / 26 - 1
    }
    return sb.reverse().toString()
}

/* ------------------------------- 幻灯片 ------------------------------- */

@Composable
private fun SlidesViewer(slides: List<SlideData>) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        items(slides.size, key = { slides[it].number }) { index ->
            val slide = slides[index]
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f))
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = CircleShape, color = colors.primary, modifier = Modifier.size(30.dp)) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    slide.number.toString(),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.onPrimary
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "第 ${index + 1} 页 · 共 ${slides.size} 页",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (!slide.title.isNullOrBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            slide.title,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, lineHeight = 30.sp),
                            color = colors.onSurface
                        )
                    }
                    if (slide.blocks.isEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "（此页没有可提取的文本或图片）",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant
                        )
                    } else {
                        Spacer(Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            slide.blocks.forEach { block ->
                                if (block is DocBlock.Heading) {
                                    Text(
                                        remember(block.spans, colors.surfaceVariant) { block.spans.toAnnotatedString(colors.surfaceVariant) },
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.onSurface
                                    )
                                } else {
                                    DocBlockView(block)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/* ------------------------------- 富文本 Span → AnnotatedString ------------------------------- */

internal fun List<Span>.toAnnotatedString(codeBackground: Color = Color.Unspecified): AnnotatedString = buildAnnotatedString {
    for (span in this@toAnnotatedString) {
        val decorations = ArrayList<TextDecoration>(2)
        if (span.underline) decorations.add(TextDecoration.Underline)
        if (span.strike) decorations.add(TextDecoration.LineThrough)
        val style = SpanStyle(
            fontWeight = if (span.bold) FontWeight.Bold else null,
            fontStyle = if (span.italic) FontStyle.Italic else null,
            textDecoration = if (decorations.isEmpty()) null else TextDecoration.combine(decorations),
            fontFamily = if (span.code) FontFamily.Monospace else null,
            background = if (span.code) codeBackground else Color.Unspecified,
            fontSize = if (span.superscript || span.subscript) 0.72.em else TextUnit.Unspecified,
            baselineShift = when {
                span.superscript -> BaselineShift.Superscript
                span.subscript -> BaselineShift.Subscript
                else -> null
            }
        )
        withStyle(style) { append(span.text) }
    }
}