package com.ae2cpi.mixins.temporary;

import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.storage.ITerminalHost;
import appeng.menu.AEBaseMenu;
import appeng.menu.MenuOpener;
import appeng.menu.me.crafting.CraftConfirmMenu;
import appeng.menu.me.items.CraftingTermMenu;
import com.ae2cpi.crafting.TemporaryPseudoCraftingProvider;
import com.ae2cpi.temporary.TemporaryPseudoCraftConfirmMenu;
import com.ae2cpi.temporary.TemporaryPseudoCraftingTermMenu;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MenuType;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(CraftingTermMenu.class)
public abstract class CraftingTermMenuMixin extends AEBaseMenu implements TemporaryPseudoCraftingTermMenu {
    protected CraftingTermMenuMixin(MenuType<?> menuType, int id, Inventory inventory, Object host) {
        super(menuType, id, inventory, host);
    }

    @Override
    public boolean ae2cpi$startTemporaryPseudoCrafting(TemporaryPseudoCraftingProvider provider) {
        var self = (CraftingTermMenu) (Object) this;
        if (!(self.getPlayer() instanceof ServerPlayer player)
            || !self.isValidMenu()
            || self.getGridNode() == null
            || self.getGridNode().getGrid() == null
            || !(self.getTarget() instanceof ITerminalHost)
            || self.getLocator() == null
            || !MenuOpener.open(CraftConfirmMenu.TYPE, player, self.getLocator())) {
            return false;
        }

        if (!(player.containerMenu instanceof CraftConfirmMenu confirmMenu)) {
            return false;
        }
        ((TemporaryPseudoCraftConfirmMenu) confirmMenu).ae2cpi$setTemporaryPseudoCraftingProvider(provider);
        var output = provider.pattern().getOutputs().getFirst();
        if (!confirmMenu.planJob(output.what(), Math.toIntExact(output.amount()),
            CalculationStrategy.REPORT_MISSING_ITEMS)) {
            ((TemporaryPseudoCraftConfirmMenu) confirmMenu).ae2cpi$setTemporaryPseudoCraftingProvider(null);
            confirmMenu.setValidMenu(false);
            return false;
        }
        confirmMenu.broadcastChanges();
        return true;
    }
}
