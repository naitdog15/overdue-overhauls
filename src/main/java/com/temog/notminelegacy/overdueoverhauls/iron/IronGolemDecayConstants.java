package com.temog.notminelegacy.overdueoverhauls.iron;
public final class IronGolemDecayConstants {
    private IronGolemDecayConstants() {}
    public static final int MIN_STAGE = 1;
    public static final int MAX_STAGE = 5;
    public static final int MAX_VINE_LEVEL = 4;
    /** Vine cap for a stage: stage1->0, stage2->1, stage3->2, stage4->3, stage5->4. */
    public static int maxVineLevel(int stage) {
        int v = stage - 1;
        return v < 0 ? 0 : Math.min(v, MAX_VINE_LEVEL);
    }
}
