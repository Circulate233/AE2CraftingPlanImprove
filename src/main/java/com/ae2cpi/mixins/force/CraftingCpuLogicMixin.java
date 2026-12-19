package com.ae2cpi.mixins.force;

import appeng.api.config.Actionable;
import appeng.api.config.PowerMultiplier;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.networking.energy.IEnergyService;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.crafting.IMolecularAssemblerSupportedPattern;
import appeng.crafting.execution.CraftingCpuHelper;
import appeng.crafting.execution.CraftingCpuLogic;
import appeng.crafting.execution.CraftingSubmitResult;
import appeng.crafting.execution.ExecutingCraftingJob;
import appeng.crafting.inv.ICraftingInventory;
import appeng.crafting.inv.ListCraftingInventory;
import appeng.hooks.ticking.TickHandler;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import appeng.me.service.CraftingService;
import com.ae2cpi.crafting.CraftingAssemblerSimulation;
import com.ae2cpi.crafting.CraftingCompatibilityRegistry;
import com.ae2cpi.crafting.ExecutingCraftingJobExtension;
import com.ae2cpi.crafting.ExecutingCraftingJobState;
import com.ae2cpi.crafting.ExecutingCraftingTaskExtension;
import com.ae2cpi.crafting.KeyCounterOps;
import com.ae2cpi.crafting.PseudoPatternDetails;
import com.ae2cpi.crafting.RealInputTrackingInventoryView;
import com.ae2cpi.crafting.TemporaryProviderPlan;
import com.ae2cpi.force.ForceCraftingCpuHelper;
import com.ae2cpi.force.ForceCraftingCpuLogic;
import com.ae2cpi.force.ForceCraftingPlanView;
import com.ae2cpi.util.ListTraversal;
import com.ae2cpi.util.MapTraversal;
import com.google.common.math.LongMath;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

@Mixin(CraftingCpuLogic.class)
public abstract class CraftingCpuLogicMixin implements ForceCraftingCpuLogic {
    @Unique
    private static final String AE2CPI_PENDING_STANDALONE_OUTPUT = "pendingStandaloneOutput";
    @Shadow
    @Final
    CraftingCPUCluster cluster;
    @Unique
    private long ae2cpi$pendingStandaloneOutput;
    @Unique
    private boolean ae2cpi$returningStandaloneOutput;
    @Shadow
    private ExecutingCraftingJob job;
    @Shadow
    private long lastModifiedOnTick;
    @Shadow
    @Final
    private ListCraftingInventory inventory;

    @Shadow
    protected abstract void postChange(AEKey what);

    @Shadow
    protected abstract void finishJob(boolean success);

    @Inject(method = "tickCraftingLogic", at = @At("HEAD"), require = 1)
    private void ae2cpi$returnStandaloneOutputOnTick(IEnergyService eg,
                                                     CraftingService cc,
                                                     CallbackInfo callback) {
        if (cluster.isActive()) {
            ae2cpi$returnStandaloneOutputToNetwork();
        }
    }

    @Inject(method = "readFromNBT", at = @At("HEAD"), require = 1)
    private void ae2cpi$readPendingStandaloneOutput(CompoundTag data, HolderLookup.Provider registries,
                                                    CallbackInfo callback) {
        ae2cpi$pendingStandaloneOutput = Math.max(0, data.getLong(AE2CPI_PENDING_STANDALONE_OUTPUT));
    }

    @Inject(method = "writeToNBT", at = @At("TAIL"), require = 1)
    private void ae2cpi$writePendingStandaloneOutput(CompoundTag data, HolderLookup.Provider registries,
                                                     CallbackInfo callback) {
        data.putLong(AE2CPI_PENDING_STANDALONE_OUTPUT, ae2cpi$pendingStandaloneOutput);
    }

    @Inject(method = "executeCrafting", at = @At("HEAD"), cancellable = true, require = 1)
    private void ae2cpi$executeCrafting(int maxPatterns, CraftingService craftingService,
                                        IEnergyService energyService, Level level,
                                        CallbackInfoReturnable<Integer> callback) {
        callback.setReturnValue(ae2cpi$executeCrafting(maxPatterns, craftingService, energyService, level));
    }

    @Inject(method = "finishJob", at = @At("HEAD"), require = 1)
    private void ae2cpi$clearExtendedJobState(boolean success, CallbackInfo callback) {
        ae2cpi$pendingStandaloneOutput = 0;
        if (job != null) {
            ((ExecutingCraftingJobExtension) job).ae2cpi$clearExtendedState();
        }
    }

