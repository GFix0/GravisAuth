"""Generated files for the public site."""

from __future__ import annotations

from .fsutil import write_json
from .paths import PATHS, Paths


def write_season(state: dict, paths: Paths = PATHS) -> None:
    season = state.get("season", {})
    data = {
        "number": season.get("number"),
        "label": season.get("label"),
        "phase": state.get("phase"),
        "opened_at": season.get("opened_at"),
    }
    write_json(
        paths.season_json,
        data,
        mode=0o644,
        owner=0,
        group=paths.www_gid,
    )
