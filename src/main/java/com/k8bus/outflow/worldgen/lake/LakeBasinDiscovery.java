package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.config.LakeConfig;
import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import com.k8bus.outflow.worldgen.feature.CachingBiomeResolver;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Silnik wykrywania naturalnych niecek jezior metodą 4-spójnego Watershed Priority-Flood,
 * filtracji według ekologii biomu, weryfikacji litego obrzeża 3D oraz doboru budżetu regionalnego.
 */
final class LakeBasinDiscovery {
	/** Maksymalny łączny budżet wagowy jezior przypadający na pojedynczą komórkę siatki. */
	private static final int GRID_LAKE_BUDGET = 100;
	/** Licznik zalogowanych podsumowań obliczeń siatek jezior (maksymalnie 5 wpisów). */
	private static final AtomicInteger LOGGED_GRID_SUMMARIES = new AtomicInteger(0);
	/** Wartość strażnicza pustego slotu w tablicy odwiedzonych minimów. */
	private static final long EMPTY_MIN_KEY = Long.MIN_VALUE;

	// 4-spójne sąsiedztwo odpowiada fizyce wody w Minecrafcie i zapobiega fałszywym przelewom po przekątnej przez wąskie granie
	/** Przesunięcia X dla 4 sąsiadów ortogonalnych. */
	private static final int[] NEIGHBOR_DX = {1, -1, 0, 0};
	/** Przesunięcia Z dla 4 sąsiadów ortogonalnych. */
	private static final int[] NEIGHBOR_DZ = {0, 0, 1, -1};
	/** Cztery kierunki ortogonalne używane przy schodzeniu w dół stoku (steepest descent). */
	private static final int[][] DESCENT_DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

	private LakeBasinDiscovery() {
	}

