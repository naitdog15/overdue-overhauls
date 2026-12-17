package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/**
 * What a right-click does to a cart's hold, ahead of vanilla's mount. Runs on both sides and decides only from the
 * hold (the client's mirror), so the swing and the result agree. Returns null when the click is not ours, so
 * vanilla (mounting) goes on. Order, fixed for P2/P3: (1) kill switch, (2) fluid items, (3) empty hands take
 * one render level of raw items, (4) not handled.
 */
public final class CargoInteraction {

    private CargoInteraction() {}

    @Nullable
    public static InteractionResult interact(OORideableMinecart cart, Player player, InteractionHand hand) {
        if (!CargoRules.enabled() || player.isSpectator()) return null;
        CargoHold hold = cart.getCargo();
        // (2) fluid items: buckets and bottles, cauldron style. A refused click is still consumed.
        CargoFluids.Plan plan = CargoFluids.plan(hold, player.getItemInHand(hand));
        if (plan.action() != CargoFluids.Action.NONE) {
            Level level = cart.level();
            if (!level.isClientSide) CargoFluids.execute(cart, player, hand, plan);
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
        if (hand == InteractionHand.MAIN_HAND && hold.kind() == CargoKind.SOLID && hold.amount() > 0
                && player.getMainHandItem().isEmpty() && player.getOffhandItem().isEmpty()) {
            Level level = cart.level();
            if (!level.isClientSide) takeLevel(cart, player);
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
        return null;
    }

    /** Moves one render level (1..8 items) from the hold into the player's empty main hand. Server only. */
    private static void takeLevel(OORideableMinecart cart, Player player) {
        CargoHold hold = cart.getCargo();
        Item item = hold.item();
        int taken = hold.removeItems(hold.takeLevelItems());
        if (item == null || taken <= 0) return;
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(item, taken));
        cart.cargoChanged();
        Level level = cart.level();
        level.playSound(null, cart.getX(), cart.getY(), cart.getZ(), SoundEvents.ITEM_PICKUP, SoundSource.PLAYERS,
                0.2F, 1.0F + (level.random.nextFloat() - level.random.nextFloat()) * 0.4F);
    }
}
