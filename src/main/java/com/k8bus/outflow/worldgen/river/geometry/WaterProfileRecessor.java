package com.k8bus.outflow.worldgen.river.geometry;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import java.util.Arrays;

/**
 * Wymusza zagłębienie profilu lustra wody poniżej brzegów oraz jego monotoniczność w dół biegu rzeki,
 * z zachowaniem oddolnego progu hydrologicznego chroniącego przed wycinaniem rowów poniżej niecek.
 */
public final class WaterProfileRecessor {
	private WaterProfileRecessor() {
	}

	public static void recessWaterProfileToBanks(
			float[] x,
			float[] z,
			float[] halfWidth,
			float[] waterY,
			int n,
			int startIdx,
			float minWaterY,
			FastHeightSampler heightSampler
	) {
		recessWaterProfileToBanks(x, z, halfWidth, waterY, n, startIdx, n - 1, minWaterY, heightSampler);
	}

	public static void recessWaterProfileToBanks(
			float[] x,
			float[] z,
			float[] halfWidth,
			float[] waterY,
			int n,
			int startIdx,
			int endIdx,
			float minWaterY,
			FastHeightSampler heightSampler
	) {
		if (n < 2) {
			return;
		}
		float[] supported = new float[n];
		int[] gCenterArr = new int[n];
		for (int i = 0; i < n; i++) {
			supported[i] = waterY[i];
			gCenterArr[i] = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
		}

		int from = Math.max(0, startIdx);
		int upto = Math.min(n - 1, Math.max(from - 1, endIdx));

		float[] minRequiredSill = new float[n];
		for (int i = n - 1; i >= 0; i--) {
			float passFloor;
			if (i > upto) {
				passFloor = Math.max(minWaterY, waterY[i]);
			} else if (gCenterArr[i] <= minWaterY + 1) {
				passFloor = minWaterY;
			} else {
				passFloor = Math.max(minWaterY, (float) (gCenterArr[i] - 3));
			}
			minRequiredSill[i] = (i == n - 1) ? passFloor : Math.max(minRequiredSill[i + 1], passFloor);
		}

		for (int i = from; i <= upto; i++) {
			int p0 = Math.max(0, i - 2);
			int p1 = Math.min(n - 1, i + 2);
			float tx = x[p1] - x[p0];
			float tz = z[p1] - z[p0];
			float len = (float) Math.hypot(tx, tz);
			float nx = len > 1.0e-4f ? -tz / len : 0.0f;
			float nz = len > 1.0e-4f ? tx / len : 1.0f;

			float hw = halfWidth[i];
			float probeIn = hw + 1.0f;
			float probeOut = hw + 2.5f;

			int gCenter = gCenterArr[i];
			if (gCenter <= minWaterY + 1) {
				supported[i] = minWaterY;
				continue;
			}

			if (gCenter < minRequiredSill[i]) {
				supported[i] = Math.max(minWaterY, Math.min(waterY[i], minRequiredSill[i] + 2.5f));
				continue;
			}

			int gL1 = heightSampler.sampleHeightQuantized(Math.round(x[i] + nx * probeIn), Math.round(z[i] + nz * probeIn)) - 1;
			int gL2 = heightSampler.sampleHeightQuantized(Math.round(x[i] + nx * probeOut), Math.round(z[i] + nz * probeOut)) - 1;
			int gR1 = heightSampler.sampleHeightQuantized(Math.round(x[i] - nx * probeIn), Math.round(z[i] - nz * probeIn)) - 1;
			int gR2 = heightSampler.sampleHeightQuantized(Math.round(x[i] - nx * probeOut), Math.round(z[i] - nz * probeOut)) - 1;

			int effL = gL2 > gL1 ? Math.min(gL1 + 2, gL2) : gL1;
			int effR = gR2 > gR1 ? Math.min(gR1 + 2, gR2) : gR1;
			int enclosingBank = Math.min(effL, effR);
			int safeTop = Math.max(gCenter - 2, Math.min(gCenter - 1, enclosingBank - 1));
			supported[i] = Math.max(minWaterY, Math.max(minRequiredSill[i], Math.min(waterY[i], (float) safeTop)));
		}

		for (int i = 0; i < n; i++) {
			float w = Math.max(minWaterY, supported[i]);
			if (i > 0 && w > waterY[i - 1]) {
				w = waterY[i - 1];
			}
			waterY[i] = w;
		}

		float[] smoothed = Arrays.copyOf(waterY, n);
		for (int i = Math.max(1, from); i < Math.min(n - 1, upto + 1); i++) {
			if (waterY[i - 1] - waterY[i + 1] <= 3.0f) {
				float avg = 0.25f * waterY[i - 1] + 0.50f * waterY[i] + 0.25f * waterY[i + 1];
				smoothed[i] = Math.max(minWaterY, Math.min(avg, Math.min(supported[i], smoothed[i - 1])));
			} else {
				smoothed[i] = Math.min(waterY[i], smoothed[i - 1]);
			}
		}
		if (n > 1) {
			smoothed[n - 1] = Math.min(smoothed[n - 1], smoothed[n - 2]);
		}
		System.arraycopy(smoothed, 0, waterY, 0, n);
	}
}
