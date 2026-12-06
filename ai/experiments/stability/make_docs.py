"""큰 문서 사례(설계 §8 '큰 문서', 원인 C4·C5)를 만든다.

`corpus-ko-wiki/sources-realistic/*.md` 를 파일 이름 순서로 이어 붙여 20KB·30KB 문서를
`docs/` 아래에 쓴다. 문단 경계에서 자르므로 결과는 목표 크기 이하다. 원본 전체(약 40KB)보다
목표가 크면 처음부터 다시 이어 붙인다.

결과 파일은 커밋한다 — 고치기 전·후 측정이 같은 바이트를 올려야 비교가 된다.

실행: cd ai && uv run python experiments/stability/make_docs.py
"""
from __future__ import annotations

from pathlib import Path

HERE = Path(__file__).resolve().parent
SOURCES = HERE.parent / "corpus-ko-wiki" / "sources-realistic"
TARGETS = {"big-20k.md": 20_000, "big-30k.md": 30_000}


def build_big_document(texts: list[str], target_bytes: int) -> str:
    """`texts` 를 차례로 이어 붙이되 UTF-8 로 `target_bytes` 를 넘기 전 문단에서 멈춘다."""
    paragraphs = [p.strip("\n") for text in texts for p in text.split("\n\n") if p.strip()]
    if not paragraphs:
        raise ValueError("이어 붙일 문단이 없다")
    out: list[str] = []
    size = 0
    index = 0
    while True:
        piece = paragraphs[index % len(paragraphs)] + "\n\n"
        piece_size = len(piece.encode("utf-8"))
        if size + piece_size > target_bytes:
            break
        out.append(piece)
        size += piece_size
        index += 1
    if not out:
        raise ValueError(f"첫 문단이 목표 크기 {target_bytes}B 보다 크다")
    return "".join(out).rstrip("\n") + "\n"


def main() -> None:
    texts = [path.read_text(encoding="utf-8") for path in sorted(SOURCES.glob("*.md"))]
    out_dir = HERE / "docs"
    out_dir.mkdir(exist_ok=True)
    for name, target in TARGETS.items():
        document = build_big_document(texts, target)
        (out_dir / name).write_text(document, encoding="utf-8")
        print(f"{out_dir / name}: {len(document.encode('utf-8'))}B")


if __name__ == "__main__":
    main()
