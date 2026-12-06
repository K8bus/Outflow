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
		if (distInFront > 5.8f) {
			return false;
		}
		double brashEdge = 2.8 + Math.sin(wx * 0.14 - wz * 0.11 + ((worldSeed >>> 4) & 255)) * 1.6
				+ Math.cos(wx * 0.21 + wz * 0.18) * 1.0;
		if (distInFront > brashEdge) {
			return false;
		}
		// Gładkie skupiska zamiast wysokoczęstotliwościowych grzbietów Woronoja (unikamy samotnych kafelków 1×1)
		double cluster = 0.5
				+ 0.30 * WorldgenMath.fastSin(wx * 0.24 + wz * 0.19 + ((worldSeed >>> 7) & 255))
				+ 0.20 * WorldgenMath.fastCos(wx * 0.17 - wz * 0.27 + ((worldSeed >>> 15) & 255));
		double threshold = 0.26 + (distInFront / Math.max(1.2, brashEdge)) * 0.44;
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

		// 2. Wyrzeźbione oderwane góry lodowe ze zwężającymi się podwodnymi kilami z niebieskiego lodu (4,5..68 bloków)
		if (distInFront >= 4.5f && distInFront <= 68.0f && waterDepth >= 3.2f) {
			SiaIcebergSampler.sampleCalvedIceberg(
					wx, wz, worldSeed ^ 0x1CEBE46L, distInFront,
					Math.min(28.0f, Math.max(10.0f, cliffScale)), waterLevel, bedInterp, out
			);
		}

		// 3. Mniejsze, świeżo odłamane spójne bryły lodu (growlery) oddalone min. 4,2 bloku od ściany (4,2..30 bloków)
		if (!out.isIceberg && distInFront >= 4.2f && distInFront <= 30.0f && waterDepth >= 1.8f) {
			SiaIcebergSampler.sampleFloatingGrowlers(
					wx, wz, worldSeed ^ 0x6401E4L, distInFront, waterLevel, bedInterp, out
			);
		}

		// 4. Dryfujące kanciaste kry i smugi gruzu lodowego dla IceFloePhase (6,0..172 bloków)
		// Zasiewamy pełniejsze płyty (edgeDist >= 0.014) ułożone w spójne jęzory dryfu,
		// dzięki czemu IceFloePhase może samodzielnie wyrzeźbić mokre krawędzie i podwodne półki błękitnego lodu.
		if (!out.isIceberg && !out.isGrowler && distInFront >= 6.0f && distInFront <= 172.0f && waterDepth >= 2.2f) {
			FloePlateSample plate = out.floeScratch;
			IceFloeVoronoiSampler.sampleFloePlate(wx, wz, worldSeed, plate);
			if (plate.edgeDist >= 0.014) {
				float plateDist = SiaBicubicSampler.sampleProglacialDistPadded(
						field, plate.cellCenterX, plate.cellCenterZ, distInFront
				);
				if (plateDist >= 5.5f && plateDist <= 172.0f) {
					double ccx = plate.cellCenterX;
					double ccz = plate.cellCenterZ;
					double plume = 0.50
							+ 0.30 * Math.sin(ccx * 0.024 + ccz * 0.014 + ((worldSeed >>> 6) & 255))
							+ 0.20 * Math.cos(ccx * 0.012 - ccz * 0.029 + ((worldSeed >>> 14) & 255));
					double distKeep = 1.0 - WorldgenMath.smoothstep(48.0, 168.0, plateDist);
					float keepProb = WorldgenMath.clamp((float) (distKeep * (0.62 + 0.56 * plume)), 0.0f, 0.96f);
					double plateRoll = ((WorldgenMath.mix64(plate.cellHash ^ 0x51AF10EL) >>> 16) & 0xFFFFL) / 65536.0;
					if (plateRoll < keepProb) {
						out.seedFloeIce = true;
					}
				}
			}
		}
	}
}
