# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A Fabric-based **Meteor Client addon** ("Smole Addon") for Minecraft Java Edition. It registers additional modules into Meteor's module system under a custom `Smole` category. Target MC version and Meteor version live in `gradle.properties` (currently MC 26.2 / Meteor 26.2-SNAPSHOT). Requires **Java 25** (toolchain in `build.gradle`).

26.x ships unobfuscated, so there is no `mappings` line and no refmap: the source uses **official Mojang names** directly. Meteor 26.2-SNAPSHOT is not published upstream — build it from the sibling `meteor-client` checkout with `./gradlew publishToMavenLocal`.

## Common commands

Gradle is invoked via the bundled wrapper. All commands assume the repo root.

- `./gradlew build` — full build (compiles, runs tests, generates remapped jar)
- `./gradlew test` — JUnit 5 unit tests only
- `./gradlew test --tests "*BigNumberParserTest.parses_suffix_notation"` — single test method
- `./gradlew runClient` — launch a dev Minecraft client with the addon loaded (Fabric Loom task; working directory is `run/`)
- `./gradlew build --refresh-dependencies` — force re-resolution of Meteor SNAPSHOT

Artifacts land in `build/libs/`. The `+mc<version>` suffix in filenames comes from `version` in `build.gradle`.

## Architecture

### Entry point and module registration

`ru.smole.addon.SmoleAddon` (src/main/java/ru/smole/addon/SmoleAddon.java) is the `MeteorAddon` entrypoint declared in `src/main/resources/fabric.mod.json`. Its `onInitialize()` explicitly instantiates and registers every feature module via `Modules.get().add(...)`. **Adding a new feature requires appending a line here** — modules don't auto-register. `onRegisterCategories()` registers the shared `SmoleAddon.CATEGORY` (a `Category` holding a Totem of Undying icon) that all feature modules use. HUD elements register in the same method via `Hud.get().register(...)` (Meteor calls `Systems.init()` before addon init, so `Hud.get()` is live by then) and share `SmoleAddon.HUD_GROUP`.

### Layout

```
ru/smole/addon/
├── SmoleAddon.java              — MeteorAddon entrypoint + module registry
├── bot/                         — Discord control bot: gateway protocol, REST, slash commands
├── feature/                     — Meteor Module subclasses, one file per module
│   ├── SmoleBot.java            — the Discord bot module (owns the gateway + screenshot source)
│   ├── boss/                    — boss respawn timers read off holograms: pairing, state store, HUD element
│   ├── superminer/              — SuperMiner helpers: enums + pattern/ strategies
│   │   └── notify/              — alert vocabulary, dispatch, embed + screenshot assembly
├── mixin/                       — Mixin classes, subpackaged by target area
│   ├── network/, render/, hud/, meteor/
│   └── I*Accessor.java          — accessor mixins live at mixin/ root
├── event/                       — Custom Meteor-bus events (Lombok @Data/@RequiredArgsConstructor)
│   ├── chat/                    — SubtitleMessageEvent, NewOverlayMessageEvent
│   └── inventory/               — InventoryOpenEvent (supports hiding via setHidden)
├── pathfinder/                  — A* pathfinding used by SuperMiner (AStarPathfinder, PathExecutor, MovementHelper, PathNode)
├── setting/                     — Custom Meteor Setting types (e.g. StringIntListSetting)
└── util/                        — Shared helpers (TextUtil)
```

### Feature modules

Each feature module extends `meteordevelopment.meteorclient.systems.modules.Module`, passes `SmoleAddon.CATEGORY` as the category, organizes settings into one or more `SettingGroup`s, and reacts to events via `@EventHandler`. Look at `feature/SuperMiner.java` for the fleshed-out pattern (state machine + multiple setting groups + render hooks) or `feature/PetRNGFishing.java` for a simple one.

### Mixins

Registered in `src/main/resources/smole-addon.json` (package `ru.smole.addon.mixin`, `compatibilityLevel: JAVA_21`). **Every new mixin or accessor must be added to this JSON** — Loom won't pick it up otherwise. Convention: accessor interfaces are prefixed `I` (e.g. `IKeyBindingAccessor`), `@Mixin`-annotated classes live in subpackages by target area.

**`@Shadow`/`@Accessor`/`@Invoker`/`@Inject(method=...)` names must be the official 26.2 names.** Without a refmap Mixin matches them literally against the target, and javac validates none of them — a shadow declaration is self-contained and injector targets are plain strings. A stale name therefore compiles, ships, and only throws `InvalidMixinException: ... was not located in the target class` when that class is first loaded, which for `MultiPlayerGameMode` is world join. `MixinTargetNamesTest` reflects on the real classes and fails the build instead; run `./gradlew test` after touching any mixin. Mixins that need to publish data to features post custom events to `MeteorClient.EVENT_BUS` rather than holding state themselves — see `hud/InGameHudMixin` and `network/ClientPlayNetworkHandlerMixin` for the pattern.

## Conventions

- **Lombok is available** (compileOnly + annotationProcessor). Event classes typically use `@Data` + `@RequiredArgsConstructor`. `lombok.val` is used in mixins.
- **Tests use JUnit 5** (`useJUnitPlatform()`). Test packages mirror `src/main/java` structure under `src/test/java`.
- **Logging**: use `SmoleAddon.LOG` (a log4j `Logger`) for addon-wide logs; Meteor's `ChatUtils` for user-visible chat output.
- **No README.md currently exists.** The repo's user-facing description lives only in `fabric.mod.json`. If adding one, reflect the module list.
- **`docs/superpowers/`** contains design specs (e.g. `specs/2026-03-31-superminer-rewrite-design.md`); treat these as the source of truth for in-flight rewrites.
- **Discord traffic goes through `SmoleBot`.** It owns the bot token, the gateway socket, the REST client and the screenshot source. `SuperMiner` publishes `NotifyEvent`s and gets its transport from the bot; nothing else should open a socket to Discord.
