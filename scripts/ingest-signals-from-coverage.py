#!/usr/bin/env python3
"""Feed runtime signals into Dylext's ingest_signals from a coverage report (specs/S6.* #5).

Turns per-symbol coverage + call frequency into one ingest_signals call so impact_of /
analyze_impact rank hot, untested callers first. No Dylext code change: this is tooling.

Inputs (--format auto detects by extension):
  json    : [{"symbolId": "...", "coverage": 0.0..1.0, "callFrequency": N}, ...]
  csv     : header row symbolId,coverage,callFrequency
  jacoco  : a JaCoCo XML report -> PRE-PROCESSED to coverage rows keyed by Type#method
            (name only; map those to symbolIds before ingest - printed, never ingested).

Usage:
  ingest-signals-from-coverage.py signals.json --repo dylext --dry-run
  ingest-signals-from-coverage.py signals.csv  --repo dylext        # calls dx ingest_signals
  ingest-signals-from-coverage.py jacoco.xml   --format jacoco      # prints coverage rows

Exit 0 ok, 1 bad input, 2 dx/gateway call failed.
"""

import argparse
import csv
import json
import os
import subprocess
import sys
import xml.etree.ElementTree as ET


def clamp01(value):
    try:
        number = float(value)
    except (TypeError, ValueError):
        return 0.0
    return max(0.0, min(1.0, number))


def read_json(path):
    with open(path, encoding="utf-8") as handle:
        rows = json.load(handle)
    if not isinstance(rows, list):
        raise ValueError(
            "json input must be a list of {symbolId, coverage, callFrequency}"
        )
    return rows


def read_csv(path):
    with open(path, encoding="utf-8", newline="") as handle:
        return list(csv.DictReader(handle))


def to_signals(rows):
    signals = []
    for row in rows:
        symbol_id = (row.get("symbolId") or "").strip()
        if not symbol_id:
            continue
        signals.append(
            {
                "symbolId": symbol_id,
                "coverage": clamp01(row.get("coverage", 0.0)),
                "callFrequency": int(float(row.get("callFrequency", 0) or 0)),
            }
        )
    return signals


def jacoco_rows(path):
    """Per-method LINE coverage from a JaCoCo XML report, keyed by Type#method (name only)."""
    root = ET.parse(path).getroot()
    rows = []
    for cls in root.iter("class"):
        type_name = (cls.get("name") or "").split("/")[-1]
        for method in cls.findall("method"):
            line = next(
                (c for c in method.findall("counter") if c.get("type") == "LINE"), None
            )
            if line is None:
                continue
            covered = int(line.get("covered", 0))
            missed = int(line.get("missed", 0))
            total = covered + missed
            rows.append(
                {
                    "symbolName": "%s#%s" % (type_name, method.get("name")),
                    "coverage": round(covered / total, 4) if total else 0.0,
                    "callFrequency": 0,
                }
            )
    return rows


def ingest(repo, signals, dx_path):
    args = json.dumps({"repo": repo, "signals": signals})
    result = subprocess.run([dx_path, "ingest_signals", args], check=False)
    return result.returncode


def main(argv):
    parser = argparse.ArgumentParser(
        description="Feed coverage into Dylext ingest_signals."
    )
    parser.add_argument("input", help="coverage file (json | csv | jacoco xml)")
    parser.add_argument(
        "--repo", help="Dylext repo name (required unless --format jacoco)"
    )
    parser.add_argument(
        "--format", choices=["auto", "json", "csv", "jacoco"], default="auto"
    )
    parser.add_argument(
        "--dry-run", action="store_true", help="print the payload, do not call dx"
    )
    parser.add_argument(
        "--dx",
        default=os.path.join(os.path.dirname(__file__), "..", "agents", "tester", "dx"),
        help="path to the dx client",
    )
    opts = parser.parse_args(argv)

    fmt = opts.format
    if fmt == "auto":
        lower = opts.input.lower()
        fmt = (
            "jacoco"
            if lower.endswith(".xml")
            else "csv"
            if lower.endswith(".csv")
            else "json"
        )

    if fmt == "jacoco":
        print(json.dumps(jacoco_rows(opts.input), indent=1))
        sys.stderr.write(
            "jacoco: map symbolName -> symbolId, then re-run with json/csv to ingest\n"
        )
        return 0

    if not opts.repo:
        sys.stderr.write("--repo is required for json/csv input\n")
        return 1

    rows = read_json(opts.input) if fmt == "json" else read_csv(opts.input)
    signals = to_signals(rows)
    if not signals:
        sys.stderr.write("no usable signals in %s\n" % opts.input)
        return 1

    if opts.dry_run:
        print(json.dumps({"repo": opts.repo, "signals": signals}, indent=1))
        return 0
    return 2 if ingest(opts.repo, signals, opts.dx) else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
