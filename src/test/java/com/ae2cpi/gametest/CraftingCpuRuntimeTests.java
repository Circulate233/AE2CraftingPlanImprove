package com.ae2cpi.gametest;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.core.definitions.AEBlocks;
import appeng.crafting.execution.CraftingCpuLogic;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import appeng.me.helpers.MachineSource;
import appeng.me.service.CraftingService;
import appeng.server.testplots.TestPlotClass;
import appeng.server.testplots.TestPlotCollection;
import appeng.server.testplots.TestPlotGenerator;
import appeng.server.testworld.PlotBuilder;
import appeng.server.testworld.PlotTestHelper;
import com.ae2cpi.AE2CPIItems;
import com.ae2cpi.AE2CraftingPlanImprove;
import com.ae2cpi.crafting.CraftingPlan;
import com.ae2cpi.crafting.ExecutingCraftingJobExtension;
import com.ae2cpi.crafting.ExecutingCraftingJobNbt;
import com.ae2cpi.crafting.ExecutingCraftingTaskExtension;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.force.ForceCraftingCpuCluster;
import com.ae2cpi.force.ForceCraftingService;
import com.ae2cpi.mixins.force.CraftingCpuLogicAccessor;
import com.ae2cpi.mixins.force.CraftingServiceAccessor;
import com.ae2cpi.mixins.force.ExecutingCraftingJobAccessor;
import com.ae2cpi.upgrade.PatternProviderUpgradeHost;
import com.ae2cpi.util.ListTraversal;
import com.ae2cpi.util.MapTraversal;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@TestPlotClass
@GameTestHolder(AE2CraftingPlanImprove.MODID)
@PrefixGameTestTemplate(false)
public final class CraftingCpuRuntimeTests {
    private static final BlockPos GRID_POS = BlockPos.ZERO;
    private static final BlockPos PROVIDER_POS = new BlockPos(0, 0, -3);
    private static final BlockPos INTERFACE_POS = new BlockPos(0, 0, -3);

    private CraftingCpuRuntimeTests() {
    }

