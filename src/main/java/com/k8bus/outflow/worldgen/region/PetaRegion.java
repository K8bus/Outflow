package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.feature.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;

/**
 * Poziom 0 — Kontynentalny router zlewni ({@code 32768x32768} w Vanilla, {@code 65536x65536} w Lithosphere).
 *
 * <p>Pełni wyłącznie rolę lekkiej warstwy 2D dla wielotysięcznych dorzeczy przekraczających granice
 * {@link MegaRegion}:
 * <ul>
 *   <li>stosuje podpróbkowanie {@code 2x2} (min-pooling wysokości 2D) w każdej komórce Peta, aby nie gubić
 *       wąskich przełęczy górskich ani cieśnin oceanicznych mimo dużego kroku ({@code 512} / {@code 1024} bloki),</li>
 *   <li>zasiewa ujścia Priority-Flood wyłącznie na prawdziwych oceanach ({@code OCEAN_SINK} lub {@code minY <= seaLevel - 3})
 *       oraz zewnętrznym halo — płaskie niziny przybrzeżne {@code Y=63/64} nie przerywają biegu rzek,</li>
 *   <li>wyodrębnia deterministyczne portale graniczne {@link BoundaryPortal} na wspólnych krawędziach
 *       {@code Mega ↔ Mega} z ciągłym, nieobciętym przepływem kontynentalnym ({@code waterFlux}, {@code iceFlux}).</li>
 * </ul>
 */
public final class PetaRegion {
	/** Przesunięcia X dla 8 sąsiadów D8. */
	private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	/** Przesunięcia Z dla 8 sąsiadów D8. */
	private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
	/** Przesunięcie wysokości zapewniające nieujemny klucz w kopcu binarnym. */
	private static final int HEAP_HEIGHT_BIAS = 4096;

	/** Pamięć podręczna regionów Peta z deduplikacją single-flight. */
	private static final Cache<PetaCacheKey, CompletableFuture<PetaRegion>> CACHE = CacheBuilder.newBuilder()
			.maximumSize(16L)
			.concurrencyLevel(16)
			.build();
	/** Ograniczenie liczby logów diagnostycznych do pierwszych 3 regionów Peta. */
	private static final AtomicInteger LOGGED_SUMMARIES = new AtomicInteger(0);

	/** Klucz pamięci podręcznej regionu Peta. */
	private record PetaCacheKey(long seed, int petaX, int petaZ, RegionProfile profile) {
	}

	/** Współrzędna X regionu Peta. */
	public final int petaX;
	/** Współrzędna Z regionu Peta. */
	public final int petaZ;
	/** Aktywny profil skali. */
	public final RegionProfile profile;
	/** Minimalna współrzędna X bloku świata należąca do rdzenia regionu Peta. */
	public final int minBlockX;
	/** Minimalna współrzędna Z bloku świata należąca do rdzenia regionu Peta. */
	public final int minBlockZ;
	/** Poziom morza w danym wymiarze. */
	public final int seaLevel;
	/** Długość boku poszerzonej siatki Peta (rdzeń + obustronne halo). */
	public final int side;
	/** Szerokość marginesu halo w komórkach. */
	public final int halo;

	/** Minimalna wysokość 2D (min-pooling 2x2) w każdej komórce Peta. */
	private final short[] minPrelimY;
	/** Wysokość po wypełnieniu depresji Priority-Flood. */
	private final short[] filledY;
	/** Zakodowany identyfikator {@link CryoRegime#id}. */
	private final byte[] regime;
	/** Indeks komórki docelowej D8 ({@code -1} dla ujść oceanicznych/brzegowych). */
	private final int[] flowTo;
	/** Skumulowany kontynentalny strumień wody (w jednostkach komórek Peta). */
	private final float[] waterFlux;
	/** Skumulowany kontynentalny strumień lodu (w jednostkach komórek Peta). */
	private final float[] iceFlux;
	/** Niemutowalne listy portali granicznych dla każdego podrzędnego {@link MegaRegion}. */
	private final List<BoundaryPortal>[] megaPortals;

