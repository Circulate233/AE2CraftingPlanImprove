package com.ae2cpi.mixins.force;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.CraftingLink;
import appeng.crafting.execution.CraftingCpuLogic;
import appeng.crafting.execution.ElapsedTimeTracker;
import appeng.crafting.execution.ExecutingCraftingJob;
import appeng.crafting.inv.ICraftingInventory;
import appeng.crafting.inv.ListCraftingInventory;
import com.ae2cpi.crafting.CraftingCompatibilityRegistry;
import com.ae2cpi.crafting.CraftingDispatchOrder;
import com.ae2cpi.crafting.CraftingPlan;
import com.ae2cpi.crafting.CraftingSeedReservations;
import com.ae2cpi.crafting.CraftingTaskMapView;
import com.ae2cpi.crafting.ExecutingCraftingJobExtension;
import com.ae2cpi.crafting.ExecutingCraftingJobNbt;
import com.ae2cpi.crafting.ExecutingCraftingJobState;
import com.ae2cpi.crafting.ExecutingCraftingTaskExtension;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.crafting.MergedCraftingTask;
import com.ae2cpi.crafting.MergedPlanDelta;
import com.ae2cpi.crafting.PseudoPatternDetails;
import com.ae2cpi.crafting.TemporaryProviderPlan;
import com.ae2cpi.crafting.TemporaryPseudoCraftingProvider;
import com.ae2cpi.force.ForceCraftingPlanView;
import com.ae2cpi.util.ListTraversal;
import com.ae2cpi.util.MapTraversal;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;

@Mixin(ExecutingCraftingJob.class)
public abstract class ExecutingCraftingJobMixin implements ExecutingCraftingJobExtension {
    @Unique
    private final Map<AEItemKey, TemporaryPseudoCraftingProvider> ae2cpi$temporaryProviders = new Object2ObjectOpenHashMap<>();
    @Unique
    private final Map<IPatternDetails, MergedCraftingTask> ae2cpi$mergedTasks = new Object2ObjectOpenHashMap<>();
    @Shadow
    @Final
    ListCraftingInventory waitingFor;
    @Shadow
    @Final
    ElapsedTimeTracker timeTracker;
    @Shadow
    @Final
    Map<IPatternDetails, ?> tasks;
    @Shadow
    GenericStack finalOutput;
    @Shadow
    long remainingAmount;
    @Shadow
    boolean suspended;
    @Unique
    private ListCraftingInventory ae2cpi$pseudoInventory;
    @Unique
    private Map<IPatternDetails, Object> ae2cpi$taskView;
    @Unique
    private long ae2cpi$remainingIntermediateFinalOutput;
    @Unique
    private long ae2cpi$planBytes;
    @Unique
    private long ae2cpi$totalFinalOutputAmount;
    @Unique
    private ArrayDeque<Boolean> ae2cpi$decodedTaskPseudo;

    @Unique
    private static IPatternDetails ae2cpi$findCanonicalTaskPattern(Map<IPatternDetails, ?> taskView,
                                                                   IPatternDetails pattern) {
        boolean pseudo = CraftingCompatibilityRegistry.isPseudo(pattern);
        var definition = pattern.getDefinition();
        for (var existing : taskView.keySet()) {
            if (existing.getDefinition().equals(definition)
                && CraftingCompatibilityRegistry.isPseudo(existing) == pseudo) {
                return existing;
            }
        }
        return null;
    }

    @Inject(method = "<init>(Lappeng/api/networking/crafting/ICraftingPlan;Lappeng/crafting/execution/ExecutingCraftingJob$CraftingDifferenceListener;Lappeng/crafting/CraftingLink;Ljava/lang/Integer;)V",
        at = @At("TAIL"), require = 1)
    private void ae2cpi$initializePlanState(ICraftingPlan plan, @Coerce Object postCraftingDifference,
                                            CraftingLink link, Integer playerId, CallbackInfo callback) {
        ae2cpi$pseudoInventory = new ListCraftingInventory(key -> {
        });
        ae2cpi$importPlan(plan);
    }

