---
paths:
  - "src/main/java/com/temog/notminelegacy/overdueoverhauls/**/enchantment/**"
  - "src/main/java/com/temog/notminelegacy/overdueoverhauls/**/enchant/**"
  - "src/main/java/com/temog/notminelegacy/overdueoverhauls/**/*Enchant*.java"
  - "src/main/java/com/temog/notminelegacy/overdueoverhauls/**/*Armor*.java"
  - "src/main/java/com/temog/notminelegacy/overdueoverhauls/**/*Mending*.java"
---

### Adding or changing an enchantment → run the compatibility scan first

Horse barding and (with VanillaBackport) wolf armor are **enchantable** in this pack, so every
enchantment is implicitly a horse/wolf question. Before designing, registering, or bridging a new
enchantment — or changing an existing one's `EnchantmentCategory`, `slots[]`, `canEnchant`, or
effect hook — invoke the **`enchantment-armor-compat`** skill and run its scan.

It produces a horse verdict and a separate wolf verdict (ALLOW_INERT / IMPLEMENT / SKIP /
AMBIGUOUS), the implications, and an options menu for the user to pick from. It is advisory:
**report and ask, don't build from it unprompted.**

The three things most often got wrong, in full in the skill:

1. **Vanilla already sees a `Horse`'s armor** — it really is in `EquipmentSlot.CHEST`. Never
   hand-implement Protection or Thorns for it; that shipped as a double-apply bug (LIVE-1).
2. **`slots[]` decides reachability, not the category.** `ARMOR_SLOTS` works for free; bare
   `FEET`/`LEGS` never reaches a horse at all and needs a bespoke hook.
3. **Enchantable-but-inert is a defect,** not a harmless default — it burns the player's XP for
   nothing. A SKIP verdict on an open category means an explicit deny entry.
