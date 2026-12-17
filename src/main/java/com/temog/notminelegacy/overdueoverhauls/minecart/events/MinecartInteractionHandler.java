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
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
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
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;

import java.lang.reflect.Method;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;

import javax.annotation.Nullable;

/**
 * Handles chain-based minecart linking and unlinking.
 * <p>
 * <b>Link:</b> Sneak + right-click cart A with a Chain, then cart B with a
 * Chain to link them. Consumes one chain on successful link (config).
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
     * Pending links: player UUID → the first cart they clicked.
     * Cleared after timeout, successful link, same-cart cancel, dimension
     * mismatch or disconnect. Kept across retryable failures.
     */
    private static final Map<UUID, PendingLink> PENDING_LINKS = new HashMap<>();

    /** Pending link times out after 30 seconds (600 ticks). */
    private static final long PENDING_TIMEOUT_TICKS = 600L;

    /**
     * Break progress for chain digging, keyed by player + chain segment.
     * Value = accumulated progress (0.0–1.0). Resets if the player switches
     * to a different chain or stops hitting for too long.
     */
    private static final Map<BreakKey, BreakProgress> BREAK_PROGRESS = new HashMap<>();

    /**
     * Chain block hardness (vanilla chain = 5.0).
     * Per full-strength bare-hand hit progress = 1 / (hardness * 1.5), so a
     * bare hand needs 8 full-strength hits (7.5 rounded up).
     */
    private static final float CHAIN_HARDNESS = 5.0f;

    /** Max ticks (1.5 s) between hits before progress resets. */
    private static final long BREAK_RESET_TICKS = 30L;

    /** NBT flag owned by TrainManager (private there): cart is rolling in soft reverse. */
    private static final String WAS_REVERSING = "OO_WasReversing";

    /** Look-ray length used for chain targeting. */
    private static final double CHAIN_TARGET_REACH = 8.0;

    private static final String MSG_PREFIX = "message.overdueoverhauls.minecart.";

    /** Placeholder cart id in a {@link BreakKey} for a link whose partner cart is not resolved. */
    private static final int UNRESOLVED_CART_ID = -1;

    /** Pending-link marker particles are sent every this many server ticks. */
    private static final int PENDING_MARKER_INTERVAL = 10;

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

        // Sneaking right-click with a chain: the link gesture. Anything else
        // (containers, other mods' items) is left to the normal interaction.
        if (player.isShiftKeyDown() && held.is(Items.CHAIN)) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            handleLinkClick(player, cart, held);
        }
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
        // Sneak + wrench on a locked engine toggles the lock off for the whole train.
        if (player.isShiftKeyDown() && cart instanceof DirectionLockable lockable
                && lockable.isDirectionLocked()) {
            List<AbstractMinecart> lockedTrain = TrainManager.getTrainCarts(cart);
            lockable.setDirectionLocked(false);
            for (AbstractMinecart c : lockedTrain) {
                if (c instanceof DirectionLockable cl) cl.setDirectionLocked(false);
            }
            player.displayClientMessage(Component.translatable(MSG_PREFIX + "wrench_unlocked"), true);
            finishWrench(player, cart, held, event);
            LOGGER.debug("Wrench unlocked direction of cart {}", cart.getId());
            return true;
        }

        if (!DirectionController.isOnRail(cart)) {
            refuseWrench(player, event, "wrench_off_rail");
            return true;
        }

        Direction.Axis railAxis = DirectionController.getRailAxis(cart);
        if (railAxis == null) { // on a curve — can't rotate meaningfully
            refuseWrench(player, event, "wrench_curve");
            return true;
        }

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        boolean isMoving = hSpeed * 20.0 > 2.0;

        Direction rotated;
        if (isMoving) {
            // Reverse the ACTUAL motion (a cart rolling backward down a slope
            // must flip to its real travel direction, not the registered one).
            rotated = Direction.getNearest(motion.x, 0, motion.z).getOpposite();
            if (rotated.getAxis() != railAxis) {
                double along = railAxis == Direction.Axis.Z ? motion.z : motion.x;
                rotated = Direction.fromAxisAndDirection(railAxis,
                        along > 0 ? Direction.AxisDirection.NEGATIVE : Direction.AxisDirection.POSITIVE);
            }
        } else {
            // Stationary: flip the registered direction on the same axis
            Direction current = DirectionController.getRegisteredDirection(cart);
            rotated = current.getOpposite();

            // If current direction doesn't match the rail axis, snap to the rail axis first
            if (current.getAxis() != railAxis) {
                rotated = railAxis == Direction.Axis.Z ? Direction.NORTH : Direction.EAST;
            }
        }

        applyWrenchDirection(cart, rotated);

        if (isMoving) {
            // Live direction change: reverse horizontal velocity so the cart
            // immediately travels in the new direction at the same speed.
            // Also reverse train followers so the whole train flips cleanly.
            cart.setDeltaMovement(-motion.x, motion.y, -motion.z);

            // Keep cruise active — just the direction changed
            CompoundTag data = cart.getPersistentData();
            float cruise = data.getFloat(TrainManager.CRUISE_SPEED);
            if (cruise > 0.001f) {
                data.putBoolean(TrainManager.CRUISE_ACTIVE, true);
            }

            for (AbstractMinecart c : TrainManager.getTrainCarts(cart)) {
                if (c == cart) continue;
                Vec3 cm = c.getDeltaMovement();
                c.setDeltaMovement(-cm.x, cm.y, -cm.z);
            }
        } else {
            // Stationary or near-stationary: halt the whole train so the new
            // direction takes effect on the next acceleration.
            List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
            haltForDirectionChange(cart);
            for (AbstractMinecart c : train) {
                if (c != cart) haltForDirectionChange(c);
            }
        }

        boolean facingLocked = cart instanceof DirectionLockable dl && dl.isDirectionLocked();
        linkMessage(player, facingLocked ? "wrench_facing_locked" : "wrench_facing",
                Component.translatable(MSG_PREFIX + "direction." + rotated.getName()));
        finishWrench(player, cart, held, event);

        LOGGER.debug("Wrench rotated cart {} direction to {}{}", cart.getId(), rotated,
                isMoving ? " (live reversal)" : "");
        return true;
    }

    /** Wrench refusal: tell the player why, swallow the click, spend no durability. */
    private static void refuseWrench(Player player, PlayerInteractEvent.EntityInteract event, String key) {
        linkMessage(player, key);
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
    }

    /** Stop a cart's horizontal motion and cruise/reverse state (stationary wrench). */
    private static void haltForDirectionChange(AbstractMinecart c) {
        Vec3 m = c.getDeltaMovement();
        c.setDeltaMovement(0, m.y, 0);
        CompoundTag data = c.getPersistentData();
        data.putFloat(TrainManager.CRUISE_SPEED, 0f);
        data.putBoolean(TrainManager.CRUISE_ACTIVE, false);
        data.putBoolean(WAS_REVERSING, false);
    }

    /**
     * Apply a wrench direction to every cart in the train: registered
     * direction, direction lock (engines) and visual facing.
     *
     * @return {@code true} if at least one cart was direction-locked
     */
    private static boolean applyWrenchDirection(AbstractMinecart cart, Direction rotated) {
        boolean locked = applyWrenchDirectionTo(cart, rotated);
        for (AbstractMinecart c : TrainManager.getTrainCarts(cart)) {
            if (c == cart) continue;
            locked |= applyWrenchDirectionTo(c, rotated);
        }
        return locked;
    }

    private static boolean applyWrenchDirectionTo(AbstractMinecart c, Direction rotated) {
        DirectionController.setRegisteredDirection(c, rotated);

        boolean locked = false;
        // Lock the direction on engine carts so it persists until unlocked or destroyed
        if (c instanceof DirectionLockable lockable) {
            lockable.setDirectionLocked(true);
            locked = true;
        }

        // Immediately sync the visual facing on carts with directional display blocks
        if (c instanceof BlastFurnaceMinecartEntity bf) {
            bf.setVisualFacing(rotated);
        } else if (c instanceof OOFurnaceMinecart fc) {
            fc.setVisualFacing(rotated);
        }
        return locked;
    }

    /** Shared wrench epilogue: effects, durability, swing, cancel the event. */
    private static void finishWrench(Player player, AbstractMinecart cart, ItemStack held,
                                     PlayerInteractEvent.EntityInteract event) {
        // Call Supplementaries' official WrenchItem.playTurningEffects for
        // the blue-ring particle effect and rotation sounds.
        // Direction.UP = rotation around Y axis (horizontal rotation).
        invokePlayTurningEffects(cart.blockPosition(), player.isShiftKeyDown(), Direction.UP,
                cart.level(), player);

        // Damage the wrench (1 durability) and swing the player's arm,
        // matching the official wrench interaction flow.
        held.hurtAndBreak(1, player, p -> p.broadcastBreakEvent(event.getHand()));
        player.swing(event.getHand());

        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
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

    private static void chainStep(Level level, AbstractMinecart cart, float volume, float pitch) {
        level.playSound(null, cart.blockPosition(), SoundEvents.CHAIN_STEP,
                SoundSource.BLOCKS, volume, pitch);
    }

    private static void linkMessage(Player player, String key, Object... args) {
        player.displayClientMessage(Component.translatable(MSG_PREFIX + key, args), true);
    }

    private static void handleLinkClick(Player player, AbstractMinecart cart, ItemStack held) {
        UUID playerId = player.getUUID();
        Level level = cart.level();
        long now = level.getGameTime();

        // Clean up expired pending links (the clicker's own missing cart is
        // reported as link_lost below instead).
        MinecraftServer server = level.getServer();
        if (server != null) expirePendingLinks(server, now, playerId);

        PendingLink pending = PENDING_LINKS.get(playerId);

        if (pending == null) {
            // A cart with both slots taken can never start a link
            String refusal = firstClickRefusalKey(cart);
            if (refusal != null) {
                chainStep(level, cart, 0.4f, 0.6f);
                player.displayClientMessage(Component.translatable(refusal), true);
                return;
            }

            // First click — store as pending
            PENDING_LINKS.put(playerId, new PendingLink(cart.getId(), level.dimension(), now));
            chainStep(level, cart, 0.7f, 1.4f);
            linkMessage(player, "link_selected");
            LOGGER.debug("Player {} started link from cart {}", player.getScoreboardName(), cart.getId());
            return;
        }

        // Second click — complete the link

        if (pending.dimension != level.dimension()) {
            // First cart is in another dimension — start over
            PENDING_LINKS.remove(playerId);
            chainStep(level, cart, 0.4f, 0.9f);
            linkMessage(player, "link_failed");
            return;
        }

        if (pending.cartEntityId == cart.getId()) {
            // Clicked the same cart again — cancel
            PENDING_LINKS.remove(playerId);
            chainStep(level, cart, 0.4f, 1.1f);
            linkMessage(player, "link_cancelled");
            return;
        }

        // Resolve the first cart
        Entity firstEntity = level.getEntity(pending.cartEntityId);
        if (!(firstEntity instanceof AbstractMinecart firstCart) || !firstCart.isAlive()) {
            // First cart is gone — selection is no longer valid
            PENDING_LINKS.remove(playerId);
            chainStep(level, cart, 0.4f, 0.9f);
            linkMessage(player, "link_lost");
            return;
        }

        // From here on every failure is retryable: the pending selection is kept.

        // Check distance
        double dist = firstCart.position().distanceTo(cart.position());
        double maxDist = MinecartOverhaulConfig.TRAIN_CART_SPACING.get() + 1.0;
        if (dist > maxDist) {
            chainStep(level, cart, 0.4f, 0.5f);
            linkMessage(player, "link_too_far");
            return;
        }

        // Both carts must be on rails
        if (!TrainManager.isOnRail(firstCart) || !TrainManager.isOnRail(cart)) {
            chainStep(level, cart, 0.4f, 0.6f);
            linkMessage(player, "link_off_rail");
            return;
        }

        // Already the same train
        if (TrainManager.getTrainCarts(firstCart).contains(cart)) {
            chainStep(level, cart, 0.4f, 0.7f);
            linkMessage(player, "link_same_train");
            return;
        }

        // Check train length limits
        int maxLen = MinecartOverhaulConfig.MAX_TRAIN_LENGTH.get();
        int combinedLen = TrainManager.getTrainLength(firstCart) + TrainManager.getTrainLength(cart);
        if (combinedLen > maxLen) {
            chainStep(level, cart, 0.4f, 0.8f);
            linkMessage(player, "link_train_full", maxLen);
            return;
        }

        // Both ends need a free slot in at least one orientation
        String slotRefusal = linkRefusalKey(firstCart, cart);
        if (slotRefusal != null) {
            chainStep(level, cart, 0.4f, 0.65f);
            player.displayClientMessage(Component.translatable(slotRefusal), true);
            return;
        }

        // Try linking (either direction — TrainManager.link picks front→back)
        boolean linked = TrainManager.link(firstCart, cart);
        if (!linked) {
            // Try the other way
            linked = TrainManager.link(cart, firstCart);
        }

        if (linked) {
            PENDING_LINKS.remove(playerId);

            // Consume one chain (config; creative players keep theirs)
            if (MinecartOverhaulConfig.CONSUME_CHAIN_ON_LINK.get() && !player.getAbilities().instabuild) {
                held.shrink(1);
            }

            level.playSound(null, cart.blockPosition(),
                    SoundEvents.CHAIN_PLACE, SoundSource.BLOCKS, 1.0f, 1.6f);

            MinecartNetwork.sendLinkSync(firstCart);
            MinecartNetwork.sendLinkSync(cart);

            linkMessage(player, "link_done");
            LOGGER.debug("Player {} linked carts {} and {}",
                    player.getScoreboardName(), firstCart.getId(), cart.getId());
        } else {
            // Retryable: the selection is kept
            chainStep(level, cart, 0.4f, 0.9f);
            linkMessage(player, "link_retry");
        }
    }

    /**
     * First-click refusal: a cart whose front and back links are both taken
     * cannot start a link.
     *
     * @return the full lang key to show, or {@code null} when the cart may be selected
     */
    @Nullable
    public static String firstClickRefusalKey(AbstractMinecart cart) {
        if (TrainManager.hasFrontLink(cart) && TrainManager.hasBackLink(cart)) {
            return MSG_PREFIX + "link_cart_full";
        }
        return null;
    }

    /**
     * Slot refusal for the second click: linking needs one cart's back slot and
     * the other cart's front slot free (in either orientation).
     *
     * @return the full lang key to show, or {@code null} when some orientation is free
     */
    @Nullable
    public static String linkRefusalKey(AbstractMinecart first, AbstractMinecart second) {
        boolean firstInFront = !TrainManager.hasBackLink(first) && !TrainManager.hasFrontLink(second);
        boolean secondInFront = !TrainManager.hasBackLink(second) && !TrainManager.hasFrontLink(first);
        return firstInFront || secondInFront ? null : MSG_PREFIX + "link_slot_taken";
    }

    /** Test seam: the cart entity id the player currently has selected, if any. */
    public static OptionalInt getPendingLinkCartId(UUID player) {
        PendingLink p = PENDING_LINKS.get(player);
        return p == null ? OptionalInt.empty() : OptionalInt.of(p.cartEntityId);
    }

    /** Resolve a pending selection's cart (same dimension as selected), or null if gone. */
    @Nullable
    private static AbstractMinecart resolvePendingCart(MinecraftServer server, PendingLink p) {
        ServerLevel sl = server.getLevel(p.dimension);
        if (sl == null) return null;
        Entity e = sl.getEntity(p.cartEntityId);
        return e instanceof AbstractMinecart m && m.isAlive() ? m : null;
    }

    /**
     * Drop pending selections that timed out or whose cart is gone, telling
     * each online owner. {@code skipMissingCheckFor} keeps that player's own
     * missing-cart case for the click path (reported as link_lost).
     */
    private static void expirePendingLinks(MinecraftServer server, long now, @Nullable UUID skipMissingCheckFor) {
        Iterator<Map.Entry<UUID, PendingLink>> it = PENDING_LINKS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, PendingLink> entry = it.next();
            PendingLink p = entry.getValue();
            boolean gone = p.isExpired(now)
                    || (!entry.getKey().equals(skipMissingCheckFor) && resolvePendingCart(server, p) == null);
            if (!gone) continue;
            it.remove();
            ServerPlayer owner = server.getPlayerList().getPlayer(entry.getKey());
            if (owner != null) linkMessage(owner, "link_expired");
        }
    }

    /** Sparkle above each pending cart, visible only to the player who selected it. */
    private static void spawnPendingMarkers(MinecraftServer server) {
        for (Map.Entry<UUID, PendingLink> entry : PENDING_LINKS.entrySet()) {
            ServerPlayer owner = server.getPlayerList().getPlayer(entry.getKey());
            if (owner == null) continue;
            PendingLink p = entry.getValue();
            ServerLevel level = owner.serverLevel();
            if (level.dimension() != p.dimension) continue;
            AbstractMinecart cart = resolvePendingCart(server, p);
            if (cart == null) continue;
            level.sendParticles(owner, ParticleTypes.END_ROD, true,
                    cart.getX(), cart.getY() + 1.2, cart.getZ(), 2, 0.1, 0.1, 0.1, 0.01);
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
        if (targetLink == null) return;
        // Null when the partner is not loaded: the dangling side can still be cut.
        AbstractMinecart other = TrainManager.resolve(cart.level(), targetLink);

        // Stable key: the segment is identified by its front and back cart
        BreakKey key;
        if (other != null) {
            key = aimBack
                    ? new BreakKey(player.getUUID(), cart.getId(), other.getId())
                    : new BreakKey(player.getUUID(), other.getId(), cart.getId());
        } else {
            key = aimBack
                    ? new BreakKey(player.getUUID(), cart.getId(), UNRESOLVED_CART_ID)
                    : new BreakKey(player.getUUID(), UNRESOLVED_CART_ID, cart.getId());
        }

        long now = cart.level().getGameTime();
        BreakProgress bp = BREAK_PROGRESS.get(key);
        if (bp == null || (now - bp.lastHitTick) > BREAK_RESET_TICKS) {
            bp = new BreakProgress(now);
            BREAK_PROGRESS.put(key, bp);
        }

        // Calculate per-hit progress matching vanilla chain block:
        //   base break time (ticks) = hardness * 1.5 / speed
        //   where speed depends on the tool; weak (spammed) swings count less.
        float speed = getBreakSpeed(player);
        float progressPerHit = speed / (CHAIN_HARDNESS * 1.5f)
                * player.getAttackStrengthScale(0.5f);
        // The cancelled attack never reaches Player.attack's own reset, so
        // restart the cooldown here or every spam-click would read full strength.
        player.resetAttackStrengthTicker();

        // Creative mode: instant break
        if (player.getAbilities().instabuild) {
            progressPerHit = 1.0f;
        }

        bp.progress += progressPerHit;
        bp.lastHitTick = now;

        // Effects play at the aimed segment's midpoint (the cart itself when unresolved)
        Vec3 fx = other != null
                ? cart.position().add(other.position()).scale(0.5).add(0.0, 0.35, 0.0)
                : cart.position().add(0.0, 0.35, 0.0);

        if (bp.progress >= 1.0f) {
            // ── Chain fully broken ──
            BREAK_PROGRESS.remove(key);

            boolean cleared;
            if (other != null) {
                // Front = the cart whose BACK link is the other cart.
                AbstractMinecart front = aimBack ? cart : other;
                AbstractMinecart back  = aimBack ? other : cart;
                // breakLink plays the break sound/particles and syncs both carts.
                cleared = TrainManager.breakLink(front, back, TrainManager.BreakReason.MANUAL, false);
                if (!cleared) {
                    // Inconsistent link (partner does not point back): clear this side only.
                    cleared = aimBack ? TrainManager.unlinkBack(cart) : TrainManager.unlinkFront(cart);
                    if (cleared) playBreakEffects(cart.level(), fx);
                }
            } else {
                // Unresolved partner: unlink tolerates it, clears only this side and syncs this cart.
                cleared = aimBack ? TrainManager.unlinkBack(cart) : TrainManager.unlinkFront(cart);
                if (cleared) playBreakEffects(cart.level(), fx);
            }

            if (cleared) {
                // Return the chain to the player (none for creative players)
                if (MinecartOverhaulConfig.RETURN_CHAIN_ON_UNLINK.get() && !player.getAbilities().instabuild) {
                    giveChain(player, cart, other != null ? other : cart);
                }
                linkMessage(player, "link_broken");
            } else {
                LOGGER.warn("[OO Chain] nothing to unlink for cart {} (aim={})",
                        cart.getId(), aimBack ? "back" : "front");
            }

            LOGGER.debug("[OO Chain] Player {} broke chain of cart {} towards {} (aim={})",
                    player.getScoreboardName(), cart.getId(),
                    other != null ? String.valueOf(other.getId()) : "unresolved",
                    aimBack ? "back" : "front");
        } else {
            // ── Partial hit: dig sound + chip particles at the segment ──
            cart.level().playSound(null, fx.x, fx.y, fx.z,
                    SoundEvents.CHAIN_HIT, SoundSource.NEUTRAL, 0.5f,
                    0.8f + 0.4f * bp.progress);
            sendChainParticles(cart.level(), fx, 2);
        }
    }

    /** Break sound and chip particles for a cut that TrainManager.breakLink did not handle. */
    private static void playBreakEffects(Level level, Vec3 at) {
        level.playSound(null, at.x, at.y, at.z, SoundEvents.CHAIN_BREAK, SoundSource.NEUTRAL,
                1.0f, 0.9f + level.random.nextFloat() * 0.2f);
        sendChainParticles(level, at, 6);
    }

    private static void sendChainParticles(Level level, Vec3 at, int count) {
        if (level instanceof ServerLevel sl) {
            sl.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(Items.CHAIN)),
                    at.x, at.y, at.z, count, 0.1, 0.1, 0.1, 0.03);
        }
    }

    /** Give a chain to the player; if the inventory is full, drop it at the segment midpoint. */
    private static void giveChain(Player player, AbstractMinecart a, AbstractMinecart b) {
        ItemStack chain = new ItemStack(Items.CHAIN);
        if (player.getInventory().add(chain)) return;
        Vec3 mid = a.position().add(b.position()).scale(0.5);
        ItemEntity drop = new ItemEntity(a.level(), mid.x, mid.y + 0.5, mid.z, chain);
        drop.setDefaultPickUpDelay();
        a.level().addFreshEntity(drop);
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
     * state so the client-side renderer can draw chains immediately. The
     * link is owned by the front cart, so the front partner is synced too.
     */
    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (!(event.getTarget() instanceof AbstractMinecart cart)) return;
        if (!(event.getEntity() instanceof ServerPlayer sp)) return;
        MinecartNetwork.sendLinkSyncToPlayer(cart, sp);

        UUID frontUuid = TrainManager.getFrontLink(cart);
        if (frontUuid != null) {
            AbstractMinecart front = TrainManager.resolve(cart.level(), frontUuid);
            if (front != null) {
                MinecartNetwork.sendLinkSyncToPlayer(front, sp);
            }
        }
    }

    // ─── Cleanup on disconnect / server stop ────────────────────────

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID playerId = event.getEntity().getUUID();
        PENDING_LINKS.remove(playerId);
        TrainManager.forgetPlayer(playerId);
        DirectionController.forgetPlayer(playerId);
        // Also clear any in-progress chain-break state for this player
        BREAK_PROGRESS.keySet().removeIf(k -> k.player().equals(playerId));
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        PENDING_LINKS.clear();
        BREAK_PROGRESS.clear();
        cleanupTicker = 0;
        DirectionController.resetAll();
    }

    // ─── Periodic stale-entry eviction ──────────────────────────────

    private static int cleanupTicker = 0;
    private static final int CLEANUP_INTERVAL = 200; // every 10 seconds

    @SubscribeEvent
    public static void onServerTick(net.minecraftforge.event.TickEvent.ServerTickEvent event) {
        if (event.phase != net.minecraftforge.event.TickEvent.Phase.END) return;
        MinecraftServer server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        cleanupTicker++;
        if (cleanupTicker % PENDING_MARKER_INTERVAL == 0 && !PENDING_LINKS.isEmpty()) {
            // Expire first so a timed-out selection is announced promptly (not up to 10 s late),
            // then sparkle the survivors.
            expirePendingLinks(server, server.overworld().getGameTime(), null);
            spawnPendingMarkers(server);
        }
        if (cleanupTicker < CLEANUP_INTERVAL) return;
        cleanupTicker = 0;
        long now = server.overworld().getGameTime();
        BREAK_PROGRESS.values().removeIf(bp -> (now - bp.lastHitTick) > BREAK_RESET_TICKS);
        expirePendingLinks(server, now, null);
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
            backDist = rayToSegmentDistance(eye, look, cart.position(), backCart.position());
        }

        AbstractMinecart frontCart = TrainManager.resolve(cart.level(), frontLink);
        if (frontCart != null) {
            frontDist = rayToSegmentDistance(eye, look, cart.position(), frontCart.position());
        }

        return backDist <= frontDist;
    }

    /**
     * Shortest distance between the look ray (origin + dir, limited to
     * {@link #CHAIN_TARGET_REACH}) and the chain segment a→b, using the
     * closest-points-between-two-segments construction.
     */
    private static double rayToSegmentDistance(Vec3 origin, Vec3 dir, Vec3 a, Vec3 b) {
        final double eps = 1.0e-9;
        Vec3 d1 = dir.scale(CHAIN_TARGET_REACH); // ray segment: origin → origin + d1
        Vec3 d2 = b.subtract(a);                 // chain segment: a → b
        Vec3 r = origin.subtract(a);
        double aa = d1.dot(d1);
        double ee = d2.dot(d2);
        double f = d2.dot(r);
        double s;
        double t;

        if (aa <= eps && ee <= eps) {
            return origin.distanceTo(a);
        }
        if (aa <= eps) {
            s = 0.0;
            t = Math.min(1.0, Math.max(0.0, f / ee));
        } else {
            double c = d1.dot(r);
            if (ee <= eps) {
                t = 0.0;
                s = Math.min(1.0, Math.max(0.0, -c / aa));
            } else {
                double bb = d1.dot(d2);
                double denom = aa * ee - bb * bb;
                s = denom > eps ? Math.min(1.0, Math.max(0.0, (bb * f - c * ee) / denom)) : 0.0;
                t = (bb * s + f) / ee;
                if (t < 0.0) {
                    t = 0.0;
                    s = Math.min(1.0, Math.max(0.0, -c / aa));
                } else if (t > 1.0) {
                    t = 1.0;
                    s = Math.min(1.0, Math.max(0.0, (bb - c) / aa));
                }
            }
        }

        Vec3 onRay = origin.add(d1.scale(s));
        Vec3 onChain = a.add(d2.scale(t));
        return onRay.distanceTo(onChain);
    }

    // ─── Inner data classes ─────────────────────────────────────────

    /** Identifies one chain segment being mined by one player. */
    private record BreakKey(UUID player, int frontId, int backId) {}

    private static final class PendingLink {
        final int cartEntityId;
        final ResourceKey<Level> dimension;
        final long createdAtTick;

        PendingLink(int cartEntityId, ResourceKey<Level> dimension, long createdAtTick) {
            this.cartEntityId = cartEntityId;
            this.dimension = dimension;
            this.createdAtTick = createdAtTick;
        }

        boolean isExpired(long nowTick) {
            return nowTick - createdAtTick > PENDING_TIMEOUT_TICKS;
        }
    }

    /** Tracks accumulated break progress for a chain being mined. */
    private static final class BreakProgress {
        float progress;
        long lastHitTick;

        BreakProgress(long nowTick) {
            this.progress = 0.0f;
            this.lastHitTick = nowTick;
        }
    }
}
