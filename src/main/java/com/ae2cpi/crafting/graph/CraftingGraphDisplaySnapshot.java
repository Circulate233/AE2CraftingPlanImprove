package com.ae2cpi.crafting.graph;

import appeng.api.crafting.IPatternDetails;
import appeng.api.implementations.blockentities.PatternContainerGroup;
import appeng.api.stacks.AEKey;
import com.ae2cpi.crafting.CraftingTreeProcess;
import com.ae2cpi.crafting.execution.CraftingSupplierLocation;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Immutable graph execution decisions with deterministic display ownership for produced output.
 */
public record CraftingGraphDisplaySnapshot(AEKey rootWhat, long requestedAmount, List<Node> nodes) {
    public CraftingGraphDisplaySnapshot {
        // The node list is built once and never mutated afterwards; wrapping avoids a redundant copy.
        nodes = Collections.unmodifiableList(nodes);
    }

    public static Builder builder(CraftingGraph graph) {
        return new Builder(graph);
    }

    public static Builder fromTree(LocalDisplayFragment fragment) {
        var graph = new CraftingGraph();
        var root = new CraftingGraphNode(fragment.output(), null, List.of(), 1, false, true);
        graph.putNode(new CraftingGraph.NodeKey(fragment.output(), null), root);
        graph.setRootNode(root);
        root.setDemandAmount(fragment.amount());
        var builder = builder(graph);
        builder.recordNode(root);
        builder.recordLocalDisplay(root, fragment);
        builder.setRequestedAmount(fragment.amount());
        return builder;
    }

    public record Node(AEKey what, @Nullable IPatternDetails pattern, long outputPerCraft,
                       long demandAmount, long craftTimes, boolean executed, List<Edge> inputs,
                       List<PatternContainerGroup> machines,
                       Map<PatternContainerGroup, List<CraftingSupplierLocation>> machineLocations,
                       @Nullable LocalDisplayFragment localDisplay, long external, long missing,
                       int componentId, int componentOrder) {
        public Node {
            inputs = Collections.unmodifiableList(inputs);
            var copiedLocations = new Object2ObjectLinkedOpenHashMap<PatternContainerGroup, List<CraftingSupplierLocation>>();
            for (var machine : machines) {
                var locations = machineLocations.get(machine);
                if (locations != null && !locations.isEmpty()) {
                    copiedLocations.put(machine, locations);
                }
            }
            machines = Collections.unmodifiableList(machines);
            machineLocations = Object2ObjectMaps.unmodifiable(copiedLocations);
        }

        public Node(AEKey what, @Nullable IPatternDetails pattern, long outputPerCraft,
                    long demandAmount, long craftTimes, boolean executed, List<Edge> inputs) {
            this(what, pattern, outputPerCraft, demandAmount, craftTimes, executed, inputs, List.of(), Map.of(), null,
                0, 0, -1, -1);
        }
    }

    public record Edge(AEKey inputKey, long amountPerCraft, int producerIndex,
                       boolean cycleCut, long needed, long allocatedOutput,
                       long extractedExternal, long missing, long seedRequired,
                       long seedAllocated, long seedMissing, long reserve) {
        @SuppressWarnings("unused")
        public Edge(AEKey inputKey, long amountPerCraft, int producerIndex,
                    boolean cycleCut, long needed, long allocatedOutput,
                    long extractedExternal, long missing) {
            this(inputKey, amountPerCraft, producerIndex, cycleCut, needed, allocatedOutput,
                extractedExternal, missing, 0, 0, 0, 0);
        }
    }

    public static final class Builder {
        private static final EdgeResult EMPTY_EDGE_RESULT = EdgeResult.EMPTY;

