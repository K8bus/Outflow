package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Ewaluator kolumny granicy czoła cielenia nad jeziorem (Przypadek A):
 * wyznacza asymetryczną, postrzępioną linię cielenia z wklęsłymi zatokami i wysuniętymi żebrami seraków,
 * ciągłym podcięciem termicznym przy linii wody, pionowymi pęknięciami, przewieszkami, zaokrągloną koroną
 * i podwodnym kilem — albo bezpieczną kolumnę proglacjalną przed ścianą.
 */
final class SiaCliffColumnEvaluator {
	private SiaCliffColumnEvaluator() {
	}

	/**
	 * Wyznacza próg 2D linii klifu cielenia w punkcie {@code (wx, wz)} — spójny w całym świecie
	 * (asymetryczne zatoki cielenia, wysunięte żebra seraków i pionowe nacięcia pęknięć).
	 */
	static float computeCliffThreshold(int wx, int wz, boolean anyImpounded, long worldSeed) {
		float impSafety = anyImpounded ? 0.35f : 1.0f;
		double macroWarpX = WorldgenMath.fastSin(wx * 0.029 - wz * 0.023 + ((worldSeed >>> 4) & 255)) * 4.5;
		double macroWarpZ = WorldgenMath.fastCos(wx * 0.024 + wz * 0.031 + ((worldSeed >>> 12) & 255)) * 4.5;
		double uwx = wx + macroWarpX;
		double uwz = wz + macroWarpZ;

		double bayMacro = WorldgenMath.fastSin(uwx * 0.052 + uwz * 0.044 + ((worldSeed >>> 5) & 255)) * 0.068
				+ WorldgenMath.fastCos(uwx * 0.038 - uwz * 0.056 + ((worldSeed >>> 14) & 255)) * 0.048;

		double scA = WorldgenMath.fastSin(uwx * 0.112 + uwz * 0.094 + ((worldSeed >>> 8) & 255));
		double scB = WorldgenMath.fastCos(uwx * 0.078 - uwz * 0.122 + ((worldSeed >>> 16) & 255));
		double absScallop = Math.abs(scA * 0.64 + scB * 0.36);

		double secFlute = WorldgenMath.fastSin(wx * 0.215 - wz * 0.185 + ((worldSeed >>> 20) & 255)) * 0.60
				+ WorldgenMath.fastCos(wx * 0.165 + wz * 0.225 + ((worldSeed >>> 26) & 255)) * 0.40;
		float scallopShift = (float) (((absScallop - 0.40) * 0.24 + secFlute * 0.055) * impSafety);

		double wallCrackRidge = WorldgenMath.sampleVoronoiRidge(wx * (1.0 / 22.0), wz * (1.0 / 22.0), worldSeed ^ 0x51A7C4AC1L);
		double wallCrackGateWave = WorldgenMath.fastSin(wx * 0.043 - wz * 0.037 + ((worldSeed >>> 21) & 255)) * 0.65
				+ WorldgenMath.fastCos(wx * 0.029 + wz * 0.049 + ((worldSeed >>> 13) & 255)) * 0.35;
		float wallCrackGate = (float) WorldgenMath.smoothstep(-0.12, 0.40, wallCrackGateWave);
		float crackNotch = (wallCrackRidge < 0.155 && wallCrackGate > 0.05f)
				? (float) ((1.0 - wallCrackRidge / 0.155) * 0.13 * wallCrackGate * impSafety)
				: 0.0f;

		return WorldgenMath.clamp(0.45f + (float) bayMacro + scallopShift + crackNotch, 0.21f, 0.74f);
	}

