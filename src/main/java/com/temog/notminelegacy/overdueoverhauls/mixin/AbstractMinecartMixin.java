package com.temog.notminelegacy.overdueoverhauls.mixin;

import com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainCollisionResolver;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.events.MinecartCollisionHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Mixin on {@link AbstractMinecart} for the Overdue Overhauls minecart overhaul.
 * <p>
 * Responsibilities (speed pipeline is handled by {@code OORideableMinecart}):
 * <ol>
 *   <li><b>Speed ceiling</b> — raises vanilla's {@code getMaxSpeed()} for
 *       non-OO cart subtypes (chest, hopper, TNT, etc.).</li>
 *   <li><b>Durability</b> — prevents vanilla single-punch destruction;
 *       minecarts now use the OO health system and only break through
 *       {@link com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler}.</li>
 *   <li><b>Push override</b> — high-speed carts push mobs away instead
 *       of being slowed/stopped.</li>
 *   <li><b>Client lerp smoothing</b> — reduces jolting at high speed.</li>
 * </ol>
 */
@Mixin(AbstractMinecart.class)
public abstract class AbstractMinecartMixin {

    /** Absolute physical speed ceiling in b/s. */
    private static final double ABSOLUTE_MAX_BPS = 64.0;

    // Shadow fields for client-side lerp smoothing
    @Shadow private int lSteps;
    @Shadow private double lx;
    @Shadow private double ly;
    @Shadow private double lz;
    @Shadow private double lyr;
    @Shadow private double lxr;
    @Shadow private double lxd;
    @Shadow private double lyd;
    @Shadow private double lzd;

    // ── Speed cap (for non-OO cart subtypes) ───────────────────────────

    @Inject(method = "getMaxSpeed", at = @At("RETURN"), cancellable = true)
    private void oo_raiseMaxSpeed(CallbackInfoReturnable<Double> cir) {
        AbstractMinecart self = (AbstractMinecart) (Object) this;

        // Don't modify speed in water — keep vanilla's 0.2 water cap
        if (self.isInWater()) return;

        // Hard ceiling: 64 b/s regardless of rail type.
        cir.setReturnValue(ABSOLUTE_MAX_BPS / 20.0);
    }

    // ── Client-side lerp smoothing ─────────────────────────────────────

    /**
     * Vanilla sets {@code lSteps = p_38107_ + 2} (typically 3 steps).
     * At high speeds the cart travels many blocks between position updates,
     * but the client only has 3 ticks to interpolate — causing visible jolting.
     * <p>
     * We scale lSteps based on the distance the cart needs to travel,
     * giving the client more ticks to smoothly interpolate large jumps.
     */
    @Inject(method = "lerpTo", at = @At("HEAD"), cancellable = true)
    private void oo_smoothLerp(double x, double y, double z,
                                float yRot, float xRot,
                                int steps, boolean teleport,
                                CallbackInfo ci) {
        AbstractMinecart self = (AbstractMinecart) (Object) this;

        // Calculate how far the server position is from current client position
        double dx = x - self.getX();
        double dz = z - self.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);

        // Scale steps: vanilla uses 3, we use up to 6 for fast carts.
        // At 0.4 bpt (8 b/s vanilla) or less → keep vanilla 3.
        // At 1.8 bpt (36 b/s)               → use 6.
        int smoothSteps;
        if (dist < 0.5) {
            smoothSteps = steps + 2; // vanilla default
        } else {
            // More distance = more steps, capped at 6
            smoothSteps = (int) Math.min(3 + dist * 2.0, 6);
        }