        private final CraftingGraph graph;
        private final ObjectArrayList<CraftingGraphNode> orderedNodes = new ObjectArrayList<>();
        private final Reference2IntMap<CraftingGraphNode> indexes = new Reference2IntOpenHashMap<>();
        private final Reference2ObjectMap<CraftingGraphNode, Object2LongMap<AEKey>> remainingOutput =
            new Reference2ObjectOpenHashMap<>();
        private final ReferenceOpenHashSet<CraftingGraphNode> executed = new ReferenceOpenHashSet<>();
        private final Reference2ObjectMap<CraftingGraphNode, LocalDisplayFragment> localDisplays =
            new Reference2ObjectOpenHashMap<>();
        private final Reference2LongMap<CraftingGraphNode> nodeMissing = new Reference2LongOpenHashMap<>();
        private final Reference2LongMap<CraftingGraphNode> nodeExternal = new Reference2LongOpenHashMap<>();
        private final Reference2ObjectMap<CraftingGraphNode, NodePlan> nodePlans =
            new Reference2ObjectOpenHashMap<>();
        private final Reference2ObjectMap<CraftingGraphEdge, EdgeResult> edgeResults =
            new Reference2ObjectOpenHashMap<>();
        private final Reference2IntMap<CraftingGraphNode> componentOrder = new Reference2IntOpenHashMap<>();
        private long buildRequestedAmount;

        private Builder(CraftingGraph graph) {
            this.graph = graph;
            var root = graph.getRootNode();
            if (root == null) {
                throw new IllegalStateException("Graph has no root node");
            }
            indexes.defaultReturnValue(-1);
            componentOrder.defaultReturnValue(-1);
            collect(root);
        }

        void recordNode(CraftingGraphNode node) {
            recordPlanning(node);
            executed.add(node);
        }

        /**
         * Records planning fields while they still belong to this calculation. The graph cache clears these fields
         * before display metadata is requested, while the structural node and edge links remain immutable.
         */
        void recordPlanning(CraftingGraphNode node) {
            nodePlans.put(node, new NodePlan(node.getDemandAmount(), node.getCraftTimes()));
            for (var edge : node.getInputs()) {
                if (edge.cycleCut()) {
                    edgeResults.put(edge, EdgeResult.withPlanning(edge, edgeResults.get(edge)));
                }
            }
        }

        /**
         * Finalizes mutable planning values that may be refined after graph execution, such as recursive reserve
         * demand, without constructing the display source on the calculation thread.
         */
        public void freezePlanningState() {
            for (var node : orderedNodes) {
                recordPlanning(node);
            }
        }

        /**
         * Sets the final requested amount used when the display snapshot is later built on first GUI open.
         */
        public void setRequestedAmount(long requestedAmount) {
            this.buildRequestedAmount = requestedAmount;
        }

        void recordLocalDisplay(CraftingGraphNode node, LocalDisplayFragment display) {
            localDisplays.put(node, display);
        }

        void recordEdge(CraftingGraphEdge edge, long needed, long extracted) {
            long allocated = edge.cycleCut() ? 0 : consume(edge.producer(), edge.inputKey(), extracted);
            edgeResults.put(edge, EdgeResult.result(edge, needed, allocated, extracted - allocated, needed - extracted));
        }

        void recordRingInput(CraftingGraphEdge edge, long consumed, long seed, long fromStock) {
            edgeResults.put(edge, EdgeResult.result(edge, consumed, Math.max(0, consumed - seed), fromStock, seed - fromStock));
        }

        void recordInternalEdge(CraftingGraphEdge edge, long consumed) {
            consume(edge.producer(), edge.inputKey(), consumed);
            if (edge.cycleCut() && edge.seedMissing() > 0) {
                // Surface a component-local seed shortfall as a terminal leaf so it is claimed from the global
                // missing budget instead of disappearing from the display tree.
                edgeResults.put(edge, EdgeResult.result(edge, 0, 0, 0, edge.seedMissing()));
            } else {
                edgeResults.put(edge, EdgeResult.result(edge, 0, 0, 0, 0));
            }
        }

        void recordOutput(CraftingGraphNode node, AEKey key, long amount) {
            if (amount > 0) {
                var outputs = remainingOutput.computeIfAbsent(node,
                    ignored -> new Object2LongLinkedOpenHashMap<>());
                outputs.put(key, LongMath.saturatedAdd(outputs.getLong(key), amount));
            }
        }

        void recordMissing(CraftingGraphNode node, long amount) {
            if (amount > 0) nodeMissing.put(node, amount);
        }

        void recordExternal(CraftingGraphNode node, long amount) {
            if (amount > 0) nodeExternal.put(node, amount);
        }

