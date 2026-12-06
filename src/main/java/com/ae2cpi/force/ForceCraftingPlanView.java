package com.ae2cpi.force;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.crafting.TemporaryProviderPlan;
import java.util.List;
import java.util.Map;

public record ForceCraftingPlanView(ICraftingPlan delegate, KeyCounter waitingFor)
    implements ICraftingPlan, TemporaryProviderPlan {

    public ForceCraftingPlanView {
        var copy = new KeyCounter();
        KeyCounterOps.addAll(copy, delegate.emittedItems());
        KeyCounterOps.addAll(copy, waitingFor);
        waitingFor = copy;
    }

    public static boolean canSubmit(ICraftingPlan plan, boolean forceStart) {
        return plan.missingItems().isEmpty() ? !plan.simulation() : forceStart;
    }

    @Override
    public GenericStack finalOutput() {
        return delegate.finalOutput();
    }

    @Override
    public long bytes() {
        return delegate.bytes();
    }

    @Override
    public boolean simulation() {
        return false; // The CPU receives this view only after the force submission has prepared its inputs.
    }

    @Override
    public boolean multiplePaths() {
        return delegate.multiplePaths();
    }

    @Override
    public KeyCounter usedItems() {
        return new KeyCounter();
    }

    @Override
    public KeyCounter missingItems() {
        return new KeyCounter();
    }

    @Override
    public KeyCounter emittedItems() {
        return waitingFor;
    }

    @Override
    public Map<IPatternDetails, Long> patternTimes() {
        return delegate.patternTimes();
    }

    @Override
    public List<ICraftingProvider> ae2cpi$temporaryProviders() {
        return delegate instanceof TemporaryProviderPlan plan ? plan.ae2cpi$temporaryProviders() : List.of();
    }
}
