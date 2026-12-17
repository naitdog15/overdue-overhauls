package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.temog.notminelegacy.overdueoverhauls.minecart.GravityCoordinator;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainRoute;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.DetectorRailBlock;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Bounded, collision-aware movement along connected vanilla rail centrelines. */
public final class RailWalker {
    private static final int MAX_SEGMENTS = 8;
    private static final double EPSILON = 1.0e-7;
    /** Fast geometry changes retain inertia instead of forcibly attaching a cart to the next rail. */
    private static final double DERAIL_SPEED_BPT = 15.0 / 20.0;
    /** A crest needs more speed than a bend to lift a cart: a descending train's rear cart (gravity plus catch-up) runs near 15 b/s at normal cruise. */
    private static final double CREST_DERAIL_SPEED_BPT = 19.0 / 20.0;
    private static final Map<AbstractMinecart, Traversal> TRAVERSALS = new WeakHashMap<>();

    private RailWalker() {}

    /** Ordered rail-entry input for the Phase-B powered-rail force pass. */
    public record Entry(BlockPos pos, BlockState state, double tickFraction) {}

    private static final class Traversal {
        final long tick;
        final List<Entry> entries = new ArrayList<>();
        AABB bounds;
        Traversal(AbstractMinecart cart) {
            tick = cart.level().getGameTime();
            bounds = cart.getBoundingBox();
        }
    }

    /** Current tick's ordered entries, or an empty list on the legacy movement path. */
    public static List<Entry> entries(AbstractMinecart cart) {
        Traversal traversal = current(cart);
        return traversal == null ? List.of() : List.copyOf(traversal.entries);
    }

    /** Whether this tick's activator callbacks have already been dispatched by the walker. */
    public static boolean handledActivation(AbstractMinecart cart) { return current(cart) != null; }

    /** Union of the actual movement segment boxes for mob-collision candidate collection. */
    public static AABB sweptBounds(AbstractMinecart cart, AABB fallback) {
        Traversal traversal = current(cart);
        return traversal == null ? fallback : fallback.minmax(traversal.bounds);
    }

    private static Traversal current(AbstractMinecart cart) {
        Traversal traversal = TRAVERSALS.get(cart);
        return traversal != null && traversal.tick == cart.level().getGameTime() ? traversal : null;
    }

    /** Drop transient movement data on server shutdown. */
    public static void clearAll() { TRAVERSALS.clear(); }