    @Inject(method = "setJobSuspended", at = @At("HEAD"), require = 1)
    private void ae2cpi$trackSuspendedState(boolean suspended, CallbackInfo callback) {
        if (job != null
            && ((ExecutingCraftingJobExtension) job).ae2cpi$isSuspended() != suspended) {
            lastModifiedOnTick = TickHandler.instance().getCurrentTick();
        }
    }

    @Inject(method = "insert", at = @At("HEAD"), cancellable = true, require = 1)
    private void ae2cpi$insertWithIntermediateFinalOutput(AEKey what, long amount, Actionable type,
                                                          CallbackInfoReturnable<Long> callback) {
        callback.setReturnValue(ae2cpi$insert(what, amount, type));
    }

    @Inject(method = "getWaitingFor", at = @At("RETURN"), cancellable = true, require = 1)
    private void ae2cpi$includePseudoWaiting(AEKey template, CallbackInfoReturnable<Long> callback) {
        if (job != null) {
            callback.setReturnValue(callback.getReturnValue()
                + ((ExecutingCraftingJobExtension) job).ae2cpi$pseudoInventory()
                                                       .extract(template, Long.MAX_VALUE, Actionable.SIMULATE));
        }
    }

    @Inject(method = "getAllWaitingFor", at = @At("TAIL"), require = 1)
    private void ae2cpi$includeAllPseudoWaiting(Set<AEKey> waitingFor, CallbackInfo callback) {
        if (job != null) {
            for (var entryIterator = KeyCounterOps.fastIterator(((ExecutingCraftingJobExtension) job).ae2cpi$pseudoInventory().list); entryIterator.hasNext(); ) {
                var entry = entryIterator.next();
                waitingFor.add(entry.getKey());
            }
        }
    }

    @Inject(method = "getPendingOutputs", at = @At("RETURN"), cancellable = true, require = 1)
    private void ae2cpi$includeMergedPendingOutputs(AEKey template, CallbackInfoReturnable<Long> callback) {
        if (job == null) {
            return;
        }
        long count = callback.getReturnValue();
        for (var entryIterator3 = MapTraversal.fastIterator(((ExecutingCraftingJobExtension) job).ae2cpi$mergedTasks()); entryIterator3.hasNext(); ) {
            var entry = entryIterator3.next();
            var outputList = ListTraversal.randomAccess(entry.getKey().getOutputs());
            Object[] outputElements = ListTraversal.elements(outputList);
            for (int outputIndex = 0, outputCount = outputList.size(); outputIndex < outputCount; outputIndex++) {
                var output = ListTraversal.get(outputList, outputElements, outputIndex);
                if (template.matches(output)) {
                    count = LongMath.saturatedAdd(count,
                        LongMath.saturatedMultiply(output.amount(), entry.getValue().ae2cpi$getValue()));
                }
            }
        }
        callback.setReturnValue(count);
    }

    @Inject(method = "getAllItems", at = @At("TAIL"), require = 1)
    private void ae2cpi$includeMergedTaskOutputs(KeyCounter out, CallbackInfo callback) {
        if (job == null) {
            return;
        }
        for (var entryIterator4 = MapTraversal.fastIterator(((ExecutingCraftingJobExtension) job).ae2cpi$mergedTasks()); entryIterator4.hasNext(); ) {
            var entry = entryIterator4.next();
            var outputList2 = ListTraversal.randomAccess(entry.getKey().getOutputs());
            Object[] outputElements2 = ListTraversal.elements(outputList2);
            for (int outputIndex2 = 0, outputCount2 = outputList2.size(); outputIndex2 < outputCount2; outputIndex2++) {
                var output = ListTraversal.get(outputList2, outputElements2, outputIndex2);
                out.add(output.what(),
                    LongMath.saturatedMultiply(output.amount(), entry.getValue().ae2cpi$getValue()));
            }
        }
    }

    @Inject(method = "getAllItems", at = @At("TAIL"), require = 1)
    private void ae2cpi$includeAllPseudoItems(KeyCounter out, CallbackInfo callback) {
        if (job != null) {
            KeyCounterOps.addAll(out, ((ExecutingCraftingJobExtension) job).ae2cpi$pseudoInventory().list);
        }
    }

