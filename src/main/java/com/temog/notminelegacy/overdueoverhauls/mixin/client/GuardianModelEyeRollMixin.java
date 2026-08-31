package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import net.minecraft.client.model.GuardianModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.ElderGuardian;
import net.minecraft.world.entity.monster.Guardian;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuardianModel.class)
public abstract class GuardianModelEyeRollMixin {

    @Shadow
    private ModelPart eye;

    // Runs after setupAnim has already positioned the eye normally.
    // When a target is within 5 blocks of an EG during an active beam, lerp the eye
    // upward off the face — uses only already-synced entity state, no extra packets.
    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/monster/Guardian;FFFFF)V",
            at = @At("RETURN"))
    private void oo$applyEyeRoll(Guardian guardian, float limbSwing, float limbSwingAmount,
                                  float ageInTicks, float netHeadYaw, float headPitch,
                                  CallbackInfo ci) {
        if (!(guardian instanceof ElderGuardian)) return;
        if (!guardian.hasActiveAttackTarget()) return;

        LivingEntity target = guardian.getActiveAttackTarget();
        if (target == null) return;

        double distSq = guardian.distanceToSqr(target);
        if (distSq > 25.0) return; // outside 5-block trigger range

        // Roll intensity: 0 at exactly 5 blocks, 1 at 0 blocks
        float t = (float)(1.0 - distSq / 25.0);
        this.eye.y = Mth.lerp(t, this.eye.y, -3.0F);
        this.eye.x = Mth.lerp(t, this.eye.x, 0.0F);
    }
}