	/**
	 * Wygładzony próg konturu korony używany przy wyoblaniu tylnej części ściany (wspólny dla Przypadku A i C).
	 */
	static float computeCrownBackThreshold(int wx, int wz, boolean anyImpounded, long worldSeed) {
		float impSafety = anyImpounded ? 0.35f : 1.0f;
		double macroWarpX = WorldgenMath.fastSin(wx * 0.029 - wz * 0.023 + ((worldSeed >>> 4) & 255)) * 4.5;
		double macroWarpZ = WorldgenMath.fastCos(wx * 0.024 + wz * 0.031 + ((worldSeed >>> 12) & 255)) * 4.5;
		double uwx = wx + macroWarpX;
		double uwz = wz + macroWarpZ;

		double bayMacro = WorldgenMath.fastSin(uwx * 0.052 + uwz * 0.044 + ((worldSeed >>> 5) & 255)) * 0.068
				+ WorldgenMath.fastCos(uwx * 0.038 - uwz * 0.056 + ((worldSeed >>> 14) & 255)) * 0.048;
		double scA = WorldgenMath.fastSin(uwx * 0.112 + uwz * 0.094 + ((worldSeed >>> 8) & 255));
		double scB = WorldgenMath.fastCos(uwx * 0.078 - uwz * 0.122 + ((worldSeed >>> 16) & 255));
		double absScallop = Math.abs(scA * 0.64 + scB * 0.36);

		return WorldgenMath.clamp(
				0.45f + (float) (bayMacro + ((absScallop - 0.40) * 0.16) * impSafety),
				0.24f,
				0.70f
		);
	}