	/** Łączna liczba kontynentalnych portali rzecznych na krawędziach Mega↔Mega. */
	public final int totalMegaRiverPortals;
	/** Łączna liczba kontynentalnych portali lodowcowych na krawędziach Mega↔Mega. */
	public final int totalMegaGlacierPortals;
	/** Liczba komórek oceanicznych wykrytych w tym regionie Peta. */
	public final int oceanCellCount;
	/** Maksymalny strumień wody (w jednostkach komórek Peta). */
	public final float maxWaterFlux;
	/** Maksymalny strumień lodu (w jednostkach komórek Peta). */
	public final float maxIceFlux;
	/** Czas obliczenia regionu Peta w nanosekundach. */
	public final long computeNanos;

	private PetaRegion(
			int petaX,
			int petaZ,
			RegionProfile profile,
			int seaLevel,
			short[] minPrelimY,
			short[] filledY,
			byte[] regime,
			int[] flowTo,
			float[] waterFlux,
			float[] iceFlux,
			List<BoundaryPortal>[] megaPortals,
			int totalMegaRiverPortals,
			int totalMegaGlacierPortals,
			int oceanCellCount,
			float maxWaterFlux,
			float maxIceFlux,
			long computeNanos
	) {
		this.petaX = petaX;
		this.petaZ = petaZ;
		this.profile = profile;
		this.minBlockX = profile.petaMinBlock(petaX);
		this.minBlockZ = profile.petaMinBlock(petaZ);
		this.seaLevel = seaLevel;
		this.side = profile.petaPaddedCells;
		this.halo = profile.petaHaloCells;
		this.minPrelimY = minPrelimY;
		this.filledY = filledY;
		this.regime = regime;
		this.flowTo = flowTo;
		this.waterFlux = waterFlux;
		this.iceFlux = iceFlux;
		this.megaPortals = megaPortals;
		this.totalMegaRiverPortals = totalMegaRiverPortals;
		this.totalMegaGlacierPortals = totalMegaGlacierPortals;
		this.oceanCellCount = oceanCellCount;
		this.maxWaterFlux = maxWaterFlux;
		this.maxIceFlux = maxIceFlux;
		this.computeNanos = computeNanos;
	}

	/** Pobiera z pamięci podręcznej lub jednokrotnie oblicza {@link PetaRegion}. */
	public static PetaRegion getOrCompute(RegionPos.RegionContext ctx, int petaX, int petaZ) {
		PetaCacheKey key = new PetaCacheKey(ctx.worldSeed(), petaX, petaZ, ctx.profile());
		CompletableFuture<PetaRegion> existing = CACHE.getIfPresent(key);
		if (existing != null) {
			return existing.join();
		}

		CompletableFuture<PetaRegion> created = new CompletableFuture<>();
		CompletableFuture<PetaRegion> racer = CACHE.asMap().putIfAbsent(key, created);
		if (racer != null) {
			return racer.join();
		}

		AlpineTarnFeature.calculatingWaterworks.incrementAndGet();
		AlpineTarnFeature.lastCalculationTime = System.currentTimeMillis();
		AlpineTarnFeature.currentWaterworksStatus = "Routing continental basins...";
		try {
			PetaRegion computed = compute(ctx, petaX, petaZ);
			created.complete(computed);
			return computed;
		} catch (Throwable t) {
			CACHE.invalidate(key);
			created.completeExceptionally(t);
			throw t;
		} finally {
			AlpineTarnFeature.calculatingWaterworks.decrementAndGet();
		}
	}

	/** Czyści pamięć podręczną wszystkich regionów Peta. */
	public static void clearCache() {
		CACHE.invalidateAll();
	}

	/** Przelicza współrzędne bloku na płaski indeks komórki w siatce Peta. */
	public int cellIndexForBlock(int blockX, int blockZ) {
		int cx = ((blockX - minBlockX) >> profile.petaCellShift) + halo;
		int cz = ((blockZ - minBlockZ) >> profile.petaCellShift) + halo;
		cx = Math.max(0, Math.min(side - 1, cx));
		cz = Math.max(0, Math.min(side - 1, cz));
		return cz * side + cx;
	}

