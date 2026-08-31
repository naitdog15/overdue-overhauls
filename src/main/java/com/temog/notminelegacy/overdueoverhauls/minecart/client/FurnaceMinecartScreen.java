package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.FurnaceMinecartMenu;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;

/**
 * Client-side GUI screen for the Furnace Minecart kinetic smelter.
 */
public class FurnaceMinecartScreen extends AbstractContainerScreen<FurnaceMinecartMenu> {

    private static final ResourceLocation TEXTURE = new ResourceLocation(
            OverdueOverhauls.MODID, "textures/gui/container/furnace_minecart.png");

    public FurnaceMinecartScreen(FurnaceMinecartMenu menu, Inventory playerInv, Component title) {
        super(menu, playerInv, title);
        this.imageWidth = 176;
        this.imageHeight = 166;
        this.inventoryLabelY = this.imageHeight - 94;
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        // Background texture
        graphics.blit(TEXTURE, this.leftPos, this.topPos, 0, 0, this.imageWidth, this.imageHeight);

        // Smelt progress arrow — arrow outline at (80, 35), fill sprite at (176, 20), 24x17 px
        if (this.menu.isSmeltingActive()) {
            int progress = this.menu.getSmeltProgress();
            int total = this.menu.getSmeltTotal();
            int arrowWidth = total > 0 ? progress * 24 / total : 0;
            graphics.blit(TEXTURE, this.leftPos + 80, this.topPos + 35, 176, 20, arrowWidth + 1, 17);
        }

        // Smelting indicator — fire cart icon (left sprite column: 176, 0, 18x20)
        if (this.menu.isSmeltingActive()) {
            graphics.blit(TEXTURE, this.leftPos + 55, this.topPos + 36, 176, 0, 18, 20);
        }

        // Push fuel / movement indicator — fast-forward cart icon (right sprite column: 194, 0, 18x20)
        int pushFuel = this.menu.getPushFuel();
        if (pushFuel > 0) {
            graphics.blit(TEXTURE, this.leftPos + 8, this.topPos + 29, 194, 0, 18, 20);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        this.renderTooltip(graphics, mouseX, mouseY);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(this.font, this.title, this.titleLabelX, this.titleLabelY, 4210752, false);
        graphics.drawString(this.font, this.playerInventoryTitle, this.inventoryLabelX, this.inventoryLabelY, 4210752, false);
    }
}
