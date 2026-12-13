#!/usr/bin/env bash
# SulfurFrame without IntelliJ: `sf run` on a fresh copy of the demo mod, then the sf commands a coding agent uses
# (status, cmd, shot, an edit + sf wait, a new method, restart, quit). Prints PASS/FAIL lines and "failures: N".
#   sf-idea-plugin/headless-test.sh [copy dir]
# Needs the built plugin (build.sh) and an IntelliJ installation for its Gson and ASM jars (IDEA_HOME or the default
# place), and Java 25 (SF_JAVA or the newest JDK 25 found).
set -u
here="$(cd "$(dirname "$0")" && pwd)"
repo="$here/.."
copy="${1:-${TEMP:-/tmp}/sf-headless-test}"
fails=0
check() { if [ "$2" = 0 ]; then echo "PASS $1  [$3]"; else echo "FAIL $1  [$3]"; fails=$((fails + 1)); fi; }
win() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else echo "$1"; fi; }
sep=":"; command -v cygpath >/dev/null 2>&1 && sep=";"

idea="${IDEA_HOME:-${LOCALAPPDATA:-}/Programs/IntelliJ IDEA Community Edition}"
[ -d "$idea/lib" ] || idea="${IDEA_HOME:-$HOME/idea}"
jar="$here/build/SulfurFrame/lib/sulfurframe.jar"
[ -f "$jar" ] || { echo "FAIL no built plugin ($jar): run build.sh"; echo "failures: 1"; exit 1; }
export SF_HOST_JAR="$(win "$jar")$sep$(win "$idea/lib/intellij.libraries.gson.jar")$sep$(win "$idea/lib/intellij.libraries.asm.jar")"
if [ -z "${SF_JAVA:-}" ]; then
  for j in "/c/Program Files/Eclipse Adoptium"/jdk-25*/bin/java.exe "$HOME"/.jdks/*25*/bin/java /usr/lib/jvm/*25*/bin/java; do [ -x "$j" ] && SF_JAVA="$j"; done
fi
export SF_JAVA="${SF_JAVA:-java}"
export SF_MUTE=1
sfbin="$here/src/main/resources/bridge/sf"   # the script as shipped (the host also installs it into ~/.sulfurframe/bin)

