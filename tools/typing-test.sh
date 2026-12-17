#!/usr/bin/env bash
# Typing on the device path with the real dictionary engine: builds the JNI library of app/src/main/jni for the host JVM (g++, jni.h of
# the JDK; the sources of the APK's libjni_latinime.so, the make native-test toolchain) and runs the Robolectric tests that load it
# (HostEngineTestRunner): key taps on the real keyboard, LatinIME, InputLogic, Suggest and the bundled dictionaries, what the field
# holds after the space. The ordinary unit test run skips these tests (it has no compiler step).
#
# Usage: tools/typing-test.sh                       TypedWordAutocorrectTest; prints TYPING TEST PASS
#        tools/typing-test.sh --eval <out file> [--text <lang>:<file>[;<lang>:<file>]] [--langs bg,bg-bds,en|none] [--next <lang>:<file>[;...]]
#                                                   also TypingEvalTest: EVAL lines and one line per case in <out file>
#                                                   (--next: the next word among the first three after a space)
#        tools/typing-test.sh --refine <out file>  also RefineEvalTest (the Refine key on the 60 + 24 evaluation sentences with the real
#                                                   dictionaries): EVAL lines and one line per sentence in <out file>; and HeldOutEvalTest (the
#                                                   held-out sentences, dev and test): EVAL lines and one line per sentence in <out file>.heldout
# Build output: ~/.cache/taen-native-test/hostjni (TAEN_NATIVE_TEST_DIR).
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
jni="$root/app/src/main/jni"
out="${TAEN_NATIVE_TEST_DIR:-$HOME/.cache/taen-native-test}/hostjni"
jdk="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk}"

# "bg:<file>;en:<file>" with absolute file names (Gradle runs the tests in app/)
abs_specs() {
  local out="" spec
  local -a parts
  IFS=';' read -ra parts <<< "$1"
  for spec in "${parts[@]}"; do out+="${spec%%:*}:$(realpath -m "${spec#*:}");"; done
  printf '%s' "${out%;}"
}

eval_out=""; text=""; langs=""; next=""; refine_out=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --eval) eval_out="$(realpath -m "$2")"; shift 2 ;;
    --text) text="$2"; shift 2 ;;
    --langs) langs="$2"; shift 2 ;;
    --next) next="$2"; shift 2 ;;
    --refine) refine_out="$(realpath -m "$2")"; shift 2 ;;
    *) echo "usage: $0 [--eval <out file> [--text <lang>:<file>] [--langs bg,bg-bds,en|none] [--next <lang>:<file>]] [--refine <out file>]" >&2; exit 2 ;;
  esac
done

mkdir -p "$out"
mk="$out/list.mk"
printf 'include %s/NativeFileList.mk\ncore:\n\t@echo $(LATIN_IME_CORE_SRC_FILES)\njni:\n\t@echo $(LATIN_IME_JNI_SRC_FILES)\n' "$jni" > "$mk"
files=()
for f in $(make -s -f "$mk" core); do files+=("$jni/src/$f"); done
for f in $(make -s -f "$mk" jni); do files+=("$jni/$f"); done
g++ -std=c++17 -O1 -shared -fPIC -Wno-narrowing -I"$jni" -I"$jni/src" -I"$jdk/include" -I"$jdk/include/linux" \
  "${files[@]}" -o "$out/libjni_latinime.so"

tests=(--tests 'helium314.keyboard.latin.TypedWordAutocorrectTest')
props=("-Ptaen.hostJni=$out")
if [ -n "$eval_out" ]; then
  tests+=(--tests 'helium314.keyboard.latin.TypingEvalTest')
  props+=("-Ptaen.typingEval=$eval_out")
  if [ -n "$text" ]; then props+=("-Ptaen.typingText=$(abs_specs "$text")"); fi
  if [ -n "$langs" ]; then props+=("-Ptaen.typingLangs=$langs"); fi
  if [ -n "$next" ]; then props+=("-Ptaen.typingNext=$(abs_specs "$next")"); fi
fi
if [ -n "$refine_out" ]; then
  tests+=(--tests 'helium314.keyboard.latin.refine.RefineEvalTest' --tests 'helium314.keyboard.latin.refine.HeldOutEvalTest')
  props+=("-Ptaen.refineEval=$refine_out" "-Ptaen.heldoutEval=$refine_out.heldout")
fi
results="$root/app/build/test-results/testRunTestsUnitTest"
rm -f "$results"/TEST-helium314.keyboard.latin.TypedWordAutocorrectTest.xml "$results"/TEST-helium314.keyboard.latin.TypingEvalTest.xml \
  "$results"/TEST-helium314.keyboard.latin.refine.RefineEvalTest.xml "$results"/TEST-helium314.keyboard.latin.refine.HeldOutEvalTest.xml
"$root/gradlew" --console=plain --offline -p "$root" :app:testRunTestsUnitTest --rerun "${tests[@]}" "${props[@]}"

# a skipped test is no pass: the result file must show the test case ran without failure or skip
python3 -I - "$results/TEST-helium314.keyboard.latin.TypedWordAutocorrectTest.xml" ${refine_out:+"$results/TEST-helium314.keyboard.latin.refine.RefineEvalTest.xml" "$results/TEST-helium314.keyboard.latin.refine.HeldOutEvalTest.xml"} <<'EOF'
import re, sys
for path in sys.argv[1:]:
    x = open(path, encoding="utf-8").read()
    m = re.search(r'<testsuite [^>]*tests="(\d+)" skipped="(\d+)" failures="(\d+)" errors="(\d+)"', x)
    if not m or m.group(1) == "0" or m.group(2) != "0" or m.group(3) != "0" or m.group(4) != "0":
        sys.exit("TYPING TEST FAIL: %s" % (m.group(0) if m else "no result"))
    print("TYPING TEST PASS (%s tests, %s)" % (m.group(1), path.rsplit("TEST-", 1)[-1]))
EOF
if [ -n "$eval_out" ]; then grep '^EVAL' "$eval_out"; fi
if [ -n "$refine_out" ]; then grep '^EVAL\|^TIME' "$refine_out" "$refine_out.heldout"; fi
