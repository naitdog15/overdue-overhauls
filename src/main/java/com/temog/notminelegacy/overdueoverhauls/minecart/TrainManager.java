package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.PushContacts;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.SpeedLimitService;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainBoostState;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsParams;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsRegistry;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainTension;
import com.temog.notminelegacy.overdueoverhauls.registry.OOSounds;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.util.*;

/**
 * Central manager for the train / chaining system and minecart speed state.
 * <p>
 * Operates on data stored in each minecart's {@code getPersistentData()} CompoundTag.
 * All NBT keys are prefixed with {@code "OO_"} to avoid conflicts.
 * <p>
 * <h3>Data keys stored per AbstractMinecart:</h3>
 * <ul>
 *   <li>{@code OO_FrontLink}    — UUID of the cart ahead (serialised as two longs)</li>
 *   <li>{@code OO_BackLink}     — UUID of the cart behind</li>
 *   <li>{@code OO_CruiseSpeed}  — float, target cruise speed in blocks/tick</li>
 *   <li>{@code OO_CruiseActive} — boolean, whether cruise control is engaged</li>
 *   <li>{@code OO_IsAccel}      — boolean, W key held</li>
 *   <li>{@code OO_IsDecel}      — boolean, S key held</li>
 *   <li>{@code OO_CartHealth}   — float, remaining cart HP</li>
 *   <li>{@code OO_PrevSpeed}    — float, last tick's horizontal speed (blocks/tick) for ΔV crash detection</li>
 *   <li>{@code OO_TravelDir}   — int, registered travel direction as Direction.get2DDataValue (0=S, 1=W, 2=N, 3=E)</li>
 * </ul>
 */
