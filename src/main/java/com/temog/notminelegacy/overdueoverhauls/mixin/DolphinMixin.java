package com.temog.notminelegacy.overdueoverhauls.mixin;

import com.temog.notminelegacy.overdueoverhauls.aquatic.DolphinGuidanceAccess;
import com.temog.notminelegacy.overdueoverhauls.aquatic.DolphinGuidanceTargetType;
import com.temog.notminelegacy.overdueoverhauls.aquatic.TropicalFishDolphinGuidanceHelper;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.animal.Dolphin;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Dolphin.class)
public abstract class DolphinMixin implements DolphinGuidanceAccess {

    @Unique private static final String OO_GUIDANCE_TARGET_TYPE_KEY = "OOGuidanceTargetType";
    @Unique private static final String OO_GUIDED_PLAYER_UUID_KEY = "OOGuidedPlayer";
    @Unique private static final String OO_GUIDANCE_TARGET_ENTITY_UUID_KEY = "OOGuidanceTargetEntity";
    @Unique private static final String OO_GUIDANCE_TICKS_REMAINING_KEY = "OOGuidanceTicksRemaining";

    @Unique private DolphinGuidanceTargetType oo$guidanceTargetType = DolphinGuidanceTargetType.NONE;
    @Unique @Nullable private UUID oo$guidedPlayerUuid;
    @Unique @Nullable private UUID oo$guidanceTargetEntityUuid;
    @Unique private int oo$guidanceTicksRemaining;

    @Shadow public abstract void setTreasurePos(net.minecraft.core.BlockPos treasurePos);

    @Shadow public abstract void setGotFish(boolean gotFish);

    @Shadow public abstract boolean gotFish();

    @Inject(method = "mobInteract", at = @At("HEAD"), cancellable = true)
    private void oo_handleTropicalFishFeed(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        Dolphin dolphin = (Dolphin) (Object) this;
        ItemStack heldItem = player.getItemInHand(hand);
        if (!heldItem.is(Items.TROPICAL_FISH)) {
            return;
        }

        if (!dolphin.level().isClientSide) {
            dolphin.playSound(net.minecraft.sounds.SoundEvents.DOLPHIN_EAT, 1.0F, 1.0F);
            TropicalFishDolphinGuidanceHelper.handleTropicalFishFeed(dolphin, player, this);
            if (!player.getAbilities().instabuild) {
                heldItem.shrink(1);
            }
        }

        cir.setReturnValue(InteractionResult.sidedSuccess(dolphin.level().isClientSide));
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void oo_saveGuidanceState(CompoundTag tag, CallbackInfo ci) {
        tag.putString(OO_GUIDANCE_TARGET_TYPE_KEY, this.oo$guidanceTargetType.name());
        if (this.oo$guidedPlayerUuid != null) {
            tag.putUUID(OO_GUIDED_PLAYER_UUID_KEY, this.oo$guidedPlayerUuid);
        }
        if (this.oo$guidanceTargetEntityUuid != null) {
            tag.putUUID(OO_GUIDANCE_TARGET_ENTITY_UUID_KEY, this.oo$guidanceTargetEntityUuid);
        }
        tag.putInt(OO_GUIDANCE_TICKS_REMAINING_KEY, this.oo$guidanceTicksRemaining);
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void oo_readGuidanceState(CompoundTag tag, CallbackInfo ci) {
        this.oo$guidanceTargetType = DolphinGuidanceTargetType.fromSerializedName(tag.getString(OO_GUIDANCE_TARGET_TYPE_KEY));
        this.oo$guidedPlayerUuid = tag.hasUUID(OO_GUIDED_PLAYER_UUID_KEY) ? tag.getUUID(OO_GUIDED_PLAYER_UUID_KEY) : null;
        this.oo$guidanceTargetEntityUuid = tag.hasUUID(OO_GUIDANCE_TARGET_ENTITY_UUID_KEY) ? tag.getUUID(OO_GUIDANCE_TARGET_ENTITY_UUID_KEY) : null;
        this.oo$guidanceTicksRemaining = Math.max(0, tag.getInt(OO_GUIDANCE_TICKS_REMAINING_KEY));
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void oo_clearStaleManagedState(CallbackInfo ci) {
        if (this.oo$hasGuidanceTarget() && !this.gotFish()) {
            TropicalFishDolphinGuidanceHelper.clearGuidanceState((Dolphin) (Object) this, this, false);
        }
    }

    @Override
    public DolphinGuidanceTargetType oo$getGuidanceTargetType() {
        return this.oo$guidanceTargetType;
    }

    @Override
    public void oo$setGuidanceTargetType(DolphinGuidanceTargetType targetType) {
        this.oo$guidanceTargetType = targetType;
    }

    @Override
    @Nullable
    public UUID oo$getGuidedPlayerUuid() {
        return this.oo$guidedPlayerUuid;
    }

    @Override
    public void oo$setGuidedPlayerUuid(@Nullable UUID guidedPlayerUuid) {
        this.oo$guidedPlayerUuid = guidedPlayerUuid;
    }

    @Override
    @Nullable
    public UUID oo$getGuidanceTargetEntityUuid() {
        return this.oo$guidanceTargetEntityUuid;
    }

    @Override
    public void oo$setGuidanceTargetEntityUuid(@Nullable UUID guidanceTargetEntityUuid) {
        this.oo$guidanceTargetEntityUuid = guidanceTargetEntityUuid;
    }

    @Override
    public int oo$getGuidanceTicksRemaining() {
        return this.oo$guidanceTicksRemaining;
    }

    @Override
    public void oo$setGuidanceTicksRemaining(int guidanceTicksRemaining) {
        this.oo$guidanceTicksRemaining = guidanceTicksRemaining;
    }
}