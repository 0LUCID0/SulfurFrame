package dev.sulfurframe.idea;

import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowType;
import dev.sulfurframe.idea.embed.NativeWindows;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Self-test inside a real IDE, enabled only by -Dsulfurframe.autotest.pid=<pid of a running Minecraft>.
 * Attaches that game to the tool window, then floats and re-docks the tool window (its canvas' native window is
 * destroyed and re-created: the game must survive and come back), hides and shows it (throttler), and writes
 * %TEMP%/sulfurframe-autotest.txt plus screenshots of the tool window.
 */
final class AutoTest {
    private static final List<String> lines = new ArrayList<>();
    private static int failures;

    static boolean enabled() {
        return System.getProperty("sulfurframe.autotest.pid") != null || Boolean.getBoolean("sulfurframe.autotest.runclient");
    }

    private static com.intellij.openapi.project.Project project;

    static void maybeRun(SulfurPanel panel, ToolWindow tw, com.intellij.openapi.project.Project prj) {
        project = prj;
        if (!enabled()) return;
        String pid = System.getProperty("sulfurframe.autotest.pid");
        Thread.ofPlatform().daemon().name("sf-autotest").start(() -> {
            try {
                if (pid == null) runClientFlow(panel, tw); else run(panel, tw, Long.parseLong(pid));
            } catch (Throwable t) {
                check("exception", false, t.toString());
            } finally {
                write();
            }
        });
    }

    private static void run(SulfurPanel p, ToolWindow tw, long pid) throws Exception {
        onEdt(tw::show);
        sleep(3000);
        check("profile detected", p.profile != null && p.profile.isComplete(), String.valueOf(p.profile));
        onEdt(() -> p.embedder.attach(pid));
        p.startStats(pid);   // the agent's reports carry the game's fullscreen state, which the F11 check relies on
        sleep(4000);
        var e = p.embedder;
        long game = e.gameHwnd(), canvas = e.canvasNativeHwnd();
        check("embedded in the tool window", game != 0 && NativeWindows.parentOf(game) == canvas
                && NativeWindows.isOwnCanvas(canvas), "game parent " + hex(NativeWindows.parentOf(game)) + ", canvas " + hex(canvas));
        check("game sized to the canvas (16:9 fit)", fits(game, canvas),
                "game " + NativeWindows.clientSize(game) + ", canvas " + NativeWindows.clientSize(canvas));
        snapshot(p, "sulfurframe-autotest-1-docked");

        // float + re-dock: the canvas' HWND is destroyed and re-created; the game must be parked and come back
        onEdt(() -> tw.setType(ToolWindowType.FLOATING, null));
        sleep(4000);
        long g2 = e.gameHwnd(), c2 = e.canvasNativeHwnd();
        check("survives floating the tool window", NativeWindows.isWindow(game) && g2 == game && NativeWindows.parentOf(game) == c2,
                "game alive " + NativeWindows.isWindow(game) + ", parent " + hex(NativeWindows.parentOf(game)) + ", canvas " + hex(c2) + " (was " + hex(canvas) + ")");
        snapshot(p, "sulfurframe-autotest-2-floating");
        onEdt(() -> tw.setType(ToolWindowType.DOCKED, null));
        sleep(4000);
        long c3 = e.canvasNativeHwnd();
        check("survives re-docking", NativeWindows.isWindow(game) && e.gameHwnd() == game && NativeWindows.parentOf(game) == c3,
                "parent " + hex(NativeWindows.parentOf(game)) + ", canvas " + hex(c3));

        // hide / show: throttler minimizes the game while the tool window is hidden
        onEdt(tw::hide);
        sleep(2000);
        check("hidden -> game minimized", NativeWindows.isIconic(game) && e.throttleState().equals("HIDDEN"),
                "iconic " + NativeWindows.isIconic(game) + ", state " + e.throttleState());
        onEdt(tw::show);
        sleep(3000);
        check("shown -> game restored", !NativeWindows.isIconic(game) && !e.throttleState().equals("HIDDEN"),
                "iconic " + NativeWindows.isIconic(game) + ", state " + e.throttleState());
        snapshot(p, "sulfurframe-autotest-3-shown");

        layoutAndFullscreen(p, game);

        if (!Boolean.getBoolean("sulfurframe.autotest.keep")) { onEdt(e::detach); sleep(1000); }
    }

    /** 16:9 letterbox, F11 out to fullscreen and back, editor tab and back. */
    private static void layoutAndFullscreen(SulfurPanel p, long game) throws Exception {
        var e = p.embedder;
        // 16:9 letterbox inside the (tall) tool window
        int[] g = NativeWindows.screenRect(game), c = NativeWindows.screenRect(e.canvasNativeHwnd());
        double ratio = (double) g[2] / g[3];
        check("16:9 letterbox", Math.abs(ratio - 16.0 / 9.0) < 0.02 && g[2] <= c[2] && g[3] <= c[3],
                "game " + g[2] + "x" + g[3] + " (" + String.format("%.3f", ratio) + ") in canvas " + c[2] + "x" + c[3]);

        // F11: out of the IDE, covering the monitor
        var robot = new Robot();
        var ide = javax.swing.SwingUtilities.getWindowAncestor(p);
        onEdt(ide::toFront);
        sleep(500);
        e.focusGame();
        sleep(800);
        // Windows' foreground lock: while another application is in front (the terminal that started the test),
        // toFront() only flashes the taskbar button. Wait up to a minute for the IDE to be brought forward (a click
        // on its title bar) instead of failing; then hand the focus to the game again.
        long until = System.currentTimeMillis() + 60_000;
        boolean waited = false;
        while (NativeWindows.keyboardFocus() != game && System.currentTimeMillis() < until) {
            if (!waited) { waited = true; System.err.println("SulfurFrame autotest: bring the IDE window to the front for the F11 test"); }
            sleep(500);
            // X11 hands the keyboard to any window (XSetInputFocus), front or not; Windows needs the IDE in front
            if (ide.isActive() || dev.sulfurframe.idea.embed.GameView.linux()) { e.focusGame(); sleep(500); }
        }
        if (waited) lines.add("F11: waited for the IDE to come to the front (Windows foreground lock)");
        // WSLg's window manager moves the X focus to the window active on the Windows side, a moment after the
        // activation: the focus must have stayed on the game for a second before the key goes out
        for (int stable = 0; stable < 4 && System.currentTimeMillis() < until + 10_000; ) {
            sleep(250);
            if (NativeWindows.keyboardFocus() == game) stable++; else { stable = 0; e.focusGame(); }
        }
        // never send a real key to another application
        if (NativeWindows.keyboardFocus() != game) { check("F11 -> fullscreen", false, "game does not have keyboard focus, key not sent"); return; }
        robot.keyPress(java.awt.event.KeyEvent.VK_F11); robot.keyRelease(java.awt.event.KeyEvent.VK_F11);
        sleep(3000);
        int[] fs = NativeWindows.screenRect(game);
        var mon = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDisplayMode();
        // out of the canvas (Windows: a top-level window; X11: the window manager's, maybe inside its frame)
        boolean inCanvas = NativeWindows.parentOf(game) == e.canvasNativeHwnd();
        check("F11 -> fullscreen", e.isFullscreen() && !inCanvas && fs[2] >= mon.getWidth() && fs[3] >= mon.getHeight(),
                "fullscreen " + e.isFullscreen() + ", in canvas " + inCanvas + ", rect " + fs[2] + "x" + fs[3] + ", monitor " + mon.getWidth() + "x" + mon.getHeight());
        screen("sulfurframe-autotest-4-fullscreen");
        // F11 again: back into the panel, without the caption GLFW adds when leaving fullscreen
        for (int stable = 0, tries = 0; stable < 4 && tries < 40; tries++) {
            sleep(250);
            if (NativeWindows.keyboardFocus() == game) stable++; else { stable = 0; e.focusGame(); }
        }
        if (NativeWindows.keyboardFocus() != game) { check("F11 again -> embedded, no title bar", false, "game lost keyboard focus while fullscreen, key not sent"); return; }
        robot.keyPress(java.awt.event.KeyEvent.VK_F11); robot.keyRelease(java.awt.event.KeyEvent.VK_F11);
        sleep(3000);
        check("F11 again -> embedded, no title bar", !e.isFullscreen() && e.gameHwnd() == game
                        && NativeWindows.parentOf(game) == e.canvasNativeHwnd() && !NativeWindows.hasCaption(game),
                "fullscreen " + e.isFullscreen() + ", parent " + hex(NativeWindows.parentOf(game)) + ", canvas " + hex(e.canvasNativeHwnd()) + ", caption " + NativeWindows.hasCaption(game));
        snapshot(p, "sulfurframe-autotest-5-after-f11");
        editorTab(p, game);
    }

