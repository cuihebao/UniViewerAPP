package com.univiewer.app.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.univiewer.app.data.FileImporter
import com.univiewer.app.data.FileTypeDetector
import com.univiewer.app.data.RecentStore
import com.univiewer.app.data.SettingsStore
import com.univiewer.app.doc.DocumentParseException
import com.univiewer.app.doc.StructuredParser
import com.univiewer.app.hex.HexLoader
import com.univiewer.app.hex.HexPage
import com.univiewer.app.hex.HexRow
import com.univiewer.app.hex.MagicDetector
import com.univiewer.app.hex.FileSignature
import com.univiewer.app.hex.buildHexRows
import com.univiewer.app.model.FileInfo
import com.univiewer.app.model.RecentFile
import com.univiewer.app.model.ReaderPrefs
import com.univiewer.app.model.RenderMode
import com.univiewer.app.model.StructuredDoc
import com.univiewer.app.model.TextPage
import com.univiewer.app.text.PagedTextDocument
import com.univiewer.app.text.ResolvedEncoding
import com.univiewer.app.text.SearchHit
import com.univiewer.app.text.TextEncoding
import com.univiewer.app.text.TextSearcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// UI 状态模型
// ---------------------------------------------------------------------------

data class SearchState(
    val active: Boolean = false,
    val query: String = "",
    val searching: Boolean = false,
    val searched: Boolean = false,
    val hits: List<SearchHit> = emptyList(),
    val current: Int = -1,
    val truncated: Boolean = false,
    val scannedPages: Int = 0,
    val message: String? = null
)

data class TextState(
    val choice: TextEncoding = TextEncoding.AUTO,
    val resolved: ResolvedEncoding,
    val pageIndex: Int = 0,
    val pageCount: Int = 0,
    val page: TextPage? = null,
    val loading: Boolean = true,
    /** 页内需要滚动到的目标行（0 基）；null 表示滚到页首。 */
    val pageTargetLine: Int? = null,
    /** 每次需要强制滚动（翻页 / 命中跳转）时自增。 */
    val scrollToken: Int = 0,
    val search: SearchState = SearchState()
)

sealed interface DocState {
    data object Idle : DocState
    data object Loading : DocState
    data class Ready(val doc: StructuredDoc) : DocState
    data class Error(val message: String) : DocState
}

data class HexState(
    val pageIndex: Int = 0,
    val page: HexPage? = null,
    val rows: List<HexRow> = emptyList(),
    val signature: FileSignature? = null,
    val totalSize: Long = 0L,
    val focusOffset: Long? = null,
    val loading: Boolean = true
)

sealed interface PdfState {
    data object Idle : PdfState
    data object Loading : PdfState
    data class Ready(val pageCount: Int) : PdfState
    data class Error(val message: String) : PdfState
}

data class ViewerState(
    val info: FileInfo,
    val mode: RenderMode,
    val text: TextState? = null,
    val doc: DocState = DocState.Idle,
    val hex: HexState? = null,
    val pdf: PdfState = PdfState.Idle,
    val pdfPage: Int = 0
)

data class AppState(
    val recents: List<RecentFile> = emptyList(),
    val prefs: ReaderPrefs = ReaderPrefs(),
    val viewer: ViewerState? = null,
    val importing: Boolean = false,
    val message: String? = null
)

