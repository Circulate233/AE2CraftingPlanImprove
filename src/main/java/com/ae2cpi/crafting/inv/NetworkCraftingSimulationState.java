/*
 * This file is part of Applied Energistics 2.
 * Copyright (c) 2021, TeamAppliedEnergistics, All rights reserved.
 *
 * Applied Energistics 2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Applied Energistics 2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Applied Energistics 2.  If not, see <http://www.gnu.org/licenses/lgpl>.
 */

package com.ae2cpi.crafting.inv;

import appeng.api.config.FuzzyMode;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.crafting.KeyCounterOps;
import com.google.common.collect.Iterables;
import java.util.Collection;
import java.util.Map;

/**
 * Currently, extracts the whole network contents when the job starts. Lazily extracting is unfortunately not possible
 * as long as the crafting simulation operates from a separate thread: any world access from this thread will deadlock
 * the server.
 */
public class NetworkCraftingSimulationState extends CraftingSimulationState {
    public static final int SNAPSHOT_SUBSET_THRESHOLD = 1024;

    private final KeyCounter list;

    private NetworkCraftingSimulationState(KeyCounter frozenInventory, boolean borrowed) {
        this.list = borrowed ? frozenInventory : fullSnapshot(frozenInventory);
    }

    /**
     * Reuses the immutable inventory snapshot created by AE2 before the calculation is submitted to its worker.
     */
    public static NetworkCraftingSimulationState borrowFrozenInventory(KeyCounter frozenInventory) {
        return new NetworkCraftingSimulationState(frozenInventory, true);
    }

    public NetworkCraftingSimulationState(KeyCounter cachedInventory) {
        this(cachedInventory, false);
    }

    public NetworkCraftingSimulationState(KeyCounter cachedInventory, Collection<AEKey> wantedKeys) {
        this.list = subsetSnapshot(cachedInventory, wantedKeys);
    }

    private static KeyCounter fullSnapshot(KeyCounter cachedInventory) {
        var result = new KeyCounter();
        for (var entryIterator = KeyCounterOps.fastIterator(cachedInventory); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            if (entry.getLongValue() > 0) {
                result.add(entry.getKey(), entry.getLongValue());
            }
        }
        return result;
    }

    public static KeyCounter subsetSnapshot(KeyCounter cachedInventory, Collection<AEKey> wantedKeys) {
        var result = new KeyCounter();
        for (var key : wantedKeys) {
            for (var variant : cachedInventory.findFuzzy(key, FuzzyMode.IGNORE_ALL)) {
                if (variant.getLongValue() > 0) {
                    result.set(variant.getKey(), variant.getLongValue());
                }
            }
        }
        return result;
    }

    public NetworkCraftingSimulationState freshView() {
        return borrowFrozenInventory(list);
    }

    public int getSnapshotEntryCount() {
        return this.list.size();
    }

    /** Original exact stock, independent of simulation edits and fuzzy-variant caches. */
    public long getSnapshotAmount(AEKey what) {
        return list.get(what);
    }

    @Override
    protected long simulateExtractParent(AEKey what) {
        return getSnapshotAmount(what);
    }

    @Override
    protected Iterable<AEKey> findFuzzyParent(AEKey input) {
        return Iterables.transform(list.findFuzzy(input, FuzzyMode.IGNORE_ALL), Map.Entry::getKey);
    }
}
