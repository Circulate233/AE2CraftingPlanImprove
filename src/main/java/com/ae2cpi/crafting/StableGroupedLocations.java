package com.ae2cpi.crafting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

final class StableGroupedLocations {
    private StableGroupedLocations() {
    }

    static <G, L> Result<G, L> collect(Iterable<Entry<G, L>> entries, Comparator<? super G> comparator) {
        var grouped = new LinkedHashMap<G, LinkedHashSet<L>>();
        for (var entry : entries) {
            grouped.computeIfAbsent(entry.group(), ignored -> new LinkedHashSet<>());
            if (entry.location() != null) {
                grouped.get(entry.group()).add(entry.location());
            }
        }

        var groups = new ArrayList<>(grouped.keySet());
        groups.sort(comparator);
        var locations = new LinkedHashMap<G, List<L>>();
        for (var group : groups) {
            locations.put(group, List.copyOf(grouped.get(group)));
        }
        return new Result<>(List.copyOf(groups), Collections.unmodifiableMap(locations));
    }

    record Entry<G, L>(G group, L location) {
    }

    record Result<G, L>(List<G> groups, Map<G, List<L>> locations) {
    }
}
