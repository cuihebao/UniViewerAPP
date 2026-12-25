@file:OptIn(ExperimentalMaterial3Api::class)

package com.univiewer.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ScreenLockLandscape
import androidx.compose.material.icons.rounded.ScreenLockPortrait
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.univiewer.app.hex.formatByteCount
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.univiewer.app.model.ReaderPrefs
import com.univiewer.app.model.RenderMode
import com.univiewer.app.model.SyntaxLanguage
import com.univiewer.app.text.TextEncoding
import com.univiewer.app.viewmodel.AppViewModel
import com.univiewer.app.viewmodel.DocState
import com.univiewer.app.viewmodel.TextState
import com.univiewer.app.viewmodel.ViewerState

@Composable
fun ViewerScreen(
    vm: AppViewModel,
    viewer: ViewerState,
    prefs: ReaderPrefs
) {
    val info = viewer.info
    val mode = viewer.mode
    val text = viewer.text
    var showEncodingSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showPageJump by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }
    // HEX 不在模式页签里：只有存在非 HEX 的主模式时，HEX 才是可从菜单进出的「附加视图」
    val exitHexTarget = info.modes.firstOrNull { it != RenderMode.HEX }
    // 横屏 / 全屏：只作用于文本（源码）查看，切换文档或离开页面时恢复
    var landscape by remember(info.cachePath) { mutableStateOf(false) }
    var fullscreen by remember(info.cachePath) { mutableStateOf(false) }
    // 重排文档（Word / Excel / 电子书等）的正文字号缩放：只放大文字（sp），边距 dp 不变
    var docScale by rememberSaveable(info.cachePath) { mutableFloatStateOf(1f) }

    val activity = LocalContext.current.findActivity()
    val view = LocalView.current

    LaunchedEffect(info.cachePath) {
        showEncodingSheet = false
        showSettingsSheet = false
        showPageJump = false
        landscape = false
        fullscreen = false
    }

    // 横屏查看：锁定为横屏（支持左右两个方向），关闭后交还系统自动旋转
    LaunchedEffect(landscape, activity) {
        val act = activity ?: return@LaunchedEffect
        act.requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // 全屏查看：隐藏状态栏 / 导航栏，从边缘滑动可临时呼出
    LaunchedEffect(fullscreen, activity) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        if (fullscreen) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // 离开当前文档（返回首页、切换文件）时恢复系统栏与旋转设置
    DisposableEffect(info.cachePath, activity) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.window?.let { w ->
                WindowCompat.getInsetsController(w, w.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // 文本滚动位置由本层持有：进出全屏会重建 TextReader，状态提升后才能停在原来的行
    val textPageIndex = text?.page?.index
    val textListState = remember(info.cachePath, textPageIndex) { LazyListState() }
    val textHScroll = remember(info.cachePath, textPageIndex) { ScrollState(0) }
    val textScrollToken = text?.scrollToken ?: 0
    val textTargetLine = text?.pageTargetLine
    val textLineCount = text?.page?.lines?.size ?: 0
    LaunchedEffect(info.cachePath, textPageIndex, textScrollToken) {
        if (textLineCount > 0) {
            val target = (textTargetLine ?: 0).coerceIn(0, textLineCount - 1)
            textListState.scrollToItem(target)
        }
        textHScroll.scrollTo(0)
    }
    LaunchedEffect(prefs.wrapLines) { textHScroll.scrollTo(0) }

    val searchActive = mode == RenderMode.TEXT && text?.search?.active == true
    // 系统返回键：全屏时先退出全屏，搜索打开时先退出搜索，否则关闭当前文档回到首页（不直接退出 App）
    BackHandler(enabled = true) {
        when {
            fullscreen -> fullscreen = false
            searchActive -> vm.closeSearch()
            mode == RenderMode.HEX && exitHexTarget != null -> vm.setMode(exitHexTarget)
            else -> vm.closeDocument()
        }
    }

    if (fullscreen && mode == RenderMode.TEXT) {
        TextFullscreenView(
            text = text,
            language = info.language,
            prefs = prefs,
            listState = textListState,
            hScroll = textHScroll,
            landscape = landscape,
            onToggleLandscape = { landscape = !landscape },
            onExit = { fullscreen = false },
            onPrevPage = { if (text != null) vm.loadTextPage(text.pageIndex - 1) },
            onNextPage = { if (text != null) vm.loadTextPage(text.pageIndex + 1) }
        )
        return
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            info.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${info.formatLabel} · ${formatByteCount(info.size)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = vm::closeDocument) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (mode == RenderMode.TEXT && text != null && text.page != null) {
                        IconButton(onClick = { if (searchActive) vm.closeSearch() else vm.openSearch() }) {
                            Icon(
                                if (searchActive) Icons.Rounded.Close else Icons.Rounded.Search,
                                contentDescription = if (searchActive) "关闭搜索" else "搜索全文"
                            )
                        }
                    }
                    if (mode == RenderMode.TEXT) {
                        IconButton(onClick = { landscape = !landscape }) {
                            Icon(
                                if (landscape) Icons.Rounded.ScreenLockPortrait else Icons.Rounded.ScreenLockLandscape,
                                contentDescription = if (landscape) "退出横屏" else "横屏查看"
                            )
                        }
                        IconButton(onClick = { fullscreen = true }) {
                            Icon(Icons.Rounded.Fullscreen, contentDescription = "全屏查看")
                        }
                        IconButton(onClick = { showSettingsSheet = true }) {
                            Icon(Icons.Rounded.Tune, contentDescription = "阅读设置")
                        }
                    }
                    Box {
                        IconButton(onClick = { showOverflow = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "更多")
                        }
                        DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                            if (mode == RenderMode.HEX) {
                                DropdownMenuItem(
                                    text = { Text("退出 HEX 查看") },
                                    enabled = exitHexTarget != null,
                                    onClick = {
                                        showOverflow = false
                                        exitHexTarget?.let { vm.setMode(it) }
                                    }
                                )
                            } else {
                                DropdownMenuItem(
                                    text = { Text("HEX 十六进制查看") },
                                    onClick = {
                                        showOverflow = false
                                        vm.setMode(RenderMode.HEX)
                                    }
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (info.modes.size > 1) {
                ModeSwitcher(modes = info.modes, current = mode, onSelect = vm::setMode)
            }
            // HEX 不再占用模式页签，由顶栏「⋮」菜单进入；进入后在顶部给出提示条与退出入口
            if (mode == RenderMode.HEX && exitHexTarget != null) {
                HexModeBanner(onExit = { vm.setMode(exitHexTarget) })
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (mode) {
                    RenderMode.TEXT -> {
                        if (text == null) {
                            CenterLoading("正在准备文本解码…")
                        } else {
                            Column(Modifier.fillMaxSize()) {
                                if (text.search.active) {
                                    TextSearchBar(
                                        search = text.search,
                                        onQueryChange = vm::updateSearchQuery,
                                        onSubmit = vm::submitSearch,
                                        onPrevious = vm::previousHit,
                                        onNext = vm::nextHit,
                                        onClose = vm::closeSearch
                                    )
                                }
                                TextReader(
                                    state = text,
                                    language = info.language,
                                    prefs = prefs,
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    listState = textListState,
                                    hScroll = textHScroll
                                )
                                if (text.page != null) {
                                    TextBottomBar(
                                        text = text,
                                        onEncodingClick = { showEncodingSheet = true },
                                        onPrevPage = { vm.loadTextPage(text.pageIndex - 1) },
                                        onNextPage = { vm.loadTextPage(text.pageIndex + 1) },
                                        onJumpPage = { showPageJump = true }
                                    )
                                }
                            }
                        }
                    }
                    RenderMode.DOCUMENT -> {
                        val base = LocalDensity.current
                        // 通过 LocalDensity.fontScale 统一放大/缩小 DocumentViewer 里所有 sp 字号（正文、表格、工作表）
                        val scaled = remember(base.density, base.fontScale, docScale) {
                            Density(density = base.density, fontScale = base.fontScale * docScale)
                        }
                        CompositionLocalProvider(LocalDensity provides scaled) {
                            DocumentViewer(
                                state = viewer.doc,
                                onRetry = vm::retryDocument,
                                onOpenAsHex = { vm.setMode(RenderMode.HEX) },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        // 原版式（Word 页面 / Excel 网格 / 幻灯片画布）随页面等比缩放，不适用正文字号缩放；
                        // 仅在重排文字视图（旧格式 .doc/.xls/.ppt/.odt 等）才显示 A−/A＋ 胶囊
                        val docReady = viewer.doc as? DocState.Ready
                        val docCanvasOnly = docReady?.doc?.let { d ->
                            d.canvasSlides.isNotEmpty() || d.wordCanvas != null || d.sheetGrids.isNotEmpty()
                        } ?: false
                        if (docReady != null && !docCanvasOnly) {
                            DocFontScalePill(
                                scale = docScale,
                                onScaleChange = { docScale = it },
                                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 14.dp)
                            )
                        }
                    }
                    RenderMode.HEX -> {
                        val hex = viewer.hex
                        if (hex == null) {
                            CenterLoading("正在准备字节视图…")
                        } else {
                            HexViewer(
                                hex = hex,
                                onLoadPage = vm::loadHexPage,
                                onJump = vm::jumpHexToOffset,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    RenderMode.PDF -> PdfViewer(
                        state = viewer.pdf,
                        filePath = info.cachePath,
                        pageIndex = viewer.pdfPage,
                        onPageChange = vm::setPdfPage,
                        onRetry = vm::retryPdf,
                        onOpenAsHex = { vm.setMode(RenderMode.HEX) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }

    if (showEncodingSheet && text != null) {
        EncodingSheet(
            text = text,
            onSelect = { enc ->
                showEncodingSheet = false
                vm.setEncoding(enc)
            },
            onDismiss = { showEncodingSheet = false }
        )
    }
    if (showSettingsSheet) {
        ReaderSettingsSheet(
            prefs = prefs,
            onFontSize = vm::setFontSize,
            onToggleWrap = vm::toggleWrap,
            onToggleLineNumbers = vm::toggleLineNumbers,
            onReset = vm::resetPrefs,
            onDismiss = { showSettingsSheet = false }
        )
    }
    if (showPageJump && text != null) {
        TextPageJumpDialog(
            pageIndex = text.pageIndex,
            pageCount = text.pageCount,
            onDismiss = { showPageJump = false },
            onConfirm = { target ->
                showPageJump = false
                vm.loadTextPage(target)
            }
        )
    }
}

/** 从 Compose 的 Context 链里取宿主 Activity（用于切换横竖屏与隐藏系统栏） */
internal fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/**
 * 文本 / 源码的全屏查看：只保留正文，右上角悬浮「横竖屏切换」与「退出全屏」，
 * 多页文件在底部悬浮翻页条；系统状态栏、导航栏、标题栏、底栏全部隐藏。
 */
@Composable
private fun TextFullscreenView(
    text: TextState?,
    language: SyntaxLanguage,
    prefs: ReaderPrefs,
    listState: LazyListState,
    hScroll: ScrollState,
    landscape: Boolean,
    onToggleLandscape: () -> Unit,
    onExit: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(colors.background)) {
        val page = text?.page
        val multiPage = page != null && text.pageCount > 1
        if (text == null) {
            CenterLoading("正在准备文本解码…")
        } else {
            // 给悬浮按钮 / 翻页条让出空间，避免遮住正文
            TextReader(
                state = text,
                language = language,
                prefs = prefs,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 62.dp, bottom = if (multiPage) 84.dp else 0.dp),
                listState = listState,
                hScroll = hScroll
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 10.dp, end = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(shape = CircleShape, color = colors.surfaceContainerHighest.copy(alpha = 0.9f), shadowElevation = 3.dp) {
                IconButton(onClick = onToggleLandscape) {
                    Icon(
                        if (landscape) Icons.Rounded.ScreenLockPortrait else Icons.Rounded.ScreenLockLandscape,
                        contentDescription = if (landscape) "退出横屏" else "横屏查看"
                    )
                }
            }
            Surface(shape = CircleShape, color = colors.surfaceContainerHighest.copy(alpha = 0.9f), shadowElevation = 3.dp) {
                IconButton(onClick = onExit) {
                    Icon(Icons.Rounded.FullscreenExit, contentDescription = "退出全屏")
                }
            }
        }

        if (multiPage) {
            val firstLine = page.firstLine
            val lastLine = firstLine + (page.lines.size - 1).coerceAtLeast(0)
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp),
                shape = RoundedCornerShape(50),
                color = colors.surfaceContainerHighest.copy(alpha = 0.9f),
                shadowElevation = 3.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onPrevPage,
                        enabled = text.pageIndex > 0 && !text.loading
                    ) { Icon(Icons.Rounded.ChevronLeft, contentDescription = "上一页") }
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 4.dp)) {
                        Text(
                            "${text.pageIndex + 1} / ${text.pageCount}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface
                        )
                        Text(
                            "第 $firstLine–$lastLine 行",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onNextPage,
                        enabled = text.pageIndex < text.pageCount - 1 && !text.loading
                    ) { Icon(Icons.Rounded.ChevronRight, contentDescription = "下一页") }
                }
            }
        }
    }
}

/** HEX 原始字节模式提示条：HEX 由顶栏菜单进入，这里提示当前状态并提供退出入口 */
@Composable
private fun HexModeBanner(onExit: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.secondaryContainer.copy(alpha = 0.8f)
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "正在以 HEX 原始字节查看",
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSecondaryContainer,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onExit) { Text("退出 HEX") }
        }
    }
}

@Composable
private fun ModeSwitcher(modes: List<RenderMode>, current: RenderMode, onSelect: (RenderMode) -> Unit) {
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp)
    ) {
        modes.forEachIndexed { index, m ->
            SegmentedButton(
                selected = m == current,
                onClick = { onSelect(m) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                label = { Text(m.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            )
        }
    }
}

/** 重排文档的正文字号缩放胶囊：A− / 百分比（点按复位 100%）/ A＋，范围 70%–220% */
@Composable
private fun DocFontScalePill(
    scale: Float,
    onScaleChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = colors.surfaceContainerHighest.copy(alpha = 0.94f),
        shadowElevation = 4.dp,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f))
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) {
            IconButton(
                onClick = { onScaleChange((scale - 0.1f).coerceAtLeast(0.7f)) },
                enabled = scale > 0.71f,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(Icons.Rounded.Remove, contentDescription = "缩小正文", modifier = Modifier.size(18.dp))
            }
            Text(
                "${(scale * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                modifier = Modifier
                    .clickable(enabled = scale != 1f) { onScaleChange(1f) }
                    .padding(horizontal = 6.dp, vertical = 8.dp)
            )
            IconButton(
                onClick = { onScaleChange((scale + 0.1f).coerceAtMost(2.2f)) },
                enabled = scale < 2.19f,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "放大正文", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun CenterLoading(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(12.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TextBottomBar(
    text: TextState,
    onEncodingClick: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onJumpPage: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val firstLine = text.page?.firstLine ?: 0
    val lastLine = firstLine + ((text.page?.lines?.size ?: 1) - 1).coerceAtLeast(0)
    Surface(color = colors.surfaceContainer, tonalElevation = 2.dp, shadowElevation = 4.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                onClick = onEncodingClick,
                shape = RoundedCornerShape(50),
                color = colors.secondaryContainer
            ) {
                Row(Modifier.padding(horizontal = 11.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text.resolved.encoding.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSecondaryContainer
                    )
                    if (text.resolved.hasBom) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "BOM",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                            color = colors.onSecondaryContainer.copy(alpha = 0.75f)
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "${text.resolved.source} · 第 $firstLine–$lastLine 行",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onPrevPage, enabled = text.pageIndex > 0 && !text.loading) {
                Icon(Icons.Rounded.ChevronLeft, contentDescription = "上一页")
            }
            TextButton(
                onClick = onJumpPage,
                enabled = text.pageCount > 1,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Text(
                    "${text.pageIndex + 1} / ${text.pageCount}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            IconButton(onClick = onNextPage, enabled = text.pageIndex < text.pageCount - 1 && !text.loading) {
                Icon(Icons.Rounded.ChevronRight, contentDescription = "下一页")
            }
        }
    }
}

@Composable
private fun EncodingSheet(text: TextState, onSelect: (TextEncoding) -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text("选择文本编码", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            val bom = if (text.resolved.hasBom) " · 含 BOM" else ""
            Text(
                "当前识别：${text.resolved.encoding.label}（${text.resolved.source}$bom）",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                items(TextEncoding.entries.size, key = { TextEncoding.entries[it].name }) { index ->
                    val enc = TextEncoding.entries[index]
                    val selected = text.choice == enc
                    val hint = if (enc == TextEncoding.AUTO) {
                        "根据 BOM 与字节特征推断 · 当前识别为 ${text.resolved.encoding.label}"
                    } else enc.hint
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !text.loading && !selected) { onSelect(enc) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected, onClick = null, enabled = !text.loading)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                enc.label,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = colors.onSurface
                            )
                            Text(hint, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        }
                        if (selected) {
                            Icon(Icons.Rounded.Check, contentDescription = "当前编码", tint = colors.primary, modifier = Modifier.size(20.dp))
                        }
                    }
                    if (index < TextEncoding.entries.lastIndex) {
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "切换编码后会按比例保留当前阅读位置，搜索状态会清空；大文件按页解码，不受整体大小限制。",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(22.dp))
        }
    }
}

@Composable
private fun ReaderSettingsSheet(
    prefs: ReaderPrefs,
    onFontSize: (Int) -> Unit,
    onToggleWrap: () -> Unit,
    onToggleLineNumbers: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val previewScroll = rememberScrollState()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text("阅读设置", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(previewScroll, enabled = !prefs.wrapLines)
                        .padding(12.dp)
                ) {
                    Text(
                        "fun main() { println(\"UniViewer · 万能文档查看器\") }",
                        fontFamily = FontFamily.Monospace,
                        fontSize = prefs.fontSize.sp,
                        lineHeight = (prefs.fontSize * 1.5f).sp,
                        color = colors.onSurface,
                        softWrap = prefs.wrapLines,
                        maxLines = if (prefs.wrapLines) 4 else 1,
                        modifier = if (prefs.wrapLines) Modifier.fillMaxWidth() else Modifier
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("字号", style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                    Text("${prefs.fontSize} sp · 范围 9–26", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                IconButton(onClick = { onFontSize(prefs.fontSize - 1) }, enabled = prefs.fontSize > 9) {
                    Icon(Icons.Rounded.Remove, contentDescription = "减小字号")
                }
                Text(
                    prefs.fontSize.toString(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(min = 30.dp)
                )
                IconButton(onClick = { onFontSize(prefs.fontSize + 1) }, enabled = prefs.fontSize < 26) {
                    Icon(Icons.Rounded.Add, contentDescription = "增大字号")
                }
            }
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onToggleWrap() }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("自动换行", style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                    Text("长行折到下一行显示，无需左右滑动", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                Switch(checked = prefs.wrapLines, onCheckedChange = { onToggleWrap() })
            }
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onToggleLineNumbers() }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("显示行号", style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                    Text("在左侧显示全文连续行号", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                Switch(checked = prefs.showLineNumbers, onCheckedChange = { onToggleLineNumbers() })
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onReset) { Text("恢复默认") }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun TextPageJumpDialog(
    pageIndex: Int,
    pageCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    var input by remember { mutableStateOf((pageIndex + 1).toString()) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("跳转到页") },
        text = {
            Column {
                Text(
                    "文件按字节切页，输入页码（1 – $pageCount）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; error = null },
                    singleLine = true,
                    isError = error != null,
                    supportingText = { Text(error ?: "当前第 ${pageIndex + 1} 页，共 $pageCount 页") },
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