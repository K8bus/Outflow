package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;

/**
 * Silnik rzeźbienia klifów cielenia na jeziorach: odcinanie cienkich pływających obrzeży,
 * wysuwanie czół w głęboką wodę, rzutowanie korony klifu oraz usuwanie drobnych skrawków po cieleniu.
 */
final class SiaCalvingEngine {
	private SiaCalvingEngine() {
	}

	/**
	 * Przebieg rzeźbiący dla alpejskich lodowców kończących się w jeziorach:
	 * <ol>
	 *   <li>Odłamuje (cieli) cienkie pływające obrzeża wysunięte zbyt daleko na jezioro.</li>
	 *   <li>Wysuwa uziemione czoła przybrzeżne o 1–2 komórki (8–16 bloków) w głąb głębokiej wody jeziora.</li>
	 *   <li>Rzutuje górną powierzchnię lodowca dolinnego pod łagodnym nachyleniem ku pionowej ścianie cielenia.</li>
	 * </ol>
	 */
	static void advanceAndSculptCalvingCliffs(
			float[] ice,
			float[] bed,
			float[] hydBed,
			short[] lakeW,
			short[] lakeShoreDist,
			boolean[] damWallMask,
			float[] surfScratch,
			float[] tmpScratch,
			int w,
			int h,
			float scale,
			float maxThickness,
			boolean isLitho
	) {
		int area = w * h;
		float effScale = Math.max(0.5f, scale);
		float calveMinH = (isLitho ? 5.2f : 4.2f) * effScale;
		int maxCalveDist = isLitho ? 56 : 40;

		for (int i = 0; i < area; i++) {
			if (damWallMask != null && damWallMask[i]) {
				continue;
			}
			short lw = lakeW[i];
			if (lw != SiaGlacierConfig.UNSET_LAKE && bed[i] < lw && ice[i] > 0.0f) {
				if (ice[i] < calveMinH || lakeShoreDist[i] > maxCalveDist) {
					ice[i] = 0.0f;
				}
			}
		}

		for (int pass = 0; pass < 2; pass++) {
			int maxStepShoreDist = pass == 0 ? 12 : 20;
			int minOpenWaterAhead = pass == 0 ? 1 : 2;
			System.arraycopy(ice, 0, tmpScratch, 0, area);
			for (int gz = 2; gz < h - 2; gz++) {
				int row = gz * w;
				for (int gx = 2; gx < w - 2; gx++) {
					int idx = row + gx;
					if (ice[idx] > 0.0f) continue;
					short lw = lakeW[idx];
					if (lw == SiaGlacierConfig.UNSET_LAKE || bed[idx] >= lw - 0.6f || lakeShoreDist[idx] > maxStepShoreDist) {
						continue;
					}

					int glacierNeighbors = 0;
					boolean orthoGlacier = false;
					float bestParentS = Float.NEGATIVE_INFINITY;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + SiaGlacierConfig.DZ8[d] * w + SiaGlacierConfig.DX8[d];
						float nh = ice[nIdx];
						if (nh >= 2.8f) {
							float ns = hydBed[nIdx] + nh;
							if (ns >= lw + 3.2f) {
								glacierNeighbors++;
								if (d < 4) orthoGlacier = true;
								if (ns > bestParentS) bestParentS = ns;
							}
						}
					}
					if (!orthoGlacier && glacierNeighbors < 2) continue;

					int openAhead = 0;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + SiaGlacierConfig.DZ8[d] * w + SiaGlacierConfig.DX8[d];
						if (lakeW[nIdx] == lw && bed[nIdx] < lw - 1.4f && ice[nIdx] <= 0.0f
								&& lakeShoreDist[nIdx] >= lakeShoreDist[idx]) {
							openAhead++;
						}
					}
					if (openAhead >= minOpenWaterAhead) {
						float targetH = Math.max(calveMinH + 1.5f, (bestParentS - 0.75f) - hydBed[idx]);
						tmpScratch[idx] = Math.min(maxThickness, targetH);
					}
				}
			}
			System.arraycopy(tmpScratch, 0, ice, 0, area);
		}

		prunePostCalvingSpecks(ice, w, h, SiaGlacierConfig.POST_CALVING_MIN_CELLS);

		byte[] cliffDist = new byte[area];
		Arrays.fill(cliffDist, (byte) 127);
		short[] refLake = new short[area];
		Arrays.fill(refLake, SiaGlacierConfig.UNSET_LAKE);
		int[] queue = new int[area];
		int head = 0;
		int tail = 0;

		for (int gz = 1; gz < h - 1; gz++) {
			int row = gz * w;
			for (int gx = 1; gx < w - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f) continue;
				short touchLw = SiaGlacierConfig.UNSET_LAKE;
				for (int d = 0; d < 8; d++) {
					int nIdx = idx + SiaGlacierConfig.DZ8[d] * w + SiaGlacierConfig.DX8[d];
					short nlw = lakeW[nIdx];
					if (nlw != SiaGlacierConfig.UNSET_LAKE && ice[nIdx] <= 0.0f && bed[nIdx] < nlw - 0.4f) {
						if (touchLw == SiaGlacierConfig.UNSET_LAKE || nlw > touchLw) {
							touchLw = nlw;
						}
					}
				}
				if (touchLw != SiaGlacierConfig.UNSET_LAKE) {
					cliffDist[idx] = 0;
					refLake[idx] = touchLw;
					queue[tail++] = idx;
				}
			}
		}

		if (tail == 0) {
			return;
		}

		while (head < tail) {
			int cur = queue[head++];
			int nextD = cliffDist[cur] + 1;
			if (nextD > 7) continue;
			int cx = cur % w;
			int cz = cur / w;
			for (int d = 0; d < 4; d++) {
				int nx = cx + SiaGlacierConfig.DX4[d];
				int nz = cz + SiaGlacierConfig.DZ4[d];
				if (nx <= 0 || nx >= w - 1 || nz <= 0 || nz >= h - 1) continue;
				int nIdx = nz * w + nx;
				if (ice[nIdx] > 0.0f && cliffDist[nIdx] > nextD) {
					cliffDist[nIdx] = (byte) nextD;
					refLake[nIdx] = refLake[cur];
					queue[tail++] = nIdx;
				}
			}
		}

		float[] upslopePeakS = new float[area];
		for (int i = 0; i < area; i++) {
			float s = hydBed[i] + ice[i];
			surfScratch[i] = s;
			upslopePeakS[i] = s;
		}
		for (int pass = 0; pass < 6; pass++) {
			System.arraycopy(upslopePeakS, 0, tmpScratch, 0, area);
			for (int gz = 1; gz < h - 1; gz++) {
				int row = gz * w;
				for (int gx = 1; gx < w - 1; gx++) {
					int idx = row + gx;
					if (cliffDist[idx] > 6 || ice[idx] <= 0.0f) continue;
					float best = upslopePeakS[idx];
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + SiaGlacierConfig.DZ8[d] * w + SiaGlacierConfig.DX8[d];
						if (ice[nIdx] > 0.0f && upslopePeakS[nIdx] > best) {
							best = upslopePeakS[nIdx];
						}
					}
					tmpScratch[idx] = best;
				}
			}
			System.arraycopy(tmpScratch, 0, upslopePeakS, 0, area);
		}

		for (int pass = 0; pass < 5; pass++) {
			System.arraycopy(surfScratch, 0, tmpScratch, 0, area);
			for (int gz = 1; gz < h - 1; gz++) {
				int row = gz * w;
				for (int gx = 1; gx < w - 1; gx++) {
					int idx = row + gx;
					int cd = cliffDist[idx];
					if (cd > 5 || ice[idx] <= 0.0f) continue;
					float bestProj = surfScratch[idx];
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + SiaGlacierConfig.DZ8[d] * w + SiaGlacierConfig.DX8[d];
						if (ice[nIdx] > 0.0f && cliffDist[nIdx] >= cd) {
							float cand = surfScratch[nIdx] - SiaGlacierConfig.DIST8[d] * 0.76f;
							if (cand > bestProj) {
								bestProj = cand;
							}
						}
					}
					float wProj = 1.0f - (float) WorldgenMath.smoothstep(2.5, 5.8, cd);
					tmpScratch[idx] = surfScratch[idx] + (bestProj - surfScratch[idx]) * wProj;
				}
			}
			System.arraycopy(tmpScratch, 0, surfScratch, 0, area);
		}

		for (int i = 0; i < area; i++) {
			int cd = cliffDist[i];
			if (cd > 4 || ice[i] <= 0.0f || refLake[i] == SiaGlacierConfig.UNSET_LAKE) continue;
			boolean isDamWall = damWallMask != null && damWallMask[i];
			float lw = refLake[i];
			float feedingRise = Math.max(0.0f, upslopePeakS[i] - lw);
			float minFreeboard = isDamWall ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 12.0f;
			float targetFreeboard = WorldgenMath.clamp(feedingRise * 0.50f, minFreeboard, isLitho ? 25.0f : 20.0f) * effScale;
			float capS = isDamWall
					? Math.max(lw + SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE, upslopePeakS[i] - 0.4f)
					: Math.max(lw + 11.5f * effScale, upslopePeakS[i] - 0.8f);
			float floorS = Math.min(capS, lw + targetFreeboard + cd * 0.72f * effScale);
			if (floorS > surfScratch[i]) {
				float wFloor = 1.0f - (float) WorldgenMath.smoothstep(1.5, 4.8, cd);
				surfScratch[i] += (floorS - surfScratch[i]) * wFloor;
			}
		}

		for (int pass = 0; pass < 2; pass++) {
			System.arraycopy(surfScratch, 0, tmpScratch, 0, area);
			for (int gz = 1; gz < h - 1; gz++) {
				int row = gz * w;
				for (int gx = 1; gx < w - 1; gx++) {
					int idx = row + gx;
					int cd = cliffDist[idx];
					if (cd > 5 || ice[idx] <= 0.0f) continue;
					float sum = surfScratch[idx] * 3.0f;
					float wSum = 3.0f;
					for (int d = 0; d < 4; d++) {
						int nIdx = idx + SiaGlacierConfig.DZ4[d] * w + SiaGlacierConfig.DX4[d];
						if (ice[nIdx] > 0.0f) {
							sum += surfScratch[nIdx];
							wSum += 1.0f;
						}
					}
					float smoothed = sum / wSum;
					if (cd == 0 && refLake[idx] != SiaGlacierConfig.UNSET_LAKE) {
						boolean isDamWall = damWallMask != null && damWallMask[idx];
						float minEdgeLift = isDamWall ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : (11.5f * effScale);
						smoothed = Math.max(smoothed, refLake[idx] + minEdgeLift);
					}
					tmpScratch[idx] = smoothed;
				}
			}
			System.arraycopy(tmpScratch, 0, surfScratch, 0, area);
		}

		for (int i = 0; i < area; i++) {
			if (cliffDist[i] <= 5 && ice[i] > 0.0f) {
				boolean isDamWall = damWallMask != null && damWallMask[i];
				float minH = isDamWall
						? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE
						: ((lakeW[i] != SiaGlacierConfig.UNSET_LAKE && bed[i] < lakeW[i]) ? calveMinH : SiaGlacierConfig.MIN_CELL_ICE);
				ice[i] = WorldgenMath.clamp(surfScratch[i] - hydBed[i], minH, maxThickness);
			}
		}
	}

	/**
	 * Usuwa małe, odizolowane skrawki lodu o liczbie komórek mniejszej niż {@code minCells}
	 * pozostałe po etapie cielenia, z pominięciem składowych stykających się z krawędzią halo.
	 */
	private static void prunePostCalvingSpecks(float[] ice, int w, int h, int minCells) {
		int area = w * h;
		boolean[] visited = new boolean[area];
		int[] queue = new int[area];

		for (int i = 0; i < area; i++) {
			if (visited[i] || ice[i] <= 0.0f) continue;
			int head = 0;
			int tail = 0;
			visited[i] = true;
			queue[tail++] = i;
			boolean touchesHaloBorder = false;

			while (head < tail) {
				int cur = queue[head++];
				int cx = cur % w;
				int cz = cur / w;
				if (cx <= 1 || cx >= w - 2 || cz <= 1 || cz >= h - 2) {
					touchesHaloBorder = true;
				}
				for (int d = 0; d < 4; d++) {
					int nx = cx + SiaGlacierConfig.DX4[d];
					int nz = cz + SiaGlacierConfig.DZ4[d];
					if (nx < 0 || nx >= w || nz < 0 || nz >= h) continue;
					int nIdx = nz * w + nx;
					if (!visited[nIdx] && ice[nIdx] > 0.0f) {
						visited[nIdx] = true;
						queue[tail++] = nIdx;
					}
				}
			}

			if (!touchesHaloBorder && tail < minCells) {
				for (int k = 0; k < tail; k++) {
					ice[queue[k]] = 0.0f;
				}
			}
		}
	}
}
