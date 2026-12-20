package com.moakiee.ae2lt.packaged.logic.multiblock.ec;

import com.moakiee.ae2lt.packaged.item.AdapterIds;
import com.moakiee.ae2lt.packaged.logic.multiblock.shared.CucumberInventoryAccess;
import com.moakiee.ae2lt.packaged.logic.multiblock.shared.TieredTableAdapter;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

public final class ExtendedCraftingTableAdapter extends TieredTableAdapter {
    public ExtendedCraftingTableAdapter() {
        super(
                id("table"),
                Map.of(
                        id("basic_table"), new TableSpec(AdapterIds.EC_BASIC, 3, 1),
                        id("advanced_table"), new TableSpec(AdapterIds.EC_ADVANCED, 5, 2),
                        id("elite_table"), new TableSpec(AdapterIds.EC_ELITE, 7, 3),
                        id("ultimate_table"), new TableSpec(AdapterIds.EC_ULTIMATE, 9, 4)
                ),
                AdapterIds.EC_BASIC
        );
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("extendedcrafting", path);
    }

    @Override
    protected boolean supports(BlockEntity blockEntity) {
        return ExtendedCraftingTableAccess.isSupportedTable(blockEntity);
    }

    @Override
    @Nullable
    protected IItemHandler inventory(BlockEntity blockEntity) {
        return CucumberInventoryAccess.get(blockEntity);
    }

    @Override
    @Nullable
    protected CraftingInput createInput(TableSpec table, List<ItemStack> stacks) {
        return ExtendedCraftingTableAccess.createTableInput(table.gridSize(), stacks, table.tier());
    }

    @Override
    protected int top(CraftingInput input) {
        return ExtendedCraftingTableAccess.top(input);
    }

    @Override
    protected int left(CraftingInput input) {
        return ExtendedCraftingTableAccess.left(input);
    }
}
