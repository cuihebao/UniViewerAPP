# UniViewer · 万能文档查看器

一个纯本地运行的 Android 万能文档查看器：既能像 EmEditor 一样查看源码与文本（语法高亮、14 种编码可选、大文件分页、全文搜索、横屏/全屏），也能像 WPS 一样按原始版式查看 PPT/PPTX 与 Word/Excel（还原页面尺寸、边距、字号、行距、缩进、表格、合并单元格、底色与边框），重排阅读旧版二进制 Office / Kindle / EPUB / FB2 文档、逐页查看 PDF（双指缩放/全屏），并且在顶栏菜单里可随时切到 HEX 视图查看任意文件的原始字节。

- **包名**：`com.univiewer.app`
- **版本**：`1.0.8`（versionCode 9）
- **技术栈**：Kotlin 2.0.21 + Jetpack Compose（BOM 2024.10.01）+ Material 3，单 Activity，无第三方文档解析库（全部解析器为纯 Kotlin/JVM 自研代码）
- **系统要求**：Android 8.0+（minSdk 26），targetSdk 34，compileSdk 35；Android 12+ 启用动态取色，深浅色跟随系统
- **隐私**：不申请 `INTERNET` 权限，不申请存储权限；通过系统文件选择器（SAF）读取文件，复制到应用私有缓存目录后本地解析；不参与系统备份与设备迁移

---

## 1. 功能一览

### 文本 / 源码模式（参考 EmEditor 的查看体验）
- **扩展名识别**：`.c` / `.h` 及 C++、Java、Kotlin、Python、JS/TS、JSON、XML、HTML、CSS、Shell、SQL、Markdown、INI/YAML、汇编、CMake、设备树等 40+ 扩展名；`Makefile`、`Dockerfile` 等特殊文件名单独识别
- **语法高亮**：17 类语言（C、C++、Java、Kotlin、Python、JavaScript、JSON、XML、HTML、CSS、Shell、SQL、Markdown、INI、ASM、CMake、纯文本），按页异步着色，不卡顿
- **编码选择**：自动检测 + 13 种手动编码，共 14 项（见下表）；底部状态条显示“当前编码 · 识别来源（BOM / 手动选择 / 启发式）”，点开即可切换，切换后按比例保留阅读位置
- **大文件分页**：按字节切页（每页 128 KB），只解码当前页；底部显示页码范围与“当前页 / 总页数”，支持上一页、下一页与输入页码跳转（按行号连续计数）
- **阅读设置**：字号 9–26 sp、自动换行开/关、行号显示开/关、一键恢复默认，设置持久化保存
- **全文搜索**：在当前编码解码后的全文里搜索（最多扫描前 512 页、最多保留 500 处命中），支持上/下一个跳转、跨页自动定位并高亮当前命中（琥珀色）与其他命中，命中过多时明确提示
- **文本选择复制**：正文支持长按选择与复制
- **横屏查看**：文本 / 源码模式标题栏一键锁定横屏（`SCREEN_ORIENTATION_SENSOR_LANDSCAPE`，左右方向均可），再点恢复系统自动旋转；切文档或返回首页自动还原
- **全屏查看**：隐藏状态栏、导航栏、标题栏与底栏，只保留正文；右上角悬浮「横竖屏切换 / 退出全屏」，多页文件底部悬浮翻页条（页码 + 行范围 + 上一页/下一页）；系统返回键先退出全屏；进出全屏保持当前阅读行与横向滚动位置

| 编码选项 | 说明 |
| --- | --- |
| 自动检测 | 按 BOM → 字节特征/多字节合法性启发式推断，适配 GBK/GB18030 中文与西欧文本 |
| UTF-8 / UTF-16 LE / UTF-16 BE / UTF-32 LE / UTF-32 BE | Unicode 系列（识别并跳过 BOM） |
| GB18030 / Big5 / Shift_JIS / EUC-JP / EUC-KR | 中日韩传统编码 |
| Windows-1252 / ISO-8859-1 / Windows-1251 | 西欧 / 拉丁 / 西里尔（俄语） |

### 幻灯片版式视图（原格式渲染）
- **PPTX**：自研 `PptxCanvas` 直接解析 OOXML 幻灯片几何（`sldSz` 页面尺寸、`sp/pic/graphicFrame/grpSp/cxnSp` 形状树），Compose Canvas 按 EMU 坐标等比绘制，还原**原始位置、大小、主题色、填充与描边、图片、表格、文字字号/粗斜体/下划线/颜色/对齐/行距/段前段后距/项目符号、连接线（分隔线）**；颜色修饰支持 `shade` / `tint` / `lumMod` / `lumOff` 与 `alpha`（`<a:alpha val="7000"/>` 这类 7% 半透明底板按半透明绘制，不再画成不透明大色块）
- **文字排版保真**：字号按「pt × 12700 EMU × 画布缩放」折算像素后再除以 `density × fontScale` 得到 Compose 的 sp（修复此前只除 `fontScale`、字号被设备密度放大约 3 倍导致文字溢出挤压的问题）；`<a:lnSpc>` 的 `spcPct`（百分比，基准单倍行距 ≈ 1.2 × 字号）与 `spcPts`（绝对磅值）都能读出并生效；`spcBef` / `spcAft` 段前段后距生效；支持 `normAutofit`（`fontScale` / `lnSpcReduction` 自动缩字号与压行距）与 `bodyPr wrap="none"`（不折行、允许文字溢出文本框）
- **占位符继承**：`sp` 的 `spPr` 为空时，按 `slide → slideLayout → slideMaster` 两级继承位置，避免标题正文全挤在左上角
- **PPT**：解析 OfficeArt 记录树（`OfficeArtSpContainer` 0xF004 → `OfficeArtClientAnchor` 0xF010），锚点为 top/left/right/bottom 四个 16 位整数，单位为 master unit（1/576 英寸，页面 5760×4320），换算 EMU 后按原坐标排版；文字同时支持内联 `TextCharsAtom` 与 `SlideListWithText` 大纲表两种存法
- **查看方式**：卡片列表逐页预览，点任意页进入全屏：双指缩放（1–6 倍，以双指中心为焦点）、双击在 100% 与 250% 间切换、拖动带边界约束（不会把页面拖出屏幕）、放大时左上角显示百分比；全屏隐藏系统栏；页面右上角可切换「原版式 / 文字」
- **旧版 PPT 图片**：`.ppt` 的图片存在 OLE 的 `Pictures` 流里，由 `OfficeArtBStoreContainer`（0xF001）的 `FBSE`（0xF007）给出偏移与长度，形状的 `fillBlip`（属性 0x0186）指向图片序号；WPS 常见的"每页一张全屏图"没有 `ClientAnchor`，此时按整页铺满
- **暂未还原**：旧版 `.ppt` 的形状填充色、线条与表格，以及动画、SmartArt、图表