	/** Próbkuje minimalną wysokość 2D terenu w punkcie {@code (blockX, blockZ)}. */
	public int sampleMinPrelimY(int blockX, int blockZ) {
		return minPrelimY[cellIndexForBlock(blockX, blockZ)];
	}

	/** Próbkuje wysokość po wypełnieniu depresji w punkcie {@code (blockX, blockZ)}. */
	public int sampleFilledY(int blockX, int blockZ) {
		return filledY[cellIndexForBlock(blockX, blockZ)];
	}

	/** Próbkuje reżim {@link CryoRegime} na poziomie kontynentalnym. */
	public CryoRegime sampleCryoRegime(int blockX, int blockZ) {
		return CryoRegime.byId(regime[cellIndexForBlock(blockX, blockZ)]);
	}

	/** Próbkuje kontynentalny strumień wody (w jednostkach komórek Mega dla spójności skali). */
	public float sampleContinentalWaterFluxInMegaUnits(int blockX, int blockZ) {
		return waterFlux[cellIndexForBlock(blockX, blockZ)] * profile.megaCellsPerPetaCellArea;
	}

	/** Zwraca niemutowalną listę portali kontynentalnych dla podrzędnego {@link MegaRegion}. */
	public List<BoundaryPortal> getPortalsForMega(int megaX, int megaZ) {
		if (profile.megaToPeta(megaX) != petaX || profile.megaToPeta(megaZ) != petaZ) {
			return List.of();
		}
		return megaPortals[profile.megaLocalIndexInPeta(megaX, megaZ)];
	}

