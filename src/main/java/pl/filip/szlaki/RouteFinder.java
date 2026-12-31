package pl.filip.szlaki;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Szuka trasy lądem (A* na siatce co STEP bloków). Woda jest dozwolona tylko jako most
 * nie dłuższy niż MAX_WATER. Pracuje porcjami, żeby nie przycinać gry. Bez klas Minecrafta.
 */
final class RouteFinder {
    static final int STEP = 8;
    static final int MAX_WATER = 64;
    private static final int MARGIN = 48;      // zapas wokół prostej (w polach siatki)
    private static final int LIMIT = 150000;

    interface Terrain {
        boolean isWater(int x, int z);

        /** Wysokość gruntu - drogi omijają strome wzniesienia. */
        int height(int x, int z);
    }

    private static final class Node {
        int i, j;
        double cost = Double.MAX_VALUE, score;
        int water;
        Node parent;
        boolean closed, wet, known;
        int height;
    }

    private static final class Entry {
        final Node node;
        final double score;

        Entry(Node node) {
            this.node = node;
            this.score = node.score;
        }
    }

    private final int ax, az, bx, bz, ti, tj;
    /** Najdłuższa dozwolona przeprawa. */
    int maxWater = MAX_WATER;
    private final Terrain terrain;
    private final Map<Long, Node> nodes = new HashMap<>();
    private final PriorityQueue<Entry> open = new PriorityQueue<>((p, q) -> Double.compare(p.score, q.score));
    private volatile int expanded = 0;
    private boolean done = false;
    private List<int[]> path = null;

    RouteFinder(int ax, int az, int bx, int bz, Terrain terrain) {
        this.ax = ax;
        this.az = az;
        this.bx = bx;
        this.bz = bz;
        this.terrain = terrain;
        this.ti = Math.round((bx - ax) / (float) STEP);
        this.tj = Math.round((bz - az) / (float) STEP);
        Node start = node(0, 0);
        start.cost = 0;
        start.score = heuristic(0, 0);
        open.add(new Entry(start));
    }

    private Node node(int i, int j) {
        return nodes.computeIfAbsent(((long) i << 32) | (j & 0xffffffffL), key -> {
            Node n = new Node();
            n.i = i;
            n.j = j;
            return n;
        });
    }

    private double heuristic(int i, int j) {
        int dx = Math.abs(ti - i);
        int dz = Math.abs(tj - j);
        return 1.4 * STEP * (Math.max(dx, dz) + 0.414 * Math.min(dx, dz));   // z zapasem: szybciej do celu
    }

    private boolean wet(Node n) {
        if (!n.known) {
            n.wet = terrain.isWater(ax + n.i * STEP, az + n.j * STEP);
            n.height = terrain.height(ax + n.i * STEP, az + n.j * STEP);
            n.known = true;
        }
        return n.wet;
    }

    /** Ile punktów siatki już sprawdzono (do podglądu w /szlaki). */
    int expanded() {
        return expanded;
    }

    boolean done() {
        return done;
    }

    /** Punkty trasy albo null, gdy nie ma przejścia. */
    List<int[]> path() {
        return path;
    }

    void work(long budgetNanos) {
        long end = System.nanoTime() + budgetNanos;
        while (!done) {
            Entry entry = open.poll();
            if (entry == null || expanded > LIMIT) {
                done = true;
                return;
            }
            Node current = entry.node;
            if (current.closed) {
                continue;
            }
            current.closed = true;
            expanded++;
            if (current.i == ti && current.j == tj) {
                path = build(current);
                done = true;
                return;
            }
            for (int di = -1; di <= 1; di++) {
                for (int dj = -1; dj <= 1; dj++) {
                    if (di != 0 || dj != 0) {
                        visit(current, current.i + di, current.j + dj, STEP * (di != 0 && dj != 0 ? 1.414 : 1.0));
                    }
                }
            }
            if (System.nanoTime() >= end) {
                return;
            }
        }
    }

    private void visit(Node from, int i, int j, double length) {
        if (i < Math.min(0, ti) - MARGIN || i > Math.max(0, ti) + MARGIN
                || j < Math.min(0, tj) - MARGIN || j > Math.max(0, tj) + MARGIN) {
            return;
        }
        Node next = node(i, j);
        if (next.closed) {
            return;
        }
        boolean wet = wet(next);
        int water = wet ? from.water + (int) Math.round(length) : 0;
        if (water > maxWater) {
            return;
        }
        wet(from);
        double slope = wet || from.wet ? 0 : Math.abs(next.height - from.height) / length;
        double factor = wet ? 5.0 : 1.0 + 30.0 * slope * slope + 0.9 * noise(ax + i * STEP, az + j * STEP);
        double cost = from.cost + length * factor;
        if (cost < next.cost) {
            next.cost = cost;
            next.water = water;
            next.parent = from;
            next.score = cost + heuristic(i, j);
            open.add(new Entry(next));
        }
    }

