package com.moakiee.ae2lt.packaged.logic;

import java.util.List;
import java.util.function.Function;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.crafting.ICraftingPlan;
import appeng.api.networking.crafting.ICraftingRequester;
import appeng.api.networking.crafting.ICraftingSubmitResult;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.StorageHelper;
import appeng.crafting.execution.CraftingSubmitResult;

import com.google.common.collect.ImmutableSet;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingOutputBuffer;
import com.moakiee.ae2lt.packaged.recipe.CoreUpgradeRecipe;
import com.moakiee.ae2lt.packaged.recipe.CoreUpgradeRecipes;

/** One terminal job per provider. Only its final, confirmed receipt may fill the core slot. */
public final class PackagedCoreOrder implements ICraftingRequester {
    private final PackagedPatternProviderBlockEntity host;
    private ICraftingLink link;
    private AEItemKey target;
    private long remaining;
    private boolean received;
    private long surplus;

    public PackagedCoreOrder(PackagedPatternProviderBlockEntity host) {
        this.host = host;
    }

    public boolean canAcceptTerminalOrder() {
        return target == null && host.getMainNode().isActive();
    }

    public ICraftingSubmitResult submitFromTerminal(
            ICraftingPlan plan,
            Function<ICraftingRequester, ICraftingSubmitResult> submit
    ) {
        if (!canAcceptTerminalOrder()) {
            return CraftingSubmitResult.CPU_BUSY;
        }
        target = (AEItemKey) plan.finalOutput().what();
        remaining = plan.finalOutput().amount();
        received = false;
        try {
            var result = submit.apply(this);
            if (result.successful()) {
                link = result.link();
            }
            return result;
        } finally {
            if (link == null) {
                target = null;
                remaining = 0;
            }
            host.saveChanges();
        }
    }

    boolean acceptUpgrade(
            ServerLevel level,
            IPatternDetails pattern,
            KeyCounter[] inputs,
            PendingOutputBuffer pendingOutputs
    ) {
        for (var holder : level.recipeAccess().recipeMap().byType(CoreUpgradeRecipes.TYPE.get())) {
            var recipe = holder.value();
            var mode = recipe.completionMode(host.getInstalledAdapterStack(), pattern, inputs);
            if (mode == null) {
                continue;
            }
            var output = AEItemKey.of(recipe.result().create());
            if (mode == CoreUpgradeRecipe.Mode.INSTALLED) {
                if (!awaitsInstallation(output)) {
                    continue;
                }
                host.getAdapterInv().setItemDirect(0, ItemStack.EMPTY);
            }
            pendingOutputs.enqueue(List.of(new GenericStack(output, 1)));
            return true;
        }
        return false;
    }

    private boolean awaitsInstallation(AEItemKey output) {
        return link != null && !link.isCanceled() && !link.isDone() && !received && output.equals(target);
    }

    @Override
    public IGridNode getActionableNode() {
        return host.getActionableNode();
    }

    @Override
    public ImmutableSet<ICraftingLink> getRequestedJobs() {
        return link == null ? ImmutableSet.of() : ImmutableSet.of(link);
    }

    @Override
    public long insertCraftedItems(ICraftingLink incoming, AEKey what, long amount, Actionable mode) {
        if (link == null || incoming == null || !link.getCraftingID().equals(incoming.getCraftingID())
                || target == null || !target.equals(what) || amount <= 0 || remaining <= 0) {
            return 0;
        }
        long accepted = Math.min(amount, remaining);
        if (mode == Actionable.MODULATE) {
            boolean install = !received && host.getInstalledAdapterStack().isEmpty();
            received = true;
            remaining -= accepted;
            surplus += install ? accepted - 1 : accepted;
            try {
                if (install) {
                    host.getAdapterInv().setItemDirect(0, target.toStack(1));
                }
                host.saveChanges();
            } catch (RuntimeException | LinkageError failure) {
                // The slot write may already have taken effect. Preserve the receipt on notification failure.
                appeng.core.AELog.warn("[ae2ltpp] Core delivery notification failed: %s", failure);
            }
        }
        return accepted;
    }

    @Override
    public void jobStateChange(ICraftingLink changed) {
        // Completion can be reentrant. Wait until the receipt has returned before releasing the job.
        if (link != null && link.getCraftingID().equals(changed.getCraftingID())) {
            host.saveChanges();
        }
    }

    public void tick() {
        if (target == null || (link != null && !link.isCanceled() && !link.isDone())) {
            return;
        }
        link = null;
        if (surplus > 0) {
            // Do not call ME storage recursively from the requester callback.
            var logic = (PackagedPatternProviderLogic) host.getLogic();
            logic.returnSurplus(target, surplus);
            surplus = 0;
        }
        target = null;
        remaining = 0;
        host.saveChanges();
    }

    public void addDrops(List<ItemStack> drops) {
        if (link != null) {
            link.cancel();
            link = null;
        }
        if (target != null && surplus > 0) {
            target.addDrops(surplus, drops, host.getLevel(), host.getBlockPos());
        }
        target = null;
        surplus = 0;
        remaining = 0;
    }

    public void save(ValueOutput output) {
        if (target == null) {
            return;
        }
        var data = output.child("ae2ltpp_core_order");
        target.toTag(data.child("target"));
        if (link != null) {
            link.writeToNBT(data.child("link"));
        }
        data.putLong("remaining", remaining);
        data.putLong("delivered_amount", surplus);
        data.putBoolean("received", received);
    }

    public void load(ValueInput input) {
        var data = input.childOrEmpty("ae2ltpp_core_order");
        target = data.child("target").map(AEItemKey::fromTag).orElse(null);
        link = target == null ? null
                : data.child("link").map(tag -> StorageHelper.loadCraftingLink(tag, this)).orElse(null);
        received = data.getBooleanOr("received", false);
        remaining = Math.max(0, data.getLongOr("remaining", received ? 0 : 1));
        surplus = target == null ? 0 : Math.max(0, data.getLongOr("delivered_amount", 0));
    }
}