### Word / Excel 版式视图（原格式渲染）
- **入口**：打开 `.docx` / `.docm` / `.dotx` / `.dotm` 或 `.xlsx` / `.xlsm` / `.xltx` / `.xltm` 默认进入原版式；顶部保留「原版式 / 文字(表格)」切换，旧版重排视图作为回退随时可切
- **Word 原版式（`DocxCanvas` + `WordCanvasView`）**：
  - 页面：`sectPr` 的 `pgSz` / `pgMar` 还原纸张大小与四边边距（缺省 A4 + 72pt 边距），按屏宽等比缩放成白纸页面，`LazyColumn` 连续分页滚动，页脚标「第 x 页 · 共 N 页 · 点按全屏缩放」；`pageBreakBefore` 与分页符触发换页，放不下时按行拆页
  - 段落：`docDefaults` + 段落样式继承链（`basedOn`）生效——字号（`sz` 半磅）、粗体/斜体/下划线/删除线、文字色、`highlight`/底纹、对齐（左/中/右/两端）、左/右缩进、首行缩进与悬挂缩进、段前/段后距、行距（多倍/固定值/最小值）、段前分页
  - 列表：读取 `numbering.xml`，`numFmt` 支持 bullet / decimal / decimalZero / 大小写字母 / 罗马数字，`lvlText` 模板与起始值、多级缩进；同一 `numId` 自动计数（1. 2. 3.）
  - 表格：`tblGrid` 列宽、`jc` 表格对齐、`tblStyle` 边框（如 TableGrid）与显式 `tblBorders`、`tcBorders`、行最小高度、表头行、`gridSpan` 横向合并、`vMerge`（restart/continue）纵向合并、单元格底纹与垂直对齐、单元格内边距；列宽超出页宽时等比压缩；表格逐行换页；嵌套表格拍平成文字不丢内容
  - 图片：`wp:extent`（EMU→pt）与 VML `pict` 两种尺寸来源，从 `word/media` 提取后按原宽高等比绘制，超宽自动缩小、按段落对齐；点击图片可全屏缩放查看
- **Excel 原版式（`XlsxCanvas` + `SheetGridView`）**：
  - 网格：`sheetFormatPr` 默认列宽/行高、`cols` 自定义列宽（字符宽 × 7 + 5 px）、`row ht` 行高（pt × 4/3 px）；白纸网格画布 + 顶部列标（A/B/C…）与左侧行号，随内容一起缩放滚动
  - 单元格：`styles.xml` 的 `fonts` / `fills` / `borders` / `cellXfs` / `numFmt` 全量读取——字号、粗体/斜体/下划线、文字色（RGB 或主题色前 10 色映射）、填充底色（纯色/主题色）、细边框（thin/hair/dotted 等按四边掩码绘制）、水平对齐（常规时数字靠右、文本靠左）、垂直对齐、自动换行（按列宽折行并夹在单元格内）、合并单元格（`mergeCells` 起点带 `colSpan`/`rowSpan`，内部格子标记覆盖不重复绘制）
  - 数值：`0`、`0.00`、`#,##0`、`0.00%`、`0.0%` 等纯数字模板按 Excel 规则格式化；货币符号等复杂模板退回原始数值，公式显示缓存值
- **缩放与全屏**：原版式页面统一用 `ZoomablePane`——双指缩放（以双指中心为焦点）、双击在 100% 与 200% 间切换、单指拖动带边界约束；Word 点按任意页进入沉浸式全屏（隐藏系统栏，底部悬浮翻页条，翻页重置缩放，全屏缩放上限 6 倍）；Excel 网格直接双指缩放（上限 5 倍）、右下角「xx% · 点击复位」回 100%
- **范围**：只有 OOXML 的 `.docx` / `.xlsx` 有原版式模型；旧版二进制 `.doc` / `.xls`、RTF、ODF 等仍走下方重排视图（界面会自动只显示「文字(表格)」）

