package com.moakiee.ae2lt.packaged.logic.multiblock.botania;

import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.logic.multiblock.CompatibilityDiagnostics;
import com.moakiee.ae2lt.packaged.logic.multiblock.ReflectionSupport;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;

/** Both distributions use mod id botania. Resolve each machine independently on first use. */
public final class BotaniaReflection {
    public static final String MOD_ID = "botania";

    private BotaniaReflection() {}

    private record Api(String root, Class<?> types, boolean revived) {
        Class<?> type(String path) throws ClassNotFoundException {
            return Class.forName(root + path);
        }

        Class<?> machine(String name) throws ClassNotFoundException {
            return type("common.block.block_entity." + name + "BlockEntity");
        }

        RecipeType<?> recipe(String... names) throws ReflectiveOperationException {
            return (RecipeType<?>) BotaniaRecipeTypeFields.staticFieldValue(types, names);
        }
    }

    private interface Lookup<T> {
        T get() throws ReflectiveOperationException;
    }

    @Nullable
    private static <T> T resolve(String operation, Lookup<T> lookup) {
        try {
            return lookup.get();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            CompatibilityDiagnostics.failure(BotaniaReflection.class, operation, e);
            return null;
        }
    }

    private static final Api API = resolve("recipeTypes", () -> {
        if (!ModList.get().isLoaded(MOD_ID)) return null;
        try {
            return new Api("vazkii.botania.", Class.forName("vazkii.botania.common.crafting.BotaniaRecipeTypes"), false);
        } catch (ClassNotFoundException missingSnapshot) {
            return new Api("velrondevs.botania.", Class.forName("velrondevs.botania.registry.BotaniaRecipeTypes"), true);
        }
    });

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private record Pool(Class<?> block, RecipeType<?> recipe, Method current, Method receive,
                        Method matching, Method effect) {}
    private static final Pool POOL = API == null ? null : resolve("manaPool", () -> {
        var block = API.machine("mana.ManaPool");
        var matching = block.getMethod(API.revived ? "getMatchingRecipeHolder" : "getMatchingRecipe",
                ItemStack.class, BlockState.class);
        if (matching.getReturnType() != RecipeHolder.class) throw new NoSuchMethodException(matching.toString());
        return new Pool(block, API.recipe("MANA_INFUSION_TYPE"), block.getMethod("getCurrentMana"),
                block.getMethod("receiveMana", int.class), matching, block.getMethod("craftingEffect", boolean.class));
    });

    private record Apothecary(Class<?> block, RecipeType<?> recipe, Method fluid, Method setFluid,
                              Object water, Object empty, Method reagent) {}
    private static final Apothecary PETAL = API == null ? null : resolve("petalApothecary", () -> {
        var block = API.machine("PetalApothecary");
        var state = API.type("api.block.PetalApothecary$State");
        return new Apothecary(block, API.recipe("PETAL_APOTHECARY_TYPE", "PETAL_TYPE"),
                block.getMethod("getFluid"), block.getMethod("setFluid", state),
                state.getField("WATER").get(null), state.getField("EMPTY").get(null),
                API.type("api.recipe.RecipeWithReagent").getMethod("getReagent"));
    });

    private record Portal(Class<?> block, RecipeType<?> recipe, Class<?> trade, Field ticks,
                          Object onX, Object onZ) {}
    private static final Portal PORTAL = API == null ? null : resolve("alfheimPortal", () -> {
        var block = API.machine("AlfheimPortal");
        var state = API.type("api.state.enums.AlfheimPortalState");
        return new Portal(block, API.recipe("ELVEN_TRADE_TYPE"), API.type("api.recipe.ElvenTradeRecipe"),
                field(block, "ticksOpen"), state.getField("ON_X").get(null), state.getField("ON_Z").get(null));
    });

    private record Plate(Class<?> block, RecipeType<?> recipe, Field mana, @Nullable Field required,
                         @Nullable Method target) {}
    private static final Plate PLATE = API == null ? null : resolve("terraPlate", () -> {
        var block = API.machine("TerrestrialAgglomerationPlate");
        return new Plate(block, API.recipe("TERRA_PLATE_TYPE"), field(block, "mana"),
                API.revived ? null : field(block, "manaToGet"), API.revived ? block.getMethod("getTargetMana") : null);
    });

