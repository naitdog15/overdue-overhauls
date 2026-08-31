package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.temog.notminelegacy.overdueoverhauls.SheepGlowData;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.animal.Sheep;

/**
 * Registers and persists the synced "glowing wool" boolean on sheep entities.
 * <p>
 * The {@code defineId} call lives here (not in {@link SheepGlowData}) so the data
 * slot ID is allocated during Sheep's own class initialization, which guarantees
 * the ID exists before any Sheep instance calls {@code defineSynchedData()}.
 *
 * @see SheepGlowData#GLOWING
 */
@Mixin(Sheep.class)
public abstract class SheepGlowDataMixin {

    @Unique
    private static final EntityDataAccessor<Boolean> TEMOG_GLOWING =
            SynchedEntityData.defineId(Sheep.class, EntityDataSerializers.BOOLEAN);

    static {
        // Publish the accessor so non-mixin code (handlers, renderers) can use it.
        SheepGlowData.GLOWING = TEMOG_GLOWING;
    }

    @Inject(method = "defineSynchedData", at = @At("TAIL"))
    private void temog$defineGlowData(CallbackInfo ci) {
        ((Sheep) (Object) this).getEntityData().define(TEMOG_GLOWING, false);
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void temog$saveGlowData(CompoundTag tag, CallbackInfo ci) {
        boolean glowing = ((Sheep) (Object) this).getEntityData().get(TEMOG_GLOWING);
        if (glowing) {
            tag.putBoolean(SheepGlowData.NBT_KEY, true);
        }
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void temog$loadGlowData(CompoundTag tag, CallbackInfo ci) {
        if (tag.getBoolean(SheepGlowData.NBT_KEY)) {
            ((Sheep) (Object) this).getEntityData().set(TEMOG_GLOWING, true);
        }
    }
}
