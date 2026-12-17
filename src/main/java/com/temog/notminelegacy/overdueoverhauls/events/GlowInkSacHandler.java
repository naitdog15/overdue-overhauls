package com.temog.notminelegacy.overdueoverhauls.events;

import java.util.List;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.SheepGlowData;
import com.temog.notminelegacy.overdueoverhauls.compat.SupplementariesCompat;

import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

/**
 * Handles right-click interactions with glow ink sacs on various targets.
 *
 * <h3>Glow Banners</h3>
 * Right-clicking a banner (block) with a glow ink sac makes ALL its pattern layers
 * glow (emissive / fullbright rendering). Stores a {@code "Glowing": true} boolean
 * on the block entity's ForgeData. A second right-click removes the glow.
 *
 * <h3>Glow Decorated Pots</h3>
 * Right-clicking a decorated pot with a glow ink sac makes the sherd designs glow.
 * Only works on pots that have at least one non-brick sherd.
 *
 * <h3>Glow Sheep</h3>
 * Right-clicking an unsheared sheep with a glow ink sac makes its wool glow.
 * Only works on sheep that still have wool. A second right-click removes the glow.
 *
 * <h3>Glow Armor Trims</h3>
 * Combine trimmed armor + glow ink sac in a <em>smithing table</em> (template slot empty,
 * armor in base slot, glow ink sac in addition slot). This permanently toggles
 * {@code "GlowingTrim": true} on the armor item.
 * See {@link com.temog.notminelegacy.overdueoverhauls.recipe.GlowTrimSmithingRecipe}.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class GlowInkSacHandler {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** NBT tag stored on block entities (banner, pot) and entities (sheep) for glowing */
    public static final String TAG_GLOWING = "Glowing";

    /** NBT tag stored on armor ItemStack for glowing trims (applied via smithing table) */
    public static final String TAG_GLOWING_TRIM = "GlowingTrim";

    private GlowInkSacHandler() {}

    // ── Block interactions (banner, decorated pot) ──────────────────────

    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        Level level = event.getLevel();
        BlockPos pos = event.getPos();
        Player player = event.getEntity();
        ItemStack heldStack = event.getItemStack();

        if (!heldStack.is(Items.GLOW_INK_SAC)) return;
        if (!player.mayBuild()) return;

        BlockEntity be = level.getBlockEntity(pos);

        if (be instanceof BannerBlockEntity banner) {
            handleBanner(banner, player, heldStack, level, pos, event);
        } else if (be instanceof DecoratedPotBlockEntity pot) {
            handleDecoratedPot(pot, player, heldStack, level, pos, event);
        }
    }

    private static void handleBanner(BannerBlockEntity banner, Player player, ItemStack heldStack,
            Level level, BlockPos pos, PlayerInteractEvent.RightClickBlock event) {
        // Check that the banner actually has patterns
        if (banner.getPatterns().size() <= 1) return; // size 1 = just the base color, no applied patterns

        if (!level.isClientSide) {
            CompoundTag data = banner.getPersistentData();
            boolean currentlyGlowing = data.getBoolean(TAG_GLOWING);

            if (currentlyGlowing) {
                // When Supplementaries is loaded, glow can only be removed with soap
                if (SupplementariesCompat.isLoaded()) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.PASS);
                    return;
                }
                data.remove(TAG_GLOWING);
                level.playSound(null, pos, SoundEvents.INK_SAC_USE, SoundSource.BLOCKS, 1.0f, 0.8f);
            } else {
                data.putBoolean(TAG_GLOWING, true);
                if (!player.getAbilities().instabuild) {
                    heldStack.shrink(1);
                }
                level.playSound(null, pos, SoundEvents.GLOW_INK_SAC_USE, SoundSource.BLOCKS, 1.0f, 1.0f);
            }

            banner.setChanged();
            level.sendBlockUpdated(pos, banner.getBlockState(), banner.getBlockState(), 3);
        }

        player.swing(event.getHand());
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide));
    }

    private static void handleDecoratedPot(DecoratedPotBlockEntity pot, Player player, ItemStack heldStack,
            Level level, BlockPos pos, PlayerInteractEvent.RightClickBlock event) {
        // Only glow pots that have at least one non-brick sherd decoration
        DecoratedPotBlockEntity.Decorations decos = pot.getDecorations();
        if (decos.equals(DecoratedPotBlockEntity.Decorations.EMPTY)) return;

        if (!level.isClientSide) {
            CompoundTag data = pot.getPersistentData();
            boolean currentlyGlowing = data.getBoolean(TAG_GLOWING);

            if (currentlyGlowing) {
                // When Supplementaries is loaded, glow can only be removed with soap
                if (SupplementariesCompat.isLoaded()) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.PASS);
                    return;
                }
                data.remove(TAG_GLOWING);
                level.playSound(null, pos, SoundEvents.INK_SAC_USE, SoundSource.BLOCKS, 1.0f, 0.8f);
            } else {
                data.putBoolean(TAG_GLOWING, true);
                if (!player.getAbilities().instabuild) {
                    heldStack.shrink(1);
                }
                level.playSound(null, pos, SoundEvents.GLOW_INK_SAC_USE, SoundSource.BLOCKS, 1.0f, 1.0f);
            }

            pot.setChanged();
            level.sendBlockUpdated(pos, pot.getBlockState(), pot.getBlockState(), 3);
        }

        player.swing(event.getHand());
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide));
    }

    // ── Entity interaction (sheep) ─────────────────────────────────────

    @SubscribeEvent
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (!(event.getTarget() instanceof Sheep sheep)) return;

        Player player = event.getEntity();
        ItemStack heldStack = player.getItemInHand(event.getHand());
        if (!heldStack.is(Items.GLOW_INK_SAC)) return;

        // Only works on sheep that still have wool
        if (sheep.isSheared()) return;

        Level level = event.getLevel();

        if (!level.isClientSide) {
            // Use SynchedEntityData (auto-syncs to client) instead of
            // getPersistentData() which is server-only.
            boolean currentlyGlowing = sheep.getEntityData().get(SheepGlowData.GLOWING);

            if (currentlyGlowing) {
                // When Supplementaries is loaded, glow can only be removed with soap
                if (SupplementariesCompat.isLoaded()) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.PASS);
                    return;
                }
                sheep.getEntityData().set(SheepGlowData.GLOWING, false);
                level.playSound(null, sheep.blockPosition(), SoundEvents.INK_SAC_USE,
                        SoundSource.NEUTRAL, 1.0f, 0.8f);
            } else {
                sheep.getEntityData().set(SheepGlowData.GLOWING, true);
                if (!player.getAbilities().instabuild) {
                    heldStack.shrink(1);
                }
                level.playSound(null, sheep.blockPosition(), SoundEvents.GLOW_INK_SAC_USE,
                        SoundSource.NEUTRAL, 1.0f, 1.0f);
            }
        }

        player.swing(event.getHand());
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide));
    }

    // ── Tooltip (armor trim glow indicator) ────────────────────────────

    /** Translation key used by ArmorTrim for the "Upgrade" section title. */
    private static final String UPGRADE_TITLE_KEY =
            Util.makeDescriptionId("item", ResourceLocation.tryParse("smithing_template.upgrade"));

    /**
     * Appends a " Glowing Finish" line (aqua) after the trim's material line
     * in the tooltip when armor has the GlowingTrim NBT tag.
     */
    @SubscribeEvent
    public static void onItemTooltip(ItemTooltipEvent event) {
        ItemStack stack = event.getItemStack();
        if (!stack.hasTag() || !stack.getTag().getBoolean(TAG_GLOWING_TRIM)) return;

        List<Component> tooltip = event.getToolTip();
        // Resolve the "Upgrade" title text for comparison
        String upgradeTitle = Component.translatable(UPGRADE_TITLE_KEY).getString();

        for (int i = 0; i < tooltip.size(); i++) {
            if (tooltip.get(i).getString().equals(upgradeTitle)) {
                // Insert after the 3 ArmorTrim lines: title + pattern + material
                int insertIndex = Math.min(i + 3, tooltip.size());
                tooltip.add(insertIndex,
                        CommonComponents.space().append(
                                Component.translatable("tooltip.overdueoverhauls.glow_trim")
                                        .withStyle(s -> s.withColor(TextColor.fromRgb(0x48D0B0)))));
                break;
            }
        }
    }
}
