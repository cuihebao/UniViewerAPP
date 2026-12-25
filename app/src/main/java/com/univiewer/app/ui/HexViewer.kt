package com.univiewer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.univiewer.app.hex.FileSignature
import com.univiewer.app.hex.HexLoader
import com.univiewer.app.hex.formatByteCount
import com.univiewer.app.hex.formatHexOffset
import com.univiewer.app.hex.parseHexOffsetInput
import com.univiewer.app.viewmodel.HexState

@Composable
fun HexViewer(
    hex: HexState,
    onLoadPage: (Int) -> Unit,
    onJump: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val page = hex.page
    val pageCount = page?.pageCount ?: HexLoader.pageCount(hex.totalSize)
    var showJump by remember { mutableStateOf(false) }

    if (page == null && hex.loading) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
                Spacer(Modifier.height(12.dp))
                Text("正在读取字节…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }

    Column(modifier.fillMaxSize()) {
        SignatureCard(signature = hex.signature, totalSize = hex.totalSize)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (hex.rows.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        if (hex.totalSize == 0L) "空文件（0 字节）" else "没有可显示的字节",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                HexRowList(hex)
            }
            if (hex.loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter))
            }
        }
        HexBottomBar(
            pageIndex = hex.pageIndex,
            pageCount = pageCount,
            totalSize = hex.totalSize,
            startOffset = page?.startOffset ?: 0L,
            endOffset = page?.endOffset ?: 0L,
            onPrev = { onLoadPage(hex.pageIndex - 1) },
            onNext = { onLoadPage(hex.pageIndex + 1) },
            onJumpClick = { showJump = true }
        )
    }

    if (showJump) {
        HexJumpDialog(
            totalSize = hex.totalSize,
            onDismiss = { showJump = false },
            onConfirm = { offset ->
                showJump = false
                onJump(offset)
            }
        )
    }
}

@Composable
private fun SignatureCard(signature: FileSignature?, totalSize: Long) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 8.dp),
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f))
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Surface(shape = RoundedCornerShape(12.dp), color = colors.primaryContainer, modifier = Modifier.size(38.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Fingerprint, contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(21.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        signature?.name ?: "正在识别文件指纹…",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        formatByteCount(totalSize),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant
                    )
                }
                if (signature != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(signature.detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "文件头  ${signature.headerHex}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun HexRowList(hex: HexState) {
    val colors = MaterialTheme.colorScheme
    val hScroll = rememberScrollState()
    val rows = hex.rows
    val focus = hex.focusOffset
    val listState = remember(hex.pageIndex) { LazyListState() }
    LaunchedEffect(hex.page, focus, rows.size) {
        val page = hex.page ?: return@LaunchedEffect
        val target = if (focus != null && focus >= page.startOffset) {
            ((focus - page.startOffset) / HexLoader.ROW_BYTES).toInt()
        } else 0
        if (rows.isNotEmpty()) listState.scrollToItem(target.coerceIn(0, rows.lastIndex))
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 4.dp)) {
            Text(
                "OFFSET",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.width(82.dp)
            )
            Text(
                "HEX · 每行 16 字节",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant.copy(alpha = 0.7f)
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 8.dp)
        ) {
            items(rows.size, key = { rows[it].offset }) { index ->
                val row = rows[index]
                val focused = focus != null && focus >= row.offset && focus < row.offset + row.hex.size
                val rowBg = when {
                    focused -> colors.primaryContainer.copy(alpha = 0.55f)
                    index % 2 == 1 -> colors.surfaceContainerLow.copy(alpha = 0.7f)
                    else -> Color.Transparent
                }
                val hexText = remember(row.hex) {
                    val full = row.hex.chunked(8).joinToString("  ") { it.joinToString(" ") }
                    // 末行不足 16 字节时用不换行空格补齐宽度，保证所有行共享横向滚动状态时最大滚动量一致
                    full + "\u00A0".repeat((48 - full.length).coerceAtLeast(0))
                }
                val asciiText = remember(row.ascii) {
                    buildString {
                        row.ascii.forEachIndexed { i, c ->
                            append(c)
                            if (i == 7) append(' ')
                        }
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(rowBg)
                        .padding(vertical = 3.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            formatHexOffset(row.offset),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 17.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.primary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.width(82.dp)
                        )
                        Box(Modifier.weight(1f).horizontalScroll(hScroll)) {
                            Text(
                                hexText,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = colors.onSurface,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp)) {
                        Spacer(Modifier.width(82.dp))
                        Text(
                            asciiText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            letterSpacing = 1.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HexBottomBar(
    pageIndex: Int,
    pageCount: Int,
    totalSize: Long,
    startOffset: Long,
    endOffset: Long,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onJumpClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer, tonalElevation = 2.dp, shadowElevation = 4.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "第 ${pageIndex + 1} / $pageCount 页",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface
                )
                Text(
                    "${formatHexOffset(startOffset)} – ${formatHexOffset((endOffset - 1).coerceAtLeast(0))}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(onClick = onJumpClick, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("跳转偏移")
            }
            IconButton(onClick = onPrev, enabled = pageIndex > 0) {
                Icon(Icons.Rounded.ChevronLeft, contentDescription = "上一页")
            }
            IconButton(onClick = onNext, enabled = pageIndex < pageCount - 1) {
                Icon(Icons.Rounded.ChevronRight, contentDescription = "下一页")
            }
        }
    }
}

@Composable
private fun HexJumpDialog(totalSize: Long, onDismiss: () -> Unit, onConfirm: (Long) -> Unit) {
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val maxOffset = (totalSize - 1).coerceAtLeast(0)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("跳转到字节偏移") },
        text = {
            Column {
                Text(
                    "输入十六进制（如 0x1A0）或十进制偏移，范围 0 – ${formatHexOffset(maxOffset)}。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; error = null },
                    singleLine = true,
                    isError = error != null,
                    placeholder = { Text("例如 0x200") },
                    supportingText = { Text(error ?: "字节偏移从 0 开始") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val parsed = parseHexOffsetInput(input, totalSize)
                if (parsed == null) {
                    error = "偏移无效，请输入 0 – ${formatHexOffset(maxOffset)} 之间的数值"
                } else {
                    onConfirm(parsed)
                }
            }) { Text("跳转") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
