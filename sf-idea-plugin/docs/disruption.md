🌐 **English** · [한국어](disruption.ko.md)

> Translated from the Korean original ([disruption.ko.md](disruption.ko.md)), which is the source of truth: if the two differ, the Korean one is right. Last synced: 2026-12-24.

# Disruption rules

Rules shared by single player and dedicated servers. The goal: **SulfurFrame does not break into what someone in the
game is doing without their say.** The way: **ask the people it affects before**. Instead of guessing whether a player
is busy and waiting, the person chooses "go ahead now" themselves.

## 1. Levels

| Level | Meaning | What does it today |
|---|---|---|
| **0 no break** | what they were doing goes on | redefining method bodies, members and classes, adding and removing mixins, added access widener entries, entry points run again (listeners and commands registered again), translations read again, `sf cmd`/`look`/`stats`/`shot`, saving the world (snapshots) |
| **1 brief pause** | the screen stays, a few seconds paused or covered | the integrated server paused during runtime registration (usually under a second), an assets reload (a loading screen for a few seconds), a data `/reload` (single player) |
| **2 screen break** | the open screen closes and the world opens again | leaving and reopening the world for changed world data (`rejoin`), bringing server players' registries up to date with a quick rejoin |
| **3 game break** | the game or server stops and starts again | restart, quit, restart into a test world, rolling back failed init code (snapshot restored, then a restart) |

On a server the same step reaches **everyone online**, so it counts one level heavier (a data `/reload` is 2; new
registry entries are 3, since a client without the new code is disconnected).

**Levels 2 and 3 are asked about.** Level 0 happens at once (most saves). Level 1 happens at once and is logged
(a setting turns it into "ask" too).

## 2. Who is asked

| Situation | Who | Where |
|---|---|---|
| Single player | the person playing (= the IDE user) | in the game's chat and an IDE notification; the first answer counts |
| Server, nobody online | nobody | at once |
| Server, players online | **everyone online**, and the IDE user who caused it | the game's chat (clickable answers), an IDE notification |

- **What the person did in the IDE themselves counts as their yes.** Reopening the world right after a save in the
  editor, or the [Restart] button of a notification, is not asked again in single player (as before). On a server the
  other players are still asked.
- **A change made outside the IDE (an agent, git) and an agent's `sf` command are not a yes.** They are always asked
  about. Only `sf click` differs in how often (section 4).

## 3. How it asks