### Office 与电子书模式（重排阅读）
- **DOCX / XLSX 的「文字」回退视图**：DOCX 标题分级、段落样式（粗体/斜体/下划线/删除线/行内代码/上下标）、有序/无序列表、引用、表格、内嵌图片提取、分页符；XLSX 多工作表标签切换、列标（A/B/C…）+ 行号、共享字符串、数值/日期/公式缓存值、合并与稀疏单元格，点单元格弹出全文并可复制。打开 `.docx` / `.xlsx` 默认是上面的原版式，点顶部「文字(表格)」切到这里
- **PPTX / PPT**：默认进入上节的版式视图；切到「文字」仍可看标题 + 要点 + 表格 + 图片的重排列表
- **旧版 Office**：`.doc`（Word 97–2003，CLX 分片 + 压缩/UTF-16 文本）、`.xls`（BIFF5/BIFF8，多工作表、SST、RK、公式缓存、日期格式化）、`.ppt`（PowerPoint 97–2003，大纲表 + 内联两种文本存法，并提供上述版式视图）
- **ODF**：`.odt` / `.ods` / `.odp`（含 ODF 模板 `.ott/.ots/.otp`）重排；`.fodt/.fods/.fodp` 是单文件 XML，按带高亮的 XML 文本打开（同样可切 HEX）
- **RTF**：支持 `\ansicpgN` 解码（如 936→GBK）、`\uN` Unicode 转义、段落/换行/制表符/表格单元格与符号转义，跳过字体表/颜色表/图片等目标组
- **EPUB**：解析 `container.xml` → OPF 元数据（书名、作者）与 spine 顺序，XHTML 转重排段落/标题/列表/引用/表格，章间显示分页分隔
- **FB2**：按 XML 声明编码解码（UTF-8、Windows-1251 等），提取书名、作者、章节标题、副标题、段落与诗句
- **Kindle**：支持无 DRM 的 `.mobi` / `.prc` / `.pdb` / `.azw` / `.kindle` / `.kf8` 与 `.azw3/.azw4`（MOBI 6 + KF8 组合书按 boundary 选择 KF8 正文；纯 PalmDOC `TEXtREAd`、PalmDOC LZ77 解压、EXTH 作者/更新标题）；对 HUFF/CDIC 压缩与 DRM 加密给出明确中文错误提示，可继续切 HEX
- **正文字号缩放**：重排文档（Word / Excel / 工作表 / 电子书等）右下角悬浮「A− 百分比 A＋」胶囊，70%–220% 按 10% 步进，点百分比复位 100%；通过 `LocalDensity.fontScale` 统一缩放正文、表格与工作表的全部字号，边距不变；按文件重置，不写入全局偏好
- 解析失败时不会白屏：显示错误原因，并提供“以 HEX 查看原始字节”和“重试”

### PDF 模式
- 使用系统 `android.graphics.pdf.PdfRenderer` 逐页离屏渲染为白底位图；页面按「适应宽度」铺满屏幕（横屏也是铺满宽度、上下拖动，不会缩成中间一小条）
- **缩放**：双指缩放 1–8 倍（以双指中心为焦点，内容点不会漂移）、双击在 100% 与 250% 之间切换、单指拖动带边界约束（拖到页面边缘即停，不露空白）；底部「− / 百分比 / ＋」按钮步进 50%，点百分比或右下角「xx% · 点此复位」回到 100%
- **按缩放重渲染**：位图目标宽度 = 屏幕宽度 × 清晰度档位（1× / 1.5× / 2.2× / 3×，按缩放倍数自动切换，单张上限 12M 像素约 48 MB），放大后自动换成高分辨率位图，不是把低清图拉糊；升级清晰度失败（如内存不足）时保留旧图不报错
- **全屏 / 横屏**：底栏全屏按钮进入沉浸式黑底查看（隐藏系统栏），右上角悬浮「横屏 / 退出全屏」，底部悬浮翻页条；全屏下同样支持缩放拖动；横竖屏切换后缩放位置保留（`rememberSaveable`）
- 支持上一页/下一页、跳转页码；受密码保护的 PDF 会提示无法读取，可直接切 HEX；错误页支持重新渲染

### HEX 模式（任意文件可用，已收进顶栏菜单）
- **入口**：HEX 不再占顶部模式页签。文本 / 文档 / PDF 等任意文件在右上角「⋮」菜单点「HEX 十六进制查看」进入；处于 HEX 时顶部显示「正在以 HEX 原始字节查看」提示条（带「退出 HEX」按钮），返回键也先退出 HEX 回到原模式；解析失败页的「以 HEX 查看原始字节」仍保留。本身只以 HEX 打开的文件（未知二进制）不受影响
- 顶部“文件指纹”卡：按文件头识别 ZIP / OLE / PDF / MOBI / 图片 / 音视频 / 可执行文件 / 归档等，显示魔数与文件头前 8 字节
- 16 字节/行的经典三列视图：偏移量（`0x00000000`）+ 十六进制（8 字节分组）+ ASCII 可打印字符
- 每页 16 KB，支持上一页/下一页、页码显示
- **跳转偏移**：输入 `0x1A0`、`1A0h` 或十进制字节偏移，自动定位到对应页并滚动、高亮命中行
- 切到 HEX / 退出 HEX 互不影响原模式的阅读位置；退出后回到进入前的模式（如文本、Word 版式、PDF）

### 外部打开入口（打开方式 / 分享）
- **不限文件类型**：不再按 MIME 白名单枚举。`VIEW` 声明 `content` + `file` 两种 scheme 与 `mimeType="*/*"`，并额外声明只限 scheme、不写 `mimeType` 的过滤器兜住对方传 `type=null` 的情况——微信、QQ、文件管理器、浏览器下载里任何文件（`.dts`、`.c`、`.h`、`.cpp`、Office、电子书、PDF、未知二进制）的“用其他应用打开”都会列出本应用
- **分享面板**：支持 `ACTION_SEND`（`EXTRA_STREAM` / `ClipData`），从“分享到其他应用”也能直接打开
- **无扩展名兜底**：文件名被转存成无扩展名时按内容识别，设备树（`/dts-v1/`、`compatible`/`reg` + 块结构）仍走源码高亮模式，普通文本走纯文本模式