    @Inject(method = "<init>(Lnet/minecraft/nbt/CompoundTag;Lnet/minecraft/core/HolderLookup$Provider;Lappeng/crafting/execution/ExecutingCraftingJob$CraftingDifferenceListener;Lappeng/crafting/execution/CraftingCpuLogic;)V",
        at = @At(value = "INVOKE", target = "Ljava/lang/Object;<init>()V", shift = At.Shift.AFTER), require = 1)
    private void ae2cpi$prepareTaskPseudoDecode(CompoundTag data, HolderLookup.Provider registries,
                                                @Coerce Object postCraftingDifference,
                                                CraftingCpuLogic cpu,
                                                CallbackInfo callback) {
        ae2cpi$decodedTaskPseudo = new ArrayDeque<>();
        ListTag serializedTasks = data.getList("tasks", Tag.TAG_COMPOUND);
        int serializedTasksSize = serializedTasks.size();
        for (int i = 0; i < serializedTasksSize; i++) {
            ae2cpi$decodedTaskPseudo.add(serializedTasks.getCompound(i)
                                                        .getBoolean(ExecutingCraftingJobNbt.PSEUDO));
        }
    }

    @Redirect(method = "<init>(Lnet/minecraft/nbt/CompoundTag;Lnet/minecraft/core/HolderLookup$Provider;Lappeng/crafting/execution/ExecutingCraftingJob$CraftingDifferenceListener;Lappeng/crafting/execution/CraftingCpuLogic;)V",
        at = @At(value = "INVOKE", target = "Lappeng/api/crafting/PatternDetailsHelper;decodePattern(Lappeng/api/stacks/AEItemKey;Lnet/minecraft/world/level/Level;)Lappeng/api/crafting/IPatternDetails;"),
        require = 1)
    private IPatternDetails ae2cpi$decodeTaskWithPseudoState(AEItemKey what, Level level) {
        var details = PatternDetailsHelper.decodePattern(what, level);
        boolean pseudo = ae2cpi$decodedTaskPseudo != null
            && !ae2cpi$decodedTaskPseudo.isEmpty()
            && ae2cpi$decodedTaskPseudo.removeFirst();
        return pseudo && details != null ? PseudoPatternDetails.wrap(details) : details;
    }

