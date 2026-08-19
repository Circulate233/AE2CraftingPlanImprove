package com.ae2cpi.crafting;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CraftingPlanDisplayTest {
    @Test
    void materializesMetadataOnlyOnceOnDemand() throws Exception {
        var metrics = new CraftingAttemptMetrics();
        var display = new CraftingPlanDisplay(null, metrics, null);

        assertEquals(0, metrics.snapshot().displayMaterializationNanos());

        var first = display.requestMetadata();
        var second = display.requestMetadata();
        assertSame(first, second);

        var metadata = first.get(5, TimeUnit.SECONDS);
        assertTrue(metadata.graph().isEmpty());
        assertTrue(metrics.snapshot().displayMaterializationNanos() > 0);
        assertSame(first, display.requestMetadata());
    }
}
