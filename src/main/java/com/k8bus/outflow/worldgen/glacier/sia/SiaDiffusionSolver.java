package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Rdzeń numeryczny solvera SIA: izotropowa 8-sąsiedzka dyfuzja lepka z warunkiem stabilności CFL,
 * mostkowanie wąskich przerw na zbiegach dolin oraz filtracja słabych płatów śnieżnych.
 */
final class SiaDiffusionSolver {
	private SiaDiffusionSolver() {
	}

	/**
	 * Uruchamia pętlę zachowującej masę dyfuzji SIA z podkrokami, mostkowaniem konfluencji,
	 * relaksacją końcową oraz odrzuceniem drobnych łat śniegu.
	 */
	static float[] solveDiffusion(
			float[] bed,
			float[] hydBed,
			short[] lakeW,
			byte[] biomeFlags,
			float[] effTempArr,
			float[] trueRidgeArr,
			float[] massBalance,
			float[] nextIce,
			float[] surf,
			int gridW,
			int gridH,
			float baseEla,
			float maxThickness,
			boolean isLitho
	) {
		int area = gridW * gridH;
		float[] ice = new float[area];
		int[] rowMinX = new int[gridH];
		int[] rowMaxX = new int[gridH];
		int years = isLitho ? SiaGlacierConfig.LITHOSPHERE_YEARS : SiaGlacierConfig.VANILLA_YEARS;
		int activeSteps = years * SiaGlacierConfig.SIA_SUBSTEPS;
		int totalIterations = activeSteps + SiaGlacierConfig.RELAXATION_ITERATIONS;

		for (int iter = 0; iter < totalIterations; iter++) {
			if (iter == activeSteps) {
				bridgeConfluenceGaps(ice, nextIce, hydBed, biomeFlags, effTempArr, trueRidgeArr, gridW, gridH);
			}

			boolean applyMassBalance = (iter < activeSteps) && (iter % SiaGlacierConfig.SIA_SUBSTEPS == 0);
			for (int gz = 0; gz < gridH; gz++) {
				int row = gz * gridW;
				int rMin = gridW;
				int rMax = -1;
				for (int gx = 0; gx < gridW; gx++) {
					int i = row + gx;
					float h = ice[i];
					if (applyMassBalance) {
						float mb = massBalance[i];
						if (mb < 0.0f && h > 0.5f && (biomeFlags[i] & (4 | 16)) == 0 && effTempArr[i] <= 0.38f) {
							float albedoKeep = 1.0f - WorldgenMath.clamp(h * 0.045f, 0.0f, 0.50f);
							mb *= albedoKeep;
						}
						h += mb;
					}
					if (h < 0.0f) {
						h = 0.0f;
					} else if (h > maxThickness) {
						h = maxThickness;
					}
					ice[i] = h;
					nextIce[i] = h;
					surf[i] = hydBed[i] + h;
					if (h > 0.01f) {
						if (gx < rMin) rMin = gx;
						rMax = gx;
					}
				}
				rowMinX[gz] = Math.max(1, rMin);
				rowMaxX[gz] = Math.min(gridW - 2, rMax);
			}

			for (int gz = 1; gz < gridH - 1; gz++) {
				int x0 = rowMinX[gz];
				int x1 = rowMaxX[gz];
				if (x0 > x1) continue;
				int row = gz * gridW;
				for (int gx = x0; gx <= x1; gx++) {
					int idx = row + gx;
					float h = ice[idx];
					if (h <= 0.01f) continue;

					float s = surf[idx];

					int idxN = idx - gridW;
					int idxS = idx + gridW;
					int idxW = idx - 1;
					int idxE = idx + 1;
					int idxNW = idxN - 1;
					int idxNE = idxN + 1;
					int idxSW = idxS - 1;
					int idxSE = idxS + 1;

					float dN = s - surf[idxN];
					if (dN < 0.0f) dN = 0.0f;
					float dS = s - surf[idxS];
					if (dS < 0.0f) dS = 0.0f;
					float dW = s - surf[idxW];
					if (dW < 0.0f) dW = 0.0f;
					float dE = s - surf[idxE];
					if (dE < 0.0f) dE = 0.0f;

					float dNW = s - surf[idxNW];
					dNW = dNW > 0.0f ? dNW * SiaGlacierConfig.DIAG_WEIGHT : 0.0f;
					float dNE = s - surf[idxNE];
					dNE = dNE > 0.0f ? dNE * SiaGlacierConfig.DIAG_WEIGHT : 0.0f;
					float dSW = s - surf[idxSW];
					dSW = dSW > 0.0f ? dSW * SiaGlacierConfig.DIAG_WEIGHT : 0.0f;
					float dSE = s - surf[idxSE];
					dSE = dSE > 0.0f ? dSE * SiaGlacierConfig.DIAG_WEIGHT : 0.0f;

					float sumSlope = dN + dS + dW + dE + dNW + dNE + dSW + dSE;
					if (sumSlope <= 1.0e-5f) continue;

					float coeff = SiaGlacierConfig.SIA_VISCOSITY_K * h * h;
					float totalOut = coeff * sumSlope;
					float limit = SiaGlacierConfig.CFL_MAX_OUT_FRAC * h;
					if (totalOut > limit) {
						coeff = limit / sumSlope;
						totalOut = limit;
					}

					nextIce[idx] -= totalOut;
					nextIce[idxN] += coeff * dN;
					nextIce[idxS] += coeff * dS;
					nextIce[idxW] += coeff * dW;
					nextIce[idxE] += coeff * dE;
					nextIce[idxNW] += coeff * dNW;
					nextIce[idxNE] += coeff * dNE;
					nextIce[idxSW] += coeff * dSW;
					nextIce[idxSE] += coeff * dSE;
				}
			}

			for (int gx = 0; gx < gridW; gx++) {
				nextIce[gx] = 0.0f;
				nextIce[(gridH - 1) * gridW + gx] = 0.0f;
			}
			for (int gz = 0; gz < gridH; gz++) {
				nextIce[gz * gridW] = 0.0f;
				nextIce[gz * gridW + (gridW - 1)] = 0.0f;
			}

			float[] tmp = ice;
			ice = nextIce;
			nextIce = tmp;
		}

		for (int i = 0; i < area; i++) {
			if (ice[i] < SiaGlacierConfig.MIN_CELL_ICE) {
				ice[i] = 0.0f;
			} else if (ice[i] > maxThickness) {
				ice[i] = maxThickness;
			}
		}
		pruneWeakGlaciers(ice, bed, hydBed, lakeW, gridW, gridH, baseEla, isLitho);
		return ice;
	}