    @Override
    public boolean ae2cpi$canMergeJob(ICraftingPlan plan) {
        var currentJob = job;
        if (currentJob == null || !ForceCraftingPlanView.canSubmit(plan, true)) {
            return false;
        }
        var extension = (ExecutingCraftingJobExtension) currentJob;
        var accessor = (ExecutingCraftingJobAccessor) currentJob;
        if (extension.ae2cpi$isSuspended()
            || extension.ae2cpi$hasPlaceholderFinalOutput() != (TemporaryProviderPlan.placeholder(plan) != null)
            || !accessor.ae2cpi$getFinalOutput().what().equals(plan.finalOutput().what())) {
            return false;
        }
        long mergedBytes = LongMath.saturatedAdd(extension.ae2cpi$estimateRemainingPlanBytes(), plan.bytes());
        return cluster.getAvailableStorage() >= mergedBytes;
    }

    @Override
    public ICraftingSubmitResult ae2cpi$tryMergeJob(IGrid grid, ICraftingPlan plan, IActionSource source) {
        if (!ae2cpi$canMergeJob(plan)) {
            return CraftingSubmitResult.CPU_BUSY;
        }
        var self = (CraftingCpuLogic) (Object) this;
        var prepared = ForceCraftingCpuHelper.prepareInitialItems(plan, grid, self, source);
        try {
            var currentJob = job;
            if (currentJob == null || !ae2cpi$canMergeJob(plan)) {
                prepared.rollback();
                return CraftingSubmitResult.CPU_BUSY;
            }
            ((ExecutingCraftingJobExtension) currentJob).ae2cpi$mergePlan(
                plan, prepared.remainingMissing());
            prepared.commit();
            cluster.updateOutput(new GenericStack(
                ((ExecutingCraftingJobAccessor) currentJob).ae2cpi$getFinalOutput().what(),
                ((ExecutingCraftingJobExtension) currentJob).ae2cpi$getRemainingAmount()));
            cluster.markDirty();
            postChange(plan.finalOutput().what());
            return CraftingSubmitResult.successful(null);
        } catch (RuntimeException | Error failure) {
            prepared.rollback();
            throw failure;
        }
    }

    @Override
    public ICraftingSubmitResult ae2cpi$trySubmitJob(IGrid grid, ICraftingPlan plan, IActionSource source,
                                                     ICraftingRequester requester, boolean forceStart) {
        var self = (CraftingCpuLogic) (Object) this;
        if (!forceStart) {
            return self.trySubmitJob(grid, plan, source, requester);
        }

        if (!ForceCraftingPlanView.canSubmit(plan, true)) return CraftingSubmitResult.INCOMPLETE_PLAN;
        var cpuCluster = cluster;
        if (job != null) {
            return CraftingSubmitResult.CPU_BUSY;
        }
        if (!cpuCluster.isActive()) {
            return CraftingSubmitResult.CPU_OFFLINE;
        }
        if (cpuCluster.getAvailableStorage() < plan.bytes()) {
            return CraftingSubmitResult.CPU_TOO_SMALL;
        }

        var prepared = ForceCraftingCpuHelper.prepareInitialItems(plan, grid, self, source);
        try {
            var result = self.trySubmitJob(grid,
                new ForceCraftingPlanView(plan, prepared.remainingMissing()), source, requester);
            if (!result.successful()) {
                prepared.rollback();
                return result;
            }

            var currentJob = job;
            if (currentJob == null) {
                prepared.rollback();
                return CraftingSubmitResult.CPU_BUSY;
            }
            prepared.commit();
            return result;
        } catch (RuntimeException | Error failure) {
            if (job != null) {
                self.cancel();
            }
            prepared.rollback();
            throw failure;
        }
    }

