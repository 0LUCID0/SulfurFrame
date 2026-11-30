#!/usr/bin/env bash
# Before a release: everything a new user hits, not only a warm developer setup, in one go (Windows + WSL).
#   ./sf-idea-plugin/release-check.sh [--quick] [--worlds] [--download] [--no-linux]
#     --quick      skip the Plugin Verifier (about 6 minutes)
#     --worlds     also the shared-worlds flow (it links the test copy into your real ~/.sulfurframe shared folder)
#     --download   also the real JetBrains Runtime download into a temporary folder (about 280 MB)
#     --no-linux   skip the WSL Xvfb run
# Runs, one after another (each sandbox run takes 5-10 minutes; the game is muted):
#   gradle   buildPlugin, check (fixture self-tests), verifyPlugin (platformVersion and the sinceBuild floor IDE)
#   A        new user: fresh copy of demo/showcase-mod, no run/options.txt, no JetBrains Runtime (-Dsulfurframe.noJbr)
#   B        regular: fresh copy, JetBrains Runtime used (structural hotswap, restarts with and without Gradle)
#   D        without IntelliJ: headless-test.sh (sf run, the sf commands, sf relay with a stand-in agent)
#   C        Linux: xvfb-test.sh runclient in WSL (Xvfb + openbox)
# Writes %TEMP%/sf-release-check/summary.txt (and one result file per run); exit 1 if anything failed.
set -uo pipefail
cd "$(dirname "$0")/.."
REPO="$(pwd)"
QUICK=0; WORLDS=0; DOWNLOAD=0; LINUX=1
for a in "$@"; do case "$a" in --quick) QUICK=1;; --worlds) WORLDS=1;; --download) DOWNLOAD=1;; --no-linux) LINUX=0;; *) echo "unknown option $a"; exit 2;; esac; done
OUT="${TEMP:-/tmp}/sf-release-check"; rm -rf "$OUT"; mkdir -p "$OUT"
SUM="$OUT/summary.txt"; : > "$SUM"
say() { echo "$*" | tee -a "$SUM"; }
FAILED=0

# this repository's gradlew needs Java 17+ (Java 8 cannot even open the wrapper under a non-ASCII path)
newest_jdk25() {
  for d in "$HOME/.jdks/temurin-25."* "/c/Program Files/Eclipse Adoptium/jdk-25."*; do
    [ -x "$d/bin/javac" ] || [ -x "$d/bin/javac.exe" ] || continue
    printf '%s\t%s\n' "$(basename "$d" | grep -oE '[0-9]+(\.[0-9]+)*' | head -1)" "$d"
  done | sort -V -k1,1 | tail -1 | cut -f2
}
J25="$(newest_jdk25)"; [ -n "$J25" ] && export JAVA_HOME="$(cygpath -w "$J25" 2>/dev/null || echo "$J25")"

say "== release check $(date '+%Y-%m-%d %H:%M'), $(git rev-parse --short HEAD)$(git diff --quiet || echo ' (uncommitted changes)')"

# ---- gradle
tasks="buildPlugin check"; [ $QUICK = 0 ] && tasks="$tasks verifyPlugin"
rm -rf poc/agent/build sf-idea-plugin/build/classes sf-idea-plugin/build/resources sf-idea-plugin/build/tmp sf-idea-plugin/build/reports/pluginVerifier 2>/dev/null   # stale locks
if ./gradlew $tasks --no-build-cache --console=plain -q > "$OUT/gradle.log" 2>&1; then
  # one verdict per IDE (platformVersion and the sinceBuild floor): "Plugin dev.sulfurframe:X against IU-261.x: Compatible"
  VERDICTS="$(grep -E '^Plugin .* against [^:]+: ' "$OUT/gradle.log" | tr -d '\r' | sed -E 's/^Plugin .* against ([^:]+): (.*)$/\1 \2/')"
  say "gradle: ok ($(grep -c '^PASS' "$OUT/gradle.log") fixture checks$( [ $QUICK = 0 ] && echo ", verifier: $(echo "$VERDICTS" | paste -sd ';' | sed 's/;/; /g')"))"
  if [ $QUICK = 0 ] && { [ -z "$VERDICTS" ] || echo "$VERDICTS" | grep -qv ' Compatible$'; }; then
    say "  verifier did not pass on every IDE (see $OUT/gradle.log)"; FAILED=1
  fi
else
  say "gradle: FAILED (see $OUT/gradle.log)"; grep -A3 "What went wrong" "$OUT/gradle.log" | head -8 | tee -a "$SUM"; FAILED=1
fi

# ---- sandbox runs (Windows)
(cd poc/agent && bash build.sh >/dev/null 2>&1) && bash sf-idea-plugin/build.sh >/dev/null 2>&1 || { say "quick build failed"; exit 1; }
COPY="${TEMP:-/tmp}/sf-showcase-test"
PROBE_REL="src/main/java/dev/sulfurframe/showcase/SfHotswapProbe.java"
RESULT="${TEMP:-/tmp}/sulfurframe-autotest.txt"

stop_sandbox() {
  powershell -NoProfile -Command "Get-CimInstance Win32_Process | Where-Object { (\$_.Name -like 'java*' -or \$_.Name -eq 'idea64.exe') -and \$_.CommandLine -match 'sf-idea-sandbox|sf-showcase-test' } | ForEach-Object { Stop-Process -Id \$_.ProcessId -Force }" >/dev/null 2>&1
  sleep 3
}

