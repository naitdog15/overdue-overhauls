package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartShakeState;
import com.temog.notminelegacy.overdueoverhauls.registry.OOEntities;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.MinecartRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Client-side event handling for the minecart overhaul:
 * <ul>
 *   <li><b>Input capture</b> — detects W/S while riding a minecart, sends to server</li>
 *   <li><b>Camera shake</b> — applies pitch/yaw jitter when a crash shake is active</li>
 *   <li><b>Entity renderer</b> — registers the BlastFurnaceMinecart renderer</li>
 * </ul>
 */
public final class MinecartClientEvents {

    private MinecartClientEvents() {}

    // ─── Input capture (FORGE bus, CLIENT) ────────────────────────────

    /**
     * Captures acceleration, brake, and backward input every client tick and sends it to the server.
     * <p>
     * W = accelerate, Jump (Space) = brake, S = backward (soft reverse).
     */
    @Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static class InputCapture {

        private static boolean lastAccel = false;
        private static boolean lastBrake = false;
        private static boolean lastBackward = false;
        /** Entity id of the cart ridden last tick, or -1 when not riding. */
        private static int lastVehicleId = -1;
        /** Whether the controls tip has been shown yet in this client session. */
        private static boolean controlsTipShown = false;

        /** True while the rider holds the jump/brake key (input only, not server-confirmed). */
        public static boolean isBrakeHeld() { return lastBrake; }

        /** Count of AccelInputPackets sent by this client session (read by the pocket client proof). */
        public static volatile int sentCount = 0;

        @SubscribeEvent
        public static void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;

            ClientHudState.tickBarMax();

            Minecraft mc = Minecraft.getInstance();
            LocalPlayer player = mc.player;
            if (player == null) {
                lastVehicleId = -1;
                return;
            }

            if (!(player.getVehicle() instanceof AbstractMinecart cart)) {
                // Reset when not riding
                lastAccel = false;
                lastBrake = false;
                lastBackward = false;
                lastVehicleId = -1;
                ClientHudState.clear();
                return;
            }

            boolean accel    = player.input.up;       // W
            boolean brake    = player.input.jumping;   // Space (Jump)
            boolean backward = player.input.down;      // S (soft reverse)

            // Mounting (or remounting a different cart) must resend the held keys even if
            // they did not change, or the new cart would ignore a W that was already down.
            int vehicleId = cart.getId();
            boolean vehicleChanged = vehicleId != lastVehicleId;

            if (vehicleChanged) {
                // HUD state is per cart. A packet for the new cart can already have arrived this
                // tick (the server sends on mount), so only drop state that belongs to another cart.
                if (!ClientHudState.hasStateFor(vehicleId)) {
                    ClientHudState.clear();
                }
                // One-time controls hint on the first mount of the session.
                if (!controlsTipShown) {
                    controlsTipShown = true;
                    mc.gui.setOverlayMessage(Component.translatable(
                            "message.overdueoverhauls.minecart.hud_controls",
                            mc.options.keyUp.getTranslatedKeyMessage(),
                            mc.options.keyJump.getTranslatedKeyMessage(),
                            mc.options.keyDown.getTranslatedKeyMessage()), false);
                }
            }

            if (vehicleChanged || accel != lastAccel || brake != lastBrake || backward != lastBackward) {
                lastVehicleId = vehicleId;
                lastAccel = accel;
                lastBrake = brake;
                lastBackward = backward;
                sentCount++;
                MinecartNetwork.CHANNEL.sendToServer(
                        new MinecartNetwork.AccelInputPacket(accel, brake, backward, vehicleId)
                );
            }
        }
    }

    // ─── Camera shake (FORGE bus, CLIENT) ─────────────────────────────

    /**
     * Applies camera shake when a crash occurs.
     * <p>
     * Listens to {@link ViewportEvent.ComputeCameraAngles} to add pitch and yaw jitter
     * (no roll) for a brief period after a {@link MinecartShakeState} trigger. The amplitude is
     * scaled by the "Distortion Effects" accessibility option (0 = no shake).
     */
    @Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static class CameraShake {

        /** Upper bound on the combined pitch + yaw shake amplitude, in degrees. */
        private static final double MAX_SHAKE_DEGREES = 15.0;

        @SubscribeEvent
        public static void onCameraSetup(ViewportEvent.ComputeCameraAngles event) {
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer player = mc.player;
            if (player == null) return;

            // Distortion Effects slider: 0 turns the shake off entirely.
            float comfort = (float) mc.options.screenEffectScale().get().doubleValue();
            if (comfort <= 0f) return;

            // Riding: the cart's shake (plus any player-keyed one). Not riding: only the shake
            // keyed to the player, so it still plays out after being thrown from the cart.
            int vehicleId = player.getVehicle() instanceof AbstractMinecart cart ? cart.getId() : -1;
            float pt = (float) event.getPartialTick();
            float intensity = MinecartShakeState.getCameraShake(player.getId(), vehicleId, pt) * comfort;
            if (intensity <= 0.01f) return;

            // Fast front-to-back jitter based on game time.
            // Pitch = primary axis (nods the camera forward/backward along the
            // cart's length).  Yaw = secondary wobble for a chaotic feel.
            double t = player.level().getGameTime() + (double) pt;
            double pitchAmp = intensity * 10.0;
            double yawAmp   = intensity * 3.0;
            // Clamp the combined amplitude so a huge crash can't spin the view.
            double total = pitchAmp + yawAmp;
            if (total > MAX_SHAKE_DEGREES) {
                double scale = MAX_SHAKE_DEGREES / total;
                pitchAmp *= scale;
                yawAmp *= scale;
            }
            float jitterPitch = (float) (Math.sin(t * 4.5) * pitchAmp);
            float jitterYaw   = (float) (Math.cos(t * 5.8) * yawAmp);

            event.setPitch(event.getPitch() + jitterPitch);
            event.setYaw(event.getYaw() + jitterYaw);
        }

        @SubscribeEvent
        public static void onClientTickShake(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;
            MinecartShakeState.tickShakes();
        }
    }

    // ─── Entity renderer registration (MOD bus, CLIENT) ──────────────

    @Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static class RendererRegistration {

        @SubscribeEvent
        public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
            // OO Rideable Minecart: visually identical to vanilla
            event.registerEntityRenderer(
                    OOEntities.OO_RIDEABLE_MINECART.get(),
                    ctx -> new MinecartRenderer<>(ctx, ModelLayers.MINECART)
            );

            // Blast Furnace Minecart: uses the blast furnace display block
            event.registerEntityRenderer(
                    OOEntities.BLAST_FURNACE_MINECART.get(),
                    ctx -> new MinecartRenderer<>(ctx, ModelLayers.MINECART)
            );

            // OO Chest Minecart
            event.registerEntityRenderer(
                    OOEntities.OO_CHEST_MINECART.get(),
                    ctx -> new MinecartRenderer<>(ctx, ModelLayers.CHEST_MINECART)
            );

            // OO Hopper Minecart
            event.registerEntityRenderer(
                    OOEntities.OO_HOPPER_MINECART.get(),
                    ctx -> new MinecartRenderer<>(ctx, ModelLayers.HOPPER_MINECART)
            );

            // OO TNT Minecart
            event.registerEntityRenderer(
                    OOEntities.OO_TNT_MINECART.get(),
                    ctx -> new MinecartRenderer<>(ctx, ModelLayers.TNT_MINECART)
            );

            // OO Command Block Minecart
            event.registerEntityRenderer(
                    OOEntities.OO_COMMAND_BLOCK_MINECART.get(),
                    ctx -> new MinecartRenderer<>(ctx, ModelLayers.COMMAND_BLOCK_MINECART)
            );

            // OO Spawner Minecart
            event.registerEntityRenderer(
                    OOEntities.OO_SPAWNER_MINECART.get(),
                    ctx -> new MinecartRenderer<>(ctx, ModelLayers.SPAWNER_MINECART)
            );

            // OO Furnace Minecart
            event.registerEntityRenderer(
                    OOEntities.OO_FURNACE_MINECART.get(),
                    ctx -> new MinecartRenderer<>(ctx, ModelLayers.FURNACE_MINECART)
            );
        }
    }
}
