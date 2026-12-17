package com.temog.notminelegacy.overdueoverhauls.minecart.network;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side state for the minecart shake visual effect.
 * <p>
 * When a {@link MinecartNetwork.ShakePacket} arrives, we record the entity ID,
 * the initial intensity and a tick countdown. Intensity falls linearly:
 * {@code initial * remaining / DURATION}. The camera event reads it each render
 * frame (with partial-tick interpolation); {@link #tickShakes()} counts down
 * once per client tick.
 * <p>
 * Shakes are keyed by entity id: a cart id (crash shakes sent to everyone riding or tracking
 * the cart) or the local player's own id (a player-keyed shake, which keeps playing out its
 * normal duration after the player dismounts). {@link #getCameraShake} merges both for the camera.
 */
public final class MinecartShakeState {

    private MinecartShakeState() {}

    /** Duration of the shake in client ticks. */
    private static final int SHAKE_DURATION_TICKS = 8;

    private static final class Shake {
        float initial;
        int remaining;

        Shake(float initial, int remaining) {
            this.initial = initial;
            this.remaining = remaining;
        }
    }

    /** Entity ID -> shake {initial intensity, remaining ticks}. */
    private static final Map<Integer, Shake> SHAKES = new ConcurrentHashMap<>();

    /**
     * Start or refresh a shake. Merges with any shake in progress: the stronger of
     * the current and new intensity wins and the timer is reset to full.
     */
    public static void triggerShake(int entityId, float intensity) {
        Shake existing = SHAKES.get(entityId);
        float current = existing != null
                ? existing.initial * existing.remaining / (float) SHAKE_DURATION_TICKS
                : 0f;
        SHAKES.put(entityId, new Shake(Math.max(current, intensity), SHAKE_DURATION_TICKS));
    }

    /**
     * Returns current shake intensity for the given entity (0 if none), at tick
     * resolution. Does NOT decay automatically.
     */
    public static float getShakeIntensity(int entityId) {
        return getShakeIntensity(entityId, 0f);
    }

    /**
     * Returns the shake intensity interpolated toward the next tick's value by
     * {@code partialTick} (0..1), so the decay is smooth between client ticks.
     */
    public static float getShakeIntensity(int entityId, float partialTick) {
        Shake s = SHAKES.get(entityId);
        if (s == null) return 0f;
        float remaining = Math.max(0f, s.remaining - Math.max(0f, Math.min(1f, partialTick)));
        return s.initial * remaining / SHAKE_DURATION_TICKS;
    }

    /**
     * Shake intensity the local camera should apply: the ridden cart's shake while the player
     * rides one (pass its entity id, or -1 when not riding), merged with the player-keyed shake
     * (the strongest of the two wins). Not riding means only the player-keyed shake is read.
     */
    public static float getCameraShake(int playerId, int vehicleId, float partialTick) {
        float shake = getShakeIntensity(playerId, partialTick);
        if (vehicleId >= 0) {
            shake = Math.max(shake, getShakeIntensity(vehicleId, partialTick));
        }
        return shake;
    }

    /** Call every client tick to count down shakes. */
    public static void tickShakes() {
        Iterator<Shake> it = SHAKES.values().iterator();
        while (it.hasNext()) {
            Shake s = it.next();
            s.remaining--;
            if (s.remaining <= 0) {
                it.remove();
            }
        }
    }

    public static void clear() {
        SHAKES.clear();
    }
}
