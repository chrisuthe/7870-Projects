#!/usr/bin/env python3
"""Generate PROJECTS.md from projects.yaml. Run from the repo root: python scripts/gen-index.py

Keeps the human-readable project index in lockstep with the machine-readable registry.
Requires PyYAML (pip install pyyaml)."""
import sys
from pathlib import Path

try:
    import yaml
except ImportError:
    sys.exit("PyYAML required: pip install pyyaml")

ROOT = Path(__file__).resolve().parent.parent
REG = ROOT / "projects.yaml"
OUT = ROOT / "PROJECTS.md"

STATUS_ORDER = {"working": 0, "wip": 1, "paused": 2, "idea": 3, "archived": 4}


def main() -> None:
    data = yaml.safe_load(REG.read_text(encoding="utf-8"))
    projects = data.get("projects", [])
    projects.sort(key=lambda p: (p.get("visibility") == "private",
                                 STATUS_ORDER.get(p.get("status", "idea"), 9),
                                 p.get("id", "")))

    lines = [
        "<!-- GENERATED from projects.yaml by scripts/gen-index.py — do not edit by hand. -->",
        "# WK2 / 7870 head-unit projects",
        "",
        "Every head-unit project, its home, and its state. Source of truth: "
        "[`projects.yaml`](projects.yaml). Live work: [`ACTIVITY.md`](ACTIVITY.md). "
        "Agents start at [`HIVE-MIND.md`](HIVE-MIND.md).",
        "",
        "| Project | Status | Visibility | Home | What it is |",
        "|---|---|---|---|---|",
    ]
    for p in projects:
        repo = p.get("repo", "")
        home = f"[link]({repo})" if repo.startswith("http") else f"`{repo}`"
        summary = " ".join((p.get("summary") or "").split())
        lines.append(
            f"| **{p.get('title', p['id'])}** | {p.get('status','?')} | "
            f"{p.get('visibility','?')} | {home} | {summary} |"
        )
    lines.append("")
    OUT.write_text("\n".join(lines), encoding="utf-8")
    print(f"wrote {OUT.relative_to(ROOT)} ({len(projects)} projects)")


if __name__ == "__main__":
    main()
