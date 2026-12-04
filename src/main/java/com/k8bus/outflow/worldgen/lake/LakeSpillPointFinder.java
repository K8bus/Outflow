package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;

/**
 * Wyznacza dokładny topologiczny punkt przelewowy (siodło wododziałowe) na obrzeżu niecki jeziora,
 * łącząc kolejność przebicia z Priority-Flood ze skanem profilu doliny na zewnątrz.
 */
final class LakeSpillPointFinder {
	/** Wynik wyszukiwania punktu przelewowego na obrzeżu niecki. */
	record SpillPoint(boolean found, int spillX, int spillZ, int outDx, int outDz) {
		static final SpillPoint NONE = new SpillPoint(false, 0, 0, 0, 0);
	}

	private LakeSpillPointFinder() {
	}

	/**
	 * Szuka najniższego naturalnego siodła przelewowego opadającego w dolinę na obrzeżu niecki.
	 */
	static SpillPoint findSpillPoint(
			int cellMinX,
			int cellMinZ,
			int gridW,
			int gridH,
			int padMinLx,
			int padMinLz,
			int floodSide,
			int cellShift,
			int waterLevel,
			int basinCount,
			int poppedCount,
			int[] poppedIdx,
			byte[] inBasin,
			short[] cornerHeights,
			LakeHeightCache heightCache,
			FastHeightSampler heightSampler
	) {
		boolean hasSpillPoint = false;
		int spillX = 0;
		int spillZ = 0;
		int spillOutDx = 0;
		int spillOutDz = 0;

		int breachLimit = Math.min(poppedCount, basinCount + 24);
		int bestRimScore = Integer.MAX_VALUE;
		boolean foundFallback = false;
		int bestFallbackScore = Integer.MAX_VALUE;
		int fbSpillX = 0;
		int fbSpillZ = 0;
		int fbOutDx = 0;
		int fbOutDz = 0;

		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			for (int gx = 0; gx < gridW; gx++) {
				int idx = row + gx;
				if (inBasin[idx] != 0) {
					continue;
				}
				int rimH = cornerHeights[idx];
				int rimOver = (rimH - 1) - waterLevel;
				if (rimOver > 5) {
					continue;
				}
				int outDx = 0;
				int outDz = 0;
				if (gx > 0 && inBasin[idx - 1] != 0) {
					outDx += 1;
				}
				if (gx + 1 < gridW && inBasin[idx + 1] != 0) {
					outDx -= 1;
				}
				if (gz > 0 && inBasin[idx - gridW] != 0) {
					outDz += 1;
				}
				if (gz + 1 < gridH && inBasin[idx + gridW] != 0) {
					outDz -= 1;
				}
				if (outDx == 0 && outDz == 0) {
					continue;
				}
				int stepX = Integer.signum(outDx);
				int stepZ = Integer.signum(outDz);
				int rCx = cellMinX + gx;
				int rCz = cellMinZ + gz;
				int h1 = heightCache.getCellHeight(rCx + stepX, rCz + stepZ, heightSampler);
				int h2 = heightCache.getCellHeight(rCx + stepX * 2, rCz + stepZ * 2, heightSampler);
				int h4 = heightCache.getCellHeight(rCx + stepX * 4, rCz + stepZ * 4, heightSampler);
				int h2L = heightCache.getCellHeight(rCx + stepX * 2 - stepZ, rCz + stepZ * 2 + stepX, heightSampler);
				int h2R = heightCache.getCellHeight(rCx + stepX * 2 + stepZ, rCz + stepZ * 2 - stepX, heightSampler);
				int minFarH = Math.min(Math.min(h2, h4), Math.min(h2L, h2R));

				// Premia za zgodność z dokładną komórką przelewu topologicznego z Priority-Flood
				int localIdx = (padMinLz + gz) * floodSide + (padMinLx + gx);
				int topoBonus = 0;
				for (int bk = basinCount; bk < breachLimit; bk++) {
					if (poppedIdx[bk] == localIdx) {
						topoBonus = -24 + Math.min(20, (bk - basinCount) * 2);
						break;
					}
				}

				// Poziom 1: naturalne, niskie siodło przelewowe opadające w dolinę
				if (rimOver <= 3 && h1 <= rimH + 2 && (minFarH - 1) <= waterLevel + 1) {
					int score = rimH * 8 + h1 * 2 + minFarH * 3 + topoBonus;
					if (score < bestRimScore) {
						bestRimScore = score;
						hasSpillPoint = true;
						spillX = rCx << cellShift;
						spillZ = rCz << cellShift;
						spillOutDx = stepX;
						spillOutDz = stepZ;
					}
				} else if (rimOver <= 5 && (minFarH - 1) <= waterLevel + 3) {
					// Poziom 2 (zapasowy): najniższy punkt progu dla szerokich siodeł lub jezior ograniczonych maxCells
					int fbScore = rimH * 10 + h1 * 2 + minFarH * 3 + topoBonus;
					if (fbScore < bestFallbackScore) {
						bestFallbackScore = fbScore;
						foundFallback = true;
						fbSpillX = rCx << cellShift;
						fbSpillZ = rCz << cellShift;
						fbOutDx = stepX;
						fbOutDz = stepZ;
					}
				}
			}
		}

		if (!hasSpillPoint && foundFallback) {
			return new SpillPoint(true, fbSpillX, fbSpillZ, fbOutDx, fbOutDz);
		}
		if (!hasSpillPoint) {
			return SpillPoint.NONE;
		}
		return new SpillPoint(true, spillX, spillZ, spillOutDx, spillOutDz);
	}
}