	static void evaluateCliffColumn(
			SiaGlacierField field,
			int wx,
			int wz,
			int idx00, int idx10, int idx01, int idx11,
			float w00, float w10, float w01, float w11,
			float h00, float h10, float h01, float h11,
			float s00, float s10, float s01, float s11,
			float bedInterp,
			float rockD,
			float zoneVal,
			float strainVal,
			float calvingBlend,
			boolean isOverLake,
			float worldWaveA,
			float worldWaveB,
			int bestLakeW,
			int bestImpW,
			boolean anyImpounded,
			SiaColumnSample out
	) {
		long worldSeed = field.worldSeed;
		float groundedWeight = (h00 > 0.0f ? w00 : 0.0f)
				+ (h10 > 0.0f ? w10 : 0.0f)
				+ (h01 > 0.0f ? w01 : 0.0f)
				+ (h11 > 0.0f ? w11 : 0.0f);
		float groundedSurfSum = (h00 > 0.0f ? s00 * w00 : 0.0f)
				+ (h10 > 0.0f ? s10 * w10 : 0.0f)
				+ (h01 > 0.0f ? s01 * w01 : 0.0f)
				+ (h11 > 0.0f ? s11 * w11 : 0.0f);

		float impSafety = anyImpounded ? 0.35f : 1.0f;
		double macroWarpX = WorldgenMath.fastSin(wx * 0.029 - wz * 0.023 + ((worldSeed >>> 4) & 255)) * 4.5;
		double macroWarpZ = WorldgenMath.fastCos(wx * 0.024 + wz * 0.031 + ((worldSeed >>> 12) & 255)) * 4.5;
		double uwx = wx + macroWarpX;
		double uwz = wz + macroWarpZ;

		double bayMacro = WorldgenMath.fastSin(uwx * 0.052 + uwz * 0.044 + ((worldSeed >>> 5) & 255)) * 0.068
				+ WorldgenMath.fastCos(uwx * 0.038 - uwz * 0.056 + ((worldSeed >>> 14) & 255)) * 0.048;

		double scA = WorldgenMath.fastSin(uwx * 0.112 + uwz * 0.094 + ((worldSeed >>> 8) & 255));
		double scB = WorldgenMath.fastCos(uwx * 0.078 - uwz * 0.122 + ((worldSeed >>> 16) & 255));
		double absScallop = Math.abs(scA * 0.64 + scB * 0.36);

		double secFlute = WorldgenMath.fastSin(wx * 0.215 - wz * 0.185 + ((worldSeed >>> 20) & 255)) * 0.60
				+ WorldgenMath.fastCos(wx * 0.165 + wz * 0.225 + ((worldSeed >>> 26) & 255)) * 0.40;
		double fluteWave = WorldgenMath.fastSin(worldWaveA * 1.35 + ((worldSeed >>> 8) & 255)) * 0.055
				+ secFlute * 0.035;
		float scallopShift = (float) (((absScallop - 0.40) * 0.24 + secFlute * 0.055) * impSafety);
		float ribFactor = WorldgenMath.clamp((float) ((0.40 - absScallop) * 2.2 - secFlute * 0.35), -1.0f, 1.0f);

		double wallCrackRidge = WorldgenMath.sampleVoronoiRidge(wx * (1.0 / 22.0), wz * (1.0 / 22.0), worldSeed ^ 0x51A7C4AC1L);
		double wallCrackGateWave = WorldgenMath.fastSin(wx * 0.043 - wz * 0.037 + ((worldSeed >>> 21) & 255)) * 0.65
				+ WorldgenMath.fastCos(wx * 0.029 + wz * 0.049 + ((worldSeed >>> 13) & 255)) * 0.35;
		float wallCrackGate = (float) WorldgenMath.smoothstep(-0.12, 0.40, wallCrackGateWave);
		float crackNotch = (wallCrackRidge < 0.155 && wallCrackGate > 0.05f)
				? (float) ((1.0 - wallCrackRidge / 0.155) * 0.13 * wallCrackGate * impSafety)
				: 0.0f;

		float cliffThreshold = WorldgenMath.clamp(0.45f + (float) bayMacro + scallopShift + crackNotch, 0.21f, 0.74f);
		float crownBackThreshold = WorldgenMath.clamp(
				0.45f + (float) (bayMacro + ((absScallop - 0.40) * 0.16) * impSafety),
				0.24f,
				0.70f
		);

		if (groundedWeight >= cliffThreshold && groundedWeight > 0.01f) {
			float distIntoCliff = groundedWeight - cliffThreshold;
			evaluateCrownGeometry(
					field, wx, wz, idx00, idx10, idx01, idx11, w00, w10, w01, w11,
					h00, h10, h01, h11, groundedWeight, groundedSurfSum,
					bedInterp, rockD, zoneVal, strainVal, calvingBlend, isOverLake,
					crownBackThreshold, wallCrackRidge, wallCrackGate, distIntoCliff, 0.0f,
					bestLakeW, anyImpounded, worldSeed, out
			);
			boolean isSheerFace = distIntoCliff < 0.24f;
			boolean isFluteRecess = isSheerFace && (ribFactor < -0.15f || fluteWave > 0.020);
			float distBack = SiaBicubicSampler.sampleCliffBackDist(
					field, idx00, idx10, idx01, idx11, w00, w10, w01, w11, cliffThreshold
			);
			int keelBotY = SiaBicubicSampler.computeUnderwaterKeelBottomY(wx, wz, bestLakeW, distBack, worldSeed);

			SiaCliffProfile3D.populateCliffColumnParams(
					wx, wz, groundedWeight, cliffThreshold, out.rawThickness,
					bestLakeW - bedInterp, calvingBlend, fluteWave, ribFactor,
					anyImpounded, out.isCrevasse, worldSeed, out
			);

			out.hasIce = true;
			out.isCliffOverhang = false;
			out.isSheerCliff = isSheerFace;
			out.isFluteRecess = isFluteRecess;
			out.iceBottomY = keelBotY;
			out.wallIntensity = (byte) Math.min(100, Math.max(55, Math.round(out.rawThickness * 3.8f)));
			return;
		}

		// Najpierw sprawdź górną przewieszkę przed progiem 2D, ZANIM wypełnimy kolumnę jako strefę proglacjalną —
		// dzięki temu niepowodzenie testu przewieszki nie zostawia nigdy osieroconych flag isGrowler/isIceberg przy iceTopY = 0.
		float distFront = Math.max(0.5f, (cliffThreshold - groundedWeight) * SiaGlacierConfig.CELL_SIZE * 1.15f);
		float cliffFrontSigned = (groundedWeight - cliffThreshold) * SiaGlacierConfig.CELL_SIZE;
		float waterDepth = bestLakeW - bedInterp;
		if (isOverLake && groundedWeight >= 0.08f && cliffFrontSigned >= -2.15f && waterDepth >= 1.2f) {
			float freeboardEst = Math.max(0.0f, (groundedSurfSum / groundedWeight) - bestLakeW);
			if (freeboardEst >= 6.0f) {
				float overhangDroop = Math.max(0.0f, -cliffFrontSigned) * 0.25f;
				evaluateCrownGeometry(
						field, wx, wz, idx00, idx10, idx01, idx11, w00, w10, w01, w11,
						h00, h10, h01, h11, groundedWeight, groundedSurfSum,
						bedInterp, rockD, zoneVal, strainVal, calvingBlend, isOverLake,
						crownBackThreshold, wallCrackRidge, wallCrackGate, 0.0f, overhangDroop,
						bestLakeW, anyImpounded, worldSeed, out
				);
				SiaCliffProfile3D.populateCliffColumnParams(
						wx, wz, groundedWeight, cliffThreshold, out.rawThickness,
						waterDepth, calvingBlend, fluteWave, ribFactor,
						anyImpounded, out.isCrevasse, worldSeed, out
				);
				int overhangBotY = SiaCliffProfile3D.findForwardOverhangBottomY(
						wx, wz, bestLakeW, out.iceCoreTopY, out, worldSeed
				);
				if (overhangBotY != Integer.MIN_VALUE && !out.isCliffBench) {
					if (bestImpW != SiaGlacierConfig.UNSET_LAKE) {
						out.isImpoundedLake = true;
						out.impoundedWaterY = bestImpW;
					}
					out.hasIce = true;
					out.isCliffOverhang = true;
					out.isSheerCliff = true;
					out.isFluteRecess = false;
					out.iceBottomY = overhangBotY;
					out.isIceberg = false;
					out.isGrowler = false;
					out.isSubmergedShelf = false;
					out.seedFloeIce = false;
					out.isBrashApron = SiaProglacialEvaluator.sampleBrashApron(wx, wz, distFront, worldSeed);
					out.wallIntensity = (byte) Math.min(100, Math.max(55, Math.round(out.rawThickness * 3.8f)));
					return;
				}
				resetCliffEvaluationScratch(out);
			}
		}

		// Kolumna leży na otwartej wodzie przed ścianą cielenia i poza przewieszkami
		if (bestImpW != SiaGlacierConfig.UNSET_LAKE) {
			out.isImpoundedLake = true;
			out.impoundedWaterY = bestImpW;
		}
		float cliffWallH = groundedWeight > 0.01f ? (groundedSurfSum / groundedWeight - bestLakeW) : 16.0f;
		SiaProglacialEvaluator.evaluateProglacialWaterColumn(
				field, wx, wz, distFront, bestLakeW, bedInterp, Math.max(12.0f, cliffWallH), out
		);
	}

