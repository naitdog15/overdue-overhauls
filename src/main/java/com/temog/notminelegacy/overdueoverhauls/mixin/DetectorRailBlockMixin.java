package com.temog.notminelegacy.overdueoverhauls.mixin;

import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoRules;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DetectorRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * The detector rail as a cargo gauge: a powered detector rail with a loaded cargo cart on it reports how full
 * the hold is (fluids 0/5/10/15, solids 0/4/8/12/15) to a comparator. Chest and hopper carts keep their vanilla
 * container reading; the larger of the two wins. {@code require = 0}, so a mapping mismatch only switches the
 * gauge off instead of stopping the game from starting (a gametest guards against a silent no-op).
 */
@Mixin(DetectorRailBlock.class)
public abstract class DetectorRailBlockMixin {

    @Inject(method = "getAnalogOutputSignal", at = @At("RETURN"), cancellable = true, require = 0)
    private void oo$cargoGauge(BlockState state, Level level, BlockPos pos, CallbackInfoReturnable<Integer> cir) {
        if (!state.getValue(DetectorRailBlock.POWERED) || !CargoRules.enabled()) return;
        // The same sensing box vanilla uses for carts on a detector rail.
        AABB box = new AABB(pos.getX() + 0.2, pos.getY(), pos.getZ() + 0.2,
                pos.getX() + 0.8, pos.getY() + 0.8, pos.getZ() + 0.8);
        List<OORideableMinecart> carts = level.getEntitiesOfClass(OORideableMinecart.class, box);
        int best = cir.getReturnValueI();
        for (OORideableMinecart cart : carts) {
            best = Math.max(best, cart.comparatorSignal());
        }
        if (best != cir.getReturnValueI()) cir.setReturnValue(best);
    }
}
