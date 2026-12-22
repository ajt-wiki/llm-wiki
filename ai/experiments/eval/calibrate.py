"""기준 라벨 도구 — 표본 고르기·익명 내보내기·라벨 합치기·판정기 검증 지표(스펙 4.5).

판정기(`judge.py`)를 믿기 전에 Claude 가 단 기준 라벨과 맞춰 본다. 기준 라벨은 Claude 가 만들었고 사람 검증은 아니다.
이 모듈은 코드 부분만 한다: 표본 → 익명 라벨 입력 → (맥락 없는 라벨러 L1·L2·L3 가 라벨) → 합치기 → 원래 키로 되돌려
저장 → 검증용 100개로 지표.

칸막이: 판정용(test) 문항의 내용·정답·라벨은 화면에 찍지 않는다. 판정용 문항은 개수만, 개발용(dev) 문항은 id 까지 찍는다.

사용(ai/ 에서, 모두 `uv run --extra deepagents python experiments/eval/calibrate.py ...`):
  prelim   --runs DIR... --model claude-haiku-5-5      예비 판정(표본 고르기용. 라벨러에게 주지 않는다)
  sample   --runs DIR... [--n 200]                     표본 200개 + 조정용/검증용 100/100
  export   --runs DIR... --out FILE [--map FILE]       익명 라벨 입력 파일과 익명 키 대응표
  merge    --l1 F --l2 F [--l3 F] [--map FILE]         엇갈림 → 엇갈림 파일(L3 용), L3 가 있으면 최종 라벨(익명 키)
  import   --labels F [--map FILE] [--out FILE]        익명 키 → 원래 키, labels.jsonl 저장
  tune-view --runs DIR... [--model M]                  조정용 라벨(개발용 문항만 내용, 판정용은 개수만)
  validate --runs DIR... --model M [--majority 3]      검증용 100개로 지표(지표만 찍는다)
  write-validation --model M [--majority 3]            results/judge-validation.json (status 는 항상 적는다)
"""

from __future__ import annotations

import argparse
import json
import random
import sys
from collections import Counter, defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import evalset  # noqa: E402
import gold as wiki_gold  # noqa: E402
import grade  # noqa: E402
import judge  # noqa: E402
import stats  # noqa: E402

SEED = 20261218
LABELS_DIR = HERE / "labels" / "v1"
LABELS_PATH = LABELS_DIR / "labels.jsonl"
PRELIM_PATH = LABELS_DIR / "prelim.json"
SAMPLE_PATH = LABELS_DIR / "sample.json"
INPUT_PATH = LABELS_DIR / "labeler-input" / "label-input.jsonl"   # 라벨러에게는 이 폴더만 준다
MAP_PATH = LABELS_DIR / "anon-map.json"
DISAGREE_PATH = LABELS_DIR / "resolver-input" / "disagreements.jsonl"   # L3 에게는 이 폴더와 라벨 입력만 준다
MERGED_PATH = LABELS_DIR / "merged-anon.jsonl"
CACHE_DIR = LABELS_DIR / "judge-cache"

ANSWER_LABELS = ("correct", "unknown", "wrong")
LABELERS = ("claude-L1", "claude-L2", "claude-L3")
SETS = ("tune", "validate")
THRESHOLDS = {"agreement": 0.95, "wrong_recall": 0.90, "correct_as_wrong": 0.05}
PASS, FAIL = "통과", "검증 미달"

Key = tuple  # (결과폴더 이름, 문항 id, 시도 번호)


def _key(value) -> Key:
    folder, item_id, trial = value
    return (str(folder), str(item_id), int(trial))


def _skey(key: Key) -> str:
    return "|".join(str(p) for p in key)


# --- 기록 읽기 ----------------------------------------------------------------------------------

def _jsonl(path: Path) -> list[dict]:
    return grade._jsonl(path)


