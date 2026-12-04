package com.k8bus.outflow.worldgen.river.geometry;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;

/**
 * Dopasowanie osi łamanej rzeki do rzeźby terenu 3D:
 * relaksacja Laplasjanowa z ochroną zboczy, centrowanie osi w thalwegu
 * oraz globalna optymalizacja korytarza dolinowego metodą Viterbiego (DP).
 */
public final class PolylineTerrainFitter {
	private PolylineTerrainFitter() {
	}

	/**
	 * Zabezpieczona terenowo relaksacja Laplasjanowa surowej łamanej kratowej (np. krok 4 lub 8 bloków z A*).
	 */
	public static void relaxPolylineTerrainSafe(
			float[] x,
			float[] z,
			float[] waterY,
			boolean[] pinned,
			int n,
			int passes,
			int maxAllowedCut,
			FastHeightSampler heightSampler
	) {
		if (n < 3 || passes <= 0) {
			return;
		}
		float[] nextX = new float[n];
		float[] nextZ = new float[n];
		for (int pass = 0; pass < passes; pass++) {
			nextX[0] = x[0];
			nextZ[0] = z[0];
			nextX[n - 1] = x[n - 1];
			nextZ[n - 1] = z[n - 1];

			for (int i = 1; i < n - 1; i++) {
				if (pinned != null && pinned[i]) {
					nextX[i] = x[i];
					nextZ[i] = z[i];
					continue;
				}
				if (Math.abs(waterY[i - 1] - waterY[i]) >= 3.5f || Math.abs(waterY[i] - waterY[i + 1]) >= 3.5f) {
					nextX[i] = x[i];
					nextZ[i] = z[i];
					continue;
				}
				float avgX = 0.25f * x[i - 1] + 0.50f * x[i] + 0.25f * x[i + 1];
				float avgZ = 0.25f * z[i - 1] + 0.50f * z[i] + 0.25f * z[i + 1];
				float dx = avgX - x[i];
				float dz = avgZ - z[i];
				if (dx * dx + dz * dz < 1.0e-4f) {
					nextX[i] = x[i];
					nextZ[i] = z[i];
					continue;
				}

				float chosenX = x[i];
				float chosenZ = z[i];
				float v0x = x[i] - x[i - 1];
				float v0z = z[i] - z[i - 1];
				float v1x = x[i + 1] - x[i];
				float v1z = z[i + 1] - z[i];
				float l0 = (float) Math.hypot(v0x, v0z);
				float l1 = (float) Math.hypot(v1x, v1z);
				float cosAng = (l0 > 1.0e-3f && l1 > 1.0e-3f) ? (v0x * v1x + v0z * v1z) / (l0 * l1) : 1.0f;
				int cornerBonus = cosAng < 0.45f ? 2 : (cosAng < 0.72f ? 1 : 0);
				int curGy = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
				float maxGround = waterY[i] + maxAllowedCut + cornerBonus;
				if (curGy <= waterY[i] + 2.0f) {
					maxGround = Math.min(maxGround, curGy + 1.5f);
				}
				float[] alphas = {1.0f, 0.65f, 0.35f, 0.15f};
				for (float alpha : alphas) {
					float cx = x[i] + dx * alpha;
					float cz = z[i] + dz * alpha;
					int gy = heightSampler.sampleHeightQuantized(Math.round(cx), Math.round(cz)) - 1;
					if (gy <= maxGround || gy < curGy) {
						chosenX = cx;
						chosenZ = cz;
						break;
					}
				}
				nextX[i] = chosenX;
				nextZ[i] = chosenZ;
			}
			System.arraycopy(nextX, 0, x, 0, n);
			System.arraycopy(nextZ, 0, z, 0, n);
		}
	}

