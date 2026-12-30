package com.moakiee.ae2lt.packaged.logic;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;

import com.moakiee.ae2lt.packaged.item.AdapterIds;
import com.moakiee.ae2lt.packaged.item.MultiblockAdapterItem;
import com.moakiee.ae2lt.packaged.item.ResonantPackagedCoreItem;
import com.moakiee.ae2lt.packaged.logic.PackagedPatternProviderLogic.DispatchAccess;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs.Delivery;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantDispatch;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantLayout;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantPatternAccess;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ProviderMode;
import com.moakiee.ae2lt.packaged.recipe.CoreUpgradeRecipes;

/**
 * Installed core routing. A core with a layout owns the entire request, including a failed
 * match. Pending deliveries follow their saved route even after the core has been replaced.
 */
final class PackagedCoreDispatch {
    private final DispatchAccess access;
    private final Map<IPatternDetails, Optional<ResonantPatternAccess.Data>> patterns = new IdentityHashMap<>();

    PackagedCoreDispatch(DispatchAccess access) {
        this.access = access;
    }

    void invalidatePatterns() {
        patterns.clear();
    }

    static boolean isCorePattern(IPatternDetails pattern) {
        return PackagedCoreBootstrap.isCorePattern(pattern);
    }

    // External machines can bootstrap their own core. Internal conversions always need it installed.
    static boolean canBind(MultiblockAdapter adapter, ServerLevel level, BlockPos pos, ItemStack core,
            @Nullable IPatternDetails bootstrap) {
        var required = adapter.requiredAdapterId(level, pos);
        return required == null || MultiblockAdapterItem.stackCovers(core, required)
                || (bootstrap != null && PackagedCoreBootstrap.allows(bootstrap, required));
    }

    boolean exclusive(ItemStack core) {
        return core.getItem() instanceof ResonantPackagedCoreItem;
    }

    boolean accepts(ItemStack core, IPatternDetails details) {
        return ResonantPackagedCoreItem.layout(core) != null && resonantPattern(details) != null;
    }

    void recognize(ServerLevel level, ItemStack core, Map<GlobalPos, Component> machines) {
        var layout = ResonantPackagedCoreItem.layout(core);
        if (layout == null) return;
        for (var anchor : resonantAnchors(level, layout, level.getGameTime())) {
            machines.put(GlobalPos.of(anchor.level().dimension(), anchor.pos()),
                    anchor.level().getBlockState(anchor.pos()).getBlock().getName());
        }
    }

    boolean tryUpgrade(ServerLevel level, IPatternDetails pattern, KeyCounter[] inputs) {
        if (!isCorePattern(pattern)) return false;
        var host = access.host();
        // The live core stays installed throughout planning and prerequisite crafts.
        for (var holder : level.getRecipeManager().getAllRecipesFor(CoreUpgradeRecipes.TYPE.get())) {
            var recipe = holder.value();
            int mode = recipe.completionMode(host.getInstalledAdapterStack(), pattern, inputs);
            if (mode < 0) continue;
            var result = AEItemKey.of(recipe.result());
            if (mode == 0 && !host.getCoreOrder().awaitsInstallation(result)) continue;
            if (mode == 0) host.getAdapterInv().setItemDirect(0, ItemStack.EMPTY);
            access.enqueue(List.of(new GenericStack(result, 1)));
            return true;
        }
        return false;
    }

    boolean tryRoute(ServerLevel level, ItemStack core, IPatternDetails pattern, KeyCounter[] inputs, long tick) {
        var layout = ResonantPackagedCoreItem.layout(core);
        if (layout == null) return false;
        var data = resonantPattern(pattern);
        if (data == null) return false;
        var anchors = resonantAnchors(level, layout, tick);
        for (int i = 0; i < anchors.size(); i++) {
            int index = Math.floorMod(access.cursor + i, anchors.size());
            var anchor = anchors.get(index);
            var deliveries = ResonantDispatch.plan(layout, data, inputs, anchor, access.host().getBlockPos());
            if (deliveries == null) continue;
            try {
                if (!ResonantDispatch.canInsertAll(anchor.level(), deliveries, access.source(), access.blocking(),
                        access.patternInputs())) continue;
            } catch (RuntimeException | LinkageError failure) {
                appeng.core.AELog.warn("[ae2ltpp] Resonant target simulation failed: %s", failure);
                continue;
            }
            // Acquire the complete craft before any native insertion. A partial receipt can never refund the CPU.
            access.adopt(deliveries);
            access.cursor = (index + 1) % anchors.size();
            return true;
        }
        return false;
    }

    void collectOutputs(ServerLevel level, ItemStack core, long tick) {
        var layout = ResonantPackagedCoreItem.layout(core);
        if (layout == null) return;
        for (var anchor : resonantAnchors(level, layout, tick)) {
            try {
                ResonantDispatch.extractOutputs(layout, anchor, access.host().getBlockPos(),
                        access.outputFilter(), access.source(), stack -> access.enqueue(List.of(stack)));
            } catch (RuntimeException | LinkageError failure) {
                appeng.core.AELog.warn("[ae2ltpp] Resonant output collection stopped: %s", failure);
            }
        }
    }

    static boolean owns(Delivery delivery) {
        return delivery.adapter().equals(AdapterIds.RESONANT);
    }

    static long insert(ServerLevel level, Delivery delivery, Actionable mode, IActionSource source) {
        return mode == Actionable.MODULATE ? ResonantDispatch.insert(level, delivery, source) : 0;
    }

    private List<ResonantDispatch.Anchor> resonantAnchors(ServerLevel level, ResonantLayout layout, long tick) {
        var anchors = new ArrayList<ResonantDispatch.Anchor>();
        if (access.host().getProviderMode() == ProviderMode.NORMAL) {
            for (var face : access.host().getTargets()) {
                var anchor = new ResonantDispatch.Anchor(level, access.host().getBlockPos().relative(face), face.getOpposite());
                if (ResonantDispatch.validAnchor(layout, anchor)) anchors.add(anchor);
            }
        } else {
            for (var connection : access.connections(level, tick)) {
                var targetLevel = level.getServer().getLevel(connection.dimension());
                if (targetLevel == null) continue;
                var anchor = new ResonantDispatch.Anchor(targetLevel, connection.pos(), connection.boundFace());
                if (ResonantDispatch.validAnchor(layout, anchor)) anchors.add(anchor);
            }
        }
        return anchors;
    }

    @Nullable
    private ResonantPatternAccess.Data resonantPattern(IPatternDetails pattern) {
        return patterns.computeIfAbsent(pattern, p -> Optional.ofNullable(ResonantPatternAccess.read(p)))
                .orElse(null);
    }
}