	private static PetaRegion compute(RegionPos.RegionContext ctx, int petaX, int petaZ) {
		long startNanos = System.nanoTime();
		RegionProfile profile = ctx.profile();
		int side = profile.petaPaddedCells;
		int area = side * side;
		int halo = profile.petaHaloCells;
		int cellShift = profile.petaCellShift;
		int cellSize = profile.petaCellSize;
		int q1 = cellSize >> 2;
		int q3 = (cellSize * 3) >> 2;
		int minBlockX = profile.petaMinBlock(petaX);
		int minBlockZ = profile.petaMinBlock(petaZ);

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		BiomeResolver biomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
		int seaLevel = heightSampler.getSeaLevel();
		int oceanFloorThreshold = seaLevel - 3;

		short[] minPrelimY = new short[area];
		short[] meanPrelimY = new short[area];
		short[] filledY = new short[area];
		byte[] regime = new byte[area];
		boolean[] hasOceanSubSample = new boolean[area];
		float[] localWaterYield = new float[area];
		float[] localIceYield = new float[area];

		// Etap 1: Min-pooling 2x2 wysokości 2D oraz detekcja wąskich przesmyków i prawdziwych oceanów
		for (int pz = 0; pz < side; pz++) {
			int cellMinZ = minBlockZ + ((pz - halo) << cellShift);
			int row = pz * side;
			for (int px = 0; px < side; px++) {
				int cellMinX = minBlockX + ((px - halo) << cellShift);
				int idx = row + px;

				int h00 = heightSampler.samplePrelimHeight(cellMinX + q1, cellMinZ + q1);
				int h10 = heightSampler.samplePrelimHeight(cellMinX + q3, cellMinZ + q1);
				int h01 = heightSampler.samplePrelimHeight(cellMinX + q1, cellMinZ + q3);
				int h11 = heightSampler.samplePrelimHeight(cellMinX + q3, cellMinZ + q3);

				int minH = Math.min(Math.min(h00, h10), Math.min(h01, h11));
				int avgH = (h00 + h10 + h01 + h11) >> 2;
				minPrelimY[idx] = (short) minH;
				meanPrelimY[idx] = (short) avgH;

				if (minH <= oceanFloorThreshold) {
					hasOceanSubSample[idx] = true;
				}
			}
		}

		// Etap 2: Klasyfikacja CryoRegime i wyznaczenie kontynentalnego zasilania opadami/lodem
		int oceanCellCount = 0;
		for (int pz = 0; pz < side; pz++) {
			int wz = minBlockZ + ((pz - halo) << cellShift) + (cellSize >> 1);
			int row = pz * side;
			for (int px = 0; px < side; px++) {
				int idx = row + px;
				int h = minPrelimY[idx];
				int avgH = meanPrelimY[idx];
				int relief = Math.abs(avgH - h);
				if (px > 0) relief = Math.max(relief, Math.abs(avgH - meanPrelimY[idx - 1]));
				if (px + 1 < side) relief = Math.max(relief, Math.abs(avgH - meanPrelimY[idx + 1]));
				if (pz > 0) relief = Math.max(relief, Math.abs(avgH - meanPrelimY[idx - side]));
				if (pz + 1 < side) relief = Math.max(relief, Math.abs(avgH - meanPrelimY[idx + side]));

				int wx = minBlockX + ((px - halo) << cellShift) + (cellSize >> 1);
				Holder<Biome> biome = biomeResolver.getNoiseBiome(wx >> 2, Math.max(seaLevel, avgH) >> 2, wz >> 2);
				boolean isOceanBiome = biome != null && (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_DEEP_OCEAN));
				CryoRegime r;
				if (isOceanBiome || hasOceanSubSample[idx]) {
					r = CryoRegime.OCEAN_SINK;
					oceanCellCount++;
				} else {
					r = CryoRegime.classify(biome, Math.max(seaLevel, avgH), relief, seaLevel);
					// Płaskie niziny przybrzeżne Y=63/64 nie są oceanem — klasyfikujemy je jako LIQUID/ICE_SHOVE_PLAINS
					if (r == CryoRegime.OCEAN_SINK) {
						r = CryoRegime.LIQUID;
					}
				}
				regime[idx] = r.id;

				switch (r) {
					case OCEAN_SINK -> {
						localWaterYield[idx] = 0.0f;
						localIceYield[idx] = 0.0f;
					}
					case LIQUID -> {
						boolean dry = biome != null && !biome.value().hasPrecipitation();
						localWaterYield[idx] = dry ? 0.25f : 1.0f;
						localIceYield[idx] = 0.0f;
					}
					case ALPINE_MIXED -> {
						localWaterYield[idx] = 1.15f;
						localIceYield[idx] = avgH >= seaLevel + 52 ? 0.85f : 0.30f;
					}
					case GLACIAL_WALL -> {
						localWaterYield[idx] = 0.25f;
						localIceYield[idx] = 1.80f + Math.max(0.0f, (avgH - seaLevel) * 0.008f);
					}
					case ICE_SHOVE_PLAINS -> {
						localWaterYield[idx] = 0.70f;
						localIceYield[idx] = 1.10f;
					}
				}
			}
		}

		// Etap 3: Priority-Flood Barnesa — zasiewane WYŁĄCZNIE krawędzie zewnętrzne i prawdziwe oceany OCEAN_SINK
		int[] flowTo = new int[area];
		Arrays.fill(flowTo, -1);
		boolean[] visited = new boolean[area];
		int[] popOrder = new int[area];
		int popCount = 0;

		MinLongHeap heap = new MinLongHeap(area + 1);
		for (int pz = 0; pz < side; pz++) {
			int row = pz * side;
			boolean edgeZ = (pz == 0 || pz == side - 1);
			for (int px = 0; px < side; px++) {
				int idx = row + px;
				boolean edge = edgeZ || px == 0 || px == side - 1;
				boolean trueOcean = regime[idx] == CryoRegime.OCEAN_SINK.id;
				if (edge || trueOcean) {
					visited[idx] = true;
					// Oceany dostają niższy priorytet bazowy (seaLevel - 2), aby rzeki wolały uchodzić do oceanów niż krawędzi
					short seedH = trueOcean
							? (short) (seaLevel - 2)
							: (short) Math.max(seaLevel, minPrelimY[idx]);
					filledY[idx] = seedH;
					heap.push(packHeap(seedH, idx));
				}
			}
		}