# sf relay, with a stand-in agent that only keeps the prompt it was given: a report without an IDE, handed on once
rh="${TEMP:-/tmp}/sf-relay-test"; rm -rf "$rh"; mkdir -p "$rh/repo"
if command -v cygpath >/dev/null 2>&1; then agent='$input | Out-File -Encoding utf8 got-prompt.txt'; else agent='cat > got-prompt.txt'; fi
printf 'repo=%s\ncommand=%s\n' "$(win "$rh/repo")" "$agent" > "$rh/relay.conf"
(cd "$rh/repo" && SULFURFRAME_HOME="$(win "$rh")" sh "$sfbin" feedback "relay self-test: a report to hand on" >/dev/null)
sleep 3
out=$(SULFURFRAME_HOME="$(win "$rh")" sh "$sfbin" relay --once 2>&1); rc=$?
got=$(cat "$rh/repo/got-prompt.txt" 2>/dev/null | tr -d '\0')
check "sf feedback (no IDE) + sf relay --once -> the agent gets the report, the batch is filed as done" \
  $([ $rc = 0 ] && echo "$got" | grep -q "relay self-test: a report to hand on" && echo "$got" | grep -q "do not commit" && ls "$rh"/feedback/done/*/result.txt >/dev/null 2>&1 && [ -z "$(ls "$rh/feedback/inbox")" ] && echo 0 || echo 1) "$(echo "$out" | tail -1)"

bash "$repo/demo/tools/test-copy.sh" "$copy" >/dev/null || { echo "FAIL could not make the test copy"; echo "failures: 1"; exit 1; }
cd "$copy"
# a class that is in the build output from the start but used only once run/sf-rescue.flag exists (class rescue check)
pkg=src/main/java/dev/sulfurframe/showcase
printf 'package dev.sulfurframe.showcase;\n\nfinal class SfRescueProbe {\n    static String text() { return "rescued"; }\n}\n' > "$pkg/SfRescueProbe.java"
sed -i 's/static String tag() { return SfProbeConst.TAG; }/static String tag() { return java.nio.file.Files.exists(java.nio.file.Path.of("sf-rescue.flag")) ? SfRescueProbe.text() : SfProbeConst.TAG; }/' "$pkg/SfHotswapProbe.java"
grep -q "sf-rescue.flag" "$pkg/SfHotswapProbe.java" || echo "FAIL the probe changed shape (tag())"
# edge cases (below): an anonymous class the probe line prints; two mixins on the probe's tag(), both there from the start
printf 'package dev.sulfurframe.showcase;

final class SfAnonProbe {
    static final Object FIRST = new Object() { public String toString() { return "anonA"; } };

    static String text() { return String.valueOf(FIRST); }
}
' > "$pkg/SfAnonProbe.java"
# the class the soak test (SF_SOAK) swaps over and over: loaded from the start, its value on the probe line
printf 'package dev.sulfurframe.showcase;\n\nfinal class SfSoakProbe {\n    static String n() { return "s0"; }\n}\n' > "$pkg/SfSoakProbe.java"
sed -i 's/Showcase.LOGGER.info("\[SF-PROBE\] " + message() + " " + tag());/Showcase.LOGGER.info("[SF-PROBE] " + message() + " " + tag() + " " + SfAnonProbe.text() + " " + SfSoakProbe.n());/' "$pkg/SfHotswapProbe.java"
grep -q "SfAnonProbe.text()" "$pkg/SfHotswapProbe.java" || echo "FAIL the probe changed shape (its log line)"
for m in A B; do
  printf 'package dev.sulfurframe.showcase.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(dev.sulfurframe.showcase.SfHotswapProbe.class)
public class SfMixin%s {
    @ModifyReturnValue(method = "tag", at = @At("RETURN"))   // chains with the other one (a cancelling @Inject would not)
    private static String sf$tag%s(String tag) { return tag + "-%s"; }
}
' $m $m $m > "$pkg/client/mixin/SfMixin$m.java"
done
mixjson=src/main/resources/showcase.mixins.json
sed -i 's/"SkyMixin"\]/"SkyMixin", "SfMixinA", "SfMixinB"]/' "$mixjson"
grep -q "SfMixinB" "$mixjson" || echo "FAIL showcase.mixins.json changed shape"
log="$copy/../sf-headless-host.log"
sh "$sfbin" run --world SFHeadless > "$log" 2>&1 &
host=$!
up=1; for i in $(seq 1 120); do grep -q "fast compile ready\|javac warmed up" "$log" && { up=0; break; }; grep -q "the game ended" "$log" && break; sleep 5; done
check "sf run -> game up, world created, ready to swap" $up "$(grep -c 'world .SFHeadless. created' "$log") world created, $(grep -m1 'game window' "$log" | cut -c1-90)"
sleep 10   # the world finishes loading
out=$(sh "$sfbin" status); check "sf status -> running in the world" $([ $? = 0 ] && echo "$out" | grep -q "world 'SFHeadless'" && echo 0 || echo 1) "$(echo "$out" | grep "^game:")"
# with an IDE open on the same folder too, the scripts must come here: this session marks that its game runs
sess=$(for f in "${SULFURFRAME_HOME:-$HOME/.sulfurframe}"/bridge/*/session.txt; do [ -f "$f" ] && head -n 1 "$f" | grep -qi "$(basename "$copy")" && sed -n 3p "$f" | grep -q "^sf run" && echo "$f"; done | head -1)
check "sf status names the session; the sf run session marks its running game (the scripts prefer it)" $(echo "$out" | grep -q "^session: sf run" && [ -n "$sess" ] && [ -f "$(dirname "$sess")/game" ] && echo 0 || echo 1) "$(echo "$out" | head -1) / $sess"
# class rescue: the class file goes away (as when a Gradle build clears the output), the game needs it, it comes back
cls=build/classes/java/main/dev/sulfurframe/showcase/SfRescueProbe.class
if [ -f "$cls" ]; then
  mv "$cls" "$cls.away"; touch run/sf-rescue.flag; sleep 8; mv "$cls.away" "$cls"; sleep 8
  check "class file missing while the game needs it -> waited for, no crash" \
    $(grep -q "class rescue: dev.sulfurframe.showcase.SfRescueProbe was missing" run/logs/latest.log && grep -q "SF-PROBE\] v1 rescued" run/logs/latest.log && echo 0 || echo 1) \
    "$(grep -m1 'class rescue:' run/logs/latest.log | cut -c1-140)"
  rm -f run/sf-rescue.flag
