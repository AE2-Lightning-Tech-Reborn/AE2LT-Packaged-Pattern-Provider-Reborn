package com.moakiee.ae2lt.packaged.logic.multiblock;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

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
    public static DispatchResult<Void> execute(
            DispatchPlan plan,
            IActionSource source,
            Consumer<List<GenericStack>> retainUndelivered
    ) {
        if (plan == null || retainUndelivered == null) {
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
                        target.pos(), e);
                return DispatchResult.failure("Target simulation failed before input was committed.");
            }
            if (simulation.failure()) {
                return simulation;
            }
        }

        var accepted = new ArrayList<AcceptedInsertion>();
        for (int i = 0; i < targets.size(); i++) {
            var target = targets.get(i);
            PatternProviderTarget resolved;
            try {
                resolved = resolveStandardTarget(target, source);
            } catch (RuntimeException | LinkageError failure) {
                LOG.warn("Cannot resolve target {} before insertion", target.pos(), failure);
                return recover(plan, accepted, remaining(targets, i, 0), false, retainUndelivered);
            }

            for (int j = 0; j < target.stacks().size(); j++) {
                var stack = target.stacks().get(j);
                long inserted;
                try {
                    inserted = insertOne(target, stack, Actionable.MODULATE, resolved);
                    if (inserted < 0 || inserted > stack.amount()) {
                        throw new IllegalStateException("Invalid insertion receipt: " + inserted);
                    }
                } catch (RuntimeException | LinkageError failure) {
                    // This call may already have changed the machine. Only the untouched tail is refundable.
                    LOG.warn("Unknown insertion at {} for {}", target.pos(), stack, failure);
                    return recover(plan, accepted, remaining(targets, i, j + 1), true, retainUndelivered);
                }

                if (inserted > 0) {
                    var receipt = inserted == stack.amount() ? stack : new GenericStack(stack.what(), inserted);
                    accepted.add(new AcceptedInsertion(target, receipt));
                }
                if (inserted < stack.amount()) {
                    var residual = remaining(targets, i, j + 1);
                    residual.addFirst(new GenericStack(stack.what(), stack.amount() - inserted));
                    return recover(plan, accepted, residual, false, retainUndelivered);
                }
            }
        }

        try {
            if (plan.onCommit() != null) {
                plan.onCommit().run();
            }
            return DispatchResult.success(null);
        } catch (RuntimeException | LinkageError failure) {
            LOG.warn("Dispatch commit was not confirmed", failure);
            return recover(plan, accepted, List.of(), false, retainUndelivered);
        }
    }

    private static DispatchResult<Void> recover(
            DispatchPlan plan,
            List<AcceptedInsertion> accepted,
            List<GenericStack> undelivered,
            boolean unknownInsertion,
            Consumer<List<GenericStack>> retain
    ) {
        if (accepted.isEmpty() && !unknownInsertion) {
            return DispatchResult.failure("Target rejected input during modulation.");
        }

        var recovery = InsertionRecovery.compensate(plan.onPartialCommit(), accepted);
        if (!unknownInsertion && recovery.complete()) {
            // AE2 can retry the entire holder only after a confirmed rollback.
            return DispatchResult.failure("All accepted inputs were recovered before commit.");
        }

        var residual = new ArrayList<>(recovery.recovered());
        residual.addAll(undelivered);
        if (!residual.isEmpty()) {
            retain.accept(residual);
        }
        LOG.warn("Incomplete dispatch: unknown insertion={}, unrecovered={}, undelivered stacks={}",
                unknownInsertion, recovery.outstanding(), undelivered.size());
        return DispatchResult.success(null);
    }

    private static List<GenericStack> remaining(List<TargetSlot> targets, int targetIndex, int firstStack) {
        var current = targets.get(targetIndex).stacks();
        var remaining = new ArrayList<>(current.subList(firstStack, current.size()));
        for (int i = targetIndex + 1; i < targets.size(); i++) {
            remaining.addAll(targets.get(i).stacks());
        }
        return remaining;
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
