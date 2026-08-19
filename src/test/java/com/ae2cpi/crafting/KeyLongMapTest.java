package com.ae2cpi.crafting;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class KeyLongMapTest {
    @Test
    void storesAndMemoizesValues() {
        var map = new KeyLongMap();
        assertEquals(0, map.getLong(null), "missing keys must default to zero");
        assertEquals(9, map.computeIfAbsent(null, ignored -> 9), "computed value must be returned");
        assertEquals(9, map.computeIfAbsent(null, ignored -> 4), "computed values must be memoized");
        map.put(null, 2);
        assertEquals(2, map.getLong(null), "put must replace the previous value");
    }
}
