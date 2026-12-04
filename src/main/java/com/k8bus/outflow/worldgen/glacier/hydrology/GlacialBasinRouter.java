package com.k8bus.outflow.worldgen.glacier.hydrology;

import com.k8bus.outflow.worldgen.util.MinDoubleHeap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.DIST8;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.DX8;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.DZ8;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.G;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.RHO_W;

/**
 * Ekstrakcja niecek docelowych (jeziora polodowcowe / zaporowe i ocean) na siatce SIA oraz
 * trasowanie A* sandrów proglacjalnych i tuneli pod-/englacjalnych między nieckami wg potencjału Shreve'a.
 */
final class GlacialBasinRouter {
	private GlacialBasinRouter() {
	}

	/** Opis niecki docelowej (jezioro polodowcowe / zaporowe lub ocean). */
	static final class BasinTarget {
		final int id;
		final float waterY;
		final float centerX;
		final float centerZ;
		final int cellCount;
		final boolean isOcean;

		BasinTarget(int id, float waterY, float centerX, float centerZ, int cellCount, boolean isOcean) {
			this.id = id;
			this.waterY = waterY;
			this.centerX = centerX;
			this.centerZ = centerZ;
			this.cellCount = cellCount;
			this.isOcean = isOcean;
		}
	}

	static List<BasinTarget> extractBasinTargets(
			int gridW,
			int seaLevel,
			float[] bed,
			float[] ice,
			short[] lakeW,
			int[] basinIdGrid
	) {
		int area = gridW * gridW;
		List<BasinTarget> targets = new ArrayList<>(8);
		int[] queue = new int[area];
		int nextId = 0;

		for (int i = 0; i < area; i++) {
			if (basinIdGrid[i] >= 0) continue;
			boolean isLake = lakeW[i] != Short.MIN_VALUE;
			boolean isOcean = !isLake && bed[i] <= seaLevel && ice[i] < 1.5f;
			if (!isLake && !isOcean) continue;

			int id = nextId++;
			int qHead = 0;
			int qTail = 0;
			queue[qTail++] = i;
			basinIdGrid[i] = id;
			double sumX = 0.0;
			double sumZ = 0.0;
			double sumW = 0.0;
			int count = 0;

			while (qHead < qTail) {
				int u = queue[qHead++];
				int ux = u % gridW;
				int uz = u / gridW;
				sumX += ux;
				sumZ += uz;
				sumW += isLake ? lakeW[u] : seaLevel;
				count++;

				for (int d = 0; d < 4; d++) {
					int nx = ux + DX8[d];
					int nz = uz + DZ8[d];
					if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridW) continue;
					int v = nz * gridW + nx;
					if (basinIdGrid[v] >= 0) continue;
					if (isLake) {
						if (lakeW[v] != Short.MIN_VALUE && Math.abs(lakeW[v] - lakeW[u]) <= 2) {
							basinIdGrid[v] = id;
							queue[qTail++] = v;
						}
					} else {
						if (lakeW[v] == Short.MIN_VALUE && bed[v] <= seaLevel && ice[v] < 1.5f) {
							basinIdGrid[v] = id;
							queue[qTail++] = v;
						}
					}
				}
			}

			if (count >= (isOcean ? 6 : 3)) {
				targets.add(new BasinTarget(
						id, (float) (sumW / count),
						(float) (sumX / count), (float) (sumZ / count),
						count, isOcean
				));
			}
		}
		return targets;
	}

	static boolean hasLowerTargetBasin(float waterY, int excludeId, List<BasinTarget> targets) {
		for (int i = 0; i < targets.size(); i++) {
			BasinTarget t = targets.get(i);
			if (t.id != excludeId && t.waterY <= waterY - 1.5f) {
				return true;
			}
		}
		return false;
	}

	static float computeBasinHeuristic(int gx, int gz, float waterY, int excludeId, List<BasinTarget> targets) {
		float best = Float.POSITIVE_INFINITY;
		for (int i = 0; i < targets.size(); i++) {
			BasinTarget t = targets.get(i);
			if (t.id == excludeId || t.waterY > waterY + 1.0f) continue;
			float dist = (float) Math.hypot(gx - t.centerX, gz - t.centerZ);
			if (dist < best) {
				best = dist;
			}
		}
		return Float.isFinite(best) ? best : 0.0f;
	}

	static int[] findBestBasinIceInlet(
			BasinTarget src,
			int gridW,
			float[] ice,
			int[] basinIdGrid,
			List<BasinTarget> targets
	) {
		int area = gridW * gridW;
		int bestSrcCell = -1;
		int bestIceCell = -1;
		float bestScore = Float.POSITIVE_INFINITY;

		for (int i = 0; i < area; i++) {
			if (basinIdGrid[i] != src.id) continue;
			int ux = i % gridW;
			int uz = i / gridW;
			for (int d = 0; d < 4; d++) {
				int nx = ux + DX8[d];
				int nz = uz + DZ8[d];
				if (nx < 1 || nx >= gridW - 1 || nz < 1 || nz >= gridW - 1) continue;
				int v = nz * gridW + nx;
				if (basinIdGrid[v] == src.id || ice[v] < 3.2f) continue;
				float h = computeBasinHeuristic(nx, nz, src.waterY, src.id, targets);
				if (h > 0.0f && h < bestScore) {
					bestScore = h;
					bestSrcCell = i;
					bestIceCell = v;
				}
			}
		}
		return bestIceCell >= 0 ? new int[] {bestSrcCell, bestIceCell} : null;
	}

	static List<Integer> collectThickIceSeeds(
			float[] ice,
			float[] subFlux,
			int gridW,
			float minIce,
			float minFlux
	) {
		List<Integer> seeds = new ArrayList<>(12);
		for (int z = 3; z < gridW - 3; z += 2) {
			int row = z * gridW;
			for (int x = 3; x < gridW - 3; x += 2) {
				int idx = row + x;
				if (ice[idx] >= minIce && subFlux[idx] >= minFlux) {
					seeds.add(idx);
				}
			}
		}
		seeds.sort((a, b) -> Float.compare(subFlux[b] + ice[b] * 0.5f, subFlux[a] + ice[a] * 0.5f));
		return seeds;
	}

	static List<Integer> routeProglacialAStar(
			int startCell,
			int gridW,
			int seaLevel,
			float[] bed,
			float[] ice,
			short[] lakeW,
			List<BasinTarget> targets,
			int[] basinIdGrid,
			int excludeBasinId
	) {
		int area = gridW * gridW;
		float[] bestCost = new float[area];
		Arrays.fill(bestCost, Float.POSITIVE_INFINITY);
		boolean[] closed = new boolean[area];
		float[] nodeWaterY = new float[area];
		int[] parent = new int[area];
		Arrays.fill(parent, -1);

		int sx = startCell % gridW;
		int sz = startCell / gridW;
		float startY = Math.max(seaLevel, bed[startCell]);
		float startH = computeBasinHeuristic(sx, sz, startY, excludeBasinId, targets);
		if (startH <= 0.0f) {
			return null;
		}
		bestCost[startCell] = 0.0f;
		nodeWaterY[startCell] = startY;

		MinDoubleHeap heap = new MinDoubleHeap(256);
		heap.push(startH * 0.65, startCell);

		int targetCell = -1;
		int expanded = 0;
		int maxExpanded = Math.min(area, 2000);

		while (!heap.isEmpty() && expanded < maxExpanded) {
			int u = heap.popValue();
			if (closed[u]) continue;
			closed[u] = true;
			float curG = bestCost[u];
			expanded++;

			int ux = u % gridW;
			int uz = u / gridW;
			float uY = nodeWaterY[u];

			if (u != startCell) {
				if (lakeW[u] != Short.MIN_VALUE && basinIdGrid[u] != excludeBasinId && lakeW[u] <= uY + 1.5f) {
					targetCell = u;
					break;
				}
				if (bed[u] <= seaLevel) {
					targetCell = u;
					break;
				}
			}

			for (int d = 0; d < 8; d++) {
				int nx = ux + DX8[d];
				int nz = uz + DZ8[d];
				if (nx < 1 || nx >= gridW - 1 || nz < 1 || nz >= gridW - 1) continue;
				int v = nz * gridW + nx;
				if (closed[v]) continue;
				if (v != startCell && ice[v] > 2.2f) continue;

				float vy = lakeW[v] != Short.MIN_VALUE ? lakeW[v] : bed[v];
				float cut = Math.max(0.0f, vy - uY);
				if (cut > 3.5f) continue;
				float nextY = Math.min(uY, vy);
				float step = (float) DIST8[d];
				float dropBonus = Math.min(0.35f, Math.max(0.0f, uY - nextY) * 0.06f);
				float cutPen = cut > 0.0f ? (cut * cut * 7.5f + cut * 4.5f) : 0.0f;
				float ng = curG + Math.max(0.55f, step - dropBonus) + cutPen;
				if (ng < bestCost[v]) {
					bestCost[v] = ng;
					nodeWaterY[v] = nextY;
					parent[v] = u;
					float h = computeBasinHeuristic(nx, nz, nextY, excludeBasinId, targets);
					heap.push(ng + h * 0.65, v);
				}
			}
		}

		if (targetCell < 0) {
			return null;
		}
		List<Integer> rev = new ArrayList<>(32);
		int cur = targetCell;
		while (cur >= 0) {
			rev.add(cur);
			if (cur == startCell) break;
			cur = parent[cur];
		}
		if (rev.size() < 3) {
			return null;
		}
		List<Integer> chain = new ArrayList<>(rev.size());
		for (int i = rev.size() - 1; i >= 0; i--) {
			chain.add(rev.get(i));
		}
		return chain;
	}

	static List<Integer> routeThroughGlacierTowardBasin(
			int startCell,
			int srcBasinId,
			float srcWaterY,
			int gridW,
			int seaLevel,
			float[] bed,
			float[] ice,
			short[] lakeW,
			double[] shrevePhi,
			List<BasinTarget> targets,
			int[] basinIdGrid
	) {
		int area = gridW * gridW;
		float[] bestCost = new float[area];
		Arrays.fill(bestCost, Float.POSITIVE_INFINITY);
		boolean[] closed = new boolean[area];
		double[] nodePhi = new double[area];
		int[] parent = new int[area];
		Arrays.fill(parent, -1);

		int sx = startCell % gridW;
		int sz = startCell / gridW;
		float startDist = computeBasinHeuristic(sx, sz, srcWaterY, srcBasinId, targets);
		double startPhi = Math.max(RHO_W * G * srcWaterY, shrevePhi[startCell]);
		bestCost[startCell] = 0.0f;
		nodePhi[startCell] = startPhi;

		MinDoubleHeap heap = new MinDoubleHeap(256);
		heap.push(startDist * 0.62, startCell);

		int targetCell = -1;
		int expanded = 0;
		int maxExpanded = Math.min(area, 1800);
		double paPerMeter = RHO_W * G;

		while (!heap.isEmpty() && expanded < maxExpanded) {
			int u = heap.popValue();
			if (closed[u]) continue;
			closed[u] = true;
			float curG = bestCost[u];
			expanded++;

			int ux = u % gridW;
			int uz = u / gridW;
			double uPhi = nodePhi[u];

			if (u != startCell) {
				if (lakeW[u] != Short.MIN_VALUE && basinIdGrid[u] != srcBasinId && lakeW[u] <= srcWaterY - 1.5f) {
					targetCell = u;
					break;
				}
				if (bed[u] <= seaLevel) {
					targetCell = u;
					break;
				}
				if (ice[u] < 1.8f) {
					float curDist = computeBasinHeuristic(ux, uz, srcWaterY, srcBasinId, targets);
					if (bed[u] <= srcWaterY - 1.0f && (startDist <= 0.0f || curDist < startDist - 1.0f)) {
						targetCell = u;
						break;
					}
					continue;
				}
			}

			for (int d = 0; d < 8; d++) {
				int nx = ux + DX8[d];
				int nz = uz + DZ8[d];
				if (nx < 1 || nx >= gridW - 1 || nz < 1 || nz >= gridW - 1) continue;
				int v = nz * gridW + nx;
				if (closed[v] || basinIdGrid[v] == srcBasinId) continue;

				double vPhi = shrevePhi[v];
				double cutHeadM = Math.max(0.0, (vPhi - uPhi) / paPerMeter);
				if (cutHeadM > 5.5) continue;
				double nextPhi = Math.min(uPhi, vPhi);
				float step = (float) DIST8[d];
				float dropBonus = (float) Math.min(0.35, Math.max(0.0, (uPhi - nextPhi) / paPerMeter) * 0.04);
				float cutPen = cutHeadM > 0.0 ? (float) (cutHeadM * cutHeadM * 6.0 + cutHeadM * 3.5) : 0.0f;
				float ng = curG + Math.max(0.55f, step - dropBonus) + cutPen;
				if (ng < bestCost[v]) {
					bestCost[v] = ng;
					nodePhi[v] = nextPhi;
					parent[v] = u;
					float h = computeBasinHeuristic(nx, nz, srcWaterY, srcBasinId, targets);
					heap.push(ng + h * 0.62, v);
				}
			}
		}

		if (targetCell < 0) return null;
		List<Integer> rev = new ArrayList<>(32);
		int cur = targetCell;
		while (cur >= 0) {
			rev.add(cur);
			if (cur == startCell) break;
			cur = parent[cur];
		}
		if (rev.size() < 3) return null;
		List<Integer> chain = new ArrayList<>(rev.size());
		for (int i = rev.size() - 1; i >= 0; i--) {
			chain.add(rev.get(i));
		}
		return chain;
	}
}
