#!/usr/bin/env python3
"""生成 DOCX / XLSX「原版式」回归样张（仅测试用，放入 app/src/test/resources/samples/）。

运行：python3 tools/make_layout_samples.py app/src/test/resources/samples
依赖：python-docx、openpyxl、Pillow
"""
import sys
from pathlib import Path

from docx import Document
from docx.enum.section import WD_ORIENT
from docx.enum.table import WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_BREAK
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Cm, Pt, RGBColor
from openpyxl import Workbook
from openpyxl.styles import Alignment, Border, Font, PatternFill, Side
from openpyxl.utils import get_column_letter
from PIL import Image, ImageDraw


def shade_cell(cell, fill_hex):
    tc_pr = cell._tc.get_or_add_tcPr()
    shd = OxmlElement("w:shd")
    shd.set(qn("w:val"), "clear")
    shd.set(qn("w:color"), "auto")
    shd.set(qn("w:fill"), fill_hex)
    tc_pr.append(shd)


def set_cell_borders(cell, color="808080", size="8"):
    tc_pr = cell._tc.get_or_add_tcPr()
    borders = OxmlElement("w:tcBorders")
    for edge in ("top", "left", "bottom", "right"):
        el = OxmlElement(f"w:{edge}")
        el.set(qn("w:val"), "single")
        el.set(qn("w:sz"), size)
        el.set(qn("w:color"), color)
        borders.append(el)
    tc_pr.append(borders)


def make_docx(out: Path, img_path: Path):
    doc = Document()
    sec = doc.sections[0]
    sec.orientation = WD_ORIENT.PORTRAIT
    sec.page_width = Cm(21)
    sec.page_height = Cm(29.7)
    sec.left_margin = Cm(2)
    sec.right_margin = Cm(2)
    sec.top_margin = Cm(2.5)
    sec.bottom_margin = Cm(2.5)

    # 标题：22pt 加粗居中、深蓝
    title = doc.add_paragraph()
    title.alignment = WD_ALIGN_PARAGRAPH.CENTER
    title.paragraph_format.space_after = Pt(12)
    run = title.add_run("2026 年度设备巡检报告")
    run.font.size = Pt(22)
    run.font.bold = True
    run.font.color.rgb = RGBColor(0x1F, 0x3A, 0x5F)

    # 正文：混排 run + 首行缩进 2 字符（21pt）+ 1.5 倍行距
    body = doc.add_paragraph()
    pf = body.paragraph_format
    pf.first_line_indent = Pt(21)
    pf.line_spacing = 1.5
    pf.space_after = Pt(6)
    body.add_run("本次巡检覆盖全部产线设备，")
    r = body.add_run("重点结论")
    r.bold = True
    body.add_run("：共有 ")
    r = body.add_run("3 台设备离线")
    r.font.color.rgb = RGBColor(0xC0, 0x00, 0x00)
    r.bold = True
    body.add_run("，")
    r = body.add_run("已通知运维处理")
    r.underline = True
    r.italic = True
    body.add_run("。其余设备运行正常，详见表 1。")

    # 标题 1
    h = doc.add_heading("一、巡检概况", level=1)

    # 项目符号列表
    for text in ["一号产线：12 台设备在线", "二号产线：10 台设备在线，1 台离线", "三号产线：9 台设备在线，2 台离线"]:
        doc.add_paragraph(text, style="List Bullet")

    # 表格 3 列 4 行：首行前两列合并 + 表头底色
    table = doc.add_table(rows=4, cols=3)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    table.style = "Table Grid"
    headers = ["产线", "设备", "状态"]
    merged = table.cell(0, 0).merge(table.cell(0, 1))
    merged.text = "基础信息"
    table.cell(0, 2).text = "状态"
    for c in range(3):
        cell = table.cell(0, c)
        shade_cell(cell, "D9E2F3")
        for p in cell.paragraphs:
            p.alignment = WD_ALIGN_PARAGRAPH.CENTER
            for run in p.runs:
                run.bold = True
    rows = [
        ("一号产线", "贴片机 SMT-01", "在线"),
        ("二号产线", "回流焊 RF-02", "离线"),
        ("三号产线", "AOI 检测仪", "在线"),
    ]
    for ri, row in enumerate(rows, start=1):
        for ci, val in enumerate(row):
            cell = table.cell(ri, ci)
            cell.text = val
            set_cell_borders(cell)
    # 第一列宽度
    for row in table.rows:
        row.cells[0].width = Cm(4)
        row.cells[1].width = Cm(7)
        row.cells[2].width = Cm(4)

    # 图片 12cm 宽
    pic_para = doc.add_paragraph()
    pic_para.alignment = WD_ALIGN_PARAGRAPH.CENTER
    pic_para.add_run().add_picture(str(img_path), width=Cm(12))

    # 分页后第二页
    doc.add_paragraph().add_run().add_break(WD_BREAK.PAGE)
    doc.add_heading("二、处理建议", level=2)
    p2 = doc.add_paragraph("对离线设备安排现场检修，并在 24 小时内复查。")
    p2.alignment = WD_ALIGN_PARAGRAPH.RIGHT

    doc.save(str(out))


