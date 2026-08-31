package com.temog.notminelegacy.overdueoverhauls.enchant;

import com.temog.notminelegacy.overdueoverhauls.HorseArmorEnchantHandler;
import com.temog.notminelegacy.overdueoverhauls.compat.WolfArmorEnchantHandler;
import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;

import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.animal.Wolf;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;

import net.minecraftforge.event.entity.player.PlayerXpEvent;
import net.minecraftforge.fml.ModList;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Runs vanilla's own Mending pass over a WIDER set of targets: the player's equipped Mending gear
 * plus the barding of the horse they are riding and any owned pets in range. The selection rule is
 * vanilla's, unchanged -- one damaged Mending item picked at random takes as much of the orb as it
 * can hold, then whatever XP is left repeats. A pet's armor is therefore not a special case with
 * its own economy; it is simply one more candidate, behaving exactly as if the player were wearing
 * it. Shared by {@link HorseArmorEnchantHandler} (which owns the single
 * {@code PlayerXpEvent.PickupXp} subscription this is driven from) and, through the wolf-target
 * step below, {@link WolfArmorEnchantHandler}'s Mending coverage and registered optional-module
 * providers -- there is deliberately only
 * ONE subscriber calling {@link #distribute}, because two independent distributions over
 * overlapping target sets in the same tick would double-consume the orb's XP.
 *
 * <h3>Eligible targets (per WC-01 spec §4) -- asymmetric on purpose</h3>
 * <ul>
 *   <li>every damaged Mending stack in {@link Player#getAllSlots()} -- no radius, it's the player.</li>
 *   <li>the player's <b>ridden</b> horse's barding only -- {@code player.getVehicle() instanceof Horse},
 *       never a radius search. A horse the player isn't riding is not "theirs" for this purpose.</li>
 *   <li>nearby <b>owned, tamed</b> wolves' armor, within {@code WOLF_MENDING_SEARCH_RADIUS} -- a
 *       radius search, because wolves roam and aren't tethered to the player like a mount. The
 *       AABB scan behind this only actually runs when the player has a Mending item equipped or
 *       held at all (see the gating section below) -- a lag guard, not an eligibility restriction.
 *       That gate deliberately fires even when the equipped Mending item is at FULL durability --
 *       a fully-repaired Mending item is intentionally the "pet-Mending key": the only way to
 *       tell the game "I'm willing to have XP redirected to a nearby pet" is to be holding or
 *       wearing Mending gear at all, whether or not that specific piece needs anything itself.</li>
 *   <li>targets emitted by registered optional-module providers -- each provider owns its scan
 *       radius and module-specific eligibility, while OO supplies the common Mending/equipped-
 *       Mending/wolf-armor-enchanting gates and identity deduplication.</li>
 * </ul>
 *
 * <h3>Gating (WC-01 follow-up item 1) -- three independent toggles, not one master switch</h3>
 * <p>Earlier, this whole pass rode on {@code HORSE_ARMOR_ENCHANTING_ENABLED} alone, so
 * turning horse-armor enchanting off also reverted the player's OWN multi-piece Mending to
 * vanilla's random single-pick -- a coupling that had nothing to do with horses. The three
 * config keys now each control a genuinely independent slice:
 * <ul>
 *   <li>{@code mending.enable} gates the WHOLE pass. False means this method returns
 *       immediately and the orb is left completely untouched for vanilla to handle -- including
 *       the player's own gear, since this pass does not run at all in that state (full vanilla
 *       Mending: one random equipped item, player only; horse/wolf/Shiba Mending fully inert).</li>
 *   <li>{@code horse_armor.enable} additionally gates ONLY the ridden-horse barding target: if
 *       horse armor isn't enchantable, its barding was never legitimately enchanted with Mending
 *       in the first place, so it's excluded from the target list rather than the whole pass.</li>
 *   <li>{@code wolf_armor.enable} additionally gates ONLY the nearby-wolf targets, same
 *       reasoning, unchanged from before this follow-up.</li>
 * </ul>
 * The player's own {@link Player#getAllSlots()} Mending gear is never gated on either armor
 * toggle -- it only depends on {@code mending.enable}.
 *
 * <h3>Algorithm</h3>
 * See {@link #repairVanillaStyle}. It is a faithful re-run of vanilla's
 * {@code ExperienceOrb#repairPlayerItems}, quirks included, over the widened target list.
 *
 * <p><b>History, so it is not "improved" back.</b> An earlier version of this class split each orb
 * evenly across every target and cascaded the remainder to the most-damaged one. It was replaced
 * because it played badly: with only one or two Mending items, a pet permanently took an equal cut
 * of every orb, halving the player's own repair rate, and no single item ever moved enough to feel
 * like progress. Vanilla's "one item takes the whole orb" is the intended feel; do not reintroduce
 * an even split.
 *
 * <h3>Vanilla hand-off</h3>
 * If this pass consumes any XP, it completes the current pickup and cancels the Forge event.
 * {@code ExperienceOrb#playerTouch} returns immediately when that event is cancelled, before its
 * call to {@code repairPlayerItems}; the player's equipped Mending stacks are therefore repaired
 * exclusively by this pass and cannot also receive a second, independent vanilla selection from
 * the same pickup. If the feature is disabled, no targets exist, or no repair can consume XP,
 * this method leaves the event uncancelled and vanilla handles the untouched pickup normally.
 */
public final class MendingDistributor {

    private MendingDistributor() {}

    /** Mirrors {@code OverdueOverhauls}'s own literal (module rule: never a hard import of an external mod's id). */
    private static final String VANILLABACKPORT_MODID = "vanillabackport";

    /**
     * Optional-module providers, keyed for genuine idempotence and intentionally retained across
     * server stops. An integrated-server stop is not followed by another mod-construction pass,
     * so clearing this map would silently disable providers in the next single-player world.
     *
     * <p>This field is self-initializing and touches neither the OO constructor nor config state.
     * That makes a gated {@code invokestatic registerTargetProvider} safe even though Forge runs
     * mod construction through futures and dependency {@code ordering="AFTER"} does not prove the
     * OO constructor has finished: JVM class initialization creates this map before the static
     * registration method can execute.
     */
    private static final Map<String, MendingTargetProvider> TARGET_PROVIDERS = new LinkedHashMap<>();

    /**
     * Registers or replaces one stateless provider under its stable namespaced id.
     *
     * <p>The provider object is retained for the process lifetime. Callers must use a static method
     * reference or stateless singleton and must not capture a player, level, server, entity, or
     * world-scoped cache.
     */
    public static synchronized void registerTargetProvider(String id, MendingTargetProvider provider) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(provider, "provider");
        if (id.isBlank() || id.indexOf(':') <= 0 || id.endsWith(":")) {
            throw new IllegalArgumentException("Mending target provider id must be namespaced: " + id);
        }
        TARGET_PROVIDERS.put(id, provider);
    }

    /**
     * Entry point: called once per {@code PlayerXpEvent.PickupXp}. When this pass spends XP, it
     * completes and cancels vanilla handling for this one merged-orb unit: the genuine leftover is
     * awarded directly, the private merged-unit count is decremented once, and the orb's public
     * per-unit {@link ExperienceOrb#value} is never rewritten. Consequently every later unit keeps
     * its original value and merged orbs have exactly the same XP-plus-repair total as unmerged
     * units.
     */
    public static void distribute(PlayerXpEvent.PickupXp event) {
        // Item 1: this is now the ONE toggle for the whole pass, decoupled from
        // HORSE_ARMOR_ENCHANTING_ENABLED -- see the class javadoc's Gating section. False here
        // means vanilla's own ExperienceOrb#repairPlayerItems handles this orb untouched,
        // including the player's own gear.
        if (!ArmorEnchantConfig.MENDING_ENABLED.get()) return;

        Player player = event.getEntity();
        if (player.level().isClientSide()) return;

        int budget = event.getOrb().value;
        if (budget <= 0) return;

        // Item 3a: a single pass over the player's own slots does double duty -- it both
        // collects this pickup's damaged-and-mendable targets AND establishes whether the
        // player has a Mending-enchanted item EQUIPPED OR HELD, damaged or not. Note that
        // Player#getAllSlots() is only the two hands plus the four armor slots -- it is NOT the
        // player's whole inventory -- so this is a narrower gate than "possesses Mending" would
        // suggest; the flag is named for exactly that scope. That equipped-Mending flag (not
        // "already has a damaged item", the previous gate) is what the wolf AABB scan below is
        // gated on: a player standing next to their wolf with full-durability Mending gear
        // equipped must still be able to top off the wolf's armor. Folding both into one six-slot
        // loop keeps this genuinely cheap. ExperienceOrb#playerTouch sets takeXpDelay to 2 and
        // Player decrements it once per tick, so one player can trigger at most one pickup pass
        // every two ticks even when many orb entities are waiting nearby.
        boolean playerHasMendingEquipped = false;
        List<MendingTarget> targets = new ArrayList<>();
        Set<ItemStack> seenStacks = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ItemStack stack : player.getAllSlots()) {
            if (stack.getEnchantmentLevel(Enchantments.MENDING) > 0) {
                playerHasMendingEquipped = true;
            }
            addTarget(targets, seenStacks, MendingTarget.of(stack));
        }

        // Item 1: the ridden-horse barding target is additionally gated on
        // HORSE_ARMOR_ENCHANTING_ENABLED -- if horse armor isn't enchantable at all, its
        // barding was never a legitimate Mending target to begin with.
        if (ArmorEnchantConfig.HORSE_ARMOR_ENCHANTING_ENABLED.get() && player.getVehicle() instanceof Horse horse) {
            ItemStack barding = HorseArmorEnchantHandler.getHorseArmor(horse);
            addTarget(targets, seenStacks, MendingTarget.of(barding));
        }

        // Item 3a: gate on EQUIPPED MENDING (playerHasMendingEquipped), not on the target list
        // being non-empty -- that's what lets a player with full-durability Mending gear
        // equipped still mend a damaged wolf. This deliberately still runs the AABB scan while
        // the player's own equipped Mending item is at full durability -- that is intended, not
        // a bug: a fully-repaired Mending item is the "pet-Mending key" (see class javadoc). The
        // cheap ordering is preserved: this flag cost nothing extra (same loop as target
        // collection above), so the AABB query only ever runs for a player who could plausibly
        // have something to contribute; a player with no Mending item equipped or held at all is
        // skipped before the entity search regardless of how many wolves are nearby.
        if (playerHasMendingEquipped && ArmorEnchantConfig.WOLF_ARMOR_ENCHANTING_ENABLED.get()) {
            double radius = ArmorEnchantConfig.WOLF_MENDING_SEARCH_RADIUS.get();
            if (radius > 0.0 && ModList.get().isLoaded(VANILLABACKPORT_MODID)) {
                for (Wolf wolf : getNearbyOwnedWolves(player, radius)) {
                    // WolfArmorEnchantHandler.getWolfArmor(Wolf) is the ONLY place that touches
                    // VanillaBackport's WolfArmorItem class; that reference is resolved lazily
                    // by the JVM on first invocation of THIS line, which never executes unless
                    // the ModList check above already passed -- same gated-call pattern
                    // OverdueOverhauls already uses to reach WolfArmorEnchantHandler.register().
                    ItemStack wolfArmor = WolfArmorEnchantHandler.getWolfArmor(wolf);
                    addTarget(targets, seenStacks, MendingTarget.of(wolfArmor));
                }
            }

            // Optional providers run their own scan, but the radius is NOT theirs to choose: when
            // this module is present it is the single source of truth for pet-armor Mending range,
            // so a provider reads WOLF_MENDING_SEARCH_RADIUS above rather than a key of its own
            // (Building Bridges' Shiba provider does exactly this; its own SHIBA_MENDING_SEARCH_
            // RADIUS is fallback-only, for the build where this module is absent entirely).
            // Providers also sit behind OO's equipped-Mending and wolf-armor-enchanting gates,
            // which every pet-armor target must satisfy.
            for (MendingTargetProvider provider : targetProvidersSnapshot()) {
                provider.collectTargets(player, target -> addTarget(targets, seenStacks, target));
            }
        }

        if (targets.isEmpty()) return; // nothing of ours to do -- vanilla handles this orb untouched

        int consumed = repairVanillaStyle(targets, budget, player.getRandom());
        if (consumed > 0) {
            finishCurrentPickup(event, budget - consumed);
        }
    }

    /**
     * Reproduces vanilla {@code ExperienceOrb#repairPlayerItems} over the widened target list.
     *
     * <p>Vanilla picks ONE damaged Mending item at random, sinks as much of the orb into it as it
     * can absorb, then repeats with whatever XP is left. That is deliberately NOT an even split:
     * one item visibly jumps per orb. An earlier version of this class split the orb evenly across
     * every target and cascaded the remainder, which with only one or two Mending items meant a
     * pet permanently halved the player's own repair rate and nothing ever moved much -- the
     * reason this was reverted to vanilla's shape.
     *
     * <p>Two vanilla quirks are reproduced ON PURPOSE, because the whole point is that a pet's
     * armor behaves exactly like a Mending item the player is wearing:
     * <ul>
     *   <li>the repair amount is sized from the orb's FULL per-unit value every round, not from
     *       the XP still unspent ({@code ExperienceOrb.java}: {@code this.value * ratio}, not
     *       {@code p_147094_ * ratio});</li>
     *   <li>durability is converted back to XP with a hardcoded {@code / 2}
     *       ({@code durabilityToXp}), NOT with the item's own {@code getXpRepairRatio()} -- so a
     *       modded ratio is asymmetric in vanilla too.</li>
     * </ul>
     * "Fixing" either one would make pet armor behave differently from worn armor, which is the
     * one thing this method exists to avoid.
     *
     * @return the XP actually consumed; the caller awards the remainder to the player.
     */
    private static int repairVanillaStyle(List<MendingTarget> targets, int orbValue, RandomSource random) {
        List<MendingTarget> pool = new ArrayList<>(targets);
        int consumed = 0;

        while (consumed < orbValue && !pool.isEmpty()) {
            MendingTarget target = pool.get(random.nextInt(pool.size()));
            ItemStack stack = target.stack();
            int damage = stack.getDamageValue();

            // Vanilla quirk 1: sized from orbValue, not from (orbValue - consumed).
            int repair = Math.min((int) (orbValue * stack.getXpRepairRatio()), damage);
            if (repair <= 0) {
                // DELIBERATE DIVERGENCE FROM VANILLA -- do not "correct" this to match.
                // Reachable only when a mod overrides getXpRepairRatio() low enough that
                // (int)(orbValue * ratio) floors to 0. Vanilla handles that by applying the
                // zero-durability repair and recursing with its XP unchanged, i.e. with a
                // completely unchanged state -- an infinite recursion ending in StackOverflowError
                // (ExperienceOrb.java: `return j > 0 ? this.repairPlayerItems(player, j) : 0`,
                // where j == the xp it was already called with). Vanilla never hits it because its
                // own ratio is 2.0. Reproducing a crash is not "faithful", so this target is
                // dropped instead and the remaining ones still get their chance; any XP nothing
                // can absorb is awarded to the player as normal.
                pool.remove(target);
                continue;
            }

            int newDamage = damage - repair;
            stack.setDamageValue(newDamage);
            target.afterRepair().afterRepair(damage, newDamage);

            // Vanilla quirk 2: durabilityToXp is a flat /2, independent of xpRepairRatio.
            consumed += repair / 2;

            // Vanilla re-queries with an isDamaged() filter each round, so a still-damaged item
            // stays eligible and a fully repaired one drops out. Note repair/2 can be 0 for a
            // 1-durability repair; the loop still terminates because damage strictly decreases.
            if (newDamage <= 0) pool.remove(target);
        }

        return Math.min(consumed, orbValue);
    }

    private static synchronized List<MendingTargetProvider> targetProvidersSnapshot() {
        return List.copyOf(TARGET_PROVIDERS.values());
    }

    /**
     * Adds only damaged Mending stacks and deduplicates by object identity. {@link ItemStack}
     * deliberately has identity equality in 1.20.1, so reference comparison is the correct test:
     * two distinct but identical-looking stacks remain two targets, while the same equipped stack
     * emitted twice can never consume two shares.
     */
    private static void addTarget(List<MendingTarget> targets, Set<ItemStack> seenStacks, MendingTarget target) {
        if (target != null && isMendable(target.stack()) && seenStacks.add(target.stack())) {
            targets.add(target);
        }
    }

    /** Completes exactly the unit whose Forge pickup event is currently being dispatched. */
    private static void finishCurrentPickup(PlayerXpEvent.PickupXp event, int leftover) {
        Player player = event.getEntity();
        ExperienceOrb orb = event.getOrb();

        // ExperienceOrb#playerTouch returns immediately when this cancelable event is canceled,
        // so reproduce its post-event bookkeeping exactly once for the current unit. Crucially,
        // value remains untouched: count is the number of merged units, while value belongs to
        // every one of those units.
        event.setCanceled(true);
        player.takeXpDelay = 2;
        player.take(orb, 1);
        if (leftover > 0) player.giveExperiencePoints(leftover);

        // orb.count is reached through an AccessTransformer (see META-INF/accesstransformer.cfg),
        // so these are plain field reads/writes on the pickup tick path -- no interface dispatch,
        // and no dependence on a mixin annotation surviving reobfuscation.
        int remainingUnits = orb.count - 1;
        orb.count = remainingUnits;
        if (remainingUnits == 0) orb.discard();
    }

    private static boolean isMendable(ItemStack stack) {
        return !stack.isEmpty()
                && stack.isDamaged()
                && stack.getEnchantmentLevel(Enchantments.MENDING) > 0;
    }

    /**
     * Item 3c REVISED: no memoisation. {@code ExperienceOrb#playerTouch} sets a 2-tick pickup
     * delay that {@link Player} decrements once per tick, so a single player can pick up at most
     * one orb every 2 ticks -- there is no realistic same-tick multi-orb burst for a
     * per-(player, tick) wolf-list cache to actually save work on. An earlier version of this
     * method cached the scanned {@link Wolf} list keyed by (player UUID, game time); that cache
     * held strong {@code Wolf} references -- and therefore strong references to that wolf's
     * whole world -- indefinitely across integrated-server world reloads, which is a real static
     * leak for a memo with essentially no hit path. Scanning fresh on every call is simpler and
     * correct.
     *
     * <p>Liveness is filtered inline via the query predicate ({@code isAlive()}) rather than
     * afterwards, so a dead or removed wolf is never even added to the result list.
     */
    private static List<Wolf> getNearbyOwnedWolves(Player player, double radius) {
        UUID ownerId = player.getUUID();
        return player.level().getEntitiesOfClass(
                Wolf.class,
                player.getBoundingBox().inflate(radius),
                // Item 3b: owner-only is a HARD invariant, deliberately never loosened to "any
                // tamed wolf nearby". A player must never be able to mend someone else's wolf's
                // armor just by standing near it and picking up XP.
                wolf -> wolf.isAlive() && wolf.isTame() && ownerId.equals(wolf.getOwnerUUID()));
    }
}
