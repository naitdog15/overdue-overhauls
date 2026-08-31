package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.temog.notminelegacy.overdueoverhauls.EchoTrimConfig;
import com.temog.notminelegacy.overdueoverhauls.EchoTrimData;
import com.temog.notminelegacy.overdueoverhauls.EchoTrimData.EchoTier;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

/**
 * Increases the visibility of players wearing Echoing (Glowing) armor
 * when they are in low-light areas.
 * <p>
 * Hooks into {@link LivingEntity#getVisibilityPercent(Entity)} which is
 * called by {@code TargetingConditions} to scale the effective detection
 * range of hostile mobs. A higher return value means the entity can be
 * detected from further away.
 * <p>
 * Only applies when the <em>target</em> (this entity) is a Player, and
 * the observer is a hostile mob in darkness.
 */
@Mixin(LivingEntity.class)
public abstract class EchoDetectionMixin {

    @Inject(method = "getVisibilityPercent", at = @At("RETURN"), cancellable = true)
    private void temog$boostEchoVisibility(Entity observer,
            CallbackInfoReturnable<Double> cir) {

        LivingEntity self = (LivingEntity) (Object) this;
        if (!(self instanceof Player player)) return;

        EchoTier tier = EchoTrimData.getPlayerTier(player);
        if (tier == EchoTier.NONE) return;

        double bonus = temog$getBonusForTier(tier);
        if (bonus <= 0.0) return;

        // Only boost detection when the player is in a dark location
        if (!temog$isDarkEnough(player.level(), player.blockPosition())) return;

        double base = cir.getReturnValue();
        double boosted = Math.min(base * (1.0 + bonus), EchoTrimConfig.ECHOING_MAX_MULTIPLIER);
        cir.setReturnValue(boosted);
    }

    // ── Helpers ────────────────────────────────────────────────────────

    @Unique
    private static double temog$getBonusForTier(EchoTier tier) {
        return switch (tier) {
            case ECHOING         -> EchoTrimConfig.ECHOING_RANGE_BONUS;
            case ECHOING_GLOWING -> EchoTrimConfig.ECHOING_GLOWING_RANGE_BONUS;
            default              -> 0.0;
        };
    }

    @Unique
    private static boolean temog$isDarkEnough(Level level, BlockPos pos) {
        return level.getMaxLocalRawBrightness(pos) <= EchoTrimConfig.ECHOING_LIGHT_THRESHOLD;
    }
}