        this.lx = x;
        this.ly = y;
        this.lz = z;
        this.lyr = yRot;
        this.lxr = xRot;
        this.lSteps = smoothSteps;
        self.setDeltaMovement(this.lxd, this.lyd, this.lzd);
        ci.cancel();
    }

    // ── Durability: 2-pickaxe-hit break system ───────────────────────

    /**
     * Minecarts can ONLY be broken by:
     * <ul>
     *   <li>Creative-mode instant break (vanilla behaviour).</li>
     *   <li>Player holding a pickaxe: 20 HP per hit (40 HP total =
     *       2 hits to destroy).</li>
     * </ul>
     * All other damage sources (mob collision, fire, cactus, crashes,
     * non-pickaxe melee, etc.) produce a visual wobble only — no HP
     * loss, no breaking.
     */
    @Inject(method = "hurt", at = @At("HEAD"), cancellable = true)
    private void oo_overrideHurt(DamageSource source, float amount,
                                  CallbackInfoReturnable<Boolean> cir) {
        AbstractMinecart self = (AbstractMinecart) (Object) this;
        if (self.level().isClientSide() || self.isRemoved()) {
            cir.setReturnValue(false);
            return;
        }

        if (self.isInvulnerableTo(source)) {
            cir.setReturnValue(false);
            return;
        }

        // Creative-mode instant break — keep vanilla behaviour
        Entity attacker = source.getEntity();
        if (attacker instanceof Player player && player.getAbilities().instabuild) {
            self.ejectPassengers();
            // Clean up any chain links before destroying
            TrainManager.dropChainsForBrokenCart(self);
            if (!self.hasCustomName()) {
                self.discard();
            } else {
                self.destroy(source);
            }
            cir.setReturnValue(true);
            return;
        }

        // Visual wobble for ALL hit types (vanilla look)
        self.setHurtDir(-self.getHurtDir());
        self.setHurtTime(10);
        self.hasImpulse = true; // force client sync

        // Only a player holding a pickaxe can deal real damage
        if (attacker instanceof Player player) {
            net.minecraft.world.item.ItemStack held = player.getMainHandItem();
            if (held.getItem() instanceof net.minecraft.world.item.PickaxeItem) {
                TrainManager.ensureHealth(self);
                float hp = TrainManager.getHealth(self);
                hp -= 20.0f; // 20 HP per pickaxe hit; cart has 40 HP = 2 hits
                TrainManager.setHealth(self, hp);

                if (hp <= 0) {
                    self.ejectPassengers();
                    com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler.breakCart(self);
                }
            }
            // Non-pickaxe player hit: wobble only, no damage
        }
        // Non-player damage: wobble only, no HP loss, no breaking

        // Cancel vanilla's own damage accumulation + break logic
        cir.setReturnValue(true);
    }

    // ── Push override: prevent cart slowdown from entity collisions ────

    /**
     * Vanilla {@code canCollideWith()} delegates to
     * {@code Boat.canVehicleCollide()}, which returns {@code true} when
     * the other entity is {@code isPushable()}.  Since every living mob
     * is pushable, they act as <b>solid collision shapes</b> during
     * {@code Entity.move()}, stopping the cart dead.
     * <p>
     * At high speed (&ge; 8 b/s) we return {@code false} for non-player
     * living entities so the cart passes through them during movement.
     * Damage and knockback are handled later by
     * {@code MinecartCollisionHandler.tickMobCollision()}.
     */
    @Inject(method = "canCollideWith", at = @At("HEAD"), cancellable = true)
    private void oo_overrideCanCollide(Entity other, CallbackInfoReturnable<Boolean> cir) {
        AbstractMinecart self = (AbstractMinecart) (Object) this;
        if (self.level().isClientSide()) return;

        // Only override for living entities that aren't players or other carts
        if (other instanceof Player) return;
        if (other instanceof AbstractMinecart) return;
        if (!(other instanceof LivingEntity)) return;

        // Large entities stay solid — the cart should physically collide
        // with them and break (handled in push override + tickMobCollision).
        if (MinecartCollisionHandler.isLargeEntity(other)) return;

        double speedBps = TrainManager.getSpeedBps(self);
        if (speedBps >= 4.0) {
            cir.setReturnValue(false);
        }
    }

    /**
     * Vanilla push() makes both the cart and the colliding entity exchange
     * momentum. For a fast cart this is undesirable — the cart should plow
     * through mobs rather than be slowed.
     * <p>
     * At high speed (&ge; 8 b/s) we cancel the vanilla push on the cart
     * entirely (mob damage + knockback is handled separately by
     * {@code MinecartCollisionHandler.tickMobCollision}).
     * <p>
     * At low speed or for minecart-to-minecart and player collisions,
     * we let vanilla push proceed normally.
     */
    @Inject(method = "push", at = @At("HEAD"), cancellable = true)
    private void oo_overridePush(Entity other, CallbackInfo ci) {
        AbstractMinecart self = (AbstractMinecart) (Object) this;
        if (self.level().isClientSide()) return;

        // ── Idle train lock: linked carts with no driver ignore ALL pushes ──
        if (TrainManager.isTrainIdle(self)) {
            ci.cancel();
            return;
        }

        // Player pushes: let vanilla handle
        if (other instanceof Player) return;

        // Minecart-to-minecart: use our mass-based collision resolver
        // instead of vanilla's weak, mass-unaware push.
        if (other instanceof AbstractMinecart otherCart) {
            if (TrainCollisionResolver.areLinked(self, otherCart)) {
                // Linked carts: collision handled by TrainCollisionResolver
                // in the tick loop — cancel vanilla push entirely.
                ci.cancel();
            } else {
                // Unlinked carts: apply mass-based collision resolution
                TrainCollisionResolver.resolveUnlinkedPair(self, otherCart);
                ci.cancel();
            }
            return;
        }

        // Only override for living entities (mobs)
        if (!(other instanceof LivingEntity)) return;

        double speedBps = TrainManager.getSpeedBps(self);

        // Large entity collision at ram speed: cart breaks on impact
        if (MinecartCollisionHandler.isLargeEntity(other) && speedBps >= 4.0) {
            self.setDeltaMovement(Vec3.ZERO);
            CrashHandler.breakCart(self);
            ci.cancel();
            return;
        }

        if (speedBps >= 4.0) {
            // Fast cart: don't let the mob slow us down.
            // Mob ramming damage/knockback is in MinecartCollisionHandler.
            ci.cancel();
        }
        // < 4 b/s: vanilla push proceeds (cart stops naturally)
    }

    // ── Governor: tick-start velocity capture ─────────────────────────

    /**
     * Capture each cart's velocity at the very start of its tick, before
     * any Phase-A physics mutations.  The Motion Governor Finalizer uses
     * this to compute per-tick acceleration.
     */
    @Inject(method = "tick", at = @At("HEAD"))
    private void oo_captureStartVelocity(CallbackInfo ci) {
        MotionGovernorFinalizer.captureStartVelocity((AbstractMinecart) (Object) this);
    }
}
