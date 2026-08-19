package com.ae2cpi.force;

import appeng.api.upgrades.IUpgradeInventory;
import appeng.core.definitions.AEItems;
import com.ae2cpi.AE2CPIItems;

public final class ForceCraftingCards {
    private ForceCraftingCards() {
    }

    public static boolean isCraftingEnabled(IUpgradeInventory upgrades) {
        return upgrades.isInstalled(AEItems.CRAFTING_CARD)
            || upgrades.isInstalled(AE2CPIItems.FORCE_CRAFTING_CARD.get());
    }

    public static boolean isForceCraftingEnabled(IUpgradeInventory upgrades) {
        return upgrades.isInstalled(AE2CPIItems.FORCE_CRAFTING_CARD.get());
    }
}
