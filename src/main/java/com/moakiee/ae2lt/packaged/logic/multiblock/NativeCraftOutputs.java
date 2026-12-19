package com.moakiee.ae2lt.packaged.logic.multiblock;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ReturnMode;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.level.BlockDropsEvent;
import org.jetbrains.annotations.Nullable;

/** Collects the native drops of a paid craft before they can move between provider ticks. */
@EventBusSubscriber(modid = "ae2ltpp")
public final class NativeCraftOutputs {
    public enum Emitter {
        MALUM_ALTAR(1), MALUM_CRUCIBLE(1), TERRA_PLATE(0), ASTRAL_ALTAR(1), ASTRAL_INFUSER(1);

        private final int height;

        Emitter(int height) {
            this.height = height;
        }

        private boolean matches(StackWalker.StackFrame frame) {
            var name = frame.getClassName();
            var method = frame.getMethodName();
            return switch (this) {
                case MALUM_ALTAR -> name.startsWith("com.sammy.malum.")
                        && name.endsWith(".SpiritAltarBlockEntity") && method.equals("craft");
                case MALUM_CRUCIBLE -> name.startsWith("com.sammy.malum.") &&
                        (name.endsWith(".SpiritCrucibleCoreBlockEntity") && method.equals("craft")
                        || name.endsWith(".SpiritCrucibleInternals") && method.equals("spawnFocusingOutput"));
                case TERRA_PLATE -> (name.equals("vazkii.botania.common.block.block_entity.TerrestrialAgglomerationPlateBlockEntity")
                        || name.equals("velrondevs.botania.common.block.block_entity.TerrestrialAgglomerationPlateBlockEntity"))
                        && (method.equals("finishCrafting") || method.equals("serverTick"));
                case ASTRAL_ALTAR -> name.equals("hellfirepvp.astralsorcery.common.recipe.altar.AltarRecipe")
                        && method.equals("createOutput");
                case ASTRAL_INFUSER -> name.equals("hellfirepvp.astralsorcery.common.tile.TileInfuser")
                        && method.contains("doCraftingCycle");
            };
        }
    }

    private static final String CRAFT = "craft";
    private static final String RESULTS = "results";
    private static final StackWalker STACK_WALKER = StackWalker.getInstance();

    private NativeCraftOutputs() {}

    public static void begin(ServerLevel level, BlockEntity machine, AdapterPersistentScope scope,
            IPatternDetails pattern, Emitter emitter) {
        if (!(scope instanceof PackagedPatternProviderBlockEntity provider)
                || !(provider.getLevel() instanceof ServerLevel ownerLevel)
                || level.getBlockEntity(machine.getBlockPos()) != machine) return;

        var pos = machine.getBlockPos();
        var items = new ListTag();
        for (var output : pattern.getOutputs()) {
            if (output.what() instanceof AEItemKey item) items.add(StringTag.valueOf(item.getId().toString()));
        }
        if (items.isEmpty()) return;

        var craft = new CompoundTag();
        craft.putString("dimension", ownerLevel.dimension().location().toString());
        craft.putLong("pos", provider.getBlockPos().asLong());
        craft.putString("machine", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(machine.getType()).toString());
        craft.putString("emitter", emitter.name());
        craft.putBoolean("auto", provider.getReturnMode() == ReturnMode.AUTO);
        craft.put("items", items);
        var data = CaptureData.get(level);
        var state = data.lanes.get(pos.asLong());
        if (state == null) state = new CompoundTag();
        state.put(CRAFT, craft);
        data.update(pos, state);
        scope.setFlag(pos, laneFlag(level, emitter));
    }

    public static List<GenericStack> collect(ServerLevel level, BlockPos pos, AdapterPersistentScope scope,
            Emitter emitter, BooleanSupplier canScan, Supplier<List<GenericStack>> scan) {
        if (!scope.hasFlag(pos, laneFlag(level, emitter))) return scan.get();
        if (!(scope instanceof PackagedPatternProviderBlockEntity provider)
                || !(provider.getLevel() instanceof ServerLevel ownerLevel)) return List.of();

        var data = CaptureData.get(level);
        var state = data.lanes.get(pos.asLong());
        if (state == null) return List.of();

        var ownerDimension = ownerLevel.dimension().location().toString();
        long ownerPos = provider.getBlockPos().asLong();
        var receipts = state.getList(RESULTS, Tag.TAG_COMPOUND);
        var outputs = new ArrayList<GenericStack>();
        boolean changed = false;
        for (var entries = receipts.iterator(); entries.hasNext();) {
            var receipt = (CompoundTag) entries.next();
            if (!belongsTo(receipt, ownerDimension, ownerPos)) continue;

            var stack = ItemStack.parseOptional(level.registryAccess(), receipt.getCompound("stack"));
            if (!stack.isEmpty()) outputs.add(new GenericStack(AEItemKey.of(stack), stack.getCount()));
            entries.remove();
            changed = true;
        }
        if (changed && receipts.isEmpty()) state.remove(RESULTS);

        var craft = state.getCompound(CRAFT);
        boolean completed = craft.contains("completed", Tag.TAG_LONG);
        boolean droppedInWorld = craft.getBoolean("world");
        boolean captureFinished = completed && !droppedInWorld && craft.getLong("completed") < level.getGameTime();
        // Scan once after an uncaptured dispatch so the next manual craft has no pending claim.
        boolean useScan = outputs.isEmpty() && (!completed || droppedInWorld)
                && belongsTo(craft, ownerDimension, ownerPos) && canScan.getAsBoolean();
        if (captureFinished || useScan) {
            state.remove(CRAFT);
            changed = true;
        }
        if (changed) data.update(pos, state);
        return useScan ? scan.get() : List.copyOf(outputs);
    }

