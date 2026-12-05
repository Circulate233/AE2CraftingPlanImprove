package com.ae2cpi.crafting;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;
import appeng.api.stacks.KeyCounter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

final class CraftingCounterTest {
    @Test
    void mapInsertionAndCollidingUpdatesHashTheIncomingKeyOnce() {
        var map = new AEKey2LongMap.CheckedOpenHashMap(64);
        var first = new CountingKey(1);
        var second = new CountingKey(2);
        assertEquals(0, map.addTo(first, 3));
        assertEquals(1, first.hashCalls);
        assertEquals(0, map.addTo(second, 7));
        assertEquals(1, second.hashCalls);
        var equalSecond = new CountingKey(2);
        assertEquals(7, map.addTo(equalSecond, 4));
        assertEquals(1, equalSecond.hashCalls);
        first.hashCalls = 0;
        assertEquals(3, map.addTo(first, -2));
        assertEquals(1, first.hashCalls);
        assertEquals(1, map.getLong(first));
        assertEquals(11, map.getLong(second));
        var linked = new it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap<AEKey>(64);
        first.hashCalls = 0;
        KeyAmounts.addTo(linked, first, 3);
        assertEquals(1, first.hashCalls);
        first.hashCalls = 0;
        KeyAmounts.addTo(linked, first, 4);
        assertEquals(1, first.hashCalls);
        var counts = new it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap<AEKey>(64);
        first.hashCalls = 0;
        KeyCounterOps.addExact(counts, first, 3);
        assertEquals(1, first.hashCalls);
        first.hashCalls = 0;
        KeyCounterOps.addExact(counts, first, 4);
        assertEquals(1, first.hashCalls);
    }

    @Test
    void mapGrowthNullKeysAndDefaultValuesKeepFastutilSemantics() {
        var map = new AEKey2LongMap.CheckedOpenHashMap(1);
        map.defaultReturnValue(9);
        for (int i = 0; i < 128; i++) assertEquals(9, map.addTo(new CountingKey(i), i));
        for (int i = 0; i < 128; i++) assertEquals(9 + i, map.getLong(new CountingKey(i)));
        assertEquals(9, map.addTo(null, 3));
        assertEquals(12, map.addTo(null, -2));
        assertEquals(10, map.getLong(null));
        assertEquals(129, map.size());
    }

    @Test
    void mapOverflowLeavesExistingAndAbsentEntriesUnchanged() {
        var map = new AEKey2LongMap.CheckedOpenHashMap();
        var key = new CountingKey(1);
        map.addTo(key, Long.MAX_VALUE);
        var error = assertThrows(AmountOverflowException.class, () -> map.addTo(key, 1));
        assertEquals(BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE), error.getAmount());
        assertEquals(Long.MAX_VALUE, map.getLong(key));
        map.put(key, Long.MIN_VALUE);
        assertThrows(AmountOverflowException.class, () -> map.addTo(key, -1));
        assertEquals(Long.MIN_VALUE, map.getLong(key));
        map.clear();
        map.defaultReturnValue(Long.MAX_VALUE);
        assertThrows(AmountOverflowException.class, () -> map.addTo(key, 1));
        assertTrue(map.isEmpty());
        assertFalse(map.containsKey(key));
    }

    @Test
    void nativeCounterCheckedAddsUseOneVariantLookupAndRestoreOverflow() {
        var counter = new KeyCounter();
        var key = new CountingKey(1);
        KeyAmounts.addTo(counter, key, 3);
        assertEquals(1, key.hashCalls);
        key.hashCalls = 0;
        KeyAmounts.addTo(counter, key, 4);
        assertEquals(1, key.hashCalls);
        assertEquals(7, counter.get(key));
        counter.set(key, Long.MAX_VALUE);
        var error = assertThrows(AmountOverflowException.class, () -> KeyAmounts.addTo(counter, key, 1));
        assertSame(key, error.getKey());
        assertEquals(Long.MAX_VALUE, counter.get(key));
        counter.set(key, -1);
        assertThrows(AmountOverflowException.class, () -> KeyAmounts.addTo(counter, key, Long.MIN_VALUE));
        assertEquals(-1, counter.get(key));
        KeyAmounts.addTo(counter, key, 2);
        assertEquals(1, counter.get(key));
    }

    private static final class CountingKey extends AEKey {
        private static final Object GROUP = new Object();
        private static final AEKeyType TYPE = mock(AEKeyType.class);
        private final int id;
        int hashCalls;

        CountingKey(int id) { this.id = id; }
        @Override public int hashCode() { hashCalls++; return 7; }
        @Override public boolean equals(Object other) { return other instanceof CountingKey key && id == key.id; }
        @Override public String toString() { return "counter-test-" + id; }
        @Override public AEKeyType getType() { return TYPE; }
        @Override public AEKey dropSecondary() { return this; }
        @Override public Object getPrimaryKey() { return GROUP; }
        @Override public CompoundTag toTag(HolderLookup.Provider registries) { throw new UnsupportedOperationException(); }
        @Override public ResourceLocation getId() { return ResourceLocation.fromNamespaceAndPath("ae2cpi", "counter_test"); }
        @Override public void writeToPacket(RegistryFriendlyByteBuf output) { throw new UnsupportedOperationException(); }
        @Override protected Component computeDisplayName() { return Component.literal(toString()); }
        @Override public void addDrops(long amount, List<ItemStack> drops, Level level, BlockPos pos) { throw new UnsupportedOperationException(); }
        @Override public boolean hasComponents() { return true; }
    }
}
