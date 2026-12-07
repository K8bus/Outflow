package com.k8bus.outflow.worldgen.river.outflow;

import com.k8bus.outflow.worldgen.lake.BasinProfile;
import com.k8bus.outflow.worldgen.lake.BiomeLakeArchetype;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.lake.LakeWaterworksCache;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.util.MinFloatHeap;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Celowane wyszukiwanie A* najłagodniejszej naturalnej trasy dolinowej z punktu przelewowego jeziora
 * do niższego jeziora w sąsiedztwie 3x3 lub do poziomu morza / waniliowej rzeki.
 */
final class OutflowRiverPathfinder {
	static final int SEA_LEVEL_SURFACE = 63;
	static final int OCEAN_WATER_Y = SEA_LEVEL_SURFACE - 1;

	private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
	private static final float[] STEP_COST8 = {1.0f, 1.0f, 1.0f, 1.0f, 1.4142f, 1.4142f, 1.4142f, 1.4142f};

	record TracedOutflowPath(
			float[] cX,
			float[] cZ,
			float[] cY,
			int coarseCount,
			int targetWaterLevel,
			LakeBasinData reachedLake,
			int searchMinBlockX,
			int searchMaxBlockX,
			int searchMinBlockZ,
			int searchMaxBlockZ,
			FastHeightSampler sampler
	) {
	}

	private OutflowRiverPathfinder() {
	}

	static boolean shouldLakeHaveOutflow(
			long worldSeed,
			LakeBasinData lake,
			BasinProfile profile
	) {
		float chance = switch (lake.archetype) {
			case ALPINE -> 0.95f;
			case WETLAND_JUNGLE -> 0.80f;
			case TEMPERATE -> 0.72f;
			case TAIGA -> 0.65f;
			case TUNDRA -> 0.68f;
			case ARID -> lake.basinCellCount >= (profile == BasinProfile.MEGA ? 320 : 200) ? 0.35f : 0.16f;
		};
		if (lake.waterLevel >= 105 && lake.archetype != BiomeLakeArchetype.ARID) {
			chance = Math.max(chance, 0.96f);
		}
		return deterministicRiverRoll(worldSeed, lake.startX, lake.startZ) <= chance;
	}

	private static float deterministicRiverRoll(long worldSeed, int x, int z) {
		long h = (worldSeed ^ 0x517CC1B727220A95L)
				^ ((long) x * 0x9E3779B97F4A7C15L)
				^ ((long) z * 0x94D049BB133111EBL);
		h ^= h >>> 30;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 27;
		h *= 0x94D049BB133111EBL;
		h ^= h >>> 31;
		return ((h >>> 40) & 0xFFFFFFL) / (float) (1 << 24);
	}

