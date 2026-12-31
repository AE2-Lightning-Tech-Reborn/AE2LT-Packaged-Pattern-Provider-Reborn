package com.moakiee.ae2lt.packaged.logic.multiblock;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * Optional O(1) structural compatibility check for adapters whose cached binding handle
 * depends on live block/tier/machine identity even when {@link MultiblockAdapter#recognizesMain}
 * still returns {@code true} after an in-place replacement.
 *
 * <p>Implementations must inspect only structural/spec identity (never transient busy,
 * full-inventory, cooldown, or energy state) so ordinary rejections never trigger rebinding.
 */
public interface BindingSpecAware {
    boolean matchesBindingSpec(ServerLevel level, BlockPos mainPos,
                               @Nullable BlockEntity be, Object handle);
}