	private static void resetCliffEvaluationScratch(SiaColumnSample out) {
		out.hasIce = false;
		out.isSheerCliff = false;
		out.isCliffBench = false;
		out.isCliffOverhang = false;
		out.isFluteRecess = false;
		out.isCrevasse = false;
		out.hasSnowLayer = false;
		out.hasSnowSurface = false;
		out.snowCapLayers = 0;
		out.snowCover = 0.0f;
		out.ogiveWave = 0.0f;
		out.topYFloat = 0.0f;
		out.iceTopY = 0;
		out.iceCoreTopYFloat = 0.0f;
		out.iceCoreTopY = 0;
		out.iceBottomY = 0;
		out.rawThickness = 0.0f;
		out.renderThickness = 0.0f;
		out.cliffFrontSigned = 0.0f;
		out.cliffUndercutDepth = 0.0f;
		out.cliffUndercutArchH = 0.0f;
		out.cliffOverhangReach = 0.0f;
		out.cliffWallFade = 0.0f;
		out.cliffWarp = 0.0f;
		out.cliffDamSafety = 1.0f;
		out.cliffRibFactor = 0.0f;
		out.isIceberg = false;
		out.isGrowler = false;
		out.isSubmergedShelf = false;
		out.seedFloeIce = false;
		out.wallIntensity = 0;
	}

