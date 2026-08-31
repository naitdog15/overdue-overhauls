# Overdue Overhauls (`overdueoverhauls`)

## Identity

**Not Mine Legacy: Overdue Overhauls** — mock implementations inspired by Nekoma's favourite
overhaul ideas. This is the **vanilla-tweaks / overhauls** module: it deepens things Minecraft
already ships rather than adding a new content set. Feature areas:

- **Donkey/mule containers** — chest, ender chest, and shulker box equip / shears-removal / swap
  (`events/DonkeyChestHandler`, `mixin/common/ChestedHorseContainerMixin`, `horse/`,
  `client/layer/ChestedHorseContainerOverlayLayer`)
- **Horse armor enchanting** (+ VanillaBackport wolf armor) — `HorseArmorEnchantHandler`,
  `compat/WolfArmorEnchantHandler`, `enchant/`, and the `*ArmorItemEnchant*` /
  `*ArmorTableEnchant*` mixins
- **Minecart physics overhaul** — the largest subpackage (`minecart/`, 43 files): momentum,
  braking, ramming/flinging damage types, blast furnace minecart, its menu + network
- **Iron golem decay** — 5 weathering stages + a bounded vine level (`iron/`,
  `mixin/common/IronGolemDecayMixin`, `client/IronGolemVineLayer`)
- **Dolphin guidance** — `aquatic/`, including Sea Village guidance (see the interop rule below)
- **Decorated-pot / trim / banner glow** — glow ink sac application, soap removal, painting lock,
  and the `assets/minecraft/shaders/core/temog_pot_glow_inverted.{vsh,fsh,json}` shader trio
  consumed by `client/TemogShaders`, `client/TemogRenderTypes`, and
  `mixin/client/DecoratedPotGlowMixin`

- **Target**: MC 1.20.1 / Forge 47.4.10 / Java 17, ForgeGradle 6.0.54 (pinned), committed Gradle wrapper
- **Origin**: split from the temog-port monorepo @1cedd534
- **Package root**: `com.temog.notminelegacy.overdueoverhauls`
- **Mixin config**: `overdueoverhauls.mixins.json` — registered BOTH in `mods.toml` and as the
  `-mixin.config` run arg in `build.gradle`. Missing from the run arg it silently never loads in
  dev (no error, no log line). It carries a plugin: `mixin/OverdueOverhaulsMixinPlugin`, which
  gates the VanillaBackport-dependent wolf-armor mixins.
- **Access transformer**: `src/main/resources/META-INF/accesstransformer.cfg`
- **Configs** registered at construction: `overdueoverhauls-minecart.toml`,
  `overdueoverhauls-armor-enchanting.toml`, `overdueoverhauls-iron-golem-decay.toml`,
  `overdueoverhauls-tropical-fish-dolphin-guidance.toml`

### Shader ownership note

`assets/minecraft/shaders/core/temog_pot_glow_inverted.*` lives in **this** repo. The monorepo's
jar specs assigned it to `remnantstars`, which was wrong — the sole consumers are OO's own
`TemogShaders` / `TemogRenderTypes` / `DecoratedPotGlowMixin`. The migration deliberately
corrected the ownership, so this repo's jar carries three entries the golden seed jar does not.
That is expected, not a regression.

## Build & run (from repo root, Windows)

```
.\gradlew.bat stageRunMods                  # parse run/mods_raw jars into the local flat repo
.\gradlew.bat compileJava --offline         # fast compile check
.\gradlew.bat build --offline               # drop --offline only on a cache-miss failure
.\gradlew.bat runClient                     # dev client   (runServer for dedicated)
.\gradlew.bat runClient --dry-run           # configuration-time readiness check
```

`run/` is gitignored and regenerable; the log4j config therefore lives at tracked
`config/log4j2.xml` and the jvmArg points at that absolute path.

**Gradle slot protocol** (before ANY gradle invocation): acquire `..\..\_tools\.gradle-slot-A` or
`-B` by writing `<repo> <task> <timestamp>` into it. If both exist and are under 15 minutes old,
wait 60s and re-check; a file older than 15 minutes is stale — replace it. Delete your slot
immediately after gradle exits. The daemon is disabled and the cache is shared workspace-wide.

## Dependencies

