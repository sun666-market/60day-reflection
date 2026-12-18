# -*- coding: utf-8 -*-
"""生成电脑桌面版反思工作簿：每天一页签，结构与手机网页表格一致。"""
import os
import pathlib
import sys
from datetime import date, timedelta

from openpyxl import Workbook
from openpyxl.styles import Alignment, Border, Font, PatternFill, Side

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "lib"))
import config as cfgmod  # noqa: E402

_CFG = cfgmod.load()
TITLE = cfgmod.get(_CFG, "general", "title", "60 天反思")
START = date.fromisoformat(cfgmod.get(_CFG, "general", "start_date", "2026-12-18"))
DAYS = cfgmod.get_int(_CFG, "general", "days", 60)
ROWS = 20  # 每天预填的序号行数
OUT = cfgmod.get(
    _CFG, "pc", "workbook_path",
    str(pathlib.Path.home() / "Desktop" / "60天反思.xlsx"))


def main():
    force = "--force" in sys.argv
    if os.path.exists(OUT) and not force:
        print(f"已存在，未覆盖：{OUT}（要覆盖加 --force）")
        return 1

    wb = Workbook()
    wb.remove(wb.active)

    thin = Side(style="thin", color="C9D1DB")
    border = Border(left=thin, right=thin, top=thin, bottom=thin)

    fill_title = PatternFill("solid", fgColor="1F2937")
    fill_head = PatternFill("solid", fgColor="374151")
    fill_even = PatternFill("solid", fgColor="F5F8FC")

    font_title = Font(name="微软雅黑", size=16, bold=True, color="FFFFFF")
    font_head = Font(name="微软雅黑", size=11, bold=True, color="FFFFFF")
    font_no = Font(name="微软雅黑", size=11, color="374151")
    font_body = Font(name="微软雅黑", size=11, color="111827")

    align_center = Alignment(horizontal="center", vertical="center", wrap_text=True)
    align_body = Alignment(horizontal="left", vertical="top", wrap_text=True)

    for i in range(1, DAYS + 1):
        d = START + timedelta(days=i - 1)
        label = f"{d.month}.{d.day:02d}"
        ws = wb.create_sheet(str(i))
        ws.sheet_properties.tabColor = "4F81BD"

        ws.column_dimensions["A"].width = 6.5
        ws.column_dimensions["B"].width = 44
        ws.column_dimensions["C"].width = 32

        # 第 1 行：合并标题「日期：12.18」
        ws.merge_cells("A1:C1")
        c = ws["A1"]
        c.value = f"日期：{label}"
        c.font = font_title
        c.fill = fill_title
        c.alignment = align_center
        for col in ("A1", "B1", "C1"):
            ws[col].fill = fill_title
            ws[col].border = border
        ws.row_dimensions[1].height = 42

        # 第 2 行：表头
        ws["A2"] = "序号"
        ws["B2"] = f"内容{label}"
        ws["C2"] = "备注"
        for col in ("A2", "B2", "C2"):
            cell = ws[col]
            cell.font = font_head
            cell.fill = fill_head
            cell.alignment = align_center
            cell.border = border
        ws.row_dimensions[2].height = 26

        # 第 3 行起：20 个空行，序号 1..20
        for n in range(1, ROWS + 1):
            r = n + 2
            ws.cell(r, 1, n).font = font_no
            ws.cell(r, 1).alignment = align_center
            ws.cell(r, 1).border = border
            for cidx in (2, 3):
                cell = ws.cell(r, cidx)
                cell.font = font_body
                cell.alignment = align_body
                cell.border = border
            if n % 2 == 0:
                for cidx in (1, 2, 3):
                    ws.cell(r, cidx).fill = fill_even

        # 冻结表头（滚动时标题和表头一直可见）
        ws.freeze_panes = "A3"

        # 打印：A4 纵向、宽度适配一页
        ws.page_setup.orientation = "portrait"
        ws.page_setup.paperSize = ws.PAPERSIZE_A4
        ws.sheet_properties.pageSetUpPr.fitToPage = True
        ws.page_setup.fitToWidth = 1
        ws.page_setup.fitToHeight = 0

    # 说明页（放最后，不占日页签）
    info = wb.create_sheet("说明")
    info.sheet_properties.tabColor = "A6A6A6"
    info.column_dimensions["A"].width = 18
    info.column_dimensions["B"].width = 78
    info.merge_cells("A1:B1")
    info["A1"] = TITLE + " · 说明"
    info["A1"].font = font_title
    info["A1"].fill = fill_title
    info["A1"].alignment = align_center
    info["B1"].fill = fill_title
    info.row_dimensions[1].height = 36

    end = START + timedelta(days=DAYS - 1)
    lines = [
        ("周期", f"{START.year}-{START.month:02d}-{START.day:02d} ～ {end.year}-{end.month:02d}-{end.day:02d}（共 {DAYS} 天，页签 1–{DAYS} 每天一页）"),
        ("怎么填", "内容 = 计划的时间块；备注 = 实际做了什么"),
        ("提醒时间", "每天 " + cfgmod.get(_CFG, "reminders", "reflect", "22:20") + " —— 电脑桌面弹窗 + 手机通知（跟三行反思一起）"),
        ("改提醒时间", "改 config.ini 的 [reminders] reflect，并同步改计划任务时间"),
        ("保存", "改完按 Ctrl+S 保存"),
    ]
    for idx, (k, v) in enumerate(lines, start=2):
        info.cell(idx, 1, k).font = Font(name="微软雅黑", size=11, bold=True, color="1F2937")
        info.cell(idx, 2, v).font = font_body
        info.cell(idx, 1).alignment = Alignment(horizontal="left", vertical="center")
        info.cell(idx, 2).alignment = Alignment(horizontal="left", vertical="center", wrap_text=True)
        info.cell(idx, 1).border = border
        info.cell(idx, 2).border = border
        info.row_dimensions[idx].height = 24

    wb.active = 0
    pathlib.Path(OUT).parent.mkdir(parents=True, exist_ok=True)
    wb.save(OUT)
    print(f"已生成：{OUT}（{DAYS} 天，{START} ～ {end}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