In the game, single player and servers both ask in the **chat**, with clickable answers (answering with a single key
would clash with other mods' keys and allow too few answers). So that it is seen without opening the chat, the action
bar shows "SulfurFrame is asking: open the chat (T)".

```
[SulfurFrame] Reopen the world to load changed world data (a file changed outside the IDE).
              [Now]  [Later]  [Don't ask again]
```

To players on a server:

```
[SulfurFrame] kim wants to restart the server: new blocks (about 30 s).
              [Fine]  [Wait]
```

- **[Now] / [Fine]:** when everyone agrees it happens at once (on a server after a 5-second countdown).
- **[Later] / [Wait]:** put off. Asked again when that person says [Ready now] or leaves.
- **No answer:** SulfurFrame does not decide on its own. Nothing happens; the step waits in the pending list.
- **Someone on the server does not answer (away):** what to do about them is for the **server owner or the others**
  to decide. When a request is held up only by people who did not answer, those who did and the owner (in the IDE) get:
  - [Keep waiting]
  - [Go ahead without them]: only when everyone who answered agreed. The ones left out are told in chat right before.
  - [Kick them]: the owner only (in the IDE). Minecraft's kick, with the reason "SulfurFrame: no answer while a
    restart waited".
  - Who chose what goes into the log and the chat. A server setting decides whether only the owner or also the others
    may decide about the ones who did not answer (default: the owner only).
- **[Don't ask again] (single player only):** that kind of step happens at once until the game is closed.
- The IDE notification has the same answers. The server owner (the IDE user) can choose [Now, without everyone], with
  one more confirmation and a "the owner restarts the server now, 10 s" notice to the players first.

## 4. Agent commands

- Commands that break in (`sf restart`, `sf quit`, `sf runclient --world` on a server) become **requests**. They wait for
  the answer (2 minutes by default). Allowed: they run and print the result. Put off or not answered: exit code 1 and
  "the player has not allowed it yet ... It waits".
- In a game an agent started with `sf run`, `sf restart` and `sf quit` are not asked and go ahead at once (they save
  first), like a server with nobody online. A game a person started with `sf run` at a terminal is asked about.
- `sf status` lists what waits ("waiting for the player: ...").
- An agent cannot answer for the player. There is no `--now` way around it.
- Level 2 caused by a change outside the IDE (reopening the world) goes the same way. Code swaps (level 0) still go in
  meanwhile.
- **`sf click` (goal 4 of the [roadmap](roadmap.md)):** it can change the screen the player is looking at, so it
  counts as level 2, but not every click is asked about.
  - A game an agent started with `sf run`: not asked. A game a person started with `sf run` at a terminal follows the
    next rule.
  - A game someone is playing: asked once, at the first click. A yes holds until the game is closed. The world snapshot
    is also taken only this once.
  - Put off or not answered: exit code 1, and it does not go into the pending list, since a later click could land on a
    different screen.
  - Answering in the chat closes the screen that was open. So the first allowed click does not press anything and returns
    "allowed; open the screen again and start with `sf shot`".
  - On a server too, only the player of that client is asked.

## 5. Pending list

- One row each under the tool window's buttons: what waits, [Do it now] [Drop it]. The game's chat keeps a line with
  the same answers.
- One request per kind: a newer request of the same kind takes the place of the waiting one (five changes of world data
  are one reopening).
- A restart ends the game the waiting steps belong to: they go with it (the new game reads every change anyway).
- A change others can only take by updating the mod (new registry entries) says so in the request ("needs the mod
  updated to join: 3 new blocks").

## 6. Notices (not asked)

- On a server, level 0 and 1 swaps are announced to the players in chat ("[SF] kim: BlockBreakHandler replaced"); a
  setting turns that off.
- In single player, level 1 shows in the IDE log only.

## 7. Keeping what they were doing safe when something fails

- Before level 2 and 3, a snapshot of the world is taken (as `before-init` before init code runs again today).
- When an entry point fails to run again, rolling back is offered. Rolling back is level 3, so it is asked about too.
- Quitting a server is always `stop` (it saves). Stopping it by force only when saving does not end, after the owner
  confirms.
- Swaps from several people into one server go in one at a time; two changing the same class get a warning.

## 8. Settings

Settings | Tools | SulfurFrame, "Before SulfurFrame breaks into the game":
- Also ask before a full resource reload (off)
- Also ask when I saved the file in the IDE myself (off)
- Wait for an answer (120 s, then it waits in the chat)
- On a server: announce swaps in chat (on; 0.4.0)

## 9. Build order

1. **Asking:** the agent puts a line with clickable answers into the game's chat and writes the clicked answer to a file
   (a click runs a client command; on a server, per player). Tied to the IDE notification; the first answer counts.
2. **One place decides:** every step that breaks in goes through `Disruption.request(kind, source, what, later)`.
3. **Pending list:** the tool window rows, `sf status`.
4. **Single player:** useful without a server, so it can ship in 0.3.x.
5. **Server:** with 0.4.0's `runServer` support. Everyone online asked, the countdown, chat notices.

Tests: a change outside the IDE asks before reopening the world and waits, [Now] runs it and [Later] keeps it waiting,
an agent's `sf restart` does not return before the answer and returns exit code 1 when put off. The self-tests press the
answers through the agent, the way a click does.

## Status (2026-12-01, single player)

- Done: questions in the chat with clickable answers (`GameAsk`, the client command `/sfanswer`) and an IDE
  notification, the first answer counts, [Now] [Later] [Don't ask again], put-off steps with [Do it now] [Drop it] in
  the chat and as rows in the tool window, "waiting for the player" in `sf status`, the settings above. Applied to:
  reopening the world for world data changed outside the IDE, an agent's `sf restart` and `sf quit`, a full resource
  reload when "Also ask" is on. Saves in the IDE's editor are not asked about.
- Checked: sandbox B (Later through a real chat click, the waiting row in the tool window and in `sf status`, Do it
  now, an allowed `sf quit`), headless D (`sf restart` put off: exit 1, then Do it now: restarted; `sf quit`), every
  fixture.
- Added 2026-12-24: `sf click` asked once per session; `sf restart`/`sf quit` not asked in a game the agent started. Headless
  D's Later check became "restarts and quits at once, not asked"; sandbox B still covers Later. Checked in
  a real mod: the restart and quit of a game the agent started save and go ahead without asking. The headless
  test passes too (21 checks).
- Not yet: servers (0.4.0).

## 10. Decided

- On a server, **everyone online** must agree. It does not go ahead on "no objection within N seconds"; no answer
  means it waits. (2026-12-01)
- In the game it asks with **chat buttons**, single player included. No single-key answers. (2026-12-01)
- `sf click` does not ask in a game an agent started with `sf run`, and asks **once per session** in a game someone is
  playing. (2026-12-23)
- `sf restart` and `sf quit` do not ask in a game an agent started with `sf run` either: with nobody there to answer, the
  agent's work waited 2 minutes and stopped. (2026-12-24)

## 11. Open

- Whether a change of world data on disk should reopen the world without asking in a game an agent started with `sf run`.
  It asks for now.
- The name shown in server chat. Draft: the Minecraft name of that IDE user's client when it is online, else
  "SulfurFrame" (git and OS names may be real names, so they are not used).
