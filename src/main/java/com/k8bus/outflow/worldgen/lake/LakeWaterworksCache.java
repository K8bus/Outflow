package com.k8bus.outflow.worldgen.lake;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverData;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverSystem;
import com.k8bus.outflow.worldgen.util.ParallelRowExecutor;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Wielowątkowe pamięci podręczne (single-flight) surowych oraz rozwiązanych sieci jezior i rzek odpływowych
 * dla poszczególnych komórek siatki, wraz ze wskaźnikami diagnostycznymi dla ekranu ładowania.
 */
public final class LakeWaterworksCache {
	/** Liczba aktywnie trwających obliczeń siatek wodnych (używana w diagnostyce/HUD). */
	public static final AtomicInteger calculatingWaterworks = new AtomicInteger(0);
	/** Znacznik czasu (w milisekundach) rozpoczęcia ostatniego obliczenia siatki wodnej. */
	public static volatile long lastCalculationTime = 0L;
	/** Bieżący opis tekstowy etapu obliczeń sieci wodnej dla ekranu postępu / diagnostyki. */
	public static volatile String currentWaterworksStatus = "Initializing...";

	/**
	 * Flaga starszego systemu A* rzek odpływowych ({@link OutflowRiverSystem}).
	 * Wyłączona domyślnie, ponieważ rzeki wypływające dokładnie z punktów przelewowych jezior (spillover point)
	 * są obecnie zunifikowane w algebrze rzek ({@link com.k8bus.outflow.worldgen.river.regional.RegionalRiverSystem}).
	 */
	private static final boolean ENABLE_OUTFLOW_RIVERS = false;
	/** Licznik zalogowanych podsumowań obliczeń rzek odpływowych (maksymalnie 5 wpisów). */
	private static final AtomicInteger LOGGED_RIVER_SUMMARIES = new AtomicInteger(0);

	/** Klucz pamięci podręcznej jednoznacznie identyfikujący komórkę siatki wodnej w danym świecie i profilu. */
	private record LakeCacheKey(long seed, int gridX, int gridZ, BasinProfile profile) {
	}

	// Nieblokujący cache single-flight surowych list jezior dla poszczególnych komórek siatki (bez blokady segmentu Guava podczas obliczeń)
	private static final Cache<LakeCacheKey, CompletableFuture<List<LakeBasinData>>> RAW_GRID_CACHE = CacheBuilder.newBuilder()
			.maximumSize(1024L)
			.concurrencyLevel(32)
			.build();

	// Zdeduplikowana między sąsiednimi siatkami i przycięta do granic regionu lista jezior i rzek współdzielona przez wszystkie chunki w siatce
	private static final Cache<LakeCacheKey, ResolvedGridWaterworks> RESOLVED_GRID_CACHE = CacheBuilder.newBuilder()
			.maximumSize(512L)
			.concurrencyLevel(32)
			.build();

	private LakeWaterworksCache() {
	}

	/** Zwraca {@code true}, jeśli rzeki odpływowe z jezior są włączone (z uwzględnieniem globalnego {@link RegionProfile#ENABLE_RIVERS}). */
	public static boolean areOutflowRiversEnabled() {
		return RegionProfile.ENABLE_RIVERS && OutflowConfig.rivers().enabled && OutflowConfig.rivers().legacyOutflowRiversEnabled;
	}

	/**
	 * Czyści wszystkie pamięci podręczne surowych i rozwiązanych siatek wodnych (np. przy zmianie świata).
	 */
	public static void clearCaches() {
		RAW_GRID_CACHE.invalidateAll();
		RESOLVED_GRID_CACHE.invalidateAll();
		LakeHeightTileCache.clearCache();
		OutflowRiverSystem.clearCache();
	}

