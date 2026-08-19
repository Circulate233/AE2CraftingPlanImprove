package com.ae2cpi.mixins.patternprovider;

import appeng.helpers.patternprovider.PatternProviderLogicHost;
import appeng.menu.AEBaseMenu;
import appeng.menu.implementations.PatternProviderMenu;
import com.ae2cpi.upgrade.PatternProviderUpgradeHost;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MenuType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PatternProviderMenu.class)
public abstract class PatternProviderMenuMixin extends AEBaseMenu {
    protected PatternProviderMenuMixin(MenuType<?> menuType, int id, Inventory playerInventory, Object host) {
        super(menuType, id, playerInventory, host);
    }

    @Inject(method = "<init>", at = @At("TAIL"), require = 1)
    private void ae2cpi$addUpgradeSlot(MenuType<? extends PatternProviderMenu> menuType, int id,
                                       Inventory playerInventory, PatternProviderLogicHost host, CallbackInfo ci) {
        if (host instanceof PatternProviderUpgradeHost upgradeHost) {
            this.setupUpgrades(upgradeHost.ae2cpi$getUpgrades());
        }
    }
}
