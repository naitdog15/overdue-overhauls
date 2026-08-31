package com.temog.notminelegacy.overdueoverhauls.config;

import com.mojang.logging.LogUtils;
import net.minecraft.world.item.enchantment.EnchantmentCategory;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import org.slf4j.Logger;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Forge COMMON config for horse armor and wolf armor enchanting.
 * Registered in {@link com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls}.
 *
 * <p>This class is the config surface only. The actual per-enchantment sourcing decision
 * (deny/allow/known-good/category) is made by
 * {@link com.temog.notminelegacy.overdueoverhauls.enchant.ArmorEnchantRegistry}, which reads
 * the values defined here.
 */
public final class ArmorEnchantConfig {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ArmorEnchantConfig() {}

    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();
    public  static final ForgeConfigSpec SPEC;

    /**
     * ARMOR_FEET admits Frost Walker / Soul Speed / Depth Strider onto horse and wolf armor;
     * ARMOR_HEAD admits Respiration. Aqua Affinity rides in on Respiration's coat-tails (same
     * category) and Swift Sneak would ride in on nothing here (it's ARMOR_LEGS, still closed) —
     * both are provably inert on a horse/wolf (see WC-01 MASTER-VERDICT-TABLE §b.2, AMB-1) and are
     * excluded via {@link #DEFAULT_DENY} instead of by narrowing the category, which is exactly
     * why the per-enchantment deny list exists rather than relying on categories alone.
     */
    private static final List<String> DEFAULT_CATEGORIES =
            List.of("ARMOR", "ARMOR_CHEST", "ARMOR_FEET", "ARMOR_HEAD", "BREAKABLE", "WEARABLE", "VANISHABLE");

    private static final List<String> DEFAULT_DENY =
            List.of("minecraft:aqua_affinity", "minecraft:swift_sneak");

    private static final List<String> DEFAULT_ALLOW = List.of();

    // ── Horse armor ───────────────────────────────────────────────────────

    public static final ForgeConfigSpec.BooleanValue HORSE_ARMOR_ENCHANTING_ENABLED;

    public static final ForgeConfigSpec.IntValue HORSE_LEATHER_MAX_DAMAGE;
    public static final ForgeConfigSpec.IntValue HORSE_IRON_MAX_DAMAGE;
    public static final ForgeConfigSpec.IntValue HORSE_GOLD_MAX_DAMAGE;
    public static final ForgeConfigSpec.IntValue HORSE_DIAMOND_MAX_DAMAGE;

    public static final ForgeConfigSpec.IntValue HORSE_LEATHER_ENCHANTABILITY;
    public static final ForgeConfigSpec.IntValue HORSE_IRON_ENCHANTABILITY;
    public static final ForgeConfigSpec.IntValue HORSE_GOLD_ENCHANTABILITY;
    public static final ForgeConfigSpec.IntValue HORSE_DIAMOND_ENCHANTABILITY;

    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> HORSE_ALLOWED_CATEGORIES;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> HORSE_ENCHANT_DENY;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> HORSE_ENCHANT_ALLOW;
    public static final ForgeConfigSpec.BooleanValue HORSE_REQUIRE_CAN_ENCHANT;

    // ── Wolf armor ────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.BooleanValue WOLF_ARMOR_ENCHANTING_ENABLED;
    public static final ForgeConfigSpec.IntValue WOLF_ARMOR_ENCHANTABILITY;
    public static final ForgeConfigSpec.DoubleValue WOLF_MENDING_SEARCH_RADIUS;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> WOLF_ALLOWED_CATEGORIES;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> WOLF_ENCHANT_DENY;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> WOLF_ENCHANT_ALLOW;
    public static final ForgeConfigSpec.BooleanValue WOLF_REQUIRE_CAN_ENCHANT;

    // ── Mending even-dispersal ────────────────────────────────────────────
    //
    // Its own top-level section, deliberately separate from horse_armor.enable and
    // wolf_armor.enable -- see MendingDistributor's class javadoc for the full three-way
    // gating story (WC-01 follow-up item 1). Turning horse or wolf armor enchanting off no
    // longer reverts the player's OWN multi-piece Mending to vanilla's random single-pick;
    // it only removes that one target from the dispersal. Named "enable" rather than the
    // earlier "even_dispersal" -- that name read as "turn fairness off" when false actually
    // disables ALL extended-target Mending (horse, wolf, Shiba go fully inert).

