package com.ae2cpi.crafting;

import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class StableGroupedLocationsTest {
    @Test
    void sortsGroupsAndDeduplicatesLocationsInEncounterOrder() {
        var result = StableGroupedLocations.collect(List.of(
                new StableGroupedLocations.Entry<>("beta", "second"),
                new StableGroupedLocations.Entry<>("Alpha", "first"),
                new StableGroupedLocations.Entry<>("beta", "second"),
                new StableGroupedLocations.Entry<>("beta", "third"),
                new StableGroupedLocations.Entry<>("Alpha", "first")),
            Comparator.comparing(String::toLowerCase));

        assertEquals(List.of("Alpha", "beta"), result.groups());
        assertEquals(List.of("first"), result.locations().get("Alpha"));
        assertEquals(List.of("second", "third"), result.locations().get("beta"));
    }

    @Test
    void resultIsDeeplyImmutable() {
        var result = StableGroupedLocations.collect(
            List.of(new StableGroupedLocations.Entry<>("group", "location")), Comparator.naturalOrder());

        assertThrows(UnsupportedOperationException.class, () -> result.groups().add("other"));
        assertThrows(UnsupportedOperationException.class,
            () -> result.locations().put("other", List.of("location")));
        assertThrows(UnsupportedOperationException.class,
            () -> result.locations().get("group").add("other"));
    }
}
