"""`load_runtime` 의 `effort` 전달과 검사."""

import pytest

from agent_runtime import load_runtime


def test_load_runtime_passes_effort_to_the_cli_runtime():
    runtime = load_runtime("claude-code", effort="low")
    assert runtime.effort == "low"


def test_load_runtime_leaves_effort_unset_by_default():
    assert load_runtime("claude-code").effort is None


def test_an_unknown_effort_is_rejected_before_the_run_starts():
    """한 시간짜리 측정을 시작한 뒤 오타를 알면 그 시간이 사라진다."""
    with pytest.raises(ValueError):
        load_runtime("claude-code", effort="medum")