	/**
	 * Mostkuje wąskie 1–2-komórkowe (8–16-blokowe) przerwy na zbiegu dolin, gdzie dwa lub więcej ramion lodowca
	 * spotykają się nad przełęczą lub dnem doliny bez wysokiego grzbietu skalnego (nunataka) pomiędzy nimi.
	 */
	private static void bridgeConfluenceGaps(
			float[] ice,
			float[] scratch,
			float[] bed,
			byte[] biomeFlags,
			float[] effTemp,
			float[] trueRidge,
			int w,
			int h
	) {
		final int[] axX = {1, 0, 1, 1};
		final int[] axZ = {0, 1, 1, -1};
		int area = w * h;
		for (int pass = 0; pass < SiaGlacierConfig.CONFLUENCE_BRIDGE_PASSES; pass++) {
			System.arraycopy(ice, 0, scratch, 0, area);
			for (int gz = 2; gz < h - 2; gz++) {
				int row = gz * w;
				for (int gx = 2; gx < w - 2; gx++) {
					int idx = row + gx;
					if (ice[idx] >= 5.0f) continue;
					if ((biomeFlags[idx] & (4 | 16)) != 0 || effTemp[idx] > 0.36f || trueRidge[idx] >= 2.0f) {
						continue;
					}
					float b = bed[idx];
					float bestBridgeH = ice[idx];

					for (int a = 0; a < 4; a++) {
						int dx = axX[a];
						int dz = axZ[a];
						int p1 = idx + dz * w + dx;
						int m1 = idx - dz * w - dx;
						int p2 = idx + (dz << 1) * w + (dx << 1);
						int m2 = idx - (dz << 1) * w - (dx << 1);

						float hPos = ice[p1] >= 2.4f ? ice[p1] : (ice[p2] >= 3.2f && bed[p1] <= bed[p2] + ice[p2] ? ice[p2] * 0.88f : 0.0f);
						float sPos = ice[p1] >= 2.4f ? (bed[p1] + ice[p1]) : (bed[p2] + ice[p2]);
						float hNeg = ice[m1] >= 2.4f ? ice[m1] : (ice[m2] >= 3.2f && bed[m1] <= bed[m2] + ice[m2] ? ice[m2] * 0.88f : 0.0f);
						float sNeg = ice[m1] >= 2.4f ? (bed[m1] + ice[m1]) : (bed[m2] + ice[m2]);

						if (hPos > 0.0f && hNeg > 0.0f && sPos > b + 1.8f && sNeg > b + 1.8f) {
							float targetS = 0.5f * (sPos + sNeg);
							float candH = Math.min(9.5f, (targetS - b) * 0.76f);
							if (candH > bestBridgeH) {
								bestBridgeH = candH;
							}
						}
					}
					scratch[idx] = bestBridgeH;
				}
			}
			System.arraycopy(scratch, 0, ice, 0, area);
		}
	}

