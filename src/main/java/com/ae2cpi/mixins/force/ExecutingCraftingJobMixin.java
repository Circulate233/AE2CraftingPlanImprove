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
import appeng.crafting.inv.ListCraftingInventory;
import com.ae2cpi.crafting.CraftingCompatibilityRegistry;
import com.ae2cpi.crafting.CraftingPlan;
import com.ae2cpi.crafting.CraftingTaskMapView;
import com.ae2cpi.crafting.ExecutingCraftingJobExtension;
import com.ae2cpi.crafting.ExecutingCraftingJobNbt;
import com.ae2cpi.crafting.ExecutingCraftingJobState;
import com.ae2cpi.crafting.ExecutingCraftingTaskExtension;
import com.ae2cpi.crafting.MergedCraftingTask;
import com.ae2cpi.crafting.MergedPlanDelta;
import com.ae2cpi.crafting.PseudoPatternDetails;
import com.ae2cpi.crafting.TemporaryProviderPlan;
import com.ae2cpi.crafting.TemporaryPseudoCraftingProvider;
import com.google.common.math.LongMath;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Mixin(ExecutingCraftingJob.class)
public abstract class ExecutingCraftingJobMixin implements ExecutingCraftingJobExtension {
    @Unique
    private final Map<AEItemKey, TemporaryPseudoCraftingProvider> ae2cpi$temporaryProviders = new HashMap<>();
    @Unique
    private final Map<IPatternDetails, MergedCraftingTask> ae2cpi$mergedTasks = new HashMap<>();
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
        for (int i = 0; i < serializedTasks.size(); i++) {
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
        for (int i = 0; i < mergedTasks.size(); i++) {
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
        for (int i = 0; i < temporaryPatterns.size(); i++) {
            var definition = AEItemKey.fromTag(registries, temporaryPatterns.getCompound(i));
            var details = definition == null ? null : PatternDetailsHelper.decodePattern(definition, level);
            if (details != null) {
                ae2cpi$addTemporaryPattern(details);
            }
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
        for (int i = 0; i < serializedTasks.size() && taskIterator.hasNext(); i++) {
            serializedTasks.getCompound(i).putBoolean(
                ExecutingCraftingJobNbt.PSEUDO, PseudoPatternDetails.isPseudo(taskIterator.next()));
        }

        ListTag mergedTasks = new ListTag();
        for (var entry : ae2cpi$mergedTasks.entrySet()) {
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

    @Override
    public void ae2cpi$mergePlan(ICraftingPlan plan, KeyCounter remainingMissing) {
        if (!finalOutput.what().equals(plan.finalOutput().what())) {
            throw new IllegalArgumentException("Cannot merge crafting jobs with different final outputs");
        }

        var temporaryProviders = new HashMap<AEItemKey, TemporaryPseudoCraftingProvider>();
        if (plan instanceof TemporaryProviderPlan temporaryPlan) {
            for (var provider : temporaryPlan.ae2cpi$temporaryProviders()) {
                for (var pattern : provider.getAvailablePatterns()) {
                    var pseudo = PseudoPatternDetails.wrap(PseudoPatternDetails.unwrap(pattern));
                    temporaryProviders.put(PseudoPatternDetails.unwrap(pseudo).getDefinition(),
                        new TemporaryPseudoCraftingProvider(pseudo));
                }
            }
        }

        var waitingDeltas = new ArrayList<MergedPlanDelta.Waiting>();
        for (var entry : plan.emittedItems()) {
            waitingDeltas.add(new MergedPlanDelta.Waiting(
                entry.getKey(), entry.getLongValue(), entry.getKey().getType()));
        }
        for (var entry : remainingMissing) {
            waitingDeltas.add(new MergedPlanDelta.Waiting(
                entry.getKey(), entry.getLongValue(), entry.getKey().getType()));
        }

        var patternTimes = plan.patternTimes();
        var taskDeltas = new ArrayList<MergedPlanDelta.Task>(patternTimes.size());
        if (patternTimes instanceof Object2LongMap<?> primitivePatternTimes) {
            for (var entry : primitivePatternTimes.object2LongEntrySet()) {
                var pattern = (IPatternDetails) entry.getKey();
                long times = entry.getLongValue();
                var outputs = pattern.getOutputs();
                var outputWork = new ArrayList<MergedPlanDelta.Output>(outputs.size());
                for (var output : outputs) {
                    long amount = LongMath.saturatedMultiply(output.amount(),
                        LongMath.saturatedMultiply(times, output.what().getAmountPerUnit()));
                    outputWork.add(new MergedPlanDelta.Output(amount, output.what().getType()));
                }
                taskDeltas.add(new MergedPlanDelta.Task(pattern, times, List.copyOf(outputWork)));
            }
        } else {
            for (var entry : patternTimes.entrySet()) {
                var pattern = entry.getKey();
                long times = entry.getValue();
                var outputs = pattern.getOutputs();
                var outputWork = new ArrayList<MergedPlanDelta.Output>(outputs.size());
                for (var output : outputs) {
                    long amount = LongMath.saturatedMultiply(output.amount(),
                        LongMath.saturatedMultiply(times, output.what().getAmountPerUnit()));
                    outputWork.add(new MergedPlanDelta.Output(amount, output.what().getType()));
                }
                taskDeltas.add(new MergedPlanDelta.Task(pattern, times, List.copyOf(outputWork)));
            }
        }

        long addedFinalOutput = plan.finalOutput().amount();
        remainingAmount = LongMath.saturatedAdd(remainingAmount, addedFinalOutput);
        ae2cpi$totalFinalOutputAmount = LongMath.saturatedAdd(
            ae2cpi$totalFinalOutputAmount, addedFinalOutput);
        finalOutput = new GenericStack(finalOutput.what(), ae2cpi$totalFinalOutputAmount);
        ae2cpi$planBytes = LongMath.saturatedAdd(ae2cpi$planBytes, plan.bytes());
        if (plan instanceof CraftingPlan craftingPlan) {
            ae2cpi$remainingIntermediateFinalOutput = LongMath.saturatedAdd(
                ae2cpi$remainingIntermediateFinalOutput, craftingPlan.intermediateFinalOutputAmount());
        }
        ae2cpi$temporaryProviders.putAll(temporaryProviders);

        for (var delta : waitingDeltas) {
            waitingFor.insert(delta.key(), delta.amount(), Actionable.MODULATE);
            ((ElapsedTimeTrackerAccessor) timeTracker).ae2cpi$addMaxItems(delta.amount(), delta.type());
        }
        var taskView = ae2cpi$tasks();
        for (var delta : taskDeltas) {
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
            for (var work : delta.outputs()) {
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
        ae2cpi$planBytes = plan.bytes();
        ae2cpi$totalFinalOutputAmount = plan.finalOutput().amount();
        ae2cpi$remainingIntermediateFinalOutput = plan instanceof CraftingPlan craftingPlan
            ? craftingPlan.intermediateFinalOutputAmount() : 0;
        if (plan instanceof TemporaryProviderPlan temporaryPlan) {
            for (ICraftingProvider provider : temporaryPlan.ae2cpi$temporaryProviders()) {
                for (IPatternDetails pattern : provider.getAvailablePatterns()) {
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
