package com.temog.notminelegacy.overdueoverhauls.minecart.commands;

import com.mojang.brigadier.Command;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.PhaseBProfiler;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Server command {@code /ooperf}.
 * <ul>
 *   <li>{@code /ooperf}: sends a compact profiler snapshot to the caller (full line goes to the log)</li>
 *   <li>{@code /ooperf reset}: clears the profiler window</li>
 *   <li>{@code /ooperf on|off}: sets {@code perfDebug} for this session and resets the profiler (no-op if unchanged)</li>
 * </ul>
 * Requires OP level 2 (same as {@code /gamemode}).
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class OOPerfCommand {

    private OOPerfCommand() {}

    private static final String PREFIX = "[OO Perf] ";
    private static final String MSG_DISABLED = PREFIX + "perfDebug is disabled. Use /ooperf on first.";
    private static final String MSG_NO_SAMPLES = PREFIX + "no samples collected yet";
    private static final String MSG_RESET = PREFIX + "profiler reset";

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("ooperf")
                        .requires(src -> src.hasPermission(2))
                        .executes(ctx -> {
                            if (!MinecartOverhaulConfig.PERF_DEBUG.get()) {
                                ctx.getSource().sendFailure(Component.literal(MSG_DISABLED));
                                return 0;
                            }
                            // snapshot() also writes the full line to the log file.
                            if (PhaseBProfiler.snapshot() == null) {
                                ctx.getSource().sendFailure(Component.literal(MSG_NO_SAMPLES));
                                return 0;
                            }
                            for (String line : PhaseBProfiler.snapshotLines()) {
                                ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                            }
                            return Command.SINGLE_SUCCESS;
                        })
                        .then(Commands.literal("reset")
                                .executes(ctx -> {
                                    PhaseBProfiler.reset();
                                    ctx.getSource().sendSuccess(
                                            () -> Component.literal(MSG_RESET), false);
                                    return Command.SINGLE_SUCCESS;
                                }))
                        .then(Commands.literal("on")
                                .executes(ctx -> setPerf(ctx.getSource(), true)))
                        .then(Commands.literal("off")
                                .executes(ctx -> setPerf(ctx.getSource(), false)))
        );
    }

    private static int setPerf(CommandSourceStack source, boolean enabled) {
        String state = enabled ? "enabled" : "disabled";
        if (MinecartOverhaulConfig.PERF_DEBUG.get() == enabled) {
            source.sendSuccess(() -> Component.literal(PREFIX + "perfDebug already " + state), false);
            return Command.SINGLE_SUCCESS;
        }
        MinecartOverhaulConfig.PERF_DEBUG.set(enabled);
        PhaseBProfiler.reset();
        source.sendSuccess(() -> Component.literal(PREFIX + "perfDebug " + state + " for this session"), false);
        return Command.SINGLE_SUCCESS;
    }
}
