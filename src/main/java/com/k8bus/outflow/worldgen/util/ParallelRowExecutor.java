package com.k8bus.outflow.worldgen.util;

import com.k8bus.outflow.config.OutflowConfig;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;

/**
 * Współdzielona pula wątków roboczych do deterministycznego, równoległego przetwarzania
 * niezależnych wierszy/pasm siatek terenowych ze współdzieleniem pracy przez wątek wywołujący
 * (zero ryzyka zakleszczeń nawet przy pełnym obciążeniu C2ME).
 */
public final class ParallelRowExecutor {
	private static final class PoolThread extends Thread {
		PoolThread(Runnable target, String name) {
			super(target, name);
		}
	}

	private static final int WORKER_THREADS = resolvePoolSize();
	private static final AtomicInteger THREAD_SEQ = new AtomicInteger(1);
	private static final ExecutorService WORKER_POOL = Executors.newFixedThreadPool(WORKER_THREADS, r -> {
		Thread t = new PoolThread(r, "Outflow-Terrain-" + THREAD_SEQ.getAndIncrement());
		t.setDaemon(true);
		t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
		return t;
	});

	private ParallelRowExecutor() {
	}

	private static int resolvePoolSize() {
		int configured = OutflowConfig.main().parallelWorkerThreads;
		if (configured > 0) {
			return Math.max(1, Math.min(32, configured));
		}
		return Math.max(2, Math.min(12, Runtime.getRuntime().availableProcessors() - 1));
	}

	public static ExecutorService workerPool() {
		return WORKER_POOL;
	}

	public static int workerThreads() {
		int configured = OutflowConfig.main().parallelWorkerThreads;
		if (configured > 0) {
			return Math.max(1, Math.min(WORKER_THREADS, configured));
		}
		return WORKER_THREADS;
	}

	/** Zwraca {@code true}, jeśli bieżący wątek należy do puli {@link #WORKER_POOL}. */
	public static boolean isWorkerThread() {
		return Thread.currentThread() instanceof PoolThread;
	}

	/**
	 * Równolegle wykonuje niezależne zadania indeksowane {@code 0 .. rowCount - 1},
	 * przy czym wątek wywołujący aktywnie uczestniczy w pobieraniu zadań.
	 */
	public static void runParallelRows(int rowCount, IntConsumer rowTask) {
		if (rowCount <= 1) {
			if (rowCount == 1) {
				rowTask.accept(0);
			}
			return;
		}
		int maxWorkers = workerThreads();
		if (maxWorkers <= 1 || isWorkerThread()) {
			for (int idx = 0; idx < rowCount; idx++) {
				rowTask.accept(idx);
			}
			return;
		}
		int helperCount = Math.min(maxWorkers, rowCount - 1);
		AtomicInteger cursor = new AtomicInteger(0);
		AtomicReference<Throwable> firstError = new AtomicReference<>();
		CompletableFuture<?>[] workers = new CompletableFuture<?>[helperCount];
		for (int w = 0; w < helperCount; w++) {
			workers[w] = CompletableFuture.runAsync(() -> {
				try {
					for (int idx = cursor.getAndIncrement(); idx < rowCount; idx = cursor.getAndIncrement()) {
						if (firstError.get() != null) {
							return;
						}
						rowTask.accept(idx);
					}
				} catch (Throwable t) {
					firstError.compareAndSet(null, t);
				}
			}, WORKER_POOL);
		}
		try {
			for (int idx = cursor.getAndIncrement(); idx < rowCount; idx = cursor.getAndIncrement()) {
				if (firstError.get() != null) {
					break;
				}
				rowTask.accept(idx);
			}
		} catch (Throwable t) {
			firstError.compareAndSet(null, t);
		}
		for (int w = 0; w < helperCount; w++) {
			workers[w].join();
		}
		Throwable err = firstError.get();
		if (err != null) {
			if (err instanceof RuntimeException re) {
				throw re;
			}
			if (err instanceof Error e) {
				throw e;
			}
			throw new RuntimeException(err);
		}
	}
}
