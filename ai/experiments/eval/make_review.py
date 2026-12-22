"""사람 검수용 표를 만든다 — `review.md`.

문항마다 질문·정답 사실·근거 문장을 한 줄로 보여 준다. 검수자는 「판정」 칸에 O(맞음) 또는 고칠 점을
적는다. 평가 세트는 Claude 가 원본을 읽고 썼으므로, 사람이 보지 않은 문항은 Claude 의 실수를
그대로 물려받는다(Shankar et al. 2024, "Who Validates the Validators?").

    uv run --extra deepagents python experiments/eval/make_review.py            # 개발용 → review.md
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import evalset  # noqa: E402

KIND_NAMES = {"fact": "사실", "current_value": "개정 반영", "decision": "회의 결정",
              "multi_doc": "여러 문서", "unanswerable": "원본에 없음", "permission": "권한 밖",
              "dept_positive": "부서 전용", "schedule": "일정", "mixed": "위키+일정",
              "followup": "후속 질문"}


def _cell(text: str) -> str:
    return text.replace("|", "\\|").replace("\n", " ")


def main() -> None:
    parser = argparse.ArgumentParser(description="평가 세트 검수표")
    parser.add_argument("--split", choices=["dev", "test", "all"], default="dev",
                        help="판정용(test) 문항은 챗봇을 고치는 쪽이 읽지 않는다 — 기본은 개발용만")
    split = parser.parse_args().split
    items = [i for i in evalset.load()["items"] if split == "all" or i["split"] == split]
    lines = ["# 평가 세트 검수표", "",
             "판정 칸에 **O**(맞음) 또는 고칠 점을 적는다. 볼 것: 질문이 실제 직원이 할 법한가, 정답 사실이 "
             "근거 문장과 맞는가(값·조건·주체), 사실이 질문에 답하는 단위인가(너무 넓거나 좁지 않은가), "
             "근거가 그 질문의 답인가.", "",
             "| id | 유형 | 나눔 | 묻는 사람 | 질문 | 정답 사실 ([n] 은 근거 번호) | 근거 | 판정 |",
             "| --- | --- | --- | --- | --- | --- | --- | --- |"]
    for item in items:
        lines.append(_row(item))
    out = HERE / ("review.md" if split == "dev" else f"review-{split}.md")
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"{len(items)}문항 → {out}")


def _gold(item: dict) -> str:
    """정답 칸: 사실 목록, 일정 사실, 금지 출처."""
    if not item["answerable"]:
        parts = ["모른다고 안내한다"]
    else:
        parts = [f"{n + 1}. {fact['text']} " + "".join(f"[{e}]" for e in fact["evidence"])
                 for n, fact in enumerate(item["facts"])]
        parts += [f"일정 {f['schedule']}.{f['field']}" for f in item.get("schedule_facts", [])]
    forbidden = item.get("forbidden") or {}
    banned = forbidden.get("scopes", []) + [f"일정 {k}" for k in forbidden.get("schedules", [])]
    if banned:
        parts.append("출처 금지: " + ", ".join(banned))
    return " ⏎ ".join(parts)


def _row(item: dict) -> str:
    evidence = " ⏎ ".join(
        f"[{n}] 일정 {e['schedule']}" if "schedule" in e else f"[{n}] {e['doc']}: “{e['quote']}”"
        for n, e in enumerate(item.get("evidence", []))) or (item.get("note") or "")
    asker = {"dev": "개발팀", "ops": "운영팀"}[item["asker"]]
    question = item["question"]
    if item.get("followup_of"):
        question = f"(앞 질문 {item['followup_of']} 뒤) {question}"
    return (f"| {item['id']} | {KIND_NAMES[item['kind']]} | {item['split']} | {asker} | "
            f"{_cell(question)} | {_cell(_gold(item))} | {_cell(evidence)} |  |")


if __name__ == "__main__":
    main()