else
  check "class file missing while the game needs it -> waited for, no crash" 1 "no $cls"
fi
out=$(sh "$sfbin" cmd time set noon); check "sf cmd -> what the server said" $([ $? = 0 ] && echo "$out" | grep -q "6000" && echo 0 || echo 1) "$out"   # any language
out=$(sh "$sfbin" cmd notacommand); code=$?; check "sf cmd refused by the game -> exit 1 with its message" $([ $code = 1 ] && [ -n "$out" ] && echo 0 || echo 1) "$code $out"
out=$(sh "$sfbin" shot); png=$(echo "$out" | tail -1 | tr -d '\r')
check "sf shot -> a PNG" $([ -s "$(echo "$png" | sed 's#\\#/#g')" ] && echo 0 || echo 1) "$png"
probe=src/main/java/dev/sulfurframe/showcase/SfHotswapProbe.java
cp "$probe" "$probe.orig"
sed -i 's/return "v1";/return "vHL";/' "$probe"
out=$(sh "$sfbin" wait); rc=$?; sleep 6
check "edit on disk + sf wait -> swapped" $([ $rc = 0 ] && echo "$out" | grep -q "redefined 1" && grep -q "SF-PROBE\] vHL" run/logs/latest.log && echo 0 || echo 1) "$(echo "$out" | head -2 | tr '\n' ' ')"
sed -i 's/return "vHL";/return "vHL2 " + extra();/; s/    private SfHotswapProbe() {}/    static String extra() { return "added"; }\n\n    private SfHotswapProbe() {}/' "$probe"
out=$(sh "$sfbin" wait); rc=$?; sleep 6
check "a new method (JBR) -> swapped and running" $([ $rc = 0 ] && grep -q "SF-PROBE\] vHL2 added" run/logs/latest.log && echo 0 || echo 1) "$(echo "$out" | grep hotswap | tail -1 | cut -c1-100)"
lastprobe() { grep "SF-PROBE\] " run/logs/latest.log | tail -1 | cut -d']' -f4- | sed 's/^ *\[SF-PROBE\] //'; }
# an anonymous class added in front of one an object already exists of: javac numbers them anew ($1 is now the new
# one), and the object must keep running its own class's code
sed -i 's/    static final Object FIRST/    static final Object ZERO = new Object() { public String toString() { return "anonZ"; } };\n    static final Object FIRST/; s/return String.valueOf(FIRST);/return ZERO + "+" + FIRST;/' "$pkg/SfAnonProbe.java"
out=$(sh "$sfbin" wait); sleep 6
check "anonymous class added in front of another -> the existing object keeps its own code" $(lastprobe | grep -q "anonZ+anonA s0$" && echo 0 || echo 1) "$(lastprobe) / $(echo "$out" | grep -E 'hotswap|registration' | tail -2 | cut -c1-120 | tr '\n' ' ')"
# two mixins on one target, one taken out: the other stays
sed -i 's/, "SfMixinA", "SfMixinB"\]/, "SfMixinB"]/' "$mixjson"
out=$(sh "$sfbin" wait 30); sleep 6
check "one of two mixins on a class taken out -> the other still applied" $(lastprobe | grep -q -- "-B " && ! lastprobe | grep -q -- "-A" && echo 0 || echo 1) "$(lastprobe) / $(echo "$out" | grep mixins | tail -1 | cut -c1-120)"
# a block registered while the game runs, placed, then the world saved and opened again by a restart: still there
blocks=$pkg/ShowcaseBlocks.java
sed -i 's/    static void register() {/    public static final Block SF_HOT = new Block(AbstractBlock.Settings.create());\n\n    static void register() {\n        Registry.register(Registries.BLOCK, Identifier.of(Showcase.ID, "sf_hot_block"), SF_HOT);/' "$blocks"
out=$(sh "$sfbin" wait); sleep 2
put=$(sh "$sfbin" cmd execute as @p at @s run setblock "~2" "~" "~2" showcase:sf_hot_block); prc=$?
check "block registered in the running game -> placed in the world" $([ $prc = 0 ] && echo 0 || echo 1) "$prc $put / $(echo "$out" | grep registration | tail -1 | cut -c1-100)"
# a save while a swap runs: that swap compiled before the save, so it is compiled again when the swap ends (it was
# dropped before 6213a90). Saves 0.6 s apart, each adding or removing a field (a swap that recompiles the callers,
# ~1 s): the watcher fires 0.4 s after a save, so the next save lands while that swap runs. The last one says sB.
nl=$(grep -c "already running" "$log")
for s in sA1 sA2 sA3 sA4 sB; do
  f=$([ "$s" = sA2 ] || [ "$s" = sA4 ] && echo 1 || echo 0)
  printf 'package dev.sulfurframe.showcase;\n\nfinal class SfSoakProbe {\n    static int f%s;\n\n    static String n() { return "%s"; }\n}\n' "$f" "$s" > "$pkg/SfSoakProbe.java"
  sleep 0.6
