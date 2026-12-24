package pl.filip.szlaki;

import net.minecraft.util.math.BlockPos;

import java.util.HashSet;
import java.util.Set;

/** Droga między dwiema wioskami. Przebieg wynika tylko z końców, więc nie trzeba go zapisywać. */
final class Road {
    final BlockPos a;
    final BlockPos b;
    final Set<Long> builtChunks = new HashSet<>();
    boolean innDone = false;

    Road(BlockPos a, BlockPos b) {
        this.a = a;
        this.b = b;
    }

    double length() {
        return Math.hypot(b.getX() - a.getX(), b.getZ() - a.getZ());
    }

    /** Kierunek prostopadły do drogi (wektor jednostkowy x, z). */
    double[] normal() {
        double len = length();
        return new double[]{-(b.getZ() - a.getZ()) / len, (b.getX() - a.getX()) / len};
    }

    /** Punkt drogi dla t od 0 do 1, z łagodnymi zakrętami. */
    double[] point(double t) {
        double len = length();
        double[] n = normal();
        double wobble = Math.min(20.0, len / 12.0) * Math.sin(Math.PI * t) * Math.sin(t * len / 40.0);
        return new double[]{
                a.getX() + (b.getX() - a.getX()) * t + n[0] * wobble,
                a.getZ() + (b.getZ() - a.getZ()) * t + n[1] * wobble
        };
    }
}
