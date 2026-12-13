package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.feature.icefloe.FloePlateSample;
import com.k8bus.outflow.worldgen.feature.icefloe.IceFloePhase;
import com.k8bus.outflow.worldgen.feature.icefloe.IceFloeVoronoiSampler;
import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Ewaluator kolumny wody w strefie proglacjalnej przed klifem cielenia:
 * wyznacza kaszę lodową u stóp ściany, góry lodowe, growlery oraz zarodki kanciastych kier lodowych.
 */
final class SiaProglacialEvaluator {
	private SiaProglacialEvaluator() {
	}

	/**
	 * Zwraca {@code true}, jeśli w kolumnie {@code (wx, wz)} bezpośrednio u podstawy klifu cielenia
	 * powinna pojawić się spójna łacha zgrupowanej kaszy lodowej (bez pojedynczych 1×1 pikseli).
	 */
	static boolean sampleBrashApron(int wx, int wz, float distInFront, long worldSeed) {
		if (distInFront > 7.5f) {
			return false;
		}
		double brashEdge = 3.2 + WorldgenMath.fbm2D(wx * 0.065, wz * 0.065, worldSeed ^ 0x3D91F02AL, 2) * 4.3;
		if (distInFront > brashEdge) {
			return false;
		}
		double cluster = WorldgenMath.fbm2D(wx * 0.12, wz * 0.12, worldSeed ^ 0x8A15E4C3L, 2);
		double threshold = 0.20 + (distInFront / Math.max(1.5, brashEdge)) * 0.48;
		return cluster > threshold;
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

		// 1. Zgrupowana kasza lodowa (brash ice) bezpośrednio u podstawy klifu (0..5,8 bloku)
		if (sampleBrashApron(wx, wz, distInFront, worldSeed)) {
			out.isBrashApron = true;
		}

		// 2. Wyrzeźbione oderwane góry lodowe ze zwężającymi się podwodnymi kilami z niebieskiego lodu (4,5..54 bloków)
		if (distInFront >= 4.5f && distInFront <= 54.0f && waterDepth >= 3.4f) {
			SiaIcebergSampler.sampleCalvedIceberg(
					wx, wz, worldSeed ^ 0x1CEBE46L, distInFront,
					Math.min(24.0f, Math.max(9.0f, cliffScale)), waterLevel, bedInterp, out
			);
		}

		// 3. Mniejsze, świeżo odłamane spójne bryły lodu (growlery) oddalone min. 4,2 bloku od ściany (4,2..22 bloków)
		if (!out.isIceberg && distInFront >= 4.2f && distInFront <= 22.0f && waterDepth >= 2.0f) {
			SiaIcebergSampler.sampleFloatingGrowlers(
					wx, wz, worldSeed ^ 0x6401E4L, distInFront, waterLevel, bedInterp, out
			);
		}

		// 4. Dryfujące wyspy i skupiska kier lodowych dla IceFloePhase (4,0..142 bloków)
		// Zasiewamy wyłącznie płyty oddzielone kanałem wody (edgeDist >= 0.098),
		// eliminując sub-blokowe szwy 1x1 oraz płynnie przechodząc z laguny w zamarznięte jezioro.
		if (!out.isIceberg && !out.isGrowler && distInFront >= 4.0f && distInFront <= 142.0f && waterDepth >= 2.2f) {
			FloePlateSample plate = out.floeScratch;
			IceFloeVoronoiSampler.sampleFloePlate(wx, wz, worldSeed, plate);
			if (plate.edgeDist >= 0.098) {
				float plateDist = SiaBicubicSampler.sampleProglacialDistPadded(
						field, plate.cellCenterX, plate.cellCenterZ, distInFront
				);
				if (plateDist >= 4.0f && plateDist <= 142.0f) {
					double ccx = plate.cellCenterX;
					double ccz = plate.cellCenterZ;
					double pWarpX = (WorldgenMath.fbm2D(ccx * 0.007, ccz * 0.007, worldSeed ^ 0x91B2C3D4L, 2) - 0.5) * 28.0;
					double pWarpZ = (WorldgenMath.fbm2D(ccx * 0.007, ccz * 0.007, worldSeed ^ 0x55E6F708L, 2) - 0.5) * 28.0;
					double plume = WorldgenMath.fbm2D((ccx + pWarpX) * 0.011, (ccz + pWarpZ) * 0.011, worldSeed ^ 0x24A86C1EL, 3);
					if (plate.sizeClass == 0 && (plume < 0.34 || plateDist > 92.0f)) {
						return;
					}
					double nearCliffDensity = 1.0 - WorldgenMath.smoothstep(22.0, 96.0, plateDist);
					double outerMerge = WorldgenMath.smoothstep(84.0, 148.0, plateDist);
					float keepProb = WorldgenMath.clamp((float) (nearCliffDensity * (0.48 + 0.42 * plume) + outerMerge * 0.96), 0.0f, 0.98f);
					double plateRoll = ((WorldgenMath.mix64(plate.cellHash ^ 0x51AF10EL) >>> 16) & 0xFFFFL) / 65536.0;
					if (plateRoll < keepProb) {
						out.seedFloeIce = true;
					}
				}
			}
		}
	}
}
