package com.ae2cpi.crafting.graph;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import com.ae2cpi.crafting.CraftingTreeProcess;
import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Graph-free immutable input for lazily materializing display metadata.
 */
public final class CraftingGraphDisplaySource {
    private final AEKey rootWhat;
    private final long requestedAmount;
    private final List<Node> nodes;
    private final Function<IPatternDetails, CraftingTreeProcess.MachineInfo> machineInfoResolver;

    CraftingGraphDisplaySource(AEKey rootWhat, long requestedAmount, List<Node> nodes,
                               Function<IPatternDetails, CraftingTreeProcess.MachineInfo> machineInfoResolver) {
        this.rootWhat = rootWhat;
        this.requestedAmount = requestedAmount;
        this.nodes = List.copyOf(nodes);
        this.machineInfoResolver = machineInfoResolver;
    }

    public CraftingGraphDisplaySource withMachineInfoResolver(
        Function<IPatternDetails, CraftingTreeProcess.MachineInfo> resolver) {
        return new CraftingGraphDisplaySource(rootWhat, requestedAmount, nodes, resolver);
    }

    public CraftingGraphDisplaySnapshot materialize() {
        var snapshots = new ObjectArrayList<CraftingGraphDisplaySnapshot.Node>(nodes.size());
        var nodeList = ListTraversal.randomAccess(nodes);
        Object[] nodeElements = ListTraversal.elements(nodeList);
        for (int nodeIndex = 0, nodeCount = nodeList.size(); nodeIndex < nodeCount; nodeIndex++) {
            var node = ListTraversal.get(nodeList, nodeElements, nodeIndex);
            var edges = new ObjectArrayList<CraftingGraphDisplaySnapshot.Edge>(node.inputs().size());
            var edgeList = ListTraversal.randomAccess(node.inputs());
            Object[] edgeElements = ListTraversal.elements(edgeList);
            for (int edgeIndex = 0, edgeCount = edgeList.size(); edgeIndex < edgeCount; edgeIndex++) {
                var edge = ListTraversal.get(edgeList, edgeElements, edgeIndex);
                edges.add(new CraftingGraphDisplaySnapshot.Edge(edge.inputKey(), edge.amountPerCraft(),
                    edge.producerIndex(), edge.cycleCut(), edge.needed(), edge.allocatedOutput(),
                    edge.extractedExternal(), edge.missing(), edge.seedRequired(), edge.seedAllocated(),
                    edge.seedMissing(), edge.reserve()));
            }
            var machineInfo = !node.executed() || node.pattern() == null
                ? new CraftingTreeProcess.MachineInfo(List.of(), Map.of())
                : machineInfoResolver.apply(node.pattern());
            snapshots.add(new CraftingGraphDisplaySnapshot.Node(node.what(), node.pattern(), node.outputPerCraft(),
                node.demandAmount(), node.craftTimes(), node.executed(), edges, machineInfo.groups(),
                machineInfo.locations(), materializeLocalDisplay(node.localDisplay()), node.external(), node.missing(),
                node.componentId(), node.componentOrder()));
        }
        return new CraftingGraphDisplaySnapshot(rootWhat, requestedAmount, snapshots);
    }

    private @Nullable LocalDisplayFragment materializeLocalDisplay(@Nullable LocalDisplayFragment source) {
        if (source == null) {
            return null;
        }
        var processes = new ObjectArrayList<LocalDisplayFragment.Process>(source.processes().size());
        var processList = ListTraversal.randomAccess(source.processes());
        Object[] processElements = ListTraversal.elements(processList);
        for (int processIndex = 0, processCount = processList.size(); processIndex < processCount; processIndex++) {
            var process = ListTraversal.get(processList, processElements, processIndex);
            var machineInfo = process.pattern() == null
                ? new CraftingTreeProcess.MachineInfo(List.of(), Map.of())
                : machineInfoResolver.apply(process.pattern());
            var inputs = new ObjectArrayList<LocalDisplayFragment>(process.inputs().size());
            var inputList = ListTraversal.randomAccess(process.inputs());
            Object[] inputElements = ListTraversal.elements(inputList);
            for (int inputIndex = 0, inputCount = inputList.size(); inputIndex < inputCount; inputIndex++) {
                var input = ListTraversal.get(inputList, inputElements, inputIndex);
                inputs.add(materializeLocalDisplay(input));
            }
            processes.add(new LocalDisplayFragment.Process(process.times(), process.pattern(), machineInfo.groups(),
                machineInfo.locations(), inputs));
        }
        return new LocalDisplayFragment(source.output(), source.amount(), source.missing(), processes);
    }

    record Node(AEKey what, @Nullable IPatternDetails pattern, long outputPerCraft,
                long demandAmount, long craftTimes, boolean executed, List<Edge> inputs,
                @Nullable LocalDisplayFragment localDisplay, long external, long missing,
                int componentId, int componentOrder) {
        Node {
            inputs = List.copyOf(inputs);
        }
    }

    record Edge(AEKey inputKey, long amountPerCraft, int producerIndex,
                boolean cycleCut, long needed, long allocatedOutput,
                long extractedExternal, long missing, long seedRequired,
                long seedAllocated, long seedMissing, long reserve) {
    }
}
