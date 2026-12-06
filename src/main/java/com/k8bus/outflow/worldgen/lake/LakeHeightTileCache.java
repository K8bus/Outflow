package com.k8bus.outflow.worldgen.lake;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.glacier.sia.SiaTerrainTileCache;
import com.k8bus.outflow.worldgen.util.ParallelRowExecutor;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Współdzielona, wielowątkowa i deduplikowana pamięć podręczna kafelków wysokości terenu
 * ({@code 32x32} komórki na kafelek) dla podsystemu wykrywania jezior oraz solvera SIA.
 *
 * <p>Eliminuje jednowątkowe próbkowanie wysokości 3D w trakcie Priority-Flood oraz wielokrotne
 * przeliczanie nakładających się stref halo między sąsiednimi siatkami 3x3 i polami lodowcowymi.
 */
public final class LakeHeightTileCache {
	/** Przesunięcie bitowe boku kafelka w komórkach ({@code 1 << 5 = 32} komórki). */
	public static final int TILE_CELLS_SHIFT = 5;
	/** Liczba komórek na boku jednego kafelka ({@code 32}). */
	public static final int TILE_CELLS = 1 << TILE_CELLS_SHIFT;
	/** Maska lokalnej współrzędnej komórki wewnątrz kafelka ({@code 0..31}). */
	public static final int TILE_CELL_MASK = TILE_CELLS - 1;
	/** Liczba komórek w jednym kafelku ({@code 1024}). */
	public static final int TILE_AREA = TILE_CELLS * TILE_CELLS;

	/** Pamięć podręczna ~4096 kafelków wysokości (~8,5 MB RAM, pokrywa ponad 260 mln bloków² w MEGA). */
	private static final Cache<TileKey, short[]> CACHE = CacheBuilder.newBuilder()
			.maximumSize(4096L)
			.concurrencyLevel(32)
			.build();

	/** Mapa deduplikacji równolegle obliczanych kafelków wysokości (chroni przed thundering herd pod C2ME). */
	private static final ConcurrentHashMap<TileKey, CompletableFuture<short[]>> IN_FLIGHT = new ConcurrentHashMap<>();

	private record TileKey(long seed, int cellShift, int seaLevel, int tileX, int tileZ) {
	}

	private record PendingTile(TileKey key, CompletableFuture<short[]> future) {
	}

	private LakeHeightTileCache() {
	}

	/** Czyści pamięć podręczną kafelków wysokości jezior. */
	public static void clearCache() {
		CACHE.invalidateAll();
		IN_FLIGHT.clear();
	}

	/**
	 * Bezkosztowy odczyt (bez uruchamiania obliczeń) wyłącznie z własnej pamięci podręcznej jezior.
	 * Używany m.in. przez {@link SiaTerrainTileCache} w celu uniknięcia powtórnego próbkowania 3D.
	 */
	public static short[] tryGetOwnCachedTileHeights(long worldSeed, int cellShift, int seaLevel, int tileX, int tileZ) {
		return CACHE.getIfPresent(new TileKey(worldSeed, cellShift, seaLevel, tileX, tileZ));
	}

	/**
	 * Bezkosztowy odczyt wysokości {@code 32x32} komórek dla kafelka {@code (tileX, tileZ)},
	 * sprawdzający zarówno cache jezior, jak i współdzielony cache kafelków SIA dla komórek 8x8.
	 */
	public static short[] tryGetCachedTileHeights(long worldSeed, int cellShift, int seaLevel, int tileX, int tileZ) {
		short[] own = CACHE.getIfPresent(new TileKey(worldSeed, cellShift, seaLevel, tileX, tileZ));
		if (own != null) {
			return own;
		}
		if (cellShift == SiaTerrainTileCache.CELL_SHIFT) {
			return SiaTerrainTileCache.tryGetCachedTileHeights(worldSeed, seaLevel, tileX, tileZ);
		}
		return null;
	}

	/**
	 * Wstępnie wylicza równolegle na wszystkich rdzeniach CPU wszystkie brakujące kafelki wysokości
	 * dla podanego prostokątnego zakresu kafelków {@code [tileX0..tileX1] x [tileZ0..tileZ1]}.
	 */
	public static void ensureTiles(
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long worldSeed,
			int cellShift,
			int seaLevel,
			int tileX0,
			int tileZ0,
			int tileX1,
			int tileZ1
	) {
		if (!(chunkGenerator instanceof NoiseBasedChunkGenerator)) {
			return;
		}
		int countEstimate = Math.max(1, (tileX1 - tileX0 + 1) * (tileZ1 - tileZ0 + 1));
		List<CompletableFuture<short[]>> waiting = null;
		List<PendingTile> owned = null;

		for (int tz = tileZ0; tz <= tileZ1; tz++) {
			for (int tx = tileX0; tx <= tileX1; tx++) {
				if (tryGetCachedTileHeights(worldSeed, cellShift, seaLevel, tx, tz) != null) {
					continue;
				}
				TileKey key = new TileKey(worldSeed, cellShift, seaLevel, tx, tz);
				CompletableFuture<short[]> created = new CompletableFuture<>();
				CompletableFuture<short[]> prev = IN_FLIGHT.putIfAbsent(key, created);
				if (prev != null) {
					if (waiting == null) {
						waiting = new ArrayList<>(Math.min(countEstimate, 32));
					}
					waiting.add(prev);
				} else {
					if (owned == null) {
						owned = new ArrayList<>(Math.min(countEstimate, 64));
					}
					owned.add(new PendingTile(key, created));
				}
			}
		}

		computeOwnedAndAwait(heightAccessor, chunkGenerator, randomState, owned, waiting);
	}

