package com.temog.notminelegacy.overdueoverhauls.events;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.compat.SupplementariesCompat;

import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Legacy block-level painting lock hook.
 * <p>
 * Painting lock is now enforced at the Easel menu slot level by
 * {@link com.temog.notminelegacy.mixin.common.EaselPaintingLockMixin}
 * to avoid blocking normal right-click interactions that should open the GUI.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class PaintingLockHandler {

    private PaintingLockHandler() {}

    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!SupplementariesCompat.isLoaded()) return;
    }
}
