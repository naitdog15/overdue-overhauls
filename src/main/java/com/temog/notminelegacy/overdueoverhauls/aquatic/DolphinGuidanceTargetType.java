package com.temog.notminelegacy.overdueoverhauls.aquatic;

public enum DolphinGuidanceTargetType {
    NONE,
    REEF,
    VANILLA_TREASURE,
    SEA_VILLAGE,
    SEA_DWELLERS_ORBIT;

    public static DolphinGuidanceTargetType fromSerializedName(String serializedName) {
        if ("MODDED_TREASURE".equalsIgnoreCase(serializedName)) {
            return SEA_VILLAGE;
        }

        for (DolphinGuidanceTargetType type : values()) {
            if (type.name().equalsIgnoreCase(serializedName)) {
                return type;
            }
        }
        return NONE;
    }
}