package com.moakiee.ae2lt.packaged.logic.multiblock.binding;

import org.junit.jupiter.api.Test;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

class ContinuousSchedulingTest {
    @Test void continuousInputCannotPostponeTheFirstPoll() {
        var schedule = new AdaptiveReturnSchedule<String>();
        schedule.wake("machine", 100);
        schedule.wake("machine", 101);
        assertTrue(schedule.hasDue(101));
        assertTrue(schedule.isDue("machine", 101));
    }

    @Test void failureOnlySuppressesTheSameRequestInTheSameTick() {
        var failures = new TickFailureSet<String>();
        assertTrue(failures.isReady("machine/recipe/mode", 50));
        failures.recordFailure("machine/recipe/mode", 50);
        assertFalse(failures.isReady("machine/recipe/mode", 50));
        assertTrue(failures.isReady("machine/other-recipe/mode", 50));
        assertTrue(failures.isReady("machine/recipe/other-mode", 50));
        assertTrue(failures.isReady("machine/recipe/mode", 51));
        assertTrue(failures.isReady("machine/recipe/mode", 51));
        failures.recordFailure("machine/recipe/mode", 51);
        assertTrue(failures.isReady("machine/recipe/mode", 4), "world time rollback clears transient failures");
    }

    @Test void emptyPollingBacksOffButNewInputWakesWithinOneTick() {
        var schedule = new AdaptiveReturnSchedule<String>();
        long tick = 100;
        for (int interval : new int[] {1, 2, 4, 8, 20, 20}) {
            assertTrue(schedule.isDue("machine", tick));
            schedule.record("machine", tick, false);
            assertFalse(schedule.isDue("machine", tick));
            assertFalse(schedule.hasDue(tick + interval - 1));
            tick += interval;
            assertTrue(schedule.hasDue(tick));
        }
        schedule.record("machine", tick, false);
        schedule.wake("machine", tick);
        assertFalse(schedule.isDue("machine", tick));
        assertTrue(schedule.hasDue(tick + 1));
        schedule.record("machine", tick + 1, true);
        assertTrue(schedule.hasDue(tick + 2));
    }

    @Test void targetsHaveIndependentDeadlinesAndRemovedTargetsStopWaking() {
        var schedule = new AdaptiveReturnSchedule<String>();
        schedule.record("a", 100, true);
        schedule.record("b", 101, true);
        assertTrue(schedule.hasDue(101));
        schedule.retainAll(List.of("b"));
        assertFalse(schedule.hasDue(101));
        assertTrue(schedule.hasDue(102));
        schedule.clear();
        assertFalse(schedule.hasDue(1000));
        schedule.wake("new", 1000);
        assertFalse(schedule.hasDue(1000));
        assertTrue(schedule.hasDue(1001));
    }

    @Test void interruptedPruningCannotLeaveAnUnreachableDeadline() {
        var schedule = new AdaptiveReturnSchedule<Integer>();
        schedule.record(0, 10, true);
        schedule.record(1, 10, true);
        var targets = new java.util.ArrayList<Integer>() {
            boolean first = true;
            @Override public boolean contains(Object key) {
                if (!first) throw new IllegalStateException("target list disappeared");
                first = false;
                return false;
            }
        };
        assertThrows(IllegalStateException.class, () -> schedule.retainAll(targets));
        schedule.record(0, 100, true);
        schedule.record(1, 100, true);
        assertEquals(101, schedule.nextPollTick());
    }

    @Test void mixedDeadlinesMatchAFullScanAfterPruningAndClockChanges() {
        record Expected(long last, long next, int emptyCount) {}
        int[] intervals = {1, 2, 4, 8, 20};
        var expected = new HashMap<Integer, Expected>();
        var schedule = new AdaptiveReturnSchedule<Integer>();
        var random = new Random(0x4d454b);
        long now = 100;
        for (int step = 0; step < 15000; ++step) {
            if (step % 2303 == 0) {
                schedule.clear();
                expected.clear();
            } else if (step % 307 == 0) {
                var live = new HashSet<>(expected.keySet());
                live.removeIf(key -> random.nextBoolean());
                schedule.retainAll(live);
                expected.keySet().retainAll(live);
            }
            if (step % 701 == 0) now -= 50;
            if (step % 4 == 0) now += random.nextInt(4);
            int key = random.nextInt(256);
            var state = expected.getOrDefault(key, new Expected(Long.MIN_VALUE, Long.MAX_VALUE, 0));
            switch (random.nextInt(4)) {
                case 0 -> {
                    schedule.wake(key, now);
                    expected.put(key, new Expected(state.last(), Math.min(state.next(), now + 1), 0));
                }
                case 1, 2 -> {
                    boolean success = random.nextBoolean();
                    schedule.record(key, now, success);
                    int count = success ? 0 : state.emptyCount();
                    expected.put(key, new Expected(now, now + intervals[count], success ? 0 : Math.min(count + 1, 4)));
                }
                default -> assertEquals(!expected.containsKey(key) || state.last() != now && now >= state.next(),
                        schedule.isDue(key, now));
            }
            if (step % 5 == 0) {
                long next = Long.MAX_VALUE;
                for (var value : expected.values()) next = Math.min(next, value.next());
                assertEquals(next, schedule.nextPollTick(), "step " + step);
                assertEquals(now >= next, schedule.hasDue(now));
            }
        }
    }

    @Test void aBusyMachineIsPolledOncePerTickEvenWhenRepeatedlyWoken() {
        var schedule = new AdaptiveReturnSchedule<String>();
        for (long tick = 1; tick <= 200; tick++) {
            assertTrue(schedule.isDue("controller", tick));
            schedule.record("controller", tick, true);
            for (int i = 0; i < 64; i++) {
                schedule.wake("controller", tick);
                assertFalse(schedule.isDue("controller", tick));
            }
        }
    }
}
