package com.temog.notminelegacy.overdueoverhauls.events;

import java.util.List;

import com.temog.notminelegacy.overdueoverhauls.EchoTrimData;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.Util;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Appends echo-trim tooltip lines to armor items:
 * <ul>
 *   <li>"Echoing" (dark cyan) when the armor has the Echoing tag</li>
 *   <li>"Echoing Coat" (bright cyan) when also GlowingTrim is present</li>
 * </ul>
 * Inserted right after the existing trim/glow tooltip section.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class EchoTrimTooltipHandler {

    private EchoTrimTooltipHandler() {}

    /** Translation key used by ArmorTrim for the "Upgrade" section title. */
    private static final String UPGRADE_TITLE_KEY =
            Util.makeDescriptionId("item", ResourceLocation.tryParse("smithing_template.upgrade"));

    /** Dark teal colour for "Echoing". */
    private static final int COLOR_ECHOING = 0x1A9C9C;
    /** Brighter teal for "Echoing Coat". */
    private static final int COLOR_ECHOING_GLOWING = 0x2EEEDD;

    @SubscribeEvent
    public static void onItemTooltip(ItemTooltipEvent event) {
        ItemStack stack = event.getItemStack();
        EchoTrimData.EchoTier tier = EchoTrimData.getTier(stack);
        if (tier == EchoTrimData.EchoTier.NONE) return;

        List<Component> tooltip = event.getToolTip();
        String upgradeTitle = Component.translatable(UPGRADE_TITLE_KEY).getString();

        for (int i = 0; i < tooltip.size(); i++) {
            if (tooltip.get(i).getString().equals(upgradeTitle)) {
                // Insert after the trim lines (title + pattern + material = 3)
                // plus the existing " Glowing Coat" line if present (+1)
                int offset = 3;
                if (tier == EchoTrimData.EchoTier.ECHOING_GLOWING) {
                    offset = 4; // account for " Glowing Coat" inserted by GlowInkSacHandler
                }
                int insertIndex = Math.min(i + offset, tooltip.size());

                String key = tier == EchoTrimData.EchoTier.ECHOING_GLOWING
                        ? "tooltip.overdueoverhauls.echo_trim_glowing"
                        : "tooltip.overdueoverhauls.echo_trim";
                int color = tier == EchoTrimData.EchoTier.ECHOING_GLOWING
                        ? COLOR_ECHOING_GLOWING
                        : COLOR_ECHOING;

                tooltip.add(insertIndex,
                        CommonComponents.space().append(
                                Component.translatable(key)
                                        .withStyle(s -> s.withColor(TextColor.fromRgb(color)))));
                break;
            }
        }
    }
}