	/**
	 * Wstępnie wylicza równolegle na wszystkich rdzeniach CPU brakujące kafelki rdzeniowe
	 * dla listy nieobliczonych komórek siatki {@code grids} ({@code {gx, gz}}).
	 */
	static void ensureTilesForGrids(
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long worldSeed,
			BasinProfile profile,
			int seaLevel,
			List<int[]> grids
	) {
		if (!(chunkGenerator instanceof NoiseBasedChunkGenerator) || grids.isEmpty()) {
			return;
		}
		int cellShift = profile.cellShift;
		int gridCells = profile.gridSize >> cellShift; // 128 komórek -> 4x4 kafelki
		int tilesPerGridAxis = Math.max(1, gridCells >> TILE_CELLS_SHIFT);

		List<CompletableFuture<short[]>> waiting = null;
		List<PendingTile> owned = null;

		for (int g = 0, n = grids.size(); g < n; g++) {
			int[] grid = grids.get(g);
			int tileX0 = ((grid[0] * profile.gridSize) >> cellShift) >> TILE_CELLS_SHIFT;
			int tileZ0 = ((grid[1] * profile.gridSize) >> cellShift) >> TILE_CELLS_SHIFT;
			for (int tz = tileZ0; tz < tileZ0 + tilesPerGridAxis; tz++) {
				for (int tx = tileX0; tx < tileX0 + tilesPerGridAxis; tx++) {
					if (tryGetCachedTileHeights(worldSeed, cellShift, seaLevel, tx, tz) != null) {
						continue;
					}
					TileKey key = new TileKey(worldSeed, cellShift, seaLevel, tx, tz);
					CompletableFuture<short[]> created = new CompletableFuture<>();
					CompletableFuture<short[]> prev = IN_FLIGHT.putIfAbsent(key, created);
					if (prev != null) {
						if (waiting == null) {
							waiting = new ArrayList<>(16);
						}
						waiting.add(prev);
					} else {
						if (owned == null) {
							owned = new ArrayList<>(grids.size() * tilesPerGridAxis * tilesPerGridAxis);
						}
						owned.add(new PendingTile(key, created));
					}
				}
			}
		}

		computeOwnedAndAwait(heightAccessor, chunkGenerator, randomState, owned, waiting);
	}

	private static void computeOwnedAndAwait(
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			List<PendingTile> owned,
			List<CompletableFuture<short[]>> waiting
	) {
		if (owned != null && !owned.isEmpty()) {
			int count = owned.size();
			if (count == 1 || ParallelRowExecutor.isWorkerThread() || ParallelRowExecutor.workerThreads() <= 1) {
				FastHeightSampler sampler = FastHeightSampler.forCurrentThread(chunkGenerator, heightAccessor, randomState);
				for (int i = 0; i < count; i++) {
					computeAndComplete(owned.get(i), sampler);
				}
			} else {
				AtomicInteger cursor = new AtomicInteger(0);
				int helpers = Math.min(count - 1, ParallelRowExecutor.workerThreads());
				CompletableFuture<?>[] helperFutures = new CompletableFuture<?>[helpers];
				for (int w = 0; w < helpers; w++) {
					helperFutures[w] = CompletableFuture.runAsync(
							() -> drainBatch(heightAccessor, chunkGenerator, randomState, owned, cursor),
							ParallelRowExecutor.workerPool()
					);
				}
				drainBatch(heightAccessor, chunkGenerator, randomState, owned, cursor);
				for (int w = 0; w < helpers; w++) {
					helperFutures[w].join();
				}
			}
		}

		if (waiting != null) {
			for (int i = 0, n = waiting.size(); i < n; i++) {
				waiting.get(i).join();
			}
		}
	}

	private static void drainBatch(
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			List<PendingTile> batch,
			AtomicInteger cursor
	) {
		int idx = cursor.getAndIncrement();
		int size = batch.size();
		if (idx >= size) {
			return;
		}
		FastHeightSampler sampler = FastHeightSampler.forCurrentThread(chunkGenerator, heightAccessor, randomState);
		while (idx < size) {
			computeAndComplete(batch.get(idx), sampler);
			idx = cursor.getAndIncrement();
		}
	}

	private static void computeAndComplete(PendingTile pending, FastHeightSampler sampler) {
		TileKey key = pending.key;
		try {
			short[] heights = computeTile(key.tileX, key.tileZ, key.cellShift, sampler);
			CACHE.put(key, heights);
			pending.future.complete(heights);
		} catch (Throwable t) {
			pending.future.completeExceptionally(t);
		} finally {
			IN_FLIGHT.remove(key, pending.future);
		}
	}

	private static short[] computeTile(int tileX, int tileZ, int cellShift, FastHeightSampler heightSampler) {
		short[] heights = new short[TILE_AREA];
		int baseCellX = tileX << TILE_CELLS_SHIFT;
		int baseCellZ = tileZ << TILE_CELLS_SHIFT;
		for (int lz = 0; lz < TILE_CELLS; lz++) {
			int wz = (baseCellZ + lz) << cellShift;
			int row = lz << TILE_CELLS_SHIFT;
			for (int lx = 0; lx < TILE_CELLS; lx++) {
				int wx = (baseCellX + lx) << cellShift;
				int h = heightSampler.sampleHeight(wx, wz);
				heights[row | lx] = (short) Math.max(Short.MIN_VALUE + 1, Math.min(Short.MAX_VALUE, h));
			}
		}
		return heights;
	}
}
