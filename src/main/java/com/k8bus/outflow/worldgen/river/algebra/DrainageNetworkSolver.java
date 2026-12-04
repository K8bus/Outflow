package com.k8bus.outflow.worldgen.river.algebra;

import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.util.MinDoubleHeap;
import java.util.Arrays;

/**
 * Rozwiązuje kompletną algebrę spływu dla całego {@link MegaRegion} na poszerzonej siatce {@code 304x304}:
 * Priority-Flood z ε-gradientem, acykliczny DAG D8, sortowanie topologiczne Kahna, akumulację D8 + MFD-p,
 * ekstrakcję domkniętego topologicznie drzewa rzecznego, rzędowość Strahlera/Shreve'a oraz wskaźnik Hortona.
 */
public final class DrainageNetworkSolver {
	private DrainageNetworkSolver() {
	}

	public static SolvedDrainageNetwork solveMegaDrainage(
			RegionPos.RegionContext ctx,
			MegaRegion mega
	) {
		RegionProfile profile = mega.profile;
		boolean isLitho = profile == RegionProfile.MEGA;
		int cellShift = profile.megaCellShift - 2;
		int cellSize = 1 << cellShift;
		int coreCells = profile.megaCoreCells << 2;
		int haloCells = 24;
		int side = coreCells + (haloCells << 1);
		int area = side * side;

		int minBlockX = mega.minBlockX;
		int minBlockZ = mega.minBlockZ;
		int seaLevel = mega.seaLevel;
		int oceanWaterY = seaLevel - 1;

		DrainageGridSampler.SampledDrainageGrid sampled = DrainageGridSampler.sampleGrid(
				ctx, mega, side, haloCells, cellShift, cellSize, minBlockX, minBlockZ, seaLevel, oceanWaterY
		);
		short[] prelimY = sampled.prelimY();
		byte[] sinkType = sampled.sinkType();
		float[] localRunoff = sampled.localRunoff();
		float[] portalInflow = sampled.portalInflow();
		boolean[] incomingPortal = sampled.incomingPortal();

		double[] filledZ = new double[area];
		boolean[] visited = new boolean[area];
		int[] pfParent = new int[area];
		Arrays.fill(pfParent, -1);

		MinDoubleHeap heap = new MinDoubleHeap(area + 1);
		for (int idx = 0; idx < area; idx++) {
			byte st = sinkType[idx];
			if (st != DrainageSinkType.SINK_NONE) {
				visited[idx] = true;
				double seedZ = (st == DrainageSinkType.SINK_OCEAN || st == DrainageSinkType.SINK_PORTAL)
						? (seaLevel - 2.0)
						: Math.max((double) seaLevel, (double) prelimY[idx]);
				filledZ[idx] = seedZ;
				heap.push(seedZ, idx);
			}
		}

		while (!heap.isEmpty()) {
			double uZ = heap.peekKey();
			int u = heap.popValue();
			if (uZ > filledZ[u] + 1.0e-9) {
				continue;
			}
			int ux = u % side;
			int uz = u / side;
			for (int d = 0; d < 8; d++) {
				int vx = ux + DrainageSinkType.DX8[d];
				int vz = uz + DrainageSinkType.DZ8[d];
				if (vx < 0 || vx >= side || vz < 0 || vz >= side) {
					continue;
				}
				int v = vz * side + vx;
				if (visited[v]) {
					continue;
				}
				visited[v] = true;
				double minZ = uZ + 1.0e-3 * DrainageSinkType.STEP_DIST8[d];
				double vBase = Math.max(seaLevel - 1.0, (double) prelimY[v]);
				double vFilled = Math.max(vBase, minZ);
				filledZ[v] = vFilled;
				pfParent[v] = u;
				heap.push(vFilled, v);
			}
		}

		int[] flowTo = new int[area];
		Arrays.fill(flowTo, -1);
		float[] slopeS = new float[area];
		int[] inDegree = new int[area];

		for (int idx = 0; idx < area; idx++) {
			if (sinkType[idx] != DrainageSinkType.SINK_NONE) {
				continue;
			}
			int ux = idx % side;
			int uz = idx / side;
			double zI = filledZ[idx];
			int bestJ = pfParent[idx];
			double bestSlope = (bestJ >= 0)
					? (zI - filledZ[bestJ]) / (cellSize * DrainageSinkType.distCells(ux, uz, bestJ % side, bestJ / side))
					: -1.0;

			for (int d = 0; d < 8; d++) {
				int vx = ux + DrainageSinkType.DX8[d];
				int vz = uz + DrainageSinkType.DZ8[d];
				if (vx < 0 || vx >= side || vz < 0 || vz >= side) {
					continue;
				}
				int j = vz * side + vx;
				double dz = zI - filledZ[j];
				if (dz > 1.0e-7) {
					double s = dz / (cellSize * DrainageSinkType.STEP_DIST8[d]);
					if (s > bestSlope + 1.0e-11) {
						bestSlope = s;
						bestJ = j;
					}
				}
			}
			flowTo[idx] = bestJ;
			if (bestJ >= 0) {
				inDegree[bestJ]++;
				slopeS[idx] = (float) Math.max(1.0e-4, bestSlope);
			}
		}

		int[] topoOrder = new int[area];
		int qHead = 0;
		int qTail = 0;
		for (int i = 0; i < area; i++) {
			if (inDegree[i] == 0) {
				topoOrder[qTail++] = i;
			}
		}
		while (qHead < qTail) {
			int u = topoOrder[qHead++];
			int j = flowTo[u];
			if (j >= 0 && --inDegree[j] == 0) {
				topoOrder[qTail++] = j;
			}
		}
		int topoCount = qTail;

		float[] dischargeQ = new float[area];
		float[] areaMfd = new float[area];
		for (int i = 0; i < area; i++) {
			dischargeQ[i] = localRunoff[i];
			areaMfd[i] = sinkType[i] == DrainageSinkType.SINK_OCEAN ? 0.0f : 0.25f;
		}

		double[] mfdWeights = new double[8];
		int[] mfdNeighbors = new int[8];

		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (portalInflow[i] > dischargeQ[i]) {
				dischargeQ[i] = portalInflow[i];
			}
			int j = flowTo[i];
			if (j >= 0) {
				dischargeQ[j] += dischargeQ[i];
			}
			if (sinkType[i] == DrainageSinkType.SINK_NONE && areaMfd[i] > 0.0f) {
				int ux = i % side;
				int uz = i / side;
				double zI = filledZ[i];
				double sumW = 0.0;
				int cnt = 0;
				for (int d = 0; d < 8; d++) {
					int vx = ux + DrainageSinkType.DX8[d];
					int vz = uz + DrainageSinkType.DZ8[d];
					if (vx < 0 || vx >= side || vz < 0 || vz >= side) continue;
					int nb = vz * side + vx;
					double dz = zI - filledZ[nb];
					if (dz > 1.0e-7) {
						double s = dz / (cellSize * DrainageSinkType.STEP_DIST8[d]);
						double w = s * s;
						mfdWeights[cnt] = w;
						mfdNeighbors[cnt] = nb;
						sumW += w;
						cnt++;
					}
				}
				if (sumW > 0.0) {
					double inv = areaMfd[i] / sumW;
					for (int k = 0; k < cnt; k++) {
						areaMfd[mfdNeighbors[k]] += (float) (mfdWeights[k] * inv);
					}
				} else if (j >= 0) {
					areaMfd[j] += areaMfd[i];
				}
			}
		}

