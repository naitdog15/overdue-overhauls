package com.temog.notminelegacy.overdueoverhauls.mixin;

import com.temog.notminelegacy.overdueoverhauls.aquatic.DolphinGuidanceAccess;
import com.temog.notminelegacy.overdueoverhauls.aquatic.DolphinGuidanceTargetType;
import com.temog.notminelegacy.overdueoverhauls.aquatic.TropicalFishDolphinGuidanceHelper;
import javax.annotation.Nullable;
import net.minecraft.world.entity.animal.Dolphin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "net.minecraft.world.entity.animal.Dolphin$DolphinSwimToTreasureGoal")
public abstract class DolphinSwimToTreasureGoalMixin {

    @Shadow @Final private Dolphin dolphin;
    @Shadow private boolean stuck;

    @Inject(method = "start", at = @At("HEAD"), cancellable = true)
    private void oo_useManagedGuidanceTarget(CallbackInfo ci) {
        DolphinGuidanceAccess access = oo$access();
        if (access == null || !access.oo$hasGuidanceTarget()) {
            return;
        }

        this.stuck = false;
        this.dolphin.getNavigation().stop();
        ci.cancel();
    }

    @Inject(method = "canContinueToUse", at = @At("HEAD"), cancellable = true)
    private void oo_continueManagedGuidance(CallbackInfoReturnable<Boolean> cir) {
        DolphinGuidanceAccess access = oo$access();
        if (access == null || !access.oo$hasGuidanceTarget()) {
            return;
        }

        cir.setReturnValue(TropicalFishDolphinGuidanceHelper.shouldContinueGuidance(this.dolphin, access, this.stuck));
    }

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void oo_tickManagedGuidance(CallbackInfo ci) {
        DolphinGuidanceAccess access = oo$access();
        if (access == null || !access.oo$hasGuidanceTarget()) {
            return;
        }

        TropicalFishDolphinGuidanceHelper.tickGuidance(this.dolphin, access);

        // Orbit mode handles all navigation — cancel vanilla's toward-treasure tick
        if (access.oo$getGuidanceTargetType() == DolphinGuidanceTargetType.SEA_DWELLERS_ORBIT) {
            ci.cancel();
        }
    }

    @Inject(method = "stop", at = @At("HEAD"), cancellable = true)
    private void oo_stopManagedGuidance(CallbackInfo ci) {
        DolphinGuidanceAccess access = oo$access();
        if (access == null || !access.oo$hasGuidanceTarget()) {
            return;
        }

        boolean retainGuidanceState = TropicalFishDolphinGuidanceHelper.handleGoalStop(this.dolphin, access, this.stuck);
        this.stuck = false;
        if (retainGuidanceState || !access.oo$hasGuidanceTarget()) {
            ci.cancel();
        }
    }

    @Nullable
    private DolphinGuidanceAccess oo$access() {
        return this.dolphin instanceof DolphinGuidanceAccess acc ? acc : null;
    }
}