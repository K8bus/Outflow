package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;

/**
 * Weryfikuje w 3D szczelność skalnego obrzeża niecki jeziora (ochrona przed jaskiniami szumowymi i nawisami).
 */
final class LakeRimValidator {
	private LakeRimValidator() {
	}

	/**
	 * Weryfikuje w 3D, że komórki obrzeża zamykające zalaną nieckę składają się z litej skały/terenu
	 * aż do głębokości przylegającej do nich wody — zapobiega powstawaniu jezior w nawisach wejść
	 * jaskiniowych oraz bocznym wyciekom przez otwarte jaskinie szumowe.
	 */
	static boolean hasSolid3DRim(
			int cellMinX,
			int cellMinZ,
			int gridW,
			int gridH,
			byte[] inBasin,
			short[] cornerHeights,
			int waterLevel,
			int cellShift,
			int basinCount,
			int minLargeHollowRimCells,
			FastHeightSampler heightSampler
	) {
		boolean isVanilla = cellShift < 3;
		int totalRimCells = 0;
		int hollowRimCells = 0;
		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			for (int gx = 0; gx < gridW; gx++) {
				int idx = row + gx;
				if (inBasin[idx] != 0) {
					continue;
				}
				// Wyznaczenie najniższej sąsiedniej komórki niecki (tylko 4-spójne obrzeże powstrzymuje napór wody)
				int lowestAdjBasinH = Integer.MAX_VALUE;
				if (gx > 0 && inBasin[idx - 1] != 0) {
					lowestAdjBasinH = Math.min(lowestAdjBasinH, cornerHeights[idx - 1]);
				}
				if (gx + 1 < gridW && inBasin[idx + 1] != 0) {
					lowestAdjBasinH = Math.min(lowestAdjBasinH, cornerHeights[idx + 1]);
				}
				if (gz > 0 && inBasin[idx - gridW] != 0) {
					lowestAdjBasinH = Math.min(lowestAdjBasinH, cornerHeights[idx - gridW]);
				}
				if (gz + 1 < gridH && inBasin[idx + gridW] != 0) {
					lowestAdjBasinH = Math.min(lowestAdjBasinH, cornerHeights[idx + gridW]);
				}
				if (lowestAdjBasinH == Integer.MAX_VALUE) {
					continue;
				}
				totalRimCells++;

				// Pionowe próbkowanie gęstości 3D w głąb ściany obrzeża co 3 bloki aż do checkBottomY (do 24 bloków w głąb na Vanilli, 10 na MEGA)
				int checkBottomY = Math.max(lowestAdjBasinH, waterLevel - (isVanilla ? 24 : 10));
				int qx = (cellMinX + gx) << cellShift;
				int qz = (cellMinZ + gz) << cellShift;
				boolean cellHollow = false;
				for (int y = waterLevel - 1; y >= checkBottomY; y -= 3) {
					if (!heightSampler.isSolid(qx, y, qz)) {
						cellHollow = true;
						break;
					}
				}
				if (!cellHollow && checkBottomY < waterLevel - 1 && !heightSampler.isSolid(qx, checkBottomY, qz)) {
					cellHollow = true;
				}
				if (cellHollow) {
					hollowRimCells++;
					if (isVanilla) {
						// Na Vanilli wyrwy jaskiniowe i kaniony w obrzeżu zawsze odrzucają nieckę
						if (lowestAdjBasinH < waterLevel - 6 || minLargeHollowRimCells == 0 || basinCount < 80) {
							return false;
						}
					} else if (basinCount < 80) {
						return false;
					}
				}
			}
		}
		// Duże niecki w profilu MEGA (>= 80 komórek) tolerują pojedyncze kieszenie jaskiniowe w obrzeżu; VANILLA wymaga pełnej szczelności
		if (hollowRimCells > 0) {
			int allowedHollow;
			if (isVanilla) {
				allowedHollow = minLargeHollowRimCells;
			} else {
				allowedHollow = basinCount >= 80
						? Math.max(minLargeHollowRimCells, totalRimCells / 12)
						: 0;
			}
			if (hollowRimCells > allowedHollow) {
				return false;
			}
		}

		if (!isVanilla) {
			return true;
		}

		// Weryfikacja wnętrza niecki (tylko VANILLA): odrzuca zbiorniki wiszące nad rozległymi jaskiniami szumowymi 3D (cheese caves) oraz kanionami z nawisami
		int stride = basinCount > 192 ? Math.max(1, basinCount / 96) : 1;
		int seen = 0;
		int sampledInterior = 0;
		int hollowBedCells = 0;
		int deepCavernCells = 0;
		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			for (int gx = 0; gx < gridW; gx++) {
				int idx = row + gx;
				if (inBasin[idx] == 0) {
					continue;
				}
				if ((seen++ % stride) != 0) {
					continue;
				}
				sampledInterior++;
				int ch = cornerHeights[idx];
				int qx = (cellMinX + gx) << cellShift;
				int qz = (cellMinZ + gz) << cellShift;
				boolean s3 = heightSampler.isSolid(qx, ch - 3, qz);
				boolean s6 = heightSampler.isSolid(qx, ch - 6, qz);
				boolean s10 = heightSampler.isSolid(qx, ch - 10, qz);
				if (!s3 || !s6) {
					hollowBedCells++;
				}
				boolean deepVoid = (!s3 && !s6) || (!s6 && !s10);
				if (!deepVoid && waterLevel - ch >= 12) {
					int checkOverhangY = ch + 4;
					if ((gx > 0 && cornerHeights[idx - 1] >= ch + 10 && !heightSampler.isSolid((cellMinX + gx - 1) << cellShift, checkOverhangY, qz))
							|| (gx + 1 < gridW && cornerHeights[idx + 1] >= ch + 10 && !heightSampler.isSolid((cellMinX + gx + 1) << cellShift, checkOverhangY, qz))
							|| (gz > 0 && cornerHeights[idx - gridW] >= ch + 10 && !heightSampler.isSolid(qx, checkOverhangY, (cellMinZ + gz - 1) << cellShift))
							|| (gz + 1 < gridH && cornerHeights[idx + gridW] >= ch + 10 && !heightSampler.isSolid(qx, checkOverhangY, (cellMinZ + gz + 1) << cellShift))) {
						deepVoid = true;
					}
				}
				if (deepVoid) {
					deepCavernCells++;
				}
			}
		}
		if (sampledInterior >= 6 && (deepCavernCells * 6 >= sampledInterior || hollowBedCells * 4 >= sampledInterior)) {
			return false;
		}
		return true;
	}
}