    private List<int[]> build(Node last) {
        List<Node> chain = new ArrayList<>();
        for (Node n = last; n != null; n = n.parent) {
            chain.add(0, n);
        }
        List<int[]> points = new ArrayList<>();
        points.add(new int[]{ax, az});
        for (int k = 1; k < chain.size() - 1; k++) {
            Node p = chain.get(k - 1), n = chain.get(k), q = chain.get(k + 1);
            double i = n.i, j = n.j;
            if (!n.wet && !p.wet && !q.wet) {   // wygładzanie zakrętów, ale nie na mostach
                i = (p.i + 2 * n.i + q.i) / 4.0;
                j = (p.j + 2 * n.j + q.j) / 4.0;
            }
            points.add(new int[]{(int) Math.round(ax + i * STEP), (int) Math.round(az + j * STEP)});
        }
        points.add(new int[]{bx, bz});
        return meander(points);
    }

    /** Gładki szum 0..1 (skala ok. 64 bloków) - dzięki niemu trasa nie idzie po linijce. */
    private static double noise(int x, int z) {
        double fx = x / 64.0, fz = z / 64.0;
        int ix = (int) Math.floor(fx), iz = (int) Math.floor(fz);
        double tx = fx - ix, tz = fz - iz;
        tx = tx * tx * (3 - 2 * tx);
        tz = tz * tz * (3 - 2 * tz);
        double a = hash(ix, iz) + (hash(ix + 1, iz) - hash(ix, iz)) * tx;
        double b = hash(ix, iz + 1) + (hash(ix + 1, iz + 1) - hash(ix, iz + 1)) * tx;
        return a + (b - a) * tz;
    }

    private static double hash(int x, int z) {
        int h = x * 374761393 + z * 668265263;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h ^ (h >>> 16)) & 1023) / 1023.0;
    }

    /** Zaokrągla zakręty i dodaje lekkie łuki (nie przy wodzie i nie przy końcach). */
    private List<int[]> meander(List<int[]> points) {
        List<double[]> line = new ArrayList<>();
        for (int k = 0; k + 1 < points.size(); k++) {
            int[] p = points.get(k), q = points.get(k + 1);
            int parts = Math.max(1, (int) Math.round(Math.hypot(q[0] - p[0], q[1] - p[1]) / 4.0));
            for (int s = 0; s < parts; s++) {
                line.add(new double[]{p[0] + (q[0] - p[0]) * s / (double) parts, p[1] + (q[1] - p[1]) * s / (double) parts});
            }
        }
        int[] last = points.get(points.size() - 1);
        line.add(new double[]{last[0], last[1]});
        int n = line.size();
        boolean[] wet = new boolean[n];
        for (int k = 0; k < n; k++) {
            for (int dx = -8; dx <= 8; dx += 8) {
                for (int dz = -8; dz <= 8; dz += 8) {
                    wet[k] |= terrain.isWater((int) line.get(k)[0] + dx, (int) line.get(k)[1] + dz);
                }
            }
        }
        // Wygładzenie (średnia z sąsiadów), powtórzone kilka razy.
        for (int round = 0; round < 6; round++) {
            for (int k = 1; k < n - 1; k++) {
                if (!wet[k]) {
                    line.get(k)[0] = (line.get(k - 1)[0] + 2 * line.get(k)[0] + line.get(k + 1)[0]) / 4;
                    line.get(k)[1] = (line.get(k - 1)[1] + 2 * line.get(k)[1] + line.get(k + 1)[1]) / 4;
                }
            }
        }
        List<int[]> result = new ArrayList<>();
        double along = 0;
        double phase = hash(ax, az) * Math.PI * 2;
        double total = (n - 1) * 4.0;
        for (int k = 0; k < n; k++) {
            double x = line.get(k)[0], z = line.get(k)[1];
            if (k > 0) {
                along += 4.0;
            }
            if (k > 0 && k < n - 1) {
                double[] p = line.get(k - 1), q = line.get(k + 1);
                double len = Math.max(0.001, Math.hypot(q[0] - p[0], q[1] - p[1]));
                double calm = 1;
                for (int m = Math.max(0, k - 8); m <= Math.min(n - 1, k + 8); m++) {
                    if (wet[m]) {
                        calm = Math.min(calm, Math.abs(m - k) / 8.0);
                    }
                }
                double taper = Math.min(1, Math.min(along, total - along) / 60.0);
                double offset = calm * taper * (6 * Math.sin(along * Math.PI * 2 / 110 + phase)
                        + 2 * Math.sin(along * Math.PI * 2 / 47 + phase * 2));
                x += -(q[1] - p[1]) / len * offset;
                z += (q[0] - p[0]) / len * offset;
            }
            result.add(new int[]{(int) Math.round(x), (int) Math.round(z)});
        }
        return result;
    }
}
