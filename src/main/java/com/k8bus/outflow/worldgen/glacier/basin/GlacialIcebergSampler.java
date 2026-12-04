package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Proceduralny sampler cielonych gór lodowych, podwodnych półek z niebieskiego lodu
 * oraz mniejszych dryfujących odłamów (growlerów / bergy-bitów) na jeziorze proglacjalnym.
 */
final class GlacialIcebergSampler {
	private GlacialIcebergSampler() {
	}

	/**
	 * Sampler cielonych gór lodowych na jeziorze proglacjalnym (siatka komórek 14×14):
	 * generuje asymetryczne, pochylone góry lodowe, podwodne półki z niebieskiego lodu wokół nich
	 * oraz ~25% „brudnych" gór lodowych z wtopionym materiałem morenowym.
	 */
	static void sampleCalvedIceberg(
			int wx,
			int wz,
			long lakeSeed,
			float distInFront,
			float wallHeight,
			int waterLevel,
			double interpH,
			BasinGlacierColumnSample out
	) {
		double cellScale = 14.0;
		int cx = Math.floorDiv(wx, (int) cellScale);
		int cz = Math.floorDiv(wz, (int) cellScale);

		float bestHeight = 0.0f;
		boolean bestShelf = false;
		boolean bestDirty = false;

		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int gx = cx + dx;
				int gz = cz + dz;
				long h = WorldgenMath.mix64(lakeSeed ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
				float spawnChance = distInFront < 28.0f ? 0.34f : 0.18f;
				float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
				if (roll > spawnChance) continue;

				double px = (gx + 0.18 + 0.64 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellScale;
				double pz = (gz + 0.18 + 0.64 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellScale;

				double angle = (h & 0xFFL) * (Math.PI * 2.0 / 256.0);
				double ca = Math.cos(angle);
				double sa = Math.sin(angle);
				double rx = (wx - px) * ca + (wz - pz) * sa;
				double rz = -(wx - px) * sa + (wz - pz) * ca;

				double radA = 2.8 + 3.6 * (((h >>> 16) & 0xFFL) / 255.0);
				double radB = radA * (0.52 + 0.38 * (((h >>> 32) & 0xFFL) / 255.0));
				double normDist = Math.hypot(rx / radA, rz / radB);

				if (normDist < 1.0) {
					double tilt = 0.72 + 0.38 * (rx / radA);
					float peak = Math.min(9.0f, 2.2f + wallHeight * 0.16f) * (float) Math.max(0.35, tilt);
					float bergH = peak * (float) Math.pow(1.0 - normDist, 0.70);
					if (bergH > bestHeight) {
						bestHeight = bergH;
						bestShelf = false;
						bestDirty = ((h >>> 56) & 3L) == 0L;
					}
				} else if (normDist < 1.48 && bestHeight <= 0.0f) {
					bestShelf = true;
				}
			}
		}

		if (bestHeight > 0.65f) {
			out.hasIce = true;
			out.isIceberg = true;
			out.isDirtyIceberg = bestDirty;
			out.iceTopY = waterLevel + Math.round(bestHeight);
			out.iceBottomY = Math.max((int) Math.floor(interpH) - 1, waterLevel - Math.max(2, Math.round(bestHeight * 0.7f)));
			out.wallIntensity = (byte) Math.min(80, Math.round(bestHeight * 10.0f));
		} else if (bestShelf) {
			out.isSubmergedShelf = true;
			out.iceTopY = waterLevel - 1;
			out.iceBottomY = Math.max((int) Math.floor(interpH) - 1, waterLevel - 3);
		}
	}

	/**
	 * Dwupoziomowy sampler mniejszych dryfujących odłamów lodu (growlerów i bergy-bitów) blisko czoła klifu:
	 * warstwa A (siatka 6×6) = większe postrzępione bryły z opcjonalną półką podwodną,
	 * warstwa B (siatka 3×3) = drobne kawałki lodu. Pole gęste przy klifie, wygasa po ~26 blokach.
	 */
	static void sampleFloatingGrowlers(
			int wx,
			int wz,
			long lakeSeed,
			float distInFront,
			double distFromRim,
			int waterLevel,
			double interpH,
			BasinGlacierColumnSample out
	) {
		double driftWave = 0.5
				+ 0.28 * Math.sin(wx * 0.065 + wz * 0.042 + ((lakeSeed >>> 12) & 255))
				+ 0.22 * Math.cos(wx * 0.048 - wz * 0.075 + ((lakeSeed >>> 20) & 255));
		// Gęste pole przy klifie, wygaszające się płynnie w zwykłe pole kier IceFloePhase za ~26 blokami
		float distMod = (float) (1.15 * (1.0 - WorldgenMath.smoothstep(14.0, 26.0, distInFront)));
		if (distMod <= 0.05f) {
			return;
		}

		float bestHeight = -1.0f;
		boolean bestDirty = false;
		boolean bestSubShelf = false;

		if (distFromRim >= 1.5) {
			int cellA = 6;
			int cx = Math.floorDiv(wx, cellA);
			int cz = Math.floorDiv(wz, cellA);
			float chanceA = (float) Math.min(0.85, (0.34 + driftWave * 0.34) * distMod);
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					int gx = cx + dx;
					int gz = cz + dz;
					long h = WorldgenMath.mix64(lakeSeed ^ 0x6A09E667F3BCC909L ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
					float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
					if (roll > chanceA) continue;

					double px = (gx + 0.16 + 0.68 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellA;
					double pz = (gz + 0.16 + 0.68 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellA;

					double angle = (h & 0xFFL) * (Math.PI * 2.0 / 256.0);
					double ca = Math.cos(angle);
					double sa = Math.sin(angle);
					double rx = (wx - px) * ca + (wz - pz) * sa;
					double rz = -(wx - px) * sa + (wz - pz) * ca;

					double radA = 1.25 + 1.45 * (((h >>> 16) & 0xFFL) / 255.0);
					double radB = radA * (0.45 + 0.45 * (((h >>> 32) & 0xFFL) / 255.0));
					double theta = Math.atan2(rz, rx);
					double crag = 1.0 + 0.18 * Math.sin(theta * 3.0 + (h & 15)) + 0.12 * Math.cos(theta * 2.0 - ((h >>> 4) & 15));
					double normDist = Math.hypot(rx / (radA * crag), rz / (radB * crag));

					if (normDist < 1.0) {
						double tilt = 0.72 + 0.42 * (rx / Math.max(0.8, radA));
						float peak = (0.55f + 1.55f * (((h >>> 56) & 0xFFL) / 255.0f)) * (float) Math.max(0.35, tilt);
						float hVal = peak * (float) Math.pow(1.0 - normDist, 0.55);
						if (hVal > bestHeight) {
							bestHeight = hVal;
							bestDirty = ((h >>> 52) & 7L) == 0L;
							bestSubShelf = false;
						}
					} else if (normDist < 1.32 && bestHeight < 0.0f && ((h >>> 48) & 3L) == 0L) {
						bestSubShelf = true;
					}
				}
			}
		}

		int cellB = 3;
		int bx = Math.floorDiv(wx, cellB);
		int bz = Math.floorDiv(wz, cellB);
		float chanceB = (float) Math.min(0.82, (0.28 + driftWave * 0.36) * distMod);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int gx = bx + dx;
				int gz = bz + dz;
				long h = WorldgenMath.mix64(lakeSeed ^ 0xBB67AE8584CAA73BL ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
				float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
				if (roll > chanceB) continue;

				double px = (gx + 0.15 + 0.70 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellB;
				double pz = (gz + 0.15 + 0.70 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellB;
				double radX = 0.62 + 0.65 * (((h >>> 16) & 0xFFL) / 255.0);
				double radZ = 0.58 + 0.60 * (((h >>> 32) & 0xFFL) / 255.0);
				double normDist = Math.hypot((wx - px) / radX, (wz - pz) / radZ);

				if (normDist < 1.0) {
					float peak = 0.25f + 0.95f * (((h >>> 56) & 0xFFL) / 255.0f);
					float hVal = peak * (float) Math.pow(1.0 - normDist, 0.45);
					if (hVal > bestHeight) {
						bestHeight = hVal;
						bestDirty = ((h >>> 50) & 7L) == 0L;
						bestSubShelf = false;
					}
				}
			}
		}

		if (bestHeight >= 0.18f) {
			out.hasIce = true;
			out.isGrowler = true;
			out.isDirtyIceberg = bestDirty;
			int fullBlocksAbove = (int) Math.floor(bestHeight);
			float frac = bestHeight - fullBlocksAbove;
			int layers = Math.round(frac * 6.0f);
			if (fullBlocksAbove == 0 && layers < 2 && !bestDirty) {
				layers = 2;
			}
			if (layers >= 7) {
				fullBlocksAbove++;
				layers = 0;
			}
			out.iceTopY = waterLevel + fullBlocksAbove;
			out.snowCapLayers = bestDirty && fullBlocksAbove >= 1 ? 0 : layers;
			int keelDepth = fullBlocksAbove >= 1 ? 2 : 1;
			out.iceBottomY = Math.max((int) Math.floor(interpH) - 1, waterLevel - keelDepth);
			out.wallIntensity = (byte) Math.min(40, Math.max(8, Math.round(bestHeight * 14.0f)));
		} else if (bestSubShelf && !out.isSubmergedShelf) {
			out.isSubmergedShelf = true;
			out.iceTopY = waterLevel - 1;
			out.iceBottomY = Math.max((int) Math.floor(interpH) - 1, waterLevel - 2);
		}
	}
}
