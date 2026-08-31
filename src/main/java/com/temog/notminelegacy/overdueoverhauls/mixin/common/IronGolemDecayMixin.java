package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.temog.notminelegacy.overdueoverhauls.config.IronGolemDecayConfig;
import com.temog.notminelegacy.overdueoverhauls.iron.IronGolemDecayAccess;
import com.temog.notminelegacy.overdueoverhauls.iron.IronGolemDecayConstants;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.AbstractGolem;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.level.Level;

@Mixin(IronGolem.class)
public abstract class IronGolemDecayMixin extends AbstractGolem implements IronGolemDecayAccess {
    @Unique
    private static final EntityDataAccessor<Integer> OVERDUEOVERHAULS_DECAY_STAGE =
            SynchedEntityData.defineId(IronGolem.class, EntityDataSerializers.INT);
    @Unique
    private static final EntityDataAccessor<Boolean> OVERDUEOVERHAULS_WAXED =
            SynchedEntityData.defineId(IronGolem.class, EntityDataSerializers.BOOLEAN);
    @Unique
    private static final EntityDataAccessor<Integer> OVERDUEOVERHAULS_VINE_LEVEL =
            SynchedEntityData.defineId(IronGolem.class, EntityDataSerializers.INT);
    @Unique
    private static final String OVERDUEOVERHAULS_STAGE_TAG = "OverdueOverhaulsDecayStage";
    @Unique
    private static final String OVERDUEOVERHAULS_WAXED_TAG = "OverdueOverhaulsWaxed";
    @Unique
    private static final String OVERDUEOVERHAULS_VINE_LEVEL_TAG = "OverdueOverhaulsVineLevel";
    @Unique
    private static final String OVERDUEOVERHAULS_VINES_REMOVED_TAG = "OverdueOverhaulsVinesRemoved";
    @Unique
    private static final String OVERDUEOVERHAULS_INITIALIZED_TAG = "OverdueOverhaulsDecayInitialized";
    @Unique
    private static final String OVERDUEOVERHAULS_DECAY_TICKS_TAG = "OverdueOverhaulsDecayTicks";
    @Unique
    private static final String OVERDUEOVERHAULS_VINE_GROWTH_TICKS_TAG = "OverdueOverhaulsVineGrowthTicks";

    @Unique
    private boolean overdueoverhauls$decayInitialized;
    @Unique
    private int overdueoverhauls$decayTicks;
    @Unique
    private int overdueoverhauls$vineGrowthTicks;

    protected IronGolemDecayMixin(EntityType<? extends AbstractGolem> entityType, Level level) {
        super(entityType, level);
    }