    public static final ForgeConfigSpec.BooleanValue MENDING_ENABLED;

    static {
        // ── Horse armor section ───────────────────────────────────────────
        BUILDER.comment("Enchanting support for vanilla horse armor.").push("horse_armor");

        HORSE_ARMOR_ENCHANTING_ENABLED = BUILDER
                .comment("Master toggle. When false, horse armor reverts to vanilla (unenchantable, no durability).")
                .define("enable", true);

        BUILDER.comment("Max durability per tier (mirrors the equivalent chestplate).").push("durability");
        HORSE_LEATHER_MAX_DAMAGE  = BUILDER.comment("Leather horse armor.  Default: 80")
                .defineInRange("leather", 80, 1, 10000);
        HORSE_IRON_MAX_DAMAGE     = BUILDER.comment("Iron horse armor.     Default: 240")
                .defineInRange("iron",   240, 1, 10000);
        HORSE_GOLD_MAX_DAMAGE     = BUILDER.comment("Gold horse armor.     Default: 112")
                .defineInRange("gold",   112, 1, 10000);
        HORSE_DIAMOND_MAX_DAMAGE  = BUILDER.comment("Diamond horse armor.  Default: 360")
                .defineInRange("diamond",360, 1, 10000);
        BUILDER.pop();

        BUILDER.comment("Enchantability per tier (mirrors the equivalent armor material).").push("enchantability");
        HORSE_LEATHER_ENCHANTABILITY  = BUILDER.comment("Leather. Default: 15")
                .defineInRange("leather", 15, 1, 100);
        HORSE_IRON_ENCHANTABILITY     = BUILDER.comment("Iron.    Default: 9")
                .defineInRange("iron",     9, 1, 100);
        HORSE_GOLD_ENCHANTABILITY     = BUILDER.comment("Gold.    Default: 25")
                .defineInRange("gold",    25, 1, 100);
        HORSE_DIAMOND_ENCHANTABILITY  = BUILDER.comment("Diamond. Default: 10")
                .defineInRange("diamond", 10, 1, 100);
        BUILDER.pop();

        HORSE_ALLOWED_CATEGORIES = BUILDER
                .comment("EnchantmentCategory names allowed at the enchanting table for horse armor.",
                         "Valid vanilla values: ARMOR, ARMOR_CHEST, ARMOR_FEET, ARMOR_HEAD, ARMOR_LEGS,",
                         "BREAKABLE, WEARABLE, VANISHABLE, WEAPON, BOW, FISHING_ROD, TRIDENT, CROSSBOW.",
                         "Modded category names can also be added here (exact registered name, any case).")
                .defineList("allowed_categories", DEFAULT_CATEGORIES, o -> o instanceof String);

        HORSE_ENCHANT_DENY = BUILDER
                .comment("Registry ids (e.g. \"minecraft:aqua_affinity\") that may NEVER be applied to",
                         "horse armor, regardless of category or the enchantment's own canEnchant check.",
                         "Checked before everything else -- wins over allowed_categories and enchant_allow.")
                .defineList("enchant_deny", DEFAULT_DENY, o -> o instanceof String);

        HORSE_ENCHANT_ALLOW = BUILDER
                .comment("Registry ids that may ALWAYS be applied to horse armor, bypassing both the",
                         "category list and the require_can_enchant check below. Lets an admin open one",
                         "specific enchantment without opening its whole category. Checked after enchant_deny.")
                .defineList("enchant_allow", DEFAULT_ALLOW, o -> o instanceof String);

        HORSE_REQUIRE_CAN_ENCHANT = BUILDER
                .comment("When true (default), any enchantment not covered by enchant_deny, enchant_allow,",
                         "or the built-in known-good table must ALSO pass its own canEnchant(stack) check",
                         "before it is allowed on horse armor. This closes the gap where a broad category",
                         "(e.g. BREAKABLE) would otherwise let through a mod enchantment whose own item-type",
                         "check would have refused a HorseArmorItem, leaving it enchantable-but-inert.")
                .define("require_can_enchant", true);

        BUILDER.pop(); // horse_armor

        // ── Wolf armor section ────────────────────────────────────────────
        BUILDER.comment("Enchanting support for VanillaBackport wolf armor (no-op when VB is absent).").push("wolf_armor");

        WOLF_ARMOR_ENCHANTING_ENABLED = BUILDER
                .comment("Master toggle. When false, wolf armor reverts to vanilla VB behaviour (unenchantable).")
                .define("enable", true);

        WOLF_ARMOR_ENCHANTABILITY = BUILDER
                .comment("Enchantability of wolf armor (armadillo scute = biological/leather tier). Default: 15")
                .defineInRange("enchantability", 15, 1, 100);

        WOLF_MENDING_SEARCH_RADIUS = BUILDER
                .comment("Radius in blocks within which a tamed wolf's armor can receive Mending XP",
                         "when its owner picks up an XP orb. Default: 16.0")
                .defineInRange("mendingSearchRadius", 16.0, 1.0, 128.0);

        WOLF_ALLOWED_CATEGORIES = BUILDER
                .comment("EnchantmentCategory names allowed at the enchanting table for wolf armor.",
                         "Same valid values as horse armor above.")
                .defineList("allowed_categories", DEFAULT_CATEGORIES, o -> o instanceof String);

        WOLF_ENCHANT_DENY = BUILDER
                .comment("Same semantics as horse_armor.enchant_deny above, applied to wolf armor.")
                .defineList("enchant_deny", DEFAULT_DENY, o -> o instanceof String);

        WOLF_ENCHANT_ALLOW = BUILDER
                .comment("Same semantics as horse_armor.enchant_allow above, applied to wolf armor.")
                .defineList("enchant_allow", DEFAULT_ALLOW, o -> o instanceof String);

        WOLF_REQUIRE_CAN_ENCHANT = BUILDER
                .comment("Same semantics as horse_armor.require_can_enchant above, applied to wolf armor.")
                .define("require_can_enchant", true);

        BUILDER.pop(); // wolf_armor

        // ── Mending even-dispersal section ────────────────────────────────
        BUILDER.comment("Even-dispersal Mending XP distribution -- see MendingDistributor. When",
                         "mending.enable is false, extended-target (horse/wolf/Shiba) Mending is inert.")
                .push("mending");

        MENDING_ENABLED = BUILDER
                .comment("Master toggle for the WHOLE even-dispersal Mending pass. When FALSE, Mending is",
                         "fully vanilla: one random equipped item on the player only, and horse/wolf/Shiba",
                         "Mending is completely inert (no barding or pet armor ever gets repaired). When",
                         "TRUE (default), the player's own Mending gear always participates in the even",
                         "split; the ridden-horse barding target additionally requires horse_armor.enable,",
                         "and the nearby-wolf targets additionally require wolf_armor.enable -- so turning",
                         "either armor type's enchanting off only removes that one target from the split",
                         "rather than reverting everything to vanilla.",
                         "Default: true")
                .define("enable", true);

        BUILDER.pop(); // mending

        SPEC = BUILDER.build();
    }
    // NOTE: onConfigLoad is deliberately NOT self-registered from this static initializer.
    // Doing so would need FMLJavaModLoadingContext.get(), which is only valid while this mod's
    // loading threadlocal is set. That holds *today* purely because the first reference to this
    // class happens to be ArmorEnchantConfig.SPEC inside OverdueOverhauls' constructor -- but the
    // horse/wolf armor mixins also reference this class, so any future call path that touches a
    // config value before mod construction would run this initializer outside the loading context
    // and throw ExceptionInInitializerError, killing the entire config class rather than failing
    // gracefully. It is registered from OverdueOverhauls' constructor instead, next to the
    // registerConfig call it belongs with, which is this codebase's established pattern.

