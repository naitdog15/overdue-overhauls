package com.temog.notminelegacy.overdueoverhauls;

import com.temog.notminelegacy.overdueoverhauls.aquatic.TropicalFishDolphinGuidanceConfig;
import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;
import com.temog.notminelegacy.overdueoverhauls.config.IronGolemDecayConfig;
import com.temog.notminelegacy.overdueoverhauls.config.LuckXpConfig;
import com.temog.notminelegacy.overdueoverhauls.config.ReachEnchantConfig;
import com.temog.notminelegacy.overdueoverhauls.enchant.MendingProviderHooks;
import com.temog.notminelegacy.overdueoverhauls.enchant.ReachEnchantHooks;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import com.temog.notminelegacy.overdueoverhauls.registry.OOBlocks;
import com.temog.notminelegacy.overdueoverhauls.registry.OOAttributes;
import com.temog.notminelegacy.overdueoverhauls.registry.OOEnchantments;
import com.temog.notminelegacy.overdueoverhauls.registry.OOEntities;
import com.temog.notminelegacy.overdueoverhauls.registry.OOItems;
import com.temog.notminelegacy.overdueoverhauls.registry.OORecipes;
import com.temog.notminelegacy.overdueoverhauls.registry.OOMenus;
import com.temog.notminelegacy.overdueoverhauls.registry.OOSounds;

import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Items;
import com.temog.notminelegacy.overdueoverhauls.compat.WolfArmorEnchantHandler;
import com.temog.notminelegacy.overdueoverhauls.events.DonkeyChestHandler;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

@Mod(OverdueOverhauls.MODID)
public class OverdueOverhauls {

    public static final String MODID = "overdueoverhauls";
    private static final Logger LOGGER = LogUtils.getLogger();

    @SuppressWarnings("removal")
    public OverdueOverhauls() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();

        OOBlocks.register(modEventBus);
        OOItems.register(modEventBus);
        OORecipes.register(modEventBus);
        OOEntities.register(modEventBus);
        OOSounds.register(modEventBus);
        OOMenus.register(modEventBus);
        OOEnchantments.register(modEventBus);
        OOAttributes.register(modEventBus);

        modEventBus.addListener(this::commonSetup);
        // Lets other modules widen Reach's targets over InterModComms (see ReachEnchantHooks).
        modEventBus.addListener(ReachEnchantHooks::onInterModProcess);
        // Lets other modules add pet armor to the Mending pass over InterModComms (see MendingProviderHooks).
        modEventBus.addListener(MendingProviderHooks::onInterModProcess);

        // Minecart overhaul config + network
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON,
                MinecartOverhaulConfig.SPEC, "overdueoverhauls-minecart.toml");
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON,
            TropicalFishDolphinGuidanceConfig.SPEC, "overdueoverhauls-tropical-fish-dolphin-guidance.toml");
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON,
                ArmorEnchantConfig.SPEC, "overdueoverhauls-armor-enchanting.toml");
        // Invalidates ArmorEnchantConfig's parsed-category cache on (re)load, so an in-game config
        // edit takes effect without a restart. Registered here rather than from that class's own
        // static initializer: FMLJavaModLoadingContext is only valid inside mod loading, and the
        // horse/wolf armor mixins reference ArmorEnchantConfig too, so a static-init self-register
        // would hard-fail the whole config class if anything ever read a value before this point.
        modEventBus.addListener(ArmorEnchantConfig::onConfigLoad);
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON,
                IronGolemDecayConfig.SPEC, "overdueoverhauls-iron-golem-decay.toml");
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON,
                LuckXpConfig.SPEC, "overdueoverhauls-luck-xp.toml");
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON,
                ReachEnchantConfig.SPEC, "overdueoverhauls-reach-enchant.toml");
        MinecartNetwork.register();

        if (ModList.get().isLoaded("vanillabackport")) {
            WolfArmorEnchantHandler.register();
            LOGGER.debug("[OverdueOverhauls] VanillaBackport wolf armor enchant handler registered");
        }

        // Donkey/mule chest QOL: shears-removal + different-chest swap. Vanilla
        // feature (always on); Quark-variant awareness degrades gracefully.
        DonkeyChestHandler.register();

        modEventBus.addListener(this::addCreativeTabItems);

        MinecraftForge.EVENT_BUS.register(this);

        LOGGER.info("[OverdueOverhauls] Initialized — Glow Ink Sac + Minecart overhaul active");
    }

    private void commonSetup(FMLCommonSetupEvent event) {
    }

    private void addCreativeTabItems(BuildCreativeModeTabContentsEvent event) {
        // Add glow torch after soul torches in the functional blocks tab
        if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            event.accept(OOBlocks.GLOW_TORCH_ITEM.get());
        }
        // Add blast furnace minecart to the transportation tab alongside other minecarts
        if (event.getTabKey() == CreativeModeTabs.REDSTONE_BLOCKS) {
            event.accept(OOEntities.BLAST_FURNACE_MINECART_ITEM.get());
        }
    }
}