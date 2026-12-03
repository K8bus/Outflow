package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;

/**
 * Współdzielona, wielowątkowa i deduplikowana pamięć podręczna kafelków terenu oraz klimatu biomów
 * ({@code 32x32} komórki SIA = {@code 256x256} bloków w rozdzielczości 8-blokowej) dla {@link SiaGlacierField}.
 *
 * <p>Eliminuje powtórne próbkowanie {@link FastHeightSampler} i {@link BiomeResolver} na szerokich,
 * nakładających się marginesach halo sąsiednich regionów {@link MacroRegion} (oszczędność 60–75% próbek 3D)
 * oraz równolegle oblicza brakujące kafelki na dedykowanej puli wątków roboczych ze współdzieleniem pracy
 * przez wątek wywołujący (brak ryzyka zakleszczeń nawet przy pełnym obciążeniu C2ME).
 */
public final class SiaTerrainTileCache {
	/** Przesunięcie bitowe rozmiaru komórki (8 bloków, zgodne z {@link SiaGlacierField#CELL_SHIFT}). */
	public static final int CELL_SHIFT = SiaGlacierField.CELL_SHIFT;
	/** Przesunięcie bitowe boku kafelka w komórkach ({@code 1 << 5 = 32} komórki = 256 bloków). */
	public static final int TILE_CELLS_SHIFT = 5;
	/** Liczba komórek na boku jednego kafelka ({@code 32}). */
	public static final int TILE_CELLS = 1 << TILE_CELLS_SHIFT;
	/** Maska lokalnej współrzędnej komórki wewnątrz kafelka ({@code 0..31}). */
	public static final int TILE_CELL_MASK = TILE_CELLS - 1;
	/** Liczba komórek w jednym kafelku ({@code 1024}). */
	public static final int TILE_AREA = TILE_CELLS * TILE_CELLS;

	/** Flaga bitowa: chłodny biom alpejski zdolny do akumulacji śniegu/lodowca. */
	public static final byte FLAG_COLD_ALPINE = 1;
	/** Flaga bitowa: biom z opadami atmosferycznymi. */
	public static final byte FLAG_HAS_PRECIP = 2;
	/** Flaga bitowa: biom oceaniczny lub plażowy. */
	public static final byte FLAG_IS_OCEAN = 4;
	/** Flaga bitowa: górska łąka (meadow). */
	public static final byte FLAG_ALPINE_MEADOW = 8;
	/** Flaga bitowa: ciepły lub płaski biom twardo blokujący akumulację. */
	public static final byte FLAG_WARM_HARD = 16;

	private static final int WORKER_THREADS = Math.max(2, Math.min(12, Runtime.getRuntime().availableProcessors() - 1));
	private static final AtomicInteger THREAD_SEQ = new AtomicInteger(1);
	private static final ExecutorService WORKER_POOL = Executors.newFixedThreadPool(WORKER_THREADS, r -> {
		Thread t = new Thread(r, "Outflow-Terrain-" + THREAD_SEQ.getAndIncrement());
		t.setDaemon(true);
		t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
		return t;
	});

	/** Pamięć podręczna ~2048 kafelków (~14,5 MB RAM, pokrywa ponad 130 mln bloków²). */
	private static final Cache<TileKey, TerrainTile> CACHE = CacheBuilder.newBuilder()
			.maximumSize(2048L)
			.concurrencyLevel(32)
			.build();

	/** Mapa deduplikacji równolegle obliczanych kafelków (zapobiega efektowi thundering herd pod C2ME). */
	private static final ConcurrentHashMap<TileKey, CompletableFuture<TerrainTile>> IN_FLIGHT = new ConcurrentHashMap<>();

	private static final AtomicLong CACHE_HITS = new AtomicLong(0L);
	private static final AtomicLong CACHE_MISSES = new AtomicLong(0L);

	private record TileKey(long seed, int seaLevel, int tileX, int tileZ) {
	}

	/**
	 * Niemutowalny kafelek {@code 32x32} komórek 8-blokowych z wyznaczoną wysokością 3D podłoża,
	 * temperaturą bazową oraz zakodowanymi flagami klimatu biomów.
	 */
	public static final class TerrainTile {
		public final short[] height;
		public final float[] baseTemp;
		public final byte[] biomeFlags;

