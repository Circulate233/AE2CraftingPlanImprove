package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import com.ae2cpi.temporary.TemporaryPseudoCraftingRequester;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class TemporaryPseudoCraftingRequesterTest {
    @Test
    void exposesServerOwnedProviderAndPatternThroughCompatibilityRegistry() {
        var pattern = mock(IPatternDetails.class);
        var provider = mock(TemporaryPseudoCraftingProvider.class);
        when(provider.pattern()).thenReturn(pattern);
        ICraftingSimulationRequester delegate = () -> null;
        var requester = new TemporaryPseudoCraftingRequester(delegate, provider);

        assertSame(provider, CraftingCompatibilityRegistry.additionalProviders(requester).getFirst());
        assertSame(pattern, CraftingCompatibilityRegistry.additionalPatterns(requester).getFirst());
        assertSame(delegate.getActionSource(), requester.getActionSource());
    }
}
