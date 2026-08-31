package com.temog.notminelegacy.overdueoverhauls.compat;

import com.blackgear.vanillabackport.common.level.items.WolfArmorItem;
import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;

import net.minecraft.world.entity.animal.Wolf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.GameRules;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import com.temog.notminelegacy.overdueoverhauls.enchant.MendingDistributor;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Implements enchantment runtime effects for VanillaBackport's wolf armor that VB does NOT
 * already cover on its own.
 *
 * <h3>What VB already does, and why this class no longer re-does it</h3>
 * An earlier version of this class hand-applied Protection and Thorns in a
 * {@code LivingHurtEvent} handler, plus its own durability loss. Both were double-applies: the
 * Protection/Thorns re-implementation duplicated vanilla's own {@code EnchantmentHelper} passes
 * (which already run for wolf armor once it's sitting in a real equipment slot, same as horse
 * barding -- see {@link com.temog.notminelegacy.overdueoverhauls.HorseArmorEnchantHandler}'s
 * class javadoc for the general mechanism), and VanillaBackport's own {@code Wolf} class already
 * implements {@code hurtArmor} correctly, so wolf armor durability needs nothing from us either.
 * Both were deleted per the WC-01 review. Mending is not re-implemented here either: it is
 * covered by {@link com.temog.notminelegacy.overdueoverhauls.enchant.MendingDistributor}, which
 * is driven from {@code HorseArmorEnchantHandler}'s single {@code PlayerXpEvent.PickupXp}
 * subscriber, not from a subscriber in this class -- two independent distributions over
 * overlapping targets in the same tick would double-consume the orb's XP.
 *
 * <p>Registered manually from {@link com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls}
 * only when VanillaBackport is loaded, so this class is never touched when VB is absent.
 */
public final class WolfArmorEnchantHandler {

    private WolfArmorEnchantHandler() {}

    public static void register() {
        MinecraftForge.EVENT_BUS.register(WolfArmorEnchantHandler.class);
    }

    // ── LivingDeathEvent — Curse of Vanishing ────────────────────────────

    /**
     * VanillaBackport's {@code Wolf} has no {@code dropEquipment}-equivalent handling of Curse
     * of Vanishing on its armor slot, so this is genuinely ours to implement.
     */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onWolfDeath(LivingDeathEvent event) {
        if (!ArmorEnchantConfig.WOLF_ARMOR_ENCHANTING_ENABLED.get()) return;
        if (!(event.getEntity() instanceof Wolf wolf)) return;
        if (wolf.level().isClientSide()) return;
        if (wolf.level().getGameRules().getBoolean(GameRules.RULE_KEEPINVENTORY)) return;

        ItemStack armor = getWolfArmor(wolf);
        if (!armor.isEmpty() && EnchantmentHelper.hasVanishingCurse(armor)) {
            armor.setCount(0);
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /**
     * Returns the wolf's armor ItemStack, or {@link ItemStack#EMPTY} if none is equipped. Tries
     * the generic {@link net.minecraft.world.entity.LivingEntity#getAllSlots()} scan first (covers
     * any VB version that puts armor in a real equipment slot), then falls back to reflection on
     * {@code getBodyArmorItem()} for VB versions that expose it as a bespoke accessor instead.
     *
     * <p>Shared with {@link com.temog.notminelegacy.overdueoverhauls.enchant.MendingDistributor},
     * which is why this stays {@code public} even though this class's own remaining subscriber
     * doesn't need it for Mending anymore.
     */
    public static ItemStack getWolfArmor(Wolf wolf) {
        for (ItemStack stack : wolf.getAllSlots()) {
            if (!stack.isEmpty() && stack.getItem() instanceof WolfArmorItem) {
                return stack;
            }
        }
        Method accessor = bodyArmorAccessorFor(wolf.getClass());
        if (accessor != null) {
            try {
                if (accessor.invoke(wolf) instanceof ItemStack stack
                        && !stack.isEmpty()
                        && stack.getItem() instanceof WolfArmorItem) {
                    return stack;
                }
            } catch (ReflectiveOperationException ignored) {}
        }
        return ItemStack.EMPTY;
    }

    /**
     * Per-class cache of the {@code getBodyArmorItem()} fallback accessor.
     *
     * <p>{@link MendingDistributor} calls {@link #getWolfArmor} once per nearby wolf per XP orb, so
     * this sits on a genuinely hot path. Resolving it freshly each time cost a
     * {@code Class#getMethod} lookup on the hit path and — far worse — a fully-constructed
     * {@code NoSuchMethodException}, stack trace and all, on the miss path, which is the
     * <em>common</em> case for any VanillaBackport build that keeps wolf armor in a real equipment
     * slot (where the {@code getAllSlots()} scan above already returned). {@link #ABSENT} is a
     * sentinel standing in for "resolved, and this class genuinely has no such method", so a miss
     * is cached as decisively as a hit and the exception is paid exactly once per wolf class.
     */
    private static final Map<Class<?>, Object> BODY_ARMOR_ACCESSOR = new ConcurrentHashMap<>();

    /** Sentinel for a resolved-but-absent accessor; {@link ConcurrentHashMap} forbids null values. */
    private static final Object ABSENT = new Object();

    private static Method bodyArmorAccessorFor(Class<?> wolfClass) {
        Object cached = BODY_ARMOR_ACCESSOR.computeIfAbsent(wolfClass, c -> {
            try {
                return c.getMethod("getBodyArmorItem");
            } catch (NoSuchMethodException e) {
                return ABSENT;
            }
        });
        return cached == ABSENT ? null : (Method) cached;
    }
}