		TerrainTile(short[] height, float[] baseTemp, byte[] biomeFlags) {
			this.height = height;
			this.baseTemp = baseTemp;
			this.biomeFlags = biomeFlags;
		}
	}

	private record PendingTile(TileKey key, CompletableFuture<TerrainTile> future) {
	}

	private SiaTerrainTileCache() {
	}

	/** Czyści pamięć podręczną kafelków terenu oraz zeruje liczniki trafień. */
	public static void clearCache() {
		CACHE.invalidateAll();
		CACHE_HITS.set(0L);
		CACHE_MISSES.set(0L);
	}

	/** Zwraca skumulowaną liczbę trafień w pamięci podręcznej kafelków terenu. */
	public static long getCacheHits() {
		return CACHE_HITS.get();
	}

	/** Zwraca skumulowaną liczbę chybień (nowo wyliczonych kafelków) w pamięci podręcznej. */
	public static long getCacheMisses() {
		return CACHE_MISSES.get();
	}

	/**
	 * Bezkosztowy odczyt (bez uruchamiania obliczeń) tablicy wysokości {@code 32x32} (krok 8 bloków)
	 * dla kafelka {@code (tileX, tileZ)}, jeśli jest już w pamięci podręcznej.
	 * Pozwala {@link com.k8bus.outflow.worldgen.feature.AlpineTarnFeature} wielokrotnie wykorzystywać
	 * wysokości 3D wyliczone wcześniej przez sąsiednie pola lodowcowe SIA.
	 */
	public static short[] tryGetCachedTileHeights(long worldSeed, int seaLevel, int tileX, int tileZ) {
		TerrainTile tile = CACHE.getIfPresent(new TileKey(worldSeed, seaLevel, tileX, tileZ));
		return tile != null ? tile.height : null;
	}

