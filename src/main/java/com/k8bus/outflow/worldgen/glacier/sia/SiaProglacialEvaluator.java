package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.feature.icefloe.FloePlateSample;
import com.k8bus.outflow.worldgen.feature.icefloe.IceFloeVoronoiSampler;
import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Ewaluator kolumny wody w strefie proglacjalnej przed klifem cielenia:
 * wyznacza kaszę lodową u stóp ściany, góry lodowe, growlery oraz zarodki wielokątnych kier.
 */
final class SiaProglacialEvaluator {
	private SiaProglacialEvaluator() {
	}

	/**
	 * Wyznacza detale kolumny wody w strefie proglacjalnej przed klifem cielenia: kaszę lodową u stóp ściany,
	 * rzeźbione góry lodowe, świeżo odłamane growlery oraz zarodki wielokątnych kier dla {@link IceFloePhase}.
	 */
	static void evaluateProglacialWaterColumn(
			SiaGlacierField field,
			int wx,
			int wz,
			float distInFront,
			int waterLevel,
			float bedInterp,
			float cliffScale,
			SiaColumnSample out
	) {
		long worldSeed = field.worldSeed;
		out.isProglacialZone = true;
		out.proglacialDist = distInFront;
		out.lakeWaterY = waterLevel;
		float waterDepth = waterLevel - bedInterp;

		// 1. Pas białej kaszy lodowej (brash ice) przylegający do linii wody u samej podstawy klifu (0..6,5 bloku)
		if (distInFront <= 6.5f) {
			double brashEdge = 3.0 + Math.sin(wx * 0.14 - wz * 0.11 + ((worldSeed >>> 4) & 255)) * 2.0
					+ Math.cos(wx * 0.27 + wz * 0.23) * 1.2;
			if (distInFront <= brashEdge) {
				double n = WorldgenMath.sampleVoronoiRidge(wx * 0.34, wz * 0.34, worldSeed ^ 0xB4A5L);
				if (n > (distInFront / Math.max(1.0, brashEdge)) * 0.52) {
					out.isBrashApron = true;
				}
			}
		}

		// 2. Wyrzeźbione oderwane góry lodowe ze zwężającymi się podwodnymi kilami z niebieskiego lodu (4,5..68 bloków)
		if (distInFront >= 4.5f && distInFront <= 68.0f && waterDepth >= 3.2f) {
			SiaIcebergSampler.sampleCalvedIceberg(
					wx, wz, worldSeed ^ 0x1CEBE46L, distInFront,
					Math.min(28.0f, Math.max(10.0f, cliffScale)), waterLevel, bedInterp, out
			);
		}

		// 3. Mniejsze, świeżo odłamane bryły lodu (growlery) w pobliżu klifu (2,0..30 bloków)
		if (!out.isIceberg && distInFront >= 2.0f && distInFront <= 30.0f && waterDepth >= 1.8f) {
			SiaIcebergSampler.sampleFloatingGrowlers(
					wx, wz, worldSeed ^ 0x6401E4L, distInFront, waterLevel, bedInterp, out
			);
		}

		// 4. Całopłytowe dryfujące kry IceFloePhase rozchodzące się po otwartym jeziorze (6,5..172 bloków):
		//    odległość i smugi dryfu oceniane są w środku każdego wielokąta Woronoja, dzięki czemu całe zaśnieżone
		//    płyty kry z podwodnymi kilami powstają w całości i stopniowo rozpraszają się w głąb jeziora.
		if (!out.isIceberg && !out.isGrowler && distInFront >= 6.5f && distInFront <= 172.0f && waterDepth >= 2.6f) {
			FloePlateSample plate = out.floeScratch;
			IceFloeVoronoiSampler.sampleFloePlate(wx, wz, worldSeed, plate);
			// Zostaw otwartą wodę w szczelinach między wielokątami (>= 0.092), by kry pozostały wyraźnymi wyspami lodu
			if (plate.edgeDist >= 0.092) {
				float plateDist = SiaBicubicSampler.sampleProglacialDistPadded(
						field, plate.cellCenterX, plate.cellCenterZ, distInFront
				);
				if (plateDist >= 6.0f && plateDist <= 172.0f) {
					double streamer = 0.5
							+ 0.30 * Math.sin(plate.cellCenterX * 0.021 + plate.cellCenterZ * 0.016 + ((worldSeed >>> 6) & 255))
							+ 0.20 * Math.cos(plate.cellCenterX * 0.014 - plate.cellCenterZ * 0.024 + ((worldSeed >>> 14) & 255));
					double distKeep = 1.0 - WorldgenMath.smoothstep(42.0, 168.0, plateDist);
					float keepProb = WorldgenMath.clamp((float) (distKeep * (0.76 + 0.38 * streamer)), 0.0f, 0.95f);
					double plateRoll = ((WorldgenMath.mix64(plate.cellHash ^ 0x51AF10EL) >>> 16) & 0xFFFFL) / 65536.0;
					if (plateRoll < keepProb) {
						out.seedFloeIce = true;
					}
				}
			}
		}
	}
}
