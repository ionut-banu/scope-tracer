#!/usr/bin/env bash
# Fails when the Maven Central bundle holds an artifact that is not meant to be published, or
# lacks one that is, or lacks a file an artifact must ship. The published set is the parent POM,
# core, analyzer and agent. Each of core, analyzer and agent needs its pom, jar, sources jar and
# javadoc jar; the agent also its -agent jar and the analyzer its -executable jar; the parent POM
# needs only its pom. Signatures and checksums are not checked (the check build skips gpg).
#
# Usage: .github/scripts/check-release-bundle.sh BUNDLE.zip
#   BUNDLE.zip is target/central-publishing/central-bundle.zip, built by
#   `mvn -P release deploy -DskipUpload=true` (needs a non-SNAPSHOT version: a SNAPSHOT stages
#   nothing).
#
# Exit codes: 0 the bundle holds exactly the expected artifacts and files, 1 at least one problem
# (every offender is listed, not only the first; an empty zip is "bundle is empty"), 2 missing or
# unreadable file, or a file that is not a zip (nothing is checked). A zip with only directory
# entries has no files, so it reports every artifact as missing.
#
# Output is one GitHub annotation per problem: ::error file=BUNDLE::message
# Plain bash and unzip; runs under macOS bash 3.2 and Ubuntu bash 5. No `set -e`, on purpose:
# one run must report every offender.
set -u

ZIP="${1:-}"
if [ -z "$ZIP" ] || [ ! -f "$ZIP" ] || [ ! -r "$ZIP" ]; then
  echo "usage: check-release-bundle.sh BUNDLE.zip" >&2
  echo "  '$ZIP' is not a readable file" >&2
  exit 2
fi

EXPECTED="scope-tracer-parent scope-tracer-core scope-tracer-analyzer scope-tracer-agent"

# unzip fails on a zip with no entries too ("Empty zipfile." on stdout, rc 1, with Info-ZIP 6.00),
# so tell the two apart by its message on either stream, not by the file name.
UNZIP_OUT="$(mktemp)"
trap 'rm -f "$UNZIP_OUT"' EXIT
LISTING="$(unzip -Z1 "$ZIP" 2>"$UNZIP_OUT")"
rc=$?
if [ "$rc" -ne 0 ]; then
  if printf '%s\n' "$LISTING" | grep -q '^Empty zipfile\.' || grep -qi 'zipfile is empty' "$UNZIP_OUT"; then
    echo "::error file=$ZIP::bundle is empty"
    exit 1
  fi
  echo "check-release-bundle.sh: '$ZIP' is not a readable zip" >&2
  exit 2
fi

# The artifactId is the path segment after com/ionutbanu/ (one directory per artifact).
FOUND="$(printf '%s\n' "$LISTING" | sed -n 's#^com/ionutbanu/\([^/][^/]*\)/.*#\1#p' | sort -u)"

fail=0
err() {
  echo "::error file=$ZIP::$1"
  fail=1
}

for a in $FOUND; do
  case " $EXPECTED " in
    *" $a "*) ;;
    *) err "bundle holds '$a', which is not published to Maven Central (expected only: $EXPECTED)" ;;
  esac
done

for e in $EXPECTED; do
  case "
$FOUND
" in
    *"
$e
"*) ;;
    *) err "bundle is missing '$e'" ;;
  esac
done

# The files each expected artifact must ship, per version directory. The classifier jars follow
# the artifactId: the analyzer's -executable, the agent's -agent.
extras_for() {
  case "$1" in
    scope-tracer-analyzer) echo "-executable.jar" ;;
    scope-tracer-agent) echo "-agent.jar" ;;
  esac
}

for e in $EXPECTED; do
  case "
$FOUND
" in
    *"
$e
"*) ;;
    *) continue ;; # reported as a missing artifactId above, not once per file
  esac
  VERSIONS="$(printf '%s\n' "$LISTING" | sed -n "s#^com/ionutbanu/$e/\([^/][^/]*\)/.*#\1#p" | sort -u)"
  for v in $VERSIONS; do
    if [ "$e" = "scope-tracer-parent" ]; then
      suffixes=".pom"
    else
      suffixes=".pom .jar -sources.jar -javadoc.jar $(extras_for "$e")"
    fi
    for suf in $suffixes; do
      f="$e-$v$suf"
      if ! printf '%s\n' "$LISTING" | grep -qxF "com/ionutbanu/$e/$v/$f"; then
        err "bundle is missing '$f'"
      fi
    done
  done
done

# Anything outside com/ionutbanu/ would be a different groupId.
OTHER="$(printf '%s\n' "$LISTING" | grep -v '^com/ionutbanu/' | grep -v '/$' | head -5)"
if [ -n "$OTHER" ]; then
  err "bundle holds files outside com/ionutbanu/: $(printf '%s' "$OTHER" | tr '\n' ' ')"
fi

if [ "$fail" -eq 0 ]; then
  echo "bundle OK: $(printf '%s' "$FOUND" | tr '\n' ' ')"
fi
exit "$fail"
