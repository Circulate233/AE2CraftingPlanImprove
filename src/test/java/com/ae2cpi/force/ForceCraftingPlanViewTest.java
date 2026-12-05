package com.ae2cpi.force;

import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.TemporaryProviderPlan;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class ForceCraftingPlanViewTest {
    @Test
    void movesPreparedInputsOutOfVanillaExtractionAndAddsMissingToWaitingFor() {
        var emittedKey = mock(AEKey.class);
        var missingKey = mock(AEKey.class);
        var emitted = new KeyCounter();
        emitted.add(emittedKey, 3);
        var remainingMissing = new KeyCounter();
        remainingMissing.add(missingKey, 5);
        var delegate = mock(ICraftingPlan.class);
        when(delegate.emittedItems()).thenReturn(emitted);

        var view = new ForceCraftingPlanView(delegate, remainingMissing);

        assertEquals(0, view.usedItems().get(emittedKey));
        assertEquals(0, view.missingItems().get(missingKey));
        assertEquals(3, view.emittedItems().get(emittedKey));
        assertEquals(5, view.emittedItems().get(missingKey));
        assertEquals(3, emitted.get(emittedKey));
        assertEquals(0, emitted.get(missingKey));
        assertNotSame(emitted, view.emittedItems());
    }

    @Test
    void onlyExplicitForceCanSubmitAMissingMaterialSimulation() {
        var missing = new KeyCounter();
        var key = mock(AEKey.class);
        var plan = mock(ICraftingPlan.class);
        when(plan.missingItems()).thenReturn(missing);
        when(plan.emittedItems()).thenReturn(new KeyCounter());
        when(plan.simulation()).thenReturn(true);
        assertFalse(ForceCraftingPlanView.canSubmit(plan, true));

        missing.add(key, 1);
        assertFalse(ForceCraftingPlanView.canSubmit(plan, false));
        assertTrue(ForceCraftingPlanView.canSubmit(plan, true));
        assertFalse(new ForceCraftingPlanView(plan, missing).simulation());
    }

    @Test
    void preservesTemporaryProvidersFromTheOriginalPlan() {
        var provider = mock(ICraftingProvider.class);
        var delegate = mock(TemporaryPlan.class);
        when(delegate.emittedItems()).thenReturn(new KeyCounter());
        when(delegate.ae2cpi$temporaryProviders()).thenReturn(List.of(provider));

        var view = new ForceCraftingPlanView(delegate, new KeyCounter());

        assertEquals(List.of(provider), view.ae2cpi$temporaryProviders());
    }

    private interface TemporaryPlan extends ICraftingPlan, TemporaryProviderPlan {
    }
}
