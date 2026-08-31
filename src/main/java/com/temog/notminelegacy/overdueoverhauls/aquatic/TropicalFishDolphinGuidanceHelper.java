package com.temog.notminelegacy.overdueoverhauls.aquatic;

import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.compat.ModCompat;
import com.temog.notminelegacy.compat.SeaDwellersGuidanceBridge;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.animal.Dolphin;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

public final class TropicalFishDolphinGuidanceHelper {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Predicate<Holder<Biome>> WARM_OCEAN = holder -> holder.is(Biomes.WARM_OCEAN);
    private static final int BIOME_SEARCH_VERTICAL_STEP = 32;
    private static final int DOLPHINS_GRACE_DURATION_TICKS = 1200;

    private static final double ORBIT_RADIUS = 5.0;
    private static final int ORBIT_PERIOD_TICKS = 100;
    private static final int ORBIT_DURATION_TICKS = 600;
    private static final int ORBIT_SWITCH_INTERVAL_TICKS = 150;
    private static final int ORBIT_SCAN_RADIUS = 24;

    private TropicalFishDolphinGuidanceHelper() {
    }

    public static void handleTropicalFishFeed(Dolphin dolphin, Player player, DolphinGuidanceAccess access) {
        if (!(dolphin.level() instanceof ServerLevel serverLevel)) {
            return;
        }

        clearGuidanceState(dolphin, access, false);
        spawnFeedSuccessParticles(serverLevel, dolphin);

        BlockPos searchOrigin = player.blockPosition();
        if (tryAssignSeaVillageTarget(serverLevel, dolphin, access, player, searchOrigin)) {
            return;
        }

        if (TropicalFishDolphinGuidanceConfig.REEF_FALLBACK_ENABLED.get()) {
            BlockPos reefTarget = findNearestValidatedReef(serverLevel, searchOrigin);
            if (reefTarget != null) {
                assignTarget(dolphin, access, player, reefTarget, DolphinGuidanceTargetType.REEF);
                LOGGER.info("[OverdueOverhauls] Tropical Fish guidance selected coral reef target {} for dolphin {}", reefTarget, dolphin.getUUID());
                playReefLockEffects(serverLevel, dolphin);
                return;
            }
        }

        LOGGER.info("[OverdueOverhauls] Tropical Fish feed found no Sea Village or coral reef target for dolphin at {} — granting Dolphin's Grace to player", dolphin.blockPosition());
        grantDolphinsGraceReward(serverLevel, dolphin, player);
    }

    public static boolean shouldContinueGuidance(Dolphin dolphin, DolphinGuidanceAccess access, boolean stuck) {
        if (!access.oo$hasGuidanceTarget() || !dolphin.gotFish()) {
            return false;
        }
        if (!(dolphin.level() instanceof ServerLevel serverLevel)) {
            return false;
        }

        Player guidedPlayer = resolveGuidedPlayer(serverLevel, access);
        if (guidedPlayer == null || isPlayerDisengaged(dolphin, guidedPlayer)) {
            return false;
        }

        if (stuck || dolphin.getAirSupply() < 100) {
            return false;
        }
        if (access.oo$getGuidanceTicksRemaining() <= 0) {
            return false;
        }

        BlockPos targetPos = dolphin.getTreasurePos();
        if (access.oo$getGuidanceTargetType() == DolphinGuidanceTargetType.SEA_VILLAGE) {
            targetPos = refreshSeaVillageTarget(serverLevel, dolphin, access);
            if (targetPos == null) {
                return false;
            }
            // When arriving at a Sea Village target, scan for nearby Mermorphs to orbit.
            if (isWithinArrivalThreshold(dolphin, targetPos)) {
                LivingEntity nearbyMermorph = SeaDwellersGuidanceBridge.findNearestEntityFallbackTarget(
                        serverLevel, dolphin.blockPosition(), ORBIT_SCAN_RADIUS);
                if (nearbyMermorph != null) {
                    access.oo$setGuidanceTargetEntityUuid(nearbyMermorph.getUUID());
                    access.oo$setGuidanceTargetType(DolphinGuidanceTargetType.SEA_DWELLERS_ORBIT);
                    access.oo$setGuidanceTicksRemaining(ORBIT_DURATION_TICKS);
                    LOGGER.debug("[OverdueOverhauls] Dolphin {} arrived at target, transitioning to village orbit", dolphin.getUUID());
                    return true;
                }
                return false;
            }
        }

        if (access.oo$getGuidanceTargetType() == DolphinGuidanceTargetType.SEA_DWELLERS_ORBIT) {
            if (access.oo$getGuidanceTicksRemaining() <= 0) {
                return false;
            }
            return resolveOrbitTarget(serverLevel, dolphin, access) != null;
        }

        return !isWithinArrivalThreshold(dolphin, targetPos);
    }

