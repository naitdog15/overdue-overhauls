package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Vanilla-styled HUD overlays for the minecart overhaul.
 * <ul>
 *   <li><b>Speed bar</b> — replaces the XP bar when riding a minecart,
 *       rendered with the jump-bar texture from {@code icons.png}.</li>
 *   <li><b>Fuel bar</b> — shown above the speed readout when the train
 *       contains a {@link BlastFurnaceMinecartEntity} engine, rendered
 *       with the XP-bar texture.</li>
 * </ul>
 */
public final class MinecartOverlays {

    private MinecartOverlays() {}

    /** Vanilla GUI sprite-sheet (hearts, bars, icons, etc.). */
    private static final ResourceLocation GUI_ICONS =
            new ResourceLocation("textures/gui/icons.png");

    // ─── Overlay registration (MOD bus) ─────────────────────────────────

    @Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID,
            bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static class Registration {
        @SubscribeEvent
        public static void registerOverlays(RegisterGuiOverlaysEvent event) {
            event.registerAbove(
                    VanillaGuiOverlay.EXPERIENCE_BAR.id(),
                    "minecart_hud",
                    (gui, gg, pt, sw, sh) -> renderMinecartHud(gg, sw, sh)
            );
        }
    }

    // ─── Hide vanilla XP bar while riding a minecart (FORGE bus) ────────

    @Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID,
            bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static class OverlayCanceller {
        @SubscribeEvent
        public static void onPre(RenderGuiOverlayEvent.Pre event) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;
            if (!(mc.player.getVehicle() instanceof AbstractMinecart)) return;
            if (VanillaGuiOverlay.EXPERIENCE_BAR.id().equals(event.getOverlay().id())) {
                event.setCanceled(true);
            }
        }
    }

    // ─── Constants ──────────────────────────────────────────────────────

    /** Number of logical segments in the speed bar — each = 2 b/s. */
    private static final int SEGMENTS = 18;
    /** Cruise speed cap in b/s represented by a full bar. */
    private static final double BAR_MAX_BPS = 36.0;
    /** Total pixel width of the bar (same as vanilla jump bar). */
    private static final int BAR_WIDTH = 182;

    // ─── Combined HUD render ────────────────────────────────────────────

    private static void renderMinecartHud(GuiGraphics gg, int sw, int sh) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.options.hideGui) return;
        if (!(player.getVehicle() instanceof AbstractMinecart cart)) return;

        int barX = sw / 2 - BAR_WIDTH / 2; // centered like vanilla
        int speedBarY = sh - 32 + 3;        // vanilla jump / XP bar Y

        // ── Speed bar (vanilla jump-bar texture, continuous fill) ─────
        //   Uses the jump bar background (UV 0,84) and fill (UV 0,89)
        //   from icons.png.  18 segments × 2 b/s = 36 b/s full bar.
        //   Fill width is proportional to current speed / 36.
        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        double speedBps = hSpeed * 20.0;
        double fillFraction = Mth.clamp(speedBps / BAR_MAX_BPS, 0.0, 1.0);
        int fillPx = (int) (fillFraction * (BAR_WIDTH + 1)); // +1 matches vanilla

        // Draw full background bar
        gg.blit(GUI_ICONS, barX, speedBarY, 0, 84, BAR_WIDTH, 5);
        // Draw filled portion
        if (fillPx > 0) {
            gg.blit(GUI_ICONS, barX, speedBarY, 0, 89, fillPx, 5);
        }

        // ── Fuel bar (XP-bar texture, only when engine present) ───────
        BlastFurnaceMinecartEntity engine = findEngine(cart);
        if (engine != null) {
            int fuelBarY = speedBarY - 6;
            int fuel = engine.getFuel();
            int maxFuel = engine.getMaxFuelDisplay();
            int fuelFill = (int) (Mth.clamp((float) fuel / maxFuel, 0f, 1f) * 183.0f);

            int fuelX = sw / 2 - 91;
            gg.blit(GUI_ICONS, fuelX, fuelBarY, 0, 64, 182, 5);
            if (fuelFill > 0) {
                gg.blit(GUI_ICONS, fuelX, fuelBarY, 0, 69, fuelFill, 5);
            }
        }
    }

    // ─── Helpers ────────────────────────────────────────────────────────

    private static BlastFurnaceMinecartEntity findEngine(AbstractMinecart cart) {
        if (cart instanceof BlastFurnaceMinecartEntity bfe) return bfe;
        var lead = TrainManager.getLeadCart(cart);
        if (lead instanceof BlastFurnaceMinecartEntity bfe) return bfe;
        return null;
    }
}
