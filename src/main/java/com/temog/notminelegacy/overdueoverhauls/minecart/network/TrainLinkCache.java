package com.temog.notminelegacy.overdueoverhauls.minecart.network;

import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;

/**
 * Client-side cache of minecart link data, populated by
 * {@link MinecartNetwork.LinkSyncPacket LinkSyncPacket}.
 * <p>
 * Maps each cart's entity ID to the entity ID of its back-linked partner, and
 * keeps the reverse (back -> front) map in step so front lookups are O(1).
 * The renderer reads from this cache instead of {@code getPersistentData()},
 * which is not synced to the client.
 * <p>
 * Entries are only purged by a link packet, {@link #removeEntity(int)} (client
 * entity leave) or {@link #clear()} (client lifecycle). All accessors are
 * synchronized because the integrated server thread may touch the cache too.
 */
public final class TrainLinkCache {

    private TrainLinkCache() {}

    /** Receives each (front, back) pair from {@link #forEachLink}. Must not mutate the cache. */
    @FunctionalInterface
    public interface LinkConsumer {
        void accept(int frontId, int backId);
    }

    /** Cart entity ID -> back-linked cart entity ID. */
    private static final Int2IntOpenHashMap BACK = new Int2IntOpenHashMap();

    /** Back-linked cart entity ID -> the cart in front of it. */
    private static final Int2IntOpenHashMap FRONT = new Int2IntOpenHashMap();

    static {
        BACK.defaultReturnValue(-1);
        FRONT.defaultReturnValue(-1);
    }

    /** Set or clear the back link for a cart. Pass {@code -1} to clear. */
    public static synchronized void setBackLink(int entityId, int backEntityId) {
        // Drop this cart's previous back link (and its reverse entry).
        int old = BACK.remove(entityId);
        if (old >= 0 && FRONT.get(old) == entityId) {
            FRONT.remove(old);
        }
        if (backEntityId < 0) return;

        // A cart has at most one front: evict any other cart that pointed at the same back.
        int prevFront = FRONT.get(backEntityId);
        if (prevFront >= 0 && prevFront != entityId && BACK.get(prevFront) == backEntityId) {
            BACK.remove(prevFront);
        }
        BACK.put(entityId, backEntityId);
        FRONT.put(backEntityId, entityId);
    }

    /** @return the entity ID of the back-linked cart, or {@code -1} if none. */
    public static synchronized int getBackLink(int entityId) {
        return BACK.get(entityId);
    }

    /**
     * The cart in front of {@code entityId}: the cart X whose back link is {@code entityId}.
     *
     * @return the entity ID of the front-linked cart, or {@code -1} if none.
     */
    public static synchronized int getFrontLink(int entityId) {
        return FRONT.get(entityId);
    }

    /** Remove all entries that reference this entity (as front or back). */
    public static synchronized void removeEntity(int entityId) {
        int back = BACK.remove(entityId);
        if (back >= 0 && FRONT.get(back) == entityId) {
            FRONT.remove(back);
        }
        int front = FRONT.remove(entityId);
        if (front >= 0 && BACK.get(front) == entityId) {
            BACK.remove(front);
        }
    }

    /** @return true when no links are cached (lets the renderer skip all work). */
    public static synchronized boolean isEmpty() {
        return BACK.isEmpty();
    }

    /** Visit every cached (front, back) link. The consumer must not call back into mutators. */
    public static synchronized void forEachLink(LinkConsumer consumer) {
        for (var it = BACK.int2IntEntrySet().fastIterator(); it.hasNext(); ) {
            Int2IntMap.Entry e = it.next();
            consumer.accept(e.getIntKey(), e.getIntValue());
        }
    }

    public static synchronized void clear() {
        BACK.clear();
        FRONT.clear();
    }
}
