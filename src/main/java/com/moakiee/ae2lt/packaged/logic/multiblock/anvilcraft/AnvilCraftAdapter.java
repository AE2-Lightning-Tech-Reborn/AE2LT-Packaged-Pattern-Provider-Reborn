package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import java.util.*;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.*;
import com.moakiee.ae2lt.packaged.item.AdapterIds;
import com.moakiee.ae2lt.packaged.item.MultiblockAdapterItem;
import com.moakiee.ae2lt.packaged.logic.multiblock.*;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.*;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

public enum AnvilCraftAdapter implements VirtualCraftingAdapter {
    WORKSTATION(AdapterIds.ANVILCRAFT_WORKSTATION),
    HAMMER(AdapterIds.ANVILCRAFT_HAMMER),
    GIANT(AdapterIds.ANVILCRAFT_GIANT);

    private final ResourceLocation id;

    AnvilCraftAdapter(ResourceLocation id) { this.id = id; }

    public static void register() {
        for (var adapter : values()) {
            MultiblockAdapterRegistry.register(AdapterRegistration.of(adapter.id, adapter.priority(), () -> true, adapter));
        }
    }

    @Override public int priority() { return 115; }
    @Override public ResourceLocation requiredAdapterId(ServerLevel level, BlockPos pos) { return id; }

    @Override
    public MultiblockAdapter forCore(ServerLevel level, BlockPos pos, ItemStack core) {
        for (var adapter : values()) {
            if (MultiblockAdapterItem.stackCovers(core, adapter.id)
                    && adapter.recognizesMain(level, pos, level.getBlockEntity(pos))) return adapter;
        }
        return this;
    }

    static String block(ServerLevel level, BlockPos pos) {
        var key = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock());
        return key.getNamespace().equals("anvilcraft") ? key.getPath() : key.toString();
    }

    @Override
    public boolean recognizesMain(ServerLevel level, BlockPos pos, BlockEntity be) {
        String name = block(level, pos);
        return switch (this) {
            case WORKSTATION -> Workstations.recognizes(name);
            case HAMMER -> Hammer.recognizes(level, pos, name);
            case GIANT -> switch (name) {
                case "space_overcompressor", "spacetime_supercomputer" -> be != null;
                case "large_cauldron" -> Cauldrons.resolve(level, pos, name) != null;
                default -> false;
            };
        };
    }

    @Override
    public BindingResult bind(ServerLevel level, BlockPos pos, IPatternDetails pattern) {
        if (!recognizesMain(level, pos, level.getBlockEntity(pos))) return null;
        var order = Order.read(pattern);
        if (order == null) return null;
        return match(level, pos, order, null) == null ? null : new BindingResult(order, BindingMode.VIRTUAL);
    }

    @Override
    public VirtualCraftingResult planVirtualWithBinding(ServerLevel level, BlockPos pos, IPatternDetails pattern,
            KeyCounter[] inputs, Object handle, IActionSource source) {
        if (!(handle instanceof Order order) || !order.accepts(inputs)
                || !recognizesMain(level, pos, level.getBlockEntity(pos))) return null;
        return match(level, pos, order, source);
    }

    private VirtualCraftingResult match(ServerLevel level, BlockPos pos, Order order, IActionSource source) {
        try {
            String name = block(level, pos);
            return switch (this) {
                case WORKSTATION -> Workstations.match(level, name, order, source);
                case GIANT -> name.equals("large_cauldron") ? Hammer.match(level, pos, name, order, source)
                        : Structures.match(level, name, order);
                case HAMMER -> Hammer.match(level, pos, name, order, source);
            };
        } catch (ArithmeticException invalidAmount) {
            return null;
        } catch (RuntimeException | LinkageError failure) {
            CompatibilityDiagnostics.failure(getClass(), name(), failure);
            return null;
        }
    }

    @Override public boolean canDispatch(ServerLevel level, BlockPos pos, Object handle) { return true; }
    @Override public DispatchPlan planWithBinding(ServerLevel level, BlockPos pos, IPatternDetails pattern,
            KeyCounter[] inputs, Object handle, IActionSource source) { return null; }
    @Override public List<GenericStack> extractOutputs(ServerLevel level, BlockPos pos, AllowedOutputFilter filter,
            IActionSource source) { return List.of(); }
}
