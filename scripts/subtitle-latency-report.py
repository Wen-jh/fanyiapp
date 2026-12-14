#!/usr/bin/env python3
"""Summarize SubtitleLatency logcat messages; metrics exclude audio/ASR waiting."""
import argparse
import re
import statistics
from pathlib import Path

PATTERN = re.compile(r"\bengine=(\w+) final=(true|false) translationMs=(\d+) asrToDisplayMs=(\d+)")


def percentile(values, q):
    if not values:
        return None
    data = sorted(values)
    rank = (len(data) - 1) * q
    low = int(rank)
    high = min(low + 1, len(data) - 1)
    return data[low] + (data[high] - data[low]) * (rank - low)


def report(content):
    groups = {}
    for line in content.splitlines():
        match = PATTERN.search(line)
        if not match:
            continue
        engine, final, translate_ms, asr_ms = match.groups()
        bucket = groups.setdefault((engine, final), {"translationMs": [], "asrToDisplayMs": []})
        bucket["translationMs"].append(int(translate_ms))
        bucket["asrToDisplayMs"].append(int(asr_ms))
    for (engine, final), fields in sorted(groups.items()):
        print(f"{engine} | {'final' if final == 'true' else 'partial'} | n={len(fields['translationMs'])}")
        for label, values in fields.items():
            print(f"  {label:<16} p50={percentile(values, 0.50):7.1f} ms"
                  f"  p95={percentile(values, 0.95):7.1f} ms"
                  f"  max={max(values)} ms")
    if not groups:
        print("No SubtitleLatency entries found. Use adb logcat -v time -s SubtitleLatency:I")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path, help="captured adb logcat text")
    args = parser.parse_args()
    report(args.log.read_text(encoding="utf-8", errors="replace"))


if __name__ == "__main__":
    main()