    @Unique
    private long ae2cpi$insert(AEKey what, long amount, Actionable mode) {
        var currentJob = job;
        if (what == null || currentJob == null || ae2cpi$returningStandaloneOutput) {
            return 0;
        }
        var accessor = (ExecutingCraftingJobAccessor) currentJob;
        var extension = (ExecutingCraftingJobExtension) currentJob;
        long waiting = accessor.ae2cpi$getWaitingFor().extract(what, amount, Actionable.SIMULATE);
        if (waiting <= 0) {
            return 0;
        }
        amount = Math.min(amount, waiting);
        long consumed = amount;
        if (mode == Actionable.MODULATE) {
            ((ElapsedTimeTrackerAccessor) accessor.ae2cpi$getTimeTracker())
                .ae2cpi$decrementItems(amount, what.getType());
            accessor.ae2cpi$getWaitingFor().extract(what, amount, Actionable.MODULATE);
            cluster.markDirty();
        }
        // Even a matching emission or forced input is material for the terminal's delivery task.
        if (!what.matches(accessor.ae2cpi$getFinalOutput()) || extension.ae2cpi$hasPlaceholderFinalOutput()) {
            if (mode == Actionable.MODULATE) {
                inventory.insert(what, amount, Actionable.MODULATE);
            }
            return consumed;
        }

        long intermediate = Math.min(amount, extension.ae2cpi$getRemainingIntermediateFinalOutput());
        if (intermediate > 0) {
            if (mode == Actionable.MODULATE) {
                inventory.insert(what, intermediate, Actionable.MODULATE);
                extension.ae2cpi$setRemainingIntermediateFinalOutput(
                    extension.ae2cpi$getRemainingIntermediateFinalOutput() - intermediate);
            }
            amount -= intermediate;
        }
        if (amount <= 0) {
            return consumed;
        }
        if (accessor.ae2cpi$getLink().isStandalone()) {
            if (mode == Actionable.MODULATE) {
                inventory.insert(what, amount, Actionable.MODULATE);
                ae2cpi$pendingStandaloneOutput = LongMath.saturatedAdd(
                    ae2cpi$pendingStandaloneOutput, amount);
            }
        } else {
            accessor.ae2cpi$getLink().insert(what, amount, mode);
        }
        if (mode == Actionable.MODULATE) {
            postChange(what);
            extension.ae2cpi$setRemainingAmount(Math.max(0, extension.ae2cpi$getRemainingAmount() - amount));
            if (extension.ae2cpi$getRemainingAmount() <= 0) {
                finishJob(true);
                cluster.updateOutput(null);
            } else {
                cluster.updateOutput(new GenericStack(accessor.ae2cpi$getFinalOutput().what(),
                    extension.ae2cpi$getRemainingAmount()));
            }
        }
        return consumed;
    }

    @Unique
    private void ae2cpi$returnStandaloneOutputToNetwork() {
        var currentJob = job;
        if (currentJob == null || ae2cpi$pendingStandaloneOutput <= 0) {
            return;
        }
        var accessor = (ExecutingCraftingJobAccessor) currentJob;
        if (!accessor.ae2cpi$getLink().isStandalone()) {
            return;
        }
        var grid = cluster.getGrid();
        if (grid == null) {
            return;
        }

        var what = accessor.ae2cpi$getFinalOutput().what();
        long amount = Math.min(ae2cpi$pendingStandaloneOutput,
            inventory.extract(what, ae2cpi$pendingStandaloneOutput, Actionable.SIMULATE));
        if (amount <= 0) {
            ae2cpi$pendingStandaloneOutput = 0;
            cluster.markDirty();
            return;
        }

        long inserted;
        ae2cpi$returningStandaloneOutput = true;
        try {
            inserted = grid.getStorageService().getInventory().insert(
                what, amount, Actionable.MODULATE, cluster.getSrc());
        } finally {
            ae2cpi$returningStandaloneOutput = false;
        }
        if (inserted > 0) {
            inventory.extract(what, inserted, Actionable.MODULATE);
            ae2cpi$pendingStandaloneOutput -= inserted;
            postChange(what);
        }
        cluster.markDirty();
    }

    @Unique
    private int ae2cpi$executeCrafting(int maxPatterns, CraftingService craftingService,
                                       IEnergyService energyService, Level level) {
        var currentJob = job;
        if (currentJob == null || maxPatterns <= 0) {
            return 0;
        }
        var extension = (ExecutingCraftingJobExtension) currentJob;
        int pushedPatterns = 0;
        var iterator = MapTraversal.fastIterator(extension.ae2cpi$tasks());
        while (iterator.hasNext() && pushedPatterns < maxPatterns && job == currentJob) {
            var entry = iterator.next();
            var task = (ExecutingCraftingTaskExtension) entry.getValue();
            if (task.ae2cpi$getValue() <= 0) {
                iterator.remove();
                continue;
            }
            var details = entry.getKey();
            Iterable<ICraftingProvider> providers = extension.ae2cpi$isTemporaryPattern(details)
                ? extension.ae2cpi$getProviders(details)
                : craftingService.getProviders(details);
            for (var provider : providers) {
                if (provider.isBusy()) {
                    continue;
                }
                int pushed = ae2cpi$tryPush(currentJob, extension, details, provider, task,
                    energyService, level);
                if (pushed <= 0) {
                    continue;
                }
                pushedPatterns += pushed;
                if (job != currentJob) {
                    break;
                }
                if (task.ae2cpi$getValue() <= 0) {
                    iterator.remove();
                }
                break;
            }
        }
        return pushedPatterns;
    }