    public static void tickGuidance(Dolphin dolphin, DolphinGuidanceAccess access) {
        if (!(dolphin.level() instanceof ServerLevel serverLevel) || !access.oo$hasGuidanceTarget()) {
            return;
        }

        if (access.oo$getGuidanceTargetType() == DolphinGuidanceTargetType.SEA_VILLAGE) {
            refreshSeaVillageTarget(serverLevel, dolphin, access);
        } else if (access.oo$getGuidanceTargetType() == DolphinGuidanceTargetType.SEA_DWELLERS_ORBIT) {
            tickOrbitNavigation(serverLevel, dolphin, access);
        }

        access.oo$setGuidanceTicksRemaining(Math.max(0, access.oo$getGuidanceTicksRemaining() - 1));

        int particleCadence = Math.max(1, TropicalFishDolphinGuidanceConfig.PARTICLE_CADENCE_TICKS.get());
        if (dolphin.tickCount % particleCadence == 0) {
            spawnActiveGuidanceParticles(serverLevel, dolphin, access.oo$getGuidanceTargetType());
        }

        int soundCadence = Math.max(1, TropicalFishDolphinGuidanceConfig.SOUND_CADENCE_TICKS.get());
        if (dolphin.tickCount % soundCadence == 0) {
            float pitch = 0.95F + serverLevel.random.nextFloat() * 0.15F;
            dolphin.playSound(SoundEvents.DOLPHIN_SWIM, 0.35F, pitch);
        }

        if (access.oo$getGuidanceTargetType() == DolphinGuidanceTargetType.SEA_DWELLERS_ORBIT
                && serverLevel.random.nextInt(80) == 0) {
            serverLevel.broadcastEntityEvent(dolphin, (byte) 38);
        }
    }

