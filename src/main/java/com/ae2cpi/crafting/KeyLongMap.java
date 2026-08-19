package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;

import java.util.function.ToLongFunction;

/**
 * Public AEKey-to-long map used by the planner instead of AE2's package-private map.
 */
public final class KeyLongMap {
    private final Object2LongOpenHashMap<AEKey> values = new Object2LongOpenHashMap<>();

    public KeyLongMap() {
        values.defaultReturnValue(0);
    }

    public long getLong(AEKey key) {
        return values.getLong(key);
    }

    public void put(AEKey key, long value) {
        values.put(key, value);
    }

    public long computeIfAbsent(AEKey key, ToLongFunction<? super AEKey> mappingFunction) {
        return values.computeIfAbsent(key, mappingFunction);
    }
}