    @Unique
    private int ae2cpi$tryPush(ExecutingCraftingJob currentJob, ExecutingCraftingJobExtension extension,
                               IPatternDetails details, ICraftingProvider provider,
                               ExecutingCraftingTaskExtension task, IEnergyService energyService, Level level) {
        int multiplier = extension.ae2cpi$dispatchLimit(details, 1);
        if (multiplier == 0) return 0;
        double onePatternPower = ae2cpi$calculateSinglePatternPower(details);
        if (ae2cpi$getMaxAffordableMultiplier(onePatternPower, energyService, multiplier) <= 0) {
            return 0;
        }

        boolean temporary = extension.ae2cpi$isTemporaryPattern(details);
        boolean finalPseudo = extension.ae2cpi$hasPlaceholderFinalOutput()
            ? temporary : ae2cpi$isFinalOutputPseudoPattern(currentJob, details);
        ICraftingInventory source = temporary
            ? new RealInputTrackingInventoryView(inventory) : inventory;
        var expectedOutputs = new KeyCounter();
        var expectedContainerItems = new KeyCounter();
        var inputs = ae2cpi$extractPatternInputs(details, extension.ae2cpi$protectSeeds(details, source), level, expectedOutputs,
            expectedContainerItems, multiplier);
        if (inputs == null) {
            return 0;
        }
        double patternPower = CraftingCpuHelper.calculatePatternPower(inputs);
        if (energyService.extractAEPower(patternPower, Actionable.SIMULATE,
            PowerMultiplier.CONFIG) < patternPower - 0.01) {
            CraftingCpuHelper.reinjectPatternInputs(source, inputs);
            return 0;
        }
        boolean pushed = provider.pushPattern(details, inputs);
        if (!pushed) {
            CraftingCpuHelper.reinjectPatternInputs(source, inputs);
            return 0;
        }

        energyService.extractAEPower(patternPower, Actionable.MODULATE, PowerMultiplier.CONFIG);
        task.ae2cpi$setValue(task.ae2cpi$getValue() - multiplier);
        extension.ae2cpi$dispatchAccepted(details, multiplier);
        if (finalPseudo) {
            ae2cpi$recordPseudoOutputs(currentJob, extension, source, expectedOutputs,
                expectedContainerItems);
        } else {
            ae2cpi$recordNormalOutputs(currentJob, expectedOutputs, expectedContainerItems);
        }
        cluster.markDirty();
        if (finalPseudo) {
            ae2cpi$completePseudoOutputs(currentJob, extension, expectedOutputs);
        }
        return multiplier;
    }

    @Unique
    private void ae2cpi$recordNormalOutputs(ExecutingCraftingJob currentJob, KeyCounter outputs,
                                            KeyCounter containerItems) {
        var waitingFor = ((ExecutingCraftingJobAccessor) currentJob).ae2cpi$getWaitingFor();
        for (var outputIterator = KeyCounterOps.fastIterator(outputs); outputIterator.hasNext(); ) {
            var output = outputIterator.next();
            waitingFor.insert(output.getKey(), output.getLongValue(), Actionable.MODULATE);
        }
        for (var itemIterator = KeyCounterOps.fastIterator(containerItems); itemIterator.hasNext(); ) {
            var item = itemIterator.next();
            waitingFor.insert(item.getKey(), item.getLongValue(), Actionable.MODULATE);
            ((ElapsedTimeTrackerAccessor) ((ExecutingCraftingJobAccessor) currentJob).ae2cpi$getTimeTracker())
                .ae2cpi$addMaxItems(item.getLongValue(), item.getKey().getType());
        }
    }

