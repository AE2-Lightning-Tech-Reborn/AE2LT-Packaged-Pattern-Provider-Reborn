package com.moakiee.ae2lt.packaged.logic.multiblock;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;
import org.slf4j.LoggerFactory;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;

/** Tracks confirmed removals after a failed handover. Only used on the compensation path. */
record InsertionRecovery(List<GenericStack> recovered, Map<AEKey, BigInteger> outstanding, boolean complete) {
    static InsertionRecovery compensate(@Nullable DispatchCompensation compensation,
            List<AcceptedInsertion> accepted) {
        // Several targets can own the same key. A saturated total could certify a partial rollback.
        var remaining = new LinkedHashMap<AEKey, BigInteger>();
        for (var receipt : accepted) {
            var stack = receipt.stack();
            remaining.merge(stack.what(), BigInteger.valueOf(stack.amount()), BigInteger::add);
        }
        var recovered = new ArrayList<GenericStack>();
        if (compensation == null || accepted.isEmpty()) {
            return new InsertionRecovery(recovered, remaining, false);
        }
        try {
            compensation.recover(List.copyOf(accepted), stack -> {
                if (stack == null || stack.amount() <= 0) {
                    return;
                }
                var outstanding = remaining.get(stack.what());
                if (outstanding == null) {
                    return;
                }
                var confirmed = outstanding.min(BigInteger.valueOf(stack.amount()));
                recovered.add(new GenericStack(stack.what(), confirmed.longValueExact()));
                if (confirmed.equals(outstanding)) {
                    remaining.remove(stack.what());
                } else {
                    remaining.put(stack.what(), outstanding.subtract(confirmed));
                }
            });
            return new InsertionRecovery(recovered, remaining, remaining.isEmpty());
        } catch (RuntimeException | LinkageError ex) {
            LoggerFactory.getLogger(InsertionRecovery.class).warn("Dispatch compensation interrupted", ex);
            return new InsertionRecovery(recovered, remaining, false);
        }
    }
}