    private record Altar(Class<?> block, RecipeType<?> recipe, Field current, Field mana, Field required,
                         Method inventory, Method reagent, @Nullable Method input, @Nullable Method catalysts,
                         @Nullable Method returnsRunes, @Nullable Class<?> rune,
                         @Nullable Constructor<?> containerInput) {}
    private static final Altar ALTAR = API == null ? null : resolve("runicAltar", () -> {
        var block = API.machine("RunicAltar");
        var recipe = API.type("api.recipe.RunicAltarRecipe");
        return new Altar(block, API.recipe("RUNIC_ALTAR_TYPE", "RUNE_TYPE"), field(block, "currentRecipe"),
                field(block, "mana"), field(block, "manaToGet"), block.getMethod("getItemHandler"),
                recipe.getMethod("getReagent"), API.revived ? null : block.getMethod("getRecipeInput"),
                API.revived ? null : recipe.getMethod("getCatalysts"),
                API.revived ? recipe.getMethod("returnsRunes") : null,
                API.revived ? API.type("common.item.material.RuneItem") : null,
                API.revived ? API.type("api.recipe.ContainerRecipeInput").getConstructor(Container.class) : null);
    });

    public static boolean isManaPool(@Nullable BlockEntity be) {
        return POOL != null && POOL.block.isInstance(be);
    }

    public static boolean isPetalApothecary(@Nullable BlockEntity be) {
        return PETAL != null && PETAL.block.isInstance(be);
    }

    public static boolean isAlfheimPortal(@Nullable BlockEntity be) {
        return PORTAL != null && PORTAL.block.isInstance(be);
    }

    public static boolean isRunicAltar(@Nullable BlockEntity be) {
        return ALTAR != null && ALTAR.block.isInstance(be);
    }

    public static boolean isTerraPlate(@Nullable BlockEntity be) {
        return PLATE != null && PLATE.block.isInstance(be);
    }

    @Nullable public static RecipeType<?> manaInfusionType() { return POOL == null ? null : POOL.recipe; }
    @Nullable public static RecipeType<?> elvenTradeType() { return PORTAL == null ? null : PORTAL.recipe; }
    @Nullable public static RecipeType<?> petalType() { return PETAL == null ? null : PETAL.recipe; }
    @Nullable public static RecipeType<?> runeType() { return ALTAR == null ? null : ALTAR.recipe; }
    @Nullable public static RecipeType<?> terraPlateType() { return PLATE == null ? null : PLATE.recipe; }

    public static boolean isElvenTradeRecipe(Object recipe) {
        return PORTAL != null && PORTAL.trade.isInstance(recipe);
    }

    public static int manaPoolCurrentMana(BlockEntity be) {
        var mana = resolve("manaPoolCurrentMana", () -> (int) POOL.current.invoke(be));
        return mana == null ? 0 : mana;
    }

    public static boolean manaPoolReceiveMana(BlockEntity be, int delta) {
        return Boolean.TRUE.equals(resolve("manaPoolReceiveMana", () -> {
            POOL.receive.invoke(be, delta);
            return true;
        }));
    }

    public static void manaPoolCraftingEffect(BlockEntity be) {
        resolve("manaPoolCraftingEffect", () -> POOL.effect.invoke(be, true));
    }

    @Nullable
    public static RecipeHolder<?> manaPoolMatchingRecipe(BlockEntity be, ItemStack stack, BlockState below) {
        return resolve("manaPoolMatchingRecipe", () -> (RecipeHolder<?>) POOL.matching.invoke(be, stack, below));
    }

    public static boolean apothecaryHasWater(BlockEntity be) {
        return PETAL != null && resolve("apothecaryFluid", () -> PETAL.fluid.invoke(be)) == PETAL.water;
    }

    public static boolean apothecarySetEmpty(BlockEntity be) {
        return Boolean.TRUE.equals(resolve("apothecarySetEmpty", () -> {
            PETAL.setFluid.invoke(be, PETAL.empty);
            return true;
        }));
    }

    public static boolean portalIsOpen(BlockEntity be, BlockState state) {
        return Boolean.TRUE.equals(resolve("portalIsOpen", () -> {
            if (PORTAL.ticks.getInt(be) > 0) return true;
            for (var property : state.getProperties()) {
                var value = state.getValue(property);
                if (value == PORTAL.onX || value == PORTAL.onZ) return true;
            }
            return false;
        }));
    }

    public static boolean terraIsIdle(BlockEntity be) {
        return Boolean.TRUE.equals(resolve("terraIsIdle", () -> PLATE.mana.getInt(be) == 0
                && (PLATE.target != null ? (int) PLATE.target.invoke(be) : PLATE.required.getInt(be)) == 0));
    }

    @Nullable
    public static RecipeHolder<?> altarCurrentRecipe(BlockEntity be) {
        return resolve("altarCurrentRecipe", () -> (RecipeHolder<?>) ALTAR.current.get(be));
    }