    @Inject(method = "<init>(Lnet/minecraft/nbt/CompoundTag;Lnet/minecraft/core/HolderLookup$Provider;Lappeng/crafting/execution/ExecutingCraftingJob$CraftingDifferenceListener;Lappeng/crafting/execution/CraftingCpuLogic;)V",
        at = @At("TAIL"), require = 1)
    private void ae2cpi$readExtendedState(CompoundTag data, HolderLookup.Provider registries,
                                          @Coerce Object postCraftingDifference,
                                          CraftingCpuLogic cpu,
                                          CallbackInfo callback) {
        ae2cpi$pseudoInventory = new ListCraftingInventory(key -> {
        });
        ae2cpi$pseudoInventory.readFromNBT(
            data.getList(ExecutingCraftingJobNbt.PSEUDO_INVENTORY, Tag.TAG_COMPOUND), registries);
        ae2cpi$decodedTaskPseudo = null;
        var level = ((CraftingCpuLogicAccessor) cpu).ae2cpi$getCluster().getLevel();
        ListTag mergedTasks = data.getList(ExecutingCraftingJobNbt.MERGED_TASKS, Tag.TAG_COMPOUND);
        int mergedTasksSize = mergedTasks.size();
        for (int i = 0; i < mergedTasksSize; i++) {
            var item = mergedTasks.getCompound(i);
            var definition = AEItemKey.fromTag(registries, item);
            var details = definition == null ? null : PatternDetailsHelper.decodePattern(definition, level);
            if (details != null) {
                if (item.getBoolean(ExecutingCraftingJobNbt.PSEUDO)) {
                    details = PseudoPatternDetails.wrap(details);
                }
                ae2cpi$mergedTasks.put(details, new MergedCraftingTask(
                    item.getLong(ExecutingCraftingJobNbt.CRAFTING_PROGRESS)));
            }
        }
        ae2cpi$remainingIntermediateFinalOutput = ExecutingCraftingJobNbt.readLongOrDefault(data,
            ExecutingCraftingJobNbt.REMAINING_INTERMEDIATE_FINAL_OUTPUT, 0);
        ae2cpi$planBytes = ExecutingCraftingJobNbt.readLongOrDefault(data, ExecutingCraftingJobNbt.PLAN_BYTES, 0);
        ae2cpi$totalFinalOutputAmount = ExecutingCraftingJobNbt.readLongOrDefault(data,
            ExecutingCraftingJobNbt.TOTAL_FINAL_OUTPUT_AMOUNT,
            finalOutput == null ? 0 : finalOutput.amount());

        ListTag temporaryPatterns = data.getList(ExecutingCraftingJobNbt.TEMPORARY_PATTERNS, Tag.TAG_COMPOUND);
        int temporaryPatternsSize = temporaryPatterns.size();
        for (int i = 0; i < temporaryPatternsSize; i++) {
            var definition = AEItemKey.fromTag(registries, temporaryPatterns.getCompound(i));
            var details = definition == null ? null : PatternDetailsHelper.decodePattern(definition, level);
            if (details != null) {
                ae2cpi$addTemporaryPattern(details);
            }
        }
        if (data.contains("ae2cpi$dispatchOrder", Tag.TAG_LIST)) {
            var definitions = data.getList("ae2cpi$dispatchPatterns", Tag.TAG_COMPOUND);
            var patterns = new ObjectArrayList<IPatternDetails>();
            var taskView = ae2cpi$tasks();
            int definitionsSize = definitions.size();
            for (int i = 0; i < definitionsSize; i++) {
                var item = definitions.getCompound(i);
                var key = AEItemKey.fromTag(registries, item);
                var pattern = key == null ? null : PatternDetailsHelper.decodePattern(key, level);
                if (pattern == null) throw new IllegalArgumentException("Unknown pattern in crafting dispatch order");
                if (item.getBoolean(ExecutingCraftingJobNbt.PSEUDO)) pattern = PseudoPatternDetails.wrap(pattern);
                var canonical = ae2cpi$findCanonicalTaskPattern(taskView, pattern);
                patterns.add(canonical == null ? pattern : canonical);
            }
            ae2cpi$dispatch = CraftingDispatchOrder.readFromNBT(data.getList("ae2cpi$dispatchOrder", Tag.TAG_COMPOUND),
                patterns, pattern -> {
                    var task = (ExecutingCraftingTaskExtension) taskView.get(pattern);
                    return task == null ? 0 : task.ae2cpi$getValue();
                });
        }
    }

