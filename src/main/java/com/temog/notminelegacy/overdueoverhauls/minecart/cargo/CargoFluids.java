package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUtils;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gameevent.GameEvent;
import org.jetbrains.annotations.Nullable;

/**
 * Buckets and bottles on a cart's hold, the way they work on a cauldron. By item identity, vanilla items only
 * (water, lava and powder snow buckets, the empty bucket, the glass bottle and the water potion): no FluidUtil, no
 * millibuckets, no modded buckets.
 * <p>
 * {@link #plan} is a pure function of the hold and the held stack, so the client (which sees the hold mirror) and
 * the server reach the same decision; {@link #execute} applies a plan on the server.
 * <p>
 * Differences from the cauldron table, all on purpose and recorded in BUILD-REPORT-P3: a cauldron swaps its fluid
 * when a different bucket is used on it and spends a bucket on a full one; a cart refuses both (kinds never mix,
 * nothing is spent) and says why on the action bar. A filled bucket or water bottle always consumes the click so
 * the player never mounts by accident.
 */
public final class CargoFluids {

    private CargoFluids() {}

    public enum Action {
        /** Not a fluid click: fall through (empty-hand take, then vanilla's mount). */
        NONE,
        /** A fluid item that cannot be used here: nothing changes, the click is still consumed, a message is shown. */
        CONSUME_REFUSED,
        /** The hold changes and the hand stack is swapped. */
        APPLY
    }

    /**
     * The outcome of one click. {@code fillStat} is the bucket-pour statistic (vanilla awards FILL_CAULDRON only for
     * pouring a bucket; everything else counts as USE_CAULDRON).
     */
    public record Plan(Action action, CargoKind newKind, int newLevels, ItemStack result, @Nullable SoundEvent sound,
                       @Nullable GameEvent event, boolean fillStat, @Nullable String messageKey) {}

    public static final String MESSAGE_MISMATCH = "message.overdueoverhauls.cargo.mismatch";
    public static final String MESSAGE_FULL = "message.overdueoverhauls.cargo.full";

    private static final Plan NO_PLAN = new Plan(Action.NONE, CargoKind.NONE, 0, ItemStack.EMPTY, null, null, false, null);

    private static Plan refused(String key) {
        return new Plan(Action.CONSUME_REFUSED, CargoKind.NONE, 0, ItemStack.EMPTY, null, null, false, key);
    }

    private static Plan pour(CargoKind kind, int levels, ItemStack result, SoundEvent sound, boolean fillStat) {
        return new Plan(Action.APPLY, kind, levels, result, sound, GameEvent.FLUID_PLACE, fillStat, null);
    }

    private static Plan take(CargoKind kind, int levels, ItemStack result, SoundEvent sound) {
        return new Plan(Action.APPLY, levels > 0 ? kind : CargoKind.NONE, levels, result, sound, GameEvent.FLUID_PICKUP, false, null);
    }

    public static boolean isWaterBottle(ItemStack stack) {
        return stack.is(Items.POTION) && PotionUtils.getPotion(stack) == Potions.WATER;
    }

    private static ItemStack waterBottle() {
        return PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
    }

