package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;

import java.util.function.ObjLongConsumer;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

final class KeyCounterOps {
    // AE2 19 exposes only a void KeyCounter.add. Bind its primitive addTo once, preserving the native
    // group/variant lookup and avoiding get + set, boxed compute callbacks, or per-update reflection.
    private static final MethodHandle ADD_RETURNING_PREVIOUS = nativeAdd();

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
                java.math.BigInteger.valueOf(previous).add(java.math.BigInteger.valueOf(increment)));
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

    static void addAll(KeyCounter target, KeyCounter source) {
        for (var entry : source) KeyAmounts.addTo(target, entry.getKey(), entry.getLongValue());
    }

    static void forEach(KeyCounter counter, ObjLongConsumer<AEKey> action) {
        for (var entry : counter) action.accept(entry.getKey(), entry.getLongValue());
    }

    static <K> void forEach(Object2LongMap<K> counter, ObjLongConsumer<K> action) {
        var iterator = it.unimi.dsi.fastutil.objects.Object2LongMaps.fastIterator(counter);
        while (iterator.hasNext()) {
            var entry = iterator.next();
            action.accept(entry.getKey(), entry.getLongValue());
        }
    }
}