### 首页与通用体验
- 双色 Material 3 卡片式首页：打开文件、能力介绍、最近打开（最多 30 条，可单条删除/清空）、隐私说明
- 支持外部“打开方式”（`ACTION_VIEW`）直接导入；系统返回键在搜索打开时先收起搜索，否则关闭当前文档回到首页
- 错误和提示统一用底部 Snackbar 展示

---

## 2. 格式支持矩阵

> “文本”= 源码/文本分页阅读；DOCUMENT 模式内部按内容自动呈现为“Word 原版式 / Excel 原版式 / 幻灯片卡片 / 重排正文”。顶部页签只列主模式；**HEX 所有文件都可从顶栏「⋮」菜单进入**（本身只能按 HEX 打开的未知二进制除外）。

| 类别 | 扩展名 | 默认模式 | 顶部页签 | 说明 |
| --- | --- | --- | --- | --- |
| C / C++ / 设备树 | `.c` `.h` `.cpp` `.cc` `.cxx` `.hpp` `.hh` `.hxx` `.ino` `.ipp` `.tcc` `.dts` `.dtsi` | 文本 | 文本 | C 头文件默认 C 高亮，C++ 默认 C++ 高亮；支持横屏/全屏 |
| 其他源码 / 配置 | `.java` `.kt` `.py` `.js` `.ts` `.json` `.xml` `.html` `.css` `.sh` `.sql` `.md` `.ini` `.yml` `.asm` `.cmake` 等 | 文本 | 文本 | 17 类语法高亮；`Makefile` / `Dockerfile` 按名称识别 |
| 纯文本 | `.txt` `.log` `.csv` `.tsv` `.rst` `.tex` `.srt` `.vtt` `.diff` `.patch` `.hex` `.lst` `.map` 等 | 文本 | 文本 | 无高亮，可用 14 种编码解读 |
| Word（OOXML） | `.docx` `.docm` `.dotx` `.dotm` | 文档 | 文档 | **原版式**：页面/边距/字号/行距/缩进/列表/表格合并/图片/分页；可切「文字」重排 |
| Word 97–2003 | `.doc` `.dot` | 文档 | 文档 | 重排：保留换行、制表与表格单元格文本（无原版式模型） |
| Excel（OOXML） | `.xlsx` `.xlsm` `.xltx` `.xltm` | 文档 | 文档 | **原版式**：列宽/行高/合并/底色/边框/字色/对齐/换行/数字格式；可切「文字(表格)」 |
| Excel 97–2003 | `.xls` `.xlt` | 文档 | 文档 | 重排工作表：BIFF5/BIFF8，日期/布尔/数值格式化（无原版式模型） |
| PowerPoint（OOXML） | `.pptx` `.pptm` `.potx` `.ppsx` `.ppsm` | 文档 | 文档 | 幻灯片卡片版式视图，含图片与表格 |
| PowerPoint 97–2003 | `.ppt` `.pot` `.pps` | 文档 | 文档 | 版式视图（ClientAnchor 定位）+ 文字大纲回退 |
| OpenDocument | `.odt` `.ott` `.ods` `.ots` `.odp` `.otp` | 文档 | 文档 | ODT 支持标题/列表/引用/表格/图片；ODS 多表；ODP 幻灯片 |
| Flat OpenDocument | `.fodt` `.fods` `.fodp` | 文本 | 文本 | 单文件 XML，按 XML 高亮文本打开 |
| RTF | `.rtf` | 文档 | 文档 | 段落/换行/单元格/Unicode/GBK 字节解码 |
| EPUB | `.epub` | 文档 | 文档 | 书名/作者、spine 顺序重排，纯文字（图片保留 alt 文字） |
| FB2 | `.fb2` | 文档 | 文档 | UTF-8 / Windows-1251 等 |
| Kindle / MOBI | `.mobi` `.prc` `.pdb` `.azw` `.kindle` `.kf8` `.azw3` `.azw4` | 文档 | 文档 | 无 DRM 的 PalmDOC / MOBI / KF8；HUFF/CDIC、DRM 报明确错误 |
| PDF | `.pdf` | PDF | PDF | 系统 PdfRenderer 逐页渲染 |
| 未知扩展名 / 二进制 | 任意 | 视文件头而定 | 仅 HEX 或 文本 | 未知但字节像文本 → 文本（HEX 走菜单）；ZIP/OLE/图片/音视频/可执行/归档 → 仅 HEX |

---

## 3. 解析边界与已知取舍