    private static void editorTab(SulfurPanel p, long game) {
        var e = p.embedder;

        // editor tab: wider area, then back to the tool window when the tab closes
        int toolWidth = NativeWindows.screenRect(e.canvasNativeHwnd())[2];
        onEdt(() -> GameTab.open(project));
        sleep(4000);
        int[] tabCanvas = NativeWindows.screenRect(e.canvasNativeHwnd());
        check("open as editor tab", PanelHost.of(project).inEditor() && e.gameHwnd() == game && NativeWindows.parentOf(game) == e.canvasNativeHwnd() && fits(game, e.canvasNativeHwnd()),
                "canvas " + tabCanvas[2] + "x" + tabCanvas[3] + " (tool window was " + toolWidth + " wide)");
        snapshot(p, "sulfurframe-autotest-6-tab");
        onEdt(() -> {
            var fem = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project);
            for (var f : fem.getOpenFiles()) if (f instanceof GameTab.GameFile) fem.closeFile(f);
        });
        sleep(4000);
        check("tab closed -> back in the tool window", e.gameHwnd() == game && NativeWindows.parentOf(game) == e.canvasNativeHwnd()
                        && NativeWindows.screenRect(e.canvasNativeHwnd())[2] == toolWidth,
                "canvas width " + NativeWindows.screenRect(e.canvasNativeHwnd())[2]);
    }

    /** The game is the largest 16:9 rectangle that fits the canvas (one side equal, within a pixel or two). */
    static boolean fits(long game, long canvas) {
        int[] g = NativeWindows.screenRect(game), c = NativeWindows.screenRect(canvas);
        if (g == null || c == null) return false;
        boolean inside = g[2] <= c[2] + 1 && g[3] <= c[3] + 1;
        boolean touches = Math.abs(g[2] - c[2]) <= 2 || Math.abs(g[3] - c[3]) <= 2;
        return inside && touches && Math.abs((double) g[2] / g[3] - 16.0 / 9.0) < 0.02;
    }

    private static void screen(String name) {
        try {
            ImageIO.write(new Robot().createScreenCapture(new Rectangle(Toolkit.getDefaultToolkit().getScreenSize())), "png",
                    new File(System.getProperty("java.io.tmpdir"), name + ".png"));
        } catch (Exception ex) { lines.add("screen " + name + " failed: " + ex); }
    }

    /** -Dsulfurframe.autotest.runclient=true: press "Run client" and expect the project's game to end up embedded. */
    private static void runClientFlow(SulfurPanel p, ToolWindow tw) {
        onEdt(tw::show);
        sleep(3000);
        // every runnable client found in the opened folder; -Dsulfurframe.autotest.target=<where> picks one
        for (int i = 0; i < p.targetCount(); i++) lines.add("target " + i + ": " + p.targetAt(i).label() + "  [" + p.targetAt(i).runTask() + "]");
        String want = System.getProperty("sulfurframe.autotest.target");
        if (want != null) {
            int idx = -1;
            for (int i = 0; i < p.targetCount(); i++) if (p.targetAt(i).where().equals(want)) idx = i;
            check("target '" + want + "' found", idx >= 0, p.targetCount() + " targets");
            final int sel = idx;
            if (sel >= 0) onEdt(() -> p.selectTarget(sel));
        }
        check("profile detected", p.profile != null && p.profile.isComplete(), String.valueOf(p.profile));
        long t0 = System.currentTimeMillis();
        // -Dsulfurframe.autotest.world=<save folder>: start in that world (the restart test goes back into it)
        if (Boolean.getBoolean("sulfurframe.autotest.worlds")) onEdt(() -> p.shareWorlds.setSelected(true));   // shared instance from the first launch
        if (Boolean.getBoolean("sulfurframe.autotest.debug")) onEdt(() -> p.debug.setSelected(true));
        String world = System.getProperty("sulfurframe.autotest.world");
        // quick play does not create a missing world (1.21.1 stays on the title screen): make it with the test world writer
        if (world != null) {
            var tgt = p.selectedTarget();
            Path saves = SharedInstance.runDir(tgt).resolve("saves");
            String mcv = tgt.profile().minecraftVersion();
            // a player who died or fell out of the world (a click in the game breaks blocks in creative, bedrock too)
            // would start every later run in the void: keep that world aside and start from a new one
            String lost = Files.isDirectory(saves.resolve(world)) ? TestWorld.playerLost(saves.resolve(world)) : null;
            if (lost != null && TestWorld.supported(mcv)) {
                Path aside = saves.resolve(world + "-broken-" + System.currentTimeMillis());
                try { Files.move(saves.resolve(world), aside); lines.add("world '" + world + "': " + lost + "; moved to " + aside.getFileName() + ", making a new one"); }
                catch (Exception ex) { lines.add("world '" + world + "': " + lost + ", could not move it aside: " + ex); }
            }
            if (!Files.isDirectory(saves.resolve(world)) && TestWorld.supported(mcv)) {
                try { Files.createDirectories(saves); TestWorld.create(saves, world, mcv); lines.add("world '" + world + "' created (test world writer)"); }
                catch (Exception ex) { lines.add("world '" + world + "' could not be created: " + ex); }
            }
        }
        if (world != null) onEdt(() -> p.runClient(java.util.List.of("--quickPlaySingleplayer", world)));
        else onEdt(p::runClient);
        // -Dsulfurframe.autotest.decoy=<.cmd printing "pid=N">: another Minecraft started meanwhile must not be embedded
        long decoy = 0;
        String decoyCmd = System.getProperty("sulfurframe.autotest.decoy");
        if (decoyCmd != null) {
            try {
                var dp = new ProcessBuilder("cmd", "/c", decoyCmd).redirectErrorStream(true).start();
                var m = java.util.regex.Pattern.compile("pid=(\\d+)").matcher(new String(dp.getInputStream().readAllBytes()));
                if (m.find()) decoy = Long.parseLong(m.group(1));
                lines.add("decoy Minecraft started, pid " + decoy);
            } catch (Exception ex) { lines.add("decoy failed: " + ex); }
        }
        var e = p.embedder;
        // attached() turns true just before SetParent: wait for the reparent itself, not only the flag
        int logFrom = p.logText().length();
        while (!(e.attached() && NativeWindows.parentOf(e.gameHwnd()) == e.canvasNativeHwnd())
                && System.currentTimeMillis() - t0 < 10 * 60_000) {
            String since = p.logText().substring(Math.min(logFrom, p.logText().length()));
            if (since.contains("the run exited")) { check("Run client -> game started", false, firstLine(since, "the run exited")); return; }   // no 10-minute wait for a game that is gone
            sleep(500);
        }
        long secs = (System.currentTimeMillis() - t0) / 1000;
        long game = e.gameHwnd(), canvas = e.canvasNativeHwnd();
        check("Run client -> game embedded", game != 0 && NativeWindows.parentOf(game) == canvas,
                "after " + secs + " s, game pid " + e.gamePid() + ", parent " + hex(NativeWindows.parentOf(game)) + ", canvas " + hex(canvas));
        if (decoy != 0) {
            check("another Minecraft (decoy) not embedded", e.gamePid() != decoy && ProcessHandle.of(decoy).isPresent(),
                    "embedded pid " + e.gamePid() + ", decoy pid " + decoy);
            ProcessHandle.of(decoy).ifPresent(ProcessHandle::destroyForcibly);
        }
        sleep(15000);   // let the dev client finish loading resources
        check("game sized to the canvas (16:9 fit)", game != 0 && fits(game, canvas),
                "game " + NativeWindows.clientSize(game) + ", canvas " + NativeWindows.clientSize(canvas));
        snapshot(p, "sulfurframe-autotest-runclient");
        // a new user without a JetBrains Runtime (-Dsulfurframe.noJbr=true): the game still runs, and the download is offered
        int major = p.profile == null ? 0 : p.profile.javaMajor();
        if (Jbr.find(major) == null && JbrDownloader.available(major) && !Boolean.getBoolean("sulfurframe.noJbrOffer"))
            check("no JetBrains Runtime -> download offered", JbrDownloader.wasOffered(major) && p.logText().contains("a download is offered"),
                    "Java " + major + ", " + firstLine(p.logText(), "no JetBrains Runtime"));
        String probe = System.getProperty("sulfurframe.autotest.hotswap");
        String realMod = System.getProperty("sulfurframe.autotest.realmod");
        if (realMod != null) {
            try { realModFlow(p, Path.of(realMod)); } catch (Exception ex) { check("real mod flow", false, ex.toString()); }
        } else if (probe != null && Boolean.getBoolean("sulfurframe.autotest.mojang")) {
            try { mojangFlow(p, Path.of(probe)); } catch (Exception ex) { check("mojang flow", false, ex.toString()); }
        } else if (probe != null && "bridge".equals(System.getProperty("sulfurframe.autotest.only"))) {
            try { bridgeFlow(p, Path.of(probe)); } catch (Exception ex) { check("bridge flow", false, ex.toString()); }
        } else if (probe != null) {
            try { hotswapFlow(p, Path.of(probe)); } catch (Exception ex) { check("hotswap flow", false, ex.toString()); }
            try { restartFlow(p, Path.of(probe), world); } catch (Exception ex) { check("restart flow", false, ex.toString()); }
            if (Boolean.getBoolean("sulfurframe.autotest.worlds"))
                try { worldsFlow(p, Path.of(probe)); } catch (Exception ex) { check("worlds flow", false, ex.toString()); }
            else   // the worlds flow has it too; mouse grab and release while embedded (Windows)
                try { if (com.intellij.openapi.util.SystemInfo.isWindows) mouseLookCheck(p, p.selectedTarget().dir().resolve("run/logs/latest.log")); } catch (Exception ex) { check("mouse look", false, ex.toString()); }
        }
        uiChecks(p);
        // last: sf runclient runs for minutes in a console window of its own (the IDE has no console to share), which
        // takes the foreground; checks that need the game in front (mouse look, F11) are done by then
        if (probe != null && realMod == null && !Boolean.getBoolean("sulfurframe.autotest.mojang") && !"bridge".equals(System.getProperty("sulfurframe.autotest.only")))
            try { runClientFlow(p, world); } catch (Exception ex) { check("sf runclient flow", false, ex.toString()); }
        lines.add("game pid " + e.gamePid() + " left running for inspection");
    }

    /**
     * A changed onInitialize runs again in the game (its event listeners replaced, not added twice); mod metadata changes
     * offer a restart; the restart must save, quit, start again and land back in the same world, embedded.
     */
    private static void restartFlow(SulfurPanel p, Path probe, String world) throws Exception {
        var t = p.selectedTarget();
        Path main = modInitializerNextTo(probe);
        if (main != null) entryRerunFlow(p, main, t.dir().resolve("run/logs/latest.log"));
        worldDataFlow(p, t.dir().resolve("run/logs/latest.log"));
        if (main != null) registriesFlow(p, main, t.dir().resolve("run/logs/latest.log"));
        worldDataFlow(p, t.dir().resolve("run/logs/latest.log"));   // again after the registries: reopening must still work
        try { consentFlow(p, t.dir().resolve("run/logs/latest.log")); } catch (Exception ex) { check("disruption rules flow", false, ex.toString()); }
        // mod metadata: read only at launch
        Path meta = t.dir().resolve("src/main/resources/fabric.mod.json");
        if (Files.exists(meta)) {
            onEdt(() -> p.setSwapOnSave(true));   // saves are watched again (the metadata check goes through them)
            p.onSourcesSaved(java.util.List.of(meta));
            for (int i = 0; i < 20 && !p.logText().contains("fabric.mod.json changed"); i++) sleep(250);   // the log is appended on the EDT
            check("fabric.mod.json change -> restart offered", p.logText().contains("fabric.mod.json changed"), "panel log");
        }
        // the restart itself: the build is unchanged and the edited source was compiled, so no Gradle
        Path gameLog = t.dir().resolve("run/logs/latest.log");
        int mark = p.logText().length();
        restartOnce(p, world, gameLog, "restart");
        String log = p.logText().substring(Math.min(mark, p.logText().length()));
        check("restart -> started without Gradle", log.contains("started the game without Gradle"),
                firstLine(log, "starting through Gradle", "started ") + ", window after " + p.launcherWindowMillis() / 1000 + " s");
        // mod metadata edited: filled in from the last Gradle output (MetadataTemplate), still no Gradle
        if (Files.exists(meta) && QuickRelaunch.enabled()) {
            String original = Files.readString(meta);
            String edited = original.replaceFirst("\"name\"\\s*:\\s*\"", "\"name\": \"SF-edited ");
            Path out = t.dir().resolve("build/resources/main/fabric.mod.json");
            if (!edited.equals(original)) {
                Files.writeString(meta, edited);
                mark = p.logText().length();
                restartOnce(p, world, gameLog, "restart after fabric.mod.json edited");
                log = p.logText().substring(Math.min(mark, p.logText().length()));
                String written = Files.exists(out) ? Files.readString(out) : "";
                check("restart after fabric.mod.json edited -> without Gradle, filled in like processResources",
                        log.contains("started the game without Gradle") && log.contains("fabric.mod.json filled in without Gradle")
                                && written.contains("SF-edited ") && !written.contains("${"),
                        firstLine(log, "filled in", "starting through Gradle", "started ") + ", window after " + p.launcherWindowMillis() / 1000 + " s");
                Files.writeString(meta, original);
            }
            accessWidenerRestart(p, probe, world, gameLog);
            // a build file changed: Gradle has to configure again, so this one goes through Gradle
            Path props = t.dir().resolve("gradle.properties");
            if (Files.exists(props)) {
                Files.setLastModifiedTime(props, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
                mark = p.logText().length();
                restartOnce(p, world, gameLog, "restart after gradle.properties changed");
                log = p.logText().substring(Math.min(mark, p.logText().length()));
                check("restart after gradle.properties changed -> through Gradle", log.contains("starting through Gradle: build file changed") && log.contains("gradlew"),
                        firstLine(log, "starting through Gradle", "started ") + ", window after " + p.launcherWindowMillis() / 1000 + " s");
            }
        }
    }

    /**
     * A change that needs the game stopped first, as an agent does it: sf quit, change the build, sf runclient
     * --last-world. It starts through Gradle and lands back in the world that was open, embedded.
     */
    private static void runClientFlow(SulfurPanel p, String world) throws Exception {
        var t = p.selectedTarget();
        Path dir = t.dir();
        var busy = sf(dir, "runclient");
        check("sf runclient while the game runs -> exit 1, points to sf restart", busy.code == 1 && busy.out.contains("sf restart"), busy.code + " " + busy.out);
        String open = p.openWorld();
        var allow = answerNext(p, "now", "Save and quit the game");   // an agent's quit is the player's to allow
        var q = sf(dir, "quit");
        String asked = allow.getNow(null);
        check("sf quit -> asked in the game's chat, allowed, the game saved and quit", q.code == 0 && q.out.contains("quit") && asked != null, q.code + " " + q.out + " / question " + asked);
        Path props = t.dir().resolve("gradle.properties");
        if (Files.exists(props)) Files.setLastModifiedTime(props, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
        int mark = p.logText().length();
        var r = sf(dir, "runclient", "--last-world");
        String log = p.logText().substring(Math.min(mark, p.logText().length()));
        check("sf quit, build changed, sf runclient --last-world -> through Gradle, back in the same world, embedded",
                r.code == 0 && r.out.contains("world '" + (open.isEmpty() ? world : open) + "'") && p.embedder.attached()
                        && (!Files.exists(props) || log.contains("starting through Gradle")),
                r.code + " " + r.out + " / " + firstLine(log, "starting through Gradle", "started "));
    }

    /**
     * onInitialize gets a server tick listener (every 40 ticks), then the listener changes (every 20), then goes again:
     * each time the entry point runs again in the game (RuntimeRegister / EntryRerun), no restart is offered, a tick is
     * never logged twice (the old listener was taken out), and after the revert no tick is logged at all.
     * The same for onInitializeClient with a client tick listener, next to the demo's own reload listener (an anonymous
     * class, which Fabric refuses to take twice).
     */
    private static void entryRerunFlow(SulfurPanel p, Path main, Path gameLog) throws Exception {
        if (Jbr.find(p.selectedTarget().profile().javaMajor()) == null) {
            // without JBR a new lambda (a new method) cannot be redefined: the old code runs again (its listeners back)
            // and a restart is offered
            String src = Files.readString(main), head = "public void onInitialize() {";
            if (!src.contains(head)) return;
            try {
                Files.writeString(main, src.replace(head, head + "\n\t\tRunnable sfNew = () -> LOGGER.info(\"[SF] new lambda\"); sfNew.run();"));
                String ran = rerunOnce(p);
                check("onInitialize changed with a new lambda, no JBR -> restart offered, old code ran again",
                        ran.contains("skipped static code") && ran.contains(".onInitialize again")
                                && p.hotswapper.lastResult.stream().anyMatch(s -> s.startsWith("restart needed")), ran + " " + p.hotswapper.lastResult);
            } finally {
                Files.writeString(main, src);
                rerunOnce(p);
            }
            return;
        }
        entryRerun(p, main, gameLog, "onInitialize", "LOGGER", "SF-INIT",
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(s -> {"
                        + " if (s.getTicks() % EVERY == 0) LOGGER.info(\"[SF-INIT] tick \" + s.getTicks()); });"
                        // a command: the server builds its tree at start and on /reload, which the re-run asks for
                        + " net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT.register((d, a, e) -> d.register("
                        + "net.minecraft.server.command.CommandManager.literal(\"sftest\").executes(c -> { LOGGER.info(\"[SF-CMD] every EVERY\"); return 1; })));");
        // safety net: an onInitialize that fails in the game -> a restart into the world from before is offered
        String src = Files.readString(main), head = "public void onInitialize() {";
        if (src.contains(head)) {
            try {
                Files.writeString(main, src.replace(head, head + "\n\t\tif (Boolean.TRUE) throw new IllegalStateException(\"sf rollback test\");"));
                p.lastRollbackOffer = null;
                String ran = rerunOnce(p);
                for (int i = 0; i < 20 && p.lastRollbackOffer == null; i++) sleep(250);
                Path offered = p.lastRollbackOffer;
                check("onInitialize fails in the game -> restart with the world from before offered", ran.contains("sf rollback test")
                        && offered != null && Files.exists(offered.resolve("level.dat")), ran + " -> " + offered);
            } finally {
                Files.writeString(main, src);
            }
            String back = rerunOnce(p);   // the old code again: its listeners back
            check("onInitialize back to the old code -> runs again cleanly", back.contains(".onInitialize again") && !back.contains("error"), back);
        }
        Path client = main.getParent().resolve("client/" + main.getFileName().toString().replace(".java", "Client.java"));
        String logger = probeClassOf(main) + ".LOGGER";
        if (Files.exists(client))
            entryRerun(p, client, gameLog, "onInitializeClient", logger, "SF-CLIENT",
                    // its own counter (client world time is corrected by the server and can repeat): two listeners -> each number twice
                    "java.util.concurrent.atomic.AtomicInteger sfTicks = new java.util.concurrent.atomic.AtomicInteger();"
                            + " net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(c -> {"
                            + " int n = sfTicks.incrementAndGet(); if (n % EVERY == 0) " + logger + ".info(\"[SF-CLIENT] tick \" + n); });"
                            // the same key binding id each run: Fabric refuses a second one unless the old one is taken out
                            + " net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper.registerKeyBinding(new net.minecraft.client.option.KeyBinding("
                            + "\"key.showcase.sf_test\", org.lwjgl.glfw.GLFW.GLFW_KEY_K, \"category.showcase\"));");
    }

    private static void entryRerun(SulfurPanel p, Path file, Path gameLog, String method, String logger, String tag, String listener) throws Exception {
        String cls = file.getFileName().toString().replace(".java", "");
        String src = Files.readString(file);
        String head = "public void " + method + "() {";
        if (!src.contains(head)) return;
        java.util.function.IntFunction<String> withListener = every -> src.replace(head, head
                + "\n\t\t" + logger + ".info(\"[SF] " + method + " edited " + every + "\");"
                + "\n\t\t" + listener.replace("EVERY", String.valueOf(every)));
        try {
            for (int every : new int[]{40, 20}) {
                Files.writeString(file, withListener.apply(every));
                String ran = rerunOnce(p);
                String log = Files.exists(gameLog) ? Files.readString(gameLog) : "";
                boolean edited = waitForLog(gameLog, "[SF] " + method + " edited " + every, 10);
                sleep(10000);   // 200 ticks: a few listener runs, even after a slow reload
                var ticks = ticksLogged(gameLog, log.length(), tag);
                boolean once = ticks.stream().distinct().count() == ticks.size() && !ticks.isEmpty() && ticks.stream().allMatch(n -> n % every == 0);
                check(method + " changed (listener every " + every + " ticks) -> ran again in the game, listener once, no restart",
                        ran.contains(cls + "." + method + " again") && p.hotswapper.lastStartupChanges.isEmpty() && edited && once,
                        ran + ", ticks " + ticks);
                if (listener.contains("\"sftest\"")) {
                    String done = command(p, "sftest");
                    check("command added in onInitialize (every " + every + ") -> the new one runs", "done".equals(done)
                            && waitForLog(gameLog, "[SF-CMD] every " + every, 10) && ran.contains("data reload needed"), done + ", " + ran);
                }
            }
        } finally {
            Files.writeString(file, src);
        }
        String ran = rerunOnce(p);
        sleep(1000);
        int from = Files.exists(gameLog) ? Files.readString(gameLog).length() : 0;
        sleep(4000);
        var ticks = ticksLogged(gameLog, from, tag);
        check(method + " reverted -> listener gone", ran.contains(cls + "." + method + " again") && ticks.isEmpty(), ran + ", ticks " + ticks);
    }

    /**
     * Registries beyond blocks and items, and client registrations, from changed entry points: onInitialize registers a
     * sound, a particle type, an entity type (the vanilla cow, with default attributes), a block entity type, a container
     * screen type and a network payload type; onInitializeClient the entity's renderer and the screen, twice (the second
     * run must not trip over the first one's registrations). The entity is summoned and rendered for a few seconds (a
     * missing renderer crashes the game), the sound plays.
     */
    private static void registriesFlow(SulfurPanel p, Path main, Path gameLog) throws Exception {
        var t = p.selectedTarget();
        Path client = main.getParent().resolve("client/" + main.getFileName().toString().replace(".java", "Client.java"));
        if (Jbr.find(t.profile().javaMajor()) == null || !Files.exists(client)) return;
        String pkg = probeClassOf(main).replaceFirst("\\.[^.]+$", ""), cls = probeClassOf(main);
        String src = Files.readString(main), csrc = Files.readString(client);
        String head = "public void onInitialize() {", chead = "public void onInitializeClient() {";
        String fieldsAnchor = "public static final Logger LOGGER";
        if (!src.contains(head) || !src.contains(fieldsAnchor) || !csrc.contains(chead)) { check("other registries", false, "demo changed shape"); return; }
        Path payload = main.getParent().resolve("SfPayload.java");
        String id = "net.minecraft.util.Identifier.of(\"showcase\", ";
        try {
            Files.writeString(payload, "package " + pkg + ";\n\npublic record SfPayload(int n) implements net.minecraft.network.packet.CustomPayload {\n"
                    + "    public static final Id<SfPayload> ID = new Id<>(" + id + "\"sf_payload\"));\n"
                    + "    public static final net.minecraft.network.codec.PacketCodec<io.netty.buffer.ByteBuf, SfPayload> CODEC =\n"
                    + "            net.minecraft.network.codec.PacketCodec.tuple(net.minecraft.network.codec.PacketCodecs.INTEGER, SfPayload::n, SfPayload::new);\n"
                    + "    @Override public Id<? extends net.minecraft.network.packet.CustomPayload> getId() { return ID; }\n}\n");
            Files.writeString(main, src
                    .replace(fieldsAnchor, "public static net.minecraft.entity.EntityType<net.minecraft.entity.passive.CowEntity> SF_COW;\n"
                            + "    public static net.minecraft.screen.ScreenHandlerType<net.minecraft.screen.GenericContainerScreenHandler> SF_MENU;\n    " + fieldsAnchor)
                    .replace(head, head
                            + "\n\t\tnet.minecraft.registry.Registry.register(net.minecraft.registry.Registries.SOUND_EVENT, " + id + "\"sf_sound\"), net.minecraft.sound.SoundEvent.of(" + id + "\"sf_sound\")));"
                            + "\n\t\tnet.minecraft.registry.Registry.register(net.minecraft.registry.Registries.PARTICLE_TYPE, " + id + "\"sf_particle\"), net.fabricmc.fabric.api.particle.v1.FabricParticleTypes.simple());"
                            + "\n\t\tSF_COW = net.minecraft.registry.Registry.register(net.minecraft.registry.Registries.ENTITY_TYPE, " + id + "\"sf_cow\"),"
                            + " net.minecraft.entity.EntityType.Builder.create(net.minecraft.entity.passive.CowEntity::new, net.minecraft.entity.SpawnGroup.CREATURE).dimensions(0.9f, 1.4f).build());"
                            + "\n\t\tnet.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry.register(SF_COW, net.minecraft.entity.passive.CowEntity.createCowAttributes());"
                            + "\n\t\tnet.minecraft.registry.Registry.register(net.minecraft.registry.Registries.BLOCK_ENTITY_TYPE, " + id + "\"sf_be\"),"
                            + " net.minecraft.block.entity.BlockEntityType.Builder.create(net.minecraft.block.entity.SignBlockEntity::new, ShowcaseBlocks.TILE).build());"
                            + "\n\t\tSF_MENU = net.minecraft.registry.Registry.register(net.minecraft.registry.Registries.SCREEN_HANDLER, " + id + "\"sf_menu\"),"
                            + " new net.minecraft.screen.ScreenHandlerType<>(net.minecraft.screen.GenericContainerScreenHandler::createGeneric9x1, net.minecraft.resource.featuretoggle.FeatureFlags.VANILLA_FEATURES));"
                            + "\n\t\tnet.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry.playS2C().register(SfPayload.ID, SfPayload.CODEC);"
                            // a loot table change: applied when the server loads data (/reload), which the run must do
                            + "\n\t\tnet.fabricmc.fabric.api.loot.v3.LootTableEvents.MODIFY.register((key, table, source, registries) -> {"
                            + " if (key.equals(net.minecraft.block.Blocks.DIRT.getLootTableKey())) table.pool(net.minecraft.loot.LootPool.builder()"
                            + ".with(net.minecraft.loot.entry.ItemEntry.builder(net.minecraft.item.Items.DIAMOND))); });"));
            String ran = rerunOnce(p);
            for (String r : new String[]{"sound_event showcase:sf_sound", "particle_type showcase:sf_particle", "entity_type showcase:sf_cow",
                    "block_entity_type showcase:sf_be", "screen_handler showcase:sf_menu"})
                check("registered in the running game: " + r, ran.contains("registered " + r), ran);
            sleep(4000);   // the /reload the run asked for
            String loot = command(p, "execute as @p at @s run loot spawn ~ ~ ~3 loot minecraft:blocks/dirt");
            String dropped = lastCommandSaid;
            check("loot table changed in onInitialize -> data reloaded, the new drop is there", ran.contains("data reload needed") && "done".equals(loot)
                    && dropped.contains("2"), loot + ": " + dropped + " | " + ran);
            Files.writeString(client, csrc.replace(chead, chead
                    + "\n\t\tnet.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry.register(" + cls + ".SF_COW, net.minecraft.client.render.entity.CowEntityRenderer::new);"
                    + "\n\t\tnet.minecraft.client.gui.screen.ingame.HandledScreens.register(" + cls + ".SF_MENU, net.minecraft.client.gui.screen.ingame.GenericContainerScreen::new);"
                    + "\n\t\tnet.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin.register(ctx -> " + cls + ".LOGGER.info(\"[SF-MODELS] a\"));"));
            String c1 = rerunOnce(p);
            check("client: entity renderer and screen registered by onInitializeClient", c1.contains(".onInitializeClient again") && !c1.contains("error"), c1);
            sleep(8000);   // its client reload (plugin "a" runs there) is over before the next run's mark
            Files.writeString(client, csrc.replace(chead, chead + "\n\t\t" + cls + ".LOGGER.info(\"[SF] client again\");"
                    + "\n\t\tnet.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry.register(" + cls + ".SF_COW, net.minecraft.client.render.entity.CowEntityRenderer::new);"
                    + "\n\t\tnet.minecraft.client.gui.screen.ingame.HandledScreens.register(" + cls + ".SF_MENU, net.minecraft.client.gui.screen.ingame.GenericContainerScreen::new);"
                    + "\n\t\tnet.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin.register(ctx -> " + cls + ".LOGGER.info(\"[SF-MODELS] b\"));"));
            int modelsFrom = Files.readString(gameLog).length();
            String c2 = rerunOnce(p);
            check("client: the same registrations a second time (no duplicate refused)", c2.contains(".onInitializeClient again") && !c2.contains("error"), c2);
            sleep(8000);   // the client reload after the run: model loading plugins run in it
            String after = Files.readString(gameLog).substring(modelsFrom);
            int b = after.split("\\[SF-MODELS] b", -1).length - 1, a = after.split("\\[SF-MODELS] a", -1).length - 1;
            check("model loading plugin registered again -> only the new one runs, once", b >= 1 && a == 0, "a " + a + ", b " + b);
            long pid = p.embedder.gamePid();
            String summon = command(p, "execute as @p at @s run summon showcase:sf_cow ~ ~ ~3");
            sleep(5000);   // rendered meanwhile: no renderer would crash the game
            String sound = command(p, "playsound showcase:sf_sound master @p");
            check("new entity summoned and rendered, new sound played", "done".equals(summon) && "done".equals(sound) && waitForLog(gameLog, "Summoned new", 10)
                    && ProcessHandle.of(pid).isPresent() && p.embedder.attached(), summon + ", " + sound);
            command(p, "kill @e[type=showcase:sf_cow]");
        } finally {
            Files.writeString(main, src);
            Files.writeString(client, csrc);
            Files.deleteIfExists(payload);
        }
        rerunOnce(p);   // both entry points back to the old code
    }

    /**
     * World data (a dynamic registry: a new damage type) is read only when a world opens: saving it leaves the world and
     * opens it again, without quitting the game, and the new damage type works there.
     */
    private static void worldDataFlow(SulfurPanel p, Path gameLog) throws Exception {
        var t = p.selectedTarget();
        Path dir = t.dir().resolve("src/main/resources/data/showcase/damage_type");
        if (!Files.isDirectory(t.dir().resolve("src/main/resources/data")) && !Files.isDirectory(t.dir().resolve("src/main/resources/assets"))) return;
        Path json = dir.resolve("sf_damage.json");
        long pid = p.embedder.gamePid();
        try {
            Files.createDirectories(dir);
            Files.writeString(json, "{\"message_id\": \"generic\", \"scaling\": \"never\", \"exhaustion\": 0.0}\n");
            int from = Files.exists(gameLog) ? Files.readString(gameLog).length() : 0;
            boolean ok = p.hotswapper.reloadResources(t, pid, agentJarOf(p), java.util.List.of(json));
            boolean back = false;
            for (int i = 0; i < 120 && !back; i++) { sleep(500); back = Files.readString(gameLog).substring(Math.min(from, Files.readString(gameLog).length())).contains("logged in with entity id"); }
            sleep(2000);
            String damage = command(p, "damage @p 1 showcase:sf_damage");
            String said = lastCommandSaid;
            command(p, "damage @p 1 showcase:sf_no_such_damage");
            String unknown = lastCommandSaid;
            // applied, or the player is immune (creative): either way the type exists. An unknown one is an argument
            // error with a different message; compared, not read, so it holds in any game language
            boolean known = !said.isEmpty() && !said.equals(unknown);
            check("world data changed (new damage type) -> world left and opened again, the game kept running, the new type works",
                    ok && "done".equals(p.hotswapper.lastRejoin) && back && p.embedder.gamePid() == pid
                            && ("done".equals(damage) || "refused".equals(damage)) && known,
                    p.hotswapper.lastRejoin + ", back " + back + ", " + damage + ": " + said + " / unknown type: " + unknown);
        } finally {
            Files.deleteIfExists(json);
        }
    }

    /**
     * The disruption rules: world data changed outside the IDE (an agent) would close what the player has open, so the
     * game asks in its chat first. "Later" keeps it waiting (sf status lists it); the chat line it leaves can still say
     * "Do it now", and then the world is reopened. The answers go through the real chat path: the client command a
     * click on an answer runs.
     */
    private static void consentFlow(SulfurPanel p, Path gameLog) throws Exception {
        var t = p.selectedTarget();
        if (!Files.isDirectory(t.dir().resolve("src/main/resources/data"))) return;
        Path json = t.dir().resolve("src/main/resources/data/showcase/damage_type/sf_damage_consent.json");
        long pid = p.embedder.gamePid();
        try {
            Files.createDirectories(json.getParent());
            Files.writeString(json, "{\"message_id\": \"generic\", \"scaling\": \"never\", \"exhaustion\": 0.0}\n");
            int from = Files.exists(gameLog) ? Files.readString(gameLog).length() : 0;
            var later = answerNext(p, "later", "Reopen the world");
            boolean ok = p.hotswapper.reloadResources(t, pid, agentJarOf(p), java.util.List.of(json), Disruption.Source.OUTSIDE);
            String id = later.get(70, java.util.concurrent.TimeUnit.SECONDS);
            String logTail = Files.readString(gameLog);
            logTail = logTail.substring(Math.min(from, logTail.length()));
            var st = sf(t.dir(), "status");
            sleep(500);
            int rows = onEdtGet(p::waitingRows);
            check("outside change that reopens the world -> asked in the game's chat; Later keeps it waiting (sf status lists it)",
                    ok && id != null && logTail.contains("asked in chat") && logTail.contains("chat answer: later") && "put off".equals(p.hotswapper.lastRejoin)
                            && st.out.contains("waiting for the player: Reopen the world") && rows == 1 && p.embedder.gamePid() == pid,
                    "answered " + id + ", rejoin " + p.hotswapper.lastRejoin + ", tool window rows " + rows + ", status: " + st.out.lines().filter(l -> l.startsWith("waiting")).toList());
            from = Files.readString(gameLog).length();
            var now = answerNext(p, "now", "Waiting: Reopen the world");
            String id2 = now.get(70, java.util.concurrent.TimeUnit.SECONDS);
            boolean back = false;
            for (int i = 0; i < 120 && !back; i++) {
                sleep(500);
                String g = Files.readString(gameLog);
                back = "done".equals(p.hotswapper.lastRejoin) && g.substring(Math.min(from, g.length())).contains("logged in with entity id");
            }
            var st2 = sf(t.dir(), "status");
            check("Do it now on the waiting chat line -> the world reopened, nothing waits any more",
                    id2 != null && back && !st2.out.contains("waiting for the player") && onEdtGet(p::waitingRows) == 0 && p.embedder.gamePid() == pid,
                    "answered " + id2 + ", rejoin " + p.hotswapper.lastRejoin + ", back " + back);
            sleep(2000);
        } finally {
            Files.deleteIfExists(json);
        }
    }

    /**
     * Answer the next question SulfurFrame asks (one asked after this call), as a click on that chat answer does: the
     * client command "/sfanswer &lt;id&gt; &lt;key&gt;". The question is the first one whose text starts with
     * {@code questionStart} and is not answered yet. Completes with its id, or null if none came in a minute.
     */
    private static final java.util.Set<String> ANSWERED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static java.util.concurrent.CompletableFuture<String> answerNext(SulfurPanel p, String key, String questionStart) {
        Path dir = Path.of(System.getProperty("java.io.tmpdir"), "sulfurframe");
        var out = new java.util.concurrent.CompletableFuture<String>();
        Thread.ofPlatform().daemon().name("sf-test-answer").start(() -> {
            long end = System.currentTimeMillis() + 60_000;
            while (System.currentTimeMillis() < end) {
                try (var s = Files.list(dir)) {
                    var q = s.filter(f -> { String n = f.getFileName().toString(); return n.startsWith("ask-") && n.endsWith(".txt"); })
                            .filter(f -> { try { var l = Files.readAllLines(f); return l.size() > 1 && l.get(1).startsWith(questionStart) && !ANSWERED.contains(l.get(0).strip()); } catch (Exception e) { return false; } })
                            .findFirst().orElse(null);
                    if (q != null) {
                        sleep(1500);   // the question is on screen (the agent was asked first)
                        String id = Files.readAllLines(q).get(0).strip();
                        ANSWERED.add(id);
                        String cmd = java.util.Base64.getEncoder().encodeToString(("sfanswer " + id + " " + key).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        Hotswapper.loadAgent(p.embedder.gamePid(), agentJarOf(p), "clientcmd=" + cmd);
                        out.complete(id);
                        return;
                    }
                } catch (Exception ignored) { }
                sleep(200);
            }
            out.complete(null);
        });
        return out;
    }

    /** Save-path hotswap (as when the editor saves); the registration answer, or why there is none. */
    /**
     * A mod built with Mojang's official mappings (demo/mojang-mod): the game runs with Mojang names, so the agent's
     * lookups (registries, commands, loot reload, key bindings, model plugins) must find their Mojang forms.
     */
    private static void mojangFlow(SulfurPanel p, Path probe) throws Exception {
        var t = p.selectedTarget();
        Path gameLog = t.dir().resolve("run/logs/latest.log");
        check("mojang: probe running (v1 in game log)", waitForLog(gameLog, "[SF-PROBE] v1", 120), String.valueOf(gameLog));
        check("mojang: fast compile ready", p.hotswapper.awaitFastCompile(t, 180), "");
        onEdt(() -> p.setSwapOnSave(false));
        String original = Files.readString(probe);
        Path main = modInitializerNextTo(probe);
        Path client = main.getParent().resolve("client/" + main.getFileName().toString().replace(".java", "Client.java"));
        String src = Files.readString(main), csrc = Files.readString(client);
        String head = "public void onInitialize() {", chead = "public void onInitializeClient() {";
        String id = "net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(\"mojtest\", ";
        try {
            Files.writeString(probe, original.replace("return \"v1\";", "return \"v2\";"));
            boolean ran = p.hotswapper.swap(t, p.embedder.gamePid(), agentJarOf(p));
            check("mojang: method body change applied", ran && waitForLog(gameLog, "[SF-PROBE] v2", 15), String.valueOf(p.hotswapper.lastResult));
            if (Jbr.find(t.profile().javaMajor()) == null) return;
            Files.writeString(main, src.replace(head, head
                    + "\n\t\tnet.minecraft.world.level.block.Block b = net.minecraft.core.Registry.register(net.minecraft.core.registries.BuiltInRegistries.BLOCK, " + id + "\"sf_block\"),"
                    + " new net.minecraft.world.level.block.Block(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().strength(1.0f)));"
                    + "\n\t\tnet.minecraft.core.Registry.register(net.minecraft.core.registries.BuiltInRegistries.ITEM, " + id + "\"sf_block\"),"
                    + " new net.minecraft.world.item.BlockItem(b, new net.minecraft.world.item.Item.Properties()));"
                    + "\n\t\tnet.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT.register((d, a, e) -> d.register(net.minecraft.commands.Commands.literal(\"sfmoj\")"
                    + ".executes(c -> { LOGGER.info(\"[SF-CMD] mojang\"); return 1; })));"
                    + "\n\t\tnet.fabricmc.fabric.api.loot.v3.LootTableEvents.MODIFY.register((key, table, source, registries) -> {"
                    + " if (key.equals(net.minecraft.world.level.block.Blocks.DIRT.getLootTable())) table.withPool(net.minecraft.world.level.storage.loot.LootPool.lootPool()"
                    + ".add(net.minecraft.world.level.storage.loot.entries.LootItem.lootTableItem(net.minecraft.world.item.Items.DIAMOND))); });"));
            String reg = rerunOnce(p);
            check("mojang: block and item registered in the running game", reg.contains("registered block mojtest:sf_block")
                    && reg.contains("registered item mojtest:sf_block") && p.hotswapper.lastStartupChanges.isEmpty(), reg);
            sleep(4000);   // the /reload the run asked for
            String set = command(p, "execute as @p at @s run setblock ~2 ~ ~3 mojtest:sf_block");
            String give = command(p, "give @p mojtest:sf_block");
            check("mojang: new block usable (setblock, give)", "done".equals(set) && "done".equals(give), set + ", " + give);
            String cmd = command(p, "sfmoj");
            check("mojang: command from onInitialize runs", "done".equals(cmd) && waitForLog(gameLog, "[SF-CMD] mojang", 10)
                    && reg.contains("data reload needed"), cmd + ", " + reg);
            String loot = command(p, "execute as @p at @s run loot spawn ~ ~ ~3 loot minecraft:blocks/dirt");
            check("mojang: loot table change -> data reloaded", "done".equals(loot) && lastCommandSaid.contains("2"), loot + ": " + lastCommandSaid);
            command(p, "execute as @p at @s run setblock ~2 ~ ~3 air");
            command(p, "kill @e[type=item]");
            Files.writeString(client, csrc.replace(chead, chead
                    + "\n\t\tnet.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper.registerKeyBinding(new net.minecraft.client.KeyMapping(\"key.mojtest.sf\", org.lwjgl.glfw.GLFW.GLFW_KEY_K, \"key.categories.misc\"));"
                    + "\n\t\tnet.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin.register(ctx -> dev.sulfurframe.mojtest.MojangMod.LOGGER.info(\"[SF-MODELS] mojang\"));"));
            int from = Files.readString(gameLog).length();
            String c1 = rerunOnce(p);
            sleep(8000);   // the client reload after the run
            String after = Files.readString(gameLog).substring(from);
            check("mojang: key binding and model plugin from onInitializeClient", c1.contains(".onInitializeClient again") && !c1.contains("error")
                    && after.contains("[SF-MODELS] mojang"), c1);
        } finally {
            Files.writeString(probe, original);
            Files.writeString(main, src);
            Files.writeString(client, csrc);
        }
        String back = rerunOnce(p);
        check("mojang: back to the original code, no restart", !back.contains("error") && p.hotswapper.lastStartupChanges.isEmpty(), back);
    }

    /**
     * A real multi-project mod (-Dsulfurframe.autotest.realmod=<a client entrypoint source in one of its subprojects>):
     * its onInitializeClient changes twice (a tick listener, then the same listener changed, plus a new item), runs again
     * each time in the game, and goes back. Yarn names.
     */
    private static void realModFlow(SulfurPanel p, Path entry) throws Exception {
        var t = p.selectedTarget();
        Path gameLog = SharedInstance.runDir(t).resolve("logs/latest.log");
        check("real mod: fast compile ready", p.hotswapper.awaitFastCompile(t, 300), "");
        onEdt(() -> p.setSwapOnSave(false));
        sleep(15000);   // the world is open and settled
        String src = Files.readString(entry);
        var m = java.util.regex.Pattern.compile("public void onInitializeClient\\(\\)\\s*\\{").matcher(src);
        if (!m.find()) { check("real mod: onInitializeClient found", false, entry.toString()); return; }
        String head = m.group();
        // counted ticks, not world time: a paused game (this mod's run folder pauses on lost focus) keeps the time still
        String listener = "\n\t\tint[] sfTicks = {0};"
                + "\n\t\tnet.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(c -> {"
                + " if (++sfTicks[0] % 40 == 0) org.slf4j.LoggerFactory.getLogger(\"sf-real\").info(\"[SF-REAL] TAG\"); });";
        String item = "\n\t\tnet.minecraft.registry.Registry.register(net.minecraft.registry.Registries.ITEM, net.minecraft.util.Identifier.of(\"sfreal\", \"sf_item\"),"
                + " new net.minecraft.item.Item(new net.minecraft.item.Item.Settings()));";
        try {
            Files.writeString(entry, src.replace(head, head + listener.replace("TAG", "a")));
            String r1 = rerunOnce(p);
            check("real mod: onInitializeClient ran again in the game", r1.contains(".onInitializeClient again") && !r1.contains("error")
                    && p.hotswapper.lastStartupChanges.isEmpty() && waitForLog(gameLog, "[SF-REAL] a", 20), r1);
            Files.writeString(entry, src.replace(head, head + listener.replace("TAG", "b") + item));
            String r2 = rerunOnce(p);
            int from = Files.readString(gameLog).length();
            sleep(6000);
            String after = Files.readString(gameLog).substring(from);
            check("real mod: changed listener replaced (only the new one runs)", after.contains("[SF-REAL] b") && !after.contains("[SF-REAL] a"), r2);
            check("real mod: new item registered in the running game", r2.contains("registered item sfreal:sf_item"), r2);
            String give = command(p, "give @p sfreal:sf_item");
            check("real mod: new item usable (give)", "done".equals(give), give + ": " + lastCommandSaid);
            command(p, "clear @p sfreal:sf_item");
        } finally {
            Files.writeString(entry, src);
        }
        String back = rerunOnce(p);
        int from = Files.readString(gameLog).length();
        sleep(5000);
        check("real mod: back to the original code, listener gone", !back.contains("error")
                && !Files.readString(gameLog).substring(from).contains("[SF-REAL]"), back);
    }

    /** Output and exit code of the installed `sf` script, run from the project folder like a coding agent would. */
    record Sf(int code, String out) {}

    static Sf sf(Path cwd, String... args) throws Exception {
        var cmd = new java.util.ArrayList<String>();
        if (System.getProperty("os.name").startsWith("Windows")) { cmd.add("cmd.exe"); cmd.add("/c"); cmd.add(Bridge.BIN.resolve("sf.cmd").toString()); }
        else { cmd.add("sh"); cmd.add(Bridge.BIN.resolve("sf").toString()); }
        cmd.addAll(java.util.List.of(args));
        var pb = new ProcessBuilder(cmd).directory(cwd.toFile()).redirectErrorStream(true);
        var proc = pb.start();
        String out = new String(proc.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        return new Sf(proc.waitFor(), out.strip());
    }

    /** POSIX `sf` from Git Bash too (agents on Windows often run a POSIX shell). */
    private static Sf sfPosix(Path cwd, String... args) throws Exception {
        Path sh = Path.of("C:\\Program Files\\Git\\usr\\bin\\sh.exe");
        if (!System.getProperty("os.name").startsWith("Windows") || !Files.exists(sh)) return null;
        var cmd = new java.util.ArrayList<>(java.util.List.of(sh.toString(), "-l", "-c", "cd \"$0\" && sh ~/.sulfurframe/bin/sf \"$@\"", cwd.toString().replace('\\', '/')));
        cmd.addAll(java.util.List.of(args));
        var proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(proc.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        return new Sf(proc.waitFor(), out.strip());
    }

    /**
     * The agent bridge as a coding agent uses it: `sf` from the project folder (status, cmd, look, stats, shot, log),
     * an edit on disk followed by `sf wait`, and `sf swap`.
     */
    private static void bridgeFlow(SulfurPanel p, Path probe) throws Exception {
        var t = p.selectedTarget();
        Path dir = t.dir();
        Path gameLog = t.dir().resolve("run/logs/latest.log");
        check("bridge: probe running", waitForLog(gameLog, "[SF-PROBE]", 120), "");
        var st = sf(dir, "status");
        check("sf status -> game running, world open", st.code == 0 && st.out.contains("game: running") && st.out.contains("world '"), st.out);
        var c = sf(dir, "cmd", "time", "set", "day");
        check("sf cmd time set day -> what the command said", c.code == 0 && c.out.contains("1000"), c.code + " " + c.out);   // any language
        var bad = sf(dir, "cmd", "notacommand");
        check("sf cmd with an unknown command -> exit 1 and the reason", bad.code == 1, bad.code + " " + bad.out);
        var look = sf(dir, "look");
        check("sf look -> what the crosshair is on", look.code == 0 && look.out.contains("kind="), look.out);
        var stats = sf(dir, "stats");
        check("sf stats -> fps", stats.code == 0 && stats.out.contains("fps"), stats.out);
        var shot = sf(dir, "shot");
        Path png = shot.code == 0 ? Path.of(shot.out.strip()) : null;
        check("sf shot -> a PNG of the game", png != null && Files.exists(png) && Files.size(png) > 1000
                && java.util.Arrays.equals(java.util.Arrays.copyOf(Files.readAllBytes(png), 4), new byte[]{(byte) 0x89, 'P', 'N', 'G'}), shot.code + " " + shot.out);
        var noPoint = sf(dir, "click", "here");
        check("sf click without a point -> exit 1, how to use it", noPoint.code == 1 && noPoint.out.startsWith("usage: sf click"), noPoint.code + " " + noPoint.out);
        var log = sf(dir, "log", "3");
        check("sf log 3 -> the game log's last 3 lines", log.code == 0 && log.out.lines().count() == 3, log.out);
        var fb = sf(dir, "feedback", "self-test: the bridge flow checks feedback");
        Path fbFile = fb.code == 0 && fb.out.startsWith("saved: ") ? Path.of(fb.out.substring(7).lines().findFirst().orElse("").strip()) : null;
        String fbText = fbFile != null && Files.exists(fbFile) ? Files.readString(fbFile) : "";
        check("sf feedback -> saved locally with the game's state", fbText.contains("self-test: the bridge flow") && fbText.contains("game: running")
                && fbText.contains("## Game log"), fb.code + " " + fb.out);
        String fbVersions = fbText.lines().filter(l -> l.startsWith("plugin ")).findFirst().orElse("");
        check("sf feedback -> names the IDE's version and build", fbVersions.matches(".*, IDE .+ \\(\\w+-\\d+\\.\\d+.*\\), runtime .*"), fbVersions);
        if (fbFile != null) Files.deleteIfExists(fbFile);
        // sf run (no IDE) starts the host from the class path this IDE wrote: IntelliJ's plugin class loader gives no
        // code source, which once left it unwritten (ClassNotFoundException: HeadlessHost)
        Path cpFile = Bridge.BIN.resolve("host.classpath.txt");
        String cpLine = Files.exists(cpFile) ? Files.readString(cpFile).strip() : "";
        var cpUrls = new ArrayList<java.net.URL>();
        boolean cpOk = !cpLine.isEmpty();
        for (String e : cpLine.isEmpty() ? new String[0] : cpLine.split(java.io.File.pathSeparator)) {
            Path ep = Path.of(e);
            cpOk &= Files.exists(ep);
            cpUrls.add(ep.toUri().toURL());
        }
        String hostLoad;
        try (var cl = new java.net.URLClassLoader(cpUrls.toArray(new java.net.URL[0]), ClassLoader.getPlatformClassLoader())) {
            Class.forName("dev.sulfurframe.idea.HeadlessHost", false, cl);
            for (String hc : Bridge.HOST_CLASSES) Class.forName(hc, false, cl);
            hostLoad = "ok";
        } catch (Throwable e) { hostLoad = e.toString(); }
        check("sf run class path written by the IDE -> HeadlessHost, Gson and ASM load from it", cpOk && "ok".equals(hostLoad), cpLine + " / " + hostLoad);
        if ("bridge".equals(System.getProperty("sulfurframe.autotest.only"))) {   // sf test from a terminal: one quick flow
            var tst = sf(dir, "test", "settings");
            check("sf test settings -> the runtime test ran on this game", tst.code == 0 && tst.out.contains("PASS ") && tst.out.endsWith("failures: 0"), tst.code + " " + tst.out);
            var unknown = sf(dir, "test", "nosuchtest");
            check("sf test with an unknown name -> exit 1, the list", unknown.code == 1 && unknown.out.contains("swap"), unknown.code + " " + unknown.out);
        }
        var posix = sfPosix(dir, "status");
        if (posix != null) check("sf (POSIX shell script) status", posix.code == 0 && posix.out.contains("game: running"), posix.code + " " + posix.out);
        // an edit on disk, as an agent makes it, then sf wait: the swap the source watcher starts, and its log
        String original = Files.readString(probe);
        boolean saved = p.swapOnSaveSelected();
        onEdt(() -> p.setSwapOnSave(true));
        try {
            sleep(1500);
            Files.writeString(probe, original.replace("return \"v1\";", "return \"vB\";").replace("return \"v3x\";", "return \"vB\";"));
            var w = sf(dir, "wait");
            check("edit on disk + sf wait -> the swap's result", w.code == 0 && w.out.startsWith("done") && w.out.contains("redefined")
                    && waitForLog(gameLog, "[SF-PROBE] vB", 15), w.code + " " + w.out);
            var none = sf(dir, "wait", "5");
            // a file an earlier step put back can reach the IDE seconds late (Linux without a native watcher) and its
            // reload lands in this window: that is real work, so sf wait reports it; ask once more on a quiet game
            if (!none.out.startsWith("nothing to wait for") && none.out.contains("resources:") && !none.out.contains("hotswap")) none = sf(dir, "wait", "5");
            check("sf wait with nothing to do -> says so", none.code == 0 && none.out.startsWith("nothing to wait for"), none.out);
            onEdt(() -> p.setSwapOnSave(false));
            sleep(1500);
            Files.writeString(probe, original.replace("return \"v1\";", "return \"vS\";").replace("return \"v3x\";", "return \"vS\";"));
            var s = sf(dir, "swap");
            check("sf swap -> compiled and swapped now", s.code == 0 && s.out.contains("redefined") && waitForLog(gameLog, "[SF-PROBE] vS", 15), s.code + " " + s.out);
        } finally {
            Files.writeString(probe, original);
            onEdt(() -> p.setSwapOnSave(saved));
            sleep(1500);
            swapRetry(p, t);
        }
    }

    private static String rerunOnce(SulfurPanel p) {
        sleep(1500);
        p.hotswapper.lastRegistration = java.util.List.of();
        onEdt(p::hotswapAsync);
        for (int i = 0; i < 80 && p.hotswapper.lastRegistration.isEmpty(); i++) sleep(250);
        return String.join(" | ", p.hotswapper.lastRegistration);
    }

    /** "[tag] tick N" numbers in the game log after {@code from}. */
    private static java.util.List<Integer> ticksLogged(Path gameLog, int from, String tag) throws Exception {
        var out = new java.util.ArrayList<Integer>();
        String log = Files.readString(gameLog);
        var m = java.util.regex.Pattern.compile("\\[" + tag + "] tick (\\d+)").matcher(log.substring(Math.min(from, log.length())));
        while (m.find()) out.add(Integer.parseInt(m.group(1)));
        return out;
    }

    /**
     * The mod's access widener widens a Minecraft field and the probe reads it directly: that compiles only with the
     * widened class (AwOverlay), and runs only because Fabric Loader applies the new widener at start. No Gradle.
     */
    private static void accessWidenerRestart(SulfurPanel p, Path probe, String world, Path gameLog) throws Exception {
        var t = p.selectedTarget();
        Path aw;
        try (var s = Files.list(t.dir().resolve("src/main/resources"))) {
            aw = s.filter(f -> Hotswapper.isWidener(f.getFileName().toString())).findFirst().orElse(null);
        }
        if (aw == null) return;
        String awOriginal = Files.readString(aw), probeOriginal = Files.readString(probe);
        String probeEdited = probeOriginal.replaceFirst("static String message\\(\\) \\{[^}]*}",
                "static String message() { return \"aw\" + (net.minecraft.client.MinecraftClient.currentFps >= 0 ? \"-ok\" : \"\"); }");
        if (probeEdited.equals(probeOriginal)) { check("access widener restart", false, "probe has no message()"); return; }
        onEdt(() -> p.setSwapOnSave(false));   // a hotswap of the probe alone cannot compile: the widener is not applied yet
        try {
            Files.writeString(aw, awOriginal.stripTrailing() + "\naccessible field net/minecraft/client/MinecraftClient currentFps I\n");
            Files.writeString(probe, probeEdited);
            int mark = p.logText().length();
            restartOnce(p, world, gameLog, "restart after access widener edited");
            String log = p.logText().substring(Math.min(mark, p.logText().length()));
            check("restart after access widener edited -> without Gradle, widened field used by the mod",
                    log.contains("started the game without Gradle") && log.contains("applied by Fabric Loader at start")
                            && waitForLog(gameLog, "[SF-PROBE] aw-ok", 30),
                    firstLine(log, "applied by Fabric Loader", "could not apply", "starting through Gradle", "started ")
                            + ", window after " + p.launcherWindowMillis() / 1000 + " s");
        } finally {
            Files.writeString(aw, awOriginal);
            Files.writeString(probe, probeOriginal);
            onEdt(() -> p.setSwapOnSave(true));
        }
    }

    private static void restartOnce(SulfurPanel p, String world, Path gameLog, String name) throws Exception {
        long before = p.embedder.gamePid();
        long t0 = System.currentTimeMillis();
        p.restart();
        var e = p.embedder;
        while (!(e.attached() && e.gamePid() != before && NativeWindows.parentOf(e.gameHwnd()) == e.canvasNativeHwnd())
                && System.currentTimeMillis() - t0 < 5 * 60_000) sleep(500);
        check(name + " -> new game embedded", e.attached() && e.gamePid() != before && !ProcessHandle.of(before).isPresent(),
                "old pid " + before + " (gone " + !ProcessHandle.of(before).isPresent() + "), new pid " + e.gamePid() + ", " + (System.currentTimeMillis() - t0) / 1000 + " s");
        if (world != null) {
            boolean in = waitForLog(gameLog, "logged in with entity id", 120);
            check(name + " -> back in the same world", world.equals(p.lastRestartWorld) && in,
                    "world '" + p.lastRestartWorld + "', " + (System.currentTimeMillis() - t0) / 1000 + " s from restart to world");
        }
    }

    /** The first panel log line containing one of the needles (for a check's detail). */
    private static String firstLine(String log, String... needles) {
        for (String l : log.split("\n")) for (String n : needles) if (l.contains(n)) return l.strip();
        return "(no such line)";
    }

    /**
     * -Dsulfurframe.autotest.hotswap=<source file>: a class whose message() returns "v1" and is logged every 100 client
     * ticks as "[SF-PROBE] v1". Changes it to v2 (Hotswap button path), v3 (save path: file change seen by the VFS),
     * then adds a method (must be reported as needing a restart).
     */
    /** The hotswap basics, then the bridge, then the 0.3.0 flows (the full self-test run). */
    private static void hotswapFlow(SulfurPanel p, Path src) throws Exception {
        hotswapFlow0(p, src);
        try { bridgeFlow(p, src); } catch (Exception ex) { check("bridge flow", false, ex.toString()); }
        Path gameLog = p.selectedTarget().dir().resolve("run/logs/latest.log");
        for (String f : RUNTIME_FLOWS) runtimeFlow(p, f, src, gameLog);
    }

    private static void hotswapFlow0(SulfurPanel p, Path src) throws Exception {
        var t = p.selectedTarget();
        Path gameLog = t.dir().resolve("run/logs/latest.log");
        check("probe running (v1 in game log)", waitForLog(gameLog, "[SF-PROBE] v1", 120), String.valueOf(gameLog));

        check("fast compile: class path read from Gradle", p.hotswapper.awaitFastCompile(t, 180), "cached under " + agentJarOf(p).getParent());

        String original = Files.readString(src);
        Files.writeString(src, original.replace("return \"v1\";", "return \"v2\";"));
        long t0 = System.currentTimeMillis();
        boolean ran = p.hotswapper.swap(t, p.embedder.gamePid(), agentJarOf(p));
        long ms = System.currentTimeMillis() - t0;
        check("hotswap: method body change applied", ran && redefinedAny(p.hotswapper.lastResult) && waitForLog(gameLog, "[SF-PROBE] v2", 15),
                "result " + p.hotswapper.lastResult + ", " + ms + " ms incl. compile (" + p.hotswapper.lastCompiler + ")");
        check("hotswap compiled with javac, not Gradle", p.hotswapper.lastCompiler.startsWith("javac") && ms < 8000,
                p.hotswapper.lastCompiler + ", " + ms + " ms");

        // save path: change on disk -> VFS refresh -> BulkFileListener -> debounce -> hotswap
        Files.writeString(src, original.replace("return \"v1\";", "return \"v3\";"));
        var vf = com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(src);
        if (vf != null) vf.refresh(true, false);   // async refresh: the VFS reports the change like a save
        check("hotswap on save (VFS change -> swap)", waitForLog(gameLog, "[SF-PROBE] v3", 60), "game log shows v3");

        // a change made outside the IDE (external editor, coding agent): written to disk with no VFS refresh, which the
        // IDE alone would only notice when its window is activated; the source folder watcher must pick it up
        sleep(1500);
        Files.writeString(src, original.replace("return \"v1\";", "return \"v3x\";"));
        check("hotswap on an outside edit (file watcher, no IDE refresh)", waitForLog(gameLog, "[SF-PROBE] v3x", 60), "game log shows v3x");
        onEdt(() -> p.setSwapOnSave(false));   // from here on only the test's own swaps: no race with save-triggered ones
        sleep(1500);

        // structural change: a new field + method. On JBR (enhanced redefinition) it applies and the new method runs;
        // on a standard JVM it is refused and reported as needing a restart.
        boolean enhanced = Jbr.find(t.profile().javaMajor()) != null;
        Files.writeString(src, original.replace("return \"v1\";", "return \"v4 \" + extra();")
                .replace("private SfHotswapProbe() {}", "private static int calls;\n\n    static String extra() { return \"extra\" + (++calls); }\n\n    private SfHotswapProbe() {}"));
        sleep(1500);   // let a save-triggered swap (from the VFS) finish first
        swapRetry(p, t);
        if (enhanced) {
            check("hotswap (JBR): added field + method applied and running", redefinedAny(p.hotswapper.lastResult)
                            && p.hotswapper.lastResult.stream().noneMatch(s -> s.startsWith("restart needed")) && waitForLog(gameLog, "[SF-PROBE] v4 extra", 20),
                    String.valueOf(p.hotswapper.lastResult));
            // and take them out again
            Files.writeString(src, original.replace("return \"v1\";", "return \"v5\";"));
            sleep(1500);
            swapRetry(p, t);
            check("hotswap (JBR): removed field + method applied", redefinedAny(p.hotswapper.lastResult)
                            && p.hotswapper.lastResult.stream().noneMatch(s -> s.startsWith("restart needed")) && waitForLog(gameLog, "[SF-PROBE] v5", 20),
                    String.valueOf(p.hotswapper.lastResult));
            // a new static field its initializer sets: the redefinition alone leaves it null (the probe would throw on
            // its next tick); the agent gives it the initializer's value
            Files.writeString(src, original.replace("return \"v1\";", "return \"v5s \" + SF_NEW.get(\"k\");")
                    .replace("private SfHotswapProbe() {}", "private static final java.util.Map<String, String> SF_NEW = new java.util.HashMap<>(java.util.Map.of(\"k\", \"filled\"));\n\n    private SfHotswapProbe() {}"));
            sleep(1500);
            swapRetry(p, t);
            check("new static field set by its initializer -> has its value in the running game, no restart", waitForLog(gameLog, "[SF-PROBE] v5s filled", 20)
                            && p.hotswapper.lastStartupChanges.isEmpty(),
                    p.hotswapper.lastResult + " " + p.hotswapper.lastRegistration);
            // a lambda object made before the swap, then the lambda removed from the code: the object still calls its
            // method (an open screen's draw callback crashed the game with NoSuchMethodError); the old method stays
            String hold = "private static java.util.function.Supplier<String> SF_HOLD;\n\n    private SfHotswapProbe() {}";
            Files.writeString(src, original.replace("return \"v1\";", "if (SF_HOLD == null) SF_HOLD = () -> \"held\"; return \"vL1 \" + SF_HOLD.get();")
                    .replace("private SfHotswapProbe() {}", hold));
            sleep(1500);
            swapRetry(p, t);
            boolean made = waitForLog(gameLog, "[SF-PROBE] vL1 held", 20);
            int mark = p.logText().length();
            Files.writeString(src, original.replace("return \"v1\";", "return \"vL2 \" + (SF_HOLD == null ? \"none\" : SF_HOLD.get());")
                    .replace("private SfHotswapProbe() {}", hold));
            sleep(1500);
            swapRetry(p, t);
            check("lambda removed while an object made from it lives -> its method kept, the object still runs, no restart",
                    made && waitForLog(gameLog, "[SF-PROBE] vL2 held", 20) && p.logText().substring(mark).contains("hotswap: kept [lambda$message$"),
                    p.hotswapper.lastResult + " made=" + made);
        } else {
            check("hotswap: added method -> restart needed (no JBR)", p.hotswapper.lastResult.stream().anyMatch(s -> s.startsWith("restart needed")),
                    String.valueOf(p.hotswapper.lastResult));
        }

        // warm compile in the IDE: the whole swap (compile + attach + redefine) well under the old 2.4 s
        Files.writeString(src, original.replace("return \"v1\";", "return \"v6\";"));
        sleep(1500);
        long t1 = System.currentTimeMillis();
        swapRetry(p, t);
        long ms6 = System.currentTimeMillis() - t1;
        check("hotswap compiled in the IDE (warm), whole swap fast", "javac in the IDE".equals(p.hotswapper.lastCompiler) && ms6 < 2500
                        && waitForLog(gameLog, "[SF-PROBE] v6", 20), p.hotswapper.lastCompiler + ", " + ms6 + " ms");
        // shown on the game's next tick: with the frame rate capped while the editor has focus that can take a while
        check("in-game message after a swap", waitForLog(gameLog, "in-game message shown: Hotswap", 30), "agent log line");
        Files.writeString(src, original);

        // a compile-time constant: javac copied it into the probe, which fast compile did not touch; its users must be
        // recompiled too or the game keeps printing the old value
        Path konst = src.getParent().resolve("SfProbeConst.java");
        if (Files.exists(konst) && waitForLog(gameLog, " k1", 20)) {
            String k = Files.readString(konst);
            Files.writeString(konst, k.replace("\"k1\"", "\"k2\""));
            sleep(1500);
            swapRetry(p, t);
            check("constant change reaches the classes that copied it", waitForLog(gameLog, " k2", 20)
                    && p.logText().contains("constant changed in SfProbeConst"), String.valueOf(p.hotswapper.lastResult));
            Files.writeString(konst, k);
            sleep(1500);
            swapRetry(p, t);
        }

        // a Gradle build rewrites every class file with the same bytes: nothing may be sent (751 classes crashed a game)
        try (var w = Files.walk(t.dir().resolve("build/classes"))) {
            var now = java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis());
            for (Path c : w.filter(f -> f.toString().endsWith(".class")).toList()) Files.setLastModifiedTime(c, now);
        }
        swapRetry(p, t);
        check("rebuilt class files with the same bytes are not sent", p.hotswapper.lastResult.contains("redefined 0"),
                String.valueOf(p.hotswapper.lastResult));

        // a mixin: Mixin's own hotswap agent (put on the game JVM by Run client) re-applies it to its target
        Path mixin = src.getParent().resolve("mixin/SfMixinProbe.java");
        if (Files.exists(mixin) && waitForLog(gameLog, "[SF-MIXIN] m1", 30)) {
            String m = Files.readString(mixin);
            Files.writeString(mixin, m.replace("\"m1\"", "\"m2\""));
            sleep(1500);
            swapRetry(p, t);
            check("hotswap: mixin change re-applied to its target", waitForLog(gameLog, "Redefining mixin", 10) && waitForLog(gameLog, "[SF-MIXIN] m2", 20),
                    String.valueOf(p.hotswapper.lastResult));
            Files.writeString(mixin, m);
        }

        // annotation processors: getTag() only exists if Lombok ran during the fast compile
        Path lombok = src.getParent().resolve("SfLombokProbe.java");
        if (Files.exists(lombok) && waitForLog(gameLog, "[SF-LOMBOK] L1", 30)) {
            String l = Files.readString(lombok);
            Files.writeString(lombok, l.replace("\"L1\"", "\"L2\""));
            sleep(1500);
            swapRetry(p, t);
            check("hotswap with an annotation processor (Lombok)", p.hotswapper.lastCompiler.startsWith("javac") && waitForLog(gameLog, "[SF-LOMBOK] L2", 20),
                    p.hotswapper.lastCompiler + ", " + p.hotswapper.lastResult);
            Files.writeString(lombok, l);
        }

        // Kotlin: the build's own Kotlin compiler, run in the IDE (not Gradle)
        Path kt = t.dir().resolve("src/main/kotlin").resolve(probeClassOf(src).replaceFirst("\\.[^.]+$", "").replace('.', '/')).resolve("SfKotlinProbe.kt");
        if (Files.exists(kt) && waitForLog(gameLog, "[SF-KOTLIN] k1", 30)) {
            String k = Files.readString(kt);
            Files.writeString(kt, k.replace("\"k1\"", "\"k2\""));
            sleep(1500);
            long k0 = System.currentTimeMillis();
            swapRetry(p, t);
            long kms = System.currentTimeMillis() - k0;
            check("hotswap of a Kotlin file, compiled by the warm Kotlin server", p.hotswapper.lastCompiler.contains("kotlinc server") && kms < 4000
                            && waitForLog(gameLog, "[SF-KOTLIN] k2", 20), p.hotswapper.lastCompiler + ", " + kms + " ms, " + p.hotswapper.lastResult);
            Files.writeString(kt, k);
        }

        // resources: copy into the dev resource dir + client reload (F3+T); translations alone: the language only
        Path lang = langFileOf(t.dir());
        if (lang != null) {
            String l = Files.readString(lang);
            String key = "sf.autotest.lang", value = "SF lang " + System.currentTimeMillis() % 100000;
            int brace = l.indexOf('{');
            boolean empty = l.substring(brace + 1).strip().startsWith("}");
            Files.writeString(lang, l.substring(0, brace + 1) + "\n  \"" + key + "\": \"" + value + "\"" + (empty ? "" : ",") + l.substring(brace + 1));
            int mark = p.logText().length();
            boolean ok = p.hotswapper.reloadResources(t, p.embedder.gamePid(), agentJarOf(p), java.util.List.of(lang));
            boolean reloaded = ok && p.hotswapper.lastResources.startsWith("lang") && waitForLog(gameLog, "resources: language reloaded", 15);
            sleep(500);
            command(p, "tellraw @a {\"translate\":\"" + key + "\"}");
            check("translation file changed -> language reloaded alone, the new key shows in the running game, copied file logged",
                    reloaded && waitForLog(gameLog, "[CHAT] " + value, 10) && p.logText().substring(mark).contains("lang/" + lang.getFileName()),
                    p.hotswapper.lastResources);
            // any other asset with it: the client's full reload
            Path probe = lang.getParent().getParent().resolve("sf-reload-probe.txt");
            Files.writeString(probe, "probe\n");
            Files.writeString(lang, l);
            boolean full = p.hotswapper.reloadResources(t, p.embedder.gamePid(), agentJarOf(p), java.util.List.of(lang, probe));
            check("resource change -> client reload", full && p.hotswapper.lastResources.startsWith("assets")
                            && waitForLog(gameLog, "resources: client reload started", 15), p.hotswapper.lastResources);
            Files.deleteIfExists(probe);
            p.hotswapper.reloadResources(t, p.embedder.gamePid(), agentJarOf(p), java.util.List.of(probe));
        }
    }

    /** The 0.3.0 flows after the hotswap basics, in order; hierarchy last (going back to Object needs a restart). */
    static final List<String> RUNTIME_FLOWS = List.of("enum", "block", "settings", "mixin", "aw", "mixinchange", "hierarchy");

    private static void runtimeFlow(SulfurPanel p, String name, Path src, Path gameLog) throws Exception {
        switch (name) {
            case "enum" -> enumFlow(p, src, gameLog);
            case "block" -> newBlockFlow(p, src, gameLog);
            case "settings" -> settingsFlow(p, src);
            case "mixin" -> mixinFlow(p, src, gameLog);
            case "aw" -> awLiveFlow(p, src, gameLog);
            case "mixinchange" -> mixinChangeFlow(p, src, gameLog);
            case "hierarchy" -> hierarchyFlow(p, src, gameLog);
            default -> throw new IllegalArgumentException(name);
        }
    }

    /** Flows `sf test` can run on the game that is running; "quick" is the default (no restart, safe to repeat). */
    static final java.util.Map<String, String> SF_TESTS = new java.util.LinkedHashMap<>();
    static {
        SF_TESTS.put("swap", "method bodies, new members, on save, outside edits, constants, mixin body, resources");
        SF_TESTS.put("bridge", "the sf commands themselves");
        SF_TESTS.put("init", "onInitialize run again: listeners replaced, commands");
        SF_TESTS.put("settings", "settings of existing blocks and items");
        SF_TESTS.put("mixinchange", "an existing mixin's body changed; a new @Unique field asks for a restart");
        SF_TESTS.put("worlddata", "world data change -> the world is opened again");
        SF_TESTS.put("enum", "a new enum constant (first run per game)");
        SF_TESTS.put("block", "a new block and item registered (first run per game)");
        SF_TESTS.put("registries", "other registries, loot tables, model plugins (first run per game)");
        SF_TESTS.put("mixin", "a new mixin added (first run per game)");
        SF_TESTS.put("aw", "access widener entry added and taken out");
        SF_TESTS.put("hierarchy", "hierarchy changes (ends with a restart)");
        SF_TESTS.put("restart", "fabric.mod.json change, restart into the same world");
    }
    static final List<String> SF_QUICK = List.of("swap", "settings", "mixinchange", "init", "bridge");

    /**
     * SulfurFrame's runtime tests on the game running now (agent bridge: `sf test`). Only in a copy of the demo mod
     * (the tests edit its sources and put them back). Returns the PASS / FAIL lines and the failure count.
     */
    static synchronized String runOnRunningGame(SulfurPanel p, List<String> names) throws Exception {
        var t = p.selectedTarget();
        Path probe = t == null ? null : t.dir().resolve("src/main/java/dev/sulfurframe/showcase/SfHotswapProbe.java");
        if (probe == null || !Files.exists(probe))
            throw new Bridge.Failure("sf test runs SulfurFrame's own runtime tests and needs its demo mod (a copy of demo/showcase-mod,"
                    + " demo/tools/test-copy.sh); for your mod use sf swap / wait / cmd / shot");
        for (String n : names) if (!SF_TESTS.containsKey(n)) throw new Bridge.Failure("unknown test '" + n + "'; tests: " + String.join(", ", SF_TESTS.keySet()));
        var savedLines = new ArrayList<>(lines);   // a self-test run in this IDE keeps its own results
        int savedFailures = failures;
        lines.clear();
        failures = 0;
        boolean swapOnSave = p.swapOnSaveSelected();
        Path gameLog = t.dir().resolve("run/logs/latest.log");
        Path main = modInitializerNextTo(probe);
        onEdt(() -> p.setSwapOnSave(true));   // the swap flow saves files and expects them swapped
        try {
            for (String n : names) {
                lines.add("== " + n);
                try {
                    switch (n) {
                        case "swap" -> hotswapFlow0(p, probe);
                        case "bridge" -> bridgeFlow(p, probe);
                        case "init" -> { if (main != null) entryRerunFlow(p, main, gameLog); }
                        case "worlddata" -> worldDataFlow(p, gameLog);
                        case "registries" -> { if (main != null) registriesFlow(p, main, gameLog); }
                        case "restart" -> restartFlow(p, probe, p.openWorld());
                        default -> runtimeFlow(p, n, probe, gameLog);
                    }
                } catch (Exception ex) { check(n + " flow", false, ex.toString()); }
            }
        } finally {
            onEdt(() -> p.setSwapOnSave(swapOnSave));
        }
        var out = new ArrayList<>(lines);
        out.add("failures: " + failures);
        lines.clear();
        lines.addAll(savedLines);
        failures = savedFailures;
        return String.join("\n", out);
    }

    /**
     * The settings of a block and an item that are already registered change (TILE's strength, SULFUR_CUBE's stack size):
     * the existing objects take them (SettingsTransfer), read back from the game; reverting takes them back.
     */
    private static void settingsFlow(SulfurPanel p, Path probe) throws Exception {
        var t = p.selectedTarget();
        Path blocks = probe.getParent().resolve("ShowcaseBlocks.java"), items = probe.getParent().resolve("ShowcaseItems.java");
        if (!Files.exists(blocks) || !Files.exists(items) || Jbr.find(t.profile().javaMajor()) == null) return;
        String b = Files.readString(blocks), i = Files.readString(items);
        if (!b.contains("strength(1.0f)") || !i.contains("new Item(new Item.Settings())")) { check("settings changed", false, "demo changed shape"); return; }
        try {
            Files.writeString(blocks, b.replace("strength(1.0f)", "strength(5.0f)"));
            Files.writeString(items, i.replace("new Item(new Item.Settings())", "new Item(new Item.Settings().maxCount(16))"));
            p.hotswapper.lastRegistration = java.util.List.of();
            sleep(1500);
            swapRetry(p, t);
            String reg = String.join(" | ", p.hotswapper.lastRegistration);
            check("block settings changed -> the registered block takes them (hardness read back)", reg.contains("settings changed: block showcase:tile")
                    && reg.contains("hardness 1.0 -> 5.0"), reg);
            check("item settings changed -> the registered item takes them (components)", reg.contains("settings changed: item showcase:sulfur_cube")
                    && reg.contains("components"), reg);
            check("an unchanged block reports no change (nothing copied over wrongly)", !reg.contains("settings changed: block showcase:probe_block"), reg);
        } finally {
            Files.writeString(blocks, b);
            Files.writeString(items, i);
        }
        p.hotswapper.lastRegistration = java.util.List.of();
        sleep(1500);
        swapRetry(p, t);
        String back = String.join(" | ", p.hotswapper.lastRegistration);
        check("settings reverted -> the old values back", back.contains("hardness 5.0 -> 1.0"), back);
    }

    /**
     * An existing mixin changes: its injected body (Mixin's hotswap agent applies it to the target at once), then a new
     * @Unique field (Mixin may refuse such a change: then a restart, never a crash).
     */
    private static void mixinChangeFlow(SulfurPanel p, Path probe, Path gameLog) throws Exception {
        var t = p.selectedTarget();
        Path fog = probe.getParent().resolve("client/mixin/FogMixin.java");
        if (!Files.exists(fog)) return;
        String original = Files.readString(fog), anchor = "Vec3d sky = world.getSkyColor(camera.getPos(), tickDelta);";
        if (!original.contains(anchor)) { check("mixin change", false, "FogMixin changed shape"); return; }
        String logger = probeClassOf(probe).replaceFirst("\\.[^.]+$", "") + ".Showcase.LOGGER";
        if (Jbr.find(t.profile().javaMajor()) == null) {   // no JBR: a changed mixin is a restart, never a silent no-op
            try {
                Files.writeString(fog, original.replace(anchor, "if (world.getTime() % 100 < 3) " + logger + ".info(\"[SF-FOG] m1 \" + world.getTime());\n        " + anchor));
                sleep(1500);
                swapRetry(p, t);
                check("mixin body changed, no JBR -> restart offered (not silently dropped)",
                        p.hotswapper.lastResult.stream().anyMatch(s -> s.startsWith("restart needed") && s.contains("FogMixin")), String.valueOf(p.hotswapper.lastResult));
            } finally {
                Files.writeString(fog, original);
                sleep(1500);
                swapRetry(p, t);
            }
            return;
        }
        try {
            Files.writeString(fog, original.replace(anchor, "if (world.getTime() % 100 < 3) " + logger + ".info(\"[SF-FOG] m1 \" + world.getTime());\n        " + anchor));
            sleep(1500);
            swapRetry(p, t);
            check("mixin body changed -> applied to its target at once", waitForLog(gameLog, "[SF-FOG] m1", 15)
                    && p.hotswapper.lastResult.stream().noneMatch(s -> s.startsWith("restart needed")), String.valueOf(p.hotswapper.lastResult));
            long pid = p.embedder.gamePid();
            Files.writeString(fog, original.replace("public class FogMixin {", "public class FogMixin {\n    @org.spongepowered.asm.mixin.Unique private static int sf$calls;")
                    .replace(anchor, "if (++sf$calls % 300 == 0) " + logger + ".info(\"[SF-FOG] m2 \" + sf$calls);\n        " + anchor));
            sleep(1500);
            swapRetry(p, t);
            boolean applied = waitForLog(gameLog, "[SF-FOG] m2", 15);
            boolean restart = p.hotswapper.lastResult.stream().anyMatch(s -> s.startsWith("restart needed"));
            check("mixin with a new @Unique field -> applied or a restart offered, the game still running", (applied || restart)
                    && ProcessHandle.of(pid).isPresent() && p.embedder.attached(), (applied ? "applied " : "") + p.hotswapper.lastResult);
        } finally {
            Files.writeString(fog, original);
            sleep(1500);
            swapRetry(p, t);
        }
    }

    /**
     * An access widener entry is added while the game runs (Hotswapper.widenLive / AccessWiden): a private Minecraft field
     * becomes public in the running game and for compiling, and the probe reads it after a hotswap; no restart.
     */
    private static void awLiveFlow(SulfurPanel p, Path probe, Path gameLog) throws Exception {
        var t = p.selectedTarget();
        Path aw;
        try (var s = Files.list(t.dir().resolve("src/main/resources"))) { aw = s.filter(f -> Hotswapper.isWidener(f.getFileName().toString())).findFirst().orElse(null); }
        if (aw == null || Jbr.find(t.profile().javaMajor()) == null) return;
        String awOriginal = Files.readString(aw), original = Files.readString(probe);
        try {
            Files.writeString(aw, awOriginal.stripTrailing() + "\naccessible field net/minecraft/util/Util MAIN_WORKER_EXECUTOR Ljava/util/concurrent/ExecutorService;\n");
            String why = p.hotswapper.widenLive(t, p.embedder.gamePid(), agentJarOf(p), aw);
            check("access widener entry added -> widened in the running game, no restart", why == null
                    && p.hotswapper.lastWiden.contains("widened net.minecraft.util.Util"), why + " " + p.hotswapper.lastWiden);
            Files.writeString(probe, original.replaceFirst("static String message\\(\\) \\{[^}]*}",
                    java.util.regex.Matcher.quoteReplacement("static String message() { return \"w-\" + (net.minecraft.util.Util.MAIN_WORKER_EXECUTOR != null); }")));
            sleep(1500);
            swapRetry(p, t);
            check("  the mod reads the widened field after a hotswap", waitForLog(gameLog, "[SF-PROBE] w-true", 15), p.hotswapper.lastCompiler + " " + p.hotswapper.lastResult);
        } finally {
            Files.writeString(probe, original);   // the code that used it goes first
            sleep(1500);
            swapRetry(p, t);
            Files.writeString(aw, awOriginal);
        }
        // the entry was added during this run: taking it out narrows the class again, no restart
        String why = p.hotswapper.widenLive(t, p.embedder.gamePid(), agentJarOf(p), aw);
        for (int i = 0; i < 20 && !p.logText().contains("1 taken out"); i++) sleep(250);   // the log is appended on the EDT
        check("access widener entry taken out again -> narrowed in the running game, no restart", why == null
                && p.hotswapper.lastWiden.contains("widened net.minecraft.util.Util") && p.logText().contains("1 taken out"), why + " " + p.hotswapper.lastWiden);
    }

    /**
     * A new mixin class is added to showcase.mixins.json while the game runs (Hotswapper.addMixins / MixinAdd): it
     * targets the probe, which is already loaded, and changes what tag() returns; the probe's log line must show it.
     * Taking it out of mixins.json again goes into the running game too: the probe is transformed again without it.
     */
    private static void mixinFlow(SulfurPanel p, Path probe, Path gameLog) throws Exception {
        var t = p.selectedTarget();
        Path json = t.dir().resolve("src/main/resources/showcase.mixins.json");
        Path dir = probe.getParent().resolve("client/mixin");
        if (!Files.exists(json) || !Files.isDirectory(dir)) return;
        String original = Files.readString(json);
        if (!original.contains("\"SkyMixin\"]")) { check("new mixin added", false, "showcase.mixins.json changed shape"); return; }
        Path mixin = dir.resolve("SfNewMixin.java");
        try {
            Files.writeString(mixin, """
                    package dev.sulfurframe.showcase.client.mixin;

                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

                    @Mixin(dev.sulfurframe.showcase.SfHotswapProbe.class)
                    public class SfNewMixin {
                        @Inject(method = "tag", at = @At("RETURN"), cancellable = true)
                        private static void sf$tag(CallbackInfoReturnable<String> cir) { cir.setReturnValue(cir.getReturnValue() + "-mixin"); }
                    }
                    """);
            Files.writeString(json, original.replace("\"SkyMixin\"]", "\"SkyMixin\", \"SfNewMixin\"]"));
            sleep(1500);
            String why = p.hotswapper.addMixins(t, p.embedder.gamePid(), agentJarOf(p), json);
            if (Jbr.find(t.profile().javaMajor()) == null) {   // a plain JVM takes no new members: a restart, said as such
                check("new mixin added without the JetBrains Runtime -> restart needed, nothing half applied",
                        why != null && why.contains("JetBrains Runtime"), why);
                return;
            }
            check("new mixin added to mixins.json -> applied to its loaded target, no restart",
                    why == null && p.hotswapper.lastMixins.contains("applied to " + probeClassOf(probe)) && waitForLog(gameLog, "-mixin", 15),
                    why + " " + p.hotswapper.lastMixins);
            if (why == null) {
                Files.writeString(json, original);
                sleep(1500);
                why = p.hotswapper.addMixins(t, p.embedder.gamePid(), agentJarOf(p), json);
                check("mixin taken out of mixins.json again -> its target transformed without it, no restart",
                        why == null && p.hotswapper.lastMixins.contains("removed dev.sulfurframe.showcase.client.mixin.SfNewMixin")
                                && p.hotswapper.lastMixins.contains("applied to " + probeClassOf(probe)),
                        why + " " + p.hotswapper.lastMixins);
            }
        } finally {
            Files.writeString(json, original);
            Files.deleteIfExists(mixin);
        }
    }

    /**
     * A constant is added to an enum (SfProbeKind) while the game runs, with the case for it in the probe's switch:
     * values(), valueOf, the switch (javac's table, filled once) and EnumSet must all see it, without a restart.
     */
    private static void enumFlow(SulfurPanel p, Path probe, Path gameLog) throws Exception {
        var t = p.selectedTarget();
        Path kindFile = probe.getParent().resolve("SfProbeKind.java");
        if (!Files.exists(kindFile) || Jbr.find(t.profile().javaMajor()) == null) return;
        String kind = Files.readString(kindFile), original = Files.readString(probe);
        if (!kind.contains("    BETA,") || !original.contains("case BETA -> \"b\";")) { check("enum constant added", false, "demo changed shape"); return; }
        String report = "static String message() { return \"e-\" + SfProbeKind.values().length + \"-\" + kind(SfProbeKind.valueOf(\"GAMMA\"))"
                + " + \"-\" + java.util.EnumSet.allOf(SfProbeKind.class).size(); }";
        try {
            Files.writeString(kindFile, kind.replace("    BETA,", "    BETA,\n    GAMMA,"));
            Files.writeString(probe, original.replaceFirst("static String message\\(\\) \\{[^}]*}", java.util.regex.Matcher.quoteReplacement(report))
                    .replace("case BETA -> \"b\";", "case BETA -> \"b\";\n            case GAMMA -> \"g\";"));
            sleep(1500);
            p.hotswapper.lastRegistration = java.util.List.of();
            swapRetry(p, t);
            var reg = p.hotswapper.lastRegistration;
            check("enum constant added -> values, valueOf, switch and EnumSet see it, no restart",
                    reg.stream().anyMatch(s -> s.contains("SfProbeKind (enum: new GAMMA)")) && waitForLog(gameLog, "[SF-PROBE] e-3-g-3 ", 15)
                            && p.hotswapper.lastStartupChanges.isEmpty(), reg + " " + p.hotswapper.lastResult);
        } finally {
            Files.writeString(kindFile, kind);
            Files.writeString(probe, original);
            sleep(1500);
            swapRetry(p, t);   // GAMMA removed again: that one asks for a restart (the constant object is still out there)
        }
    }

    /**
     * The probe gets an interface, then a superclass, while the game runs (JetBrains Runtime's enhanced redefinition):
     * each must apply without a restart and show in the game (the probe reports what it is assignable to).
     */
    private static void hierarchyFlow(SulfurPanel p, Path probe, Path gameLog) throws Exception {
        var t = p.selectedTarget();
        Path base = probe.getParent().resolve("SfProbeBase.java");
        if (!Files.exists(base) || Jbr.find(t.profile().javaMajor()) == null) return;
        String original = Files.readString(probe);
        String decl = "public final class SfHotswapProbe {";
        if (!original.contains(decl) || !original.contains("static String message() {")) { check("hierarchy change", false, "probe changed shape"); return; }
        String report = "static String message() { return \"h\" + (SfProbeFace.class.isAssignableFrom(SfHotswapProbe.class) ? \"-iface\" : \"\")"
                + " + (SfProbeBase.class.isAssignableFrom(SfHotswapProbe.class) ? \"-super\" : \"\"); }";
        String body = original.replaceFirst("static String message\\(\\) \\{[^}]*}", java.util.regex.Matcher.quoteReplacement(report));
        try {
            // a project interface: a JDK one (Supplier) made JBR null unrelated Supplier fields in Minecraft, and the game crashed
            Files.writeString(probe, body.replace(decl, "public final class SfHotswapProbe implements SfProbeFace {"));
            sleep(1500);
            swapRetry(p, t);
            check("hierarchy (JBR): interface added, applied without restart", redefinedAny(p.hotswapper.lastResult)
                    && p.hotswapper.lastResult.stream().noneMatch(s -> s.startsWith("restart needed")) && waitForLog(gameLog, "[SF-PROBE] h-iface ", 15),
                    String.valueOf(p.hotswapper.lastResult));
            Files.writeString(probe, body.replace(decl, "public final class SfHotswapProbe extends SfProbeBase {"));
            sleep(1500);
            swapRetry(p, t);
            check("hierarchy (JBR): superclass changed, interface removed, applied without restart", redefinedAny(p.hotswapper.lastResult)
                    && p.hotswapper.lastResult.stream().noneMatch(s -> s.startsWith("restart needed")) && waitForLog(gameLog, "[SF-PROBE] h-super ", 15),
                    String.valueOf(p.hotswapper.lastResult));
            // a JDK interface: held back (restart needed) instead of crashing the game
            Files.writeString(probe, body.replace(decl, "public final class SfHotswapProbe extends SfProbeBase implements java.util.function.Supplier<String> {"
                    + "\n    public String get() { return \"s\"; }"));
            sleep(1500);
            swapRetry(p, t);
            long pid = p.embedder.gamePid();
            sleep(3000);
            check("hierarchy: a JDK interface added -> not swapped, restart needed, game still running",
                    p.hotswapper.lastResult.stream().anyMatch(s -> s.startsWith("restart needed") && s.contains("java.util.function.Supplier"))
                            && ProcessHandle.of(pid).isPresent() && p.embedder.attached(), String.valueOf(p.hotswapper.lastResult));
        } finally {
            Files.writeString(probe, original);
            sleep(1500);
            swapRetry(p, t);
        }
        // back to Object: JBR refuses that direction; it must come back as a restart, the game still running
        check("hierarchy: superclass back to Object -> restart needed (JBR refuses), game still running",
                p.hotswapper.lastResult.stream().anyMatch(s -> s.startsWith("restart needed") && s.contains("superclass or interfaces changed"))
                        && p.embedder.attached(), String.valueOf(p.hotswapper.lastResult));
    }

    /**
     * A new block in the running game (RuntimeRegister): the block class gets a new field and two register lines, and
     * after the hotswap the block exists on the server (setblock, give) without a restart. Needs JBR (a new field).
     */
    private static void newBlockFlow(SulfurPanel p, Path probe, Path gameLog) throws Exception {
        Path blocks = probe.getParent().resolve("ShowcaseBlocks.java");
        if (!Files.exists(blocks) || p.embedder.gamePid() <= 0 || Jbr.find(p.selectedTarget().profile().javaMajor()) == null) return;
        var t = p.selectedTarget();
        String original = Files.readString(blocks);
        String anchor = "Registry.register(Registries.ITEM, probe, new BlockItem(PROBE, new Item.Settings()));";
        String fieldAnchor = "public static final Block PROBE = new Block(AbstractBlock.Settings.create());";
        if (!original.contains(anchor) || !original.contains(fieldAnchor)) { check("new block registered in the running game", false, "ShowcaseBlocks changed shape"); return; }
        Path res = t.dir().resolve("src/main/resources/assets/showcase");
        Path state = res.resolve("blockstates/sf_runtime.json"), item = res.resolve("models/item/sf_runtime.json");
        try {
            Files.writeString(state, "{\"variants\": {\"\": {\"model\": \"showcase:block/tile\"}}}\n");
            Files.writeString(item, "{\"parent\": \"showcase:block/tile\"}\n");
            p.hotswapper.reloadResources(t, p.embedder.gamePid(), agentJarOf(p), java.util.List.of(state, item));
            p.hotswapper.lastRegistration = java.util.List.of();
            int mark = p.logText().length();   // a save-triggered swap may get there first: both count
            Files.writeString(blocks, original
                    .replace(fieldAnchor, fieldAnchor + "\n    public static final Block SF_RUNTIME = new Block(AbstractBlock.Settings.create().strength(1.0f));")
                    .replace(anchor, anchor + "\n        Identifier runtime = Identifier.of(Showcase.ID, \"sf_runtime\");"
                            + "\n        Registry.register(Registries.BLOCK, runtime, SF_RUNTIME);"
                            + "\n        Registry.register(Registries.ITEM, runtime, new BlockItem(SF_RUNTIME, new Item.Settings()));"));
            sleep(1500);
            swapRetry(p, t);
            String log = p.logText().substring(Math.min(mark, p.logText().length()));
            var reg = p.hotswapper.lastRegistration;
            boolean registered = reg.stream().anyMatch(s -> s.startsWith("registered") && s.contains("block showcase:sf_runtime"))
                    && reg.stream().anyMatch(s -> s.startsWith("registered") && s.contains("item showcase:sf_runtime"));
            check("new block registered in the running game, no restart offered", registered && p.hotswapper.lastStartupChanges.isEmpty()
                    && !log.contains("restart needed"), firstLine(log, "registration", "restart needed") + " " + reg);
            Path snap = p.hotswapper.lastInitSnapshot;
            check("safety net: the world was snapshotted before the registration", snap != null && Files.exists(snap.resolve("level.dat"))
                    && snap.getFileName().toString().endsWith("-" + SulfurPanel.INIT_SNAPSHOT), String.valueOf(snap));
            String set = command(p, "execute as @p at @s run setblock ~2 ~ ~3 showcase:sf_runtime");
            String give = command(p, "give @p showcase:sf_runtime");
            check("new block usable on the server (setblock, give)", "done".equals(set) && "done".equals(give)
                    && waitForLog(gameLog, "Changed the block at", 10) && waitForLog(gameLog, "Gave 1 [", 10), set + ", " + give);
            command(p, "execute as @p at @s run setblock ~2 ~ ~3 air");
            command(p, "clear @p showcase:sf_runtime");
        } finally {
            Files.writeString(blocks, original);
            Files.deleteIfExists(state); Files.deleteIfExists(item);
        }
        // back to the old code: run again, nothing new, still no restart
        p.hotswapper.lastRegistration = java.util.List.of();
        sleep(1500);
        swapRetry(p, t);
        check("registration code reverted -> nothing new registered, no restart offered", p.hotswapper.lastStartupChanges.isEmpty()
                && !p.hotswapper.lastRegistration.isEmpty()
                && p.hotswapper.lastRegistration.stream().noneMatch(s -> s.startsWith("registered") || s.startsWith("error")), String.valueOf(p.hotswapper.lastRegistration));
    }

    /** Run a command on the integrated server; "done" or why not. */
    private static String command(SulfurPanel p, String cmd) throws Exception {
        long pid = p.embedder.gamePid();
        Path done = Path.of(System.getProperty("java.io.tmpdir"), "sulfurframe", "autotest-cmd-" + pid + ".txt");
        Files.deleteIfExists(done);
        Hotswapper.loadAgent(pid, agentJarOf(p), "cmd=" + WorldSnapshots.b64(cmd) + ",done=" + done);
        for (int i = 0; i < 100 && !Files.exists(done); i++) sleep(100);
        if (!Files.exists(done)) return "no answer";
        var lines = Files.readAllLines(done);
        lastCommandSaid = lines.size() > 1 ? lines.get(1) : "";
        return lines.isEmpty() ? "" : lines.get(0).strip();
    }

    /** What the last command() said (its feedback or error, plain text). */
    private static volatile String lastCommandSaid = "";

    /** The probe's fully qualified class name, from its package line and file name. */
    private static String probeClassOf(Path probe) {
        String name = probe.getFileName().toString().replaceFirst("\\.(java|kt)$", "");
        try {
            var m = java.util.regex.Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)").matcher(Files.readString(probe));
            if (m.find()) return m.group(1) + "." + name;
        } catch (Exception ignored) { }
        return name;
    }

    /** The mod's ModInitializer source in the probe's folder (its onInitialize is the startup code the test edits). */
    private static Path modInitializerNextTo(Path probe) {
        try (var s = Files.list(probe.getParent())) {
            for (Path f : s.filter(f -> f.toString().endsWith(".java")).sorted().toList())
                if (Files.readString(f).contains("implements ModInitializer")) return f;
        } catch (Exception ignored) { }
        return null;
    }

    /** A translation file of the mod (any assets/<id>/lang/*.json), the resource the reload test touches. */
    private static Path langFileOf(Path projectDir) {
        Path assets = projectDir.resolve("src/main/resources/assets");
        if (!Files.isDirectory(assets)) return null;
        try (var w = Files.walk(assets, 3)) {
            return w.filter(f -> f.getParent() != null && f.getParent().getFileName().toString().equals("lang") && f.toString().endsWith(".json"))
                    .sorted().findFirst().orElse(null);
        } catch (Exception e) { return null; }
    }

    /** Wait until a game other than {@code before} is embedded and its log says it joined a world. */
    private static boolean waitForNewGame(SulfurPanel p, long before, Path gameLog, int seconds) {
        long t0 = System.currentTimeMillis();
        var e = p.embedder;
        while (System.currentTimeMillis() - t0 < seconds * 1000L) {
            if (e.attached() && e.gamePid() != before && NativeWindows.parentOf(e.gameHwnd()) == e.canvasNativeHwnd()) break;
            sleep(500);
        }
        if (!(e.attached() && e.gamePid() != before)) return false;
        for (int i = 0; i < seconds * 2; i++) {   // the new game writes a fresh latest.log
            try { if (Files.exists(gameLog) && Files.readString(gameLog).contains("logged in with entity id")) return true; } catch (Exception ignored) { }
            sleep(500);
        }
        return false;
    }

    /**
     * Shared instance, problems/translations, snapshot + restore, temporary world, crash handling.
     * Runs with -Dsulfurframe.autotest.worlds=true and -Dsulfurframe.home=<scratch dir> (keeps test worlds out of ~).
     */
    private static void worldsFlow(SulfurPanel p, Path probe) throws Exception {
        var t = p.selectedTarget();
        Path run = SharedInstance.runDir(t), gameLog = run.resolve("logs/latest.log");
        String mc = t.profile().minecraftVersion();
        // shared instance (enabled before Run client by runClientFlow)
        Path shared = SharedInstance.forVersion(mc).resolve("saves");
        check("shared instance: run/saves linked into " + SharedInstance.root(), SharedInstance.linksTo(run.resolve("saves"), shared)
                && Files.isDirectory(shared.resolve(testWorld())), shared.toString());

        // problems the game reported (the lucid mod has a block without models) and translations
        var g = p.gameLogPanel;
        for (int i = 0; i < 20 && g.problemCount() == 0; i++) sleep(500);
        check("problems: missing model reported by the game", g.problemList().stream().anyMatch(x -> x.kind().contains("model")), String.valueOf(g.problemList()));
        int missing = g.missingTranslations().size();
        int added = g.addMissingTranslations();
        check("translations: missing en_us keys found and added", missing > 0 && added == missing && g.missingTranslations().isEmpty(),
                missing + " missing, " + added + " added");

        // snapshot, then restore it (quick restart in between)
        p.snapshot(null);
        Path snap = p.lastSnapshot;
        check("snapshot of the open world (written out first)", snap != null && Files.exists(snap.resolve("level.dat")) && !p.logText().contains("world not written out first"), String.valueOf(snap));
        long before = p.embedder.gamePid();
        if (snap != null) {
            p.restoreSnapshot(testWorld(), snap);
            boolean back = waitForNewGame(p, before, gameLog, 300);
            boolean kept = WorldSnapshots.list(mc, testWorld()).stream().anyMatch(s -> s.getFileName().toString().endsWith("before-restore"));
            check("restore: game restarted into the restored world, replaced world kept as a snapshot", back && kept, "back " + back + ", kept " + kept);
        }

        // temporary world: in, then out again; it must be gone afterwards
        before = p.embedder.gamePid();
        p.testWorld(true);
        String temp = p.lastTestWorld;
        boolean inTemp = temp != null && waitForNewGame(p, before, gameLog, 300);
        check("temporary test world created and joined", inTemp, String.valueOf(temp));
        before = p.embedder.gamePid();
        p.restart(testWorld(), null);
        boolean out = waitForNewGame(p, before, gameLog, 300);
        Path tempDir = shared.resolve(String.valueOf(temp));
        for (int i = 0; i < 20 && Files.exists(tempDir); i++) sleep(500);
        check("temporary world removed after its game exited", out && !Files.exists(tempDir), tempDir + " exists " + Files.exists(tempDir));

        // what the player looks at (block or entity, or nothing in reach)
        boolean looked = p.inspect();
        var look = p.lastLook;
        check("inspect: the game says what the player looks at", looked && look.containsKey("kind") && !look.containsKey("error"), String.valueOf(look));

        // mouse look while embedded: the grab made after the focusing click must reach GLFW (agent GlfwCursorFix)
        mouseLookCheck(p, gameLog);

        // datagen: a generated file is missing -> Datagen brings it back and the running game reloads it
        Path gen = t.dir().resolve("src/main/generated/data/c/tags/item/ingots.json");
        if (Files.exists(gen)) {
            Files.delete(gen);
            p.hotswapper.lastResources = "";
            p.lastDatagen = null;
            p.datagenAsync();
            for (int i = 0; i < 400 && p.lastDatagen == null; i++) sleep(500);
            for (int i = 0; i < 20 && p.hotswapper.lastResources.isEmpty(); i++) sleep(500);
            var r = p.lastDatagen;
            check("datagen: task run, regenerated file found, game reloaded it", r != null && r.ok() && r.added() == 1 && Files.exists(gen)
                    && p.hotswapper.lastResources.startsWith("data"), (r == null ? "no result" : r.changed() + " in " + r.ms() + " ms") + ", reload " + p.hotswapper.lastResources);
        }

        // debugger attached by Run client (-Dsulfurframe.autotest.debug=true turns the checkbox on before launching)
        if (Boolean.getBoolean("sulfurframe.autotest.debug") && project != null) {
            var sessions = com.intellij.xdebugger.XDebuggerManager.getInstance(project).getDebugSessions();
            boolean attached = java.util.Arrays.stream(sessions).anyMatch(s -> s.getSessionName().equals(DebugAttach.NAME));
            check("debugger attached to the game", attached, sessions.length + " debug session(s)");
        }

        // crash: a tick handler that throws -> notification with the cause and our own frame
        String src = Files.readString(probe);
        Files.writeString(probe, src.replace("return \"v1\";", "if (ticks > 0) throw new IllegalStateException(\"SulfurFrame crash test\");\n        return \"v1\";"));
        sleep(1500);
        swapRetry(p, t);
        for (int i = 0; i < 60 && g.lastCrash == null; i++) sleep(500);
        check("crash: report read, cause and own code frame found", g.lastCrash != null && p.logText().contains("game crashed:") && p.logText().contains("at " + probeClassOf(probe)),
                String.valueOf(g.lastCrash));
        Files.writeString(probe, src);
        before = p.embedder.gamePid();
        p.restart(testWorld(), null);
        waitForNewGame(p, before, gameLog, 300);
    }

    /** Actions and toolbar, the status bar numbers and the settings page (UI phase 1). */
    private static void uiChecks(SulfurPanel p) {
        var am = com.intellij.openapi.actionSystem.ActionManager.getInstance();
        boolean actions = java.util.stream.Stream.of("SulfurFrame.RunClient", "SulfurFrame.Restart", "SulfurFrame.Hotswap", "SulfurFrame.Datagen",
                "SulfurFrame.Inspect", "SulfurFrame.Worlds", "SulfurFrame.Options", "SulfurFrame.Toolbar", "SulfurFrame.Menu").allMatch(id -> am.getAction(id) != null);
        check("actions registered (toolbar, Tools | SulfurFrame)", actions, "SulfurFrame.* actions");
        if (project == null) return;
        String text = "";
        for (int i = 0; i < 30 && !(text = new SulfurStatusWidget(project).getText()).contains("fps"); i++) sleep(500);
        check("status bar shows the game's numbers", text.contains("fps") && text.contains("GB"), text);
        var page = new SulfurConfigurable(project);
        final boolean[] ok = new boolean[1];
        onEdt(() -> ok[0] = page.createComponent() != null && !page.isModified());
        check("settings page builds, nothing modified", ok[0], "Settings | Tools | SulfurFrame");
        if (Boolean.getBoolean("sulfurframe.autotest.jbrdownload")) jbrDownloadCheck();
        runConfigChecks(p);
    }

    /**
     * -Dsulfurframe.autotest.jbrdownload=true: the one-click JetBrains Runtime download, for real (about 230 MB) but into
     * a temporary folder instead of ~/.jdks, then deleted again.
     */
    private static void jbrDownloadCheck() {
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sf-jbr-test");
            long t0 = System.currentTimeMillis();
            var pkg = JbrDownloader.find(21);
            check("JBR download: feed has JetBrains Runtime 21 for " + JbrDownloader.os() + "/" + JbrDownloader.arch(), pkg != null, String.valueOf(pkg));
            if (pkg == null) return;
            Path home = JbrDownloader.install(pkg, dir, new com.intellij.openapi.progress.EmptyProgressIndicator());
            Path java = home.resolve("bin").resolve(dev.sulfurframe.idea.embed.GameView.linux() ? "java" : "java.exe");
            check("JBR download: downloaded, checksum ok, unpacked as a JetBrains Runtime 21", Jbr.isJbr(home, 21) && Files.isRegularFile(java)
                            && !Files.exists(dir.resolve(home.getFileName() + ".part")),
                    home.getFileName() + ", " + (System.currentTimeMillis() - t0) / 1000 + " s");
        } catch (Exception e) {
            check("JBR download", false, e.toString());
        } finally {
            if (dir != null) com.intellij.openapi.util.io.FileUtil.delete(dir.toFile());
        }
    }

    /** The save folder the test plays in: -Dsulfurframe.autotest.world, SFWorld when not given. */
    private static String testWorld() { return System.getProperty("sulfurframe.autotest.world", "SFWorld"); }

    /** UI phase 2: run configurations, the Run window, Rerun = save, quit and back into the same world. */
    private static void runConfigChecks(SulfurPanel p) {
        var rm = com.intellij.execution.RunManager.getInstance(project);
        int configs = rm.getConfigurationSettingsList(SulfurRunConfigurationType.get()).size();
        check("run configurations created for the clients", configs >= p.targetCount(), configs + " for " + p.targetCount() + " client(s)");
        com.intellij.execution.ui.RunContentDescriptor d = null;
        for (var x : com.intellij.execution.ui.RunContentManager.getInstance(project).getAllDescriptors())
            if (x.getProcessHandler() instanceof SulfurRunState.Session s && !s.isProcessTerminated()) d = x;
        check("the running game has a Run window tab", d != null, d == null ? "none" : d.getDisplayName());
        if (d == null || !p.embedder.attached()) return;
        Path gameLog = SharedInstance.runDir(p.selectedTarget()).resolve("logs/latest.log");
        long before = p.embedder.gamePid();
        final var desc = d;
        onEdt(() -> com.intellij.execution.runners.ExecutionUtil.restart(desc));   // the IDE's Rerun
        boolean back = waitForNewGame(p, before, gameLog, 300) && waitForLog(gameLog, "logged in with entity id", 120);
        check("Rerun: saved and quit, then back in the same world", back && p.logText().contains("stop: saving and quitting (world '" + testWorld() + "')"),
                "new game " + back + ", " + (p.logText().contains("stop: saving and quitting") ? "stopped gracefully" : "no graceful stop"));
    }

    /** Focus the game, move the real mouse over it, and see the player turn (yaw from the agent's look report). */
    /** Moves the mouse to the right a few times; "turned ..." when the player's yaw changed. */
    private static String turnsWithMouse(SulfurPanel p, Robot robot, int cx, int cy) throws Exception {
        p.inspect();
        String y0 = p.lastLook.get("yaw");
        robot.mouseMove(cx, cy);
        for (int i = 0; i < 20; i++) { robot.mouseMove(cx + 40, cy); sleep(60); }
        sleep(500);
        p.inspect();
        String y1 = p.lastLook.get("yaw");
        return (y0 != null && y1 != null && !y0.equals(y1) ? "turned" : "did not turn") + ": yaw " + y0 + " -> " + y1
                + ", game " + p.lastLook.get("windowActive") + "/" + p.lastLook.get("mouseGrabbed") + " (window active/mouse grabbed), screen "
                + p.lastLook.get("screen");
    }

    private static void mouseLookCheck(SulfurPanel p, Path gameLog) throws Exception {
        var e = p.embedder;
        long game = e.gameHwnd();
        onEdt(() -> javax.swing.SwingUtilities.getWindowAncestor(p).toFront());
        sleep(500);
        e.focusGame();
        sleep(1500);
        int[] r = NativeWindows.screenRect(game);
        var robot = new Robot();
        // physical -> AWT coordinates (Robot uses the default transform of the main screen)
        double s = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDefaultConfiguration().getDefaultTransform().getScaleX();
        int cx = (int) ((r[0] + r[2] / 2) / s), cy = (int) ((r[1] + r[3] / 2) / s);
        if (NativeWindows.keyboardFocus() != game) {
            // Windows may refuse to bring the IDE forward on its own; a real click is what a user does anyway.
            // Left edge, mid height: no button of the pause menu there (they are centered).
            int px = (int) (r[0] + r[2] * 0.04), py = r[1] + r[3] / 2;
            if (NativeWindows.windowAt(px, py) != game) { check("mouse look in the embedded game", false, "game not under the click point (covered?), no click sent"); return; }
            robot.mouseMove((int) ((r[0] + r[2] * 0.04) / s), cy);
            robot.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK); robot.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
            sleep(1500);
        }
        if (NativeWindows.keyboardFocus() != game) { check("mouse look in the embedded game", false, "game does not have keyboard focus"); return; }
        p.inspect();
        if (!"none".equals(p.lastLook.getOrDefault("screen", "none"))) {   // pause menu (opened on focus loss): close it
            robot.keyPress(java.awt.event.KeyEvent.VK_ESCAPE); robot.keyRelease(java.awt.event.KeyEvent.VK_ESCAPE);
            sleep(1000);
            p.inspect();
        }
        if ("none".equals(p.lastLook.getOrDefault("screen", "none")) && "false".equals(p.lastLook.get("mouseGrabbed"))) {
            // the world opened while the game had no focus: Minecraft grabs the mouse on the next click into it
            robot.mouseMove(cx, cy);
            robot.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK); robot.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
            sleep(1000);
            p.inspect();
        }
        String yaw0 = p.lastLook.get("yaw");
        robot.mouseMove(cx, cy);
        // GLFW re-centers a grabbed cursor every frame, so each move to the right is a fresh delta
        for (int i = 0; i < 20; i++) { robot.mouseMove(cx + 40, cy); sleep(60); }
        sleep(500);
        p.inspect();
        String yaw1 = p.lastLook.get("yaw");
        check("mouse look in the embedded game (player turns)", yaw0 != null && yaw1 != null && !yaw0.equals(yaw1),
                "yaw " + yaw0 + " -> " + yaw1 + ", game " + p.lastLook.get("windowActive") + "/" + p.lastLook.get("mouseGrabbed") + " (window active/mouse grabbed)" + (waitForLog(gameLog, "mouse grabbed while embedded", 1) ? " (grab applied by the agent)" : ""));

        // Alt pressed and released (it can reach the IDE's menu bar): mouse look still works afterwards
        robot.keyPress(java.awt.event.KeyEvent.VK_ALT); robot.keyRelease(java.awt.event.KeyEvent.VK_ALT);
        sleep(800);
        if (NativeWindows.keyboardFocus() != game) { e.focusGame(); sleep(800); }   // Alt gave the IDE's menu bar the keys
        String turnAlt = turnsWithMouse(p, robot, cx, cy);
        check("mouse look after Alt pressed in the embedded game", turnAlt.startsWith("turned"), turnAlt);

        // Minecraft told the window lost the focus while it still has the keyboard: the agent reports the focus back,
        // so the game grabs again and mouse look works (an overlay that grabs on a key release needs this)
        NativeWindows.post(game, 0x0008);   // WM_KILLFOCUS
        sleep(1500);
        String turnSync = turnsWithMouse(p, robot, cx, cy);
        check("game's focus put back after a missed focus message (mouse look works)", turnSync.startsWith("turned")
                && waitForLog(gameLog, "thought its window was not focused", 1), turnSync);

        // release (pause menu): the cursor is left in the middle, where the game put it (not where the grab was
        // applied), and it moves freely afterwards (GLFW no longer re-centers it); no focus loss is faked for it
        robot.keyPress(java.awt.event.KeyEvent.VK_ESCAPE); robot.keyRelease(java.awt.event.KeyEvent.VK_ESCAPE);
        sleep(1000);
        var at = java.awt.MouseInfo.getPointerInfo().getLocation();
        boolean centered = Math.abs(at.x - cx) <= 30 && Math.abs(at.y - cy) <= 30;
        int fx = cx + (int) (r[2] / s / 4), fy = cy + (int) (r[3] / s / 6);
        robot.mouseMove(fx, fy);
        sleep(500);
        var free = java.awt.MouseInfo.getPointerInfo().getLocation();
        boolean stays = Math.abs(free.x - fx) <= 2 && Math.abs(free.y - fy) <= 2;
        check("mouse released in the embedded game (cursor in the middle, then free)", centered && stays,
                "after ESC at " + at.x + "," + at.y + " (middle " + cx + "," + cy + "), moved to " + fx + "," + fy + " -> " + free.x + "," + free.y
                        + (waitForLog(gameLog, "mouse released while embedded", 1) ? " (release applied by the agent)" : ""));
        robot.keyPress(java.awt.event.KeyEvent.VK_ESCAPE); robot.keyRelease(java.awt.event.KeyEvent.VK_ESCAPE);   // back into the game
        sleep(500);
    }

    /** Swap, retrying while another swap (save-triggered) is busy; gives up after ~10 s (a compile error would loop). */
    private static void swapRetry(SulfurPanel p, dev.sulfurframe.idea.profile.Workspace.Target t) {
        for (int i = 0; i < 20 && !p.hotswapper.swap(t, p.embedder.gamePid(), agentJarOf(p)); i++) sleep(500);
    }

    /** Gradle recompiles dependents too, so more than the edited class may be swapped. */
    private static boolean redefinedAny(java.util.List<String> result) {
        return result.stream().anyMatch(s -> s.matches("redefined [1-9][0-9]*"));
    }

    private static Path agentJarOf(SulfurPanel p) {
        return p.agentJar();
    }

    private static boolean waitForLog(Path log, String text, int seconds) {
        for (int i = 0; i < seconds * 2; i++) {
            try { if (Files.exists(log) && Files.readString(log).contains(text)) return true; } catch (Exception ignored) { }
            sleep(500);
        }
        return false;
    }

    private static void snapshot(SulfurPanel p, String name) {
        try {
            var r = new Rectangle[1];
            onEdt(() -> r[0] = new Rectangle(p.getLocationOnScreen(), p.getSize()));
            ImageIO.write(new Robot().createScreenCapture(r[0]), "png", new File(System.getProperty("java.io.tmpdir"), name + ".png"));
        } catch (Exception ex) {
            lines.add("snapshot " + name + " failed: " + ex);
        }
    }

    private static void check(String name, boolean ok, String detail) {
        if (!ok) failures++;
        lines.add((ok ? "PASS " : "FAIL ") + name + "  [" + detail + "]");
    }

    private static void write() {
        lines.add("failures: " + failures);
        try { Files.write(Path.of(System.getProperty("java.io.tmpdir"), "sulfurframe-autotest.txt"), lines); } catch (Exception ignored) { }
    }

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static <T> T onEdtGet(java.util.function.Supplier<T> s) {
        var out = new java.util.concurrent.atomic.AtomicReference<T>();
        onEdt(() -> out.set(s.get()));
        return out.get();
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }

    private static String hex(long h) { return "0x" + Long.toHexString(h); }
}