public final class TrainManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    // ─── NBT key constants ─────────────────────────────────────────────

    public static final String FRONT_LINK      = "OO_FrontLink";
    public static final String BACK_LINK       = "OO_BackLink";
    public static final String CRUISE_SPEED    = "OO_CruiseSpeed";
    public static final String CRUISE_ACTIVE   = "OO_CruiseActive";
    public static final String IS_ACCEL        = "OO_IsAccel";
    public static final String IS_DECEL        = "OO_IsDecel";
    /** How many consecutive ticks the brake has been held (for progressive braking). */
    public static final String BRAKE_TICKS     = "OO_BrakeTicks";
    public static final String CART_HEALTH     = "OO_CartHealth";
    public static final String PREV_SPEED      = "OO_PrevSpeed";
    public static final String HEALTH_INIT     = "OO_HealthInit";
    /** Encoded block position of the last powered rail that gave a speed boost. */
    public static final String LAST_BOOST_POS  = "OO_LastBoostPos";
    /** Whether the S key (backward / soft reverse) is being held. */
    public static final String IS_BACKWARD     = "OO_IsBackward";
    private static final String WAS_REVERSING   = "OO_WasReversing";

    /**
     * Legacy persistent keys that used to hold transient counters (derail ticks,
     * speed-log previous position, watcher counters).  They now live in static
     * transient maps; any copy found in a cart's persistent data is removed once.
     */
    private static final String[] LEGACY_TRANSIENT_KEYS = {
            "OO_DerailTicks", "OO_PrevPosX", "OO_PrevPosZ",
            "OO_SeqViolTicks", "OO_ChainIntegrityTicks", "OO_PostSlopeCooldown"
    };

    /** Ticks a cart must be continuously off-rail before chains break. */
    private static final int DERAIL_GRACE_TICKS = 5;

    // ── Per-tick train-list cache ──────────────────────────────────────
    // Key = any cart UUID in the train, value = the full ordered train list.
    // All carts in the same train point to the same List instance.
    // Cleared at the start of each server tick and on any link change.
    private static final Map<UUID, List<AbstractMinecart>> TRAIN_CACHE = new HashMap<>();
    private static long trainCacheTick = Long.MIN_VALUE;

    // Per-tick memo of SUCCESSFUL validateLink outcomes (cart entity id -> resolved partner), one
    // map per direction.  Only fully valid links are stored (resolved, alive, reciprocal,
    // entity-ticking); every other outcome re-runs the full validation.  Cleared alongside
    // TRAIN_CACHE and by the link setters.
    private static final Int2ObjectOpenHashMap<AbstractMinecart> VALID_FRONT = new Int2ObjectOpenHashMap<>();
    private static final Int2ObjectOpenHashMap<AbstractMinecart> VALID_BACK = new Int2ObjectOpenHashMap<>();

    /** Ticks a link partner must stay unresolved (in ticking chunks) before the link is dropped. */
    private static final long UNRESOLVED_GRACE_TICKS = 40L;

    /** A miss streak is dropped when validateLink did not see the partner missing for this many ticks. */
    private static final long UNRESOLVED_MAX_GAP_TICKS = 20L;

    /**
     * Partner UUID -> {@code {firstMissTick, lastMissTick}} of the current streak of ticks
     * in which the partner could not be resolved while the area was entity-ticking (transient).
     */
    private static final Map<UUID, long[]> UNRESOLVED_SINCE = new HashMap<>();

    /** Per-cart transient counters formerly stored in persistent NBT. */
    private static final class CartCounters {
        int derailTicks;
        boolean hasPrevPos;
        double prevPosX;
        double prevPosZ;
    }

    private static final Map<UUID, CartCounters> CART_COUNTERS = new HashMap<>();

    /** Idle-coast friction already applied this tick, cart UUID -> gameTime (transient). */
    private static final Map<UUID, Long> IDLE_COAST_TICK = new HashMap<>();

    /** Horizontal speed (bpt) below which an idle coasting train is stopped dead. */
    static final double IDLE_COAST_STOP_BPT = 0.025;

    /** Carts whose legacy transient NBT keys have already been stripped this session. */
    private static final Set<UUID> LEGACY_CLEANED = new HashSet<>();

    /** Why a chain link was broken (used by {@link #breakLink}). */
    public enum BreakReason { MANUAL, DERAIL, SEQUENCE, INTEGRITY, OPPOSING_PULL, TENSION, DESTROYED }

    /** Last game time a chain-snap message was sent to each player (one message per player per tick). */
    private static final Map<UUID, Long> SNAP_MESSAGE_TICK = new HashMap<>();

    /** Radius (blocks) around a snapped link within which players are told about it. */
    private static final double SNAP_MESSAGE_RADIUS = 12.0;

    private TrainManager() {}

    /**
     * Lang key of the action-bar message shown when a link snaps, or null for a deliberate
     * (manual) unlink which needs no message.
     */
    @Nullable
    public static String chainSnapMessageKey(BreakReason r) {
        if (r == BreakReason.MANUAL) return null;
        return "message.overdueoverhauls.minecart.chain_snapped." + r.name().toLowerCase(Locale.ROOT);
    }

    private static void sendSnapMessages(ServerLevel sl, AbstractMinecart front, AbstractMinecart back,
                                         String key, double midX, double midY, double midZ) {
        Set<ServerPlayer> recipients = new LinkedHashSet<>();
        for (Entity e : front.getIndirectPassengers()) {
            if (e instanceof ServerPlayer sp) recipients.add(sp);
        }
        for (Entity e : back.getIndirectPassengers()) {
            if (e instanceof ServerPlayer sp) recipients.add(sp);
        }
        double r2 = SNAP_MESSAGE_RADIUS * SNAP_MESSAGE_RADIUS;
        for (ServerPlayer sp : sl.players()) {
            if (sp.distanceToSqr(midX, midY, midZ) <= r2) recipients.add(sp);
        }
        long now = sl.getGameTime();
        for (ServerPlayer sp : recipients) {
            Long last = SNAP_MESSAGE_TICK.put(sp.getUUID(), now);
            if (last != null && last == now) continue;
            sp.displayClientMessage(Component.translatable(key), true);
        }
    }

    // ════════════════════════════════════════════════════════════════════
    //  Per-tick cache management
    // ════════════════════════════════════════════════════════════════════

    /**
     * Clear per-tick caches. Call once at the start of each server tick
     * before any per-cart processing.
     */
    public static void beginTick(long serverTick) {
        if (serverTick != trainCacheTick) {
            TRAIN_CACHE.clear();
            clearLinkMemo();
            trainCacheTick = serverTick;
        }
    }

    /** Invalidate the train-list cache (call when links change). */
    static void invalidateTrainCache() {
        TRAIN_CACHE.clear();
        clearLinkMemo();
    }

    /** Unconditionally clear the train-list cache (called at ServerTick START). */
    public static void clearTickCaches() {
        TRAIN_CACHE.clear();
        clearLinkMemo();
    }

    /** Drop the per-tick validated-link memo. */
    private static void clearLinkMemo() {
        VALID_FRONT.clear();
        VALID_BACK.clear();
    }

    /** Forget a player's snap-message throttle (logout). */
    public static void forgetPlayer(UUID playerId) {
        SNAP_MESSAGE_TICK.remove(playerId);
    }

    /** Drop all static / transient state (called on ServerStoppedEvent). */
    public static void resetAll() {
        DERAIL_MARK.clear();
        TRAIN_GRAVITY.clear();
        TRAIN_CACHE.clear();
        clearLinkMemo();
        trainCacheTick = Long.MIN_VALUE;
        UNRESOLVED_SINCE.clear();
        CART_COUNTERS.clear();
        LEGACY_CLEANED.clear();
        IDLE_COAST_TICK.clear();
        SNAP_MESSAGE_TICK.clear();
        TrainWatcher.resetAll();
    }

    // ════════════════════════════════════════════════════════════════════
    //  Health helpers
    // ════════════════════════════════════════════════════════════════════

    /** Ensure the cart has a health value initialised. */
    public static void ensureHealth(AbstractMinecart cart) {
        CompoundTag data = cart.getPersistentData();
        if (!data.getBoolean(HEALTH_INIT)) {
            data.putFloat(CART_HEALTH, (float) MinecartOverhaulConfig.CART_MAX_HEALTH.get().doubleValue());
            data.putBoolean(HEALTH_INIT, true);
        }
    }

    public static float getHealth(AbstractMinecart cart) {
        ensureHealth(cart);
        return cart.getPersistentData().getFloat(CART_HEALTH);
    }

    public static void setHealth(AbstractMinecart cart, float hp) {
        cart.getPersistentData().putFloat(CART_HEALTH, hp);
    }

    // ════════════════════════════════════════════════════════════════════
    // ════════════════════════════════════════════════════════════════════
    //  Link helpers
    // ════════════════════════════════════════════════════════════════════

    @Nullable
    public static UUID getFrontLink(AbstractMinecart cart) {
        CompoundTag data = cart.getPersistentData();
        return data.hasUUID(FRONT_LINK) ? data.getUUID(FRONT_LINK) : null;
    }

    @Nullable
    public static UUID getBackLink(AbstractMinecart cart) {
        CompoundTag data = cart.getPersistentData();
        return data.hasUUID(BACK_LINK) ? data.getUUID(BACK_LINK) : null;
    }

    /** Cheap presence check (no UUID allocation). */
    public static boolean hasFrontLink(AbstractMinecart cart) {
        return cart.getPersistentData().hasUUID(FRONT_LINK);
    }

    /** Cheap presence check (no UUID allocation). */
    public static boolean hasBackLink(AbstractMinecart cart) {
        return cart.getPersistentData().hasUUID(BACK_LINK);
    }

    public static void setFrontLink(AbstractMinecart cart, @Nullable UUID uuid) {
        invalidateTrainCache(); // link memo + train list
        CompoundTag data = cart.getPersistentData();
        if (uuid != null) {
            data.putUUID(FRONT_LINK, uuid);
        } else {
            data.remove(FRONT_LINK + "Most");
            data.remove(FRONT_LINK + "Least");
            data.remove(FRONT_LINK); // belt-and-suspenders
        }
    }

    public static void setBackLink(AbstractMinecart cart, @Nullable UUID uuid) {
        invalidateTrainCache(); // link memo + train list
        CompoundTag data = cart.getPersistentData();
        if (uuid != null) {
            data.putUUID(BACK_LINK, uuid);
        } else {
            data.remove(BACK_LINK + "Most");
            data.remove(BACK_LINK + "Least");
            data.remove(BACK_LINK); // belt-and-suspenders
        }
    }

    /** Resolve a UUID to a loaded minecart entity, or null. */
    @Nullable
    public static AbstractMinecart resolve(Level level, UUID uuid) {
        if (level instanceof ServerLevel sl) {
            Entity e = sl.getEntity(uuid);
            return e instanceof AbstractMinecart m ? m : null;
        }
        return null;
    }

    // ════════════════════════════════════════════════════════════════════
    //  Linking / unlinking
    // ════════════════════════════════════════════════════════════════════

    /**
     * Attempt to link {@code front} → {@code back} (front pulls back).
     *
     * @return true if linking succeeded
     */
    public static boolean link(AbstractMinecart front, AbstractMinecart back) {
        if (front == back) return false;
        if (!front.isAlive() || front.isRemoved() || !back.isAlive() || back.isRemoved()) return false;
        if (front.level() != back.level()) return false;

        // Cannot link carts that are off the rails
        if (!isOnRail(front) || !isOnRail(back)) return false;

        // Already linked in this direction?
        if (Objects.equals(getBackLink(front), back.getUUID())) return false;
        if (Objects.equals(getFrontLink(back), front.getUUID())) return false;

        // Already linked in the REVERSE direction? Prevent circular links.
        if (Objects.equals(getFrontLink(front), back.getUUID())) return false;
        if (Objects.equals(getBackLink(back), front.getUUID())) return false;

        // front's back slot must be free; back's front slot must be free
        if (hasBackLink(front) || hasFrontLink(back)) return false;

        // Both carts already in the same train (A-B-C, link A and C) -> would form a cycle.
        List<AbstractMinecart> ft = getTrainCarts(front);
        for (AbstractMinecart c : ft) {
            if (c == back) return false;
        }

        // Check train length
        int trainLen = ft.size() + getTrainCarts(back).size();
        if (trainLen > MinecartOverhaulConfig.MAX_TRAIN_LENGTH.get()) return false;

        TrainPhysicsManager.invalidate(front);
        TrainPhysicsManager.invalidate(back);
        setBackLink(front, back.getUUID());
        setFrontLink(back, front.getUUID());
        invalidateTrainCache();
        TrainPhysicsManager.invalidate(front);
        TrainPhysicsManager.invalidate(back);
        return true;
    }

    /**
     * Unlink the connection between {@code cart} and the cart behind it.
     *
     * @return true if something was unlinked
     */
    public static boolean unlinkBack(AbstractMinecart cart) {
        UUID backUUID = getBackLink(cart);
        if (backUUID == null) return false;

        AbstractMinecart back = resolve(cart.level(), backUUID);
        TrainPhysicsManager.invalidate(cart);
        if (back != null) TrainPhysicsManager.invalidate(back);
        setBackLink(cart, null);
        if (back != null && cart.getUUID().equals(getFrontLink(back))) {
            setFrontLink(back, null);
        }
        UNRESOLVED_SINCE.remove(backUUID);
        invalidateTrainCache();
        TrainPhysicsManager.invalidate(cart);
        if (back != null) TrainPhysicsManager.invalidate(back);
        syncLink(cart);
        syncLink(back);
        return true;
    }

    /**
     * Unlink the connection between {@code cart} and the cart in front of it.
     *
     * @return true if something was unlinked
     */
    public static boolean unlinkFront(AbstractMinecart cart) {
        UUID frontUUID = getFrontLink(cart);
        if (frontUUID == null) return false;

        AbstractMinecart front = resolve(cart.level(), frontUUID);
        TrainPhysicsManager.invalidate(cart);
        if (front != null) TrainPhysicsManager.invalidate(front);
        setFrontLink(cart, null);
        if (front != null && cart.getUUID().equals(getBackLink(front))) {
            setBackLink(front, null);
        }
        UNRESOLVED_SINCE.remove(frontUUID);
        invalidateTrainCache();
        TrainPhysicsManager.invalidate(cart);
        if (front != null) TrainPhysicsManager.invalidate(front);
        syncLink(cart);
        syncLink(front);
        return true;
    }

    /** Fully unlink a cart from all neighbours (both directions). Returns number of chains freed. */
    public static int unlinkAll(AbstractMinecart cart) {
        int freed = 0;
        if (unlinkFront(cart)) freed++;
        if (unlinkBack(cart)) freed++;
        return freed;
    }

    /** Server-only, null-safe link sync. */
    private static void syncLink(@Nullable AbstractMinecart cart) {
        if (cart == null || cart.level().isClientSide()) return;
        MinecartNetwork.sendLinkSync(cart);
    }

    /**
     * Central chain-break helper.  Breaks the {@code front -> back} link (if it exists),
     * drops one chain item at the midpoint when {@code dropChain}, plays the break sound and
     * particles, and syncs both carts to clients.
     *
     * @return false if the two carts are not linked front -> back
     */
    public static boolean breakLink(AbstractMinecart front, AbstractMinecart back,
                                    BreakReason reason, boolean dropChain) {
        if (front == null || back == null) return false;
        if (!back.getUUID().equals(getBackLink(front))) return false;

        TrainPhysicsManager.invalidate(front);
        TrainPhysicsManager.invalidate(back);
        setBackLink(front, null);
        if (front.getUUID().equals(getFrontLink(back))) {
            setFrontLink(back, null);
        }
        UNRESOLVED_SINCE.remove(back.getUUID());
        TrainWatcher.resetPairCounters(front.getUUID());
        invalidateTrainCache();
        TrainPhysicsManager.invalidate(front);
        TrainPhysicsManager.invalidate(back);

        Level level = front.level();
        double midX = (front.getX() + back.getX()) / 2.0;
        double midY = (front.getY() + back.getY()) / 2.0;
        double midZ = (front.getZ() + back.getZ()) / 2.0;

        if (dropChain) {
            level.addFreshEntity(new ItemEntity(level, midX, midY, midZ, new ItemStack(Items.CHAIN)));
        }
        if (level instanceof ServerLevel sl) {
            sl.playSound(null, midX, midY, midZ, SoundEvents.CHAIN_BREAK, SoundSource.NEUTRAL,
                    1.0f, 0.9f + sl.random.nextFloat() * 0.2f);
            sl.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(Items.CHAIN)),
                    midX, midY, midZ, 6, 0.15, 0.15, 0.15, 0.05);
            MinecartNetwork.sendLinkSync(front);
            MinecartNetwork.sendLinkSync(back);
            String snapKey = chainSnapMessageKey(reason);
            if (snapKey != null) {
                sendSnapMessages(sl, front, back, snapKey, midX, midY, midZ);
            }
        }

        if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
            LOGGER.info("[OO Chain] breakLink {}: carts {} -> {} (dropChain={})",
                    reason, front.getId(), back.getId(), dropChain);
        }
        return true;
    }

    /**
     * Break every link on this cart (destruction path, e.g. crash or damage).
     * Always unlinks; drops chain items only when configured.
     */
    public static void dropChainsForBrokenCart(AbstractMinecart cart) {
        dropChainsForBrokenCart(cart, BreakReason.DESTROYED);
    }

    private static void dropChainsForBrokenCart(AbstractMinecart cart, BreakReason reason) {
        boolean drop = MinecartOverhaulConfig.RETURN_CHAIN_ON_BREAK.get();
        Level level = cart.level();
        int sideCleared = 0;

        UUID frontId = getFrontLink(cart);
        if (frontId != null) {
            AbstractMinecart front = resolve(level, frontId);
            if (front == null || !breakLink(front, cart, reason, drop)) {
                // Unresolved (or inconsistent) partner: clear just this side.
                TrainPhysicsManager.invalidate(cart);
                setFrontLink(cart, null);
                UNRESOLVED_SINCE.remove(frontId);
                invalidateTrainCache();
                TrainPhysicsManager.invalidate(cart);
                sideCleared++;
            }
        }

        UUID backId = getBackLink(cart);
        if (backId != null) {
            AbstractMinecart back = resolve(level, backId);
            if (back == null || !breakLink(cart, back, reason, drop)) {
                TrainPhysicsManager.invalidate(cart);
                setBackLink(cart, null);
                UNRESOLVED_SINCE.remove(backId);
                invalidateTrainCache();
                TrainPhysicsManager.invalidate(cart);
                sideCleared++;
            }
        }

        if (sideCleared > 0) {
            if (level instanceof ServerLevel sl) {
                // One cue per cleared side, whether or not an item is returned.
                for (int i = 0; i < sideCleared; i++) {
                    sl.playSound(null, cart.getX(), cart.getY(), cart.getZ(), SoundEvents.CHAIN_BREAK,
                            SoundSource.NEUTRAL, 0.8f, 0.9f + sl.random.nextFloat() * 0.2f);
                    sl.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(Items.CHAIN)),
                            cart.getX(), cart.getY() + 0.5, cart.getZ(), 4, 0.15, 0.15, 0.15, 0.05);
                }
            }
            if (drop) {
                for (int i = 0; i < sideCleared; i++) {
                    cart.spawnAtLocation(new ItemStack(Items.CHAIN));
                }
            }
            syncLink(cart);
        }
    }

    /**
     * Server-side removal hook (called for every AbstractMinecart leaving a level).
     * KILLED / CHANGED_DIMENSION: clear the neighbours' reciprocal links.  Unloads and
     * discards (e.g. entity replacement) keep their links; the unresolved-partner rule
     * in {@link #validateLink} handles true discards.
     */
    public static void onCartRemoved(AbstractMinecart cart) {
        DERAIL_MARK.remove(cart.getId());
        UUID id = cart.getUUID();
        UUID frontId = getFrontLink(cart);
        UUID backId = getBackLink(cart);
        Level level = cart.level();

        Entity.RemovalReason reason = cart.getRemovalReason();
        if (level instanceof ServerLevel
                && (reason == Entity.RemovalReason.KILLED || reason == Entity.RemovalReason.CHANGED_DIMENSION)) {
            if (frontId != null) {
                AbstractMinecart n = resolve(level, frontId);
                if (n != null && n != cart) {
                    if (id.equals(getBackLink(n))) setBackLink(n, null);
                    invalidateTrainCache();
                    TrainPhysicsManager.invalidate(n);
                    syncLink(n);
                }
            }
            if (backId != null) {
                AbstractMinecart n = resolve(level, backId);
                if (n != null && n != cart) {
                    if (id.equals(getFrontLink(n))) setFrontLink(n, null);
                    invalidateTrainCache();
                    TrainPhysicsManager.invalidate(n);
                    syncLink(n);
                }
            }
        }

        invalidateTrainCache();
        UNRESOLVED_SINCE.remove(id);
        if (frontId != null) UNRESOLVED_SINCE.remove(frontId);
        if (backId != null) UNRESOLVED_SINCE.remove(backId);
        CART_COUNTERS.remove(id);
        LEGACY_CLEANED.remove(id);
        IDLE_COAST_TICK.remove(id);
        TrainWatcher.forgetCart(id);
    }

    // ════════════════════════════════════════════════════════════════════
    //  Train traversal
    // ════════════════════════════════════════════════════════════════════

    /**
     * Validate one link of {@code cart} and return the live partner, or null when there is
     * no link, the partner is not resolvable (link kept, treated as end of train), or the
     * link was just cleared.  Never clears a link only because the partner is unresolved,
     * except after {@link #UNRESOLVED_GRACE_TICKS} when the surrounding area is entity-ticking.
     */
    @Nullable
    private static AbstractMinecart validateLink(AbstractMinecart cart, boolean front) {
        // Memo hit: this exact link already validated in full this tick (see VALID_FRONT).
        Int2ObjectOpenHashMap<AbstractMinecart> memo = front ? VALID_FRONT : VALID_BACK;
        if (!memo.isEmpty()) {
            AbstractMinecart hit = memo.get(cart.getId());
            if (hit != null && hit.isAlive()) return hit;
        }

        UUID id = front ? getFrontLink(cart) : getBackLink(cart);
        if (id == null) return null;
        Level level = cart.level();
        if (!(level instanceof ServerLevel sl)) return null;

        AbstractMinecart partner = resolve(level, id);
        if (partner == null) {
            // (c) unresolved: keep the UUID, end the train here.  The grace window only
            // counts while the surrounding area is entity-ticking; otherwise the partner
            // may simply be in an unloaded/non-ticking chunk, so the timer is dropped and
            // restarts once the area is active again.
            if (!isAreaEntityTicking(sl, cart.blockPosition())) {
                if (!UNRESOLVED_SINCE.isEmpty()) UNRESOLVED_SINCE.remove(id);
                return null;
            }
            long now = sl.getGameTime();
            long[] streak = UNRESOLVED_SINCE.get(id);
            if (streak == null || now - streak[1] > UNRESOLVED_MAX_GAP_TICKS) {
                // New streak (or the cart was non-ticking in between, so it was not consecutive).
                UNRESOLVED_SINCE.put(id, new long[]{now, now});
                return null;
            }
            streak[1] = now;
            if (now - streak[0] >= UNRESOLVED_GRACE_TICKS) {
                if (front) setFrontLink(cart, null); else setBackLink(cart, null);
                UNRESOLVED_SINCE.remove(id);
                invalidateTrainCache();
                syncLink(cart);
                if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
                    LOGGER.info("[OO Chain] Cart {} dropped {} link to gone partner {}",
                            cart.getId(), front ? "front" : "back", id);
                }
            }
            return null;
        }
        if (!UNRESOLVED_SINCE.isEmpty()) UNRESOLVED_SINCE.remove(id);

        if (!partner.isAlive() || partner.isRemoved()) {
            // (a) dead partner: clear both sides, sync every cart whose back link changed.
            if (front) {
                setFrontLink(cart, null);
                if (cart.getUUID().equals(getBackLink(partner))) {
                    setBackLink(partner, null);
                    syncLink(partner);
                }
            } else {
                setBackLink(cart, null);
                if (cart.getUUID().equals(getFrontLink(partner))) {
                    setFrontLink(partner, null);
                }
                syncLink(cart);
            }
            invalidateTrainCache();
            return null;
        }

        Tag reciprocal = partner.getPersistentData().get(front ? BACK_LINK : FRONT_LINK);
        if (!tagIsUuid(reciprocal, cart.getUUID())) {
            // (b) partner does not point back at us: drop our side.
            if (front) setFrontLink(cart, null); else setBackLink(cart, null);
            invalidateTrainCache();
            syncLink(cart);
            return null;
        }
        // (d) partner is loaded but its chunk is not entity-ticking: keep the link, but end the
        // train here so train-wide passes never move carts the tick loop itself skips (EN-06).
        if (!sl.isPositionEntityTicking(partner.blockPosition())) return null;
        // Fully valid: memoise for the rest of this tick (cleared on any link change).
        memo.put(cart.getId(), partner);
        return partner;
    }

    /**
     * Allocation-free {@code tag == putUUID(uuid)} test: an {@link IntArrayTag} of length 4 holding
     * the UUID halves.  A missing or malformed tag never matches (as {@code hasUUID} gates
     * {@code getUUID} to null in {@link #getFrontLink}).
     */
    private static boolean tagIsUuid(@Nullable Tag tag, UUID uuid) {
        if (!(tag instanceof IntArrayTag ia)) return false;
        int[] v = ia.getAsIntArray();
        if (v.length != 4) return false;
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        return v[0] == (int) (msb >> 32) && v[1] == (int) msb
                && v[2] == (int) (lsb >> 32) && v[3] == (int) lsb;
    }

    /** True when {@code pos} and the four (+-8, 0, +-8) offsets are all entity-ticking. */
    private static boolean isAreaEntityTicking(ServerLevel level, BlockPos pos) {
        return level.isPositionEntityTicking(pos)
                && level.isPositionEntityTicking(pos.offset(8, 0, 8))
                && level.isPositionEntityTicking(pos.offset(8, 0, -8))
                && level.isPositionEntityTicking(pos.offset(-8, 0, 8))
                && level.isPositionEntityTicking(pos.offset(-8, 0, -8));
    }

    /** Walk to the front-most cart of this train. */
    @Nullable
    public static AbstractMinecart getLeadCart(AbstractMinecart cart) {
        if (!hasFrontLink(cart) && !hasBackLink(cart)) return cart; // solo: nothing to walk
        Set<AbstractMinecart> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        AbstractMinecart current = cart;
        while (current != null) {
            if (!visited.add(current)) break; // cycle guard
            AbstractMinecart next = validateLink(current, true);
            if (next == null) return current; // no front link, unresolved, or just cleared
            current = next;
        }
        return cart;
    }

    /** Build an ordered list of all carts in this train, from front to back. */
    public static List<AbstractMinecart> getTrainCarts(AbstractMinecart anyCartInTrain) {
        // Solo cart (no links): never cached, nothing to walk.
        if (!hasFrontLink(anyCartInTrain) && !hasBackLink(anyCartInTrain)) return List.of(anyCartInTrain);

        // Check per-tick cache
        UUID queryId = anyCartInTrain.getUUID();
        List<AbstractMinecart> cached = TRAIN_CACHE.get(queryId);
        if (cached != null) {
            boolean stale = false;
            for (int i = 0, n = cached.size(); i < n; i++) {
                if (!cached.get(i).isAlive()) { stale = true; break; }
            }
            if (!stale) return cached;
            for (AbstractMinecart c : cached) {
                TRAIN_CACHE.remove(c.getUUID());
            }
            TRAIN_CACHE.remove(queryId);
        }

        AbstractMinecart lead = getLeadCart(anyCartInTrain);
        if (lead == null) return List.of(anyCartInTrain);

        List<AbstractMinecart> train = new ArrayList<>();
        Set<AbstractMinecart> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        AbstractMinecart current = lead;
        while (current != null && visited.add(current)) {
            train.add(current);
            current = validateLink(current, false);
        }

        // Cache for every cart in the train so subsequent lookups are O(1)
        for (AbstractMinecart c : train) {
            TRAIN_CACHE.put(c.getUUID(), train);
        }

        return train;
    }

    /** Count carts reachable from this cart (in both directions). */
    public static int getTrainLength(AbstractMinecart cart) {
        return getTrainCarts(cart).size();
    }

    /** Index of {@code cart} in {@code train} by reference equality, or -1. */
    static int indexOf(List<AbstractMinecart> train, AbstractMinecart cart) {
        for (int i = 0, n = train.size(); i < n; i++) {
            if (train.get(i) == cart) return i;
        }
        return -1;
    }

    // ════════════════════════════════════════════════════════════════════
    //  Acceleration / cruise input (called from network packet)
    // ════════════════════════════════════════════════════════════════════

    public static void setAccelInput(AbstractMinecart cart, boolean accel, boolean brake, boolean backward) {
        CompoundTag data = cart.getPersistentData();
        data.putBoolean(IS_ACCEL, accel);
        data.putBoolean(IS_DECEL, brake);
        data.putBoolean(IS_BACKWARD, backward);
        // Reset brake ticks when brake is released
        if (!brake) {
            data.putInt(BRAKE_TICKS, 0);
        }
    }

    // ════════════════════════════════════════════════════════════════════
    //  Per-tick logic  (called from MinecartTickHandler on server)
    // ════════════════════════════════════════════════════════════════════

    /**
     * Main per-tick update for a single minecart. Called once per server tick
     * for every loaded minecart.
     */
    public static void onMinecartTick(AbstractMinecart cart) {
        if (cart.level().isClientSide()) return;

        // Before any OO write: impulses that landed after the cart's own tick are external
        MotionGovernorFinalizer.rebaseExternalImpulses(cart);

        // Crash-doomed cart awaiting its staggered break: hold it still, no acceleration or cruise.
        if (CrashHandler.isDoomed(cart)) {
            cart.setDeltaMovement(0, cart.getDeltaMovement().y, 0);
            return;
        }

        if (isRailDetached(cart)) {
            CompoundTag data = cart.getPersistentData();
            data.putFloat(CRUISE_SPEED, 0.0F);
            data.putBoolean(CRUISE_ACTIVE, false);
            Vec3 motion = cart.getDeltaMovement();
            cart.setDeltaMovement(motion.x * 0.85, motion.y, motion.z * 0.85);
            // The derail memory (canSnapPair) must not skip the off-rail chain break below: a cart that stays
            // off the rails for DERAIL_GRACE_TICKS still severs all its links.
            if ((hasFrontLink(cart) || hasBackLink(cart)) && !isOnRail(cart) && !CrashHandler.isNearRailElevation(cart)) {
                CartCounters counters = CART_COUNTERS.computeIfAbsent(cart.getUUID(), k -> new CartCounters());
                if (++counters.derailTicks >= DERAIL_GRACE_TICKS) {
                    dropChainsForBrokenCart(cart, BreakReason.DERAIL);
                    counters.derailTicks = 0;
                }
            }
            ensureHealth(cart);
            updateLinks(cart);
            return;
        }

        // One-time removal of legacy transient counters from persistent NBT.
        if (LEGACY_CLEANED.add(cart.getUUID())) {
            CompoundTag legacy = cart.getPersistentData();
            for (String key : LEGACY_TRANSIENT_KEYS) {
                if (legacy.contains(key)) legacy.remove(key);
            }
        }

        // ── Block collision: dead stop ──────────────────────────────────
        // If Entity.move() resolved a horizontal collision (wall at end of
        // track, block in the path, etc.) and the cart's post-collision
        // speed is near-zero, the cart hit a wall head-on.
        // Zero velocity and cruise, but PRESERVE prev-speed so that
        // CrashHandler.tickBlockCollisionCrash() can read the pre-collision
        // speed and decide whether to break the cart.
        //
        // SKIP if the cart is near an ascending rail — slope transitions
        // cause momentary horizontalCollision that resolves next tick.
        // In that case, restore velocity from cruise so the cart doesn't
        // rebound or stall.
        if (cart.horizontalCollision) {
            // Check both the individual cart AND the full train for slope context.
            boolean onSlope = CrashHandler.isNearRailElevation(cart);
            if (!onSlope) {
                List<AbstractMinecart> colTrain = getTrainCarts(cart);
                if (colTrain.size() > 1) {
                    onSlope = GravityCoordinator.isTrainOnSlope(colTrain);
                }
            }

            if (onSlope && !MotionGovernorFinalizer.hasHardConstraint(cart)
                    && TrainPhysicsRegistry.tensionEnabled() && (hasFrontLink(cart) || hasBackLink(cart))
                    && getTrainCarts(cart).size() > 1) {
                // Tension model, linked train on a slope: the route walker already owns the velocity (the flag is only
                // the incline's own terrain). Restoring cruise x 0.92 here overwrote the solve's speed every other
                // tick and the governor then added its full acceleration cap, so trains gained speed uphill.
            } else if (onSlope && !MotionGovernorFinalizer.hasHardConstraint(cart)) {
                // Slope transition: vanilla's move() zeroed/reversed velocity.
                // Restore it from cruise in the REGISTERED travel direction
                // (immune to collision damage) with a small speed penalty.
                CompoundTag slopeData = cart.getPersistentData();
                float cruiseSpd = slopeData.getFloat(CRUISE_SPEED);
                if (cruiseSpd > 0.001f) {
                    net.minecraft.core.Direction travelDir = DirectionController.getRegisteredDirection(cart);
                    Vec3 dir = new Vec3(travelDir.getStepX(), 0, travelDir.getStepZ());
                    double restored = cruiseSpd * 0.92; // slight slope penalty
                    cart.setDeltaMovement(dir.x * restored, cart.getDeltaMovement().y, dir.z * restored);
                }
            } else {
                double postCollisionSpeed = getHorizontalSpeed(cart);
                if (postCollisionSpeed < 0.1) { // < 2 b/s → effectively blocked
                    cart.setDeltaMovement(0, cart.getDeltaMovement().y, 0);
                    MotionGovernorFinalizer.markHardDecel(cart);
                    CompoundTag bcd = cart.getPersistentData();
                    bcd.putFloat(CRUISE_SPEED, 0f);
                    bcd.putBoolean(CRUISE_ACTIVE, false);
                    // PREV_SPEED intentionally left intact for CrashHandler
                }
            }
        }

        // ── Off-track derail: heavy friction + wobble when not on rails ──
        // When a cart leaves the track it should quickly lose control and
        // decelerate, not coast forever at cruise speed.
        // Also skip if near a rail elevation — during ascending transitions
        // the cart can momentarily appear off-rail.
        if (!isOnRail(cart) && !CrashHandler.isNearRailElevation(cart)) {
            CompoundTag offData = cart.getPersistentData();
            // Kill cruise so the cart doesn't keep accelerating
            offData.putFloat(CRUISE_SPEED, 0f);
            offData.putBoolean(CRUISE_ACTIVE, false);

            Vec3 vel = cart.getDeltaMovement();
            double hs = Math.sqrt(vel.x * vel.x + vel.z * vel.z);
            if (hs > 0.01) {
                // Heavy friction: 0.85× per tick ≈ halves speed every ~4 ticks
                double friction = 0.85;
                // Random wobble: tiny perpendicular nudge to simulate losing control
                double wobbleStrength = Math.min(hs * 0.08, 0.06);
                // Perpendicular to motion direction
                double nx = -vel.z / hs; // perpendicular x
                double nz =  vel.x / hs; // perpendicular z
                double wobble = (cart.level().random.nextDouble() - 0.5) * 2.0 * wobbleStrength;

                cart.setDeltaMovement(
                        vel.x * friction + nx * wobble,
                        vel.y,
                        vel.z * friction + nz * wobble
                );
            }

            // ── Derail chain break: if off-rail for DERAIL_GRACE_TICKS, sever all chains ──
            boolean isLinked = hasFrontLink(cart) || hasBackLink(cart);
            if (isLinked) {
                CartCounters counters = CART_COUNTERS.computeIfAbsent(cart.getUUID(), k -> new CartCounters());
                int derailTicks = ++counters.derailTicks;
                if (derailTicks >= DERAIL_GRACE_TICKS) {
                    if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
                        LOGGER.info("[OO Chain] Cart {} derailed for {}t in {} at {} — breaking all chains",
                                cart.getId(), derailTicks, cart.level().dimension().location(),
                                cart.blockPosition());
                    }
                    dropChainsForBrokenCart(cart, BreakReason.DERAIL);
                    counters.derailTicks = 0;
                }
            }
        } else {
            // Back on rail — reset derail counter
            CartCounters counters = CART_COUNTERS.get(cart.getUUID());
            if (counters != null) counters.derailTicks = 0;
        }

        ensureHealth(cart);
        updateLinks(cart);
        boolean railPushed = applyPoweredRailBoost(cart);

        // Gravity: physics-based slope forces via GravityCoordinator
        // (replaces the old flat-constant DirectionController.applySlopeForce)
        if (!hasFrontLink(cart) && !hasBackLink(cart) && !PushContacts.inContact(cart)) {
            List<AbstractMinecart> slopeTrain = getTrainCarts(cart);
            GravityCoordinator.GravityResult gravity =
                    GravityCoordinator.computeGravity(cart, slopeTrain);
            GravityCoordinator.applyGravity(cart, gravity);
        }

        DirectionController.updateRegisteredDirection(cart);

        // Clear stale input when no passenger.
        // When a player dismounts, their last key state lingers in NBT.
        // Clear it so the cart is recognised as driverless immediately.
        // BRAKE_TICKS is remembered first: an unridden engine controller keeps its brake
        // ramp while a rider elsewhere in the train brakes (see riderBrake below).
        int carriedBrakeTicks = cart.isVehicle() ? 0 : cart.getPersistentData().getInt(BRAKE_TICKS);
        if (!cart.isVehicle()) {
            CompoundTag clr = cart.getPersistentData();
            clr.putBoolean(IS_ACCEL, false);
            clr.putBoolean(IS_DECEL, false);
            clr.putBoolean(IS_BACKWARD, false);
            clr.putBoolean(WAS_REVERSING, false);
            clr.putInt(BRAKE_TICKS, 0);
        }

        // ── Train immobility: freeze idle linked carts ──
        // Controller election runs ONCE per cart per tick; idle + following derive from it.
        List<AbstractMinecart> tickTrain = getTrainCarts(cart);
        boolean inTrain = tickTrain.size() > 1;
        AbstractMinecart controller = inTrain ? findController(cart) : null;
        if (inTrain && isTrainIdle(controller, tickTrain)) {
            // Kill all horizontal movement and cruise — the train has no driver
            // (or coast with friction when IDLE_TRAIN_COAST is on).
            // Clearing cruise ensures re-acceleration starts fresh from kickstart.
            applyIdleVelocity(cart, railPushed);
            CompoundTag idleData = cart.getPersistentData();
            idleData.putFloat(CRUISE_SPEED, 0f);
            idleData.putBoolean(CRUISE_ACTIVE, false);
            return; // skip acceleration, following, speed logging
        }

        // Only the controller cart does acceleration + following for the whole train.
        if (controller == cart) {
            boolean riderBrake = riderBrakesEngineTrain(controller, tickTrain);
            if (riderBrake && !cart.isVehicle()) {
                cart.getPersistentData().putInt(BRAKE_TICKS, carriedBrakeTicks);
            }
            updateAcceleration(cart, riderBrake, true); // controller == cart: elected this tick
            // Following runs once after constraints and the train governor.
        } else if (!inTrain && !PushContacts.inContact(cart)) {
            // Solo cart (not in a train) — can accelerate independently (a push group drives its carts in PushContacts)
            updateAcceleration(cart, false, true); // solo: no controller election to conflict with
        }

        // ── Train speed sync ─────────────────────────────────────────────
        // Caps every cart in the train to the effective max speed.
        // Uses gentle clamping instead of ejecting passengers.
        // Linked carts receive one governed path speed in solveTrains().

        // Driverless friction: solo undriven carts gradually slow down.
        // Skip carts in a train — following handles their velocity.
        // Skipped on ticks the additive powered-rail boost applied, and for fueled
        // Blast Furnace engines (they own their cruise speed).  Furnace carts coast like wagons.
        // With DRIVERLESS_FRICTION_ON_RAILS off, on-rail carts coast as in vanilla and the
        // friction only applies to carts that are off the rails.
        if (!cart.isVehicle() && !inTrain && !railPushed && !isFueledBlastFurnace(cart) && !PushContacts.inContact(cart)
                && (MinecartOverhaulConfig.DRIVERLESS_FRICTION_ON_RAILS.get() || !isOnRail(cart))) {
            Vec3 frm = cart.getDeltaMovement();
            double fhs = Math.sqrt(frm.x * frm.x + frm.z * frm.z);
            if (fhs > 0.003) {
                double friction = MinecartOverhaulConfig.DRIVERLESS_FRICTION.get();
                cart.setDeltaMovement(frm.x * friction, frm.y, frm.z * friction);
            } else if (fhs > 0.0001) {
                cart.setDeltaMovement(0, frm.y, 0);
            }
        }

        // ── Speed verification logging (every 2 seconds = 40 ticks) ──
        // Tracks ACTUAL position displacement, not just deltaMovement
        // (deltaMovement can be misleading if vanilla clamps the physical move).
        // Only computed (and the previous position only stored) when the debug flag is on.
        if (cart.isVehicle() && cart.tickCount % 40 == 0
                && MinecartOverhaulConfig.DEBUG_MOTION_GOVERNOR.get()) {
            CartCounters counters = CART_COUNTERS.computeIfAbsent(cart.getUUID(), k -> new CartCounters());
            if (counters.hasPrevPos) {
                double dx = cart.getX() - counters.prevPosX;
                double dz = cart.getZ() - counters.prevPosZ;
                double displacementBps = Math.sqrt(dx * dx + dz * dz) / 40.0 * 20.0;
                double deltaMoveBps = getSpeedBps(cart);
                float cruiseSpd = cart.getPersistentData().getFloat(CRUISE_SPEED);
                if (displacementBps > 0.5 || cruiseSpd > 0.001f) {
                    LOGGER.info("[OO Speed] Cart {} | moved={} b/s | deltaM={} b/s | cruise={} b/s | vel={}",
                            cart.getId(),
                            String.format("%.2f", displacementBps),
                            String.format("%.2f", deltaMoveBps),
                            String.format("%.2f", cruiseSpd * 20.0),
                            String.format("(%.4f, %.4f)",
                                    cart.getDeltaMovement().x,
                                    cart.getDeltaMovement().z));
                }
            }
            counters.prevPosX = cart.getX();
            counters.prevPosZ = cart.getZ();
            counters.hasPrevPos = true;
        }
    }

    /** True for a fueled Blast Furnace cart only (the driverless friction / cruise-decay exemption). */
    private static boolean isFueledBlastFurnace(AbstractMinecart cart) {
        return cart instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity bf
                && bf.isFueled();
    }

    /** True for a fueled Blast Furnace cart. */
    static boolean isFueledEngine(AbstractMinecart cart) {
        return isFueledBlastFurnace(cart);
    }

    /**
     * True when {@code controller} is a fueled engine and a player riding any cart of the
     * train holds that cart's brake (IS_DECEL).  Gated by RIDER_BRAKES_ENGINE_TRAINS.
     * Rider throttle and reverse stay ignored.
     */
    private static boolean riderBrakesEngineTrain(AbstractMinecart controller, List<AbstractMinecart> train) {
        if (!MinecartOverhaulConfig.RIDER_BRAKES_ENGINE_TRAINS.get()) return false;
        if (!isFueledEngine(controller)) return false;
        for (AbstractMinecart c : train) {
            if (!c.getPersistentData().getBoolean(IS_DECEL)) continue;
            for (Entity passenger : c.getPassengers()) {
                if (passenger instanceof Player) return true;
            }
        }
        return false;
    }

    /**
     * Idle-train velocity handling shared by {@link #onMinecartTick} and
     * {@link TrainWatcher}'s idle freeze.  IDLE_TRAIN_COAST off: horizontal velocity is
     * zeroed (as before).  On: it is multiplied by DRIVERLESS_FRICTION (at most once per
     * tick per cart, and not when {@code skipFriction}), and zeroed only below
     * {@link #IDLE_COAST_STOP_BPT}.
     */
    static void applyIdleVelocity(AbstractMinecart cart, boolean skipFriction) {
        Vec3 m = cart.getDeltaMovement();
        if (!MinecartOverhaulConfig.IDLE_TRAIN_COAST.get()) {
            if (Math.abs(m.x) > 0.0001 || Math.abs(m.z) > 0.0001) {
                cart.setDeltaMovement(0, m.y, 0);
            }
            return;
        }
        double hs = Math.sqrt(m.x * m.x + m.z * m.z);
        if (hs < IDLE_COAST_STOP_BPT) {
            if (hs > 0.0) cart.setDeltaMovement(0, m.y, 0);
            return;
        }
        if (skipFriction) return;
        long now = cart.level().getGameTime();
        Long last = IDLE_COAST_TICK.put(cart.getUUID(), now);
        if (last != null && last == now) return; // friction already applied this tick
        double friction = MinecartOverhaulConfig.DRIVERLESS_FRICTION.get();
        cart.setDeltaMovement(m.x * friction, m.y, m.z * friction);
    }

    /**
     * Find the single controller cart in this train.
     * Priority order:
     * <ol>
     *   <li>Fueled engines: a fueled BlastFurnaceMinecartEntity</li>
     *   <li>A cart with an active passenger using accel/decel input</li>
     *   <li>If tied (2 engines or 2 riders), random pick seeded on lead-cart UUID</li>
     * </ol>
     * Returns null if no driver exists (train is idle).
     * Returns null if this cart is not part of a train (no links).
     */
    @Nullable
    public static AbstractMinecart findController(AbstractMinecart anyCart) {
        List<AbstractMinecart> train = getTrainCarts(anyCart);
        final int size = train.size();
        if (size <= 1) return null;

        // Single pass: count candidates per priority (no list allocations).
        int bfCount = 0, riderCount = 0, cruiserCount = 0;
        int bfFirst = -1, riderFirst = -1, cruiserFirst = -1;
        for (int i = 0; i < size; i++) {
            int mask = candidateMask(train.get(i), i == 0 || i == size - 1 || size <= 2);
            if (mask == 0) continue;
            if ((mask & CAND_BF) != 0 && bfCount++ == 0) bfFirst = i;
            if ((mask & CAND_RIDER) != 0 && riderCount++ == 0) riderFirst = i;
            if ((mask & CAND_CRUISER) != 0 && cruiserCount++ == 0) cruiserFirst = i;
        }

        long seed = train.get(0).getUUID().getLeastSignificantBits();

        // Priority 1: fueled Blast Furnace engines
        if (bfCount == 1) return train.get(bfFirst);
        if (bfCount > 0) return nthCandidate(train, CAND_BF, pickIndex(seed, bfCount));

        // Priority 2: active rider input (end carts only — middle carts cannot drive)
        if (riderCount == 1) return train.get(riderFirst);
        if (riderCount > 0) return nthCandidate(train, CAND_RIDER, pickIndex(seed, riderCount));

        // Priority 3: passive AFK cruise (player released keys but cruise still active)
        if (cruiserCount == 1) return train.get(cruiserFirst);
        if (cruiserCount > 0) return nthCandidate(train, CAND_CRUISER, pickIndex(seed, cruiserCount));

        // No driver - train is idle
        return null;
    }

    private static final int CAND_BF      = 1;
    private static final int CAND_RIDER   = 4;
    private static final int CAND_CRUISER = 8;

    /** Which controller-candidate categories this cart falls into. */
    private static int candidateMask(AbstractMinecart c, boolean endCart) {
        if (c instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity bf
                && bf.isFueled()) {
            return CAND_BF;
        }
        int mask = 0;
        if (endCart) {
            CompoundTag data = c.getPersistentData();
            if (data.getBoolean(IS_ACCEL) || data.getBoolean(IS_DECEL) || data.getBoolean(IS_BACKWARD)) {
                mask |= CAND_RIDER;
            }
            if (data.getBoolean(CRUISE_ACTIVE) && data.getFloat(CRUISE_SPEED) > 0.001f
                    && c.isVehicle()) {
                mask |= CAND_CRUISER;
            }
        }
        return mask;
    }

    private static int pickIndex(long seed, int count) {
        return count == 1 ? 0 : (int) (Math.abs(seed) % count);
    }

    @Nullable
    private static AbstractMinecart nthCandidate(List<AbstractMinecart> train, int bit, int n) {
        final int size = train.size();
        int seen = 0;
        for (int i = 0; i < size; i++) {
            AbstractMinecart c = train.get(i);
            if ((candidateMask(c, i == 0 || i == size - 1 || size <= 2) & bit) != 0) {
                if (seen == n) return c;
                seen++;
            }
        }
        return null;
    }

    /**
     * Returns true if the given cart is part of a linked train that has no
     * active driver - no fueled engine and no rider providing input.
     */
    public static boolean isTrainIdle(AbstractMinecart cart) {
        if (!hasFrontLink(cart) && !hasBackLink(cart)) return false;
        List<AbstractMinecart> train = getTrainCarts(cart);
        if (train.size() <= 1) return false;
        return isTrainIdle(findController(cart), train);
    }

    /** Idle test from an already-elected controller (no second election). */
    private static boolean isTrainIdle(@Nullable AbstractMinecart controller, List<AbstractMinecart> train) {
        return train.size() > 1 && controller == null;
    }

    // ── Train speed governor ───────────────────────────────────────────

    // ── Link validation ────────────────────────────────────────────────

    private static void updateLinks(AbstractMinecart cart) {
        // validateLink never clears a link merely because the partner is unresolved
        // (unloaded); it handles dead partners, broken reciprocity and truly gone partners.
        validateLink(cart, true);
        validateLink(cart, false);
    }

    // ── Acceleration / cruise ──────────────────────────────────────────

    /**
     * @param riderBrake true when a rider elsewhere in an engine-driven train is braking:
     *                   the controller runs the brake path as if it held IS_DECEL itself
     * @param knownController true when the caller proved {@code cart} is the elected controller
     *                        of its train this tick, or is solo (skips the canDrive re-election)
     */
    private static void updateAcceleration(AbstractMinecart cart, boolean riderBrake, boolean knownController) {
        CompoundTag data = cart.getPersistentData();
        boolean isAccel   = data.getBoolean(IS_ACCEL);
        boolean isBrake   = riderBrake || data.getBoolean(IS_DECEL); // IS_DECEL = brake (Jump key)
        boolean isBackward = data.getBoolean(IS_BACKWARD); // S key = soft reverse
        float cruiseSpeed  = data.getFloat(CRUISE_SPEED);
        boolean cruiseActive = data.getBoolean(CRUISE_ACTIVE);

        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);
        double soloMaxBpt   = params.vCapBaseBpt();  // solo max (bar fills to this)
        double baseAccelBpt = params.aCapUpBpt2();

        // Tension: heavier trains accelerate more slowly.
        double trainMass = params.totalMass();
        // Tension model on and a linked train: the solve owns weight, so no 1/M ramp scaling here.
        boolean tensionLinked = params.cartCount() > 1 && TrainPhysicsRegistry.tensionEnabled()
                && !cart.level().isClientSide();
        double tensionMul = tensionLinked ? 1.0 : 1.0 / Math.max(trainMass, 1.0);

        // Above 18 b/s the cruise target is raised faster (up to 3x the base
        // acceleration at 36 b/s), so the throttle builds speed more aggressively.
        double currentBps = cruiseSpeed * 20.0;
        double sensitivityMul = 1.0;
        if (currentBps > 18.0) {
            double t = Math.min((currentBps - 18.0) / 18.0, 1.0);
            sensitivityMul = 1.0 + t * 2.0;
        }

        double accelPerTick = baseAccelBpt * sensitivityMul * tensionMul;

        // ── Progressive braking (Jump key) ──
        // Brake force ramps up the longer Jump is held:
        //   First 10 ticks: gentle (0.25× base decel)
        //   10–40 ticks:    ramping to 1.5×
        //   40–60 ticks:    ramping to 3× (continuous, no step at tick 41)
        //   60+ ticks:      aggressive (3×)
        if (!isBrake && data.getInt(BRAKE_TICKS) != 0) {
            // Not braking (own key or a rider elsewhere in the train): the ramp restarts.
            data.putInt(BRAKE_TICKS, 0);
        }
        if (isBrake) {
            int brakeTicks = data.getInt(BRAKE_TICKS) + 1;
            data.putInt(BRAKE_TICKS, brakeTicks);

            double baseDecelBpt = params.aCapDownBpt2();
            double brakeMul;
            if (brakeTicks <= 10) {
                brakeMul = 0.25;
            } else if (brakeTicks <= 40) {
                // Ramp from 0.25 to 1.5 over 30 ticks
                double t = (brakeTicks - 10) / 30.0;
                brakeMul = 0.25 + t * 1.25;
            } else if (brakeTicks < 60) {
                // Ramp from 1.5 to 3.0 over 20 ticks
                double t = (brakeTicks - 40) / 20.0;
                brakeMul = 1.5 + t * 1.5;
            } else {
                brakeMul = 3.0;
            }

            double brakeForce = baseDecelBpt * brakeMul;
            cruiseSpeed = (float) Math.max(cruiseSpeed - brakeForce, 0f);
            if (cruiseSpeed <= 0.001f) {
                cruiseActive = false;
                cruiseSpeed = 0f;
            }

            // ── Intermittent brake sound ──
            double speedBps = getSpeedBps(cart);
            if (speedBps > 1.0 && !cart.level().isClientSide()) {
                double capBps = SpeedLimitService.getCapBps(cart);
                double speedFrac = capBps > 0.001 ? Math.min(speedBps / capBps, 1.0) : 1.0;
                int interval = (int) (20 - 14 * speedFrac);
                if (interval < 1) interval = 1;
                if (brakeTicks % interval == 0) {
                    float volume = (float) (0.15 + 0.55 * speedFrac);
                    if (volume < 0.08f) volume = 0.08f;
                    float pitch = (float) (1.1 - 0.3 * speedFrac + (cart.level().getRandom().nextFloat() - 0.5) * 0.1);
                    cart.level().playSound(null, cart.getX(), cart.getY(), cart.getZ(),
                            OOSounds.MINECART_BRAKE.get(), SoundSource.NEUTRAL,
                            volume, pitch);
                }
            }

            // Actively kill physical momentum when cruise is zeroed
            Vec3 motion = cart.getDeltaMovement();
            double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
            if (hSpeed > 0.001) {
                double dampFactor = Math.max(1.0 - brakeMul * 0.05, 0.0);
                if (cruiseSpeed <= 0.001f) {
                    dampFactor = Math.max(dampFactor - 0.1, 0.0);
                }
                cart.setDeltaMovement(motion.x * dampFactor, motion.y, motion.z * dampFactor);
                if (hSpeed * dampFactor < 0.003) {
                    cart.setDeltaMovement(0, motion.y, 0);
                }
                // The brake is deliberately removing speed from the whole train:
                // tell the governor not to restore it.
                for (AbstractMinecart c : getTrainCarts(cart)) {
                    MotionGovernorFinalizer.markHardDecel(c);
                }
            }
        } else if (isBackward) {
            // ── Soft reverse (S key) ──
            // Only works when the cart/train is fully stopped.
            // Speed is capped by weight: solo=0.75bps, 2-cart=0.25bps, etc.
            // NO cruise lock — speed decays to 0 when S is released.
            double reverseMaxBps = DirectionController.getReverseMaxBps(cart);
            if (reverseMaxBps <= 0.001 || !DirectionController.canReverse(cart)) {
                // Can't reverse (too heavy or failed checks) — ignore input
            } else {
                Vec3 motion = cart.getDeltaMovement();
                double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

                // Must be stopped to initiate reverse
                if (hSpeed < 0.001 && cruiseSpeed < 0.001f) {
                    net.minecraft.core.Direction targetDir = DirectionController.getTargetDirection(cart);
                    if (targetDir != null) {
                        net.minecraft.core.Direction reverseDir = targetDir.getOpposite();
                        // Set direction to reverse and apply a gentle kick
                        DirectionController.setRegisteredDirection(cart, reverseDir);
                        double kickForce = 0.01;
                        cart.setDeltaMovement(
                                reverseDir.getStepX() * kickForce,
                                motion.y,
                                reverseDir.getStepZ() * kickForce);
                    }
                }

                // Cap cruise to weight-scaled reverse max
                double reverseMaxBpt = reverseMaxBps / 20.0;
                cruiseSpeed = (float) Math.min(cruiseSpeed + accelPerTick * 0.5, reverseMaxBpt);
                cruiseActive = true;
                data.putBoolean(WAS_REVERSING, true);
            }
        } else if (isAccel) {
            // ── Forward acceleration (W key) ──
            // Gated by DirectionController.canDrive() validation checks.
            // Clear reverse state — switching from backward to forward.
            data.putBoolean(WAS_REVERSING, false);

            if (!DirectionController.canDrive(cart, knownController)) {
                // Failed pre-move checks — do not accelerate.
                // If already moving, let existing cruise coast (AFK cruise).
            } else {
                Vec3 motion = cart.getDeltaMovement();
                double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

                // A station brake hold bleeds the cruise to 0 (UnpoweredRailBrake), so a
                // W-held rider on a rail that has just been powered departs again; while
                // the hold is still active with leftover cruise, no kick is given.
                if (hSpeed < 0.001 && (cruiseSpeed == 0f || !TrainBoostState.isBrakeHold(cart))) {
                    // Starting from full stop — direction change is allowed here.
                    Vec3 startDir = DirectionController.getStartDirection(cart);
                    // Tension model: a linked train only gets the start kick when the solve says it can move.
                    if (startDir != null && tensionLinked) {
                        List<AbstractMinecart> kickTrain = getTrainCarts(cart);
                        if (kickTrain.size() < 2 || TrainTension.solveTrain(kickTrain, cart, 0.0).a05() <= 0.0) {
                            if (kickTrain.size() >= 2 && cart.getPersistentData().getBoolean(IS_ACCEL)) {
                                TensionFeedback.cannotStart(kickTrain);
                            }
                            startDir = null;
                        }
                    }
                    if (startDir != null) {
                        double kickForce = 0.02;
                        cart.setDeltaMovement(startDir.x * kickForce, motion.y, startDir.z * kickForce);
                    }
                } else if (hSpeed >= 0.001) {
                    // Already moving — direction is locked.
                    // canChangeDirection() must be true to change direction,
                    // but since we're moving it's false, so direction stays locked.
                }

                // Throttle target may not run away from the real speed: it can rise at most
                // one aCapUp step above the current speed.  The limit is expressed in cruise
                // units (cruise is delivered scaled by weight and engine/caboose direction
                // multipliers) and never lowers a cruise value that is already set.
                // Tension model on a linked train: delivery is not weight or direction scaled.
                double deliveryScale = 1.0;
                if (!tensionLinked) {
                    deliveryScale = weightMultiplier(trainMass);
                    List<AbstractMinecart> throttleTrain = getTrainCarts(cart);
                    if (throttleTrain.size() > 1) {
                        deliveryScale *= DirectionController.getCruiseMultiplier(cart, throttleTrain);
                    }
                }
                deliveryScale = Math.max(deliveryScale, 0.05);
                double throttleLimit = (hSpeed + baseAccelBpt) / deliveryScale;
                float raised = (float) Math.min(cruiseSpeed + accelPerTick, soloMaxBpt);
                cruiseSpeed = Math.max(cruiseSpeed, (float) Math.min(raised, throttleLimit));
                cruiseActive = true;
            }
        } else {
            // Neither accel nor brake nor backward.
            boolean wasReversing = data.getBoolean(WAS_REVERSING);

            if (wasReversing) {
                // BACKWARD has NO cruise lock — aggressively decay to 0
                double reverseDecay = 0.04; // 0.04 b/tick per tick = 16 b/s² — stops quickly
                cruiseSpeed = (float) Math.max(cruiseSpeed - reverseDecay, 0f);
                if (cruiseSpeed < 0.001f) {
                    cruiseActive = false;
                    cruiseSpeed = 0f;
                    data.putBoolean(WAS_REVERSING, false);
                }

                // Also damp physical momentum so the cart actually stops
                Vec3 motion = cart.getDeltaMovement();
                double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
                if (hSpeed > 0.001) {
                    double damp = 0.85;
                    cart.setDeltaMovement(motion.x * damp, motion.y, motion.z * damp);
                    if (hSpeed * damp < 0.003) {
                        cart.setDeltaMovement(0, motion.y, 0);
                    }
                }
            } else if (!cart.isVehicle() && !isFueledBlastFurnace(cart)) {
                // FORWARD AFK cruise: maintain cruise normally.
                // But if no passenger, decay so undriven carts slow down.
                // Fueled Blast Furnace engines are exempt: they own their cruise value.
                double decayPerTick = 0.02; // ~0.4 b/s per tick
                cruiseSpeed = (float) Math.max(cruiseSpeed - decayPerTick, 0f);
                if (cruiseSpeed < 0.001f) {
                    cruiseActive = false;
                    cruiseSpeed = 0f;
                }
            }
            // else: forward AFK cruise with passenger — maintain cruise.
        }

        data.putFloat(CRUISE_SPEED, cruiseSpeed);
        data.putBoolean(CRUISE_ACTIVE, cruiseActive);

        // Apply cruise force to the cart
        if (cruiseActive && cruiseSpeed > 0.001f) {
            applyCruiseForce(cart, cruiseSpeed);
        }
    }

    /** Apply a force to make the cart converge toward the target cruise speed.
     *  Direction is locked to current movement — no bi-directional flip. */
    private static void applyCruiseForce(AbstractMinecart cart, float targetSpeedBpt) {
        // Tension model: a linked, forward-driven train is driven by the solve instead of the weight-scaled lock.
        if (TrainPhysicsRegistry.tensionEnabled() && !cart.level().isClientSide()
                && !cart.getPersistentData().getBoolean(IS_BACKWARD)
                && !cart.getPersistentData().getBoolean(WAS_REVERSING)) {
            List<AbstractMinecart> tensionTrain = getTrainCarts(cart);
            if (tensionTrain.size() > 1) {
                applyTensionDrive(cart, tensionTrain);
                return;
            }
        }
        // Apply weight penalty: the bar fills to solo max, but the actual
        // delivered speed is scaled by weightMultiplier(totalMass) only
        // (there is no separate per-cart train factor).
        double effectiveMaxBpt = getEffectiveMaxSpeed(cart);
        double soloMaxBpt = TrainPhysicsManager.getParams(cart).vCapBaseBpt();
        double weightScale = (soloMaxBpt > 0.001) ? effectiveMaxBpt / soloMaxBpt : 1.0;
        float scaledTarget = (float) (targetSpeedBpt * weightScale);

        // Apply type-aware direction penalty (BF pulling)
        List<AbstractMinecart> train = getTrainCarts(cart);
        if (train.size() > 1) {
            double dirMul = DirectionController.getCruiseMultiplier(cart, train);
            scaledTarget *= (float) dirMul;

            // Power cap resolved in a single pass over the train for a Blast Furnace controller.

            if (!tensionLinkedCruise(cart)
                    && cart instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity) {
                // BF power cap in a single pass.
                int baseCap = MinecartOverhaulConfig.MAX_TRAIN_LENGTH.get();
                boolean controllerAtFront = DirectionController.isAtFront(cart, train);
                double effectiveCap = controllerAtFront ? baseCap : baseCap * 0.5;

                for (AbstractMinecart c : train) {
                    if (c == cart) continue;
                    if (c instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity bf
                            && bf.isFueled()) {
                        boolean assistAtFront = DirectionController.isAtFront(c, train);
                        effectiveCap += assistAtFront ? baseCap : baseCap * 0.5;
                    }
                }

                if (train.size() > effectiveCap) {
                    scaledTarget *= (float) (effectiveCap / train.size());
                }

            }
        }

        // Boosted: a driven train may lift its cruise target toward the powered cap.
        // Weight and direction penalties are already folded into scaledTarget above.
        if (MinecartOverhaulConfig.BOOST_LIFTS_DRIVEN_TRAINS.get() && TrainBoostState.isBoosted(cart)) {
            TrainPhysicsParams liftParams = TrainPhysicsManager.getParams(cart);
            if (liftParams.vCapBaseBps() > 0.001) {
                double lift = liftParams.vCapPoweredBps() / liftParams.vCapBaseBps();
                scaledTarget = (float) Math.min(scaledTarget * Math.max(lift, 1.0),
                        SpeedLimitService.getFailsafeCapBpt());
            }
        }

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

        if (hSpeed < 0.001) {
            // Stationary with active cruise: the kick is owned by updateAcceleration
            // (throttle) and the engines; nothing to scale here.
            return;
        }

        // Scale existing horizontal velocity toward target.
        // Direction is preserved — only magnitude changes.
        double factor = scaledTarget / hSpeed;
        if (factor < 1.0) {
            // Above target — strong governor to clamp speed firmly
            factor = 1.0 + (factor - 1.0) * 0.9;
        } else {
            // Below target — firm cruise lock (converges to ~99.9% of target)
            factor = 1.0 + (factor - 1.0) * 0.7;
        }
        cart.setDeltaMovement(motion.x * factor, motion.y, motion.z * factor);
    }

    /** True for a linked train under the tension model (reverse fall-through path of applyCruiseForce). */
    private static boolean tensionLinkedCruise(AbstractMinecart cart) {
        return TrainPhysicsRegistry.tensionEnabled() && !cart.level().isClientSide();
    }

    /**
     * Tension-model drive of a linked train (DESIGN s4): below the target speed the controller's horizontal
     * speed moves by {@code (a + a_grade) / 400} b/t per tick, where {@code a} is the cached solve at the
     * start-of-tick horizontal speed and {@code a_grade} is the grade term {@link #solveTrains} adds back.
     * Above the target the existing 0.9 governor stays. Horizontal b/t only.
     */
    private static void applyTensionDrive(AbstractMinecart cart, List<AbstractMinecart> train) {
        Vec3 motion = cart.getDeltaMovement();
        double h = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        // Stationary with active cruise: the start kick is owned by updateAcceleration and the engines.
        if (h < 0.001) return;

        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);
        double hBps = h * 20.0;
        TrainTension.Solution sol = TrainTension.solveForDrive(train, cart, hBps);
        boolean boosted = TrainBoostState.isBoosted(cart);
        boolean lifted = MinecartOverhaulConfig.BOOST_LIFTS_DRIVEN_TRAINS.get() && boosted;
        double failsafe = SpeedLimitService.getFailsafeCapBpt();

        double targetBpt;
        if (sol.hasEngine()) {
            // The fastest fueled engine rates the train (mixed fuel), not the controller's own cruise value.
            targetBpt = sol.maxRatedBps() / 20.0;
            if (lifted && params.vCapBaseBps() > 0.001) {
                targetBpt *= Math.max(params.vCapPoweredBps() / params.vCapBaseBps(), 1.0);
            }
        } else {
            targetBpt = (lifted ? params.vCapPoweredBpt() : params.vCapBaseBpt());
        }
        targetBpt = Math.min(targetBpt, failsafe);

        double next;
        if (h > targetBpt) {
            // Above target: the existing strong governor
            next = h + (targetBpt - h) * 0.9;
        } else {
            boolean riderTrain = !sol.hasEngine();
            if (riderTrain && !cart.getPersistentData().getBoolean(IS_ACCEL)) {
                // No engine and no throttle: cruise holds the speed as before (grade still acts in solveTrains)
                return;
            }
            TrainTension.Result r = Math.abs(sol.v - hBps) < 1.0e-9 ? sol.result : sol.at(hBps);
            double drive = (r.a + sol.gradeLoad()) / 400.0;
            next = Math.max(0.0, Math.min(targetBpt, h + drive));
            // The cart's own vanilla natural slowdown (moveAlongTrack, x0.96 empty / x0.997 ridden, x0.95 in
            // water) acts after this write; the model's rolling and air terms replace it, so pre-compensate
            // it or the drive would be eaten (a driven 1e+1 train topped out at 4 b/s without this).
            double slow = cart.isVehicle() ? 0.997 : 0.96;
            if (cart.isInWater()) slow *= 0.95;
            next /= slow;
        }
        double factor = next / h;
        cart.setDeltaMovement(motion.x * factor, motion.y, motion.z * factor);
    }

    // ── Train following (uni-directional from controller) ───────────────

    /** Tick-local gravity snapshots, captured before any Phase-B force writes. */
    private static final Map<AbstractMinecart, GravityCoordinator.TrainForce> TRAIN_GRAVITY = new IdentityHashMap<>();

    /**
     * Stable controller-outward order, independent of entity IDs and HashSet iteration.
     * Also snapshots gravity before any member's Phase-B drive changes its inputs.
     */
    public static List<AbstractMinecart> prepareTrainForces(List<AbstractMinecart> carts) {
        TRAIN_GRAVITY.clear();
        Set<AbstractMinecart> available = Collections.newSetFromMap(new IdentityHashMap<>());
        available.addAll(carts);
        Set<AbstractMinecart> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        List<AbstractMinecart> seeds = new ArrayList<>(carts);
        seeds.sort(Comparator.comparing(AbstractMinecart::getUUID));
        List<AbstractMinecart> ordered = new ArrayList<>(carts.size());
        for (AbstractMinecart seed : seeds) {
            if (visited.contains(seed)) continue;
            List<AbstractMinecart> train = getTrainCarts(seed);
            // Tension model only: capture the per-member snapshot (mass, rating, grade, rail) once per tick.
            if (train.size() > 1 && TrainPhysicsRegistry.tensionEnabled()) TrainTension.snapshot(train);
            AbstractMinecart controller = findController(seed);
            int index = controller == null ? 0 : indexOf(train, controller);
            if (index < 0) index = 0;
            for (int depth = 0; depth < train.size(); depth++) {
                int[] indices = depth == 0 ? new int[]{index} : new int[]{index + depth, index - depth};
                for (int i : indices) {
                    if (i < 0 || i >= train.size()) continue;
                    AbstractMinecart member = train.get(i);
                    if (available.contains(member) && visited.add(member)) {
                        ordered.add(member);
                        if (train.size() > 1) TRAIN_GRAVITY.put(member,
                                GravityCoordinator.snapshotTrainForce(member, train));
                    }
                }
            }
        }
        return ordered;
    }

    /**
     * Final train solve after collisions, topology changes and rail braking. Solo carts keep their
     * existing governor path. The controller owns drive acceleration; followers own bounded spacing.
     */
    public static void solveTrains(List<AbstractMinecart> carts) {
        Set<AbstractMinecart> available = Collections.newSetFromMap(new IdentityHashMap<>());
        available.addAll(carts);
        Set<AbstractMinecart> solved = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractMinecart seed : carts) {
            if (!seed.isAlive() || solved.contains(seed)) continue;
            List<AbstractMinecart> train = getTrainCarts(seed);
            if (train.size() < 2) {
                MotionGovernorFinalizer.finalize(seed);
                solved.add(seed);
                continue;
            }
            solved.addAll(train);
            // Do not write into a loaded but non-entity-ticking portion of a train.
            if (!available.containsAll(train)) {
                for (AbstractMinecart member : train) {
                    if (available.contains(member)) MotionGovernorFinalizer.finalize(member);
                }
                continue;
            }
            AbstractMinecart controller = findController(seed);
            if (controller == null) controller = train.get(0);
            TrainRoute.Segment segment = TrainRoute.at(controller);
            if (segment == null) {
                for (AbstractMinecart member : train) MotionGovernorFinalizer.finalize(member);
                continue;
            }
            Vec3 travel = TrainRoute.travelTangent(controller, segment);
            double speed = TrainRoute.pathSpeed(getHorizontalSpeed(controller), travel);
            boolean stopped = false;
            double constraint = Double.POSITIVE_INFINITY;
            for (AbstractMinecart member : train) {
                if (CrashHandler.isDoomed(member) || MotionGovernorFinalizer.hasHardConstraint(member)) {
                    TrainRoute.Segment memberRail = TrainRoute.at(member);
                    Vec3 memberTangent = memberRail == null ? travel : memberRail.tangent();
                    double hardSpeed = Math.min(getHorizontalSpeed(member), MotionGovernorFinalizer.hardLimitBpt(member));
                    if (CrashHandler.isDoomed(member)) hardSpeed = 0.0;
                    constraint = Math.min(constraint, TrainRoute.pathSpeed(hardSpeed, memberTangent));
                    stopped |= hardSpeed < 1.0e-6;
                }
                if (member.horizontalCollision && getHorizontalSpeed(member) < 0.003) stopped = true;
            }
            for (AbstractMinecart member : train) {
                TrainRoute.Segment memberRail = TrainRoute.at(member);
                if (memberRail == null) continue;
                double hardCap = SpeedLimitService.getFailsafeCapBpt();
                if (member.isInWater()) hardCap = Math.min(hardCap, 0.2);
                if (controller.getPersistentData().getBoolean(IS_BACKWARD)) {
                    hardCap = Math.min(hardCap, DirectionController.getReverseMaxBps(controller) / 20.0);
                }
                constraint = Math.min(constraint, TrainRoute.pathSpeed(hardCap, memberRail.tangent()));
            }
            boolean brake = TrainBoostState.isBrakeHold(controller);
            if (brake) {
                for (AbstractMinecart member : train) {
                    TrainRoute.Segment rail = TrainRoute.at(member);
                    if (rail != null) constraint = Math.min(constraint,
                            TrainRoute.pathSpeed(getHorizontalSpeed(member), rail.tangent()));
                }
            }
            boolean idle = isTrainIdle(findController(seed), train);
            if (!idle && !brake && !stopped) {
                double force = 0.0, mass = 0.0;
                for (AbstractMinecart member : train) {
                    GravityCoordinator.TrainForce input = TRAIN_GRAVITY.get(member);
                    if (input != null) { force += input.weightedPathDelta(); mass += input.mass(); }
                }
                if (mass > 0.0) speed += force / mass;
            }
            speed = stopped ? 0.0 : Math.max(0.0, Math.min(speed, constraint));
            controller.setDeltaMovement(travel.scale(speed));
            if (stopped || brake) MotionGovernorFinalizer.markHardDecel(controller);
            MotionGovernorFinalizer.finalizeTrain(controller);
            speed = TrainRoute.pathSpeed(getHorizontalSpeed(controller), travel);
            speed = Math.min(speed, constraint);
            if (stopped) speed = 0.0;
            controller.setDeltaMovement(travel.scale(speed));
            int index = indexOf(train, controller);
            // Propagate orientation, never spacing corrections, out from the controller.
            Map<AbstractMinecart, Vec3> directions = new IdentityHashMap<>();
            directions.put(controller, travel);
            for (int depth = 1; depth < train.size(); depth++) {
                for (int i : new int[]{index + depth, index - depth}) {
                    if (i < 0 || i >= train.size()) continue;
                    AbstractMinecart member = train.get(i);
                    AbstractMinecart reference = train.get(i > index ? i - 1 : i + 1);
                    Vec3 direction = followSpecificCart(member, reference, directions.get(reference), speed,
                            !stopped && !brake, controller);
                    directions.put(member, direction);
                    MotionGovernorFinalizer.inheritTrainClamp(member, controller);
                }
            }
        }
        // Unchained pushing: contacts between loose carts are detected and driven after every other writer.
        PushContacts.tick(carts);
        TRAIN_GRAVITY.clear();
    }

    /**
     * Signed route follow law. Moving corrections cannot reverse the travel sense; stationary
     * corrections may back off to relieve compression. Only validated emergency recovery teleports.
     */
    private static Vec3 followSpecificCart(AbstractMinecart follower, AbstractMinecart leader,
                                           Vec3 referenceTravel, double trainSpeed, boolean maySettle,
                                           AbstractMinecart controller) {
        if (!canSnapPair(follower, leader) || CrashHandler.isDoomed(follower)) return referenceTravel;
        TrainRoute.Segment rail = TrainRoute.at(follower);
        if (rail == null) return referenceTravel;
        TrainRoute.Order order = TrainRoute.order(follower, leader, referenceTravel);
        Vec3 tangent = order == null ? TrainRoute.travelTangent(follower, rail) : order.tangent();
        double spacing = MinecartOverhaulConfig.TRAIN_CART_SPACING.get();
        double gap = follower.position().distanceTo(leader.position());
        double error = gap - spacing;
        double bound = trainSpeed >= 0.05 ? 0.08 : 0.04;
        double correction = Math.abs(error) < 0.03 ? 0.0 : Math.max(-bound, Math.min(bound, 0.35 * error));
        // A parked train keeps its spacing (and a settling nudge must never read as "moving" to logistics);
        // at rest only a real overlap below 0.6 S is relieved.
        if (trainSpeed < 0.05 && gap >= 0.6 * spacing) correction = 0.0;
        double speed = trainSpeed;
        if (maySettle && order != null) {
            speed -= order.ahead() * correction;
        } else if (maySettle && gap > 1.0e-6) {
            Vec3 radial = leader.position().subtract(follower.position()).scale(1.0 / gap);
            double conditioning = radial.dot(tangent);
            if (Math.abs(conditioning) >= 0.5) {
                double euclidean = (radial.dot(referenceTravel.scale(trainSpeed)) + 0.35 * error) / conditioning;
                speed += Math.max(-bound, Math.min(bound, euclidean - trainSpeed));
            }
        }
        // At low but nonzero drive, an oversized compression correction must not reverse a cart.
        if (trainSpeed >= 0.05) speed = Math.max(0.0, speed);
        boolean easing = MotionGovernorFinalizer.isTrainEasing(controller);
        if (easing) speed = trainSpeed;
        double cap = MotionGovernorFinalizer.followCapBpt(follower, controller, bound);
        double pathCap = TrainRoute.pathSpeed(cap, tangent);
        if (easing) pathCap = Math.min(TrainRoute.pathSpeed(SpeedLimitService.getFailsafeCapBpt(), tangent),
                Math.max(pathCap, trainSpeed));
        speed = Math.max(-pathCap, Math.min(pathCap, speed));
        if (!maySettle || MotionGovernorFinalizer.hasHardConstraint(follower)) {
            double ownLimit = TrainRoute.pathSpeed(Math.min(getHorizontalSpeed(follower),
                    MotionGovernorFinalizer.hardLimitBpt(follower)), tangent);
            speed = Math.copySign(Math.min(Math.abs(speed), ownLimit), speed);
        }
        follower.setDeltaMovement(tangent.scale(speed));
        if (gap > 1.75 * spacing && maySettle) recoverSpacing(follower, leader, spacing);
        return tangent;
    }

    /** Recover only onto the pair's connected route with block and entity clearance. */
    public static void recoverSpacing(AbstractMinecart follower, AbstractMinecart leader, double spacing) {
        if (!canSnapPair(follower, leader) || CrashHandler.isDoomed(follower)) return;
        Vec3 coupled = coupledPoint(follower, leader, spacing);
        Vec3 point = coupled == null ? null : TrainRoute.recoveryPoint(follower, leader, coupled);
        if (point == null) return;
        var box = follower.getBoundingBox().move(point.subtract(follower.position()));
        if (!follower.level().noCollision(follower, box)) return;
        follower.setPos(point.x, point.y, point.z);
        follower.hasImpulse = true;
        noteSpacingSnap(follower.getId());
    }

    /** A recently derailed cart uses free movement even if its column still contains a rail. */
    public static boolean isRailDetached(AbstractMinecart cart) {
        return recentlyDerailed(cart.getId(), cart.level().getGameTime());
    }

    /** A walker departure is authoritative: sever links before a later spacing pass can repair them. */
    public static void onRailDeparture(AbstractMinecart cart) {
        DERAIL_MARK.put(cart.getId(), cart.level().getGameTime());
        cart.getPersistentData().putFloat(CRUISE_SPEED, 0.0F);
        cart.getPersistentData().putBoolean(CRUISE_ACTIVE, false);
        if (hasFrontLink(cart) || hasBackLink(cart)) dropChainsForBrokenCart(cart, BreakReason.DERAIL);
    }

    // Test seam: cheap counter of spacing snaps / pushes (followSpecificCart + TrainWatcher.enforceCartPairSpacing),
    // plus a small ring of the snapped carts' entity ids so concurrent trains can be told apart.
    private static long spacingSnaps = 0L;
    private static final int[] SNAP_IDS = new int[16];

    /** Test seam: number of spacing snaps/pushes since the last {@link #resetSpacingSnapCount()}. */
    public static long getSpacingSnapCount() { return spacingSnaps; }

    /** Test seam: entity id of the cart moved by snap number {@code index} (counter value at that snap; ring of the last 16). */
    public static int getSpacingSnapCartId(long index) { return SNAP_IDS[(int) (index & 15L)]; }

    /** Test seam: reset the spacing snap counter. */
    public static void resetSpacingSnapCount() { spacingSnaps = 0L; }

    /** Count one spacing snap (also called from {@code TrainWatcher.enforceCartPairSpacing}). */
    static void noteSpacingSnap(int cartId) {
        SNAP_IDS[(int) (spacingSnaps & 15L)] = cartId;
        spacingSnaps++;
    }

    /**
     * Spacing snaps and pushes only repair a train that is still riding its rails.  A cart that has left them
     * (a high-speed derail at a crest or bend) is never teleported back; the derail handling breaks its chains.
     */
    static boolean canSnapPair(AbstractMinecart follower, AbstractMinecart leader) {
        long now = follower.level().getGameTime();
        double dx = leader.getX() - follower.getX();
        double dz = leader.getZ() - follower.getZ();
        double dy = leader.getY() - follower.getY();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        // Off the rails, or an elevation angle no rail can have (steeper than ~51 degrees): airborne / derailed.
        // Remember it for a while so a cart that lands back on a rail is not snapped to its old neighbour either.
        boolean followerOff = !isOnRail(follower), leaderOff = !isOnRail(leader);
        if (followerOff || leaderOff || Math.abs(dy) > horiz * 1.25 + 0.5) {
            if (DERAIL_MARK.size() > 256) DERAIL_MARK.values().removeIf(m -> now - m >= DERAIL_MARK_TICKS);
            // Mark only the cart(s) that left the rail; an elevation-only failure marks both.
            boolean both = !followerOff && !leaderOff;
            if (followerOff || both) DERAIL_MARK.put(follower.getId(), now);
            if (leaderOff || both) DERAIL_MARK.put(leader.getId(), now);
            return false;
        }
        return !recentlyDerailed(follower.getId(), now) && !recentlyDerailed(leader.getId(), now);
    }

    private static final Map<Integer, Long> DERAIL_MARK = new HashMap<>();
    private static final long DERAIL_MARK_TICKS = 100L;

    private static boolean recentlyDerailed(int cartId, long now) {
        Long m = DERAIL_MARK.get(cartId);
        if (m == null) return false;
        if (now - m < DERAIL_MARK_TICKS) return true;
        DERAIL_MARK.remove(cartId);
        return false;
    }

    /**
     * The point at 3D distance {@code spacing} from {@code leader} along the
     * leader-to-follower line, i.e. where a snapped follower should sit so its
     * 3D centre gap equals the spring's target.  Uses the 3D definition of
     * "coupled" everywhere so slopes do not recreate the stretch they correct.
     * Returns {@code null} when the two centres coincide (degenerate direction);
     * callers then fall back to the horizontal construction.
     */
    static Vec3 coupledPoint(AbstractMinecart follower, AbstractMinecart leader, double spacing) {
        double dx = follower.getX() - leader.getX();
        double dy = follower.getY() - leader.getY();
        double dz = follower.getZ() - leader.getZ();
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 0.01) return null;
        double k = spacing / len;
        return new Vec3(leader.getX() + dx * k, leader.getY() + dy * k, leader.getZ() + dz * k);
    }

    /**
     * Choose the Y for a rail-aware snap: the follower's own Y first, then the leader's.
     * Returns NaN when neither has a rail at, below or above the target column.
     */
    static double pickSnapY(AbstractMinecart follower, AbstractMinecart leader, double x, double z) {
        return pickSnapY(follower, leader, x, Double.NaN, z);
    }

    /** As the 4-argument form, but tries {@code preferredY} (the 3D coupled point's Y) first when not NaN. */
    static double pickSnapY(AbstractMinecart follower, AbstractMinecart leader, double x, double preferredY, double z) {
        Level level = follower.level();
        if (!Double.isNaN(preferredY) && hasRailAround(level, x, preferredY, z)) return preferredY;
        double fy = follower.getY();
        if (hasRailAround(level, x, fy, z)) return fy;
        double ly = leader.getY();
        if (hasRailAround(level, x, ly, z)) return ly;
        return Double.NaN;
    }

    /** True if a rail block exists at the position containing (x, y, z) or directly below / above it. */
    static boolean hasRailAround(Level level, double x, double y, double z) {
        BlockPos pos = BlockPos.containing(x, y, z);
        return level.getBlockState(pos).getBlock() instanceof BaseRailBlock
                || level.getBlockState(pos.below()).getBlock() instanceof BaseRailBlock
                || level.getBlockState(pos.above()).getBlock() instanceof BaseRailBlock;
    }

    // ════════════════════════════════════════════════════════════════════
    //  Speed helpers
    // ════════════════════════════════════════════════════════════════════

    /** Powered rail boost multiplier applied once per rail block. */
    private static final double POWERED_RAIL_BOOST = 1.33;

    /**
     * Effective max speed for the cruise controller (player W/S input).
     * This is the throttle cap, NOT the absolute physical cap.
     * Weight penalty is applied here so heavier trains cruise slower.
     * <p>
     * Reads the base speed cap from {@link TrainPhysicsParams} so that
     * profile overrides affect the cruise throttle too.
     */
    public static double getEffectiveMaxSpeed(AbstractMinecart cart) {
        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);
        double maxBps = params.vCapBaseBps();

        // Tension model: a linked train is limited by the solve, not a weight scale (powered cap when boosted).
        if (params.cartCount() > 1 && TrainPhysicsRegistry.tensionEnabled() && !cart.level().isClientSide()) {
            return (TrainBoostState.isBoosted(cart) ? params.vCapPoweredBps() : maxBps) / 20.0;
        }

        // Apply weight penalty using the per-cart mass system (train mass is
        // aggregated once per tick in the physics params).
        maxBps *= weightMultiplier(params.totalMass());

        return maxBps / 20.0; // blocks/sec → blocks/tick
    }

    /**
     * Speed multiplier for a train of the given total mass.
     * Reference mass = 1.0 (empty rideable).  Every unit of mass beyond that
     * reduces the cap by WEIGHT_SPEED_PENALTY%, floored at 20% speed.
     * This is the single weight formula used by {@link #getEffectiveMaxSpeed}.
     */
    public static double weightMultiplier(double trainMass) {
        if (trainMass > 1.0) {
            double penaltyPerUnit = MinecartOverhaulConfig.WEIGHT_SPEED_PENALTY.get() / 100.0;
            double totalPenalty = penaltyPerUnit * (trainMass - 1.0);
            return Math.max(1.0 - totalPenalty, 0.2); // floor at 20% speed
        }
        return 1.0;
    }

    /**
     * Apply a one-time speed boost when the cart enters a new active
     * powered rail block.
     * <p>
     * <b>Engine carts</b> (BlastFurnaceMinecartEntity)
     * only receive a boost if their current speed is at or above the
     * configured {@link MinecartOverhaulConfig#ENGINE_MIN_SPEED_FOR_BOOST}
     * threshold.  This prevents powered rails from launching a stationary
     * engine — the engine must be moving under its own power first.
     * <p>
     * <b>Normal carts</b> receive the full boost with no minimum-speed gate.
     */
    private static boolean applyPoweredRailBoost(AbstractMinecart cart) {
        var entries = com.temog.notminelegacy.overdueoverhauls.minecart.entity.RailWalker.entries(cart);
        if (entries.isEmpty()) {
            BlockPos pos = RailQueries.railPos(cart);
            if (pos == null) pos = cart.blockPosition();
            return applyPoweredRailBoost(cart, pos, cart.level().getBlockState(pos), false);
        }
        boolean additive = false;
        for (var entry : entries) additive |= applyPoweredRailBoost(cart, entry.pos(), entry.state(), true);
        return additive;
    }

    /** Consume one immutable entry snapshot, retaining once-per-position state and all boost gates. */
    private static boolean applyPoweredRailBoost(AbstractMinecart cart, BlockPos pos, BlockState rail,
                                                  boolean traversed) {
        if (!cart.shouldDoRailFunctions()) return false;
        boolean onPoweredRail = RailQueries.poweredRailState(rail) == RailQueries.Powered.POWERED;
        CompoundTag data = cart.getPersistentData();
        long currentPosKey = pos.asLong();

        if (!onPoweredRail) {
            // Clear last boost position so the same rail can boost again on re-entry
            data.remove(LAST_BOOST_POS);
            return false;
        }

        // Optional vanilla-style push for driverless carts (every tick on the rail).
        boolean additive = applyAdditiveRailBoost(cart);

        // Only boost once per block position
        if (data.contains(LAST_BOOST_POS) && data.getLong(LAST_BOOST_POS) == currentPosKey) {
            return additive;
        }
        data.putLong(LAST_BOOST_POS, currentPosKey);

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed < 0.001) return additive; // don't boost a stationary cart (avoid NaN)

        // ── Engine min-speed gate ──────────────────────────────────
        // Engine carts must already be moving above a configurable speed
        // before powered rails provide an assist.  This prevents free
        // launches from standstill — engines must earn their speed first.
        boolean isEngine = cart instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
        if (isEngine) {
            double minBps = MinecartOverhaulConfig.ENGINE_MIN_SPEED_FOR_BOOST.get();
            double hSpeedBps = hSpeed * 20.0;
            if (hSpeedBps < minBps) {
                return additive; // engine too slow — no powered-rail assist
            }
        }

        // Apply 1.33× multiplier, capped at train physics ceiling.
        // If an engine cruise is active, don't boost above the cruise target —
        // the engine is the speed authority.
        double ceiling = SpeedLimitService.getFailsafeCapBpt();
        float cruiseSpeed = data.getFloat(CRUISE_SPEED);
        boolean cruiseActive = data.getBoolean(CRUISE_ACTIVE);
        if (cruiseActive && cruiseSpeed > 0.001f) {
            double driven = cruiseSpeed;
            if (MinecartOverhaulConfig.BOOST_LIFTS_DRIVEN_TRAINS.get() && TrainBoostState.isBoosted(cart)) {
                // Only a boosted train may lift its cruise ceiling, and by the same ratio
                // applyCruiseForce uses, so rails and cruise force aim at one speed
                // (no sawtooth for a slow-cruise engine or rider).
                TrainPhysicsParams boostParams = TrainPhysicsManager.getParams(cart);
                if (boostParams.vCapBaseBps() > 0.001) {
                    double lift = boostParams.vCapPoweredBps() / boostParams.vCapBaseBps();
                    driven = Math.max(driven, driven * lift);
                }
            }
            ceiling = Math.min(ceiling, driven);
        }

        // Scale boost by rail alignment with travel direction
        // A traversed rail was entered along its own tangent, even if the cart has since turned.
        double alignment = traversed ? 1.0 : DirectionController.getPoweredRailAlignment(cart);
        double effectiveBoost = 1.0 + (POWERED_RAIL_BOOST - 1.0) * alignment;
        double boostedSpeed = Math.min(hSpeed * effectiveBoost, ceiling);
        if (boostedSpeed <= hSpeed) return additive; // already at or above ceiling
        double scale = boostedSpeed / hSpeed;
        cart.setDeltaMovement(motion.x * scale, motion.y, motion.z * scale);
        return additive;
    }

    /**
     * Additive powered-rail push (POWERED_RAIL_ADDITIVE_BOOST bpt per tick) for a driverless
     * cart (no elected controller) that is already moving on an active powered rail, along its
     * current horizontal motion direction, never above the base cap.  Off at the default 0.0.
     *
     * @return true when the cart qualified this tick (the caller then skips driverless friction)
     */
    private static boolean applyAdditiveRailBoost(AbstractMinecart cart) {
        double add = MinecartOverhaulConfig.POWERED_RAIL_ADDITIVE_BOOST.get();
        if (add <= 0.0) return false;

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed <= 0.001) return false;
        // Genuinely unridden, unpowered carts only: a player-ridden solo cart or a fueled
        // engine already has its own driver (findController is null for solo carts).
        for (net.minecraft.world.entity.Entity passenger : cart.getPassengers()) {
            if (passenger instanceof net.minecraft.world.entity.player.Player) return false;
        }
        if (isFueledEngine(cart)) return false;
        if (findController(cart) != null) return false;

        double cap = SpeedLimitService.getBaseCapBpt(cart);
        double newSpeed = Math.max(hSpeed, Math.min(hSpeed + add, cap));
        if (newSpeed > hSpeed) {
            double scale = newSpeed / hSpeed;
            cart.setDeltaMovement(motion.x * scale, motion.y, motion.z * scale);
        }
        return true;
    }

    /** Current horizontal speed of a cart in blocks/tick. */
    public static double getHorizontalSpeed(AbstractMinecart cart) {
        Vec3 m = cart.getDeltaMovement();
        return Math.sqrt(m.x * m.x + m.z * m.z);
    }

    /** Current horizontal speed of a cart in blocks/sec. */
    public static double getSpeedBps(AbstractMinecart cart) {
        return getHorizontalSpeed(cart) * 20.0;
    }

    /**
     * Returns {@code true} if the cart is currently sitting on a rail block.
     * Checks the cart's current block position, one below, and one above
     * to handle ascending rail transitions where {@code blockPosition()}
     * may briefly report the new Y level before the rail is under the cart.
     */
    public static boolean isOnRail(AbstractMinecart cart) {
        BlockPos pos = cart.blockPosition();
        if (cart.level().getBlockState(pos).getBlock() instanceof BaseRailBlock) return true;
        if (cart.level().getBlockState(pos.below()).getBlock() instanceof BaseRailBlock) return true;
        if (cart.level().getBlockState(pos.above()).getBlock() instanceof BaseRailBlock) return true;
        return false;
    }

    // ════════════════════════════════════════════════════════════════════
    //  Cart direction helper
    // ════════════════════════════════════════════════════════════════════

    /**
     * Returns a unit-length horizontal vector pointing in the cart's
     * "forward" direction.  Prefers motion direction if the cart is moving,
     * otherwise falls back to the rail shape, then to yaw.
     */
    public static Vec3 getCartForwardDir(AbstractMinecart cart) {
        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

        if (hSpeed > 0.01) {
            return new Vec3(motion.x / hSpeed, 0, motion.z / hSpeed);
        }

        // Stationary: try rail shape
        net.minecraft.core.BlockPos pos = cart.blockPosition();
        BlockState state = cart.level().getBlockState(pos);
        if (state.getBlock() instanceof BaseRailBlock rail) {
            RailShape shape = state.getValue(rail.getShapeProperty());
            return switch (shape) {
                case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> new Vec3(0, 0, 1);
                case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> new Vec3(1, 0, 0);
                // Curves: diagonal tangent of the connecting arc
                case SOUTH_EAST, NORTH_WEST -> new Vec3(0.707, 0, -0.707);
                case SOUTH_WEST, NORTH_EAST -> new Vec3(0.707, 0, 0.707);
            };
        }

        // Fallback: entity yaw
        float yawRad = (float) Math.toRadians(cart.getYRot());
        return new Vec3(-Math.sin(yawRad), 0, Math.cos(yawRad));
    }
}
