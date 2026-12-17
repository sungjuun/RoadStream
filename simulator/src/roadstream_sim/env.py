"""비밀값 읽기: 환경변수 → 저장소 루트 .env 순서.

.env 는 커밋하지 않는 파일이라(CLAUDE.md 규칙) 코드에 키를 넣지 않고 여기서 읽는다.
python-dotenv 를 쓰지 않고, KEY=VALUE 한 줄 형식만 지원하는 최소 구현이다.
"""

from __future__ import annotations

import os
from pathlib import Path


def find_dotenv(start: Path | None = None, max_up: int = 3) -> Path | None:
    """현재 폴더에서 위로 올라가며 .env 를 찾는다 (simulator/ 에서 실행해도 루트 .env 를 찾도록)."""
    here = (start or Path.cwd()).resolve()
    for d in [here, *here.parents][: max_up + 1]:
        candidate = d / ".env"
        if candidate.is_file():
            return candidate
    return None


def read_dotenv(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        values[key.strip()] = value.strip().strip('"').strip("'")
    return values


def get_secret(name: str, start: Path | None = None) -> str | None:
    if os.environ.get(name):
        return os.environ[name]
    path = find_dotenv(start)
    if path is None:
        return None
    return read_dotenv(path).get(name) or None