    @Inject(method = "writeToNBT", at = @At("RETURN"), cancellable = true, require = 1)
    private void ae2cpi$writeExtendedState(HolderLookup.Provider registries,
                                           CallbackInfoReturnable<CompoundTag> callback) {
        CompoundTag data = callback.getReturnValue();
        data.put(ExecutingCraftingJobNbt.PSEUDO_INVENTORY, ae2cpi$pseudoInventory.writeToNBT(registries));
        data.putLong(ExecutingCraftingJobNbt.REMAINING_INTERMEDIATE_FINAL_OUTPUT,
            ae2cpi$remainingIntermediateFinalOutput);
        data.putLong(ExecutingCraftingJobNbt.PLAN_BYTES, ae2cpi$planBytes);
        data.putLong(ExecutingCraftingJobNbt.TOTAL_FINAL_OUTPUT_AMOUNT, ae2cpi$totalFinalOutputAmount);

        ListTag serializedTasks = data.getList("tasks", Tag.TAG_COMPOUND);
        var taskIterator = tasks.keySet().iterator();
        int serializedTasksSize2 = serializedTasks.size();
        for (int i = 0; i < serializedTasksSize2 && taskIterator.hasNext(); i++) {
            serializedTasks.getCompound(i).putBoolean(
                ExecutingCraftingJobNbt.PSEUDO, PseudoPatternDetails.isPseudo(taskIterator.next()));
        }

        ListTag mergedTasks = new ListTag();
        for (var entryIterator3 = MapTraversal.fastIterator(ae2cpi$mergedTasks); entryIterator3.hasNext(); ) {
            var entry = entryIterator3.next();
            var item = PseudoPatternDetails.unwrap(entry.getKey()).getDefinition().toTag(registries);
            item.putLong(ExecutingCraftingJobNbt.CRAFTING_PROGRESS, entry.getValue().ae2cpi$getValue());
            item.putBoolean(ExecutingCraftingJobNbt.PSEUDO, PseudoPatternDetails.isPseudo(entry.getKey()));
            mergedTasks.add(item);
        }
        data.put(ExecutingCraftingJobNbt.MERGED_TASKS, mergedTasks);

        ListTag temporaryPatterns = new ListTag();
        for (var provider : ae2cpi$temporaryProviders.values()) {
            temporaryPatterns.add(PseudoPatternDetails.unwrap(provider.pattern()).getDefinition().toTag(registries));
        }
        data.put(ExecutingCraftingJobNbt.TEMPORARY_PATTERNS, temporaryPatterns);
        if (ae2cpi$dispatch != null) {
            var patterns = new ObjectArrayList<>(ae2cpi$tasks().keySet());
            var definitions = new ListTag();
            var patternList = patterns;
            Object[] patternElements = patternList.elements();
            for (int patternIndex = 0, patternCount = patternList.size(); patternIndex < patternCount; patternIndex++) {
                var pattern = ((IPatternDetails) patternElements[patternIndex]);
                var definition = PseudoPatternDetails.unwrap(pattern).getDefinition().toTag(registries);
                definition.putBoolean(ExecutingCraftingJobNbt.PSEUDO, PseudoPatternDetails.isPseudo(pattern));
                definitions.add(definition);
            }
            data.put("ae2cpi$dispatchPatterns", definitions);
            data.put("ae2cpi$dispatchOrder", ae2cpi$dispatch.writeToNBT(patterns::indexOf));
        }
        callback.setReturnValue(data);
    }

    @Override
    public ListCraftingInventory ae2cpi$pseudoInventory() {
        return ae2cpi$pseudoInventory;
    }

    @Override
    public Map<AEItemKey, TemporaryPseudoCraftingProvider> ae2cpi$temporaryProviders() {
        return ae2cpi$temporaryProviders;
    }

    @Override
    public Map<IPatternDetails, ?> ae2cpi$tasks() {
        if (ae2cpi$taskView == null) {
            ae2cpi$taskView = new CraftingTaskMapView(tasks, ae2cpi$mergedTasks);
        }
        return ae2cpi$taskView;
    }

    @Override
    public Map<IPatternDetails, MergedCraftingTask> ae2cpi$mergedTasks() {
        return ae2cpi$mergedTasks;
    }

    @Unique
    private CraftingSeedReservations ae2cpi$reservations;

    @Unique
    private CraftingDispatchOrder ae2cpi$dispatch;

    @Override
    public ICraftingInventory ae2cpi$protectSeeds(IPatternDetails pattern, ICraftingInventory inventory) {
        if (ae2cpi$dispatch != null) return ae2cpi$dispatch.protect(pattern, inventory);
        if (tasks.size() + ae2cpi$mergedTasks.size() <= 1) return inventory;
        if (ae2cpi$reservations == null) {
            var view = ae2cpi$tasks();
            ae2cpi$reservations = new CraftingSeedReservations(view.keySet(), key -> {
                var task = (ExecutingCraftingTaskExtension) view.get(key);
                return task == null ? 0 : task.ae2cpi$getValue();
            });
        }
        return ae2cpi$reservations.protect(pattern, inventory);
    }

    @Override
    public int ae2cpi$dispatchLimit(IPatternDetails pattern, int maximum) {
        return ae2cpi$dispatch == null ? maximum : ae2cpi$dispatch.limit(pattern, maximum);
    }

    @Override
    public void ae2cpi$dispatchAccepted(IPatternDetails pattern, int count) {
        if (ae2cpi$dispatch != null) ae2cpi$dispatch.accepted(pattern, count);
    }

