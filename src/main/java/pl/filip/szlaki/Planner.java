package pl.filip.szlaki;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Osobny wątek do szukania tras, żeby nie zabierać czasu grze. */
final class Planner {
    static final int ROAD_THREADS = 3;
    /** Błędy wątków - widoczne w /szlaki, żeby nie ginęły w logu. */
    static volatile String lastError = null;
    private static final ExecutorService THREAD = Executors.newFixedThreadPool(ROAD_THREADS, r -> {
        Thread t = new Thread(r, "karczmy-trasy");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    /** Morze ma własny wątek, żeby nie czekało w kolejce za drogami. */
    private static final ExecutorService SEA_THREAD = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "karczmy-morze");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    /** Zmienia się po wyjściu ze świata - stare zadania wtedy się przerywają. */
    private static volatile int epoch = 0;

    private Planner() {
    }

    interface Cancelled {
        boolean get();
    }

    interface Task {
        void run(Cancelled cancelled);
    }

    static Future<?> submit(Task task) {
        return run(THREAD, task);
    }

    static Future<?> submitSea(Task task) {
        return run(SEA_THREAD, task);
    }

    private static Future<?> run(ExecutorService thread, Task task) {
        int mine = epoch;
        return thread.submit(() -> {
            try {
                task.run(() -> epoch != mine);
            } catch (RuntimeException e) {
                lastError = e.toString();
                Szlaki.LOG.error("Błąd szukania trasy", e);
            }
        });
    }

    static void cancelAll() {
        epoch++;
    }
}
