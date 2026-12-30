package com.moakiee.ae2lt.packaged.logic.multiblock;

import java.util.Set;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import appeng.api.stacks.AEKey;

/**
 * Optional dispatch policy for machines whose ports share a controller.
 * Failed requests are scoped to the current mode and tick. Output polling is
 * adaptive and deduplicated at the controller. With an InputBatchCraftingAdapter
 * even a single craft uses the persistent port receipts.
 */
public interface ControllerRouting extends MultiblockAdapter {
    BlockPos controllerPosition(ServerLevel level, BlockPos port);

    @Nullable Object dispatchMode(ServerLevel level, BlockPos port);

    boolean containsPatternInput(ServerLevel level, BlockPos port, Set<AEKey> inputs);
}
