package pl.filip.szlaki;

import net.minecraft.util.math.BlockPos;

import java.util.HashSet;
import java.util.Set;

/** Droga między dwiema wioskami: prosta, w razie wody lekko wygięta. */
final class Road {
    static final int CHECKING = 0;
    static final int OK = 1;
    static final int REJECTED = 2;

    final BlockPos a;
    final BlockPos b;
    final Set<Long> builtChunks = new HashSet<>();
    int status = CHECKING;
    /** Wygięcie środka drogi w blokach. */
    int bend = 0;
    boolean innDone = false;
    BlockPos inn = null;

    // Postęp sprawdzania trasy (nie jest zapisywany).
    int checkVariant = 0;
    int checkAt = 0;
    int waterRun = 0;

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

    double[] point(double t) {
        double[] n = normal();
        double off = bend * Math.sin(Math.PI * t);
        return new double[]{
                a.getX() + (b.getX() - a.getX()) * t + n[0] * off,
                a.getZ() + (b.getZ() - a.getZ()) * t + n[1] * off
        };
    }
}
