package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.Util;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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
 *   <li><b>Speed readout</b> — blocks/second, centred above the bar; orange from the
 *       crash speed up. The bar border turns red while the brake key is held.</li>
 *   <li><b>Fuel bar</b> — a 3 px strip between the speed bar and the hotbar,
 *       shown for a rider in any cart of a train that has an engine; the value
 *       comes from the server via {@link ClientHudState}. Orange below 15%, blinking
 *       red when empty.</li>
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
                    (gui, gg, pt, sw, sh) -> renderMinecartHud(gg, pt, sw, sh)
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
            // Only hide the XP bar while the speed bar is actually drawn in its place.
            if (!isSpeedBarShown(mc)) return;
            if (VanillaGuiOverlay.EXPERIENCE_BAR.id().equals(event.getOverlay().id())) {
                event.setCanceled(true);
            }
        }
    }

    // ─── Constants ──────────────────────────────────────────────────────

    /** Number of logical segments in the speed bar. */
    private static final int SEGMENTS = 18;
    /** Bar scale used before the server has sent its cap, in b/s. */
    private static final double FALLBACK_BAR_MAX_BPS = 36.0;
    /** Total pixel width of the bar (same as vanilla jump bar). */
    private static final int BAR_WIDTH = 182;
    /** EMA smoothing factor for the displayed speed (applied once per tick). */
    private static final double SPEED_EMA_ALPHA = 0.5;
    /** Fuel strip height in pixels. */
    private static final int FUEL_STRIP_HEIGHT = 3;
    /** Fuel fraction below which the strip turns orange. */
    private static final float FUEL_LOW_FRACTION = 0.15f;
    /** {@code TrainTension.Limit.CHAIN} ordinal as synced in the HUD packet. */
    private static final int LIMIT_KIND_CHAIN = 1;
    /** Blink period of the empty-fuel warning, in milliseconds. */
    private static final long FUEL_BLINK_PERIOD_MS = 500L;

    // ─── Combined HUD render ────────────────────────────────────────────

    /** True when the speed bar replaces the XP bar this frame. */
    private static boolean isSpeedBarShown(Minecraft mc) {
        LocalPlayer player = mc.player;
        return player != null && !mc.options.hideGui
                && player.getVehicle() instanceof AbstractMinecart;
    }

    private static void renderMinecartHud(GuiGraphics gg, float partialTick, int sw, int sh) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (!isSpeedBarShown(mc)) return;
        AbstractMinecart cart = (AbstractMinecart) player.getVehicle();

        int barX = sw / 2 - BAR_WIDTH / 2; // centered like vanilla
        int speedBarY = sh - 32 + 3;        // vanilla jump / XP bar Y

        // The server state only counts while it belongs to the cart being ridden; a stale
        // packet from a previous cart falls back to the no-state layout.
        boolean hasState = ClientHudState.hasStateFor(cart.getId());
        // Eased server cap (see ClientHudState.tickBarMax), used for both fill and crash zone.
        double barMax = hasState && ClientHudState.displayedBarMax() > 0f
                ? ClientHudState.displayedBarMax() : FALLBACK_BAR_MAX_BPS;

        // ── Speed bar (vanilla jump-bar texture, continuous fill) ─────
        //   Uses the jump bar background (UV 0,84) and fill (UV 0,89)
        //   from icons.png.  Full bar = the server's speed cap.
        //   Speed is the per-tick position delta (not getDeltaMovement, which
        //   is not reliable on the client), smoothed with a per-tick EMA and
        //   interpolated between ticks with the frame's partial tick.
        double dx = cart.getX() - cart.xo;
        double dz = cart.getZ() - cart.zo;
        double rawBps = Math.sqrt(dx * dx + dz * dz) * 20.0;
        ClientHudState.smoothSpeed(cart.getId(), rawBps,
                player.level().getGameTime(), SPEED_EMA_ALPHA);
        double speedBps = ClientHudState.getDisplaySpeed(partialTick);
        double fillFraction = Mth.clamp(speedBps / barMax, 0.0, 1.0);
        int fillPx = (int) (fillFraction * (BAR_WIDTH + 1)); // +1 matches vanilla

        // Draw full background bar
        gg.blit(GUI_ICONS, barX, speedBarY, 0, 84, BAR_WIDTH, 5);
        // Draw filled portion
        if (fillPx > 0) {
            gg.blit(GUI_ICONS, barX, speedBarY, 0, 89, fillPx, 5);
        }

        // Tint the segments at or above the crash speed (red/orange danger zone).
        if (hasState && ClientHudState.crashBps() > 0f) {
            double segBps = barMax / SEGMENTS;
            int firstDangerSeg = (int) Math.ceil(ClientHudState.crashBps() / segBps - 1.0e-6);
            if (firstDangerSeg < SEGMENTS) {
                int dangerPx = Math.round(Math.max(firstDangerSeg, 0) * (BAR_WIDTH / (float) SEGMENTS));
                gg.fill(barX + dangerPx, speedBarY, barX + BAR_WIDTH, speedBarY + 5, 0x55FF4400);
                if (fillPx > dangerPx) {
                    gg.fill(barX + dangerPx, speedBarY, barX + Math.min(fillPx, BAR_WIDTH),
                            speedBarY + 5, 0xAAFF5500);
                }
            }
        }

        // Red border while the brake (jump) key is held. This only mirrors the local input;
        // it does not claim the server accepted it.
        if (MinecartClientEvents.InputCapture.isBrakeHeld()) {
            gg.renderOutline(barX - 1, speedBarY - 1, BAR_WIDTH + 2, 7, 0xFFDD2222);
        }

        // Speed readout (blocks/second), centred in the marker row just above the speed bar.
        // Orange from the crash speed up, white below it (and when the crash speed is unknown).
        int markerY = speedBarY - 7;
        boolean atCrashSpeed = hasState && ClientHudState.crashBps() > 0f
                && speedBps >= ClientHudState.crashBps();
        Component speedText = Component.translatable(
                "message.overdueoverhauls.minecart.hud_speed", Math.round(speedBps));
        gg.drawCenteredString(mc.font, speedText, sw / 2, markerY - 2,
                atCrashSpeed ? 0xFFAA00 : 0xFFFFFF);

        // Tension model: 1 px notch at the hold speed, and a chain sprite beside the readout while a chain is the limit.
        if (hasState && ClientHudState.vHoldBps() > 0f) {
            int notchPx = Mth.clamp(Math.round((float) (ClientHudState.vHoldBps() / barMax * BAR_WIDTH)), 0, BAR_WIDTH - 1);
            gg.fill(barX + notchPx, speedBarY - 1, barX + notchPx + 1, speedBarY + 6, 0xFFFFFFAA);
        }
        if (hasState && ClientHudState.limitKind() == LIMIT_KIND_CHAIN) {
            boolean over = ClientHudState.maxStrain() > 1.0f;
            if (!over || (Util.getMillis() / 250L) % 2 == 0) {
                gg.pose().pushPose();
                gg.pose().translate(sw / 2f + 14f, markerY - 5f, 0f);
                gg.pose().scale(0.5f, 0.5f, 1f);
                gg.renderItem(new ItemStack(Items.CHAIN), 0, 0);
                gg.pose().popPose();
            }
        }

        // Boost / brake-hold markers (placeholder glyphs) flank the speed bar's ends, so
        // they never collide with the centred readout.
        if (hasState) {
            if (ClientHudState.boosted()) {
                int x = barX - 8;
                gg.fill(x + 2, speedBarY, x + 3, speedBarY + 1, 0xFFFFD84A);
                gg.fill(x + 1, speedBarY + 1, x + 4, speedBarY + 2, 0xFFFFD84A);
                gg.fill(x, speedBarY + 2, x + 5, speedBarY + 3, 0xFFFFD84A);
                gg.fill(x + 2, speedBarY + 3, x + 3, speedBarY + 5, 0xFFFFD84A);
            }
            if (ClientHudState.brakeHold()) {
                int x = barX + BAR_WIDTH + 3;
                gg.fill(x, speedBarY, x + 5, speedBarY + 5, 0xFFCC2222);
                gg.fill(x + 1, speedBarY + 2, x + 4, speedBarY + 3, 0xFFFFFFFF);
            }
        }

        // ── Fuel strip (XP-bar texture, 3 px, only when the train has an engine) ──
        //   Value is synced from the server, so it shows from any cart of the train.
        //   Rows 1-3 of the 5 px XP bar sprite: background at v=64, fill at v=69.
        float fuelFrac = hasState ? ClientHudState.engineFuelFrac() : -1f;
        if (fuelFrac >= 0f) {
            int fuelY = sh - 24; // directly below the speed bar; its last row meets the hotbar edge
            int fuelFill = Math.round(Mth.clamp(fuelFrac, 0f, 1f) * BAR_WIDTH);
            gg.blit(GUI_ICONS, barX, fuelY, 0, 65, BAR_WIDTH, FUEL_STRIP_HEIGHT);
            if (fuelFill > 0) {
                gg.blit(GUI_ICONS, barX, fuelY, 0, 70, fuelFill, FUEL_STRIP_HEIGHT);
            }
            if (fuelFrac <= 0f) {
                // Engine present but empty: blink red over the whole strip.
                if ((Util.getMillis() / (FUEL_BLINK_PERIOD_MS / 2)) % 2 == 0) {
                    gg.fill(barX, fuelY, barX + BAR_WIDTH, fuelY + FUEL_STRIP_HEIGHT, 0xFFFF2222);
                }
            } else if (fuelFrac < FUEL_LOW_FRACTION && fuelFill > 0) {
                // Low fuel: the remaining fill turns orange.
                gg.fill(barX, fuelY, barX + fuelFill, fuelY + FUEL_STRIP_HEIGHT, 0xFFFF8800);
            }
        }
    }
}
