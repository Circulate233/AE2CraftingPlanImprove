package com.ae2cpi.crafting;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingService;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.networking.storage.IStorageService;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.ae2cpi.Config;
import com.ae2cpi.crafting.graph.GraphBuilder;
import com.ae2cpi.util.ListTraversal;
import com.electronwill.nightconfig.toml.TomlParser;
import com.google.common.cache.Cache;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.MapCodec;
import it.unimi.dsi.fastutil.objects.Object2IntAVLTreeMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayFIFOQueue;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * Replay the bundled TDS dataset or an external, registry-independent recipe snapshot. No game or old mods are required.
 * Set PLAN_SNAPSHOT_INPUT and optionally PLAN_SNAPSHOT_OUTPUT, then run:
 * gradlew test --tests com.ae2cpi.crafting.PlanSnapshotDatasetTest --rerun
 * (Use a fresh test invocation after changing input: Gradle does not track environment-only test inputs.)
 */
final class PlanSnapshotDatasetTest {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final Map<Identity, DatasetKey> keys = new Object2ObjectLinkedOpenHashMap<>();
    private final AEKeyType type = new AEKeyType(ResourceLocation.fromNamespaceAndPath("ae2cpi", "snapshot"),
        DatasetKey.class, Component.literal("Snapshot item")) {
        @Override
        public MapCodec<? extends AEKey> codec() {
            throw new UnsupportedOperationException();
        }

        @Override
        public AEKey readFromPacket(RegistryFriendlyByteBuf input) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int getAmountPerByte() {
            return 8;
        }

        @Override
        public boolean supportsFuzzyRangeSearch() {
            return false;
        }
    };
    private final List<DatasetPattern> patterns = new ObjectArrayList<>();
    private final Map<AEKey, List<IPatternDetails>> recipes = new Object2ObjectLinkedOpenHashMap<>();
    private final Object2LongLinkedOpenHashMap<AEKey> stock = new Object2LongLinkedOpenHashMap<>();
    private final GameBudget gameBudget = new GameBudget();
    private final int cacheSize = Integer.parseInt(Objects.requireNonNullElse(System.getenv("PLAN_SNAPSHOT_CACHE_SIZE"), "100000"));
    private Cache<Object, Object> memo;
    private Path reportPath;
    private Supplier<ImprovedCraftingCalculation> calculationFactory;
    private JsonObject firstPlan;

    private static <K> void addExact(Object2LongLinkedOpenHashMap<K> counter, K key, long amount) {
        long previous = counter.addTo(key, amount);
        try {
            Math.addExact(previous, amount);
        } catch (ArithmeticException overflow) {
            counter.addTo(key, -amount);
            throw overflow;
        }
    }

    private void loadGameConfiguration(JsonObject report, boolean bundled) throws Exception {
        var configFile = Path.of(Objects.requireNonNullElse(System.getenv("PLAN_SNAPSHOT_CONFIG"), "run/config/ae2cpi-common.toml"));
        var config = new TomlParser().parse(bundled ? "[crafting]\ngraphOptimizationEnabled = true\n" : Files.readString(configFile));
        config.set("crafting.memoizationCacheSize", cacheSize);
        var field = Config.class.getDeclaredField("SPEC");
        field.setAccessible(true);
        var spec = (ModConfigSpec) field.get(null);
        spec.correct(config);
        // NeoForge's loaded-config interface is sealed; instantiate its in-memory backing record.
        var loadedConstructor = Class.forName("net.neoforged.fml.config.LoadedConfig").getDeclaredConstructors()[0];
        loadedConstructor.setAccessible(true);
        var loaded = (IConfigSpec.ILoadedConfig) loadedConstructor.newInstance(config, null, null);
        spec.acceptConfig(loaded);
        assertEquals(cacheSize, Config.MEMOIZATION_CACHE_SIZE.get(), "Cache must be inside the real config range");
        var options = new JsonObject();
        options.addProperty("configSource", configFile.toAbsolutePath().toString());
        options.addProperty("graphOptimizationEnabled", Config.GRAPH_OPTIMIZATION_ENABLED.get());
        options.addProperty("memoizationCacheSize", Config.MEMOIZATION_CACHE_SIZE.get());
        options.addProperty("recursiveIngredientReserveEnabled", Config.RECURSIVE_INGREDIENT_RESERVE_ENABLED.get());
        options.addProperty("recursiveIngredientReserveAmount", Config.recursiveIngredientReserveAmount());
        options.addProperty("craftingCalculationPausingInterval", Config.CRAFTING_CALCULATION_PAUSING_INTERVAL.get());
        options.addProperty("performanceMetricsEnabled", Config.PERFORMANCE_METRICS_ENABLED.get());
        options.addProperty("maxHeapBytes", Runtime.getRuntime().maxMemory());
        options.addProperty("javaVersion", System.getProperty("java.version"));
        options.addProperty("javaVm", System.getProperty("java.vm.name"));
        options.addProperty("availableProcessors", Runtime.getRuntime().availableProcessors());
        gameBudget.budgetMs = bundled ? 5 : new TomlParser().parse(
            Files.readString(Path.of("run/config/ae2-common.toml"))).getInt("craftingCPU.craftingCalculationTimePerTick");
        if (gameBudget.budgetMs <= 0) gameBudget.budgetMs = 5;
        gameBudget.interval = Config.CRAFTING_CALCULATION_PAUSING_INTERVAL.get();
        options.addProperty("craftingCalculationTimePerTickMs", gameBudget.budgetMs);
        options.addProperty("ticksPerSecond", 20);
        options.addProperty("scheduling", "Uninterrupted computation; virtual 20-TPS idle intervals measured at the configured pause checks. Tick wall time is an estimate, not a live-server benchmark.");
        report.add("runtimeConfiguration", options);
    }

