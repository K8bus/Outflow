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

				// Pionowe próbkowanie gęstości 3D w głąb ściany obrzeża co 3 bloki aż do checkBottomY
				int checkBottomY = Math.max(lowestAdjBasinH, waterLevel - 10);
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
					if (basinCount < 80) {
						return false;
					}
				}
			}
		}
		// Duże niecki (>= 80 komórek) tolerują niewielki odsetek pojedynczych kieszeni jaskiniowych w obrzeżu
		if (hollowRimCells > 0) {
			int allowedHollow = basinCount >= 80
					? Math.max(minLargeHollowRimCells, totalRimCells / 12)
					: 0;
			if (hollowRimCells > allowedHollow) {
				return false;
			}
		}
		return true;
	}
}
