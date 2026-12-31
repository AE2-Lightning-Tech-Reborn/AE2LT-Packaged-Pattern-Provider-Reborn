package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ExperienceCostTest {
    @Test
    void vanillaLevelCurveAndPerOperationPayment() {
        long accumulated = 0;
        for (int level = 0; level < 1000; level++) {
            assertEquals(accumulated * 20, ExperienceCost.levels(level));
            accumulated += level >= 30 ? 112 + (level - 30) * 9
                    : level >= 15 ? 37 + (level - 15) * 5 : 7 + level * 2;
        }
        assertEquals(100, ExperienceCost.points(5));
        assertEquals(2200, 2 * ExperienceCost.levels(5));
        assertThrows(ArithmeticException.class, () -> ExperienceCost.levels(Integer.MAX_VALUE));
        assertThrows(ArithmeticException.class, () -> ExperienceCost.points(-1));
        assertThrows(ArithmeticException.class, () -> ExperienceCost.points(Long.MAX_VALUE));
    }
}
