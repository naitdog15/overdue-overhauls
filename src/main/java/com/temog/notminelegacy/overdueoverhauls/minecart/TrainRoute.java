package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOMinecartUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;

/** Current, connected rail geometry. All distances and tangents are three-dimensional. */
public final class TrainRoute {
    private TrainRoute() {}

    /** One vanilla centreline segment, with an arbitrary but stable endpoint order. */
    public record Segment(BlockPos pos, BlockState state, Vec3 start, Vec3 end,
                          Vec3i firstExit, Vec3i secondExit) {
        /** Unit tangent from the first endpoint to the second. */
        public Vec3 tangent() { return end.subtract(start).normalize(); }
        /** Length along the centreline, in blocks. */
        public double length() { return start.distanceTo(end); }
        /** Clamped path coordinate of a world point. */
        public double coordinate(Vec3 point) {
            return Math.max(0.0, Math.min(length(), point.subtract(start).dot(tangent())));
        }
        /** Point at the given path coordinate. */
        public Vec3 point(double distance) { return start.add(tangent().scale(distance)); }
    }

    /** A connected segment and the direction away from its entry endpoint. */
    public record Step(Segment segment, int direction) {}

    /** Signed relation to a reference: +1 ahead, -1 behind, and the local travel tangent. */
    public record Order(int ahead, Vec3 tangent) {}

    /** Rail under a cart, rejecting airborne carts whose column merely contains rails. */
    @Nullable
    public static Segment at(AbstractMinecart cart) {
        if (!cart.canUseRail()) return null;
        BlockPos pos = RailQueries.railPos(cart);
        Segment segment = pos == null ? null : at(cart, pos);
        return segment != null && segment.point(segment.coordinate(cart.position()))
                .distanceTo(cart.position()) < 0.4 ? segment : null;
    }

    /** Geometry at a loaded rail block, using Forge's current rail direction. */
    @Nullable
    public static Segment at(AbstractMinecart cart, BlockPos pos) {
        if (!cart.level().hasChunkAt(pos)) return null;
        BlockState state = cart.level().getBlockState(pos);
        if (!(state.getBlock() instanceof BaseRailBlock rail)) return null;
        var exits = OOMinecartUtil.EXITS.get(rail.getRailDirection(state, cart.level(), pos, cart));
        if (exits == null) return null;
        Vec3i a = exits.getFirst(), b = exits.getSecond();
        // Vanilla getPos doubles the vertical endpoint difference and offsets ascending rails.
        double lift = a.getY() != b.getY() ? 1.0 : 0.0;
        Vec3 start = new Vec3(pos.getX() + 0.5 + a.getX() * 0.5,
                pos.getY() + 0.0625 + lift + a.getY(), pos.getZ() + 0.5 + a.getZ() * 0.5);
        Vec3 end = new Vec3(pos.getX() + 0.5 + b.getX() * 0.5,
                pos.getY() + 0.0625 + lift + b.getY(), pos.getZ() + 0.5 + b.getZ() * 0.5);
        return new Segment(pos.immutable(), state, start, end, a, b);
    }

    /** Continue only through a reciprocal, geometrically matching rail endpoint. */
    @Nullable
    public static Step next(AbstractMinecart cart, Segment segment, int direction) {
        Vec3i exit = direction > 0 ? segment.secondExit() : segment.firstExit();
        Vec3 boundary = direction > 0 ? segment.end() : segment.start();
        BlockPos column = segment.pos().offset(exit.getX(), 0, exit.getZ());
        for (int dy : new int[]{0, 1, -1}) {
            Segment candidate = at(cart, column.offset(0, dy, 0));
            if (candidate == null) continue;
            if (candidate.start().distanceToSqr(boundary) < 1.0e-8) return new Step(candidate, 1);
            if (candidate.end().distanceToSqr(boundary) < 1.0e-8) return new Step(candidate, -1);
        }
        return null;
    }

    /** Tangent oriented by horizontal motion, or by registered direction at rest. */
    public static Vec3 travelTangent(AbstractMinecart cart, Segment segment) {
        Vec3 tangent = segment.tangent();
        Vec3 motion = cart.getDeltaMovement();
        double dot = tangent.x * motion.x + tangent.z * motion.z;
        if (Math.abs(dot) < 1.0e-8) {
            var direction = DirectionController.getRegisteredDirection(cart);
            dot = tangent.x * direction.getStepX() + tangent.z * direction.getStepZ();
        }
        return dot < 0.0 ? tangent.scale(-1.0) : tangent;
    }