    public static boolean handleGoalStop(Dolphin dolphin, DolphinGuidanceAccess access, boolean stuck) {
        if (!(dolphin.level() instanceof ServerLevel serverLevel) || !access.oo$hasGuidanceTarget()) {
            clearGuidanceState(dolphin, access, false);
            return false;
        }

        DolphinGuidanceTargetType targetType = access.oo$getGuidanceTargetType();
        Player guidedPlayer = resolveGuidedPlayer(serverLevel, access);
        boolean timedOut = access.oo$getGuidanceTicksRemaining() <= 0;
        boolean playerDisengaged = guidedPlayer == null || isPlayerDisengaged(dolphin, guidedPlayer);
        BlockPos targetPos = dolphin.getTreasurePos();
        boolean invalidModdedTarget = false;
        if (targetType == DolphinGuidanceTargetType.SEA_VILLAGE
                || targetType == DolphinGuidanceTargetType.SEA_DWELLERS_ORBIT) {
            targetPos = refreshSeaVillageTarget(serverLevel, dolphin, access);
            if (targetPos == null) {
                // For orbit, try finding another Mermorph before declaring the route invalid.
                Entity alternate = resolveOrbitTarget(serverLevel, dolphin, access);
                if (alternate != null) {
                    targetPos = alternate.blockPosition();
                } else {
                    invalidModdedTarget = true;
                }
            }
        }
        boolean reachedTarget = !invalidModdedTarget && isWithinArrivalThreshold(dolphin, targetPos);

        if (reachedTarget) {
            // At Sea Village arrival, scan for nearby Mermorphs and orbit.
            if (targetType == DolphinGuidanceTargetType.SEA_VILLAGE) {
                LivingEntity nearbyMermorph = SeaDwellersGuidanceBridge.findNearestEntityFallbackTarget(
                        serverLevel, dolphin.blockPosition(), ORBIT_SCAN_RADIUS);
                if (nearbyMermorph != null) {
                    access.oo$setGuidanceTargetEntityUuid(nearbyMermorph.getUUID());
                    access.oo$setGuidanceTargetType(DolphinGuidanceTargetType.SEA_DWELLERS_ORBIT);
                    access.oo$setGuidanceTicksRemaining(ORBIT_DURATION_TICKS);
                    return true;
                }
            }
            clearGuidanceState(dolphin, access, true);
            return false;
        }

        if (timedOut || playerDisengaged) {
            clearGuidanceState(dolphin, access, true);
            return false;
        }

        if (invalidModdedTarget) {
            clearGuidanceState(dolphin, access, true);
            return false;
        }

        if (stuck) {
            clearGuidanceState(dolphin, access, true);
            return false;
        }

        if (dolphin.getAirSupply() < 100) {
            return true;
        }

        clearGuidanceState(dolphin, access, true);
        return false;
    }

    public static void clearGuidanceState(Dolphin dolphin, DolphinGuidanceAccess access, boolean clearGotFish) {
        access.oo$setGuidanceTargetType(DolphinGuidanceTargetType.NONE);
        access.oo$setGuidedPlayerUuid(null);
        access.oo$setGuidanceTargetEntityUuid(null);
        access.oo$setGuidanceTicksRemaining(0);
        dolphin.setTreasurePos(BlockPos.ZERO);
        if (clearGotFish) {
            dolphin.setGotFish(false);
        }
    }

    public static void spawnFeedSuccessParticles(ServerLevel serverLevel, Dolphin dolphin) {
        serverLevel.broadcastEntityEvent(dolphin, (byte) 38);
        serverLevel.sendParticles(ParticleTypes.DOLPHIN, dolphin.getX(), dolphin.getY() + 0.4D, dolphin.getZ(), 6, 0.35D, 0.2D, 0.35D, 0.01D);
        serverLevel.sendParticles(ParticleTypes.BUBBLE_POP, dolphin.getX(), dolphin.getY() + 0.2D, dolphin.getZ(), 3, 0.25D, 0.15D, 0.25D, 0.01D);
    }

    private static void assignTarget(
            Dolphin dolphin,
            DolphinGuidanceAccess access,
            @Nullable Player player,
            BlockPos targetPos,
            DolphinGuidanceTargetType targetType) {
        access.oo$setGuidanceTargetType(targetType);
        access.oo$setGuidedPlayerUuid(player != null ? player.getUUID() : null);
        access.oo$setGuidanceTargetEntityUuid(null);
        access.oo$setGuidanceTicksRemaining(TropicalFishDolphinGuidanceConfig.GUIDANCE_TIMEOUT_TICKS.get());
        dolphin.setTreasurePos(targetPos);
        dolphin.setGotFish(true);
        dolphin.getNavigation().stop();
    }

    private static void assignEntityTarget(
            Dolphin dolphin,
            DolphinGuidanceAccess access,
            @Nullable Player player,
            Entity targetEntity) {
        assignTarget(dolphin, access, player, targetEntity.blockPosition(), DolphinGuidanceTargetType.SEA_VILLAGE);
        access.oo$setGuidanceTargetEntityUuid(targetEntity.getUUID());
    }