    /**
     * Attempt a full tick. False means no mutation occurred and the legacy path may run.
     * Once movement begins every exit returns true, including obstruction and derail exits.
     */
    public static boolean move(AbstractMinecart cart, BlockPos pos, double maxHorizontal, Runnable slowdown) {
        if (cart.level().isClientSide() || !cart.canUseRail()) return false;
        TrainRoute.Segment segment = TrainRoute.at(cart, pos);
        if (segment == null) return false;
        Vec3 tangent = TrainRoute.travelTangent(cart, segment);
        int direction = tangent.dot(segment.tangent()) >= 0.0 ? 1 : -1;
        double coordinate = segment.coordinate(cart.position());
        double horizontal = Math.min(cart.getDeltaMovement().horizontalDistance(),
                cart.isInWater() ? Math.min(maxHorizontal, OOMinecartUtil.WATER_BPT) : maxHorizontal);
        double speed = TrainRoute.pathSpeed(horizontal, tangent);
        double toExit = direction > 0 ? segment.length() - coordinate : coordinate;
        // Preserve the old solo straight trajectory when no boundary-sensitive geometry is reached.
        RailShape shape = ((BaseRailBlock) segment.state().getBlock())
                .getRailDirection(segment.state(), cart.level(), pos, cart);
        if (!TrainManager.hasFrontLink(cart) && !TrainManager.hasBackLink(cart)
                && horizontal <= 0.4 && (shape == RailShape.EAST_WEST || shape == RailShape.NORTH_SOUTH)
                && speed < toExit - EPSILON) return false;

        Traversal traversal = new Traversal(cart);
        TRAVERSALS.put(cart, traversal);
        cart.resetFallDistance();
        Vec3 start = segment.point(coordinate);
        cart.setPos(start.x, start.y, start.z);
        cart.setDeltaMovement(tangent.scale(speed));
        // As vanilla: the tick's distance is spent at the pre-slowdown speed; slowdown (applied once) only shapes
        // the velocity carried into the next tick.
        double remaining = speed;
        slowdown.run();
        speed = TrainRoute.pathSpeed(cart.getDeltaMovement().horizontalDistance(), tangent);
        double tickFraction = 0.0;
        double startY = start.y;
        boolean freeMotion = false;
        for (int count = 0; count < MAX_SEGMENTS && cart.isAlive(); count++) {
            boolean functions = cart.shouldDoRailFunctions();
            traversal.entries.add(new Entry(segment.pos(), segment.state(),
                    Math.min(1.0, tickFraction)));
            if (functions) {
                BaseRailBlock rail = (BaseRailBlock) segment.state().getBlock();
                rail.onMinecartPass(segment.state(), cart.level(), segment.pos(), cart);
                if (rail instanceof PoweredRailBlock powered) {
                    boolean poweredNow = segment.state().getValue(PoweredRailBlock.POWERED);
                    if (powered.isActivatorRail()) {
                        cart.activateMinecart(segment.pos().getX(), segment.pos().getY(), segment.pos().getZ(), poweredNow);
                    } else if (!poweredNow) {
                        double factor = speed * tangent.horizontalDistance() < 0.03 ? 0.0 : 0.5;
                        speed *= factor;
                        remaining *= factor;
                        cart.setDeltaMovement(tangent.scale(speed));
                        MotionGovernorFinalizer.markHardDecel(cart);
                    } else if (speed * tangent.horizontalDistance() <= 0.01) {
                        Vec3 kick = stationaryKick(cart, segment);
                        if (kick != null) {
                            tangent = kick.normalize();
                            direction = tangent.dot(segment.tangent()) >= 0.0 ? 1 : -1;
                            speed = kick.length();
                            // As in vanilla, a stopped powered cart launches on the next tick.
                        }
                    }
                }
            }
            if (!cart.isAlive()) break;
            if (!cart.canUseRail()) {
                freeMotion = true;
                depart(cart, tangent, speed, remaining, traversal);
                break;
            }
            double available = direction > 0 ? segment.length() - coordinate : coordinate;
            double request = Math.min(remaining, Math.max(0.0, available));
            if (request > EPSILON) {
                Vec3 before = cart.position();
                cart.setDeltaMovement(tangent.scale(speed));
                // As vanilla moveAlongTrack: collide horizontally only, then take Y from the rail centreline.
                // Moving the box along a sloped tangent collides with the incline itself and read as an obstruction.
                Vec3 target = segment.point(coordinate + direction * request);
                double dx = target.x - before.x;
                double dz = target.z - before.z;
                double hRequest = Math.sqrt(dx * dx + dz * dz);
                cart.move(MoverType.SELF, new Vec3(dx, 0.0, dz));
                double hProgress = hRequest > EPSILON
                        ? Math.max(0.0, ((cart.getX() - before.x) * dx + (cart.getZ() - before.z) * dz) / hRequest)
                        : 0.0;
                double fraction = hRequest > EPSILON ? Math.min(1.0, hProgress / hRequest) : 1.0;
                if (fraction < 0.9) {
                    // Blocked by the slope's own terrain (incline foot, crest lip) or by a real obstruction?
                    // A real obstruction on the track fills the upper slice of the cart box; slope terrain never does.
                    AABB box = cart.getBoundingBox().move(target.x - cart.getX(), target.y - cart.getY(), target.z - cart.getZ());
                    AABB upper = new AABB(box.minX + 0.1, box.minY + 0.55, box.minZ + 0.1,
                            box.maxX - 0.1, Math.max(box.maxY, box.minY + 0.6), box.maxZ - 0.1);
                    if (cart.level().noCollision(cart, upper)) {
                        cart.setPos(target.x, target.y, target.z);
                        fraction = 1.0;
                    }
                }
                Vec3 onRail = segment.point(coordinate + direction * request * fraction);
                cart.setPos(cart.getX(), onRail.y, cart.getZ());
                traversal.bounds = traversal.bounds.minmax(cart.getBoundingBox());
                double progress = request * fraction;
                double consumed = Math.min(request, progress);
                remaining = Math.max(0.0, remaining - consumed);
                if (speed > EPSILON) tickFraction += consumed / speed;
                checkDetectors(cart);
                if (progress < request * 0.9) {
                    speed = 0.0;
                    cart.setDeltaMovement(Vec3.ZERO);
                    MotionGovernorFinalizer.markHardDecel(cart);
                    break;
                }
                coordinate += direction * request;
            } else {
                checkDetectors(cart);
            }
            if (!cart.isAlive()) break;
            if (available - request > EPSILON) break;
            TrainRoute.Step next = TrainRoute.next(cart, segment, direction);
            Vec3 exit = direction > 0 ? segment.end() : segment.start();
            if (next == null) {
                // Never load the next chunk just to continue a movement budget.
                var offset = direction > 0 ? segment.secondExit() : segment.firstExit();
                BlockPos nextColumn = segment.pos().offset(offset.getX(), 0, offset.getZ());
                if (!cart.level().hasChunkAt(nextColumn)) {
                    speed = 0.0;
                    cart.setDeltaMovement(Vec3.ZERO);
                    MotionGovernorFinalizer.markHardDecel(cart);
                } else {
                    freeMotion = true;
                    depart(cart, tangent, speed, remaining, traversal);
                }
                break;
            }
            Vec3 nextTangent = next.segment().tangent().scale(next.direction());
            boolean bend = tangent.x * nextTangent.z - tangent.z * nextTangent.x != 0.0;
            boolean crest = tangent.y > nextTangent.y + 0.1;
            double hSpeed = speed * tangent.horizontalDistance();
            if ((bend && hSpeed >= DERAIL_SPEED_BPT) || (crest && hSpeed >= CREST_DERAIL_SPEED_BPT)) {
                freeMotion = true;
                depart(cart, tangent, speed, remaining, traversal);
                break;
            }
            segment = next.segment();
            direction = next.direction();
            tangent = nextTangent;
            coordinate = direction > 0 ? 0.0 : segment.length();
            // An exact boundary belongs to the entered block, also when moving west/north.
            Vec3 inside = exit.add(tangent.scale(EPSILON));
            // The segment move already ended on the exit point; this is an epsilon hand-over onto the next rail.
            cart.setPos(inside.x, inside.y, inside.z);
            traversal.bounds = traversal.bounds.minmax(cart.getBoundingBox());
            if (remaining <= EPSILON) {
                // Enter once even if the budget ended exactly on the boundary.
                coordinate += direction * EPSILON;
                remaining = 0.0;
            }
            if (count == MAX_SEGMENTS - 1) {
                speed = 0.0;
                cart.setDeltaMovement(Vec3.ZERO);
                MotionGovernorFinalizer.markHardDecel(cart);
            }
        }
        if (!freeMotion && cart.isAlive()) {
            double energy = (startY - cart.getY()) * 0.05;
            if (TrainManager.hasFrontLink(cart) || TrainManager.hasBackLink(cart)) {
                GravityCoordinator.recordHeightEnergy(cart, energy);
            } else if (speed > EPSILON) {
                speed = Math.max(0.0, speed + TrainRoute.pathSpeed(energy, tangent));
            }
            cart.setDeltaMovement(tangent.scale(speed));
        }
        return true;
    }