**Hard requirement — Not Mine Legacy (`notminelegacy`)**, `mandatory=true` in `mods.toml`.
Consumed as an ARTIFACT, never as source: drop `notminelegacy-1.0.0.jar` into `run/mods_raw/`
and `build.gradle` declares `compileOnly fg.deobf('local.runmods:notminelegacy:1.0.0')`. The
Maven coordinate is parsed from the **filename** by `stageRunMods`, so **never rename a sibling
jar** — it fails with a `DeobfuscatingRepo` artifact error. Jars come from
`../../_tools/built-jars/` (fallback `../../_tools/seed-jars/`). Never copy NML source here.

**VanillaBackport** is the only third-party *compile* dependency
(`compileOnly fg.deobf(files('run/mods_raw/vanillabackport-forge-1.20.1-1.1.5.1.jar'))`) — the
wolf-armor enchant handler and its two mixins reference VB's `WolfArmorItem`. It is
`mandatory=false` at runtime and every use is gated by the mixin plugin or a `ModList` check.

Quark, Supplementaries, Sea Dwellers and the `tidalaccord` sibling are declared optional in
`mods.toml` but have **no compile imports** — they need no `compileOnly` line and no staged jar
to compile or build. Stage them only to exercise those compat paths in a dev run.

**MixinExtras** comes from Maven coordinates (`compileOnly` + `annotationProcessor`), not a local
jar. See `DEV_JARS.md` for the authoritative jar list with sha256s.

## Integration boundaries (IMPORTANT)

- **NML is the only NML-family import.** This repo imports exactly four core classes —
  `com.temog.notminelegacy.compat.{DonkeyChestBridge, EarlyModCheck, ModCompat,
  SeaDwellersGuidanceBridge}` — and nothing else from any sibling module. Keep it that way.
- **Sea Dwellers interop goes ONLY through NML core's `SeaDwellersGuidanceBridge`.** Zero direct
  imports of the Sea Dwellers mod; all access is by `ResourceLocation` behind that bridge.
- **OO and BuildingBridges must NEVER import each other.** They cover the same entities
  (donkey/mule chests) as two independent modules that each talk to NML only. BB is fully
  self-sufficient — its interact listener re-derives state on its own, so OO never calls into BB.
  Both hardcode Quark's `Quark:DonkChest` NBT string literal privately rather than sharing it.
- **Module ownership**: enchant compat and container mechanics live **HERE**; cross-mod bridges
  live in **buildingbridges**. Route work accordingly rather than adding a bridge here.

## Path-scoped rules & skills (in `.claude/`)

- `.claude/rules/enchantment-armor-compat.md` — **before** designing, registering, or bridging
  ANY enchantment, or changing an existing one's category / `slots[]` / `canEnchant` / effect
  hook, run the scan. Horse barding and (with VB) wolf armor are enchantable, so every
  enchantment is implicitly a horse/wolf question.
- `.claude/skills/enchantment-armor-compat/` — the skill that rule invokes. It is **advisory**:
  it produces verdicts plus an options menu; never build from it without the user picking one.
- `.claude/rules/chest-bridge-donkey-containers.md` — the donkey/mule container architecture and
  the OO/BB split. (Its body is the workspace copy verbatim; the `reference/reports/...` path it
  cites is a monorepo-era path — that material now lives under `../../_reference/`.)

## Pointers

- **Workspace context** (read-only): `../../_context/` — `LEADER_PROTOCOL.md`, `rules/`, `skills/`
- **Reference material** (read-only, never committed): `../../_reference/overdue-overhauls/`
  - `docs/PLAN_iron_golem_wc02.md` — the WC-02 numeric-vine-level plan (gate: `compileJava`; no
    unit-test suite exists for this mod — do NOT add one)
  - `docs/overdue-overhauls-dolphin-guidance.md`
- **Shared tooling**: `../../_tools/` (`built-jars`, `seed-jars`, `split-manifests`)
- **Original monorepo backup**: `../../../temog-port/` (no trailing dash) — **READ-ONLY**. Never
  write there, never run gradle there, never touch its git.

## Etiquette

One repo = one write boundary. Sibling repos may be read but never written from here; cross-repo
changes go through the workspace orchestrator. Never add a remote, never push.

## Git rule (critical)

**NEVER** run `git add` / `git commit` from the terminal here for development work — the user
commits exclusively via GitHub Desktop. The one-time migration commit was a sanctioned exception.
