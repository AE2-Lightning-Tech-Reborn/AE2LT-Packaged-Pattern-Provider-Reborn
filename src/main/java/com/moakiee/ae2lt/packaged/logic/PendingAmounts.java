package com.moakiee.ae2lt.packaged.logic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.ToLongFunction;
import org.jetbrains.annotations.Nullable;

/** Owned quantities awaiting delivery. A rejected delivery never removes an amount. */
public final class PendingAmounts<K> {
    public record Entry<K>(K key, long amount) {}

    private static final class InFlight<K> {
        final K key;
        final long amount;
        boolean retired;
        @Nullable BiConsumer<K, Long> deferredSettlement;

        InFlight(K key, long amount) {
            this.key = key;
            this.amount = amount;
        }
    }

    private Map<K, Chunks> amounts = new LinkedHashMap<>();
    private boolean delivering;
    @Nullable
    private InFlight<K> inFlight;
    private boolean inFlightClearedKey;
    // Allocated only if a synchronous callback enqueues more products during a flush.
    private List<Entry<K>> deferred;

    // Adds fill the last chunk, receipts consume the first. Every chunk between
    // them is exactly Long.MAX_VALUE, so even overflow needs no queue or boxing.
    private static final class Chunks {
        long first;
        long fullBetween;
        long last; // Zero when only the first chunk exists.

        void add(long amount) {
            if (last == 0) {
                long merged = Math.min(amount, Long.MAX_VALUE - first);
                first += merged;
                last = amount - merged;
            } else if (amount > Long.MAX_VALUE - last) {
                fullBetween++;
                last = amount - (Long.MAX_VALUE - last);
            } else {
                last += amount;
            }
        }

        void removeFirst() {
            if (fullBetween > 0) {
                fullBetween--;
                first = Long.MAX_VALUE;
            } else {
                first = last;
                last = 0;
            }
        }

        void prepend(long amount) {
            if (first == 0) {
                first = amount;
            } else if (last == 0) {
                last = first;
                first = amount;
            } else {
                fullBetween++;
                first = amount;
            }
        }
    }

    public void add(K key, long amount) {
        if (key == null || amount <= 0) return;
        if (delivering) {
            if (deferred == null) deferred = new ArrayList<>();
            deferred.add(new Entry<>(key, amount));
            return;
        }
        amounts.computeIfAbsent(key, ignored -> new Chunks()).add(amount);
    }

    /**
     * The sink returns the quantity it actually accepted. Record each receipt
     * immediately, so a later failing sink cannot resurrect earlier deliveries.
     * Products added by a callback are visible to snapshots but wait for the next pass.
     * While a chunk is awaiting its receipt it is kept separate from snapshots and
     * removal drops; any unaccepted remainder is settled once the call returns.
     * A sink must not throw after accepting a quantity.
     */
    public void deliver(ToLongFunction<Entry<K>> sink) {
        // A downstream callback can synchronously request another flush before
        // its receipt is known. Only the outer pass may offer these quantities.
        if (delivering || amounts.isEmpty()) return;
        delivering = true;
        try {
            deliverPending(sink);
        } finally {
            delivering = false;
            inFlight = null;
            inFlightClearedKey = false;
            if (deferred != null) {
                var additions = deferred;
                deferred = null;
                for (var entry : additions) add(entry.key(), entry.amount());
            }
        }
    }

    private void deliverPending(ToLongFunction<Entry<K>> sink) {
        var batch = amounts;
        var entries = batch.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            var key = entry.getKey();
            var chunks = entry.getValue();
            while (chunks.first > 0) {
                long requested = chunks.first;
                chunks.removeFirst();
                inFlightClearedKey = chunks.first == 0;
                var flight = new InFlight<>(key, requested);
                inFlight = flight;
                long accepted;
                try {
                    accepted = sink.applyAsLong(new Entry<>(key, requested));
                    if (accepted < 0 || accepted > requested) {
                        throw new IllegalStateException("Invalid delivery receipt: " + accepted + "/" + requested);
                    }
                } catch (RuntimeException | LinkageError failure) {
                    if (!flight.retired && batch == amounts && flight.deferredSettlement == null) {
                        chunks.prepend(requested);
                        inFlightClearedKey = false;
                    }
                    throw failure;
                } finally {
                    if (inFlight == flight) inFlight = null;
                }
                long remainder = requested - accepted;
                if (flight.deferredSettlement != null) {
                    if (remainder > 0) {
                        flight.deferredSettlement.accept(key, remainder);
                    }
                    return;
                }
                // clear() during the callback replaced the queue. Never apply an old
                // receipt to new products or advance the invalidated iterator.
                if (flight.retired || batch != amounts) return;
                if (remainder > 0) {
                    chunks.prepend(remainder);
                    inFlightClearedKey = false;
                    break;
                }
            }
            if (chunks.first == 0) {
                entries.remove();
                inFlightClearedKey = false;
            }
        }
    }

    public List<Entry<K>> drainForRemoval(BiConsumer<K, Long> deferredSettlement) {
        var known = snapshot();
        if (delivering) amounts = new LinkedHashMap<>();
        else amounts.clear();
        inFlightClearedKey = false;
        deferred = null;
        if (inFlight != null && !inFlight.retired && inFlight.deferredSettlement == null) {
            inFlight.deferredSettlement = deferredSettlement;
            inFlight.retired = true;
        }
        return known;
    }

    private boolean hasStoredAmounts() {
        return amounts.size() > (inFlightClearedKey ? 1 : 0);
    }

    public List<Entry<K>> snapshot() {
        if (!hasStoredAmounts() && deferred == null) return List.of();
        var result = new ArrayList<Entry<K>>(amounts.size());
        amounts.forEach((key, chunks) -> {
            if (chunks.first <= 0) return;
            result.add(new Entry<>(key, chunks.first));
            for (long i = 0; i < chunks.fullBetween; i++) result.add(new Entry<>(key, Long.MAX_VALUE));
            if (chunks.last > 0) result.add(new Entry<>(key, chunks.last));
        });
        if (deferred != null) result.addAll(deferred);
        return List.copyOf(result);
    }

    public boolean isEmpty() {
        return !hasStoredAmounts() && deferred == null && (inFlight == null || inFlight.retired);
    }

    public void clear() {
        if (inFlight != null) inFlight.retired = true;
        if (delivering) amounts = new LinkedHashMap<>();
        else amounts.clear();
        inFlightClearedKey = false;
        deferred = null;
    }
}
