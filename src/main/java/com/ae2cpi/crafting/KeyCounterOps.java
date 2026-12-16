package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterable;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.math.BigInteger;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.ObjLongConsumer;

public final class KeyCounterOps {
    // AE2 19 exposes only a void KeyCounter.add. Bind its primitive addTo once, preserving the native
    // group/variant lookup and avoiding get + set, boxed compute callbacks, or per-update reflection.
    private static final MethodHandle ADD_RETURNING_PREVIOUS = nativeAdd();
    private static final MethodHandle GROUPS;
    private static final MethodHandle VARIANTS;

    static {
        try {
            var lookup = MethodHandles.lookup();
            var variant = Class.forName("appeng.api.stacks.VariantCounter");
            GROUPS = MethodHandles.privateLookupIn(KeyCounter.class, lookup)
                                  .findGetter(KeyCounter.class, "lists", Reference2ObjectMap.class);
            VARIANTS = MethodHandles.privateLookupIn(variant, lookup)
                                    .findVirtual(variant, "iterator", MethodType.methodType(Iterator.class))
                                    .asType(MethodType.methodType(Iterator.class, Object.class));
        } catch (ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    /**
     * Uses native group iterators while retaining VariantCounter's drop-zero and mutable-entry semantics.
     */
    public static ObjectIterator<Object2LongMap.Entry<AEKey>> fastIterator(KeyCounter counter) {
        try {
            @SuppressWarnings("unchecked")
            var groups = (Reference2ObjectMap<Object, Object>) GROUPS.invokeExact(counter);
            return new ObjectIterator<>() {
                private final ObjectIterator<Reference2ObjectMap.Entry<Object, Object>> groupsIterator =
                    Reference2ObjectMaps.fastIterator(groups);
                private Iterator<Object2LongMap.Entry<AEKey>> records;
                private Iterator<Object2LongMap.Entry<AEKey>> lastRecords;

                @Override
                public boolean hasNext() {
                    while (records == null || !records.hasNext()) {
                        if (!groupsIterator.hasNext()) return false;
                        records = variants(groupsIterator.next().getValue());
                    }
                    return true;
                }

                @Override
                public Object2LongMap.Entry<AEKey> next() {
                    if (!hasNext()) throw new NoSuchElementException();
                    var entry = records.next();
                    lastRecords = records;
                    return entry;
                }

                @Override
                public void remove() {
                    if (lastRecords == null) throw new IllegalStateException();
                    lastRecords.remove();
                    lastRecords = null;
                }
            };
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable impossibleCheckedFailure) {
            throw new AssertionError(impossibleCheckedFailure);
        }
    }

    @SuppressWarnings("unchecked")
    private static Iterator<Object2LongMap.Entry<AEKey>> variants(Object group) {
        try {
            return (Iterator<Object2LongMap.Entry<AEKey>>) VARIANTS.invokeExact(group);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable impossibleCheckedFailure) {
            throw new AssertionError(impossibleCheckedFailure);
        }
    }

    private static MethodHandle nativeAdd() {
        try {
            var lookup = MethodHandles.lookup();
            var variant = Class.forName("appeng.api.stacks.VariantCounter");
            var records = Class.forName("appeng.api.stacks.AEKey2LongMap");
            var getVariant = MethodHandles.privateLookupIn(KeyCounter.class, lookup).findVirtual(KeyCounter.class,
                "getSubIndex", MethodType.methodType(variant, AEKey.class));
            var getRecords = MethodHandles.privateLookupIn(variant, lookup).findVirtual(variant,
                "getRecords", MethodType.methodType(records));
            var add = MethodHandles.privateLookupIn(records, lookup).findVirtual(records,
                "addTo", MethodType.methodType(long.class, AEKey.class, long.class));
            var operation = MethodHandles.collectArguments(add, 0, MethodHandles.filterReturnValue(getVariant, getRecords));
            return MethodHandles.permuteArguments(operation,
                MethodType.methodType(long.class, KeyCounter.class, AEKey.class, long.class), 0, 1, 1, 2);
        } catch (ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    static void addChecked(KeyCounter counter, AEKey key, long increment) {
        long previous = addReturningPrevious(counter, key, increment);
        try {
            Math.addExact(previous, increment);
        } catch (ArithmeticException overflow) {
            // Native material counters have a zero default: an overflowing addition always updates an existing key.
            // Only the exceptional path repeats the lookup to restore its old value before reporting the amount.
            addReturningPrevious(counter, key, -increment);
            throw new AmountOverflowException(key,
                BigInteger.valueOf(previous).add(BigInteger.valueOf(increment)));
        }
    }

    private static long addReturningPrevious(KeyCounter counter, AEKey key, long increment) {
        try {
            return (long) ADD_RETURNING_PREVIOUS.invokeExact(counter, key, increment);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable impossibleCheckedFailure) {
            throw new AssertionError(impossibleCheckedFailure);
        }
    }

    private KeyCounterOps() {
    }

    static <K> void addExact(Object2LongOpenHashMap<K> counter, K key, long increment) {
        long previous = counter.addTo(key, increment);
        try {
            Math.addExact(previous, increment);
        } catch (ArithmeticException overflow) {
            counter.addTo(key, -increment);
            throw overflow;
        }
    }

    public static void addAll(KeyCounter target, KeyCounter source) {
        for (var entryIterator = KeyCounterOps.fastIterator(source); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            KeyAmounts.addTo(target, entry.getKey(), entry.getLongValue());
        }
    }

    @FunctionalInterface
    interface EntryPredicate {
        boolean test(AEKey key, long amount);
    }

    static boolean anyMatch(KeyCounter counter, EntryPredicate predicate) {
        for (var it = fastIterator(counter); it.hasNext(); ) {
            var entry = it.next();
            if (predicate.test(entry.getKey(), entry.getLongValue())) return true;
        }
        return false;
    }

    public static void forEach(KeyCounter counter, ObjLongConsumer<AEKey> action) {
        for (var entryIterator2 = KeyCounterOps.fastIterator(counter); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            action.accept(entry.getKey(), entry.getLongValue());
        }
    }

    static <K> void forEach(Object2LongMap<K> counter, ObjLongConsumer<K> action) {
        var iterator = Object2LongMaps.fastIterator(counter);
        while (iterator.hasNext()) {
            var entry = iterator.next();
            action.accept(entry.getKey(), entry.getLongValue());
        }
    }

    static <K> ObjectIterable<Object2LongMap.Entry<K>> longEntries(Map<K, Long> counter) {
        if (counter instanceof Object2LongMap<?> primitive) {
            @SuppressWarnings("unchecked") var typed = (Object2LongMap<K>) primitive;
            return Object2LongMaps.fastIterable(typed);
        }
        return Object2LongMaps.fastIterable(new Object2LongOpenHashMap<>(counter));
    }
}
