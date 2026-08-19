package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

final class CraftBranchFailureTest {
    @Test
    void explicitNoNetOutputBecomesCalculationFailure() {
        var key = mock(AEKey.class);
        var branch = new CraftBranchFailure(key, 2, "ae2cpi.crafting_no_net_output");
        var failure = branch.asCalculationFailure();

        assertTrue(branch.hasExplicitMessageKey());
        assertEquals(key, branch.what());
        assertEquals(2, branch.howMany());
        assertEquals("ae2cpi.crafting_no_net_output",
            failure.getLocalizedMessageComponent().getString());
    }

    @Test
    void errorTextFindsFailureThroughExecutionAndRuntimeWrappers() {
        var failure = new CraftingCalculationFailure(
            Component.translatable(
                "ae2cpi.crafting_no_net_output"));
        var wrapped = new ExecutionException(new RuntimeException(failure));

        assertEquals("ae2cpi.crafting_no_net_output",
            CraftingCalculationFailure.getCraftingErrorText(wrapped).getString());
    }

    @Test
    void errorTextUsesNoPlanForUnknownFailure() {
        assertEquals("ae2cpi.crafting_no_plan",
            CraftingCalculationFailure.getCraftingErrorText(
                new ExecutionException(new IllegalStateException("boom"))).getString());
    }

    @Test
    void errorTextHandlesDirectFailure() {
        var failure = new CraftingCalculationFailure(
            Component.translatable("ae2cpi.crafting_no_net_output"));

        assertEquals("ae2cpi.crafting_no_net_output",
            CraftingCalculationFailure.getCraftingErrorText(failure).getString());
    }

    @Test
    void genericFailureUsesNoPlanKey() {
        var branch = new CraftBranchFailure(mock(AEKey.class), 1);

        assertFalse(branch.hasExplicitMessageKey());
        assertEquals("ae2cpi.crafting_no_plan",
            branch.asCalculationFailure().getLocalizedMessageComponent().getString());
    }
}