    @TestPlotGenerator
    public static void generate(TestPlotCollection tests) {
        tests.add(ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "crafting_plan_conversions"),
            CraftingCpuRuntimeTests::buildConversions);
        tests.add(ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "crafting_plan_assembler"),
            CraftingCpuRuntimeTests::buildAssembler);
        tests.add(
            ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "crafting_cpu_runtime"),
            CraftingCpuRuntimeTests::build);
        tests.add(
            ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "crafting_cpu_recursive_intermediate"),
            CraftingCpuRuntimeTests::buildRecursive);
        tests.add(
            ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "crafting_cpu_positive_net_cycle"),
            CraftingCpuRuntimeTests::buildPositiveNetCycle);
        tests.add(
            ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "crafting_cpu_positive_net_cycle_native"),
            CraftingCpuRuntimeTests::buildPositiveNetCycleNative);
        tests.add(
            ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "crafting_cpu_positive_net_cycle_ae2items"),
            CraftingCpuRuntimeTests::buildPositiveNetCycleAe2Items);
        tests.add(
            ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "crafting_cpu_positive_net_cycle_ae2items_native"),
            CraftingCpuRuntimeTests::buildPositiveNetCycleAe2ItemsNative);
        tests.add(
            ResourceLocation.fromNamespaceAndPath(AE2CraftingPlanImprove.MODID, "force_crafting_card_interface"),
            CraftingCpuRuntimeTests::buildForceCraftingCardInterface);
    }

    @GameTest(
        templateNamespace = AE2CraftingPlanImprove.MODID,
        template = "crafting_cpu_runtime",
        timeoutTicks = 400,
        setupTicks = 30)
    public static void craftingCpuRuntime(GameTestHelper rawHelper) {
        testRuntime(new PlotTestHelper(new BlockPos(1, 1, 5), rawHelper.testInfo));
    }

    @GameTest(
        templateNamespace = AE2CraftingPlanImprove.MODID,
        template = "crafting_cpu_recursive_intermediate",
        timeoutTicks = 400,
        setupTicks = 30)
    public static void craftingCpuRecursiveIntermediate(GameTestHelper rawHelper) {
        testRecursiveIntermediate(new PlotTestHelper(new BlockPos(1, 1, 5), rawHelper.testInfo), false);
    }

    @GameTest(
        templateNamespace = AE2CraftingPlanImprove.MODID,
        template = "crafting_cpu_recursive_intermediate",
        timeoutTicks = 400,
        setupTicks = 30)
    public static void craftingCpuReceivesSeedBeforeSubmission(GameTestHelper rawHelper) {
        testRecursiveIntermediate(new PlotTestHelper(new BlockPos(1, 1, 5), rawHelper.testInfo), true);
    }

    @GameTest(
        templateNamespace = AE2CraftingPlanImprove.MODID,
        template = "crafting_cpu_positive_net_cycle",
        timeoutTicks = 400,
        setupTicks = 30)
    public static void craftingCpuPositiveNetCycle(GameTestHelper rawHelper) {
        testPositiveNetCycle(new PlotTestHelper(new BlockPos(1, 1, 5), rawHelper.testInfo));
    }

    @GameTest(
        templateNamespace = AE2CraftingPlanImprove.MODID,
        template = "crafting_cpu_positive_net_cycle_native",
        timeoutTicks = 400,
        setupTicks = 30)
    public static void craftingCpuPositiveNetCycleNative(GameTestHelper rawHelper) {
        testPositiveNetCycleNative(new PlotTestHelper(new BlockPos(1, 1, 5), rawHelper.testInfo));
    }

    @GameTest(
        templateNamespace = AE2CraftingPlanImprove.MODID,
        template = "crafting_cpu_positive_net_cycle_ae2items",
        timeoutTicks = 400,
        setupTicks = 30)
    public static void craftingCpuPositiveNetCycleAe2Items(GameTestHelper rawHelper) {
        testPositiveNetCycleAe2Items(new PlotTestHelper(new BlockPos(1, 1, 5), rawHelper.testInfo));
    }

    @GameTest(
        templateNamespace = AE2CraftingPlanImprove.MODID,
        template = "crafting_cpu_positive_net_cycle_ae2items_native",
        timeoutTicks = 400,
        setupTicks = 30)
    public static void craftingCpuPositiveNetCycleAe2ItemsNative(GameTestHelper rawHelper) {
        testPositiveNetCycleAe2ItemsNative(new PlotTestHelper(new BlockPos(1, 1, 5), rawHelper.testInfo));
    }

    @GameTest(
        templateNamespace = AE2CraftingPlanImprove.MODID,
        template = "force_crafting_card_interface",
        timeoutTicks = 400,
        setupTicks = 30)
    public static void forceCraftingCardInterface(GameTestHelper rawHelper) {
        testForceCraftingCardInterface(new PlotTestHelper(new BlockPos(1, 1, 5), rawHelper.testInfo));
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_plan_assembler", timeoutTicks = 400, setupTicks = 30)
    public static void nativeAssemblerPlanHandsRecipeCallbacksToTheTickThread(GameTestHelper rawHelper) {
        var helper = new PlotTestHelper(new BlockPos(1, 1, 5), rawHelper.testInfo);
        var request = new PlanRequest(helper, AEItemKey.of(Items.STICK), 40);
        helper.startSequence().thenWaitUntil(request::tick).thenExecute(() -> {
            var plan = request.plan();
            helper.check(plan.missingItems().isEmpty(), "encoded stick recipe reported missing inputs");
            helper.check(plan.usedItems().get(AEItemKey.of(Items.OAK_PLANKS)) == 20,
                "assembler did not account for two planks per craft");
            long totalCrafts = 0;
            for (long crafts : plan.patternTimes().values()) totalCrafts += crafts;
            helper.check(totalCrafts == 10,
                "assembler plan has the wrong batch count");
        }).thenSucceed();
    }

    @GameTest(templateNamespace = "ae2cpi", template = "crafting_plan_conversions", timeoutTicks = 400, setupTicks = 30)
    public static void conversionPlanRunsAfterRejectedPushAndReload(GameTestHelper rawHelper) {
        var helper = new PlotTestHelper(new BlockPos(1, 1, 5), rawHelper.testInfo);
        com.ae2cpi.crafting.CraftingServiceExtensionRegistry.state(helper.getGrid(GRID_POS))
            .setRecursiveIngredientReserveAmount(0);
        var request = new PlanRequest(helper, AEItemKey.of(Items.DIAMOND), 1);
        helper.startSequence().thenWaitUntil(request::tick).thenExecute(() -> executeConversionWitness(helper, request.plan()))
            .thenSucceed();
    }

    private static void buildConversions(PlotBuilder plot) {
        craftingCube(plot);
        plot.cable("0 0 -2");
        plot.blockEntity(PROVIDER_POS, AEBlocks.PATTERN_PROVIDER, provider -> {
            provider.getLogic().getPatternInv().addItems(PatternDetailsHelper.encodeProcessingPattern(
                List.of(new GenericStack(AEItemKey.of(Items.STONE), 1), new GenericStack(AEItemKey.of(Items.DIRT), 1)),
                List.of(new GenericStack(AEItemKey.of(Items.COBBLESTONE), 2))));
            provider.getLogic().getPatternInv().addItems(PatternDetailsHelper.encodeProcessingPattern(
                List.of(new GenericStack(AEItemKey.of(Items.STONE), 1), new GenericStack(AEItemKey.of(Items.COBBLESTONE), 1)),
                List.of(new GenericStack(AEItemKey.of(Items.DIRT), 2))));
            provider.getLogic().getPatternInv().addItems(PatternDetailsHelper.encodeProcessingPattern(
                List.of(new GenericStack(AEItemKey.of(Items.DIRT), 2)), List.of(new GenericStack(AEItemKey.of(Items.STONE), 2))));
            provider.getLogic().getPatternInv().addItems(PatternDetailsHelper.encodeProcessingPattern(
                List.of(new GenericStack(AEItemKey.of(Items.STONE), 1), new GenericStack(AEItemKey.of(Items.COBBLESTONE), 2)),
                List.of(new GenericStack(AEItemKey.of(Items.DIAMOND), 1))));
        });
        plot.block("1 0 -3", Blocks.CHEST);
        plot.cable("0 0 -4");
        var cell = plot.drive(new BlockPos(0, 0, -5)).addItemCell64k();
        cell.add(Items.STONE, 1);
        cell.add(Items.DIRT, 1);
        cell.add(Items.COBBLESTONE, 1);
        plot.creativeEnergyCell("0 -1 -5");
    }

    @SuppressWarnings("unchecked")
    private static void buildAssembler(PlotBuilder plot) {
        craftingCube(plot);
        plot.cable("0 0 -2");
        plot.blockEntity(PROVIDER_POS, AEBlocks.PATTERN_PROVIDER, provider -> {
            var holder = provider.getLevel().getRecipeManager().byKey(ResourceLocation.withDefaultNamespace("stick"))
                .orElseThrow();
            var recipe = (net.minecraft.world.item.crafting.RecipeHolder<net.minecraft.world.item.crafting.CraftingRecipe>) holder;
            var inputs = new ItemStack[9];
            java.util.Arrays.fill(inputs, ItemStack.EMPTY);
            inputs[0] = new ItemStack(Items.OAK_PLANKS);
            inputs[3] = new ItemStack(Items.OAK_PLANKS);
            provider.getLogic().getPatternInv().addItems(PatternDetailsHelper.encodeCraftingPattern(
                recipe, inputs, new ItemStack(Items.STICK, 4), true, false));
        });
        plot.block("1 0 -3", Blocks.CHEST);
        plot.cable("0 0 -4");
        plot.drive(new BlockPos(0, 0, -5)).addItemCell64k().add(Items.OAK_PLANKS, 64);
        plot.creativeEnergyCell("0 -1 -5");
    }

    private static void executeConversionWitness(PlotTestHelper helper, ICraftingPlan plan) {
        var grid = helper.getGrid(GRID_POS);
        helper.check(plan.missingItems().isEmpty(), "finite conversion plan reported missing inputs");
        helper.check(!com.ae2cpi.crafting.CraftingDispatchOrder.forPlan(plan).isEmpty(), "conversion has no execution witness");
        var cluster = ((CraftingServiceAccessor) grid.getCraftingService()).ae2cpi$getCraftingCpuClusters().iterator().next();
        var logic = cluster.craftingLogic;
        var submit = ((ForceCraftingCpuCluster) (Object) cluster).ae2cpi$submitJob(
            grid, plan, new MachineSource(grid::getPivot), null, false);
        helper.check(submit.successful(), "conversion plan could not be submitted");
        var chest = (net.minecraft.world.Container) helper.getBlockEntity(new BlockPos(1, 0, -3));
        for (int i = 0; i < chest.getContainerSize(); i++) chest.setItem(i, new ItemStack(Items.STONE, 64));
        helper.check(logic.executeCrafting(1, (CraftingService) grid.getCraftingService(), grid.getEnergyService(), helper.getLevel()) == 0,
            "a rejected provider push advanced the conversion witness");
        chest.clearContent();
        int dispatched = 0;
        while (logic.hasJob() && dispatched < 32) {
            var extension = (ExecutingCraftingJobExtension) ((CraftingCpuLogicAccessor) logic).ae2cpi$getJob();
            var before = new Object2LongOpenHashMap<IPatternDetails>();
            for (var iterator = MapTraversal.fastIterator(extension.ae2cpi$tasks()); iterator.hasNext(); ) {
                var entry = iterator.next();
                before.put(entry.getKey(), ((ExecutingCraftingTaskExtension) entry.getValue()).ae2cpi$getValue());
            }
            int pushed = logic.executeCrafting(1, (CraftingService) grid.getCraftingService(), grid.getEnergyService(), helper.getLevel());
            helper.check(pushed == 1, "conversion witness stalled after " + dispatched + " accepted pushes");
            dispatched++;
            var taskView = extension.ae2cpi$tasks();
            for (var entryIterator4 = Object2LongMaps.fastIterator(before); entryIterator4.hasNext(); ) {
                var entry = entryIterator4.next();
                var task = (ExecutingCraftingTaskExtension) taskView.get(entry.getKey());
                long remaining = task == null ? 0 : task.ae2cpi$getValue();
                if (remaining < entry.getLongValue()) {
                    var outputList = ListTraversal.randomAccess(entry.getKey().getOutputs());
                    Object[] outputElements = ListTraversal.elements(outputList);
                    for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                        var output = ListTraversal.get(outputList, outputElements, outputIndex);
                        helper.check(logic.insert(output.what(), output.amount(), Actionable.MODULATE) == output.amount(),
                            "conversion output was not accepted by the CPU");
                    }
                }
            }
            chest.clearContent();
            if (logic.hasJob()) {
                var saved = new CompoundTag();
                logic.writeToNBT(saved, helper.getLevel().registryAccess());
                helper.check(saved.getCompound("job").contains("ae2cpi$dispatchOrder"), "conversion witness was not saved");
                logic.readFromNBT(saved, helper.getLevel().registryAccess());
            }
        }
        helper.check(!logic.hasJob(), "conversion did not finish all its tasks");
        helper.check(dispatched == 4, "conversion used an unexpected number of crafts");
    }

    private static void build(PlotBuilder plot) {
        craftingCube(plot);
        plot.cable("0 0 -2");
        plot.blockEntity(PROVIDER_POS, AEBlocks.PATTERN_PROVIDER, provider ->
            provider.getLogic().getPatternInv().addItems(pattern(Items.DIAMOND, Items.OAK_PLANKS)));
        plot.block("1 0 -3", Blocks.CHEST);
        plot.cable("0 0 -4");
        plot.drive(new BlockPos(0, 0, -5))
            .addCreativeCell()
            .add(Items.STONE)
            .add(Items.COBBLESTONE);
        plot.drive(new BlockPos(1, 0, -5)).addItemCell64k();
        plot.cable("[0,1] 1 -5");
        plot.creativeEnergyCell("0 -1 -5");
    }

    private static void craftingCube(PlotBuilder plot) {
        plot.block("[-1,1] [0,2] [-1,1]", AEBlocks.CRAFTING_STORAGE_64K);
        plot.block("[-1,1] 0 [-1,1]", AEBlocks.CRAFTING_ACCELERATOR);
        plot.block("0 1 -1", AEBlocks.CRAFTING_MONITOR);
    }

    /**
     * A growing self-loop with no starting planks exercises force-start and the CPU's intermediate-output ledger.
     */
    private static void buildRecursive(PlotBuilder plot) {
        craftingCube(plot);
        plot.cable("0 0 -2");
        plot.blockEntity(PROVIDER_POS, AEBlocks.PATTERN_PROVIDER, provider ->
            provider.getLogic().getPatternInv().addItems(recursivePattern()));
        plot.block("1 0 -3", Blocks.CHEST);
        plot.cable("0 0 -4");
        plot.drive(new BlockPos(0, 0, -5)).addCreativeCell().add(Items.COBBLESTONE);
        plot.drive(new BlockPos(1, 0, -5)).addItemCell64k();
        plot.cable("[0,1] 1 -5");
        plot.creativeEnergyCell("0 -1 -5");
    }

    private static ItemStack recursivePattern() {
        return PatternDetailsHelper.encodeProcessingPattern(
            List.of(new GenericStack(AEItemKey.of(Items.OAK_PLANKS), 1)),
            List.of(new GenericStack(AEItemKey.of(Items.OAK_PLANKS), 2)));
    }

    private static void buildPositiveNetCycle(PlotBuilder plot) {
        craftingCube(plot);
        plot.cable("0 0 -2");
        plot.blockEntity(PROVIDER_POS, AEBlocks.PATTERN_PROVIDER, provider -> {
            provider.getLogic().getPatternInv().addItems(positiveCyclePattern(
                Items.STONE, Items.DIRT));
            provider.getLogic().getPatternInv().addItems(positiveCyclePattern(
                Items.DIRT, Items.STONE, 2));
            ((PatternProviderUpgradeHost) provider).ae2cpi$getUpgrades().insertItem(
                0, new ItemStack(AE2CPIItems.PSEUDO_CRAFTING_CARD.get()), false);
        });
        plot.block("1 0 -3", Blocks.CHEST);
        plot.cable("0 0 -4");
        plot.drive(new BlockPos(0, 0, -5)).addCreativeCell();
        plot.drive(new BlockPos(1, 0, -5)).addItemCell64k();
        plot.cable("[0,1] 1 -5");
        plot.creativeEnergyCell("0 -1 -5");
    }

    private static void buildPositiveNetCycleNative(PlotBuilder plot) {
        craftingCube(plot);
        plot.cable("0 0 -2");
        plot.blockEntity(PROVIDER_POS, AEBlocks.PATTERN_PROVIDER, provider -> {
            provider.getLogic().getPatternInv().addItems(positiveCyclePattern(
                Items.STONE, Items.DIRT));
            provider.getLogic().getPatternInv().addItems(positiveCyclePattern(
                Items.DIRT, Items.STONE, 2));
        });
        plot.block("1 0 -3", Blocks.CHEST);
        plot.cable("0 0 -4");
        plot.drive(new BlockPos(0, 0, -5)).addCreativeCell();
        plot.drive(new BlockPos(1, 0, -5)).addItemCell64k();
        plot.cable("[0,1] 1 -5");
        plot.creativeEnergyCell("0 -1 -5");
    }

    private static void buildPositiveNetCycleAe2Items(PlotBuilder plot) {
        craftingCube(plot);
        plot.cable("0 0 -2");
        var cable = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("ae2", "fluix_covered_cable"));
        var drive = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("ae2", "drive"));
        plot.blockEntity(PROVIDER_POS, AEBlocks.PATTERN_PROVIDER, provider -> {
            provider.getLogic().getPatternInv().addItems(positiveCyclePattern(cable, drive));
            provider.getLogic().getPatternInv().addItems(positiveCyclePattern(drive, cable, 2));
            ((PatternProviderUpgradeHost) provider).ae2cpi$getUpgrades().insertItem(
                0, new ItemStack(AE2CPIItems.PSEUDO_CRAFTING_CARD.get()), false);
        });
        plot.block("1 0 -3", Blocks.CHEST);
        plot.cable("0 0 -4");
        plot.drive(new BlockPos(0, 0, -5)).addCreativeCell();
        plot.drive(new BlockPos(1, 0, -5)).addItemCell64k();
        plot.cable("[0,1] 1 -5");
        plot.creativeEnergyCell("0 -1 -5");
    }

    private static void buildPositiveNetCycleAe2ItemsNative(PlotBuilder plot) {
        craftingCube(plot);
        plot.cable("0 0 -2");
        var cable = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("ae2", "fluix_covered_cable"));
        var drive = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("ae2", "drive"));
        plot.blockEntity(PROVIDER_POS, AEBlocks.PATTERN_PROVIDER, provider -> {
            provider.getLogic().getPatternInv().addItems(positiveCyclePattern(cable, drive));
            provider.getLogic().getPatternInv().addItems(positiveCyclePattern(drive, cable, 2));
        });
        plot.block("1 0 -3", Blocks.CHEST);
        plot.cable("0 0 -4");
        plot.drive(new BlockPos(0, 0, -5)).addCreativeCell();
        plot.drive(new BlockPos(1, 0, -5)).addItemCell64k();
        plot.cable("[0,1] 1 -5");
        plot.creativeEnergyCell("0 -1 -5");
    }

    private static void buildForceCraftingCardInterface(PlotBuilder plot) {
        craftingCube(plot);
        plot.cable("0 0 -2");
        plot.blockEntity(INTERFACE_POS, AEBlocks.INTERFACE, interfaceBlock -> {
            interfaceBlock.getInterfaceLogic().getUpgrades().insertItem(
                0, new ItemStack(AE2CPIItems.FORCE_CRAFTING_CARD.get()), false);
            interfaceBlock.getInterfaceLogic().getConfig().setStack(
                0, new GenericStack(AEItemKey.of(Items.OAK_PLANKS), 16));
        });
        plot.cable("0 0 -4");
        plot.blockEntity(new BlockPos(0, 0, -5), AEBlocks.PATTERN_PROVIDER, provider ->
            provider.getLogic().getPatternInv().addItems(pattern(Items.DIAMOND, Items.OAK_PLANKS)));
        plot.block("1 0 -5", Blocks.CHEST);
        plot.cable("0 0 -6");
        plot.drive(new BlockPos(0, 0, -7)).addCreativeCell().add(Items.COBBLESTONE);
        plot.drive(new BlockPos(1, 0, -7)).addItemCell64k();
        plot.cable("[0,1] 1 -7");
        plot.creativeEnergyCell("0 -1 -7");
    }

    private static ItemStack positiveCyclePattern(ItemLike input, ItemLike output) {
        return positiveCyclePattern(input, output, 1);
    }

    private static ItemStack positiveCyclePattern(ItemLike input, ItemLike output, long outputAmount) {
        return PatternDetailsHelper.encodeProcessingPattern(
            List.of(new GenericStack(AEItemKey.of(input), 1)),
            List.of(new GenericStack(AEItemKey.of(output), outputAmount)));
    }

    private static void testPositiveNetCycle(PlotTestHelper helper) {
        var request = new PlanRequest(helper, AEItemKey.of(Items.STONE), 1000);
        helper.startSequence()
              .thenWaitUntil(request::tick)
              .thenExecute(() -> {
                  var plan = request.plan();
                  helper.check(plan.missingItems().get(AEItemKey.of(Items.DIRT)) == 1,
                      "positive-net cycle with pseudo card should wait for one DIRT seed");
              })
              .thenSucceed();
    }

    private static void testPositiveNetCycleNative(PlotTestHelper helper) {
        var request = new PlanRequest(helper, AEItemKey.of(Items.STONE), 1000);
        helper.startSequence()
              .thenWaitUntil(request::tick)
              .thenExecute(() -> {
                  var plan = request.plan();
                  var missing = new StringBuilder();
                  for (var entryIterator = KeyCounterOps.fastIterator(plan.missingItems()); entryIterator.hasNext(); ) {
                      var entry = entryIterator.next();
                      missing.append(entry.getKey()).append('=').append(entry.getLongValue()).append(' ');
                  }
                  helper.check(plan.missingItems().get(AEItemKey.of(Items.DIRT)) == 1,
                      "native positive-net cycle should wait for one DIRT seed; actual missing: " + missing);
              })
              .thenSucceed();
    }

    private static void testPositiveNetCycleAe2Items(PlotTestHelper helper) {
        var cable = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("ae2", "fluix_covered_cable"));
        var drive = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("ae2", "drive"));
        var first = new PlanRequest(helper, AEItemKey.of(cable), 1);
        var second = new PlanRequest(helper, AEItemKey.of(cable), 1000);
        helper.startSequence()
              .thenWaitUntil(first::tick)
              .thenExecute(() -> helper.check(
                  first.plan().missingItems().get(AEItemKey.of(drive)) == 1,
                  "first ae2-item cycle request should wait for one DRIVE seed"))
              .thenWaitUntil(second::tick)
              .thenExecute(() -> {
                  var plan = second.plan();
                  var missing = new StringBuilder();
                  for (var entryIterator2 = KeyCounterOps.fastIterator(plan.missingItems()); entryIterator2.hasNext(); ) {
                      var entry = entryIterator2.next();
                      missing.append(entry.getKey()).append('=').append(entry.getLongValue()).append(' ');
                  }
                  helper.check(plan.missingItems().get(AEItemKey.of(drive)) == 1,
                      "cached-graph ae2-item cycle should wait for one DRIVE seed; actual missing: " + missing);
              })
              .thenSucceed();
    }

    private static void testPositiveNetCycleAe2ItemsNative(PlotTestHelper helper) {
        var cable = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("ae2", "fluix_covered_cable"));
        var drive = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("ae2", "drive"));
        var request = new PlanRequest(helper, AEItemKey.of(cable), 1000);
        helper.startSequence()
              .thenWaitUntil(request::tick)
              .thenExecute(() -> {
                  var plan = request.plan();
                  var missing = new StringBuilder();
                  for (var entryIterator3 = KeyCounterOps.fastIterator(plan.missingItems()); entryIterator3.hasNext(); ) {
                      var entry = entryIterator3.next();
                      missing.append(entry.getKey()).append('=').append(entry.getLongValue()).append(' ');
                  }
                  helper.check(plan.missingItems().get(AEItemKey.of(drive)) == 1,
                      "native ae2-item positive-net cycle should wait for one DRIVE seed; actual missing: " + missing);
              })
              .thenSucceed();
    }

    private static void testRecursiveIntermediate(PlotTestHelper helper, boolean supplyBeforeSubmission) {
        var request = new PlanRequest(helper, AEItemKey.of(Items.OAK_PLANKS), 5);
        helper.startSequence()
              .thenWaitUntil(request::tick)
              .thenExecute(() -> verifyRecursiveForce(helper, request.plan(), supplyBeforeSubmission))
              .thenSucceed();
    }

    private static void testForceCraftingCardInterface(PlotTestHelper helper) {
        helper.startSequence()
              .thenWaitUntil(() -> {
                  var grid = helper.getGrid(GRID_POS);
                  var cluster = ((CraftingServiceAccessor) grid.getCraftingService())
                      .ae2cpi$getCraftingCpuClusters().iterator().next();
                  helper.check(cluster.craftingLogic.hasJob(),
                      "force crafting card did not submit the Interface request");
              })
              .thenExecute(() -> {
                  var grid = helper.getGrid(GRID_POS);
                  var cluster = ((CraftingServiceAccessor) grid.getCraftingService())
                      .ae2cpi$getCraftingCpuClusters().iterator().next();
                  var job = (ExecutingCraftingJobAccessor) ((CraftingCpuLogicAccessor) cluster.craftingLogic)
                      .ae2cpi$getJob();
                  helper.check(job.ae2cpi$getWaitingFor().extract(
                          AEItemKey.of(Items.DIAMOND), Long.MAX_VALUE, Actionable.SIMULATE) > 0,
                      "force crafting card did not move missing Interface input into waitingFor");
                  cluster.craftingLogic.setJobSuspended(true);
              })
              .thenSucceed();
    }

    private static void verifyRecursiveForce(PlotTestHelper helper, ICraftingPlan plan, boolean supplyBeforeSubmission) {
        var grid = helper.getGrid(GRID_POS);
        helper.check(plan instanceof CraftingPlan, "recursive plan is not a CraftingPlan");
        var craftingPlan = (CraftingPlan) plan;
        helper.check(craftingPlan.intermediateFinalOutputAmount() > 0,
            "recursive plan did not accumulate intermediate final output: "
                + craftingPlan.intermediateFinalOutputAmount());
        helper.check(!plan.missingItems().isEmpty(), "recursive plan has no missing items");

        var clusters = ((CraftingServiceAccessor) grid.getCraftingService()).ae2cpi$getCraftingCpuClusters();
        helper.check(clusters.size() == 1, "expected exactly one crafting CPU");
        var cluster = clusters.iterator().next();
        var logic = cluster.craftingLogic;

        var key = plan.finalOutput().what();
        long missingSeed = plan.missingItems().get(key);
        helper.check(missingSeed == 1, "expected one missing plank to start the self-loop");
        if (supplyBeforeSubmission) {
            long stored = grid.getStorageService().getInventory().insert(key, missingSeed, Actionable.MODULATE,
                new MachineSource(grid::getPivot));
            helper.check(stored == missingSeed, "failed to stock the seed before force submission");
        }

        var result = ((ForceCraftingCpuCluster) (Object) cluster).ae2cpi$submitJob(
            grid, plan, new MachineSource(grid::getPivot), null, true);
        helper.check(result.successful(), "force submit failed: " + result.errorCode());

        var job = (ExecutingCraftingJobAccessor) ((CraftingCpuLogicAccessor) logic).ae2cpi$getJob();
        var extension = (ExecutingCraftingJobExtension) job;
        helper.check(extension.ae2cpi$getRemainingIntermediateFinalOutput()
                == craftingPlan.intermediateFinalOutputAmount() - (supplyBeforeSubmission ? missingSeed : 0),
            "force job lost intermediate final output: job="
                + extension.ae2cpi$getRemainingIntermediateFinalOutput()
                + " plan=" + craftingPlan.intermediateFinalOutputAmount());
        helper.check(job.ae2cpi$getWaitingFor().extract(
                key, Long.MAX_VALUE, Actionable.SIMULATE) == (supplyBeforeSubmission ? 0 : missingSeed),
            "force submission recorded the wrong number of outstanding seeds");
        logic.setJobSuspended(true);
    }

    private static ItemStack pattern(ItemLike input,
                                     ItemLike output) {
        return PatternDetailsHelper.encodeProcessingPattern(
            List.of(new GenericStack(AEItemKey.of(input), 1)),
            List.of(new GenericStack(AEItemKey.of(output), 1)));
    }

    private static void testRuntime(PlotTestHelper helper) {
        var firstPlan = new PlanRequest(helper, AEItemKey.of(Items.OAK_PLANKS), 16);
        var secondPlan = new PlanRequest(helper, AEItemKey.of(Items.OAK_PLANKS), 8);
        var state = new RuntimeState();
        helper.startSequence()
              .thenWaitUntil(firstPlan::tick)
              .thenExecute(() -> state.submit(helper, firstPlan.plan()))
              .thenWaitUntil(secondPlan::tick)
              .thenExecute(() -> state.merge(helper, secondPlan.plan()))
              .thenExecute(() -> state.verifyNbtRoundTrip(helper))
              .thenExecute(() -> state.supplyMissingInput(helper))
              .thenExecute(() -> state.verifyNativeTaskExecution(helper))
              .thenExecute(() -> state.verifyStandaloneOutput(helper))
              .thenSucceed();
    }

    private static final class RuntimeState {
        private CraftingCPUCluster cluster;
        private CraftingCpuLogic logic;
        private long missingInputAmount;
        private long taskAmountAfterMerge;

        private static long taskCount(ExecutingCraftingJobExtension extension) {
            long total = 0;
            for (var task : extension.ae2cpi$tasks().values()) {
                total += ((ExecutingCraftingTaskExtension) task).ae2cpi$getValue();
            }
            return total;
        }

        void submit(PlotTestHelper helper, ICraftingPlan plan) {
            var grid = helper.getGrid(GRID_POS);
            var clusters = ((CraftingServiceAccessor) grid.getCraftingService()).ae2cpi$getCraftingCpuClusters();
            helper.check(clusters.size() == 1, "expected exactly one crafting CPU");
            cluster = clusters.iterator().next();
            logic = cluster.craftingLogic;

            helper.check(!plan.missingItems().isEmpty(), "test plan has no missing items");
            missingInputAmount = plan.missingItems().get(AEItemKey.of(Items.DIAMOND));
            helper.check(missingInputAmount > 0, "test plan is not missing diamond input");
            var result = ((ForceCraftingCpuCluster) (Object) cluster).ae2cpi$submitJob(
                grid, plan, new MachineSource(grid::getPivot), null, true);
            helper.check(result.successful(), "force submit failed: " + result.errorCode());
            helper.check(logic.hasJob(), "force submit did not create an executing job");
            var job = (ExecutingCraftingJobAccessor) ((CraftingCpuLogicAccessor) logic).ae2cpi$getJob();
            helper.check(job.ae2cpi$getWaitingFor().extract(
                    AEItemKey.of(Items.DIAMOND), Long.MAX_VALUE, Actionable.SIMULATE) == missingInputAmount,
                "force submit did not move missing input into waitingFor");
            logic.setJobSuspended(true);
        }

        void merge(PlotTestHelper helper, ICraftingPlan plan) {
            var grid = helper.getGrid(GRID_POS);
            var source = new MachineSource(grid::getPivot);
            var currentJob = ((CraftingCpuLogicAccessor) logic).ae2cpi$getJob();
            var extension = (ExecutingCraftingJobExtension) currentJob;
            long previousRemaining = extension.ae2cpi$getRemainingAmount();
            long previousTasks = taskCount(extension);
            long additionalMissing = plan.missingItems().get(AEItemKey.of(Items.DIAMOND));

            logic.setJobSuspended(false);
            var service = (ForceCraftingService) grid.getCraftingService();
            plan = new appeng.crafting.CraftingPlan(plan.finalOutput(), plan.bytes(), true, plan.multiplePaths(),
                plan.usedItems(), plan.emittedItems(), plan.missingItems(), plan.patternTimes());
            var normal = service.ae2cpi$submitJob(plan, null, cluster, true, source, false, false);
            helper.check(!normal.successful(), "a normal submission accepted a missing-material simulation");
            helper.check(service.ae2cpi$canMergeJob(plan, source),
                "service did not find the mergeable crafting CPU");
            var result = service.ae2cpi$submitJob(
                plan, null, cluster, true, source, true, false);
            helper.check(result.successful(), "merge submit failed: " + result.errorCode());
            helper.check(((CraftingCpuLogicAccessor) logic).ae2cpi$getJob() == currentJob,
                "merge replaced the executing job instead of extending it");
            helper.check(extension.ae2cpi$getRemainingAmount()
                    == previousRemaining + plan.finalOutput().amount(),
                "merge did not add the final output amount");
            long addedTasks = 0;
            for (var times : plan.patternTimes().values()) {
                addedTasks += times;
            }
            taskAmountAfterMerge = taskCount(extension);
            helper.check(taskAmountAfterMerge == previousTasks + addedTasks,
                "merge did not add the pattern task count");
            missingInputAmount += additionalMissing;
            helper.check(logic.getWaitingFor(AEItemKey.of(Items.DIAMOND)) == missingInputAmount,
                "merge did not add missing input to waitingFor");
            logic.setJobSuspended(true);
        }

        void verifyNativeTaskExecution(PlotTestHelper helper) {
            var extension = (ExecutingCraftingJobExtension) ((CraftingCpuLogicAccessor) logic).ae2cpi$getJob();
            long before = taskCount(extension);
            helper.check(before > 0, "submitted job has no native crafting task");

            var grid = helper.getGrid(GRID_POS);
            logic.setJobSuspended(false);
            int pushed = logic.executeCrafting(
                1, (CraftingService) grid.getCraftingService(),
                grid.getEnergyService(), helper.getLevel());
            logic.setJobSuspended(true);

            helper.check(pushed == 1, "native crafting task was not pushed: " + pushed);
            helper.check(taskCount(extension) == before - 1,
                "native task progress did not decrement through the extension interface");
        }

        void verifyNbtRoundTrip(PlotTestHelper helper) {
            var job = ((CraftingCpuLogicAccessor) logic).ae2cpi$getJob();
            var extension = (ExecutingCraftingJobExtension) job;
            extension.ae2cpi$setRemainingIntermediateFinalOutput(11);
            extension.ae2cpi$pseudoInventory().insert(AEItemKey.of(Items.EMERALD), 3, Actionable.MODULATE);

            var data = new CompoundTag();
            logic.writeToNBT(data, helper.getLevel().registryAccess());
            helper.check(data.contains("job"), "CPU NBT is missing the executing job");
            var jobData = data.getCompound("job");
            helper.check(jobData.contains(ExecutingCraftingJobNbt.PSEUDO_INVENTORY),
                "job NBT is missing pseudo inventory");
            helper.check(jobData.getLong(ExecutingCraftingJobNbt.REMAINING_INTERMEDIATE_FINAL_OUTPUT) == 11,
                "job NBT lost intermediate final output");
            helper.check(jobData.contains(ExecutingCraftingJobNbt.PLAN_BYTES), "job NBT is missing plan bytes");
            helper.check(jobData.contains(ExecutingCraftingJobNbt.TOTAL_FINAL_OUTPUT_AMOUNT),
                "job NBT is missing total final output");

            logic.readFromNBT(data.copy(), helper.getLevel().registryAccess());
            job = ((CraftingCpuLogicAccessor) logic).ae2cpi$getJob();
            extension = (ExecutingCraftingJobExtension) job;
            helper.check(extension.ae2cpi$getRemainingIntermediateFinalOutput() == 11,
                "intermediate final output did not survive NBT round-trip");
            helper.check(extension.ae2cpi$pseudoInventory()
                                  .extract(AEItemKey.of(Items.EMERALD), Long.MAX_VALUE, Actionable.SIMULATE) == 3,
                "pseudo inventory did not survive NBT round-trip");
            helper.check(((ExecutingCraftingJobAccessor) job).ae2cpi$getWaitingFor().extract(
                    AEItemKey.of(Items.DIAMOND), Long.MAX_VALUE, Actionable.SIMULATE) == missingInputAmount,
                "missing waitingFor input did not survive NBT round-trip");
            helper.check(taskCount(extension) == taskAmountAfterMerge,
                "merged task count did not survive NBT round-trip");
            logic.setJobSuspended(true);
        }

        void supplyMissingInput(PlotTestHelper helper) {
            var key = AEItemKey.of(Items.DIAMOND);
            helper.check(logic.insert(key, missingInputAmount, Actionable.MODULATE) == missingInputAmount,
                "CPU did not accept missing input");
            helper.check(logic.getWaitingFor(key) == 0, "CPU still waits for supplied input");
        }

        void verifyStandaloneOutput(PlotTestHelper helper) {
            var key = AEItemKey.of(Items.OAK_PLANKS);
            var job = ((CraftingCpuLogicAccessor) logic).ae2cpi$getJob();
            var accessor = (ExecutingCraftingJobAccessor) job;
            var extension = (ExecutingCraftingJobExtension) job;
            helper.check(accessor.ae2cpi$getLink().isStandalone(), "force job link is not standalone");

            accessor.ae2cpi$getWaitingFor().insert(key, 5, Actionable.MODULATE);
            extension.ae2cpi$setRemainingIntermediateFinalOutput(0);
            extension.ae2cpi$setRemainingAmount(Math.max(10, extension.ae2cpi$getRemainingAmount()));
            helper.check(logic.insert(key, 5, Actionable.MODULATE) == 5,
                "standalone final output was not accepted");
            helper.check(logic.getStored(key) >= 5, "standalone final output was not staged in CPU inventory");

            var grid = helper.getGrid(GRID_POS);
            long simulatedInsert = grid.getStorageService().getInventory().insert(
                key, 5, Actionable.SIMULATE, cluster.getSrc());
            logic.tickCraftingLogic(grid.getEnergyService(), (CraftingService) grid.getCraftingService());
            var afterTick = new CompoundTag();
            logic.writeToNBT(afterTick, helper.getLevel().registryAccess());
            long storedAfterTick = logic.getStored(key);
            long pendingAfterTick = afterTick.getLong("pendingStandaloneOutput");
            helper.check(storedAfterTick == 0,
                "standalone final output remained in CPU inventory: stored=" + storedAfterTick
                    + ", pending=" + pendingAfterTick + ", simulatedInsert=" + simulatedInsert);
            helper.check(grid.getStorageService().getInventory().getAvailableStacks().get(key) >= 5,
                "standalone final output was not returned to network storage");
        }
    }

    private static final class PlanRequest {
        private final PlotTestHelper helper;
        private final AEItemKey output;
        private final long amount;
        private Future<ICraftingPlan> future;
        private ICraftingPlan plan;

        PlanRequest(PlotTestHelper helper, AEItemKey output, long amount) {
            this.helper = helper;
            this.output = output;
            this.amount = amount;
        }

        void tick() {
            if (future == null) {
                var grid = helper.getGrid(GRID_POS);
                var source = new MachineSource(grid::getPivot);
                ICraftingSimulationRequester requester = () -> source;
                future = grid.getCraftingService().beginCraftingCalculation(
                    grid.getPivot().getLevel(), requester, output, amount, CalculationStrategy.REPORT_MISSING_ITEMS);
            }
            if (plan != null) {
                return;
            }
            try {
                plan = future.get(0, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                throw new GameTestAssertException("crafting plan is not ready");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GameTestAssertException("crafting plan was interrupted");
            } catch (ExecutionException e) {
                throw new GameTestAssertException("crafting plan failed: " + e.getCause());
            }
            if (plan.simulation() && plan.missingItems().isEmpty()) {
                throw new GameTestAssertException("crafting plan unexpectedly contains missing items");
            }
        }

        ICraftingPlan plan() {
            if (plan == null) {
                throw new IllegalStateException("crafting plan is not ready");
            }
            return plan;
        }
    }
}
