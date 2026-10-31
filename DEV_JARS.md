# Dev Jars — overdue-overhauls

These jars are gitignored local dependencies (`run/` is ignored). Copy them into `run/mods_raw/`
before building — `compileOnly fg.deobf(files('run/mods_raw/...'))` resolves the literal file, so a
missing jar fails `compileJava`. See `../../_tools/split-manifests/INSTANTIATION.md` §3 and
`MIGRATION_MAP.md` section 4.

| Filename | Scope | Source location | sha256 |
|---|---|---|---|
| notminelegacy-1.0.0.jar | compile (mandatory sibling dep) + runtime | `../../_tools/built-jars/` (freshly built by the split repo; `../../_tools/seed-jars/` is the bootstrap fallback) | `55b112e5f56132e82847bff0804365901d9dff10bc7c89e3688beb871426a6ea` |
| VanillaBackport-forge-1.20.1-1.2.1.jar | compile (compileOnly, optional compat dep) + runtime | `_dev-env/mods/` (workspace root) | `4a21209a034466f83eb1fcde3e0dff9c6aa17a6ad15889bb57561bfcd3e90b4b` |
| Platform-forge-1.20.1-1.4.1.jar | compile (compileOnly; VanillaBackport 1.2.1 mandatorily requires platform [1.4,)) + runtime | `_dev-env/mods/` (workspace root) | `a6822a35a4fddc7aa13f00066fb97b9766add1627f557eb9895788bfea81ce5f` |

## Notes

- **Do not rename sibling jars.** `stageRunMods` parses the Maven coordinate out of the FILENAME, so
  `notminelegacy-1.0.0.jar` must keep exactly that name or
  `compileOnly fg.deobf('local.runmods:notminelegacy:1.0.0')` stops resolving.
- **VanillaBackport is optional at runtime** (`mandatory=false` in `mods.toml`) but is a *compile*
  dependency: the wolf-armor enchant handler and its mixins reference VB's `WolfArmorItem`. Every
  use is gated at runtime by `OverdueOverhaulsMixinPlugin` / a `ModList` check, so the module loads
  with VB absent.
- The other optional compat targets declared in `mods.toml` — Quark, Supplementaries, Sea Dwellers,
  and the `tidalaccord` sibling — have **no compile imports** (all access is reflective or via NML
  core's `SeaDwellersGuidanceBridge`), so they need no `compileOnly` line and no staged jar for
  `compileJava` / `build`. Add them to `run/mods_raw/` only when you want to exercise that compat
  path in a dev run.
- `run/eula.txt` (`eula=true`) was copied from the monorepo's run directory for `runServer`.
