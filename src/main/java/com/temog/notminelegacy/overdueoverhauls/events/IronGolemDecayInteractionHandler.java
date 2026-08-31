package com.temog.notminelegacy.overdueoverhauls.events;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.compat.SupplementariesCompat;
import com.temog.notminelegacy.overdueoverhauls.iron.IronGolemDecayAccess;
import com.temog.notminelegacy.overdueoverhauls.iron.IronGolemDecayConstants;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class IronGolemDecayInteractionHandler {
    private IronGolemDecayInteractionHandler() {
    }

    @SubscribeEvent
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (!(event.getTarget() instanceof IronGolem golem)) {
            return;
        }
        if (!(golem instanceof IronGolemDecayAccess decay)) {
            return;
        }

        Player player = event.getEntity();
        ItemStack stack = player.getItemInHand(event.getHand());
        Level level = event.getLevel();

        if (stack.is(Items.HONEYCOMB)) {
            if (decay.overdueoverhauls$isWaxed()) {
                return;
            }
            if (!level.isClientSide) {
                decay.overdueoverhauls$setWaxed(true);
                if (!player.getAbilities().instabuild) {
                    stack.shrink(1);
                }
                level.levelEvent(null, LevelEvent.PARTICLES_AND_SOUND_WAX_ON, golem.blockPosition(), 0);
            }
            finish(event, player, level);
            return;
        }

        if (SupplementariesCompat.isLoaded() && SupplementariesCompat.isSoap(stack)) {
            if (!decay.overdueoverhauls$isWaxed()) {
                return;
            }
            if (!level.isClientSide) {
                decay.overdueoverhauls$setWaxed(false);
                decay.overdueoverhauls$setDecayStage(decay.overdueoverhauls$getDecayStage() - 1);
                decay.overdueoverhauls$resetDecayProgress();
                int newStage = decay.overdueoverhauls$getDecayStage();
                decay.overdueoverhauls$setVineLevel(Math.min(decay.overdueoverhauls$getVineLevel(),
                        IronGolemDecayConstants.maxVineLevel(newStage)));
                if (!player.getAbilities().instabuild) {
                    stack.shrink(1);
                }
                playSoapWaxOffEffects(player, stack, level, golem);
            }
            finish(event, player, level);
            return;
        }

        if (stack.is(Items.SHEARS)) {
            int removedLevel = decay.overdueoverhauls$getVineLevel();
            if (removedLevel <= 0) {
                return;
            }
            if (!level.isClientSide) {
                decay.overdueoverhauls$setVineLevel(0);
                stack.hurtAndBreak(1, player, p -> p.broadcastBreakEvent(event.getHand()));
                dropVines(level, golem, Math.max(1, removedLevel));
                level.playSound(null, golem.blockPosition(), SoundEvents.SHEEP_SHEAR, SoundSource.PLAYERS,
                        1.0F, 0.8F + level.random.nextFloat() * 0.4F);
                spawnVineBreakParticles(level, golem);
            }
            finish(event, player, level);
        }
    }

    private static void finish(PlayerInteractEvent.EntityInteract event, Player player, Level level) {
        player.swing(event.getHand());
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide));
    }

    private static void playSoapWaxOffEffects(Player player, ItemStack stack, Level level, IronGolem golem) {
        BlockPos pos = golem.blockPosition();
        level.levelEvent(null, LevelEvent.PARTICLES_WAX_OFF, pos, 0);

        SoundEvent sound = SupplementariesCompat.getSoapWashSound().orElse(SoundEvents.GENERIC_SPLASH);
        level.playSound(null, pos, sound, SoundSource.PLAYERS, 1.0F, 0.9F + level.random.nextFloat() * 0.3F);

        if (level instanceof ServerLevel serverLevel) {
            ParticleOptions particle = SupplementariesCompat.getSudsParticle().orElse(ParticleTypes.SPLASH);
            double x = golem.getX();
            double y = golem.getY() + golem.getBbHeight() * 0.5D;
            double z = golem.getZ();
            double halfW = golem.getBbWidth() * 0.5D;
            double halfH = golem.getBbHeight() * 0.5D;
            for (int i = 0; i < 12; i++) {
                serverLevel.sendParticles(particle,
                        x + (level.random.nextDouble() - 0.5D) * halfW * 2.0D,
                        y + (level.random.nextDouble() - 0.5D) * halfH * 2.0D,
                        z + (level.random.nextDouble() - 0.5D) * halfW * 2.0D,
                        1, 0.0D, 0.02D, 0.0D, 0.01D);
            }
        }
    }

    private static void dropVines(Level level, IronGolem golem, int count) {
        ItemStack drop = new ItemStack(Items.VINE, count);
        ItemEntity entity = new ItemEntity(level,
                golem.getX(),
                golem.getY() + golem.getBbHeight() * 0.5D,
                golem.getZ(),
                drop);
        entity.setDefaultPickUpDelay();
        level.addFreshEntity(entity);
    }

    private static void spawnVineBreakParticles(Level level, IronGolem golem) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }

        ParticleOptions particle = new BlockParticleOption(ParticleTypes.BLOCK, Blocks.VINE.defaultBlockState());
        double x = golem.getX();
        double y = golem.getY() + golem.getBbHeight() * 0.5D;
        double z = golem.getZ();
        double halfW = golem.getBbWidth() * 0.55D;
        double halfH = golem.getBbHeight() * 0.45D;
        serverLevel.sendParticles(particle, x, y, z, 28, halfW, halfH, halfW, 0.04D);
    }
}