def load_records(run_dirs: list[Path]) -> tuple[list[dict], dict[tuple[str, str], dict]]:
    """결과 폴더들에서 라벨·판정 대상 기록과 단계 기록을 읽는다.

    기록 = chat.jsonl 의 (id, trial)별 마지막 줄 중 판정 가능한 것(오류·날짜 넘김·단계 기록 없음·정답 위치 없음·
    바뀐 질문 제외). `folder`(폴더 이름)·`context`(그 실행의 context.json)를 붙인다.
    단계 기록 = {(폴더, questionId): trace}.
    """
    names = [Path(d).name for d in run_dirs]
    if len(set(names)) != len(names):
        raise ValueError("결과 폴더 이름이 겹친다")
    items = {i["id"]: i for i in evalset.load()["items"]}
    gold = wiki_gold.load()
    records: list[dict] = []
    traces: dict[tuple[str, str], dict] = {}
    for run in run_dirs:
        run = Path(run)
        context = json.loads((run / "context.json").read_text(encoding="utf-8"))
        for t in _jsonl(run / "trace.jsonl"):
            if t.get("questionId") and not t.get("missing"):
                traces[(run.name, str(t["questionId"]))] = t
        latest: dict[tuple[str, int], dict] = {}
        for rec in _jsonl(run / "chat.jsonl"):
            latest[(rec["id"], rec["trial"])] = rec
        for (item_id, trial), rec in latest.items():
            item = items.get(item_id)
            if item is None or rec.get("question") != item["question"]:
                continue
            if not judge.judgeable(rec, items) or not rec.get("questionId"):
                continue
            if (run.name, str(rec["questionId"])) not in traces or not wiki_gold.has_entry(item, gold):
                continue
            records.append({"folder": run.name, "id": item_id, "trial": trial,
                            "question": rec["question"], "questionId": str(rec["questionId"]),
                            "answer": rec.get("answer") or "", "context": context,
                            "kind": item["kind"], "answerable": bool(item.get("answerable")),
                            "answerable_in_wiki": wiki_gold.answerable_in_wiki(item, gold)})
    records.sort(key=lambda r: (r["folder"], r["id"], r["trial"]))
    return records, traces


def record_key(record: dict) -> Key:
    return (record["folder"], record["id"], record["trial"])


def _shown(record: dict, traces: dict) -> list[dict]:
    return traces[(record["folder"], record["questionId"])].get("shown") or []


# --- 판정기 부르기 ------------------------------------------------------------------------------

def judge_labels(records: list[dict], traces: dict, *, model: str, cache: Path, workers: int = 4
                 ) -> dict[Key, str | None]:
    """기록마다 판정기의 답 판정(correct/unknown/wrong). 판정 실패는 None. 폴더마다 따로 부른다(일정 날짜가 실행마다 다름)."""
    items = {i["id"]: i for i in evalset.load()["items"]}
    gold = wiki_gold.load()
    out: dict[Key, str | None] = {}
    by_folder: dict[str, list[dict]] = defaultdict(list)
    for r in records:
        by_folder[r["folder"]].append(r)
    for folder, rows in by_folder.items():
        context = rows[0]["context"]
        sent = [{"id": r["id"], "trial": r["trial"], "answer": r["answer"], "shown": _shown(r, traces)}
                for r in rows]
        verdicts = judge.judge_all(sent, model=model, cache=cache, context=context, workers=workers)
        for r in rows:
            verdict = verdicts.get((r["id"], r["trial"]))
            label = None
            if verdict is not None:
                item = items[r["id"]]
                try:
                    label = grade.answer_label(item, verdict, wiki_gold.answerable_in_wiki(item, gold))
                except (ValueError, KeyError, TypeError):
                    label = None
            out[record_key(r)] = label
    return out


def majority(labels: list[str | None]) -> str | None:
    """다수결. 판정이 2개 미만이면 None, 가장 많은 라벨이 둘 이상이면 「모름」(보수적)."""
    got = [x for x in labels if x]
    if len(got) < 2:
        return None
    counts = Counter(got).most_common()
    return counts[0][0] if len(counts) == 1 or counts[0][1] > counts[1][1] else "unknown"


def judge_labels_majority(records: list[dict], traces: dict, *, model: str, cache: Path, n: int = 3,
                          workers: int = 4) -> tuple[dict[Key, str | None], list[int]]:
    """같은 모델 n 회 다수결 → (키별 다수결 라벨, 회차별 판정 실패 수). 회차마다 캐시 파일을 따로 써서(`.1` `.2` …)
    같은 결과가 재사용되지 않게 한다."""
    runs = [judge_labels(records, traces, model=model, workers=workers,
                         cache=cache.with_name(f"{cache.stem}.{i + 1}{cache.suffix}")) for i in range(n)]
    labels = {record_key(r): majority([run.get(record_key(r)) for run in runs]) for r in records}
    return labels, [sum(v is None for v in run.values()) for run in runs]


def majority_judge_id(model: str, n: int) -> str:
    """다수결 판정은 한 번 판정과 다른 판정기다 — 검증 결과가 한 번 판정에 쓰이지 않게 `judge_id` 를 따로 둔다."""
    return judge.judge_id(model) + f"|maj{n}"


# --- 표본 ---------------------------------------------------------------------------------------

def _diverse(rows: list[tuple[Key, str]], rng: random.Random) -> list[Key]:
    """키 목록을 폴더(설정)를 번갈아 가며, 같은 문항은 뒤로 미룬 순서로 늘어놓는다."""
    by_folder: dict[str, list[Key]] = defaultdict(list)
    for key, _ in rows:
        by_folder[key[0]].append(key)
    for folder in by_folder:
        rng.shuffle(by_folder[folder])
    folders = sorted(by_folder)
    ordered: list[Key] = []
    seen_items: set[str] = set()
    rest: list[Key] = []
    while any(by_folder.values()):
        for folder in folders:
            while by_folder[folder]:
                key = by_folder[folder].pop()
                if key[1] in seen_items:
                    rest.append(key)
                    continue
                seen_items.add(key[1])
                ordered.append(key)
                break
    return ordered + rest


