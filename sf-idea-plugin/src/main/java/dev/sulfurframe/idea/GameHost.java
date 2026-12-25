package dev.sulfurframe.idea;

import dev.sulfurframe.idea.profile.Workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * What runs the game for a project: the IDE's panel (SulfurPanel) or the terminal host without IntelliJ
 * (HeadlessHost, `sf run`). The agent bridge (`sf` commands) talks to either through this.
 */
interface GameHost {
    Workspace.Target selectedTarget();
    long gamePid();
    boolean gameAttached();
    /** Folder name of the open world, "" when none. Blocking. */
    String openWorld() throws Exception;
    Hotswapper hotswapper();
    Path agentJar();
    void log(String s);
    /** A feedback report was saved: offer the person to send it as a GitHub issue (the IDE asks; the terminal host does not). */
    default void offerIssue(Path report) {}

    /** Swaps, reloads and restarts running now / started so far. */
    int busy();
    long activity();
    /** Log position when the latest work started, and when the latest work ended (sf wait arriving just after it). */
    long lastWorkStartSeq();
    long lastWorkEndMillis();
    long journalSeq();
    List<String> journalSince(long seq);

    void hotswapAsync();
    void restartAsync();

    /** The disruption rules: asks the player before a step that breaks into what they are doing. */
    Disruption disruption();

    /** The game is an agent's own ({@code sf run} started by it), not one a person plays in: `sf click`, `sf restart` and `sf quit` do not ask there. */
    default boolean startedByAgent() { return false; }

    /** Write the open world out and copy it to a snapshot, the newest 3 with this label kept. Null: no world open, or it failed (logged). Blocking. */
    Path snapshot(String label);

    /**
     * Start the game when none runs, as Run client does (through Gradle, so a build change is built), into the save
     * folder {@code world} when not empty. Returns at once; throws Failure when it cannot start. Only the IDE: sf run
     * ends with its game.
     */
    default void startClient(String world) throws Exception {
        throw new Bridge.Failure("sf runclient needs the IDE; without it, start the game again with sf run [--world W | --last-world]");
    }

    /** What the crosshair is on; false when the game did not answer. Blocking. */
    boolean inspect();
    Map<String, String> lastLook();
    Map<String, String> stats();
    void startStats(long pid);

    /** SulfurFrame's runtime tests on this game (`sf test`); only the IDE has them. */
    default String runTests(List<String> names) throws Exception {
        throw new Bridge.Failure("sf test needs the IDE (the tests drive IntelliJ too)");
    }
}
