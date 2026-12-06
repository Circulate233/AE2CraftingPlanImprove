package com.ae2cpi.crafting.graph;

import com.ae2cpi.util.ListTraversal;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntComparator;
import it.unimi.dsi.fastutil.ints.IntHeapPriorityQueue;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Cached dependency order for a crafting graph. For an acyclic graph, only the node order is retained. Strongly
 * connected components and their condensation DAG are allocated only after Kahn's algorithm detects a cycle.
 */
public final class CraftingGraphTopology {
    private static final Comparator<CraftingGraphNode> NODE_ORDER =
        Comparator.comparingInt(CraftingGraphNode::getOrdinal);

    private final List<CraftingGraphNode> topologicalOrder;
    private final List<Component> components;
    private final Reference2IntMap<CraftingGraphNode> componentIds;
    private final int edgeCount;

    private CraftingGraphTopology(List<CraftingGraphNode> topologicalOrder, List<Component> components,
                                  Reference2IntMap<CraftingGraphNode> componentIds, int edgeCount) {
        // Both lists are built by this class and never mutated afterwards; wrap them instead of copying.
        this.topologicalOrder = Collections.unmodifiableList(topologicalOrder);
        this.components = Collections.unmodifiableList(components);
        this.componentIds = componentIds;
        this.edgeCount = edgeCount;
    }

    static CraftingGraphTopology analyze(CraftingGraph graph) {
        int edgeCount = 0;
        var nodes = graph.getAllNodes();
        var nodesList = ListTraversal.randomAccess(nodes);
        Object[] nodesElements = ListTraversal.elements(nodesList);
        int nodesSize = nodesList.size();
        for (int i = 0; i < nodesSize; i++) {
            edgeCount += ListTraversal.get(nodesList, nodesElements, i).getInputs().size();
        }
        var nodeOrder = kahnSortNodes(graph);
        if (nodeOrder.size() == graph.getNodeCount()) {
            return new CraftingGraphTopology(nodeOrder, List.of(), emptyComponentIds(), edgeCount);
        }

        return condense(graph, edgeCount);
    }

    private static CraftingGraphTopology condense(CraftingGraph graph, int edgeCount) {
        var tarjan = new Tarjan();
        var nodeList = ListTraversal.randomAccess(graph.getAllNodes());
        Object[] nodeElements = ListTraversal.elements(nodeList);
        for (int nodeIndex = 0, nodeCount = nodeList.size(); nodeIndex < nodeCount; nodeIndex++) {
            var node = ListTraversal.get(nodeList, nodeElements, nodeIndex);
            tarjan.visitIfNeeded(node);
        }

        int componentCount = tarjan.components.size();
        var dependencies = new IntArrayList[componentCount];
        var dependencySets = new IntOpenHashSet[componentCount];
        var inDegree = new int[componentCount];
        var componentOrdinals = new int[componentCount];
        var componentsList = tarjan.components;
        Object[] componentsElements = componentsList.elements();
        for (int i = 0; i < componentCount; i++) {
            dependencies[i] = new IntArrayList();
            dependencySets[i] = new IntOpenHashSet();
            componentOrdinals[i] = ((ObjectArrayList<CraftingGraphNode>) componentsElements[i]).getFirst().getOrdinal();
        }

        var componentsList2 = tarjan.components;
        Object[] componentsElements2 = componentsList2.elements();
        for (int componentId = 0; componentId < componentCount; componentId++) {
            var nodeList2 = ((ObjectArrayList<CraftingGraphNode>) componentsElements2[componentId]);
            Object[] nodeElements2 = nodeList2.elements();
            for (int nodeIndex2 = 0, nodeCount2 = nodeList2.size(); nodeIndex2 < nodeCount2; nodeIndex2++) {
                var node = ((CraftingGraphNode) nodeElements2[nodeIndex2]);
                var edgeList = ListTraversal.randomAccess(node.getInputs());
                Object[] edgeElements = ListTraversal.elements(edgeList);
                for (int edgeIndex = 0, edgeCount2 = edgeList.size(); edgeIndex < edgeCount2; edgeIndex++) {
                    var edge = ListTraversal.get(edgeList, edgeElements, edgeIndex);
                    var producer = edge.producer();
                    if (producer == null) {
                        continue;
                    }
                    int dependencyId = tarjan.componentIds.getInt(producer);
                    if (dependencyId != componentId && dependencySets[componentId].add(dependencyId)) {
                        dependencies[componentId].add(dependencyId);
                        inDegree[dependencyId]++;
                    }
                }
            }
        }

        IntComparator componentOrdinalOrder =
            (left, right) -> Integer.compare(componentOrdinals[left], componentOrdinals[right]);
        var queue = new IntHeapPriorityQueue(componentOrdinalOrder);
        for (int i = 0; i < componentCount; i++) {
            if (inDegree[i] == 0) {
                queue.enqueue(i);
            }
        }

        var orderedOldIds = new IntArrayList(componentCount);
        while (!queue.isEmpty()) {
            int componentId = queue.dequeueInt();
            orderedOldIds.add(componentId);
            var dependencyIdList = ListTraversal.randomAccess(dependencies[componentId]);
            Object[] dependencyIdElements = ListTraversal.elements(dependencyIdList);
            for (int dependencyIdIndex = 0, dependencyIdCount = dependencyIdList.size(); dependencyIdIndex < dependencyIdCount; dependencyIdIndex++) {
                int dependencyId = ListTraversal.get(dependencyIdList, dependencyIdElements, dependencyIdIndex);
                if (--inDegree[dependencyId] == 0) {
                    queue.enqueue(dependencyId);
                }
            }
        }
        if (orderedOldIds.size() != componentCount) {
            throw new IllegalStateException("Condensation graph unexpectedly contains a cycle");
        }

        var componentIds = new Reference2IntOpenHashMap<CraftingGraphNode>();
        componentIds.defaultReturnValue(-1);
        var components = new ObjectArrayList<Component>(componentCount);
        var nodeOrder = new ObjectArrayList<CraftingGraphNode>(graph.getNodeCount());
        var orderedOldIdsList = orderedOldIds;
        int[] orderedOldIdsElements = orderedOldIdsList.elements();
        for (int newId = 0; newId < componentCount; newId++) {
            int oldId = orderedOldIdsElements[newId];
            var nodes = tarjan.components.get(oldId);
            boolean cyclic = nodes.size() > 1 || hasSelfLoop(nodes.getFirst());
            var nodeList3 = nodes;
            Object[] nodeElements3 = nodeList3.elements();
            for (int nodeIndex3 = 0, nodeCount3 = nodeList3.size(); nodeIndex3 < nodeCount3; nodeIndex3++) {
                var node = ((CraftingGraphNode) nodeElements3[nodeIndex3]);
                componentIds.put(node, newId);
                nodeOrder.add(node);
            }
            components.add(new Component(newId, nodes, cyclic));
        }

        return new CraftingGraphTopology(nodeOrder, components, componentIds, edgeCount);
    }