    /** What a click with this stack does to this hold. Pure: no level, no player, same answer on both sides. */
    public static Plan plan(CargoHold hold, ItemStack held) {
        if (held.isEmpty()) return NO_PLAN;
        Item item = held.getItem();
        boolean bottle = isWaterBottle(held);
        boolean waterBucket = item == Items.WATER_BUCKET;
        boolean lavaBucket = item == Items.LAVA_BUCKET;
        boolean snowBucket = item == Items.POWDER_SNOW_BUCKET;
        boolean emptyBucket = item == Items.BUCKET;
        boolean glass = item == Items.GLASS_BOTTLE;
        boolean filled = bottle || waterBucket || lavaBucket || snowBucket;
        if (!filled && !emptyBucket && !glass) return NO_PLAN;

        CargoKind kind = hold.kind();
        int levels = hold.amount();

        if (filled) {
            CargoKind offered = (waterBucket || bottle) ? CargoKind.WATER : lavaBucket ? CargoKind.LAVA : CargoKind.POWDER_SNOW;
            ItemStack back = bottle ? new ItemStack(Items.GLASS_BOTTLE) : new ItemStack(Items.BUCKET);
            if (kind == CargoKind.NONE) {
                if (bottle) return pour(CargoKind.WATER, 1, back, SoundEvents.BOTTLE_EMPTY, false);
                SoundEvent sound = lavaBucket ? SoundEvents.BUCKET_EMPTY_LAVA
                        : snowBucket ? SoundEvents.BUCKET_EMPTY_POWDER_SNOW : SoundEvents.BUCKET_EMPTY;
                return pour(offered, CargoHold.MAX_FLUID_LEVELS, back, sound, true);
            }
            if (kind != offered) return refused(MESSAGE_MISMATCH);
            if (kind == CargoKind.LAVA || levels >= CargoHold.MAX_FLUID_LEVELS) return refused(MESSAGE_FULL);
            if (bottle) return pour(kind, levels + 1, back, SoundEvents.BOTTLE_EMPTY, false);
            return pour(kind, CargoHold.MAX_FLUID_LEVELS, back,
                    snowBucket ? SoundEvents.BUCKET_EMPTY_POWDER_SNOW : SoundEvents.BUCKET_EMPTY, true);
        }

        if (!kind.isFluid()) return NO_PLAN;
        if (emptyBucket) {
            // a bucket only takes a full hold (lava is always full), as a cauldron only gives a bucket at level 3
            if (levels != CargoHold.MAX_FLUID_LEVELS) return NO_PLAN;
            return switch (kind) {
                case WATER -> take(kind, 0, new ItemStack(Items.WATER_BUCKET), SoundEvents.BUCKET_FILL);
                case LAVA -> take(kind, 0, new ItemStack(Items.LAVA_BUCKET), SoundEvents.BUCKET_FILL_LAVA);
                default -> take(kind, 0, new ItemStack(Items.POWDER_SNOW_BUCKET), SoundEvents.BUCKET_FILL_POWDER_SNOW);
            };
        }
        // a glass bottle only dips into water
        if (kind != CargoKind.WATER) return NO_PLAN;
        return take(kind, levels - 1, waterBottle(), SoundEvents.BOTTLE_FILL);
    }

    /**
     * Applies a plan on the server: refusals show the action-bar message, an APPLY changes the hold, swaps the hand
     * stack through {@link ItemUtils#createFilledResult} (creative keeps its bucket), plays the vanilla sound,
     * awards the cauldron statistics and sends the fluid game event.
     */
    public static void execute(OORideableMinecart cart, Player player, InteractionHand hand, Plan plan) {
        Level level = cart.level();
        if (level.isClientSide) return;
        if (plan.action() == Action.CONSUME_REFUSED) {
            if (plan.messageKey() != null) player.displayClientMessage(Component.translatable(plan.messageKey()), true);
            return;
        }
        if (plan.action() != Action.APPLY) return;

        CargoHold hold = cart.getCargo();
        CargoHold before = new CargoHold();
        before.copyFrom(hold);
        hold.clear();
        if (plan.newKind() != CargoKind.NONE && !hold.addFluid(plan.newKind(), plan.newLevels())) {
            hold.copyFrom(before);
            return;
        }

        ItemStack held = player.getItemInHand(hand);
        Item used = held.getItem();
        player.setItemInHand(hand, ItemUtils.createFilledResult(held, player, plan.result()));
        player.awardStat(plan.fillStat() ? Stats.FILL_CAULDRON : Stats.USE_CAULDRON);
        player.awardStat(Stats.ITEM_USED.get(used));
        if (plan.sound() != null) {
            level.playSound(null, cart.getX(), cart.getY(), cart.getZ(), plan.sound(), SoundSource.BLOCKS, 1.0F, 1.0F);
        }
        if (plan.event() != null) level.gameEvent(null, plan.event(), cart.position());
        cart.cargoChanged();
    }
}
