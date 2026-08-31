package com.temog.notminelegacy.overdueoverhauls;

import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;
import com.temog.notminelegacy.overdueoverhauls.enchant.MendingDistributor;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.HorseArmorItem;

import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.PlayerXpEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import net.minecraft.util.Mth;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.SimpleContainer;

/**
 * Implements the runtime effects of enchantments on horse armor that vanilla does NOT already
 * cover on its own.
 *
 * <h3>What vanilla already does, and why this class doesn't re-do it</h3>
 * Horse armor lives in {@link Horse#inventory} (a {@link SimpleContainer}) slot 1, but
 * {@code Horse.updateContainerEquipment} mirrors that slot straight into the real
 * {@link net.minecraft.world.entity.EquipmentSlot#CHEST} slot on every change (equip, load,
 * container-changed callback) via {@code setArmorEquipment}. Once it's sitting in the CHEST
 * slot, vanilla's own damage pipeline -- {@code LivingEntity.getDamageAfterMagicAbsorb} and
 * {@code EnchantmentHelper.doPostHurtEffects} -- already applies Protection (and its Fire/
 * Blast/Projectile variants) and Thorns exactly as it would for any other mob's armor. An
 * earlier version of this class re-implemented both by hand, which silently double-applied
 * them: Protection IV read as ~29% reduction instead of ~16%, and Thorns rolled twice per hit.
 * See WC-01 session-context handover for the full audit trail. Frost Walker and Soul Speed
 * (FEET-only enchantments a horse never populates) and Mending are the only things a horse
 * genuinely needs bespoke code for; Frost Walker/Soul Speed live in a {@code LivingEntity}
 * mixin elsewhere in this module, not here.
 *
 * <h3>What this class DOES own</h3>
 * <ul>
 *   <li><b>Combat durability</b> ({@link #onHorseHurt}) -- genuinely ours to implement, because
 *       {@code LivingEntity.hurtArmor} is an empty stub for every entity except {@link
 *       net.minecraft.world.entity.player.Player}. Mirrors the player rule from
 *       {@code Inventory.hurtArmor}: {@code max(1, floor(rawDamage / 4))}, skipped entirely for
 *       damage that {@link DamageTypeTags#BYPASSES_ARMOR}. Unbreaking is handled automatically
 *       inside {@link ItemStack#hurtAndBreak} -- no special code needed for it.</li>
 *   <li><b>Mending</b> ({@link #onXpPickup}) -- delegated to {@link MendingDistributor}, which
 *       spreads the orb evenly across the player's own Mending gear, the ridden horse's
 *       barding, and any nearby owned wolves' armor. This is also the sole
 *       {@code PlayerXpEvent.PickupXp} subscriber for wolf armor's Mending coverage -- see
 *       {@link MendingDistributor}'s class javadoc for why there is only one.</li>
 *   <li><b>Curse of Vanishing</b> -- {@code AbstractHorse.dropEquipment()} already checks
 *       {@code EnchantmentHelper.hasVanishingCurse} over the entire inventory; no additional
 *       code needed.</li>
 *   <li><b>Curse of Binding</b> -- prevented in the inventory slot by
 *       {@link com.temog.notminelegacy.overdueoverhauls.mixin.common.SlotCurseBindingMixin}.</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class HorseArmorEnchantHandler {

    private HorseArmorEnchantHandler() {}

    // ── LivingHurtEvent — durability only ────────────────────────────────

    /**
     * Fires for every entity that takes damage; filtered to {@link Horse} specifically (not
     * {@code AbstractHorse}) since Donkey/Mule/SkeletonHorse/ZombieHorse can't wear armor at all
     * and a Llama's slot-1 item is a carpet, never a {@link HorseArmorItem}.
     *
     * <p>Reads the RAW event amount -- valid now that this class no longer applies its own
     * Protection reduction beforehand, since that reduction already happened once, upstream,
     * via vanilla's own pipeline before this event ever fires.
     */
    @SubscribeEvent(priority = EventPriority.NORMAL)
    public static void onHorseHurt(LivingHurtEvent event) {
        if (!ArmorEnchantConfig.HORSE_ARMOR_ENCHANTING_ENABLED.get()) return;
        if (!(event.getEntity() instanceof Horse horse)) return;
        if (horse.level().isClientSide()) return;

        DamageSource source = event.getSource();
        if (source.is(DamageTypeTags.BYPASSES_ARMOR)) return;

        ItemStack armor = getHorseArmor(horse);
        if (armor.isEmpty() || !armor.isDamageableItem()) return;

        float rawAmount = event.getAmount();
        if (rawAmount <= 0f) return;

        // Mirrors Inventory.hurtArmor's player rule: divide by 4, never below 1 per piece hit.
        int durDamage = Math.max(1, Mth.floor(rawAmount / 4.0f));
        armor.hurtAndBreak(durDamage, horse, HorseArmorEnchantHandler::onArmorBroken);
    }

    /**
     * Break callback for {@link ItemStack#hurtAndBreak}. Without this, breaking the armor left
     * a ghost: {@code hurtAndBreak} shrinks the stack to zero, but nothing told the horse to
     * re-derive its equipment, so it kept a live {@code CHEST} slot stack and ARMOR attribute
     * modifier from the enchantments that were on the now-gone item (the "ghost-armor exploit"
     * from the WC-01 review). Clearing inventory slot 1 and calling the horse's own (public)
     * {@code containerChanged} -- which virtually dispatches to {@code Horse.updateContainerEquipment}
     * -- makes the horse re-derive both the mirrored CHEST slot and the ARMOR attribute modifier
     * from the now-empty slot, exactly as it would for a manual unequip.
     */
    private static void onArmorBroken(Horse horse) {
        horse.inventory.setItem(1, ItemStack.EMPTY);
        horse.containerChanged(horse.inventory);
    }

    // ── PlayerXpEvent.PickupXp — Mending ──────────────────────────────────

    /**
     * Routes the whole even-dispersal Mending pass through {@link MendingDistributor}. See that
     * class's javadoc for the full target set and algorithm -- this is deliberately the ONLY
     * {@code PlayerXpEvent.PickupXp} subscriber in the horse/wolf armor enchant system, since
     * running the distribution twice per orb (once from here, once from a wolf-side subscriber)
     * would double-consume the orb's XP.
     *
     * <p>{@link EventPriority#LOWEST} is load-bearing: the distributor may cancel the pickup after
     * completing it, so every ordinary subscriber must see the uncancelled event first.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onXpPickup(PlayerXpEvent.PickupXp event) {
        MendingDistributor.distribute(event);
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /**
     * Returns the horse armor ItemStack from slot 1 of the horse's inventory,
     * or {@link ItemStack#EMPTY} if no horse armor is equipped.
     */
    public static ItemStack getHorseArmor(Horse horse) {
        SimpleContainer inv = horse.inventory;
        if (inv == null) return ItemStack.EMPTY;
        ItemStack stack = inv.getItem(1);
        return (stack.getItem() instanceof HorseArmorItem) ? stack : ItemStack.EMPTY;
    }
}