    private static boolean tryAssignSeaVillageTarget(
            ServerLevel serverLevel,
            Dolphin dolphin,
            DolphinGuidanceAccess access,
            @Nullable Player player,
            BlockPos searchOrigin) {
        if (canUseSeaVillageGuidance()) {
            int nearbyEntitySearchRadius = TropicalFishDolphinGuidanceConfig.REEF_SEARCH_RADIUS.get();
            int seaVillageSearchRadius = TropicalFishDolphinGuidanceConfig.SEA_VILLAGE_SEARCH_RADIUS.get();

            // Prefer already-loaded Mermorph entities for immediate arrival + orbit behavior.
            LivingEntity moddedEntity = SeaDwellersGuidanceBridge.findNearestEntityFallbackTarget(
                serverLevel,
                searchOrigin,
                nearbyEntitySearchRadius);
            if (moddedEntity != null) {
                assignEntityTarget(dolphin, access, player, moddedEntity);
                LOGGER.info(
                        "[OverdueOverhauls] Tropical Fish guidance selected nearby Sea Village resident {} at {} for dolphin {}",
                        moddedEntity.getType(),
                        moddedEntity.blockPosition(),
                        dolphin.getUUID());
                playSeaVillageLockEffects(serverLevel, dolphin);
                return true;
            }

            // Structure lookup is the main path when Tidal Accord is initialized.
            BlockPos registryTarget = SeaDwellersGuidanceBridge.findNearestVillageViaRegistry(
                serverLevel,
                searchOrigin,
                Math.max(1, (seaVillageSearchRadius + 15) / 16));
            if (registryTarget != null) {
                assignTarget(dolphin, access, player, registryTarget, DolphinGuidanceTargetType.SEA_VILLAGE);
                LOGGER.info(
                        "[OverdueOverhauls] Tropical Fish guidance selected Sea Village {} for dolphin {}",
                        registryTarget,
                        dolphin.getUUID());
                playSeaVillageLockEffects(serverLevel, dolphin);
                return true;
            }

            // Loaded marker blocks are a last resort if the structure registry route is unavailable.
            BlockPos moddedTarget = SeaDwellersGuidanceBridge.findNearestStructureFallbackTarget(
                serverLevel,
                searchOrigin,
                seaVillageSearchRadius);
            if (moddedTarget != null) {
                assignTarget(dolphin, access, player, moddedTarget, DolphinGuidanceTargetType.SEA_VILLAGE);
                LOGGER.info(
                        "[OverdueOverhauls] Tropical Fish guidance selected Sea Village marker target {} for dolphin {}",
                        moddedTarget,
                        dolphin.getUUID());
                playSeaVillageLockEffects(serverLevel, dolphin);
                return true;
            }

            LOGGER.info("[OverdueOverhauls] Tidal Accord was ready but no Sea Village target was resolved near {}", searchOrigin);
        }

        return false;
    }

    private static boolean canUseSeaVillageGuidance() {
        return TropicalFishDolphinGuidanceConfig.SEA_VILLAGE_GUIDANCE_ENABLED.get()
                && ModCompat.isNmlLoaded()
                && ModCompat.isTidalAccordLoaded()
                && ModCompat.isSeaDwellersLoaded()
                && SeaDwellersGuidanceBridge.isProviderRegistered()
                && SeaDwellersGuidanceBridge.hasFallbackTargets();
    }

    private static void grantDolphinsGraceReward(ServerLevel serverLevel, Dolphin dolphin, Player player) {
        player.addEffect(new MobEffectInstance(MobEffects.DOLPHINS_GRACE, DOLPHINS_GRACE_DURATION_TICKS, 0, false, true, true));
        dolphin.playSound(SoundEvents.DOLPHIN_PLAY, 1.0F, 1.2F);
        serverLevel.sendParticles(ParticleTypes.DOLPHIN, dolphin.getX(), dolphin.getY() + 0.4D, dolphin.getZ(), 12, 0.5D, 0.3D, 0.5D, 0.02D);
        serverLevel.sendParticles(ParticleTypes.HEART, dolphin.getX(), dolphin.getY() + 0.8D, dolphin.getZ(), 3, 0.3D, 0.2D, 0.3D, 0.0D);
    }