    @Unique
    private void ae2cpi$recordPseudoOutputs(ExecutingCraftingJob currentJob,
                                            ExecutingCraftingJobExtension extension,
                                            ICraftingInventory source, KeyCounter outputs,
                                            KeyCounter containerItems) {
        if (source instanceof RealInputTrackingInventoryView tracking) {
            ae2cpi$returnRealInputs(tracking);
            return;
        }
        var waitingFor = ((ExecutingCraftingJobAccessor) currentJob).ae2cpi$getWaitingFor();
        for (var outputIterator2 = KeyCounterOps.fastIterator(outputs); outputIterator2.hasNext(); ) {
            var output = outputIterator2.next();
            long waitingAmount = Math.min(output.getLongValue(),
                ae2cpi$getRemainingNormalInputDemand(extension, output.getKey()));
            if (waitingAmount > 0) {
                waitingFor.insert(output.getKey(), waitingAmount, Actionable.MODULATE);
                ((ElapsedTimeTrackerAccessor) ((ExecutingCraftingJobAccessor) currentJob).ae2cpi$getTimeTracker())
                    .ae2cpi$addMaxItems(waitingAmount, output.getKey().getType());
            }
            long pseudoAmount = output.getLongValue() - waitingAmount;
            if (pseudoAmount > 0) {
                extension.ae2cpi$pseudoInventory().insert(output.getKey(), pseudoAmount, Actionable.MODULATE);
                postChange(output.getKey());
            }
        }
        for (var itemIterator2 = KeyCounterOps.fastIterator(containerItems); itemIterator2.hasNext(); ) {
            var item = itemIterator2.next();
            inventory.insert(item.getKey(), item.getLongValue(), Actionable.MODULATE);
        }
    }

    @Unique
    private long ae2cpi$getRemainingNormalInputDemand(ExecutingCraftingJobExtension extension, AEKey what) {
        long demand = 0;
        for (var entryIterator5 = MapTraversal.fastIterator(extension.ae2cpi$tasks()); entryIterator5.hasNext(); ) {
            var entry = entryIterator5.next();
            var task = (ExecutingCraftingTaskExtension) entry.getValue();
            if (task.ae2cpi$getValue() <= 0 || CraftingCompatibilityRegistry.isPseudo(entry.getKey())) {
                continue;
            }
            for (var input : entry.getKey().getInputs()) {
                for (var possible : input.getPossibleInputs()) {
                    if (what.matches(possible)) {
                        long perTaskDemand = LongMath.saturatedMultiply(
                            possible.amount(), input.getMultiplier());
                        demand = LongMath.saturatedAdd(demand,
                            LongMath.saturatedMultiply(perTaskDemand, task.ae2cpi$getValue()));
                        break;
                    }
                }
            }
        }
        return demand;
    }

    @Unique
    private void ae2cpi$completePseudoOutputs(ExecutingCraftingJob currentJob,
                                              ExecutingCraftingJobExtension extension,
                                              KeyCounter expectedOutputs) {
        for (var outputIterator3 = KeyCounterOps.fastIterator(expectedOutputs); outputIterator3.hasNext(); ) {
            var output = outputIterator3.next();
            if (!output.getKey().matches(((ExecutingCraftingJobAccessor) currentJob).ae2cpi$getFinalOutput())) {
                continue;
            }
            long completed = ExecutingCraftingJobState.completedAmount(
                output.getLongValue(), extension.ae2cpi$getRemainingAmount());
            if (!extension.ae2cpi$hasPlaceholderFinalOutput()) {
                extension.ae2cpi$pseudoInventory().extract(output.getKey(), completed, Actionable.MODULATE);
            }
            ((ElapsedTimeTrackerAccessor) ((ExecutingCraftingJobAccessor) currentJob).ae2cpi$getTimeTracker())
                .ae2cpi$decrementItems(completed, output.getKey().getType());
            postChange(output.getKey());
            extension.ae2cpi$setRemainingAmount(ExecutingCraftingJobState.remainingAfterCompletion(
                completed, extension.ae2cpi$getRemainingAmount()));
            if (extension.ae2cpi$getRemainingAmount() <= 0) {
                finishJob(true);
                cluster.updateOutput(null);
                return;
            }
            cluster.updateOutput(new GenericStack(
                ((ExecutingCraftingJobAccessor) currentJob).ae2cpi$getFinalOutput().what(),
                extension.ae2cpi$getRemainingAmount()));
        }
    }

