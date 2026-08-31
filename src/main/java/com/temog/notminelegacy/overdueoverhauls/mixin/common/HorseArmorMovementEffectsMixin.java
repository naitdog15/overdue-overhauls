package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import com.temog.notminelegacy.overdueoverhauls.enchant.HorseArmorMovementEffects;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.FrostWalkerEnchantment;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Applies FEET-only movement enchantments from a Horse's CHEST barding stack. */
@Mixin(LivingEntity.class)
public abstract class HorseArmorMovementEffectsMixin extends Entity {

    @Shadow
    @Final
    private static UUID SPEED_MODIFIER_SOUL_SPEED_UUID;

    @Shadow
    protected abstract boolean onSoulSpeedBlock();

    protected HorseArmorMovementEffectsMixin(EntityType<?> entityType, Level level) {
        super(entityType, level);
    }

    @Inject(method = "getBlockSpeedFactor", at = @At("HEAD"), cancellable = true)
    private void overdueoverhauls$useHorseArmorSoulSpeedFactor(CallbackInfoReturnable<Float> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        int level = HorseArmorMovementEffects.getLevel(self, Enchantments.SOUL_SPEED);
        if (level > 0 && this.onSoulSpeedBlock()) {
            cir.setReturnValue(1.0F);
        }
    }

    @Inject(method = "canSpawnSoulSpeedParticle", at = @At("HEAD"), cancellable = true)
    private void overdueoverhauls$useHorseArmorForSoulParticles(CallbackInfoReturnable<Boolean> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        int level = HorseArmorMovementEffects.getLevel(self, Enchantments.SOUL_SPEED);
        if (level <= 0) return;

        cir.setReturnValue(this.tickCount % 5 == 0
                && this.getDeltaMovement().x != 0.0D
                && this.getDeltaMovement().z != 0.0D
                && !this.isSpectator()
                && this.onSoulSpeedBlock());
    }

    @Inject(method = "tryAddSoulSpeed", at = @At("HEAD"), cancellable = true)
    private void overdueoverhauls$addHorseArmorSoulSpeed(CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        int level = HorseArmorMovementEffects.getLevel(self, Enchantments.SOUL_SPEED);
        if (level <= 0) return;

        ci.cancel();
        if (this.getBlockStateOnLegacy().isAir() || !this.onSoulSpeedBlock()) return;

        AttributeInstance movementSpeed = self.getAttribute(Attributes.MOVEMENT_SPEED);
        if (movementSpeed == null) return;

        movementSpeed.addTransientModifier(new AttributeModifier(
                SPEED_MODIFIER_SOUL_SPEED_UUID,
                "Soul speed boost",
                0.03F * (1.0F + level * 0.35F),
                AttributeModifier.Operation.ADDITION));

        if (self.getRandom().nextFloat() < 0.04F) {
            HorseArmorMovementEffects.damageForSoulSpeed((Horse) self);
        }
    }

    @Inject(method = "onChangedBlock", at = @At("HEAD"))
    private void overdueoverhauls$applyHorseArmorFrostWalker(BlockPos pos, CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        int level = HorseArmorMovementEffects.getLevel(self, Enchantments.FROST_WALKER);
        if (level > 0) {
            FrostWalkerEnchantment.onEntityMoved(self, self.level(), pos, level);
        }
    }
}