run_sandbox() {   # name, extra -D options...
  local name="$1"; shift
  bash demo/tools/test-copy.sh "$COPY" >/dev/null || { say "$name: could not make the test copy"; FAILED=1; return; }
  [ "$name" = "A-new-user" ] && rm -f "$COPY/run/options.txt"   # what a new user's run folder looks like
  rm -f "$RESULT"
  stop_sandbox
  bash sf-idea-plugin/sandbox.sh "$COPY" -Dsulfurframe.autotest.runclient=true \
      "-Dsulfurframe.autotest.hotswap=$(cygpath -w "$COPY/$PROBE_REL")" -Dsulfurframe.autotest.world=SFWorld "$@" \
      > "$OUT/$name-ide.log" 2>&1 &
  local start=$(date +%s)
  until grep -q '^failures:' "$RESULT" 2>/dev/null; do
    sleep 10
    [ $(( $(date +%s) - start )) -gt 1800 ] && { say "$name: no result after 30 minutes"; FAILED=1; break; }
  done
  stop_sandbox
  cp "$RESULT" "$OUT/$name.txt" 2>/dev/null
  local pass fail
  pass=$(grep -c '^PASS' "$OUT/$name.txt" 2>/dev/null); fail=$(grep -c '^FAIL' "$OUT/$name.txt" 2>/dev/null)
  say "$name: ${pass:-0} passed, ${fail:-0} failed"
  grep '^FAIL' "$OUT/$name.txt" 2>/dev/null | sed 's/^/  /' | tee -a "$SUM"
  [ "${fail:-1}" = 0 ] && grep -q '^failures: 0' "$OUT/$name.txt" || FAILED=1
}

run_sandbox A-new-user -Dsulfurframe.noJbr=true
extraB=(); [ $WORLDS = 1 ] && extraB+=(-Dsulfurframe.autotest.worlds=true); [ $DOWNLOAD = 1 ] && extraB+=(-Dsulfurframe.autotest.jbrdownload=true)
run_sandbox B-regular "${extraB[@]}"

# ---- without IntelliJ: sf run on a fresh copy, the sf commands, sf relay (the built plugin from build.sh)
[ -f sf-idea-plugin/build/SulfurFrame/lib/sulfurframe.jar ] || (cd sf-idea-plugin && bash build.sh >/dev/null 2>&1)
bash sf-idea-plugin/headless-test.sh > "$OUT/D-headless.txt" 2>&1
pass=$(grep -c '^PASS' "$OUT/D-headless.txt"); fail=$(grep -c '^FAIL' "$OUT/D-headless.txt")
say "D-headless: $pass passed, $fail failed"
grep '^FAIL' "$OUT/D-headless.txt" | sed 's/^/  /' | tee -a "$SUM"
grep -q '^failures: 0' "$OUT/D-headless.txt" || FAILED=1

# ---- Linux (WSL, Xvfb + openbox): the plugin's own Run client with every scenario, on a fresh copy of the demo mod
if [ $LINUX = 1 ]; then
  if MSYS_NO_PATHCONV=1 wsl bash -lc 'test -d ~/idea' 2>/dev/null; then
    WREPO=$(MSYS_NO_PATHCONV=1 wsl wslpath -a "$(cygpath -w "$REPO" | sed 's/\\/\//g')" | tr -d '\r')
    WCOPY=/home/$(MSYS_NO_PATHCONV=1 wsl whoami | tr -d '\r')/sf-showcase-test
    # Gradle daemons go first: one started before a JDK update cannot start the game ("Failed to exec spawn helper").
    MSYS_NO_PATHCONV=1 wsl bash -lc "pkill -f [G]radleDaemon; bash $WREPO/demo/tools/test-copy.sh $WCOPY && chmod +x $WCOPY/gradlew" >/dev/null 2>&1
    MSYS_NO_PATHCONV=1 wsl env SF_PROJ="$WCOPY" bash "$WREPO/sf-idea-plugin/xvfb-test.sh" runclient "$WCOPY/src/main/java/dev/sulfurframe/showcase/SfHotswapProbe.java" > "$OUT/C-linux.txt" 2>&1
    # the game may have been restarted without Gradle: match the test project's path too, not only Loom's dev launch.
    # "[f]abric" etc.: a plain pattern also matches this bash -lc's own command line, which then killed itself first.
    # Repeated: a restart the test asked for can bring the game back up a moment after the first kill.
    MSYS_NO_PATHCONV=1 wsl bash -lc 'for i in 1 2 3 4 5 6 7 8 9 10; do pkill -f "[f]abric.dli.config|$HOME/[s]f-showcase-test|[G]radleDaemon"; sleep 2; pgrep -f "[f]abric.dli.config|$HOME/[s]f-showcase-test|$HOME/[i]dea/bin/idea|[G]radleDaemon" >/dev/null || break; done; pkill -9 -f "[f]abric.dli.config|$HOME/[s]f-showcase-test|$HOME/[i]dea/bin/idea"; true' >/dev/null 2>&1
    pass=$(grep -c '^PASS' "$OUT/C-linux.txt"); fail=$(grep -c '^FAIL' "$OUT/C-linux.txt")
    say "C-linux: $pass passed, $fail failed"
    grep '^FAIL' "$OUT/C-linux.txt" | sed 's/^/  /' | tee -a "$SUM"
    grep -q '^failures: 0' "$OUT/C-linux.txt" || FAILED=1
  else
    say "C-linux: skipped (no ~/idea in WSL, see xvfb-test.sh)"
  fi
fi

say "== $( [ $FAILED = 0 ] && echo 'ALL PASSED' || echo 'FAILURES: do not release yet' ) (details in $OUT)"
exit $FAILED
