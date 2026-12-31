package com.moakiee.ae2lt.packaged.logic;

import java.util.List;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;

import com.moakiee.ae2lt.packaged.logic.PackagedPatternProviderLogic.DispatchAccess;
import com.moakiee.ae2lt.packaged.logic.ProviderLanes.LaneEnv;
import com.moakiee.ae2lt.packaged.logic.multiblock.LinearVirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.UnboundedVirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BatchCopies;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCandidate;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneKey;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneRateLimiter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBinding;
import com.moakiee.ae2lt.packaged.patternprovider.PatternProviderPowerCost;

/** Provider-local admission, linear scaling and arrival cues for virtual machines. */
final class VirtualLaneDispatch {
    private final DispatchAccess access;
    private final LaneRateLimiter limiter = new LaneRateLimiter(64);

    /**
     * Sound id captured from the most recent virtual push, replayed by
     * {@link #playFlushSound} when the batch surfaces. Last-write-wins across
     * heterogeneous adapter mixes (rare in practice — providers usually only
     * border one machine kind), and cleared on each flush so an idle window
     * never spuriously replays a stale cue.
     */
    @Nullable
    private ResourceLocation pendingFlushSoundId;

    @Nullable
    private PendingVirtualFlushEffect pendingFlushEffect;

    VirtualLaneDispatch(DispatchAccess access) {
        this.access = access;
    }

    void clear() {
        limiter.clear();
        pendingFlushEffect = null;
        pendingFlushSoundId = null;
    }

    void retainAll(Set<LaneKey> active) {
        limiter.retainAll(active);
    }

    // Ordinary virtual patterns still accept one craft, but cannot scale a template.
    long capacity(ServerLevel level, LaneCandidate candidate, long tick) {
        if (access.resolve(level, candidate) == null) return 0;
        if (!(candidate.adapter() instanceof LinearVirtualCraftingAdapter)) return -1;
        return candidate.adapter() instanceof UnboundedVirtualCraftingAdapter
                ? Long.MAX_VALUE : limiter.remaining(candidate.lane(), tick);
    }

    long acceptBatch(LaneCandidate candidate, LaneEnv env, IPatternDetails pattern,
            KeyCounter[] oneCopyTemplate, long remaining, long tick, IGrid grid, double oneCopyCost) {
        if (!(candidate.adapter() instanceof LinearVirtualCraftingAdapter adapter)) return 0;
        boolean unbounded = adapter instanceof UnboundedVirtualCraftingAdapter;
        long maximum = unbounded ? remaining
                : Math.min(remaining, limiter.remaining(candidate.lane(), tick));
        if (maximum <= 0 || !PatternProviderPowerCost.canAfford(grid, oneCopyCost)) return 0;
        // Only adapters explicitly promising pure, linear evaluation enter this path.
        var result = adapter.planVirtualWithBinding(env.level(), env.pos(), pattern,
                BatchCopies.copy(oneCopyTemplate), candidate.handle(), access.source());
        if (result == null || result.outputs().isEmpty()) return 0;
        maximum = Math.min(maximum, BatchCopies.maxScalableCopies(result.outputs()));
        long copies = affordableVirtualCopies(grid, oneCopyCost, maximum);
        if (copies <= 0) return 0;
        List<GenericStack> outputs;
        try { outputs = BatchCopies.scale(result.outputs(), copies); }
        catch (ArithmeticException | IllegalArgumentException overflow) { return 0; }
        var soundId = soundId(adapter);
        if (!unbounded && !limiter.tryAcquire(candidate.lane(), tick, (int) copies)) return 0;
        // No adapter code after enqueue: the caller must receive this exact acceptance count.
        access.buffer(outputs);
        pendingFlushSoundId = soundId;
        pendingFlushEffect = new PendingVirtualFlushEffect(adapter, env.level(), env.pos(), candidate.handle());
        return copies;
    }

    static long affordableVirtualCopies(IGrid grid, double oneCopyCost, long maximum) {
        if (maximum <= 0) return 0;
        // Reuse the single energy simulation used by physical lanes. Keep the full-width
        // search for unbounded adapters whose copy count does not fit in the int API.
        if (maximum <= Integer.MAX_VALUE) {
            return PatternProviderPowerCost.affordableCopies(grid, oneCopyCost, (int) maximum);
        }
        return BatchCopies.fittingLong(maximum, n -> PatternProviderPowerCost.canAfford(grid, oneCopyCost * n));
    }

    /**
     * Tries to admit a single virtual craft into the batch accumulator.
     * One push acquires at most one lane: AE views the push as a single
     * completed craft, regardless of how many candidates exist.
     */
    boolean trySingle(ServerLevel level, IPatternDetails pattern, KeyCounter[] inputs,
            PatternBinding binding, long gameTick) {
        for (var candidate : binding.candidates()) {
            if (candidate.mode() != BindingMode.VIRTUAL) {
                continue;
            }
            boolean unbounded = candidate.adapter() instanceof UnboundedVirtualCraftingAdapter;
            if (!unbounded && !limiter.hasCapacity(candidate.lane(), gameTick)) {
                continue;
            }

            var env = access.resolve(level, candidate);
            if (env == null) {
                continue;
            }

            if (!(candidate.adapter() instanceof VirtualCraftingAdapter virtualAdapter)) {
                continue;
            }

            var result = virtualAdapter.planVirtualWithBinding(
                    env.level(), env.pos(), pattern, inputs, candidate.handle(), access.source());
            if (result == null || result.outputs().isEmpty()) {
                continue;
            }

            if (!unbounded && !limiter.tryAcquire(candidate.lane(), gameTick)) {
                continue;
            }
            if (!result.commit().apply(stack -> access.enqueue(List.of(stack)))) continue;
            access.enqueue(result.outputs());
            var sound = soundId(virtualAdapter);
            if (sound != null) pendingFlushSoundId = sound;
            pendingFlushEffect = new PendingVirtualFlushEffect(
                    virtualAdapter, env.level(), env.pos(), candidate.handle());
            return true;
        }
        return false;
    }

    @Nullable
    private static ResourceLocation soundId(VirtualCraftingAdapter adapter) {
        try {
            return adapter.flushSoundId();
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Virtual craft has no arrival sound: %s", failure);
            return null;
        }
    }

    void onReceipt() {
        // Consume both cues up front. Feedback must not replay or fail an already delivered craft.
        var effect = pendingFlushEffect;
        var sound = pendingFlushSoundId;
        pendingFlushEffect = null;
        pendingFlushSoundId = null;
        try {
            if (effect != null) effect.adapter().onVirtualBatchFlush(
                    effect.level(), effect.pos(), effect.handle(), access.source());
            if (sound != null && access.host().getLevel() instanceof ServerLevel level) playFlushSound(level, sound);
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Virtual craft delivered without arrival effect: %s", failure);
        }
    }

    private void playFlushSound(ServerLevel level, ResourceLocation id) {
        var sound = BuiltInRegistries.SOUND_EVENT.get(id);
        if (sound != null) level.playSound(null, access.host().getBlockPos(), sound, SoundSource.BLOCKS, 0.5f, 1.0f);
    }

    private record PendingVirtualFlushEffect(VirtualCraftingAdapter adapter,
                                             ServerLevel level,
                                             BlockPos pos,
                                             Object handle) {
    }
}
