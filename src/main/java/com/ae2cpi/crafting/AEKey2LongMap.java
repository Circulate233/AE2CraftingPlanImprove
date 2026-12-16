package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.HashCommon;
import java.util.function.ObjLongConsumer;

/** Primitive material accounts shared by plan repair and execution simulation. */
public interface AEKey2LongMap extends Object2LongMap<AEKey> {
    long addTo(AEKey key, long increment);

    default void forEachEntry(ObjLongConsumer<? super AEKey> action) {
        var iterator = Object2LongMaps.fastIterator(this);
        while (iterator.hasNext()) {
            var entry = iterator.next();
            action.accept(entry.getKey(), entry.getLongValue());
        }
    }

    /** Primitive material map that rejects an unrepresentable accumulation. */
    final class CheckedOpenHashMap extends Object2LongOpenHashMap<AEKey> implements AEKey2LongMap {
        public CheckedOpenHashMap() {
        }

        public CheckedOpenHashMap(int expected) {
            super(expected);
        }

        @Override
        public long addTo(AEKey key, long increment) {
            Object[] keys = this.key;
            int slot;
            if (key == null) {
                slot = n;
                if (containsNullKey) return addAt(slot, key, increment);
            } else {
                slot = HashCommon.mix(key.hashCode()) & mask;
                Object current;
                while ((current = keys[slot]) != null) {
                    if (current.equals(key)) return addAt(slot, key, increment);
                    slot = (slot + 1) & mask;
                }
            }
            // The same probe locates the insertion slot. Check before publishing a new entry.
            long next = KeyAmounts.add(key, defRetValue, increment);
            keys[slot] = key;
            value[slot] = next;
            if (key == null) containsNullKey = true;
            if (size++ >= maxFill) rehash(HashCommon.arraySize(size + 1, f));
            return defRetValue;
        }

        private long addAt(int slot, AEKey key, long increment) {
            long previous = value[slot];
            value[slot] = KeyAmounts.add(key, previous, increment);
            return previous;
        }

        @Override
        public void forEachEntry(ObjLongConsumer<? super AEKey> action) {
            if (containsNullKey) action.accept(null, value[n]);
            Object[] keys = key;
            for (int position = n; position-- != 0; ) {
                if (keys[position] != null) action.accept((AEKey) keys[position], value[position]);
            }
        }
    }

}
