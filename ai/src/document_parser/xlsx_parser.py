"""XLSX → Markdown. 첫 시트만 읽는다 (v1 범위 — 다중 시트는 근거 없음)."""

import datetime
import re
import zipfile
from pathlib import Path

import openpyxl
from openpyxl.utils import range_boundaries

from .models import PageResult, ParseError, ParseResult
from .tabular_markdown import rows_to_markdown


# openpyxl 은 합친 범위의 칸을 여는 순간 모두 만든다(칸당 약 1KB). 일정표에서 합친 칸은
# 많아야 수천 개라, 열이나 행을 통째로 합친 파일만 여기에 걸린다.
_MAX_MERGED_CELLS = 100_000
_MERGE_REF = re.compile(rb'<(?:\w+:)?mergeCell\s[^>]*?ref="([^"]+)"')


def parse_xlsx(path: Path) -> ParseResult:
    try:
        if _merged_cell_count(path) > _MAX_MERGED_CELLS:
            return ParseResult(
                error=ParseError(
                    "too_many_merged_cells",
                    "합친 칸이 너무 많은 XLSX입니다. 열이나 행 전체를 합친 곳을 풀고 다시 올려 주세요.")
            )
        workbook = openpyxl.load_workbook(path, data_only=True)
    except Exception:
        return ParseResult(
            error=ParseError("corrupt_document", "XLSX 파일을 읽을 수 없습니다.")
        )

    sheet = workbook[workbook.sheetnames[0]]
    warnings = tuple(
        f"시트 '{name}'는 무시했습니다 — 첫 시트만 지원합니다."
        for name in workbook.sheetnames[1:]
    )

    rows = _sheet_rows(sheet)

    try:
        markdown = rows_to_markdown(rows)
    except ValueError:
        return ParseResult(
            error=ParseError("not_tabular", "표로 인식할 수 없는 XLSX입니다.")
        )

    return ParseResult(
        text=markdown,
        pages=(PageResult(page=1, text=markdown, method="native", quality_score=1.0),),
        quality_score=1.0,
        warnings=warnings,
    )


def _merged_cell_count(path: Path) -> int:
    """파일을 열지 않고 합친 칸이 모두 몇 개인지 센다. 여는 순간에는 모든 시트가 읽힌다."""
    count = 0
    with zipfile.ZipFile(path) as archive:
        for name in archive.namelist():
            if not (name.startswith("xl/worksheets/") and name.endswith(".xml")):
                continue
            with archive.open(name) as part:
                rest = b""
                while chunk := part.read(1 << 20):
                    # 태그가 조각 사이에서 잘리지 않게 마지막 `>` 뒤는 다음 조각에 붙인다.
                    whole, _, rest = (rest + chunk).rpartition(b">")
                    for ref in _MERGE_REF.findall(whole + b">"):
                        min_col, min_row, max_col, max_row = range_boundaries(ref.decode())
                        count += (max_col - min_col + 1) * (max_row - min_row + 1)
    return count


def _sheet_rows(sheet) -> list[list[str]]:
    merged_lookup = {}
    for merged_range in sheet.merged_cells.ranges:
        top_left = sheet.cell(merged_range.min_row, merged_range.min_col).value
        for row in range(merged_range.min_row, merged_range.max_row + 1):
            for col in range(merged_range.min_col, merged_range.max_col + 1):
                merged_lookup[(row, col)] = top_left

    # 파일에 실제로 있는 칸만 본다. `iter_rows()` 는 첫 칸과 마지막 칸 사이의 빈칸까지
    # 모두 만들어서, 멀리 떨어진 칸 하나가 메모리를 GB 단위로 쓴다. 공개 API 에는 있는
    # 칸만 도는 방법이 없어 `_cells` 를 쓴다. 글자가 하나도 없는 행과 열은 뺀다.
    texts = {}
    for position, cell in sheet._cells.items():
        text = _cell_text(cell, merged_lookup)
        if text.strip():
            texts[position] = text
    rows = sorted({row for row, _ in texts})
    columns = sorted({column for _, column in texts})
    return [[texts.get((row, column), "") for column in columns] for row in rows]


def _cell_text(cell, merged_lookup: dict) -> str:
    value = merged_lookup.get((cell.row, cell.column), cell.value)
    if value is None:
        return ""
    if isinstance(value, (datetime.datetime, datetime.date, datetime.time)):
        return _format_datetime(value, cell.number_format or "")
    return str(value)


def _format_datetime(value, number_format: str) -> str:
    """값의 타입이 아니라 셀 서식으로 날짜/시간 표시 여부를 정한다.

    `datetime.time(0, 0)`은 파이썬에서 falsy 가 아니라서, 값 타입만 보면 날짜만
    있는 셀(내부적으로 자정 시각이 채워진 `datetime.datetime`)에도 "00:00"이
    잘못 붙는다 — 스파이크에서 실측한 버그다. 서식 문자열에 실제로 시간 토큰(`h`)이
    있는지로 판단해야 정확하다.
    """
    fmt = number_format.lower()
    has_time = "h" in fmt
    has_date = any(token in fmt for token in "ymd")
    if has_date and has_time:
        return value.strftime("%Y-%m-%d %H:%M")
    if has_time:
        return value.strftime("%H:%M")
    return value.strftime("%Y-%m-%d")
