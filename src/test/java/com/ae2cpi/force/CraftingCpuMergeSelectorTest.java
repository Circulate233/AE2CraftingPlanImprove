package com.ae2cpi.force;

import appeng.api.networking.security.IActionSource;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class CraftingCpuMergeSelectorTest {
    private final IActionSource source = mock(IActionSource.class);

    @Test
    void preferredCpuWinsBeforeCapacityOrdering() {
        var ordinary = cpu(false, 64, 1);
        var preferred = cpu(true, 1, 4096);

        assertTrue(CraftingCpuMergeSelector.compare(preferred, ordinary, source) < 0);
    }

    @Test
    void mergeSelectionAlwaysPrioritizesMoreCoProcessors() {
        var slow = cpu(false, 1, 1);
        var fast = cpu(false, 8, 4096);

        assertTrue(CraftingCpuMergeSelector.compare(fast, slow, source) < 0);
    }

    @Test
    void smallerStorageWinsWhenCoProcessorsMatch() {
        var large = cpu(false, 4, 4096);
        var small = cpu(false, 4, 1024);

        assertTrue(CraftingCpuMergeSelector.compare(small, large, source) < 0);
    }

    private CraftingCPUCluster cpu(boolean preferred, int coProcessors, long storage) {
        var cpu = mock(CraftingCPUCluster.class);
        when(cpu.isPreferredFor(source)).thenReturn(preferred);
        when(cpu.getCoProcessors()).thenReturn(coProcessors);
        when(cpu.getAvailableStorage()).thenReturn(storage);
        return cpu;
    }
}