	private static void evaluateCrownGeometry(
			SiaGlacierField field,
			int wx,
			int wz,
			int idx00, int idx10, int idx01, int idx11,
			float w00, float w10, float w01, float w11,
			float h00, float h10, float h01, float h11,
			float groundedWeight,
			float groundedSurfSum,
			float bedInterp,
			float rockD,
			float zoneVal,
			float strainVal,
			float calvingBlend,
			boolean isOverLake,
			float crownBackThreshold,
			double wallCrackRidge,
			float wallCrackGate,
			float distIntoCliff,
			float extraCrownDroop,
			int bestLakeW,
			boolean anyImpounded,
			long worldSeed,
			SiaColumnSample out
	) {
		float sGrounded = groundedSurfSum / groundedWeight;
		float hGrounded = (h00 * w00 + h10 * w10 + h01 * w01 + h11 * w11) / groundedWeight;

		float topYFloat = sGrounded;
		if (anyImpounded && topYFloat < bestLakeW + SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE) {
			topYFloat = bestLakeW + SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE;
		}

		// Wygaszenie rzeźbienia korony przed tylną granicą komórki 8x8 (groundedWeight -> 1.0),
		// aby między strefą klifu (Przypadek A) a trzonem lodowca (Przypadek C) nie powstawał prosty schodek.
		float borderFade = (float) WorldgenMath.smoothstep(0.95, 0.72, groundedWeight);

		float cliffOgiveCoord = sGrounded * 0.44f + Math.min(28.0f, rockD) * 0.20f;
		double cliffWarp = WorldgenMath.fastSin(wx * 0.028 + wz * 0.021 + ((worldSeed >>> 10) & 255)) * 1.15
				+ WorldgenMath.fastCos(wx * 0.019 - wz * 0.031 + ((worldSeed >>> 18) & 255)) * 0.75;
		float cliffOgiveWave = (float) WorldgenMath.fastSin(cliffOgiveCoord * 0.34 + cliffWarp);
		out.ogiveWave = cliffOgiveWave;

		float swellCrestSignal = 0.0f;
		if (hGrounded >= 2.4f && borderFade < 0.99f) {
			float swellMask = (float) WorldgenMath.smootherstep(2.4, 8.0, hGrounded)
					* (1.0f - (float) WorldgenMath.smootherstep(0.35, 0.70, calvingBlend))
					* (1.0f - borderFade);
			if (swellMask > 0.01f) {
				float reliefOut = SiaColumnEvaluator.computeGlacialRelief(wx, wz, worldSeed, cliffOgiveWave, strainVal, swellMask);
				float minSafeReliefY = Math.max(bedInterp + 1.25f,
						bestLakeW + (anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f));
				topYFloat = Math.max(minSafeReliefY, topYFloat + reliefOut);
				swellCrestSignal = SiaColumnEvaluator.computeSwellCrestSignal(wx, wz, worldSeed);
			}
		}

		float availFreeboard = Math.max(0.0f, topYFloat - bestLakeW);
		float safeFloorFreeboard = anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 4.0f;
		float wallRefH = Math.max(0.0f, hGrounded - 1.5f);
		float distBackBroad = SiaBicubicSampler.sampleCliffBackDist(
				field, idx00, idx10, idx01, idx11, w00, w10, w01, w11, crownBackThreshold
		);
		float broadCrownDrop = SiaBicubicSampler.computeCliffCrownBroadDrop(distBackBroad, wallRefH, wx, wz, worldSeed);
		float cliffEdgeT = 0.0f;
		float cliffLipDrop = 0.0f;
		float lipDrop = 0.0f;
		if (distIntoCliff < 0.36f && borderFade > 0.001f && availFreeboard > safeFloorFreeboard + 0.5f) {
			float edgeT = (1.0f - (float) WorldgenMath.smootherstep(0.0, 0.36, distIntoCliff)) * borderFade;
			float lipMax = Math.min(1.65f, Math.max(0.0f, wallRefH - 3.5f) * 0.055f)
					* (float) WorldgenMath.smoothstep(2.5, 5.5, wallRefH);
			cliffEdgeT = edgeT;
			cliffLipDrop = lipMax;
			lipDrop = lipMax * (float) Math.pow(edgeT, 2.35);
			double bevelWave = WorldgenMath.fastSin(wx * 0.08 + wz * 0.06 + ((worldSeed >>> 11) & 255))
					* 0.18 * edgeT * (1.0f - 0.35f * edgeT);
			lipDrop -= (float) bevelWave;
		}
		float totalCrownDrop = broadCrownDrop + lipDrop + extraCrownDroop;
		if (totalCrownDrop > 0.005f && availFreeboard > safeFloorFreeboard) {
			topYFloat = Math.max(bestLakeW + safeFloorFreeboard, topYFloat - totalCrownDrop);
		}

		// Opcja 4a: Półki i uskoki w połowie wysokości ściany (świeżo odłupany górny blok pozostawiający dolną półkę lodu)
		boolean isCliffBench = false;
		float benchMask = 1.0f;
		if (!anyImpounded && availFreeboard >= 9.0f && distIntoCliff >= 0.0f && distIntoCliff < 0.30f && borderFade > 0.05f) {
			double benchWave = 0.5
					+ 0.32 * WorldgenMath.fastSin(wx * 0.058 - wz * 0.049 + ((worldSeed >>> 9) & 255))
					+ 0.18 * WorldgenMath.fastCos(wx * 0.035 + wz * 0.064 + ((worldSeed >>> 19) & 255));
			float benchZone = (float) WorldgenMath.smoothstep(0.46, 0.78, benchWave)
					* (float) WorldgenMath.smoothstep(0.92, 0.72, groundedWeight);
			if (benchZone > 0.08f) {
				float benchWidth = 0.13f + 0.10f * benchZone;
				if (distIntoCliff < benchWidth + 0.045f) {
					float stepRise = (float) WorldgenMath.smootherstep(benchWidth - 0.045f, benchWidth + 0.045f, distIntoCliff);
					float benchFrac = 0.42f + 0.12f * (float) WorldgenMath.fastSin(wx * 0.085 + wz * 0.072 + ((worldSeed >>> 17) & 255));
					float benchTargetY = Math.max(bestLakeW + Math.max(4.5f, safeFloorFreeboard), bestLakeW + availFreeboard * benchFrac);
					if (topYFloat > benchTargetY + 2.0f) {
						topYFloat = benchTargetY + (topYFloat - benchTargetY) * stepRise;
						isCliffBench = stepRise < 0.45f;
						benchMask = stepRise;
					}
				}
			}
		}

		// Opcja 4b: Poszarpane zwieńczenie korony klifu (przechylone bloki i zęby seraków wzdłuż krawędzi)
		float rimSeracEnv = (1.0f - (float) WorldgenMath.smoothstep(0.18, 0.58, distIntoCliff))
				* borderFade
				* benchMask
				* (float) WorldgenMath.smoothstep(4.5, 10.5, wallRefH);
		float seracLiftSignal = 0.0f;
		if (rimSeracEnv > 0.01f) {
			double serPhaseA = (wx * 0.145 + wz * 0.118) + cliffWarp * 0.85 + ((worldSeed >>> 12) & 255);
			double serPhaseB = (wx * 0.095 - wz * 0.165) - cliffWarp * 0.55 + ((worldSeed >>> 20) & 255);
			double tiltBlockA = WorldgenMath.fastSin(serPhaseA + 0.55 * WorldgenMath.fastSin(serPhaseA));
			double tiltBlockB = WorldgenMath.fastSin(serPhaseB + 0.45 * WorldgenMath.fastSin(serPhaseB));
			float seracRaw = (float) (tiltBlockA * 0.62 + tiltBlockB * 0.38);
			double serClusterWave = 0.5 + 0.5 * WorldgenMath.fastSin(wx * 0.042 - wz * 0.036 + ((worldSeed >>> 7) & 255));
			float seracAmp = (1.25f + 1.45f * (float) WorldgenMath.smoothstep(0.10, 0.80, serClusterWave))
					* rimSeracEnv * (anyImpounded ? 0.35f : 1.0f);
			float seracDelta = seracRaw * seracAmp;
			topYFloat = Math.max(bestLakeW + safeFloorFreeboard, topYFloat + seracDelta);
			seracLiftSignal = Math.max(0.0f, seracDelta);
		}

		// Wyraźne pionowe pęknięcia (2..3 bloki szerokości) wcinające się w ścianę klifu (bez przebijania zapory jeziora)
		boolean isWallCrack = false;
		if (wallCrackRidge < 0.18 && wallCrackGate > 0.12f && distIntoCliff < 0.58f && borderFade > 0.01f) {
			float crackCenter = (float) WorldgenMath.smoothstep(0.18, 0.02, wallCrackRidge);
			float depthFade = (1.0f - (float) WorldgenMath.smootherstep(0.06, 0.58, distIntoCliff)) * borderFade;
			float crackStrength = crackCenter * depthFade * wallCrackGate;
			if (crackStrength > 0.16f) {
				float maxCrackCut = Math.max(0.0f, (topYFloat - bestLakeW) - safeFloorFreeboard);
				float cut = Math.min(maxCrackCut, crackStrength * Math.min(2.8f, availFreeboard * 0.25f));
				if (cut > 0.42f) {
					topYFloat -= cut;
					isWallCrack = wallCrackRidge < 0.135 && depthFade * wallCrackGate > 0.42f;
				}
			}
		}

		// Spójna z Przypadkiem C maska pokrywy śnieżnej
		float cliffSnowSignal = zoneVal
				+ cliffOgiveWave * 0.10f
				- swellCrestSignal * 0.14f
				- strainVal * 0.14f
				+ SiaColumnEvaluator.computeSnowPatch(wx, wz, worldSeed);
		if (seracLiftSignal > 0.65f) {
			cliffSnowSignal -= (seracLiftSignal - 0.65f) * 0.42f;
		}
		float snoutSnowFade = SiaColumnEvaluator.computeSnoutSnowFade(isOverLake, calvingBlend, hGrounded, zoneVal);
		float cliffSnowCover = (isWallCrack || isCliffBench) ? 0.0f
				: (float) WorldgenMath.smoothstep(-0.22, 0.16, cliffSnowSignal) * snoutSnowFade;

		// Organiczny mikro-relief ablacyjny na nagim lodzie korony klifu
		float cliffBareWeight = 1.0f - (float) WorldgenMath.smootherstep(0.05, 0.45, cliffSnowCover);
		float cliffReliefRamp = (float) WorldgenMath.smoothstep(0.12, 0.32, distIntoCliff);
		if (cliffBareWeight > 0.01f && !isWallCrack && !isCliffBench && cliffReliefRamp > 0.01f && hGrounded >= 2.5f) {
			float hummock = SiaColumnEvaluator.computeBareIceHummock(wx, wz, worldSeed);
			float reliefAmp = cliffBareWeight * cliffReliefRamp * (float) WorldgenMath.smootherstep(2.5, 6.5, hGrounded);
			float candidateTop = topYFloat + hummock * reliefAmp;
			if (candidateTop > bestLakeW + safeFloorFreeboard) {
				topYFloat = candidateTop;
			}
		}

		float cliffIceBaseY = topYFloat;
		float freeboard = Math.max(anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 8.0f, topYFloat - bestLakeW);

		out.isCliffBench = isCliffBench;
		out.isCrevasse = isWallCrack;
		out.snowCover = cliffSnowCover;
		boolean hasSnowLayer = !isWallCrack && !isCliffBench && cliffSnowCover >= SiaGlacierConfig.SNOW_LAYER_MIN_COVER;
		out.hasSnowLayer = hasSnowLayer;
		out.hasSnowSurface = !isWallCrack && !isCliffBench && cliffSnowCover >= SiaGlacierConfig.SNOW_LAYER_FULL_COVER;
		out.rawThickness = freeboard;
		out.renderThickness = freeboard;
		if (hasSnowLayer) {
			float snowSurfF = Math.max(bestLakeW + safeFloorFreeboard, topYFloat);
			out.topYFloat = snowSurfF;
			int totalEighths = Math.round(snowSurfF * 8.0f);
			out.iceTopY = Math.floorDiv(totalEighths, 8);
			out.snowCapLayers = totalEighths - out.iceTopY * 8;
			float depthRamp = (float) WorldgenMath.smoothstep(SiaGlacierConfig.SNOW_LAYER_MIN_COVER, 0.72, cliffSnowCover);
			float baseSnowDepth = 1.0f + depthRamp * (1.35f + (zoneVal >= 0.32f ? 0.45f : 0.0f));
			float snowDepth = Math.max(1.0f, baseSnowDepth * (1.0f - 0.20f * cliffEdgeT * cliffEdgeT));
			float iceBevelDrop = Math.min(0.85f, cliffLipDrop * 0.45f + broadCrownDrop * 0.10f) * cliffEdgeT * cliffEdgeT;
			float minIceCoreY = Math.min(out.iceTopY - 1.0f, bestLakeW + 2.0f);
			float iceCoreF = Math.max(minIceCoreY, cliffIceBaseY - snowDepth - iceBevelDrop);
			out.iceCoreTopYFloat = Math.min(snowSurfF - 1.0f, iceCoreF);
			out.iceCoreTopY = Math.min(out.iceTopY - 1, (int) Math.floor(out.iceCoreTopYFloat));
		} else {
			out.topYFloat = topYFloat;
			out.iceTopY = (int) Math.floor(topYFloat);
			out.snowCapLayers = 0;
			out.iceCoreTopYFloat = topYFloat;
			out.iceCoreTopY = out.iceTopY;
		}
	}
}
