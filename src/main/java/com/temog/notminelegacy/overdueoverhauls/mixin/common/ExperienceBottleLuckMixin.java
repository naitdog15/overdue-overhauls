package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import com.temog.notminelegacy.overdueoverhauls.config.LuckXpConfig;
import com.temog.notminelegacy.overdueoverhauls.xp.LuckXpModifier;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ThrownExperienceBottle;
import net.minecraftforge.fml.ModList;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(ThrownExperienceBottle.class)
public abstract class ExperienceBottleLuckMixin {

    @ModifyArg(
            method = "onHit(Lnet/minecraft/world/phys/HitResult;)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/ExperienceOrb;award(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;I)V"),
            index = 2)
    private int oo$luckBottleXp(int rolled) {
        // What Remains owns bottle payouts when present: its bottles carry a specific stored
        // level/manifest and its own mixin cancels vanilla onHit, so this vanilla 3..11 flex
        // logic must never touch a WR-governed bottle (no WR import — modid gate only).
        if (ModList.get().isLoaded("whatremains")) return rolled;
        if (!LuckXpConfig.enabled() || !LuckXpConfig.affectXpBottles()) return rolled;

        ThrownExperienceBottle self = (ThrownExperienceBottle) (Object) this;
        if (self.level().isClientSide()) return rolled;

        if (!(self.getOwner() instanceof Player owner)) return rolled;

        int net = LuckXpModifier.netLevel(owner);
        if (net == 0) return rolled;

        return LuckXpModifier.applyFlexKnownRange(rolled, 3, 11, net, self.level().getRandom());
    }
}