    private static List<CraftingGraphNode> kahnSortNodes(CraftingGraph graph) {
        var inDegree = new Reference2IntOpenHashMap<CraftingGraphNode>();
        inDegree.defaultReturnValue(0);
        var queue = new PriorityQueue<>(NODE_ORDER);
        var result = new ObjectArrayList<CraftingGraphNode>(graph.getNodeCount());

        var nodeList4 = ListTraversal.randomAccess(graph.getAllNodes());
        Object[] nodeElements4 = ListTraversal.elements(nodeList4);
        for (int nodeIndex4 = 0, nodeCount4 = nodeList4.size(); nodeIndex4 < nodeCount4; nodeIndex4++) {
            var node = ListTraversal.get(nodeList4, nodeElements4, nodeIndex4);
            int degree = node.getParents().size();
            inDegree.put(node, degree);
            if (degree == 0) {
                queue.add(node);
            }
        }

        while (!queue.isEmpty()) {
            var node = queue.remove();
            result.add(node);

            var edgeList2 = ListTraversal.randomAccess(node.getInputs());
            Object[] edgeElements2 = ListTraversal.elements(edgeList2);
            for (int edgeIndex2 = 0, edgeCount3 = edgeList2.size(); edgeIndex2 < edgeCount3; edgeIndex2++) {
                var edge = ListTraversal.get(edgeList2, edgeElements2, edgeIndex2);
                var producer = edge.producer();
                if (producer == null) {
                    continue;
                }
                int previousDegree = inDegree.addTo(producer, -1);
                if (previousDegree == 1) {
                    queue.add(producer);
                }
            }
        }

        return result;
    }

    /**
     * Returns parent-before-dependency order. Nodes in a recursive component are adjacent, in stable component-local
     * order. Callers that execute producers first can traverse this list in reverse.
     */
    public List<CraftingGraphNode> getTopologicalOrder() {
        return topologicalOrder;
    }

    /**
     * Returns whether Tarjan decomposition was necessary.
     */
    public boolean isCondensed() {
        return !components.isEmpty();
    }

    /**
     * Returns the condensation DAG in parent-before-dependency order. This is empty on the pure-DAG fast path.
     */
    public List<Component> getComponents() {
        return components;
    }