	/**
	 * Pobiera z cache'u lub oblicza jednorazowo (wzorzec single-flight) surową listę niecek jezior
	 * dla pojedynczej komórki siatki {@code (curGx, curGz)}.
	 */
	public static List<LakeBasinData> getOrComputeRawGrid(
			HolderGetter.Provider registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long seed,
			int curGx,
			int curGz,
			BasinProfile profile
	) {
		if (!OutflowConfig.lakes().enabled) {
			return List.of();
		}
		LakeCacheKey key = new LakeCacheKey(seed, curGx, curGz, profile);
		CompletableFuture<List<LakeBasinData>> existing = RAW_GRID_CACHE.getIfPresent(key);
		if (existing != null) {
			try {
				return existing.join();
			} catch (Exception ignored) {
				return List.of();
			}
		}

		// Rejestracja pojedynczego obiektu CompletableFuture, aby współbieżne wątki nie dublowały skanowania tej samej siatki
		CompletableFuture<List<LakeBasinData>> created = new CompletableFuture<>();
		CompletableFuture<List<LakeBasinData>> racer = RAW_GRID_CACHE.asMap().putIfAbsent(key, created);
		if (racer != null) {
			try {
				return racer.join();
			} catch (Exception ignored) {
				return List.of();
			}
		}

		calculatingWaterworks.incrementAndGet();
		lastCalculationTime = System.currentTimeMillis();
		try {
			List<LakeBasinData> computed = LakeBasinDiscovery.computeGridLakes(
					heightAccessor, chunkGenerator, randomState, seed, curGx, curGz, profile
			);
			created.complete(computed);
			return computed;
		} catch (Throwable t) {
			RAW_GRID_CACHE.invalidate(key);
			created.completeExceptionally(t);
			Outflow.LOGGER.error("[Outflow] Failed computing lake basins for grid ({}, {}) [{}]", curGx, curGz, profile, t);
			return List.of();
		} finally {
			calculatingWaterworks.decrementAndGet();
		}
	}

