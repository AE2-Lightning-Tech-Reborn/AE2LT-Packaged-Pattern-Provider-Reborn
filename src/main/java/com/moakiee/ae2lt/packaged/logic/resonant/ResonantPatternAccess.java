package com.moakiee.ae2lt.packaged.logic.resonant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.neoforged.fml.ModList;

import appeng.api.crafting.IPatternDetails;
import appeng.api.ids.AEComponents;
import appeng.api.stacks.GenericStack;

import io.github.lounode.ae2cs.common.init.AECSDataComponents;

/** Optional AE2CS access: no upstream classes are linked when Crystal Science is absent. */
public final class ResonantPatternAccess {
    private ResonantPatternAccess() {}

    public record AbsoluteTarget(GlobalPos pos, Direction face) {}
    public record Data(List<GenericStack> inputs, List<Optional<AbsoluteTarget>> targets) {
        public Data {
            // Sparse AE2 inputs deliberately contain nulls.
            inputs = Collections.unmodifiableList(new ArrayList<>(inputs));
            targets = List.copyOf(targets);
            if (inputs.size() != targets.size() || inputs.size() > ResonantLayout.INPUTS) {
                throw new IllegalArgumentException("Invalid resonant input layout size");
            }
        }
    }

    @Nullable
    public static Data read(IPatternDetails pattern) {
        var definition = pattern.getDefinition();
        if (definition == null) {
            return null;
        }
        if (ModList.get().isLoaded("ae2cs")) {
            var resonant = CrystalScience.read(definition);
            if (resonant != null) {
                return resonant;
            }
        }
        var encoded = definition.get(AEComponents.ENCODED_PROCESSING_PATTERN);
        if (encoded == null || encoded.sparseInputs().size() > ResonantLayout.INPUTS) {
            return null;
        }
        return new Data(encoded.sparseInputs(), Collections.nCopies(encoded.sparseInputs().size(), Optional.empty()));
    }

    /** Load Crystal Science types only when its data components are registered. */
    private static final class CrystalScience {
        @Nullable
        private static Data read(appeng.api.stacks.AEItemKey definition) {
            var encoded = definition.get(AECSDataComponents.ENCODED_RESONATING_PATTERN.get());
            if (encoded == null || encoded.sparseInputs().size() > ResonantLayout.INPUTS) {
                return null;
            }
            var targets = encoded.inputTargets().stream()
                    .map(entry -> entry.map(target -> new AbsoluteTarget(target.pos(), target.face())))
                    .toList();
            return new Data(encoded.sparseInputs(), targets);
        }
    }
}
