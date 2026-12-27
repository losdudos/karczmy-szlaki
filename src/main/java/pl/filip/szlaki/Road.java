package pl.filip.szlaki;

import net.minecraft.util.math.BlockPos;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Droga między dwiema wioskami: łamana wyznaczona przez RouteFinder. */
final class Road {
    static final int CHECKING = 0;
    static final int OK = 1;
    static final int REJECTED = 2;

    final BlockPos a;
    final BlockPos b;
    final Set<Long> builtChunks = new HashSet<>();
    int status = CHECKING;
    boolean innDone = false;
    BlockPos inn = null;
    /** Miejsce na drodze przy karczmie (tu staje karawana) i koniec ścieżki do drzwi. */
    BlockPos stop = null;
    BlockPos door = null;
    boolean spur = false;
    /** Trwające szukanie trasy (nie jest zapisywane). */
    RouteFinder finder = null;
    java.util.concurrent.Future<?> task = null;
    /** Druga próba z dłuższymi mostami. */
    boolean longBridges = false;
    /** Przeprawy przez wodę, liczone raz po wczytaniu (nie są zapisywane). */
    List<Bridges.Bridge> bridges = null;
    /** Mosty nad wąwozami (zapisywane razem ze światem). */
    final List<Bridges.Bridge> canyons = new java.util.ArrayList<>();

    private int[] path = new int[0];   // x0, z0, x1, z1, ...
    private double[] along = new double[0];

    Road(BlockPos a, BlockPos b) {
        this.a = a;
        this.b = b;
    }

    int[] path() {
        return path;
    }

    void setPath(int[] xz) {
        path = xz;
        along = new double[xz.length / 2];
        for (int i = 1; i < along.length; i++) {
            along[i] = along[i - 1] + Math.hypot(xz[2 * i] - xz[2 * i - 2], xz[2 * i + 1] - xz[2 * i - 1]);
        }
    }

    void setPath(List<int[]> points) {
        int[] xz = new int[points.size() * 2];
        for (int i = 0; i < points.size(); i++) {
            xz[2 * i] = points.get(i)[0];
            xz[2 * i + 1] = points.get(i)[1];
        }
        setPath(xz);
    }

    double length() {
        return along.length > 1 ? along[along.length - 1] : Math.hypot(b.getX() - a.getX(), b.getZ() - a.getZ());
    }

    private int segment(double distance) {
        int low = 1;
        int high = along.length - 1;
        while (low < high) {
            int mid = (low + high) / 2;
            if (along[mid] < distance) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    /** Punkt drogi dla t od 0 do 1. */
    double[] point(double t) {
        if (along.length < 2) {
            return new double[]{a.getX() + (b.getX() - a.getX()) * t, a.getZ() + (b.getZ() - a.getZ()) * t};
        }
        double distance = Math.max(0, Math.min(1, t)) * length();
        int i = segment(distance);
        double span = along[i] - along[i - 1];
        double f = span == 0 ? 0 : (distance - along[i - 1]) / span;
        return new double[]{
                path[2 * i - 2] + (path[2 * i] - path[2 * i - 2]) * f,
                path[2 * i - 1] + (path[2 * i + 1] - path[2 * i - 1]) * f
        };
    }

    /** Kierunek prostopadły do drogi w punkcie t (wektor jednostkowy x, z). */
    double[] normal(double t) {
        double d = 4.0 / length();
        double[] p = point(t - d);
        double[] q = point(t + d);
        double len = Math.max(0.001, Math.hypot(q[0] - p[0], q[1] - p[1]));
        return new double[]{-(q[1] - p[1]) / len, (q[0] - p[0]) / len};
    }
}
