package com.k8bus.outflow.worldgen.river.algebra;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiver;
import com.k8bus.outflow.worldgen.river.geometry.PolylineSimplifier;
import com.k8bus.outflow.worldgen.util.MinDoubleHeap;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.biome.Biomes;

/**
 * Celowane trasowanie A* dla pojedynczej rzeki wypływającej ściśle z topologicznego punktu przelewu
 * (spillover point) jeziora aż do zlewiska z rzeką regionalną, niższym jeziorem lub oceanem,
 * zakończone pełnym potokiem FastScape + hydraulika Leopolda-Maddocka + meandrowanie IPS.
 */
public final class LakeSpilloverRouter {
	private LakeSpilloverRouter() {
	}

	public static AlgebraicReach buildLakeSpilloverReach(
			LakeBasinData lake,
			List<LakeBasinData> targetLakes,
			RegionalRiver[] megaRivers,
			SolvedDrainageNetwork net,
			FastHeightSampler heightSampler,
			NoiseBiomeResolver NoiseBiomeResolver,
			long worldSeed,
			boolean isLitho,
			int seaLevel,
			int oceanWaterY
	) {
		if (lake == null || !lake.hasSpillPoint || lake.waterLevel < oceanWaterY + 2) {
			return null;
		}

		int cellShift = lake.cellShift;
		int cellSize = 1 << cellShift;
		int searchRadiusCells = isLitho ? 104 : 100;
		int side = searchRadiusCells * 2 + 1;
		int area = side * side;
		int spillCx = lake.spillX >> cellShift;
		int spillCz = lake.spillZ >> cellShift;
		int originCx = spillCx - searchRadiusCells;
		int originCz = spillCz - searchRadiusCells;

		int searchMinX = originCx << cellShift;
		int searchMaxX = ((originCx + side) << cellShift) - 1;
		int searchMinZ = originCz << cellShift;
		int searchMaxZ = ((originCz + side) << cellShift) - 1;

		List<RegionalRiver> nearbyRivers = new ArrayList<>(8);
		if (megaRivers != null) {
			for (RegionalRiver r : megaRivers) {
				if (r.isOxbow || r.nodeX.length < 2) continue;
				if (r.intersectsBox(searchMinX, searchMaxX, searchMinZ, searchMaxZ)) {
					nearbyRivers.add(r);
				}
			}
		}

		int maxGoals = 64;
		int[] goalCx = new int[maxGoals];
		int[] goalCz = new int[maxGoals];
		float[] goalWeight = new float[maxGoals];
		int goalCount = 0;

		for (int i = 0, n = nearbyRivers.size(); i < n && goalCount < 28; i++) {
			RegionalRiver r = nearbyRivers.get(i);
			int rn = r.nodeX.length;
			int stride = Math.max(8, rn / 8);
			for (int k = 0; k < rn && goalCount < 28; k += stride) {
				if (r.waterY[k] > lake.waterLevel) continue;
				int rx = Math.round(r.nodeX[k]);
				int rz = Math.round(r.nodeZ[k]);
				if (rx < searchMinX || rx > searchMaxX || rz < searchMinZ || rz > searchMaxZ) continue;
				if (lake.containsBlock(rx, rz)) continue;
				goalCx[goalCount] = rx >> cellShift;
				goalCz[goalCount] = rz >> cellShift;
				goalWeight[goalCount] = 0.88f;
				goalCount++;
			}
		}

		if (targetLakes != null) {
			for (int i = 0, n = targetLakes.size(); i < n && goalCount < 48; i++) {
				LakeBasinData other = targetLakes.get(i);
				if (other.waterLevel >= lake.waterLevel - 1) continue;
				if (other.startX == lake.startX && other.startZ == lake.startZ) continue;
				if (other.maxBlockX < searchMinX || other.minBlockX > searchMaxX
						|| other.maxBlockZ < searchMinZ || other.minBlockZ > searchMaxZ) {
					continue;
				}
				goalCx[goalCount] = ((other.minBlockX + other.maxBlockX) >> 1) >> cellShift;
				goalCz[goalCount] = ((other.minBlockZ + other.maxBlockZ) >> 1) >> cellShift;
				goalWeight[goalCount] = 0.92f;
				goalCount++;
			}
		}

		if (net != null && goalCount < maxGoals) {
			int nSide = net.side;
			int netStride = Math.max(2, nSide / 24);
			for (int pz = 0; pz < nSide && goalCount < maxGoals; pz += netStride) {
				int row = pz * nSide;
				for (int px = 0; px < nSide && goalCount < maxGoals; px += netStride) {
					int idx = row + px;
					if (net.sinkType[idx] != DrainageSinkType.SINK_OCEAN) continue;
					int ox = Math.round(net.cellCenterX(idx));
					int oz = Math.round(net.cellCenterZ(idx));
					if (ox < searchMinX || ox > searchMaxX || oz < searchMinZ || oz > searchMaxZ) continue;
					goalCx[goalCount] = ox >> cellShift;
					goalCz[goalCount] = oz >> cellShift;
					goalWeight[goalCount] = 1.02f;
					goalCount++;
				}
			}
		}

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

		MinDoubleHeap heap = new MinDoubleHeap(1024);
		int spillLx = searchRadiusCells;
		int spillLz = searchRadiusCells;
		int spillIdx = spillLz * side + spillLx;
		int spillH = heightSampler.sampleHeight(lake.spillX, lake.spillZ);
		cellHeight[spillIdx] = (short) spillH;
		bestCost[spillIdx] = 0.0f;
		nodeWaterY[spillIdx] = (short) lake.waterLevel;
		cutCellsUsed[spillIdx] = 0;
		stepsFromRim[spillIdx] = 0;
		inDir[spillIdx] = -1;
		parent[spillIdx] = -1;

		float heuristicWeight = goalCount > 0 ? 0.52f : 0.0f;
		double initH = heuristicWeight > 0.0f
				? computeSpillHeuristic(spillCx, spillCz, goalCx, goalCz, goalWeight, goalCount) * heuristicWeight
				: 0.0;
		heap.push(initH, spillIdx);

		int maxExpandedNodes = isLitho ? 11000 : 9000;
		int maxPostLipCuts = 6;
		int expanded = 0;

		int targetIdx = -1;
		int targetWaterLevel = oceanWaterY;
		boolean endsInOcean = false;
		boolean endsAtConfluence = false;
		float confluenceX = 0.0f;
		float confluenceZ = 0.0f;
		LakeBasinData reachedLake = null;

		while (!heap.isEmpty() && expanded < maxExpandedNodes) {
			int uIdx = heap.popValue();
			if (closed[uIdx]) continue;
			closed[uIdx] = true;
			float curCost = bestCost[uIdx];
			expanded++;

			int ulx = uIdx % side;
			int ulz = uIdx / side;
			int uCx = originCx + ulx;
			int uCz = originCz + ulz;
			int uBlockX = uCx << cellShift;
			int uBlockZ = uCz << cellShift;
			int uWaterY = nodeWaterY[uIdx];
			int uCuts = cutCellsUsed[uIdx];
			int uStep = stepsFromRim[uIdx];
			int uGroundY = cellHeight[uIdx] - 1;
			byte prevDir = inDir[uIdx];

			if (uStep >= 1) {
				if (!nearbyRivers.isEmpty()) {
					float bestRivDist = Float.POSITIVE_INFINITY;
					float hitX = 0.0f;
					float hitZ = 0.0f;
					float hitY = oceanWaterY;
					for (int ri = 0, rn = nearbyRivers.size(); ri < rn; ri++) {
						RegionalRiver r = nearbyRivers.get(ri);
						if (uBlockX < r.minBlockX - cellSize || uBlockX > r.maxBlockX + cellSize
								|| uBlockZ < r.minBlockZ - cellSize || uBlockZ > r.maxBlockZ + cellSize) {
							continue;
						}
						int nNodes = r.nodeX.length;
						for (int k = 0; k < nNodes; k++) {
							if (r.waterY[k] > uWaterY + 1) continue;
							float dist = (float) Math.hypot(uBlockX - r.nodeX[k], uBlockZ - r.nodeZ[k]);
							float hitTol = Math.max(cellSize * 1.20f, r.halfWidth[k] + 2.5f);
							if (dist <= hitTol && dist < bestRivDist) {
								bestRivDist = dist;
								hitX = r.nodeX[k];
								hitZ = r.nodeZ[k];
								hitY = r.waterYFloat[k];
							}
						}
					}
					if (bestRivDist < Float.POSITIVE_INFINITY) {
						targetIdx = uIdx;
						endsAtConfluence = true;
						confluenceX = hitX;
						confluenceZ = hitZ;
						targetWaterLevel = Math.max(oceanWaterY, Math.min(uWaterY, Math.round(hitY)));
						break;
					}
				}

				if (targetLakes != null) {
					for (int li = 0, ln = targetLakes.size(); li < ln; li++) {
						LakeBasinData other = targetLakes.get(li);
						if (other.waterLevel >= lake.waterLevel - 1 || other.waterLevel > uWaterY) continue;
						if (other.startX == lake.startX && other.startZ == lake.startZ) continue;
						if (other.containsBlock(uBlockX, uBlockZ) && uGroundY < other.waterLevel) {
							targetIdx = uIdx;
							reachedLake = other;
							targetWaterLevel = other.waterLevel;
							break;
						}
					}
					if (reachedLake != null) {
						break;
					}
				}

				int uh = cellHeight[uIdx];
				boolean openSeaWater = uh <= seaLevel
						&& !heightSampler.isSolid(uBlockX, oceanWaterY, uBlockZ)
						&& !heightSampler.isSolid(uBlockX, oceanWaterY - 1, uBlockZ);
				if (openSeaWater) {
					Holder<Biome> uBiome = NoiseBiomeResolver.getNoiseBiome(uBlockX >> 2, seaLevel >> 2, uBlockZ >> 2);
					boolean isOcean = uBiome.is(BiomeTags.IS_OCEAN) || uBiome.is(BiomeTags.IS_DEEP_OCEAN);
					boolean isVanillaRiver = uBiome.is(Biomes.RIVER) || uBiome.is(Biomes.FROZEN_RIVER);
					if (isOcean || isVanillaRiver || !heightSampler.isSolid(uBlockX, oceanWaterY - 2, uBlockZ)) {
						targetIdx = uIdx;
						endsInOcean = true;
						targetWaterLevel = oceanWaterY;
						break;
					}
				}
			}

			for (int d = 0; d < 8; d++) {
				int nlx = ulx + DrainageSinkType.DX8[d];
				int nlz = ulz + DrainageSinkType.DZ8[d];
				if (nlx < 1 || nlx >= side - 1 || nlz < 1 || nlz >= side - 1) continue;

				int outDot = DrainageSinkType.DX8[d] * lake.spillOutDx + DrainageSinkType.DZ8[d] * lake.spillOutDz;
				if (uStep == 0 && (lake.spillOutDx != 0 || lake.spillOutDz != 0) && outDot < 0) {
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
					nh = heightSampler.sampleHeight(nBlockX, nBlockZ);
					cellHeight[nIdx] = (short) nh;
				}

				int groundSurfaceY = nh - 1;
				int cut = Math.max(0, groundSurfaceY - uWaterY);
				int nextStep = uStep + 1;
				int nextCuts = uCuts;
				if (nextStep <= 2) {
					if (cut > 4) continue;
				} else {
					if (cut > 2) continue;
					if (cut > 0) {
						if (uGroundY > uWaterY || uCuts + cut > maxPostLipCuts) continue;
						nextCuts = uCuts + cut;
					}
				}

				int nextWaterY = Math.max(oceanWaterY, Math.min(uWaterY, groundSurfaceY));
				int drop = uWaterY - nextWaterY;
				if (drop > 3) {
					continue;
				}
				float stepCost = (float) DrainageSinkType.STEP_DIST8[d];
				float turnPenalty = (prevDir >= 0 && prevDir != d) ? 0.12f : 0.0f;
				float spillAlign = (uStep == 0 && outDot > 0) ? -0.35f : 0.0f;
				float cutPenalty = 0.0f;
				if (cut > 0) {
					cutPenalty = nextStep <= 2 ? (cut * 6.0f) : (cut == 1 ? 18.0f : 52.0f);
				}
				float flatPenalty = (cut == 0 && groundSurfaceY >= uGroundY) ? 0.16f : 0.0f;
				float dropDiscount = drop > 0 ? Math.min(0.66f, drop * 0.12f) : 0.0f;
				float organicBias = (WorldgenMath.valueNoise2D(nBlockX * 0.024, nBlockZ * 0.024, worldSeed ^ 0x94D049BB133111EBL) - 0.5f) * 0.28f;
				float newCost = curCost + Math.max(0.32f, stepCost + turnPenalty + spillAlign + flatPenalty + organicBias - dropDiscount) + cutPenalty;

				if (newCost < bestCost[nIdx]) {
					bestCost[nIdx] = newCost;
					nodeWaterY[nIdx] = (short) nextWaterY;
					cutCellsUsed[nIdx] = (short) nextCuts;
					stepsFromRim[nIdx] = (short) nextStep;
					inDir[nIdx] = (byte) d;
					parent[nIdx] = uIdx;
					double h = heuristicWeight > 0.0f
							? computeSpillHeuristic(nCx, nCz, goalCx, goalCz, goalWeight, goalCount) * heuristicWeight
							: 0.0;
					heap.push(newCost + h, nIdx);
				}
			}
		}

		if (targetIdx < 0) {
			return null;
		}

		int[] revIdx = new int[256];
		int revLen = 0;
		int cur = targetIdx;
		while (cur >= 0) {
			if (revLen == revIdx.length) {
				revIdx = Arrays.copyOf(revIdx, revIdx.length << 1);
			}
			revIdx[revLen++] = cur;
			cur = parent[cur];
		}
		if (revLen < 2) {
			return null;
		}

		boolean hasExtraEnd = endsAtConfluence || reachedLake != null;
		int rawCount = 1 + revLen + (hasExtraEnd ? 1 : 0);
		float[] cx = new float[rawCount];
		float[] cz = new float[rawCount];
		float[] cW = new float[rawCount];
		boolean[] cPin = new boolean[rawCount];
		boolean[] cOcean = new boolean[rawCount];

		cx[0] = lake.spillAnchorX();
		cz[0] = lake.spillAnchorZ();
		cW[0] = lake.waterLevel;
		cPin[0] = true;
		cOcean[0] = false;

		int out = 1;
		for (int i = revLen - 1; i >= 0; i--) {
			int idx = revIdx[i];
			cx[out] = (originCx + (idx % side)) << cellShift;
			cz[out] = (originCz + (idx / side)) << cellShift;
			cW[out] = (i == revLen - 1)
					? lake.waterLevel
					: ((i == 0) ? Math.min(nodeWaterY[idx], targetWaterLevel) : nodeWaterY[idx]);
			cPin[out] = (i == revLen - 1) || (i == 0);
			cOcean[out] = endsInOcean && (i == 0);
			out++;
		}

		if (endsAtConfluence) {
			cx[out] = confluenceX;
			cz[out] = confluenceZ;
			cW[out] = targetWaterLevel;
			cPin[out] = true;
			cOcean[out] = false;
			out++;
		} else if (reachedLake != null) {
			float prevX = cx[out - 1];
			float prevZ = cz[out - 1];
			float toX = reachedLake.startX - prevX;
			float toZ = reachedLake.startZ - prevZ;
			float toLen = (float) Math.hypot(toX, toZ);
			float extX = prevX;
			float extZ = prevZ;
			if (toLen > 1.0e-3f) {
				float[] tryDists = {Math.max(10.0f, cellSize * 1.5f), 7.0f, 4.0f};
				for (float td : tryDists) {
					float tx = prevX + (toX / toLen) * Math.min(td, toLen);
					float tz = prevZ + (toZ / toLen) * Math.min(td, toLen);
					if (reachedLake.containsBlock(Math.round(tx), Math.round(tz))) {
						extX = tx;
						extZ = tz;
						break;
					}
				}
			}
			cx[out] = extX;
			cz[out] = extZ;
			cW[out] = reachedLake.waterLevel;
			cPin[out] = true;
			cOcean[out] = false;
			out++;
		}

		for (int i = 1; i < out; i++) {
			if (cW[i] > cW[i - 1]) cW[i] = cW[i - 1];
			if (cW[i] < oceanWaterY) cW[i] = oceanWaterY;
		}

		int ctrlCount = PolylineSimplifier.simplifyTerrainSafe(
				cx, cz, cW, cPin, out, isLitho ? 3.5f : 2.5f, isLitho ? 9.0f : 6.5f, heightSampler
		);
		if (ctrlCount < 3) {
			return null;
		}
		cx = Arrays.copyOf(cx, ctrlCount);
		cz = Arrays.copyOf(cz, ctrlCount);
		cW = Arrays.copyOf(cW, ctrlCount);
		cPin = Arrays.copyOf(cPin, ctrlCount);
		cOcean = new boolean[ctrlCount];
		if (endsInOcean) {
			cOcean[ctrlCount - 1] = true;
		}

		double lakeAreaBlocks = (double) lake.basinCellCount * (cellSize * cellSize);
		float baseQ = (float) WorldgenMath.clampDouble(
				Math.sqrt(Math.max(256.0, lakeAreaBlocks)) * (isLitho ? 0.42 : 0.55),
				16.0,
				isLitho ? 180.0 : 130.0
		);
		float[] cQ = new float[ctrlCount];
		float[] cS = new float[ctrlCount];
		double[] zProf = new double[ctrlCount];
		int[] gYCtrl = new int[ctrlCount];
		float arcAcc = 0.0f;
		for (int i = 0; i < ctrlCount; i++) {
			if (i > 0) {
				arcAcc += (float) Math.hypot(cx[i] - cx[i - 1], cz[i] - cz[i - 1]);
			}
			float qLocal = baseQ + arcAcc * (isLitho ? 0.14f : 0.12f);
			cQ[i] = qLocal;
			zProf[i] = cW[i];
			gYCtrl[i] = heightSampler.sampleHeight(Math.round(cx[i]), Math.round(cz[i])) - 1;
		}

		FastScapeProfileEvolver.evolvePolyline1D(cx, cz, cQ, cPin, cOcean, gYCtrl, zProf, 2, ctrlCount - 2, oceanWaterY, isLitho, 4.0);
		for (int i = 0; i < ctrlCount; i++) {
			cW[i] = (float) zProf[i];
			if (i < ctrlCount - 1) {
				double dIJ = Math.max(4.0, Math.hypot(cx[i + 1] - cx[i], cz[i + 1] - cz[i]));
				cS[i] = (float) Math.max(2.0e-4, (zProf[i] - zProf[i + 1]) / dIJ);
			} else {
				cS[i] = i > 0 ? cS[i - 1] : 2.0e-4f;
			}
		}

		SubdividedCurve sub = ValleyPathRouter.subdivideAndSnapToValley(
				cx, cz, cW, cQ, cS, cPin, cOcean, ctrlCount, oceanWaterY, isLitho ? 20.0f : 14.0f, 5, heightSampler
		);
		if (sub.len() < 3) {
			return null;
		}
		sub.waterY()[0] = lake.waterLevel;
		sub.pinned()[0] = true;
		if (sub.len() > 1) {
			sub.waterY()[1] = lake.waterLevel;
			sub.pinned()[1] = true;
		}

		HydraulicGeometry.Hydraulics hyd = HydraulicGeometry.evaluateHydraulics(
				sub.x(), sub.z(), sub.waterY(), sub.q(), sub.s(), sub.isOcean(), sub.len(),
				false, endsInOcean, isLitho
		);
		hyd.halfWidth()[0] = Math.min(isLitho ? 14.5f : 11.5f, hyd.halfWidth()[0] + 0.45f);

		int reachId = (lake.startX * 73428767) ^ (lake.startZ * 912931) ^ 0x4C414B45;
		MeanderEvolutionEngine.EvolvedResult evolved = MeanderEvolutionEngine.evolveMeandersIPS(
				sub, hyd, oceanWaterY, isLitho, worldSeed, reachId, false, heightSampler
		);

		float peakQ = evolved.q()[evolved.q().length - 1];
		int strahlerOrd = baseQ >= 70.0f ? 2 : 1;
		int shreveMag = Math.max(1, Math.round(baseQ / 20.0f));
		return new AlgebraicReach(
				reachId, strahlerOrd, shreveMag,
				false, endsInOcean, endsAtConfluence, false,
				true, lake.startX, lake.startZ,
				peakQ,
				evolved.x(), evolved.z(), evolved.waterY(), evolved.q(), evolved.s(),
				evolved.halfWidth(), evolved.depth(), evolved.shieldsGrainD(),
				evolved.pinned(), evolved.isOcean()
		);
	}

	private static float computeSpillHeuristic(
			int cx, int cz,
			int[] goalCx, int[] goalCz, float[] goalWeight, int goalCount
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
