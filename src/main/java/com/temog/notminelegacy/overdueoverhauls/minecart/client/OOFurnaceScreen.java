package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMenu;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;

/**
 * Fuel-free furnace minecart GUI: vanilla furnace background with the fuel slot painted over, the
 * vanilla progress arrow, and the cart + flame icon (from the older furnace-cart GUI) where the
 * flame used to be. The icon is lit while the cart cooks and drawn in its unlit art when it is stopped or
 * below the minimum smelt speed.
 */
public class OOFurnaceScreen extends AbstractContainerScreen<OOFurnaceMenu> {

    private static final ResourceLocation BG =
            new ResourceLocation("textures/gui/container/furnace.png");
    // Cart + flame icon sprite (176, 0, 18x20). Restored from the pre-council cart GUI art.
    private static final ResourceLocation ICONS = new ResourceLocation(
            OverdueOverhauls.MODID, "textures/gui/container/furnace_minecart.png");

    private static final int PANEL_GREY = 0xFFC6C6C6;

    public OOFurnaceScreen(OOFurnaceMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
    }

    @Override
    protected void init() {
        super.init();
        this.titleLabelX = (this.imageWidth - this.font.width(this.title)) / 2;
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;
        g.blit(BG, x, y, 0, 0, this.imageWidth, this.imageHeight);
        // Cover the vanilla fuel slot frame (55,52 18x18): this cart has no fuel slot.
        g.fill(x + 55, y + 52, x + 73, y + 70, PANEL_GREY);

        // Cart + flame icon, in the old flame position; lit only while cooking.
        // Lit sprite at (176,0); the old GUI's unlit cart + flame silhouette sits at (55,36).
        if (this.menu.isLit()) {
            g.blit(ICONS, x + 55, y + 36, 176, 0, 18, 20, 256, 256);
        } else {
            g.blit(ICONS, x + 55, y + 36, 55, 36, 18, 20, 256, 256);
        }

        // Vanilla progress arrow fill (176,14 24x16) at (79,34).
        int total = this.menu.getTotal();
        int progress = this.menu.getProgress();
        int w = total > 0 && progress > 0 ? Mth.clamp(progress * 24 / total, 0, 24) : 0;
        g.blit(BG, x + 79, y + 34, 176, 14, w + 1, 16);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g);
        super.render(g, mouseX, mouseY, partialTick);
        this.renderTooltip(g, mouseX, mouseY);
    }
}