    @Inject(method = "defineSynchedData", at = @At("TAIL"))
    private void overdueoverhauls$defineDecayData(CallbackInfo ci) {
        this.entityData.define(OVERDUEOVERHAULS_DECAY_STAGE, 1);
        this.entityData.define(OVERDUEOVERHAULS_WAXED, false);
        this.entityData.define(OVERDUEOVERHAULS_VINE_LEVEL, 0);
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void overdueoverhauls$saveDecayData(CompoundTag tag, CallbackInfo ci) {
        tag.putInt(OVERDUEOVERHAULS_STAGE_TAG, this.overdueoverhauls$getDecayStage());
        tag.putBoolean(OVERDUEOVERHAULS_WAXED_TAG, this.overdueoverhauls$isWaxed());
        tag.putInt(OVERDUEOVERHAULS_VINE_LEVEL_TAG, this.overdueoverhauls$getVineLevel());
        tag.putBoolean(OVERDUEOVERHAULS_INITIALIZED_TAG, this.overdueoverhauls$decayInitialized);
        tag.putInt(OVERDUEOVERHAULS_DECAY_TICKS_TAG, this.overdueoverhauls$decayTicks);
        tag.putInt(OVERDUEOVERHAULS_VINE_GROWTH_TICKS_TAG, this.overdueoverhauls$vineGrowthTicks);
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void overdueoverhauls$readDecayData(CompoundTag tag, CallbackInfo ci) {
        if (tag.contains(OVERDUEOVERHAULS_STAGE_TAG)) {
            this.overdueoverhauls$setDecayStage(tag.getInt(OVERDUEOVERHAULS_STAGE_TAG));
        }
        this.overdueoverhauls$setWaxed(tag.getBoolean(OVERDUEOVERHAULS_WAXED_TAG));
        this.overdueoverhauls$decayInitialized = tag.contains(OVERDUEOVERHAULS_INITIALIZED_TAG)
                ? tag.getBoolean(OVERDUEOVERHAULS_INITIALIZED_TAG)
                : tag.contains(OVERDUEOVERHAULS_STAGE_TAG);
        this.overdueoverhauls$decayTicks = Math.max(0, tag.getInt(OVERDUEOVERHAULS_DECAY_TICKS_TAG));

        int maxVineLevel = IronGolemDecayConstants.maxVineLevel(this.overdueoverhauls$getDecayStage());
        if (tag.contains(OVERDUEOVERHAULS_VINE_LEVEL_TAG)) {
            this.overdueoverhauls$setVineLevel(Math.min(tag.getInt(OVERDUEOVERHAULS_VINE_LEVEL_TAG), maxVineLevel));
        } else if (tag.contains(OVERDUEOVERHAULS_VINES_REMOVED_TAG)) {
            this.overdueoverhauls$setVineLevel(tag.getBoolean(OVERDUEOVERHAULS_VINES_REMOVED_TAG)
                    ? 0
                    : maxVineLevel);
        } else if (this.overdueoverhauls$decayInitialized) {
            this.overdueoverhauls$setVineLevel(maxVineLevel);
        }
        this.overdueoverhauls$vineGrowthTicks = Math.max(0,
                tag.getInt(OVERDUEOVERHAULS_VINE_GROWTH_TICKS_TAG));
    }

    @Inject(method = "aiStep", at = @At("TAIL"))
    private void overdueoverhauls$tickDecay(CallbackInfo ci) {
        if (this.level().isClientSide) {
            return;
        }

        IronGolem golem = (IronGolem)(Object)this;
        if (!this.overdueoverhauls$decayInitialized) {
            if (golem.isPlayerCreated()) {
                this.overdueoverhauls$setDecayStage(IronGolemDecayConstants.MIN_STAGE);
                this.overdueoverhauls$decayTicks = 0;
                this.overdueoverhauls$setVineLevel(0);
                this.overdueoverhauls$vineGrowthTicks = 0;
            } else {
                this.overdueoverhauls$setDecayStage(2 + this.random.nextInt(3));
                this.overdueoverhauls$decayTicks = this.random.nextInt(IronGolemDecayConfig.stageDurationTicks());
                this.overdueoverhauls$setVineLevel(
                        IronGolemDecayConstants.maxVineLevel(this.overdueoverhauls$getDecayStage()));
                this.overdueoverhauls$vineGrowthTicks = 0;
            }
            this.overdueoverhauls$decayInitialized = true;
        }

        int stage = this.overdueoverhauls$getDecayStage();
        if (!this.overdueoverhauls$isWaxed() && stage < IronGolemDecayConstants.MAX_STAGE) {
            this.overdueoverhauls$decayTicks++;
            if (this.overdueoverhauls$decayTicks >= IronGolemDecayConfig.stageDurationTicks()) {
                this.overdueoverhauls$decayTicks = 0;
                this.overdueoverhauls$setDecayStage(stage + 1);
                int newStage = this.overdueoverhauls$getDecayStage();
                this.overdueoverhauls$setVineLevel(Math.min(this.overdueoverhauls$getVineLevel() + 1,
                        IronGolemDecayConstants.maxVineLevel(newStage)));
                this.overdueoverhauls$vineGrowthTicks = 0;
                return;
            }
        }

        int vineLevel = this.overdueoverhauls$getVineLevel();
        int maxVineLevel = IronGolemDecayConstants.maxVineLevel(stage);
        if (vineLevel < maxVineLevel) {
            this.overdueoverhauls$vineGrowthTicks++;
            if (this.overdueoverhauls$vineGrowthTicks >= IronGolemDecayConfig.vineGrowthIntervalTicks()) {
                this.overdueoverhauls$vineGrowthTicks = 0;
                this.overdueoverhauls$setVineLevel(vineLevel + 1);
            }
        } else {
            this.overdueoverhauls$vineGrowthTicks = 0;
        }
    }

    @Override
    public int overdueoverhauls$getDecayStage() {
        return this.entityData.get(OVERDUEOVERHAULS_DECAY_STAGE);
    }

    @Override
    public void overdueoverhauls$setDecayStage(int stage) {
        this.entityData.set(OVERDUEOVERHAULS_DECAY_STAGE, Math.max(IronGolemDecayConstants.MIN_STAGE,
                Math.min(stage, IronGolemDecayConstants.MAX_STAGE)));
    }

    @Override
    public boolean overdueoverhauls$isWaxed() {
        return this.entityData.get(OVERDUEOVERHAULS_WAXED);
    }

    @Override
    public void overdueoverhauls$setWaxed(boolean waxed) {
        this.entityData.set(OVERDUEOVERHAULS_WAXED, waxed);
    }

    @Override
    public int overdueoverhauls$getVineLevel() {
        return this.entityData.get(OVERDUEOVERHAULS_VINE_LEVEL);
    }

    @Override
    public void overdueoverhauls$setVineLevel(int level) {
        int clampedLevel = Math.max(0, Math.min(level, IronGolemDecayConstants.MAX_VINE_LEVEL));
        if (this.overdueoverhauls$getVineLevel() != clampedLevel) {
            this.entityData.set(OVERDUEOVERHAULS_VINE_LEVEL, clampedLevel);
            this.overdueoverhauls$vineGrowthTicks = 0;
        }
    }

    @Override
    public void overdueoverhauls$resetDecayProgress() {
        this.overdueoverhauls$decayTicks = 0;
    }
}
