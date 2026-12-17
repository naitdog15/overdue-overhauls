package com.temog.notminelegacy.overdueoverhauls.mixin;

import com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainCollisionResolver;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.client.TrainPlayback;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoSpill;
import com.temog.notminelegacy.overdueoverhauls.minecart.events.MinecartCollisionHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.SpeedLimitService;

import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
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

    /**
     * Raises vanilla's {@code getMaxSpeed()} to the failsafe cap.  OO's own cart
     * classes route rail motion through {@code OOMinecartUtil}, but third-party
     * AbstractMinecart subclasses (and any cart we do not replace) call vanilla's
     * {@code getMaxSpeed()} directly, so this hook is kept for them; the real
     * 36/48 b/s caps are enforced by the motion governor.
     */
    @Inject(method = "getMaxSpeed", at = @At("RETURN"), cancellable = true)
    private void oo_raiseMaxSpeed(CallbackInfoReturnable<Double> cir) {
        AbstractMinecart self = (AbstractMinecart) (Object) this;

        // Don't modify speed in water — keep vanilla's 0.2 water cap
        if (self.isInWater()) return;

        // Failsafe ceiling (64 b/s) regardless of rail type.
        cir.setReturnValue(SpeedLimitService.getFailsafeCapBpt());
    }

    // ── Client-side playback buffer (OO carts only) ─────────────────────

    /** Playback delay in server ticks: the client draws the cart this far behind the newest sample it holds. */
    @Unique private static final double OO_PLAYBACK_DEPTH = 2.0;
    /** Ring of the newest server samples: x, y, z, yRot, xRot per sample, 16 deep. */
    @Unique private double[] oo$buf;
    /** Samples received since the last reset; sample i lives in ring slot (i & 15). */
    @Unique private int oo$count;
    /** Playback index (fractional) into the sample sequence. */
    @Unique private double oo$pp;
    @Unique private boolean oo$playing;
    /** True while the train motion stream (not the vanilla buffer) places this cart. */
    @Unique private boolean oo$streamOwned;
    /**
     * True right after the buffer was seeded from a released stream: the first vanilla target is then very likely the
     * newest seeded sample again (vanilla sends a tick behind the stream) and is dropped instead of stalling the cart one tick.
     */
    @Unique private boolean oo$seedTail;
    /** Scratch for {@link TrainPlayback#handOver}; client main thread only. */
    @Unique private static final double[] OO_HANDOVER = new double[1 + 5 * TrainPlayback.HANDOVER_MAX];
    /** 0 = unknown, 1 = OO cart, 2 = foreign (vanilla or other mod) minecart. */
    @Unique private byte oo$kind;

    @Unique
    private boolean oo$isOoCart() {
        if (oo$kind == 0) {
            AbstractMinecart self = (AbstractMinecart) (Object) this;
            net.minecraft.resources.ResourceLocation key =
                    net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(self.getType());
            oo$kind = key != null && com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls.MODID.equals(key.getNamespace()) ? (byte) 1 : (byte) 2;
        }
        return oo$kind == 1;
    }

    @Unique
    private void oo$store(int index, double x, double y, double z, double yr, double xr) {
        int o = (index & 15) * 5;
        oo$buf[o] = x;
        oo$buf[o + 1] = y;
        oo$buf[o + 2] = z;
        oo$buf[o + 3] = yr;
        oo$buf[o + 4] = xr;
    }

    /** Restarts the vanilla buffer's timeline at one pose and puts the entity there (a real teleport, no chord is drawn). */
    @Unique
    private void oo$restartAt(AbstractMinecart self, double x, double y, double z, float yRot, float xRot) {
        if (oo$buf == null) oo$buf = new double[16 * 5];
        oo$count = 0;
        oo$store(0, x, y, z, yRot, xRot);
        oo$count = 1;
        oo$pp = 0.0;
        oo$playing = false;
        oo$seedTail = false;
        this.lx = x;
        this.ly = y;
        this.lz = z;
        this.lyr = yRot;
        this.lxr = xRot;
        self.setPos(x, y, z);
        self.setOldPosAndRot();
        self.setYRot(yRot);
        self.setXRot(xRot);
        self.setDeltaMovement(this.lxd, this.lyd, this.lzd);
    }

    /**
     * The stream released this cart: continue the vanilla buffer from the stream samples it had not played yet (placed at the
     * playback phase, already running), so the cart neither stalls for the prebuffer nor jumps ahead afterwards. With no
     * samples to continue from the timeline restarts at the cart's own pose with the next vanilla target.
     */
    @Unique
    private void oo$releaseStream(AbstractMinecart self) {
        oo$streamOwned = false;
        oo$count = 0;
        oo$playing = false;
        oo$seedTail = false;
        int n = TrainPlayback.handOver(self, OO_HANDOVER);
        if (n <= 0) return;
        if (oo$buf == null) oo$buf = new double[16 * 5];
        for (int k = 0; k < n; k++) {
            int o = 1 + 5 * k;
            oo$store(k, OO_HANDOVER[o], OO_HANDOVER[o + 1], OO_HANDOVER[o + 2], OO_HANDOVER[o + 3], OO_HANDOVER[o + 4]);
        }
        oo$count = n;
        oo$pp = OO_HANDOVER[0];
        oo$playing = true;
        oo$seedTail = true;
    }

    /**
     * Vanilla smooths a cart toward each packet with an exponential catch-up ({@code lSteps}); at speed that low-pass cuts every
     * bend by blocks, throws the lerped point off the rail (the renderer then drops its rail snap) and gives each cart of a
     * train its own phase.  OO carts are instead played back from a short buffer of the server's per-tick positions:
     * the cart is drawn exactly on the path the server moved it along, a fixed {@link #OO_PLAYBACK_DEPTH} ticks late, so every
     * cart of a train shares one timeline.  Foreign minecart classes keep the untouched vanilla {@code lerpTo}.
     */
    @Inject(method = "lerpTo", at = @At("HEAD"), cancellable = true)
    private void oo_smoothLerp(double x, double y, double z,
                                float yRot, float xRot,
                                int steps, boolean teleport,
                                CallbackInfo ci) {
        if (!oo$isOoCart()) return;
        AbstractMinecart self = (AbstractMinecart) (Object) this;
        // A cart the train motion stream places: vanilla's target is only remembered for the hand-over.
        if (self.level().isClientSide() && TrainPlayback.interceptLerp(self, x, y, z, teleport)) {
            ci.cancel();
            return;
        }
        if (oo$streamOwned && self.level().isClientSide()) {
            // The stream let go of this cart (END, real teleport): hand over now, not on the next tick, or the buffer would be
            // wiped there and this packet's target lost (a stall followed by a lunge). A teleport of more than 4 blocks is a real
            // one (a short one is vanilla's on-ground flip or codec re-sync): no chord is drawn to the new place.
            double ddx = x - self.getX(), ddy = y - self.getY(), ddz = z - self.getZ();
            if (teleport && ddx * ddx + ddy * ddy + ddz * ddz > 16.0) {
                oo$streamOwned = false;
                oo$restartAt(self, x, y, z, yRot, xRot);
                ci.cancel();
                return;
            }
            oo$releaseStream(self);
        }

        if (oo$buf == null) oo$buf = new double[16 * 5];
        // Rotation-only packets reuse the entity's own (playback) position: only update the newest sample's rotation.
        if (oo$count > 0 && x == self.getX() && y == self.getY() && z == self.getZ()) {
            int o = ((oo$count - 1) & 15) * 5;
            oo$buf[o + 3] = yRot;
            oo$buf[o + 4] = xRot;
            self.setDeltaMovement(this.lxd, this.lyd, this.lzd);
            ci.cancel();
            return;
        }
        if (oo$seedTail && oo$count > 0) {
            oo$seedTail = false;
            int o = ((oo$count - 1) & 15) * 5;
            double sx = x - oo$buf[o], sy = y - oo$buf[o + 1], sz = z - oo$buf[o + 2];
            if (sx * sx + sy * sy + sz * sz < 1.0E-4) {
                // the newest stream sample again: only its rotation is new
                oo$buf[o + 3] = yRot;
                oo$buf[o + 4] = xRot;
                self.setDeltaMovement(this.lxd, this.lyd, this.lzd);
                ci.cancel();
                return;
            }
        }
        if (oo$count == 0) {
            // first sample: start the timeline at where the entity currently is
            oo$store(0, self.getX(), self.getY(), self.getZ(), self.getYRot(), self.getXRot());
            oo$count = 1;
            oo$pp = 0.0;
            oo$playing = false;
        } else {
            int o = ((oo$count - 1) & 15) * 5;
            double dx = x - oo$buf[o], dy = y - oo$buf[o + 1], dz = z - oo$buf[o + 2];
            if (dx * dx + dy * dy + dz * dz > 64.0) {
                // a genuine teleport (more than 8 blocks in one packet): restart the timeline at the new place
                oo$restartAt(self, x, y, z, yRot, xRot);
                ci.cancel();
                return;
            }
        }
        oo$store(oo$count, x, y, z, yRot, xRot);
        oo$count++;
        this.lx = x;
        this.ly = y;
        this.lz = z;
        this.lyr = yRot;
        this.lxr = xRot;
        self.setDeltaMovement(this.lxd, this.lyd, this.lzd);
        ci.cancel();
    }

    /**
     * Client tick: first let the train motion stream place the cart (it then owns the position and vanilla's lerp is off);
     * otherwise advance the playback index and aim vanilla's own one-step lerp at the sample under it.
     */
    @Inject(method = "tick", at = @At("HEAD"))
    private void oo_playbackTick(CallbackInfo ci) {
        AbstractMinecart self = (AbstractMinecart) (Object) this;
        if (!self.level().isClientSide() || !oo$isOoCart()) return;
        if (TrainPlayback.drive(self) == TrainPlayback.OWN) {
            oo$streamOwned = true;
            oo$count = 0;
            oo$playing = false;
            oo$seedTail = false;
            this.lSteps = 0;
            return;
        }
        if (oo$streamOwned) {
            // released by the stream with no packet yet: the vanilla buffer continues from the stream's remaining samples
            oo$releaseStream(self);
        }
        if (oo$count == 0) return;
        int latest = oo$count - 1;
        if (!oo$playing) {
            // prebuffer: wait until the buffer holds the playback depth, then run
            if (latest - oo$pp >= OO_PLAYBACK_DEPTH) oo$playing = true;
        }
        if (oo$playing) {
            oo$pp += 1.0;
            if (oo$pp >= latest) {
                oo$pp = latest;
                oo$playing = false; // drained (cart stopped or the stream is late): hold, then re-buffer
            } else if (latest - oo$pp > OO_PLAYBACK_DEPTH + 2.0) {
                oo$pp = latest - OO_PLAYBACK_DEPTH; // burst: skip ahead instead of lagging
            }
        }
        int i0 = (int) Math.floor(oo$pp);
        double f = oo$pp - i0;
        int i1 = Math.min(i0 + 1, latest);
        int a = (i0 & 15) * 5, b = (i1 & 15) * 5;
        this.lx = oo$buf[a] + (oo$buf[b] - oo$buf[a]) * f;
        this.ly = oo$buf[a + 1] + (oo$buf[b + 1] - oo$buf[a + 1]) * f;
        this.lz = oo$buf[a + 2] + (oo$buf[b + 2] - oo$buf[a + 2]) * f;
        this.lyr = Mth.rotLerp((float) f, (float) oo$buf[a + 3], (float) oo$buf[b + 3]);
        this.lxr = oo$buf[a + 4] + (oo$buf[b + 4] - oo$buf[a + 4]) * f;
        // vanilla's client branch moves lx/ly/lz in lSteps steps; one step lands exactly on the playback point
        this.lSteps = 1;
    }

    // ── Durability: pickaxe break system ─────────────────────────────

    /**
     * Minecarts can ONLY be broken by:
     * <ul>
     *   <li>Creative-mode instant break (vanilla behaviour).</li>
     *   <li>Player holding a pickaxe: {@code PICKAXE_HIT_DAMAGE} per fully
     *       charged hit (scaled by attack-strength, min 20%), against the
     *       cart's health pool.</li>
     *   <li>Fire / explosion damage, only when
     *       {@code CARTS_TAKE_ENVIRONMENTAL_DAMAGE} is enabled.</li>
     * </ul>
     * All other damage sources (mob collision, cactus, crashes,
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
            // The plain creative break discards the cart and never reaches destroy(): give the cargo back here
            // (one-shot, so the named-cart destroy() below cannot drop it twice).
            CargoSpill.releaseFrom(self);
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
        // Visible wobble that grows with the blow but stays well under vanilla's 40 break line
        self.setDamage(Math.min(self.getDamage() + 6f + amount * 2f, 30f));
        self.hasImpulse = true; // force client sync

        // Only a player holding a pickaxe can deal real damage
        if (attacker instanceof Player player) {
            net.minecraft.world.item.ItemStack held = player.getMainHandItem();
            if (held.getItem() instanceof net.minecraft.world.item.PickaxeItem) {
                TrainManager.ensureHealth(self);
                float hp = TrainManager.getHealth(self);
                double hit = MinecartOverhaulConfig.PICKAXE_HIT_DAMAGE.get();
                hp -= (float) (hit * Mth.clamp(player.getAttackStrengthScale(0.5f), 0.2f, 1.0f));
                TrainManager.setHealth(self, hp);

                // Pitch falls as the cart weakens (read after this hit has been applied)
                float hpFrac = Mth.clamp(hp / (float) (double) MinecartOverhaulConfig.CART_MAX_HEALTH.get(), 0f, 1f);
                self.level().playSound(null, self.getX(), self.getY(), self.getZ(),
                        SoundEvents.METAL_HIT, SoundSource.BLOCKS, 1.0f, 0.7f + 0.5f * hpFrac);

                if (hp <= 0) {
                    self.ejectPassengers();
                    CrashHandler.breakCart(self);
                }
            }
            // Non-pickaxe player hit: wobble only, no damage
        }

        // Optional environmental damage (fire / explosions), off by default.
        if (MinecartOverhaulConfig.CARTS_TAKE_ENVIRONMENTAL_DAMAGE.get()
                && (source.is(DamageTypeTags.IS_FIRE) || source.is(DamageTypeTags.IS_EXPLOSION))) {
            TrainManager.ensureHealth(self);
            float hp = TrainManager.getHealth(self) - amount;
            TrainManager.setHealth(self, hp);
            if (hp <= 0) {
                self.ejectPassengers();
                CrashHandler.breakCart(self);
            }
        }
        // Other non-player damage: wobble only, no HP loss, no breaking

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
     * At ram speed ({@code RAM_SPEED_THRESHOLD_BPS}) we return {@code false} for
     * non-player living entities so the cart passes through them during movement.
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

        double speedBps = TrainManager.getSpeedBps(self);
        double ramThresholdBps = MinecartOverhaulConfig.RAM_SPEED_THRESHOLD_BPS.get();

        if (MinecartCollisionHandler.isLargeEntity(other)) {
            // A large entity solid-stops the cart before the ram scan can see its speed, so:
            //  - merely beside the track it must not block the cart at any speed, and
            //  - on the track at a speed that breaks the cart, the cart plows in (the break
            //    is then decided by tickMobCollision / push at the real impact speed).
            // On the track below the break speed it stays solid, the natural stop.
            if (!MinecartCollisionHandler.isOnCartPath(self, other)
                    || (speedBps >= ramThresholdBps
                        && speedBps >= MinecartOverhaulConfig.LARGE_ENTITY_BREAK_SPEED_BPS.get())) {
                cir.setReturnValue(false);
            }
            return;
        }

        if (speedBps >= ramThresholdBps) {
            cir.setReturnValue(false);
        }
    }

    /**
     * Vanilla push() makes both the cart and the colliding entity exchange
     * momentum. For a fast cart this is undesirable — the cart should plow
     * through mobs rather than be slowed.
     * <p>
     * At ram speed ({@code RAM_SPEED_THRESHOLD_BPS}) we cancel the vanilla push on the cart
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

        // Phantom contacts: no-clip entities and own passengers never resolve.
        if (self.noPhysics || other.noPhysics || self.isPassengerOfSameVehicle(other)) {
            ci.cancel();
            return;
        }

        // Players may push idle trains when configured: vanilla handles it.
        if (other instanceof Player && MinecartOverhaulConfig.PLAYERS_PUSH_IDLE_TRAINS.get()) return;

        // Linked neighbours: the tick loop resolves them, so vanilla push is cancelled whether
        // or not the train is idle (decided before the costlier idle check).
        if (other instanceof AbstractMinecart && TrainCollisionResolver.areLinked(self, (AbstractMinecart) other)) {
            ci.cancel();
            return;
        }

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

        double ramThresholdBps = MinecartOverhaulConfig.RAM_SPEED_THRESHOLD_BPS.get();

        // A large entity merely beside the track never pushes the cart, at any speed
        if (MinecartCollisionHandler.isLargeEntity(other)
                && !MinecartCollisionHandler.isOnCartPath(self, other)) {
            ci.cancel();
            return;
        }

        // Large entity collision at ram speed: solid stop, or the cart breaks on a hard impact
        // (a large entity merely beside the track is not in the cart's way)
        if (MinecartCollisionHandler.isLargeEntity(other) && speedBps >= ramThresholdBps
                && MinecartCollisionHandler.isOnCartPath(self, other)) {
            if (speedBps >= MinecartOverhaulConfig.LARGE_ENTITY_BREAK_SPEED_BPS.get()) {
                CrashHandler.crashFromEntityImpact(self, speedBps);
            } else {
                self.setDeltaMovement(Vec3.ZERO);
                MotionGovernorFinalizer.markHardDecel(self);
            }
            ci.cancel();
            return;
        }

        if (speedBps >= ramThresholdBps) {
            // Fast cart: don't let the mob slow us down.
            // Mob ramming damage/knockback is in MinecartCollisionHandler.
            ci.cancel();
        }
        // below the ram threshold: vanilla push proceeds (cart stops naturally)
    }

    /** Walker dispatches activators in entry order; vanilla keeps ownership on the legacy path. */
    @Redirect(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/vehicle/AbstractMinecart;activateMinecart(IIIZ)V"))
    private void oo_activateTraversedRail(AbstractMinecart cart, int x, int y, int z, boolean powered) {
        if (!com.temog.notminelegacy.overdueoverhauls.minecart.entity.RailWalker.handledActivation(cart)) {
            cart.activateMinecart(x, y, z, powered);
        }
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

    /**
     * Capture the velocity at the end of the cart's own tick, so impulses that land
     * afterwards (before OO's Phase-B pass) can be told apart from cart acceleration.
     */
    @Inject(method = "tick", at = @At("RETURN"))
    private void oo_captureTickEndVelocity(CallbackInfo ci) {
        MotionGovernorFinalizer.captureTickEndVelocity((AbstractMinecart) (Object) this);
    }
}
