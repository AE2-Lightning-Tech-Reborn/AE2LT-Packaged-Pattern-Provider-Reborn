package com.moakiee.ae2lt.packaged.logic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKeyType;
import appeng.api.stacks.AEKeyTypes;
import appeng.api.stacks.AEKeyTypesInternal;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.item.OverflowContents;
import com.moakiee.ae2lt.packaged.item.OverflowParcelItem;
import com.moakiee.ae2lt.packaged.registry.PPDataComponents;
import com.moakiee.ae2lt.packaged.registry.PPItems;
import com.mojang.serialization.Lifecycle;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.neoforge.registries.DeferredHolder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class RemovalDropSettlementTest {
    private static OverflowParcelItem parcelItem;
    private static DataComponentType<OverflowContents> overflowComponent;

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        try (var loading = mockStatic(LoadingModList.class);
             var modList = mockStatic(ModList.class)) {
            var list = mock(LoadingModList.class);
            loading.when(LoadingModList::get).thenReturn(list);
            when(list.getModFiles()).thenReturn(List.of());
            var mods = mock(ModList.class);
            modList.when(ModList::get).thenReturn(mods);
            Bootstrap.bootStrap();
            try {
                AEKeyTypesInternal.getRegistry();
            } catch (IllegalStateException uninitialized) {
                AEKeyTypesInternal.setRegistry(new MappedRegistry<>(AEKeyType.REGISTRY_KEY, Lifecycle.stable(), false));
                AEKeyTypes.register(AEKeyType.items());
                AEKeyTypes.register(AEKeyType.fluids());
            }
            var itemField = appeng.core.definitions.ItemDefinition.class.getDeclaredField("item");
            itemField.setAccessible(true);
            var missingDeferred = itemField.get(appeng.core.definitions.AEItems.MISSING_CONTENT);
            var missingHolder = DeferredHolder.class.getDeclaredField("holder");
            missingHolder.setAccessible(true);
            missingHolder.set(missingDeferred, Items.BARRIER.builtInRegistryHolder());

            overflowComponent = DataComponentType.<OverflowContents>builder()
                    .persistent(OverflowContents.CODEC)
                    .networkSynchronized(OverflowContents.STREAM_CODEC)
                    .build();
            parcelItem = mock(OverflowParcelItem.class);
            @SuppressWarnings("unchecked")
            Holder.Reference<Item> itemHolder = mock(Holder.Reference.class);
            when(itemHolder.value()).thenReturn(parcelItem);
            when(parcelItem.builtInRegistryHolder()).thenReturn(itemHolder);
            when(parcelItem.components()).thenReturn(DataComponentMap.EMPTY);
            when(parcelItem.asItem()).thenReturn(parcelItem);
            bindHolder(PPDataComponents.OVERFLOW_CONTENTS, overflowComponent);
            bindHolder(PPItems.OVERFLOW_PARCEL, parcelItem);
        }
    }

    private static <T> void bindHolder(DeferredHolder<?, ?> deferred, T value) throws Exception {
        var holderField = DeferredHolder.class.getDeclaredField("holder");
        holderField.setAccessible(true);
        holderField.set(deferred, Holder.direct(value));
    }

    @Test
    void smallRemovalEmitsLooseStacksWithoutParcel() {
        var drops = new ArrayList<ItemStack>();
        RemovalDropSettlement.addBoundedDrops(List.of(
                new GenericStack(AEItemKey.of(Items.DIAMOND), 71),
                new GenericStack(AEItemKey.of(Items.BUCKET), 71)), drops);
        assertEquals(71, looseCount(drops, Items.DIAMOND));
        assertEquals(71, looseCount(drops, Items.BUCKET));
        assertEquals(0, OverflowParcelItem.storedItemAmount(drops, Items.DIAMOND));
        assertEquals(7, drops.size());
    }

    @Test
    void largeRemovalConservesExact100kAcrossNonePartialAndFullNetworkAcceptance() {
        var ironKey = AEItemKey.of(Items.IRON_INGOT);
        for (long networkCap : new long[]{0L, 37_500L, 100_000L}) {
            long total = 100_000L;
            long networkAccepted = Math.min(total, networkCap);
            long remainder = total - networkAccepted;

            var drops = new ArrayList<ItemStack>();
            if (remainder > 0) {
                RemovalDropSettlement.addBoundedDrops(List.of(new GenericStack(ironKey, remainder)), drops);
            }

            long loose = looseCount(drops, Items.IRON_INGOT);
            long inParcel = OverflowParcelItem.storedItemAmount(drops, Items.IRON_INGOT);
            assertEquals(total, networkAccepted + loose + inParcel,
                    "conservation failed for networkCap=" + networkCap);
            assertTrue(drops.size() <= RemovalDropSettlement.MAX_LOOSE_STACKS + 1,
                    "drops must stay bounded, got " + drops.size());

            // Verify every parcel can be reclaimed accurately and never reclaimed twice.
            var reclaimed = new AtomicLong();
            for (var stack : drops) {
                if (stack.getItem() instanceof OverflowParcelItem) {
                    // Partial reclaim first, then complete reclaim.
                    long firstPull = OverflowParcelItem.extractInto(stack, entry -> Math.min(entry.amount(), 10_000L));
                    reclaimed.addAndGet(firstPull);
                    if (inParcel > 10_000L) {
                        assertFalse(stack.isEmpty(), "parcel must remain while holding remainder");
                        assertEquals(inParcel - 10_000L, OverflowParcelItem.storedItemAmountExact(stack, Items.IRON_INGOT).longValueExact());
                    }
                    long secondPull = OverflowParcelItem.extractInto(stack, GenericStack::amount);
                    reclaimed.addAndGet(secondPull);
                    assertTrue(stack.isEmpty(), "empty parcel must be consumed");
                    assertEquals(0L, OverflowParcelItem.extractInto(stack, GenericStack::amount),
                            "consumed parcel must never be reclaimable twice");
                }
            }
            assertEquals(inParcel, reclaimed.get());
            assertEquals(total, networkAccepted + loose + reclaimed.get());
        }
    }

    @Test
    void parcelContentsSurviveCodecRoundTripAndPreserveWideTotalsWithoutOverflow() {
        var iron = AEItemKey.of(Items.IRON_INGOT);
        var drops = new ArrayList<ItemStack>();
        RemovalDropSettlement.addBoundedDrops(List.of(
                new GenericStack(iron, Long.MAX_VALUE),
                new GenericStack(iron, Long.MAX_VALUE),
                new GenericStack(iron, 17)), drops);
        long loose = looseCount(drops, Items.IRON_INGOT);
        var parcel = drops.stream().filter(s -> s.getItem() instanceof OverflowParcelItem).findFirst().orElseThrow();
        var originalContents = OverflowParcelItem.contents(parcel);

        var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        var encoded = OverflowContents.CODEC.encodeStart(ops, originalContents).getOrThrow();
        var decoded = OverflowContents.CODEC.decode(ops, encoded).getOrThrow().getFirst();
        assertEquals(originalContents, decoded);

        var expectedTotal = BigInteger.valueOf(Long.MAX_VALUE).multiply(BigInteger.TWO)
                .add(BigInteger.valueOf(17));
        assertEquals(expectedTotal, decoded.exactAmountOf(iron).add(BigInteger.valueOf(loose)));
    }

    @Test
    void failedMidReclaimPreservesRemainingEntriesWithoutReplayingConfirmedOnes() {
        var parcel = OverflowParcelItem.create(List.of(
                new GenericStack(AEItemKey.of(Items.IRON_INGOT), 500),
                new GenericStack(AEItemKey.of(Items.GOLD_INGOT), 300),
                new GenericStack(AEItemKey.of(Items.DIAMOND), 200)));
        assertThrows(IllegalStateException.class, () -> OverflowParcelItem.extractInto(parcel, entry -> {
            if (entry.what().equals(AEItemKey.of(Items.IRON_INGOT))) return 200;
            if (entry.what().equals(AEItemKey.of(Items.GOLD_INGOT))) throw new IllegalStateException("sink failed");
            return entry.amount();
        }));
        // Iron kept its unextracted 300; unvisited diamond kept 200; gold (unknown) was not duplicated.
        assertEquals(300L, OverflowParcelItem.storedItemAmountExact(parcel, Items.IRON_INGOT).longValueExact());
        assertEquals(200L, OverflowParcelItem.storedItemAmountExact(parcel, Items.DIAMOND).longValueExact());
        assertFalse(parcel.isEmpty());
        long remainingReclaimed = OverflowParcelItem.extractInto(parcel, GenericStack::amount);
        assertEquals(500L, remainingReclaimed);
        assertTrue(parcel.isEmpty());
    }

    private static long looseCount(List<ItemStack> drops, Item item) {
        return drops.stream().filter(s -> s.is(item)).mapToLong(ItemStack::getCount).sum();
    }
}