1. **原版式范围**：`.pptx` / `.ppt` / `.docx` / `.xlsx` 按原始几何与样式绘制（WPS 式版式预览）；不嵌入系统字体，统一用设备默认字体按原字号绘制（字体家族、字距、连字与断行位置可能与 Word/WPS 略有差异）；Word 排版为自研行级引擎，不处理文本框绕排、分栏与浮动对象定位；Excel 表头（列标/行号）画在画布内随内容滚动，不吸顶；`.doc` / `.xls` / RTF / ODF / Kindle / EPUB / FB2 仍为舒适重排，不还原精确版式。
2. **旧版二进制格式**：`.doc` / `.xls` / `.ppt` / `.rtf` 以纯文本与表格重排为主；`.ppt` 同时支持内联文本框与 `SlideListWithText` 大纲表两种文字存放方式（PowerPoint / WPS 默认用后者），但不还原图片、SmartArt 与表格边框，幻灯片顺序按物理记录顺序。
3. **电子书图片**：EPUB 与 Kindle 正文只重排文字（EPUB 图片保留 alt 占位文本）；DOCX / ODT / PPTX / ODP 支持内嵌图片提取并显示。
4. **Kindle 加密与压缩**：带 DRM（加密）的 MOBI/AZW 无法解密；HUFF/CDIC 压缩暂不支持；两者都会给出明确提示，可切 HEX 查看容器内容。
5. **规模上限**（防止低内存设备 OOM）：
   - 文本：每页 128 KB，按需解码；全文搜索最多扫描前 512 页、保留 500 处命中
   - 工作表：旧版 `.xls` 最多解析 24 表 × 2000 行 × 80 列；界面最多显示前 80 列；嵌入正文表格最多显示前 200 行（超出会提示）；XLSX 原版式每表最多 2000 行 × 80 列、最多 60000 个非空格（超出部分截断）
   - Word 原版式：读取最多 20000 个正文块，排版最多 60 页（超出截断）；表格最多 400 行 × 64 列
   - EPUB：最多 600 个章节文档 / 80000 个内容块；幻灯片：最多 200 页
6. **Flat ODF**（`.fodt/.fods/.fodp`）按 XML 文本打开，不做结构化重排。
7. **未知扩展名**：若文件头是 ZIP/OLE，不会猜测内部格式，默认按 HEX 打开（避免误判）。
8. **验证边界**：构建环境为无 KVM 的无界面 Linux 主机，无法启动模拟器做真机 UI 自动化；JVM 单元测试覆盖编码、分页、搜索、高亮、HEX、全部文档解析器、幻灯片版式几何与 Word/Excel 原版式模型（59 个测试全部通过），Lint 0 error，APK 为 Debug 签名。

---

## 4. 工程结构

```
UniViewer/
├── app/
│   ├── build.gradle.kts                 # AGP 8.7.2 / Kotlin 2.0.21 / Compose BOM 2024.10.01
│   └── src/
│       ├── main/java/com/univiewer/app/
│       │   ├── MainActivity.kt          # 单 Activity 入口 + ACTION_VIEW + Snackbar 宿主
│       │   ├── model/Models.kt          # 渲染模式、文件种类、文档块、阅读偏好、最近文件模型
│       │   ├── model/WordCanvas.kt      # Word 版式模型（页面/段落/文字块/表格/图片/分页）
│       │   ├── model/SheetCanvas.kt     # Excel 版式模型（SheetGrid / GridCell / 边框位掩码）
│       │   ├── data/
│       │   │   ├── FileImporter.kt      # SAF 流式复制到私有缓存、最近记录、阅读设置持久化
│       │   │   └── FileTypeDetector.kt  # 扩展名 + 魔数识别与默认模式决策
│       │   ├── text/
│       │   │   ├── TextEncoding.kt      # 14 种编码、BOM/启发式检测、增量解码
│       │   │   ├── PagedTextDocument.kt # 128KB 字节分页、行号、全文搜索（TextSearcher）
│       │   │   └── SyntaxHighlighter.kt # 17 类语言分页高亮
│       │   ├── hex/HexSupport.kt        # 魔数指纹、16KB HEX 分页、行格式化、偏移解析
│       │   ├── doc/                     # 自研文档解析器（纯 Kotlin/JVM，无 Apache POI）
│       │   │   ├── OoxmlSupport.kt      # ZIP/XML 基础、OOXML 共用工具
│       │   │   ├── DocxParser.kt  XlsxParser.kt  PptxParser.kt
│       │   │   ├── DocxCanvas.kt        # DOCX → WordCanvas 原版式模型（样式/编号/表格合并/图片/分页）
│       │   │   ├── XlsxCanvas.kt        # XLSX → SheetGrid 原版式模型（列宽行高/合并/样式/数字格式）
│       │   │   ├── OdfParser.kt         # ODT / ODS / ODP（ZIP + content.xml）
│       │   │   ├── CfbReader.kt         # OLE2/CFB 复合文档只读解析
│       │   │   ├── DocParser.kt  XlsParser.kt  PptParser.kt   # Word/Excel/PPT 97–2003
│       │   │   ├── RtfParser.kt  EpubParser.kt  Fb2Parser.kt
│       │   │   ├── MobiParser.kt        # PalmDB + PalmDOC LZ77 + MOBI/KF8 + EXTH
│       │   │   └── StructuredParser.kt  # 按 FileKind 分发
│       │   ├── viewmodel/AppViewModel.kt # 单一 StateFlow 状态机：导入、模式懒加载、编码、搜索、翻页、偏好
│       │   └── ui/
│       │       ├── theme/Theme.kt       # Material 3 深浅色 + 动态取色 + 语法配色
│       │       ├── HomeScreen.kt        # 首页（打开文件、能力卡、最近打开）
│       │       ├── ViewerScreen.kt      # 顶栏、模式切换、编码/阅读设置面板、页码跳转
│       │       ├── TextReader.kt        # 文本分页列表、行号、语法/搜索高亮、搜索栏
│       │       ├── HexViewer.kt         # 文件指纹卡、HEX 行、分页、偏移跳转
│       │       ├── DocumentViewer.kt    # 原版式/重排路由：Word 版式、Excel 版式、幻灯片、重排正文、图片全屏
│       │       ├── WordCanvasView.kt    # Word 分页排版引擎 + 页面画布 + 全屏缩放
│       │       ├── SheetGridView.kt     # Excel 网格画布（列标行号、合并、边框、换行、缩放）
│       │       ├── ZoomablePane.kt      # 通用缩放容器（焦点缩放/双击/边界/按钮缩放），PDF/幻灯片/Word/图片共用
│       │       └── PdfViewer.kt         # 系统 PdfRenderer 逐页渲染与页码跳转
│       ├── main/res/                    # 主题、启动图标（自适应 + monochrome）、数据提取规则
│       └── test/
│           ├── java/com/univiewer/app/
│           │   ├── CoreTextTest.kt      # 13 个：编码检测/解码、分页、搜索、语法高亮、HEX、魔数、标签清洗
│           │   ├── HexInputTest.kt      # 3 个：HEX 偏移输入解析、偏移/字节数格式化
│           │   ├── ZoomMathTest.kt      # 10 个：焦点缩放、边界夹紧、双击切换、清晰度档位
│           │   ├── CanvasParseTest.kt   # 8 个：DOCX/XLSX 原版式模型（页面/段落/表格合并/图片/分页/网格样式/数字格式）+ HEX 入口模式
│           │   └── ParserSampleTest.kt  # 25 个：真实样张驱动全部文档解析器 + 错误路径
│           └── resources/samples/       # 真实样张（约 3.2 MB，仅测试使用，不进入 APK）
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties                    # 内存友好配置：-Xmx1536m + Kotlin 编译 in-process
├── gradlew / gradlew.bat                # Gradle Wrapper 8.9
└── README.md
```

