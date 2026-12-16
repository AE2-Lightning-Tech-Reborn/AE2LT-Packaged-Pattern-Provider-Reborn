package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import com.moakiee.ae2lt.packaged.resource.ExperienceOrbPickupStrategy;

final class ExperienceCost {
    private ExperienceCost() {}

    static long points(long points) {
        if (points < 0) throw new ArithmeticException("Negative experience");
        return Math.multiplyExact(points, ExperienceOrbPickupStrategy.MB_PER_XP);
    }

    /** Vanilla cumulative XP from 0 to the exact level fee, separately for each operation. */
    static long levels(int levels) {
        long n = levels;
        if (n < 0) throw new ArithmeticException("Negative level cost");
        if (n <= 16) return points(n * (n + 6));
        long twice = n <= 31 ? (5 * n - 81) * n + 720
                : Math.addExact(Math.multiplyExact(9 * n - 325, n), 4440);
        return points(twice / 2);
    }
}
