package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.ElderGuardian;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraftforge.registries.ForgeRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Elder Guardian beam-lock infliction only — the "immobilized" {@code MobEffect} itself, and all
 * of its behavioural logic (movement/travel/jump suppression), is MixedBlessings-owned per this
 * project's module-boundary rule (a pack-specific status effect belongs in MixedBlessings, and
 * BuildingBridges/OverdueOverhauls must never depend on each other). Rather than importing a
 * MixedBlessings class, the effect is looked up by its registry name — mirrored here as a private
 * literal, the same technique {@code MixedBlessingsEffectBridge} in BuildingBridges uses, and the
 * same one already established in this codebase for Quark's {@code "Quark:DonkChest"} NBT key.
 *
 * <p>The registry lookup doubles as the "is MixedBlessings installed" check: a null result (the
 * effect isn't registered under that name) means this beam-lock simply no-ops instead of applying
 * an effect, so Elder Guardian combat degrades gracefully with MixedBlessings absent.
 */
@Mixin(Guardian.class)
public abstract class ElderGuardianBeamMixin {

    private static final ResourceLocation IMMOBILIZED_ID = new ResourceLocation("mixedblessings", "immobilized");

    // Server-side beam-lock duration. clientSideAttackTime is never incremented on the server,
    // so getAttackAnimationScale always returns 0 there — we track it ourselves.
    @Unique
    private int oo$beamActiveTicks = 0;

    // Close-range attack state: counts up from 0 to CLOSE_WINDUP ticks, then fires.
    @Unique
    private int oo$closeAttackWindup = 0;

    // Prevents the close attack from firing more than once per beam cycle.
    @Unique
    private boolean oo$closeAttackFired = false;

    private static final int CLOSE_RANGE_SQ   = 25;   // 5² blocks
    private static final int CLOSE_WINDUP     = 10;   // ticks before attack fires
    private static final int BEAM_LOCK_TICKS  = 50;   // 2.5 s of beam contact before immobilize

    @Inject(method = "aiStep", at = @At("RETURN"))
    private void oo$elderBeamTick(CallbackInfo ci) {
        if (!((Object) this instanceof ElderGuardian guardian)) return;
        if (guardian.level().isClientSide()) return;

        if (!guardian.hasActiveAttackTarget()) {
            oo$beamActiveTicks = 0;
            oo$closeAttackWindup = 0;
            oo$closeAttackFired = false;
            return;
        }

        LivingEntity target = guardian.getActiveAttackTarget();
        if (target == null) return;

        // Only act while LOS is clear. The attack goal checks LOS after aiStep,
        // so we guard here to avoid pulling or attacking through walls on the tick LOS breaks.
        if (!guardian.hasLineOfSight(target)) return;

        // --- Beam pull ---
        oo$beamActiveTicks = Math.min(oo$beamActiveTicks + 1, guardian.getAttackDuration());
        float charge = (float) oo$beamActiveTicks / guardian.getAttackDuration();

        double dx = guardian.getX() - target.getX();
        double dy = guardian.getY() - target.getY();
        double dz = guardian.getZ() - target.getZ();
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

        if (dist >= 1.0) {
            double pull = charge * 0.22 / dist;
            target.setDeltaMovement(target.getDeltaMovement().add(dx * pull, dy * pull, dz * pull));
            target.hasImpulse = true;
        }

        // Immobilize after 2.5 s of sustained beam contact. No-ops if MixedBlessings isn't
        // installed (effect not registered under that name) — see class javadoc.
        if (oo$beamActiveTicks == BEAM_LOCK_TICKS) {
            MobEffect immobilized = ForgeRegistries.MOB_EFFECTS.getValue(IMMOBILIZED_ID);
            if (immobilized != null) {
                target.addEffect(new MobEffectInstance(immobilized, 35, 0));
            }
        }

        // --- Close-range grapple attack (damage only) ---
        if (oo$closeAttackFired) return;

        double distSq = guardian.distanceToSqr(target);
        if (distSq <= CLOSE_RANGE_SQ) {
            oo$closeAttackWindup++;

            if (oo$closeAttackWindup >= CLOSE_WINDUP) {
                oo$closeAttackFired = true;
                target.hurt(guardian.damageSources().mobAttack(guardian), 6.0F);
            }
        } else {
            // Target escaped range — cancel windup
            oo$closeAttackWindup = 0;
        }
    }
}