**数据流**：`SAF 选择/外部 VIEW → FileImporter 复制到 cacheDir/documents/current/document.bin → FileTypeDetector 识别 → AppViewModel 创建 ViewerState（mode 取默认模式）→ 按模式懒加载对应页面/解析器`。每次只保留当前文档的缓存；切换编码只重建 `PagedTextDocument`，不重复导入。

---

## 5. 构建与测试

### 环境
- JDK 17
- Android SDK Platform 35 + Build-Tools 35.0.0
- Gradle 8.9（仓库自带 Wrapper；若本机没有 gradle 命令可直接用 `./gradlew`，Windows 用 `gradlew.bat`）

### 常用命令
```bash
# 单元测试（59 个）
./gradlew :app:testDebugUnitTest --console=plain

# Lint 静态检查（abortOnError = true）
./gradlew :app:lintDebug --console=plain

# 构建 Debug APK
./gradlew :app:assembleDebug --console=plain
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

### 关于测试样张
- `ParserSampleTest` 需要的 23 个真实样张已随工程内置在 `app/src/test/resources/samples/`，直接运行测试即可，无需额外配置。
- 也可以用 `-Duniviewer.samplesDir=/path/to/samples` 或环境变量 `UNIVIEWER_SAMPLES=/path/to/samples` 指向外部样张目录（覆盖内置资源）；目录不存在时该测试类会整体跳过。
- 样张来源：本地脚本生成的 DOCX/XLSX/PPTX/EPUB/FB2/RTF，LibreOffice 转换出的 ODT/ODS/ODP/DOC/XLS/PPT/PDF 与 RTF/EPUB，以及开源项目 `libmobi` 的 `tests/samples` 中若干 MOBI/KF8 样张、Apache POI 测试集里由 PowerPoint 真实保存的 `.ppt`（大纲表存放文字与内联文字两种结构），仅用于单元测试；`work-report.pptx` 为真实办公汇报 PPTX（16:9、6 页、28/16/15/14pt 多级字号、125% 行距、横排分隔连接线），用于版式回归。

### 当前版本验证结果（2026-12-25）
| 检查项 | 结果 |
| --- | --- |
| `:app:testDebugUnitTest` | **59 / 59 通过**，0 跳过（CoreTextTest 13、HexInputTest 3、ParserSampleTest 25、ZoomMathTest 10、CanvasParseTest 8） |
| `:app:lintDebug` | **0 error**（剩余 5 条提示性 warning：targetSdk 34 非最新、3 项依赖有更新版本可选、`mipmap-anydpi-v26` 目录后缀冗余） |
| `:app:assembleDebug` | **成功**，产出 `app/build/outputs/apk/debug/app-debug.apk`（约 15.6 MB / 16,347,069 字节） |
| APK 清单校验 | 包名 `com.univiewer.app`，versionName `1.0.8`，minSdk 26 / targetSdk 34 / compileSdk 35，无 `INTERNET` 等敏感权限 |

---

## 6. 使用提示

- **切换编码**：文本模式底部左侧点编码胶囊（如 `UTF-8`、`GB18030`）打开编码列表；当前项打勾并禁用重复点击，切换后页码按比例映射。
- **搜索**：文本模式顶栏放大镜 → 输入关键字 → 键盘搜索键提交；结果行显示“当前 / 总数”与所在行列，右下角上下箭头循环跳转。直接修改关键字会清空旧结果，避免错位高亮。
- **翻页 / 跳页**：文本与 HEX 底部显示页码，点击页码或“跳转偏移/跳转页码”输入目标；HEX 支持 `0x1A0`、`1A0h`、`1A0`（无前缀按十进制）三种写法，越界会提示合法范围。
- **HEX 查看**：HEX 不再占顶部模式页签——点右上角「⋮」→「HEX 十六进制查看」进入（任意文件都可），HEX 模式下顶部的提示条「退出 HEX」或系统返回键即可回到原模式；解析失败页的「以 HEX 查看原始字节」同样可用。
- **图片**：DOCX/ODT/PPTX/ODP 内嵌图片在正文中显示缩略预览，点击进入黑色全屏查看：双指缩放、双击放大、右上角关闭；点空白处不再误关（改用关闭按钮/返回键）。
- **PDF 缩放**：双指捏合/张开缩放，双击放大或还原，单指拖动平移；底部「− 100% ＋」也可缩放，点百分比复位；底栏最右全屏按钮进入沉浸式查看，全屏内右上角可切横屏。
- **Word / Excel 原版式**：`.docx` / `.xlsx` 默认按原版式打开。Word：上下滚动白纸页面，点任意页进全屏，双指缩放 / 双击放大 / 翻页；Excel：双指缩放网格、双击放大，右下角复位胶囊回 100%。想看纯文字或复制单元格全文，点顶部「文字(表格)」；旧版 `.doc` / `.xls` 只有「文字」视图。
- **文档字号**：重排文档（旧版 Word/Excel、电子书等）右下角「A− 100% A＋」胶囊，按 10% 步进缩放正文字号（70%–220%），点百分比回 100%。原版式视图不再显示该胶囊，保持与 Word/WPS 一致的字号，用双指缩放。

---

## 7. 版本记录

### 1.0.8（2026-12-25）
- **Word 改为原版式查看**：新增 `DocxCanvas` + `WordCanvas` 模型 + `WordCanvasView`（自研分页排版引擎 + Compose Canvas 页面）。还原纸张大小与边距（`sectPr`）、样式继承链（`docDefaults` / `basedOn` / `pStyle`）、字号/粗斜体/下划线/删除线/文字色/高亮底纹、对齐、左右缩进/首行/悬挂缩进、段前段后距、多倍/固定/最小行距、分页符与段前分页；读取 `numbering.xml` 还原项目符号与数字/字母/罗马编号；表格还原列宽、表格对齐、TableGrid 等样式边框与单元格边框、底纹、垂直对齐、横向合并（`gridSpan`）与纵向合并（`vMerge`，修复合并时 rowSpan 未写回的问题）、表头行、逐行换页；图片按 `wp:extent`/VML 尺寸等比绘制并支持全屏缩放
- **Excel 改为原版式查看**：新增 `XlsxCanvas` + `SheetGrid` 模型 + `SheetGridView` 网格画布。还原列宽（字符宽 × 7 + 5 px）、行高（pt × 4/3）、默认行高列宽、合并单元格、字体（字号/粗斜/下划线/颜色 RGB 与主题色映射）、填充底色、细边框（四边掩码）、水平/垂直对齐、自动换行、`0.00` / `#,##0` / `0.00%` 等数字格式；多工作表标签切换；列标与行号随内容滚动；双指缩放 1–5 倍、双击放大、百分比复位
- **Word 版式全屏**：点按页面进入沉浸式全屏（隐藏系统栏），`ZoomablePane` 双指缩放 1–6 倍（以双指中心为焦点）、双击在 100% 与 200% 间切换、边界约束拖动，底部悬浮翻页条
- **DOCX / XLSX 打开默认原版式**，顶部保留「原版式 / 文字(表格)」切换；旧版重排视图保留作为回退；原版式文档不再显示字号胶囊（用双指缩放替代）
- **HEX 移出顶部页签**：文本 / 文档 / PDF 等文件的模式页签只保留主模式；HEX 改为顶栏「⋮」菜单的「HEX 十六进制查看」入口，HEX 模式下顶部显示提示条（可「退出 HEX」），返回键先退出 HEX 回到原模式；解析失败页的「以 HEX 查看原始字节」与纯二进制自动 HEX 保持不变
- 新增 `CanvasParseTest`（8 个）与回归样张 `layout-sample.docx` / `merge-sample.docx` / `layout-sample.xlsx`（生成脚本 `tools/make_layout_samples.py` 可复现）：覆盖页面边距、段落混排与样式继承、项目符号与数字编号、表格合并与样式、图片尺寸与提取、分页符、Excel 列宽行高/合并/底色/边框/字色/换行/数字格式、HEX 入口调整；测试总数 59
- 59 个单元测试全部通过，Lint 0 error，Debug APK 构建成功

