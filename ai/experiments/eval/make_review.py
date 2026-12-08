"""사람 검수용 표를 만든다 — `review.md`.

문항마다 질문·정답·근거 문장을 한 줄로 보여 준다. 검수자는 「판정」 칸에 O(맞음) 또는 고칠 점을
적는다. 평가 세트는 Claude 가 원본을 읽고 썼으므로, 사람이 보지 않은 문항은 Claude 의 실수를
그대로 물려받는다(Shankar et al. 2024, "Who Validates the Validators?").

    uv run --extra deepagents python experiments/eval/make_review.py
"""

from __future__ import annotations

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
    data = evalset.load()
    items = data["items"]
    lines = ["# 평가 세트 검수표", "",
             "판정 칸에 **O**(맞음) 또는 고칠 점을 적는다. 볼 것: 질문이 실제 직원이 할 법한가, 정답이 "
             "원본과 맞는가, 정답 대안이 너무 넓거나 좁지 않은가, 근거가 그 질문의 답인가.", "",
             "| id | 유형 | 묻는 사람 | 질문 | 정답(모두 있어야 함, / 는 대안) | 근거 | 판정 |",
             "| --- | --- | --- | --- | --- | --- | --- |"]
    for item in items:
        if item.get("refuse"):
            gold = "모른다고 답한다"
            if item.get("must_not"):
                gold += " · 나오면 안 됨: " + ", ".join("/".join(g) for g in item["must_not"])
        else:
            gold = " + ".join("/".join(g) for g in item["must"])
            if item.get("derived"):
                gold += f" ({item['derived']})"
        evidence = " ⏎ ".join(
            f"[일정 {e['schedule']}]" if "schedule" in e else f"{e['doc']}: “{e['quote']}”"
            for e in item.get("evidence", [])) or (item.get("note") or "")
        asker = {"dev": "개발팀", "ops": "운영팀"}[item.get("asker", "dev")]
        question = item["question"]
        if item.get("followup_of"):
            question = f"(앞 질문 {item['followup_of']} 뒤) {question}"
        lines.append(f"| {item['id']} | {KIND_NAMES[item['kind']]} | {asker} | {_cell(question)} | "
                     f"{_cell(gold)} | {_cell(evidence)} |  |")
    (HERE / "review.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"{len(items)}문항 → {HERE / 'review.md'}")


if __name__ == "__main__":
    main()
