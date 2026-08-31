package com.temog.notminelegacy.overdueoverhauls.minecart.events;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.EntityMountEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;
import java.util.Set;

/**
 * Handles minecart collision with living entities (mob ramming).
 * <p>
 * <b>Mob ramming:</b> Each tick, fast-moving minecarts scan for living
 * entities in their path. Entities are damaged and knocked sideways based
 * on the cart's velocity. The cart slows slightly per hit but does NOT
 * break from mob collisions.
 * <ul>
 *   <li>&lt; 8 b/s: no damage (vanilla push), cart stops but does not break</li>
 *   <li>&ge; 8 b/s: damage + knockback, cart slows slightly</li>
 * </ul>
 * <p>
 * If a player is riding the minecart that rams a victim to death, the
 * rider receives kill credit via a custom {@code minecart_ram} damage type.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MinecartCollisionHandler {

    private MinecartCollisionHandler() {}

    // ─── Large entity classification ───────────────────────────────────

    /**
     * Entities that are immune to minecart ram damage/knockback.
     * Instead of being hurt, these entities cause the cart to break on
     * impact. Includes bosses, massive mobs, and mobs too large for
     * boats/carts.
     */
    private static final Set<EntityType<?>> LARGE_ENTITIES = Set.of(
            EntityType.ENDER_DRAGON,
            EntityType.WITHER,
            EntityType.WARDEN,
            EntityType.GHAST,
            EntityType.RAVAGER,
            EntityType.IRON_GOLEM,
            EntityType.HOGLIN,
            EntityType.ZOGLIN,
            EntityType.ELDER_GUARDIAN
    );

    /**
     * Returns {@code true} if the entity is classified as "large" — immune
     * to minecart ramming and capable of breaking a cart on collision.
     */
    public static boolean isLargeEntity(Entity entity) {
        return LARGE_ENTITIES.contains(entity.getType());
    }

    // ─── Custom damage type for death messages ─────────────────────────

    /** ResourceKey for the data-driven {@code overdueoverhauls:minecart_ram} damage type. */
    public static final ResourceKey<DamageType> MINECART_RAM =
            ResourceKey.create(Registries.DAMAGE_TYPE,
                    new ResourceLocation(OverdueOverhauls.MODID, "minecart_ram"));

    /**
     * Build a DamageSource that credits the minecart (directEntity) and
     * its rider (causingEntity) so death messages read:
     * <ul>
     *   <li>No rider: "Player was rammed by a Minecart"</li>
     *   <li>Rider:    "Player was rammed by RiderName in a Minecart"</li>
     * </ul>
     */
    private static DamageSource minecartRamSource(AbstractMinecart cart) {
        Entity rider = cart.getFirstPassenger();
        return new DamageSource(
                cart.level().registryAccess()
                        .registryOrThrow(Registries.DAMAGE_TYPE)
                        .getHolderOrThrow(MINECART_RAM),
                cart,   // directEntity  — the minecart itself
                rider   // causingEntity — player riding (null if empty)
        );
    }

    // ─── Mob ramming system (called from MinecartTickHandler) ──────────

    /** Minimum speed in blocks/sec to deal damage to mobs. */
    private static final double DAMAGE_SPEED_THRESHOLD_BPS = 4.0;

    /** Base damage at exactly 8 b/s.  Scales linearly above this. */
    private static final double BASE_DAMAGE = 2.0;

    /** Additional damage per b/s above the threshold. */
    private static final double DAMAGE_PER_BPS = 0.5;

    /** Base knockback strength at 8 b/s. */
    private static final double BASE_KNOCKBACK = 0.6;

    /** Additional knockback per b/s above threshold. */
    private static final double KNOCKBACK_PER_BPS = 0.04;

    /** Fraction of speed lost per mob hit (e.g. 0.05 = 5% slow per hit). */
    private static final double SPEED_LOSS_FRACTION = 0.05;

    /**
     * Tick-based mob collision handler. Called every server tick for each
     * loaded minecart via {@link MinecartTickHandler}.
     * <p>
     * Scans for living entities overlapping the cart's inflated bounding box.
     * Fast carts damage + knockback mobs; slow carts use vanilla push.
     */
    public static void tickMobCollision(AbstractMinecart cart) {
        if (cart.level().isClientSide()) return;

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

        // Early out: stationary carts can't ram anything
        if (hSpeed < 0.01) return;

        // Throttle the per-cart entity AABB scan to every other tick. A cart tops out near
        // 1.8 blocks/tick, so a mob cannot pass fully through the ~1.6-block detection box in
        // a single skipped tick — 50 ms of ram-detection latency is imperceptible. This halves
        // the only unthrottled per-cart entity scan, which matters on large rail networks where
        // every vanilla cart is auto-converted to an OO cart.
        if ((cart.tickCount & 1) != 0) return;

        double speedBps = hSpeed * 20.0;

        // Scan box: the cart's AABB inflated slightly for detection
        AABB scanBox = cart.getBoundingBox().inflate(0.3, 0.0, 0.3);
        List<LivingEntity> entities = cart.level().getEntitiesOfClass(
                LivingEntity.class, scanBox,
                e -> e.isAlive() && !e.isPassengerOfSameVehicle(cart)
                        && !cart.hasPassenger(e) && !(e instanceof Player && e.isSpectator())
                        && !(e.getVehicle() instanceof AbstractMinecart));

        if (entities.isEmpty()) return;

        for (LivingEntity victim : entities) {
            if (speedBps < DAMAGE_SPEED_THRESHOLD_BPS) {
                // Low speed: vanilla-like push but NO cart destruction.
                // The push already happens through vanilla's tick() collision.
                // We just ensure the cart doesn't break (handled in hurt() mixin).
                continue;
            }

            // ── Large entity: immune to ram — cart breaks instead ──
            if (isLargeEntity(victim)) {
                cart.setDeltaMovement(Vec3.ZERO);
                CrashHandler.breakCart(cart);
                return; // cart is destroyed, stop processing
            }

            // ── High speed: ram the mob ──

            // Direction from cart to mob (for knockback)
            Vec3 toMob = victim.position().subtract(cart.position());
            double horizDist = Math.sqrt(toMob.x * toMob.x + toMob.z * toMob.z);

            Vec3 knockDir;
            if (horizDist > 0.01) {
                knockDir = new Vec3(toMob.x / horizDist, 0, toMob.z / horizDist);
            } else if (hSpeed > 0.001) {
                // Mob directly on top of cart — push in movement direction
                knockDir = new Vec3(motion.x / hSpeed, 0, motion.z / hSpeed);
            } else {
                continue;
            }

            // Damage scales with speed above threshold
            double excessBps = speedBps - DAMAGE_SPEED_THRESHOLD_BPS;
            float damage = (float) (BASE_DAMAGE + excessBps * DAMAGE_PER_BPS);

            // Knockback scales with speed
            double knockStrength = BASE_KNOCKBACK + excessBps * KNOCKBACK_PER_BPS;
            double upKick = Math.min(knockStrength * 0.4, 0.6);

            // Apply damage with custom death message source
            DamageSource src = minecartRamSource(cart);
            victim.hurt(src, damage);

            // Apply knockback (sideways + upward)
            victim.setDeltaMovement(
                    knockDir.x * knockStrength,
                    upKick,
                    knockDir.z * knockStrength
            );
            victim.hurtMarked = true; // sync velocity to client

            // Slight speed loss on the cart per mob hit
            double factor = 1.0 - SPEED_LOSS_FRACTION;
            cart.setDeltaMovement(motion.x * factor, motion.y, motion.z * factor);
            // Re-compute after modification for next mob
            motion = cart.getDeltaMovement();
        }
    }

    // ─── Mount speed gate ──────────────────────────────────────────────

    /**
     * Prevents living entities from boarding a minecart that is moving
     * at or above the ram threshold. At that speed the ram event takes
     * priority — entities should be knocked away, not sucked in.
     */
    @SubscribeEvent
    public static void onEntityMount(EntityMountEvent event) {
        if (!event.isMounting()) return;
        if (event.getLevel().isClientSide()) return;

        Entity vehicle = event.getEntityBeingMounted();
        if (!(vehicle instanceof AbstractMinecart cart)) return;

        Entity rider = event.getEntityMounting();
        // Players can always mount (interact) — the speed check is for mobs only
        if (rider instanceof Player) return;

        double speedBps = TrainManager.getSpeedBps(cart);
        if (speedBps >= DAMAGE_SPEED_THRESHOLD_BPS) {
            event.setCanceled(true);
        }
    }

    // ─── Vehicle rider damage resistance ───────────────────────────────

    /** Damage multiplier for entities riding a minecart or boat. 0.6 = 40% reduction. */
    private static final double VEHICLE_RIDER_RESISTANCE = 0.6;

    /**
     * Reduces incoming damage for living entities currently riding a
     * minecart or boat. The vehicle hull absorbs part of the impact.
     */
    @SubscribeEvent
    public static void onLivingHurt(LivingHurtEvent event) {
        LivingEntity entity = event.getEntity();
        Entity vehicle = entity.getVehicle();
        if (vehicle instanceof AbstractMinecart || vehicle instanceof Boat) {
            event.setAmount((float) (event.getAmount() * VEHICLE_RIDER_RESISTANCE));
        }
    }
}