    @Nullable
    private static BlockPos findNearestValidatedReef(ServerLevel serverLevel, BlockPos origin) {
        int searchRadius = TropicalFishDolphinGuidanceConfig.REEF_SEARCH_RADIUS.get();
        int sampleStep = Math.max(1, TropicalFishDolphinGuidanceConfig.REEF_VALIDATION_SAMPLE_STEP.get());

        Pair<BlockPos, Holder<Biome>> hintedWarmOcean = serverLevel.findClosestBiome3d(
                WARM_OCEAN,
                origin,
                searchRadius,
                Math.max(8, sampleStep * 2),
                BIOME_SEARCH_VERTICAL_STEP);
        if (hintedWarmOcean != null) {
            BlockPos hintedReef = validateReefCandidate(serverLevel, hintedWarmOcean.getFirst());
            if (hintedReef != null) {
                return hintedReef;
            }
        }

        int ringStep = Math.max(8, sampleStep * 2);
        for (int ringRadius = ringStep; ringRadius <= searchRadius; ringRadius += ringStep) {
            BlockPos reefTarget = findValidatedReefOnRing(serverLevel, origin, ringRadius, ringStep);
            if (reefTarget != null) {
                return reefTarget;
            }
        }

        return null;
    }

    @Nullable
    private static BlockPos findValidatedReefOnRing(ServerLevel serverLevel, BlockPos origin, int ringRadius, int ringStep) {
        LinkedHashSet<BlockPos> samples = new LinkedHashSet<>();
        for (int offset = -ringRadius; offset <= ringRadius; offset += ringStep) {
            samples.add(new BlockPos(origin.getX() + offset, origin.getY(), origin.getZ() - ringRadius));
            samples.add(new BlockPos(origin.getX() + offset, origin.getY(), origin.getZ() + ringRadius));
            samples.add(new BlockPos(origin.getX() - ringRadius, origin.getY(), origin.getZ() + offset));
            samples.add(new BlockPos(origin.getX() + ringRadius, origin.getY(), origin.getZ() + offset));
        }

        for (BlockPos sample : samples) {
            if (!serverLevel.getBiome(sample).is(Biomes.WARM_OCEAN)) {
                continue;
            }

            BlockPos reefTarget = validateReefCandidate(serverLevel, sample);
            if (reefTarget != null) {
                return reefTarget;
            }
        }

        return null;
    }

    @Nullable
    private static BlockPos validateReefCandidate(ServerLevel serverLevel, BlockPos sample) {
        int x = sample.getX();
        int z = sample.getZ();
        int floorY = serverLevel.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
        if (floorY <= serverLevel.getMinBuildHeight()) {
            return null;
        }

        BlockPos anchor = new BlockPos(x, floorY + 2, z);
        if (!serverLevel.getBiome(anchor).is(Biomes.WARM_OCEAN)) {
            return null;
        }

        int validationRadius = TropicalFishDolphinGuidanceConfig.REEF_VALIDATION_RADIUS.get();
        int sampleStep = Math.max(1, TropicalFishDolphinGuidanceConfig.REEF_VALIDATION_SAMPLE_STEP.get());
        int minCoralHits = TropicalFishDolphinGuidanceConfig.REEF_MIN_CORAL_HITS.get();
        int minWaterDepth = TropicalFishDolphinGuidanceConfig.REEF_MIN_WATER_DEPTH.get();
        int coralHits = 0;

        for (int dx = -validationRadius; dx <= validationRadius; dx += sampleStep) {
            for (int dz = -validationRadius; dz <= validationRadius; dz += sampleStep) {
                int sampleX = x + dx;
                int sampleZ = z + dz;
                int sampleFloorY = serverLevel.getHeight(Heightmap.Types.OCEAN_FLOOR, sampleX, sampleZ) - 1;
                if (sampleFloorY <= serverLevel.getMinBuildHeight()) {
                    continue;
                }

                BlockPos samplePos = new BlockPos(sampleX, sampleFloorY + 1, sampleZ);
                if (!serverLevel.getBiome(samplePos).is(Biomes.WARM_OCEAN)) {
                    continue;
                }

                if (!hasWaterColumn(serverLevel, sampleX, sampleFloorY + 1, sampleZ, minWaterDepth)) {
                    continue;
                }

                if (hasNearbyCoral(serverLevel, sampleX, sampleFloorY, sampleZ, minWaterDepth + 1)) {
                    ++coralHits;
                    if (coralHits >= minCoralHits) {
                        return anchor;
                    }
                }
            }
        }

        return null;
    }

