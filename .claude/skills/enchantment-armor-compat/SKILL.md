---
name: enchantment-armor-compat
description: >-
  Run the horse-barding / wolf-armor compatibility scan for an enchantment. Use this BEFORE
  designing, registering, or bridging ANY new enchantment (ours or a third party's) — including
  every enchantment TODO (RS-36 Magic Protection, LB-01 Soulbound, LB-02 durability reduction,
  WC-07 amplifier books, EN-01 effect swap, EN-02 shield reflect, EN-04 projectile homing,
  EN-05 luck XP orbs), any change to an existing enchantment's category, slots[], canEnchant, or
  effect hook, and any "should this work on horse armor / wolf armor?" question. Produces a
  verdict plus an options menu for the user to choose from. Advisory only — never build from it
  without the user picking an option.
---

# Enchantment × horse/wolf armor compatibility scan (WC-01 successor)

WC-01 made horse barding and VanillaBackport wolf armor **enchantable**. That is a standing
commitment: from now on, every enchantment that enters this pack is implicitly a horse/wolf
armor question, whether or not anyone asked it. This skill is that question, asked on purpose.

**Your output is a report and a menu of options. You do not implement.** Present the verdict, the
implications, and 3–4 concrete options with their costs, then ask the user to choose. Only build
after they pick. If they asked only for the player-side enchantment, delivering that is still the
job — the scan rides alongside it, it does not replace or expand it.

---

## Step 0 — Do not re-derive the ground truth

Four facts were verified three times (audit → Opus → Sol) and cost real time. Take them as given:

**A. Vanilla ALREADY applies enchantments to a `Horse`'s armor.** `Horse.updateContainerEquipment()`
→ `setArmorEquipment` → `setArmor` → `setItemSlot(EquipmentSlot.CHEST, stack)`, which writes into
`Mob`'s real `armorItems[]`. So `Horse.getArmorSlots()` and `getAllSlots()` genuinely contain the
barding. Never write a manual Protection/Thorns pass — that was LIVE-1, a shipped double-apply bug
(Protection IV gave ~29.4% instead of ~16%). **Fixing this class of thing starts with deleting
code, not adding it.**

**B. VanillaBackport's wolf armor is in `EquipmentSlot.CHEST` too** (`WolfArmorInteraction.java:27`).
But the wolf path is **not symmetric with the horse path** — see Step 2.

**C. The decisive axis is the enchantment's `slots[]` array, not its category.** Category controls
*sourcing* (can it be applied); `slots[]` controls *whether the effect ever sees the stack*:
- `ARMOR_SLOTS` (HEAD/CHEST/LEGS/FEET) → reaches a horse/wolf **for free**, no code.
- bare `EquipmentSlot.FEET` (Frost Walker, Soul Speed) or bare `LEGS` (Swift Sneak) → **never**
  reaches, ever, even via NBT force-equip. Needs a custom hook that reads the CHEST stack directly.
- Raw-NBT passes ignore `slots[]` entirely and always fire: `EnchantmentHelper.getDamageProtection`
  (over `getArmorSlots()`) and `doPostHurtEffects` (over `getAllSlots()`). This is why Twilight
  Forest's `fire_react`/`chill_aura` already work with no bridge at all.

**D. Category-allowed ≠ reachable, and reachable ≠ useful.** LSO's canteen enchantments are
`BREAKABLE` yet structurally unreachable (hardcoded `instanceof CanteenItem`). The dangerous
inverse is a broad category with a narrow `canEnchant()` — that is what the gate's step-4
`REQUIRE_CAN_ENCHANT` exists for.

Prior verdicts on all 55 enchantments audited so far:
`reference/session_context/2026-08-27/WC-01/MASTER-VERDICT-TABLE.md`
(architecture and edge cases: `IMPLEMENTATION-SPEC.md` in the same folder; call-chain evidence:
`audit-horse-mechanics.md`). Check there first — the enchantment may already have a verdict.

---

## Step 1 — Scan the enchantment on five axes

Read the actual enchantment class (ours) or its decompiled source under `reference/` (third party —
honour the source-acquisition policy in CLAUDE.md; ask before touching a jar). Answer all five:

| # | Axis | What to read | Why it decides something |
|---|---|---|---|
| 1 | **Category** | `EnchantmentCategory` passed to the constructor, plus any `canEnchant` / `canApplyAtEnchantingTable` override | Open categories today: `ARMOR, ARMOR_CHEST, ARMOR_FEET, ARMOR_HEAD, BREAKABLE, WEARABLE, VANISHABLE` (`ArmorEnchantConfig.DEFAULT_CATEGORIES`). A custom category keyed on `instanceof ShieldItem` / `SwordItem` / a mod's own item → structurally unreachable → automatic SKIP, no gate work. |
| 2 | **`slots[]`** | second constructor arg | Fact C. This is the "free vs. new code" line. |
| 3 | **Effect call sites** | grep every read of the enchantment's level | If every call site is `Player`-only (mining speed, sneak speed, held/blocking item, the *attacker's* mainhand) then the enchantment is **inert** on a horse or wolf no matter what the gate says. |
| 4 | **Wearer plausibility** | design judgement | A horse is a *ridden mount* — falling, swimming, drowning, terrain, carrying a rider. A wolf is a *pet combatant* — it fights, takes hits, follows, dies far from you. These pull in different enchantments. Mechanics keyed to the player's own body (sneak, mine, aim, block) belong to neither. |
| 5 | **Cross-system reach** | XP orbs? durability? death/drop? attribute modifiers? | Triggers the Step 3 checklist. Anything touching XP orbs is a landmine (see Step 3). |

