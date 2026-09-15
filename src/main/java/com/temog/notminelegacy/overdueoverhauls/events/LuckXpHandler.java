package com.temog.notminelegacy.overdueoverhauls.events;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.config.LuckXpConfig;
import com.temog.notminelegacy.overdueoverhauls.xp.LuckXpModifier;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.event.entity.living.LivingExperienceDropEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import org.slf4j.Logger;

@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class LuckXpHandler {
    private static final Logger LOGGER = LogUtils.getLogger();

    private LuckXpHandler() {
    }

    @SubscribeEvent
    public static void onLivingExperienceDrop(LivingExperienceDropEvent event) {
        if (!LuckXpConfig.enabled()) return;
        if (!LuckXpConfig.affectMobKills()) return;

        Player player = event.getAttackingPlayer();
        if (player == null || player.isCreative()) return;
        if (player.level().isClientSide()) return;

        int original = event.getDroppedExperience();
        if (original <= 0) return;

        int net = LuckXpModifier.netLevel(player);
        if (net == 0) return;

        int modified = LuckXpModifier.applyStatic(original, net);
        if (modified != original) {
            event.setDroppedExperience(modified);
        }
    }

    @SubscribeEvent
    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        if (!LuckXpConfig.enabled()) return;
        if (!LuckXpConfig.affectBlockBreaks()) return;
        if (event.isCanceled()) return;

        Player player = event.getPlayer();
        if (player == null || player.isCreative()) return;

        LevelAccessor level = event.getLevel();
        if (level.isClientSide()) return;

        int original = event.getExpToDrop();
        if (original <= 0) return;

        int net = LuckXpModifier.netLevel(player);
        if (net == 0) return;

        ItemStack tool = player.getMainHandItem();
        int fortune = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.BLOCK_FORTUNE, tool);
        int silk = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.SILK_TOUCH, tool);

        BlockState state = event.getState();
        BlockPos pos = event.getPos();
        RandomSource rand = level.getRandom();

        int modified;
        try {
            modified = LuckXpModifier.applyFlexResampled(original, net,
                    () -> state.getExpDrop(level, rand, pos, fortune, silk), rand);
        } catch (Exception e) {
            LOGGER.debug("[OverdueOverhauls] getExpDrop resample failed for {}, falling back to static luck path: {}",
                    state.getBlock(), e.getMessage());
            modified = LuckXpModifier.applyStatic(original, net);
        }

        if (modified != original) {
            event.setExpToDrop(modified);
        }
    }
}
