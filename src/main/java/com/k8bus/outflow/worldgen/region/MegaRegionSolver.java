package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.util.MinLongHeap;
import com.k8bus.outflow.worldgen.util.ParallelRowExecutor;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import com.k8bus.outflow.worldgen.feature.CachingBiomeResolver;

/**
 * 6-etapowy solver zlewniowy poziomu {@link MegaRegion} z integracją kontynentalnych portali {@link PetaRegion}:
 * próbkowanie 2D, klasyfikacja {@link CryoRegime}, Priority-Flood Barnesa, odwrotna akumulacja D8,
 * wygładzone pole wektorów naporu lodu oraz ekstrakcja portali {@code Macro ↔ Macro}.
 */
final class MegaRegionSolver {
	/** Przesunięcia X dla 8 sąsiadów w modelu spływu D8 (4 kierunki kardynalne + 4 przekątne). */
	private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	/** Przesunięcia Z dla 8 sąsiadów w modelu spływu D8 (4 kierunki kardynalne + 4 przekątne). */
	private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
	/** Przesunięcie (bias) wysokości zapewniające nieujemny klucz podczas pakowania wpisów do kopca binarnego. */
	private static final int HEAP_HEIGHT_BIAS = 4096;
	/** Licznik ograniczający liczbę logów podsumowujących obliczenia MegaRegion do pierwszych 4 regionów. */
	private static final AtomicInteger LOGGED_SUMMARIES = new AtomicInteger(0);

	private MegaRegionSolver() {
	}