	/**
	 * Zwraca rozwiązaną sieć jezior i rzek odpływowych dla komórki siatki {@code (gridX, gridZ)}.
	 * Łączy surowe wyniki z sąsiedztwa 3x3, usuwa nakładające się duplikaty między siatkami z zachowaniem
	 * odstępów biomowych, filtruje elementy przecinające granice siatki (z marginesem dla lodowców)
	 * oraz opcjonalnie wyznacza rzeki odpływowe.
	 */
	public static ResolvedGridWaterworks getResolvedGridWaterworks(
			HolderGetter.Provider registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long seed,
			int gridX,
			int gridZ,
			int chunkX,
			int chunkZ,
			BasinProfile profile
	) {
		LakeCacheKey gridKey = new LakeCacheKey(seed, gridX, gridZ, profile);
		ResolvedGridWaterworks cached = RESOLVED_GRID_CACHE.getIfPresent(gridKey);
		if (cached != null) {
			return cached;
		}

		// Przesunięcie kolejności iteracji między chunkami + wykaz nieobliczonych siatek 3x3
		int rotation = Math.floorMod(chunkX * 3 + chunkZ, 9);
		int[] gridXs = new int[9];
		int[] gridZs = new int[9];
		List<int[]> uncachedGrids = null;
		for (int i = 0; i < 9; i++) {
			int slot = (i + rotation) % 9;
			int gx = gridX - 1 + (slot / 3);
			int gz = gridZ - 1 + (slot % 3);
			gridXs[i] = gx;
			gridZs[i] = gz;
			if (RAW_GRID_CACHE.getIfPresent(new LakeCacheKey(seed, gx, gz, profile)) == null) {
				if (uncachedGrids == null) {
					uncachedGrids = new ArrayList<>(9);
				}
				uncachedGrids.add(new int[]{gx, gz});
			}
		}

		// Równoległe wygrzanie kafelków wysokości 3D i równoległe wykonanie Priority-Flood dla brakujących siatek 3x3
		if (uncachedGrids != null && OutflowConfig.lakes().enabled) {
			if (chunkGenerator instanceof NoiseBasedChunkGenerator) {
				LakeHeightTileCache.ensureTilesForGrids(
						heightAccessor, chunkGenerator, randomState, seed, profile, chunkGenerator.getSeaLevel(), uncachedGrids
				);
			}
			if (uncachedGrids.size() > 1 && !ParallelRowExecutor.isWorkerThread()) {
				final List<int[]> batch = uncachedGrids;
				ParallelRowExecutor.runParallelRows(batch.size(), idx -> {
					int[] g = batch.get(idx);
					getOrComputeRawGrid(registryAccess, heightAccessor, chunkGenerator, randomState, seed, g[0], g[1], profile);
				});
			}
		}

		List<LakeBasinData> allLakes = null;
		for (int i = 0; i < 9; i++) {
			List<LakeBasinData> gridLakes = getOrComputeRawGrid(
					registryAccess, heightAccessor, chunkGenerator, randomState, seed, gridXs[i], gridZs[i], profile
			);
			if (!gridLakes.isEmpty()) {
				if (allLakes == null) {
					allLakes = new ArrayList<>(gridLakes.size() * 2);
				}
				allLakes.addAll(gridLakes);
			}
		}

		if (allLakes == null || allLakes.isEmpty()) {
			RESOLVED_GRID_CACHE.put(gridKey, ResolvedGridWaterworks.EMPTY);
			return ResolvedGridWaterworks.EMPTY;
		}

		// Deterministyczny priorytet: najpierw największe i najgłębsze naturalne niecki, potem kolejność współrzędnych
		allLakes.sort(LakeBasinData::comparePriority);

		// Eliminacja duplikatów między sąsiednimi siatkami oraz wymuszenie naturalnego odstępu suchego lądu między jeziorami
		List<LakeBasinData> activeLakes = new ArrayList<>(allLakes.size());
		for (int i = 0, n = allLakes.size(); i < n; i++) {
			LakeBasinData candidate = allLakes.get(i);
			boolean overlapsExisting = false;
			for (int j = 0, m = activeLakes.size(); j < m; j++) {
				LakeBasinData existing = activeLakes.get(j);
				int spacingPad = LakeBasinData.effectiveSpacingPad(candidate, existing);
				if (candidate.overlapsOrTouches(existing, spacingPad)) {
					overlapsExisting = true;
					break;
				}
			}
			if (!overlapsExisting) {
				activeLakes.add(candidate);
			}
		}

		// Filtrowanie wyłącznie do jezior, których obwiednia blokowa przecina bieżącą siatkę
		// (poszerzoną o maksymalny zasięg lodowca dolinowego, by lodowce przekraczające granice makroregionów nie były ucinane)
		int gridMinX = gridX * profile.gridSize;
		int gridMaxX = gridMinX + profile.gridSize - 1;
		int gridMinZ = gridZ * profile.gridSize;
		int gridMaxZ = gridMinZ + profile.gridSize - 1;
		int glacierPad = profile.lerpRound(544.0f, 608.0f);

		List<LakeBasinData> relevantLakes = new ArrayList<>(activeLakes.size());
		List<OutflowRiverData> relevantRivers = null;
		int totalWaterfalls = 0;

		for (int i = 0, n = activeLakes.size(); i < n; i++) {
			LakeBasinData lake = activeLakes.get(i);
			if (lake.maxBlockX >= gridMinX - glacierPad && lake.minBlockX <= gridMaxX + glacierPad
					&& lake.maxBlockZ >= gridMinZ - glacierPad && lake.minBlockZ <= gridMaxZ + glacierPad) {
				relevantLakes.add(lake);
			}
			if (areOutflowRiversEnabled()
					&& lake.startX + profile.gridSize >= gridMinX
					&& lake.startX - profile.gridSize <= gridMaxX
					&& lake.startZ + profile.gridSize >= gridMinZ && lake.startZ - profile.gridSize <= gridMaxZ) {
				OutflowRiverData river = OutflowRiverSystem.getOrComputeRiver(
						registryAccess, heightAccessor, chunkGenerator, randomState, seed, lake, profile
				);
				if (river != null && river.intersectsBox(gridMinX, gridMaxX, gridMinZ, gridMaxZ)) {
					if (relevantRivers == null) {
						relevantRivers = new ArrayList<>(4);
					}
					relevantRivers.add(river);
					totalWaterfalls += river.waterfallCount;
				}
			}
		}

		LakeBasinData[] lakeArr = relevantLakes.isEmpty() ? LakeBasinData.EMPTY_LAKES : relevantLakes.toArray(new LakeBasinData[0]);
		OutflowRiverData[] riverArr = (relevantRivers == null || relevantRivers.isEmpty())
				? OutflowRiverSystem.EMPTY_RIVERS
				: relevantRivers.toArray(new OutflowRiverData[0]);
		LakeBasinData[] activeArr = activeLakes.isEmpty() ? LakeBasinData.EMPTY_LAKES : activeLakes.toArray(new LakeBasinData[0]);
		ResolvedGridWaterworks result = new ResolvedGridWaterworks(lakeArr, riverArr, activeArr);
		ResolvedGridWaterworks prev = RESOLVED_GRID_CACHE.asMap().putIfAbsent(gridKey, result);

		if (areOutflowRiversEnabled() && prev == null && !relevantLakes.isEmpty()
				&& LOGGED_RIVER_SUMMARIES.get() < 5 && LOGGED_RIVER_SUMMARIES.getAndIncrement() < 5) {
			int riverCount = relevantRivers == null ? 0 : relevantRivers.size();
			int maxRiverNodes = 0;
			if (relevantRivers != null) {
				for (int i = 0; i < relevantRivers.size(); i++) {
					maxRiverNodes = Math.max(maxRiverNodes, relevantRivers.get(i).nodeX.length);
				}
			}
			Outflow.LOGGER.info(
					"[Outflow] Grid ({}, {}) [{}]: resolved {} lakes, {} outflow rivers ({} waterfalls, longest ~{} nodes).",
					gridX, gridZ, profile, relevantLakes.size(), riverCount, totalWaterfalls, maxRiverNodes
			);
		}

		return prev != null ? prev : result;
	}
}
