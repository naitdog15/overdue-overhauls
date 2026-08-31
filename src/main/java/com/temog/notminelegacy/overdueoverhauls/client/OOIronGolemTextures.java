package com.temog.notminelegacy.overdueoverhauls.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.resources.ResourceLocation;

public final class OOIronGolemTextures {
    private static final ResourceLocation STAGE_1_STAINLESS =
            texture("iron_golem_stage_1_stainless");
    private static final ResourceLocation STAGE_2_WEATHERED =
            texture("iron_golem_stage_2_weathered");
    private static final ResourceLocation STAGE_2_WEATHERED_NO_GROWTH =
            texture("iron_golem_stage_2_weathered_no_growth");
    private static final ResourceLocation STAGE_3_CURRENT =
            texture("iron_golem_stage_3_current");
    private static final ResourceLocation STAGE_3_VINELESS =
            texture("iron_golem_stage_3_vineless");
    private static final ResourceLocation STAGE_4_MOSSED =
            texture("iron_golem_stage_4_mossed");
    private static final ResourceLocation STAGE_4_MOSSED_VINELESS =
            texture("iron_golem_stage_4_mossed_vineless");
    private static final ResourceLocation STAGE_5_OVERGROWN_CRACKED =
            texture("iron_golem_stage_5_overgrown_cracked");
    private static final ResourceLocation STAGE_5_OVERGROWN_CRACKED_VINELESS =
            texture("iron_golem_stage_5_overgrown_cracked_vineless");
    private static final ResourceLocation VINES_STAGE_2 =
            texture("iron_golem_vines_stage_2");
    private static final ResourceLocation VINES_STAGE_3 =
            texture("iron_golem_vines_stage_3");
    private static final ResourceLocation VINES_STAGE_4 =
            texture("iron_golem_vines_stage_4");
    private static final ResourceLocation VINES_STAGE_5 =
            texture("iron_golem_vines_stage_5");

    private static final ResourceLocation[] BARE_STAGES = {
            STAGE_1_STAINLESS,
            STAGE_2_WEATHERED_NO_GROWTH,
            STAGE_3_VINELESS,
            STAGE_4_MOSSED_VINELESS,
            STAGE_5_OVERGROWN_CRACKED_VINELESS
    };
    private static final ResourceLocation[] GROWN_STAGES = {
            STAGE_1_STAINLESS,
            STAGE_2_WEATHERED,
            STAGE_3_CURRENT,
            STAGE_4_MOSSED,
            STAGE_5_OVERGROWN_CRACKED
    };
    private static final ResourceLocation[] VINE_OVERLAYS = {
            VINES_STAGE_2,
            VINES_STAGE_3,
            VINES_STAGE_4,
            VINES_STAGE_5
    };

    private OOIronGolemTextures() {
    }

    public static ResourceLocation baseTexture(int stage, int vineLevel) {
        int index = Math.max(1, Math.min(stage, BARE_STAGES.length)) - 1;
        ResourceLocation[] stages = vineLevel <= 0 ? BARE_STAGES : GROWN_STAGES;
        return stages[index];
    }

    public static ResourceLocation vineOverlay(int vineLevel) {
        if (vineLevel <= 0) {
            return null;
        }
        int index = Math.min(vineLevel, VINE_OVERLAYS.length) - 1;
        return VINE_OVERLAYS[index];
    }

    private static ResourceLocation texture(String name) {
        return ResourceLocation.fromNamespaceAndPath(OverdueOverhauls.MODID,
                "textures/entity/iron_golem/" + name + ".png");
    }
}
