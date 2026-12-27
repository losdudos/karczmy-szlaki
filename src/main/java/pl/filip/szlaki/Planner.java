package pl.filip.szlaki;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Osobny wątek do szukania tras, żeby nie zabierać czasu grze. */
final class Planner {
    private static final ExecutorService THREAD = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "karczmy-trasy");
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
        int mine = epoch;
        return THREAD.submit(() -> {
            try {
                task.run(() -> epoch != mine);
            } catch (RuntimeException e) {
                Szlaki.LOG.error("Błąd szukania trasy", e);
            }
        });
    }

    static void cancelAll() {
        epoch++;
    }
}
