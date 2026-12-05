package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;

import java.math.BigInteger;

/** Checked arithmetic that preserves the material identity when a quantity overflows. */
public final class KeyAmounts {
    private KeyAmounts() {
    }

    public static long add(AEKey key, long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException overflow) {
            throw new AmountOverflowException(key, BigInteger.valueOf(left).add(BigInteger.valueOf(right)));
        }
    }

    public static void addTo(KeyCounter counter, AEKey key, long delta) {
        KeyCounterOps.addChecked(counter, key, delta);
    }

    public static <K> void addExact(Object2LongOpenHashMap<K> counter, K key, long increment) {
        KeyCounterOps.addExact(counter, key, increment);
    }

    public static void addTo(Object2LongLinkedOpenHashMap<AEKey> counter, AEKey key, long delta) {
        long previous = counter.addTo(key, delta);
        try {
            Math.addExact(previous, delta);
        } catch (ArithmeticException overflow) {
            counter.addTo(key, -delta);
            throw new AmountOverflowException(key, BigInteger.valueOf(previous).add(BigInteger.valueOf(delta)));
        }
    }

    public static long multiply(AEKey key, long left, long right) {
        try {
            return Math.multiplyExact(left, right);
        } catch (ArithmeticException overflow) {
            throw new AmountOverflowException(key, BigInteger.valueOf(left).multiply(BigInteger.valueOf(right)));
        }
    }

    public static long subtract(AEKey key, long left, long right) {
        try {
            return Math.subtractExact(left, right);
        } catch (ArithmeticException overflow) {
            throw new AmountOverflowException(key, BigInteger.valueOf(left).subtract(BigInteger.valueOf(right)));
        }
    }
}
