package com.temog.notminelegacy.overdueoverhauls.minecart.commands;

import com.mojang.brigadier.Command;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.PhaseBProfiler;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Server command {@code /ooperf} — triggers a perf profiler snapshot.
 * Requires OP level 2 (same as {@code /gamemode}).
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class OOPerfCommand {

    private OOPerfCommand() {}

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("ooperf")
                        .requires(src -> src.hasPermission(2))
                        .executes(ctx -> {
                            if (!MinecartOverhaulConfig.PERF_DEBUG.get()) {
                                ctx.getSource().sendFailure(
                                        Component.literal("[OO] perfDebug is disabled — enable it in config first."));
                                return 0;
                            }
                            PhaseBProfiler.snapshot();
                            ctx.getSource().sendSuccess(
                                    () -> Component.literal("[OO] Perf snapshot written to server log."), false);
                            return Command.SINGLE_SUCCESS;
                        })
        );
    }
}