    /** Revived caches the mana target but can leave currentRecipe unset until wand interaction. */
    @Nullable
    @SuppressWarnings({"rawtypes", "unchecked"})
    static RecipeHolder<?> chargedAltarRecipe(ServerLevel level, BlockEntity be, Container inventory) {
        if (ALTAR.containerInput == null) return altarCurrentRecipe(be);
        return resolve("chargedAltarRecipe", () -> {
            var input = (RecipeInput) ALTAR.containerInput.newInstance(inventory);
            var match = level.getRecipeManager().getRecipeFor((RecipeType) ALTAR.recipe, input, level);
            return (RecipeHolder<?>) match.orElse(null);
        });
    }

    public static int altarMana(BlockEntity be) {
        var mana = resolve("altarMana", () -> ALTAR.mana.getInt(be));
        return mana == null ? -1 : mana;
    }

    public static int altarManaToGet(BlockEntity be) {
        var required = resolve("altarManaToGet", () -> ALTAR.required.getInt(be));
        return required == null ? -1 : required;
    }

    public static void altarResetState(BlockEntity be) {
        resolve("altarResetState", () -> {
            ALTAR.mana.setInt(be, 0);
            ALTAR.required.setInt(be, 0);
            ALTAR.current.set(be, null);
            return null;
        });
    }

    @Nullable
    public static Container simpleInventoryContainer(BlockEntity be) {
        return resolve("altarInventory", () -> (Container) ALTAR.inventory.invoke(be));
    }

    @Nullable
    public static Ingredient recipeReagent(Recipe<?> recipe) {
        return resolve("recipeReagent", () -> {
            var getter = recipe.getType() == runeType() ? ALTAR.reagent : PETAL.reagent;
            return (Ingredient) getter.invoke(recipe);
        });
    }

    /** Snapshot recipes store catalysts separately. Revived already includes runes in getIngredients(). */
    @SuppressWarnings("unchecked")
    @Nullable
    static List<Ingredient> extraAltarInputs(Recipe<?> recipe) {
        if (ALTAR.catalysts == null) return List.of();
        return resolve("getCatalysts", () -> (List<Ingredient>) ALTAR.catalysts.invoke(recipe));
    }

    @Nullable
    static List<Ingredient> altarReturns(Recipe<?> recipe) {
        if (ALTAR.returnsRunes == null) return extraAltarInputs(recipe);
        return resolve("returnsRunes", () -> {
            if (!(boolean) ALTAR.returnsRunes.invoke(recipe)) return List.of();
            var returns = new ArrayList<Ingredient>();
            for (var ingredient : recipe.getIngredients()) {
                var runes = Arrays.stream(ingredient.getItems())
                        .filter(stack -> ALTAR.rune.isInstance(stack.getItem())).toArray(ItemStack[]::new);
                if (runes.length > 0) returns.add(Ingredient.of(runes));
            }
            return returns;
        });
    }

    /** Mixed tags can accept both runes and consumables. Check the actual assignment before inserting. */
    static boolean matchesRuneReturns(Recipe<?> recipe, List<ItemStack> inputs, List<GenericStack> outputs) {
        if (ALTAR.returnsRunes == null) return true;
        return Boolean.TRUE.equals(resolve("matchesRuneReturns", () -> {
            if (!(boolean) ALTAR.returnsRunes.invoke(recipe)) return true;
            var remaining = new ArrayList<>(outputs);
            for (var stack : inputs) {
                if (ALTAR.rune.isInstance(stack.getItem())
                        && !remaining.remove(new GenericStack(AEItemKey.of(stack), 1))) {
                    return false;
                }
            }
            return remaining.size() == 1;
        }));
    }

    /** Read actual stacks before clearing the altar so returned runes keep their components. */
    @Nullable
    @SuppressWarnings("unchecked")
    static List<ItemStack> altarRemainders(Recipe<?> recipe, BlockEntity be, Container inventory) {
        return resolve("altarRemainders", () -> {
            if (ALTAR.returnsRunes == null) {
                var input = (RecipeInput) ALTAR.input.invoke(be);
                return ((Recipe<RecipeInput>) recipe).getRemainingItems(input);
            }
            if (!(boolean) ALTAR.returnsRunes.invoke(recipe)) return List.of();
            var returns = new ArrayList<ItemStack>();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                var stack = inventory.getItem(i);
                if (ALTAR.rune.isInstance(stack.getItem())) returns.add(stack.copy());
            }
            return returns;
        });
    }

    public static int invokeRecipeIntMethod(Object recipe, String methodName, int fallback) {
        var value = resolve(methodName, () -> ReflectionSupport.findMethodCached(recipe.getClass(), methodName)
                .orElseThrow(NoSuchMethodException::new).invoke(recipe));
        return value instanceof Integer i ? i : fallback;
    }
}