		while (heap.size > 0) {
			long entry = heap.pop();
			int uFilled = unpackHeight(entry);
			int u = unpackIdx(entry);
			popOrder[popCount++] = u;

			int ux = u % side;
			int uz = u / side;
			for (int d = 0; d < 8; d++) {
				int vx = ux + DX8[d];
				int vz = uz + DZ8[d];
				if (vx < 0 || vx >= side || vz < 0 || vz >= side) {
					continue;
				}
				int v = vz * side + vx;
				if (visited[v]) {
					continue;
				}
				visited[v] = true;
				int vElev = Math.max(seaLevel - 1, minPrelimY[v]);
				int vFilled = Math.max(vElev, uFilled);
				filledY[v] = (short) vFilled;
				flowTo[v] = u;
				heap.push(packHeap(vFilled, v));
			}
		}

		// Etap 4: Odwrotna akumulacja topologiczna kontynentalnych strumieni waterFlux i iceFlux
		float[] waterFlux = new float[area];
		float[] iceFlux = new float[area];
		float maxWaterFlux = 0.0f;
		float maxIceFlux = 0.0f;

		for (int i = popCount - 1; i >= 0; i--) {
			int v = popOrder[i];
			float wf = waterFlux[v] + localWaterYield[v];
			float icf = iceFlux[v] + localIceYield[v];
			waterFlux[v] = wf;
			iceFlux[v] = icf;
			if (wf > maxWaterFlux) maxWaterFlux = wf;
			if (icf > maxIceFlux) maxIceFlux = icf;

			int u = flowTo[v];
			if (u < 0) {
				continue;
			}
			waterFlux[u] += wf;
			CryoRegime targetRegime = CryoRegime.byId(regime[u]);
			if (targetRegime == CryoRegime.GLACIAL_WALL || targetRegime == CryoRegime.ICE_SHOVE_PLAINS) {
				iceFlux[u] += icf * 0.96f;
			} else if (targetRegime == CryoRegime.ALPINE_MIXED) {
				iceFlux[u] += icf * 0.65f;
				waterFlux[u] += icf * 0.35f;
			} else {
				waterFlux[u] += icf;
			}
		}

		// Etap 5: Ekstrakcja deterministycznych portali na wspólnych krawędziach Mega↔Mega
		int megaAxis = profile.megasPerPetaAxis;
		int megaCount = megaAxis * megaAxis;
		@SuppressWarnings("unchecked")
		List<BoundaryPortal>[] portalBuckets = new List[megaCount];
		for (int i = 0; i < megaCount; i++) {
			portalBuckets[i] = new ArrayList<>(4);
		}

		int baseMegaX = petaX << profile.megasPerPetaShift;
		int baseMegaZ = petaZ << profile.megasPerPetaShift;
		int[] portalCounts = extractMegaPortals(
				profile, minBlockX, minBlockZ, baseMegaX, baseMegaZ,
				side, halo, flowTo, regime, waterFlux, iceFlux,
				heightSampler, portalBuckets
		);

		@SuppressWarnings("unchecked")
		List<BoundaryPortal>[] immutablePortals = new List[megaCount];
		for (int i = 0; i < megaCount; i++) {
			immutablePortals[i] = portalBuckets[i].isEmpty()
					? List.of()
					: Collections.unmodifiableList(portalBuckets[i]);
		}

		long elapsed = System.nanoTime() - startNanos;
		PetaRegion result = new PetaRegion(
				petaX, petaZ, profile, seaLevel,
				minPrelimY, filledY, regime, flowTo, waterFlux, iceFlux,
				immutablePortals, portalCounts[0], portalCounts[1],
				oceanCellCount, maxWaterFlux, maxIceFlux, elapsed
		);

