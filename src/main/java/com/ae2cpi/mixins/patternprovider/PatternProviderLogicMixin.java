package com.ae2cpi.mixins.patternprovider;

import appeng.api.crafting.IPatternDetails;
import appeng.helpers.patternprovider.PatternProviderLogic;
import appeng.helpers.patternprovider.PatternProviderLogicHost;
import com.ae2cpi.AE2CPIItems;
import com.ae2cpi.crafting.PseudoPatternDetails;
import com.ae2cpi.upgrade.PatternProviderUpgradeHost;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(PatternProviderLogic.class)
public abstract class PatternProviderLogicMixin {
    @Final
    @Shadow
    private PatternProviderLogicHost host;

    @Inject(method = "getAvailablePatterns", at = @At("RETURN"), cancellable = true, require = 1)
    private void ae2cpi$wrapProcessingPatterns(CallbackInfoReturnable<List<IPatternDetails>> cir) {
        if (this.host instanceof PatternProviderUpgradeHost upgradeHost
            && upgradeHost.ae2cpi$getUpgrades().isInstalled(AE2CPIItems.PSEUDO_CRAFTING_CARD.get())) {
            cir.setReturnValue(cir.getReturnValue().stream().map(PseudoPatternDetails::wrap).toList());
        }
    }

    @ModifyVariable(method = "pushPattern", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 1)
    private IPatternDetails ae2cpi$unwrapPatternBeforePush(IPatternDetails patternDetails) {
        return PseudoPatternDetails.unwrap(patternDetails);
    }
}