	/**
	 * Ściąga oś rzeki ze zbocza poprzecznego do lokalnego dna doliny (thalwegu).
	 */
	public static void centerPolylineInValley(
			float[] x,
			float[] z,
			float[] waterY,
			float[] halfWidth,
			boolean[] pinned,
			int n,
			int passes,
			int minBoundX,
			int maxBoundX,
			int minBoundZ,
			int maxBoundZ,
			FastHeightSampler heightSampler
	) {
		if (n < 4 || passes <= 0) {
			return;
		}
		float[] shift = new float[n];
		float[] tmp = new float[n];
		float[] normX = new float[n];
		float[] normZ = new float[n];

		for (int pass = 0; pass < passes; pass++) {
			Arrays.fill(shift, 0.0f);
			for (int i = 0; i < n; i++) {
				int p0 = Math.max(0, i - 2);
				int p1 = Math.min(n - 1, i + 2);
				float tx = x[p1] - x[p0];
				float tz = z[p1] - z[p0];
				float len = (float) Math.hypot(tx, tz);
				if (len > 1.0e-4f) {
					normX[i] = -tz / len;
					normZ[i] = tx / len;
				} else {
					normX[i] = 0.0f;
					normZ[i] = 1.0f;
				}
			}

			for (int i = 1; i < n - 1; i++) {
				if (pinned != null && pinned[i]) {
					continue;
				}
				float hw = halfWidth != null ? halfWidth[i] : 3.0f;
				float probe = WorldgenMath.clamp(hw + 2.0f, 4.0f, 9.0f);
				int gCenter = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
				int gPos = heightSampler.sampleHeightQuantized(Math.round(x[i] + normX[i] * probe), Math.round(z[i] + normZ[i] * probe)) - 1;
				int gNeg = heightSampler.sampleHeightQuantized(Math.round(x[i] - normX[i] * probe), Math.round(z[i] - normZ[i] * probe)) - 1;

				if (gPos < gCenter && gPos < gNeg) {
					float diff = Math.min(6.0f, gCenter - gPos);
					shift[i] = Math.min(probe * 0.55f, 0.75f + diff * 0.50f);
				} else if (gNeg < gCenter && gNeg < gPos) {
					float diff = Math.min(6.0f, gCenter - gNeg);
					shift[i] = -Math.min(probe * 0.55f, 0.75f + diff * 0.50f);
				}
			}

			for (int sPass = 0; sPass < 2; sPass++) {
				tmp[0] = 0.0f;
				tmp[n - 1] = 0.0f;
				for (int i = 1; i < n - 1; i++) {
					if (pinned != null && pinned[i]) {
						tmp[i] = 0.0f;
					} else {
						tmp[i] = 0.25f * shift[i - 1] + 0.50f * shift[i] + 0.25f * shift[i + 1];
					}
				}
				System.arraycopy(tmp, 0, shift, 0, n);
			}

			for (int i = 1; i < n - 1; i++) {
				float s = shift[i];
				if (Math.abs(s) < 0.15f) {
					continue;
				}
				float nx = x[i] + normX[i] * s;
				float nz = z[i] + normZ[i] * s;
				int ix = Math.round(nx);
				int iz = Math.round(nz);
				if (ix < minBoundX || ix > maxBoundX || iz < minBoundZ || iz > maxBoundZ) {
					continue;
				}
				int gCur = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
				int gNew = heightSampler.sampleHeightQuantized(ix, iz) - 1;
				if (gNew < gCur || gNew <= waterY[i] + 2.0f) {
					x[i] = nx;
					z[i] = nz;
				}
			}
		}
	}

