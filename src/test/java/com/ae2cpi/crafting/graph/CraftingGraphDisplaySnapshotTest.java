package com.ae2cpi.crafting.graph;

import appeng.api.stacks.AEKey;
import com.ae2cpi.crafting.CraftingAttemptMetrics;
import com.ae2cpi.crafting.CraftingPlanDisplay;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CraftingGraphDisplaySnapshotTest {
    @Test
    void metadataRetainsPlanningValuesAfterCachedGraphReset() throws Exception {
        var output = Mockito.mock(AEKey.class);
        Mockito.when(output.getPrimaryKey()).thenReturn(output);
        var graph = new CraftingGraph();
        var root = new CraftingGraphNode(output, null, List.of(), 1);
        root.setDemandAmount(12);
        root.setCraftTimes(12);
        graph.putNode(new CraftingGraph.NodeKey(output, null), root);
        graph.setRootNode(root);

        var builder = CraftingGraphDisplaySnapshot.builder(graph);
        builder.setRequestedAmount(12);
        builder.freezePlanningState();

        graph.resetForReuse();
        root.setDemandAmount(4);
        root.setCraftTimes(4);

        var metadata = new CraftingPlanDisplay(builder, new CraftingAttemptMetrics(), null)
            .requestMetadata().get(5, TimeUnit.SECONDS);
        var snapshot = metadata.graph().orElseThrow();
        var node = snapshot.nodes().getFirst();
        assertEquals(12, node.demandAmount());
        assertEquals(12, node.craftTimes());
    }

    @Test
    void metadataRetainsCycleSeedAndReserveAfterCachedGraphReset() throws Exception {
        var rootWhat = Mockito.mock(AEKey.class);
        Mockito.when(rootWhat.getPrimaryKey()).thenReturn(rootWhat);
        var producerWhat = Mockito.mock(AEKey.class);
        Mockito.when(producerWhat.getPrimaryKey()).thenReturn(producerWhat);
        var graph = new CraftingGraph();
        var root = new CraftingGraphNode(rootWhat, null, List.of(), 1);
        var producer = new CraftingGraphNode(producerWhat, null, List.of(), 1);
        var edge = new CraftingGraphEdge(producerWhat, 2, producer, false);
        edge.markCycleCut(12);
        edge.recordSeedResult(7, 5);
        edge.setReserveDemand(9);
        root.addInput(edge);
        graph.putNode(new CraftingGraph.NodeKey(rootWhat, null), root);
        graph.putNode(new CraftingGraph.NodeKey(producerWhat, null), producer);
        graph.setRootNode(root);

        var builder = CraftingGraphDisplaySnapshot.builder(graph);
        builder.setRequestedAmount(12);
        builder.freezePlanningState();

        graph.resetForReuse();

        var metadata = new CraftingPlanDisplay(builder, new CraftingAttemptMetrics(), null)
            .requestMetadata().get(5, TimeUnit.SECONDS);
        var edgeSnapshot = metadata.graph().orElseThrow().nodes().getFirst().inputs().getFirst();
        assertTrue(edgeSnapshot.cycleCut());
        assertEquals(12, edgeSnapshot.seedRequired());
        assertEquals(7, edgeSnapshot.seedAllocated());
        assertEquals(5, edgeSnapshot.seedMissing());
        assertEquals(9, edgeSnapshot.reserve());
    }
}
