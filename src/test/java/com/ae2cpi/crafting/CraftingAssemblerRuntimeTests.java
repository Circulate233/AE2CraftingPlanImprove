package com.ae2cpi.crafting;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.crafting.ICraftingService;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import appeng.crafting.pattern.AECraftingPattern;
import appeng.me.service.helpers.NetworkCraftingProviders;
import com.ae2cpi.crafting.inv.NetworkCraftingSimulationState;
import com.ae2cpi.util.ListTraversal;
import com.ae2cpi.util.MapTraversal;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapedRecipePattern;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.crafting.CompoundIngredient;
import net.neoforged.neoforge.common.crafting.DataComponentIngredient;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

@GameTestHolder("ae2cpi")
@PrefixGameTestTemplate(false)
public final class CraftingAssemblerRuntimeTests {
    private static AEItemKey plate(int damage) {
        return tool(Items.IRON_PICKAXE, damage);
    }

    private static AECraftingPattern ring(Level level, boolean substitutes, boolean custom) {
        var ingredient = CompoundIngredient.of(DataComponentIngredient.of(true, plate(15).toStack()),
            DataComponentIngredient.of(true, plate(14).toStack()));
        var shape = ShapedRecipePattern.of(Map.of('P', ingredient), "PPP", "P P", "PPP");
        var output = new ItemStack(Items.CARROT);
        var recipe = custom ? new ShapedRecipe("", CraftingBookCategory.MISC, shape, output) {
            @Override
            public boolean isSpecial() {
                return true;
            }

            @Override
            public boolean matches(CraftingInput grid, Level level) {
                return super.matches(grid, level) || jointReplacement(grid);
            }

            private boolean jointReplacement(CraftingInput grid) {
                if (grid.size() != 9 || !grid.getItem(4).isEmpty()) return false;
                for (int i = 0; i < 9; i++) {
                    if (i != 4 && grid.getItem(i).getDamageValue() != 16) return false;
                }
                return true;
            }

            @Override
            public ItemStack assemble(CraftingInput grid, HolderLookup.Provider registries) {
                return matches(grid, level) ? output.copy() : ItemStack.EMPTY;
            }
        } : new ShapedRecipe("", CraftingBookCategory.MISC, shape, output);
        var holder = new RecipeHolder<CraftingRecipe>(ResourceLocation.fromNamespaceAndPath("ae2cpi", "test_ring"), recipe);
        var slots = new ItemStack[9];
        Arrays.fill(slots, plate(15).toStack());
        slots[4] = ItemStack.EMPTY;
        var encoded = PatternDetailsHelper.encodeCraftingPattern(holder, slots, output, substitutes, false);
        // AE2 resolves and retains the recipe when decoding the pattern. Restore the server registry immediately.
        var manager = level.getRecipeManager();
        var saved = manager.getRecipes();
        try {
            manager.replaceRecipes(List.of(holder));
            return new AECraftingPattern(AEItemKey.of(encoded), level);
        } finally {
            manager.replaceRecipes(saved);
        }
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void ringPlansOnlyMissingInputsAndTheirProducers(GameTestHelper helper) throws Exception {
        var level = helper.getLevel();
        var output = AEItemKey.of(Items.CARROT);
        var ingot = AEItemKey.of(Items.IRON_INGOT);
        var encoded = plate(15);
        var alternate = plate(14);
        var ring = ring(level, true, false);
        var fixed = ring(level, false, false);
        var simulation = new CraftingAssemblerSimulation(ring, level);
        helper.assertTrue(!simulation.acceptsReplacement(encoded, plate(1)) && simulation.acceptsReplacement(encoded, alternate),
            "standard ingredient filtering ignored the stack components");
        record Case(boolean substitutes, int stored, int alternatives, int producedDamage, int ingots) {}
        for (var scenario : List.of(new Case(false, 8, 0, 0, 0), new Case(false, 0, 8, 0, 0),
            new Case(true, 8, 0, 0, 0), new Case(true, 0, 0, 0, 0),
            new Case(true, 5, 0, 0, 0), new Case(true, 0, 8, 0, 0), new Case(true, 5, 3, 0, 0),
            new Case(true, 0, 0, 15, 8), new Case(true, 3, 0, 15, 5), new Case(true, 0, 0, 15, 5),
            new Case(true, 0, 0, 14, 8), new Case(true, 3, 0, 14, 5), new Case(true, 0, 0, 14, 5),
            new Case(true, 0, 3, 14, 5))) {
            var pattern = scenario.substitutes ? ring : fixed;
            var stock = new HashMap<AEKey, Long>();
            for (int i = 0; i < 14; i++) stock.put(plate(i), 64L);
            stock.put(encoded, (long) scenario.stored);
            stock.put(alternate, (long) scenario.alternatives);
            stock.put(ingot, (long) scenario.ingots);
            var patterns = new HashMap<AEKey, List<IPatternDetails>>();
            patterns.put(output, List.of(pattern));
            var produced = plate(scenario.producedDamage);
            var producer = processing(List.of(new GenericStack(ingot, 1)), List.of(new GenericStack(produced, 1)));
            boolean hasProducer = scenario.producedDamage != 0;
            if (hasProducer) patterns.put(produced, List.of(producer));
            int alternatives = scenario.substitutes ? scenario.alternatives : 0;
            int needed = 8 - scenario.stored - alternatives;
            int missing = needed - scenario.ingots;
            var state = new CraftingServiceExtensionRegistry.State(0, 0);
            for (int attempt = 0; attempt < 2; attempt++) {
                var calc = calculation(output, 1, patterns, stock, level, state);
                var plan = calc.repairPlan(calc.runGraphBasedAttempt(1));
                helper.assertTrue(plan.patternTimes().getLong(pattern) == 1 && plan.missingItems().get(output) == 0,
                    "ring disappeared from the plan: " + scenario + ", rejection=" + calc.unavailableReason(output));
                helper.assertTrue(plan.patternTimes().getLong(producer) == (hasProducer ? needed : 0),
                    "incorrect upstream batch: " + scenario);
                helper.assertTrue(plan.usedItems().get(encoded) == scenario.stored
                    && plan.usedItems().get(alternate) == alternatives && plan.usedItems().get(ingot) == scenario.ingots,
                    "incorrect stock allocation: " + scenario);
                helper.assertTrue(plan.simulation() == (missing > 0)
                    && plan.missingItems().get(hasProducer ? ingot : encoded) == missing
                    && plan.missingItems().size() == (missing > 0 ? 1 : 0), "incorrect raw shortage: " + scenario);
                helper.assertTrue(CraftingCpuReplay.runs(plan, calc), "ring cannot replay: " + scenario);
                // Display replay can request recipe callbacks from this server thread.
                var pending = plan.requestMetadata().orTimeout(5, java.util.concurrent.TimeUnit.SECONDS);
                level.getServer().managedBlock(pending::isDone);
                var root = pending.join().graph().orElseThrow().nodes().getFirst();
                var displayed = new KeyCounter();
                for (var edge : root.inputs()) displayed.add(edge.inputKey(), edge.needed());
                if (root.localDisplay() != null) {
                    for (var process : root.localDisplay().processes()) {
                        if (process.pattern() != pattern) continue;
                        for (var input : process.inputs()) displayed.add(input.output(), input.amount());
                    }
                }
                int usedAlternate = alternatives + (scenario.producedDamage == 14 ? needed : 0);
                helper.assertTrue(displayed.get(encoded) == 8 - usedAlternate && displayed.get(alternate) == usedAlternate,
                    "ring materials missing from display: " + scenario);
            }
        }
        helper.succeed();
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void customRingPrioritizesDeclaredInputsAndAllowsJointReplacement(GameTestHelper helper) {
        var level = helper.getLevel();
        var pattern = ring(level, true, true);
        var stock = new KeyCounter();
        for (int i = 0; i < 14; i++) stock.set(plate(i), 8);
        var inventory = new NetworkCraftingSimulationState(stock);
        var simulation = new CraftingAssemblerSimulation(pattern, level);
        var selected = simulation.select(inventory, true);
        helper.assertTrue(selected != null && selected.consumed().get(plate(15)) == 8,
            "fuzzy variants exhausted the budget before the encoded grid");
        var outputs = new KeyCounter();
        inventory.insert(plate(14), 8, Actionable.MODULATE);
        var inputs = CraftingAssemblerSimulation.extractInputs(pattern, inventory, level, outputs, new KeyCounter(), 1);
        helper.assertTrue(inputs != null && inputs.length == 1 && inputs[0].get(plate(14)) == 8
            && outputs.get(AEItemKey.of(Items.CARROT)) == 1, "CPU missed the declared substitute");
        var joint = new NetworkCraftingSimulationState(new KeyCounter());
        joint.insert(plate(16), 7, Actionable.MODULATE);
        helper.assertTrue(CraftingAssemblerSimulation.extractInputs(pattern, joint, level, outputs, new KeyCounter(), 1) == null
            && joint.getAvailableAmount(plate(16)) == 7, "CPU invented or consumed missing inputs");
        joint.insert(plate(16), 1, Actionable.MODULATE);
        var result = simulation.select(joint, false);
        helper.assertTrue(result != null && result.consumed().get(plate(16)) == 8,
            "a custom replacement legal only as a group was filtered out");
        helper.succeed();
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void assemblerRemaindersSupplyTheOtherInputsOfItsParentPlan(GameTestHelper helper) throws Exception {
        var assembler = new ToolPattern(Items.HAY_BLOCK, 1) {
            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingInput grid) {
                var result = NonNullList.withSize(grid.size(), ItemStack.EMPTY);
                result.set(0, new ItemStack(Items.BUCKET));
                return result;
            }
        };
        var carrot = AEItemKey.of(Items.CARROT);
        var bucket = AEItemKey.of(Items.BUCKET);
        var result = AEItemKey.of(Items.GOLD_INGOT);
        var finish = processing(List.of(new GenericStack(carrot, 1), new GenericStack(bucket, 3)),
            List.of(new GenericStack(result, 1)));
        var calc = calculation(result, 1,
            Map.of(result, List.of(finish), carrot, List.of(assembler)), Map.of(AEItemKey.of(Items.HAY_BLOCK), 3L),
            helper.getLevel());
        var plan = calc.repairPlan(calc.runCraftAttempt(1, 1));
        helper.assertTrue(plan.missingItems().isEmpty(), "the planner failed to grow the assembler batch for sibling remainders");
        helper.assertTrue(plan.patternTimes().getLong(assembler) == 3, "the three buckets require three complete grids");
        helper.assertTrue(plan.usedItems().get(AEItemKey.of(Items.HAY_BLOCK)) == 3, "the extra grids lost their input accounting");
        helper.assertTrue(CraftingCpuReplay.runs(plan, calc), "the plan cannot actually execute");
        helper.succeed();
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void returnedPrimaryOutputUsesItsRealNetYieldAndArrivalLedger(GameTestHelper helper) throws Exception {
        var recipe = new ToolPattern(Items.CARROT, 1) {
            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingInput grid) {
                var result = NonNullList.withSize(grid.size(), ItemStack.EMPTY);
                result.set(0, new ItemStack(Items.CARROT));
                return result;
            }
        };
        var carrot = AEItemKey.of(Items.CARROT);
        var calc = calculation(carrot, 1000, Map.of(carrot, List.of(recipe)), Map.of(carrot, 1L), helper.getLevel());
        var inventory = new KeyCounter();
        inventory.set(carrot, 1);
        var selected = new CraftingAssemblerSimulation(recipe, helper.getLevel())
            .select(new NetworkCraftingSimulationState(inventory), false);
        helper.assertTrue(selected != null && selected.output().get(carrot) == 2, "the complete grid must produce two carrots");
        var raw = calc.runCraftAttempt(1000, 1000);
        helper.assertTrue(raw != null && raw.missingItems().isEmpty(),
            "grid discovery lost its primary-output seed: " + (raw == null ? "no plan"
                : "missing=" + raw.missingItems().get(carrot) + ", stock=" + raw.usedItems().get(carrot)
                    + ", crafts=" + raw.patternTimes().getLong(recipe)));
        var plan = calc.repairPlan(raw);
        helper.assertTrue(plan.missingItems().isEmpty(), "repair lost primary-output production: " + plan.missingItems());
        helper.assertTrue(plan.patternTimes().getLong(recipe) == 1000, "the actual complete grid has a net yield of one");
        helper.assertTrue(plan.usedItems().get(carrot) == 1, "the requested item was consumed from stock instead of crafted");
        helper.assertTrue(plan.intermediateFinalOutputAmount() == 1000,
            "the output arrival ledger omitted grid remainders: " + plan.intermediateFinalOutputAmount());
        var metadata = plan.requestMetadata().get(5, java.util.concurrent.TimeUnit.SECONDS).graph().orElseThrow();
        helper.assertTrue(metadata.requestedAmount() == 1000, "the displayed request differs from the executable plan");
        boolean hasActualInput = false;
        var inputList = ListTraversal.randomAccess(metadata.nodes().getFirst().localDisplay().processes().getFirst().inputs());
        Object[] inputElements = ListTraversal.elements(inputList);
        for (int inputIndex = 0, inputCount = inputList.size(); inputIndex < inputCount; inputIndex++) {
            var input = ListTraversal.get(inputList, inputElements, inputIndex);
            if (input.output().equals(carrot) && input.amount() == 1000) {
                hasActualInput = true;
                break;
            }
        }
        helper.assertTrue(hasActualInput,
            "metadata did not retain the actual substituted input allocation");
        helper.succeed();
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void rejectedCachedRecipeKeepsOnlyItsUnstockedShareMissing(GameTestHelper helper) throws Exception {
        var raw = AEItemKey.of(Items.STICK);
        var part = AEItemKey.of(Items.CARROT);
        var target = AEItemKey.of(Items.GOLD_INGOT);
        var recipe = new ToolPattern(Items.STICK, 1) {
            boolean enabled = true;

            @Override
            public ItemStack assemble(CraftingInput grid, Level level) {
                evaluations.incrementAndGet();
                return enabled ? new ItemStack(Items.CARROT) : ItemStack.EMPTY;
            }

            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingInput grid) {
                return NonNullList.withSize(grid.size(), ItemStack.EMPTY);
            }
        };
        var root = processing(List.of(new GenericStack(part, 1)), List.of(new GenericStack(target, 1)));
        var patterns = Map.<AEKey, List<IPatternDetails>>of(target, List.of(root), part, List.of(recipe));
        var stock = Map.<AEKey, Long>of(part, 1L, raw, 2L);
        var state = new CraftingServiceExtensionRegistry.State(0, 0);
        var first = calculation(target, 3, patterns, stock, helper.getLevel(), state);
        var complete = first.runGraphBasedAttempt(3);
        helper.assertTrue(complete.missingItems().isEmpty(), "initial recipe should be valid: " + complete.missingItems());
        helper.assertTrue(state.peekCachedGraph(target) != null, "graph was not cached");
        recipe.enabled = false;
        var second = calculation(target, 3, patterns, stock, helper.getLevel(), state);
        var partial = second.repairPlan(second.runGraphBasedAttempt(3));
        helper.assertTrue(partial.usedItems().get(part) == 1, "lost partial stock");
        helper.assertTrue(partial.missingItems().get(part) == 2, "incorrect intermediate shortage");
        helper.assertTrue(partial.patternTimes().getLong(root) == 3 && partial.patternTimes().getLong(recipe) == 0,
            "a rejected recipe survived the cache hit");
        var reason = second.unavailableReason(part);
        helper.assertTrue(reason != null && reason.getDiagnosticDetails().contains("actualOutput="),
            "the cached rejection lost its diagnostics");
        helper.assertTrue(CraftingCpuReplay.runs(partial, second), "partial plan cannot run with supplied inputs");
        var fallback = processing(List.of(new GenericStack(raw, 1)), List.of(new GenericStack(part, 1)));
        var alternate = calculation(part, 3, Map.of(part, List.of(recipe, fallback)), stock, helper.getLevel());
        var plan = alternate.repairPlan(alternate.runGraphBasedAttempt(3));
        helper.assertTrue(plan.patternTimes().getLong(fallback) == 3 && plan.missingItems().get(raw) == 1,
            "preferred recipe rejection hid the usable alternative");
        helper.succeed();
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void sharedGridInputIsReplacedAfterSiblingCraft(GameTestHelper helper) throws Exception {
        var raw = AEItemKey.of(Items.STICK);
        var part = AEItemKey.of(Items.PAPER);
        var sibling = AEItemKey.of(Items.APPLE);
        var target = AEItemKey.of(Items.CARROT);
        var first = processing(List.of(new GenericStack(raw, 1)), List.of(new GenericStack(part, 1)));
        var second = processing(List.of(new GenericStack(part, 1)), List.of(new GenericStack(sibling, 1)));
        var root = new ToolPattern(Items.PAPER, 2) {
            @Override
            public ItemStack assemble(CraftingInput grid, Level level) {
                return grid.getItem(0).is(Items.PAPER) && grid.getItem(1).is(Items.APPLE)
                    ? new ItemStack(Items.CARROT) : ItemStack.EMPTY;
            }

            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingInput grid) {
                return NonNullList.withSize(grid.size(), ItemStack.EMPTY);
            }
        };
        root.getInputs()[1] = processing(List.of(new GenericStack(sibling, 1)), root.getOutputs()).getInputs()[0];
        for (int stored = 0; stored <= 1; stored++) {
            var calc = calculation(target, 2, Map.of(target, List.of(root), sibling, List.of(second), part, List.of(first)),
                Map.of(raw, 3L, part, (long) stored), helper.getLevel());
            var plan = calc.repairPlan(calc.runCraftAttempt(2, 2));
            helper.assertTrue(plan.patternTimes().getLong(first) == 4 - stored, "incorrect shared input count: "
                + plan.patternTimes().getLong(first) + ", stored=" + stored + ", missing=" + plan.missingItems());
            helper.assertTrue(plan.patternTimes().getLong(second) == 2, "sibling was omitted");
            helper.assertTrue(plan.missingItems().get(raw) == 1 - stored, "incorrect raw shortage");
            helper.assertTrue(CraftingCpuReplay.runs(plan, calc), "shared grid plan cannot execute");
        }
        helper.succeed();
    }

    private static ImprovedCraftingCalculation calculation(AEKey output, long amount,
            Map<AEKey, List<IPatternDetails>> patterns, Map<AEKey, Long> stock, Level level) {
        return calculation(output, amount, patterns, stock, level, new CraftingServiceExtensionRegistry.State(0, 0));
    }

    private static ImprovedCraftingCalculation calculation(AEKey output, long amount,
            Map<AEKey, List<IPatternDetails>> patterns, Map<AEKey, Long> stock, Level level,
            CraftingServiceExtensionRegistry.State state) {
        var snapshot = new CraftingPlanningSnapshot(patterns, java.util.Set.of(), Map.of(), Map.of());
        var service = (ICraftingService) java.lang.reflect.Proxy.newProxyInstance(
            CraftingAssemblerRuntimeTests.class.getClassLoader(),
            new Class<?>[]{ICraftingService.class, CraftingServiceIntrospection.class}, (proxy, method, args) -> switch (method.getName()) {
                case "ae2cpi$getPlannerState" -> state;
                case "ae2cpi$getPlanningSnapshot" -> snapshot;
                case "ae2cpi$getProvidersSnapshot" -> List.of();
                default -> throw new AssertionError("Unexpected crafting service call: " + method);
            });
        var grid = (IGrid) java.lang.reflect.Proxy.newProxyInstance(CraftingAssemblerRuntimeTests.class.getClassLoader(),
            new Class<?>[]{IGrid.class}, (proxy, method, args) -> {
                if (method.getName().equals("getCraftingService")) return service;
                throw new AssertionError("Unexpected grid call: " + method);
            });
        var requester = (ICraftingSimulationRequester) java.lang.reflect.Proxy.newProxyInstance(
            CraftingAssemblerRuntimeTests.class.getClassLoader(), new Class<?>[]{ICraftingSimulationRequester.class},
            (proxy, method, args) -> { throw new AssertionError("Unexpected requester call: " + method); });
        var inventory = new KeyCounter();
        for (var iterator = MapTraversal.fastIterator(stock); iterator.hasNext(); ) {
            var entry = iterator.next();
            inventory.set(entry.getKey(), entry.getValue());
        }
        return new ImprovedCraftingCalculation(level, grid, requester, new GenericStack(output, amount),
            CalculationStrategy.REPORT_MISSING_ITEMS, CraftingPerformanceListener.NOOP, null, () -> {},
            new NetworkCraftingSimulationState(inventory));
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void snapshotsPreserveRegisteredPriorityAcrossProviderChanges(GameTestHelper helper) {
        record Provider(List<IPatternDetails> patterns, int priority) implements ICraftingProvider {
            @Override public List<IPatternDetails> getAvailablePatterns() { return patterns; }
            @Override public int getPatternPriority() { return priority; }
            @Override public boolean pushPattern(IPatternDetails pattern, KeyCounter[] inputs) { return false; }
            @Override public boolean isBusy() { return false; }
        }
        var providers = new NetworkCraftingProviders();
        var snapshots = (CraftingProviderSnapshot) providers;
        var output = AEItemKey.of(Items.GOLD_INGOT);
        var products = List.of(new GenericStack(output, 1));
        var first = processing(List.of(new GenericStack(AEItemKey.of(Items.IRON_INGOT), 1)), products);
        var second = processing(List.of(new GenericStack(AEItemKey.of(Items.COPPER_INGOT), 1)), products);
        var base = new Provider(List.of(first, second), 0);
        var override = new Provider(List.of(second), 10);
        providers.addProvider(base);
        var tied = snapshots.ae2cpi$getPlanningSnapshot();
        providers.addProvider(override);
        var preferred = snapshots.ae2cpi$getPlanningSnapshot();
        helper.assertTrue(tied.hasTopPriority(output, first) && tied.hasTopPriority(output, second),
            "a new registration changed the previous snapshot");
        helper.assertTrue(!preferred.hasTopPriority(output, first) && preferred.hasTopPriority(output, second),
            "duplicate recipe did not inherit its highest registered priority");
        providers.removeProvider(override);
        helper.assertTrue(snapshots.ae2cpi$getPlanningSnapshot().hasTopPriority(output, first),
            "removing the override did not restore the tie");
        providers.removeProvider(base);
        helper.assertTrue(!snapshots.ae2cpi$getPlanningSnapshot().hasTopPriority(output, second),
            "removed recipe still has priority");
        helper.succeed();
    }

    private static IPatternDetails processing(List<GenericStack> inputs, List<GenericStack> outputs) {
        inputs = ListTraversal.randomAccess(inputs);
        var slots = new IPatternDetails.IInput[inputs.size()];
        var inputsList = ListTraversal.randomAccess(inputs);
        Object[] inputsElements = ListTraversal.elements(inputsList);
        for (int slot = 0; slot < slots.length; slot++) {
            var stack = ListTraversal.get(inputsList, inputsElements, slot);
            slots[slot] = new IPatternDetails.IInput() {
                @Override
                public GenericStack[] getPossibleInputs() {
                    return new GenericStack[]{stack};
                }

                @Override
                public long getMultiplier() {
                    return 1;
                }

                @Override
                public boolean isValid(AEKey key, Level level) {
                    return stack.what().equals(key);
                }

                @Override
                public AEKey getRemainingKey(AEKey key) {
                    return null;
                }
            };
        }
        return new IPatternDetails() {
            @Override public AEItemKey getDefinition() { return AEItemKey.of(Items.PAPER); }
            @Override public IInput[] getInputs() { return slots; }
            @Override public List<GenericStack> getOutputs() { return outputs; }
        };
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void persistentCatalystBatchesAMillionCraftsFromOneObservedGrid(GameTestHelper helper) {
        var recipe = new ToolPattern(Items.NETHERITE_PICKAXE, 1) {
            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingInput grid) {
                var result = NonNullList.withSize(grid.size(), ItemStack.EMPTY);
                result.set(0, grid.getItem(0).copy());
                return result;
            }
        };
        var stock = new KeyCounter();
        stock.set(tool(Items.NETHERITE_PICKAXE, 0), 1);
        var inventory = new NetworkCraftingSimulationState(stock);
        var simulation = new CraftingAssemblerSimulation(recipe, helper.getLevel());
        var batch = CraftingAssemblerBatch.plan(simulation, simulation.select(inventory, false), inventory, 1_000_000);
        helper.assertTrue(batch.crafts == 1_000_000, "the reusable catalyst did not supply the whole batch");
        helper.assertTrue(recipe.evaluations.get() == 1, "the batch replayed its unchanged recipe once per craft");
        batch.apply(inventory);
        helper.assertTrue(inventory.getAvailableAmount(tool(Items.NETHERITE_PICKAXE, 0)) == 1,
            "batching lost or multiplied the catalyst");
        helper.succeed();
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void stackedRemaindersInAnEmptySlotReachTheCpuAccounting(GameTestHelper helper) {
        var recipe = new ToolPattern(Items.STONE_AXE, 2) {
            @Override
            public void fillCraftingGrid(KeyCounter[] table, CraftingGridAccessor grid) {
                for (int i = 0; i < table.length; i++) {
                    var key = table[i].getFirstKey();
                    grid.set(i * 2, ((AEItemKey) key).toStack());
                    table[i].remove(key, 1);
                }
            }

            @Override
            public ItemStack assemble(CraftingInput input, Level level) {
                return input.getItem(0).is(Items.STONE_AXE) && input.getItem(2).is(Items.STONE_AXE)
                    ? new ItemStack(Items.CARROT) : ItemStack.EMPTY;
            }

            @Override
            public NonNullList<ItemStack> getRemainingItems(CraftingInput input) {
                var result = NonNullList.withSize(input.size(), ItemStack.EMPTY);
                result.set(1, new ItemStack(Items.GLASS_BOTTLE, 2));
                return result;
            }
        };
        var stock = new KeyCounter();
        stock.set(tool(Items.STONE_AXE, 0), 2);
        var inventory = new NetworkCraftingSimulationState(stock);
        var outputs = new KeyCounter();
        var returned = new KeyCounter();
        var inputs = CraftingAssemblerSimulation.extractInputs(recipe, inventory, helper.getLevel(), outputs, returned, 1);
        helper.assertTrue(inputs != null, "the complete grid could not be extracted");
        helper.assertTrue(returned.get(AEItemKey.of(Items.GLASS_BOTTLE)) == 2,
            "stacked remainders from an originally empty slot were lost");
        helper.assertTrue(outputs.get(AEItemKey.of(Items.CARROT)) == 1, "declared recipe output was lost");
        helper.assertTrue(inventory.getAvailableAmount(tool(Items.STONE_AXE, 0)) == 0, "the extraction did not consume its inputs");
        helper.succeed();
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void jointGridSelectionAndDestructiveAdapters(GameTestHelper helper) {
        var recipe = new ToolPattern(Items.IRON_PICKAXE, 2);
        var stock = new KeyCounter();
        stock.set(tool(Items.IRON_PICKAXE, 0), 1);
        stock.set(tool(Items.IRON_PICKAXE, 1), 2);
        var inventory = new NetworkCraftingSimulationState(stock);
        var simulation = new CraftingAssemblerSimulation(recipe, helper.getLevel());
        var first = simulation.select(inventory, false);
        helper.assertTrue(first != null, "the two equal-damage tools form a valid complete grid");
        helper.assertTrue(first.consumed().get(tool(Items.IRON_PICKAXE, 1)) == 2,
            "input selection used independently valid tools that cannot craft together");
        int evaluated = recipe.evaluations.get();
        helper.assertTrue(simulation.select(inventory, false) == first, "unchanged inventory should reuse its grid");
        helper.assertTrue(evaluated == recipe.evaluations.get(), "cached selection re-ran the recipe callback");
        inventory.extract(tool(Items.IRON_PICKAXE, 1), 2, Actionable.MODULATE);
        inventory.insert(tool(Items.IRON_PICKAXE, 2), 2, Actionable.MODULATE);
        var next = simulation.select(inventory, false);
        helper.assertTrue(next != null && next.returned().isEmpty(), "depleted tools should disappear from the next grid");
        helper.assertTrue(first.returned().get(tool(Items.IRON_PICKAXE, 2)) == 2,
            "scratch reuse mutated the previously published grid result");
        helper.succeed();
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void finiteToolLifetimeIsBatchedWithoutInventingReplacementTools(GameTestHelper helper) {
        var recipe = new ToolPattern(Items.DIAMOND_PICKAXE, 1);
        var stock = new KeyCounter();
        stock.set(tool(Items.DIAMOND_PICKAXE, 0), 1);
        var inventory = new NetworkCraftingSimulationState(stock);
        var simulation = new CraftingAssemblerSimulation(recipe, helper.getLevel());
        var first = simulation.select(inventory, false);
        helper.assertTrue(first != null, "fresh tool must start a craft");
        var batch = CraftingAssemblerBatch.plan(simulation, first, inventory, 1_000_000);
        helper.assertTrue(batch.crafts == 3, "one tool must supply exactly its three observed durability states");
        batch.apply(inventory);
        helper.assertTrue(inventory.getAvailableAmount(AEItemKey.of(Items.CARROT)) == 3,
            "batch output does not match the finite tool lifetime");
        helper.assertTrue(simulation.select(inventory, false) == null, "a consumed tool was recreated by batch accounting");
        helper.succeed();
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_cpu_runtime", timeoutTicks = 200)
    public static void resultHooksRunOnTheServerThreadWithCalculationLocalState(GameTestHelper helper) {
        var recipe = new ToolPattern(Items.GOLDEN_PICKAXE, 1);
        var stock = new KeyCounter();
        stock.set(tool(Items.GOLDEN_PICKAXE, 0), 1);
        var callbacks = new AtomicInteger();
        Consumer<PlayerEvent.ItemCraftedEvent> listener = event -> {
            if (!event.getInventory().getItem(0).is(Items.GOLDEN_PICKAXE)) return;
            helper.assertTrue(helper.getLevel().getServer().isSameThread(), "recipe event ran off the server thread");
            helper.assertTrue(event.getEntity().level().isClientSide(), "recipe event received a live crafting level");
            callbacks.incrementAndGet();
            event.getCrafting().set(DataComponents.CUSTOM_NAME, Component.literal("changed by crafting hook"));
        };
        NeoForge.EVENT_BUS.addListener(listener);
        try {
            var simulation = new CraftingAssemblerSimulation(recipe, helper.getLevel());
            helper.assertTrue(simulation.select(new NetworkCraftingSimulationState(stock), false) == null,
                "a hook-mutated result must be checked against the encoded output");
            helper.assertTrue(callbacks.get() > 0, "planning omitted the crafting event");
        } finally {
            NeoForge.EVENT_BUS.unregister(listener);
        }
        helper.assertTrue(new CraftingAssemblerSimulation(recipe, helper.getLevel())
            .select(new NetworkCraftingSimulationState(stock), false) != null,
            "a later calculation reused a failed evaluation from another calculation");
        helper.succeed();
    }

    private static AEItemKey tool(Item item, int damage) {
        var stack = new ItemStack(item);
        if (stack.isDamageableItem()) stack.setDamageValue(damage);
        return AEItemKey.of(stack);
    }

    private static class ToolPattern implements IMolecularAssemblerSupportedPattern {
        private final Item tool;
        private final IInput[] inputs;
        final AtomicInteger evaluations = new AtomicInteger();

        ToolPattern(Item tool, int slots) {
            this.tool = tool;
            inputs = new IInput[slots];
            for (int i = 0; i < slots; i++) inputs[i] = new IInput() {
                @Override
                public GenericStack[] getPossibleInputs() {
                    return new GenericStack[]{new GenericStack(tool(tool, 0), 1)};
                }
                @Override
                public long getMultiplier() {
                    return 1;
                }
                @Override
                public boolean isValid(AEKey key, Level level) {
                    return key instanceof AEItemKey item && item.getItem() == tool;
                }
                @Override
                public AEKey getRemainingKey(AEKey key) {
                    return null;
                }
            };
        }

        @Override

        public AEItemKey getDefinition() {

            return AEItemKey.of(Items.PAPER);

        }
        @Override
        public IInput[] getInputs() {
            return inputs;
        }
        @Override
        public List<GenericStack> getOutputs() {
            return List.of(new GenericStack(AEItemKey.of(Items.CARROT), 1));
        }
        @Override
        public boolean isItemValid(int slot, AEItemKey key, Level level) {
            return key.getItem() == tool;
        }
        @Override
        public boolean isSlotEnabled(int slot) {
            return slot < inputs.length;
        }

        @Override
        public void fillCraftingGrid(KeyCounter[] table, CraftingGridAccessor grid) {
            for (int i = 0; i < table.length; i++) {
                for (var entryIterator = KeyCounterOps.fastIterator(table[i]); entryIterator.hasNext(); ) {
                    var entry = entryIterator.next();
                    if (entry.getLongValue() > 0) {
                        grid.set(i, ((AEItemKey) entry.getKey()).toStack());
                        table[i].remove(entry.getKey(), 1);
                        break;
                    }
                }
            }
        }

        @Override
        public ItemStack assemble(CraftingInput grid, Level level) {
            evaluations.incrementAndGet();
            for (int i = 0; i < inputs.length; i++) {
                if (!grid.getItem(i).is(tool) || grid.getItem(i).getDamageValue() != grid.getItem(0).getDamageValue()) {
                    return ItemStack.EMPTY;
                }
            }
            return new ItemStack(Items.CARROT);
        }

        @Override
        public NonNullList<ItemStack> getRemainingItems(CraftingInput grid) {
            var result = NonNullList.withSize(grid.size(), ItemStack.EMPTY);
            for (int i = 0; i < inputs.length; i++) {
                int damage = grid.getItem(i).getDamageValue();
                if (damage < 2) result.set(i, tool(tool, damage + 1).toStack());
            }
            return result;
        }
    }
}
