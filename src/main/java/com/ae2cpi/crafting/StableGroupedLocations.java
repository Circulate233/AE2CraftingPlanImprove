package com.ae2cpi.crafting;

import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

final class StableGroupedLocations {
    private StableGroupedLocations() {
    }

    static <G, L> Result<G, L> collect(Iterable<Entry<G, L>> entries, Comparator<? super G> comparator) {
        var grouped = new Object2ObjectLinkedOpenHashMap<G, ObjectLinkedOpenHashSet<L>>();
        for (var entry : entries) {
            grouped.computeIfAbsent(entry.group(), ignored -> new ObjectLinkedOpenHashSet<>());
            if (entry.location() != null) {
                grouped.get(entry.group()).add(entry.location());
            }
        }

        var groups = new ObjectArrayList<>(grouped.keySet());
        groups.sort(comparator);
        var locations = new Object2ObjectLinkedOpenHashMap<G, List<L>>();
        var groupList = groups;
        Object[] groupElements = groupList.elements();
        for (int groupIndex = 0, groupCount = groupList.size(); groupIndex < groupCount; groupIndex++) {
            var group = (((G) groupElements[groupIndex]));
            locations.put(group, List.copyOf(grouped.get(group)));
        }
        return new Result<>(List.copyOf(groups), Collections.unmodifiableMap(locations));
    }

    record Entry<G, L>(G group, L location) {
    }

    record Result<G, L>(List<G> groups, Map<G, List<L>> locations) {
    }
}
