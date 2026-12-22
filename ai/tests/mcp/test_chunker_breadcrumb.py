"""청크에 붙는 절 이름 — 검색 결과에서 어느 절인지 알려 준다."""

from wiki_mcp.services.chunker import chunk_text


def test_a_chunk_is_labelled_with_its_own_section_not_the_next_one():
    leave = "연차는 입사일을 기준으로 산정하고 다음 해로 넘기지 않는다. " * 12
    travel = "출장비는 돌아온 뒤 닷새 안에 영수증과 함께 신청한다. " * 12
    chunks = chunk_text(f"## 휴가\n\n{leave}\n\n## 출장\n\n{travel}",
                        chunk_size=120, overlap=0)

    assert "연차는" in chunks[0].content
    assert chunks[0].header_breadcrumb == "휴가"
    assert chunks[-1].header_breadcrumb == "출장"