    @Override
    public void ae2cpi$mergePlan(ICraftingPlan plan, KeyCounter remainingMissing) {
        if (!finalOutput.what().equals(plan.finalOutput().what())) {
            throw new IllegalArgumentException("Cannot merge crafting jobs with different final outputs");
        }

        var temporaryProviders = new Object2ObjectOpenHashMap<AEItemKey, TemporaryPseudoCraftingProvider>();
        if (plan instanceof TemporaryProviderPlan temporaryPlan) {
            var providerList = ListTraversal.randomAccess(temporaryPlan.ae2cpi$temporaryProviders());
            Object[] providerElements = ListTraversal.elements(providerList);
            for (int providerIndex = 0, providerCount = providerList.size(); providerIndex < providerCount; providerIndex++) {
                var provider = ListTraversal.get(providerList, providerElements, providerIndex);
                var patternList2 = ListTraversal.randomAccess(provider.getAvailablePatterns());
                Object[] patternElements2 = ListTraversal.elements(patternList2);
                for (int patternIndex2 = 0, patternCount2 = patternList2.size(); patternIndex2 < patternCount2; patternIndex2++) {
                    var pattern = ListTraversal.get(patternList2, patternElements2, patternIndex2);
                    var pseudo = PseudoPatternDetails.wrap(PseudoPatternDetails.unwrap(pattern));
                    temporaryProviders.put(PseudoPatternDetails.unwrap(pseudo).getDefinition(),
                        new TemporaryPseudoCraftingProvider(pseudo));
                }
            }
        }

        var waitingDeltas = new ObjectArrayList<MergedPlanDelta.Waiting>();
        for (var entryIterator = KeyCounterOps.fastIterator(plan.emittedItems()); entryIterator.hasNext(); ) {
            var entry = entryIterator.next();
            waitingDeltas.add(new MergedPlanDelta.Waiting(
                entry.getKey(), entry.getLongValue(), entry.getKey().getType()));
        }
        for (var entryIterator2 = KeyCounterOps.fastIterator(remainingMissing); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            waitingDeltas.add(new MergedPlanDelta.Waiting(
                entry.getKey(), entry.getLongValue(), entry.getKey().getType()));
        }

        var patternTimes = plan.patternTimes();
        var taskDeltas = new ObjectArrayList<MergedPlanDelta.Task>(patternTimes.size());
        if (patternTimes instanceof Object2LongMap<?> primitivePatternTimes) {
            for (var entryIterator4 = Object2LongMaps.fastIterator(primitivePatternTimes); entryIterator4.hasNext(); ) {
                var entry = entryIterator4.next();
                var pattern = (IPatternDetails) entry.getKey();
                long times = entry.getLongValue();
                var outputs = pattern.getOutputs();
                var outputWork = new ObjectArrayList<MergedPlanDelta.Output>(outputs.size());
                var outputList = ListTraversal.randomAccess(outputs);
                Object[] outputElements = ListTraversal.elements(outputList);
                for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                    var output = ListTraversal.get(outputList, outputElements, outputIndex);
                    long amount = LongMath.saturatedMultiply(output.amount(),
                        LongMath.saturatedMultiply(times, output.what().getAmountPerUnit()));
                    outputWork.add(new MergedPlanDelta.Output(amount, output.what().getType()));
                }
                taskDeltas.add(new MergedPlanDelta.Task(pattern, times, List.copyOf(outputWork)));
            }
        } else {
            for (var entryIterator5 = MapTraversal.fastIterator(patternTimes); entryIterator5.hasNext(); ) {
                var entry = entryIterator5.next();
                var pattern = entry.getKey();
                long times = entry.getValue();
                var outputs = pattern.getOutputs();
                var outputWork = new ObjectArrayList<MergedPlanDelta.Output>(outputs.size());
                var outputList2 = ListTraversal.randomAccess(outputs);
                Object[] outputElements2 = ListTraversal.elements(outputList2);
                for (int outputIndex2 = 0, outputCount2 = outputList2.size(); outputIndex2 < outputCount2; outputIndex2++) {
                    var output = ListTraversal.get(outputList2, outputElements2, outputIndex2);
                    long amount = LongMath.saturatedMultiply(output.amount(),
                        LongMath.saturatedMultiply(times, output.what().getAmountPerUnit()));
                    outputWork.add(new MergedPlanDelta.Output(amount, output.what().getType()));
                }
                taskDeltas.add(new MergedPlanDelta.Task(pattern, times, List.copyOf(outputWork)));
            }
        }

