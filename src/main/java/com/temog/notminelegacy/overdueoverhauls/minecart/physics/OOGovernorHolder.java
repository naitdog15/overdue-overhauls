package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

/**
 * Implemented by OO minecart entities so the motion governor can keep its per-cart state
 * on the instance (no UUID map lookup per call).  The field behind it is plain transient
 * state: never saved, never synced, and a replacement cart starts with {@code null}.
 * Foreign (non-OO) carts do not implement this and keep using the governor's UUID map.
 */
public interface OOGovernorHolder {

    MotionGovernorFinalizer.GovernorState oo$getGovernorState();

    void oo$setGovernorState(MotionGovernorFinalizer.GovernorState state);
}
