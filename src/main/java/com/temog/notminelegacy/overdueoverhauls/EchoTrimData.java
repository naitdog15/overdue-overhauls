package com.temog.notminelegacy.overdueoverhauls;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * Data helpers for the Echo Shard armor trim upgrade.
 * <p>
 * An armor piece can have:
 * <ul>
 *   <li>{@code Echoing = true} — echo pulse applied via smithing table</li>
 *   <li>{@code GlowingTrim = true} — glow ink sac applied via smithing table</li>
 * </ul>
 * The combination of both yields the "Echoing (Glowing)" tier which has
 * stronger visuals and a gameplay detection downside.
 */
public final class EchoTrimData {

    /** NBT tag stored on armor items for the echoing state. */
    public static final String TAG_ECHOING = "Echoing";

    private EchoTrimData() {}

    /**
     * The effective echo tier of an armor piece.
     */
    public enum EchoTier {
        /** No echo shard applied. */
        NONE,
        /** Echo shard applied (pulse only, no glow). */
        ECHOING,
        /** Echo shard + glow ink sac (pulsing emissive + detection downside). */
        ECHOING_GLOWING
    }

    // ── ItemStack helpers ──────────────────────────────────────────────

    /** Returns true if the stack has the Echoing tag set. */
    public static boolean isEchoing(ItemStack stack) {
        return stack.hasTag() && stack.getTag().getBoolean(TAG_ECHOING);
    }

    /** Sets or clears the Echoing tag on a stack. */
    public static void setEchoing(ItemStack stack, boolean echoing) {
        if (echoing) {
            stack.getOrCreateTag().putBoolean(TAG_ECHOING, true);
        } else if (stack.hasTag()) {
            stack.getTag().remove(TAG_ECHOING);
            if (stack.getTag().isEmpty()) {
                stack.setTag(null);
            }
        }
    }

    /** Reads the combined echo tier from an item's NBT. */
    public static EchoTier getTier(ItemStack stack) {
        if (!isEchoing(stack)) return EchoTier.NONE;
        CompoundTag tag = stack.getTag();
        boolean glowing = tag != null
                && tag.getBoolean(
                        com.temog.notminelegacy.overdueoverhauls.events.GlowInkSacHandler.TAG_GLOWING_TRIM);
        return glowing ? EchoTier.ECHOING_GLOWING : EchoTier.ECHOING;
    }

    // ── Player helpers (scan all worn armor) ──────────────────────────

    private static final EquipmentSlot[] ARMOR_SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST,
            EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    /**
     * Returns the highest echo tier across all armor the player is wearing.
     */
    public static EchoTier getPlayerTier(Player player) {
        EchoTier best = EchoTier.NONE;
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            EchoTier t = getTier(player.getItemBySlot(slot));
            if (t.ordinal() > best.ordinal()) {
                best = t;
                if (best == EchoTier.ECHOING_GLOWING) break; // max tier
            }
        }
        return best;
    }
}
