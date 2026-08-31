package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.TrainLinkCache;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.model.data.ModelData;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Renders chain visuals between linked minecarts:
 * <ul>
 *   <li>A chain block model stretched between back-linked carts</li>
 *   <li>Selection outline when the crosshair targets a linked minecart</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ChainLinkRenderer {

    private ChainLinkRenderer() {}

    /** Y offset for the chain — roughly coupler height on a minecart. */
    private static final double CHAIN_Y_OFFSET = 0.35;

    /** How far from the cart centre the chain endpoints sit. */
    private static final double ENDPOINT_OFFSET = 0.55;

    /** Prevents repeated chain attacks while holding left-click. */
    private static boolean chainAttackSent = false;

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        PoseStack poseStack = event.getPoseStack();
        Vec3 cam = event.getCamera().getPosition();
        float pt = event.getPartialTick();

        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();

        // ── Render chain block models between linked carts ─────────────
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof AbstractMinecart cart)) continue;

            int backId = TrainLinkCache.getBackLink(cart.getId());
            if (backId < 0) continue;

            Entity backEntity = mc.level.getEntity(backId);
            if (!(backEntity instanceof AbstractMinecart backCart)) {
                // Safety net: entity not loaded or dead — purge stale cache entry
                TrainLinkCache.setBackLink(cart.getId(), -1);
                continue;
            }

            renderChainBlock(poseStack, buffers, cam, pt, cart, backCart);
        }

        // Flush chain block vertices
        buffers.endBatch();

        // ── Selection outline: ray-test the player's look against every
        //    chain segment AABB so the outline shows when looking at the
        //    chain itself, not just when the crosshair hits a cart entity. ──
        if (mc.cameraEntity != null) {
            Vec3 eye  = mc.cameraEntity.getEyePosition(pt);
            Vec3 look = mc.cameraEntity.getViewVector(pt);
            double reach = 6.0; // player reach distance
            Vec3 end  = eye.add(look.scale(reach));

            double bestDist = Double.MAX_VALUE;
            AbstractMinecart bestFront = null;
            AbstractMinecart bestBack  = null;

            for (Entity entity : mc.level.entitiesForRendering()) {
                if (!(entity instanceof AbstractMinecart cart)) continue;
                int backId = TrainLinkCache.getBackLink(cart.getId());
                if (backId < 0) continue;
                Entity backEntity = mc.level.getEntity(backId);
                if (!(backEntity instanceof AbstractMinecart backCart)) continue;

                AABB chainBox = getChainAABB(cart, backCart, pt);
                var clip = chainBox.clip(eye, end);
                if (clip.isPresent()) {
                    double dist = clip.get().distanceToSqr(eye);
                    if (dist < bestDist) {
                        bestDist = dist;
                        bestFront = cart;
                        bestBack = backCart;
                    }
                }
            }

            if (bestFront != null) {
                drawLinkOutline(poseStack, buffers, cam, pt, bestFront, bestBack);
            }
        }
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
            chainAttackSent = true;
            mc.gameMode.attack(mc.player, target);
            mc.player.swing(InteractionHand.MAIN_HAND);
        }
    }

    /** Reset the held-click guard when the attack button is released. */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!Minecraft.getInstance().options.keyAttack.isDown()) {
            chainAttackSent = false;
        }
    }

    /**
     * Ray-test the player's look against every chain segment AABB.
     * Returns the front cart of the closest hit segment, or null.
     */
    private static AbstractMinecart findChainTarget(Minecraft mc) {
        float pt = mc.getFrameTime();
        Vec3 eye  = mc.player.getEyePosition(pt);
        Vec3 look = mc.player.getViewVector(pt);
        Vec3 end  = eye.add(look.scale(6.0));

        double bestDist = Double.MAX_VALUE;
        AbstractMinecart bestCart = null;

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof AbstractMinecart cart)) continue;
            int backId = TrainLinkCache.getBackLink(cart.getId());
            if (backId < 0) continue;
            Entity backEntity = mc.level.getEntity(backId);
            if (!(backEntity instanceof AbstractMinecart backCart)) continue;

            AABB chainBox = getChainAABB(cart, backCart, pt);
            var clip = chainBox.clip(eye, end);
            if (clip.isPresent()) {
                double dist = clip.get().distanceToSqr(eye);
                if (dist < bestDist) {
                    bestDist = dist;
                    bestCart = cart;
                }
            }
        }

        if (bestCart == null) return null;

        // Only intercept if the chain is closer than the current block/entity hit
        double hitDist = mc.hitResult != null
                ? mc.hitResult.getLocation().distanceToSqr(eye)
                : Double.MAX_VALUE;
        return bestDist < hitDist ? bestCart : null;
    }

    // ── Chain AABB ─────────────────────────────────────────────────────

    /** Build the AABB for a chain segment (used for both outline and ray-test). */
    private static AABB getChainAABB(AbstractMinecart front, AbstractMinecart back, float pt) {
        Vec3 fp = front.getPosition(pt);
        Vec3 bp = back.getPosition(pt);

        Vec3 toBack = bp.subtract(fp);
        double hLen = Math.sqrt(toBack.x * toBack.x + toBack.z * toBack.z);
        if (hLen < 0.01) return new AABB(fp, fp);
        Vec3 dir2d = new Vec3(toBack.x / hLen, 0, toBack.z / hLen);

        Vec3 start = new Vec3(
                fp.x + dir2d.x * ENDPOINT_OFFSET, fp.y, fp.z + dir2d.z * ENDPOINT_OFFSET);
        Vec3 end = new Vec3(
                bp.x - dir2d.x * ENDPOINT_OFFSET, bp.y, bp.z - dir2d.z * ENDPOINT_OFFSET);

        double chainY = (start.y + end.y) * 0.5 + CHAIN_Y_OFFSET;
        double t = 0.125;

        return new AABB(
                Math.min(start.x, end.x) - t, chainY - t, Math.min(start.z, end.z) - t,
                Math.max(start.x, end.x) + t, chainY + t, Math.max(start.z, end.z) + t);
    }

    /**
     * Render a chain block model between two linked carts.
     * The model is rotated to face the direction of travel and scaled
     * to span the gap between the two cart endpoints.
     */
    private static void renderChainBlock(
            PoseStack poseStack,
            MultiBufferSource buffers,
            Vec3 cam,
            float pt,
            AbstractMinecart front,
            AbstractMinecart back
    ) {
        Vec3 fp = front.getPosition(pt);
        Vec3 bp = back.getPosition(pt);

        // Direction from front cart toward back cart — always correct
        // regardless of rail orientation or cart motion state.
        Vec3 toBack = bp.subtract(fp);
        double hLen2d = Math.sqrt(toBack.x * toBack.x + toBack.z * toBack.z);
        if (hLen2d < 0.01) return; // carts stacked, nothing to render

        Vec3 dir2d = new Vec3(toBack.x / hLen2d, 0, toBack.z / hLen2d);

        // Chain start (edge of front cart, toward back) and
        // chain end (edge of back cart, toward front)
        Vec3 start = new Vec3(
                fp.x + dir2d.x * ENDPOINT_OFFSET,
                fp.y + CHAIN_Y_OFFSET,
                fp.z + dir2d.z * ENDPOINT_OFFSET);
        Vec3 end = new Vec3(
                bp.x - dir2d.x * ENDPOINT_OFFSET,
                bp.y + CHAIN_Y_OFFSET,
                bp.z - dir2d.z * ENDPOINT_OFFSET);

        Vec3 mid = start.add(end).scale(0.5);

        Vec3 delta = end.subtract(start);
        double totalLen = delta.length();
        if (totalLen < 0.05) return;
        double hLen = Math.sqrt(delta.x * delta.x + delta.z * delta.z);

        float yawDeg = (float) Math.toDegrees(Math.atan2(delta.x, delta.z));
        float pitchDeg = (float) -Math.toDegrees(Math.atan2(delta.y, hLen));

        BlockState chainState = Blocks.CHAIN.defaultBlockState();
        BlockRenderDispatcher blockRenderer = Minecraft.getInstance().getBlockRenderer();

        poseStack.pushPose();
        poseStack.translate(mid.x - cam.x, mid.y - cam.y, mid.z - cam.z);
        poseStack.mulPose(Axis.YP.rotationDegrees(-yawDeg));
        poseStack.mulPose(Axis.XP.rotationDegrees(90 + pitchDeg));

        float scaleY = Math.max(0.1f, (float) (totalLen / 1.0));
        poseStack.scale(0.5f, scaleY, 0.5f);
        poseStack.translate(-0.5, -0.5, -0.5);

        BlockPos lightPos = BlockPos.containing(mid.x, mid.y, mid.z);
        int packedLight = LevelRenderer.getLightColor(
                Minecraft.getInstance().level, lightPos);

        blockRenderer.renderSingleBlock(
                chainState, poseStack, buffers,
                packedLight, OverlayTexture.NO_OVERLAY,
                ModelData.EMPTY, null);

        poseStack.popPose();
    }

    // ── Selection outline ──────────────────────────────────────────────

    /**
     * Draw a thin wireframe box between two linked carts at chain height.
     */
    private static void drawLinkOutline(
            PoseStack poseStack,
            MultiBufferSource.BufferSource buffers,
            Vec3 cam,
            float pt,
            AbstractMinecart front,
            AbstractMinecart back
    ) {
        Vec3 fp = front.getPosition(pt);
        Vec3 bp = back.getPosition(pt);

        // Direction from front toward back — same logic as renderChainBlock
        Vec3 toBack = bp.subtract(fp);
        double hLen = Math.sqrt(toBack.x * toBack.x + toBack.z * toBack.z);
        if (hLen < 0.01) return;
        Vec3 dir2d = new Vec3(toBack.x / hLen, 0, toBack.z / hLen);

        Vec3 start = new Vec3(
                fp.x + dir2d.x * ENDPOINT_OFFSET, fp.y, fp.z + dir2d.z * ENDPOINT_OFFSET);
        Vec3 end = new Vec3(
                bp.x - dir2d.x * ENDPOINT_OFFSET, bp.y, bp.z - dir2d.z * ENDPOINT_OFFSET);

        double chainY = (start.y + end.y) * 0.5 + CHAIN_Y_OFFSET;
        double t = 0.125; // half-thickness

        double minX = Math.min(start.x, end.x) - t;
        double maxX = Math.max(start.x, end.x) + t;
        double minY = chainY - t;
        double maxY = chainY + t;
        double minZ = Math.min(start.z, end.z) - t;
        double maxZ = Math.max(start.z, end.z) + t;

        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        LevelRenderer.renderLineBox(
                poseStack, lines,
                minX - cam.x, minY - cam.y, minZ - cam.z,
                maxX - cam.x, maxY - cam.y, maxZ - cam.z,
                0.0f, 0.0f, 0.0f, 0.4f);
        buffers.endBatch(RenderType.lines());
    }
}