def _fill(groups: dict[str, list[Key]], count: int, counts: Counter, taken: set[Key]) -> list[Key]:
    """유형별 목록에서 지금까지 가장 적게 뽑힌 유형부터 `count` 개를 뽑는다(`counts` 를 갱신한다)."""
    picked: list[Key] = []
    while len(picked) < count:
        open_kinds = [k for k in sorted(groups) if any(x not in taken for x in groups[k])]
        if not open_kinds:
            break
        kind = min(open_kinds, key=lambda k: (counts[k], k))
        key = next(x for x in groups[kind] if x not in taken)
        taken.add(key)
        counts[kind] += 1
        picked.append(key)
    return picked


def excluded_from_sample(record: dict) -> bool:
    """답할 수 있는 문항인데 사실이 고정 위키에 없는 기록 — 채점기는 「모른다」를 정확으로 치지만 라벨러는 모름으로
    달아 일부러 엇갈린다. 표본에서 뺀다."""
    return bool(record.get("answerable")) and record.get("answerable_in_wiki") is False


def sample(records: list[dict], prelim: dict, *, n: int = 200, min_wrong_validate: int = 40,
           seed: int = SEED) -> list[Key]:
    """표본 n 개의 키. 앞 n/2 = 조정용, 뒤 n/2 = 검증용(`split_sample`).

    문항(id)을 먼저 조정용/검증용에 나눠서 한 문항이 두 쪽에 걸치지 않게 한다. 각 쪽에서 따로 문항 유형별로 고르게
    뽑고, 검증용에는 예비 판정 「wrong」 후보를 `min_wrong_validate` 개 이상 먼저 넣는다. 같은 시드·같은 입력이면
    같은 결과. 설정(폴더)은 번갈아, 같은 문항은 되도록 겹치지 않게 뽑는다.
    """
    if n % 2:
        raise ValueError("n 은 짝수여야 한다(조정용/검증용 반반)")
    records = [r for r in records if not excluded_from_sample(r)]
    half = n // 2
    rng = random.Random(seed)
    kind_of = {record_key(r): r.get("kind") or _kind(r["id"]) for r in records}
    prelim = {_key(k): v for k, v in prelim.items()}
    keys = sorted(kind_of)
    if len(keys) < n:
        raise ValueError(f"기록이 {len(keys)}개뿐이다(필요 {n})")
    if sum(prelim.get(k) == "wrong" for k in keys) < min_wrong_validate:
        raise ValueError(f"예비 판정 「wrong」 후보가 {sum(prelim.get(k) == 'wrong' for k in keys)}개뿐이다"
                         f"(필요 {min_wrong_validate})")
    # 문항 → 쪽. 유형마다 틀림 후보가 많은 문항부터 검증용·조정용 번갈아 나눈다.
    by_item: dict[str, list[Key]] = defaultdict(list)
    for k in keys:
        by_item[k[1]].append(k)
    items_by_kind: dict[str, list[str]] = defaultdict(list)
    for item_id, ks in by_item.items():
        items_by_kind[kind_of[ks[0]]].append(item_id)
    side: dict[str, str] = {}
    for kind in sorted(items_by_kind):
        ids = sorted(items_by_kind[kind])
        rng.shuffle(ids)
        ids.sort(key=lambda i: -sum(prelim.get(k) == "wrong" for k in by_item[i]))
        for n_, item_id in enumerate(ids):
            side[item_id] = "validate" if n_ % 2 == 0 else "tune"

    def grouped(pool: list[Key]) -> dict[str, list[Key]]:
        by_kind: dict[str, list[tuple[Key, str]]] = defaultdict(list)
        for k in pool:
            by_kind[kind_of[k]].append((k, kind_of[k]))
        return {kind: _diverse(rows, rng) for kind, rows in sorted(by_kind.items())}

    pools = {s: [k for k in keys if side[k[1]] == s] for s in ("validate", "tune")}
    wrongs = [k for k in pools["validate"] if prelim.get(k) == "wrong"]
    if len(wrongs) < min_wrong_validate or len(pools["validate"]) < half or len(pools["tune"]) < half:
        raise ValueError("문항을 두 쪽으로 나누면 검증용 틀림 후보 또는 조정용/검증용 기록이 모자란다")
    taken: set[Key] = set()
    counts: Counter = Counter()
    validate = _fill(grouped(wrongs), min_wrong_validate, counts, taken)
    validate += _fill(grouped(pools["validate"]), half - len(validate), counts, taken)
    tune = _fill(grouped(pools["tune"]), half, Counter(), set())
    return tune + validate


def split_sample(keys: list[Key]) -> dict[str, list[Key]]:
    half = len(keys) // 2
    return {"tune": list(keys[:half]), "validate": list(keys[half:])}


