#!/usr/bin/env bash
# Rebuilds the two bundled main dictionaries, app/src/main/assets/dicts/main_bg.dict and main_en-GB.dict, from the inputs pinned in
# tools/dictionaries/sources.lock (BUILDING.md, "Dictionaries"):
#   1. the Leipzig word lists of aosp-dictionaries that the 2.0.8 dictionaries were compiled from;
#   2. word and word-pair counts of film and series subtitles (OPUS OpenSubtitles2018), computed here (tools/dictionaries/count_corpus.py);
#   3. tools/dictionaries/merge.py: the most frequent everyday Bulgarian words get the frequency the subtitles give them (never lower than before),
#      and both languages get each word's most frequent next words (English: the next words only). Only words and pairs seen at least five
#      times, only words the Leipzig list has, never a word of tools/dictionaries/exclude-<lang>.txt or one flagged possibly offensive;
#   4. dicttool of aosp-dictionaries (AOSP's dictionary compiler, Apache-2.0), the tool the 2.0.8 files were made with: the unchanged lists give
#      them byte for byte. It runs on the build machine only.
# The corpora, the counts and the tool are deleted at the end (only counts above the threshold reach the dictionaries; no text does).
# Needs: curl, python3, java. Usage: tools/build-dicts.sh     Output: the two .dict files with their size and SHA-256.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
here="$root/tools/dictionaries"
mkdir -p "${TAEN_DICT_CACHE:-$HOME/.cache}"
cache="$(mktemp -d "${TAEN_DICT_CACHE:-$HOME/.cache}/taen-dicts.XXXXXX")" # on disk (about 3 GB while it runs), not in a RAM-backed /tmp
trap 'rm -rf "$cache"' EXIT # the corpora, the counts and the tool never stay on the machine

fetch() { # id -> $cache/<id>, checked against the lock
  local id="$1" url range size sha
  IFS=$'\t' read -r _ url range size sha _ _ < <(grep -P "^$id\t" "$here/sources.lock")
  if [ "$range" = "-" ]; then
    curl -fsS --retry 3 -o "$cache/$id" "$url"
  else
    curl -fsS --retry 3 -r "$range" -o "$cache/$id" "$url"
  fi
  if [ "$(stat -c %s "$cache/$id")" != "$size" ] || [ "$(sha256sum "$cache/$id" | cut -d' ' -f1)" != "$sha" ]; then
    echo "$id: size or SHA-256 differs from tools/dictionaries/sources.lock" >&2
    exit 1
  fi
  echo "$id: $size bytes, SHA-256 matches"
}

lines_of() { grep -P "^$1\t" "$here/sources.lock" | cut -f6; }

for id in dicttool leipzig-bg leipzig-en-gb opensubtitles-bg opensubtitles-en; do fetch "$id"; done

python3 -I "$here/count_corpus.py" "$cache/opensubtitles-bg" "$(lines_of opensubtitles-bg)" "$cache/counts-bg.tsv"
python3 -I "$here/count_corpus.py" "$cache/opensubtitles-en" "$(lines_of opensubtitles-en)" "$cache/counts-en.tsv"
python3 -I "$here/merge.py" "$cache/leipzig-bg" "$cache/counts-bg.tsv" "$cache/main_bg.combined" "$here/exclude-bg.txt"
python3 -I "$here/merge.py" "$cache/leipzig-en-gb" "$cache/counts-en.tsv" "$cache/main_en-GB.combined" "$here/exclude-en.txt" --pairs-only

for lang in bg en-GB; do
  java -Xmx3g -jar "$cache/dicttool" makedict -s "$cache/main_$lang.combined" -d "$cache/main_$lang.dict" > /dev/null
  mv "$cache/main_$lang.dict" "$root/app/src/main/assets/dicts/main_$lang.dict"
done
cd "$root/app/src/main/assets/dicts"
sha256sum main_bg.dict main_en-GB.dict
stat -c '%n %s bytes' main_bg.dict main_en-GB.dict
