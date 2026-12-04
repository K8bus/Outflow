package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Proceduralny próbnik oderwanych gór lodowych (icebergs) oraz mniejszych brył lodu (growlers)
 * dryfujących w strefie proglacjalnej przed klifem cielenia lodowca SIA.
 */
final class SiaIcebergSampler {
	private SiaIcebergSampler() {
	}

	/**
	 * Próbkuje proceduralne, oderwane góry lodowe dryfujące w jeziorze przed klifem cielenia
	 * i w razie trafienia wpisuje ich wysokość nad taflą oraz podwodny kil do {@code out}.
	 */
	static void sampleCalvedIceberg(
			int wx,
			int wz,
			long seed,
			float distInFront,
			float wallHeight,
			int waterLevel,
			double bedInterp,
			SiaColumnSample out
	) {
		double cellScale = 15.0;
		int cx = Math.floorDiv(wx, (int) cellScale);
		int cz = Math.floorDiv(wz, (int) cellScale);
		float distAtten = (float) (1.0 - WorldgenMath.smoothstep(30.0, 68.0, distInFront));
		if (distAtten <= 0.02f) return;

		float bestHeight = 0.0f;
		double bestNormDist = 1.0;

		// Sprawdzenie sąsiedztwa 3x3 komórek siatki losowania gór lodowych
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int gx = cx + dx;
				int gz = cz + dz;
				long h = WorldgenMath.mix64(seed ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
				float spawnChance = (distInFront < 24.0f ? 0.28f : 0.14f) * distAtten;
				float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
				if (roll > spawnChance) continue;

				double px = (gx + 0.18 + 0.64 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellScale;
				double pz = (gz + 0.18 + 0.64 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellScale;

				double angle = (h & 0xFFL) * (Math.PI * 2.0 / 256.0);
				double ca = WorldgenMath.fastCos(angle);
				double sa = WorldgenMath.fastSin(angle);
				double rx = (wx - px) * ca + (wz - pz) * sa;
				double rz = -(wx - px) * sa + (wz - pz) * ca;

				double radA = 2.6 + 3.4 * (((h >>> 16) & 0xFFL) / 255.0);
				double radB = radA * (0.52 + 0.38 * (((h >>> 32) & 0xFFL) / 255.0));
				double normDist = WorldgenMath.fastHypot(rx / radA, rz / radB);

				if (normDist < 1.0) {
					double tilt = 0.72 + 0.38 * (rx / radA);
					float sizeFade = 0.65f + 0.35f * distAtten;
					float peak = Math.min(8.0f, (2.2f + wallHeight * 0.18f) * sizeFade) * (float) Math.max(0.35, tilt);
					float bergH = peak * (float) Math.pow(1.0 - normDist, 0.70);
					if (bergH > bestHeight) {
						bestHeight = bergH;
						bestNormDist = normDist;
					}
				}
			}
		}

		if (bestHeight > 0.70f) {
			out.hasIce = true;
			out.isIceberg = true;
			out.isDirtyIceberg = false;
			out.iceTopY = waterLevel + Math.round(bestHeight);
			// Naturalnie zwężający się podwodny kil z BLUE_ICE bezpośrednio pod górą lodową (bez płaskiego podwodnego „talerza”)
			double centerWeight = Math.max(0.22, 1.0 - bestNormDist * 0.78);
			int keelDepth = Math.max(1, (int) Math.round(centerWeight * (1.8 + bestHeight * 0.85)));
			out.iceBottomY = Math.max((int) Math.floor(bedInterp) + 1, waterLevel - keelDepth);
			out.wallIntensity = (byte) Math.min(80, Math.round(bestHeight * 10.0f));
		}
	}

	/**
	 * Próbkuje drobne pływające bryły lodu (tzw. growlery / krę) unoszące się bliżej ściany cielenia
	 * i wypełnia wynikową próbkę kolumny wraz z ewentualną cienką czapą śniegu.
	 */
	static void sampleFloatingGrowlers(
			int wx,
			int wz,
			long seed,
			float distInFront,
			int waterLevel,
			double bedInterp,
			SiaColumnSample out
	) {
		double driftWave = 0.5
				+ 0.28 * WorldgenMath.fastSin(wx * 0.065 + wz * 0.042 + ((seed >>> 12) & 255))
				+ 0.22 * WorldgenMath.fastCos(wx * 0.048 - wz * 0.075 + ((seed >>> 20) & 255));
		float distMod = (float) (1.10 * (1.0 - WorldgenMath.smoothstep(12.0, 30.0, distInFront)));
		if (distMod <= 0.05f) return;

		float bestHeight = -1.0f;

		// Rzutowanie eliptycznych brył w gęstszej siatce 7x7 bloków modulowanej falą dryfu
		int cellA = 7;
		int cx = Math.floorDiv(wx, cellA);
		int cz = Math.floorDiv(wz, cellA);
		float chanceA = (float) Math.min(0.75, (0.26 + driftWave * 0.28) * distMod);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int gx = cx + dx;
				int gz = cz + dz;
				long h = WorldgenMath.mix64(seed ^ 0x6A09E667F3BCC909L ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
				float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
				if (roll > chanceA) continue;

				double px = (gx + 0.16 + 0.68 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellA;
				double pz = (gz + 0.16 + 0.68 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellA;
				double angle = (h & 0xFFL) * (Math.PI * 2.0 / 256.0);
				double ca = WorldgenMath.fastCos(angle);
				double sa = WorldgenMath.fastSin(angle);
				double rx = (wx - px) * ca + (wz - pz) * sa;
				double rz = -(wx - px) * sa + (wz - pz) * ca;

				double radA = 1.45 + 1.55 * (((h >>> 16) & 0xFFL) / 255.0);
				double radB = radA * (0.50 + 0.42 * (((h >>> 32) & 0xFFL) / 255.0));
				double normDist = WorldgenMath.fastHypot(rx / radA, rz / radB);

				if (normDist < 1.0) {
					float peak = 0.55f + 1.45f * (((h >>> 56) & 0xFFL) / 255.0f);
					float hVal = peak * (float) Math.pow(1.0 - normDist, 0.55);
					if (hVal > bestHeight) {
						bestHeight = hVal;
					}
				}
			}
		}

		if (bestHeight >= 0.30f) {
			out.hasIce = true;
			out.isGrowler = true;
			out.isDirtyIceberg = false;
			int fullAbove = (int) Math.floor(bestHeight);
			int layers = Math.round((bestHeight - fullAbove) * 6.0f);
			if (fullAbove == 0 && layers < 2) layers = 2;
			if (layers >= 7) {
				fullAbove++;
				layers = 0;
			}
			out.iceTopY = waterLevel + fullAbove;
			out.snowCapLayers = layers;
			out.iceBottomY = Math.max((int) Math.floor(bedInterp) + 1, waterLevel - (fullAbove >= 1 ? 2 : 1));
			out.wallIntensity = (byte) Math.min(40, Math.max(8, Math.round(bestHeight * 14.0f)));
		}
	}
}
