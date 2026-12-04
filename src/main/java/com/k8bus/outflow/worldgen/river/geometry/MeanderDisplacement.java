package com.k8bus.outflow.worldgen.river.geometry;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;

/**
 * Nakłada gładkie meandry boczne na łamaną rzeki z ciągłą obwiednią bezpieczeństwa terenowego.
 */
public final class MeanderDisplacement {
	private MeanderDisplacement() {
	}

	public static int applySmoothMeanders(
			float[] x,
			float[] z,
			int[] valleyGroundY,
			float[] rawOffset,
			boolean[] pinned,
			int n,
			int maxSlopeRise,
			int minBoundX,
			int maxBoundX,
			int minBoundZ,
			int maxBoundZ,
			FastHeightSampler heightSampler
	) {
		if (n < 5) {
			return 0;
		}
		float[] normX = new float[n];
		float[] normZ = new float[n];
		float[] safeScale = new float[n];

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
				safeScale[i] = 0.0f;
				continue;
			}
			float off = rawOffset[i];
			if (Math.abs(off) < 0.75f) {
				safeScale[i] = 1.0f;
				continue;
			}
			int limitY = valleyGroundY[i] + maxSlopeRise;
			float bestFrac = 0.0f;
			float[] fracs = {0.35f, 0.70f, 1.0f};
			for (float frac : fracs) {
				float cx = x[i] + normX[i] * (off * frac);
				float cz = z[i] + normZ[i] * (off * frac);
				int ix = Math.round(cx);
				int iz = Math.round(cz);
				if (ix < minBoundX || ix > maxBoundX || iz < minBoundZ || iz > maxBoundZ) {
					break;
				}
				int gy = heightSampler.sampleHeightQuantized(ix, iz) - 1;
				if (gy <= limitY) {
					bestFrac = frac;
				} else {
					break;
				}
			}
			safeScale[i] = bestFrac;
		}
		safeScale[0] = 0.0f;
		safeScale[n - 1] = 0.0f;

		float[] tmp = new float[n];
		for (int pass = 0; pass < 4; pass++) {
			tmp[0] = 0.0f;
			tmp[n - 1] = 0.0f;
			for (int i = 1; i < n - 1; i++) {
				if (pinned != null && pinned[i]) {
					tmp[i] = 0.0f;
					continue;
				}
				float blurred = 0.25f * safeScale[i - 1] + 0.50f * safeScale[i] + 0.25f * safeScale[i + 1];
				tmp[i] = pass < 2 ? Math.min(safeScale[i], blurred) : blurred;
			}
			System.arraycopy(tmp, 0, safeScale, 0, n);
		}

		float[] finalOff = new float[n];
		for (int i = 0; i < n; i++) {
			finalOff[i] = rawOffset[i] * safeScale[i];
		}
		for (int pass = 0; pass < 2; pass++) {
			tmp[0] = 0.0f;
			tmp[n - 1] = 0.0f;
			for (int i = 1; i < n - 1; i++) {
				if (pinned != null && pinned[i]) {
					tmp[i] = 0.0f;
				} else {
					tmp[i] = 0.25f * finalOff[i - 1] + 0.50f * finalOff[i] + 0.25f * finalOff[i + 1];
				}
			}
			System.arraycopy(tmp, 0, finalOff, 0, n);
		}

		int meanderNodes = 0;
		for (int i = 1; i < n - 1; i++) {
			float off = finalOff[i];
			if (Math.abs(off) >= 0.1f) {
				x[i] += normX[i] * off;
				z[i] += normZ[i] * off;
				if (Math.abs(off) >= 3.0f) {
					meanderNodes++;
				}
			}
		}
		return meanderNodes;
	}
}
