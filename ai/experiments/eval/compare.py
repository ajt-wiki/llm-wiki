"""짝 비교 — 기준 결과와 새 결과를 같은 문항판·같은 평가 위키·같은 판정기로 채점한 것끼리만 비교한다(스펙 4.7).

    uv run --extra deepagents python experiments/eval/compare.py <기준폴더> <새폴더> [--split test]

`graded.json` 의 `judge_id`·`dataset_sha`(dataset.json sha256)·`wiki_hash`(평가 위키 판 1 해시)·`asOf`(일정 날짜
기준)가 하나라도 다르거나 없으면 거부한다. 판정 미완이 있거나 단계만 채점한 결과는 채택 판정을 내지 않는다.
판정기 검증 파일이 없거나, 이 판정기의 것이 아니거나, `status` 가 「통과」가 아니면(없어도) 결정을 보류한다.
채택·기각은 판정용(test)에서만 낸다 — 개발용(dev) 비교는 숫자만 내는 진단용이다(스펙 반목표 2).
판정용은 합계만 쓴다 — 문항 id·답·판정 이유를 싣지 않는다(칸막이). 결과는 `<새폴더>/compare-<split>.md`
(개발용 비교가 판정용 비교 파일을 덮어쓰지 않게 나눈다).
"""

from __future__ import annotations

import argparse
import json
import statistics
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import stats  # noqa: E402

SAME_KEYS = ("judge_id", "dataset_sha", "wiki_hash", "asOf")


class CompareRefused(Exception):
    """비교할 수 없는 두 결과."""


def _load(folder: Path) -> dict:
    return json.loads((folder / "graded.json").read_text(encoding="utf-8"))


def check_comparable(base: dict, new: dict) -> None:
    for key in SAME_KEYS:
        a, b = base["summary"].get(key), new["summary"].get(key)
        if a is None or b is None:
            raise CompareRefused(f"{key} 가 없다(기준 {a}, 새 {b}) — 다시 채점할 것")
        if a != b:
            raise CompareRefused(f"{key} 가 다르다(기준 {a}, 새 {b}) — 같은 조건끼리만 비교한다")


def _scored(graded: dict, split: str) -> list[dict]:
    return [{**r, "_wrong": r["label"] == "wrong"} for r in graded["results"]
            if r["split"] == split and r["score"] is not None]


def _fmt(t: tuple) -> str:
    m, lo, hi = t[:3]
    return "-" if m != m else f"{m:+.3f} [{lo:+.3f}, {hi:+.3f}]"


def compare(base_dir: Path, new_dir: Path, split: str = "test") -> str:
    base, new = _load(base_dir), _load(new_dir)
    stages_only = base["summary"]["mode"] == "stages-only" or new["summary"]["mode"] == "stages-only"
    if not stages_only:       # 단계만 채점한 결과는 판정기가 없으니 해시 대조보다 먼저 걸러야 이유가 맞게 나온다
        check_comparable(base, new)
    lines = [f"# 짝 비교 ({split})", ""]
    if not stages_only:
        lines += [f"- 판정기 {base['summary']['judge_id']} · 문항판 {base['summary']['dataset_sha'][:12]} · "
                  f"위키 {base['summary']['wiki_hash'][:12]}", ""]
    incomplete = [(name, g["summary"]["judge_incomplete"]) for name, g in (("기준", base), ("새", new))
                  if g["summary"]["judge_incomplete"]]
    if incomplete:
        lines += ["> **판정 미완** " + ", ".join(f"{n} {c}건" for n, c in incomplete)
                  + " — 채택 판정을 내지 않는다. 다시 돌려 마저 판정할 것.", ""]
    if stages_only:
        lines += ["> 단계만 채점한 결과는 점수가 없어 비교할 수 없다.", ""]
        return "\n".join(lines + [""])
    b_rows, n_rows = _scored(base, split), _scored(new, split)
    score = stats.paired_diff(stats.item_means(b_rows), stats.item_means(n_rows))
    wrong = stats.paired_diff(stats.item_means(b_rows, "_wrong"), stats.item_means(n_rows, "_wrong"))
    lines += [f"- 문항 {score[3]}개(두 쪽에 모두 있는 문항)",
              f"- 점수 차이(새 − 기준): {_fmt(score)}",
              f"- 틀림률 차이(새 − 기준): {_fmt(wrong)}"]
    validation = stats.judge_validation(base["summary"]["judge_id"])
    if split != "test":
        lines += ["- 참고: 개발용(dev) 비교는 진단용이다 — 채택·기각은 판정용(test) 비교에서만 정한다(스펙 반목표 2).", ""]
    else:
        if incomplete:
            verdict = "판정 미완 — 채택 판정 없음"
        elif validation is None:
            verdict = "판정기 검증 전 — 결정 보류"
        elif validation.get("status") == "검증 미달":
            verdict = "판정기 검증 미달 — 결정 보류"
        elif validation.get("status") != "통과":
            verdict = "판정기 검증 상태가 적혀 있지 않다 — 결정 보류"
        else:
            verdict = stats.decide(score[:3], wrong[:3])
        lines += [f"- **판정: {verdict}**", ""]
    nb, nn = stats.noise(b_rows), stats.noise(n_rows)
    if nb["k"] != nn["k"]:
        lines += [f"> 경고: 두 쪽의 시도 횟수가 다르다(기준 {nb['k']}회, 새 {nn['k']}회) — 같은 횟수로 돌려야 한다(스펙 4.7).", ""]
    lines += ["## 잡음과 가를 수 있는 최소 차이", "",
              f"- 기준: 시도 {nb['k']}회 · 문항 안 분산 {nb['within']:.4f} · 문항 사이 분산 {nb['between']:.4f}",
              f"- 새: 시도 {nn['k']}회 · 문항 안 분산 {nn['within']:.4f} · 문항 사이 분산 {nn['between']:.4f}"]
    bm, nm = stats.item_means(b_rows), stats.item_means(n_rows)
    diffs = [nm[i] - bm[i] for i in bm if i in nm]
    k = min(nb["k"], nn["k"])
    if len(diffs) >= 2 and k:
        within = (nb["within"] + nn["within"]) / 2
        tau2 = max(0.0, statistics.variance(diffs) - 2 * within / k)
        lines += [f"- 문항별 참 차이 분산 추정 tau2 = max(0, var(d) − 2·within/k) = {tau2:.4f}",
                  f"- 지금의 최소 차이(mde, 점수 척도) = {stats.mde(tau2, within, k, len(diffs)):.3f}"]
    else:
        lines += ["- tau2·mde 를 낼 수 없다(문항 2개 미만 또는 시도 없음)."]
    lines += ["", "기준 라벨은 Claude 가 만들었고 사람 검증은 아니다.", ""]
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="두 결과 폴더를 짝 비교한다.")
    parser.add_argument("base", type=Path)
    parser.add_argument("new", type=Path)
    parser.add_argument("--split", default="test", choices=("dev", "test"))
    args = parser.parse_args(argv)
    try:
        text = compare(args.base, args.new, args.split)
    except CompareRefused as error:
        print(f"비교 거부: {error}", file=sys.stderr)
        return 2
    (args.new / f"compare-{args.split}.md").write_text(text, encoding="utf-8")
    print(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
