package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartShakeState;
import com.temog.notminelegacy.overdueoverhauls.registry.OOEntities;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.MinecartRenderer;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

/**
 * Client-side event handling for the minecart overhaul:
 * <ul>
 *   <li><b>Input capture</b> — detects W/S while riding a minecart, sends to server</li>
 *   <li><b>Camera shake</b> — applies roll/pitch jitter when a crash shake is active</li>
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

        @SubscribeEvent
        public static void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;

            Minecraft mc = Minecraft.getInstance();
            LocalPlayer player = mc.player;
            if (player == null) return;

            if (!(player.getVehicle() instanceof AbstractMinecart)) {
                // Reset when not riding
                if (lastAccel || lastBrake || lastBackward) {
                    lastAccel = false;
                    lastBrake = false;
                    lastBackward = false;
                }
                return;
            }

            boolean accel    = player.input.up;       // W
            boolean brake    = player.input.jumping;   // Space (Jump)
            boolean backward = player.input.down;      // S (soft reverse)

            if (accel != lastAccel || brake != lastBrake || backward != lastBackward) {
                lastAccel = accel;
                lastBrake = brake;
                lastBackward = backward;
                MinecartNetwork.CHANNEL.sendToServer(
                        new MinecartNetwork.AccelInputPacket(accel, brake, backward)
                );
            }
        }
    }

    // ─── Camera shake (FORGE bus, CLIENT) ─────────────────────────────

    /**
     * Applies camera shake when a crash occurs.
     * <p>
     * Listens to {@link ViewportEvent.ComputeCameraAngles} to add jitter
     * to the pitch and roll for a brief period after a {@link MinecartShakeState}
     * trigger.
     */
    @Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static class CameraShake {

        @SubscribeEvent
        public static void onCameraSetup(ViewportEvent.ComputeCameraAngles event) {
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer player = mc.player;
            if (player == null) return;

            if (!(player.getVehicle() instanceof AbstractMinecart cart)) return;

            float intensity = MinecartShakeState.getShakeIntensity(cart.getId());
            if (intensity <= 0.01f) return;

            // Fast front-to-back jitter based on game time.
            // Pitch = primary axis (nods the camera forward/backward along the
            // cart's length).  Yaw = secondary wobble for a chaotic feel.
            long t = player.level().getGameTime();
            float jitterPitch = (float) (Math.sin(t * 4.5) * intensity * 10.0);
            float jitterYaw   = (float) (Math.cos(t * 5.8) * intensity * 3.0);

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

        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> {
                net.minecraft.client.gui.screens.MenuScreens.register(
                        com.temog.notminelegacy.overdueoverhauls.registry.OOMenus.FURNACE_MINECART_MENU.get(),
                        FurnaceMinecartScreen::new
                );
            });
        }
    }
}