    private static void depart(AbstractMinecart cart, Vec3 tangent, double speed, double remaining, Traversal traversal) {
        TrainManager.onRailDeparture(cart);
        cart.setDeltaMovement(tangent.scale(speed));
        cart.move(MoverType.SELF, tangent.scale(remaining));
        traversal.bounds = traversal.bounds.minmax(cart.getBoundingBox());
    }

    /** Detector entityInside invokes vanilla's private checkPressed with the actual segment-end AABB. */
    private static void checkDetectors(AbstractMinecart cart) {
        AABB box = cart.getBoundingBox();
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY - 0.1, box.minZ),
                BlockPos.containing(box.maxX, box.maxY, box.maxZ))) {
            if (!cart.level().hasChunkAt(pos)) continue;
            BlockState state = cart.level().getBlockState(pos);
            if (state.getBlock() instanceof DetectorRailBlock detector) {
                detector.entityInside(state, cart.level(), pos, cart);
            }
        }
    }

    private static Vec3 stationaryKick(AbstractMinecart cart, TrainRoute.Segment segment) {
        RailShape shape = ((BaseRailBlock) segment.state().getBlock())
                .getRailDirection(segment.state(), cart.level(), segment.pos(), cart);
        BlockPos pos = segment.pos();
        if (shape == RailShape.EAST_WEST) {
            if (conductor(cart, pos.west())) return new Vec3(0.02, 0, 0);
            if (conductor(cart, pos.east())) return new Vec3(-0.02, 0, 0);
        } else if (shape == RailShape.NORTH_SOUTH) {
            if (conductor(cart, pos.north())) return new Vec3(0, 0, 0.02);
            if (conductor(cart, pos.south())) return new Vec3(0, 0, -0.02);
        }
        return null;
    }

    private static boolean conductor(AbstractMinecart cart, BlockPos pos) {
        return cart.level().getBlockState(pos).isRedstoneConductor(cart.level(), pos);
    }
}
