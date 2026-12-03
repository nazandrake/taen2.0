#!/usr/bin/env python3
"""Word and word-pair counts of a plain-text corpus (one sentence or subtitle line per line), for tools/build-dicts.sh.

usage: count_corpus.py <corpus (plain or gzip)> <max lines, 0 = all> <out.tsv>

A word is a run of letters (an apostrophe between two letters belongs to the word: "don't"). Words are lower-cased by Python's rules. A pair is two
words with nothing but spaces between them, the case in which the keyboard predicts the second word from the first (after a comma or a full stop it
does not: NgramContextUtils). Output lines: "W<TAB>word<TAB>count" and "P<TAB>first<TAB>second<TAB>count", every word and pair seen at least twice
(the build keeps only those seen at least five times). No sentence and no text is written. The corpus is read as a stream.
"""
import gzip
import re
import sys
from collections import Counter

WORD = re.compile(r"[^\W\d_]+(?:['’][^\W\d_]+)*", re.UNICODE)
SPACES = re.compile(r"[ \t]+")
CHUNK = 2_000_000  # lines per pruning step of the pair counts


def lines(path):
    with open(path, "rb") as probe:
        gz = probe.read(2) == b"\x1f\x8b"  # by content: the build names its downloads by id, without an extension
    opener = gzip.open if gz else open
    with opener(path, "rt", encoding="utf-8", errors="replace") as f:
        yield from f


def main():
    path, limit, out = sys.argv[1], int(sys.argv[2]), sys.argv[3]
    words = Counter()
    pairs = Counter()
    chunk_pairs = Counter()
    n = 0
    for line in lines(path):
        n += 1
        if limit and n > limit:
            break
        prev, prev_end = None, 0
        for m in WORD.finditer(line):
            w = m.group(0).replace("’", "'").lower()
            words[w] += 1
            if prev is not None and SPACES.fullmatch(line, prev_end, m.start()):
                chunk_pairs[prev + "\t" + w] += 1
            prev, prev_end = w, m.end()
        if n % CHUNK == 0:
            # Approximation that keeps the memory bounded (exact counting of all distinct pairs does not fit in memory): within each block of
            # CHUNK lines a pair seen only once is dropped unless it is already kept, so a pair is undercounted when its occurrences are spread
            # one per block. Counts are never raised, so every pair that merge.py ships (counted 5 times or more) still has at least 5 counted occurrences.
            for k, v in chunk_pairs.items():
                if v > 1 or k in pairs:
                    pairs[k] += v
            chunk_pairs = Counter()
    for k, v in chunk_pairs.items():
        if v > 1 or k in pairs:
            pairs[k] += v
    if not words:
        raise SystemExit("%s: no words read" % path)
    with open(out, "w", encoding="utf-8") as f:
        for w, c in sorted(words.items(), key=lambda kv: (-kv[1], kv[0])):
            if c >= 2:
                f.write("W\t%s\t%d\n" % (w, c))
        for k, c in sorted(pairs.items(), key=lambda kv: (-kv[1], kv[0])):
            if c >= 2:
                f.write("P\t%s\t%d\n" % (k, c))
    print("%s: %d lines, %d words (%d distinct), %d pairs kept" % (path.split("/")[-1], min(n, limit) if limit else n, sum(words.values()),
                                                                  len(words), sum(1 for c in pairs.values() if c >= 2)), file=sys.stderr)


if __name__ == "__main__":
    main()