		float qHeadCrit = isLitho ? 18.0f : 20.0f;
		float qTrunkCrit = isLitho ? 44.0f : 52.0f;
		float streamPowerCrit = isLitho ? 0.0045f : 0.0065f;
		float maxAllowedBarrier = isLitho ? 28.0f : 20.0f;

		boolean[] reachesValidRoot = new boolean[area];
		byte[] rootTypeOf = new byte[area];
		for (int t = topoCount - 1; t >= 0; t--) {
			int i = topoOrder[t];
			byte st = sinkType[i];
			if (st != DrainageSinkType.SINK_NONE) {
				reachesValidRoot[i] = true;
				rootTypeOf[i] = st;
			} else {
				int j = flowTo[i];
				if (j >= 0 && reachesValidRoot[j]) {
					double localSpill = filledZ[i] - prelimY[i];
					if (localSpill <= maxAllowedBarrier) {
						reachesValidRoot[i] = true;
						rootTypeOf[i] = rootTypeOf[j];
					}
				}
			}
		}

		boolean[] active = new boolean[area];
		for (int i = 0; i < area; i++) {
			if (sinkType[i] == DrainageSinkType.SINK_OCEAN || !reachesValidRoot[i]) {
				continue;
			}
			float q = dischargeQ[i];
			float s = slopeS[i];
			float streamPower = areaMfd[i] * s * s;
			boolean highlandStreamHead = prelimY[i] >= seaLevel + 16 && q >= qHeadCrit && streamPower >= streamPowerCrit;
			boolean lowlandTrunk = q >= qTrunkCrit && (rootTypeOf[i] == DrainageSinkType.SINK_OCEAN
					|| rootTypeOf[i] == DrainageSinkType.SINK_PORTAL
					|| q >= qTrunkCrit * 1.45f);
			if (incomingPortal[i] || highlandStreamHead || lowlandTrunk) {
				active[i] = true;
			}
		}

		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (!active[i]) continue;
			int j = flowTo[i];
			if (j >= 0) {
				active[j] = true;
			}
		}

		int[] maxUpLen = new int[area];
		int[] activeChildrenCount = new int[area];
		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (!active[i]) continue;
			int curLen = maxUpLen[i] + 1;
			int j = flowTo[i];
			if (j >= 0 && active[j]) {
				activeChildrenCount[j]++;
				if (curLen > maxUpLen[j]) {
					maxUpLen[j] = curLen;
				}
			}
		}
		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (!active[i] || incomingPortal[i] || sinkType[i] != DrainageSinkType.SINK_NONE) continue;
			if (activeChildrenCount[i] == 0 && maxUpLen[i] <= 1) {
				int j = flowTo[i];
				if (j >= 0 && activeChildrenCount[j] >= 2 && sinkType[j] == DrainageSinkType.SINK_NONE) {
					active[i] = false;
					activeChildrenCount[j]--;
				}
			}
		}

		int[] strahler = new int[area];
		int[] shreve = new int[area];
		int[] childMaxOrder = new int[area];
		int[] childMaxCount = new int[area];
		int maxStrahler = 0;
		int activeNodeCount = 0;

		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (!active[i]) continue;
			activeNodeCount++;

			int w;
			int mu;
			if (shreve[i] == 0) {
				w = incomingPortal[i] ? Math.max(2, (int) Math.min(4, Math.round(Math.log(Math.max(4.0, dischargeQ[i])) / Math.log(4.0)))) : 1;
				mu = incomingPortal[i] ? Math.max(2, (int) Math.round(dischargeQ[i] / 25.0f)) : 1;
			} else {
				w = (childMaxCount[i] >= 2) ? (childMaxOrder[i] + 1) : childMaxOrder[i];
				mu = shreve[i];
			}
			strahler[i] = w;
			shreve[i] = mu;
			if (w > maxStrahler) maxStrahler = w;

			int j = flowTo[i];
			if (j >= 0 && active[j]) {
				shreve[j] += mu;
				if (w > childMaxOrder[j]) {
					childMaxOrder[j] = w;
					childMaxCount[j] = 1;
				} else if (w == childMaxOrder[j]) {
					childMaxCount[j]++;
				}
			}
		}

		if (activeNodeCount == 0) {
			return new SolvedDrainageNetwork(
					side, coreCells, haloCells, cellShift, cellSize,
					minBlockX, minBlockZ, seaLevel, oceanWaterY,
					prelimY, filledZ, sinkType, flowTo, topoOrder,
					dischargeQ, areaMfd, slopeS, active, incomingPortal,
					strahler, shreve, new float[area], new int[area],
					0, 0, 0.0f
			);
		}

		float hortonRb = computeHortonRb(active, flowTo, strahler, maxStrahler);
		FastScapeProfileEvolver.NetworkProfileResult evolved = FastScapeProfileEvolver.evolveOnDrainageTree(
				ctx, side, haloCells, cellShift, cellSize, minBlockX, minBlockZ, seaLevel, oceanWaterY, isLitho,
				sinkType, flowTo, topoOrder, topoCount, dischargeQ, slopeS, active, activeNodeCount
		);

		return new SolvedDrainageNetwork(
				side, coreCells, haloCells, cellShift, cellSize,
				minBlockX, minBlockZ, seaLevel, oceanWaterY,
				prelimY, filledZ, sinkType, flowTo, topoOrder,
				dischargeQ, areaMfd, slopeS, active, incomingPortal,
				strahler, shreve, evolved.fastScapeZ(), evolved.groundY3D(),
				maxStrahler, activeNodeCount, hortonRb
		);
	}

	private static float computeHortonRb(boolean[] active, int[] flowTo, int[] strahler, int maxOrder) {
		if (maxOrder < 2) {
			return 0.0f;
		}
		int[] streamCounts = new int[maxOrder + 1];
		for (int i = 0; i < active.length; i++) {
			if (!active[i]) continue;
			int w = strahler[i];
			if (w <= 0 || w > maxOrder) continue;
			int j = flowTo[i];
			if (j < 0 || !active[j] || strahler[j] != w) {
				streamCounts[w]++;
			}
		}
		double sumRatio = 0.0;
		int pairs = 0;
		for (int w = 1; w < maxOrder; w++) {
			if (streamCounts[w + 1] > 0 && streamCounts[w] > 0) {
				sumRatio += (double) streamCounts[w] / (double) streamCounts[w + 1];
				pairs++;
			}
		}
		return pairs > 0 ? (float) (sumRatio / pairs) : 0.0f;
	}
}