### 1.0.7（2026-12-25）
- **PDF 查看器重做**：支持双指缩放（以双指中心为焦点）、双击放大/还原、拖动边界约束、底部 −/＋ 缩放按钮与百分比复位；新增沉浸式全屏与全屏内横屏切换；缩放后按档位（1×/1.5×/2.2×/3×，上限 12M 像素）自动重渲染高分辨率位图，升级失败保留旧图
- **幻灯片全屏 / 文档图片全屏**：统一改用新的 `ZoomablePane` 缩放容器（修掉旧全屏「以屏幕中心缩放、能把页面拖出屏幕、无双击」的问题，并隐藏系统栏、显示缩放百分比）
- **重排文档字号缩放**：DOCX / DOC / XLSX 等工作表与电子书阅读界面右下角新增「A− 100% A＋」胶囊（70%–220%，点百分比复位），通过覆盖 `LocalDensity.fontScale` 统一缩放全部字号
- **PPTX 颜色与项目符号**：修 `lumOff` 被当乘数（应为亮度偏移量）、支持 `alpha`/`alphaMod`（7% 半透明底板不再画成不透明色块）；`buChar` 段落渲染时补「• 」
- 新增 `ZoomMathTest`（10 个纯函数测试：焦点缩放不漂移、边界夹紧、双击切换、按钮缩放、清晰度档位、适应宽度尺寸），并在 `workReportPptxLayout` 中补充半透明填充与项目符号断言；测试总数 51
- 51 个单元测试全部通过，Lint 0 error，Debug APK 构建成功