    /** Convert a horizontal speed cap to path speed on this tangent. */
    public static double pathSpeed(double horizontalSpeed, Vec3 tangent) {
        return horizontalSpeed / Math.max(1.0e-6, tangent.horizontalDistance());
    }

    /** Find signed route order within four path blocks, carrying travel sense through corners. */
    @Nullable
    public static Order order(AbstractMinecart follower, AbstractMinecart reference, Vec3 referenceTravel) {
        Segment from = at(follower), target = at(reference);
        if (from == null || target == null) return null;
        Order best = null;
        double bestDistance = 4.0 + 1.0e-6;
        for (int initial : new int[]{1, -1}) {
            Segment segment = from;
            int direction = initial;
            double coordinate = segment.coordinate(follower.position());
            double walked = 0.0;
            for (int i = 0; i < 10 && walked <= 4.0; i++) {
                if (segment.pos().equals(target.pos())) {
                    double along = (target.coordinate(reference.position()) - coordinate) * direction;
                    double distance = walked + along;
                    if (along >= -1.0e-6 && distance < bestDistance) {
                        Vec3 towardReference = segment.tangent().scale(direction);
                        int sense = towardReference.dot(referenceTravel) >= 0.0 ? 1 : -1;
                        best = new Order(-sense, from.tangent().scale(initial * sense));
                        bestDistance = distance;
                    }
                    break;
                }
                walked += direction > 0 ? segment.length() - coordinate : coordinate;
                Step next = next(follower, segment, direction);
                if (next == null) break;
                segment = next.segment();
                direction = next.direction();
                coordinate = direction > 0 ? 0.0 : segment.length();
            }
        }
        return best;
    }

    /**
     * Direction toward a partner along the render-time connected route. Only the face is selected
     * from rail topology; the coupler itself stays rigidly attached to the model's rendered pose.
     */
    @Nullable
    public static Vec3 directionTo(AbstractMinecart cart, Vec3 source, Vec3 target) {
        Segment from = near(cart, source), to = near(cart, target);
        if (from == null || to == null) return null;
        double best = 4.0 + 1.0e-6;
        Vec3 result = null;
        for (int initial : new int[]{1, -1}) {
            Segment segment = from;
            int direction = initial;
            double coordinate = segment.coordinate(source), walked = 0.0;
            for (int i = 0; i < 10 && walked <= 4.0; i++) {
                if (segment.pos().equals(to.pos())) {
                    double along = (to.coordinate(target) - coordinate) * direction;
                    if (along >= -1.0e-6 && walked + along < best) {
                        best = walked + along;
                        result = from.tangent().scale(initial);
                    }
                    break;
                }
                walked += direction > 0 ? segment.length() - coordinate : coordinate;
                Step next = next(cart, segment, direction);
                if (next == null) break;
                segment = next.segment();
                direction = next.direction();
                coordinate = direction > 0 ? 0.0 : segment.length();
            }
        }
        return result;
    }

    @Nullable
    private static Segment near(AbstractMinecart cart, Vec3 point) {
        BlockPos column = BlockPos.containing(point);
        Segment best = null;
        double error = 0.4 * 0.4;
        for (int dy : new int[]{-1, 0, 1}) {
            Segment candidate = at(cart, column.offset(0, dy, 0));
            if (candidate == null) continue;
            double distance = candidate.point(candidate.coordinate(point)).distanceToSqr(point);
            if (distance < error) { best = candidate; error = distance; }
        }
        return best;
    }

    /** Project a recovery point only onto the connected route between a linked pair. */
    @Nullable
    public static Vec3 recoveryPoint(AbstractMinecart follower, AbstractMinecart reference, Vec3 point) {
        Segment from = at(follower), target = at(reference);
        if (from == null || target == null) return null;
        Vec3 best = null;
        double error = 0.5 * 0.5;
        for (int initial : new int[]{1, -1}) {
            Segment segment = from;
            int direction = initial;
            double distance = 0.0;
            Vec3 candidate = null;
            double candidateError = error;
            for (int i = 0; i < 10 && distance <= 4.0; i++) {
                Vec3 projected = segment.point(segment.coordinate(point));
                double d2 = projected.distanceToSqr(point);
                if (d2 < candidateError) { candidate = projected; candidateError = d2; }
                if (segment.pos().equals(target.pos())) {
                    if (candidate != null) { best = candidate; error = candidateError; }
                    break;
                }
                distance += segment.length();
                Step next = next(follower, segment, direction);
                if (next == null) break;
                segment = next.segment();
                direction = next.direction();
            }
        }
        return best;
    }
}