        var key = finalOutput.what();
        long addedFinalOutput = plan.finalOutput().amount();
        long mergedTotal = Math.addExact(ae2cpi$totalFinalOutputAmount, addedFinalOutput);
        long mergedRemaining = Math.addExact(remainingAmount, addedFinalOutput);
        long mergedIntermediate = ae2cpi$remainingIntermediateFinalOutput;
        if (plan instanceof CraftingPlan craftingPlan) {
            mergedIntermediate = Math.addExact(mergedIntermediate,
                craftingPlan.intermediateForSubmission(remainingMissing.get(key)));
        }
        if (ae2cpi$dispatch != null || !CraftingDispatchOrder.forPlan(plan).isEmpty()) {
            if (ae2cpi$dispatch == null) {
                var currentTasks = ae2cpi$tasks();
                ae2cpi$dispatch = new CraftingDispatchOrder(CraftingDispatchOrder.unordered(currentTasks.keySet(),
                    pattern -> ((ExecutingCraftingTaskExtension) currentTasks.get(pattern)).ae2cpi$getValue()));
            }
            ae2cpi$dispatch.append(plan);
        }
        remainingAmount = mergedRemaining;
        ae2cpi$totalFinalOutputAmount = mergedTotal;
        ae2cpi$remainingIntermediateFinalOutput = mergedIntermediate;
        finalOutput = new GenericStack(key, mergedTotal);
        ae2cpi$planBytes = LongMath.saturatedAdd(ae2cpi$planBytes, plan.bytes());
        ae2cpi$temporaryProviders.putAll(temporaryProviders);