---

## Step 2 — Verdict, **horse and wolf separately**

Use the established four-way taxonomy — reuse the exact words, the verdict table depends on them:

- **ALLOW_INERT** — allow at the table; no code to write (already works, or harmlessly does nothing).
- **IMPLEMENT** — should work; needs a config change and/or new code.
- **SKIP** — deny; no relevant mechanic exists for this wearer.
- **AMBIGUOUS** — a fact could not be verified (e.g. no source for the mod). Say so explicitly and
  say what would resolve it. Never guess a verdict into the table.

**Give a horse verdict and a wolf verdict, and never assume they match.** The known asymmetries:

- **Durability wear.** `LivingEntity.hurtArmor` is an empty stub outside `Player`, so
  `HorseArmorEnchantHandler` is the *only* thing that wears horse barding in combat — that block is
  load-bearing, and must stay gated on `!source.is(DamageTypeTags.BYPASSES_ARMOR)` (LIVE-3). VB
  **already implements `hurtArmor` correctly** for wolves — do not add wear there.
- **Event reachability.** VB's `WolfMixin` overrides `actuallyHurt` and, when the armor absorbs,
  **never calls `super`** — so `LivingHurtEvent` does not fire on ordinary damage to an armored
  wolf. A `LivingHurtEvent`-based effect that works on a horse can be silently dead on a wolf, and
  reachable only for `BYPASSES_ARMOR` damage.
