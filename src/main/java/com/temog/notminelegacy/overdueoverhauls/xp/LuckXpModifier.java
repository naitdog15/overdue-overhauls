package com.temog.notminelegacy.overdueoverhauls.xp;

import com.temog.notminelegacy.overdueoverhauls.config.LuckXpConfig;

import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;

import java.util.function.IntSupplier;

/**
 * All Luck/Bad Luck XP-orb tier math, as pure static helpers. No state, no events —
 * see {@link com.temog.notminelegacy.overdueoverhauls.events.LuckXpHandler} for the wiring.
 */
public final class LuckXpModifier {

    private LuckXpModifier() {}

    public static int netLevel(LivingEntity holder) {
        if (holder == null) {
            return 0;
        }
        MobEffectInstance luckEffect = holder.getEffect(MobEffects.LUCK);
        MobEffectInstance badEffect = holder.getEffect(MobEffects.UNLUCK);
        int luck = luckEffect != null ? luckEffect.getAmplifier() + 1 : 0;
        int bad = badEffect != null ? badEffect.getAmplifier() + 1 : 0;
        return luck - bad;
    }

    public static int effectiveLevel(int net) {
        return Math.min(Math.abs(net), LuckXpConfig.maxEffectLevel());
    }

    public static int applyStatic(int original, int net) {
        if (original <= 0 || net == 0) {
            return original;
        }
        int L = effectiveLevel(net);
        int Lmax = LuckXpConfig.maxEffectLevel();
        double M = LuckXpConfig.staticModifierMax();

        double scale = 1.0 + (M - 1.0) * ((double) L / Lmax);
        double factor = net > 0 ? scale : 1.0 / scale;

        int result = (int) Math.round(original * factor);
        if (result < 1) {
            result = 1;
        }
        result = net > 0 ? Math.max(result, original) : Math.min(result, original);
        return result;
    }

    public static int applyFlexKnownRange(int rolled, int min, int max, int net, RandomSource rand) {
        if (net == 0 || rolled <= 0) {
            return rolled;
        }
        double p = LuckXpConfig.pinChanceAtMaxLevel()
                * ((double) effectiveLevel(net) / LuckXpConfig.maxEffectLevel());
        if (rand.nextDouble() < p) {
            return net > 0 ? Math.max(rolled, max) : Math.min(rolled, min);
        }
        return rolled;
    }

    public static int sampleCount(int net) {
        return 1 + 2 * effectiveLevel(net);
    }

    public static int applyFlexResampled(int original, int net, IntSupplier resample, RandomSource rand) {
        if (net == 0 || original <= 0) {
            return original;
        }

        int best = original;
        boolean allSame = true;
        int samples = sampleCount(net) - 1;
        for (int i = 0; i < samples; i++) {
            int s = resample.getAsInt();
            if (s != original) {
                allSame = false;
            }
            if (net > 0) {
                if (s <= 0) {
                    continue;
                }
                best = Math.max(best, s);
            } else {
                best = Math.min(best, s);
            }
        }
        if (net < 0) {
            best = Math.max(best, 1);
        }

        // Every sample equalled the original: constant-valued source (e.g. sculk family) — route
        // through the static modifier instead of flex accept/reject, which would never fire.
        if (allSame) {
            return applyStatic(original, net);
        }

        double p = LuckXpConfig.pinChanceAtMaxLevel()
                * ((double) effectiveLevel(net) / LuckXpConfig.maxEffectLevel());
        return rand.nextDouble() < p ? best : original;
    }
}
