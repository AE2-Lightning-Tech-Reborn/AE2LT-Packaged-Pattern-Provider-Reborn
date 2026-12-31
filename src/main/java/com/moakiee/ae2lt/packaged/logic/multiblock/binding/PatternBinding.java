package com.moakiee.ae2lt.packaged.logic.multiblock.binding;

import java.util.List;
import java.util.Objects;

import net.minecraft.world.level.block.Block;
import org.jetbrains.annotations.Nullable;

/**
 * Cached, immutable resolution for a single pattern slot.
 *
 * <p>{@code candidates} is sorted by adapter priority and discovery order. An empty
 * list means the pattern is currently unmatchable (UNMATCHED state); the table
 * caches this negative result to avoid re-running searches on every push.
 *
 * <p>{@code computedAtTick} lets the table apply an inexpensive TTL check on top of
 * the targeted invalidation hooks (neighbor / connection / recipe-reload / target-spec change).
 */
public final class PatternBinding {
    private static final Block[] NO_BLOCKS = new Block[0];

    private final List<LaneCandidate> candidates;
    private final long computedAtTick;
    private final Block[] boundBlocks;

    public PatternBinding(List<LaneCandidate> candidates, long computedAtTick) {
        this(candidates, computedAtTick, null);
    }

    public PatternBinding(List<LaneCandidate> candidates, long computedAtTick, @Nullable List<Block> boundBlocks) {
        this.candidates = List.copyOf(candidates);
        this.computedAtTick = computedAtTick;
        if (boundBlocks == null || boundBlocks.isEmpty()) {
            this.boundBlocks = NO_BLOCKS;
        } else {
            if (boundBlocks.size() != this.candidates.size()) {
                throw new IllegalArgumentException("boundBlocks size must match candidates size");
            }
            this.boundBlocks = boundBlocks.toArray(new Block[0]);
        }
    }

    public List<LaneCandidate> candidates() {
        return candidates;
    }

    public long computedAtTick() {
        return computedAtTick;
    }

    @Nullable
    public Block boundBlock(int index) {
        return index >= 0 && index < boundBlocks.length ? boundBlocks[index] : null;
    }

    public boolean isMatched() {
        return !candidates.isEmpty();
    }

    public static PatternBinding unmatched(long tick) {
        return new PatternBinding(List.of(), tick);
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof PatternBinding other
                && computedAtTick == other.computedAtTick
                && Objects.equals(candidates, other.candidates);
    }

    @Override
    public int hashCode() {
        return Objects.hash(candidates, computedAtTick);
    }

    @Override
    public String toString() {
        return "PatternBinding[candidates=" + candidates + ", computedAtTick=" + computedAtTick + "]";
    }
}
