package com.temog.notminelegacy.overdueoverhauls.mixin;

import com.temog.notminelegacy.compat.EarlyModCheck;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

public class OverdueOverhaulsMixinPlugin implements IMixinConfigPlugin {

    private static final String VANILLABACKPORT_MODID = "vanillabackport";
    private static final String WOLF_ARMOR_ITEM_ENCHANT_MIXIN =
            "com.temog.notminelegacy.overdueoverhauls.mixin.common.WolfArmorItemEnchantMixin";
    private static final String WOLF_ARMOR_TABLE_ENCHANT_MIXIN =
            "com.temog.notminelegacy.overdueoverhauls.mixin.common.WolfArmorTableEnchantMixin";

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (WOLF_ARMOR_ITEM_ENCHANT_MIXIN.equals(mixinClassName)
                || WOLF_ARMOR_TABLE_ENCHANT_MIXIN.equals(mixinClassName)) {
            return EarlyModCheck.isModLoadedEarlySafe(VANILLABACKPORT_MODID);
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