	/**
	 * Odfiltrowuje drobne płaty śnieżne i płytkie odizolowane niecki, pozostawiając wyłącznie okazałe
	 * lodowce alpejskie faktycznie biorące początek wysoko w górach i spływające do dolin lub jezior.
	 * Komponenty stykające się z zewnętrzną krawędzią halo są zawsze zachowywane dla ciągłości makroregionów.
	 */
	private static void pruneWeakGlaciers(
			float[] ice,
			float[] bed,
			float[] hydBed,
			short[] lakeW,
			int w,
			int h,
			float baseEla,
			boolean isLitho
	) {
		int minCells = isLitho ? SiaGlacierConfig.MIN_GLACIER_CELLS_LITHO : SiaGlacierConfig.MIN_GLACIER_CELLS_VANILLA;
		float minSpan = isLitho ? SiaGlacierConfig.MIN_GLACIER_SPAN_LITHO : SiaGlacierConfig.MIN_GLACIER_SPAN_VANILLA;
		float minPeakIce = isLitho ? SiaGlacierConfig.MIN_GLACIER_PEAK_ICE_LITHO : SiaGlacierConfig.MIN_GLACIER_PEAK_ICE_VANILLA;
		float minVolume = isLitho ? SiaGlacierConfig.MIN_GLACIER_VOLUME_LITHO : SiaGlacierConfig.MIN_GLACIER_VOLUME_VANILLA;
		float minRelief = isLitho ? SiaGlacierConfig.MIN_GLACIER_RELIEF_LITHO : SiaGlacierConfig.MIN_GLACIER_RELIEF_VANILLA;
		float minBedDrop = isLitho ? SiaGlacierConfig.MIN_GLACIER_BED_DROP_LITHO : SiaGlacierConfig.MIN_GLACIER_BED_DROP_VANILLA;
		int minSourceCells = isLitho ? SiaGlacierConfig.MIN_SOURCE_CELLS_LITHO : SiaGlacierConfig.MIN_SOURCE_CELLS_VANILLA;
		float sourceElevThresh = baseEla - 6.0f;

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
			boolean touchesLake = false;
			int minX = w, maxX = -1, minZ = h, maxZ = -1;
			float maxIce = 0.0f;
			float volSum = 0.0f;
			float minBed = Float.POSITIVE_INFINITY;
			float maxBed = Float.NEGATIVE_INFINITY;
			float maxSurf = Float.NEGATIVE_INFINITY;
			int highSourceCells = 0;

			while (head < tail) {
				int cur = queue[head++];
				int cx = cur % w;
				int cz = cur / w;
				if (cx <= 1 || cx >= w - 2 || cz <= 1 || cz >= h - 2) {
					touchesHaloBorder = true;
				}
				if (cx < minX) minX = cx;
				if (cx > maxX) maxX = cx;
				if (cz < minZ) minZ = cz;
				if (cz > maxZ) maxZ = cz;

				float hi = ice[cur];
				float bi = bed[cur];
				float hbi = hydBed[cur];
				if (hi > maxIce) maxIce = hi;
				volSum += hi;
				if (bi < minBed) minBed = bi;
				if (bi > maxBed) maxBed = bi;
				if (hbi + hi > maxSurf) maxSurf = hbi + hi;
				if (bi >= sourceElevThresh) highSourceCells++;
				if (lakeW[cur] != SiaGlacierConfig.UNSET_LAKE) touchesLake = true;

				for (int d = 0; d < 4; d++) {
					int nx = cx + SiaGlacierConfig.DX4[d];
					int nz = cz + SiaGlacierConfig.DZ4[d];
					if (nx < 0 || nx >= w || nz < 0 || nz >= h) continue;
					int nIdx = nz * w + nx;
					if (lakeW[nIdx] != SiaGlacierConfig.UNSET_LAKE) touchesLake = true;
					if (!visited[nIdx] && ice[nIdx] > 0.0f) {
						visited[nIdx] = true;
						queue[tail++] = nIdx;
					}
				}
			}

			if (touchesHaloBorder) {
				continue;
			}
			float majorSpan = WorldgenMath.fastHypot(maxX - minX + 1, maxZ - minZ + 1) * SiaGlacierConfig.CELL_SIZE;
			float surfRelief = maxSurf - minBed;
			float bedDrop = maxBed - minBed;
			boolean realGlacier = tail >= minCells
					&& majorSpan >= minSpan
					&& maxIce >= minPeakIce
					&& volSum >= minVolume
					&& highSourceCells >= minSourceCells
					&& surfRelief >= minRelief
					&& (bedDrop >= minBedDrop || (touchesLake && maxIce >= minPeakIce + 1.5f));
			if (!realGlacier) {
				for (int k = 0; k < tail; k++) {
					ice[queue[k]] = 0.0f;
				}
			}
		}
	}
}
