package com.ae2cpi.crafting;

import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingProvider;
import org.jetbrains.annotations.Nullable;

import java.util.List;

public interface TemporaryProviderPlan {
    List<ICraftingProvider> ae2cpi$temporaryProviders();

    static @Nullable TemporaryPseudoCraftingProvider placeholder(ICraftingPlan plan) {
        if (plan instanceof TemporaryProviderPlan temporary) {
            for (var provider : temporary.ae2cpi$temporaryProviders()) {
                if (provider instanceof TemporaryPseudoCraftingProvider placeholder
                    && plan.patternTimes().containsKey(placeholder.pattern())
                    && plan.finalOutput().what().matches(placeholder.pattern().getPrimaryOutput())) return placeholder;
            }
        }
        return null;
    }
}
