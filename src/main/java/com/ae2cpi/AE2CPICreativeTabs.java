package com.ae2cpi;

import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class AE2CPICreativeTabs {
    public static final DeferredRegister<CreativeModeTab> CREATIVE_TABS =
        DeferredRegister.create(Registries.CREATIVE_MODE_TAB, AE2CraftingPlanImprove.MODID);

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> MAIN = CREATIVE_TABS.register("main",
        () -> CreativeModeTab.builder()
            .title(Component.translatable("itemGroup.ae2cpi"))
            .icon(() -> new ItemStack(AE2CPIItems.PSEUDO_CRAFTING_CARD.get()))
            .displayItems((parameters, output) -> {
                output.accept(AE2CPIItems.PSEUDO_CRAFTING_CARD.get());
                output.accept(AE2CPIItems.FORCE_CRAFTING_CARD.get());
            })
            .build());

    private AE2CPICreativeTabs() {
    }
}
