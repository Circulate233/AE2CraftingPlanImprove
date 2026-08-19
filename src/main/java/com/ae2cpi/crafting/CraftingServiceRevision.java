package com.ae2cpi.crafting;

import appeng.api.networking.crafting.ICraftingService;

public final class CraftingServiceRevision {
    private CraftingServiceRevision() {
    }

    public static long current(ICraftingService service) {
        if (service instanceof CraftingServiceIntrospection introspection) {
            return introspection.ae2cpi$getProviderRevision();
        }

        long sum = 0;
        long xor = 0;
        long count = 0;
        for (var output : service.getCraftables(ignored -> true)) {
            for (var pattern : service.getCraftingFor(output)) {
                long entry = mix(31L * output.hashCode() + pattern.getDefinition().hashCode());
                sum += entry;
                xor ^= Long.rotateLeft(entry, (int) (entry & 63));
                count++;
            }
        }
        return mix(sum) ^ Long.rotateLeft(xor, 21) ^ mix(count);
    }

    private static long mix(long value) {
        value ^= value >>> 33;
        value *= 0xff51afd7ed558ccdL;
        value ^= value >>> 33;
        value *= 0xc4ceb9fe1a85ec53L;
        return value ^ value >>> 33;
    }
}