### 1.0.6（2026-12-25）
- **修复 PPTX 文字「都挤压了」**：版式视图把字号折算成 Compose sp 时只除了系统字体缩放 `fontScale`，漏除屏幕密度 `density`，导致文字实际按 `density`（手机上约 2.75–3.5 倍）放大后大量折行、溢出文本框被裁切；现按 `sp = px / (density × fontScale)` 换算
- **行距 / 段距真正生效**：`<a:lnSpc><a:spcPct val="125000"/>`、`<a:spcBef><a:spcPts val="…"/>` 的数值在子元素上，旧代码读的是容器自身属性所以恒为默认值；现读取 `spcPct`（百分比，基准 1.2 × 字号）与 `spcPts`（绝对磅值），并新增 `spcAft` 段后距
- 支持 `normAutofit`（`fontScale` 自动缩字号、`lnSpcReduction` 压行距）与 `bodyPr wrap="none"`（不折行）
- **还原分隔线**：`cxnSp` 连接线不再跳过，按描边色画成细长色块（如汇报页里的横向分隔线）
- 新增真实样张 `work-report.pptx` 与 `workReportPptxLayout` 测试（6 页、页面尺寸、28pt 字号、125% 行距、连接线色块、字号换算公式），测试总数 41；41 个单元测试全部通过，Lint 0 error，Debug APK 构建成功

### 1.0.5（2026-12-25）
- **修复 `.dts` 等文件在微信“打开方式”里看不到本应用**：原清单只列了 `text/*`、Office、PDF、`application/octet-stream` 等 MIME 白名单，微信对 `.cpp` 传的是 `text/*` 能命中，对 `.dts` 这类未知扩展名传的 MIME 不在白名单里就匹配不到；现改为 `*/*` 通配 + 仅 scheme 兜底，任何类型文件都会列出本应用
- 新增 `ACTION_SEND` 分享入口（`EXTRA_STREAM` / `ClipData`）
- 文件类型识别增加设备树内容特征（无扩展名也能识别为设备树源码并高亮）；新增 `dtsDetection` 测试，测试总数 40
- 40 个单元测试全部通过，Lint 0 error，Debug APK 构建成功

### 1.0.4（2026-12-25）
- 文本 / 源码查看（`.cpp` / `.c` / `.h` 等）新增**横屏查看**与**全屏查看**：标题栏两个按钮；全屏时沉浸式隐藏系统栏与应用栏，悬浮退出/横竖屏切换按钮，多页文件带悬浮翻页条，返回键先退全屏
- 文本滚动状态（纵向列表 + 横向滚动）提升到 `ViewerScreen` 持有，进出全屏不再跳回页首
- 39 个单元测试全部通过，Lint 0 error，Debug APK 构建成功

### 1.0.3（2026-12-25）
- **修复图片型 `.ppt` 打不开**：WPS 导出的"每页一张图"幻灯片里既没有 `ClientAnchor` 也没有任何文字，旧逻辑直接报"没有可提取的文字"；现在改为按 `OfficeArtBStoreContainer` 的 BSE 表从 `Pictures` 流取图，无锚点时整页铺满绘制
- `MediaSink` 增加字节落盘接口，供旧版 Office 的非 zip 图片使用
- 新增真实样本 `powerpoint-picture.ppt`（6 页、6 张图、无文字）与 `pptPictureSlides` 测试，测试总数 39
- 39 个单元测试全部通过，Lint 0 error，Debug APK 构建成功

### 1.0.2（2026-12-25）
- **幻灯片改为原版式渲染**：新增 `PptxCanvas`（OOXML 几何/主题色/图片/表格解析）、`SlideCanvas` 模型与 `SlideCanvasView`（Compose Canvas 绘制 + 全屏缩放），PPTX 不再只是"提取文字重排"
- 占位符位置支持 `layout → master` 两级继承，修复空 `spPr` 幻灯片所有形状堆在左上角的问题
- **旧版 `.ppt` 也支持版式视图**：解析 OfficeArt `ClientAnchor`（master unit，1/576 英寸）还原文字框位置，兼容大纲表与内联两种文字存法
- 查看页新增「原版式 / 文字」切换；新增 `pptLayoutCanvas`、`pptxLayoutCanvas` 测试，测试总数 38
- 38 个单元测试全部通过，Lint 0 error，Debug APK 构建成功

### 1.0.1（2026-12-25）
- 修复 `.ppt` 打不开／整页空白：PowerPoint 与 WPS 保存的旧版演示文稿把文字放在 `SlideListWithText` 大纲表里，Slide 内只有 `OutlineTextRefAtom` 索引；原实现只读内联 `TextCharsAtom`，导致提取不到正文。现同时解析大纲表并按索引取回，内联文本作为并列路径保留
- 标题识别扩展为 Title / Centred Title / Vertical Title / Subtitle，只取首行作标题，同一文本框里的其余行回到正文
- 新增 2 个由 PowerPoint 真实保存的 `.ppt` 样张测试（大纲表结构、内联结构各一），测试总数 37
- 37 个单元测试全部通过，Lint 0 error，Debug APK 构建成功

### 1.0.0（2026-12-25）
- 首个完整版本：文本/源码（17 语言高亮、14 编码、128KB 分页、全文搜索）、Office（OOXML + 旧版二进制 + ODF + RTF）、Kindle（MOBI/KF8）+ EPUB + FB2、PDF、HEX 偏移跳转、Material 3 首页/阅读设置/最近文件
- 35 个单元测试全部通过，Lint 0 error，Debug APK 构建成功