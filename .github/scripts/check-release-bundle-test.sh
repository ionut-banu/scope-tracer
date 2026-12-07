#!/usr/bin/env bash
# Self-test for check-release-bundle.sh. Builds small fake bundles with zip and asserts the
# exit code and the annotations. Never reads a real bundle. Run from anywhere:
#   .github/scripts/check-release-bundle-test.sh
# Plain bash, zip, unzip, grep; runs under macOS bash 3.2 and Ubuntu bash 5.
set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
CHECK="$HERE/check-release-bundle.sh"
V=9.9.9
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

failures=0
cases=0

# file_kinds ARTIFACTID: the file suffixes a complete bundle holds for it
file_kinds() {
  case "$1" in
    scope-tracer-parent) echo ".pom" ;;
    scope-tracer-analyzer) echo ".pom .jar -sources.jar -javadoc.jar -executable.jar" ;;
    scope-tracer-agent) echo ".pom .jar -sources.jar -javadoc.jar -agent.jar" ;;
    scope-tracer-core) echo ".pom .jar -sources.jar -javadoc.jar" ;;
    *) echo ".pom .jar" ;;
  esac
}

# make_bundle OUT.zip artifactId...
# A complete bundle; OMIT="file name" leaves out that one file, OMIT2 a second.
make_bundle() {
  local out="$1"
  shift
  local d="$TMP/tree"
  rm -rf "$d" "$out"
  mkdir -p "$d"
  local a
  for a in "$@"; do
    mkdir -p "$d/com/ionutbanu/$a/$V"
    local suf
    for suf in $(file_kinds "$a"); do
      echo x > "$d/com/ionutbanu/$a/$V/$a-$V$suf"
      echo x > "$d/com/ionutbanu/$a/$V/$a-$V$suf.asc"
    done
    [ -n "${OMIT:-}" ] && rm -f "$d/com/ionutbanu/$a/$V/$OMIT"
    [ -n "${OMIT2:-}" ] && rm -f "$d/com/ionutbanu/$a/$V/$OMIT2"
  done
  (cd "$d" && zip -qr "$out" com)
}

GOOD="scope-tracer-parent scope-tracer-core scope-tracer-analyzer scope-tracer-agent"

# expect NAME EXPECTED_EXIT GREP_PATTERN_OR_EMPTY ZIP
expect() {
  local name="$1" want="$2" pat="$3" zip="$4" out rc
  cases=$((cases + 1))
  out="$(bash "$CHECK" "$zip" 2>&1)"
  rc=$?
  if [ "$rc" -ne "$want" ]; then
    echo "FAIL $name: exit $rc, wanted $want"
    echo "$out"
    failures=$((failures + 1))
    return
  fi
  if [ -n "$pat" ] && ! printf '%s\n' "$out" | grep -q -- "$pat"; then
    echo "FAIL $name: output lacks '$pat'"
    echo "$out"
    failures=$((failures + 1))
    return
  fi
  echo "ok   $name"
}

# shellcheck disable=SC2086
make_bundle "$TMP/good.zip" $GOOD
expect "good set passes" 0 "bundle OK" "$TMP/good.zip"

# shellcheck disable=SC2086
make_bundle "$TMP/demos.zip" $GOOD scope-tracer-demos
expect "plus demos fails and names it" 1 "::error.*scope-tracer-demos" "$TMP/demos.zip"

# shellcheck disable=SC2086
make_bundle "$TMP/stress.zip" $GOOD scope-tracer-stress-tests
expect "plus stress-tests fails and names it" 1 "::error.*scope-tracer-stress-tests" "$TMP/stress.zip"

# a missing artifactId is one annotation, not one per file kind
make_bundle "$TMP/noagent.zip" scope-tracer-parent scope-tracer-core scope-tracer-analyzer
n="$(bash "$CHECK" "$TMP/noagent.zip" 2>&1 | grep -c '^::error')"
cases=$((cases + 1))
if [ "$n" -eq 1 ]; then echo "ok   missing artifactId: exactly one annotation"; else
  echo "FAIL missing artifactId: $n annotations, wanted 1"
  failures=$((failures + 1))
fi
expect "agent missing fails and names it" 1 "::error.*missing 'scope-tracer-agent'" "$TMP/noagent.zip"

# shellcheck disable=SC2086
make_bundle "$TMP/two.zip" $GOOD scope-tracer-demos scope-tracer-stress-tests
expect "two offenders: demos reported" 1 "::error.*scope-tracer-demos" "$TMP/two.zip"
expect "two offenders: stress-tests reported" 1 "::error.*scope-tracer-stress-tests" "$TMP/two.zip"
n="$(bash "$CHECK" "$TMP/two.zip" 2>&1 | grep -c '^::error')"
cases=$((cases + 1))
if [ "$n" -eq 2 ]; then echo "ok   two offenders: exactly two annotations"; else
  echo "FAIL two offenders: $n annotations, wanted 2"
  failures=$((failures + 1))
fi

# a prefix of an expected name is not the expected name
make_bundle "$TMP/prefix.zip" scope-tracer-parent scope-tracer-core scope-tracer-analyzer scope-tracer-agent-extra
expect "near-miss artifactId fails" 1 "::error.*scope-tracer-agent-extra" "$TMP/prefix.zip"

# one file left out of an otherwise complete bundle
# shellcheck disable=SC2086
missing() {
  local name="$1" file="$2"
  OMIT="$file" make_bundle "$TMP/m.zip" $GOOD
  expect "missing $name fails and names it" 1 "::error.*missing '$file'" "$TMP/m.zip"
}
missing "jar" "scope-tracer-core-$V.jar"
missing "sources jar" "scope-tracer-analyzer-$V-sources.jar"
missing "javadoc jar" "scope-tracer-agent-$V-javadoc.jar"
missing "-agent jar" "scope-tracer-agent-$V-agent.jar"
missing "-executable jar" "scope-tracer-analyzer-$V-executable.jar"
missing "parent pom" "scope-tracer-parent-$V.pom"

# shellcheck disable=SC2086
OMIT="scope-tracer-agent-$V-agent.jar" OMIT2="scope-tracer-core-$V-sources.jar" make_bundle "$TMP/two-missing.zip" $GOOD
n="$(bash "$CHECK" "$TMP/two-missing.zip" 2>&1 | grep -c '^::error')"
cases=$((cases + 1))
if [ "$n" -eq 2 ]; then echo "ok   two missing files: exactly two annotations"; else
  echo "FAIL two missing files: $n annotations, wanted 2"
  failures=$((failures + 1))
fi

# a genuine empty zip: the 22-byte end-of-central-directory record only. The file name must not
# say "empty" (unzip quotes the name in its errors).
printf 'PK\005\006\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0' > "$TMP/none.zip"
expect "empty zip exits 1 with its own message" 1 "::error.*bundle is empty" "$TMP/none.zip"
# a zip of only a directory: no files, so every artifact is missing (not "empty")
mkdir -p "$TMP/onlydir/d"
(cd "$TMP/onlydir" && zip -qr "$TMP/dironly.zip" d)
expect "directory-only zip reports the missing artifacts" 1 "::error.*missing 'scope-tracer-core'" "$TMP/dironly.zip"

expect "nonexistent path exits 2" 2 "" "$TMP/nope.zip"
expect "no argument exits 2" 2 "" ""
echo "not a zip" > "$TMP/bad.zip"
expect "not a zip exits 2" 2 "" "$TMP/bad.zip"

echo "$cases checks, $failures failed"
[ "$failures" -eq 0 ]
