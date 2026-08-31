package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import com.temog.notminelegacy.overdueoverhauls.horse.HorseArmorEquipmentAccess;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;

/** Provides access to Horse's protected inventory/equipment synchronization path. */
@Mixin(Horse.class)
public abstract class HorseArmorEquipmentMixin extends AbstractHorse implements HorseArmorEquipmentAccess {

    protected HorseArmorEquipmentMixin(EntityType<? extends AbstractHorse> entityType, Level level) {
        super(entityType, level);
    }

    @Override
    public void overdueoverhauls$clearBrokenHorseArmor() {
        this.inventory.setItem(1, ItemStack.EMPTY);
        this.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
        this.updateContainerEquipment();
    }
}
