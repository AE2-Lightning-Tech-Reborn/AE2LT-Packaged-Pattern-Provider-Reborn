package com.moakiee.ae2lt.packaged.logic.multiblock.binding;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** Provider-local polling deadlines. A target is sampled at most once per game tick. */
public final class AdaptiveReturnSchedule<K> {
    private static final int[] INTERVALS = {1, 2, 4, 8, 20};
    private static final class State {
        long lastPoll = Long.MIN_VALUE;
        long nextPoll = Long.MAX_VALUE;
        int emptyCount;
    }
    private final Map<K, State> states = new HashMap<>();
    // The map serves random target lookups. Scan its live states densely when the earliest
    // deadline changes, without revisiting empty hash buckets or allocating an iterator.
    private final ArrayList<State> active = new ArrayList<>();
    private long nextPoll = Long.MAX_VALUE;
    private boolean dirty;

    public boolean hasDue(long tick) {
        return tick >= nextPollTick();
    }

    public long nextPollTick() {
        if (dirty) recomputeDeadline();
        return nextPoll;
    }

    public boolean isDue(K key, long tick) {
        var state = states.get(key);
        return state == null || (state.lastPoll != tick && tick >= state.nextPoll);
    }

    public void record(K key, long tick, boolean extracted) {
        var state = stateFor(key);
        state.lastPoll = tick;
        if (extracted) state.emptyCount = 0;
        int interval = INTERVALS[Math.min(state.emptyCount, INTERVALS.length - 1)];
        if (!extracted) state.emptyCount = Math.min(state.emptyCount + 1, INTERVALS.length - 1);
        state.nextPoll = tick + interval;
        dirty = true;
    }

    /** New input wakes a backed-off target without polling again in the same tick. */
    public void wake(K key, long tick) {
        var state = stateFor(key);
        state.emptyCount = 0;
        state.nextPoll = Math.min(state.nextPoll, tick + 1);
        nextPoll = Math.min(nextPoll, state.nextPoll);
    }

    private State stateFor(K key) {
        var state = states.get(key);
        if (state == null) {
            state = new State();
            states.put(key, state);
            active.add(state);
        }
        return state;
    }

    public void retainAll(Collection<K> targets) {
        int before = states.size();
        try {
            states.keySet().retainAll(targets);
        } finally {
            // A caller-supplied collection may throw after some removals.
            if (states.size() != before) {
                active.clear();
                active.addAll(states.values());
                dirty = true;
            }
        }
    }

    public void clear() {
        states.clear();
        active.clear();
        dirty = false;
        nextPoll = Long.MAX_VALUE;
    }

    private void recomputeDeadline() {
        dirty = false;
        long earliest = Long.MAX_VALUE;
        for (int i = 0; i < active.size(); i++) earliest = Math.min(earliest, active.get(i).nextPoll);
        nextPoll = earliest;
    }
}