    /**
     * Returns the component id, or {@code -1} when this is the pure-DAG fast path or the node is not in this graph.
     */
    public int getComponentId(CraftingGraphNode node) {
        return componentIds.getInt(node);
    }

    public boolean isCyclic(CraftingGraphNode node) {
        int componentId = getComponentId(node);
        return componentId >= 0 && components.get(componentId).cyclic();
    }

    int edgeCount() {
        return edgeCount;
    }

    private static boolean hasSelfLoop(CraftingGraphNode node) {
        var edgeList3 = ListTraversal.randomAccess(node.getInputs());
        Object[] edgeElements3 = ListTraversal.elements(edgeList3);
        for (int edgeIndex3 = 0, edgeCount4 = edgeList3.size(); edgeIndex3 < edgeCount4; edgeIndex3++) {
            var edge = ListTraversal.get(edgeList3, edgeElements3, edgeIndex3);
            if (edge.producer() == node) {
                return true;
            }
        }
        return false;
    }

    private static Reference2IntMap<CraftingGraphNode> emptyComponentIds() {
        var result = new Reference2IntOpenHashMap<CraftingGraphNode>();
        result.defaultReturnValue(-1);
        return result;
    }

    public record Component(int id, List<CraftingGraphNode> nodes, boolean cyclic) {
        public Component {
            // Node lists are built by Tarjan and never mutated afterwards; wrap instead of copying.
            nodes = Collections.unmodifiableList(nodes);
        }
    }

    private static final class Tarjan {
        private final Reference2IntMap<CraftingGraphNode> indexes = new Reference2IntOpenHashMap<>();
        private final Reference2IntMap<CraftingGraphNode> lowLinks = new Reference2IntOpenHashMap<>();
        private final Reference2IntMap<CraftingGraphNode> componentIds = new Reference2IntOpenHashMap<>();
        private final ReferenceOpenHashSet<CraftingGraphNode> onStack = new ReferenceOpenHashSet<>();
        private final ReferenceOpenHashSet<CraftingGraphNode> visited = new ReferenceOpenHashSet<>();
        private final ArrayDeque<CraftingGraphNode> stack = new ArrayDeque<>();
        private final ObjectArrayList<ObjectArrayList<CraftingGraphNode>> components = new ObjectArrayList<>();
        private final ArrayDeque<Frame> depthFirstSearch = new ArrayDeque<>();
        private int nextIndex;

        private Tarjan() {
            indexes.defaultReturnValue(-1);
            lowLinks.defaultReturnValue(-1);
            componentIds.defaultReturnValue(-1);
        }

        void visitIfNeeded(CraftingGraphNode node) {
            if (visited.add(node)) {
                visitIteratively(node);
            }
        }

        private void visitIteratively(CraftingGraphNode root) {
            push(root, null);
            while (!depthFirstSearch.isEmpty()) {
                var frame = depthFirstSearch.peek();
                if (frame.nextEdge < frame.node.getInputs().size()) {
                    var producer = frame.node.getInputs().get(frame.nextEdge++).producer();
                    if (producer == null) {
                        continue;
                    }
                    if (visited.add(producer)) {
                        push(producer, frame.node);
                    } else {
                        if (onStack.contains(producer)) {
                            lowLinks.put(frame.node, Math.min(lowLinks.getInt(frame.node), indexes.getInt(producer)));
                        }
                    }
                    continue;
                }

                depthFirstSearch.pop();
                if (frame.parent != null) {
                    lowLinks.put(frame.parent, Math.min(lowLinks.getInt(frame.parent), lowLinks.getInt(frame.node)));
                }
                if (lowLinks.getInt(frame.node) == indexes.getInt(frame.node)) {
                    popComponent(frame.node);
                }
            }
        }

        private void push(CraftingGraphNode node, CraftingGraphNode parent) {
            int index = nextIndex++;
            indexes.put(node, index);
            lowLinks.put(node, index);
            onStack.add(node);
            stack.push(node);
            depthFirstSearch.push(new Frame(node, parent));
        }

        private void popComponent(CraftingGraphNode root) {
            var component = new ObjectArrayList<CraftingGraphNode>();
            CraftingGraphNode member;
            do {
                member = stack.pop();
                onStack.remove(member);
                componentIds.put(member, components.size());
                component.add(member);
            } while (member != root);
            component.sort(NODE_ORDER);
            components.add(component);
        }

        private static final class Frame {
            private final CraftingGraphNode node;
            private final CraftingGraphNode parent;
            private int nextEdge;

            private Frame(CraftingGraphNode node, CraftingGraphNode parent) {
                this.node = node;
                this.parent = parent;
            }
        }
    }
}