def _kind(item_id: str) -> str:
    return {i["id"]: i for i in evalset.load()["items"]}[item_id]["kind"]


# --- 익명 내보내기·가져오기 ---------------------------------------------------------------------

def _as_item_dict(items) -> dict[str, dict]:
    return items if isinstance(items, dict) else {i["id"]: i for i in items}


def export_for_labeling(keys: list[Key], records: list[dict], traces: dict, items) -> tuple[list[dict], dict]:
    """라벨 입력 행과 익명 키 → 원래 키 대응표.

    행에는 익명 키·질문·사실(근거 문장 포함)·답·보여 준 자료(제목·본문)·질문 날짜(+일정 문항이면 일정 날짜)만 넣는다.
    결과폴더·설정·시도 번호·예비 판정·판정기 출력은 넣지 않는다. 순서는 고정 시드로 섞는다.
    """
    items = _as_item_dict(items)
    by_key = {record_key(r): r for r in records}
    order = [_key(k) for k in keys]
    random.Random(SEED).shuffle(order)
    rows: list[dict] = []
    mapping: dict[str, list] = {}
    for n, key in enumerate(order, 1):
        record = by_key[key]
        item = items[record["id"]]
        context = record["context"]
        dates = judge.context_dates(context)
        facts = [{"index": i, "text": text, "evidence": evidence}
                 for i, (text, evidence) in enumerate(judge._facts(item, dates))]
        row = {"key": f"A{n:04d}", "question": item["question"], "facts": facts, "answer": record["answer"],
               "shown": [{"type": judge._KIND.get(m.get("kind", ""), ""), "title": m.get("title") or "",
                          "body": m.get("body") or ""}
                         for m in _shown(record, traces)],
               "as_of": context.get("asOf")}
        if not facts:
            row["no_facts_note"] = "(없음 — 자료로 답할 수 없는 질문이다) facts 는 빈 목록으로 둔다"
        if item.get("schedule_facts"):
            row["schedule_dates"] = {f["schedule"]: dates[f["schedule"]] for f in item["schedule_facts"]
                                     if f["schedule"] in dates}
        rows.append(row)
        mapping[row["key"]] = list(key)
    return rows, mapping


def _check_label_row(row: dict) -> None:
    """라벨 한 줄의 모양을 검사한다. 어긋나면 ValueError(내용은 메시지에 넣지 않는다)."""
    key = row.get("key")
    if not isinstance(row.get("facts"), list) or not isinstance(row.get("unsupported"), list):
        raise ValueError(f"{key}: facts/unsupported 는 목록이어야 한다")
    for f in row["facts"]:
        if (not isinstance(f, dict) or type(f.get("index")) is not int
                or f.get("verdict") not in judge.VERDICTS):
            raise ValueError(f"{key}: facts 항목 모양이 어긋난다")
        if not isinstance(f.get("answer_span", ""), str) or not isinstance(f.get("evidence_quote", ""), str):
            raise ValueError(f"{key}: answer_span/evidence_quote 는 문자열이어야 한다")
    for u in row["unsupported"]:
        if not isinstance(u, dict) or not isinstance(u.get("claim"), str):
            raise ValueError(f"{key}: unsupported 항목 모양이 어긋난다")
    if not isinstance(row.get("abstained"), bool):
        raise ValueError(f"{key}: abstained 는 참/거짓이어야 한다")
    if row.get("label") not in ANSWER_LABELS:
        raise ValueError(f"{key}: label 은 {ANSWER_LABELS} 중 하나여야 한다")
    if row.get("labeler") not in LABELERS:
        raise ValueError(f"{key}: labeler 는 {LABELERS} 중 하나여야 한다")
    if "resolved" in row and not isinstance(row["resolved"], bool):
        raise ValueError(f"{key}: resolved 는 참/거짓이어야 한다")


def check_fact_shape(rows: list[dict], mapping: dict, items: dict[str, dict]) -> None:
    """라벨의 사실 번호가 문항과 맞는지 검사한다: 사실이 없는 문항은 `facts: []`, 아니면 0..n-1 이 한 번씩.
    어긋나면 익명 키와 문제 종류만 적은 ValueError(내용은 넣지 않는다)."""
    problems = []
    for row in rows:
        anon = row.get("key")
        if anon not in mapping:
            problems.append(f"{anon}: 알 수 없는 키")
            continue
        n = judge.fact_count(items[mapping[anon][1]])
        got = sorted(f.get("index") for f in row.get("facts", []) if isinstance(f, dict))
        if got != list(range(n)):
            problems.append(f"{anon}: " + ("사실 없는 문항인데 facts 가 비어 있지 않다" if n == 0 else "사실 번호 어긋남"))
    if problems:
        raise ValueError("라벨 사실 번호 검사 실패 — " + "; ".join(problems))


