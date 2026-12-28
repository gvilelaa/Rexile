#!/usr/bin/env python3
"""Packs the themes that Ghostty ships, from iTerm2-Color-Schemes, into the one file that Rexile reads.

Usage: scripts/themes.py [folder of Ghostty themes]
Each line is: name, background, foreground, cursor, cursor text, selection, selected text, the 16 ANSI colors.
"""
import pathlib
import sys

folder = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "/usr/share/ghostty/themes")
out = pathlib.Path(__file__).parent.parent / "app/src/main/resources/dev/rexile/term/themes.tsv"
keys = ["background", "foreground", "cursor-color", "cursor-text", "selection-background", "selection-foreground"]
lines = []
for file in sorted((f for f in folder.iterdir() if f.is_file()), key=lambda f: f.name.lower()):
    colors, ansi = {}, {}
    for line in file.read_text("utf-8").splitlines():
        key, eq, value = (p.strip() for p in line.partition("="))
        if not eq or key.startswith("#"):
            continue
        if key == "palette":
            i, _, c = value.partition("=")
            ansi[int(i)] = c.strip().lstrip("#").lower()
        else:
            colors[key] = value.lstrip("#").lower()
    row = [colors[k] for k in keys] + [ansi[i] for i in range(16)]
    assert all(len(c) == 6 and int(c, 16) >= 0 for c in row), file.name
    lines.append("\t".join([file.name, " ".join(row)]))
out.write_text("\n".join(lines) + "\n", "utf-8")
print(f"{len(lines)} themes, {out.stat().st_size // 1024} KiB")
