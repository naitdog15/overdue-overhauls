package com.temog.notminelegacy.overdueoverhauls.events;

import java.util.Optional;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.SheepGlowData;
import com.temog.notminelegacy.overdueoverhauls.compat.SupplementariesCompat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * When the Supplementaries mod is present, glow effects applied by Glow Ink
 * Sac can only be removed with Supplementaries' soap item — not by a second
 * right-click with GIS.
 * <p>
 * Replicates the "feel" of using soap: plays the soap wash sound, spawns
 * bubble particles, and consumes the soap item in survival.
 * <p>
 * This handler is always registered on the event bus but silently does
 * nothing if Supplementaries is absent.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class SoapGlowRemovalHandler {

    private static final Logger LOGGER = LogUtils.getLogger();

    private SoapGlowRemovalHandler() {}

    // ── Block interactions (banner, decorated pot) ──────────────────────

    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!SupplementariesCompat.isLoaded()) return;

        ItemStack heldStack = event.getItemStack();
        if (!SupplementariesCompat.isSoap(heldStack)) return;

        Level level = event.getLevel();
        BlockPos pos = event.getPos();
        Player player = event.getEntity();
        BlockEntity be = level.getBlockEntity(pos);

        if (be instanceof BannerBlockEntity banner) {
            handleBannerSoap(banner, player, heldStack, level, pos, event);
        } else if (be instanceof DecoratedPotBlockEntity pot) {
            handlePotSoap(pot, player, heldStack, level, pos, event);
        }
    }

    private static void handleBannerSoap(BannerBlockEntity banner, Player player, ItemStack heldStack,
            Level level, BlockPos pos, PlayerInteractEvent.RightClickBlock event) {
        CompoundTag data = banner.getPersistentData();
        if (!data.getBoolean(GlowInkSacHandler.TAG_GLOWING)) return;

        if (!level.isClientSide) {
            data.remove(GlowInkSacHandler.TAG_GLOWING);
            consumeSoapAndPlayEffects(player, heldStack, level, pos);
            banner.setChanged();
            level.sendBlockUpdated(pos, banner.getBlockState(), banner.getBlockState(), 3);
        }

        player.swing(event.getHand());
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide));
    }

    private static void handlePotSoap(DecoratedPotBlockEntity pot, Player player, ItemStack heldStack,
            Level level, BlockPos pos, PlayerInteractEvent.RightClickBlock event) {
        CompoundTag data = pot.getPersistentData();
        if (!data.getBoolean(GlowInkSacHandler.TAG_GLOWING)) return;

        if (!level.isClientSide) {
            data.remove(GlowInkSacHandler.TAG_GLOWING);
            consumeSoapAndPlayEffects(player, heldStack, level, pos);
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
        if (!SupplementariesCompat.isLoaded()) return;
        if (!(event.getTarget() instanceof Sheep sheep)) return;

        Player player = event.getEntity();
        ItemStack heldStack = player.getItemInHand(event.getHand());
        if (!SupplementariesCompat.isSoap(heldStack)) return;

        // Only applies if the sheep is currently glowing
        boolean currentlyGlowing = sheep.getEntityData().get(SheepGlowData.GLOWING);
        if (!currentlyGlowing) return;

        Level level = event.getLevel();

        if (!level.isClientSide) {
            sheep.getEntityData().set(SheepGlowData.GLOWING, false);
            consumeSoapAndPlayEffects(player, heldStack, level, sheep.blockPosition());

            // Spawn suds particles around the sheep (matching Supplementaries BUBBLE_CLEAN_ENTITY)
            if (level instanceof ServerLevel serverLevel) {
                ParticleOptions particle = SupplementariesCompat.getSudsParticle()
                        .orElse(ParticleTypes.SPLASH);
                double x = sheep.getX();
                double y = sheep.getY() + sheep.getBbHeight() * 0.5;
                double z = sheep.getZ();
                double halfW = sheep.getBbWidth() * 0.5;
                double halfH = sheep.getBbHeight() * 0.5;
                for (int i = 0; i < 12; i++) {
                    serverLevel.sendParticles(particle,
                            x + (level.random.nextDouble() - 0.5) * halfW * 2,
                            y + (level.random.nextDouble() - 0.5) * halfH * 2,
                            z + (level.random.nextDouble() - 0.5) * halfW * 2,
                            1, 0, 0.02, 0, 0.01);
                }
            }
        }

        player.swing(event.getHand());
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide));
    }

    // ── Shared effects ─────────────────────────────────────────────────

    /**
     * Consumes one soap item (in survival), plays the soap wash sound, and
     * spawns Supplementaries suds particles at the target position.
     */
    private static void consumeSoapAndPlayEffects(Player player, ItemStack soapStack,
            Level level, BlockPos pos) {
        // Consume soap
        if (!player.getAbilities().instabuild) {
            soapStack.shrink(1);
        }

        // Play soap wash sound — fall back to splash if registry lookup failed
        SoundEvent sound = SupplementariesCompat.getSoapWashSound()
                .orElse(SoundEvents.GENERIC_SPLASH);
        float pitch = 0.9f + (level.random.nextFloat() * 0.3f); // matches Supplementaries
        level.playSound(null, pos, sound, SoundSource.PLAYERS, 1.0f, pitch);

        // Spawn Supplementaries suds particles on block faces (fall back to splash)
        if (level instanceof ServerLevel serverLevel) {
            ParticleOptions particle = SupplementariesCompat.getSudsParticle()
                    .orElse(ParticleTypes.SPLASH);
            double cx = pos.getX() + 0.5;
            double cy = pos.getY() + 0.5;
            double cz = pos.getZ() + 0.5;
            // Spawn 10 suds particles spread around the block, matching
            // Supplementaries' BUBBLE_CLEAN pattern (2-4 per face, ~10 total)
            serverLevel.sendParticles(particle, cx, cy, cz,
                    10, 0.35, 0.35, 0.35, 0.01);
        }
    }
}