def import_labels(rows: list[dict], mapping: dict) -> list[dict]:
    """익명 키 라벨 → 원래 키 라벨. 모양을 검사하고 `resolved` 가 없으면 false 로 둔다. 같은 키가 둘이면 ValueError."""
    out: list[dict] = []
    seen: set[str] = set()
    for row in rows:
        anon = row.get("key")
        if anon not in mapping:
            raise ValueError(f"알 수 없는 익명 키 {anon!r}")
        if anon in seen:
            raise ValueError(f"익명 키 {anon!r} 가 두 번 나온다")
        seen.add(anon)
        _check_label_row(row)
        out.append({**row, "key": list(mapping[anon]), "resolved": bool(row.get("resolved", False))})
    return out


# --- 라벨 합치기 --------------------------------------------------------------------------------

def disagreements(l1: list[dict], l2: list[dict]) -> list[dict]:
    """L1·L2 가 엇갈린 키: 답 라벨이 다르거나 사실 판정이 하나라도 다르다.
    [{"key", "label_differs", "fact_differs": [번호], "l1": 라벨 행, "l2": 라벨 행}]. 한쪽에만 있는 키는 ValueError."""
    a = {r["key"]: r for r in l1}
    b = {r["key"]: r for r in l2}
    if set(a) != set(b):
        raise ValueError(f"L1·L2 의 키가 다르다(L1 만 {len(set(a) - set(b))}, L2 만 {len(set(b) - set(a))})")
    out = []
    for key in sorted(a):
        va = {f["index"]: f["verdict"] for f in a[key]["facts"]}
        vb = {f["index"]: f["verdict"] for f in b[key]["facts"]}
        fact_diff = sorted(i for i in set(va) | set(vb) if va.get(i) != vb.get(i))
        label_diff = a[key]["label"] != b[key]["label"]
        if label_diff or fact_diff:
            out.append({"key": key, "label_differs": label_diff, "fact_differs": fact_diff,
                        "l1": a[key], "l2": b[key]})
    return out


def resolve(l1: list[dict], l2: list[dict], l3: list[dict] | None) -> list[dict]:
    """최종 라벨(익명 키). 엇갈리지 않은 키는 L1 의 라벨, 엇갈린 키는 L3 의 라벨(`resolved: true`).
    L3 가 엇갈린 키를 다 덮지 못하면 ValueError."""
    diff = {d["key"] for d in disagreements(l1, l2)}
    third = {r["key"]: r for r in (l3 or [])}
    missing = diff - set(third)
    if missing:
        raise ValueError(f"L3 가 정하지 않은 엇갈림이 {len(missing)}개 있다")
    extra = set(third) - diff
    if extra:
        raise ValueError(f"L3 에 엇갈리지 않은 키가 {len(extra)}개 있다")
    final = []
    for r in sorted(l1, key=lambda r: r["key"]):
        if r["key"] in diff:
            final.append({**third[r["key"]], "labeler": "claude-L3", "resolved": True})
        else:
            final.append({**r, "resolved": False})
    return final


def _split_of(key, items: dict[str, dict]) -> str:
    return items[key[1]]["split"]


def disagreement_summary(diffs: list[dict], mapping: dict | None, items: dict[str, dict],
                         sets: dict | None = None) -> list[str]:
    """화면용 요약. 판정용(test) 문항과 검증용 표본의 행은 개수만, 조정용 표본의 개발용 문항만 원래 id 를 적는다.
    `sets` = {원래 키: "tune"/"validate"}. 없으면 id 를 적지 않는다."""
    lines = [f"엇갈림 {len(diffs)}개 (답 라벨 {sum(d['label_differs'] for d in diffs)}, "
             f"사실 판정 {sum(bool(d['fact_differs']) for d in diffs)})"]
    if mapping:
        by_split = Counter(_split_of(mapping[d["key"]], items) for d in diffs)
        lines.append(f"  개발용 {by_split['dev']}개, 판정용 {by_split['test']}개")
        if sets:
            lines.append("  조정용 표본 " + str(sum(sets.get(_key(mapping[d["key"]])) == "tune" for d in diffs))
                         + "개, 검증용 표본 " + str(sum(sets.get(_key(mapping[d["key"]])) == "validate" for d in diffs)) + "개")
        dev_ids = sorted({mapping[d["key"]][1] for d in diffs if _split_of(mapping[d["key"]], items) == "dev"
                          and (sets or {}).get(_key(mapping[d["key"]])) == "tune"})
        if dev_ids:
            lines.append("  개발용 문항: " + ", ".join(dev_ids))
    return lines


# --- 지표 ---------------------------------------------------------------------------------------

