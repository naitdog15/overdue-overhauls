package com.temog.notminelegacy.overdueoverhauls.minecart.events;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.DirectionController;
import com.temog.notminelegacy.overdueoverhauls.minecart.DirectionLockable;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.TrainLinkCache;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;

import java.lang.reflect.Method;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Handles chain-based minecart linking and unlinking.
 * <p>
 * <b>Link:</b> Right-click cart A with a Chain, then right-click cart B
 * with a Chain to link them. Consumes one chain on successful link.
 * <p>
 * <b>Break:</b> Attack / dig a linked minecart to progressively break
 * the nearest chain link, matching vanilla chain block properties
 * (hardness 5.0, pickaxe is best tool). Drops a chain item on break.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MinecartInteractionHandler {

    private static final Logger LOGGER = LogUtils.getLogger();

    private MinecartInteractionHandler() {}

    /**
     * Pending links: player UUID → entity ID of the first cart they clicked.
     * Cleared after timeout, successful link, or disconnect.
     */
    private static final Map<UUID, PendingLink> PENDING_LINKS = new HashMap<>();

    /** Pending link times out after 30 seconds (600 ticks). */
    private static final long PENDING_TIMEOUT_MS = 30_000L;

    /**
     * Break progress for chain digging.
     * Key = "playerUUID:frontCartId:backCartId", value = accumulated progress (0.0–1.0).
     * Resets if the player switches to a different chain or stops hitting for too long.
     */
    private static final Map<String, BreakProgress> BREAK_PROGRESS = new HashMap<>();

    /**
     * Chain block hardness (vanilla chain = 5.0).
     * Number of bare-hand hits to break = hardness * 5 = 25 hits.
     */
    private static final float CHAIN_HARDNESS = 5.0f;

    /** Max ticks between hits before progress resets. */
    private static final long BREAK_RESET_MS = 1_500L;

    // ─── Supplementaries Wrench ──────────────────────────────────────

    private static final ResourceLocation WRENCH_ID = new ResourceLocation("supplementaries", "wrench");

    /**
     * Cached reflection handle for {@code WrenchItem.playTurningEffects(BlockPos, boolean, Direction, Level, Player)}.
     * Resolved lazily on first wrench interaction; {@code null} until then or if the class isn't present.
     */
    private static Method wrenchPlayTurningEffects;
    private static boolean wrenchMethodResolved = false;

    // ─── Right-click interaction ───────────────────────────────────────

    @SubscribeEvent
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (event.getLevel().isClientSide()) return;
        if (!(event.getTarget() instanceof AbstractMinecart cart)) return;

        // Never allow gameplay interactions against vanilla carts.
        // Convert first, then let the player interact with the OO replacement.
        if (MinecartReplacementHandler.ensureOOMinecart(cart)) {
            if (!MinecartReplacementHandler.isOOMinecart(cart)) {
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.SUCCESS);
                return;
            }
        }

        Player player = event.getEntity();
        ItemStack held = player.getItemInHand(event.getHand());

        // Wrench rotation — intercept before chain logic (any sneak state)
        if (held.getItem() != Items.AIR && WRENCH_ID.equals(ForgeRegistries.ITEMS.getKey(held.getItem()))) {
            if (handleWrenchRotation(player, cart, held, event)) return;
        }

        // Sneaking right-click: chain interaction zone
        if (player.isShiftKeyDown()) {
            if (held.is(Items.CHAIN)) {
                event.setCanceled(true);
                handleLinkClick(player, cart, held);
            } else {
                // Sneaking without chain: suppress GUI / other interactions
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.PASS);
            }
            return;
        }

        // Not sneaking: let the entity's normal interact() handle it
    }

    /**
     * Rotates a minecart's registered travel direction when a player
     * right-clicks it with a Supplementaries Wrench. The direction cycles
     * between the two valid directions for the current rail axis
     * (e.g. NORTH↔SOUTH on a NS rail). Requires the cart to be at low speed.
     * <p>
     * Calls {@code WrenchItem.playTurningEffects} via reflection so the
     * official Supplementaries blue-ring particle and rotation sounds play.
     *
     * @return {@code true} if the interaction was handled (event canceled)
     */
    private static boolean handleWrenchRotation(Player player, AbstractMinecart cart,
                                                 ItemStack held, PlayerInteractEvent.EntityInteract event) {
        if (!DirectionController.isOnRail(cart)) return false;

        Direction.Axis railAxis = DirectionController.getRailAxis(cart);
        if (railAxis == null) return false; // on a curve — can't rotate meaningfully

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        boolean isMoving = hSpeed * 20.0 > 2.0;

        Direction current = DirectionController.getRegisteredDirection(cart);
        // Flip to the opposite direction on the same axis
        Direction rotated = current.getOpposite();

        // If current direction doesn't match the rail axis, snap to the rail axis first
        if (current.getAxis() != railAxis) {
            rotated = railAxis == Direction.Axis.Z ? Direction.NORTH : Direction.EAST;
        }

        DirectionController.setRegisteredDirection(cart, rotated);

        // Lock the direction on engine carts so it persists until cart destruction
        if (cart instanceof DirectionLockable lockable) {
            lockable.setDirectionLocked(true);
        }

        // Immediately sync the visual facing on carts with directional display blocks
        if (cart instanceof BlastFurnaceMinecartEntity bf) {
            bf.setVisualFacing(rotated);
        } else if (cart instanceof OOFurnaceMinecart fc) {
            fc.setVisualFacing(rotated);
        }

        if (isMoving) {
            // Live direction change: reverse horizontal velocity so the cart
            // immediately travels in the new direction at the same speed.
            // Also reverse train followers so the whole train flips cleanly.
            cart.setDeltaMovement(-motion.x, motion.y, -motion.z);

            // Reverse cruise direction for the train system
            CompoundTag data = cart.getPersistentData();
            float cruise = data.getFloat(TrainManager.CRUISE_SPEED);
            if (cruise > 0.001f) {
                // Keep cruise active — just the direction changed
                data.putBoolean(TrainManager.CRUISE_ACTIVE, true);
            }

            // Reverse linked carts in the train so they follow the new direction
            java.util.List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
            for (AbstractMinecart c : train) {
                if (c.getUUID().equals(cart.getUUID())) continue;
                Vec3 cm = c.getDeltaMovement();
                c.setDeltaMovement(-cm.x, cm.y, -cm.z);
                DirectionController.setRegisteredDirection(c, rotated);
                if (c instanceof DirectionLockable cl) {
                    cl.setDirectionLocked(true);
                }
                if (c instanceof BlastFurnaceMinecartEntity cbf) {
                    cbf.setVisualFacing(rotated);
                } else if (c instanceof OOFurnaceMinecart cfc) {
                    cfc.setVisualFacing(rotated);
                }
            }
        } else {
            // Stationary or near-stationary: halt the cart so the new
            // direction takes effect on the next acceleration.
            cart.setDeltaMovement(0, motion.y, 0);
            CompoundTag data = cart.getPersistentData();
            data.putFloat(TrainManager.CRUISE_SPEED, 0f);
            data.putBoolean(TrainManager.CRUISE_ACTIVE, false);
        }

        // Call Supplementaries' official WrenchItem.playTurningEffects for
        // the blue-ring particle effect and rotation sounds.
        // Direction.UP = rotation around Y axis (horizontal rotation).
        boolean isSneaking = player.isShiftKeyDown();
        invokePlayTurningEffects(cart.blockPosition(), isSneaking, Direction.UP, cart.level(), player);

        // Damage the wrench (1 durability) and swing the player's arm,
        // matching the official wrench interaction flow.
        held.hurtAndBreak(1, player, p -> p.broadcastBreakEvent(event.getHand()));
        player.swing(event.getHand());

        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);

        LOGGER.debug("Wrench rotated cart {} direction to {}{}", cart.getId(), rotated,
                isMoving ? " (live reversal)" : "");
        return true;
    }

    /**
     * Invokes {@code WrenchItem.playTurningEffects(BlockPos, boolean, Direction, Level, Player)}
     * via reflection. Falls back to a generic rotation sound if the method can't be found.
     */
    private static void invokePlayTurningEffects(BlockPos pos, boolean isSneaking,
                                                  Direction dir, Level level, Player player) {
        if (!wrenchMethodResolved) {
            wrenchMethodResolved = true;
            try {
                Class<?> wrenchClass = Class.forName(
                        "net.mehvahdjukaar.supplementaries.common.items.WrenchItem");
                wrenchPlayTurningEffects = wrenchClass.getMethod(
                        "playTurningEffects",
                        BlockPos.class, boolean.class, Direction.class, Level.class, Player.class);
            } catch (ClassNotFoundException | NoSuchMethodException e) {
                LOGGER.warn("[OO] Could not resolve WrenchItem.playTurningEffects — "
                        + "Supplementaries may not be loaded or API changed: {}", e.getMessage());
            }
        }

        if (wrenchPlayTurningEffects != null) {
            try {
                wrenchPlayTurningEffects.invoke(null, pos, isSneaking, dir, level, player);
            } catch (Exception e) {
                LOGGER.warn("[OO] Failed to invoke WrenchItem.playTurningEffects: {}", e.getMessage());
            }
        } else {
            // Fallback: generic rotation sound if Supplementaries isn't available
            level.playSound(null, pos, SoundEvents.ITEM_FRAME_ROTATE_ITEM,
                    SoundSource.BLOCKS, 1.0f, 1.0f);
        }
    }

    // ─── Link: two-click workflow ──────────────────────────────────────

    private static void handleLinkClick(Player player, AbstractMinecart cart, ItemStack held) {
        UUID playerId = player.getUUID();

        // Clean up expired pending links
        PENDING_LINKS.values().removeIf(PendingLink::isExpired);

        PendingLink pending = PENDING_LINKS.get(playerId);

        if (pending == null) {
            // First click — store as pending
            PENDING_LINKS.put(playerId, new PendingLink(cart.getId()));
            cart.level().playSound(null, cart.blockPosition(),
                    SoundEvents.CHAIN_STEP, SoundSource.BLOCKS, 0.7f, 1.4f);
            LOGGER.debug("Player {} started link from cart {}", player.getName().getString(), cart.getId());
            return;
        }

        // Second click — complete the link
        PENDING_LINKS.remove(playerId);

        if (pending.cartEntityId == cart.getId()) {
            // Clicked the same cart again — cancel
            cart.level().playSound(null, cart.blockPosition(),
                    SoundEvents.CHAIN_STEP, SoundSource.BLOCKS, 0.4f, 0.9f);
            return;
        }

        // Resolve the first cart
        net.minecraft.world.entity.Entity firstEntity = cart.level().getEntity(pending.cartEntityId);
        if (!(firstEntity instanceof AbstractMinecart firstCart) || !firstCart.isAlive()) {
            cart.level().playSound(null, cart.blockPosition(),
                    SoundEvents.CHAIN_STEP, SoundSource.BLOCKS, 0.4f, 0.9f);
            return;
        }

        // Check distance
        double dist = firstCart.position().distanceTo(cart.position());
        double maxDist = MinecartOverhaulConfig.TRAIN_CART_SPACING.get() + 1.0;
        if (dist > maxDist) {
            cart.level().playSound(null, cart.blockPosition(),
                    SoundEvents.CHAIN_STEP, SoundSource.BLOCKS, 0.4f, 0.9f);
            return;
        }

        // Check train length limits
        int combinedLen = TrainManager.getTrainLength(firstCart) + TrainManager.getTrainLength(cart);
        if (combinedLen > MinecartOverhaulConfig.MAX_TRAIN_LENGTH.get()) {
            cart.level().playSound(null, cart.blockPosition(),
                    SoundEvents.CHAIN_STEP, SoundSource.BLOCKS, 0.4f, 0.9f);
            return;
        }

        // Try linking (either direction — TrainManager.link picks front→back)
        boolean linked = TrainManager.link(firstCart, cart);
        if (!linked) {
            // Try the other way
            linked = TrainManager.link(cart, firstCart);
        }

        if (linked) {
            // Consume one chain
            if (!player.getAbilities().instabuild) {
                held.shrink(1);
            }

            cart.level().playSound(null, cart.blockPosition(),
                    SoundEvents.CHAIN_PLACE, SoundSource.BLOCKS, 1.0f, 1.6f);

            MinecartNetwork.sendLinkSync(firstCart);
            MinecartNetwork.sendLinkSync(cart);

            LOGGER.debug("Player {} linked carts {} and {}",
                    player.getName().getString(), firstCart.getId(), cart.getId());
        } else {
            cart.level().playSound(null, cart.blockPosition(),
                    SoundEvents.CHAIN_STEP, SoundSource.BLOCKS, 0.4f, 0.9f);
        }
    }

    // ─── Attack to dig / break chain ──────────────────────────────────

    /**
     * Attacking a linked minecart progressively damages the nearest
     * chain link, matching vanilla chain block mining properties.
     * <p>
     * Speed scales with tool: pickaxe > other > bare hand.
     * On full break → unlink + drop chain.
     */
    @SubscribeEvent
    public static void onAttackEntity(AttackEntityEvent event) {
        if (!(event.getTarget() instanceof AbstractMinecart cart)) return;

        Player player = event.getEntity();

        // Ensure left-clicking vanilla carts never interacts with vanilla logic.
        if (player.level().isClientSide()) {
            if (!MinecartReplacementHandler.isOOMinecart(cart)
                    && MinecartReplacementHandler.isReplaceableVanillaMinecart(cart)) {
                event.setCanceled(true);
                return;
            }
        } else if (MinecartReplacementHandler.ensureOOMinecart(cart)
                && !MinecartReplacementHandler.isOOMinecart(cart)) {
            event.setCanceled(true);
            return;
        }

        // Client side: cancel the event so vanilla doesn't damage the cart,
        // but do NOT preemptively clear the cache — let the server sync
        // be the source of truth for rendering.
        if (player.level().isClientSide()) {
            int backId  = TrainLinkCache.getBackLink(cart.getId());
            int frontId = TrainLinkCache.getFrontLink(cart.getId());
            if (backId >= 0 || frontId >= 0) {
                event.setCanceled(true);
            }
            return;
        }

        // ── Server side: progressive chain mining ──
        UUID backLink  = TrainManager.getBackLink(cart);
        UUID frontLink = TrainManager.getFrontLink(cart);
        if (backLink == null && frontLink == null) return; // not linked — let vanilla handle

        event.setCanceled(true); // don't damage the minecart

        // Use look-ray to pick which chain segment the player is aiming at
        boolean aimBack = isLookingAtBackLink(player, cart, backLink, frontLink);
        UUID targetLink = aimBack ? backLink : frontLink;
        AbstractMinecart other = TrainManager.resolve(cart.level(), targetLink);
        if (other == null) return;

        // Build a stable key: always use the smaller entity ID first
        int idA = Math.min(cart.getId(), other.getId());
        int idB = Math.max(cart.getId(), other.getId());
        String key = player.getUUID() + ":" + idA + ":" + idB;

        long now = System.currentTimeMillis();
        BreakProgress bp = BREAK_PROGRESS.get(key);
        if (bp == null || (now - bp.lastHitMs) > BREAK_RESET_MS) {
            bp = new BreakProgress();
            BREAK_PROGRESS.put(key, bp);
        }

        // Calculate per-hit progress matching vanilla chain block:
        //   base break time (ticks) = hardness * 1.5 / speed
        //   where speed depends on the tool.
        float speed = getBreakSpeed(player);
        float progressPerHit = speed / (CHAIN_HARDNESS * 1.5f);

        // Creative mode: instant break
        if (player.getAbilities().instabuild) {
            progressPerHit = 1.0f;
        }

        bp.progress += progressPerHit;
        bp.lastHitMs = now;

        if (bp.progress >= 1.0f) {
            // ── Chain fully broken ──
            BREAK_PROGRESS.remove(key);

            boolean unlinked;
            if (aimBack) {
                unlinked = TrainManager.unlinkBack(cart);
            } else {
                unlinked = TrainManager.unlinkFront(cart);
            }

            // Safety: verify the targeted link is actually gone
            if (!unlinked) {
                LOGGER.warn("[OO Chain] unlinkBack/Front returned false for cart {} (aim={})",
                        cart.getId(), aimBack ? "back" : "front");
            }
            UUID postBack  = TrainManager.getBackLink(cart);
            UUID postFront = TrainManager.getFrontLink(cart);
            if (aimBack && postBack != null) {
                LOGGER.error("[OO Chain] backLink STILL SET after unlinkBack! cart={} link={}",
                        cart.getId(), postBack);
                TrainManager.setBackLink(cart, null); // force-clear
            }
            if (!aimBack && postFront != null) {
                LOGGER.error("[OO Chain] frontLink STILL SET after unlinkFront! cart={} link={}",
                        cart.getId(), postFront);
                TrainManager.setFrontLink(cart, null); // force-clear
            }

            // Drop chain
            if (MinecartOverhaulConfig.RETURN_CHAIN_ON_BREAK.get()) {
                cart.spawnAtLocation(new ItemStack(Items.CHAIN));
            }

            cart.level().playSound(null, cart.blockPosition(),
                    SoundEvents.CHAIN_BREAK, SoundSource.BLOCKS, 1.0f, 1.0f);

            MinecartNetwork.sendLinkSync(cart);
            if (other.isAlive()) {
                MinecartNetwork.sendLinkSync(other);
            }

            LOGGER.info("[OO Chain] Player {} broke chain between carts {} and {} (aim={})",
                    player.getName().getString(), cart.getId(), other.getId(),
                    aimBack ? "back" : "front");
        } else {
            // ── Partial hit: play dig sound ──
            cart.level().playSound(null, cart.blockPosition(),
                    SoundEvents.CHAIN_HIT, SoundSource.BLOCKS, 0.5f,
                    0.8f + 0.4f * bp.progress);
        }
    }

    /**
     * Calculate break speed for the player's held item against a chain.
     * Mirrors {@code net.minecraft.world.level.block.state.BlockState#getDestroySpeed}
     * logic for the chain block (requires pickaxe, part of mineable/pickaxe tag).
     * <p>
     * Pickaxe tiers (base speeds): Wood=2, Stone=4, Iron=6, Diamond=8, Netherite=9, Gold=12.
     * Efficiency enchantment adds (level² + 1).
     * Non-pickaxe tools: speed = 1.0 (bare hand speed).
     */
    private static float getBreakSpeed(Player player) {
        ItemStack tool = player.getMainHandItem();

        // Check if the item is a pickaxe (tagged as minecraft:pickaxes)
        if (tool.is(ItemTags.PICKAXES)) {
            // Use the item's innate destroy speed against a chain block
            // For tagged tools: the tier speed * 1.0 (correct tool)
            float base = tool.getDestroySpeed(
                    net.minecraft.world.level.block.Blocks.CHAIN.defaultBlockState());
            int efficiency = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.BLOCK_EFFICIENCY, tool);
            if (efficiency > 0) {
                base += efficiency * efficiency + 1;
            }
            return base;
        }

        // Not a pickaxe: use bare-hand speed (1.0)
        return 1.0f;
    }

    // ─── Sync on tracking start ─────────────────────────────────────

    /**
     * When a player starts tracking a minecart, send the current link
     * state so the client-side renderer can draw chains immediately.
     */
    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (!(event.getTarget() instanceof AbstractMinecart cart)) return;
        if (!(event.getEntity() instanceof ServerPlayer sp)) return;
        MinecartNetwork.sendLinkSyncToPlayer(cart, sp);
    }

    // ─── Cleanup on disconnect ──────────────────────────────────────

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID playerId = event.getEntity().getUUID();
        PENDING_LINKS.remove(playerId);
        // Also clear any in-progress chain-break state for this player
        BREAK_PROGRESS.entrySet().removeIf(e -> e.getKey().startsWith(playerId.toString()));
    }

    // ─── Periodic stale-entry eviction ──────────────────────────────

    private static int cleanupTicker = 0;
    private static final int CLEANUP_INTERVAL = 200; // every 10 seconds

    @SubscribeEvent
    public static void onServerTick(net.minecraftforge.event.TickEvent.ServerTickEvent event) {
        if (event.phase != net.minecraftforge.event.TickEvent.Phase.END) return;
        if (++cleanupTicker < CLEANUP_INTERVAL) return;
        cleanupTicker = 0;
        long now = System.currentTimeMillis();
        BREAK_PROGRESS.entrySet().removeIf(e -> (now - e.getValue().lastHitMs) > BREAK_RESET_MS);
        PENDING_LINKS.values().removeIf(PendingLink::isExpired);
    }

    // ─── Client-side cache clearing ─────────────────────────────────

    /**
     * Immediately clear the nearest chain link from the client-side cache.
     * This makes the chain visual disappear instantly without waiting for
     * the server packet roundtrip.
     */
    private static void clearNearestLinkClient(Player player, AbstractMinecart cart) {
        int backId  = TrainLinkCache.getBackLink(cart.getId());
        int frontId = TrainLinkCache.getFrontLink(cart.getId());
        if (backId < 0 && frontId < 0) return;

        Vec3 eye  = player.getEyePosition();
        Vec3 look = player.getLookAngle();

        double backDist  = Double.MAX_VALUE;
        double frontDist = Double.MAX_VALUE;

        if (backId >= 0) {
            Entity backE = cart.level().getEntity(backId);
            if (backE != null) {
                Vec3 mid = cart.position().add(backE.position()).scale(0.5);
                backDist = distToRay(eye, look, mid);
            }
        }
        if (frontId >= 0) {
            Entity frontE = cart.level().getEntity(frontId);
            if (frontE != null) {
                Vec3 mid = cart.position().add(frontE.position()).scale(0.5);
                frontDist = distToRay(eye, look, mid);
            }
        }

        if (backDist <= frontDist && backId >= 0) {
            // Clear this cart's back link (this cart owns that back-link entry)
            TrainLinkCache.setBackLink(cart.getId(), -1);
        } else if (frontId >= 0) {
            // Clear the front cart's back link (the front cart owns that entry)
            TrainLinkCache.setBackLink(frontId, -1);
        }
    }

    // ─── Look-ray targeting ─────────────────────────────────────────

    /**
     * Determine whether the player's look-ray is closer to the back-link
     * chain segment or the front-link chain segment of the given cart.
     * Falls back to {@code true} (back) when only one link exists.
     */
    private static boolean isLookingAtBackLink(
            Player player, AbstractMinecart cart,
            @javax.annotation.Nullable UUID backLink,
            @javax.annotation.Nullable UUID frontLink) {

        if (backLink == null) return false;
        if (frontLink == null) return true;

        Vec3 eye  = player.getEyePosition();
        Vec3 look = player.getLookAngle();

        double backDist  = Double.MAX_VALUE;
        double frontDist = Double.MAX_VALUE;

        AbstractMinecart backCart = TrainManager.resolve(cart.level(), backLink);
        if (backCart != null) {
            Vec3 mid = cart.position().add(backCart.position()).scale(0.5);
            backDist = distToRay(eye, look, mid);
        }

        AbstractMinecart frontCart = TrainManager.resolve(cart.level(), frontLink);
        if (frontCart != null) {
            Vec3 mid = cart.position().add(frontCart.position()).scale(0.5);
            frontDist = distToRay(eye, look, mid);
        }

        return backDist <= frontDist;
    }

    /**
     * Perpendicular distance from a point to a ray.
     * Returns {@link Double#MAX_VALUE} if the point is behind the origin.
     */
    private static double distToRay(Vec3 origin, Vec3 dir, Vec3 point) {
        Vec3 toPoint = point.subtract(origin);
        double t = toPoint.dot(dir);
        if (t < 0) return Double.MAX_VALUE;
        Vec3 projected = origin.add(dir.scale(t));
        return projected.distanceTo(point);
    }

    // ─── Inner data classes ─────────────────────────────────────────

    private static final class PendingLink {
        final int cartEntityId;
        final long createdAtMs;

        PendingLink(int cartEntityId) {
            this.cartEntityId = cartEntityId;
            this.createdAtMs = System.currentTimeMillis();
        }

        boolean isExpired() {
            return System.currentTimeMillis() - createdAtMs > PENDING_TIMEOUT_MS;
        }
    }

    /** Tracks accumulated break progress for a chain being mined. */
    private static final class BreakProgress {
        float progress;
        long lastHitMs;

        BreakProgress() {
            this.progress = 0.0f;
            this.lastHitMs = System.currentTimeMillis();
        }
    }
}

