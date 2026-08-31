package com.temog.notminelegacy.overdueoverhauls.aquatic;

import java.util.UUID;
import javax.annotation.Nullable;

public interface DolphinGuidanceAccess {

    DolphinGuidanceTargetType oo$getGuidanceTargetType();

    void oo$setGuidanceTargetType(DolphinGuidanceTargetType targetType);

    @Nullable
    UUID oo$getGuidedPlayerUuid();

    void oo$setGuidedPlayerUuid(@Nullable UUID guidedPlayerUuid);

    @Nullable
    UUID oo$getGuidanceTargetEntityUuid();

    void oo$setGuidanceTargetEntityUuid(@Nullable UUID guidanceTargetEntityUuid);

    int oo$getGuidanceTicksRemaining();

    void oo$setGuidanceTicksRemaining(int guidanceTicksRemaining);

    default boolean oo$hasGuidanceTarget() {
        return oo$getGuidanceTargetType() != DolphinGuidanceTargetType.NONE;
    }
}