🌐 **English** · [한국어](roadmap.ko.md)

> Translated from the Korean original ([roadmap.ko.md](roadmap.ko.md)), which is the source of truth: if the two differ, the Korean one is right. Last synced: 2026-12-24.

# SulfurFrame goals (not promises)

No dates or versions are set (the marketing plan's "no promises" rule). These are directions; public documents only
describe what already works.

## Why some changes still need a restart: the JVM's part and ours

Hotswap already uses nearly everything the JVM allows (JBR class redefinition + recompiling the users of changed
constants + re-applying Mixins). The restarts that remain fall into two groups by cause.

| Cause | Whose part | Now |
|---|---|---|
| A frame that is already running keeps the old code until it returns | JVM (redefinition rules) | Cannot change. A change inside an endless loop applies when the loop ends |
| Static initialization (`<clinit>`) runs once per class | Java (language rules) | Cannot change in general (a restart is suggested, `StartupCode`). Registration code and enum constants run again (`RuntimeRegister`, `ClinitReplay`) |
| Compile-time constants are copied into the classes that read them | javac | Already worked around: the users' sources are recompiled and sent along |
| Registering new blocks, items and the like | **Minecraft** (freezes its registries after startup) | Solved (Fabric 1.21.1): the registries are unfrozen for a moment and the registration code runs again → goal 2 |
| Mod metadata | **Our implementation** | Solved: filled in with the last build's values, restart without Gradle (`MetadataTemplate`) |
| Access wideners, class tweakers | **Our implementation** | Solved: added entries apply while the game runs (`AccessWiden`); otherwise Fabric Loader applies them at start, only the classes for compiling are widened here, restart without Gradle (`AwOverlay`) |
| Outputs of deleted sources and resources stay behind; Windows command line length | **Our implementation** (restart without Gradle) | Cleaned up on the next Gradle run; a long class path goes through `CLASSPATH` |
| A JDK or Minecraft type added to or removed from the hierarchy, a superclass back to `Object` | **JBR** (adding one nulled unrelated fields and crashed; going back is refused) | A restart is suggested |

## Goal 1: metadata changes without Gradle too (done)

- **Done:** instead of reading the build settings, mod metadata is filled in by lining the last Gradle output up
  against its source to read the values, then filling the changed source (`MetadataTemplate`). Self-test: edit
  `fabric.mod.json` and restart → no Gradle, the output has the edit and the filled-in version.
- **Done:** access wideners did not need Loom remapping. Fabric Loader applies the mod's widener itself as the game
  starts, so it is copied to the output folder, and only the classes compiling needs are written with the new access
  (`AwOverlay`). Self-test: widen a Minecraft field, make the probe read it directly, restart → no Gradle, the probe's
  output in the game log. The original plan follows.

- The plugin fills the `${...}` values of `fabric.mod.json`, `quilt.mod.json` and `mods.toml` itself and writes them to
  the output folder. The values come from the build's `processResources` settings (`expand`/`filesMatching`). Settings
  it cannot read go through Gradle as today.
- Restarts in that case then skip Gradle too: 81 s → 64 s on the multi-project mod (`measure-relaunch.sh`).
- Access wideners and class tweakers need Loom to remap the game jar again, so they are looked into separately.
  Metadata comes first.
- Check: the self-test's "fabric.mod.json change → through Gradle" becomes "without Gradle, and the changed value shows
  in the game".

## Goal 2: registering while the game runs (done on Fabric 1.21.1, 0.3.0)

- **Done:** new blocks and items (every registry), a changed `onInitialize`/`onInitializeClient` (event and reload
  listeners, payload types, renderers, screens, commands and key bindings, none hooked up twice), new enum constants,
  hierarchy changes between the project's own types, and mixins added to a `*mixins.json` apply without a restart
  (`RuntimeRegister`, `EntryRerun`, `ClinitReplay`, `MixinAdd`). Then changed settings of existing blocks and items
  (`SettingsTransfer`), stable lambda names (`LambdaNames`), the world opened again when world data changes, added access
  widener entries without a restart (`AccessWiden`) and no crash for an entity without a renderer. What broke in the first
  experiment was the item model (the
  item renderer lists items at startup) and the creative tabs (cached). How it works and its limits: "Startup code in the
  running game too" in the plugin README.
- Scope: single-player dev clients. Multiplayer and release builds are out of scope.
- Fabric 1.21.1 with Mojang's official mappings is tested too (`demo/mojang-mod`: a method body, a block and item, a
  command, a loot table change, a key binding and a model plugin in the running game), and so is a large multi-project
  mod (a client entrypoint in a subproject run again, a listener replaced, an item registered).
- Other Minecraft versions and loaders go together with the
  multi-version work of the bigger mod developed alongside, like loader and version support.
- Safety net (done): the open world is snapshotted automatically right before a run (`before-init`, the newest 3 per
  world). If the run fails in the game or the game crashes right after, a restart into the world from before is offered.

## Other candidates

- ~~First-run experience: install JBR 21 straight from the tool window when it is missing.~~ Done in 0.2.0 (one-click
  JetBrains Runtime download).
