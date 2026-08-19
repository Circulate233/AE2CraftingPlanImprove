package com.ae2cpi.temporary;

import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.networking.security.IActionSource;
import com.ae2cpi.crafting.TemporaryPseudoCraftingProvider;

import java.util.Objects;

public record TemporaryPseudoCraftingRequester(
    ICraftingSimulationRequester delegate,
    TemporaryPseudoCraftingProvider provider) implements ICraftingSimulationRequester {

    public TemporaryPseudoCraftingRequester {
        Objects.requireNonNull(delegate, "delegate");
        Objects.requireNonNull(provider, "provider");
    }

    @Override
    public IActionSource getActionSource() {
        return delegate.getActionSource();
    }
}
