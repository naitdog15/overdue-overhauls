package com.temog.notminelegacy.overdueoverhauls.mixin;

import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoDripstone;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lets a dripping stalactite fill an open cart. Runs at the head of the vanilla drip roll and changes nothing
 * there: vanilla carries on afterwards, so cauldrons below a stalactite keep filling exactly as before. The cart
 * search, thresholds and delay live in {@link CargoDripstone}.
 */
@Mixin(PointedDripstoneBlock.class)
public abstract class PointedDripstoneBlockMixin {

    @Inject(method = "maybeTransferFluid", at = @At("HEAD"))
    private static void oo$cargoDrip(BlockState state, ServerLevel level, BlockPos pos, float randomChance, CallbackInfo ci) {
        CargoDripstone.onTransfer(level, pos, state, randomChance);
    }
}