    private static boolean belongsTo(CompoundTag entry, String dimension, long pos) {
        return entry.getLong("pos") == pos && dimension.equals(entry.getString("dimension"));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onItemSpawn(EntityJoinLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level) || event.loadedFromDisk()
                || event.getEntity().getClass() != ItemEntity.class || event.isCanceled()) return;
        var data = CaptureData.get(level);
        if (data.lanes.isEmpty()) return;
        var entity = (ItemEntity) event.getEntity();
        var stack = entity.getItem();
        if (stack.isEmpty()) return;

        var itemPos = entity.blockPosition();
        if (capture(level, data, itemPos, 0, stack) || capture(level, data, itemPos.below(), 1, stack)) {
            event.setCanceled(true);
        }
    }

    private static boolean capture(ServerLevel level, CaptureData data, BlockPos pos, int height, ItemStack stack) {
        var state = data.lanes.get(pos.asLong());
        if (state == null || !state.contains(CRAFT, Tag.TAG_COMPOUND)) return false;
        var craft = state.getCompound(CRAFT);
        if (craft.getBoolean("world")
                || (craft.contains("completed", Tag.TAG_LONG) && craft.getLong("completed") != level.getGameTime())) {
            return false;
        }
        var itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        if (!craft.getList("items", Tag.TAG_STRING).contains(StringTag.valueOf(itemId))) return false;

        var emitter = findEmitter(craft.getString("emitter"));
        if (emitter == null || emitter.height != height || !level.isLoaded(pos)) return false;
        var machine = level.getBlockEntity(pos);
        if (machine == null || !craft.getString("machine").equals(
                BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(machine.getType()).toString())) return false;
        // Position and item checks keep the stack walk off unrelated drops. The native call
        // distinguishes a crafted result from the same item dropped by a player or another mod.
        if (!STACK_WALKER.walk(frames -> frames.anyMatch(emitter::matches))) return false;

        var dimension = ResourceLocation.tryParse(craft.getString("dimension"));
        if (dimension == null) return false;
        var ownerLevel = level.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
        if (ownerLevel == null) return false;
        var ownerPos = BlockPos.of(craft.getLong("pos"));
        // Native bonuses can emit more than one stack during the same completion call.
        craft.putLong("completed", level.getGameTime());
        if (!shouldCapture(ownerLevel, ownerPos, craft)) {
            craft.putBoolean("world", true);
            data.update(pos, state);
            return false;
        }

        var receipt = new CompoundTag();
        receipt.putString("dimension", craft.getString("dimension"));
        receipt.putLong("pos", craft.getLong("pos"));
        receipt.put("stack", stack.save(level.registryAccess()));
        var receipts = state.getList(RESULTS, Tag.TAG_COMPOUND);
        receipts.add(receipt);
        state.put(RESULTS, receipts);
        data.update(pos, state);
        return true;
    }

    private static boolean shouldCapture(ServerLevel ownerLevel, BlockPos ownerPos, CompoundTag craft) {
        if (!ownerLevel.isLoaded(ownerPos)) return craft.getBoolean("auto");
        return ownerLevel.getBlockEntity(ownerPos) instanceof PackagedPatternProviderBlockEntity provider
                && provider.getReturnMode() == ReturnMode.AUTO;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onBlockDrops(BlockDropsEvent event) {
        if (event.getBlockEntity() == null || event.isCanceled()) return;
        var level = event.getLevel();
        var pos = event.getPos();
        var data = CaptureData.get(level);
        var state = data.lanes.get(pos.asLong());
        if (state == null) return;

        var center = pos.getCenter();
        var receipts = state.getList(RESULTS, Tag.TAG_COMPOUND);
        for (int i = 0; i < receipts.size(); i++) {
            var stack = ItemStack.parseOptional(level.registryAccess(), receipts.getCompound(i).getCompound("stack"));
            if (!stack.isEmpty()) event.getDrops().add(new ItemEntity(level, center.x, center.y, center.z, stack));
        }
        data.update(pos, new CompoundTag());
    }

    private static String laneFlag(ServerLevel level, Emitter emitter) {
        return "native_output:" + emitter + ":" + level.dimension().location();
    }

    @Nullable
    private static Emitter findEmitter(String name) {
        for (var emitter : Emitter.values()) {
            if (emitter.name().equals(name)) return emitter;
        }
        return null;
    }

    private static final class CaptureData extends SavedData {
        private static final Factory<CaptureData> FACTORY = new Factory<>(
                () -> new CaptureData(new CompoundTag()), (tag, registries) -> new CaptureData(tag));
        private final Long2ObjectOpenHashMap<CompoundTag> lanes = new Long2ObjectOpenHashMap<>();

        private CaptureData(CompoundTag tag) {
            var entries = tag.getList("lanes", Tag.TAG_COMPOUND);
            for (int i = 0; i < entries.size(); i++) {
                var entry = entries.getCompound(i);
                lanes.put(entry.getLong("target"), entry.getCompound("state"));
            }
        }

        static CaptureData get(ServerLevel level) {
            return level.getDataStorage().computeIfAbsent(FACTORY, "ae2ltpp_native_craft_outputs");
        }

        void update(BlockPos pos, CompoundTag state) {
            long key = pos.asLong();
            if (state.isEmpty()) lanes.remove(key);
            else lanes.put(key, state);
            setDirty();
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            var entries = new ListTag();
            for (var lane : lanes.long2ObjectEntrySet()) {
                var entry = new CompoundTag();
                entry.putLong("target", lane.getLongKey());
                entry.put("state", lane.getValue().copy());
                entries.add(entry);
            }
            tag.put("lanes", entries);
            return tag;
        }
    }
}