- **Mending scope (user's authoritative decision).** Horse: **ridden-only**, no radius search.
  Wolf: **by radius**, owner's tamed living wolves only (`WOLF_MENDING_SEARCH_RADIUS`). Any new
  XP-repair-shaped enchantment should follow the same split unless the user says otherwise.
- **Shibas are a third target**, owned by BuildingBridges, joined to OO through
  `MendingTargetProvider`. Cover them in the scan whenever wolves are in scope.

---

## Step 3 — Implications checklist (walk every line, report the ones that bite)

**Gate / sourcing**
- Does this need an entry in `ArmorEnchantRegistry.KNOWN_GOOD`, a config deny, or nothing at all
  (category + `canEnchant` fallback already handles it)?
- **Enchantable-but-inert is user-hostile, not harmless.** Aqua Affinity is the precedent: opening
  `ARMOR_HEAD` for Respiration made it selectable, and it does nothing on a horse, so it burns the
  player's XP and levels for zero effect. It carries an explicit deny for exactly this reason. If
  your scan lands on SKIP *and* the category is open, an explicit deny is part of the verdict.
- If the enchantment overrides `canEnchant`, check it cannot re-enter the item hooks. The chain
  `canEnchant → canApplyAtEnchantingTable → Forge hook → our table mixin → registry → canEnchant`
  is a real `StackOverflowError`; `ArmorEnchantRegistry.CHECKING_CAN_ENCHANT` breaks it, and the
  table mixins must check `isReentrantCanEnchantCheck()` **first, before any other logic**.
- **The gate is sourcing-only — table and anvil.** It cannot stop a loot table's
  `enchant_randomly` / `SetEnchantmentsFunction`, the creative anvil (`instabuild` bypasses
  `canEnchant`), or raw NBT. So a runtime effect must **never assume a denied enchantment is
  absent**; it must simply do nothing useful, the way vanilla does on a wrong item.
- One of ours that should never reach barding belongs denied **in its own `canEnchant`**, not only
  in OO's deny list (RS must not depend on OO). OO's list is the belt; the enchantment's own
  override is the braces. `remnantstars:lunar_restoration` is the worked example.

**Runtime**
- **Never re-implement what vanilla already does** for a CHEST stack (Fact A). Delete before adding.
- Ghost armor: `hurtAndBreak` shrinks the stack to empty, but the horse's manually-applied ARMOR
  attribute modifier stays live and enchantment traversal doesn't check emptiness. A break callback
  must clear inventory slot 1, clear CHEST, and force `updateContainerEquipment()` to re-derive —
  see `HorseArmorEquipmentAccess.overdueoverhauls$clearBrokenHorseArmor`.
- Mixins on the wearer must target **`LivingEntity`**, not `Horse` / `AbstractHorse`. `@Inject` into
  an inherited method fails at runtime (`InvalidInjectionException`). This project has been bitten.
- Hot paths: `getBlockSpeedFactor` runs for every moving entity every tick. Cheap `instanceof`
  first, config lookup second — see the check-order comment in `HorseArmorMovementEffects`.
- **There is no generic effect-dispatch registry.** The spec proposed `ArmorEnchantEffect` /
  `ArmorEnchantEffects` / `ArmorKindResolver`; **none were built**. Frost Walker and Soul Speed live
  in a concrete `HorseArmorMovementEffects` with a bespoke mixin. If this scan produces a *third*
  slots-blocked enchantment, say so — that is the point at which the registry earns itself, and it
  is a design decision for the user, not a silent refactor.

**XP (read this before touching orbs at all — EN-05 lands squarely here)**
- `ExperienceOrb` has a public per-unit `value` and a private `count` of merged units. Writing
  `orb.value = leftover` **permanently devalues every remaining unit** of a merged orb (LIVE-5, a
  shipped HIGH bug). Apply leftovers to the current pickup only. Access `count` via
  **AccessTransformer with the SRG name**, never a mixin `@Accessor` — this project generates no
  refmap, so `@Accessor` on a vanilla member resolves in dev and crashes in a production jar.
- Any subscriber that **cancels** `PlayerXpEvent.PickupXp` must sit at `EventPriority.LOWEST`.
  Cancelling at NORMAL silently skips same-priority subscribers that haven't run yet — it would
  break `whatremains/events/XpBottlePayoutReconciler`. This is load-bearing, not style.
- `Player.takeXpDelay = 2` caps pickups at one per player per 2 ticks. Per-player-per-gametime memos
  have essentially no hit path; don't build one, and never hold strong entity refs in a static cache.
- Mending's selection rule is **vanilla's one-pick-per-orb over a widened pool** (player + ridden
  horse + pets by radius), *not* an even split — the even split was built, playtested, and rejected
  for feeling broken at 1–2 items. Two vanilla quirks are deliberately reproduced and must not be
  "fixed": repair is sized from the orb's full `value` each round, and `durabilityToXp` divides by a
  hardcoded 2 regardless of `getXpRepairRatio()`.

**Ownership** (full rules in CLAUDE.md — these are the enchantment-specific readings)
- The **gate and horse/wolf effects are OverdueOverhauls'**. New pack enchantments are
  **MixedBlessings'**, except anything tied to Remnant Stars content, which stays in `remnantstars`.
  Cross-mod creature bridging (Shiba) is **BuildingBridges'**.
- Modules are separate jars: reference another module's enchantment **by registry id string**
  (`ForgeRegistries.ENCHANTMENTS.getValue(new ResourceLocation(...)) == null` *is* the installed
  check), never by import. `KNOWN_GOOD` is deliberately id-only for this reason.

**Config surface** — state exactly which keys change:
`horse_armor.{allowed_categories,enchant_deny,enchant_allow,require_can_enchant}` and the
`wolf_armor.*` mirrors, plus `mending.enable` / `wolf_armor.mendingSearchRadius` if XP is involved.
Remember `HORSE_MENDING_SEARCH_RADIUS` was deleted on purpose (horses are ridden-only) — don't
reintroduce it.

---

## Step 4 — Present options and stop

Lead with a two-line verdict (horse / wolf), then a table. Give 3–4 real options — not a survey,
and not a single foregone conclusion. The recurring shapes:

- **A — Player-only.** Deny on both; the enchantment stays what was asked for. Cost: one deny entry
  each. Use when axis 3 says every call site is `Player`-only.
- **B — Allow, inert.** Only defensible when it costs the player nothing to have applied; otherwise
  prefer A. Say plainly which it is.
- **C — Extend to horse and/or wolf** (offer the halves separately — they genuinely diverge). State
  whether it is config-only, needs a new hook, or needs the effect registry building.
- **D — Reinterpret for the wearer.** A mount/pet analogue of the same fantasy rather than the
  literal effect (e.g. an aim enchantment has no horse reading, but a *charge* or *sure-footedness*
  one might). Flag it as a new feature, sized as such.

For each: **work required · files/modules touched · config keys · exploit and balance risk ·
what could not be verified.** Then recommend one, in a sentence, and ask which they want. Register
anything unverifiable as AMBIGUOUS rather than resolving it by assumption.

---

## Known upcoming triggers

Pre-reads, **not verdicts** — run the real scan when the item comes up:

| TODO | Why it trips this skill |
|---|---|
| **RS-36** Magic Protection | An armor enchantment reducing magic damage. `MAGIC` is in `BYPASSES_ARMOR`, so this is one of the few things that helps a falling/withering horse *or* a wolf — and `BYPASSES_ARMOR` damage is precisely the window where VB's wolf `LivingHurtEvent` *does* fire. Highest-value candidate on the list. |
| **LB-01** Soulbound | Keep-on-death semantics. Interacts with `AbstractHorse.dropEquipment`, Curse of Vanishing, the corpse system, and WhatRemains' `LivingDeathEvent` priority (already lowered to LOW so TF's Charm of Life resolves first). Ask what "soulbound" means for gear on a *mount that dies*. |
| **LB-02** Durability reduction | `BREAKABLE`-shaped, so it likely reaches barding via the category fallback with no work. But horse wear comes from *our* handler while wolf wear comes from *VB's* `hurtArmor` — verify it lands on both, or neither. |
| **WC-07** Amplifier books | Raises levels on existing enchantments. Every cap assumption in the gate and in the Frost Walker / Soul Speed hooks is worth re-checking against amplified levels. |
| **EN-01** Effect swap | Check whose effects — the wearer's or the attacker's. A horse and a wolf can both hold effects. |
| **EN-02** Shield reflect | Custom `remnantstars_shield` category (`instanceof ShieldItem`) → structurally unreachable → SKIP, no gate work. Confirm the category is still item-keyed, then move on quickly. |
| **EN-04** Projectile homing | Aim-time, player-only. Almost certainly SKIP — but say so from the call sites, not from the name. |
| **EN-05** Luck XP orbs | Modifies orb value. Walk the **entire** XP section of Step 3 before writing a line: `value`-vs-`count`, `EventPriority.LOWEST`, `takeXpDelay`, and the interaction with `MendingDistributor` and the XP-bottle economy. |
