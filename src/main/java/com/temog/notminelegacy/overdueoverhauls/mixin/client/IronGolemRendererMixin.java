package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.temog.notminelegacy.overdueoverhauls.client.IronGolemVineLayer;
import com.temog.notminelegacy.overdueoverhauls.client.OOIronGolemTextures;
import com.temog.notminelegacy.overdueoverhauls.iron.IronGolemDecayAccess;

import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.IronGolemRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.animal.IronGolem;

@Mixin(IronGolemRenderer.class)
public abstract class IronGolemRendererMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void overdueoverhauls$addVineLayer(EntityRendererProvider.Context context, CallbackInfo ci) {
        IronGolemRenderer renderer = (IronGolemRenderer)(Object)this;
        renderer.addLayer(new IronGolemVineLayer(renderer));
    }

    @Inject(method = "getTextureLocation(Lnet/minecraft/world/entity/animal/IronGolem;)Lnet/minecraft/resources/ResourceLocation;",
            at = @At("HEAD"), cancellable = true)
    private void overdueoverhauls$getDecayTexture(IronGolem golem, CallbackInfoReturnable<ResourceLocation> cir) {
        if (golem instanceof IronGolemDecayAccess decay) {
            cir.setReturnValue(OOIronGolemTextures.baseTexture(decay.overdueoverhauls$getDecayStage(),
                    decay.overdueoverhauls$getVineLevel()));
        }
    }
}
