package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;

/**
 * Wygładzanie górnej powierzchni rozwiązanego lodowca SIA ({@code S = hydBed + ice})
 * przy użyciu 8 izotropowych 9-punktowych przebiegów Laplasjanu z zachowaniem wolnej burty klifów cielenia.
 */
final class SiaSurfaceSmoother {
	private SiaSurfaceSmoother() {
	}

	/**
	 * Wygładza rozwiązaną przez SIA górną powierzchnię lodowca {@code S = hydBed + ice},
	 * zasypując drobne wewnętrzne zagłębienia i płynnie przechodząc nad nierównym podłożem.
	 */
	static void smoothGlacierSurface(
			float[] ice,
			float[] bed,
			float[] hydBed,
			short[] lakeW,
			float[] surf,
			float[] nextSurf,
			int w,
			int h,
			float scale,
			float maxThickness
	) {
		int area = w * h;
		float effScale = Math.max(0.5f, scale);

		for (int pass = 0; pass < 2; pass++) {
			System.arraycopy(ice, 0, nextSurf, 0, area);
			for (int gz = 1; gz < h - 1; gz++) {
				int row = gz * w;
				for (int gx = 1; gx < w - 1; gx++) {
					int idx = row + gx;
					if (ice[idx] > 0.0f || lakeW[idx] != SiaGlacierConfig.UNSET_LAKE) continue;
					int iceNbrs = 0;
					float sSum = 0.0f;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + SiaGlacierConfig.DZ8[d] * w + SiaGlacierConfig.DX8[d];
						if (ice[nIdx] > 0.0f) {
							iceNbrs++;
							sSum += hydBed[nIdx] + ice[nIdx];
						}
					}
					if (iceNbrs >= 5) {
						float avgS = sSum / iceNbrs;
						if (avgS > hydBed[idx] + 0.8f) {
							nextSurf[idx] = Math.min(maxThickness, avgS - hydBed[idx]);
						}
					}
				}
			}
			System.arraycopy(nextSurf, 0, ice, 0, area);
		}

		short[] cliffLakeRef = new short[area];
		Arrays.fill(cliffLakeRef, SiaGlacierConfig.UNSET_LAKE);
		for (int gz = 1; gz < h - 1; gz++) {
			int row = gz * w;
			for (int gx = 1; gx < w - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f) continue;
				for (int d = 0; d < 8; d++) {
					int nIdx = idx + SiaGlacierConfig.DZ8[d] * w + SiaGlacierConfig.DX8[d];
					short nlw = lakeW[nIdx];
					if (nlw != SiaGlacierConfig.UNSET_LAKE && ice[nIdx] <= 0.0f && bed[nIdx] < nlw - 0.4f) {
						if (cliffLakeRef[idx] == SiaGlacierConfig.UNSET_LAKE || nlw > cliffLakeRef[idx]) {
							cliffLakeRef[idx] = nlw;
						}
					}
				}
			}
		}

		for (int i = 0; i < area; i++) {
			surf[i] = hydBed[i] + ice[i];
		}

		for (int pass = 0; pass < 8; pass++) {
			System.arraycopy(surf, 0, nextSurf, 0, area);
			for (int gz = 1; gz < h - 1; gz++) {
				int row = gz * w;
				for (int gx = 1; gx < w - 1; gx++) {
					int idx = row + gx;
					if (ice[idx] <= 0.0f) continue;
					float curS = surf[idx];
					float sum = curS * 2.0f;
					float wSum = 2.0f;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + SiaGlacierConfig.DZ8[d] * w + SiaGlacierConfig.DX8[d];
						float baseW = d < 4 ? 1.0f : 0.5f;
						if (ice[nIdx] > 0.0f) {
							sum += surf[nIdx] * baseW;
							wSum += baseW;
						} else if (lakeW[nIdx] == SiaGlacierConfig.UNSET_LAKE && bed[nIdx] < curS) {
							float edgeW = baseW * 0.28f;
							sum += bed[nIdx] * edgeW;
							wSum += edgeW;
						}
					}
					float smoothed = sum / wSum;
					short clw = cliffLakeRef[idx];
					if (clw != SiaGlacierConfig.UNSET_LAKE) {
						smoothed = Math.max(smoothed, clw + 11.5f * effScale);
					}
					nextSurf[idx] = smoothed;
				}
			}
			System.arraycopy(nextSurf, 0, surf, 0, area);
		}

		for (int i = 0; i < area; i++) {
			if (ice[i] <= 0.0f) continue;
			float newH = surf[i] - hydBed[i];
			if (cliffLakeRef[i] != SiaGlacierConfig.UNSET_LAKE) {
				ice[i] = WorldgenMath.clamp(newH, 4.0f * effScale, maxThickness);
			} else if (newH < 0.35f) {
				ice[i] = 0.0f;
			} else {
				ice[i] = Math.min(maxThickness, newH);
			}
		}
	}
}
