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
		double cellScale = 16.0;
		int cx = Math.floorDiv(wx, (int) cellScale);
		int cz = Math.floorDiv(wz, (int) cellScale);
		float distAtten = (float) (1.0 - WorldgenMath.smoothstep(24.0, 54.0, distInFront));
		if (distAtten <= 0.02f) return;

		float bestHeight = 0.0f;
		double bestNormDist = 1.0;

		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int gx = cx + dx;
				int gz = cz + dz;
				long h = WorldgenMath.mix64(seed ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
				float spawnChance = (distInFront < 22.0f ? 0.20f : 0.10f) * distAtten;
				float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
				if (roll > spawnChance) continue;

				double px = (gx + 0.18 + 0.64 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellScale;
				double pz = (gz + 0.18 + 0.64 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellScale;

				double angle = (h & 0xFFL) * (Math.PI * 2.0 / 256.0);
				double ca = WorldgenMath.fastCos(angle);
				double sa = WorldgenMath.fastSin(angle);
				double rx = (wx - px) * ca + (wz - pz) * sa;
				double rz = -(wx - px) * sa + (wz - pz) * ca;

				double radA = 2.8 + 3.2 * (((h >>> 16) & 0xFFL) / 255.0);
				double radB = radA * (0.50 + 0.34 * (((h >>> 32) & 0xFFL) / 255.0));

				// Nieregularny, wielopłatowy kontur zamiast gładkiej elipsy (koniec z koncentrycznymi kopcami)
				double theta = Math.atan2(rz, rx);
				double phase1 = ((h >>> 4) & 255L) * (Math.PI * 2.0 / 256.0);
				double phase2 = ((h >>> 12) & 255L) * (Math.PI * 2.0 / 256.0);
				double shapeFactor = 1.0 + 0.20 * Math.cos(2.0 * theta + phase1) + 0.14 * Math.sin(3.0 * theta + phase2);
				double rawDist = WorldgenMath.fastHypot(rx / radA, rz / radB);
				double normDist = rawDist / Math.max(0.68, shapeFactor);

				if (normDist < 1.0) {
					// Kanciasto ścięty, przechylony blok cielenia ze stromą krawędzią i płaskim/pochylonym grzbietem
					double cliffRamp = WorldgenMath.smoothstep(1.0, 0.28, normDist);
					double ridgeTilt = 0.45 + 0.70 * Math.max(0.0, 0.60 + rx / radA) - 0.18 * Math.abs(rz / radB);
					float sizeFade = 0.65f + 0.35f * distAtten;
					float peak = Math.min(6.0f, (1.8f + wallHeight * 0.16f) * sizeFade);
					float bergH = peak * (float) (cliffRamp * Math.max(0.32, ridgeTilt));
					if (bergH > bestHeight) {
						bestHeight = bergH;
						bestNormDist = normDist;
					}
				}
			}
		}

		if (bestHeight > 0.72f) {
			out.hasIce = true;
			out.isIceberg = true;
			out.isDirtyIceberg = false;
			out.iceTopY = waterLevel + Math.round(bestHeight);
			double centerWeight = Math.max(0.22, 1.0 - bestNormDist * 0.78);
			int keelDepth = Math.max(1, (int) Math.round(centerWeight * (1.8 + bestHeight * 0.80)));
			out.iceBottomY = Math.max((int) Math.floor(bedInterp) + 1, waterLevel - keelDepth);
			out.wallIntensity = (byte) Math.min(80, Math.round(bestHeight * 10.0f));
		}
	}

	/**
	 * Próbkuje spójne, wieloblokowe pływające bryły lodu (tzw. growlery) unoszące się w strefie przyklifowej,
	 * o nieregularnym, pochylonym kształcie i bez śnieżnych „czapek” tworzących paski 1×1.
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
		float distFadeIn = (float) WorldgenMath.smoothstep(4.2, 6.8, distInFront);
		float distMod = (float) (1.00 * distFadeIn * (1.0 - WorldgenMath.smoothstep(11.0, 22.0, distInFront)));
		if (distMod <= 0.05f) return;

		float bestHeight = -1.0f;

		int cellA = 9;
		int cx = Math.floorDiv(wx, cellA);
		int cz = Math.floorDiv(wz, cellA);
		float chanceA = (float) Math.min(0.55, (0.18 + driftWave * 0.22) * distMod);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int gx = cx + dx;
				int gz = cz + dz;
				long h = WorldgenMath.mix64(seed ^ 0x6A09E667F3BCC909L ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
				float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
				if (roll > chanceA) continue;

				double px = (gx + 0.18 + 0.64 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellA;
				double pz = (gz + 0.18 + 0.64 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellA;
				double angle = (h & 0xFFL) * (Math.PI * 2.0 / 256.0);
				double ca = WorldgenMath.fastCos(angle);
				double sa = WorldgenMath.fastSin(angle);
				double rx = (wx - px) * ca + (wz - pz) * sa;
				double rz = -(wx - px) * sa + (wz - pz) * ca;

				double radA = 2.15 + 1.80 * (((h >>> 16) & 0xFFL) / 255.0);
				double radB = radA * (0.64 + 0.30 * (((h >>> 32) & 0xFFL) / 255.0));

				double theta = Math.atan2(rz, rx);
				double phase1 = ((h >>> 4) & 255L) * (Math.PI * 2.0 / 256.0);
				double shapeFactor = 1.0 + 0.22 * Math.cos(2.0 * theta + phase1) + 0.14 * Math.sin(3.0 * theta - phase1);
				double normDist = WorldgenMath.fastHypot(rx / radA, rz / radB) / Math.max(0.70, shapeFactor);

				if (normDist < 1.0) {
					double steepSide = WorldgenMath.smoothstep(1.0, 0.22, normDist);
					double asymTilt = 0.60 + 0.48 * (rx / radA);
					float peak = 0.70f + 1.15f * (((h >>> 56) & 0xFFL) / 255.0f);
					float hVal = peak * (float) (steepSide * Math.max(0.45, asymTilt));
					if (hVal > bestHeight) {
						bestHeight = hVal;
					}
				}
			}
		}

		if (bestHeight >= 0.42f) {
			out.hasIce = true;
			out.isGrowler = true;
			out.isDirtyIceberg = false;
			int fullAbove = (int) Math.floor(bestHeight);
			out.iceTopY = waterLevel + fullAbove;
			out.snowCapLayers = 0;
			out.iceBottomY = Math.max((int) Math.floor(bedInterp) + 1, waterLevel - (fullAbove >= 1 ? 2 : 1));
			out.wallIntensity = (byte) Math.min(40, Math.max(8, Math.round(bestHeight * 14.0f)));
		}
	}
}
