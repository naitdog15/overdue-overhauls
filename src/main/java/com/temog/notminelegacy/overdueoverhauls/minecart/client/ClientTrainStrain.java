package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

/**
 * Client copy of the per-link strain of streamed trains (tension model, P5/P6). Keyed by the entity id of the link's front
 * cart (the cart whose back link is the chain). Values are tension / coupler limit (0..2); an entry that was not refreshed for
 * {@link #EXPIRY_MS} is treated as unknown (keyframes refresh every second while a train moves), so a train that stopped
 * or left the stream draws the plain chain again. Plain data: no Minecraft client imports.
 */
public final class ClientTrainStrain {
    private ClientTrainStrain() {}

    /** Entries older than this are ignored. */
    static final long EXPIRY_MS = 2500L;

    private static final class Entry {
        float strain;
        long at;
    }

    private static final Int2ObjectOpenHashMap<Entry> MAP = new Int2ObjectOpenHashMap<>();

    /** Applies a decoded strain block: byte k belongs to the link behind {@code ids[k]}. */
    public static void onStrain(int[] ids, byte[] strain, long nowMs) {
        int n = Math.min(strain.length, ids.length - 1);
        for (int k = 0; k < n; k++) {
            Entry e = MAP.get(ids[k]);
            if (e == null) {
                e = new Entry();
                MAP.put(ids[k], e);
            }
            e.strain = (strain[k] & 0xFF) / 127.5f;
            e.at = nowMs;
        }
    }

    /** Strain of the link behind this front cart, or -1 when unknown / expired (draw unchanged). */
    public static float get(int frontId, long nowMs) {
        if (MAP.isEmpty()) return -1f;
        Entry e = MAP.get(frontId);
        if (e == null) return -1f;
        if (nowMs - e.at > EXPIRY_MS) {
            MAP.remove(frontId);
            return -1f;
        }
        return e.strain;
    }

    public static void clear() {
        MAP.clear();
    }
}