	static TracedOutflowPath traceCoarseOutflowPath(
			RegistryAccess registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long worldSeed,
			LakeBasinData lake,
			BasinProfile profile
	) {
		boolean litho = profile == BasinProfile.MEGA;
		int cellShift = profile.cellShift;
		int cellSize = profile.cellSize;

		int searchRadiusCells = Math.min(litho ? 120 : 114, (profile.gridSize - 48) >> cellShift);
		int side = searchRadiusCells * 2 + 1;
		int area = side * side;
		int originCx = (lake.startX >> cellShift) - searchRadiusCells;
		int originCz = (lake.startZ >> cellShift) - searchRadiusCells;

		int searchMinBlockX = originCx << cellShift;
		int searchMaxBlockX = ((originCx + side) << cellShift) - 1;
		int searchMinBlockZ = originCz << cellShift;
		int searchMaxBlockZ = ((originCz + side) << cellShift) - 1;

		int lakeGridX = Math.floorDiv(lake.startX, profile.gridSize);
		int lakeGridZ = Math.floorDiv(lake.startZ, profile.gridSize);
		List<LakeBasinData> allRawLakes = new ArrayList<>(16);
		for (int gx = lakeGridX - 1; gx <= lakeGridX + 1; gx++) {
			for (int gz = lakeGridZ - 1; gz <= lakeGridZ + 1; gz++) {
				List<LakeBasinData> raw = LakeWaterworksCache.getOrComputeRawGrid(
						registryAccess, heightAccessor, chunkGenerator, randomState, worldSeed, gx, gz, profile
				);
				if (!raw.isEmpty()) {
					allRawLakes.addAll(raw);
				}
			}
		}
		allRawLakes.sort(LakeBasinData::comparePriority);
		List<LakeBasinData> activeNeighborhoodLakes = new ArrayList<>(allRawLakes.size());
		for (int i = 0, n = allRawLakes.size(); i < n; i++) {
			LakeBasinData cand = allRawLakes.get(i);
			boolean overlaps = false;
			for (int j = 0, m = activeNeighborhoodLakes.size(); j < m; j++) {
				LakeBasinData ex = activeNeighborhoodLakes.get(j);
				int pad = LakeBasinData.effectiveSpacingPad(cand, ex);
				if (cand.overlapsOrTouches(ex, pad)) {
					overlaps = true;
					break;
				}
			}
			if (!overlaps) {
				activeNeighborhoodLakes.add(cand);
			}
		}
		List<LakeBasinData> targetLakes = new ArrayList<>(8);
		for (int i = 0, n = activeNeighborhoodLakes.size(); i < n; i++) {
			LakeBasinData other = activeNeighborhoodLakes.get(i);
			if (other.waterLevel >= lake.waterLevel - 1) {
				continue;
			}
			if (other.startX == lake.startX && other.startZ == lake.startZ) {
				continue;
			}
			if (other.maxBlockX < searchMinBlockX || other.minBlockX > searchMaxBlockX
					|| other.maxBlockZ < searchMinBlockZ || other.minBlockZ > searchMaxBlockZ) {
				continue;
			}
			targetLakes.add(other);
		}

		FastHeightSampler sampler = FastHeightSampler.forCurrentThread(chunkGenerator, heightAccessor, randomState);
		NoiseBiomeResolver NoiseBiomeResolver = chunkGenerator.getBiomeSource().createCachingResolver(randomState);

		int maxGoals = targetLakes.size() * 2 + 24;
		int[] goalCx = new int[maxGoals];
		int[] goalCz = new int[maxGoals];
		float[] goalWeight = new float[maxGoals];
		int goalCount = 0;
		for (int i = 0, n = targetLakes.size(); i < n; i++) {
			LakeBasinData other = targetLakes.get(i);
			int midCx = ((other.minBlockX + other.maxBlockX) >> 1) >> cellShift;
			int midCz = ((other.minBlockZ + other.maxBlockZ) >> 1) >> cellShift;
			goalCx[goalCount] = midCx;
			goalCz[goalCount] = midCz;
			goalWeight[goalCount] = 0.92f;
			goalCount++;
			int stCx = other.startX >> cellShift;
			int stCz = other.startZ >> cellShift;
			if (stCx != midCx || stCz != midCz) {
				goalCx[goalCount] = stCx;
				goalCz[goalCount] = stCz;
				goalWeight[goalCount] = 0.95f;
				goalCount++;
			}
		}
		int scanStride = Math.max(4, 32 >> cellShift);
		int oceanRiverFound = 0;
		for (int lz = 2; lz < side - 2 && oceanRiverFound < 24; lz += scanStride) {
			int cz = originCz + lz;
			int bz = cz << cellShift;
			for (int lx = 2; lx < side - 2 && oceanRiverFound < 24; lx += scanStride) {
				int cx = originCx + lx;
				int bx = cx << cellShift;
				if (lake.containsBlock(bx, bz)) continue;
				Holder<Biome> b = NoiseBiomeResolver.getNoiseBiome(bx >> 2, SEA_LEVEL_SURFACE >> 2, bz >> 2);
				boolean isOcean = b.is(BiomeTags.IS_OCEAN) || b.is(BiomeTags.IS_DEEP_OCEAN);
				boolean isVanillaRiver = b.is(Biomes.RIVER) || b.is(Biomes.FROZEN_RIVER);
				if (isOcean || isVanillaRiver) {
					int sh = sampler.sampleHeight(bx, bz);
					boolean hasRealSeaWater = !sampler.isSolid(bx, OCEAN_WATER_Y, bz) || sampler.samplePrelimHeight(bx, bz) <= OCEAN_WATER_Y - 1;
					if (sh <= SEA_LEVEL_SURFACE && hasRealSeaWater) {
						goalCx[goalCount] = cx;
						goalCz[goalCount] = cz;
						goalWeight[goalCount] = isVanillaRiver ? 0.98f : 1.04f;
						goalCount++;
						oceanRiverFound++;
					}
				}
			}
		}

		int maxRimStartCut = 3;
		int maxPostLipCuts = 4;
		int maxExpandedNodes = litho ? 20000 : 16000;

		float[] bestCost = new float[area];
		Arrays.fill(bestCost, Float.POSITIVE_INFINITY);
		boolean[] closed = new boolean[area];
		short[] cellHeight = new short[area];
		Arrays.fill(cellHeight, Short.MIN_VALUE);
		short[] nodeWaterY = new short[area];
		short[] cutCellsUsed = new short[area];
		short[] stepsFromRim = new short[area];
		byte[] inDir = new byte[area];
		Arrays.fill(inDir, (byte) -1);
		int[] parent = new int[area];
		Arrays.fill(parent, -1);

		MinFloatHeap heap = new MinFloatHeap(1024);

		int lakeGridW = lake.gridW;
		int lakeGridH = lake.gridH;
		byte[] inBasin = lake.inBasin;
		short[] cornerHeights = lake.cornerHeights;
		if (!lake.hasSpillPoint) {
			return null;
		}
		int spillCx = lake.spillX >> cellShift;
		int spillCz = lake.spillZ >> cellShift;
		float heuristicWeight = goalCount > 0 ? 0.56f : 0.0f;

		for (int gz = 0; gz < lakeGridH; gz++) {
			int row = gz * lakeGridW;
			for (int gx = 0; gx < lakeGridW; gx++) {
				int bIdx = row + gx;
				if (inBasin[bIdx] != 0) {
					continue;
				}
				int cx = lake.cellMinX + gx;
				int cz = lake.cellMinZ + gz;
				if (cx != spillCx || cz != spillCz) {
					continue;
				}
				int inDx = 0;
				int inDz = 0;
				boolean adj = false;
				if (gx > 0 && inBasin[bIdx - 1] != 0) {
					inDx -= 1;
					adj = true;
				}
				if (gx + 1 < lakeGridW && inBasin[bIdx + 1] != 0) {
					inDx += 1;
					adj = true;
				}
				if (gz > 0 && inBasin[bIdx - lakeGridW] != 0) {
					inDz -= 1;
					adj = true;
				}
				if (gz + 1 < lakeGridH && inBasin[bIdx + lakeGridW] != 0) {
					inDz += 1;
					adj = true;
				}
				if (!adj || (inDx == 0 && inDz == 0)) {
					continue;
				}

				int rimH = cornerHeights[bIdx];
				int rimCut = Math.max(0, (rimH - 1) - lake.waterLevel);
				if (rimCut > maxRimStartCut + 2) {
					continue;
				}

				int lx = cx - originCx;
				int lz = cz - originCz;
				if (lx < 1 || lx >= side - 1 || lz < 1 || lz >= side - 1) {
					continue;
				}

				int idx = lz * side + lx;
				cellHeight[idx] = (short) rimH;
				float startCost = rimCut * rimCut * 6.0f + rimCut * 3.0f;
				if (startCost < bestCost[idx]) {
					bestCost[idx] = startCost;
					nodeWaterY[idx] = (short) lake.waterLevel;
					cutCellsUsed[idx] = 0;
					stepsFromRim[idx] = 0;
					inDir[idx] = -1;
					int anchorLx = lx + Integer.signum(inDx);
					int anchorLz = lz + Integer.signum(inDz);
					parent[idx] = -(anchorLz * side + anchorLx + 2);
					float h = heuristicWeight > 0.0f
							? computeGoalHeuristic(cx, cz, goalCx, goalCz, goalWeight, goalCount) * heuristicWeight
							: 0.0f;
					heap.push(startCost + h, idx);
				}
			}
		}

		if (heap.isEmpty()) {
			return null;
		}

		int targetIdx = -1;
		int targetWaterLevel = OCEAN_WATER_Y;
		LakeBasinData reachedLake = null;
		int expanded = 0;

		while (!heap.isEmpty() && expanded < maxExpandedNodes) {
			int uIdx = heap.popValue();
			if (closed[uIdx]) {
				continue;
			}
			closed[uIdx] = true;
			float curCost = bestCost[uIdx];
			expanded++;

			int ulx = uIdx % side;
			int ulz = uIdx / side;
			int uCx = originCx + ulx;
			int uCz = originCz + ulz;
			int uWaterY = nodeWaterY[uIdx];
			int uCuts = cutCellsUsed[uIdx];
			int uStep = stepsFromRim[uIdx];
			int uGroundY = cellHeight[uIdx] - 1;
			byte prevDir = inDir[uIdx];

			int uBlockX = uCx << cellShift;
			int uBlockZ = uCz << cellShift;

			if (parent[uIdx] >= 0) {
				LakeBasinData hitLake = findContainingLake(targetLakes, uBlockX, uBlockZ, uWaterY);
				if (hitLake != null && uGroundY < hitLake.waterLevel) {
					targetIdx = uIdx;
					targetWaterLevel = hitLake.waterLevel;
					reachedLake = hitLake;
					break;
				}
				int uh = cellHeight[uIdx];
				boolean hasOpenSeaWater = uh <= SEA_LEVEL_SURFACE
						&& !sampler.isSolid(uBlockX, OCEAN_WATER_Y, uBlockZ)
						&& !sampler.isSolid(uBlockX, OCEAN_WATER_Y - 1, uBlockZ);
				if (hasOpenSeaWater) {
					Holder<Biome> uBiome = NoiseBiomeResolver.getNoiseBiome(uBlockX >> 2, SEA_LEVEL_SURFACE >> 2, uBlockZ >> 2);
					boolean isOcean = uBiome.is(BiomeTags.IS_OCEAN) || uBiome.is(BiomeTags.IS_DEEP_OCEAN);
					boolean isVanillaRiver = uBiome.is(Biomes.RIVER) || uBiome.is(Biomes.FROZEN_RIVER);
					if (isOcean || !sampler.isSolid(uBlockX, OCEAN_WATER_Y - 2, uBlockZ) || isVanillaRiver) {
						targetIdx = uIdx;
						targetWaterLevel = OCEAN_WATER_Y;
						break;
					}
				}
			}

			for (int d = 0; d < 8; d++) {
				int nlx = ulx + DX8[d];
				int nlz = ulz + DZ8[d];
				if (nlx < 1 || nlx >= side - 1 || nlz < 1 || nlz >= side - 1) {
					continue;
				}
				int nIdx = nlz * side + nlx;
				int nCx = originCx + nlx;
				int nCz = originCz + nlz;
				int nBlockX = nCx << cellShift;
				int nBlockZ = nCz << cellShift;

				if (lake.containsBlock(nBlockX, nBlockZ)) {
					continue;
				}

				int nh = cellHeight[nIdx];
				if (nh == Short.MIN_VALUE) {
					nh = sampler.sampleHeight(nBlockX, nBlockZ);
					cellHeight[nIdx] = (short) nh;
				}

				int groundSurfaceY = nh - 1;
				int cut = Math.max(0, groundSurfaceY - uWaterY);
				int nextStep = uStep + 1;
				int nextCuts = uCuts;
				if (nextStep <= 2) {
					if (cut > 2) {
						continue;
					}
				} else {
					if (cut > 2) {
						continue;
					}
					if (cut > 0) {
						if (uGroundY > uWaterY || uCuts + cut > maxPostLipCuts) {
							continue;
						}
						nextCuts = uCuts + cut;
					}
				}

				int nextWaterY = Math.max(OCEAN_WATER_Y, Math.min(uWaterY, groundSurfaceY));

				float stepCost = STEP_COST8[d];
				float turnPenalty = (prevDir >= 0 && prevDir != d) ? 0.10f : 0.0f;
				float cutPenalty = 0.0f;
				if (cut > 0) {
					if (nextStep <= 2) {
						cutPenalty = cut * 10.0f;
					} else {
						cutPenalty = cut == 1 ? 22.0f : 65.0f;
					}
				}
				float flatPenalty = (cut == 0 && groundSurfaceY >= uGroundY) ? 0.18f : 0.0f;
				int drop = uWaterY - nextWaterY;
				float dropDiscount = drop > 0 ? Math.min(0.68f, drop * 0.13f) : 0.0f;
				float organicBias = (WorldgenMath.valueNoise2D(nBlockX * 0.024, nBlockZ * 0.024, 0x94D049BB133111EBL) - 0.5f) * 0.34f;
				float newCost = curCost + Math.max(0.32f, stepCost + turnPenalty + flatPenalty + organicBias - dropDiscount) + cutPenalty;

				if (newCost < bestCost[nIdx]) {
					bestCost[nIdx] = newCost;
					nodeWaterY[nIdx] = (short) nextWaterY;
					cutCellsUsed[nIdx] = (short) nextCuts;
					stepsFromRim[nIdx] = (short) nextStep;
					inDir[nIdx] = (byte) d;
					parent[nIdx] = uIdx;
					float h = heuristicWeight > 0.0f
							? computeGoalHeuristic(nCx, nCz, goalCx, goalCz, goalWeight, goalCount) * heuristicWeight
							: 0.0f;
					heap.push(newCost + h, nIdx);
				}
			}
		}

		if (targetIdx < 0) {
			return null;
		}

		// Odtworzenie ścieżki komórek od celu z powrotem do brzegu jeziora źródłowego oraz kotwicy wewnątrz jeziora
		int[] revIdx = new int[512];
		int revLen = 0;
		int cur = targetIdx;
		int anchorIdx = -1;
		while (cur >= 0) {
			if (revLen == revIdx.length) {
				revIdx = Arrays.copyOf(revIdx, revIdx.length * 2);
			}
			revIdx[revLen++] = cur;
			int p = parent[cur];
			if (p < -1) {
				anchorIdx = -(p + 2);
				break;
			}
			cur = p;
		}

		int totalDrop = lake.waterLevel - targetWaterLevel;
		if (revLen < 3 && totalDrop < 4) {
			return null;
		}

		// Złożenie zgrubnej łamanej w koordynatach świata: [kotwicaWewnętrzna, startNaObrzeżu, ..., ujście, przedłużenieDoWody]
		int baseCoarse = revLen + (anchorIdx >= 0 ? 1 : 0);
		int coarseCount = baseCoarse + 1;
		float[] cX = new float[coarseCount];
		float[] cZ = new float[coarseCount];
		float[] cY = new float[coarseCount];
		int out = 0;
		if (anchorIdx >= 0) {
			cX[out] = (originCx + (anchorIdx % side)) << cellShift;
			cZ[out] = (originCz + (anchorIdx / side)) << cellShift;
			cY[out] = lake.waterLevel;
			out++;
		}
		for (int i = revLen - 1; i >= 0; i--) {
			int idx = revIdx[i];
			cX[out] = (originCx + (idx % side)) << cellShift;
			cZ[out] = (originCz + (idx / side)) << cellShift;
			cY[out] = (i == 0) ? Math.min(nodeWaterY[idx], targetWaterLevel) : nodeWaterY[idx];
			out++;
		}

		// Płynne przedłużenie końcówki w głąb jeziora docelowego lub oceanu
		float tailDx = cX[baseCoarse - 1] - cX[baseCoarse - 2];
		float tailDz = cZ[baseCoarse - 1] - cZ[baseCoarse - 2];
		float tailLen = (float) Math.hypot(tailDx, tailDz);
		float extDist = reachedLake != null ? Math.max(10.0f, cellSize * 1.5f) : Math.max(14.0f, cellSize * 2.0f);
		float extX = cX[baseCoarse - 1] + (tailLen > 1.0e-3f ? (tailDx / tailLen) * extDist : 0.0f);
		float extZ = cZ[baseCoarse - 1] + (tailLen > 1.0e-3f ? (tailDz / tailLen) * extDist : 0.0f);
		if (reachedLake != null) {
			float toCenterX = reachedLake.startX - cX[baseCoarse - 1];
			float toCenterZ = reachedLake.startZ - cZ[baseCoarse - 1];
			float toCenterLen = (float) Math.hypot(toCenterX, toCenterZ);
			if (toCenterLen > 1.0e-3f) {
				boolean foundIn = false;
				float[] tryDists = {extDist, 8.0f, 5.0f};
				for (float td : tryDists) {
					float inX = cX[baseCoarse - 1] + (toCenterX / toCenterLen) * Math.min(td, toCenterLen);
					float inZ = cZ[baseCoarse - 1] + (toCenterZ / toCenterLen) * Math.min(td, toCenterLen);
					if (reachedLake.containsBlock(Math.round(inX), Math.round(inZ))) {
						extX = inX;
						extZ = inZ;
						foundIn = true;
						break;
					}
				}
				if (!foundIn && !reachedLake.containsBlock(Math.round(extX), Math.round(extZ))) {
					extX = cX[baseCoarse - 1];
					extZ = cZ[baseCoarse - 1];
				}
			}
		} else if (sampler.sampleHeight(Math.round(extX), Math.round(extZ)) - 1 > SEA_LEVEL_SURFACE + 1) {
			extX = cX[baseCoarse - 1] + (tailLen > 1.0e-3f ? (tailDx / tailLen) * 6.0f : 0.0f);
			extZ = cZ[baseCoarse - 1] + (tailLen > 1.0e-3f ? (tailDz / tailLen) * 6.0f : 0.0f);
		}
		cX[baseCoarse] = extX;
		cZ[baseCoarse] = extZ;
		cY[baseCoarse] = cY[baseCoarse - 1];

		return new TracedOutflowPath(
				cX, cZ, cY, coarseCount, targetWaterLevel, reachedLake,
				searchMinBlockX, searchMaxBlockX, searchMinBlockZ, searchMaxBlockZ, sampler
		);
	}

	private static LakeBasinData findContainingLake(
			List<LakeBasinData> targetLakes,
			int wx,
			int wz,
			int curWaterY
	) {
		for (int i = 0, n = targetLakes.size(); i < n; i++) {
			LakeBasinData other = targetLakes.get(i);
			if (other.waterLevel <= curWaterY && other.containsBlock(wx, wz)) {
				return other;
			}
		}
		return null;
	}

	private static float computeGoalHeuristic(
			int cx,
			int cz,
			int[] goalCx,
			int[] goalCz,
			float[] goalWeight,
			int goalCount
	) {
		float best = Float.POSITIVE_INFINITY;
		for (int i = 0; i < goalCount; i++) {
			float d = (float) Math.hypot(cx - goalCx[i], cz - goalCz[i]) * goalWeight[i];
			if (d < best) {
				best = d;
			}
		}
		return best < Float.POSITIVE_INFINITY ? best : 0.0f;
	}
}