def metrics(labels: list[dict], judged: dict) -> dict:
    """검증용 라벨 대비 판정기 지표(답 판정 기준).

    agreement = 판정이 라벨과 같은 비율(판정 실패는 불일치) · wrong_recall = 라벨 「틀림」 중 「틀림」으로 잡은 비율 ·
    correct_as_wrong = 라벨 「정확」 중 「틀림」으로 본 비율. 분모가 0 이면 그 값은 nan 이라 통과하지 못한다.
    `set` 칸이 있으면 검증용(`validate`)만 센다.
    """
    judged = {_key(k): v for k, v in judged.items()}
    rows = [(_key(r["key"]), r["label"]) for r in labels if r.get("set", "validate") == "validate"]
    n = len(rows)
    wrong = [(k, v) for k, v in rows if v == "wrong"]
    correct = [(k, v) for k, v in rows if v == "correct"]
    nan = float("nan")
    return {
        "agreement": sum(judged.get(k) == v for k, v in rows) / n if n else nan,
        "wrong_recall": sum(judged.get(k) == "wrong" for k, _ in wrong) / len(wrong) if wrong else nan,
        "correct_as_wrong": sum(judged.get(k) == "wrong" for k, _ in correct) / len(correct) if correct else nan,
        "n": n, "n_wrong": len(wrong),
    }


def passes(m: dict) -> bool:
    """판정기 합격 기준(계획 Global Constraints): 일치 ≥ 95% · 틀림 잡기 ≥ 90% · 정확을 틀림으로 ≤ 5%."""
    return bool(m["agreement"] >= THRESHOLDS["agreement"] and m["wrong_recall"] >= THRESHOLDS["wrong_recall"]
                and m["correct_as_wrong"] <= THRESHOLDS["correct_as_wrong"])


def validation_row(model: str, m: dict, *, judge_id: str | None = None) -> dict:
    """`judge-validation.json` 내용. `stats.VALIDATION_KEYS` 의 칸만, `status` 는 언제나 적는다(없으면 통과로 읽힌다)."""
    row = {"model": model, "judge_id": judge_id or judge.judge_id(model), "n": m["n"],
           "agreement": m["agreement"], "wrong_recall": m["wrong_recall"],
           "correct_as_wrong": m["correct_as_wrong"], "status": PASS if passes(m) else FAIL}
    assert tuple(row) == stats.VALIDATION_KEYS
    return row


def write_validation(row: dict, path: Path | None = None) -> Path:
    path = path or stats.VALIDATION_PATH
    if set(row) != set(stats.VALIDATION_KEYS) or row.get("status") not in (PASS, FAIL):
        raise ValueError("검증 파일은 VALIDATION_KEYS 의 칸만, status 는 「통과」/「검증 미달」로 적는다")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(row, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return path


# --- 파일 ---------------------------------------------------------------------------------------

def _write_jsonl(path: Path, rows: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows), encoding="utf-8")