        var deltaList = waitingDeltas;
        Object[] deltaElements = deltaList.elements();
        for (int deltaIndex = 0, deltaCount = deltaList.size(); deltaIndex < deltaCount; deltaIndex++) {
            var delta = ((MergedPlanDelta.Waiting) deltaElements[deltaIndex]);
            waitingFor.insert(delta.key(), delta.amount(), Actionable.MODULATE);
            ((ElapsedTimeTrackerAccessor) timeTracker).ae2cpi$addMaxItems(delta.amount(), delta.type());
        }
        ae2cpi$reservations = null;
        var taskView = ae2cpi$tasks();
        var deltaList2 = taskDeltas;
        Object[] deltaElements2 = deltaList2.elements();
        for (int deltaIndex2 = 0, deltaCount2 = deltaList2.size(); deltaIndex2 < deltaCount2; deltaIndex2++) {
            var delta = ((MergedPlanDelta.Task) deltaElements2[deltaIndex2]);
            var canonicalPattern = ae2cpi$findCanonicalTaskPattern(taskView, delta.pattern());
            var task = canonicalPattern == null
                ? null
                : (ExecutingCraftingTaskExtension) taskView.get(canonicalPattern);
            if (task == null) {
                canonicalPattern = delta.pattern();
                task = new MergedCraftingTask(0);
                ae2cpi$mergedTasks.put(canonicalPattern, (MergedCraftingTask) task);
            }
            task.ae2cpi$setValue(LongMath.saturatedAdd(task.ae2cpi$getValue(), delta.times()));
            var workList = ListTraversal.randomAccess(delta.outputs());
            Object[] workElements = ListTraversal.elements(workList);
            for (int workIndex = 0, workCount = workList.size(); workIndex < workCount; workIndex++) {
                var work = ListTraversal.get(workList, workElements, workIndex);
                ((ElapsedTimeTrackerAccessor) timeTracker).ae2cpi$addMaxItems(work.amount(), work.type());
            }
        }
    }

    @Override
    public long ae2cpi$estimateRemainingPlanBytes() {
        if (ae2cpi$totalFinalOutputAmount <= 0) {
            return ae2cpi$planBytes;
        }
        long remainingBytes = LongMath.saturatedMultiply(ae2cpi$planBytes, remainingAmount)
            / ae2cpi$totalFinalOutputAmount;
        return Math.max(remainingBytes, ae2cpi$planBytes > 0 ? 1 : 0);
    }

    @Override
    public boolean ae2cpi$isSuspended() {
        return suspended;
    }

    @Override
    public void ae2cpi$importPlan(ICraftingPlan plan) {
        long waitingForFinalInput = 0;
        if (plan instanceof ForceCraftingPlanView forcePlan) {
            var key = plan.finalOutput().what();
            plan = forcePlan.delegate();
            waitingForFinalInput = forcePlan.waitingFor().get(key) - plan.emittedItems().get(key);
        }
        var order = CraftingDispatchOrder.forPlan(plan);
        ae2cpi$dispatch = order.isEmpty() ? null : new CraftingDispatchOrder(order);
        ae2cpi$planBytes = plan.bytes();
        ae2cpi$totalFinalOutputAmount = plan.finalOutput().amount();
        ae2cpi$remainingIntermediateFinalOutput = plan instanceof CraftingPlan craftingPlan
            ? craftingPlan.intermediateForSubmission(waitingForFinalInput) : 0;
        if (plan instanceof TemporaryProviderPlan temporaryPlan) {
            var providerList2 = ListTraversal.randomAccess(temporaryPlan.ae2cpi$temporaryProviders());
            Object[] providerElements2 = ListTraversal.elements(providerList2);
            for (int providerIndex2 = 0, providerCount2 = providerList2.size(); providerIndex2 < providerCount2; providerIndex2++) {
                ICraftingProvider provider = ListTraversal.get(providerList2, providerElements2, providerIndex2);
                var patternList3 = ListTraversal.randomAccess(provider.getAvailablePatterns());
                Object[] patternElements3 = ListTraversal.elements(patternList3);
                for (int patternIndex3 = 0, patternCount3 = patternList3.size(); patternIndex3 < patternCount3; patternIndex3++) {
                    IPatternDetails pattern = ListTraversal.get(patternList3, patternElements3, patternIndex3);
                    ae2cpi$addTemporaryPattern(pattern);
                }
            }
        }
    }

    @Override
    public Iterable<ICraftingProvider> ae2cpi$getProviders(IPatternDetails pattern) {
        var provider = ae2cpi$temporaryProviders.get(PseudoPatternDetails.unwrap(pattern).getDefinition());
        return ExecutingCraftingJobState.preferTemporary(provider, List::of);
    }

    @Override
    public boolean ae2cpi$isTemporaryPattern(IPatternDetails pattern) {
        return ae2cpi$temporaryProviders.containsKey(PseudoPatternDetails.unwrap(pattern).getDefinition());
    }

    @Override
    public long ae2cpi$getRemainingIntermediateFinalOutput() {
        return ae2cpi$remainingIntermediateFinalOutput;
    }

    @Override
    public void ae2cpi$setRemainingIntermediateFinalOutput(long amount) {
        ae2cpi$remainingIntermediateFinalOutput = amount;
    }

    @Override
    public long ae2cpi$getPlanBytes() {
        return ae2cpi$planBytes;
    }

    @Override
    public long ae2cpi$getTotalFinalOutputAmount() {
        return ae2cpi$totalFinalOutputAmount;
    }

    @Override
    public long ae2cpi$getRemainingAmount() {
        return remainingAmount;
    }

    @Override
    public void ae2cpi$setRemainingAmount(long amount) {
        remainingAmount = amount;
    }

    @Override
    public void ae2cpi$clearExtendedState() {
        ae2cpi$reservations = null;
        ae2cpi$dispatch = null;
        ae2cpi$pseudoInventory.clear();
        ae2cpi$temporaryProviders.clear();
        ae2cpi$mergedTasks.clear();
        ae2cpi$remainingIntermediateFinalOutput = 0;
        ae2cpi$planBytes = 0;
        ae2cpi$totalFinalOutputAmount = 0;
    }

    @Unique
    private void ae2cpi$addTemporaryPattern(IPatternDetails pattern) {
        var pseudo = PseudoPatternDetails.wrap(PseudoPatternDetails.unwrap(pattern));
        var provider = new TemporaryPseudoCraftingProvider(pseudo);
        ae2cpi$temporaryProviders.put(PseudoPatternDetails.unwrap(pseudo).getDefinition(), provider);
    }
}