    // ── Category cache ───────────────────────────────────────────────────
    //
    // isHorseArmorCategoryAllowed / isWolfArmorCategoryAllowed are consulted once per candidate
    // enchantment per enchanting-table roll AND per anvil tick -- a genuine hot path. Re-parsing
    // the whole config list (allocating a fresh EnumSet) on every call was wasteful; the parsed
    // result is cached here and only re-derived when the config actually (re)loads.

    private static volatile Set<EnchantmentCategory> horseCategoryCache;
    private static volatile Set<EnchantmentCategory> wolfCategoryCache;

    /**
     * Invalidates the cached category sets whenever this spec (re)loads, so an in-game config
     * edit takes effect without a restart. Listening on the {@link ModConfigEvent} parent type
     * deliberately catches both {@code Loading} and {@code Reloading}.
     *
     * <p>This listener sits on the shared mod event bus, so it fires for every config
     * OverdueOverhauls registers -- the spec-identity check keeps it a no-op for the others.
     */
    public static void onConfigLoad(final ModConfigEvent event) {
        if (event.getConfig().getSpec() == SPEC) {
            horseCategoryCache = null;
            wolfCategoryCache = null;
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /**
     * Parses a config string list into {@link EnchantmentCategory} values.
     *
     * <p>Compares against each registered category's {@link EnchantmentCategory#name()} verbatim
     * first. This matters for modded categories: {@link EnchantmentCategory} is a Forge
     * {@code IExtensibleEnum}, and a mod's {@code create()}d constant keeps the exact (usually
     * lowercase snake_case) string it was created with -- e.g. {@code "straddleboard"},
     * {@code "twilightforest_block_and_chain"}. Force-uppercasing before any comparison meant
     * {@code valueOf} always threw for these and the entry was silently dropped. The uppercase
     * {@code valueOf} attempt is kept only as a fallback for hand-typed vanilla names.
     */
    public static Set<EnchantmentCategory> parseCategories(List<? extends String> names) {
        Set<EnchantmentCategory> result = EnumSet.noneOf(EnchantmentCategory.class);
        for (String raw : names) {
            String name = raw.trim();
            EnchantmentCategory exact = null;
            for (EnchantmentCategory candidate : EnchantmentCategory.values()) {
                if (candidate.name().equals(name)) {
                    exact = candidate;
                    break;
                }
            }
            if (exact != null) {
                result.add(exact);
                continue;
            }
            try {
                result.add(EnchantmentCategory.valueOf(name.toUpperCase()));
            } catch (IllegalArgumentException e) {
                LOGGER.warn("[OverdueOverhauls] Unknown EnchantmentCategory in config: '{}', skipping.", name);
            }
        }
        return result;
    }

    public static boolean isHorseArmorCategoryAllowed(EnchantmentCategory cat) {
        Set<EnchantmentCategory> cache = horseCategoryCache;
        if (cache == null) {
            cache = parseCategories(HORSE_ALLOWED_CATEGORIES.get());
            horseCategoryCache = cache;
        }
        return cache.contains(cat);
    }

    public static boolean isWolfArmorCategoryAllowed(EnchantmentCategory cat) {
        Set<EnchantmentCategory> cache = wolfCategoryCache;
        if (cache == null) {
            cache = parseCategories(WOLF_ALLOWED_CATEGORIES.get());
            wolfCategoryCache = cache;
        }
        return cache.contains(cat);
    }

    public static int horseMaxDamage(int protection) {
        if (protection >= 11) return HORSE_DIAMOND_MAX_DAMAGE.get();
        if (protection >= 7)  return HORSE_GOLD_MAX_DAMAGE.get();
        if (protection >= 5)  return HORSE_IRON_MAX_DAMAGE.get();
        return HORSE_LEATHER_MAX_DAMAGE.get();
    }

    public static int horseEnchantability(int protection) {
        if (protection >= 11) return HORSE_DIAMOND_ENCHANTABILITY.get();
        if (protection >= 7)  return HORSE_GOLD_ENCHANTABILITY.get();
        if (protection >= 5)  return HORSE_IRON_ENCHANTABILITY.get();
        return HORSE_LEATHER_ENCHANTABILITY.get();
    }
}
