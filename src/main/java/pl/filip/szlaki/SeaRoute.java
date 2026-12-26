package pl.filip.szlaki;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/** A* po wodzie na siatce co STEP bloków. Pracuje porcjami. Bez klas Minecrafta. */
final class SeaRoute {
    static final int STEP = 8;
    private static final int MARGIN = 64;     // zapas na opłynięcie lądu (w polach siatki)
    private static final int LIMIT = 40000;

    interface Sea {
        /** Czy w tym miejscu statek się zmieści (dość szeroko i głęboko). */
        boolean navigable(int x, int z);
    }

    private static final class Node {
        final int i, j;
        double cost = Double.MAX_VALUE, score;
        Node parent;
        boolean closed;

        Node(int i, int j) {
            this.i = i;
            this.j = j;
        }
    }

    private record Entry(Node node, double score) {
    }

    private final int ax, az, ti, tj;
    private final Sea sea;
    private final Map<Long, Node> nodes = new HashMap<>();
    private final PriorityQueue<Entry> open = new PriorityQueue<>((p, q) -> Double.compare(p.score, q.score));
    private int expanded = 0;
    private boolean done = false;
    private List<int[]> path = null;

    SeaRoute(int ax, int az, int bx, int bz, Sea sea) {
        this.ax = ax;
        this.az = az;
        this.sea = sea;
        this.ti = Math.round((bx - ax) / (float) STEP);
        this.tj = Math.round((bz - az) / (float) STEP);
        Node start = node(0, 0);
        start.cost = 0;
        open.add(new Entry(start, 0));
    }

    boolean done() {
        return done;
    }

    /** Punkty trasy albo null, gdy nie da się dopłynąć. */
    List<int[]> path() {
        return path;
    }

    private Node node(int i, int j) {
        return nodes.computeIfAbsent(((long) i << 32) | (j & 0xffffffffL), k -> new Node(i, j));
    }

    void work(long budgetNanos) {
        long end = System.nanoTime() + budgetNanos;
        while (!done) {
            Entry entry = open.poll();
            if (entry == null || expanded > LIMIT) {
                done = true;
                return;
            }
            Node current = entry.node();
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
                        visit(current, current.i + di, current.j + dj);
                    }
                }
            }
            if (System.nanoTime() >= end) {
                return;
            }
        }
    }

    private void visit(Node from, int i, int j) {
        if (i < Math.min(0, ti) - MARGIN || i > Math.max(0, ti) + MARGIN
                || j < Math.min(0, tj) - MARGIN || j > Math.max(0, tj) + MARGIN) {
            return;
        }
        Node next = node(i, j);
        boolean goal = i == ti && j == tj;
        if (next.closed || (!goal && !sea.navigable(ax + i * STEP, az + j * STEP))) {
            return;
        }
        double cost = from.cost + STEP * (i != from.i && j != from.j ? 1.414 : 1.0);
        if (cost < next.cost) {
            next.cost = cost;
            next.parent = from;
            int dx = Math.abs(ti - i), dz = Math.abs(tj - j);
            next.score = cost + STEP * (Math.max(dx, dz) + 0.414 * Math.min(dx, dz));
            open.add(new Entry(next, next.score));
        }
    }

    private List<int[]> build(Node last) {
        List<double[]> line = new ArrayList<>();
        for (Node n = last; n != null; n = n.parent) {
            line.add(0, new double[]{ax + n.i * STEP, az + n.j * STEP});
        }
        // Łagodne zakręty, o ile wygładzony punkt nadal leży na wodzie.
        for (int round = 0; round < 8; round++) {
            for (int k = 1; k < line.size() - 1; k++) {
                double x = (line.get(k - 1)[0] + 2 * line.get(k)[0] + line.get(k + 1)[0]) / 4;
                double z = (line.get(k - 1)[1] + 2 * line.get(k)[1] + line.get(k + 1)[1]) / 4;
                if (sea.navigable((int) Math.round(x), (int) Math.round(z))) {
                    line.set(k, new double[]{x, z});
                }
            }
        }
        List<int[]> points = new ArrayList<>();
        for (double[] p : line) {
            points.add(new int[]{(int) Math.round(p[0]), (int) Math.round(p[1])});
        }
        return points;
    }
}
