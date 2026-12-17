package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.TrainLinkCache;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * The one place that decides the yaw and pitch a linked OO cart is DRAWN with. Vanilla's {@code MinecartRenderer} derives yaw/pitch
 * every frame from the rail samples at +-0.3 along the rail; at a rail kink (bend, slope foot, crest) that value swings within a
 * frame, and the rigidly attached coupler/chain endpoint (0.55 block from the cart centre) jumps with it. Here the vanilla-derived
 * target is eased with a frame-rate independent exponential approach, so the model and the chain endpoint (which reads the same
 * value through {@link #pose}) turn smoothly. The cart position is never touched.
 * <p>
 * Rules: eased only for a linked OO cart that is on a rail with a defined rail direction; any other state (off rail, a cart just
 * released from its train, derailed at speed) passes the vanilla value through, and the first eased frame after such a state, the
 * first frame of a cart, a gap of more than {@value #MAX_GAP} degrees, a centre jump over {@value #TELEPORT_BLOCKS} blocks or a
 * cart not rendered for {@value #MAX_DT} s all snap instead of easing. Vanilla's 180-degree yaw flip (the rail direction is
 * reversed, the pitch changes sign with it) is applied at once and only the remaining difference is eased, so it never animates
 * a half turn. The state advances ONCE per rendered frame ({@link #onRenderTick}); further calls in the same frame (the model, the
 * chain renderer, the Oculus shadow pass) return the same pose. Client render thread only.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class CartPoseSmoother {

    private CartPoseSmoother() {}

    /** Half-life of the exponential approach, seconds. */
    static final double HALF_LIFE = 0.05;
    /** A change of the rail axis (yaw modulo 180) larger than this snaps, degrees. */
    static final float MAX_GAP = 60.0F;
    /** A pitch change larger than this snaps (a crest between two opposing slopes is about 115), degrees. */
    static final float MAX_PITCH_GAP = 90.0F;
    /** A cart centre that moved further than this between two rendered frames is a teleport: snap. */
    static final double TELEPORT_BLOCKS = 1.5;
    /** A cart not advanced for longer than this (culled, paused) snaps, seconds. */
    static final double MAX_DT = 0.25;

    /** Per-cart pose of the current frame. Fields are read by the renderers and the pocket probe; only this class writes them. */
    public static final class Pose {
        /** Rail-snapped render centre (vanilla's {@code MinecartRenderer} position, without its jitter). */
        public double x, y, z;
        /** Yaw/pitch to draw with (smoothed when {@link #smoothed}, else the vanilla value). Same convention as vanilla. */
        public float yaw, pitch;
        /** The vanilla-derived yaw/pitch of this frame, kept for comparison. */
        public float rawYaw, rawPitch;
        /** True when yaw/pitch are the eased values and the renderer must use them; false = vanilla value, change nothing. */
        public boolean smoothed;
        /** Frame id this pose was advanced in; compare with {@link #currentFrame()}. */
        public long frame = -1;

        boolean onRail, dirOk, wasEligible;
        long nanos;
        float pt = Float.NaN;
        long gameTime = Long.MIN_VALUE;
        double lx, ly, lz;
    }

    private static final Int2ObjectOpenHashMap<Pose> POSES = new Int2ObjectOpenHashMap<>();
    private static long frameId = 0;
    private static long frameNanos = System.nanoTime();

    /** The pose the cart renderer is currently drawing (set by the mixin around one render call), or null. */
    private static Pose rendering;

    /** Dev counters (the pocket probe reports them). */
    public static volatile long statEased, statSnaps;

    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START) return;
        frameId++;
        frameNanos = System.nanoTime();
    }

    public static long currentFrame() {
        return frameId;
    }

    /** The pose this cart was given in the current frame, without advancing anything; null when it was not computed this frame. */
    public static Pose peek(int entityId) {
        Pose p = POSES.get(entityId);
        return p != null && p.frame == frameId ? p : null;
    }

    public static void remove(int entityId) {
        POSES.remove(entityId);
    }

    public static void clear() {
        POSES.clear();
        rendering = null;
    }

    // ── Mixin hooks (MinecartRenderer.render) ──────────────────────────

    /** Called at the head of the cart's render: computes (once per frame) the pose the model is drawn with. */
    public static void beginRender(AbstractMinecart cart, float pt) {
        Pose p = pose(cart, pt);
        rendering = p.smoothed ? p : null;
    }

    public static float renderYawArg(float vanillaArg) {
        Pose p = rendering;
        return p != null ? 180.0F - p.yaw : vanillaArg;
    }

    public static float renderPitchArg(float vanillaArg) {
        Pose p = rendering;
        rendering = null;
        return p != null ? -p.pitch : vanillaArg;
    }

    public static void endRender() {
        rendering = null;
    }

    // ── Pose ───────────────────────────────────────────────────────────

    /**
     * The render pose of {@code cart} for this frame at partial tick {@code pt}: the same centre MinecartRenderer uses and the
     * yaw/pitch to draw (and attach chains) with. Advances the easing once per rendered frame; repeated calls return the same.
     */
    public static Pose pose(AbstractMinecart cart, float pt) {
        Pose p = POSES.get(cart.getId());
        if (p == null) {
            p = new Pose();
            POSES.put(cart.getId(), p);
        }
        long gt = cart.level().getGameTime();
        if (p.frame == frameId && p.pt == pt && p.gameTime == gt) return p;
        derive(cart, pt, p);
        p.pt = pt;
        p.gameTime = gt;
        // A second look at the same frame with another partial tick (the click path): fresh centre, same eased angles.
        if (p.frame == frameId) return p;
        advance(cart, p);
        p.frame = frameId;
        return p;
    }

    /** Vanilla MinecartRenderer's centre, yaw and pitch for this frame (rail samples at +-0.3), into {@code p}. */
    private static void derive(AbstractMinecart cart, float pt, Pose p) {
        double x = Mth.lerp((double) pt, cart.xOld, cart.getX());
        double y = Mth.lerp((double) pt, cart.yOld, cart.getY());
        double z = Mth.lerp((double) pt, cart.zOld, cart.getZ());
        float yaw = Mth.lerp(pt, cart.yRotO, cart.getYRot());
        float pitch = Mth.lerp(pt, cart.xRotO, cart.getXRot());
        boolean dirOk = false;
        Vec3 on = cart.getPos(x, y, z);
        if (on != null) {
            Vec3 ahead = cart.getPosOffs(x, y, z, (double) 0.3F);
            Vec3 behind = cart.getPosOffs(x, y, z, (double) -0.3F);
            if (ahead == null) ahead = on;
            if (behind == null) behind = on;
            x = on.x;
            y = (ahead.y + behind.y) / 2.0;
            z = on.z;
            Vec3 direction = behind.subtract(ahead);
            if (direction.length() != 0.0) {
                direction = direction.normalize();
                yaw = (float) (Math.atan2(direction.z, direction.x) * 180.0 / Math.PI);
                pitch = (float) (Math.atan(direction.y) * 73.0);
                dirOk = true;
            }
        }
        p.x = x;
        p.y = y;
        p.z = z;
        p.rawYaw = yaw;
        p.rawPitch = pitch;
        p.onRail = on != null;
        p.dirOk = dirOk;
    }

    private static void advance(AbstractMinecart cart, Pose p) {
        boolean eligible = p.onRail && p.dirOk && TrainFrameSnap.isOoCart(cart)
                && (TrainLinkCache.getBackLink(cart.getId()) >= 0 || TrainLinkCache.getFrontLink(cart.getId()) >= 0);
        double dt = (frameNanos - p.nanos) * 1.0e-9;
        boolean first = p.frame < 0;
        double jump = Math.sqrt((p.x - p.lx) * (p.x - p.lx) + (p.y - p.ly) * (p.y - p.ly) + (p.z - p.lz) * (p.z - p.lz));
        p.nanos = frameNanos;
        p.lx = p.x;
        p.ly = p.y;
        p.lz = p.z;

        if (!eligible) {
            p.yaw = p.rawYaw;
            p.pitch = p.rawPitch;
            p.smoothed = false;
            p.wasEligible = false;
            return;
        }
        boolean snap = first || !p.wasEligible || dt > MAX_DT || dt < 0.0 || jump > TELEPORT_BLOCKS;
        p.wasEligible = true;
        p.smoothed = true;
        if (snap) {
            p.yaw = p.rawYaw;
            p.pitch = p.rawPitch;
            statSnaps++;
            return;
        }
        float d = Mth.wrapDegrees(p.rawYaw - p.yaw);
        if (Math.abs(d) > 90.0F) {
            // Vanilla reversed the rail direction: yaw +180 and the pitch changes sign. Follow it at once, ease only the rest.
            p.yaw = Mth.wrapDegrees(p.yaw + 180.0F);
            p.pitch = -p.pitch;
            d = Mth.wrapDegrees(p.rawYaw - p.yaw);
        }
        float dp = p.rawPitch - p.pitch;
        if (Math.abs(d) > MAX_GAP || Math.abs(dp) > MAX_PITCH_GAP) {
            p.yaw = p.rawYaw;
            p.pitch = p.rawPitch;
            statSnaps++;
            return;
        }
        float a = (float) (1.0 - Math.pow(0.5, dt / HALF_LIFE));
        p.yaw = Mth.wrapDegrees(p.yaw + d * a);
        p.pitch += dp * a;
        statEased++;
    }
}