    private static boolean hasWaterColumn(ServerLevel serverLevel, int x, int startY, int z, int minWaterDepth) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int offsetY = 0; offsetY < minWaterDepth; ++offsetY) {
            cursor.set(x, startY + offsetY, z);
            if (!serverLevel.getFluidState(cursor).is(FluidTags.WATER)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasNearbyCoral(ServerLevel serverLevel, int x, int floorY, int z, int height) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dx = -1; dx <= 1; ++dx) {
            for (int dz = -1; dz <= 1; ++dz) {
                for (int dy = -1; dy <= height; ++dy) {
                    cursor.set(x + dx, floorY + dy, z + dz);
                    if (isCoral(serverLevel.getBlockState(cursor))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isCoral(BlockState state) {
        return state.is(BlockTags.CORAL_BLOCKS)
                || state.is(BlockTags.CORAL_PLANTS)
                || state.is(BlockTags.CORALS)
                || state.is(BlockTags.WALL_CORALS);
    }

    @Nullable
    private static Player resolveGuidedPlayer(ServerLevel serverLevel, DolphinGuidanceAccess access) {
        UUID guidedPlayerUuid = access.oo$getGuidedPlayerUuid();
        if (guidedPlayerUuid == null) {
            return null;
        }

        Player player = serverLevel.getServer().getPlayerList().getPlayer(guidedPlayerUuid);
        if (player == null || player.level() != serverLevel || !player.isAlive() || player.isRemoved()) {
            return null;
        }
        return player;
    }

    @Nullable
    private static BlockPos refreshSeaVillageTarget(ServerLevel serverLevel, Dolphin dolphin, DolphinGuidanceAccess access) {
        UUID targetEntityUuid = access.oo$getGuidanceTargetEntityUuid();
        if (targetEntityUuid != null) {
            Entity targetEntity = resolveSeaVillageTargetEntity(serverLevel, access);
            if (targetEntity == null) {
                return null;
            }

            BlockPos targetPos = targetEntity.blockPosition();
            dolphin.setTreasurePos(targetPos);
            return targetPos;
        }

        BlockPos targetPos = dolphin.getTreasurePos();
        return SeaDwellersGuidanceBridge.isStructureTargetStillValid(serverLevel, targetPos) ? targetPos : null;
    }

    @Nullable
    private static Entity resolveSeaVillageTargetEntity(ServerLevel serverLevel, DolphinGuidanceAccess access) {
        UUID targetEntityUuid = access.oo$getGuidanceTargetEntityUuid();
        if (targetEntityUuid == null) {
            return null;
        }

        Entity targetEntity = serverLevel.getEntity(targetEntityUuid);
        if (targetEntity == null || targetEntity.level() != serverLevel || !SeaDwellersGuidanceBridge.isEntityFallbackTarget(targetEntity)) {
            return null;
        }

        return targetEntity;
    }

    @Nullable
    private static Entity resolveOrbitTarget(ServerLevel serverLevel, Dolphin dolphin, DolphinGuidanceAccess access) {
        Entity existing = resolveSeaVillageTargetEntity(serverLevel, access);
        if (existing != null) {
            return existing;
        }
        // Current orbit target was lost; reacquire the nearest Mermorph in range.
        LivingEntity nearest = SeaDwellersGuidanceBridge.findNearestEntityFallbackTarget(
                serverLevel, dolphin.blockPosition(), ORBIT_SCAN_RADIUS);
        if (nearest != null) {
            access.oo$setGuidanceTargetEntityUuid(nearest.getUUID());
        }
        return nearest;
    }

    private static void tickOrbitNavigation(ServerLevel serverLevel, Dolphin dolphin, DolphinGuidanceAccess access) {
        Entity orbitTarget = resolveOrbitTarget(serverLevel, dolphin, access);
        if (orbitTarget == null) {
            return;
        }

        // Switch to a different nearby Mermorph periodically for variety.
        if (dolphin.tickCount % ORBIT_SWITCH_INTERVAL_TICKS == 0) {
                LivingEntity alternate = SeaDwellersGuidanceBridge.findNearestEntityFallbackTarget(
                    serverLevel, dolphin.blockPosition(), ORBIT_SCAN_RADIUS);
            if (alternate != null && !alternate.getUUID().equals(access.oo$getGuidanceTargetEntityUuid())) {
                access.oo$setGuidanceTargetEntityUuid(alternate.getUUID());
                orbitTarget = alternate;
            }
        }

        if (isCloseToNextPos(dolphin) || dolphin.getNavigation().isDone()) {
            double angle = (dolphin.tickCount % ORBIT_PERIOD_TICKS) * (2.0 * Math.PI / ORBIT_PERIOD_TICKS);
            double waypointX = orbitTarget.getX() + ORBIT_RADIUS * Math.cos(angle);
            double waypointZ = orbitTarget.getZ() + ORBIT_RADIUS * Math.sin(angle);
            double waypointY = orbitTarget.getY();

            Vec3 idealPos = new Vec3(waypointX, waypointY, waypointZ);
            Vec3 waypoint = DefaultRandomPos.getPosTowards(dolphin, 8, 2, idealPos, Math.PI / 4.0);
            if (waypoint != null) {
                BlockPos wp = BlockPos.containing(waypoint);
                if (!serverLevel.getFluidState(wp).is(FluidTags.WATER)
                        || !serverLevel.getBlockState(wp).isPathfindable(serverLevel, wp, PathComputationType.WATER)) {
                    waypoint = DefaultRandomPos.getPosTowards(dolphin, 6, 3, idealPos, Math.PI / 2.0);
                }
            }
            if (waypoint == null) {
                waypoint = idealPos;
            }

            dolphin.getNavigation().moveTo(waypoint.x, waypoint.y, waypoint.z, 1.1);
        }

        dolphin.getLookControl().setLookAt(
                orbitTarget,
                (float) (dolphin.getMaxHeadYRot() + 20),
                (float) dolphin.getMaxHeadXRot());
    }

    private static boolean isWithinArrivalThreshold(Dolphin dolphin, BlockPos targetPos) {
        double arrivalThreshold = TropicalFishDolphinGuidanceConfig.ARRIVAL_THRESHOLD.get();
        BlockPos horizontalTarget = new BlockPos(targetPos.getX(), dolphin.blockPosition().getY(), targetPos.getZ());
        return horizontalTarget.closerToCenterThan(dolphin.position(), arrivalThreshold);
    }

    private static boolean isCloseToNextPos(Dolphin dolphin) {
        BlockPos navTarget = dolphin.getNavigation().getTargetPos();
        return navTarget != null && navTarget.closerToCenterThan(dolphin.position(), 12.0);
    }

    private static boolean isPlayerDisengaged(Dolphin dolphin, Player player) {
        double disengageDistance = TropicalFishDolphinGuidanceConfig.DISENGAGE_DISTANCE.get();
        return dolphin.distanceToSqr(player) > disengageDistance * disengageDistance;
    }

    private static void playReefLockEffects(ServerLevel serverLevel, Dolphin dolphin) {
        dolphin.playSound(SoundEvents.DOLPHIN_PLAY, 1.0F, 1.05F);
        serverLevel.sendParticles(ParticleTypes.DOLPHIN, dolphin.getX(), dolphin.getY() + 0.4D, dolphin.getZ(), 10, 0.45D, 0.25D, 0.45D, 0.02D);
        serverLevel.sendParticles(ParticleTypes.BUBBLE_POP, dolphin.getX(), dolphin.getY() + 0.2D, dolphin.getZ(), 10, 0.4D, 0.2D, 0.4D, 0.02D);
        serverLevel.sendParticles(ParticleTypes.NAUTILUS, dolphin.getX(), dolphin.getY() + 0.3D, dolphin.getZ(), 4, 0.35D, 0.2D, 0.35D, 0.01D);
    }

    private static void playSeaVillageLockEffects(ServerLevel serverLevel, Dolphin dolphin) {
        serverLevel.broadcastEntityEvent(dolphin, (byte) 38);
        serverLevel.sendParticles(ParticleTypes.BUBBLE_POP, dolphin.getX(), dolphin.getY() + 0.2D, dolphin.getZ(), 4, 0.25D, 0.15D, 0.25D, 0.01D);
        serverLevel.sendParticles(ParticleTypes.NAUTILUS, dolphin.getX(), dolphin.getY() + 0.25D, dolphin.getZ(), 3, 0.2D, 0.12D, 0.2D, 0.01D);
    }

    private static void spawnActiveGuidanceParticles(
            ServerLevel serverLevel,
            Dolphin dolphin,
            DolphinGuidanceTargetType targetType) {
        if (targetType == DolphinGuidanceTargetType.REEF) {
            serverLevel.sendParticles(ParticleTypes.BUBBLE_POP, dolphin.getX(), dolphin.getY() + 0.15D, dolphin.getZ(), 4, 0.25D, 0.12D, 0.25D, 0.01D);
            serverLevel.sendParticles(ParticleTypes.DOLPHIN, dolphin.getX(), dolphin.getY() + 0.2D, dolphin.getZ(), 2, 0.18D, 0.1D, 0.18D, 0.0D);
            if (serverLevel.random.nextInt(3) == 0) {
                serverLevel.sendParticles(ParticleTypes.NAUTILUS, dolphin.getX(), dolphin.getY() + 0.2D, dolphin.getZ(), 1, 0.12D, 0.08D, 0.12D, 0.0D);
            }
            return;
        }

        if (targetType == DolphinGuidanceTargetType.SEA_VILLAGE) {
            serverLevel.sendParticles(ParticleTypes.BUBBLE_POP, dolphin.getX(), dolphin.getY() + 0.15D, dolphin.getZ(), 3, 0.22D, 0.1D, 0.22D, 0.01D);
            serverLevel.sendParticles(ParticleTypes.NAUTILUS, dolphin.getX(), dolphin.getY() + 0.2D, dolphin.getZ(), 2, 0.16D, 0.08D, 0.16D, 0.0D);
            return;
        }

        if (targetType == DolphinGuidanceTargetType.SEA_DWELLERS_ORBIT) {
            serverLevel.sendParticles(ParticleTypes.BUBBLE_POP, dolphin.getX(), dolphin.getY() + 0.15D, dolphin.getZ(), 3, 0.2D, 0.1D, 0.2D, 0.01D);
            serverLevel.sendParticles(ParticleTypes.DOLPHIN, dolphin.getX(), dolphin.getY() + 0.25D, dolphin.getZ(), 3, 0.25D, 0.12D, 0.25D, 0.0D);
            return;
        }

        serverLevel.sendParticles(ParticleTypes.BUBBLE_POP, dolphin.getX(), dolphin.getY() + 0.15D, dolphin.getZ(), 2, 0.18D, 0.1D, 0.18D, 0.0D);
    }
}