	/**
	 * Równolegle wykonuje niezależne zadania indeksowane wierszami {@code 0 .. rowCount-1}
	 * na współdzielonej puli wątków terenowych ze współdzieleniem pracy przez wątek wywołujący
	 * (bez ryzyka zakleszczeń pod C2ME).
	 */
	public static void runParallelRows(int rowCount, IntConsumer rowTask) {
		if (rowCount <= 1) {
			if (rowCount == 1) {
				rowTask.accept(0);
			}
			return;
		}
		int helperCount = Math.min(WORKER_THREADS, rowCount - 1);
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
		// Wątek wywołujący aktywnie przetwarza kolejne wiersze, więc nawet zajęta pula nigdy się nie zakleszczy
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

	/**
	 * Wypełnia tablice {@code bed}, {@code baseTemp} i {@code biomeFlags} dla siatki {@code gridW x gridH}
	 * o początku w {@code (originBlockX, originBlockZ)} (wyrównanym do 8 bloków), pobierając gotowe kafelki
	 * z pamięci podręcznej i równolegle wyliczając brakujące kafelki na wszystkich dostępnych rdzeniach CPU.
	 *
	 * <p>Komórki {@code bed[idx]}, które nie są równe {@link Float#NaN} (np. wstępnie wypełnione przez jeziora),
	 * pozostają nienaruszone. Zwraca liczbę komórek spełniających warunek {@code isColdAlpine && bed >= minScreenElev}.
	 */
	public static int fillGrid(
			RegionPos.RegionContext ctx,
			int seaLevel,
			int originBlockX,
			int originBlockZ,
			int gridW,
			int gridH,
			float minScreenElev,
			float[] bed,
			float[] baseTemp,
			byte[] biomeFlags
	) {
		long seed = ctx.worldSeed();
		int cellX0 = originBlockX >> CELL_SHIFT;
		int cellZ0 = originBlockZ >> CELL_SHIFT;
		int cellX1 = cellX0 + gridW - 1;
		int cellZ1 = cellZ0 + gridH - 1;

		int tileX0 = cellX0 >> TILE_CELLS_SHIFT;
		int tileZ0 = cellZ0 >> TILE_CELLS_SHIFT;
		int tileX1 = cellX1 >> TILE_CELLS_SHIFT;
		int tileZ1 = cellZ1 >> TILE_CELLS_SHIFT;

		int tilesW = tileX1 - tileX0 + 1;
		int tilesH = tileZ1 - tileZ0 + 1;
		int totalTiles = tilesW * tilesH;

		TerrainTile[] resolved = new TerrainTile[totalTiles];
		CompletableFuture<TerrainTile>[] waiting = null;
		List<PendingTile> owned = null;
		int hits = 0;
		int misses = 0;

		for (int tz = tileZ0; tz <= tileZ1; tz++) {
			int tRow = (tz - tileZ0) * tilesW;
			for (int tx = tileX0; tx <= tileX1; tx++) {
				int slot = tRow + (tx - tileX0);
				TileKey key = new TileKey(seed, seaLevel, tx, tz);
				TerrainTile cached = CACHE.getIfPresent(key);
				if (cached != null) {
					resolved[slot] = cached;
					hits++;
					continue;
				}
				CompletableFuture<TerrainTile> created = new CompletableFuture<>();
				CompletableFuture<TerrainTile> prev = IN_FLIGHT.putIfAbsent(key, created);
				if (prev != null) {
					if (waiting == null) {
						@SuppressWarnings("unchecked")
						CompletableFuture<TerrainTile>[] arr = new CompletableFuture[totalTiles];
						waiting = arr;
					}
					waiting[slot] = prev;
					hits++;
				} else {
					if (waiting == null) {
						@SuppressWarnings("unchecked")
						CompletableFuture<TerrainTile>[] arr = new CompletableFuture[totalTiles];
						waiting = arr;
					}
					waiting[slot] = created;
					if (owned == null) {
						owned = new ArrayList<>(Math.min(totalTiles, 32));
					}
					owned.add(new PendingTile(key, created));
					misses++;
				}
			}
		}

		if (hits > 0) {
			CACHE_HITS.addAndGet(hits);
		}
		if (misses > 0) {
			CACHE_MISSES.addAndGet(misses);
		}

		// Równolegle wylicz wszystkie kafelki przejęte przez bieżące wywołanie (work-stealing + caller-runs -> brak zakleszczeń)
		if (owned != null && !owned.isEmpty()) {
			int count = owned.size();
			if (count == 1) {
				FastHeightSampler sampler = FastHeightSampler.forCurrentThread(
						ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
				);
				BiomeResolver biomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
				computeAndComplete(owned.get(0), sampler, biomeResolver);
			} else {
				final List<PendingTile> batch = owned;
				final AtomicInteger cursor = new AtomicInteger(0);
				int helpers = Math.min(count - 1, WORKER_THREADS);
				for (int w = 0; w < helpers; w++) {
					WORKER_POOL.execute(() -> drainBatch(ctx, batch, cursor));
				}
				drainBatch(ctx, batch, cursor);
			}
		}

		// Odbierz wyniki (własne oraz liczone równocześnie przez inne wątki C2ME)
		if (waiting != null) {
			for (int i = 0; i < totalTiles; i++) {
				if (resolved[i] == null && waiting[i] != null) {
					resolved[i] = waiting[i].join();
				}
			}
		}

		// Skopiuj kafelki do płaskiej siatki SIA z zachowaniem istniejących wysokości podłoża jezior
		int coldHighCells = 0;
		for (int tz = tileZ0; tz <= tileZ1; tz++) {
			int tRow = (tz - tileZ0) * tilesW;
			int tileCellZ0 = tz << TILE_CELLS_SHIFT;
			int gzStart = Math.max(0, tileCellZ0 - cellZ0);
			int gzEnd = Math.min(gridH - 1, tileCellZ0 + TILE_CELLS - 1 - cellZ0);
			for (int tx = tileX0; tx <= tileX1; tx++) {
				TerrainTile tile = resolved[tRow + (tx - tileX0)];
				short[] tH = tile.height;
				float[] tTemp = tile.baseTemp;
				byte[] tFlags = tile.biomeFlags;

				int tileCellX0 = tx << TILE_CELLS_SHIFT;
				int gxStart = Math.max(0, tileCellX0 - cellX0);
				int gxEnd = Math.min(gridW - 1, tileCellX0 + TILE_CELLS - 1 - cellX0);

				for (int gz = gzStart; gz <= gzEnd; gz++) {
					int lz = (cellZ0 + gz) - tileCellZ0;
					int dstRow = gz * gridW;
					int srcRow = lz << TILE_CELLS_SHIFT;
					for (int gx = gxStart; gx <= gxEnd; gx++) {
						int lx = (cellX0 + gx) - tileCellX0;
						int dstIdx = dstRow + gx;
						int srcIdx = srcRow | lx;

						float b = bed[dstIdx];
						if (Float.isNaN(b)) {
							b = tH[srcIdx];
							bed[dstIdx] = b;
						}
						baseTemp[dstIdx] = tTemp[srcIdx];
						byte bf = tFlags[srcIdx];
						biomeFlags[dstIdx] = bf;
						if ((bf & FLAG_COLD_ALPINE) != 0 && b >= minScreenElev) {
							coldHighCells++;
						}
					}
				}
			}
		}
		return coldHighCells;
	}

	private static void drainBatch(
			RegionPos.RegionContext ctx,
			List<PendingTile> batch,
			AtomicInteger cursor
	) {
		int idx = cursor.getAndIncrement();
		int size = batch.size();
		if (idx >= size) {
			return;
		}
		FastHeightSampler sampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		BiomeResolver biomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
		while (idx < size) {
			computeAndComplete(batch.get(idx), sampler, biomeResolver);
			idx = cursor.getAndIncrement();
		}
	}

	private static void computeAndComplete(
			PendingTile pending,
			FastHeightSampler heightSampler,
			BiomeResolver biomeResolver
	) {
		TileKey key = pending.key;
		try {
			TerrainTile tile = computeTile(key.tileX, key.tileZ, key.seaLevel, heightSampler, biomeResolver);
			CACHE.put(key, tile);
			pending.future.complete(tile);
		} catch (Throwable t) {
			pending.future.completeExceptionally(t);
		} finally {
			IN_FLIGHT.remove(key, pending.future);
		}
	}

	private static TerrainTile computeTile(
			int tileX,
			int tileZ,
			int seaLevel,
			FastHeightSampler heightSampler,
			BiomeResolver biomeResolver
	) {
		short[] heights = new short[TILE_AREA];
		float[] temps = new float[TILE_AREA];
		byte[] flags = new byte[TILE_AREA];

		int baseBlockX = tileX << (TILE_CELLS_SHIFT + CELL_SHIFT);
		int baseBlockZ = tileZ << (TILE_CELLS_SHIFT + CELL_SHIFT);

		for (int lz = 0; lz < TILE_CELLS; lz++) {
			int wz = baseBlockZ + (lz << CELL_SHIFT);
			int qz = wz >> 2;
			int row = lz << TILE_CELLS_SHIFT;
			for (int lx = 0; lx < TILE_CELLS; lx++) {
				int wx = baseBlockX + (lx << CELL_SHIFT);
				int idx = row | lx;

				int b = heightSampler.sampleHeight(wx, wz);
				heights[idx] = (short) Math.max(Short.MIN_VALUE + 1, Math.min(Short.MAX_VALUE, b));

				int sampleY = Math.max(seaLevel, b);
				Holder<Biome> biome = biomeResolver.getNoiseBiome(wx >> 2, sampleY >> 2, qz);
				Biome bVal = biome.value();
				float temp = bVal.getBaseTemperature();
				temps[idx] = temp;

				boolean precip = bVal.hasPrecipitation();
				boolean isOcean = biome.is(BiomeTags.IS_OCEAN)
						|| biome.is(BiomeTags.IS_DEEP_OCEAN)
						|| biome.is(BiomeTags.IS_BEACH);
				boolean isFlatSnowPlains = biome.is(Biomes.SNOWY_PLAINS) || biome.is(Biomes.ICE_SPIKES);
				boolean isWarmPeak = biome.is(Biomes.STONY_PEAKS);
				boolean isAlpineMeadow = biome.is(Biomes.MEADOW);
				boolean isColdAlpine = precip && !isOcean && !isFlatSnowPlains && !isWarmPeak && temp <= 0.30f;
				boolean isWarmHard = !isColdAlpine && !isAlpineMeadow && (temp >= 0.45f || isWarmPeak || isFlatSnowPlains);

				byte bf = 0;
				if (isColdAlpine) bf |= FLAG_COLD_ALPINE;
				if (precip) bf |= FLAG_HAS_PRECIP;
				if (isOcean) bf |= FLAG_IS_OCEAN;
				if (isAlpineMeadow) bf |= FLAG_ALPINE_MEADOW;
				if (isWarmHard) bf |= FLAG_WARM_HARD;
				flags[idx] = bf;
			}
		}

		return new TerrainTile(heights, temps, flags);
	}
}