done
out=$(sh "$sfbin" wait); sleep 6
ran=$(( $(grep -c "already running" "$log") - nl ))
check "a save while a swap runs -> compiled again when that swap ends, the later save running" \
  $([ $ran -gt 0 ] && lastprobe | grep -q " sB$" && echo 0 || echo 1) \
  "$(lastprobe) / 'already running' $ran time(s) / $(echo "$out" | grep hotswap | tail -1 | cut -c1-100)"
if [ -n "${SF_SOAK:-}" ] && [ "${SF_SOAK:-0}" -gt 0 ]; then
  # the same class swapped SF_SOAK times: class metadata and heap after a full GC must level off
  pid=$(sh "$sfbin" status | sed -n 's/.*pid \([0-9]*\).*/\1/p' | head -1)
  jc=""; for j in "$HOME"/.jdks/jbr-*/bin/jcmd "$HOME"/.jdks/jbr-*/bin/jcmd.exe "$(dirname "$SF_JAVA")/jcmd" "$(dirname "$SF_JAVA")/jcmd.exe"; do [ -x "$j" ] && jc="$j"; done
  mem() { "$jc" "$pid" GC.run >/dev/null 2>&1; sleep 2; "$jc" "$pid" GC.heap_info 2>/dev/null | tr -d '\r' | awk '/garbage-first heap|[Hh]eap.*used/ && !h {for(i=1;i<=NF;i++) if($i=="used") {h=$(i+1)}} /Metaspace/ {for(i=1;i<=NF;i++) if($i=="used") {m=$(i+1)}} END {print h, m}'; }
  soakfile=$pkg/SfSoakProbe.java   # loaded from the start: the probe line prints SfSoakProbe.n()
  t0=$(date +%s); base=""; failed=0
  for i in $(seq 1 "$SF_SOAK"); do
    # a new body and a field that comes and goes: a structural redefinition each time
    printf 'package dev.sulfurframe.showcase;\n\nfinal class SfSoakProbe {\n    static int f%d;\n\n    static String n() { return "s%d"; }\n}\n' $((i % 2)) $i > "$soakfile"
    sh "$sfbin" swap | grep -qE "redefined [1-9]" || failed=$((failed + 1))
    [ $i = $((SF_SOAK / 10)) ] && base=$(mem)
  done
  sleep 6; last=$(lastprobe)
  end=$(mem); secs=$(( $(date +%s) - t0 ))
  bh=$(echo "$base" | cut -d' ' -f1 | tr -dc 0-9); bm=$(echo "$base" | cut -d' ' -f2 | tr -dc 0-9)
  eh=$(echo "$end" | cut -d' ' -f1 | tr -dc 0-9); em=$(echo "$end" | cut -d' ' -f2 | tr -dc 0-9)
  echo "soak: $SF_SOAK swaps in ${secs}s, $failed not redefined; after GC at swap $((SF_SOAK / 10)): heap ${bh}K metaspace ${bm}K; at the end: heap ${eh}K metaspace ${em}K"
  check "same class swapped $SF_SOAK times -> each one redefined, the last one running, metaspace and heap level off (growth after the first tenth under 64 MB each)" \
    $([ $failed = 0 ] && echo "$last" | grep -q " s$SF_SOAK$" && [ -n "$bm" ] && [ -n "$em" ] && [ $((em - bm)) -lt 65536 ] && [ $((eh - bh)) -lt 65536 ] && echo 0 || echo 1) \
    "metaspace +$(( (em - bm) / 1024 )) MB, heap +$(( (eh - bh) / 1024 )) MB, $failed not redefined, last probe line: $last, ${secs}s"
