#!/usr/bin/env python3
"""Adds conversational word frequencies and word pairs to a dictionary word list in the combined format, for tools/build-dicts.sh.

usage: merge.py <base.combined> <counts.tsv>[,<counts.tsv>...] <out.combined> <exclude.txt> [--pairs-only]

base.combined: the word list of the bundled dictionary (the Leipzig list of aosp-dictionaries, combined format: " word=...,f=N" lines, each followed by
  its "  bigram=...,f=N" lines). Every word, flag, shortcut and word pair of it is kept.
counts.tsv: word and pair counts of conversational text (count_corpus.py; several files are added up).
exclude.txt: words that are never raised and never become a predicted next word (vulgar words of the subtitles; one word per line, # comments).

Rules (the counts are of lower-cased words; a count stands for the dictionary's lower-case form, or for its only form when the dictionary has one):
  - only words and pairs seen at least MIN_COUNT times are used, and only words the base list has (no word is added);
  - word frequency (unless --pairs-only): the frequency the count gives on the base list's scale 15..254 (log(count) mapped from
    log(MIN_COUNT)..log(largest count), as wordlist.py of aosp-dictionaries does) replaces the base list's when it is higher and at least
    MIN_RAISE_F: the most frequent everyday words of conversation (about 270 for Bulgarian, "здравей" 25 -> 184) are no longer rarer than formal
    ones. A word flagged possibly offensive in the base list is not raised;
  - word pairs: for each first word, its MAX_PAIRS most frequent next words go first, with the probabilities 255, 250, 245, ... (above the pairs of
    the base list, which keep theirs), then the base list's pairs that are not among them. A next word flagged possibly offensive is left out.
Output: the header of the base list, then every word in the order of the base list (the same input gives the same bytes).
"""
import math
import re
import sys
from collections import Counter, defaultdict

MIN_COUNT = 5
# Raising every word whose subtitle frequency is higher (187 000 Bulgarian words) moved the glide gate's Bulgarian first place on its held-out words
# from 92.5 % to 85.0 % (GlideQualityGateTest: more probable competitors for each gesture); from 140 it was 92.0 %, from 160 it stays 92.5 %.
MIN_RAISE_F = 160
MAX_PAIRS = 5
FIRST_PAIR_F = 255
PAIR_F_STEP = 5
MIN_F, MAX_F = 15, 254


class Entry:
    __slots__ = ("word", "f", "rest", "children", "offensive")

    def __init__(self, word, f, rest):
        self.word, self.f, self.rest = word, f, rest
        self.children = []  # "  bigram=...", "  shortcut=..." lines, as read
        self.offensive = "possibly_offensive=true" in rest


WORD_LINE = re.compile(r"^ word=([^,]+),f=(\d+)(.*)$")
BIGRAM_LINE = re.compile(r"^  bigram=([^,]+),f=(\d+)$")


def read_base(path):
    header, entries = None, []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if header is None:
                header = line
                continue
            m = WORD_LINE.match(line)
            if m:
                entries.append(Entry(m.group(1), int(m.group(2)), m.group(3)))
            elif line.startswith("  "):
                entries[-1].children.append(line)
            elif line.strip():
                raise SystemExit("unexpected line in %s: %r" % (path, line[:80]))
    return header, entries


def read_counts(paths):
    words, pairs = Counter(), Counter()
    for path in paths:
        with open(path, encoding="utf-8") as f:
            for line in f:
                p = line.rstrip("\n").split("\t")
                if p[0] == "W":
                    words[p[1]] += int(p[2])
                elif p[0] == "P":
                    pairs[(p[1], p[2])] += int(p[3])
    return words, pairs


def read_exclude(path):
    out = set()
    with open(path, encoding="utf-8") as f:
        for line in f:
            w = line.split("#", 1)[0].strip()
            if w:
                out.add(w.lower())
    return out


def main():
    args = sys.argv[1:]
    pairs_only = "--pairs-only" in args
    base_path, count_paths, out_path, exclude_path = args[0], args[1].split(","), args[2], args[3]
    header, entries = read_base(base_path)
    words, pairs = read_counts(count_paths)
    exclude = read_exclude(exclude_path)

    # the dictionary form that a lower-cased count stands for
    by_exact = {e.word: e for e in entries}
    by_lower = defaultdict(list)
    for e in entries:
        by_lower[e.word.lower()].append(e)

    def form(w):
        e = by_exact.get(w)
        if e is not None:
            return e
        cands = by_lower.get(w)
        return cands[0] if cands and len(cands) == 1 else None

    raised = 0
    if not pairs_only:
        usable = {w: c for w, c in words.items() if c >= MIN_COUNT}
        top = max(usable.values())
        lo, span = math.log(MIN_COUNT), max(math.log(top) - math.log(MIN_COUNT), 1.0)
        for w, c in usable.items():
            e = form(w)
            if e is None or e.offensive or w in exclude:
                continue
            f = int((math.log(c) - lo) * (MAX_F - MIN_F) / span + MIN_F)
            if f > e.f and f >= MIN_RAISE_F:
                e.f = f
                raised += 1

    following = defaultdict(list)
    for (a, b), c in pairs.items():
        if c >= MIN_COUNT and b not in exclude and a not in exclude:
            following[a].append((c, b))
    added = 0
    for a, nexts in following.items():
        first = form(a)
        if first is None:
            continue
        chosen = []
        for c, b in sorted(nexts, key=lambda cb: (-cb[0], cb[1])):
            target = form(b)
            if target is None or target.offensive or target.word in chosen:
                continue
            chosen.append(target.word)
            if len(chosen) == MAX_PAIRS:
                break
        if not chosen:
            continue
        old = [ch for ch in first.children if ch.startswith("  bigram=")]
        others = [ch for ch in first.children if not ch.startswith("  bigram=")]
        kept = [ch for ch in old if BIGRAM_LINE.match(ch).group(1) not in chosen]
        new = ["  bigram=%s,f=%d" % (w, FIRST_PAIR_F - PAIR_F_STEP * i) for i, w in enumerate(chosen)]
        first.children = new + kept + others
        added += len(new)

    if added == 0:
        raise SystemExit("no word pair was added: are the counts empty?")
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(header + "\n")
        for e in entries:
            f.write(" word=%s,f=%d%s\n" % (e.word, e.f, e.rest))
            for ch in e.children:
                f.write(ch + "\n")
    print("%s: %d words, %d raised, %d conversational pairs" % (out_path.split("/")[-1], len(entries), raised, added), file=sys.stderr)


if __name__ == "__main__":
    main()
