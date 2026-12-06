package com.ae2cpi.crafting.graph;

import appeng.api.stacks.AEKey;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

final class CraftingGraphTopologyTest {
    @Test
    void componentsAndDependencyOrderAgreeWithReachabilityForEveryThreeNodeGraph() {
        var keys = List.of(mock(AEKey.class), mock(AEKey.class), mock(AEKey.class));
        for (int mask = 0; mask < 512; mask++) {
            var graph = new CraftingGraph();
            var nodes = new ObjectArrayList<CraftingGraphNode>(keys.size());
            var keyList = ListTraversal.randomAccess(keys);
            Object[] keyElements = ListTraversal.elements(keyList);
            for (int keyIndex = 0, keyCount = keyList.size(); keyIndex < keyCount; keyIndex++) {
                var key = ListTraversal.get(keyList, keyElements, keyIndex);
                nodes.add(addNode(graph, key));
            }
            boolean[][] reachable = new boolean[3][3];
            var nodesList = nodes;
            Object[] nodesElements = nodesList.elements();
            for (int i = 0; i < 3; i++) {
                var nodesList2 = nodes;
                Object[] nodesElements2 = nodesList2.elements();
                for (int j = 0; j < 3; j++) {
                    if ((mask & (1 << (3 * i + j))) != 0) {
                        connect(((CraftingGraphNode) nodesElements[i]), ((CraftingGraphNode) nodesElements2[j]));
                        reachable[i][j] = true;
                    }
                }
            }
            for (int via = 0; via < 3; via++) {
                for (int i = 0; i < 3; i++) {
                    for (int j = 0; j < 3; j++) {
                        reachable[i][j] |= reachable[i][via] && reachable[via][j];
                    }
                }
            }
            var topology = graph.getTopology();
            var order = topology.getTopologicalOrder();
            assertEquals(3, order.size());
            assertEquals(Integer.bitCount(mask), graph.getEdgeCount());
            var nodesList3 = nodes;
            Object[] nodesElements3 = nodesList3.elements();
            for (int i = 0; i < 3; i++) {
                var source = ((CraftingGraphNode) nodesElements3[i]);
                assertEquals(reachable[i][i], topology.isCyclic(source), "graph mask " + mask);
                var nodesList4 = nodes;
                Object[] nodesElements4 = nodesList4.elements();
                for (int j = 0; j < 3; j++) {
                    var target = ((CraftingGraphNode) nodesElements4[j]);
                    if (i != j && topology.isCondensed()) {
                        assertEquals(reachable[i][j] && reachable[j][i],
                            topology.getComponentId(source) == topology.getComponentId(target), "graph mask " + mask);
                    }
                    if (reachable[i][j] && !reachable[j][i]) {
                        assertTrue(order.indexOf(source) < order.indexOf(target), "graph mask " + mask);
                    }
                }
            }
        }
    }

    @Test
    void deepRingUsesAnIterativeTraversalAndKeepsItsTopologyAcrossAttempts() {
        var graph = new CraftingGraph();
        var first = addNode(graph, mock(AEKey.class));
        var last = first;
        for (int i = 1; i < 4096; i++) {
            var next = addNode(graph, mock(AEKey.class));
            connect(last, next);
            last = next;
        }
        connect(last, first);
        var topology = graph.getTopology();
        assertEquals(1, topology.getComponents().size());
        assertEquals(4096, topology.getComponents().getFirst().nodes().size());
        graph.resetForReuse();
        assertSame(topology, graph.getTopology());
    }

    private static CraftingGraphNode addNode(CraftingGraph graph, AEKey key) {
        var node = new CraftingGraphNode(key, null, List.of(), 1);
        graph.putNode(new CraftingGraph.NodeKey(key, null), node);
        return node;
    }

    private static void connect(CraftingGraphNode consumer, CraftingGraphNode producer) {
        consumer.addInput(new CraftingGraphEdge(producer.getWhat(), 1, producer, false));
        producer.addParent(consumer);
    }
}