// ---------------------------------------------------------------------------
// ViewModel
// ---------------------------------------------------------------------------

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val recentStore = RecentStore(app)
    private val settingsStore = SettingsStore(app)
    private val importer = FileImporter(app)

    private val _state = MutableStateFlow(
        AppState(recents = recentStore.load(), prefs = settingsStore.loadPrefs())
    )
    val state: StateFlow<AppState> = _state.asStateFlow()

    /** 每次打开/关闭文档自增，用于丢弃旧文档遗留的异步结果。 */
    private var generation = 0
    private var textDoc: PagedTextDocument? = null
    private var encodingChoice: TextEncoding = TextEncoding.AUTO
    private var pageJob: Job? = null
    private var searchJob: Job? = null
    private var docJob: Job? = null
    private var pdfJob: Job? = null
    private var hexJob: Job? = null
    private var openJob: Job? = null

    private val importLock = kotlinx.coroutines.sync.Mutex()

    // ------------------------------------------------------------------ open / close

    fun openUri(uri: Uri) {
        val token = ++generation
        openJob?.cancel()
        pageJob?.cancel()
        searchJob?.cancel()
        docJob?.cancel()
        pdfJob?.cancel()
        hexJob?.cancel()
        textDoc = null
        encodingChoice = TextEncoding.AUTO

        // 导入会重建缓存目录，先撤下旧文档界面，避免旧文档读到被替换的缓存文件
        _state.update { it.copy(viewer = null, importing = true, message = null) }

        openJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    importLock.withLock {
                        // 先尝试保留持久读取权限，便于从“最近打开”再次进入
                        runCatching {
                            getApplication<Application>().contentResolver.takePersistableUriPermission(
                                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                        val imported = importer.import(uri)
                        val detected = FileTypeDetector.detect(imported.file, imported.name)
                        FileInfo(
                            name = imported.name,
                            size = imported.size,
                            extension = imported.extension,
                            kind = detected.kind,
                            formatLabel = detected.label,
                            language = detected.language,
                            modes = detected.modes,
                            cachePath = imported.file.absolutePath
                        )
                    }
                }
            }
            if (token != generation) return@launch
            val info = result.getOrNull()
            if (info == null) {
                val msg = result.exceptionOrNull()?.let { it.message?.takeIf(String::isNotBlank) ?: it.javaClass.simpleName } ?: "未知错误"
                removeRecentInternal(uri.toString())
                _state.update { it.copy(importing = false, message = "打开失败：$msg") }
                return@launch
            }
            recordRecent(uri, info)
            val mode = info.modes.firstOrNull() ?: RenderMode.HEX
            _state.update {
                it.copy(
                    importing = false,
                    viewer = ViewerState(info = info, mode = mode)
                )
            }
            ensureModeLoaded(mode, info, token)
        }
    }

    fun closeDocument() {
        generation++
        openJob?.cancel()
        pageJob?.cancel()
        searchJob?.cancel()
        docJob?.cancel()
        pdfJob?.cancel()
        hexJob?.cancel()
        textDoc = null
        encodingChoice = TextEncoding.AUTO
        _state.update { it.copy(viewer = null, importing = false, message = null) }
    }

    private fun recordRecent(uri: Uri, info: FileInfo) {
        val item = RecentFile(
            uri = uri.toString(),
            name = info.name,
            size = info.size,
            lastOpened = System.currentTimeMillis(),
            extension = info.extension
        )
        val updated = (listOf(item) + _state.value.recents.filter { it.uri != item.uri }).take(MAX_RECENTS)
        _state.update { it.copy(recents = updated) }
        persistRecents(updated)
    }

    private fun removeRecentInternal(uri: String) {
        val updated = _state.value.recents.filter { it.uri != uri }
        if (updated.size != _state.value.recents.size) {
            _state.update { it.copy(recents = updated) }
            persistRecents(updated)
        }
    }

    private fun persistRecents(list: List<RecentFile>) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { recentStore.save(list) }
        }
    }

    fun removeRecent(uri: String) = removeRecentInternal(uri)

    fun clearRecents() {
        _state.update { it.copy(recents = emptyList()) }
        persistRecents(emptyList())
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    // ------------------------------------------------------------------ mode / lazy loaders

    private fun ensureModeLoaded(mode: RenderMode, info: FileInfo, token: Int) {
        when (mode) {
            RenderMode.TEXT -> ensureTextLoaded(info, token)
            RenderMode.DOCUMENT -> ensureDocLoaded(info, token)
            RenderMode.HEX -> ensureHexLoaded(info, token)
            RenderMode.PDF -> ensurePdfLoaded(info, token)
        }
    }

    fun setMode(mode: RenderMode) {
        val viewer = _state.value.viewer ?: return
        if (viewer.mode == mode) return
        // HEX 是独立的字节视图入口（顶栏菜单 / 解析失败兜底），不属于 info.modes 页签，始终允许切换
        if (mode != RenderMode.HEX && mode !in viewer.info.modes) return
        _state.update { st -> st.copy(viewer = st.viewer?.copy(mode = mode)) }
        ensureModeLoaded(mode, viewer.info, generation)
    }

    // ------------------------------------------------------------------ text

    private fun ensureTextLoaded(info: FileInfo, token: Int) {
        if (_state.value.viewer?.text != null) return
        val placeholder = ResolvedEncoding(TextEncoding.AUTO, 0, false, "正在识别编码…")
        _state.update { st ->
            st.copy(viewer = st.viewer?.copy(text = TextState(resolved = placeholder, loading = true)))
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val doc = PagedTextDocument.open(File(info.cachePath), encodingChoice)
                    val page = doc.loadPage(0)
                    doc to page
                }
            }
            if (token != generation) return@launch
            result.onSuccess { (doc, page) ->
                textDoc = doc
                _state.update { st ->
                    st.copy(
                        viewer = st.viewer?.copy(
                            text = TextState(
                                choice = encodingChoice,
                                resolved = doc.resolved,
                                pageIndex = 0,
                                pageCount = doc.pageCount,
                                page = page,
                                loading = false,
                                pageTargetLine = null,
                                scrollToken = 1
                            )
                        )
                    )
                }
            }.onFailure { e ->
                _state.update { st ->
                    st.copy(
                        message = "读取文本失败：${friendly(e)}",
                        viewer = st.viewer?.copy(
                            text = TextState(resolved = placeholder, loading = false)
                        )
                    )
                }
            }
        }
    }

    fun setEncoding(newChoice: TextEncoding) {
        val viewer = _state.value.viewer ?: return
        val text = viewer.text ?: return
        if (text.choice == newChoice && !text.loading) return
        if (text.loading) return
        val token = generation
        val oldIndex = text.pageIndex
        val oldCount = text.pageCount
        searchJob?.cancel()
        pageJob?.cancel()
        _state.update { st ->
            st.copy(
                viewer = st.viewer?.copy(
                    text = st.viewer?.text?.copy(loading = true, search = SearchState())
                )
            )
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val doc = PagedTextDocument.open(File(viewer.info.cachePath), newChoice)
                    val target = if (oldCount > 1) {
                        ((oldIndex.toDouble() / (oldCount - 1)) * (doc.pageCount - 1)).roundToInt().coerceIn(0, doc.pageCount - 1)
                    } else 0
                    Triple(doc, doc.loadPage(target), target)
                }
            }
            if (token != generation) return@launch
            result.onSuccess { (doc, page, target) ->
                textDoc = doc
                encodingChoice = newChoice
                _state.update { st ->
                    st.copy(
                        viewer = st.viewer?.copy(
                            text = st.viewer?.text?.copy(
                                choice = newChoice,
                                resolved = doc.resolved,
                                pageIndex = target,
                                pageCount = doc.pageCount,
                                page = page,
                                loading = false,
                                pageTargetLine = null,
                                scrollToken = (st.viewer.text?.scrollToken ?: 0) + 1,
                                search = SearchState()
                            )
                        )
                    )
                }
            }.onFailure { e ->
                _state.update { st ->
                    st.copy(
                        message = "切换编码失败：${friendly(e)}",
                        viewer = st.viewer?.copy(text = st.viewer?.text?.copy(loading = false))
                    )
                }
            }
        }
    }

    fun loadTextPage(index: Int) {
        val doc = textDoc ?: return
        val text = _state.value.viewer?.text ?: return
        if (doc.pageCount <= 1) return
        val target = index.coerceIn(0, doc.pageCount - 1)
        if (target == text.pageIndex && text.page != null && !text.loading) return
        val token = generation
        pageJob?.cancel()
        _state.update { st ->
            st.copy(viewer = st.viewer?.copy(text = st.viewer?.text?.copy(loading = true)))
        }
        pageJob = viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { doc.loadPage(target) } }
            if (token != generation || textDoc !== doc) return@launch
            val page = outcome.getOrElse { e ->
                _state.update { st ->
                    st.copy(
                        message = "翻页失败：${friendly(e)}",
                        viewer = st.viewer?.copy(text = st.viewer?.text?.copy(loading = false))
                    )
                }
                return@launch
            }
            _state.update { st ->
                st.copy(
                    viewer = st.viewer?.copy(
                        text = st.viewer?.text?.copy(
                            pageIndex = target,
                            pageCount = doc.pageCount,
                            page = page,
                            loading = false,
                            pageTargetLine = null,
                            scrollToken = (st.viewer.text?.scrollToken ?: 0) + 1
                        )
                    )
                )
            }
        }
    }

    // ------------------------------------------------------------------ search

    fun openSearch() {
        _state.update { st ->
            st.copy(viewer = st.viewer?.copy(text = st.viewer?.text?.copy(search = st.viewer.text.search.copy(active = true))))
        }
    }

    fun updateSearchQuery(query: String) {
        _state.update { st ->
            val v = st.viewer ?: return@update st
            val t = v.text ?: return@update st
            if (t.search.query == query) return@update st
            // 关键字变化后旧结果立即失效，避免高亮/计数与输入框内容不一致
            val next = if (query.isEmpty()) {
                SearchState(active = true, query = "")
            } else {
                t.search.copy(
                    query = query,
                    searching = false,
                    searched = false,
                    hits = emptyList(),
                    current = -1,
                    truncated = false,
                    message = null
                )
            }
            st.copy(viewer = v.copy(text = t.copy(search = next)))
        }
    }

    fun closeSearch() {
        searchJob?.cancel()
        _state.update { st ->
            st.copy(viewer = st.viewer?.copy(text = st.viewer?.text?.copy(search = SearchState())))
        }
    }

    fun submitSearch(query: String) {
        val doc = textDoc ?: return
        val token = generation
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _state.update { st ->
                st.copy(viewer = st.viewer?.copy(text = st.viewer?.text?.copy(search = SearchState(active = true, query = ""))))
            }
            return
        }
        _state.update { st ->
            st.copy(viewer = st.viewer?.copy(text = st.viewer?.text?.copy(search = SearchState(active = true, query = query, searching = true))))
        }
        searchJob = viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { TextSearcher.search(doc, trimmed) } }
            if (token != generation || textDoc !== doc) return@launch
            // 搜索期间用户改过关键字：丢弃过期结果
            if (_state.value.viewer?.text?.search?.query?.trim() != trimmed) return@launch
            val result = outcome.getOrElse { e ->
                val msg = "搜索失败：${friendly(e)}"
                _state.update { st ->
                    st.copy(
                        viewer = st.viewer?.copy(
                            text = st.viewer?.text?.copy(
                                search = SearchState(active = true, query = query, searched = true, message = msg)
                            )
                        )
                    )
                }
                return@launch
            }
            if (result.hits.isEmpty()) {
                val msg = if (result.scannedPages < doc.pageCount) {
                    "已扫描前 ${result.scannedPages} 页，未找到“$trimmed”"
                } else "没有找到“$trimmed”"
                _state.update { st ->
                    st.copy(
                        viewer = st.viewer?.copy(
                            text = st.viewer?.text?.copy(
                                search = SearchState(active = true, query = query, searched = true, scannedPages = result.scannedPages, message = msg)
                            )
                        )
                    )
                }
            } else {
                _state.update { st ->
                    st.copy(
                        viewer = st.viewer?.copy(
                            text = st.viewer?.text?.copy(
                                search = SearchState(
                                    active = true,
                                    query = query,
                                    searched = true,
                                    hits = result.hits,
                                    current = 0,
                                    truncated = result.truncated,
                                    scannedPages = result.scannedPages
                                )
                            )
                        )
                    )
                }
                navigateToHit(0)
            }
        }
    }

    fun nextHit() {
        val s = _state.value.viewer?.text?.search ?: return
        if (s.hits.isNotEmpty()) navigateToHit(s.current + 1)
    }

    fun previousHit() {
        val s = _state.value.viewer?.text?.search ?: return
        if (s.hits.isNotEmpty()) navigateToHit(s.current - 1)
    }

    private fun navigateToHit(index: Int) {
        val doc = textDoc ?: return
        val text = _state.value.viewer?.text ?: return
        val hits = text.search.hits
        if (hits.isEmpty()) return
        val idx = ((index % hits.size) + hits.size) % hits.size
        val hit = hits[idx]
        val token = generation
        _state.update { st ->
            st.copy(viewer = st.viewer?.copy(text = st.viewer?.text?.copy(search = st.viewer.text.search.copy(current = idx))))
        }
        if (text.pageIndex == hit.page && text.page != null) {
            _state.update { st ->
                st.copy(
                    viewer = st.viewer?.copy(
                        text = st.viewer?.text?.copy(
                            pageTargetLine = hit.lineInPage,
                            scrollToken = (st.viewer.text?.scrollToken ?: 0) + 1
                        )
                    )
                )
            }
        } else {
            pageJob?.cancel()
            _state.update { st ->
                st.copy(viewer = st.viewer?.copy(text = st.viewer?.text?.copy(loading = true)))
            }
            pageJob = viewModelScope.launch {
                val outcome = withContext(Dispatchers.IO) { runCatching { doc.loadPage(hit.page) } }
                if (token != generation || textDoc !== doc) return@launch
                val page = outcome.getOrElse { e ->
                    _state.update { st ->
                        st.copy(
                            message = "跳转到命中位置失败：${friendly(e)}",
                            viewer = st.viewer?.copy(text = st.viewer?.text?.copy(loading = false))
                        )
                    }
                    return@launch
                }
                _state.update { st ->
                    st.copy(
                        viewer = st.viewer?.copy(
                            text = st.viewer?.text?.copy(
                                pageIndex = hit.page,
                                page = page,
                                pageTargetLine = hit.lineInPage,
                                scrollToken = (st.viewer.text?.scrollToken ?: 0) + 1
                            )
                        )
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------ structured documents

    private fun ensureDocLoaded(info: FileInfo, token: Int) {
        val current = _state.value.viewer?.doc
        if (current is DocState.Ready || current is DocState.Loading || current is DocState.Error) return
        _state.update { st -> st.copy(viewer = st.viewer?.copy(doc = DocState.Loading)) }
        docJob?.cancel()
        docJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    StructuredParser.parse(File(info.cachePath), info.kind, FileImporter.mediaDir(getApplication()))
                }
            }
            if (token != generation) return@launch
            result.onSuccess { doc ->
                _state.update { st -> st.copy(viewer = st.viewer?.copy(doc = DocState.Ready(doc))) }
            }.onFailure { e ->
                _state.update { st -> st.copy(viewer = st.viewer?.copy(doc = DocState.Error(friendly(e)))) }
            }
        }
    }

    fun retryDocument() {
        val viewer = _state.value.viewer ?: return
        if (viewer.doc is DocState.Loading) return
        _state.update { it.copy(viewer = viewer.copy(doc = DocState.Idle)) }
        ensureDocLoaded(viewer.info, generation)
    }

    // ------------------------------------------------------------------ hex

    private fun ensureHexLoaded(info: FileInfo, token: Int) {
        val hex = _state.value.viewer?.hex
        if (hex != null && (hex.page != null || hex.loading)) return
        _state.update { st -> st.copy(viewer = st.viewer?.copy(hex = HexState(loading = true))) }
        loadHexPage(info, token, 0, null)
    }

    private fun loadHexPage(info: FileInfo, token: Int, pageIndex: Int, focusOffset: Long?) {
        hexJob?.cancel()
        _state.update { st ->
            val old = st.viewer?.hex
            st.copy(viewer = st.viewer?.copy(hex = (old ?: HexState()).copy(loading = true, pageIndex = pageIndex, focusOffset = focusOffset)))
        }
        hexJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(info.cachePath)
                    val page = HexLoader.load(file, pageIndex)
                    val rows = buildHexRows(page)
                    val sig = MagicDetector.detect(file, info.name)
                    Triple(page, rows, sig)
                }
            }
            if (token != generation) return@launch
            result.onSuccess { (page, rows, sig) ->
                _state.update { st ->
                    st.copy(
                        viewer = st.viewer?.copy(
                            hex = HexState(
                                pageIndex = page.index,
                                page = page,
                                rows = rows,
                                signature = sig,
                                totalSize = page.totalSize,
                                focusOffset = focusOffset,
                                loading = false
                            )
                        )
                    )
                }
            }.onFailure { e ->
                _state.update { st ->
                    st.copy(
                        message = "读取字节失败：${friendly(e)}",
                        viewer = st.viewer?.copy(hex = st.viewer?.hex?.copy(loading = false))
                    )
                }
            }
        }
    }

    fun loadHexPage(index: Int) {
        val viewer = _state.value.viewer ?: return
        val hex = viewer.hex ?: return
        val count = hex.page?.pageCount ?: HexLoader.pageCount(hex.totalSize)
        val target = index.coerceIn(0, (count - 1).coerceAtLeast(0))
        if (target == hex.pageIndex && hex.page != null && !hex.loading && hex.focusOffset == null) return
        loadHexPage(viewer.info, generation, target, null)
    }

    fun jumpHexToOffset(offset: Long) {
        val viewer = _state.value.viewer ?: return
        val hex = viewer.hex ?: return
        val size = hex.totalSize
        if (offset < 0) return
        val clamped = if (size > 0) offset.coerceAtMost(size - 1) else 0L
        val pageIndex = (clamped / HexLoader.BYTES_PER_PAGE).toInt()
        loadHexPage(viewer.info, generation, pageIndex, clamped)
    }

    // ------------------------------------------------------------------ pdf

    private fun ensurePdfLoaded(info: FileInfo, token: Int) {
        val current = _state.value.viewer?.pdf
        if (current is PdfState.Ready || current is PdfState.Loading) return
        _state.update { st -> st.copy(viewer = st.viewer?.copy(pdf = PdfState.Loading)) }
        pdfJob?.cancel()
        pdfJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ParcelFileDescriptor.open(File(info.cachePath), ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                        val renderer = android.graphics.pdf.PdfRenderer(fd)
                        try {
                            renderer.pageCount
                        } finally {
                            renderer.close()
                        }
                    }
                }
            }
            if (token != generation) return@launch
            result.onSuccess { count ->
                val next = if (count > 0) PdfState.Ready(count) else PdfState.Error("PDF 不包含任何页面")
                _state.update { st -> st.copy(viewer = st.viewer?.copy(pdf = next, pdfPage = 0)) }
            }.onFailure { e ->
                val msg = when (e) {
                    is SecurityException -> "该 PDF 受密码保护或权限受限，系统渲染器无法打开"
                    else -> "PDF 打开失败：${friendly(e)}"
                }
                _state.update { st -> st.copy(viewer = st.viewer?.copy(pdf = PdfState.Error(msg))) }
            }
        }
    }

    fun retryPdf() {
        val viewer = _state.value.viewer ?: return
        if (viewer.pdf is PdfState.Loading) return
        _state.update { it.copy(viewer = viewer.copy(pdf = PdfState.Idle, pdfPage = 0)) }
        ensurePdfLoaded(viewer.info, generation)
    }

    fun setPdfPage(index: Int) {
        val viewer = _state.value.viewer ?: return
        val pdf = viewer.pdf as? PdfState.Ready ?: return
        val target = index.coerceIn(0, (pdf.pageCount - 1).coerceAtLeast(0))
        if (target != viewer.pdfPage) {
            _state.update { st -> st.copy(viewer = st.viewer?.copy(pdfPage = target)) }
        }
    }

    // ------------------------------------------------------------------ prefs

    fun setFontSize(size: Int) = updatePrefs { it.copy(fontSize = size.coerceIn(9, 26)) }
    fun toggleWrap() = updatePrefs { it.copy(wrapLines = !it.wrapLines) }
    fun toggleLineNumbers() = updatePrefs { it.copy(showLineNumbers = !it.showLineNumbers) }
    fun resetPrefs() = updatePrefs { ReaderPrefs() }

    private fun updatePrefs(transform: (ReaderPrefs) -> ReaderPrefs) {
        val next = transform(_state.value.prefs)
        if (next == _state.value.prefs) return
        _state.update { it.copy(prefs = next) }
        viewModelScope.launch(Dispatchers.IO) { runCatching { settingsStore.savePrefs(next) } }
    }

    private fun friendly(e: Throwable): String = when (e) {
        is DocumentParseException -> e.message ?: "文档解析失败"
        else -> e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
    }

    companion object {
        const val MAX_RECENTS = 30
    }
}