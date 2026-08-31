package com.temog.notminelegacy.overdueoverhauls.enchant;

import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Set;

/**
 * The single gate brain for "may this enchantment go onto this armor kind" — horse barding and
 * (when VanillaBackport is present) wolf armor. {@code HorseArmorTableEnchantMixin} and
 * {@code WolfArmorTableEnchantMixin} hold no policy of their own; both delegate here.
 *
 * <p>This is a <b>sourcing</b> policy only — it governs the enchanting table and (for free, since
 * both share {@code Enchantment#canEnchant}) the anvil. It does not and cannot prevent an
 * enchantment reaching horse/wolf armor via a loot table's {@code enchant_randomly} with an
 * explicit list, {@code SetEnchantmentsFunction}, the creative anvil ({@code instabuild} bypasses
 * {@code canEnchant} entirely), or raw NBT. Runtime effects that read enchantment levels off horse
 * or wolf armor must therefore never assume a denied enchantment is absent — they must simply do
 * nothing useful with it, the way vanilla enchantments do nothing useful on items they were never
 * meant for.
 */
public final class ArmorEnchantRegistry {

    private ArmorEnchantRegistry() {}

    public enum ArmorKind { HORSE, WOLF }

    /**
     * Known-good registry ids that are allowed regardless of category or
     * {@code REQUIRE_CAN_ENCHANT}, seeded from
     * {@code reference/session_context/2026-08-27/WC-01/MASTER-VERDICT-TABLE.md} §b.1 (the 14
     * vanilla ALLOW_INERT/IMPLEMENT rows) plus Twilight Forest's two ALLOW_INERT rows from §c.
     * All of these were individually verified against mapped vanilla / decompiled mod source to
     * already reach (or, for Frost Walker/Soul Speed, to be intended to reach once the matching
     * runtime hook exists) a horse's or wolf's real {@code EquipmentSlot.CHEST} stack.
     *
     * <p>Deliberately id-only — a {@link ResourceLocation} string literal, never a hard import of
     * another mod's or module's class. An absent mod simply never registers the id, so it's never
     * looked up and never matches; that miss <em>is</em> the "is that mod installed" check (project
     * dependency rule: cross-module/cross-mod references must not classload the other side).
     */
    private static final Set<String> KNOWN_GOOD = Set.of(
            "minecraft:protection",
            "minecraft:fire_protection",
            "minecraft:blast_protection",
            "minecraft:projectile_protection",
            "minecraft:thorns",
            "minecraft:unbreaking",
            "minecraft:mending",
            "minecraft:vanishing_curse",
            "minecraft:binding_curse",
            "minecraft:feather_falling",
            "minecraft:depth_strider",
            "minecraft:respiration",
            "minecraft:frost_walker",
            "minecraft:soul_speed",
            "twilightforest:fire_react",
            "twilightforest:chill_aura"
    );

    /**
     * Reentrancy guard for the {@code REQUIRE_CAN_ENCHANT} step (resolution order step 4).
     *
     * <p><b>Why this exists — read before "simplifying" it away.</b> Step 4 must confirm that an
     * enchantment not otherwise covered by deny/allow/known-good also thinks it belongs on the
     * stack, by calling {@link Enchantment#canEnchant(ItemStack)}. For any enchantment that hasn't
     * overridden that method (the default implementation, and therefore the overwhelming majority
     * of enchantments including every vanilla one), the call chain is:
     * <pre>
     * Enchantment.canEnchant(stack)
     *   -&gt; canApplyAtEnchantingTable(stack)              (Enchantment.java:114-147, the default body)
     *     -&gt; IForgeItemStack's canApplyAtEnchantingTable  (IForgeItemStack.java:161-163, delegates to the item)
     *       -&gt; HorseArmorItem/WolfArmorItem's canApplyAtEnchantingTable override (our table mixin)
     *         -&gt; ArmorEnchantRegistry.isAllowed(...)
     *           -&gt; back to Enchantment.canEnchant(stack) — infinite recursion / StackOverflowError.
     * </pre>
     * Setting this flag immediately before the deliberate {@code canEnchant} call, and having the
     * table mixin check {@link #isReentrantCanEnchantCheck()} <em>first, before anything else</em>
     * (returning the raw {@code enchantment.category.canEnchant(stack.getItem())} answer instead
     * of calling back into this registry), breaks the cycle while still letting a genuine
     * overridden {@code canEnchant} (Supplementaries' Stasis, {@code DigDurabilityEnchantment},
     * etc.) run and answer normally on the way back out.
     */
    private static final ThreadLocal<Boolean> CHECKING_CAN_ENCHANT = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** See {@link #CHECKING_CAN_ENCHANT}. The table mixins must check this before any other logic. */
    public static boolean isReentrantCanEnchantCheck() {
        return Boolean.TRUE.equals(CHECKING_CAN_ENCHANT.get());
    }

    /**
     * Resolution order, first match wins:
     * <ol>
     *   <li>config deny list contains the id → {@code false}</li>
     *   <li>config allow list contains the id → {@code true}</li>
     *   <li>{@link #KNOWN_GOOD} contains the id → {@code true}</li>
     *   <li>category allow-list, AND (if {@code REQUIRE_CAN_ENCHANT}) the enchantment's own
     *       {@code canEnchant} check via the {@link #CHECKING_CAN_ENCHANT} reentrancy guard</li>
     * </ol>
     */
    public static boolean isAllowed(ArmorKind kind, Enchantment ench, ItemStack stack) {
        String id = idOf(ench);
        if (id == null) {
            // A live Enchantment instance with no registry entry shouldn't happen; fall back to
            // the raw category answer rather than let a null id silently match nothing below.
            return ench.category.canEnchant(stack.getItem());
        }

        if (isDenied(kind, id)) return false;
        if (isAllowListed(kind, id)) return true;
        if (KNOWN_GOOD.contains(id)) return true;

        if (!isCategoryAllowed(kind, ench)) return false;

        if (!requireCanEnchant(kind)) return true;

        CHECKING_CAN_ENCHANT.set(Boolean.TRUE);
        try {
            return ench.canEnchant(stack);
        } finally {
            CHECKING_CAN_ENCHANT.set(Boolean.FALSE);
        }
    }

    private static boolean isDenied(ArmorKind kind, String id) {
        return (kind == ArmorKind.HORSE
                ? ArmorEnchantConfig.HORSE_ENCHANT_DENY
                : ArmorEnchantConfig.WOLF_ENCHANT_DENY).get().contains(id);
    }

    private static boolean isAllowListed(ArmorKind kind, String id) {
        return (kind == ArmorKind.HORSE
                ? ArmorEnchantConfig.HORSE_ENCHANT_ALLOW
                : ArmorEnchantConfig.WOLF_ENCHANT_ALLOW).get().contains(id);
    }

    private static boolean isCategoryAllowed(ArmorKind kind, Enchantment ench) {
        return kind == ArmorKind.HORSE
                ? ArmorEnchantConfig.isHorseArmorCategoryAllowed(ench.category)
                : ArmorEnchantConfig.isWolfArmorCategoryAllowed(ench.category);
    }

    private static boolean requireCanEnchant(ArmorKind kind) {
        return (kind == ArmorKind.HORSE
                ? ArmorEnchantConfig.HORSE_REQUIRE_CAN_ENCHANT
                : ArmorEnchantConfig.WOLF_REQUIRE_CAN_ENCHANT).get();
    }

    private static String idOf(Enchantment ench) {
        ResourceLocation key = ForgeRegistries.ENCHANTMENTS.getKey(ench);
        return key == null ? null : key.toString();
    }
}
