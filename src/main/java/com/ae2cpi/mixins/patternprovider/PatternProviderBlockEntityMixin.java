package com.ae2cpi.mixins.patternprovider;

import appeng.api.upgrades.IUpgradeInventory;
import appeng.api.upgrades.IUpgradeableObject;
import appeng.api.upgrades.UpgradeInventories;
import appeng.blockentity.crafting.PatternProviderBlockEntity;
import appeng.core.definitions.AEBlocks;
import appeng.helpers.patternprovider.PatternProviderLogic;
import com.ae2cpi.upgrade.PatternProviderUpgradeHost;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(PatternProviderBlockEntity.class)
public abstract class PatternProviderBlockEntityMixin implements IUpgradeableObject, PatternProviderUpgradeHost {
    @Unique
    private static final String AE2CPI_UPGRADES_TAG = "ae2cpi:upgrades";

    @Final
    @Shadow
    protected PatternProviderLogic logic;

    @Unique
    private IUpgradeInventory ae2cpi$upgrades;

    @Unique
    private IUpgradeInventory ae2cpi$upgrades() {
        if (this.ae2cpi$upgrades == null) {
            this.ae2cpi$upgrades = UpgradeInventories.forMachine(
                AEBlocks.PATTERN_PROVIDER, 1, this::ae2cpi$onUpgradesChanged);
        }
        return this.ae2cpi$upgrades;
    }

    @Unique
    private void ae2cpi$onUpgradesChanged() {
        ((PatternProviderBlockEntity) (Object) this).setChanged();
        this.logic.updatePatterns();
    }

    @Override
    public IUpgradeInventory getUpgrades() {
        return this.ae2cpi$upgrades();
    }

    @Override
    public IUpgradeInventory ae2cpi$getUpgrades() {
        return this.ae2cpi$upgrades();
    }

    @Inject(method = "saveAdditional", at = @At("TAIL"), require = 1)
    private void ae2cpi$saveUpgrades(CompoundTag data, HolderLookup.Provider registries, CallbackInfo ci) {
        this.ae2cpi$upgrades().writeToNBT(data, AE2CPI_UPGRADES_TAG, registries);
    }

    @Inject(method = "loadTag", at = @At("TAIL"), require = 1)
    private void ae2cpi$loadUpgrades(CompoundTag data, HolderLookup.Provider registries, CallbackInfo ci) {
        this.ae2cpi$upgrades().readFromNBT(data, AE2CPI_UPGRADES_TAG, registries);
    }

    @Inject(method = "addAdditionalDrops", at = @At("TAIL"), require = 1)
    private void ae2cpi$dropUpgrades(Level level, BlockPos pos, List<ItemStack> drops, CallbackInfo ci) {
        for (var stack : this.ae2cpi$upgrades()) {
            drops.add(stack);
        }
    }

    @Inject(method = "clearContent", at = @At("TAIL"), require = 1)
    private void ae2cpi$clearUpgrades(CallbackInfo ci) {
        this.ae2cpi$upgrades().clear();
    }
}
