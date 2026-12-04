"""Backend selection and verified message capabilities for the team CLI."""
from __future__ import annotations

CAPABILITIES = {
    "local": {"send": True, "steer": True},
    "cloud": {"send": False, "steer": False},
}


def select_backend(explicit, configured):
    backend = explicit if explicit is not None else configured
    if backend is None:
        return "local"
    if backend not in CAPABILITIES:
        raise ValueError("실행 방식은 local 또는 cloud여야 합니다")
    return backend


def message_backend(backend, *, live=False, fallback_local=False):
    operation = "steer" if live else "send"
    if CAPABILITIES[backend][operation]:
        if fallback_local:
            raise ValueError("--fallback-local은 Cloud 실행 방식에만 사용할 수 있습니다")
        return backend
    if fallback_local:
        return "local"
    raise ValueError(f"Cloud {operation} 미지원 · 기존 Local 역할로 보낼 때만 --fallback-local을 명시하세요")
