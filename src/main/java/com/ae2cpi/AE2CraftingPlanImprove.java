package com.ae2cpi;

import appeng.api.upgrades.Upgrades;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEParts;
import com.ae2cpi.network.AE2CpiNetwork;
import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import org.slf4j.Logger;

@Mod(AE2CraftingPlanImprove.MODID)
public final class AE2CraftingPlanImprove {
    public static final String MODID = "ae2cpi";
    public static final Logger LOGGER = LogUtils.getLogger();

    public AE2CraftingPlanImprove(IEventBus modEventBus, ModContainer modContainer) {
        AE2CPIItems.ITEMS.register(modEventBus);
        AE2CPICreativeTabs.CREATIVE_TABS.register(modEventBus);
        modContainer.registerConfig(ModConfig.Type.COMMON, Config.SPEC);
        modEventBus.addListener(AE2CpiNetwork::register);
        modEventBus.addListener(this::commonSetup);
    }

    private void commonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            Upgrades.add(AE2CPIItems.PSEUDO_CRAFTING_CARD.get(), AEBlocks.PATTERN_PROVIDER, 1);
            Upgrades.add(AE2CPIItems.PSEUDO_CRAFTING_CARD.get(), AEParts.PATTERN_PROVIDER, 1);
            Upgrades.add(AE2CPIItems.FORCE_CRAFTING_CARD.get(), AEBlocks.INTERFACE, 1);
            Upgrades.add(AE2CPIItems.FORCE_CRAFTING_CARD.get(), AEParts.INTERFACE, 1);
            Upgrades.add(AE2CPIItems.FORCE_CRAFTING_CARD.get(), AEParts.EXPORT_BUS, 1);
            Upgrades.add(AE2CPIItems.FORCE_CRAFTING_CARD.get(), AEParts.LEVEL_EMITTER, 1);
        });
    }
}
