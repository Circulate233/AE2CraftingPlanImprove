package com.ae2cpi;

import com.ae2cpi.items.ForceCraftingCardItem;
import com.ae2cpi.items.PseudoCraftingCardItem;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class AE2CPIItems {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(AE2CraftingPlanImprove.MODID);

    public static final DeferredItem<Item> PSEUDO_CRAFTING_CARD = ITEMS.registerItem(
        "pseudo_crafting_card", PseudoCraftingCardItem::new);

    public static final DeferredItem<Item> FORCE_CRAFTING_CARD = ITEMS.registerItem(
        "force_crafting_card", ForceCraftingCardItem::new);

    private AE2CPIItems() {
    }
}