        public CraftingGraphDisplaySource buildSource() {
            return buildSource(ignored -> new CraftingTreeProcess.MachineInfo(List.of(), Map.of()));
        }

        public CraftingGraphDisplaySource buildSource(
            Function<IPatternDetails, CraftingTreeProcess.MachineInfo> machineInfoResolver) {
            long requestedAmount = this.buildRequestedAmount;
            if (requestedAmount <= 0) {
                throw new IllegalStateException("Graph display source was built without a requested amount");
            }
            var topology = graph.getTopology();
            for (var component : topology.getComponents()) {
                var nodes = component.nodes();
                for (int i = 0, size = nodes.size(); i < size; i++) {
                    componentOrder.put(nodes.get(i), i);
                }
            }
            var sourceNodes = new ObjectArrayList<CraftingGraphDisplaySource.Node>(orderedNodes.size());
            for (var node : orderedNodes) {
                var edges = new ObjectArrayList<CraftingGraphDisplaySource.Edge>(node.getInputs().size());
                for (var edge : node.getInputs()) {
                    var result = edgeResults.get(edge);
                    if (result == null) result = EMPTY_EDGE_RESULT;
                    var producer = edge.producer();
                    edges.add(new CraftingGraphDisplaySource.Edge(edge.inputKey(), edge.amountPerCraft(),
                        producer == null ? -1 : indexes.getInt(producer), result.cycleCut, result.needed,
                        result.allocated, result.external, result.missing, result.seedRequired,
                        result.seedAllocated, result.seedMissing, result.reserve));
                }
                var plan = nodePlans.get(node);
                if (plan == null) plan = NodePlan.EMPTY;
                sourceNodes.add(new CraftingGraphDisplaySource.Node(node.getWhat(), node.getPattern(),
                    node.getOutputPerCraft(), plan.demand, plan.craftTimes, executed.contains(node),
                    edges, localDisplays.get(node), nodeExternal.getLong(node), nodeMissing.getLong(node),
                    topology.getComponentId(node), componentOrder.getInt(node)));
            }
            return new CraftingGraphDisplaySource(orderedNodes.getFirst().getWhat(), requestedAmount, sourceNodes,
                machineInfoResolver);
        }

        private long consume(@Nullable CraftingGraphNode producer, AEKey key, long amount) {
            if (producer == null || amount <= 0) return 0;
            var outputs = remainingOutput.get(producer);
            if (outputs == null) return 0;
            long available = outputs.getLong(key);
            long allocated = Math.min(available, amount);
            if (allocated == available) {
                outputs.removeLong(key);
                if (outputs.isEmpty()) remainingOutput.remove(producer);
            } else {
                outputs.put(key, available - allocated);
            }
            return allocated;
        }

        private void collect(CraftingGraphNode node) {
            if (indexes.containsKey(node)) return;
            indexes.put(node, orderedNodes.size());
            orderedNodes.add(node);
            for (var edge : node.getInputs()) {
                if (edge.producer() != null) collect(edge.producer());
            }
        }

        private record NodePlan(long demand, long craftTimes) {
            private static final NodePlan EMPTY = new NodePlan(0, 0);
        }

        private record EdgeResult(boolean cycleCut, long needed, long allocated, long external, long missing,
                                  long seedRequired, long seedAllocated, long seedMissing, long reserve) {
            private static final EdgeResult EMPTY = new EdgeResult(false, 0, 0, 0, 0, 0, 0, 0, 0);

            private static EdgeResult withPlanning(CraftingGraphEdge edge, @Nullable EdgeResult previous) {
                if (previous == null) {
                    return result(edge, 0, 0, 0, 0);
                }
                return new EdgeResult(edge.cycleCut(), previous.needed, previous.allocated, previous.external,
                    previous.missing, edge.seedRequired(), edge.seedAllocated(), edge.seedMissing(),
                    edge.reserveDemand());
            }

            private static EdgeResult result(CraftingGraphEdge edge, long needed, long allocated,
                                             long external, long missing) {
                return new EdgeResult(edge.cycleCut(), needed, allocated, external, missing,
                    edge.seedRequired(), edge.seedAllocated(), edge.seedMissing(), edge.reserveDemand());
            }
        }
    }
}
