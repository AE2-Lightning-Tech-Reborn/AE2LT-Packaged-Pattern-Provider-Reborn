package com.moakiee.ae2lt.packaged.logic.multiblock.avaritia;

import com.moakiee.ae2lt.packaged.item.AdapterIds;
import com.moakiee.ae2lt.packaged.logic.multiblock.shared.TieredTableAdapter;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

public final class AvaritiaTableAdapter extends TieredTableAdapter {
    public AvaritiaTableAdapter() {
        super(
                id("crafting_table_recipe"),
                Map.of(
                        id("sculk_crafting_table"), new TableSpec(AdapterIds.AVARITIA_SCULK_TABLE, 3, 1),
                        id("nether_crafting_table"), new TableSpec(AdapterIds.AVARITIA_NETHER_TABLE, 5, 2),
                        id("end_crafting_table"), new TableSpec(AdapterIds.AVARITIA_END_TABLE, 7, 3),
                        id("extreme_crafting_table"), new TableSpec(AdapterIds.AVARITIA_EXTREME_TABLE, 9, 4)
                ),
                AdapterIds.AVARITIA_SCULK_TABLE
        );
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("avaritia", path);
    }

    @Override
    protected boolean supports(BlockEntity blockEntity) {
        return AvaritiaTableAccess.isSupportedTable(blockEntity);
    }

    @Override
    @Nullable
    protected IItemHandler inventory(BlockEntity blockEntity) {
        return AvaritiaTableAccess.getHandler(blockEntity);
    }

    @Override
    @Nullable
    protected CraftingInput createInput(TableSpec table, List<ItemStack> stacks) {
        return AvaritiaTableAccess.createTierInput(table.gridSize(), stacks, table.tier());
    }

    @Override
    protected int top(CraftingInput input) {
        return AvaritiaTableAccess.top(input);
    }

    @Override
    protected int left(CraftingInput input) {
        return AvaritiaTableAccess.left(input);
    }

    @Override
    protected boolean acceptsTier(TableSpec table, Recipe<?> recipe) {
        int required = AvaritiaTableAccess.recipeTier(recipe);
        if (required <= 0) {
            return true;
        }
        return AvaritiaTableAccess.recipeHasRequiredTier(recipe)
                ? table.tier() == required
                : table.tier() >= required;
    }
}
