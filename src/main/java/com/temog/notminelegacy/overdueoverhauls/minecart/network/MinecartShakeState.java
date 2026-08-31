package com.temog.notminelegacy.overdueoverhauls.minecart.network;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side state for the minecart shake visual effect.
 * <p>
 * When a {@link MinecartNetwork.ShakePacket} arrives, we record the entity ID
 * and intensity. The client overlay / camera event reads + decays this state
 * each render frame.
 */
public final class MinecartShakeState {

    private MinecartShakeState() {}

    /** Entity ID → remaining shake intensity (decays each client tick). */
    private static final Map<Integer, Float> SHAKES = new ConcurrentHashMap<>();

    /** Duration of the shake in client ticks. */
    private static final int SHAKE_DURATION_TICKS = 8;
    private static final Map<Integer, Integer> SHAKE_TICKS = new ConcurrentHashMap<>();

    public static void triggerShake(int entityId, float intensity) {
        SHAKES.put(entityId, intensity);
        SHAKE_TICKS.put(entityId, SHAKE_DURATION_TICKS);
    }

    /**
     * Returns current shake intensity for the given entity (0 if none).
     * Call once per render frame — this does NOT decay automatically.
     */
    public static float getShakeIntensity(int entityId) {
        Float val = SHAKES.get(entityId);
        return val != null ? val : 0f;
    }

    /** Call every client tick to decay shake intensities. */
    public static void tickShakes() {
        var it = SHAKE_TICKS.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            int key = entry.getKey();
            int remaining = entry.getValue() - 1;
            if (remaining <= 0) {
                it.remove();
                SHAKES.remove(key);
            } else {
                SHAKE_TICKS.put(key, remaining);
                // Linearly decay intensity
                Float original = SHAKES.get(key);
                if (original != null) {
                    SHAKES.put(key, original * ((float) remaining / SHAKE_DURATION_TICKS));
                }
            }
        }
    }

    public static void clear() {
        SHAKES.clear();
        SHAKE_TICKS.clear();
    }
}
