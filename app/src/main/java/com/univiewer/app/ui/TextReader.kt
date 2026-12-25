package com.univiewer.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.univiewer.app.model.ReaderPrefs
import com.univiewer.app.model.SyntaxLanguage
import com.univiewer.app.text.CodeHighlighter
import com.univiewer.app.text.SearchHit
import com.univiewer.app.text.SyntaxToken
import com.univiewer.app.text.TokenType
import com.univiewer.app.ui.theme.LocalSyntaxColors
import com.univiewer.app.ui.theme.SyntaxColors
import com.univiewer.app.viewmodel.SearchState
import com.univiewer.app.viewmodel.TextState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * @param listState 纵向列表状态，由调用方持有：进入/退出全屏时组件树会重建，状态提升后才能保持当前阅读位置
 * @param hScroll 横向滚动状态，同样由调用方持有
 */
@Composable
fun TextReader(
    state: TextState,
    language: SyntaxLanguage,
    prefs: ReaderPrefs,
    modifier: Modifier = Modifier,
    listState: LazyListState = remember(state.page?.index) { LazyListState() },
    hScroll: ScrollState = rememberScrollState()
) {
    val page = state.page
    if (page == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
                Spacer(Modifier.height(12.dp))
                Text("正在解码文本…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }

    val colors = MaterialTheme.colorScheme
    val syntax = LocalSyntaxColors.current
    var tokenLines by remember(page, language) { mutableStateOf<List<List<SyntaxToken>>>(emptyList()) }
    LaunchedEffect(page, language) {
        tokenLines = withContext(Dispatchers.Default) {
            if (language == SyntaxLanguage.PLAIN) emptyList() else CodeHighlighter.highlightPage(language, page.lines)
        }
    }

    val search = state.search
    val currentHit = search.hits.getOrNull(search.current)
    val pageHits: Map<Int, List<Pair<Int, SearchHit>>> = remember(search.hits, page.index) {
        if (search.hits.isEmpty()) emptyMap()
        else search.hits.withIndex()
            .filter { it.value.page == page.index }
            .groupBy({ it.value.lineInPage }, { it.index to it.value })
    }

    val fontSize = prefs.fontSize
    val charWidth: Dp = (fontSize * 0.62f).dp
    val lineHeight = (fontSize * 1.5f).sp
    val maxLineLen = remember(page) { page.lines.maxOfOrNull { it.length } ?: 0 }
    val maxDigits = remember(page) { (page.firstLine + page.lines.size).toString().length.coerceAtLeast(3) }
    val gutter: Dp = if (prefs.showLineNumbers) charWidth * maxDigits + 22.dp else 0.dp
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val contentWidth: Dp = (gutter + charWidth * maxLineLen.coerceAtMost(1500) + 28.dp).coerceAtLeast(screenWidth)

    val baseStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = fontSize.sp,
        lineHeight = lineHeight,
        color = colors.onSurface
    )
    val lineNoStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = (fontSize - 2).coerceAtLeast(9).sp,
        lineHeight = lineHeight,
        color = colors.onSurfaceVariant.copy(alpha = 0.62f)
    )

    Box(modifier.fillMaxSize()) {
        SelectionContainer {
            if (prefs.wrapLines) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)
                ) {
                    items(page.lines.size) { index ->
                        val hits = pageHits[index].orEmpty()
                        val isCurrentLine = currentHit != null && currentHit.page == page.index && currentHit.lineInPage == index
                        val rowBg = if (isCurrentLine) colors.primaryContainer.copy(alpha = 0.42f) else Color.Transparent
                        val annotated = rememberLineAnnotated(
                            line = page.lines[index],
                            tokens = tokenLines.getOrNull(index).orEmpty(),
                            hits = hits,
                            currentIndex = search.current,
                            syntax = syntax,
                            otherHitBg = colors.tertiaryContainer,
                            currentHitBg = Color(0xFFFFD54F),
                            currentHitText = Color(0xFF241A00)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(rowBg)
                                .padding(vertical = 1.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            if (prefs.showLineNumbers) {
                                Text(
                                    text = (page.firstLine + index).toString(),
                                    modifier = Modifier
                                        .width(gutter)
                                        .padding(start = 10.dp, end = 8.dp),
                                    style = lineNoStyle,
                                    textAlign = TextAlign.End,
                                    maxLines = 1
                                )
                            }
                            Text(
                                text = annotated,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 14.dp),
                                style = baseStyle
                            )
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .horizontalScroll(hScroll)
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .requiredWidth(contentWidth)
                            .fillMaxHeight(),
                        contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)
                    ) {
                        items(page.lines.size) { index ->
                            val hits = pageHits[index].orEmpty()
                            val isCurrentLine = currentHit != null && currentHit.page == page.index && currentHit.lineInPage == index
                            val rowBg = if (isCurrentLine) colors.primaryContainer.copy(alpha = 0.42f) else Color.Transparent
                            val annotated = rememberLineAnnotated(
                                line = page.lines[index],
                                tokens = tokenLines.getOrNull(index).orEmpty(),
                                hits = hits,
                                currentIndex = search.current,
                                syntax = syntax,
                                otherHitBg = colors.tertiaryContainer,
                                currentHitBg = Color(0xFFFFD54F),
                                currentHitText = Color(0xFF241A00)
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(rowBg)
                                    .padding(vertical = 1.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                if (prefs.showLineNumbers) {
                                    Text(
                                        text = (page.firstLine + index).toString(),
                                        modifier = Modifier
                                            .width(gutter)
                                            .padding(start = 10.dp, end = 8.dp),
                                        style = lineNoStyle,
                                        textAlign = TextAlign.End,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                Text(
                                    text = annotated,
                                    modifier = Modifier.padding(end = 14.dp),
                                    style = baseStyle,
                                    softWrap = false,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        if (state.loading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }

        if (page.lines.size == 1 && page.lines[0].isEmpty() && !state.loading) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("这个文件没有文本内容", style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Text("可以切换到 HEX 查看原始字节", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant.copy(alpha = 0.8f))
            }
        }
    }
}

@Composable
private fun rememberLineAnnotated(
    line: String,
    tokens: List<SyntaxToken>,
    hits: List<Pair<Int, SearchHit>>,
    currentIndex: Int,
    syntax: SyntaxColors,
    otherHitBg: Color,
    currentHitBg: Color,
    currentHitText: Color
): AnnotatedString {
    return remember(line, tokens, hits, currentIndex, syntax, otherHitBg, currentHitBg, currentHitText) {
        buildAnnotatedString {
            append(line)
            if (line.isNotEmpty()) {
                for (t in tokens) {
                    val start = t.start.coerceIn(0, line.length)
                    val end = t.end.coerceIn(0, line.length)
                    if (end > start) addStyle(SpanStyle(color = syntax.colorFor(t.type)), start, end)
                }
                // 先画非当前命中，再画当前命中，保证当前项样式覆盖在最上层
                for ((hitIdx, hit) in hits) {
                    if (hitIdx == currentIndex) continue
                    val s = hit.column - 1
                    val e = (s + hit.length).coerceAtMost(line.length)
                    if (s in 0 until line.length && e > s) addStyle(SpanStyle(background = otherHitBg), s, e)
                }
                for ((hitIdx, hit) in hits) {
                    if (hitIdx != currentIndex) continue
                    val s = hit.column - 1
                    val e = (s + hit.length).coerceAtMost(line.length)
                    if (s in 0 until line.length && e > s) {
                        addStyle(SpanStyle(background = currentHitBg, color = currentHitText), s, e)
                    }
                }
            }
        }
    }
}

/**
 * 文本模式下的全文搜索栏：输入关键字回车搜索，展示命中计数、行列与上一个/下一个跳转。
 */
@Composable
fun TextSearchBar(
    search: SearchState,
    onQueryChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = search.query,
                onValueChange = onQueryChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                textStyle = MaterialTheme.typography.bodyMedium,
                placeholder = { Text("在当前编码下搜索全文", style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
                trailingIcon = {
                    if (search.searching) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else if (search.query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "清空", modifier = Modifier.size(18.dp))
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit(search.query) })
            )
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭搜索", tint = colors.onSurfaceVariant)
            }
        }
        when {
            search.searching -> {
                Text(
                    "正在搜索…",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 6.dp, top = 2.dp)
                )
            }
            search.hits.isNotEmpty() -> {
                val cur = search.hits.getOrNull(search.current)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 6.dp, top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${search.current + 1} / ${search.hits.size}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary
                    )
                    if (cur != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "第 ${cur.globalLine} 行 · 第 ${cur.column} 列",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (search.truncated) {
                        Text("已限制", style = MaterialTheme.typography.labelSmall, color = colors.error)
                        Spacer(Modifier.width(4.dp))
                    }
                    IconButton(onClick = onPrevious, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "上一个命中")
                    }
                    IconButton(onClick = onNext, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "下一个命中")
                    }
                }
                if (search.truncated) {
                    Text(
                        "结果较多：最多显示 ${com.univiewer.app.text.TextSearcher.MAX_HITS} 处，最多扫描前 ${com.univiewer.app.text.TextSearcher.MAX_PAGES} 页",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp, bottom = 2.dp)
                    )
                }
            }
            search.message != null -> {
                Text(
                    search.message,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.error,
                    modifier = Modifier.padding(start = 6.dp, top = 2.dp)
                )
            }
        }
    }
}