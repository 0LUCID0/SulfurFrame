package dev.sulfurframe.idea;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * The disruption rules (docs/disruption.md): SulfurFrame does not break into what the player is doing without asking.
 * Steps that close the open screen or stop the game (reopening the world for changed world data, a restart or quit an
 * agent asked for) go through {@link #request}: done at once when the person asked for it in the IDE, otherwise the
 * player is asked in the game's chat (clickable answers, {@code GameAsk} in the agent) and in an IDE notification,
 * whichever answers first. No answer is not a yes: the step waits in a pending list, and its chat line keeps a
 * "do it now" answer until the game ends.
 *
 * Single player only for now; on a server everyone online will be asked (0.4.0). No IntelliJ classes (sf run uses it).
 */
final class Disruption {
    enum Source { IDE, OUTSIDE, AGENT }

    record Choice(String key, String label, String hover) {}

    /** The IDE's own way to ask (a notification with the same answers); sf run has none. */
    interface Asker { void offer(String id, String question, List<Choice> choices, Consumer<String> answer); }

    private final GameHost host;
    private final Asker asker;
    private final Set<String> allowedThisGame = ConcurrentHashMap.newKeySet();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private long allowedFor;   // the game the session answers belong to
    /** How long a question waits before the step is put off (Settings | Tools | SulfurFrame). */
    static long askTimeoutMs() { return Settings.askWaitSeconds() * 1000L; }

    /** A step the player put off (or did not answer): runs if they say so later. */
    record Pending(String kind, String what, Runnable action, long since, long game) {}

    Disruption(GameHost host, Asker asker) { this.host = host; this.asker = asker; }

    /**
     * May this step happen now? True at once for the person's own action in the IDE and for a kind they allowed for
     * this game; otherwise asks and waits for the answer (up to {@link #askTimeoutMs()}). False: put off, and
     * {@code later} runs if the player says so afterwards (or a newer request of the same kind replaces it).
     */
    boolean request(String kind, Source source, String what, Runnable later) {
        long game = host.gamePid();
        synchronized (this) { if (game != allowedFor) { allowedThisGame.clear(); allowedFor = game; } }
        if ((source == Source.IDE && !Settings.askOwnSaves()) || allowedThisGame.contains(kind)) return true;
        if (game <= 0 || ProcessHandle.of(game).isEmpty()) return true;   // nothing running to break into
        String by = source == Source.AGENT ? "asked by the coding agent" : source == Source.OUTSIDE ? "a file changed outside the IDE" : "your save in the IDE";
        String id = Long.toString(System.nanoTime(), 36);
        String answer = ask(id, what + " (" + by + ").", List.of(
                new Choice("now", "Now", "Do it now"),
                new Choice("later", "Later", "Keep it waiting; it stays in the chat to do later"),
                new Choice("session", "Don't ask again", "Do this kind of step without asking until the game ends")), askTimeoutMs());
        if ("now".equals(answer) || "session".equals(answer)) {
            if ("session".equals(answer)) allowedThisGame.add(kind);
            if (pending.remove(kind) != null) changed();
            host.log("the player allowed it: " + what);
            return true;
        }
        host.log((answer == null ? "no answer from the player" : "the player put it off") + ": " + what + " (waits; sf status lists it)");
        putOff(kind, what, later);
        return false;
    }

    enum SessionAnswer { ALLOWED, JUST_ALLOWED, NOT_ALLOWED }

    private final Object sessionAsk = new Object();   // two clicks at once: one question

    /**
     * For small steps that come in rows (`sf click`): asked once, a yes holds until the game ends. Nothing is put off,
     * since the screen may be another one by the time the player says yes. JUST_ALLOWED: the player answered now, and
     * going to the chat closed the screen the step was meant for.
     */
    SessionAnswer requestSession(String kind, String what) {
        synchronized (sessionAsk) {
            long game = host.gamePid();
            synchronized (this) { if (game != allowedFor) { allowedThisGame.clear(); allowedFor = game; } }
            if (allowedThisGame.contains(kind)) return SessionAnswer.ALLOWED;
            String answer = ask(Long.toString(System.nanoTime(), 36), what + " (asked by the coding agent).", List.of(
                    new Choice("session", "Allow", "Allow it until the game ends"),
                    new Choice("later", "Not now", "Do not do it; the agent may ask again")), askTimeoutMs());
            if (!"session".equals(answer) || host.gamePid() != game) {
                host.log((answer == null ? "no answer from the player" : "the player did not allow it") + ": " + what);
                return SessionAnswer.NOT_ALLOWED;
            }
            allowedThisGame.add(kind);
            host.log("the player allowed it until the game ends: " + what);
            return SessionAnswer.JUST_ALLOWED;
        }
    }

    /** Waiting steps, oldest first, for sf status. */
    List<String> pendingLines() {
        var out = new ArrayList<String>();
        long now = System.currentTimeMillis();
        for (var p : waiting()) out.add(p.what() + " (waiting " + (now - p.since()) / 1000 + " s for the player)");
        return out;
    }

    /** Waiting steps of the running game, oldest first (the tool window lists them). */
    List<Pending> waiting() {
        long game = host.gamePid();
        // that game is gone: the next start reads everything anew
        if (pending.values().removeIf(p -> p.game() != game || ProcessHandle.of(game).isEmpty())) changed();
        return pending.values().stream().sorted(Comparator.comparingLong(Pending::since)).toList();
    }

    /** "Do it now" from the tool window: the person in the IDE says so. */
    void doNow(String kind) {
        var p = pending.remove(kind);
        if (p == null) return;
        changed();
        host.log("done now from the IDE: " + p.what());
        if (p.action() != null) Thread.ofPlatform().daemon().name("sf-now-" + kind).start(p.action());
    }

    /** "Drop it" from the tool window. */
    void drop(String kind) {
        var p = pending.remove(kind);
        if (p == null) return;
        changed();
        host.log("dropped from the IDE: " + p.what() + " (a restart picks the change up)");
    }

    /** Runs when the waiting list changes (the tool window redraws it). */
    volatile Runnable onChange;

    private void changed() { var r = onChange; if (r != null) r.run(); }

    /** Keep it waiting, with a chat line (and notification) that can still say "now" until the game ends or a newer one replaces it. */
    private void putOff(String kind, String what, Runnable later) {
        var p = new Pending(kind, what, later, System.currentTimeMillis(), host.gamePid());
        pending.put(kind, p);
        changed();
        long game = host.gamePid();
        Thread.ofPlatform().daemon().name("sf-pending-" + kind).start(() -> {
            String id = Long.toString(System.nanoTime(), 36);
            String answer = ask(id, "Waiting: " + what + ".", List.of(
                    new Choice("now", "Do it now", "Do it now"),
                    new Choice("drop", "Drop it", "Do not do it (a restart picks the change up)")), Long.MAX_VALUE, () -> pending.get(kind) == p && host.gamePid() == game);
            if (pending.get(kind) != p) return;   // replaced by a newer request, done from the IDE, or the game ended
            pending.remove(kind);
            changed();
            if ("now".equals(answer)) { host.log("the player said now: " + what); if (later != null) later.run(); }
            else if ("drop".equals(answer)) host.log("the player dropped it: " + what);
        });
    }

    private String ask(String id, String question, List<Choice> choices, long timeoutMs) { return ask(id, question, choices, timeoutMs, () -> true); }

    /** Ask in the game's chat and in the IDE; the first answer wins. Null when none came in time (or {@code still} turned false). */
    private String ask(String id, String question, List<Choice> choices, long timeoutMs, java.util.function.BooleanSupplier still) {
        Path q, a;
        try {
            Path dir = Path.of(System.getProperty("java.io.tmpdir"), "sulfurframe");
            Files.createDirectories(dir);
            q = dir.resolve("ask-" + id + ".txt");
            a = dir.resolve("ask-" + id + ".txt.answer");
            var lines = new ArrayList<String>(List.of(id, question.replace('\n', ' ')));
            for (var c : choices) lines.add(c.key() + "\t" + c.label() + "\t" + c.hover());
            Files.write(q, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            host.log("could not ask the player: " + e);
            return null;
        }
        final Path answerFile = a;
        if (asker != null) asker.offer(id, question, choices, key -> writeOnce(answerFile, key));
        long game = host.gamePid();
        try { if (game > 0) Hotswapper.loadAgent(game, host.agentJar(), "ask=" + q); }
        catch (Exception e) { host.log("could not ask in the game: " + e.getMessage()); }
        long end = timeoutMs == Long.MAX_VALUE ? Long.MAX_VALUE : System.currentTimeMillis() + timeoutMs;
        try {
            while (System.currentTimeMillis() < end && still.getAsBoolean() && (game <= 0 || ProcessHandle.of(game).isPresent())) {
                if (Files.exists(a)) {
                    String got = Files.readString(a, StandardCharsets.UTF_8).strip();
                    if (!got.startsWith("unavailable")) return got;
                    // the game cannot ask (no Fabric client commands, title screen): the IDE notification still can
                    if (!got.equals("unavailable-seen")) { host.log("asking in the game's chat is not possible here (" + got.substring(11).strip() + "); asked in the IDE");
                        Files.writeString(a, "unavailable-seen", StandardCharsets.UTF_8); }
                }
                Thread.sleep(200);
            }
        } catch (IOException | InterruptedException ignored) {
        } finally {
            try { Files.deleteIfExists(q); Files.deleteIfExists(a); } catch (IOException ignored) { }
        }
        return null;
    }

    /** The first answer only (the chat or the IDE, whichever came first). */
    static synchronized void writeOnce(Path answer, String key) {
        try {
            if (Files.exists(answer) && !Files.readString(answer, StandardCharsets.UTF_8).strip().startsWith("unavailable")) return;
            Files.writeString(answer, key + "\n", StandardCharsets.UTF_8);
        } catch (IOException ignored) { }
    }
}
