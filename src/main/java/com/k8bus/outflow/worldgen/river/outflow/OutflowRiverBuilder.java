package com.k8bus.outflow.worldgen.river.outflow;

import com.k8bus.outflow.worldgen.lake.BasinProfile;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.river.geometry.MeanderDisplacement;
import com.k8bus.outflow.worldgen.river.geometry.PolylineSimplifier;
import com.k8bus.outflow.worldgen.river.geometry.PolylineTerrainFitter;
import com.k8bus.outflow.worldgen.river.geometry.ResampledCurve;
import com.k8bus.outflow.worldgen.river.geometry.RiverChannelNoise;
import com.k8bus.outflow.worldgen.river.geometry.SplineResampler;
import com.k8bus.outflow.worldgen.river.geometry.WaterProfileRecessor;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.List;

/**
 * Przekształca zgrubną trasę A* ({@link OutflowRiverPathfinder.TracedOutflowPath}) w organiczną rzekę
 * odpływową ({@link OutflowRiverData}): relaksacja, centrowanie w dolinie, gładkie meandry,
 * splajn Catmull-Rom, korekta brzegowa oraz detekcja wodospadów i kotłów eworsyjnych.
 */
final class OutflowRiverBuilder {
	private OutflowRiverBuilder() {
	}

	static OutflowRiverData buildFromCoarsePath(
			OutflowRiverPathfinder.TracedOutflowPath traced,
			long worldSeed,
			LakeBasinData lake,
			BasinProfile profile
	) {
		boolean litho = profile == BasinProfile.MEGA;
		float[] cX = traced.cX();
		float[] cZ = traced.cZ();
		float[] cY = traced.cY();
		int coarseCount = traced.coarseCount();
		int targetWaterLevel = traced.targetWaterLevel();
		LakeBasinData reachedLake = traced.reachedLake();
		int searchMinBlockX = traced.searchMinBlockX();
		int searchMaxBlockX = traced.searchMaxBlockX();
		int searchMinBlockZ = traced.searchMinBlockZ();
		int searchMaxBlockZ = traced.searchMaxBlockZ();
		FastHeightSampler sampler = traced.sampler();

		// Wymuszenie monotonicznie nierosnącego profilu wysokości waterY na zgrubnej trasie
		for (int i = 1; i < coarseCount; i++) {
			if (cY[i] > cY[i - 1]) {
				cY[i] = cY[i - 1];
			}
		}

		// Zakotwiczenie końców (wypływ z jeziora źródłowego, ujście do celu) oraz krawędzi wodospadów
		boolean[] pinned = new boolean[coarseCount];
		pinned[0] = true;
		if (coarseCount > 1) pinned[1] = true;
		pinned[coarseCount - 1] = true;
		if (coarseCount > 2) pinned[coarseCount - 2] = true;
		for (int i = 1; i < coarseCount - 1; i++) {
			if (cY[i - 1] - cY[i] >= 3.5f || cY[i] - cY[i + 1] >= 3.5f) {
				pinned[i] = true;
			}
		}

		// 1. Silna relaksacja z zaokrąglaniem ostrych narożników 90° (6 przebiegów) + dociągnięcie do dna doliny (thalwegu)
		PolylineTerrainFitter.relaxPolylineTerrainSafe(cX, cZ, cY, pinned, coarseCount, 6, 3, sampler);
		PolylineTerrainFitter.centerPolylineInValley(
				cX, cZ, cY, null, pinned, coarseCount, 3,
				searchMinBlockX + 16, searchMaxBlockX - 16,
				searchMinBlockZ + 16, searchMaxBlockZ - 16,
				sampler
		);

		// 2. Gładkie, ciągłe meandry (łagodne w płaskich dolinach śródlądowych, wyraziste na nizinach nadmorskich)
		boolean drainsToSea = (reachedLake == null);
		float[] arcAt = new float[coarseCount];
		float totalArcLen = 0.0f;
		for (int i = 1; i < coarseCount; i++) {
			totalArcLen += (float) Math.hypot(cX[i] - cX[i - 1], cZ[i] - cZ[i - 1]);
			arcAt[i] = totalArcLen;
		}
		if (coarseCount >= 6 && totalArcLen >= 26.0f) {
			int[] valleyGroundY = new int[coarseCount];
			float[] rawOffset = new float[coarseCount];
			for (int i = 0; i < coarseCount; i++) {
				valleyGroundY[i] = sampler.sampleHeight(Math.round(cX[i]), Math.round(cZ[i])) - 1;
			}
			for (int i = 2; i < coarseCount - 2; i++) {
				if (pinned[i]) {
					continue;
				}
				float segDist = (float) Math.hypot(cX[i + 1] - cX[i - 1], cZ[i + 1] - cZ[i - 1]);
				float localSlope = segDist > 1.0f ? Math.max(0.0f, cY[i - 1] - cY[i + 1]) / segDist : 1.0f;
				if (localSlope >= 0.36f) {
					continue;
				}
				float distEnd = totalArcLen - arcAt[i];
				float endFade = WorldgenMath.smootherstep01(arcAt[i] / 22.0f) * WorldgenMath.smootherstep01(distEnd / 18.0f);
				float slopeFade = 1.0f - WorldgenMath.smootherstep(0.08f, 0.34f, localSlope);
				boolean coastalFlat = drainsToSea
						&& cY[i] <= OutflowRiverPathfinder.OCEAN_WATER_Y + 3.0f
						&& valleyGroundY[i] <= OutflowRiverPathfinder.SEA_LEVEL_SURFACE + 2;
				float wavelength = coastalFlat ? (litho ? 84.0f : 58.0f) : (litho ? 62.0f : 44.0f);
				float maxAmp = coastalFlat ? (litho ? 11.0f : 7.5f) : (litho ? 6.5f : 4.6f);
				float wave = RiverChannelNoise.worldSpaceMeanderWave(cX[i], cZ[i], wavelength, worldSeed ^ 0x5DEECE66DL);
				rawOffset[i] = wave * maxAmp * endFade * slopeFade;
			}
			MeanderDisplacement.applySmoothMeanders(
					cX, cZ, valleyGroundY, rawOffset, pinned, coarseCount,
					2,
					searchMinBlockX + 16, searchMaxBlockX - 16,
					searchMinBlockZ + 16, searchMaxBlockZ - 16,
					sampler
			);
		}

		// 2b. Aktualizacja zgrubnego profilu lustra wody po relaksacji i meandrach
		for (int i = 2; i < coarseCount; i++) {
			int gy = sampler.sampleHeight(Math.round(cX[i]), Math.round(cZ[i])) - 1;
			float updated = Math.max((float) targetWaterLevel, Math.min(cY[i], (float) (gy - 1)));
			if (updated > cY[i - 1]) {
				updated = cY[i - 1];
			}
			cY[i] = Math.max((float) OutflowRiverPathfinder.OCEAN_WATER_Y, updated);
		}

		// 3. Profil szerokości i głębokości w węzłach kontrolnych przed próbkowaniem krzywą Catmull-Rom
		float baseHalfWidth = computeBaseHalfWidth(lake, profile);
		float[] cHalfW = new float[coarseCount];
		float[] cDepth = new float[coarseCount];
		for (int i = 0; i < coarseCount; i++) {
			float progress = i / (float) Math.max(1, coarseCount - 1);
			float w = baseHalfWidth + progress * (litho ? 1.35f : 0.80f);
			float wNoise = (WorldgenMath.valueNoise2D(cX[i] * 0.045, cZ[i] * 0.045, worldSeed ^ 0xA5A5A5A5L) - 0.5f) * 0.85f;
			w += wNoise;
			boolean steepNode = (i > 0 && cY[i - 1] - cY[i] >= 3.0f) || (i + 1 < coarseCount && cY[i] - cY[i + 1] >= 3.0f);
			if (steepNode) {
				w *= 0.82f;
			}
			if (i == 0) {
				w = Math.max(w, baseHalfWidth + 0.65f);
			}
			float maxW = litho ? 5.2f : 3.5f;
			float distEnd = totalArcLen - arcAt[i];
			if (drainsToSea && cY[i] <= OutflowRiverPathfinder.OCEAN_WATER_Y + 1.5f && distEnd <= 32.0f) {
				float estFrac = WorldgenMath.smootherstep01(1.0f - distEnd / 32.0f);
				w *= (1.0f + estFrac * 0.58f);
				maxW *= 1.48f;
			}
			cHalfW[i] = WorldgenMath.clamp(w, litho ? 1.85f : 1.45f, maxW);
			cDepth[i] = cHalfW[i] >= 3.2f ? 3.2f : 2.3f;
		}

		// 3b. Decymacja nadmiarowych węzłów kraty A* przed splajnem
		int ctrlCount = PolylineSimplifier.decimateControlPoints(
				cX, cZ, cY, cHalfW, cDepth, null, pinned, coarseCount, litho ? 13.0f : 10.0f
		);

		// 4. Gęste próbkowanie krzywą dośrodkową Catmull-Rom (α = 0.5, krok ~2,5 b)
		ResampledCurve curve = SplineResampler.resampleCatmullRom(
				cX, cZ, cY, cHalfW, cDepth, null, ctrlCount, 2.5f, (float) OutflowRiverPathfinder.OCEAN_WATER_Y
		);
		float[] nodeX = curve.x;
		float[] nodeZ = curve.z;
		float[] waterYFloat = curve.waterY;
		float[] halfWidth = curve.halfWidth;
		float[] curvature = curve.curvature;
		int count = nodeX.length;
		if (count < 2) {
			return null;
		}

		// 4b. Korekta brzegowa: zagłębienie lustra wody pod oba sąsiednie brzegi
		WaterProfileRecessor.recessWaterProfileToBanks(
				nodeX, nodeZ, halfWidth, waterYFloat, count, Math.min(3, count - 1),
				(float) Math.max(OutflowRiverPathfinder.OCEAN_WATER_Y, targetWaterLevel), sampler
		);

		int[] waterY = new int[count];
		for (int k = 0; k < count; k++) {
			int wy = Math.max(OutflowRiverPathfinder.OCEAN_WATER_Y, Math.round(waterYFloat[k]));
			if (k > 0 && wy > waterY[k - 1]) {
				wy = waterY[k - 1];
			}
			waterY[k] = wy;
		}

		// 5. Wykrywanie pełnoprawnych wodospadów klifowych na gęstej krzywej (strome ciągi o łącznym spadku >= 3,5 b)
		boolean[] rawSteep = new boolean[count - 1];
		for (int i = 0; i < count - 1; i++) {
			float fDrop = waterYFloat[i] - waterYFloat[i + 1];
			float hDist = Math.max(1.0f, (float) Math.hypot(nodeX[i + 1] - nodeX[i], nodeZ[i + 1] - nodeZ[i]));
			rawSteep[i] = fDrop >= 1.15f && (fDrop / hDist) >= 0.62f;
		}
		for (int i = 1; i < count - 2; i++) {
			if (!rawSteep[i] && rawSteep[i - 1] && rawSteep[i + 1] && (waterYFloat[i] - waterYFloat[i + 1]) >= 0.5f) {
				rawSteep[i] = true;
			}
		}

		boolean[] segWaterfall = new boolean[count - 1];
		List<PlungePool> poolList = new ArrayList<>(4);
		int waterfallCount = 0;
		int idx = 0;
		while (idx < count - 1) {
			if (rawSteep[idx]) {
				int startIdx = idx;
				while (idx < count - 1 && rawSteep[idx]) {
					idx++;
				}
				int endIdx = idx;
				int fallHeight = waterY[startIdx] - waterY[endIdx];
				if (fallHeight >= 3) {
					for (int s = startIdx; s < endIdx; s++) {
						segWaterfall[s] = true;
					}
				}
				if (fallHeight >= 4) {
					waterfallCount++;
					float poolRadius = WorldgenMath.clamp(3.2f + fallHeight * 0.13f + baseHalfWidth * 0.30f, 3.6f, litho ? 8.5f : 6.0f);
					int poolDepth = WorldgenMath.clampInt(3 + fallHeight / 6, 3, litho ? 7 : 5);
					poolList.add(new PlungePool(Math.round(nodeX[endIdx]), Math.round(nodeZ[endIdx]), waterY[endIdx], poolRadius, poolDepth));
				}
			} else {
				idx++;
			}
		}

		PlungePool[] pools = poolList.isEmpty() ? new PlungePool[0] : poolList.toArray(new PlungePool[0]);

		// 6. Dokładna obwiednia 2D uwzględniająca maksymalną szerokość naturalnych zboczy doliny i domain warp
		int minX = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (int k = 0; k < count; k++) {
			int pad = (int) Math.ceil(halfWidth[k] + RiverChannelNoise.MAX_BANK_PAD) + 4;
			int nx = Math.round(nodeX[k]);
			int nz = Math.round(nodeZ[k]);
			minX = Math.min(minX, nx - pad);
			maxX = Math.max(maxX, nx + pad);
			minZ = Math.min(minZ, nz - pad);
			maxZ = Math.max(maxZ, nz + pad);
		}
		for (PlungePool pool : pools) {
			int pad = (int) Math.ceil(pool.radius + 7.0f) + 3;
			minX = Math.min(minX, pool.centerX - pad);
			maxX = Math.max(maxX, pool.centerX + pad);
			minZ = Math.min(minZ, pool.centerZ - pad);
			maxZ = Math.max(maxZ, pool.centerZ + pad);
		}

		return new OutflowRiverData(
				lake.startX,
				lake.startZ,
				lake.waterLevel,
				nodeX,
				nodeZ,
				waterYFloat,
				waterY,
				halfWidth,
				curvature,
				segWaterfall,
				pools,
				minX,
				maxX,
				minZ,
				maxZ,
				waterfallCount
		);
	}

	private static float computeBaseHalfWidth(
			LakeBasinData lake,
			BasinProfile profile
	) {
		boolean litho = profile == BasinProfile.MEGA;
		double areaBlocks = (double) lake.basinCellCount * (profile.cellSize * profile.cellSize);
		float logScale = (float) Math.max(0.0, Math.log10(Math.max(100.0, areaBlocks)) - 2.3);
		float base = (litho ? 1.90f : 1.45f) + logScale * (litho ? 0.75f : 0.58f);
		return switch (lake.archetype) {
			case WETLAND_JUNGLE -> WorldgenMath.clamp(base + 0.40f, litho ? 2.2f : 1.7f, litho ? 4.4f : 3.4f);
			case TAIGA -> WorldgenMath.clamp(base * 0.88f, litho ? 1.8f : 1.4f, litho ? 3.5f : 2.8f);
			case ARID -> WorldgenMath.clamp(base * 0.85f, litho ? 1.8f : 1.4f, litho ? 3.4f : 2.8f);
			default -> WorldgenMath.clamp(base, litho ? 1.9f : 1.5f, litho ? 4.2f : 3.2f);
		};
	}
}
