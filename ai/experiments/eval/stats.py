"""통계 — 문항 단위 신뢰구간·잡음 분해·짝 비교 채택 판정(스펙 4.7).

문항마다 시도 평균을 먼저 낸 뒤 문항끼리 평균 ± 1.96 × 표본표준편차/√문항수. 시도(같은 문항의 반복)는 서로
독립이 아니므로 시도를 한 표본으로 세지 않는다.
"""

from __future__ import annotations

import json
import math
import statistics
from collections import Counter
from pathlib import Path

Z = 1.96
NAN = float("nan")


def item_means(rows: list[dict], key: str = "score") -> dict[str, float]:
    """문항별 시도 평균. `key` 값이 없거나 None 인 기록(빠진 기록)은 뺀다. 참/거짓은 1/0."""
    by_item: dict[str, list[float]] = {}
    for row in rows:
        value = row.get(key)
        if value is not None:
            by_item.setdefault(row["id"], []).append(float(value))
    return {item: statistics.mean(values) for item, values in by_item.items()}


def mean_ci(values: list[float]) -> tuple[float, float, float]:
    """(평균, 하한, 상한). n<2 면 구간은 (nan, nan), n=0 이면 평균도 nan."""
    n = len(values)
    if n == 0:
        return NAN, NAN, NAN
    m = statistics.mean(values)
    if n < 2:
        return m, NAN, NAN
    half = Z * statistics.stdev(values) / math.sqrt(n)
    return m, m - half, m + half


def paired_diff(base: dict[str, float], new: dict[str, float]) -> tuple[float, float, float, int]:
    """두 쪽에 모두 있는 문항만 (새 − 기준): (평균 차이, 하한, 상한, 문항 수)."""
    diffs = [new[i] - base[i] for i in base if i in new]
    return (*mean_ci(diffs), len(diffs))


def _var(values: list[float]) -> float:
    return statistics.variance(values) if len(values) >= 2 else 0.0


def noise(rows: list[dict], key: str = "score") -> dict:
    """잡음 분해. within = 시도가 2번 이상인 문항의 시도 간 표본분산 평균, k = 문항별 시도 수의 최빈값(같으면 큰 쪽),
    between = 문항 평균들의 분산 − within/k (0 아래면 0)."""
    by_item: dict[str, list[float]] = {}
    for row in rows:
        if row.get(key) is not None:
            by_item.setdefault(row["id"], []).append(float(row[key]))
    repeated = [v for v in by_item.values() if len(v) >= 2]
    within = statistics.mean(_var(v) for v in repeated) if repeated else 0.0
    counts = Counter(len(v) for v in by_item.values())
    k = max(counts, key=lambda c: (counts[c], c)) if counts else 0
    means = [statistics.mean(v) for v in by_item.values()]
    between = max(0.0, _var(means) - within / k) if k else 0.0
    return {"within": within, "between": between, "k": k, "n": len(by_item)}


def mde(tau2: float, within: float, k: int, n: int) -> float:
    """짝 비교 구간 반너비 = 가를 수 있는 최소 차이. tau2 = 두 설정 사이 문항별 참 차이의 분산 추정."""
    if n <= 0 or k <= 0:
        return NAN
    return Z * math.sqrt((tau2 + 2 * within / k) / n)


def decide(score_diff: tuple, wrong_diff: tuple) -> str:
    """채택 규칙(스펙 4.7): 틀림률 차이 하한 > 0 → 기각(점수와 무관) · 점수 차이 하한 > 0 → 채택 · 그 밖 → 가를 수 없음.
    구간을 못 낸(nan) 쪽은 비교가 거짓이라 「가를 수 없음」으로 간다."""
    if wrong_diff[1] > 0:
        return "기각"
    if score_diff[1] > 0:
        return "채택"
    return "가를 수 없음"


# 판정기 검증 수치(Task 10 이 쓴다). 보고서·짝 비교는 이 판정기(`judge_id`)의 것일 때만 싣는다.
VALIDATION_PATH = Path(__file__).resolve().parent / "results" / "judge-validation.json"
VALIDATION_KEYS = ("model", "judge_id", "n", "agreement", "wrong_recall", "correct_as_wrong", "status")


def judge_validation(judge_id: str | None, path: Path | None = None) -> dict | None:
    """검증 파일에서 정해진 칸만 돌려준다. 파일이 없거나 `judge_id` 가 다르면 None(전체를 덤프하지 않는다)."""
    path = path or VALIDATION_PATH
    if not judge_id or not path.exists():
        return None
    data = json.loads(path.read_text(encoding="utf-8"))
    if data.get("judge_id") != judge_id:
        return None
    return {k: data[k] for k in VALIDATION_KEYS if k in data}
