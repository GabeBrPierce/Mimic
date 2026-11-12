"""
Summarize Mimic episode recordings.

  python tools/episode_summary.py <path-to-.minecraft>/mimic-data/episodes
  python tools/episode_summary.py some_episode.jsonl.gz

Prints, per episode: task, outcome, duration, and how many of each record type it holds.
Also shows how to iterate the records if you want to build a dataset from them.
"""
import collections
import gzip
import json
import os
import sys


def records(path):
    """Yields each JSON record. Tolerates a truncated tail (e.g. the game crashed mid-episode)."""
    try:
        with gzip.open(path, "rt", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if line:
                    yield json.loads(line)
    except (EOFError, gzip.BadGzipFile, json.JSONDecodeError) as e:
        print(f"  (stopped early: {e.__class__.__name__})")


def summarize(path):
    counts = collections.Counter()
    header = end = None
    for r in records(path):
        counts[r["type"]] += 1
        if r["type"] == "header":
            header = r
        elif r["type"] == "end":
            end = r
    task = header["task"] if header else {}
    print(os.path.basename(path))
    print(f"  task     {task.get('id')}  {task.get('title')}")
    print(f"  cmd      {task.get('cmd')}")
    if end:
        print(f"  outcome  {end['outcome']}  ({end['durationMs'] / 1000:.1f}s, {end['tick']} ticks)" + (f"  note: {end['note']}" if end.get("note") else ""))
    else:
        print("  outcome  (no end record - unfinished/crashed)")
    print("  records  " + ", ".join(f"{k}={v}" for k, v in counts.most_common()))


def main():
    target = sys.argv[1] if len(sys.argv) > 1 else "."
    if os.path.isdir(target):
        files = sorted(os.path.join(target, f) for f in os.listdir(target) if f.endswith(".jsonl.gz"))
    else:
        files = [target]
    for f in files:
        summarize(f)
    print(f"{len(files)} episode(s)")


if __name__ == "__main__":
    main()
