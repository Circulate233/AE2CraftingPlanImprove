package com.ae2cpi.crafting;

import com.ae2cpi.crafting.graph.CraftingGraphDisplaySnapshot;

import java.util.Optional;

/**
 * Immutable metadata materialized only when a caller requests plan details.
 */
public record CraftingPlanMetadata(
    Optional<CraftingGraphDisplaySnapshot> graph,
    CraftingAttemptMetrics.Snapshot metrics) {
}