		if (LOGGED_SUMMARIES.get() < 3 && LOGGED_SUMMARIES.getAndIncrement() < 3) {
			Outflow.LOGGER.info(
					"[Outflow] PetaRegion ({}, {}) [{}] computed in {} ms — megaRiverPortals={}, megaGlacierPortals={}, oceanCells={}, maxWaterFlux={}",
					petaX, petaZ, profile.name(),
					String.format("%.2f", elapsed / 1_000_000.0),
					portalCounts[0], portalCounts[1], oceanCellCount,
					String.format("%.1f", maxWaterFlux)
			);
		}
		return result;
	}

	/**
	 * Wyodrębnia deterministyczne pary portali granicznych na krawędziach sąsiednich {@link MegaRegion},
	 * przeliczając kontynentalny strumień z jednostek komórek Peta na jednostki komórek Mega.
	 */
	private static int[] extractMegaPortals(
			RegionProfile profile,
			int minBlockX,
			int minBlockZ,
			int baseMegaX,
			int baseMegaZ,
			int side,
			int halo,
			int[] flowTo,
			byte[] regime,
			float[] waterFlux,
			float[] iceFlux,
			FastHeightSampler heightSampler,
			List<BoundaryPortal>[] portalBuckets
	) {
		int megaAxis = profile.megasPerPetaAxis;
		int cellShift = profile.petaCellShift;
		int halfCell = profile.petaCellSize >> 1;
		int mergeDist = profile.petaCellSize + (profile.petaCellSize >> 1);
		float fluxScaleToMega = profile.megaCellsPerPetaCellArea;

		List<RawCrossing> candidates = new ArrayList<>(64);
		int minP = Math.max(0, halo - 1);
		int maxP = Math.min(side - 1, halo + profile.petaCoreCells);

		for (int pz = minP; pz <= maxP; pz++) {
			int wzV = minBlockZ + ((pz - halo) << cellShift) + halfCell;
			int row = pz * side;
			for (int px = minP; px <= maxP; px++) {
				int v = row + px;
				int u = flowTo[v];
				if (u < 0) {
					continue;
				}
				float wf = waterFlux[v];
				float icf = iceFlux[v];
				boolean river = wf >= profile.minPetaRiverPortalFlux && regime[v] != CryoRegime.OCEAN_SINK.id;
				boolean glacier = icf >= profile.minPetaGlacierPortalFlux && CryoRegime.byId(regime[v]).isGlacial();
				if (!river && !glacier) {
					continue;
				}

				int wxV = minBlockX + ((px - halo) << cellShift) + halfCell;
				int ux = u % side;
				int uz = u / side;
				int wxU = minBlockX + ((ux - halo) << cellShift) + halfCell;
				int wzU = minBlockZ + ((uz - halo) << cellShift) + halfCell;

				int mxV = profile.blockToMega(wxV);
				int mzV = profile.blockToMega(wzV);
				int mxU = profile.blockToMega(wxU);
				int mzU = profile.blockToMega(wzU);
				if (mxV == mxU && mzV == mzU) {
					continue;
				}

				boolean vInPeta = mxV >= baseMegaX && mxV < baseMegaX + megaAxis
						&& mzV >= baseMegaZ && mzV < baseMegaZ + megaAxis;
				boolean uInPeta = mxU >= baseMegaX && mxU < baseMegaX + megaAxis
						&& mzU >= baseMegaZ && mzU < baseMegaZ + megaAxis;
				if (!vInPeta && !uInPeta) {
					continue;
				}

				int dmx = mxU - mxV;
				int dmz = mzU - mzV;
				float dx = wxU - wxV;
				float dz = wzU - wzV;
				float len = (float) Math.hypot(dx, dz);
				float dirX = len > 1.0e-4f ? dx / len : dmx;
				float dirZ = len > 1.0e-4f ? dz / len : dmz;

				BoundaryPortal.EdgeSide outSide;
				int crossX;
				int crossZ;
				int dstMx;
				int dstMz;
				if (dmx != 0 && (dmz == 0 || Math.abs(dx) >= Math.abs(dz))) {
					outSide = dmx > 0 ? BoundaryPortal.EdgeSide.EAST : BoundaryPortal.EdgeSide.WEST;
					int borderMegaX = dmx > 0 ? mxV + 1 : mxV;
					crossX = profile.megaMinBlock(borderMegaX);
					int edgeMinZ = profile.megaMinBlock(mzV);
					int rawZ = Math.max(edgeMinZ + profile.megaCellSize, Math.min(edgeMinZ + profile.megaSize - profile.megaCellSize, (wzV + wzU) >> 1));
					// Wyszukaj lokalnie najniższą dolinę wzdłuż krawędzi (5 próbek co megaCellSize), aby uniknąć aliasingu przełęczy
					crossZ = snapToLowestValleyOnEdge(heightSampler, crossX, rawZ, false, profile.megaCellSize, edgeMinZ, edgeMinZ + profile.megaSize - 1);
					dstMx = mxV + (dmx > 0 ? 1 : -1);
					dstMz = mzV;
				} else {
					outSide = dmz > 0 ? BoundaryPortal.EdgeSide.SOUTH : BoundaryPortal.EdgeSide.NORTH;
					int borderMegaZ = dmz > 0 ? mzV + 1 : mzV;
					int edgeMinX = profile.megaMinBlock(mxV);
					int rawX = Math.max(edgeMinX + profile.megaCellSize, Math.min(edgeMinX + profile.megaSize - profile.megaCellSize, (wxV + wxU) >> 1));
					crossZ = profile.megaMinBlock(borderMegaZ);
					crossX = snapToLowestValleyOnEdge(heightSampler, rawX, crossZ, true, profile.megaCellSize, edgeMinX, edgeMinX + profile.megaSize - 1);
					dstMx = mxV;
					dstMz = mzV + (dmz > 0 ? 1 : -1);
				}

				int corridorId = (int) mix64(((long) crossX << 32) ^ (crossZ & 0xFFFFFFFFL) ^ 0x50455441L);
				float scaledWf = wf * fluxScaleToMega;
				float scaledIcf = icf * fluxScaleToMega;
				if (river) {
					candidates.add(new RawCrossing(
							BoundaryPortal.PortalKind.RIVER, outSide,
							mxV, mzV, dstMx, dstMz, crossX, crossZ, scaledWf, scaledIcf, dirX, dirZ, corridorId
					));
				}
				if (glacier) {
					candidates.add(new RawCrossing(
							BoundaryPortal.PortalKind.GLACIER_FLOW, outSide,
							mxV, mzV, dstMx, dstMz, crossX, crossZ, scaledWf, scaledIcf, dirX, dirZ, corridorId ^ 0x474C4143
					));
				}
			}
		}

		candidates.sort((a, b) -> Float.compare(b.primaryFlux(), a.primaryFlux()));

		List<RawCrossing> accepted = new ArrayList<>(candidates.size());
		for (int i = 0, n = candidates.size(); i < n; i++) {
			RawCrossing c = candidates.get(i);
			boolean duplicate = false;
			for (int j = 0, m = accepted.size(); j < m; j++) {
				RawCrossing ex = accepted.get(j);
				if (ex.kind != c.kind) continue;
				if (!sameSharedEdge(ex, c)) continue;
				int dist = Math.abs(ex.crossX - c.crossX) + Math.abs(ex.crossZ - c.crossZ);
				if (dist <= mergeDist) {
					duplicate = true;
					break;
				}
			}
			if (!duplicate) {
				accepted.add(c);
			}
		}

		int riverPortalCount = 0;
		int glacierPortalCount = 0;
		for (int i = 0, n = accepted.size(); i < n; i++) {
			RawCrossing c = accepted.get(i);
			int exactY = heightSampler.samplePrelimHeight(c.crossX, c.crossZ);
			BoundaryPortal outgoing = new BoundaryPortal(
					c.kind, c.outSide, true,
					c.crossX, c.crossZ, exactY,
					c.waterFlux, c.iceFlux, c.dirX, c.dirZ, c.corridorId
			);
			BoundaryPortal incoming = new BoundaryPortal(
					c.kind, c.outSide.opposite(), false,
					c.crossX, c.crossZ, exactY,
					c.waterFlux, c.iceFlux, c.dirX, c.dirZ, c.corridorId
			);

			if (c.srcMx >= baseMegaX && c.srcMx < baseMegaX + megaAxis
					&& c.srcMz >= baseMegaZ && c.srcMz < baseMegaZ + megaAxis) {
				portalBuckets[profile.megaLocalIndexInPeta(c.srcMx, c.srcMz)].add(outgoing);
			}
			if (c.dstMx >= baseMegaX && c.dstMx < baseMegaX + megaAxis
					&& c.dstMz >= baseMegaZ && c.dstMz < baseMegaZ + megaAxis) {
				portalBuckets[profile.megaLocalIndexInPeta(c.dstMx, c.dstMz)].add(incoming);
			}

			if (c.kind == BoundaryPortal.PortalKind.RIVER) {
				riverPortalCount++;
			} else {
				glacierPortalCount++;
			}
		}

		return new int[]{riverPortalCount, glacierPortalCount};
	}

	/**
	 * Przesuwa punkt portalu Peta wzdłuż wspólnej krawędzi Mega↔Mega do lokalnego minimum wysokości 2D
	 * (w oknie ±3 komórek Mega), eliminując aliasing gruboziarnistej siatki Peta na wąskich dolinach.
	 */
	private static int snapToLowestValleyOnEdge(
			FastHeightSampler heightSampler,
			int baseX,
			int baseZ,
			boolean varyX,
			int step,
			int minCoord,
			int maxCoord
	) {
		int bestCoord = varyX ? baseX : baseZ;
		int bestH = Integer.MAX_VALUE;
		for (int k = -3; k <= 3; k++) {
			int cand = Math.max(minCoord, Math.min(maxCoord, (varyX ? baseX : baseZ) + k * step));
			int h = varyX
					? heightSampler.samplePrelimHeight(cand, baseZ)
					: heightSampler.samplePrelimHeight(baseX, cand);
			if (h < bestH) {
				bestH = h;
				bestCoord = cand;
			}
		}
		return bestCoord;
	}

	private static boolean sameSharedEdge(RawCrossing a, RawCrossing b) {
		return (a.srcMx == b.srcMx && a.srcMz == b.srcMz && a.dstMx == b.dstMx && a.dstMz == b.dstMz)
				|| (a.srcMx == b.dstMx && a.srcMz == b.dstMz && a.dstMx == b.srcMx && a.dstMz == b.srcMz);
	}

	private record RawCrossing(
			BoundaryPortal.PortalKind kind,
			BoundaryPortal.EdgeSide outSide,
			int srcMx,
			int srcMz,
			int dstMx,
			int dstMz,
			int crossX,
			int crossZ,
			float waterFlux,
			float iceFlux,
			float dirX,
			float dirZ,
			int corridorId
	) {
		float primaryFlux() {
			return kind == BoundaryPortal.PortalKind.RIVER ? waterFlux : iceFlux;
		}
	}

	private static long packHeap(int height, int idx) {
		return ((long) (height + HEAP_HEIGHT_BIAS) << 20) | (idx & 0xFFFFFL);
	}

	private static int unpackHeight(long entry) {
		return (int) (entry >>> 20) - HEAP_HEIGHT_BIAS;
	}

	private static int unpackIdx(long entry) {
		return (int) (entry & 0xFFFFFL);
	}

	private static long mix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}

	private static final class MinLongHeap {
		private long[] data;
		int size;

		MinLongHeap(int capacity) {
			this.data = new long[Math.max(16, capacity)];
		}

		void push(long value) {
			int i = size++;
			if (i == data.length) {
				data = Arrays.copyOf(data, data.length << 1);
			}
			while (i > 0) {
				int p = (i - 1) >>> 1;
				if (data[p] <= value) {
					break;
				}
				data[i] = data[p];
				i = p;
			}
			data[i] = value;
		}

		long pop() {
			long result = data[0];
			int n = --size;
			if (n > 0) {
				long val = data[n];
				int i = 0;
				int half = n >>> 1;
				while (i < half) {
					int c = (i << 1) + 1;
					int r = c + 1;
					if (r < n && data[r] < data[c]) {
						c = r;
					}
					if (val <= data[c]) {
						break;
					}
					data[i] = data[c];
					i = c;
				}
				data[i] = val;
			}
			return result;
		}
	}
}
