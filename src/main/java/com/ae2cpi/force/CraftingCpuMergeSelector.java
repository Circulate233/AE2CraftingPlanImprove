package com.ae2cpi.force;

import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.security.IActionSource;
import appeng.me.cluster.implementations.CraftingCPUCluster;

public final class CraftingCpuMergeSelector {
    private CraftingCpuMergeSelector() {
    }

    public static CraftingCPUCluster findBest(
            Iterable<CraftingCPUCluster> cpus, ICraftingPlan plan,
            IActionSource source) {
        if (!ForceCraftingPlanView.canSubmit(plan, true)) {
            return null;
        }

        CraftingCPUCluster best = null;
        for (var cpu : cpus) {
            if (!cpu.isActive() || cpu.isDestroyed() || !cpu.canBeAutoSelectedFor(source)
                || !((ForceCraftingCpuCluster) (Object) cpu).ae2cpi$canMergeJob(plan)) {
                continue;
            }
            if (best == null || compare(cpu, best, source) < 0) {
                best = cpu;
            }
        }
        return best;
    }

    static int compare(
            CraftingCPUCluster first, CraftingCPUCluster second,
            IActionSource source) {
        int preferred = Boolean.compare(
            second.isPreferredFor(source), first.isPreferredFor(source));
        if (preferred != 0) {
            return preferred;
        }

        int processors = Integer.compare(second.getCoProcessors(), first.getCoProcessors());
        if (processors != 0) {
            return processors;
        }
        return Long.compare(first.getAvailableStorage(), second.getAvailableStorage());
    }
}
