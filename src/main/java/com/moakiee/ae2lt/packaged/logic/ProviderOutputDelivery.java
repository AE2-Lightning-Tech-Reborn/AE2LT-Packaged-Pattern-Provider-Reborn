package com.moakiee.ae2lt.packaged.logic;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.GenericStack;

import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.logic.ProviderLanes.LaneEnv;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingOutputBuffer;
import com.moakiee.ae2lt.packaged.patternprovider.InsertOnlyPatternProviderReturnInventory;

/** Delivers queued products and refunds, including the last virtual machine's flush cue. */
final class ProviderOutputDelivery {
    private static final String TAG_PENDING_OUTPUTS = "ae2ltpp_pending_outputs";
    private static final String TAG_LEGACY_VIRTUAL_OUTPUTS = "ae2ltpp_virtual_outputs";

    private final PackagedPatternProviderBlockEntity host;
    private final PendingOutputBuffer pendingOutputs;
    private final InsertOnlyPatternProviderReturnInventory paidReturns;
    private final IActionSource source;
    private final Runnable changed;
    // Only the last virtual craft supplies the batch cue.
    @Nullable
    private Identifier pendingFlushSoundId;

    @Nullable
    private PendingVirtualFlushEffect pendingFlushEffect;

    ProviderOutputDelivery(
            PackagedPatternProviderBlockEntity host,
            PendingOutputBuffer pendingOutputs,
            InsertOnlyPatternProviderReturnInventory paidReturns,
            IActionSource source,
            Runnable changed
    ) {
        this.host = host;
        this.pendingOutputs = pendingOutputs;
        this.paidReturns = paidReturns;
        this.source = source;
        this.changed = changed;
    }

    void writeToNBT(CompoundTag tag, HolderLookup.Provider registries) {
        tag.put(TAG_PENDING_OUTPUTS, pendingOutputs.writeToNBT(registries));
        // A reused tag must not retain an older copy of the same output queue.
        tag.remove(TAG_LEGACY_VIRTUAL_OUTPUTS);
    }

    void readFromNBT(CompoundTag tag, HolderLookup.Provider registries) {
        String outputsTag = tag.contains(TAG_PENDING_OUTPUTS)
                ? TAG_PENDING_OUTPUTS : TAG_LEGACY_VIRTUAL_OUTPUTS;
        pendingOutputs.readFromNBT(tag.getListOrEmpty(outputsTag), registries);
        clearEffect();
    }

    void clear() {
        pendingOutputs.clear();
        clearEffect();
    }

    private void clearEffect() {
        pendingFlushEffect = null;
        pendingFlushSoundId = null;
    }

    void addDrops(List<ItemStack> drops) {
        for (var stack : pendingOutputs.snapshot()) {
            stack.what().addDrops(stack.amount(), drops, host.getLevel(), host.getBlockPos());
        }
    }

    // Single pushes retain the previous sound when their adapter supplies no cue.
    void enqueueSingle(
            List<GenericStack> products,
            VirtualCraftingAdapter adapter,
            LaneEnv env,
            Object handle,
            @Nullable Identifier soundId
    ) {
        enqueueVirtual(products, adapter, env, handle, soundId != null ? soundId : pendingFlushSoundId);
    }

    void enqueueVirtual(
            List<GenericStack> products,
            VirtualCraftingAdapter adapter,
            LaneEnv env,
            Object handle,
            @Nullable Identifier soundId
    ) {
        pendingOutputs.enqueue(products);
        pendingFlushSoundId = soundId;
        pendingFlushEffect = new PendingVirtualFlushEffect(adapter, env.level(), env.pos(), handle);
    }

    void tick(ServerLevel level, long gameTick) {
        if (pendingOutputs.tickFlush(gameTick, this::deliverOutput)) {
            host.saveChanges();
            runPendingFlushEffect(level);
        }
    }

    void deliverExtracted(List<GenericStack> outputs) {
        if (outputs.isEmpty()) {
            return;
        }
        // Take ownership of the entire extraction before attempting delivery.
        // A full return inventory or a later failed delivery cannot lose the tail.
        enqueue(outputs);
        try {
            pendingOutputs.deliver(this::deliverOutput);
            if (host.getLevel() instanceof ServerLevel level) {
                runPendingFlushEffect(level);
            }
        } finally {
            host.saveChanges();
        }
    }

    private long deliverOutput(GenericStack stack) {
        return paidReturns.insert(0, stack.what(), stack.amount(), Actionable.MODULATE);
    }

    void enqueue(List<GenericStack> outputs) {
        if (outputs.isEmpty()) {
            return;
        }
        pendingOutputs.enqueue(outputs);
        changed.run();
    }

    private void runPendingFlushEffect(ServerLevel level) {
        var effect = pendingFlushEffect;
        var soundId = pendingFlushSoundId;
        clearEffect();
        if (effect != null) {
            effect.adapter().onVirtualBatchFlush(effect.level(), effect.pos(), effect.handle(), source);
        }
        if (soundId != null) {
            var sound = BuiltInRegistries.SOUND_EVENT.getValue(soundId);
            if (sound != null) {
                level.playSound(null, host.getBlockPos(), sound, SoundSource.BLOCKS, 0.5f, 1.0f);
            }
        }
    }

    private record PendingVirtualFlushEffect(VirtualCraftingAdapter adapter,
                                             ServerLevel level,
                                             BlockPos pos,
                                             Object handle) {
    }

}
