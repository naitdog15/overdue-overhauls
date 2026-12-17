package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.TrainLinkCache;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainRoute;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.model.data.ModelData;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * Renders chain visuals between linked minecarts:
 * <ul>
 *   <li>Unit-length chain block models laid along the (sloped) segment between back-linked carts</li>
 *   <li>Selection outline (oriented box) when the crosshair targets a chain</li>
 * </ul>
 * Links come from {@link TrainLinkCache}; a link whose partner is not currently
 * present client-side is skipped for that frame, never purged (purging happens only
 * through link packets, entity removal or the client lifecycle clears).
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ChainLinkRenderer {

    private ChainLinkRenderer() {}

    /** Coupler height above the unrotated render centre, transformed with the cart model. */
    private static final double CHAIN_Y_OFFSET = 0.35;

    /** How far from the cart centre the chain endpoints sit. */
    private static final double ENDPOINT_OFFSET = 0.55;

    /** Chain segments whose midpoint is further than this from the camera are not drawn. */
    private static final double CULL_DISTANCE = 64.0;
    private static final double CULL_DISTANCE_SQR = CULL_DISTANCE * CULL_DISTANCE;

    /** Max distance from the view ray to the chain centre line that still counts as a hit. */
    private static final double PICK_RADIUS = 0.15;
    private static final double PICK_RADIUS_SQR = PICK_RADIUS * PICK_RADIUS;

    /** Half-thickness of the drawn selection outline box. */
    private static final double OUTLINE_HALF = 0.125;

    /** Hard cap on the chain pick reach, in blocks. */
    private static final double MAX_PICK_REACH = 6.0;

    /** Safety cap on chain links drawn per segment. */
    private static final int MAX_LINKS_PER_SEGMENT = 64;

    /** Prevents repeated chain attacks while holding left-click. */
    private static boolean chainAttackSent = false;

    /** Dedicated buffer so we only flush our own chain vertices, never the whole vanilla source. */
    private static final MultiBufferSource.BufferSource CHAIN_BUFFERS =
            MultiBufferSource.immediate(new BufferBuilder(256));

    private static final BlockPos.MutableBlockPos LIGHT_POS = new BlockPos.MutableBlockPos();

    // ── Per-frame segment list (reused; shared by render, outline and click paths) ──

    /** Segment endpoints: 6 doubles per segment (start xyz, end xyz), chain height included. */
    private static double[] segEnds = new double[6 * 16];
    /** Front cart entity id for each segment. */
    private static int[] segFront = new int[16];
    private static int segCount = 0;
    /** Level + game tick the list was built for, so the click path can reuse it. */
    private static ClientLevel builtLevel = null;
    private static long builtTick = Long.MIN_VALUE;

    // Build-time context used by the link callback (avoids per-frame lambda captures).
    private static ClientLevel buildLevel;
    private static double buildCamX, buildCamY, buildCamZ;
    private static float buildPt;
    private static final TrainLinkCache.LinkConsumer COLLECT = ChainLinkRenderer::collectLink;

    /** Per-lifetime pair visibility; no time-based topology expiry. */
    private record PairKey(java.util.UUID front, java.util.UUID back) {}
    private static final java.util.Map<PairKey, Boolean> VISIBLE = new java.util.HashMap<>();
    private static final java.util.Set<PairKey> SEEN = new java.util.HashSet<>();
    private static ClientLevel visibilityLevel;

    // ── Segment build ──────────────────────────────────────────────────

    private static void ensureCapacity(int segments) {
        if (segments * 6 > segEnds.length) {
            int newCap = Math.max(segments, segFront.length * 2);
            segEnds = java.util.Arrays.copyOf(segEnds, newCap * 6);
            segFront = java.util.Arrays.copyOf(segFront, newCap);
        }
    }

    /** Rebuild the shared segment list for this frame. */
    private static void buildSegments(ClientLevel level, double camX, double camY, double camZ, float pt) {
        segCount = 0;
        if (visibilityLevel != level) {
            VISIBLE.clear();
            visibilityLevel = level;
        }
        SEEN.clear();
        if (TrainLinkCache.isEmpty()) {
            VISIBLE.clear();
            builtLevel = null;
            return;
        }
        buildLevel = level;
        buildCamX = camX;
        buildCamY = camY;
        buildCamZ = camZ;
        buildPt = pt;
        TrainLinkCache.forEachLink(COLLECT);
        VISIBLE.keySet().retainAll(SEEN);
        buildLevel = null;
        builtLevel = level;
        builtTick = level.getGameTime();
    }

    private static void collectLink(int frontId, int backId) {
        ClientLevel level = buildLevel;
        if (!(level.getEntity(frontId) instanceof AbstractMinecart front)) return;
        // Partner not (yet) present client-side: skip this frame, keep the cache entry.
        if (!(level.getEntity(backId) instanceof AbstractMinecart back)) return;

        float pt = buildPt;
        // Render centres: the lerped position moved onto the rail exactly as the cart models are drawn.
        double[] fc = renderCentre(front, pt, CENTRE_F);
        double[] bc = renderCentre(back, pt, CENTRE_B);
        double fx = fc[0], fy = fc[1], fz = fc[2];
        double bx = bc[0], by = bc[1], bz = bc[2];

        double tx = bx - fx;
        double ty = by - fy;
        double tz = bz - fz;
        double len3 = Math.sqrt(tx * tx + ty * ty + tz * tz);
        // Carts closer than the two coupler offsets overlap: nothing visible to draw.
        PairKey key = new PairKey(front.getUUID(), back.getUUID());
        SEEN.add(key);
        boolean visible = VISIBLE.getOrDefault(key, false);
        visible = visible ? len3 >= 1.15 : len3 >= 1.20;
        VISIBLE.put(key, visible);
        if (!visible) return;

        // Cull on the centre midpoint before deriving coupler faces.
        double cmx = (fx + bx) * 0.5 - buildCamX;
        double cmy = (fy + by) * 0.5 - buildCamY;
        double cmz = (fz + bz) * 0.5 - buildCamZ;
        if (cmx * cmx + cmy * cmy + cmz * cmz > CULL_DISTANCE_SQR) return;

        // The partner selects a face only; each endpoint belongs to its own rendered pose.
        double[] a = COUPLER_A, b = COUPLER_B;
        couplerPoint(front, fc, bx, by, bz, pt, a);
        couplerPoint(back, bc, fx, fy, fz, pt, b);
        double sx = a[0], sy = a[1], sz = a[2];
        double ex = b[0], ey = b[1], ez = b[2];
        // Rails never exceed 45 deg. A coupled chain steeper than ~55 deg means one cart's rail snap popped a
        // block up/down for a frame (the lerp chord left the rail path at speed on a slope): skip that frame
        // rather than draw a vertical bar. Departed carts unlink, so this never hides a real link for long.
        double hx = ex - sx, hz = ez - sz;
        if (Math.abs(ey - sy) > Math.sqrt(hx * hx + hz * hz) * 1.43) return;

        ensureCapacity(segCount + 1);
        int o = segCount * 6;
        segEnds[o] = sx;
        segEnds[o + 1] = sy;
        segEnds[o + 2] = sz;
        segEnds[o + 3] = ex;
        segEnds[o + 4] = ey;
        segEnds[o + 5] = ez;
        segFront[segCount] = frontId;
        segCount++;
    }

    private static final double[] CENTRE_F = new double[7];
    private static final double[] CENTRE_B = new double[7];
    private static final double[] COUPLER_A = new double[3];
    private static final double[] COUPLER_B = new double[3];

    /** Transform a coupler face by MinecartRenderer's Y/Z pose rotations and hurt roll. */
    private static void couplerPoint(AbstractMinecart cart, double[] pose, double tx, double ty, double tz,
                                     float pt, double[] out) {
        double yaw = Math.toRadians(180.0F - (float) pose[3]);
        double pitch = Math.toRadians(-(float) pose[4]);
        double cy = Math.cos(yaw), sy = Math.sin(yaw);
        double cp = Math.cos(pitch), sp = Math.sin(pitch);
        Vec3 toward = TrainRoute.directionTo(cart, new Vec3(pose[0], pose[1], pose[2]), new Vec3(tx, ty, tz));
        if (toward == null) toward = new Vec3(tx - pose[0], ty - pose[1], tz - pose[2]);
        double facing = toward.x * cy * cp + toward.y * sp - toward.z * sy * cp;
        double x = Math.copySign(ENDPOINT_OFFSET, facing);
        // The renderer lifts its rotation origin before applying yaw/pitch.
        double y = CHAIN_Y_OFFSET - 0.375;
        float hurt = cart.getHurtTime() - pt;
        float damage = Math.max(0.0F, cart.getDamage() - pt);
        float roll = hurt > 0.0F ? Mth.sin(hurt) * hurt * damage / 10.0F * cart.getHurtDir() : 0.0F;
        double rollRad = Math.toRadians(roll);
        double z = y * Math.sin(rollRad);
        y *= Math.cos(rollRad);
        double rx = cp * x - sp * y;
        double ry = sp * x + cp * y;
        out[0] = pose[0] + cy * rx + sy * z;
        out[1] = pose[1] + 0.375 + ry;
        out[2] = pose[2] - sy * rx + cy * z;
    }

    /**
     * MinecartRenderer's per-frame centre and the yaw/pitch the model is drawn with, including its deterministic jitter. The
     * centre and the angles come from {@link CartPoseSmoother#pose}, the same pose the cart renderer mixin applies to the model
     * (eased at rail kinks, vanilla rail-sample value elsewhere), so a chain endpoint stays glued to the model. Output: centre
     * xyz, yaw, pitch.
     */
    static double[] renderCentre(AbstractMinecart cart, float pt, double[] out) {
        CartPoseSmoother.Pose pose = CartPoseSmoother.pose(cart, pt);
        long jitter = (long) cart.getId() * 493286711L;
        jitter = jitter * jitter * 4392167121L + jitter * 98761L;
        out[0] = pose.x + (((float) (jitter >> 16 & 7L) + 0.5F) / 8.0F - 0.5F) * 0.004F;
        out[1] = pose.y + (((float) (jitter >> 20 & 7L) + 0.5F) / 8.0F - 0.5F) * 0.004F;
        out[2] = pose.z + (((float) (jitter >> 24 & 7L) + 0.5F) / 8.0F - 0.5F) * 0.004F;
        out[3] = pose.yaw;
        out[4] = pose.pitch;
        return out;
    }

    // ── Level render ───────────────────────────────────────────────────

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;

        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;
        // No links cached: no entity scan, no buffers touched.
        if (TrainLinkCache.isEmpty()) {
            VISIBLE.clear();
            SEEN.clear();
            segCount = 0;
            builtLevel = null;
            return;
        }

        PoseStack poseStack = event.getPoseStack();
        Vec3 cam = event.getCamera().getPosition();
        float pt = event.getPartialTick();

        buildSegments(level, cam.x, cam.y, cam.z, pt);
        if (segCount == 0) return;

        // ── Chain links ─────────────────────────────────────────────────
        BlockState chainState = Blocks.CHAIN.defaultBlockState();
        BlockRenderDispatcher blockRenderer = mc.getBlockRenderer();
        for (int i = 0; i < segCount; i++) {
            renderChain(poseStack, blockRenderer, chainState, level, cam.x, cam.y, cam.z, i);
        }
        // Flush only our own chain vertices.
        CHAIN_BUFFERS.endBatch();
        spawnStrainParticles(level);

        // ── Selection outline: ray vs. chain segments (same pick as the click path) ──
        if (mc.cameraEntity != null && mc.player != null) {
            Vec3 eye = mc.cameraEntity.getEyePosition(pt);
            Vec3 look = mc.cameraEntity.getViewVector(pt);
            int hit = pickSegment(mc, eye, look);
            if (hit >= 0) {
                MultiBufferSource.BufferSource vanilla = mc.renderBuffers().bufferSource();
                drawSegmentOutline(poseStack, vanilla, cam, hit);
            }
        }
    }

    /**
     * Render one segment as unit-length chain links laid end to end along the
     * (possibly sloped) segment.
     */
    private static void renderChain(
            PoseStack poseStack,
            BlockRenderDispatcher blockRenderer,
            BlockState chainState,
            ClientLevel level,
            double camX, double camY, double camZ,
            int seg
    ) {
        int o = seg * 6;
        double sx = segEnds[o], sy = segEnds[o + 1], sz = segEnds[o + 2];
        double dx = segEnds[o + 3] - sx;
        double dy = segEnds[o + 4] - sy;
        double dz = segEnds[o + 5] - sz;
        double hLen = Math.sqrt(dx * dx + dz * dz);
        double totalLen = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (totalLen < 0.05) return;

        float yawDeg = (float) Math.toDegrees(Math.atan2(dx, dz));
        float pitchDeg = (float) -Math.toDegrees(Math.atan2(dy, hLen));

        // N links, each as close to one block long as the segment allows.
        int links = Math.min(MAX_LINKS_PER_SEGMENT, Math.max(1, (int) Math.round(totalLen)));
        double step = 1.0 / links;
        float linkScale = (float) Math.max(0.05, totalLen * step);

        // Tension model: strain-driven sag / shiver of the link centres (vertical offset only; yaw / pitch math untouched).
        float strain = ClientTrainStrain.get(segFront[seg], Util.getMillis());
        double sagMax = strain >= 0f ? sagFor(strain) : 0.0;
        double shiver = strain >= SHIVER_STRAIN ? SHIVER_AMPLITUDE : 0.0;
        double shiverPhase = shiver > 0.0 ? Util.getMillis() * 0.045 + segFront[seg] * 1.7 : 0.0;

        for (int k = 0; k < links; k++) {
            double f = (k + 0.5) * step;
            double cx = sx + dx * f;
            double cy = sy + dy * f;
            double cz = sz + dz * f;
            if (sagMax > 0.0) cy -= sagMax * 4.0 * f * (1.0 - f);
            if (shiver > 0.0) cy += shiver * Math.sin(shiverPhase + k * 2.1);

            LIGHT_POS.set(cx, cy, cz);
            int packedLight = LevelRenderer.getLightColor(level, LIGHT_POS);

            poseStack.pushPose();
            poseStack.translate(cx - camX, cy - camY, cz - camZ);
            // After the X tilt the link's long axis is (0, sin a, cos a); a +yaw Y rotation maps it to
            // (dx/h cos a, sin a, dz/h cos a). The old -yaw mirrored X, so east-west slopes drew the
            // chain tilted against the grade (near vertical from the side).
            poseStack.mulPose(Axis.YP.rotationDegrees(yawDeg));
            poseStack.mulPose(Axis.XP.rotationDegrees(90 + pitchDeg));
            poseStack.scale(0.5f, linkScale, 0.5f);
            poseStack.translate(-0.5, -0.5, -0.5);

            blockRenderer.renderSingleBlock(
                    chainState, poseStack, CHAIN_BUFFERS,
                    packedLight, OverlayTexture.NO_OVERLAY,
                    ModelData.EMPTY, null);

            poseStack.popPose();
        }
    }

    // ── Tension model feedback (P6) ───────────────────────────────────

    /** Largest sag of a slack chain, blocks. */
    private static final double SAG_MAX = 0.12;
    /** Strain (tension / limit) up to which the full sag shows, and from which the chain is straight. */
    private static final float SAG_FULL_STRAIN = 0.25f;
    private static final float STRAIGHT_STRAIN = 0.5f;
    /** Strain from which the chain shivers, and the shiver size in blocks. */
    private static final float SHIVER_STRAIN = 0.9f;
    private static final double SHIVER_AMPLITUDE = 0.02;
    /** Strain over which iron-chain item particles break off, and their interval (ticks). */
    private static final float PARTICLE_STRAIN = 1.0f;
    private static final int PARTICLE_INTERVAL_TICKS = 10;
    /** Last game tick a chain (by front cart id) shed particles. */
    private static final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap LAST_PARTICLE = new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();

    /** Mid-span drop of a chain at this strain: full below 0.25, straight from 0.5. */
    static double sagFor(float strain) {
        if (strain <= SAG_FULL_STRAIN) return SAG_MAX;
        if (strain >= STRAIGHT_STRAIN) return 0.0;
        return SAG_MAX * (STRAIGHT_STRAIN - strain) / (STRAIGHT_STRAIN - SAG_FULL_STRAIN);
    }

    /** Over-limit chains shed iron-chain item particles at their midpoint every 10 ticks. */
    private static void spawnStrainParticles(ClientLevel level) {
        long now = level.getGameTime();
        for (int i = 0; i < segCount; i++) {
            float strain = ClientTrainStrain.get(segFront[i], Util.getMillis());
            if (strain <= PARTICLE_STRAIN) continue;
            if (now - LAST_PARTICLE.getOrDefault(segFront[i], Long.MIN_VALUE / 2) < PARTICLE_INTERVAL_TICKS) continue;
            LAST_PARTICLE.put(segFront[i], now);
            int o = i * 6;
            double mx = (segEnds[o] + segEnds[o + 3]) * 0.5;
            double my = (segEnds[o + 1] + segEnds[o + 4]) * 0.5;
            double mz = (segEnds[o + 2] + segEnds[o + 5]) * 0.5;
            for (int p = 0; p < 2; p++) {
                level.addParticle(new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(Items.CHAIN)),
                        mx, my, mz, (level.random.nextDouble() - 0.5) * 0.06, 0.02, (level.random.nextDouble() - 0.5) * 0.06);
            }
        }
        if (LAST_PARTICLE.size() > 256) LAST_PARTICLE.clear();
    }

    // ── Picking ────────────────────────────────────────────────────────

    /** Reach for chain picking: the player's entity reach, capped. */
    private static double pickReach(Minecraft mc) {
        return Math.min(mc.player.getEntityReach(), MAX_PICK_REACH);
    }

    /**
     * Find the chain segment closest (along the view ray) whose centre line passes
     * within {@link #PICK_RADIUS} of the ray, and that is nearer than whatever
     * vanilla is currently targeting.
     *
     * @return the segment index, or -1
     */
    private static int pickSegment(Minecraft mc, Vec3 eye, Vec3 look) {
        if (segCount == 0 || mc.player == null) return -1;

        double reach = pickReach(mc);
        double ox = eye.x, oy = eye.y, oz = eye.z;
        double rdx = look.x * reach, rdy = look.y * reach, rdz = look.z * reach;

        int best = -1;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < segCount; i++) {
            int o = i * 6;
            double ax = segEnds[o], ay = segEnds[o + 1], az = segEnds[o + 2];
            double sdx = segEnds[o + 3] - ax;
            double sdy = segEnds[o + 4] - ay;
            double sdz = segEnds[o + 5] - az;

            // Closest points between ray segment P(s)=o+rd*s and chain segment Q(t)=a+sd*t.
            double wx = ox - ax, wy = oy - ay, wz = oz - az;
            double a = rdx * rdx + rdy * rdy + rdz * rdz;
            double e = sdx * sdx + sdy * sdy + sdz * sdz;
            if (a < 1.0e-12 || e < 1.0e-12) continue;
            double b = rdx * sdx + rdy * sdy + rdz * sdz;
            double c = rdx * wx + rdy * wy + rdz * wz;
            double f = sdx * wx + sdy * wy + sdz * wz;
            double denom = a * e - b * b;

            double s = denom > 1.0e-9 ? Mth.clamp((b * f - c * e) / denom, 0.0, 1.0) : 0.0;
            double t = (b * s + f) / e;
            if (t < 0.0) {
                t = 0.0;
                s = Mth.clamp(-c / a, 0.0, 1.0);
            } else if (t > 1.0) {
                t = 1.0;
                s = Mth.clamp((b - c) / a, 0.0, 1.0);
            }

            double px = ox + rdx * s - (ax + sdx * t);
            double py = oy + rdy * s - (ay + sdy * t);
            double pz = oz + rdz * s - (az + sdz * t);
            if (px * px + py * py + pz * pz > PICK_RADIUS_SQR) continue;

            double dist = s * reach;
            if (dist < bestDist) {
                bestDist = dist;
                best = i;
            }
        }
        if (best < 0) return -1;

        // Only count the chain if it is closer than the current vanilla block/entity hit.
        HitResult vanilla = mc.hitResult;
        double vanillaDist = vanilla != null && vanilla.getType() != HitResult.Type.MISS
                ? vanilla.getLocation().distanceTo(eye)
                : Double.MAX_VALUE;
        if (bestDist >= vanillaDist) return -1;

        return best;
    }

    // ── Input interception ──────────────────────────────────────────

    /**
     * Intercept left-click when the crosshair is over a chain segment.
     * Cancels the vanilla block-break and manually attacks the front cart
     * so the existing chain-mining logic in MinecartInteractionHandler fires.
     */
    @SubscribeEvent
    public static void onClickInput(InputEvent.InteractionKeyMappingTriggered event) {
        if (!event.isAttack()) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.gameMode == null) return;

        AbstractMinecart target = findChainTarget(mc);
        if (target == null) {
            chainAttackSent = false;
            return;
        }

        // Cancel the vanilla click (prevents block breaking / entity attack)
        event.setCanceled(true);
        event.setSwingHand(false);

        // Only fire the entity attack once per click, not every held tick
        if (!chainAttackSent) {
            sendChainAttack(mc, target);
        }
    }

    /**
     * Send the chain attack for a segment's front cart: the same entity attack
     * the click path uses. The cancelled client-side attack never reaches the
     * player's own cooldown reset, so it is restarted here (otherwise a held
     * button would read full strength every tick).
     */
    private static void sendChainAttack(Minecraft mc, AbstractMinecart target) {
        chainAttackSent = true;
        mc.gameMode.attack(mc.player, target);
        mc.player.swing(InteractionHand.MAIN_HAND);
        mc.player.resetAttackStrengthTicker();
    }

    /**
     * Reset the held-click guard when the attack button is released; while it
     * stays held over a chain, keep mining once per full attack cooldown.
     */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        if (visibilityLevel != mc.level) {
            visibilityLevel = mc.level;
            VISIBLE.clear();
            SEEN.clear();
            builtLevel = null;
            segCount = 0;
        }
        if (!mc.options.keyAttack.isDown()) {
            chainAttackSent = false;
            return;
        }
        if (mc.level == null || mc.player == null || mc.gameMode == null) return;
        if (mc.screen != null || mc.player.isUsingItem()) return;
        if (mc.player.getAttackStrengthScale(0.0f) < 1.0f) return;

        AbstractMinecart target = findChainTarget(mc);
        if (target != null) {
            sendChainAttack(mc, target);
        }
    }

    /**
     * Ray-test the player's look against every chain segment.
     * Returns the front cart of the closest hit segment, or null.
     */
    private static AbstractMinecart findChainTarget(Minecraft mc) {
        if (TrainLinkCache.isEmpty()) return null;
        ClientLevel level = mc.level;
        if (level == null) return null;

        float pt = mc.getFrameTime();
        // Reuse this tick's segment list from the render pass when there is one.
        if (builtLevel != level || builtTick != level.getGameTime()) {
            Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
            buildSegments(level, cam.x, cam.y, cam.z, pt);
        }

        Vec3 eye = mc.player.getEyePosition(pt);
        Vec3 look = mc.player.getViewVector(pt);
        int hit = pickSegment(mc, eye, look);
        if (hit < 0) return null;

        Entity front = level.getEntity(segFront[hit]);
        return front instanceof AbstractMinecart cart ? cart : null;
    }

    // ── Selection outline ──────────────────────────────────────────────

    /**
     * Draw a thin wireframe box oriented along the chain segment, so sloped
     * chains are outlined where they actually are.
     */
    private static void drawSegmentOutline(
            PoseStack poseStack,
            MultiBufferSource.BufferSource buffers,
            Vec3 cam,
            int seg
    ) {
        int o = seg * 6;
        double sx = segEnds[o] - cam.x, sy = segEnds[o + 1] - cam.y, sz = segEnds[o + 2] - cam.z;
        double ex = segEnds[o + 3] - cam.x, ey = segEnds[o + 4] - cam.y, ez = segEnds[o + 5] - cam.z;

        double ux = ex - sx, uy = ey - sy, uz = ez - sz;
        double len = Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (len < 1.0e-6) return;
        ux /= len;
        uy /= len;
        uz /= len;

        // v = horizontal perpendicular to the segment; w = u x v (the "up-ish" axis).
        double vx = -uz, vy = 0.0, vz = ux;
        double vl = Math.sqrt(vx * vx + vz * vz);
        if (vl < 1.0e-6) { // vertical segment: pick any horizontal axis
            vx = 1.0;
            vz = 0.0;
        } else {
            vx /= vl;
            vz /= vl;
        }
        double wx = uy * vz - uz * vy;
        double wy = uz * vx - ux * vz;
        double wz = ux * vy - uy * vx;

        double h = OUTLINE_HALF;
        // 8 corners: index bit0 = end (0 start, 1 end), bit1 = v sign, bit2 = w sign.
        double[] cx = new double[8];
        double[] cy = new double[8];
        double[] cz = new double[8];
        for (int i = 0; i < 8; i++) {
            double bx = (i & 1) == 0 ? sx : ex;
            double by = (i & 1) == 0 ? sy : ey;
            double bz = (i & 1) == 0 ? sz : ez;
            double vs = (i & 2) == 0 ? -h : h;
            double ws = (i & 4) == 0 ? -h : h;
            cx[i] = bx + vx * vs + wx * ws;
            cy[i] = by + vy * vs + wy * ws;
            cz[i] = bz + vz * vs + wz * ws;
        }

        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        PoseStack.Pose pose = poseStack.last();
        Matrix4f matrix = pose.pose();
        Matrix3f normal = pose.normal();
        // 12 edges: differ in exactly one index bit.
        for (int i = 0; i < 8; i++) {
            for (int bit = 1; bit <= 4; bit <<= 1) {
                if ((i & bit) != 0) continue;
                int j = i | bit;
                float nx = (float) (cx[j] - cx[i]);
                float ny = (float) (cy[j] - cy[i]);
                float nz = (float) (cz[j] - cz[i]);
                float nl = Mth.sqrt(nx * nx + ny * ny + nz * nz);
                if (nl > 0f) {
                    nx /= nl;
                    ny /= nl;
                    nz /= nl;
                }
                lines.vertex(matrix, (float) cx[i], (float) cy[i], (float) cz[i])
                        .color(0.0f, 0.0f, 0.0f, 0.4f).normal(normal, nx, ny, nz).endVertex();
                lines.vertex(matrix, (float) cx[j], (float) cy[j], (float) cz[j])
                        .color(0.0f, 0.0f, 0.0f, 0.4f).normal(normal, nx, ny, nz).endVertex();
            }
        }
        buffers.endBatch(RenderType.lines());
    }
}