	/**
	 * Wykonuje pełny 6-etapowy potok obliczeń poziomu Mega z integracją kontynentalnych portali {@link PetaRegion}.
	 */
	static MegaRegion compute(RegionPos.RegionContext ctx, int megaX, int megaZ) {
		long startNanos = System.nanoTime();
		RegionProfile profile = ctx.profile();
		PetaRegion parentPeta = PetaRegion.getOrCompute(ctx, profile.megaToPeta(megaX), profile.megaToPeta(megaZ));
		List<BoundaryPortal> petaPortals = parentPeta.getPortalsForMega(megaX, megaZ);

		int side = profile.megaPaddedCells;
		int area = side * side;
		int halo = profile.megaHaloCells;
		int cellShift = profile.megaCellShift;
		int halfCell = profile.megaCellSize >> 1;
		int minBlockX = profile.megaMinBlock(megaX);
		int minBlockZ = profile.megaMinBlock(megaZ);

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		int seaLevel = heightSampler.getSeaLevel();
		int oceanFloorThreshold = seaLevel - 3;

		short[] prelimY = new short[area];
		short[] filledY = new short[area];
		byte[] regime = new byte[area];
		float[] localWaterYield = new float[area];
		float[] localIceYield = new float[area];

		int stripes = ParallelRowExecutor.isWorkerThread()
				? 1
				: Math.min(side, Math.max(1, ParallelRowExecutor.workerThreads() + 1));

		// Etap 1: Równoległe próbkowanie wstępnych wysokości 2D na poszerzonej siatce 88x88
		if (stripes <= 1) {
			computePrelimRows(0, side, side, halo, cellShift, halfCell, minBlockX, minBlockZ, heightSampler, prelimY);
		} else {
			ParallelRowExecutor.runParallelRows(stripes, stripe -> {
				int z0 = (stripe * side) / stripes;
				int z1 = ((stripe + 1) * side) / stripes;
				FastHeightSampler stripeSampler = FastHeightSampler.forCurrentThread(
						ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
				);
				computePrelimRows(z0, z1, side, halo, cellShift, halfCell, minBlockX, minBlockZ, stripeSampler, prelimY);
			});
		}

		// Etap 2: Równoległa klasyfikacja CryoRegime oraz wyznaczenie lokalnego dopływu opadów wody i akumulacji lodu
		if (stripes <= 1) {
			CachingBiomeResolver biomeResolver = CachingBiomeResolver.create(ctx.chunkGenerator().getBiomeSource(), ctx.randomState());
			classifyBiomeRows(0, side, side, halo, cellShift, halfCell, minBlockX, minBlockZ, seaLevel,
					biomeResolver, prelimY, regime, localWaterYield, localIceYield);
		} else {
			ParallelRowExecutor.runParallelRows(stripes, stripe -> {
				int z0 = (stripe * side) / stripes;
				int z1 = ((stripe + 1) * side) / stripes;
				CachingBiomeResolver stripeBiome = CachingBiomeResolver.create(ctx.chunkGenerator().getBiomeSource(), ctx.randomState());
				classifyBiomeRows(z0, z1, side, halo, cellShift, halfCell, minBlockX, minBlockZ, seaLevel,
						stripeBiome, prelimY, regime, localWaterYield, localIceYield);
			});
		}

		// Etap 3: Priority-Flood Barnesa — zasiewamy krawędzie zewnętrzne halo, prawdziwe oceany OCEAN_SINK
		// oraz kontynentalne portale wyjściowe z PetaRegion. Płaskie niziny przybrzeżne Y=63/64 NIE są ucinane jako sink!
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
				boolean trueOcean = regime[idx] == CryoRegime.OCEAN_SINK.id || prelimY[idx] <= oceanFloorThreshold;
				if (edge || trueOcean) {
					visited[idx] = true;
					// Prawdziwe oceany dostają priorytet (seaLevel - 2), a zwykłe krawędzie lądowe (seaLevel)
					short seedH = trueOcean
							? (short) (seaLevel - 2)
							: (short) Math.max(seaLevel, prelimY[idx]);
					filledY[idx] = seedH;
					heap.push(packHeap(seedH, idx));
				}
			}
		}

		// Zakotwiczenie kontynentalnych portali WYJŚCIOWYCH z PetaRegion na krawędzi halo, aby rzeki płynęły przez szew Mega↔Mega
		for (int i = 0, n = petaPortals.size(); i < n; i++) {
			BoundaryPortal p = petaPortals.get(i);
			if (!p.outgoing() || p.kind() != BoundaryPortal.PortalKind.RIVER) {
				continue;
			}
			int targetWx = p.blockX() + Math.round(p.flowDirX() * (halo * profile.megaCellSize));
			int targetWz = p.blockZ() + Math.round(p.flowDirZ() * (halo * profile.megaCellSize));
			int cx = Math.max(0, Math.min(side - 1, ((targetWx - minBlockX) >> cellShift) + halo));
			int cz = Math.max(0, Math.min(side - 1, ((targetWz - minBlockZ) >> cellShift) + halo));
			int outIdx = cz * side + cx;
			short portalSeed = (short) (seaLevel - 2);
			if (!visited[outIdx] || portalSeed < filledY[outIdx]) {
				visited[outIdx] = true;
				filledY[outIdx] = portalSeed;
				flowTo[outIdx] = -1;
				heap.push(packHeap(portalSeed, outIdx));
			}
		}

		while (!heap.isEmpty()) {
			long entry = heap.pop();
			int uFilled = unpackHeight(entry);
			int u = unpackIdx(entry);
			if (uFilled > filledY[u]) {
				continue;
			}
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
				int vElev = Math.max(seaLevel - 1, prelimY[v]);
				int vFilled = Math.max(vElev, uFilled);
				filledY[v] = (short) vFilled;
				flowTo[v] = u;
				heap.push(packHeap(vFilled, v));
			}
		}

		// Etap 4: Odwrotna akumulacja topologiczna strumieni waterFlux i iceFlux (z kontynentalnym zastrzykiem z PetaRegion)
		float[] waterFlux = new float[area];
		float[] iceFlux = new float[area];
		float maxWaterFlux = 0.0f;
		float maxIceFlux = 0.0f;

		// Wstrzyknięcie nadwyżki kontynentalnego strumienia dla portali WCHODZĄCYCH z PetaRegion,
		// aby rzeki przekraczające granicę Mega↔Mega zachowały pełną szerokość dorzecza aż do oceanu
		float[] petaInWater = new float[area];
		float[] petaInIce = new float[area];
		for (int i = 0, n = petaPortals.size(); i < n; i++) {
			BoundaryPortal p = petaPortals.get(i);
			if (p.outgoing()) {
				continue;
			}
			int inWx = p.blockX() + Math.round(p.flowDirX() * halfCell);
			int inWz = p.blockZ() + Math.round(p.flowDirZ() * halfCell);
			int cx = Math.max(0, Math.min(side - 1, ((inWx - minBlockX) >> cellShift) + halo));
			int cz = Math.max(0, Math.min(side - 1, ((inWz - minBlockZ) >> cellShift) + halo));
			int inIdx = cz * side + cx;
			if (p.kind() == BoundaryPortal.PortalKind.RIVER) {
				petaInWater[inIdx] = Math.max(petaInWater[inIdx], p.waterFlux());
			} else {
				petaInIce[inIdx] = Math.max(petaInIce[inIdx], p.iceFlux());
			}
		}

		for (int i = popCount - 1; i >= 0; i--) {
			int v = popOrder[i];
			float wf = waterFlux[v] + localWaterYield[v];
			float icf = iceFlux[v] + localIceYield[v];
			// Podnieś lokalny strumień do pełnego poziomu kontynentalnego z Peta (bez podwójnego zliczania halo)
			if (petaInWater[v] > wf) {
				wf = petaInWater[v];
			}
			if (petaInIce[v] > icf) {
				icf = petaInIce[v];
			}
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
				// Częściowe topnienie lodowca w chłodnej strefie alpejskiej zasila rzeki roztopowe
				iceFlux[u] += icf * 0.65f;
				waterFlux[u] += icf * 0.35f;
			} else {
				// Strefa ablacji / czoło cielenia: pozostały lód lodowcowy przechodzi w odpływ wód roztopowych
				waterFlux[u] += icf;
			}
		}

		// Etap 5: Wygładzone regionalne pole wektorów naporu lodu (steruje lodowcami dolinnymi i równinnymi torosami)
		float[] pushDirX = new float[area];
		float[] pushDirZ = new float[area];
		long seedHash = WorldgenMath.mix64(ctx.worldSeed() ^ ((long) megaX * 0x9E3779B97F4A7C15L) ^ ((long) megaZ * 0xBF58476D1CE4E5B9L));
		double windAngle = ((seedHash >>> 40) & 0xFFFFFFL) * (Math.PI * 2.0 / (1 << 24));
		float fallbackWindX = (float) Math.cos(windAngle);
		float fallbackWindZ = (float) Math.sin(windAngle);

		for (int idx = 0; idx < area; idx++) {
			int u = flowTo[idx];
			if (u >= 0) {
				int dx = (u % side) - (idx % side);
				int dz = (u / side) - (idx / side);
				float len = (float) Math.hypot(dx, dz);
				if (len > 1.0e-4f) {
					float weight = 1.0f + Math.min(8.0f, iceFlux[idx] * 0.25f);
					pushDirX[idx] = (dx / len) * weight;
					pushDirZ[idx] = (dz / len) * weight;
					continue;
				}
			}
			pushDirX[idx] = fallbackWindX * 0.5f;
			pushDirZ[idx] = fallbackWindZ * 0.5f;
		}
		smoothAndNormalizeVectorField(pushDirX, pushDirZ, side, fallbackWindX, fallbackWindZ);

		// Etap 6: Ekstrakcja deterministycznych portali granicznych na wszystkich krawędziach podrzędnych Macro
		int macroAxis = profile.macrosPerMegaAxis;
		int macroCount = macroAxis * macroAxis;
		@SuppressWarnings("unchecked")
		List<BoundaryPortal>[] portalBuckets = new List[macroCount];
		for (int i = 0; i < macroCount; i++) {
			portalBuckets[i] = new ArrayList<>(4);
		}

		int baseMacroX = megaX << profile.macrosPerMegaShift;
		int baseMacroZ = megaZ << profile.macrosPerMegaShift;
		int[] portalCounts = MegaPortalExtractor.extractBoundaryPortals(
				profile, minBlockX, minBlockZ, baseMacroX, baseMacroZ,
				side, halo, flowTo, regime, waterFlux, iceFlux,
				heightSampler, portalBuckets
		);

		@SuppressWarnings("unchecked")
		List<BoundaryPortal>[] immutablePortals = new List[macroCount];
		for (int i = 0; i < macroCount; i++) {
			immutablePortals[i] = portalBuckets[i].isEmpty()
					? List.of()
					: Collections.unmodifiableList(portalBuckets[i]);
		}

		long elapsed = System.nanoTime() - startNanos;
		MegaRegion result = new MegaRegion(
				megaX, megaZ, profile, parentPeta, petaPortals, seaLevel,
				prelimY, filledY, regime, flowTo, waterFlux, iceFlux, pushDirX, pushDirZ,
				immutablePortals, portalCounts[0], portalCounts[1], maxWaterFlux, maxIceFlux, elapsed
		);

		if (LOGGED_SUMMARIES.get() < 4 && LOGGED_SUMMARIES.getAndIncrement() < 4) {
			Outflow.LOGGER.info(
					"[Outflow] MegaRegion ({}, {}) [{}] computed in {} ms — petaPortals={}, riverPortals={}, glacierPortals={}, maxWaterFlux={}, maxIceFlux={}",
					megaX, megaZ, profile.name(),
					String.format("%.2f", elapsed / 1_000_000.0),
					petaPortals.size(), portalCounts[0], portalCounts[1],
					String.format("%.1f", maxWaterFlux),
					String.format("%.1f", maxIceFlux)
			);
		}
		return result;
	}

	private static void computePrelimRows(
			int z0,
			int z1,
			int side,
			int halo,
			int cellShift,
			int halfCell,
			int minBlockX,
			int minBlockZ,
			FastHeightSampler heightSampler,
			short[] prelimY
	) {
		for (int pz = z0; pz < z1; pz++) {
			int wz = minBlockZ + ((pz - halo) << cellShift) + halfCell;
			int row = pz * side;
			for (int px = 0; px < side; px++) {
				int wx = minBlockX + ((px - halo) << cellShift) + halfCell;
				prelimY[row + px] = (short) heightSampler.samplePrelimHeight(wx, wz);
			}
		}
	}

	private static void classifyBiomeRows(
			int z0,
			int z1,
			int side,
			int halo,
			int cellShift,
			int halfCell,
			int minBlockX,
			int minBlockZ,
			int seaLevel,
			CachingBiomeResolver biomeResolver,
			short[] prelimY,
			byte[] regime,
			float[] localWaterYield,
			float[] localIceYield
	) {
		for (int pz = z0; pz < z1; pz++) {
			int wz = minBlockZ + ((pz - halo) << cellShift) + halfCell;
			int row = pz * side;
			for (int px = 0; px < side; px++) {
				int idx = row + px;
				int h = prelimY[idx];
				int relief = 0;
				if (px > 0) relief = Math.max(relief, Math.abs(h - prelimY[idx - 1]));
				if (px + 1 < side) relief = Math.max(relief, Math.abs(h - prelimY[idx + 1]));
				if (pz > 0) relief = Math.max(relief, Math.abs(h - prelimY[idx - side]));
				if (pz + 1 < side) relief = Math.max(relief, Math.abs(h - prelimY[idx + side]));

				int wx = minBlockX + ((px - halo) << cellShift) + halfCell;
				Holder<Biome> biome = biomeResolver.getNoiseBiome(wx >> 2, Math.max(seaLevel, h) >> 2, wz >> 2);
				CryoRegime r = CryoRegime.classify(biome, h, relief, seaLevel);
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
						localIceYield[idx] = h >= seaLevel + 56 ? 0.90f : 0.30f;
					}
					case GLACIAL_WALL -> {
						localWaterYield[idx] = 0.20f;
						localIceYield[idx] = 1.85f + Math.max(0.0f, (h - seaLevel) * 0.008f);
					}
					case ICE_SHOVE_PLAINS -> {
						localWaterYield[idx] = 0.70f;
						localIceYield[idx] = 1.15f;
					}
				}
			}
		}
	}

	/**
	 * Dwukrotnie wygładza pole wektorowe filtrem 5-punktowym i normalizuje wektory do długości jednostkowej,
	 * podstawiając kierunek zapasowego wiatru dla wektorów o zanikającej długości.
	 */
	private static void smoothAndNormalizeVectorField(
			float[] vx, float[] vz, int side, float fallbackX, float fallbackZ
	) {
		int area = side * side;
		float[] tmpX = new float[area];
		float[] tmpZ = new float[area];
		for (int pass = 0; pass < 2; pass++) {
			for (int z = 0; z < side; z++) {
				int row = z * side;
				for (int x = 0; x < side; x++) {
					int idx = row + x;
					float sx = vx[idx] * 2.0f;
					float sz = vz[idx] * 2.0f;
					if (x > 0) { sx += vx[idx - 1]; sz += vz[idx - 1]; }
					if (x + 1 < side) { sx += vx[idx + 1]; sz += vz[idx + 1]; }
					if (z > 0) { sx += vx[idx - side]; sz += vz[idx - side]; }
					if (z + 1 < side) { sx += vx[idx + side]; sz += vz[idx + side]; }
					tmpX[idx] = sx;
					tmpZ[idx] = sz;
				}
			}
			System.arraycopy(tmpX, 0, vx, 0, area);
			System.arraycopy(tmpZ, 0, vz, 0, area);
		}
		for (int i = 0; i < area; i++) {
			float len = (float) Math.hypot(vx[i], vz[i]);
			if (len > 1.0e-4f) {
				vx[i] /= len;
				vz[i] /= len;
			} else {
				vx[i] = fallbackX;
				vz[i] = fallbackZ;
			}
		}
	}

	/** Pakuje wysokość (starsze bity) oraz indeks komórki (20 młodszych bitów) w jeden klucz typu {@code long} dla kopca. */
	private static long packHeap(int height, int idx) {
		return ((long) (height + HEAP_HEIGHT_BIAS) << 20) | (idx & 0xFFFFFL);
	}

	/** Odczytuje wysokość zakodowaną w kluczu kopca. */
	private static int unpackHeight(long entry) {
		return (int) (entry >>> 20) - HEAP_HEIGHT_BIAS;
	}

	/** Odczytuje płaski indeks komórki zakodowany w 20 młodszych bitach klucza kopca. */
	private static int unpackIdx(long entry) {
		return (int) (entry & 0xFFFFFL);
	}
}
