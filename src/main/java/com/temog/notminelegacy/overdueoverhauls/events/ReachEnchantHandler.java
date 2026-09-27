package com.temog.notminelegacy.overdueoverhauls.events;

import com.google.common.collect.Multimap;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.config.ReachEnchantConfig;
import com.temog.notminelegacy.overdueoverhauls.registry.OOEnchantments;

import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraftforge.common.ForgeMod;
import net.minecraftforge.event.ItemAttributeModifierEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.UUID;

/**
 * Applies the Reach enchantment as attribute modifiers on {@link ForgeMod#BLOCK_REACH} and
 * {@link ForgeMod#ENTITY_REACH} while the tool is in the main hand — the same channel Aether's
 * Valkyrie tools use, so vanilla and Forge's reach checks (client pick, server range validation)
 * all see it without any patching.
 *
 * <p><b>Stacking.</b> The modifiers are {@code ADDITION}, added <em>alongside</em> whatever the
 * tool already carries, never in place of it: a Valkyrie pickaxe (+3.5) with Reach II (+2) reaches
 * +5.5 in total. The two UUIDs below are unique to this enchantment; a modifier that reuses an
 * existing UUID on the same attribute would collapse into it (the multimap keys equality on UUID)
 * and the player attribute map throws on a duplicate id.
 *
 * <p><b>Cap.</b> The item's total reach bonus — every {@code ADDITION} modifier already on the
 * stack for that attribute, plus this enchantment — is held to
 * {@link ReachEnchantConfig#maxTotalReachBonus()}. Only the enchantment's share is trimmed; the
 * tool's own reach is never reduced, and a tool already at or over the cap simply gains nothing
 * from the enchantment. Block reach and attack range are capped independently.
 *
 * <p>This handler runs at {@link EventPriority#LOWEST} so that reach added by other listeners
 * (including cross-mod bridges) is already in the multimap when the headroom is measured.
 * {@code MULTIPLY_*} modifiers are not counted — no reach provider in the pack uses them.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ReachEnchantHandler {

    public static final UUID BLOCK_REACH_MODIFIER_UUID =
            UUID.fromString("0cfc8f29-03d0-4a7a-944b-96255fa8885f");
    public static final UUID ATTACK_RANGE_MODIFIER_UUID =
            UUID.fromString("f9242d79-156b-4c08-b4ee-89428e2561f8");

    private ReachEnchantHandler() {
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onItemAttributes(ItemAttributeModifierEvent event) {
        if (event.getSlotType() != EquipmentSlot.MAINHAND) return;
        if (!OOEnchantments.REACH.isPresent()) return;

        ItemStack stack = event.getItemStack();
        if (stack.isEmpty() || !stack.isEnchanted()) return;

        Enchantment reach = OOEnchantments.REACH.get();
        // Sourcing already limits Reach to tools; this keeps a command/creative-anvil Reach book
        // on, say, a sword inert instead of quietly working there.
        if (!reach.category.canEnchant(stack.getItem())) return;

        int level = EnchantmentHelper.getTagEnchantmentLevel(reach, stack);
        if (level <= 0) return;

        addCapped(event, ForgeMod.BLOCK_REACH.get(), BLOCK_REACH_MODIFIER_UUID,
                "Reach enchantment block reach", level);
        addCapped(event, ForgeMod.ENTITY_REACH.get(), ATTACK_RANGE_MODIFIER_UUID,
                "Reach enchantment attack range", level);
    }

    private static void addCapped(ItemAttributeModifierEvent event, Attribute attribute,
                                  UUID id, String name, int level) {
        double headroom = ReachEnchantConfig.maxTotalReachBonus()
                - existingBonus(event.getModifiers(), attribute);
        double bonus = Math.min(level, headroom);
        if (bonus <= 0.0D) return;

        event.addModifier(attribute,
                new AttributeModifier(id, name, bonus, AttributeModifier.Operation.ADDITION));
    }

    /** Net {@code ADDITION} reach the stack already carries on {@code attribute}. */
    private static double existingBonus(Multimap<Attribute, AttributeModifier> modifiers,
                                        Attribute attribute) {
        double total = 0.0D;
        for (AttributeModifier modifier : modifiers.get(attribute)) {
            if (modifier.getOperation() == AttributeModifier.Operation.ADDITION) {
                total += modifier.getAmount();
            }
        }
        return total;
    }
}