def make_merge_docx(out: Path):
    """纵向合并（vMerge）+ 编号列表（List Number）样张。"""
    doc = Document()
    doc.add_heading("合并单元格与编号列表", level=1)
    for text in ["第一项检查设备电源", "第二项检查网线连接", "第三项填写巡检记录"]:
        doc.add_paragraph(text, style="List Number")

    table = doc.add_table(rows=4, cols=3)
    table.style = "Table Grid"
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    head = table.cell(0, 0).merge(table.cell(0, 1))
    head.text = "项目"
    table.cell(0, 2).text = "值"
    for c in range(3):
        for p in table.cell(0, c).paragraphs:
            p.alignment = WD_ALIGN_PARAGRAPH.CENTER
            for run in p.runs:
                run.bold = True

    merged = table.cell(1, 0).merge(table.cell(2, 0))
    merged.text = "第一组"
    table.cell(1, 1).text = "项目甲"
    table.cell(1, 2).text = "10"
    table.cell(2, 1).text = "项目乙"
    table.cell(2, 2).text = "20"
    table.cell(3, 0).text = "第二组"
    table.cell(3, 1).text = "项目丙"
    table.cell(3, 2).text = "30"
    # 合并单元格垂直居中
    tc_pr = merged._tc.get_or_add_tcPr()
    va = OxmlElement("w:vAlign")
    va.set(qn("w:val"), "center")
    tc_pr.append(va)
    doc.save(str(out))


def make_xlsx(out: Path):
    wb = Workbook()
    ws = wb.active
    ws.title = "巡检台账"

    thin = Side(style="thin", color="808080")
    border = Border(left=thin, right=thin, top=thin, bottom=thin)

    ws.merge_cells("A1:F1")
    ws["A1"] = "2026 年度设备巡检台账"
    ws["A1"].font = Font(size=16, bold=True, color="FFFFFF")
    ws["A1"].fill = PatternFill("solid", fgColor="1F4E79")
    ws["A1"].alignment = Alignment(horizontal="center", vertical="center")
    for col in range(1, 7):
        ws.cell(row=1, column=col).border = border
    ws.row_dimensions[1].height = 30

    headers = ["序号", "设备名称", "型号", "状态", "巡检日期", "备注"]
    for i, h in enumerate(headers, start=1):
        c = ws.cell(row=2, column=i, value=h)
        c.font = Font(bold=True)
        c.fill = PatternFill("solid", fgColor="D9E2F3")
        c.alignment = Alignment(horizontal="center", vertical="center")
        c.border = border
    ws.row_dimensions[2].height = 22

    data = [
        (1, "贴片机", "SMT-01", "正常", "2026-12-01", "例行巡检"),
        (2, "回流焊", "RF-02", "离线", "2026-12-01", "温控模块异常，待更换"),
        (3, "AOI 检测仪", "AOI-03", "正常", "2026-12-02", None),
        (4, "波峰焊", "WS-04", "正常", "2026-12-02", None),
    ]
    for ri, row in enumerate(data, start=3):
        for ci, val in enumerate(row, start=1):
            c = ws.cell(row=ri, column=ci, value=val)
            c.border = border
            c.alignment = Alignment(vertical="center", wrap_text=(ci == 6))
            if ci == 4 and val == "离线":
                c.font = Font(color="C00000", bold=True)
                c.fill = PatternFill("solid", fgColor="FCE4D6")
            elif ci == 4:
                c.font = Font(color="2E7D32")
        ws.row_dimensions[ri].height = 20

    widths = {"A": 6, "B": 16, "C": 12, "D": 9, "E": 13, "F": 26}
    for col, w in widths.items():
        ws.column_dimensions[col].width = w

    ws2 = wb.create_sheet("汇总")
    ws2.merge_cells("A1:B1")
    ws2["A1"] = "状态统计"
    ws2["A1"].font = Font(bold=True)
    ws2["A1"].alignment = Alignment(horizontal="center")
    ws2["A2"], ws2["B2"] = "正常", 3
    ws2["A3"], ws2["B3"] = "离线", 1
    ws2.column_dimensions["A"].width = 12
    ws2.column_dimensions["B"].width = 10

    wb.save(str(out))


def make_png(path: Path):
    img = Image.new("RGB", (640, 320), "#E8F0FE")
    d = ImageDraw.Draw(img)
    for i in range(8):
        d.rectangle([20 + i * 76, 40, 70 + i * 76, 280], fill="#4472C4")
    img.save(str(path))


def main():
    out_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("app/src/test/resources/samples")
    out_dir.mkdir(parents=True, exist_ok=True)
    tmp_png = Path("/tmp/_layout_sample_chart.png")
    make_png(tmp_png)
    make_docx(out_dir / "layout-sample.docx", tmp_png)
    make_merge_docx(out_dir / "merge-sample.docx")
    make_xlsx(out_dir / "layout-sample.xlsx")
    print("written:", out_dir / "layout-sample.docx", out_dir / "merge-sample.docx", out_dir / "layout-sample.xlsx")


if __name__ == "__main__":
    main()