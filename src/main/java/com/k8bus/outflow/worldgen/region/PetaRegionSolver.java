package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.util.MinLongHeap;
import com.k8bus.outflow.worldgen.util.ParallelRowExecutor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import com.k8bus.outflow.worldgen.feature.CachingBiomeResolver;

/**
 * 5-etapowy solver kontynentalny poziomu {@link PetaRegion}:
 * min-pooling 2x2 wysokości 2D, klasyfikacja {@link CryoRegime}, Priority-Flood Barnesa,
 * akumulacja strumieni D8 oraz ekstrakcja portali {@code Mega ↔ Mega}.
 */
final class PetaRegionSolver {
	/** Przesunięcia X dla 8 sąsiadów D8. */
	private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	/** Przesunięcia Z dla 8 sąsiadów D8. */
	private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
	/** Przesunięcie wysokości zapewniające nieujemny klucz w kopcu binarnym. */
	private static final int HEAP_HEIGHT_BIAS = 4096;
	/** Ograniczenie liczby logów diagnostycznych do pierwszych 3 regionów Peta. */
	private static final AtomicInteger LOGGED_SUMMARIES = new AtomicInteger(0);

	private PetaRegionSolver() {
	}

	static PetaRegion compute(RegionPos.RegionContext ctx, int petaX, int petaZ) {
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
		int seaLevel = heightSampler.getSeaLevel();
		int oceanFloorThreshold = seaLevel - 3;

		short[] minPrelimY = new short[area];
		short[] meanPrelimY = new short[area];
		short[] filledY = new short[area];
		byte[] regime = new byte[area];
		boolean[] hasOceanSubSample = new boolean[area];
		float[] localWaterYield = new float[area];
		float[] localIceYield = new float[area];

		int stripes = ParallelRowExecutor.isWorkerThread()
				? 1
				: Math.min(side, Math.max(1, ParallelRowExecutor.workerThreads() + 1));

		// Etap 1: Równoległy min-pooling 2x2 wysokości 2D oraz detekcja wąskich przesmyków i prawdziwych oceanów
		if (stripes <= 1) {
			computePrelimRows(0, side, side, halo, cellShift, q1, q3, minBlockX, minBlockZ,
					oceanFloorThreshold, heightSampler, minPrelimY, meanPrelimY, hasOceanSubSample);
		} else {
			ParallelRowExecutor.runParallelRows(stripes, stripe -> {
				int z0 = (stripe * side) / stripes;
				int z1 = ((stripe + 1) * side) / stripes;
				FastHeightSampler stripeSampler = FastHeightSampler.forCurrentThread(
						ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
				);
				computePrelimRows(z0, z1, side, halo, cellShift, q1, q3, minBlockX, minBlockZ,
						oceanFloorThreshold, stripeSampler, minPrelimY, meanPrelimY, hasOceanSubSample);
			});
		}

		// Etap 2: Równoległa klasyfikacja CryoRegime i wyznaczenie kontynentalnego zasilania opadami/lodem
		int oceanCellCount = 0;
		if (stripes <= 1) {
			CachingBiomeResolver biomeResolver = CachingBiomeResolver.create(ctx.chunkGenerator().getBiomeSource(), ctx.randomState());
			oceanCellCount = classifyBiomeRows(0, side, side, halo, cellShift, cellSize, minBlockX, minBlockZ,
					seaLevel, biomeResolver, minPrelimY, meanPrelimY, hasOceanSubSample,
					regime, localWaterYield, localIceYield);
		} else {
			int[] stripeOceanCounts = new int[stripes];
			ParallelRowExecutor.runParallelRows(stripes, stripe -> {
				int z0 = (stripe * side) / stripes;
				int z1 = ((stripe + 1) * side) / stripes;
				CachingBiomeResolver stripeBiome = CachingBiomeResolver.create(ctx.chunkGenerator().getBiomeSource(), ctx.randomState());
				stripeOceanCounts[stripe] = classifyBiomeRows(z0, z1, side, halo, cellShift, cellSize,
						minBlockX, minBlockZ, seaLevel, stripeBiome, minPrelimY, meanPrelimY,
						hasOceanSubSample, regime, localWaterYield, localIceYield);
			});
			for (int s = 0; s < stripes; s++) {
				oceanCellCount += stripeOceanCounts[s];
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
					// Prawdziwe oceany dostają niższy priorytet bazowy (seaLevel - 2), aby rzeki wolały uchodzić do oceanów niż krawędzi
					short seedH = trueOcean
							? (short) (seaLevel - 2)
							: (short) Math.max(seaLevel, minPrelimY[idx]);
					filledY[idx] = seedH;
					heap.push(packHeap(seedH, idx));
				}
			}
		}

		while (!heap.isEmpty()) {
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
		int[] portalCounts = PetaPortalExtractor.extractMegaPortals(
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

	private static void computePrelimRows(
			int z0,
			int z1,
			int side,
			int halo,
			int cellShift,
			int q1,
			int q3,
			int minBlockX,
			int minBlockZ,
			int oceanFloorThreshold,
			FastHeightSampler heightSampler,
			short[] minPrelimY,
			short[] meanPrelimY,
			boolean[] hasOceanSubSample
	) {
		for (int pz = z0; pz < z1; pz++) {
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
	}

	private static int classifyBiomeRows(
			int z0,
			int z1,
			int side,
			int halo,
			int cellShift,
			int cellSize,
			int minBlockX,
			int minBlockZ,
			int seaLevel,
			CachingBiomeResolver biomeResolver,
			short[] minPrelimY,
			short[] meanPrelimY,
			boolean[] hasOceanSubSample,
			byte[] regime,
			float[] localWaterYield,
			float[] localIceYield
	) {
		int oceanCellCount = 0;
		for (int pz = z0; pz < z1; pz++) {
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
		return oceanCellCount;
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
}