	/**
	 * Skanuje topografię pojedynczej komórki siatki {@code (curGx, curGz)}, wyszukuje lokalne minima
	 * terenu, zalewa je metodą 4-spójnego Watershed Priority-Flood, filtruje według reguł ekologii biomu
	 * i weryfikacji pełnego obrzeża 3D, a następnie wybiera końcowy zestaw jezior mieszczący się
	 * w budżecie regionalnym i wymaganych odstępach.
	 */
	static List<LakeBasinData> computeGridLakes(
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long worldSeed,
			int curGx,
			int curGz,
			BasinProfile profile
	) {
		LakeConfig lakeCfg = OutflowConfig.lakes();
		if (!lakeCfg.enabled) {
			return List.of();
		}
		long startNanos = System.nanoTime();
		LakeWaterworksCache.currentWaterworksStatus = profile == BasinProfile.MEGA
				? "Scanning Mega alpine valleys..."
				: "Scanning regional topography...";
		List<LakeBasinData> rawBasins = new ArrayList<>();
		long regionSeed = worldSeed ^ (long) curGx * 341873128712L ^ (long) curGz * 132897987541L;
		RandomSource rand = RandomSource.create(regionSeed);

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(chunkGenerator, heightAccessor, randomState);
		CachingBiomeResolver biomeResolver = CachingBiomeResolver.create(chunkGenerator.getBiomeSource(), randomState);
		int seaLevel = heightSampler.getSeaLevel();
		LakeHeightCache heightCache = new LakeHeightCache(
				profile == BasinProfile.MEGA ? 16384 : 8192,
				profile.cellShift,
				worldSeed,
				seaLevel
		);
		int maxLakeY = heightAccessor.getMaxBuildHeight() - 8;

		// Etap 1: zgrubne próbkowanie wysokości siatki (66x66) i wyznaczenie lokalnych minimów jako kandydatów
		List<int[]> candidates = LakeCandidateScanner.scanCandidates(
				heightAccessor, chunkGenerator, randomState, worldSeed,
				curGx, curGz, profile, heightSampler, heightCache, rand, seaLevel, maxLakeY
		);
		if (candidates.isEmpty()) {
			return List.of();
		}

		int cellShift = profile.cellShift;
		int visitedCap = Integer.highestOneBit(Math.max(16, candidates.size() * 2) - 1) << 1;
		long[] visitedMinima = new long[visitedCap];
		Arrays.fill(visitedMinima, EMPTY_MIN_KEY);
		int visitedMask = visitedCap - 1;
		boolean visitedMinSentinel = false;
		LakeFloodWorkspace ws = new LakeFloodWorkspace(profile);
		int floodRadius = profile.floodRadiusCells;
		int floodSide = profile.floodSide;
		int centerLocalIdx = floodRadius * floodSide + floodRadius;

		// Etap 2: dla każdego kandydata zejście do dna doliny, Priority-Flood i walidacja pełnej niecki
		for (int[] cand : candidates) {
			int curCx = cand[0];
			int curCz = cand[1];
			int curY = cand[2];

			// Zejście najstromszej ścieżki (steepest descent) po siatce komórek do najniższego punktu dna doliny
			for (int iter = 0; iter < profile.maxDescentSteps; iter++) {
				int bestCx = curCx;
				int bestCz = curCz;
				int bestY = curY;
				for (int[] dir : DESCENT_DIRS) {
					int ncx = curCx + dir[0];
					int ncz = curCz + dir[1];
					int ny = heightCache.getCellHeight(ncx, ncz, heightSampler);
					if (ny < bestY) {
						bestY = ny;
						bestCx = ncx;
						bestCz = ncz;
					}
				}
				if (bestY == curY) {
					break;
				}
				curCx = bestCx;
				curCz = bestCz;
				curY = bestY;
			}

			if (curY <= 63 || curY > maxLakeY) {
				continue;
			}

			// Pominięcie powtórzonych minimów, do których zbiegło wiele zgrubnych próbek (O(1) hash set)
			long minKey = ((long) curCx & 0xFFFFFFFFL) | (((long) curCz & 0xFFFFFFFFL) << 32);
			if (minKey == EMPTY_MIN_KEY) {
				if (visitedMinSentinel) {
					continue;
				}
				visitedMinSentinel = true;
			} else {
				int slot = mixKey(minKey) & visitedMask;
				boolean alreadyVisited = false;
				while (true) {
					long k = visitedMinima[slot];
					if (k == minKey) {
						alreadyVisited = true;
						break;
					}
					if (k == EMPTY_MIN_KEY) {
						visitedMinima[slot] = minKey;
						break;
					}
					slot = (slot + 1) & visitedMask;
				}
				if (alreadyVisited) {
					continue;
				}
			}

			// Szybkie pominięcie, jeśli znalezione minimum leży już wewnątrz zaakceptowanej wcześniej niecki
			boolean insideExisting = false;
			for (int i = 0, n = rawBasins.size(); i < n; i++) {
				LakeBasinData ex = rawBasins.get(i);
				int gx = curCx - ex.cellMinX;
				int gz = curCz - ex.cellMinZ;
				if (gx >= 0 && gx < ex.gridW && gz >= 0 && gz < ex.gridH && ex.inBasin[gz * ex.gridW + gx] != 0) {
					insideExisting = true;
					break;
				}
			}
			if (insideExisting) {
				continue;
			}

			// Właściwy 4-spójny Watershed Priority-Flood:
			// Woda podnosi się ponad drobne wewnętrzne progi dna i płynnie łączy podniecki, aż do momentu
			// ucieczki na poziom morza (<= 63) lub granicę okna przeszukiwania. Każda komórka zdjęta z kopca,
			// zanim maxH osiągnie wysokość siodła przelewowego spillY (poppedLevel < spillY), jest w 100% szczelnie zamknięta.
			LakeWaterworksCache.currentWaterworksStatus = "Flood-filling natural basins...";
			ws.reset();
			int baseCx = curCx - floodRadius;
			int baseCz = curCz - floodRadius;
			int stamp = ws.stamp;

			ws.visitedStamp[centerLocalIdx] = stamp;
			ws.localHeights[centerLocalIdx] = (short) curY;
			ws.heapPush(curY, centerLocalIdx);

			int maxH = curY;
			int spillY = -1;
			int poppedCount = 0;

			while (ws.heapSize > 0) {
				long entry = ws.heapPop();
				int h = (int) (entry >>> 20) - LakeFloodWorkspace.HEAP_HEIGHT_BIAS;
				int localIdx = (int) (entry & 0xFFFFFL);

				if (h > maxH) {
					maxH = h;
				}

				// Faktyczna ucieczka wody: osiągnięto poziom morza, krawędź okna lub limit eksploracji
				if (h <= 63) {
					spillY = maxH;
					break;
				}

				int lx = localIdx % floodSide;
				int lz = localIdx / floodSide;
				if (lx == 0 || lx == floodSide - 1 || lz == 0 || lz == floodSide - 1 || poppedCount >= profile.maxExploreCells) {
					spillY = maxH;
					break;
				}

				// Szybkie przerwanie na rozległych płaskich równinach o zerowej głębokości misy
				if (poppedCount >= profile.flatAbortCells && maxH <= curY) {
					spillY = maxH;
					break;
				}

				ws.poppedIdx[poppedCount] = localIdx;
				ws.poppedLevel[poppedCount] = (short) maxH;
				poppedCount++;

				for (int d = 0; d < 4; d++) {
					int nx = lx + NEIGHBOR_DX[d];
					int nz = lz + NEIGHBOR_DZ[d];
					int nIdx = nz * floodSide + nx;
					if (ws.visitedStamp[nIdx] != stamp) {
						ws.visitedStamp[nIdx] = stamp;
						int nh = heightCache.getCellHeight(baseCx + nx, baseCz + nz, heightSampler);
						ws.localHeights[nIdx] = (short) nh;
						ws.heapPush(nh, nIdx);
					}
				}
			}

			if (spillY <= 64 || poppedCount < profile.minBasinCells) {
				continue;
			}

			// Wyznaczenie najniższego punktu dna wewnątrz zamkniętej niecki (poprawnie obsługuje doliny z wieloma zagłębieniami)
			int trueMinY = curY;
			int deepestCx = curCx;
			int deepestCz = curCz;
			for (int k = 0; k < poppedCount; k++) {
				if (ws.poppedLevel[k] >= spillY) {
					break;
				}
				int localIdx = ws.poppedIdx[k];
				int cellH = ws.localHeights[localIdx];
				if (cellH < trueMinY) {
					trueMinY = cellH;
					deepestCx = baseCx + (localIdx % floodSide);
					deepestCz = baseCz + (localIdx / floodSide);
				}
			}

			int rimHeight = spillY - trueMinY;
			if (rimHeight < profile.minRimHeight) {
				continue;
			}

			// Klasyfikacja centralnego biomu w celu nałożenia biomowych reguł ekologii (rozmiar, głębokość, odstępy, rzadkość, budżet)
			int quartShift = cellShift - 2; // 0 dla komórek 4x4, 1 dla komórek 8x8
			int centerQuartX = deepestCx << quartShift;
			int centerQuartZ = deepestCz << quartShift;
			Holder<Biome> centerBiome = biomeResolver.getNoiseBiome(
					centerQuartX,
					Math.max(64, spillY - 1) >> 2,
					centerQuartZ
			);
			BiomeLakeArchetype archetype = BiomeLakeArchetype.classify(centerBiome, Math.max(64, spillY - 1));
			int biomeMinRimHeight = archetype.minRimHeight(profile);
			if (rimHeight < biomeMinRimHeight) {
				continue;
			}

			// Napełnienie aż do naturalnej krawędzi misy: spillY jest w konwencji (surfaceY + 1),
			// więc waterLevel = spillY - 1 licuje się z litym blokiem siodła (100% szczelności i naturalne przelewanie).
			// Jeziora alpejskie / wysokogórskie (przy granicy lodowca) napełniają się pełniej, aby przelewać się na powierzchnię.
			boolean alpineFullRim = (archetype == BiomeLakeArchetype.ALPINE || spillY >= 102);
			int freeboardLimit = alpineFullRim ? Math.max(profile.singleBlockFreeboardMaxRim, 32) : profile.singleBlockFreeboardMaxRim;
			int freeboard = rimHeight <= freeboardLimit ? 1 : 2;
			int scaledMaxDepth = Math.max(2, Math.round(profile.maxLakeDepth * lakeCfg.depthScale));
			int waterLevel = Math.min(trueMinY + scaledMaxDepth, spillY - freeboard);
			if (waterLevel <= 63 || waterLevel <= trueMinY) {
				continue;
			}

			// Jeśli pełna zamknięta niecka przekracza maksymalny rozmiar dla biomu, obniżamy lustro wody do najwyższego szczelnego podpoziomu
			int scaledArchMax = Math.max(profile.minBasinCells, Math.round(archetype.maxCells(profile) * lakeCfg.sizeScale));
			int maxAllowedCells = Math.min(profile.maxExploreCells - 1, Math.max(profile.minBasinCells, Math.round(profile.maxBasinCells * lakeCfg.sizeScale)));
			int effectiveMaxCells = Math.min(maxAllowedCells, scaledArchMax);
			if (poppedCount > effectiveMaxCells && ws.poppedLevel[effectiveMaxCells] <= waterLevel) {
				waterLevel = ws.poppedLevel[effectiveMaxCells] - 1;
				if (waterLevel <= 63 || waterLevel <= trueMinY) {
					continue;
				}
			}
			if (waterLevel - trueMinY < Math.max(1, biomeMinRimHeight - 1)) {
				continue;
			}

			// Zebranie dokładnych spójnych komórek niecki (wszystkie zdjęte komórki spełniające poppedLevel <= waterLevel)
			int basinCount = 0;
			int minLx = floodSide;
			int maxLx = -1;
			int minLz = floodSide;
			int maxLz = -1;
			int minBasinY = trueMinY;
			for (int k = 0; k < poppedCount; k++) {
				if (ws.poppedLevel[k] > waterLevel) {
					break; // poppedLevel jest monotonicznie niemalejące
				}
				int localIdx = ws.poppedIdx[k];
				int lx = localIdx % floodSide;
				int lz = localIdx / floodSide;
				if (lx < minLx) minLx = lx;
				if (lx > maxLx) maxLx = lx;
				if (lz < minLz) minLz = lz;
				if (lz > maxLz) maxLz = lz;
				int cellH = ws.localHeights[localIdx];
				if (cellH < minBasinY) {
					minBasinY = cellH;
				}
				basinCount++;
			}

			int spanX = maxLx - minLx + 1;
			int spanZ = maxLz - minLz + 1;
			int biomeMinCells = archetype.minCells(profile);
			int biomeMinSpan = archetype.minSpanCells(profile);
			if (basinCount < biomeMinCells || spanX < biomeMinSpan || spanZ < biomeMinSpan) {
				continue;
			}

			// Deterministyczny rzut na rzadkość niecki (haszowany po współrzędnych -> 100% spójności na granicach siatek).
			// Rozległe niecki kanionowe w suchych biomach mają podniesioną szansę zachowania, podczas gdy małe kałuże pozostają rzadkie.
			float keepChance = archetype.keepChance(profile);
			if (archetype == BiomeLakeArchetype.ARID
					&& basinCount >= (profile == BasinProfile.MEGA ? 400 : 250)) {
				keepChance = 0.65f;
			}
			if (deterministicBasinRoll(worldSeed, deepestCx, deepestCz) > keepChance) {
				continue;
			}

			// Odrzucenie nisko położonych niecek kolidujących z rzekami poziomu morza, oceanami lub plażami.
			// Wysokie doliny alpejskie (waterLevel > 74, zwłaszcza w Lithosphere) często niosą suchy biom river/frozen_river
			// wzdłuż osi doliny (weirdness ~ 0) bez faktycznej wody — takie doliny dopuszczamy do wypełnienia.
			if (waterLevel <= 74 || minBasinY <= 68) {
				LakeWaterworksCache.currentWaterworksStatus = "Validating basin biomes...";
				if (BiomeLakeArchetype.isDisallowedWaterBiome(centerBiome)) {
					continue;
				}
				int biomeQuartY = waterLevel >> 2;
				boolean disallowedBiome = false;
				int biomeStride = Math.max(1, basinCount / 20);
				for (int k = 0; k < basinCount; k += biomeStride) {
					int localIdx = ws.poppedIdx[k];
					int cx = baseCx + (localIdx % floodSide);
					int cz = baseCz + (localIdx / floodSide);
					if (BiomeLakeArchetype.isDisallowedWaterBiome(biomeResolver, cx << quartShift, biomeQuartY, cz << quartShift)) {
						disallowedBiome = true;
						break;
					}
				}
				if (disallowedBiome) {
					continue;
				}
			}

			// Spakowanie zwartej maski niecki z 1-komórkowym marginesem oraz wczesna eliminacja kolizji
			// przed kosztownym wypełnianiem obrzeża 3D i wyszukiwaniem punktów przelewowych
			int padMinLx = minLx - 1;
			int padMinLz = minLz - 1;
			int gridW = spanX + 2;
			int gridH = spanZ + 2;
			byte[] inBasin = new byte[gridW * gridH];

			for (int k = 0; k < basinCount; k++) {
				int localIdx = ws.poppedIdx[k];
				int gx = (localIdx % floodSide) - padMinLx;
				int gz = (localIdx / floodSide) - padMinLz;
				inBasin[gz * gridW + gx] = 1;
			}

			int cellMinX = baseCx + padMinLx;
			int cellMinZ = baseCz + padMinLz;
			boolean overlaps = false;
			for (int i = 0, n = rawBasins.size(); i < n; i++) {
				if (LakeBasinData.overlapsOrTouches(cellMinX, cellMinZ, gridW, gridH, inBasin, rawBasins.get(i), 1)) {
					overlaps = true;
					break;
				}
			}
			if (overlaps) {
				continue;
			}

			short[] cornerHeights = new short[gridW * gridH];
			for (int gz = 0; gz < gridH; gz++) {
				int localZ = padMinLz + gz;
				int row = gz * gridW;
				for (int gx = 0; gx < gridW; gx++) {
					int localX = padMinLx + gx;
					int localIdx = localZ * floodSide + localX;
					short ch;
					if (ws.visitedStamp[localIdx] == stamp) {
						ch = ws.localHeights[localIdx];
					} else {
						ch = (short) heightCache.getCellHeight(cellMinX + gx, cellMinZ + gz, heightSampler);
					}
					cornerHeights[row + gx] = ch;
				}
			}

			// Walidacja litego obrzeża 3D: odrzuca zapadliska jaskiniowe i nawisy
			if (!LakeRimValidator.hasSolid3DRim(
					cellMinX, cellMinZ, gridW, gridH, inBasin, cornerHeights,
					waterLevel, cellShift, basinCount, profile.largeBasinMaxHollowRimCells, heightSampler
			)) {
				continue;
			}

			// Wyznaczenie dokładnego topologicznego punktu przelewowego (spillover point) na obrzeżu niecki
			LakeSpillPointFinder.SpillPoint spill = RegionProfile.ENABLE_RIVERS
					? LakeSpillPointFinder.findSpillPoint(
							cellMinX, cellMinZ, gridW, gridH, padMinLx, padMinLz, floodSide, cellShift,
							waterLevel, basinCount, poppedCount, ws.poppedIdx, inBasin, cornerHeights,
							heightCache, heightSampler
					)
					: LakeSpillPointFinder.SpillPoint.NONE;

			LakeBasinData basin = new LakeBasinData(
					deepestCx << cellShift,
					deepestCz << cellShift,
					minBasinY,
					waterLevel,
					basinCount,
					cellShift,
					cellMinX,
					cellMinZ,
					gridW,
					gridH,
					Math.max(1, Math.round(archetype.spacingPadCells(profile) * lakeCfg.spacingScale)),
					archetype.budgetCost,
					archetype,
					spill.found(),
					spill.spillX(),
					spill.spillZ(),
					spill.outDx(),
					spill.outDz(),
					inBasin,
					cornerHeights
			);
			rawBasins.add(basin);
		}

		// Etap 3: wybór końcowych jezior według budżetu ważonego biomem i odstępów biomowych
		int effectiveMaxLakes = Math.max(1, Math.round(profile.maxLakesPerGrid * lakeCfg.densityScale));
		int effectiveBudget = Math.max(1, Math.round(GRID_LAKE_BUDGET * lakeCfg.densityScale));
		List<LakeBasinData> results = new ArrayList<>(Math.min(rawBasins.size(), effectiveMaxLakes));
		if (!rawBasins.isEmpty()) {
			rawBasins.sort(LakeBasinData::comparePriority);
			int usedBudget = 0;
			for (int i = 0, n = rawBasins.size(); i < n && results.size() < effectiveMaxLakes; i++) {
				LakeBasinData candidate = rawBasins.get(i);
				if (!results.isEmpty() && usedBudget + candidate.budgetCost > effectiveBudget) {
					continue;
				}
				boolean tooClose = false;
				for (int j = 0, m = results.size(); j < m; j++) {
					LakeBasinData existing = results.get(j);
					int spacingPad = LakeBasinData.effectiveSpacingPad(candidate, existing);
					if (candidate.overlapsOrTouches(existing, spacingPad)) {
						tooClose = true;
						break;
					}
				}
				if (!tooClose) {
					results.add(candidate);
					usedBudget += candidate.budgetCost;
				}
			}
		}

		if (LOGGED_GRID_SUMMARIES.get() < 5 && LOGGED_GRID_SUMMARIES.getAndIncrement() < 5) {
			int maxCells = 0;
			for (int i = 0, n = results.size(); i < n; i++) {
				maxCells = Math.max(maxCells, results.get(i).basinCellCount);
			}
			int cellArea = profile.cellSize * profile.cellSize;
			long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
			Outflow.LOGGER.info(
					"[Outflow] Grid ({}, {}) [{}]: kept {} of {} natural basins (largest ~{} blocks^2) in {} ms.",
					curGx, curGz, profile, results.size(), rawBasins.size(), maxCells * cellArea, elapsedMs
			);
		}

		return results.isEmpty() ? List.of() : results;
	}

	/** Szybka funkcja mieszająca MurmurHash3 (64 -> 32 bit) dla kluczy odwiedzonych minimów. */
	private static int mixKey(long z) {
		z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
		z = (z ^ (z >>> 33)) * 0xc4ceb9fe1a85ec53L;
		return (int) (z ^ (z >>> 33));
	}

	/**
	 * Wylicza deterministyczną wartość z przedziału {@code [0, 1)} na podstawie ziarna świata
	 * i współrzędnych najgłębszej komórki niecki (zapewnia spójność na granicach siatek).
	 */
	private static float deterministicBasinRoll(long worldSeed, int deepestCx, int deepestCz) {
		long h = worldSeed
				^ ((long) deepestCx * 0x9E3779B97F4A7C15L)
				^ ((long) deepestCz * 0xBF58476D1CE4E5B9L);
		h ^= h >>> 30;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 27;
		h *= 0x94D049BB133111EBL;
		h ^= h >>> 31;
		return ((h >>> 40) & 0xFFFFFFL) / (float) (1 << 24);
	}
}