    private static void writeReport(Path output, JsonObject report) throws IOException {
        try (var out = Files.newBufferedWriter(output, StandardCharsets.UTF_8)) {
            JSON.toJson(report, out);
        }
    }

    @Test
    void calculateSnapshot() throws Exception {
        var input = System.getenv("PLAN_SNAPSHOT_INPUT");
        boolean bundled = input == null || input.isBlank();
        if (bundled) input = "src/test/resources/com/ae2cpi/crafting/plansnapshot_tds.json";
        var output = Path.of(Objects.requireNonNullElse(System.getenv("PLAN_SNAPSHOT_OUTPUT"),
            "build/reports/plan-snapshot/result.json")).toAbsolutePath();
        reportPath = output;
        var modListField = ModList.class.getDeclaredField("INSTANCE");
        modListField.setAccessible(true);
        if (modListField.get(null) == null) modListField.set(null,
            mock(ModList.class, withSettings().stubOnly()));
        Files.createDirectories(output.getParent());
        var source = Files.readAllBytes(Path.of(input));
        var dataset = JsonParser.parseString(new String(source, StandardCharsets.UTF_8)).getAsJsonObject();
        var baseline = bundled ? CraftingSnapshotBaseline.reference() : null;
        if (bundled) assertEquals("16fa2f507a673f0e7a31578a13d0408c627af49f7dff20d07922591ba5d53852",
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source)), "TDS source changed");
        var root = stack(dataset.getAsJsonObject("root"));
        for (var element : dataset.getAsJsonArray("stock")) {
            var item = stack(element.getAsJsonObject());
            addExact(stock, item.what(), item.amount());
        }
        for (var element : dataset.getAsJsonArray("patterns")) {
            var pattern = new DatasetPattern(patterns.size(), element.getAsJsonObject());
            patterns.add(pattern);
            recipes.computeIfAbsent(pattern.getPrimaryOutput().what(), ignored -> new ObjectArrayList<>()).add(pattern);
        }
        for (var choices : recipes.values())
            choices.sort(Comparator.comparingInt(
                p -> -((DatasetPattern) p).source.get("priority").getAsInt()));

        var report = new JsonObject();
        report.addProperty("formatVersion", 1);
        report.addProperty("sourceFile", Path.of(input).toAbsolutePath().toString());
        report.addProperty("sourceSha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source)));
        report.add("root", dataset.get("root").deepCopy());
        report.addProperty("rootKey", root.what().toString());
        report.add("stock", dataset.get("stock").deepCopy());
        report.addProperty("stockEntries", dataset.getAsJsonArray("stock").size());
        report.addProperty("patternEntries", patterns.size());
        report.addProperty("uniqueKeys", keys.size());
        loadGameConfiguration(report, bundled);
        report.addProperty("recursiveReserve", Config.recursiveIngredientReserveAmount());
        report.addProperty("memoizationCacheSize", cacheSize);
        report.addProperty("adapter", "Exact id/meta/parsed-SNBT identity; static inputs/substitutes; returns appended as per-craft outputs; primary-output recipe index; priority descending, snapshot order for ties. No legacy game recipe callbacks.");
        report.addProperty("patternHashing", "Cached String.hashCode of snapshot_pattern_<index>, matching the reference snapshot fixture; independent of JVM object identity.");
        var timings = new JsonArray();
        report.add("timings", timings);
        System.out.println("SNAPSHOT loaded: " + stock.size() + " stock keys, " + patterns.size() + " patterns, " + keys.size() + " keys");
        writeReport(output, report);
        if (!bundled && Boolean.parseBoolean(System.getenv("PLAN_SNAPSHOT_GRAPH_ONLY"))) {
            var calc = calculation(root);
            long start = System.nanoTime();
            var graph = new GraphBuilder(calc).buildGraph(root.what(), root.amount());
            var diagnostic = new JsonObject();
            diagnostic.addProperty("buildGraphMs", (System.nanoTime() - start) / 1e6);
            diagnostic.addProperty("requiresWholePlanLegacyFallback", false);
            diagnostic.addProperty("constructedGraphNodes", graph.getNodeCount());
            diagnostic.addProperty("constructedGraphEdges", graph.getEdgeCount());
            var kinds = new Object2IntAVLTreeMap<String>();
            var reasons = new Object2IntAVLTreeMap<String>();
            var frontier = new JsonArray();
            var graphNodes = new JsonArray();
            var nodeList = ListTraversal.randomAccess(graph.getAllNodes());
            Object[] nodeElements = ListTraversal.elements(nodeList);
            for (int nodeIndex = 0, nodeCount = nodeList.size(); nodeIndex < nodeCount; nodeIndex++) {
                var node = ListTraversal.get(nodeList, nodeElements, nodeIndex);
                kinds.addTo(node.getKind().name(), 1);
                var detail = item(node.getWhat(), 1);
                detail.addProperty("ordinal", node.getOrdinal());
                detail.addProperty("kind", node.getKind().name());
                detail.addProperty("availableStock", stock.getOrDefault(node.getWhat(), 0L));
                if (node.getPattern() instanceof DatasetPattern p) {
                    detail.addProperty("patternIndex", p.index);
                    detail.add("semanticReasons", semanticReasons(node.getWhat(), p));
                    detail.addProperty("sourceOutputCount", p.source.getAsJsonArray("outputs").size());
                    detail.addProperty("sourceReturnCount", p.source.has("returns") ? p.source.getAsJsonArray("returns").size() : 0);
                    detail.addProperty("adapterOutputCount", p.outputs.size());
                }
                var inputs = new JsonArray();
                var edgeList = ListTraversal.randomAccess(node.getInputs());
                Object[] edgeElements = ListTraversal.elements(edgeList);
                for (int edgeIndex = 0, edgeCount = edgeList.size(); edgeIndex < edgeCount; edgeIndex++) {
                    var edge = ListTraversal.get(edgeList, edgeElements, edgeIndex);
                    var inputDetail = item(edge.inputKey(), edge.amountPerCraft());
                    if (edge.producer() != null)
                        inputDetail.addProperty("producerOrdinal", edge.producer().getOrdinal());
                    inputs.add(inputDetail);
                }
                detail.add("graphInputs", inputs);
                if (node.isLocalUnit()) {
                    detail.addProperty("localReason", node.getLocalReason());
                    detail.add("sourcePattern", ((DatasetPattern) node.getPattern()).source.deepCopy());
                    reasons.addTo(node.getLocalReason(), 1);
                    frontier.add(detail.deepCopy());
                }
                graphNodes.add(detail);
            }
            diagnostic.add("nodesByKind", JSON.toJsonTree(kinds));
            diagnostic.add("frontierReasons", JSON.toJsonTree(reasons));
            diagnostic.add("fallbackFrontier", frontier);
            diagnostic.add("constructedGraph", graphNodes);
            diagnostic.add("fullPrimaryDependencyClosure", dependencyClosure(root.what(), false));
            diagnostic.add("fullAllCandidatesDependencyClosure", dependencyClosure(root.what(), true));
            diagnostic.addProperty("countingNote", "Structural unique keys/patterns, not executed crafts; local graph nodes stop expansion, so their downstream dependencies are absent from the constructed graph. Full closures cross those boundaries, ignore stock availability, and do not execute a plan.");
            report.addProperty("status", "graph_diagnostics_only");
            report.add("graphDiagnostics", diagnostic);
            writeReport(output, report);
            System.out.println("SNAPSHOT graph-only: nodes=" + graph.getNodeCount() + ", kinds=" + kinds + ", frontier=" + reasons);
            return;
        }
        try {
            int runs = bundled ? 2 : Integer.parseInt(Objects.requireNonNullElse(System.getenv("PLAN_SNAPSHOT_RUNS"), "2"));
            for (int run = 0; run < runs; run++) {
                // Release the previous certificate before constructing the next plan.
                report.remove("dispatchOrder");
                int sample = run;
                assertTimeoutPreemptively(Duration.ofSeconds(120), () -> {
                    var calc = calculation(root);
                    var phase = new AtomicReference<>("planning");
                    var monitor = Executors.newSingleThreadScheduledExecutor(r -> {
                        var thread = new Thread(r, "snapshot-progress");
                        thread.setDaemon(true);
                        return thread;
                    });
                    long started = System.nanoTime();
                    monitor.scheduleAtFixedRate(() -> {
                        try {
                            var progress = new JsonObject();
                            progress.addProperty("phase", phase.get());
                            progress.addProperty("elapsedMs", (System.nanoTime() - started) / 1e6);
                            progress.add("metrics", JSON.toJsonTree(calc.getAttemptMetrics().snapshot()));
                            progress.addProperty("memoEntries", memo.size());
                            progress.addProperty("heapUsedBytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
                            var requests = ImprovedCraftingCalculation.class.getDeclaredField("requestStack");
                            requests.setAccessible(true);
                            var chain = new JsonArray();
                            for (var key : ((List<?>) requests.get(calc)).toArray())
                                if (key instanceof AEKey k) chain.add(item(k, 1));
                            progress.add("activeRequestPath", chain);
                            Files.writeString(output.resolveSibling("progress.json"), JSON.toJson(progress), StandardCharsets.UTF_8);
                            Files.writeString(output.resolveSibling("progress-history.jsonl"), progress + System.lineSeparator(), StandardCharsets.UTF_8,
                                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                            System.out.println("SNAPSHOT progress: " + phase.get() + " " + (System.nanoTime() - started) / 1e9 + " s");
                        } catch (
                            Exception ignored) { /* A concurrent request-stack snapshot can race; retry next interval. */ }
                    }, 10, 10, TimeUnit.SECONDS);
                    try {
                        gameBudget.start();
                        var plan = (CraftingPlan) calc.computeOnly();
                        long repaired = System.nanoTime();
                        phase.set("export-and-validation");
                        var timing = new JsonObject();
                        timing.addProperty("sample", sample == 0 ? "cold" : "warm");
                        timing.addProperty("totalMs", (repaired - started) / 1e6);
                        timing.addProperty("estimatedWallTimeAt20TpsMs", (repaired - started + gameBudget.idleNanos) / 1e6);
                        timing.addProperty("virtualYieldCount", gameBudget.yields);
                        timing.addProperty("memoEntriesAtCompletion", memo.size());
                        timings.add(timing);
                        report.addProperty("calculationCompleted", true);
                        writeReport(output, report);
                        exportPlan(report, plan, calc);
                        if (bundled) CraftingSnapshotBaseline.assertNotWorse(plan, this, baseline);
                        var signature = new JsonObject();
                        for (var field : new String[]{"usedItems", "missingItems", "emittedItems", "patterns"})
                            signature.add(field, report.get(field).deepCopy());
                        if (firstPlan == null) firstPlan = signature;
                        else {
                            report.addProperty("coldWarmPlanIdentical", firstPlan.equals(signature));
                            assertEquals(firstPlan, signature, "Cold and warm recipe counts and material amounts must agree");
                        }
                        writeReport(output, report);
                        System.out.println("SNAPSHOT result: calculated=true, stockSufficient=" + plan.missingItems().isEmpty()
                            + ", patterns=" + plan.patternTimes().size() + ", totalMs=" + (repaired - started) / 1e6);
                    } finally {
                        monitor.shutdownNow();
                    }
                });
            }
        } catch (Throwable failure) {
            report.addProperty("status", report.has("calculationCompleted") ? "planned_validation_failed" : "calculation_failed");
            var trace = new StringWriter();
            failure.printStackTrace(new PrintWriter(trace));
            report.addProperty("exception", trace.toString());
            throw failure;
        } finally {
            writeReport(output, report);
            System.out.println("SNAPSHOT report: " + output);
        }
    }

    private JsonArray semanticReasons(AEKey what, DatasetPattern pattern) {
        var result = new JsonArray();
        var alternatives = recipes.getOrDefault(what, List.of());
        if (alternatives.size() > 1) {
            boolean recursive = false;
            var candidateList = ListTraversal.randomAccess(alternatives);
            Object[] candidateElements = ListTraversal.elements(candidateList);
            outer:
            for (int candidateIndex = 0, candidateCount = candidateList.size(); candidateIndex < candidateCount; candidateIndex++) {
                var candidate = ListTraversal.get(candidateList, candidateElements, candidateIndex);
                for (var input : candidate.getInputs()) {
                    for (var option : input.getPossibleInputs())
                        if (option.what().equals(what)) {
                            recursive = true;
                            break outer;
                        }
                }
            }
            result.add(recursive ? "recursive-alternatives" : "pattern-alternatives");
        }
        boolean returnedInput = false;
        outer:
        for (var input : pattern.inputs)
            for (var option : input.possible) {
                var outputList = ListTraversal.randomAccess(pattern.outputs);
                Object[] outputElements = ListTraversal.elements(outputList);
                for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                    var output = ListTraversal.get(outputList, outputElements, outputIndex);
                    if (!output.what().equals(pattern.getPrimaryOutput().what())
                        && output.what().equals(option.what())) {
                        returnedInput = true;
                        break outer;
                    }
                }
            }
        if (returnedInput) result.add("returned-input");
        for (var input : pattern.inputs)
            if (input.possible.length != 1) {
                result.add("multiple-input-candidates");
                break;
            }
        return result;
    }

    private JsonObject dependencyClosure(AEKey root, boolean allCandidates) {
        var pending = new ObjectArrayFIFOQueue<AEKey>();
        var visited = new ObjectOpenHashSet<AEKey>();
        var selected = new ObjectLinkedOpenHashSet<DatasetPattern>();
        var rejected = new JsonArray();
        var semanticCounts = new Object2IntAVLTreeMap<String>();
        pending.enqueue(root);
        int craftable = 0;
        while (!pending.isEmpty()) {
            var what = pending.dequeue();
            if (!visited.add(what)) continue;
            var choices = recipes.getOrDefault(what, List.of());
            if (!choices.isEmpty()) craftable++;
            var choicesList = ListTraversal.randomAccess(choices);
            Object[] choicesElements = ListTraversal.elements(choicesList);
            int choicesSize = choicesList.size();
            for (int i = 0; i < (allCandidates ? choicesSize : Math.min(1, choicesSize)); i++) {
                var p = (DatasetPattern) ListTraversal.get(choicesList, choicesElements, i);
                if (!selected.add(p)) continue;
                var issues = semanticReasons(what, p);
                if (!issues.isEmpty()) {
                    var detail = item(what, 1);
                    detail.addProperty("patternIndex", p.index);
                    detail.add("semanticReasons", issues);
                    detail.addProperty("sourceOutputCount", p.source.getAsJsonArray("outputs").size());
                    detail.addProperty("sourceReturnCount", p.source.has("returns") ? p.source.getAsJsonArray("returns").size() : 0);
                    rejected.add(detail);
                    for (var issue : issues) semanticCounts.addTo(issue.getAsString(), 1);
                }
                for (var input : p.inputs) {
                    if (allCandidates) for (var s : input.possible) pending.enqueue(s.what());
                    else pending.enqueue(input.possible[0].what());
                }
            }
        }
        var result = new JsonObject();
        result.addProperty("uniqueKeys", visited.size());
        result.addProperty("craftableKeys", craftable);
        result.addProperty("uniquePatterns", selected.size());
        result.addProperty("patternsWithFastPathRejectionReasons", rejected.size());
        result.add("reasonsNonExclusive", JSON.toJsonTree(semanticCounts));
        result.add("rejectedPatterns", rejected);
        return result;
    }

    private ImprovedCraftingCalculation calculation(GenericStack root) {
        if (calculationFactory != null) return calculationFactory.get();
        var level = mock(Level.class, withSettings().stubOnly());
        var grid = mock(IGrid.class, withSettings().stubOnly());
        var node = mock(IGridNode.class, withSettings().stubOnly());
        var storage = mock(IStorageService.class, withSettings().stubOnly());
        var service = mock(ICraftingService.class,
            withSettings().stubOnly().extraInterfaces(CraftingServiceIntrospection.class));
        var requester = mock(ICraftingSimulationRequester.class, withSettings().stubOnly());
        var state = new CraftingServiceExtensionRegistry.State(Config.recursiveIngredientReserveAmount(), cacheSize);
        memo = state.prepareForPlanning(0, 0, cacheSize);
        var introspection = (CraftingServiceIntrospection) service;
        when(introspection.ae2cpi$getPlannerState()).thenReturn(state);
        when(introspection.ae2cpi$getPlanningSnapshot()).thenReturn(
            new CraftingPlanningSnapshot(recipes, Set.of(), Map.of(), Map.of(),
                p -> ((DatasetPattern) p).source.get("priority").getAsInt()));
        when(requester.getGridNode()).thenReturn(node);
        when(node.getGrid()).thenReturn(grid);
        when(grid.getStorageService()).thenReturn(storage);
        when(grid.getCraftingService()).thenReturn(service);
        var inventory = new KeyCounter();
        KeyCounterOps.forEach(stock, inventory::set);
        when(storage.getCachedInventory()).thenReturn(inventory);
        calculationFactory = () -> new ImprovedCraftingCalculation(level, grid, requester, root,
            CalculationStrategy.REPORT_MISSING_ITEMS, CraftingPerformanceListener.NOOP, memo,
            gameBudget::pause, ImprovedCraftingCalculation.createNetworkSnapshot(grid, root.what())) {
            @Override
            CraftingPlan repairPlan(CraftingPlan plan) throws InterruptedException {
                if (Boolean.getBoolean("ae2cpi.snapshotDebug")) {
                    var raw = new JsonObject();
                    raw.add("usedItems", counter(plan.usedItems()));
                    raw.add("missingItems", counter(plan.missingItems()));
                    var tasks = new JsonArray();
                    for (var entry : KeyCounterOps.longEntries(plan.patternTimes())) {
                        var task = new JsonObject();
                        task.addProperty("patternIndex", ((DatasetPattern) entry.getKey()).index);
                        task.addProperty("crafts", entry.getLongValue());
                        tasks.add(task);
                    }
                    raw.add("patterns", tasks);
                    try {
                        Files.writeString(reportPath.resolveSibling("raw-plan.json"), JSON.toJson(raw), StandardCharsets.UTF_8);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }
                return super.repairPlan(plan);
            }
        };
        return calculationFactory.get();
    }

    private void exportPlan(JsonObject report, CraftingPlan plan, ImprovedCraftingCalculation calc) throws Exception {
        report.addProperty("status", "planned");
        report.addProperty("calculationCompleted", true);
        report.addProperty("canExecuteWithCurrentStock", plan.missingItems().isEmpty());
        report.addProperty("bytes", plan.bytes());
        report.add("usedItems", counter(plan.usedItems()));
        report.add("missingItems", counter(plan.missingItems()));
        report.add("emittedItems", counter(plan.emittedItems()));
        report.add("metrics", JSON.toJsonTree(calc.getAttemptMetrics().snapshot()));
        var selected = new JsonArray();
        var tasks = new Object2LongLinkedOpenHashMap<DatasetPattern>();
        var pList = ListTraversal.randomAccess(patterns);
        Object[] pElements = ListTraversal.elements(pList);
        for (int pIndex = 0, pCount = pList.size(); pIndex < pCount; pIndex++) {
            var p = ListTraversal.get(pList, pElements, pIndex);
            if (plan.patternTimes().getOrDefault(p, 0L) <= 0) continue;
            long times = plan.patternTimes().getOrDefault(p, 0L);
            tasks.put(p, times);
            var recipe = p.source.deepCopy();
            recipe.addProperty("patternIndex", p.index);
            recipe.addProperty("crafts", times);
            var resolvedInputs = new JsonArray();
            for (var input : p.inputs) resolvedInputs.add(item(input.possible[0].what(), input.multiplier));
            var resolvedOutputs = new JsonArray();
            var productList = ListTraversal.randomAccess(p.outputs);
            Object[] productElements = ListTraversal.elements(productList);
            for (int productIndex = 0, productCount = productList.size(); productIndex < productCount; productIndex++) {
                var product = ListTraversal.get(productList, productElements, productIndex);
                resolvedOutputs.add(item(product.what(), product.amount()));
            }
            recipe.add("resolvedInputs", resolvedInputs);
            recipe.add("resolvedOutputsIncludingReturns", resolvedOutputs);
            selected.add(recipe);
        }
        report.add("patterns", selected);
        var breaks = new JsonArray();
        for (var entryIterator = KeyCounterOps.fastIterator(plan.missingItems()); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            if (entry.getLongValue() <= 0) continue;
            var detail = item(entry.getKey(), entry.getLongValue());
            detail.addProperty("availableStock", stock.getOrDefault(entry.getKey(), 0L));
            detail.addProperty("producerCount", recipes.getOrDefault(entry.getKey(), List.of()).size());
            detail.add("dependencyPath", path(plan.finalOutput().what(), entry.getKey(), tasks.keySet()));
            breaks.add(detail);
        }
        report.add("shortageDetails", breaks);
        long validationStart = System.nanoTime();
        boolean cpuPassed = CraftingCpuReplay.runs(plan, calc);
        report.addProperty("repositoryCpuReplayPassed", cpuPassed);
        var order = new JsonArray();
        var batchList = ListTraversal.randomAccess(plan.dispatchOrder());
        Object[] batchElements = ListTraversal.elements(batchList);
        for (int batchIndex = 0, batchCount = batchList.size(); batchIndex < batchCount; batchIndex++) {
            var batch = ListTraversal.get(batchList, batchElements, batchIndex);
            var block = new JsonObject();
            block.addProperty("repetitions", batch.repetitions());
            block.addProperty("ordered", batch.ordered());
            var steps = new JsonArray();
            var stepList = ListTraversal.randomAccess(batch.steps());
            Object[] stepElements = ListTraversal.elements(stepList);
            for (int stepIndex = 0, stepCount = stepList.size(); stepIndex < stepCount; stepIndex++) {
                var step = ListTraversal.get(stepList, stepElements, stepIndex);
                var instruction = new JsonObject();
                instruction.addProperty("patternIndex", ((DatasetPattern) step.pattern()).index);
                instruction.addProperty("crafts", step.crafts());
                steps.add(instruction);
            }
            block.add("steps", steps);
            order.add(block);
        }
        report.add("dispatchOrder", order);
        var independent = replay(plan, tasks);
        report.add("independentReplay", independent);
        report.addProperty("validationMs", (System.nanoTime() - validationStart) / 1e6);
        assertTrue(cpuPassed, "Repository CPU replay cannot execute the reported plan with reported shortages supplied");
        assertTrue(independent.get("passed").getAsBoolean(), "Independent replay cannot execute the reported plan with reported shortages supplied");
    }

    // Independent serial execution from the exact stock use plus the exact declared shortages.
    private JsonObject replay(CraftingPlan plan, Object2LongLinkedOpenHashMap<DatasetPattern> tasks) {
        var held = new Object2LongLinkedOpenHashMap<AEKey>();
        for (var eIterator = KeyCounterOps.fastIterator(plan.usedItems()); eIterator.hasNext(); ) {
            var e = eIterator.next();
            assertTrue(e.getLongValue() <= stock.getOrDefault(e.getKey(), 0L), "Stock overdraw: " + e.getKey());
            held.put(e.getKey(), e.getLongValue());
        }
        for (var eIterator2 = KeyCounterOps.fastIterator(plan.missingItems()); eIterator2.hasNext(); ) {
            var e = eIterator2.next();
            addExact(held, e.getKey(), e.getLongValue());
        }
        if (!plan.dispatchOrder().isEmpty()) {
            var balance = new Object2ObjectLinkedOpenHashMap<AEKey, BigInteger>();
            KeyCounterOps.forEach(held, (key, amount) -> balance.put(key, BigInteger.valueOf(amount)));
            for (var task : Object2LongMaps.fastIterable(tasks)) {
                var times = BigInteger.valueOf(task.getLongValue());
                for (var input : task.getKey().inputs)
                    balance.merge(input.possible[0].what(),
                        BigInteger.valueOf(input.multiplier).multiply(times).negate(), BigInteger::add);
                var outputList2 = ListTraversal.randomAccess(task.getKey().outputs);
                Object[] outputElements2 = ListTraversal.elements(outputList2);
                for (int outputIndex2 = 0, outputCount2 = outputList2.size(); outputIndex2 < outputCount2; outputIndex2++) {
                    var output = ListTraversal.get(outputList2, outputElements2, outputIndex2);
                    balance.merge(output.what(),
                        BigInteger.valueOf(output.amount()).multiply(times), BigInteger::add);
                }
            }
            var result = new JsonObject();
            result.addProperty("mode", "aggregate balance; execution legality checked by repository compressed replay");
            result.addProperty("reportedShortagesSupplied", true);
            boolean nonnegative = true;
            for (var value : balance.values())
                if (value.signum() < 0) {
                    nonnegative = false;
                    break;
                }
            result.addProperty("passed", nonnegative
                && balance.getOrDefault(plan.finalOutput().what(), BigInteger.ZERO)
                          .compareTo(BigInteger.valueOf(plan.finalOutput().amount())) >= 0);
            var finalInventory = new JsonArray();
            for (var iterator = Object2ObjectMaps.fastIterator(balance); iterator.hasNext(); ) {
                var entry = iterator.next();
                if (entry.getValue().signum() > 0)
                    finalInventory.add(item(entry.getKey(), entry.getValue().longValueExact()));
            }
            result.add("finalInventoryIncludingRoot", finalInventory);
            return result;
        }
        var remaining = new Object2LongLinkedOpenHashMap<>(tasks);
        var order = new JsonArray();
        int passes = 0;
        while (!remaining.isEmpty() && ++passes <= 1_000_000) {
            boolean progressed = false;
            for (var iterator = Object2LongMaps.fastIterator(remaining); iterator.hasNext(); ) {
                var entry = iterator.next();
                var p = entry.getKey();
                var taken = new Object2LongLinkedOpenHashMap<AEKey>();
                boolean available = true;
                for (var i : p.inputs) {
                    long needed = i.getMultiplier();
                    for (var candidate : i.possible) {
                        long free = held.getOrDefault(candidate.what(), 0L) - taken.getOrDefault(candidate.what(), 0L);
                        long count = Math.min(needed, Math.max(0, free));
                        if (count > 0) addExact(taken, candidate.what(), count);
                        needed -= count;
                    }
                    if (needed > 0) {
                        available = false;
                        break;
                    }
                }
                if (!available) continue;
                long crafts = entry.getLongValue();
                for (var e : Object2LongMaps.fastIterable(taken))
                    crafts = Math.min(crafts, held.getLong(e.getKey()) / e.getLongValue());
                for (var e : Object2LongMaps.fastIterable(taken))
                    addExact(held, e.getKey(), -Math.multiplyExact(e.getLongValue(), crafts));
                var oList = ListTraversal.randomAccess(p.outputs);
                Object[] oElements = ListTraversal.elements(oList);
                for (int oIndex = 0, oCount = oList.size(); oIndex < oCount; oIndex++) {
                    var o = ListTraversal.get(oList, oElements, oIndex);
                    addExact(held, o.what(), Math.multiplyExact(o.amount(), crafts));
                }
                var step = new JsonObject();
                step.addProperty("patternIndex", p.index);
                step.addProperty("crafts", crafts);
                var consumed = new JsonArray();
                for (var e : Object2LongMaps.fastIterable(taken))
                    consumed.add(item(e.getKey(), Math.multiplyExact(e.getLongValue(), crafts)));
                step.add("consumed", consumed);
                order.add(step);
                if (crafts == entry.getLongValue()) iterator.remove();
                else entry.setValue(entry.getLongValue() - crafts);
                progressed = true;
            }
            if (!progressed) break;
        }
        var result = new JsonObject();
        result.addProperty("reportedShortagesSupplied", true);
        result.addProperty("passed", remaining.isEmpty() && held.getOrDefault(plan.finalOutput().what(), 0L) >= plan.finalOutput().amount());
        result.addProperty("passes", passes);
        result.add("executionOrder", order);
        var unresolved = new JsonArray();
        KeyCounterOps.forEach(remaining, (p, n) -> {
            var task = new JsonObject();
            task.addProperty("patternIndex", p.index);
            task.addProperty("crafts", n);
            unresolved.add(task);
        });
        result.add("remainingTasks", unresolved);
        var leftovers = new JsonArray();
        KeyCounterOps.forEach(held, (k, n) -> {
            if (n > 0) leftovers.add(item(k, n));
        });
        result.add("finalInventoryIncludingRoot", leftovers);
        return result;
    }

    private boolean produces(DatasetPattern pattern, AEKey key) {
        var outputList3 = ListTraversal.randomAccess(pattern.outputs);
        Object[] outputElements3 = ListTraversal.elements(outputList3);
        for (int outputIndex3 = 0, outputCount3 = outputList3.size(); outputIndex3 < outputCount3; outputIndex3++) {
            var output = ListTraversal.get(outputList3, outputElements3, outputIndex3);
            if (output.what().equals(key)) return true;
        }
        return false;
    }

    private JsonArray path(AEKey root, AEKey target, Set<DatasetPattern> selected) {
        var queue = new ObjectArrayFIFOQueue<AEKey>();
        var parents = new Object2ObjectOpenHashMap<AEKey, AEKey>();
        var via = new Object2IntOpenHashMap<AEKey>();
        queue.enqueue(root);
        parents.put(root, root);
        while (!queue.isEmpty() && !parents.containsKey(target)) {
            var at = queue.dequeue();
            for (var p : selected)
                if (produces(p, at)) {
                    for (var i : p.inputs)
                        for (var possible : i.possible)
                            if (!parents.containsKey(possible.what())) {
                                parents.put(possible.what(), at);
                                via.put(possible.what(), p.index);
                                queue.enqueue(possible.what());
                            }
                }
        }
        var result = new JsonArray();
        if (!parents.containsKey(target)) return result;
        var chain = new ObjectArrayList<AEKey>();
        for (var k = target; ; k = parents.get(k)) {
            chain.add(k);
            if (k.equals(root)) break;
        }
        Collections.reverse(chain);
        var kList = chain;
        Object[] kElements = kList.elements();
        for (int kIndex = 0, kCount = kList.size(); kIndex < kCount; kIndex++) {
            var k = ((AEKey) kElements[kIndex]);
            var step = item(k, 1);
            if (via.containsKey(k)) step.addProperty("viaPatternIndex", via.getInt(k));
            result.add(step);
        }
        return result;
    }

    private JsonArray counter(KeyCounter counter) {
        var list = new ObjectArrayList<JsonObject>();
        for (var eIterator3 = KeyCounterOps.fastIterator(counter); eIterator3.hasNext(); ) {
            var e = eIterator3.next();
            if (e.getLongValue() != 0) list.add(item(e.getKey(), e.getLongValue()));
        }
        list.sort(Comparator.comparing(JsonObject::toString));
        var result = new JsonArray();
        Object[] entries = list.elements();
        for (int i = 0, size = list.size(); i < size; i++) result.add((JsonObject) entries[i]);
        return result;
    }

    private JsonObject item(AEKey what, long count) {
        var result = ((DatasetKey) what).source.deepCopy();
        result.addProperty("count", count);
        result.addProperty("key", what.toString());
        return result;
    }

    AEKey keyFor(JsonObject object) throws Exception {
        String id = object.get("id").getAsString();
        int meta = object.has("meta") ? object.get("meta").getAsInt() : 0;
        var nbt = object.has("nbt") ? TagParser.parseTag(object.get("nbt").getAsString()) : new CompoundTag();
        var identity = new Identity(id, meta, nbt);
        return keys.computeIfAbsent(identity, ignored -> new DatasetKey(identity, object));
    }

    private GenericStack stack(JsonObject object) throws Exception {
        var key = keyFor(object);
        long count = object.get("count").getAsLong();
        if (count <= 0) throw new IllegalArgumentException("Nonpositive amount: " + object);
        return new GenericStack(key, count);
    }

    private static final class GameBudget {
        int interval;
        int budgetMs;
        int calls;
        long sliceStarted;
        long idleNanos;
        long yields;

        void start() {
            calls = 0;
            idleNanos = 0;
            yields = 0;
            sliceStarted = System.nanoTime();
        }

        void pause() throws InterruptedException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (calls++ <= interval) return;
            calls = 0;
            long now = System.nanoTime();
            long elapsed = now - sliceStarted;
            if (elapsed > budgetMs * 1_000_000L) {
                idleNanos += Math.max(0, 50_000_000L - elapsed);
                yields++;
                sliceStarted = now;
            }
        }
    }

    private record Identity(String id, int meta, CompoundTag nbt) {
    }

    private record DatasetInput(GenericStack[] possible, long multiplier) implements IPatternDetails.IInput {
        @Override
        public GenericStack[] getPossibleInputs() {
            return possible;
        }

        @Override
        public long getMultiplier() {
            return multiplier;
        }

        @Override
        public boolean isValid(AEKey input, Level level) {
            for (var option : possible) if (option.what().equals(input)) return true;
            return false;
        }

        @Override
        public AEKey getRemainingKey(AEKey input) {
            return null;
        }
    }

    private final class DatasetKey extends AEKey {
        final Identity identity;
        final JsonObject source;
        final String primary;
        final int hash;

        DatasetKey(Identity identity, JsonObject source) {
            this.identity = identity;
            this.source = source.deepCopy();
            this.hash = identity.hashCode();
            // AEKey.fuzzyEquals compares primary keys by reference, as native item keys do.
            this.primary = (identity.id() + "@" + identity.meta()).intern();
        }

        @Override
        public AEKeyType getType() {
            return type;
        }

        @Override
        public AEKey dropSecondary() {
            return this;
        }

        @Override
        public CompoundTag toTag(HolderLookup.Provider registries) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object getPrimaryKey() {
            return primary;
        }

        @Override
        public ResourceLocation getId() {
            return ResourceLocation.parse(identity.id());
        }

        @Override
        public void writeToPacket(RegistryFriendlyByteBuf output) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected Component computeDisplayName() {
            return Component.literal(toString());
        }

        @Override
        public void addDrops(long amount, List<ItemStack> drops, Level level, BlockPos pos) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean hasComponents() {
            return !identity.nbt().isEmpty();
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            return this == other || other instanceof PlanSnapshotDatasetTest.DatasetKey k && hash == k.hash && identity.equals(k.identity);
        }

        @Override
        public String toString() {
            return identity.id() + "@" + identity.meta() + (hasComponents() ? identity.nbt() : "");
        }
    }

    private final class DatasetPattern implements IPatternDetails, StaticProcessingPattern {
        final int index;
        final int hash;
        final JsonObject source;
        final DatasetInput[] inputs;
        final List<GenericStack> outputs = new ObjectArrayList<>();

        DatasetPattern(int index, JsonObject source) throws Exception {
            this.index = index;
            this.hash = ("snapshot_pattern_" + index).hashCode();
            this.source = source;
            var parsed = new ObjectArrayList<DatasetInput>();
            if (source.has("rawSlots")) {
                var slots = source.getAsJsonArray("rawSlots");
                var substitutes = source.getAsJsonObject("substitutes");
                int slotsSize = slots.size();
                for (int slot = 0; slot < slotsSize; slot++) {
                    if (slots.get(slot).isJsonNull()) continue;
                    var choices = new ObjectLinkedOpenHashSet<AEKey>();
                    var original = stack(slots.get(slot).getAsJsonObject());
                    choices.add(original.what());
                    if (substitutes != null && substitutes.has("" + slot)) {
                        for (var choice : substitutes.getAsJsonArray("" + slot))
                            choices.add(stack(choice.getAsJsonObject()).what());
                    }
                    var options = new GenericStack[choices.size()];
                    int choiceIndex = 0;
                    for (var choice : choices) options[choiceIndex++] = new GenericStack(choice, 1);
                    parsed.add(new DatasetInput(options, original.amount()));
                }
            } else for (var element : source.getAsJsonArray("inputs")) {
                var s = stack(element.getAsJsonObject());
                parsed.add(new DatasetInput(new GenericStack[]{new GenericStack(s.what(), 1)}, s.amount()));
            }
            inputs = parsed.toArray(DatasetInput[]::new);
            for (var o : source.getAsJsonArray("outputs")) outputs.add(stack(o.getAsJsonObject()));
            if (source.has("returns"))
                for (var r : source.getAsJsonArray("returns")) outputs.add(stack(r.getAsJsonObject()));
        }

        @Override
        public AEItemKey getDefinition() {
            return null;
        }

        @Override
        public IInput[] getInputs() {
            return inputs;
        }

        @Override
        public List<GenericStack> getOutputs() {
            return outputs;
        }

        @Override
        public String toString() {
            return "snapshot-pattern-" + index;
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}
