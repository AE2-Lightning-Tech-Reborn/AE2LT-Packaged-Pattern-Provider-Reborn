package com.moakiee.ae2lt.packaged.logic.multiblock;

import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.GenericStack;
import appeng.helpers.patternprovider.PatternProviderTarget;

import com.moakiee.ae2lt.packaged.logic.DispatchResult;

public final class DispatchExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(DispatchExecutor.class);

    private DispatchExecutor() {
    }

    /** The sink must take ownership before returning and must not throw after accepting inputs. */
    public static DispatchResult<Void> execute(DispatchPlan plan, IActionSource source,
            java.util.function.Consumer<List<GenericStack>> retainUndelivered) {
        if (retainUndelivered == null) return DispatchResult.failure("Dispatch retention sink was unavailable.");
        return executeInternal(plan, source, stack -> retainUndelivered.accept(List.of(stack)));
    }

    private static DispatchResult<Void> executeInternal(DispatchPlan plan, IActionSource source,
            java.util.function.Consumer<GenericStack> retain) {
        if (plan == null) {
            return DispatchResult.failure("Dispatch plan or retention sink was unavailable.");
        }
        var targets = plan.targets();
        if (targets == null || targets.isEmpty()) {
            LOG.debug("Dispatch skipped: plan contained no insertion targets.");
            return DispatchResult.failure("Dispatch plan contained no insertion targets.");
        }

        for (var target : targets) {
            if (target == null || target.stacks() == null || target.stacks().isEmpty()) {
                return DispatchResult.failure("Dispatch plan contained an invalid insertion target.");
            }
            DispatchResult<Void> simulation;
            try {
                simulation = simulateTarget(target, source);
            } catch (RuntimeException | LinkageError e) {
                LOG.warn("Dispatch simulation failed at {}; refusing to modulate input",
                        target == null ? "<null>" : target.pos(), e);
                return DispatchResult.failure("Target simulation failed before input was committed.");
            }
            if (simulation.failure()) {
                return simulation;
            }
        }

        boolean partial = false;
        boolean unknownInsertion = false;
        var acceptedInsertions = new ArrayList<AcceptedInsertion>();
        var undelivered = new ArrayList<GenericStack>();
        for (int targetIndex = 0; targetIndex < targets.size(); targetIndex++) {
            var target = targets.get(targetIndex);
            PatternProviderTarget resolved;
            try {
                resolved = resolveStandardTarget(target, source);
            } catch (RuntimeException | LinkageError e) {
                partial = true;
                LOG.warn("Dispatch target resolution failed at {}; nothing of this target was attempted",
                        target.pos(), e);
                // No insertion of this target was attempted, so every stack
                // that was never reached stays with the caller.
                addRemainingResiduals(undelivered, targets, targetIndex, 0);
                break;
            }
            for (int stackIndex = 0; stackIndex < target.stacks().size(); stackIndex++) {
                var stack = target.stacks().get(stackIndex);
                long accepted;
                try {
                    accepted = insertOne(target, stack, Actionable.MODULATE, resolved);
                    if (accepted < 0 || accepted > stack.amount()) {
                        throw new IllegalStateException("Invalid insertion receipt: " + accepted);
                    }
                } catch (RuntimeException | LinkageError e) {
                    unknownInsertion = true;
                    partial = true;
                    LOG.warn("Dispatch modulation failed at {}; ownership of {} x{} is unknown; compensating only prior confirmed insertions",
                            target.pos(), stack.what(), stack.amount(), e);
                    // The throwing call may already have inserted some or all of this
                    // stack. Only inputs not attempted after it are known undelivered.
                    addRemainingResiduals(undelivered, targets, targetIndex, stackIndex + 1);
                    break;
                }
                if (accepted > 0) {
                    acceptedInsertions.add(new AcceptedInsertion(
                            target,
                            new GenericStack(stack.what(), accepted)));
                }
                if (accepted < stack.amount()) {
                    partial = true;
                    addResidual(undelivered, stack.what(), stack.amount() - accepted);
                    addRemainingResiduals(undelivered, targets, targetIndex, stackIndex + 1);
                    break;
                }
            }
            if (partial) {
                break;
            }
        }

        if (!partial) {
            try {
                if (plan.onCommit() != null) {
                    plan.onCommit().run();
                }
                if (plan.outputCommit() != null) {
                    // Native instant crafts hand their actual results directly to
                    // the provider's persistent queue before releasing ownership.
                    plan.outputCommit().accept(retain);
                }
                return DispatchResult.success(null);
            } catch (RuntimeException | LinkageError e) {
                LOG.warn("Dispatch commit was not confirmed; attempting exact compensation: {}",
                        e.toString());
            }
        }

        if (acceptedInsertions.isEmpty() && !unknownInsertion) {
            return DispatchResult.failure("Target rejected input during modulation.");
        }

        var recovery = InsertionRecovery.compensate(plan.onPartialCommit(), acceptedInsertions);
        if (!unknownInsertion && recovery.complete()) {
            // AE2 still owns its entire input holder. Nothing enters the return queue on rollback.
            return DispatchResult.failure("All accepted inputs were recovered before commit.");
        }

        // The boolean provider contract cannot refund a fraction of the original input holder.
        // Return only confirmed recoveries and untouched stacks through the persistent queue.
        recovery.recovered().forEach(retain);
        undelivered.forEach(retain);
        LOG.warn("Incomplete dispatch: unknown insertion={}, unrecovered={}, undelivered stacks={}",
                unknownInsertion, recovery.outstanding(), undelivered.size());
        return DispatchResult.success(null);
    }

    private static void addResidual(List<GenericStack> residuals, appeng.api.stacks.AEKey what, long amount) {
        if (what == null || amount <= 0) {
            return;
        }
        residuals.add(new GenericStack(what, amount));
    }

    private static void addRemainingResiduals(List<GenericStack> residuals,
                                              List<TargetSlot> targets,
                                              int targetIndex,
                                              int firstStackIndex) {
        if (targetIndex < 0 || targetIndex >= targets.size()) {
            return;
        }
        var target = targets.get(targetIndex);
        for (int i = firstStackIndex; i < target.stacks().size(); i++) {
            var remaining = target.stacks().get(i);
            addResidual(residuals, remaining.what(), remaining.amount());
        }
        for (int i = targetIndex + 1; i < targets.size(); i++) {
            for (var remaining : targets.get(i).stacks()) {
                addResidual(residuals, remaining.what(), remaining.amount());
            }
        }
    }

    private static DispatchResult<Void> simulateTarget(TargetSlot target, IActionSource source) {
        var resolved = resolveStandardTarget(target, source);
        for (var stack : target.stacks()) {
            long accepted = insertOne(target, stack, Actionable.SIMULATE, resolved);
            if (accepted != stack.amount()) {
                // An oversized receipt is already invalid during preflight. Reject while
                // the caller still owns all inputs, before any ambiguous real insertion.
                LOG.debug("Dispatch simulation rejected at {}: {} x{} (reported {})",
                        target.pos(), stack.what(), stack.amount(), accepted);
                return DispatchResult.failure(
                        "Target at " + target.pos() + " rejected "
                                + stack.what() + " x" + stack.amount() + " during simulation.");
            }
        }
        return DispatchResult.success(null);
    }

    /**
     * Resolves the standard insertion facade once per target and phase
     * instead of once per stack. The returned view is only reused within
     * the calling phase of a single dispatch; nothing yields control in
     * between, so the resolved capability cannot go stale concurrently.
     */
    @Nullable
    private static PatternProviderTarget resolveStandardTarget(TargetSlot target,
                                                               IActionSource source) {
        if (target.strategy() != InsertionStrategy.STANDARD) {
            return null;
        }
        var be = target.level().getBlockEntity(target.pos());
        if (be == null) {
            return null;
        }
        return PatternProviderTarget.get(target.level(), target.pos(), be, target.face(), source);
    }

    private static long insertOne(TargetSlot target, GenericStack stack,
                                  Actionable mode, @Nullable PatternProviderTarget resolved) {
        return switch (target.strategy()) {
            case STANDARD -> resolved == null
                    ? 0L
                    : resolved.insert(stack.what(), stack.amount(), mode);
            case CUSTOM -> {
                if (target.customInserter() == null) {
                    yield 0L;
                }
                yield target.customInserter().apply(stack, mode);
            }
        };
    }
}