    @Unique
    private boolean ae2cpi$isFinalOutputPseudoPattern(ExecutingCraftingJob currentJob, IPatternDetails details) {
        if (!CraftingCompatibilityRegistry.isFinalOutputPseudo(details)) {
            return false;
        }
        var finalOutput = ((ExecutingCraftingJobAccessor) currentJob).ae2cpi$getFinalOutput();
        var outputList3 = ListTraversal.randomAccess(details.getOutputs());
        Object[] outputElements3 = ListTraversal.elements(outputList3);
        for (int outputIndex3 = 0, outputCount3 = outputList3.size(); outputIndex3 < outputCount3; outputIndex3++) {
            var output = ListTraversal.get(outputList3, outputElements3, outputIndex3);
            if (output.what().matches(finalOutput)) return true;
        }
        return false;
    }

    @Unique
    private KeyCounter[] ae2cpi$extractPatternInputs(IPatternDetails details, ICraftingInventory source,
                                                     Level level, KeyCounter outputs, KeyCounter containerItems,
                                                     int multiplier) {
        if (!PseudoPatternDetails.isPseudo(details)
            && PseudoPatternDetails.unwrap(details) instanceof IMolecularAssemblerSupportedPattern assembler) {
            return CraftingAssemblerSimulation.extractInputs(assembler, source, level,
                outputs, containerItems, multiplier);
        }
        var inputs = details.getInputs();
        var holder = new KeyCounter[inputs.length];
        for (int slot = 0; slot < inputs.length; slot++) {
            holder[slot] = new KeyCounter();
            long remaining = LongMath.saturatedMultiply(inputs[slot].getMultiplier(), multiplier);
            for (var template : CraftingCpuHelper.getValidItemTemplates(source, inputs[slot], level)) {
                long extractedUnits = CraftingCpuHelper.extractTemplates(source, template, remaining);
                holder[slot].add(template.key(),
                    LongMath.saturatedMultiply(extractedUnits, template.amount()));
                var container = inputs[slot].getRemainingKey(template.key());
                if (container != null) {
                    containerItems.add(container, extractedUnits);
                }
                remaining -= extractedUnits;
                if (remaining == 0) {
                    break;
                }
            }
            if (remaining > 0) {
                CraftingCpuHelper.reinjectPatternInputs(source, holder);
                return null;
            }
        }
        var outputList4 = ListTraversal.randomAccess(details.getOutputs());
        Object[] outputElements4 = ListTraversal.elements(outputList4);
        for (int outputIndex4 = 0, outputCount4 = outputList4.size(); outputIndex4 < outputCount4; outputIndex4++) {
            var output = ListTraversal.get(outputList4, outputElements4, outputIndex4);
            outputs.add(output.what(), LongMath.saturatedMultiply(output.amount(), multiplier));
        }
        return holder;
    }

    @Unique
    private double ae2cpi$calculateSinglePatternPower(IPatternDetails details) {
        double result = 0;
        for (var input : details.getInputs()) {
            double maximum = 0;
            for (var possible : input.getPossibleInputs()) {
                maximum = Math.max(maximum,
                    (double) possible.amount() * (double) input.getMultiplier()
                        / possible.what().getAmountPerOperation());
            }
            result += maximum;
        }
        return result;
    }

    @Unique
    private int ae2cpi$getMaxAffordableMultiplier(double singlePower, IEnergyService energy, int maximum) {
        if (singlePower <= 0) {
            return maximum;
        }
        double available = energy.extractAEPower(singlePower * maximum, Actionable.SIMULATE,
            PowerMultiplier.CONFIG);
        return Math.clamp((int) Math.floor((available + 0.01) / singlePower), 0, maximum);
    }

    @Unique
    private void ae2cpi$returnRealInputs(RealInputTrackingInventoryView tracking) {
        var grid = cluster.getGrid();
        if (grid == null) {
            tracking.reinjectRealInputs();
            return;
        }
        var storage = grid.getStorageService().getInventory();
        for (var entryIterator2 = KeyCounterOps.fastIterator(tracking.realExtracted()); entryIterator2.hasNext(); ) {
            var entry = entryIterator2.next();
            long inserted = storage.insert(entry.getKey(), entry.getLongValue(), Actionable.MODULATE,
                cluster.getSrc());
            if (inserted < entry.getLongValue()) {
                inventory.insert(entry.getKey(), entry.getLongValue() - inserted, Actionable.MODULATE);
            }
        }
    }
}
