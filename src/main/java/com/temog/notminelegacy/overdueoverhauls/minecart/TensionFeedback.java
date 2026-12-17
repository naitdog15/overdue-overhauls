package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TensionSettings;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsRegistry;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainTension;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Server-side player feedback of the tension model (DESIGN s6, vanilla assets only): the creak of the most strained
 * chain, the fatigue knock, the engine-labour flag and the "cannot start" puff. Everything here is gated on
 * {@code tensionEnabled && feedback}; with the model off nothing in this class is reached.
 */
public final class TensionFeedback {
    private TensionFeedback() {}

    /** Creak interval at the warning strain and at the limit (ticks). */
    private static final int CREAK_SLOW_TICKS = 40;
    private static final int CREAK_FAST_TICKS = 20;
    /** Fatigue knock interval (ticks). */
    private static final int HIT_TICKS = 10;
    /** A cannot-start burst repeats at most this often per train (ticks). */
    private static final int STALL_COOLDOWN_TICKS = 60;
    /** A POWER-limited observation stays valid this long (ticks). */
    private static final int POWER_VALID_TICKS = 3;

    /** Next game tick a creak / knock may play, per train lead UUID. */
    private static final Map<UUID, Long> NEXT_CREAK = new HashMap<>();
    private static final Map<UUID, Long> NEXT_HIT = new HashMap<>();
    private static final Map<UUID, Long> NEXT_STALL = new HashMap<>();
    /** Game tick the solve of a train last reported limit POWER, per train lead UUID. */
    private static final Map<UUID, Long> POWER_SEEN = new HashMap<>();
    /** Players that already got the cannot-start action-bar hint. */
    private static final Set<UUID> HINTED = new HashSet<>();

    /** True when the tension model and its feedback switch are both on. */
    public static boolean active() {
        TensionSettings ts = TrainPhysicsRegistry.tension();
        return ts.enabled() && ts.feedback();
    }

    /** Drops all state (server stop, config reload). */
    public static void clear() {
        NEXT_CREAK.clear();
        NEXT_HIT.clear();
        NEXT_STALL.clear();
        POWER_SEEN.clear();
        HINTED.clear();
    }

    /** Test seam: forgets who already received the hint. */
    public static void resetHints() {
        HINTED.clear();
    }

    /**
     * Per-tick feedback of one linked train, called from the watcher's tension step after the strain / fatigue of this tick
     * were stored.
     *
     * @param train link-order list
     * @param sol   the drive-step solve of this tick (null for a driverless train: creak and knock only)
     */
    static void tick(List<AbstractMinecart> train, TrainTension.Solution sol) {
        if (!active() || train.size() < 2) return;
        AbstractMinecart head = train.get(0);
        if (!(head.level() instanceof ServerLevel level)) return;
        long now = level.getGameTime();
        UUID lead = head.getUUID();

        if (sol != null) {
            if (sol.result.limitKind == TrainTension.Limit.POWER) {
                POWER_SEEN.put(lead, now);
            } else {
                POWER_SEEN.remove(lead);
            }
        }

        TensionSettings ts = TrainPhysicsRegistry.tension();
        int worstStrain = -1;
        double worstRatio = 0.0;
        int worstFatigue = -1;
        int fatigueMax = 0;
        for (int i = 0; i + 1 < train.size(); i++) {
            UUID key = train.get(i).getUUID();
            double ratio = TrainWatcher.getStrain(key);
            if (ratio > worstRatio) {
                worstRatio = ratio;
                worstStrain = i;
            }
            int fatigue = TrainWatcher.getFatigue(key);
            if (fatigue > fatigueMax) {
                fatigueMax = fatigue;
                worstFatigue = i;
            }
        }

        double warn = ts.strainWarn();
        if (worstStrain >= 0 && worstRatio >= warn) {
            Long next = NEXT_CREAK.get(lead);
            if (next == null || now >= next) {
                double u = warn >= 1.0 ? 1.0 : Mth.clamp((worstRatio - warn) / (1.0 - warn), 0.0, 1.0);
                int interval = (int) Math.round(CREAK_SLOW_TICKS + (CREAK_FAST_TICKS - CREAK_SLOW_TICKS) * u);
                NEXT_CREAK.put(lead, now + interval);
                playAtLink(level, train, worstStrain, SoundEvents.CHAIN_STEP, 0.25f, 0.6f);
            }
        } else {
            NEXT_CREAK.remove(lead);
        }

        if (worstFatigue >= 0) {
            Long next = NEXT_HIT.get(lead);
            if (next == null || now >= next) {
                NEXT_HIT.put(lead, now + HIT_TICKS);
                playAtLink(level, train, worstFatigue, SoundEvents.CHAIN_HIT, 0.3f, 0.5f);
            }
        } else {
            NEXT_HIT.remove(lead);
        }
    }

    private static void playAtLink(ServerLevel level, List<AbstractMinecart> train, int k,
                                   net.minecraft.sounds.SoundEvent sound, float volume, float pitch) {
        AbstractMinecart a = train.get(k), b = train.get(k + 1);
        level.playSound(null, (a.getX() + b.getX()) * 0.5, (a.getY() + b.getY()) * 0.5 + 0.35,
                (a.getZ() + b.getZ()) * 0.5, sound, SoundSource.NEUTRAL, volume, pitch);
    }

    /** True when the last tension solve of this engine's train was limited by engine power (labouring engines). */
    public static boolean powerLimited(AbstractMinecart engine) {
        if (!active() || POWER_SEEN.isEmpty()) return false;
        List<AbstractMinecart> train = TrainManager.getTrainCarts(engine);
        if (train.size() < 2) return false;
        Long seen = POWER_SEEN.get(train.get(0).getUUID());
        return seen != null && engine.level().getGameTime() - seen <= POWER_VALID_TICKS;
    }

    /**
     * The train cannot start (solve acceleration at 0.5 b/s is not positive) while the driver asks for it or an engine is
     * running: one campfire-smoke burst per fueled engine, one crackle, and the action-bar hint once per player.
     * Rate limited per train.
     */
    public static void cannotStart(List<AbstractMinecart> train) {
        if (!active() || train.size() < 2) return;
        AbstractMinecart head = train.get(0);
        if (!(head.level() instanceof ServerLevel level)) return;
        long now = level.getGameTime();
        UUID lead = head.getUUID();
        Long next = NEXT_STALL.get(lead);
        if (next != null && now < next) return;
        NEXT_STALL.put(lead, now + STALL_COOLDOWN_TICKS);

        boolean crackled = false;
        for (AbstractMinecart c : train) {
            if (c instanceof BlastFurnaceMinecartEntity bf && bf.isFueled()) {
                level.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, bf.getX(), bf.getY() + 1.2, bf.getZ(),
                        12, 0.2, 0.1, 0.2, 0.04);
                if (!crackled) {
                    crackled = true;
                    level.playSound(null, bf.getX(), bf.getY(), bf.getZ(),
                            SoundEvents.BLASTFURNACE_FIRE_CRACKLE, SoundSource.BLOCKS, 0.6f, 0.8f);
                }
            }
        }
        for (AbstractMinecart c : train) {
            for (Entity rider : c.getPassengers()) {
                if (rider instanceof ServerPlayer sp && HINTED.add(sp.getUUID())) {
                    sp.displayClientMessage(
                            Component.translatable("message.overdueoverhauls.minecart.tension.cannot_start"), true);
                }
            }
        }
    }
}