fi
mv "$probe.orig" "$probe"; sh "$sfbin" wait >/dev/null
# the disruption rules: an agent's restart or quit is the player's to allow. answer <key> <question start> answers the
# next matching question within a minute, as the player would (the answer file the chat click or IDE writes)
asks="${TEMP:-/tmp}/sulfurframe"
answer() {
  ( for i in $(seq 1 300); do
      for f in "$asks"/ask-*.txt; do
        [ -f "$f" ] || continue
        case "$(sed -n 2p "$f")" in "$2"*) sleep 1; printf '%s\n' "$1" > "$f.answer"; exit 0 ;; esac
      done
      sleep 0.2
    done ) &
}
gamelog="$copy/run/logs/latest.log"
answer later "Restart the game"
out=$(sh "$sfbin" restart); rc=$?
st=$(sh "$sfbin" status)
check "sf restart from an agent -> asked in the game's chat; Later: exit 1, it waits (sf status lists it)" \
  $([ $rc = 1 ] && grep -q "asked in chat: Restart the game" "$gamelog" && echo "$st" | grep -q "waiting for the player: Restart the game" && echo 0 || echo 1) "$rc $(echo "$out" | head -1) / $(echo "$st" | grep waiting)"
oldpid=$(echo "$st" | grep "^game:" | grep -o "pid [0-9]*" | head -1)
answer now "Waiting: Restart the game"
back=1; for i in $(seq 1 120); do
  sleep 2
  s=$(sh "$sfbin" status 2>/dev/null)
  newpid=$(echo "$s" | grep "^game:" | grep -o "pid [0-9]*" | head -1)
  [ -n "$newpid" ] && [ "$newpid" != "$oldpid" ] && echo "$s" | grep -q "world 'SFHeadless'" && ! echo "$s" | grep -q "waiting for the player" && grep -q "started the game without Gradle" "$log" && { back=0; break; }
done
check "Do it now on the waiting line -> restarted back into the same world, no Gradle" $back "$(sh "$sfbin" status 2>/dev/null | head -3)"
sleep 5
there=$(sh "$sfbin" cmd execute as @p at @s if block "~2" "~" "~2" showcase:sf_hot_block); trc=$?
check "the block registered while the game ran -> still in the world after it was saved and opened again" $([ $trc = 0 ] && echo 0 || echo 1) "$trc $there"
answer now "Save and quit the game"
out=$(sh "$sfbin" quit); rc=$?
gone=1; for i in $(seq 1 30); do kill -0 $host 2>/dev/null || { gone=0; break; }; sleep 1; done
check "sf quit -> the game saves and quits, sf run ends" $([ $rc = 0 ] && [ $gone = 0 ] && echo 0 || echo 1) "$out"
[ $gone = 0 ] || kill $host 2>/dev/null
echo "failures: $fails"
[ $fails = 0 ]