- Use real usage records (`UsageLog`, `usage.py`) to find where in the measured range the effect actually lands.
- **Done in 0.3.3: `sf jbr [version]`**, the JetBrains Runtime for the game without the IDE. `sf run` says when it is
  missing and names the command. It reads the same public feed as the IDE's download (`download.jetbrains.com/jdk/feed`),
  picks the JBR SDK for the OS and CPU, checks its SHA-256 and unpacks it into `~/.jdks`; asked first at a terminal a
  person types into (about 230 MB). SulfurFrame does not redistribute the runtime itself (GPLv2 + Classpath Exception:
  the download comes from JetBrains).

## Goal 3: dedicated servers (0.4.0)

- `runServer` as a target next to the clients: started, hotswapped, restarted and stopped (with `stop`, so it saves)
  from the IDE and the `sf` commands, a console panel in place of the embedded window.
- Other people may be on a dev server, each in the middle of something, so the rule is not to break into that:
  changes that disconnect no one (method bodies, new members and classes, mixins, listeners and commands run again)
  go in on save as now; a data `/reload` and anything that disconnects (a restart, new registry entries) never happens
  by itself. Before it: who is online, then now / announce and wait / when the server is empty / later (kept pending).
  Swaps are announced in the game ("[SF] <who>: <class> replaced"), and a failed one is rolled back.
- New registry entries with players online: first an experiment to resync the registries without disconnecting them
  (since 1.20.2 the server can send a client back to the configuration phase); otherwise the connected SulfurFrame
  client rejoins by itself and others are asked.
- The same rules for single player, where some of this already happens on its own (leaving and reopening the world
  for changed world data, the resource reload screen): when the change came from outside the IDE (an agent), the
  player is asked first.
- The rules in detail: [disruption.md](disruption.md). The single-player half (asking in the chat and the IDE before
  reopening the world or an agent's restart or quit) is done ahead of the server work. The restart or quit of a game the
  agent itself started with `sf run` is not asked about (2026-12-24).

## Goal 4: clicking in screens (`sf click`)

- Lets an agent press through a GUI and check it by itself: edit the code → `sf wait` → `sf click` → look with `sf shot`.
- **Already works:** hotswap (`sf wait`), screenshots (`sf shot`, also while the window is covered), world commands
  (`sf cmd`) and reading the open screen's class name (the agent's `look`). The embedding tests' click
  (`clickViewport` in `poc/embed`) moves the real mouse and stays separate.
- **Built (2026-12-23):** `sf click <x> <y>` (`GameClick`). The coordinates are pixels of the `sf shot` image, converted for the GUI scale. The press
  and release go to the game's own mouse button handler on the game thread (Fabric's screen mouse events see them)
  without moving the real mouse, so a covered window is fine. With
  no screen open, it fails.
- **Checked in a real mod (2026-12-24, an editor screen drawn with Dear ImGui):** buttons that act on the press worked. A
  click on a tool icon became a drag: the position was put back right after the press, so the screen read the real
  pointer in the next frame. The position now stays until after the release; checked in the game: the
  same two icons are selected, nothing is dragged.
- **Candidates after that:** right click, drag, scroll, typing text, and reading the widget list (names and positions)
  to click by name.
- An agent's click can change the screen the player was looking at, so it counts as disruption level 2: not asked in
  a game an agent started with `sf run`, asked once per session in a game someone is playing ([disruption.md](disruption.md),
  section 4).
- Scope: open screens (GUIs) on Fabric 1.21.1 first. Aiming and clicking in the world are out of scope.
- Check: `headless-test.sh` opens a screen in a copy of the demo mod, presses its button with `sf click` and looks for the
  button's action and Fabric's mouse events in the game log, and that the pointer the screen sees stays put while the
  button is down.

## Goal 5: more versions, and what game tests cover

- Fabric's client game tests (screen clicks, key input, screenshot comparison) exist **from 1.21.4 on** (the 1.21.4 and
  1.21.5 branches of the Fabric API repository have them, 1.21.1 and 1.21.3 do not; checked 2026-12-24). They cannot be
  used on older versions, nor on Forge and NeoForge.
- The jobs differ. Game tests repeat fixed scenarios in CI and pass or fail. SulfurFrame puts changed code into a running
  game to look at it right away; it does not replace regression tests.

| To check | Use |
|---|---|
| World logic | server game tests (older versions have them too) |
| Screen regressions, Fabric 1.21.4 and newer | client game tests |
| Screen regressions elsewhere | the mod's own test harness |
| A change while developing | SulfurFrame (only Fabric 1.21.1 for now) |

- **Order:** the versions and loaders the bigger mod developed alongside actually moves to come first. Nothing is widened
  ahead of that.
- **Expected per version (an estimate from the code, not run):**
  - 1.20 to 1.21.3: `sf shot`, `sf cmd` and `sf click` should need few changes. Registering in the running game (goal 2)
    needs work for each version.
  - 1.17 to 1.19.4: the basic commands look possible, but each version has to be checked.
  - 1.16.5: Java 8, so hotswap is the hardest there.