def _read_json(path: Path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def _write_json(path: Path, data) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def _runs(args) -> list[Path]:
    return [Path(d) for d in args.runs]


def _load_split() -> dict[str, list[Key]]:
    data = _read_json(SAMPLE_PATH)
    return {s: [_key(k) for k in data[s]] for s in SETS}


def _pick(records: list[dict], keys: list[Key]) -> list[dict]:
    want = set(keys)
    return [r for r in records if record_key(r) in want]


def _validation_path(model: str, n: int) -> Path:
    return LABELS_DIR / f"validation-{model}{'' if n <= 1 else f'-maj{n}'}.json"


def _cache(model: str) -> Path:
    return CACHE_DIR / f"{model}.jsonl"


# --- 명령 ---------------------------------------------------------------------------------------

def cmd_prelim(args) -> int:
    records, traces = load_records(_runs(args))
    labels = judge_labels(records, traces, model=args.model, cache=_cache(args.model), workers=args.workers)
    _write_json(PRELIM_PATH, {_skey(k): v for k, v in sorted(labels.items())})
    print(f"예비 판정 {sum(v is not None for v in labels.values())}/{len(records)}개, "
          f"틀림 후보 {sum(v == 'wrong' for v in labels.values())}개, 판정 실패 {sum(v is None for v in labels.values())}개")
    return 0


def cmd_sample(args) -> int:
    records, _ = load_records(_runs(args))
    prelim = {_key(k.split("|")): v for k, v in _read_json(PRELIM_PATH).items() if v}
    print(f"표본에서 뺀 기록(위키에 없는 사실을 묻는 문항) {sum(excluded_from_sample(r) for r in records)}개")
    keys = sample(records, prelim, n=args.n, min_wrong_validate=args.min_wrong, seed=args.seed)
    parts = split_sample(keys)
    _write_json(SAMPLE_PATH, {"seed": args.seed, **{s: [list(k) for k in parts[s]] for s in SETS}})
    items = {i["id"]: i for i in evalset.load()["items"]}
    wrong_in_validate = sum(prelim.get(k) == "wrong" for k in parts["validate"])
    print(f"표본 {len(keys)}개 — 조정용 {len(parts['tune'])}, 검증용 {len(parts['validate'])} "
          f"(예비 틀림 후보 {wrong_in_validate}); 폴더별 {dict(Counter(k[0] for k in keys))}")
    print("유형별 " + str(dict(Counter(items[k[1]]["kind"] for k in keys))))
    return 0


def cmd_export(args) -> int:
    records, traces = load_records(_runs(args))
    split = _load_split()
    rows, mapping = export_for_labeling(split["tune"] + split["validate"], records, traces, evalset.load()["items"])
    _write_jsonl(Path(args.out), rows)
    _write_json(Path(args.map), mapping)
    print(f"라벨 입력 {len(rows)}행 → {args.out}; 대응표 → {args.map}")
    return 0


def cmd_merge(args) -> int:
    items = {i["id"]: i for i in evalset.load()["items"]}
    mapping = _read_json(args.map) if Path(args.map).exists() else None
    l1, l2 = _jsonl(Path(args.l1)), _jsonl(Path(args.l2))
    l3 = _jsonl(Path(args.l3)) if args.l3 else None
    for row in (*l1, *l2, *(l3 or [])):
        _check_label_row(row)
    if mapping is None:
        raise ValueError("대응표(--map)가 없어 사실 번호를 검사할 수 없다")
    check_fact_shape([*l1, *l2, *(l3 or [])], mapping, items)     # 아무것도 쓰기 전에 멈춘다
    diffs = disagreements(l1, l2)
    _write_jsonl(Path(args.disagreements), diffs)
    sets = ({k: s for s in SETS for k in _load_split()[s]} if SAMPLE_PATH.exists() else None)
    print("\n".join(disagreement_summary(diffs, mapping, items, sets)))
    print(f"엇갈림 파일 → {args.disagreements}")
    if diffs and not args.l3:
        print("L3 라벨 파일(--l3)을 받은 뒤 다시 합친다.")
        return 0
    final = resolve(l1, l2, l3)
    _write_jsonl(Path(args.out), final)
    print(f"최종 라벨 {len(final)}개(L3 가 정한 것 {sum(r['resolved'] for r in final)}) → {args.out}")
    return 0


def cmd_import(args) -> int:
    mapping = _read_json(args.map)
    rows = import_labels(_jsonl(Path(args.labels)), mapping)
    split = _load_split()
    items = {i["id"]: i for i in evalset.load()["items"]}
    which = {k: s for s in SETS for k in split[s]}
    out = []
    for row in rows:
        key = _key(row["key"])
        if key not in which:
            raise ValueError("표본에 없는 키가 있다")
        if row["facts"] and not judge.fact_count(items[key[1]]):
            raise ValueError("사실이 없는 문항의 라벨에는 facts 를 빈 목록으로 둬야 한다")
        out.append({**row, "set": which[key]})
    _write_jsonl(Path(args.out), out)
    print(f"라벨 {len(out)}개 저장 → {args.out} (조정용 {sum(r['set'] == 'tune' for r in out)}, "
          f"검증용 {sum(r['set'] == 'validate' for r in out)})")
    return 0


def _load_labels(path: Path) -> list[dict]:
    rows = _jsonl(path)
    for r in rows:
        r["key"] = list(_key(r["key"]))
    return rows


def cmd_tune_view(args) -> int:
    items = {i["id"]: i for i in evalset.load()["items"]}
    records, traces = load_records(_runs(args))
    by_key = {record_key(r): r for r in records}
    labels = [r for r in _load_labels(args.labels) if r["set"] == "tune"]
    judged = (judge_labels(_pick(records, [_key(r["key"]) for r in labels]), traces, model=args.model,
                           cache=_cache(args.model), workers=args.workers) if args.model else {})
    dev = [r for r in labels if items[r["key"][1]]["split"] == "dev"]
    print(f"조정용 라벨 {len(labels)}개 — 개발용 {len(dev)}개(아래), 판정용 {len(labels) - len(dev)}개(내용 없음)")
    if args.model:
        diff = [r for r in labels if judged.get(_key(r["key"])) != r["label"]]
        print(f"판정기({args.model}) 불일치: 개발용 {sum(items[r['key'][1]]['split'] == 'dev' for r in diff)}, "
              f"판정용 {sum(items[r['key'][1]]['split'] == 'test' for r in diff)}")
    for r in sorted(dev, key=lambda r: tuple(r["key"])):
        key = _key(r["key"])
        rec = by_key[key]
        mark = f" | 판정기 {judged.get(key)}" if args.model else ""
        print(f"\n## {key[1]} #{key[2]} [{key[0]}] 라벨 {r['label']}{mark}")
        print(f"질문: {rec['question']}\n답: {rec['answer']}")
        for f in r["facts"]:
            print(f"  사실[{f['index']}] {f['verdict']} — 답 속 표현: {f.get('answer_span') or '-'}")
        for u in r["unsupported"]:
            print(f"  근거 없는 주장: {u['claim']} ({u.get('why_not_in_shown', '')})")
    return 0


VALIDATE_N, VALIDATE_MIN_WRONG = 100, 40


def validation_problems(result: dict) -> list[str]:
    """검증 결과를 `judge-validation.json` 에 쓰면 안 되는 이유(스펙 4.5). 없으면 []."""
    out = []
    if result.get("judge_failed"):
        out.append(f"판정 미완 {result['judge_failed']}건 — 다시 실행")
    if result.get("n") != VALIDATE_N:
        out.append(f"검증용이 {result.get('n')}개다(필요 {VALIDATE_N})")
    if result.get("n_wrong", 0) < VALIDATE_MIN_WRONG:
        out.append(f"검증용 라벨 「틀림」 {result.get('n_wrong')}개 — {VALIDATE_MIN_WRONG}개 이상 필요")
    return out


def cmd_validate(args) -> int:
    records, traces = load_records(_runs(args))
    labels = [r for r in _load_labels(args.labels) if r["set"] == "validate"]
    picked = _pick(records, [_key(r["key"]) for r in labels])
    rounds = None
    if args.majority > 1:
        judged, rounds = judge_labels_majority(picked, traces, model=args.model, cache=_cache(args.model),
                                               n=args.majority, workers=args.workers)
        failed = sum(rounds)
    else:
        judged = judge_labels(picked, traces, model=args.model, cache=_cache(args.model), workers=args.workers)
        failed = sum(v is None for v in judged.values())
    failed += len(labels) - len(picked)          # 라벨은 있는데 기록을 못 찾은 것도 미완
    m = metrics(labels, judged)
    result = {**m, "model": args.model, "majority": args.majority, "passes": passes(m),
              "judge_failed": failed, **({"round_failures": rounds} if rounds is not None else {})}
    _write_json(_validation_path(args.model, args.majority), result)
    print(json.dumps(result, ensure_ascii=False))
    for problem in validation_problems(result):
        print(problem, file=sys.stderr)
    return 0


def cmd_write_validation(args) -> int:
    result = _read_json(_validation_path(args.model, args.majority))
    problems = validation_problems(result)
    if problems:
        print("검증 파일을 쓰지 않는다: " + "; ".join(problems), file=sys.stderr)
        return 1
    m = {k: result[k] for k in ("agreement", "wrong_recall", "correct_as_wrong", "n")}
    if args.majority > 1:
        label, jid = f"{args.model} {args.majority}회 다수결", majority_judge_id(args.model, args.majority)
    else:
        label, jid = args.model, judge.judge_id(args.model)
    row = validation_row(label, m, judge_id=jid)
    path = write_validation(row)
    print(f"{path} — status {row['status']}, n {row['n']}")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="기준 라벨 도구")
    sub = parser.add_subparsers(dest="cmd", required=True)

    def add(name, fn, *, runs=False, **_):
        p = sub.add_parser(name)
        p.set_defaults(fn=fn)
        if runs:
            p.add_argument("--runs", nargs="+", required=True, help="결과 폴더(4B·9B 모두)")
        p.add_argument("--workers", type=int, default=4)
        return p

    p = add("prelim", cmd_prelim, runs=True)
    p.add_argument("--model", required=True)
    p = add("sample", cmd_sample, runs=True)
    p.add_argument("--n", type=int, default=200)
    p.add_argument("--min-wrong", type=int, default=40)
    p.add_argument("--seed", type=int, default=SEED)
    p = add("export", cmd_export, runs=True)
    p.add_argument("--out", default=str(INPUT_PATH))
    p.add_argument("--map", default=str(MAP_PATH))
    p = add("merge", cmd_merge)
    p.add_argument("--l1", required=True)
    p.add_argument("--l2", required=True)
    p.add_argument("--l3")
    p.add_argument("--map", default=str(MAP_PATH))
    p.add_argument("--disagreements", default=str(DISAGREE_PATH))
    p.add_argument("--out", default=str(MERGED_PATH))
    p = add("import", cmd_import)
    p.add_argument("--labels", default=str(MERGED_PATH))
    p.add_argument("--map", default=str(MAP_PATH))
    p.add_argument("--out", default=str(LABELS_PATH))
    p = add("tune-view", cmd_tune_view, runs=True)
    p.add_argument("--labels", type=Path, default=LABELS_PATH)
    p.add_argument("--model")
    p = add("validate", cmd_validate, runs=True)
    p.add_argument("--labels", type=Path, default=LABELS_PATH)
    p.add_argument("--model", required=True)
    p.add_argument("--majority", type=int, default=1)
    p = add("write-validation", cmd_write_validation)
    p.add_argument("--model", required=True)
    p.add_argument("--majority", type=int, default=1)
    args = parser.parse_args(argv)
    return args.fn(args)


if __name__ == "__main__":
    sys.exit(main())