	/**
	 * Globalnie optymalne dopasowanie osi rzeki do rzeczywistego 3D dna doliny (thalwegu) metodą programowania
	 * dynamicznego (Viterbi DP) w pasie poprzecznym o półszerokości {@code maxLateralOffset}.
	 */
	public static void snapPolylineToValleyCorridor(
			float[] x,
			float[] z,
			float[] waterY,
			boolean[] pinned,
			int n,
			float maxLateralOffset,
			int halfSteps,
			FastHeightSampler heightSampler
	) {
		if (n < 5 || halfSteps < 1 || maxLateralOffset < 2.0f) {
			return;
		}
		int states = (halfSteps << 1) + 1;
		int center = halfSteps;

		float[] normX = new float[n];
		float[] normZ = new float[n];
		for (int i = 0; i < n; i++) {
			int p0 = Math.max(0, i - 3);
			int p1 = Math.min(n - 1, i + 3);
			float tx = x[p1] - x[p0];
			float tz = z[p1] - z[p0];
			float len = (float) Math.hypot(tx, tz);
			if (len > 1.0e-4f) {
				normX[i] = -tz / len;
				normZ[i] = tx / len;
			} else {
				normX[i] = 0.0f;
				normZ[i] = 1.0f;
			}
		}
		float[] tmpX = new float[n];
		float[] tmpZ = new float[n];
		for (int pass = 0; pass < 2; pass++) {
			tmpX[0] = normX[0];
			tmpZ[0] = normZ[0];
			tmpX[n - 1] = normX[n - 1];
			tmpZ[n - 1] = normZ[n - 1];
			for (int i = 1; i < n - 1; i++) {
				float sx = 0.25f * normX[i - 1] + 0.50f * normX[i] + 0.25f * normX[i + 1];
				float sz = 0.25f * normZ[i - 1] + 0.50f * normZ[i] + 0.25f * normZ[i + 1];
				float len = (float) Math.hypot(sx, sz);
				if (len > 1.0e-4f) {
					tmpX[i] = sx / len;
					tmpZ[i] = sz / len;
				} else {
					tmpX[i] = normX[i];
					tmpZ[i] = normZ[i];
				}
			}
			System.arraycopy(tmpX, 0, normX, 0, n);
			System.arraycopy(tmpZ, 0, normZ, 0, n);
		}

		int[] distToPinNodes = new int[n];
		Arrays.fill(distToPinNodes, n);
		int lastPin = -n;
		for (int i = 0; i < n; i++) {
			boolean isPin = (i == 0 || i == n - 1) || (pinned != null && pinned[i])
					|| (i > 0 && Math.abs(waterY[i - 1] - waterY[i]) >= 3.5f)
					|| (i + 1 < n && Math.abs(waterY[i] - waterY[i + 1]) >= 3.5f);
			if (isPin) lastPin = i;
			distToPinNodes[i] = Math.min(distToPinNodes[i], i - lastPin);
		}
		int nextPin = n * 2;
		for (int i = n - 1; i >= 0; i--) {
			boolean isPin = (i == 0 || i == n - 1) || (pinned != null && pinned[i])
					|| (i > 0 && Math.abs(waterY[i - 1] - waterY[i]) >= 3.5f)
					|| (i + 1 < n && Math.abs(waterY[i] - waterY[i + 1]) >= 3.5f);
			if (isPin) nextPin = i;
			distToPinNodes[i] = Math.min(distToPinNodes[i], nextPin - i);
		}

		float[] localStep = new float[n];
		for (int i = 0; i < n; i++) {
			if (distToPinNodes[i] <= 0) {
				localStep[i] = 0.0f;
			} else {
				float taper = WorldgenMath.smootherstep(0.0f, 4.0f, (float) distToPinNodes[i]);
				localStep[i] = (maxLateralOffset / halfSteps) * taper;
			}
		}

		float[] prevDp = new float[states];
		float[] curDp = new float[states];
		byte[] back = new byte[n * states];
		Arrays.fill(prevDp, Float.POSITIVE_INFINITY);
		prevDp[center] = 0.0f;

		for (int i = 1; i < n; i++) {
			Arrays.fill(curDp, Float.POSITIVE_INFINITY);
			float stepCur = localStep[i];
			float stepPrev = localStep[i - 1];
			boolean curLocked = (stepCur < 0.25f);
			boolean prevLocked = (stepPrev < 0.25f);

			int kStart = curLocked ? center : 0;
			int kEnd = curLocked ? center : (states - 1);
			int row = i * states;

			for (int k = kStart; k <= kEnd; k++) {
				float offCur = (k - center) * stepCur;
				float cx = x[i] + normX[i] * offCur;
				float cz = z[i] + normZ[i] * offCur;
				int gY = heightSampler.sampleHeightQuantized(Math.round(cx), Math.round(cz)) - 1;
				float over = gY - waterY[i];
				float terrainCost;
				if (over > 0.0f) {
					terrainCost = over * 6.8f + over * over * 1.25f;
				} else {
					terrainCost = Math.max(-4.5f, over * 0.55f);
				}
				float centerCost = offCur * offCur * 0.007f;
				float nodeCost = terrainCost + centerCost;

				int pStart = prevLocked ? center : (curLocked ? 0 : Math.max(0, k - 2));
				int pEnd = prevLocked ? center : (curLocked ? (states - 1) : Math.min(states - 1, k + 2));
				float bestVal = Float.POSITIVE_INFINITY;
				int bestPrev = center;
				for (int p = pStart; p <= pEnd; p++) {
					float pv = prevDp[p];
					if (pv == Float.POSITIVE_INFINITY) continue;
					float offPrev = (p - center) * stepPrev;
					float dOff = offCur - offPrev;
					float transCost = dOff * dOff * 0.14f;
					float total = pv + transCost + nodeCost;
					if (total < bestVal) {
						bestVal = total;
						bestPrev = p;
					}
				}
				curDp[k] = bestVal;
				back[row + k] = (byte) bestPrev;
			}
			float[] swap = prevDp;
			prevDp = curDp;
			curDp = swap;
		}

		float[] chosenOff = new float[n];
		int curState = center;
		if (prevDp[center] == Float.POSITIVE_INFINITY) {
			float bestEnd = Float.POSITIVE_INFINITY;
			for (int k = 0; k < states; k++) {
				if (prevDp[k] < bestEnd) {
					bestEnd = prevDp[k];
					curState = k;
				}
			}
		}
		for (int i = n - 1; i >= 1; i--) {
			chosenOff[i] = (curState - center) * localStep[i];
			curState = back[i * states + curState] & 0xFF;
		}
		chosenOff[0] = 0.0f;

		float[] smoothOff = new float[n];
		for (int i = 1; i < n - 1; i++) {
			if (localStep[i] < 0.25f) {
				smoothOff[i] = 0.0f;
			} else {
				smoothOff[i] = 0.22f * chosenOff[i - 1] + 0.56f * chosenOff[i] + 0.22f * chosenOff[i + 1];
			}
		}
		for (int i = 1; i < n - 1; i++) {
			if (localStep[i] >= 0.25f) {
				x[i] += normX[i] * smoothOff[i];
				z[i] += normZ[i] * smoothOff[i];
			}
		}
	}
}
