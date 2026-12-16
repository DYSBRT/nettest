#!/usr/bin/env python3
"""
Builds app/src/main/assets/flags/<iso>.webp: a flat 4:3 flag, 64×48 px, lossless, for every country of
assets/plmn.tsv (tools/plmn_list.py). Shown at 18×13.5 sp, which is ≤ 64 px wide up to ~3.5× density.

Source: the 4x3 SVGs of flag-icons (MIT), github.com/lipis/flag-icons. Needs rsvg-convert and cwebp:

    python3 tools/flag_images.py <flag-icons checkout>
"""
import os
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, "..", "app", "src", "main", "assets")
WIDTH, HEIGHT = 64, 48


def countries():
    with open(os.path.join(ASSETS, "plmn.tsv"), encoding="utf-8") as table:
        return sorted({line.split("\t")[1].strip() for line in table if len(line.split("\t")[0]) == 3})


def main():
    source = os.path.join(sys.argv[1], "flags", "4x3")
    out = os.path.join(ASSETS, "flags")
    os.makedirs(out, exist_ok=True)
    for old in os.listdir(out):
        os.remove(os.path.join(out, old))
    missing, total = [], 0
    with tempfile.TemporaryDirectory() as work:
        for iso in countries():
            svg = os.path.join(source, iso + ".svg")
            if not os.path.exists(svg):
                missing.append(iso)
                continue
            png = os.path.join(work, iso + ".png")
            webp = os.path.join(out, iso + ".webp")
            subprocess.run(["rsvg-convert", "-w", str(WIDTH), "-h", str(HEIGHT), svg, "-o", png], check=True)
            subprocess.run(["cwebp", "-quiet", "-lossless", "-z", "9", png, "-o", webp], check=True)
            total += os.path.getsize(webp)
    print(f"{out}: {len(os.listdir(out))} flags, {total} bytes" + (f"; no flag for {', '.join(missing)}" if missing else ""))


if __name__ == "__main__":
    main()
