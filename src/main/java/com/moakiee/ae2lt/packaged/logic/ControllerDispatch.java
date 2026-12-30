package com.moakiee.ae2lt.packaged.logic;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

import appeng.api.crafting.IPatternDetails;

import com.moakiee.ae2lt.packaged.logic.PackagedPatternProviderLogic.DispatchAccess;
import com.moakiee.ae2lt.packaged.logic.PackagedPatternProviderLogic.LaneEnv;
import com.moakiee.ae2lt.packaged.logic.multiblock.ControllerRouting;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.AdaptiveReturnSchedule;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.TickFailureSet;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ReturnMode;

/**
 * Per-provider scheduling for grouped ports. A failed request suppresses only this pattern
 * in the same machine mode for the rest of the tick. Returns are polled once per controller.
 */
final class ControllerDispatch {
    record Target(ResourceLocation dimension, BlockPos controller) {}
    record Request(Target target, IPatternDetails pattern, Object mode, long generation) {}

    private final TickFailureSet<Request> failures = new TickFailureSet<>();
    private final AdaptiveReturnSchedule<Target> returns = new AdaptiveReturnSchedule<>();
    private final Map<Target, ControllerRouting> targets = new HashMap<>();
    private final DispatchAccess access;
    private long generation;
    private long targetChanges;

    ControllerDispatch(DispatchAccess access) {
        this.access = access;
    }

    private static Target target(ControllerRouting adapter, ServerLevel level, BlockPos port) {
        return new Target(level.dimension().location(), adapter.controllerPosition(level, port).immutable());
    }

    // Snapshot the controller and mode once, before the adapter can change either during a push.
    Request request(ControllerRouting adapter, LaneEnv env, IPatternDetails pattern) {
        return new Request(target(adapter, env.level(), env.pos()), pattern,
                adapter.dispatchMode(env.level(), env.pos()), generation);
    }

    boolean ready(Request request, long tick) {
        return failures.isReady(request, tick);
    }

    void failed(Request request, long tick) {
        if (generation == request.generation()) failures.recordFailure(request, tick);
    }

    boolean blocked(ControllerRouting adapter, LaneEnv env) {
        return access.blocking() && adapter.containsPatternInput(env.level(), env.pos(), access.patternInputs());
    }

    void wake(ControllerRouting adapter, Request request, long tick) {
        if (generation != request.generation() || access.host().getReturnMode() != ReturnMode.AUTO) return;
        remember(request.target(), adapter);
        returns.wake(request.target(), tick);
        // recordSuccessfulPush alerts the grid after the receipt is accounted for.
    }

    private void remember(Target target, ControllerRouting adapter) {
        if (targets.put(target, adapter) != adapter) targetChanges++;
    }

    long generation() {
        return generation;
    }

    long nextPollTick() {
        return returns.nextPollTick();
    }

    void reset() {
        generation++;
        failures.clear();
        clearReturns();
    }

    void clearReturns() {
        returns.clear();
        targets.clear();
        targetChanges++;
    }

    void retainAll(Set<Target> seen) {
        returns.retainAll(seen);
        if (targets.keySet().retainAll(seen)) targetChanges++;
    }

    void discover(ControllerRouting adapter, ServerLevel level, BlockPos port, AllowedOutputFilter filter,
            long tick, Set<Target> seen) {
        var target = target(adapter, level, port);
        remember(target, adapter);
        if (seen.add(target) && returns.isDue(target, tick)) collect(adapter, level, target, filter, tick);
    }

    void pollDue(ServerLevel providerLevel, AllowedOutputFilter filter, long tick) {
        // Fast polls reuse the last discovery, without another wireless scan.
        long before = targetChanges;
        for (var entry : targets.entrySet()) {
            var target = entry.getKey();
            if (!returns.isDue(target, tick)) continue;
            var dimension = ResourceKey.create(Registries.DIMENSION, target.dimension());
            var level = providerLevel.getServer().getLevel(dimension);
            if (level == null || !level.isLoaded(target.controller())) {
                returns.record(target, tick, false);
                continue;
            }
            collect(entry.getValue(), level, target, filter, tick);
            // A synchronous neighbor change or a push can rebuild the target map.
            // Stop before advancing its invalidated iterator. Other deadlines stay due.
            if (targetChanges != before) return;
        }
    }

    private void collect(ControllerRouting adapter, ServerLevel level, Target target,
            AllowedOutputFilter filter, long tick) {
        long before = generation;
        var outputs = adapter.extractOutputs(level, target.controller(), filter, access.source(), access.scope());
        // Always retain extracted outputs, but never restore a schedule reset inside the callback.
        if (generation == before && targets.get(target) == adapter) returns.record(target, tick, !outputs.isEmpty());
        if (!outputs.isEmpty()) access.collect(outputs);
    }
}
