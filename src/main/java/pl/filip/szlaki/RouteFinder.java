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
    }

    private static final class Node {
        int i, j;
        double cost = Double.MAX_VALUE, score;
        int water;
        Node parent;
        boolean closed, wet, known;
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
    private final Terrain terrain;
    private final Map<Long, Node> nodes = new HashMap<>();
    private final PriorityQueue<Entry> open = new PriorityQueue<>((p, q) -> Double.compare(p.score, q.score));
    private int expanded = 0;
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
        return STEP * (Math.max(dx, dz) + 0.414 * Math.min(dx, dz));
    }

    private boolean wet(Node n) {
        if (!n.known) {
            n.wet = terrain.isWater(ax + n.i * STEP, az + n.j * STEP);
            n.known = true;
        }
        return n.wet;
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
        if (water > MAX_WATER) {
            return;
        }
        double cost = from.cost + length * (wet ? 5.0 : 1.0);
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
        return points;
    }
}
