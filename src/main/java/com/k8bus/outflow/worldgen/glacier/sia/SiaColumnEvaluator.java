package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Główny ewaluator pojedynczej kolumny bloku {@code (wx, wz)} w polu lodowcowym SIA:
 * rozstrzyga między strefą klifu cielenia (Przypadek A), strefą proglacjalną (Przypadek B)
 * oraz gładkim trzonem lodowca z wygaszanym czołem, zaspami i szczelinami (Przypadek C).
 */
final class SiaColumnEvaluator {
	private SiaColumnEvaluator() {
	}

	static void evaluateColumn(SiaGlacierField field, int wx, int wz, SiaColumnSample out) {
		out.reset();
		if (field.empty) return;
		if (wx < field.minBlockX || wx > field.maxBlockX || wz < field.minBlockZ || wz > field.maxBlockZ) return;

		int relX = wx - field.minBlockX;
		int relZ = wz - field.minBlockZ;
		int gx = relX >> SiaGlacierConfig.CELL_SHIFT;
		int gz = relZ >> SiaGlacierConfig.CELL_SHIFT;
		if (gx < 0 || gx >= field.coreCells || gz < 0 || gz >= field.coreCells) return;

		int storeSide = field.storeSide;
		int idx00 = gz * storeSide + gx;
		int idx10 = idx00 + 1;
		int idx01 = idx00 + storeSide;
		int idx11 = idx01 + 1;

		float h00 = field.iceH[idx00];
		float h10 = field.iceH[idx10];
		float h01 = field.iceH[idx01];
		float h11 = field.iceH[idx11];

		int pd00 = field.proglacialDist[idx00];
		int pd10 = field.proglacialDist[idx10];
		int pd01 = field.proglacialDist[idx01];
		int pd11 = field.proglacialDist[idx11];

		int sm00 = field.snoutMoraine[idx00];
		int sm10 = field.snoutMoraine[idx10];
		int sm01 = field.snoutMoraine[idx01];
		int sm11 = field.snoutMoraine[idx11];

		short iw00 = field.impoundedWaterY != null ? field.impoundedWaterY[idx00] : SiaGlacierConfig.UNSET_LAKE;
		short iw10 = field.impoundedWaterY != null ? field.impoundedWaterY[idx10] : SiaGlacierConfig.UNSET_LAKE;
		short iw01 = field.impoundedWaterY != null ? field.impoundedWaterY[idx01] : SiaGlacierConfig.UNSET_LAKE;
		short iw11 = field.impoundedWaterY != null ? field.impoundedWaterY[idx11] : SiaGlacierConfig.UNSET_LAKE;

		boolean anyIceCorner = h00 > 0.0f || h10 > 0.0f || h01 > 0.0f || h11 > 0.0f;
		boolean anyProglacial = pd00 < SiaGlacierConfig.UNSET_PROGLACIAL || pd10 < SiaGlacierConfig.UNSET_PROGLACIAL
				|| pd01 < SiaGlacierConfig.UNSET_PROGLACIAL || pd11 < SiaGlacierConfig.UNSET_PROGLACIAL;
		boolean anySnoutMoraine = sm00 > 0 || sm10 > 0 || sm01 > 0 || sm11 > 0;
		boolean anyImpounded = iw00 != SiaGlacierConfig.UNSET_LAKE || iw10 != SiaGlacierConfig.UNSET_LAKE
				|| iw01 != SiaGlacierConfig.UNSET_LAKE || iw11 != SiaGlacierConfig.UNSET_LAKE;
		if (!anyIceCorner && !anyProglacial && !anySnoutMoraine && !anyImpounded) {
			return;
		}

		float fx = (relX & SiaGlacierConfig.CELL_MASK) * SiaGlacierConfig.INV_CELL_SIZE;
		float fz = (relZ & SiaGlacierConfig.CELL_MASK) * SiaGlacierConfig.INV_CELL_SIZE;
		float w00 = (1.0f - fx) * (1.0f - fz);
		float w10 = fx * (1.0f - fz);
		float w01 = (1.0f - fx) * fz;
		float w11 = fx * fz;

		float bedInterp = field.bed[idx00] * w00 + field.bed[idx10] * w10 + field.bed[idx01] * w01 + field.bed[idx11] * w11;
		out.bedInterp = bedInterp;

		// Określ przynależność do jeziora oraz poziom lustra wody na podstawie 4 narożników komórki
		short lw00 = field.lakeWaterY[idx00];
		short lw10 = field.lakeWaterY[idx10];
		short lw01 = field.lakeWaterY[idx01];
		short lw11 = field.lakeWaterY[idx11];
		float hb00 = SiaGridHelpers.hydBedAt(field.bed[idx00], lw00);
		float hb10 = SiaGridHelpers.hydBedAt(field.bed[idx10], lw10);
		float hb01 = SiaGridHelpers.hydBedAt(field.bed[idx01], lw01);
		float hb11 = SiaGridHelpers.hydBedAt(field.bed[idx11], lw11);
		float hydBedInterp = hb00 * w00 + hb10 * w10 + hb01 * w01 + hb11 * w11;
		float s00 = hb00 + h00;
		float s10 = hb10 + h10;
		float s01 = hb01 + h01;
		float s11 = hb11 + h11;

		float lakeWeight = (lw00 != SiaGlacierConfig.UNSET_LAKE ? w00 : 0.0f)
				+ (lw10 != SiaGlacierConfig.UNSET_LAKE ? w10 : 0.0f)
				+ (lw01 != SiaGlacierConfig.UNSET_LAKE ? w01 : 0.0f)
				+ (lw11 != SiaGlacierConfig.UNSET_LAKE ? w11 : 0.0f);
		int bestLakeW = SiaGlacierConfig.UNSET_LAKE;
		if (lw00 != SiaGlacierConfig.UNSET_LAKE && lw00 > bestLakeW) bestLakeW = lw00;
		if (lw10 != SiaGlacierConfig.UNSET_LAKE && lw10 > bestLakeW) bestLakeW = lw10;
		if (lw01 != SiaGlacierConfig.UNSET_LAKE && lw01 > bestLakeW) bestLakeW = lw01;
		if (lw11 != SiaGlacierConfig.UNSET_LAKE && lw11 > bestLakeW) bestLakeW = lw11;
		boolean isOverLake = bestLakeW != SiaGlacierConfig.UNSET_LAKE && lakeWeight >= 0.30f;
		out.isOverLake = isOverLake;
		out.lakeWaterY = bestLakeW;

		float impWeight = (iw00 != SiaGlacierConfig.UNSET_LAKE ? w00 : 0.0f)
				+ (iw10 != SiaGlacierConfig.UNSET_LAKE ? w10 : 0.0f)
				+ (iw01 != SiaGlacierConfig.UNSET_LAKE ? w01 : 0.0f)
				+ (iw11 != SiaGlacierConfig.UNSET_LAKE ? w11 : 0.0f);
		int bestImpW = SiaGlacierConfig.UNSET_LAKE;
		if (iw00 != SiaGlacierConfig.UNSET_LAKE && iw00 > bestImpW) bestImpW = iw00;
		if (iw10 != SiaGlacierConfig.UNSET_LAKE && iw10 > bestImpW) bestImpW = iw10;
		if (iw01 != SiaGlacierConfig.UNSET_LAKE && iw01 > bestImpW) bestImpW = iw01;
		if (iw11 != SiaGlacierConfig.UNSET_LAKE && iw11 > bestImpW) bestImpW = iw11;
		if (bestImpW != SiaGlacierConfig.UNSET_LAKE && impWeight >= 0.35f) {
			out.isImpoundedLake = true;
			out.impoundedWaterY = bestImpW;
		}

		// Sprawdź, czy ta komórka obejmuje granicę cielenia między osadzonym lodem a otwartą wodą jeziora
		int cf00 = field.calvingFactor[idx00];
		int cf10 = field.calvingFactor[idx10];
		int cf01 = field.calvingFactor[idx01];
		int cf11 = field.calvingFactor[idx11];
		boolean hasCalvingCorner = cf00 >= 90 || cf10 >= 90 || cf01 >= 90 || cf11 >= 90;
		boolean hasOpenLakeCorner = (lw00 != SiaGlacierConfig.UNSET_LAKE && field.bed[idx00] < lw00 && h00 <= 0.0f)
				|| (lw10 != SiaGlacierConfig.UNSET_LAKE && field.bed[idx10] < lw10 && h10 <= 0.0f)
				|| (lw01 != SiaGlacierConfig.UNSET_LAKE && field.bed[idx01] < lw01 && h01 <= 0.0f)
				|| (lw11 != SiaGlacierConfig.UNSET_LAKE && field.bed[idx11] < lw11 && h11 <= 0.0f);

		// Wygładzony kierunek przepływu dla szczelin, żłobień i warstwowania lodu
		float dirX = (field.flowDirX[idx00] * w00 + field.flowDirX[idx10] * w10 + field.flowDirX[idx01] * w01 + field.flowDirX[idx11] * w11) / 127.0f;
		float dirZ = (field.flowDirZ[idx00] * w00 + field.flowDirZ[idx10] * w10 + field.flowDirZ[idx01] * w01 + field.flowDirZ[idx11] * w11) / 127.0f;
		float dirLen = WorldgenMath.fastHypot(dirX, dirZ);
		if (dirLen > 0.05f) {
			dirX /= dirLen;
			dirZ /= dirLen;
		} else {
			dirX = 1.0f;
			dirZ = 0.0f;
		}

		float rockD = field.rockDist[idx00] * w00 + field.rockDist[idx10] * w10 + field.rockDist[idx01] * w01 + field.rockDist[idx11] * w11;
		float zoneVal = (field.zoneIndex[idx00] * w00 + field.zoneIndex[idx10] * w10 + field.zoneIndex[idx01] * w01 + field.zoneIndex[idx11] * w11) * 0.01f;
		float strainVal = (field.strainIndex[idx00] * w00 + field.strainIndex[idx10] * w10 + field.strainIndex[idx01] * w01 + field.strainIndex[idx11] * w11) * 0.01f;
		float moraineVal = (field.moraineLoad[idx00] * w00 + field.moraineLoad[idx10] * w10 + field.moraineLoad[idx01] * w01 + field.moraineLoad[idx11] * w11) * 0.01f;

		out.zoneValue = zoneVal;
		out.strainValue = strainVal;
		out.moraineValue = moraineVal;
		// Niezmiennicza względem translacji faza klifu i pasm (unika koncentrycznych zniekształceń daleko od (0,0))
		float worldWaveA = (float) (wx * 0.19 + wz * 0.13);
		float worldWaveB = (float) (wx * 0.11 - wz * 0.21);
		out.flowPhase = (hydBedInterp + (h00 * w00 + h10 * w10 + h01 * w01 + h11 * w11)) * 1.4f;

		// Przypadek A: Granica czoła cielenia nad jeziorem — ostry, żłobiony pionowy klif 90° opadający do głębokiej wody
		float calvingBlend = (cf00 * w00 + cf10 * w10 + cf01 * w01 + cf11 * w11) * 0.01f;
		if (hasCalvingCorner && hasOpenLakeCorner && bestLakeW != SiaGlacierConfig.UNSET_LAKE) {
			SiaCliffColumnEvaluator.evaluateCliffColumn(
					field, wx, wz,
					idx00, idx10, idx01, idx11,
					w00, w10, w01, w11,
					h00, h10, h01, h11,
					s00, s10, s01, s11,
					bedInterp, rockD, zoneVal, strainVal, calvingBlend, isOverLake,
					worldWaveA, worldWaveB, bestLakeW, bestImpW, anyImpounded, out
			);
			return;
		}

		// Przypadek B: Czysta strefa proglacjalna na otwartym jeziorze (góry lodowe, odłamki i kry IceFloePhase do 176 bloków)
		float hRaw = h00 * w00 + h10 * w10 + h01 * w01 + h11 * w11;
		if (!anyIceCorner || (isOverLake && hRaw < 0.85f && anyProglacial)) {
			if (isOverLake && bestLakeW != SiaGlacierConfig.UNSET_LAKE && anyProglacial) {
				int c00 = Math.min(SiaGlacierConfig.PROGLACIAL_MAX_BLOCKS + 8, pd00);
				int c10 = Math.min(SiaGlacierConfig.PROGLACIAL_MAX_BLOCKS + 8, pd10);
				int c01 = Math.min(SiaGlacierConfig.PROGLACIAL_MAX_BLOCKS + 8, pd01);
				int c11 = Math.min(SiaGlacierConfig.PROGLACIAL_MAX_BLOCKS + 8, pd11);
				float distFront = c00 * w00 + c10 * w10 + c01 * w01 + c11 * w11;
				if (distFront <= SiaGlacierConfig.PROGLACIAL_MAX_BLOCKS) {
					SiaProglacialEvaluator.evaluateProglacialWaterColumn(
							field, wx, wz, Math.max(2.0f, distFront), bestLakeW, bedInterp, 16.0f, out
					);
				}
			}
			return;
		}

		if (hRaw <= 0.25f) {
			return;
		}

		// Przypadek C: Gładki trzon lodowca i ściśle monotonicznie wygaszane czoło lądowe (bez uwypukleń nad pagórkami)
		long worldSeed = field.worldSeed;
		boolean allIceCorners = h00 > 0.0f && h10 > 0.0f && h01 > 0.0f && h11 > 0.0f;
		float lakeLock = isOverLake ? 1.0f : WorldgenMath.clamp(calvingBlend * 1.6f, 0.0f, 1.0f);
		float toeFade = (float) Math.pow(WorldgenMath.smoothstep(0.18, 2.45, hRaw), 0.80);
		float effFactor = toeFade + (1.0f - toeFade) * lakeLock;
		float hRender = hRaw * effFactor;
		out.isSnoutEdge = !allIceCorners && !isOverLake && calvingBlend < 0.25f;

		if (hRender < 0.14f) {
			return;
		}

		// Niezmiennicze względem translacji paraboliczne pasma przepływu (ogiwy) i szwy zbiegu sterowane powierzchnią SIA
		// oraz odległością od skalnych ścian doliny (brak pierścieni koncentrycznych przy dużych współrzędnych świata)
		float surfS = hydBedInterp + hRaw;
		float ogiveCoord = surfS * 0.44f + Math.min(28.0f, rockD) * 0.20f;
		double warp = WorldgenMath.fastSin(wx * 0.028 + wz * 0.021 + ((worldSeed >>> 10) & 255)) * 1.15
				+ WorldgenMath.fastCos(wx * 0.019 - wz * 0.031 + ((worldSeed >>> 18) & 255)) * 0.75;
		float ogiveWave = (float) WorldgenMath.fastSin(ogiveCoord * 0.34 + warp);
		out.ogiveWave = ogiveWave;

		// Górna niecka firnowa pozostaje zaśnieżona, a środkowy/dolny jęzor i zaokrąglone czoło odsłaniają czysty lód
		// Płynne C2 wygaszanie śniegu na cienkim lądowym czole (bez twardego progu binarnego powodującego schodki śnieg/lód)
		float snoutSnowFade = computeSnoutSnowFade(isOverLake, calvingBlend, hRaw, zoneVal);
		boolean isFirn = zoneVal >= 0.32f && snoutSnowFade > 0.5f;
		out.isFirnField = isFirn;

		// Gładka górna powierzchnia lodowca (bez mikrozmarszczek i schodkowego szumu)
		// Wewnątrz pełnego lodu używamy bezszwowej interpolacji dwusześciennej Catmull-Rom C1 na siatce smoothSurfPad,
		// eliminującej 8-blokowe kanty dwuliniowe i nadającej śniegowi miękką krzywiznę.
		float topYFloat = hydBedInterp + hRender;
		float surfGradX = ((s10 - s00) * (1.0f - fz) + (s11 - s01) * fz) * SiaGlacierConfig.INV_CELL_SIZE;
		float surfGradZ = ((s01 - s00) * (1.0f - fx) + (s11 - s10) * fx) * SiaGlacierConfig.INV_CELL_SIZE;
		if (allIceCorners && field.smoothSurfPad != null && calvingBlend < 0.70f) {
			float minCornerIce = Math.min(Math.min(h00, h10), Math.min(h01, h11));
			float cubicBlend = (float) WorldgenMath.smoothstep(0.45, 2.40, minCornerIce)
					* (1.0f - (float) WorldgenMath.smoothstep(0.45, 0.70, calvingBlend));
			if (cubicBlend > 0.001f) {
				float bicubicS = SiaBicubicSampler.sampleBicubicSurf(field, gx, gz, fx, fz, s00, s10, s01, s11);
				float targetBicubic = hydBedInterp + (bicubicS - hydBedInterp) * effFactor;
				topYFloat += (targetBicubic - topYFloat) * cubicBlend;
				float bDx = SiaBicubicSampler.sampleBicubicGradX(field, gx, gz, fx, fz);
				float bDz = SiaBicubicSampler.sampleBicubicGradZ(field, gx, gz, fx, fz);
				surfGradX += (bDx - surfGradX) * cubicBlend;
				surfGradZ += (bDz - surfGradZ) * cubicBlend;
			}
		}

		// Wieloskalowe falowanie powierzchni lodowca (kopuły i niecki lodowe + poprzeczne fale ciśnieniowe ogiwów):
		// wspólne i identyczne dla śniegu ORAZ nagiego lodu — obie warstwy wyginają się razem bez skoków wysokości!
		float swellCrestSignal = 0.0f;
		float appliedReliefOut = 0.0f;
		if (hRender >= 2.4f) {
			float swellMask = (float) WorldgenMath.smootherstep(2.4, 8.0, hRender)
					* (1.0f - (float) WorldgenMath.smootherstep(0.35, 0.70, calvingBlend));
			if (swellMask > 0.01f) {
				float reliefOut = computeGlacialRelief(wx, wz, worldSeed, ogiveWave, strainVal, swellMask);
				float minSafeReliefY = computeSafeLakeFloor(
						bedInterp, 1.25f, bestLakeW, lakeWeight,
						anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f
				);
				float prevTop = topYFloat;
				topYFloat = Math.max(minSafeReliefY, topYFloat + reliefOut);
				appliedReliefOut = topYFloat - prevTop;
				swellCrestSignal = computeSwellCrestSignal(wx, wz, worldSeed);
			}
		}

		// Czoło wyższego lodowca B nasuwającego się na niższy lodowiec A — rzeźbione w stylu klifów cielenia nad wodą
		// (zatoki i żebra seraków, ząbkowana korona, podcięcie przy styku z lodowcem A, pionowe szczeliny oraz przewieszki).
		boolean isThrustCliff = false;
		boolean isThrustPrecipice = false;
		boolean isThrustFlute = false;
		boolean isThrustCrack = false;
		boolean isThrustOverhang = false;
		int thrustOverhangBotY = Integer.MIN_VALUE;
		int thrustRefBaseY = Integer.MIN_VALUE;
		float thrustShoulderSnowFade = 1.0f;
		float ostaniecSnowFactor = 1.0f;
		float plateauTopMask = 0.0f;
		float rawCollIntVal = 0.0f;
		float rawCollSideVal = 0.0f;
		int pillarWallIntensity = 0;
		float minSafeCrevY = computeSafeLakeFloor(
				bedInterp, 1.5f, bestLakeW, lakeWeight,
				anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.5f
		);
		if (SiaGlacierConfig.ENABLE_GLACIER_COLLISIONS
				&& field.collisionIntensity != null && field.collisionSide != null
				&& calvingBlend < 0.40f && hRender >= 4.0f) {
			float rawCollInt = (field.collisionIntensity[idx00] * w00 + field.collisionIntensity[idx10] * w10
					+ field.collisionIntensity[idx01] * w01 + field.collisionIntensity[idx11] * w11) * 0.01f;
			rawCollIntVal = rawCollInt;
			rawCollSideVal = (field.collisionSide[idx00] * w00 + field.collisionSide[idx10] * w10
					+ field.collisionSide[idx01] * w01 + field.collisionSide[idx11] * w11) * 0.01f;
			float collInt = rawCollInt
					* (1.0f - (float) WorldgenMath.smoothstep(0.10, 0.38, calvingBlend))
					* (float) WorldgenMath.smoothstep(1.8, 3.2, hRender);
			if (collInt > 0.02f) {
				float cs00 = field.collisionSide[idx00];
				float cs10 = field.collisionSide[idx10];
				float cs01 = field.collisionSide[idx01];
				float cs11 = field.collisionSide[idx11];
				float collSide = (cs00 * w00 + cs10 * w10 + cs01 * w01 + cs11 * w11) * 0.01f;
				float sideGradX = ((cs10 - cs00) * (1.0f - fz) + (cs11 - cs01) * fz);
				float sideGradZ = ((cs01 - cs00) * (1.0f - fx) + (cs11 - cs10) * fx);
				float sgLen = WorldgenMath.fastHypot(sideGradX, sideGradZ);
				float windFacing = sgLen > 0.002f ? (float) ((sideGradX * field.windX + sideGradZ * field.windZ) / sgLen) : 0.0f;

				double cMacro = WorldgenMath.fastSin(wx * 0.062 + wz * 0.052 + ((worldSeed >>> 9) & 255)) * 0.042
						+ WorldgenMath.fastCos(wx * 0.044 - wz * 0.066 + ((worldSeed >>> 19) & 255)) * 0.028;
				double cScA = WorldgenMath.fastSin(wx * 0.115 + wz * 0.095 + ((worldSeed >>> 8) & 255));
				double cScB = WorldgenMath.fastCos(wx * 0.082 - wz * 0.125 + ((worldSeed >>> 16) & 255));
				double cAbsScallop = Math.abs(cScA * 0.64 + cScB * 0.36);
				double cFlute = WorldgenMath.fastSin(worldWaveA * 1.85 + ((worldSeed >>> 7) & 255)) * 0.038
						+ WorldgenMath.fastCos(worldWaveB * 2.95 - ((worldSeed >>> 15) & 255)) * 0.022;
				float cScallopShift = (float) ((cAbsScallop - 0.40) * 0.085 + cFlute * 0.70);
				float thrustRibFactor = WorldgenMath.clamp((float) ((0.40 - cAbsScallop) * 2.2 - cFlute * 8.0), -1.0f, 1.0f);

				double cCrackRidge = WorldgenMath.sampleVoronoiRidge(wx * (1.0 / 24.0), wz * (1.0 / 24.0), worldSeed ^ 0x7C011D51AL);
				double cCrackGateWave = WorldgenMath.fastSin(wx * 0.041 - wz * 0.035 + ((worldSeed >>> 23) & 255)) * 0.62
						+ WorldgenMath.fastCos(wx * 0.027 + wz * 0.047 + ((worldSeed >>> 12) & 255)) * 0.38;
				float cCrackGate = (float) WorldgenMath.smoothstep(-0.18, 0.35, cCrackGateWave);
				float cCrackWidthT = (float) WorldgenMath.smoothstep(0.22, 0.78,
						WorldgenMath.fbm2D(wx * 0.024, wz * 0.024, worldSeed ^ 0x7C011D51L, 2));
				float cCrackDepthT = (float) WorldgenMath.smoothstep(0.18, 0.82,
						WorldgenMath.fbm2D(wx * 0.020, wz * 0.020, worldSeed ^ 0x39A17F4CL, 2));
				double cCrackMaxRidge = 0.075 + 0.135 * (cCrackWidthT * cCrackWidthT);
				float cCrackNotch = (cCrackRidge < cCrackMaxRidge && cCrackGate > 0.05f)
						? (float) ((1.0 - cCrackRidge / cCrackMaxRidge) * (0.045 + 0.065 * cCrackDepthT) * cCrackGate)
						: 0.0f;
				float rawWallH = collInt * 17.5f;
				float cornerSmooth = (float) WorldgenMath.smoothstep(2.6, 6.8, rawWallH);
				float cliffThreshold = 0.085f + (float) cMacro * (0.45f + 0.55f * cornerSmooth)
						+ (cScallopShift + cCrackNotch) * cornerSmooth;
				float distIntoCliff = collSide - cliffThreshold;

				float effectiveWallH = rawWallH * (float) WorldgenMath.smootherstep(1.8, 4.8, rawWallH);
				if (effectiveWallH > 0.05f) {
					float preThrustTopY = topYFloat;
					int thrustBaseY = Math.max((int) Math.floor(bedInterp) + 2, Math.round(preThrustTopY));

					float tipSoft = (float) WorldgenMath.smootherstep(3.2, 0.8, effectiveWallH);
					float stepHalfW = 0.004f + tipSoft * 0.009f;
					float cliffRise = (float) WorldgenMath.smootherstep(-stepHalfW, stepHalfW, distIntoCliff);
					float uplift = cliffRise * effectiveWallH;

					if (distIntoCliff >= 0.0f && effectiveWallH >= 3.2f) {
						if (distIntoCliff < 0.085f) {
							float rimSpan = 0.068f + Math.max(0.0f, windFacing) * 0.017f;
							if (distIntoCliff < rimSpan) {
								float edgeT = 1.0f - WorldgenMath.clamp(distIntoCliff / rimSpan, 0.0f, 1.0f);
								float crownFade = cliffRise * (float) WorldgenMath.smoothstep(0.0, 0.018, distIntoCliff);
								float windBevelExtra = Math.max(0.0f, windFacing) * 1.15f;
								float crownDrop = (Math.min(1.0f, effectiveWallH * 0.10f) + windBevelExtra)
										* edgeT * edgeT * (1.25f - 0.25f * edgeT) * crownFade;
								double bevelWave = WorldgenMath.fastSin(wx * 0.08 + wz * 0.06 + ((worldSeed >>> 11) & 255)) * 0.16 * edgeT * crownFade;
								uplift = Math.max(0.0f, uplift - crownDrop + (float) bevelWave);
							}
						}
						// Ząbkowane zęby seraków na koronie czoła lodowca B
						float seracEnv = (1.0f - (float) WorldgenMath.smoothstep(0.035, 0.095, distIntoCliff))
								* cliffRise
								* (float) WorldgenMath.smoothstep(4.5, 10.0, effectiveWallH);
						if (seracEnv > 0.01f) {
							double serA = WorldgenMath.fastSin(wx * 0.145 + wz * 0.118 + ((worldSeed >>> 12) & 255));
							double serB = WorldgenMath.fastCos(wx * 0.095 - wz * 0.165 + ((worldSeed >>> 20) & 255));
							float seracDelta = (float) (serA * 0.62 + serB * 0.38) * 1.85f * seracEnv;
							uplift = Math.max(0.0f, uplift + seracDelta);
						}
						if (cCrackRidge < cCrackMaxRidge && cCrackGate > 0.14f && distIntoCliff < 0.095f && effectiveWallH >= 3.8f) {
							float crackCenter = (float) WorldgenMath.smoothstep(cCrackMaxRidge, 0.015, cCrackRidge);
							float depthFade = 1.0f - (float) WorldgenMath.smoothstep(0.020, 0.095, distIntoCliff);
							float crackStrength = crackCenter * depthFade * cCrackGate;
							if (crackStrength > 0.16f) {
								float targetFrac = 0.22f + 0.64f * (float) Math.sqrt(cCrackDepthT);
								float cut = crackStrength * Math.min(effectiveWallH * 0.90f, Math.max(2.4f, effectiveWallH * targetFrac));
								if (cut > 0.45f) {
									uplift = Math.max(0.0f, uplift - cut);
									isThrustCrack = cut >= 0.55f || (cCrackRidge < cCrackMaxRidge * 0.72 && depthFade * cCrackGate > 0.38f);
								}
							}
						}
					}
					if (distIntoCliff < stepHalfW && distIntoCliff > -0.055f && effectiveWallH >= 3.0f) {
						float footT = (float) WorldgenMath.smootherstep(-0.055, -0.004, distIntoCliff) * (1.0f - cliffRise);
						double footWave = 0.68 + 0.32 * WorldgenMath.fastSin(wx * 0.13 - wz * 0.11 + ((worldSeed >>> 5) & 255));
						uplift += (float) (footT * footWave) * Math.min(0.65f, effectiveWallH * 0.06f);
					}

					if (distIntoCliff >= -0.005f) {
						plateauTopMask = cliffRise
								* (float) WorldgenMath.smoothstep(0.06, 0.16, distIntoCliff)
								* (float) WorldgenMath.smoothstep(2.4, 4.8, effectiveWallH);
						topYFloat += uplift - 0.88f * plateauTopMask * appliedReliefOut;
						isThrustCliff = effectiveWallH >= 1.6f && (distIntoCliff < 0.105f || cliffRise < 0.992f);
						isThrustPrecipice = effectiveWallH >= 2.0f && (distIntoCliff < 0.068f || cliffRise < 0.985f || isThrustCrack);
						isThrustFlute = isThrustCliff && (thrustRibFactor < -0.15f || cFlute > 0.010 || isThrustCrack);
						float shoulderSpan = 0.110f + Math.max(0.0f, windFacing) * 0.045f;
						if (effectiveWallH >= 1.6f && (distIntoCliff < shoulderSpan || cliffRise < 0.985f)) {
							thrustShoulderSnowFade = cliffRise < 0.96f
									? 0.0f
									: (float) WorldgenMath.smoothstep(0.055, shoulderSpan, distIntoCliff);
						}
						if (isThrustCliff && effectiveWallH >= 3.2f) {
							SiaCliffProfile3D.populateThrustCliffParams(
									wx, wz, distIntoCliff, effectiveWallH, cFlute, thrustRibFactor, isThrustCrack, worldSeed, out
							);
							thrustRefBaseY = thrustBaseY;
						}
					} else if (effectiveWallH >= 6.0f && distIntoCliff * (4.0f * SiaGlacierConfig.CELL_SIZE) >= -2.15f) {
						SiaCliffProfile3D.populateThrustCliffParams(
								wx, wz, distIntoCliff, effectiveWallH, cFlute, thrustRibFactor, false, worldSeed, out
						);
						float overhangTopF = preThrustTopY + effectiveWallH * 0.90f - Math.max(0.0f, -out.cliffFrontSigned) * 0.22f;
						int overhangIceTop = (int) Math.floor(overhangTopF);
						int ohBotY = SiaCliffProfile3D.findForwardOverhangBottomY(
								wx, wz, thrustBaseY, overhangIceTop, out, worldSeed
						);
						if (ohBotY != Integer.MIN_VALUE) {
							isThrustOverhang = true;
							isThrustCliff = true;
							isThrustPrecipice = true;
							thrustOverhangBotY = ohBotY;
							thrustRefBaseY = thrustBaseY;
							topYFloat = overhangTopF;
						} else {
							out.cliffFrontSigned = 0.0f;
							out.cliffWallFade = 0.0f;
							out.cliffUndercutDepth = 0.0f;
							out.cliffOverhangReach = 0.0f;
							topYFloat += uplift;
						}
					} else {
						topYFloat += uplift;
						// Wywiana niecka od strony nawietrznej oraz zaspa zawietrzna u podnóża płaskowyżu/ostańca
						if (distIntoCliff > -0.36f && effectiveWallH >= 3.2f) {
							float ring = (float) (WorldgenMath.smoothstep(-0.36, -0.12, distIntoCliff)
									* WorldgenMath.smoothstep(0.0, -0.10, distIntoCliff));
							if (windFacing > 0.08f) {
								float scour = 0.90f * windFacing * ring;
								topYFloat = Math.max(bedInterp + 1.5f, topYFloat - scour);
								ostaniecSnowFactor = Math.min(ostaniecSnowFactor, 1.0f - 0.78f * windFacing * ring);
							} else if (windFacing < -0.08f) {
								topYFloat += 0.85f * (-windFacing) * ring;
							}
						}
					}
				}
			}
		}

		// Rzadkie, wywiane przez wiatr ostańce z niebieskiego lodu (asymetryczne profile, żłobienia + niecka/ogon)
		float nearClusterSignal = rawCollIntVal;
		float surfaceLakeCalvEnv = computeLakeAndCalvingSurfaceEnv(topYFloat, bestLakeW, lakeWeight, calvingBlend);
		if (SiaGlacierConfig.ENABLE_GLACIER_COLLISIONS && nearClusterSignal > 0.02f && surfaceLakeCalvEnv > 0.02f
				&& hRender >= 3.8f && rockD >= 6.0f
				&& !isThrustCliff && !isThrustOverhang && plateauTopMask < 0.04f) {
			float floorSlope = WorldgenMath.fastHypot(surfGradX, surfGradZ);
			if (floorSlope < 0.44f) {
				float clusterMask = (float) WorldgenMath.smoothstep(0.02, 0.12, nearClusterSignal) * surfaceLakeCalvEnv;
				out.crevasseCutScratch = 0.0f;
				out.crevasseLipFadeScratch = 1.0f;
				float pillarLift = sampleWindErodedPillarField(wx, wz, worldSeed, (float) field.windX, (float) field.windZ, out) * clusterMask;
				if (pillarLift >= 1.5f) {
					thrustRefBaseY = Math.max((int) Math.floor(bedInterp) + 2, Math.round(topYFloat));
					topYFloat += pillarLift;
					isThrustCliff = true;
					isThrustPrecipice = true;
					pillarWallIntensity = Math.min(100, Math.round(pillarLift * 8.5f));
				} else if (Math.abs(out.crevasseCutScratch) > 0.01f || out.crevasseLipFadeScratch < 0.99f) {
					float scourDelta = out.crevasseCutScratch * clusterMask;
					if (scourDelta < 0.0f) {
						topYFloat = Math.max(bedInterp + 1.5f, topYFloat + scourDelta);
					} else if (scourDelta > 0.0f) {
						topYFloat += scourDelta;
					}
					ostaniecSnowFactor = Math.min(ostaniecSnowFactor, 1.0f - (1.0f - out.crevasseLipFadeScratch) * clusterMask);
				}
			}
		}

		// Ciągłe, proporcjonalne do wysokości wyoblenie korony lodowca za ścianą cielenia (100% bezszwowe z Przypadkiem A)
		if (hRender > 2.5f && (field.cliffBackDist[idx00] < 36 || field.cliffBackDist[idx10] < 36
				|| field.cliffBackDist[idx01] < 36 || field.cliffBackDist[idx11] < 36)) {
			float crownBackThreshold = SiaCliffColumnEvaluator.computeCrownBackThreshold(wx, wz, anyImpounded, worldSeed);
			float distBackBroad = SiaBicubicSampler.sampleCliffBackDist(
					field, idx00, idx10, idx01, idx11, w00, w10, w01, w11, crownBackThreshold
			);
			float broadCrownDrop = SiaBicubicSampler.computeCliffCrownBroadDrop(
					distBackBroad, Math.max(0.0f, hRender - 1.5f), wx, wz, worldSeed
			);
			if (broadCrownDrop > 0.005f) {
				float safeCrownFloor = computeSafeLakeFloor(
						bedInterp, 1.5f, bestLakeW, lakeWeight,
						anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 4.0f
				);
				topYFloat = Math.max(safeCrownFloor, topYFloat - broadCrownDrop);
			}
		}

		// Pęknięcia i szczeliny poza klifami nad jeziorem oraz poza mocnymi stokami (ściany płaskowyżów zostają nacinane)
		boolean isCrevasse = isThrustCrack;
		float crevasseLipFade = 1.0f;
		float appliedCrackCut = 0.0f;
		float surfSlopeMag = WorldgenMath.fastHypot(surfGradX, surfGradZ);
		if (hRender >= 2.8f && surfSlopeMag < 0.42f && topYFloat > minSafeCrevY + 0.35f) {
			float preCrevTopY = topYFloat;
			float maxSafeCut = Math.max(0.0f, topYFloat - minSafeCrevY);
			float thickScale = (float) WorldgenMath.smoothstep(2.8, 10.5, hRender);
			boolean hitCliffWall = false;
			int gorgeWallBaseY = Math.round(minSafeCrevY);
			float crackCut = 0.0f;

			// 1. Pęknięcia napięciowe równoległe za ścianą cielenia — wąskie/umiarkowane, bez wielkich zapadlisk przy krawędzi klifu
			if (calvingBlend >= 0.14f) {
				float distBack = SiaBicubicSampler.sampleCliffBackDist(
						field, idx00, idx10, idx01, idx11, w00, w10, w01, w11, 0.45f
				);
				if (distBack > 5.0f && distBack < 38.0f) {
					double backWarp = WorldgenMath.fastSin(wx * 0.045 + wz * 0.039 + ((worldSeed >>> 7) & 255)) * 1.10
							+ WorldgenMath.fastCos(wx * 0.031 - wz * 0.048 + ((worldSeed >>> 17) & 255)) * 0.65
							+ (WorldgenMath.fbm2D(wx * 0.08, wz * 0.08, worldSeed ^ 0x62A9D143L, 2) - 0.5) * 1.3;
					float uBack = distBack + (float) backWarp;
					float d1 = Math.abs(uBack - 12.0f);
					float d2 = Math.abs(uBack - 23.5f);
					float d3 = Math.abs(uBack - 34.5f);
					float bDist = Math.min(d1, Math.min(d2, d3));
					int slotId = d1 <= d2 && d1 <= d3 ? 1 : (d2 <= d3 ? 2 : 3);
					long bHash = WorldgenMath.mix64(worldSeed ^ (slotId * 0x517CC1B727220A95L));
					float wNoise = (float) WorldgenMath.fbm2D(wx * 0.024, wz * 0.024, bHash ^ 0x1B873593L, 2);
					float dNoise = (float) WorldgenMath.fbm2D(wx * 0.020, wz * 0.020, bHash ^ 0x85EBCA6BL, 2);
					float eNoise = (float) WorldgenMath.fbm2D(wx * 0.017, wz * 0.017, bHash ^ 0xC2B2AE35L, 2);
					float widthT = (float) WorldgenMath.smoothstep(0.24, 0.76, wNoise);
					float depthT = (float) Math.sqrt(WorldgenMath.smoothstep(0.20, 0.80, dNoise));
					float elevT = (float) WorldgenMath.smoothstep(0.22, 0.78, eNoise);
					float halfW = 0.72f + 1.08f * (widthT * widthT);
					if (bDist < halfW) {
						double bAlong1 = WorldgenMath.fastSin(wx * 0.042 + wz * 0.038 + (bHash & 1023L) * 0.01);
						double bAlong2 = WorldgenMath.fastCos(wx * 0.025 - wz * 0.049 + ((bHash >>> 12) & 1023L) * 0.01);
						float bLenEnv = (float) WorldgenMath.smoothstep(0.20, 0.66, bAlong1 * 0.62 + bAlong2 * 0.38);
						float bCalvEnv = (float) WorldgenMath.smoothstep(0.14, 0.45, calvingBlend);
						float bDistBackEnv = (float) WorldgenMath.smoothstep(5.0, 8.5, distBack);
						float bSlopeEnv = 1.0f - (float) WorldgenMath.smoothstep(0.24, 0.42, surfSlopeMag);
						float bStrength = bLenEnv * bCalvEnv * bDistBackEnv * bSlopeEnv * (0.65f + 0.35f * thickScale);
						if (bStrength > 0.22f) {
							float bRamp = (float) WorldgenMath.smootherstep(0.22, 0.48, bStrength);
							float u = bDist / halfW;
							float vProfile = steepFracturedProfile(u, wx, wz, bHash);
							float shallowTarget = Math.min(maxSafeCut * 0.42f, 1.8f + hRender * 0.14f);
							float deepTarget = Math.min(maxSafeCut * (0.34f + 0.22f * elevT), 6.5f + hRender * 0.14f);
							float targetDepth = shallowTarget + (deepTarget - shallowTarget) * depthT;
							float cut = vProfile * targetDepth * bStrength * bRamp;
							if (cut > crackCut) {
								crackCut = cut;
								gorgeWallBaseY = Math.round(preCrevTopY - targetDepth);
							}
							float lipFade = 1.0f - (float) WorldgenMath.smoothstep(halfW, halfW * 0.72f, bDist) * 0.85f * bStrength * bRamp;
							crevasseLipFade = Math.min(crevasseLipFade, lipFade);
							if (cut >= 0.55f) {
								isCrevasse = true;
								hitCliffWall = cut >= 1.25f;
							}
						}
					}
				}
			}

			// 2–4. Szczeliny napięciowe, rysy Voronoi oraz kaniony lodowcowe — wygaszane płynnie wyłącznie na klifach i cienkim lodzie nad wodą
			float crevSurfaceEnv = computeLakeAndCalvingSurfaceEnv(preCrevTopY, bestLakeW, lakeWeight, calvingBlend);
			if (crevSurfaceEnv > 0.02f) {
				out.crevasseCutScratch = crackCut;
				out.crevasseLipFadeScratch = crevasseLipFade;
				out.crevasseHitWallScratch = hitCliffWall;
				out.crevasseWallBaseYScratch = gorgeWallBaseY;
				if (evalSharedCrevassesRiftsAndCanyons(
						wx, wz, worldSeed, preCrevTopY, hRender, rockD, strainVal,
						surfGradX, surfGradZ, true, warp, minSafeCrevY, thickScale, crevSurfaceEnv, out
				)) {
					isCrevasse = true;
				}
				crackCut = out.crevasseCutScratch;
				crevasseLipFade = out.crevasseLipFadeScratch;
				hitCliffWall = out.crevasseHitWallScratch;
				gorgeWallBaseY = out.crevasseWallBaseYScratch;
			}

			if (crackCut > 0.01f) {
				float actualCut = Math.min(maxSafeCut, crackCut);
				appliedCrackCut = actualCut;
				topYFloat -= actualCut;
				if (isThrustOverhang && actualCut >= 1.20f) {
					isThrustOverhang = false;
					thrustOverhangBotY = Integer.MIN_VALUE;
				}
				if (hitCliffWall && actualCut >= 1.35f) {
					isThrustCliff = true;
					isThrustPrecipice = true;
					out.cliffWallFade = 0.0f;
					out.cliffFrontSigned = 0.0f;
					thrustRefBaseY = Math.min(
							thrustRefBaseY == Integer.MIN_VALUE ? Integer.MAX_VALUE : thrustRefBaseY,
							gorgeWallBaseY
					);
					pillarWallIntensity = Math.max(pillarWallIntensity, Math.min(100, Math.round(actualCut * 8.0f)));
				}
			}
		}

		// Ciągła maska pokrywy śnieżnej z szerokim, nawiewowym pasem przejścia i wiatrowym wywiewaniem śniegu z wypukłych grzbietów
		float snowSignal = zoneVal
				+ ogiveWave * 0.10f
				- swellCrestSignal * 0.14f
				- strainVal * 0.14f
				+ plateauTopMask * 0.38f
				+ computeSnowPatch(wx, wz, worldSeed);
		float snowCover = (isCrevasse || isThrustPrecipice) ? 0.0f
				: (float) WorldgenMath.smoothstep(-0.22, 0.16, snowSignal)
						* crevasseLipFade * thrustShoulderSnowFade * snoutSnowFade * ostaniecSnowFactor;
		boolean hasSurfaceSnow = !isCrevasse && !isThrustPrecipice && snowCover >= SiaGlacierConfig.SNOW_LAYER_FULL_COVER;
		boolean hasSnowLayer = !isCrevasse && !isThrustPrecipice && (!isThrustCliff || hasSurfaceSnow)
				&& snowCover >= SiaGlacierConfig.SNOW_LAYER_MIN_COVER;
		out.snowCover = snowCover;
		out.hasSnowLayer = hasSnowLayer;
		out.hasSnowSurface = hasSurfaceSnow;

		// Zapamiętaj bazową wysokość rdzenia lodu PRZED dodaniem zasp śnieżnych (zaspy należą wyłącznie do warstwy śniegu)
		float iceSurfaceBaseY = topYFloat;

		// Wyraziste, wyśrodkowane wokół 0 zaspy śnieżne, niecki wywiewania i sastrugi na zaśnieżonej powierzchni:
		// brak dodatniego przesunięcia poziomu względem nagiego lodu + gładkie wygaszanie C2 na granicy śnieg/lód.
		if (hasSurfaceSnow && !isCrevasse && !isThrustCliff && calvingBlend < 0.55f && hRender >= 2.4f) {
			float slopeMagDrift = WorldgenMath.fastHypot(surfGradX, surfGradZ);
			float flatMask = 1.0f - (float) WorldgenMath.smoothstep(0.42, 0.82, slopeMagDrift);
			float driftAmp = flatMask
					* (float) WorldgenMath.smootherstep(0.45, 0.96, snowCover)
					* crevasseLipFade
					* (float) WorldgenMath.smootherstep(2.4, 6.5, hRender)
					* (1.0f - (float) WorldgenMath.smoothstep(0.25, 0.55, calvingBlend))
					* (1.0f - 0.86f * plateauTopMask);
			if (driftAmp > 0.01f) {
				double alongW = wx * field.windX + wz * field.windZ;
				double acrossW = -wx * field.windZ + wz * field.windX;

				double driftCluster = 0.5 + 0.5 * WorldgenMath.fastSin(alongW * 0.020 + WorldgenMath.fastSin(acrossW * 0.026 + ((worldSeed >>> 11) & 255)) * 1.35 + ((worldSeed >>> 3) & 255));
				double crossBank = 0.5 + 0.5 * WorldgenMath.fastCos(acrossW * 0.032 + WorldgenMath.fastSin(alongW * 0.018) * 1.10 + ((worldSeed >>> 21) & 255));
				float clusterMask = (float) WorldgenMath.smoothstep(0.16, 0.74, driftCluster * 0.58 + crossBank * 0.42);

				// Duże, łukowate wydmy i wały nawiewowe z wyraźnym profilem nawietrzny/zawietrzny oraz nieckami wywiewania
				double dunePhase = alongW * 0.082 + WorldgenMath.fastSin(acrossW * 0.044 + ((worldSeed >>> 13) & 255)) * 1.80 + ((worldSeed >>> 25) & 255);
				double duneSkew = 0.5 + 0.5 * WorldgenMath.fastSin(dunePhase + 0.62 * WorldgenMath.fastSin(dunePhase));
				double duneShape = Math.pow(duneSkew, 1.28);
				double troughShape = Math.pow(1.0 - duneSkew, 1.65);
				double lobeMask = 0.5 + 0.5 * WorldgenMath.fastSin(acrossW * 0.058 - alongW * 0.016 + ((worldSeed >>> 29) & 255));
				float bigDrift = (float) (duneShape * (0.58 + 0.42 * lobeMask) * clusterMask);
				float scourTrough = (float) (troughShape * (0.50 + 0.50 * (1.0 - lobeMask)) * clusterMask);

				// Wyraźne, podłużne grzbiety sastrugów wiatrowych (długość fali ~16-20b -> zachowują ostrość po wygładzaniu warstw)
				double sastrugiPatch = 0.35 + 0.65 * (0.5 + 0.5 * WorldgenMath.fastCos(acrossW * 0.041 + alongW * 0.025 + ((worldSeed >>> 16) & 255)));
				double sastrugiPhase = alongW * 0.175 + WorldgenMath.fastSin(acrossW * 0.095 + ((worldSeed >>> 8) & 255)) * 1.25;
				double sastrugiWave = 0.5 + 0.5 * WorldgenMath.fastSin(sastrugiPhase + 0.55 * WorldgenMath.fastSin(sastrugiPhase));
				float fineSastrugi = (float) ((sastrugiWave * sastrugiWave - 0.32) * sastrugiPatch) * 0.85f;

				float wallShelter = (float) (WorldgenMath.smoothstep(4.0, 12.0, rockD) * (1.0 - WorldgenMath.smoothstep(20.0, 40.0, rockD)));
				float driftDelta = (bigDrift * (1.80f + wallShelter * 0.95f) - scourTrough * 1.25f + fineSastrugi) * driftAmp;
				float minSafeDriftY = computeSafeLakeFloor(
						bedInterp, 1.25f, bestLakeW, lakeWeight,
						anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f
				);
				topYFloat = Math.max(minSafeDriftY, topYFloat + driftDelta);
			}
		}

		// Subtelny organiczny mikro-relief ablacyjny na nagim lodzie (dodany NA wspólne falowanie glacialRelief,
		// dzięki czemu nagi lód wygina się płynnie razem ze śniegiem bez skoków i schodów na granicy)
		float bareWeight = 1.0f - (float) WorldgenMath.smootherstep(0.05, 0.45, snowCover);
		float crackRimSuppression = 1.0f - (float) WorldgenMath.smoothstep(0.15, 0.95, appliedCrackCut);
		if (bareWeight > 0.01f && !isCrevasse && !isThrustCliff && crackRimSuppression > 0.01f && hRender >= 2.5f) {
			float hummock = computeBareIceHummock(wx, wz, worldSeed);
			float reliefAmp = bareWeight * crackRimSuppression
					* (float) WorldgenMath.smootherstep(2.5, 6.5, hRender) * (1.0f - 0.85f * plateauTopMask);
			float minSafeBareY = computeSafeLakeFloor(
					bedInterp, 1.25f, bestLakeW, lakeWeight,
					anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f
			);
			topYFloat = Math.max(minSafeBareY, topYFloat + hummock * reliefAmp);
			iceSurfaceBaseY = Math.max(minSafeBareY, iceSurfaceBaseY + hummock * reliefAmp);
		}
		int topY;
		int snowLayers;
		float iceCoreTopYFloat;
		int iceCoreTopY;
		if (hasSnowLayer) {
			// Warstwa śniegu leży zawsze >= poziomu nagiego lodu (Math.floor(topYFloat)); w etapie post-processingu
			// może delikatnie wejść na 2-3 bloki nagiego lodu i zejść płynnie warstwami 1..7 do jego wysokości
			float minSafeSnowY = computeSafeLakeFloor(
					bedInterp, 1.0f, bestLakeW, lakeWeight,
					anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f
			);
			topYFloat = Math.max(minSafeSnowY, topYFloat);
			int totalEighths = Math.round(topYFloat * 8.0f);
			topY = Math.floorDiv(totalEighths, 8);
			snowLayers = totalEighths - topY * 8;

			// Niezależna górna powierzchnia warstwy lodu: łagodne pogłębianie czapy śnieżnej od 1 bloku na skraju do 2.35..2.80 w głębi
			float depthRamp = (float) WorldgenMath.smoothstep(SiaGlacierConfig.SNOW_LAYER_MIN_COVER, 0.72, snowCover);
			float baseSnowDepth = 1.0f + depthRamp * (1.35f + (zoneVal >= 0.32f ? 0.45f : 0.0f));
			float rawIceF = Math.min(topYFloat - 1.0f, iceSurfaceBaseY - baseSnowDepth);
			float minIceF = Math.min(topY - 1.0f, bedInterp - 1.0f);
			iceCoreTopYFloat = Math.max(minIceF, rawIceF);
			iceCoreTopY = Math.min(topY - 1, (int) Math.floor(iceCoreTopYFloat));
		} else {
			topY = (int) Math.floor(topYFloat);
			snowLayers = 0;
			iceCoreTopYFloat = topYFloat;
			iceCoreTopY = topY;
		}

		int iceBottomY = (int) Math.floor(bedInterp) - 1;
		if (isThrustOverhang) {
			iceBottomY = thrustOverhangBotY;
		} else if (isOverLake && bestLakeW != SiaGlacierConfig.UNSET_LAKE) {
			float cliffThresh = SiaCliffColumnEvaluator.computeCliffThreshold(wx, wz, anyImpounded, worldSeed);
			float distBack = SiaBicubicSampler.sampleCliffBackDist(
					field, idx00, idx10, idx01, idx11, w00, w10, w01, w11, cliffThresh
			);
			int keelBotY = SiaBicubicSampler.computeUnderwaterKeelBottomY(wx, wz, bestLakeW, distBack, worldSeed);
			if (keelBotY > iceBottomY) {
				iceBottomY = keelBotY;
			}
		}

		out.hasIce = true;
		out.isSheerCliff = false;
		out.isCliffOverhang = isThrustOverhang;
		out.isThrustCliff = isThrustCliff;
		out.isFluteRecess = isThrustFlute;
		out.isCrevasse = isCrevasse;
		out.cliffRefBaseY = thrustRefBaseY;
		out.isBergschrund = false;
		out.isIcefall = false;
		out.isMeltChannel = false;
		out.isMoraineStreak = false;
		out.rawThickness = hRaw;
		out.renderThickness = hRender;
		out.topYFloat = topYFloat;
		out.iceTopY = topY;
		out.iceCoreTopYFloat = iceCoreTopYFloat;
		out.iceCoreTopY = iceCoreTopY;
		out.iceBottomY = iceBottomY;
		out.snowCapLayers = snowLayers;
		out.wallIntensity = (byte) Math.min(100, Math.max(8, Math.max(Math.round(hRender * 3.0f), pillarWallIntensity)));
	}

	/**
	 * Wyznacza deterministycznie 1–3 wywiane przez wiatr ostańce z niebieskiego i zbitego lodu przy klastrach
	 * płaskowyżów (aerodynamiczny obrys wzdłuż wektora wiatru, pochylona wywiana korona, żłobienia boczne
	 * oraz wywiana niecka od strony nawietrznej i zawietrzny ogon nawiewowy).
	 */
	private static float sampleWindErodedPillarField(
			int wx,
			int wz,
			long worldSeed,
			float windX,
			float windZ,
			SiaColumnSample out
	) {
		final int GROUP_STEP = 128;
		int gx = Math.floorDiv(wx, GROUP_STEP);
		int gz = Math.floorDiv(wz, GROUP_STEP);
		long gh = WorldgenMath.mix64(worldSeed ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L) ^ 0x1C39177A5L);
		int count = 1 + (int) (Math.abs(gh >>> 8) % 3L); // 1..3 ostańce przy klastrach
		float bestLift = 0.0f;
		float bestScourDelta = 0.0f;
		float minSnowFactor = 1.0f;

		for (int i = 0; i < count; i++) {
			long ph = WorldgenMath.mix64(gh ^ (i * 0x94D049BB133111EBL));
			float cx = gx * GROUP_STEP + 14.0f + (((ph >>> 12) & 255L) / 255.0f) * (GROUP_STEP - 28.0f);
			float cz = gz * GROUP_STEP + 14.0f + (((ph >>> 20) & 255L) / 255.0f) * (GROUP_STEP - 28.0f);
			float r = 1.35f + (((ph >>> 28) & 255L) / 255.0f) * 2.15f;
			float rx = wx - cx;
			float rz = wz - cz;
			float rawDist = WorldgenMath.fastHypot(rx, rz);
			if (rawDist > r * 3.8f) {
				continue;
			}

			float along = rx * windX + rz * windZ;
			float across = -rx * windZ + rz * windX;
			float alongScale = along >= 0.0f ? 1.48f : 0.84f;
			float eX = along / alongScale;
			float eZ = across / 0.88f;
			float eDist = WorldgenMath.fastHypot(eX, eZ);

			double phi = Math.atan2(eZ, eX);
			float p1 = (((ph >>> 36) & 255L) / 255.0f) * (float) (Math.PI * 2.0);
			float p2 = (((ph >>> 44) & 255L) / 255.0f) * (float) (Math.PI * 2.0);
			float angJag = 1.0f
					+ 0.17f * (float) WorldgenMath.fastSin(3.0 * phi + p1)
					+ 0.13f * (float) WorldgenMath.fastCos(5.0 * phi + p2)
					+ 0.10f * ((float) WorldgenMath.fbm2D(wx * 0.22, wz * 0.22, ph, 2) - 0.5f);
			float effR = Math.max(0.70f, r * angJag);
			float dRatio = eDist / effR;

			if (dRatio < 1.0f) {
				float pillarH = 5.5f + (((ph >>> 52) & 255L) / 255.0f) * 9.5f;
				float rise = (float) WorldgenMath.smootherstep(1.0, 0.78, dRatio);
				float windBias = WorldgenMath.clamp(along / Math.max(0.8f, r * 1.25f), -1.0f, 1.0f);
				float windCrownSlope = 0.62f + 0.38f * (0.5f + 0.5f * windBias);
				float windGroove = (float) WorldgenMath.fastSin(across * 1.55 + along * 0.30 + p1) * 0.95f
						* (float) WorldgenMath.smoothstep(0.86, 0.32, dRatio);
				float crownJag = ((float) WorldgenMath.fbm2D(wx * 0.30, wz * 0.30, ph ^ 0x55AA55L, 2) - 0.42f) * 2.6f
						* (float) WorldgenMath.smoothstep(0.82, 0.28, dRatio);
				float lift = Math.max(0.0f, pillarH * rise * windCrownSlope + (windGroove + crownJag) * rise);
				if (lift > bestLift) {
					bestLift = lift;
				}
			} else if (dRatio < 3.4f) {
				if (dRatio < 2.25f && along < r * 0.45f) {
					float moatRing = (float) (WorldgenMath.smoothstep(1.0, 1.25, dRatio)
							* WorldgenMath.smoothstep(2.25, 1.25, dRatio));
					float windwardMask = (float) WorldgenMath.smoothstep(0.45 * r, -0.35 * r, along);
					float moat = -1.35f * moatRing * windwardMask;
					if (moat < bestScourDelta) {
						bestScourDelta = moat;
					}
					minSnowFactor = Math.min(minSnowFactor, 1.0f - 0.85f * moatRing * windwardMask);
				} else if (along > 0.1f * r) {
					float tailAlong = (float) (WorldgenMath.smoothstep(0.95, 1.35, dRatio)
							* WorldgenMath.smoothstep(3.4, 1.4, dRatio));
					float tailLateral = (float) WorldgenMath.smoothstep(r * 1.15f, 0.0f, Math.abs(across));
					float drift = 1.05f * tailAlong * tailLateral;
					if (drift > bestScourDelta && bestScourDelta >= 0.0f) {
						bestScourDelta = drift;
					}
				}
			}
		}
		out.crevasseCutScratch = bestScourDelta;
		out.crevasseLipFadeScratch = minSnowFactor;
		return bestLift;
	}

	/**
	 * Wyznacza ciągłą podłogę bezpieczeństwa powyżej podłoża oraz lustra wody jeziora z płynnym przejściem
	 * względem {@code lakeWeight}, eliminując skoki wysokości na krawędziach komórek {@code 8x8}.
	 */
	private static float computeSafeLakeFloor(
			float bedInterp,
			float bedMargin,
			int bestLakeW,
			float lakeWeight,
			float lakeMargin
	) {
		float bedFloor = bedInterp + bedMargin;
		if (bestLakeW == SiaGlacierConfig.UNSET_LAKE || lakeWeight <= 0.0f) {
			return bedFloor;
		}
		float lakeFloor = bestLakeW + lakeMargin;
		if (lakeFloor <= bedFloor) {
			return bedFloor;
		}
		float blend = (float) WorldgenMath.smoothstep(0.0, 0.30, lakeWeight);
		return bedFloor + (lakeFloor - bedFloor) * blend;
	}

	/**
	 * Zwraca ciągłą obwiednię [0..1] dla szczelin, kanionów i ostańców: wygasza je wyłącznie na czole klifu cielenia
	 * oraz tam, gdzie nad czynnym zbiornikiem wodnym zalega cienka pokrywa lodowa (unikając nagłych ucięć 8x8 i 16x16).
	 */
	private static float computeLakeAndCalvingSurfaceEnv(
			float topYFloat,
			int bestLakeW,
			float lakeWeight,
			float calvingBlend
	) {
		float calvEnv = 1.0f - (float) WorldgenMath.smoothstep(0.02, 0.20, calvingBlend);
		if (calvEnv <= 0.0f) {
			return 0.0f;
		}
		if (bestLakeW == SiaGlacierConfig.UNSET_LAKE || lakeWeight <= 0.0f) {
			return calvEnv;
		}
		float lakeBlend = (float) WorldgenMath.smoothstep(0.0, 0.30, lakeWeight);
		float iceHeightEnv = (float) WorldgenMath.smoothstep(3.0, 6.5, topYFloat - bestLakeW);
		float waterEnv = 1.0f - (1.0f - iceHeightEnv) * lakeBlend;
		return calvEnv * waterEnv;
	}

	static boolean evalSharedCrevassesRiftsAndCanyons(
			int wx,
			int wz,
			long worldSeed,
			float preCrevTopY,
			float hRender,
			float rockD,
			float strainVal,
			float surfGradX,
			float surfGradZ,
			boolean useStrainCrevasses,
			double warp,
			float minSafeCrevY,
			float thickScale,
			float surfaceEnv,
			SiaColumnSample out
	) {
		float slopeMag = WorldgenMath.fastHypot(surfGradX, surfGradZ);
		if (slopeMag >= 0.42f || surfaceEnv <= 0.02f) {
			return false;
		}
		float gentleSlopeEnv = 1.0f - (float) WorldgenMath.smoothstep(0.24, 0.42, slopeMag);
		float maxSafeCut = Math.max(0.0f, preCrevTopY - minSafeCrevY);
		if (maxSafeCut <= 0.35f) {
			return false;
		}
		boolean anyCrevasse = false;

		// Szczeliny w strefach umiarkowanych naprężeń (wygaszone na mocnych stokach)
		if (useStrainCrevasses && strainVal >= 0.24f && slopeMag >= 0.14f) {
				double a1 = wx * 0.028 + wz * 0.021 + ((worldSeed >>> 10) & 255);
				double a2 = wx * 0.019 - wz * 0.031 + ((worldSeed >>> 18) & 255);
				double dwDx = WorldgenMath.fastCos(a1) * (1.15 * 0.028) - WorldgenMath.fastSin(a2) * (0.75 * 0.019);
				double dwDz = WorldgenMath.fastCos(a1) * (1.15 * 0.021) + WorldgenMath.fastSin(a2) * (0.75 * 0.031);
				double phi = preCrevTopY * 0.18 + warp * 0.55 + ((worldSeed >>> 12) & 255);
				double dPhiDx = surfGradX * 0.18 + dwDx * 0.55;
				double dPhiDz = surfGradZ * 0.18 + dwDz * 0.55;
				double gradMag = WorldgenMath.fastHypot(dPhiDx, dPhiDz);
				if (gradMag >= 0.035) {
					double halfSpacing = (Math.PI * 0.5) / gradMag;
					if (halfSpacing >= 6.5) {
						long crevId = Math.round(phi / Math.PI);
						double phaseDist = Math.abs(phi - crevId * Math.PI);
						float distBlocks = (float) (phaseDist / gradMag);
						long cHash = WorldgenMath.mix64(worldSeed ^ (crevId * 0x9E3779B97F4A7C15L));
						float widthVar = ((cHash >>> 24) & 255L) / 255.0f;
						float depthVar = ((cHash >>> 32) & 255L) / 255.0f;
						float cWidthMod = (float) WorldgenMath.smoothstep(0.15, 0.85,
								WorldgenMath.fbm2D(wx * 0.025, wz * 0.025, cHash ^ 0x5B21A409L, 2));
						float maxDist = (1.15f + 2.25f * (widthVar * widthVar)) * (0.68f + 0.56f * cWidthMod);
						if (distBlocks < maxDist) {
							double cAlong1 = WorldgenMath.fastSin(wx * 0.038 - wz * 0.034 + (cHash & 1023L) * 0.01);
							double cAlong2 = WorldgenMath.fastCos(wx * 0.024 + wz * 0.044 + ((cHash >>> 12) & 1023L) * 0.01);
							float lenEnv = (float) WorldgenMath.smoothstep(0.22, 0.72, cAlong1 * 0.62 + cAlong2 * 0.38);
							float strainEnv = (float) WorldgenMath.smoothstep(0.24, 0.56, strainVal);
							float slopeEnv = (float) WorldgenMath.smoothstep(0.14, 0.25, slopeMag) * gentleSlopeEnv;
							float spacingEnv = (float) WorldgenMath.smoothstep(6.5, 9.5, halfSpacing);
							float strength = lenEnv * strainEnv * slopeEnv * spacingEnv * thickScale * surfaceEnv;
							if (strength > 0.06f) {
								float u = distBlocks / maxDist;
								float vProfile = steepFracturedProfile(u, wx, wz, cHash);
								float cDepthMod = (float) WorldgenMath.smoothstep(0.15, 0.85,
										WorldgenMath.fbm2D(wx * 0.021, wz * 0.021, cHash ^ 0x91D3C7EBL, 2));
								float depthScale = (0.42f + 0.88f * (float) Math.sqrt(depthVar)) * (0.68f + 0.52f * cDepthMod);
								float cut = vProfile * (5.2f + hRender * 0.78f) * depthScale * strength;
								if (cut > out.crevasseCutScratch) {
									out.crevasseCutScratch = cut;
									out.crevasseWallBaseYScratch = Math.min(out.crevasseWallBaseYScratch,
											Math.round(preCrevTopY - Math.min(maxSafeCut, cut)));
								}
								float lipFade = 1.0f - (float) WorldgenMath.smoothstep(maxDist, maxDist * 0.70f, distBlocks) * 0.85f * strength;
								out.crevasseLipFadeScratch = Math.min(out.crevasseLipFadeScratch, lipFade);
								if (cut >= 0.55f) {
									anyCrevasse = true;
									if (cut >= 1.25f) {
										out.crevasseHitWallScratch = true;
									}
								}
							}
						}
					}
				}
		}

		// Spójne roje szczelin en-echelon na płaskich i łagodnych polach lodowca (bez 3-ramiennych gwiazd Voronoi i losowych odprysków)
		if (hRender >= 2.8f) {
			float fieldZoneBase = gentleSlopeEnv * surfaceEnv;
			if (fieldZoneBase > 0.05f && evalEnEchelonFieldCrevasses(
					wx, wz, worldSeed, preCrevTopY, maxSafeCut, fieldZoneBase, out
			)) {
				anyCrevasse = true;
			}
		}

		// Rzadkie, główne rysy Voronoi zastępujące szerokie kaniony na grubych, równinnych polach lodowca
		if (hRender >= 3.8f && rockD >= 2.0f) {
			float rareZoneBase = (float) WorldgenMath.smoothstep(3.4, 5.6, hRender) * gentleSlopeEnv * surfaceEnv;
			if (rareZoneBase > 0.05f && evalRareVoronoiCrevasses(
					wx, wz, worldSeed, preCrevTopY, maxSafeCut, rareZoneBase, out
			)) {
				anyCrevasse = true;
			}
		}

		return anyCrevasse;
	}

	private static float steepFracturedProfile(float u, int wx, int wz, long seed) {
		double fJag = (WorldgenMath.fbm2D(wx * 0.14, wz * 0.14, seed ^ 0x93C467E3L, 2) - 0.5) * 0.28
				+ WorldgenMath.fastSin(wx * 0.27 - wz * 0.23 + ((seed >>> 9) & 255)) * 0.08;
		float uc = WorldgenMath.clamp(u + (float) fJag * (0.35f + 0.65f * u), 0.0f, 1.0f);
		return (float) (1.0 - Math.pow(uc, 2.75));
	}

	/**
	 * Generuje spójne, zorientowane kierunkowo roje kulisowych (en-echelon) szczelin lodowcowych
	 * zamiast izotropowych gwiazd Voronoi: wygięte, równolegle ułożone pasma o ostrych końcach
	 * rozdzielone gładkimi przestrzeniami nienaruszonego lodu.
	 */
	private static boolean evalEnEchelonFieldCrevasses(
			int wx,
			int wz,
			long worldSeed,
			float preCrevTopY,
			float maxSafeCut,
			float fieldZoneBase,
			SiaColumnSample out
	) {
		final double cellSize = 192.0;
		int baseGx = (int) Math.floor(wx / cellSize);
		int baseGz = (int) Math.floor(wz / cellSize);
		boolean hitCrevasse = false;

		for (int dz = -1; dz <= 1; dz++) {
			long cz = baseGz + dz;
			for (int dx = -1; dx <= 1; dx++) {
				long cx = baseGx + dx;
				long sHash = WorldgenMath.mix64(
						worldSeed ^ (cx * 0x9E3779B97F4A7C15L) ^ (cz * 0xBF58476D1CE4E5B9L) ^ 0x51A9F30DL
				);
				// ~55% komórek tworzy skupiony rój szczelin — reszta zostaje gładką przestrzenią firnową
				if (((sHash >>> 8) & 255L) < 115L) {
					continue;
				}
				double sx = (cx + 0.5) * cellSize + ((((sHash >>> 16) & 255L) / 255.0) - 0.5) * 44.0;
				double sz = (cz + 0.5) * cellSize + ((((sHash >>> 24) & 255L) / 255.0) - 0.5) * 44.0;
				double rx = wx - sx;
				double rz = wz - sz;
				if (Math.abs(rx) > 106.0 || Math.abs(rz) > 106.0) {
					continue;
				}

				double theta = (((sHash >>> 32) & 1023L) / 1023.0) * Math.PI;
				double cosT = Math.cos(theta);
				double sinT = Math.sin(theta);
				double along = rx * cosT + rz * sinT;
				double across = -rx * sinT + rz * cosT;

				// Zróżnicowany charakter roju: ciasne drobne pęknięcia vs szerokie, zakrzywione pola rozpadlin
				float swarmScaleStyle = ((sHash >>> 1) & 255L) / 255.0f;
				double rAlong = 42.0 + (((sHash >>> 42) & 255L) / 255.0) * 44.0;
				double rAcross = 30.0 + (((sHash >>> 50) & 255L) / 255.0) * 38.0;
				double edgeWobble = (WorldgenMath.fbm2D(wx * 0.020, wz * 0.020, sHash ^ 0x7A21C3L, 2) - 0.5) * 0.34;
				double ellipDist = Math.sqrt((along * along) / (rAlong * rAlong) + (across * across) / (rAcross * rAcross))
						+ edgeWobble;
				if (ellipDist >= 1.0) {
					continue;
				}
				float swarmEnv = (float) WorldgenMath.smootherstep(1.0, 0.50, ellipDist) * fieldZoneBase;
				if (swarmEnv <= 0.04f) {
					continue;
				}

				float spacing = 9.0f + swarmScaleStyle * 10.5f;
				double arcPhase = (((sHash >>> 2) & 255L) / 255.0) * (Math.PI * 2.0);
				double arcAmp = 3.2 + (((sHash >>> 10) & 63L) / 63.0) * 6.8;
				double arc = Math.sin(along * 0.023 + arcPhase) * arcAmp
						+ Math.cos(along * 0.011 - arcPhase * 0.5) * (arcAmp * 0.55)
						+ (WorldgenMath.fbm2D(wx * 0.034, wz * 0.034, sHash ^ 0x4B21L, 2) - 0.5) * 3.8;
				double uAcross = across + arc;
				long centerBand = Math.round(uAcross / spacing);
				double arcCos = Math.cos(along * 0.023 + arcPhase) * (arcAmp * 0.023)
						- Math.sin(along * 0.011 - arcPhase * 0.5) * (arcAmp * 0.55 * 0.011);

				for (long bandId = centerBand - 2; bandId <= centerBand + 2; bandId++) {
					long bHash = WorldgenMath.mix64(sHash ^ (bandId * 0x9E3779B97F4A7C15L));
					if (((bHash >>> 4) & 255L) < 48L) {
						continue; // naturalne przerwy między pasmami
					}

					float bandOffset = ((((bHash >>> 12) & 255L) / 255.0f) - 0.5f) * (spacing * 0.42f);
					float bandSkew = ((((bHash >>> 20) & 255L) / 255.0f) - 0.5f) * 0.22f;
					double segLen = 20.0 + (((bHash >>> 28) & 255L) / 255.0) * 58.0;
					double segPhase = (((bHash >>> 36) & 255L) / 255.0) * segLen;
					double sAlong = along + segPhase;
					long segId = Math.round(sAlong / segLen);

					long segHash = WorldgenMath.mix64(bHash ^ (segId * 0xBF58476D1CE4E5B9L));
					if (((segHash >>> 6) & 255L) < 52L) {
						continue;
					}
					double segFill = 0.36 + (((segHash >>> 30) & 255L) / 255.0) * 0.14;
					double tSeg = Math.abs(sAlong - segId * segLen) / (segLen * segFill);
					if (tSeg >= 1.0) {
						continue;
					}
					float segTipEnv = (float) WorldgenMath.smoothstep(1.0, 0.22, tSeg);
					if (segTipEnv <= 0.04f) {
						continue;
					}

					// Korekta szerokości względem lokalnego nachylenia łuku (brak przewężeń na skosach)
					double dArcDAlong = arcCos + bandSkew;
					double perpNorm = 1.0 / Math.sqrt(1.0 + dArcDAlong * dArcDAlong);
					float distBlocks = (float) (Math.abs(uAcross - (bandId * spacing + bandOffset - along * bandSkew)) * perpNorm);

					float wRand = ((segHash >>> 14) & 255L) / 255.0f;
					float dRand = ((segHash >>> 22) & 255L) / 255.0f;
					float pinchWave = 0.5f + 0.5f * (float) WorldgenMath.fastSin(along * 0.085 + (segHash & 1023L) * 0.01);
					float wNoise = (float) WorldgenMath.fbm2D(wx * 0.026, wz * 0.026, segHash ^ 0x4C11DB7L, 2);
					float dNoise = (float) WorldgenMath.fbm2D(wx * 0.021, wz * 0.021, segHash ^ 0xA29E13C7L, 2);
					float widthT = (float) WorldgenMath.smoothstep(0.12, 0.86, wRand * 0.45f + wNoise * 0.35f + pinchWave * 0.20f);
					float depthT = (float) Math.sqrt(WorldgenMath.smoothstep(0.10, 0.88, dRand * 0.55f + dNoise * 0.45f));
					float baseHalfW = 0.78f + (1.45f + swarmScaleStyle * 0.85f) * (widthT * widthT);
					float effHalfW = baseHalfW * (0.36f + 0.64f * segTipEnv);
					if (distBlocks >= effHalfW) {
						continue;
					}

					float u = distBlocks / effHalfW;
					float vProfile = steepFracturedProfile(u, wx, wz, segHash);
					float targetDepth = maxSafeCut * (0.28f + 0.72f * depthT);
					float totalEnv = swarmEnv * segTipEnv;
					float fullCut = vProfile * targetDepth * totalEnv;
					if (fullCut > out.crevasseCutScratch) {
						out.crevasseCutScratch = fullCut;
						out.crevasseWallBaseYScratch = Math.min(
								out.crevasseWallBaseYScratch,
								Math.round(preCrevTopY - targetDepth * totalEnv)
						);
					}
					float lipFade = 1.0f - (float) WorldgenMath.smoothstep(effHalfW, effHalfW * 0.72f, distBlocks) * 0.88f * totalEnv;
					out.crevasseLipFadeScratch = Math.min(out.crevasseLipFadeScratch, lipFade);
					if (fullCut >= 0.55f) {
						hitCrevasse = true;
						if (fullCut >= 1.25f) {
							out.crevasseHitWallScratch = true;
						}
					}
				}
			}
		}
		return hitCrevasse;
	}

	/**
	 * Rzadkie, dynamiczne strefy pęknięć Voronoi z dużą wariacją szerokości (od wąskich rys i mostów
	 * po szerokie rozpadliny), głębokości oraz odgałęzień wtórnych.
	 */
	private static boolean evalRareVoronoiCrevasses(
			int wx,
			int wz,
			long worldSeed,
			float preCrevTopY,
			float maxSafeCut,
			float rareZoneBase,
			SiaColumnSample out
	) {
		double riftRaw = WorldgenMath.fbm2D(wx * 0.0052, wz * 0.0052, worldSeed ^ 0x8F23B91AL, 2);
		double riftContrast = 0.50 + (riftRaw - 0.50) * 1.95;
		float zoneEnv = (float) WorldgenMath.smoothstep(0.55, 0.70, riftContrast) * rareZoneBase;
		if (zoneEnv <= 0.05f) {
			return false;
		}

		// Silne wieloskalowe spaczenie przebiegu głównej rysy (łuki + ostre załamania)
		double rWx = (WorldgenMath.fbm2D(wx * 0.009, wz * 0.009, worldSeed ^ 0x2B71C409L, 2) - 0.5) * 28.0
				+ (WorldgenMath.fbm2D(wx * 0.032, wz * 0.032, worldSeed ^ 0x5A1C3E8BL, 2) - 0.5) * 11.0
				+ (WorldgenMath.fbm2D(wx * 0.085, wz * 0.085, worldSeed ^ 0x13D8F2A1L, 2) - 0.5) * 3.5;
		double rWz = (WorldgenMath.fbm2D(wx * 0.009, wz * 0.009, worldSeed ^ 0x6E95A13DL, 2) - 0.5) * 28.0
				+ (WorldgenMath.fbm2D(wx * 0.032, wz * 0.032, worldSeed ^ 0xB4719C2EL, 2) - 0.5) * 11.0
				+ (WorldgenMath.fbm2D(wx * 0.085, wz * 0.085, worldSeed ^ 0x7E49C02DL, 2) - 0.5) * 3.5;

		boolean hitAny = false;

		// 1) Główna siatka spękań Voronoi: duży rozrzut od wąskich szczelin/przewężeń po szerokie rozpadliny
		double ridge = WorldgenMath.sampleVoronoiRidge((wx + rWx) * 0.0068, (wz + rWz) * 0.0068, worldSeed ^ 0xC4EA55E5L) * 0.85;
		double pinchMod = 0.5 + 0.5 * WorldgenMath.fastSin(wx * 0.052 - wz * 0.044 + ((worldSeed >>> 11) & 255));
		double wBase = WorldgenMath.fbm2D(wx * 0.017, wz * 0.017, worldSeed ^ 0x4C11DB7L, 2);
		float rWidthT = (float) WorldgenMath.smoothstep(0.14, 0.84, wBase * 0.72 + pinchMod * 0.28);
		float rDepthT = (float) Math.sqrt(WorldgenMath.smoothstep(0.12, 0.86,
				WorldgenMath.fbm2D(wx * 0.015, wz * 0.015, worldSeed ^ 0x9E3779B1L, 2) * 0.75 + wBase * 0.25));
		double ridgeLimit = 0.016 + 0.068 * (rWidthT * rWidthT);
		if (ridge < ridgeLimit) {
			float u = (float) (ridge / ridgeLimit);
			float vProfile = steepFracturedProfile(u, wx, wz, worldSeed ^ 0xC4EA55E5L);
			// Szerokie odcinki schodzą aż niemal do podłoża, przewężenia mogą tworzyć płytsze siodła
			float targetDepth = maxSafeCut * (0.30f + 0.70f * rDepthT);
			float fullCut = vProfile * targetDepth * zoneEnv;
			if (fullCut > out.crevasseCutScratch) {
				out.crevasseCutScratch = fullCut;
				out.crevasseWallBaseYScratch = Math.min(out.crevasseWallBaseYScratch,
						Math.round(preCrevTopY - targetDepth * zoneEnv));
			}
			float lipFade = 1.0f - (float) WorldgenMath.smoothstep(ridgeLimit, ridgeLimit * 0.72, ridge) * 0.90f * zoneEnv;
			out.crevasseLipFadeScratch = Math.min(out.crevasseLipFadeScratch, lipFade);
			if (fullCut >= 0.55f) {
				hitAny = true;
				if (fullCut >= 1.25f) {
					out.crevasseHitWallScratch = true;
				}
			}
		}

		// 2) Wtórne, węższe odpryski i poprzeczne pęknięcia wewnątrz aktywnych stref spękań
		if (zoneEnv > 0.30f) {
			float branchEnv = (float) WorldgenMath.smoothstep(0.30, 0.68, zoneEnv) * rareZoneBase;
			double bRidge = WorldgenMath.sampleVoronoiRidge(
					(wx + rWx * 0.55) * 0.0145, (wz + rWz * 0.55) * 0.0145, worldSeed ^ 0xA51F92C3L
			) * 0.85;
			float bGate = (float) WorldgenMath.smoothstep(0.42, 0.72,
					WorldgenMath.fbm2D(wx * 0.012, wz * 0.012, worldSeed ^ 0x3C71E59BL, 2));
			if (bGate > 0.05f) {
				float bWidthT = (float) WorldgenMath.smoothstep(0.20, 0.80,
						WorldgenMath.fbm2D(wx * 0.031, wz * 0.031, worldSeed ^ 0x61C88647L, 2));
				double bLimit = 0.020 + 0.028 * (bWidthT * bWidthT);
				if (bRidge < bLimit) {
					float bu = (float) (bRidge / bLimit);
					float bv = steepFracturedProfile(bu, wx, wz, worldSeed ^ 0xA51F92C3L);
					float bDepth = maxSafeCut * (0.28f + 0.44f * bWidthT);
					float bEnv = branchEnv * bGate;
					float bCut = bv * bDepth * bEnv;
					if (bCut > out.crevasseCutScratch) {
						out.crevasseCutScratch = bCut;
						out.crevasseWallBaseYScratch = Math.min(out.crevasseWallBaseYScratch,
								Math.round(preCrevTopY - bDepth * bEnv));
					}
					float bLip = 1.0f - (float) WorldgenMath.smoothstep(bLimit, bLimit * 0.72, bRidge) * 0.82f * bEnv;
					out.crevasseLipFadeScratch = Math.min(out.crevasseLipFadeScratch, bLip);
					if (bCut >= 0.55f) {
						hitAny = true;
						if (bCut >= 1.25f) {
							out.crevasseHitWallScratch = true;
						}
					}
				}
			}
		}

		return hitAny;
	}

	static float computeSnoutSnowFade(boolean isOverLake, float calvingBlend, float hRaw, float zoneVal) {
		float landSnoutMask = isOverLake ? 0.0f : (1.0f - (float) WorldgenMath.smootherstep(0.08, 0.36, calvingBlend));
		float snoutThinMask = 1.0f - (float) WorldgenMath.smootherstep(2.6, 7.6, hRaw);
		float snoutZoneMask = 1.0f - (float) WorldgenMath.smootherstep(-0.08, 0.36, zoneVal);
		return 1.0f - landSnoutMask * snoutThinMask * snoutZoneMask;
	}

	static float computeSwellCrestSignal(int wx, int wz, long worldSeed) {
		double swWarpX = WorldgenMath.fastSin(wx * 0.021 + wz * 0.017 + ((worldSeed >>> 4) & 255)) * 9.5
				+ WorldgenMath.fastCos(wx * 0.013 - wz * 0.025 + ((worldSeed >>> 12) & 255)) * 6.5;
		double swWarpZ = WorldgenMath.fastCos(wx * 0.019 - wz * 0.022 + ((worldSeed >>> 8) & 255)) * 9.5
				+ WorldgenMath.fastSin(wx * 0.024 + wz * 0.014 + ((worldSeed >>> 16) & 255)) * 6.5;
		double uwx = wx + swWarpX;
		double uwz = wz + swWarpZ;
		double broadSwell = WorldgenMath.fastSin(uwx * 0.052 + uwz * 0.039 + ((worldSeed >>> 2) & 255)) * 0.56
				+ WorldgenMath.fastCos(uwx * 0.033 - uwz * 0.058 + ((worldSeed >>> 14) & 255)) * 0.44;
		double mesoHump = WorldgenMath.fastSin(uwx * 0.105 - uwz * 0.088 + ((worldSeed >>> 20) & 255)) * 0.58
				+ WorldgenMath.fastCos(uwx * 0.082 + uwz * 0.118 + ((worldSeed >>> 26) & 255)) * 0.42;
		return (float) (broadSwell * 0.65 + mesoHump * 0.35);
	}

	static float computeGlacialRelief(int wx, int wz, long worldSeed, float ogiveWave, float strainVal, float swellMask) {
		double swWarpX = WorldgenMath.fastSin(wx * 0.021 + wz * 0.017 + ((worldSeed >>> 4) & 255)) * 9.5
				+ WorldgenMath.fastCos(wx * 0.013 - wz * 0.025 + ((worldSeed >>> 12) & 255)) * 6.5;
		double swWarpZ = WorldgenMath.fastCos(wx * 0.019 - wz * 0.022 + ((worldSeed >>> 8) & 255)) * 9.5
				+ WorldgenMath.fastSin(wx * 0.024 + wz * 0.014 + ((worldSeed >>> 16) & 255)) * 6.5;
		double uwx = wx + swWarpX;
		double uwz = wz + swWarpZ;
		double broadSwell = WorldgenMath.fastSin(uwx * 0.052 + uwz * 0.039 + ((worldSeed >>> 2) & 255)) * 0.56
				+ WorldgenMath.fastCos(uwx * 0.033 - uwz * 0.058 + ((worldSeed >>> 14) & 255)) * 0.44;
		double mesoHump = WorldgenMath.fastSin(uwx * 0.105 - uwz * 0.088 + ((worldSeed >>> 20) & 255)) * 0.58
				+ WorldgenMath.fastCos(uwx * 0.082 + uwz * 0.118 + ((worldSeed >>> 26) & 255)) * 0.42;
		double swellEnv = 0.58 + 0.62 * (0.5 + 0.5 * WorldgenMath.fastSin(wx * 0.014 - wz * 0.011 + ((worldSeed >>> 7) & 255)));
		double ogiveEnv = 0.45 + 0.55 * (0.5 + 0.5 * WorldgenMath.fastSin(wx * 0.019 + wz * 0.015 + ((worldSeed >>> 18) & 255)));
		float ogiveUndul = ogiveWave * (float) ogiveEnv * (0.55f + strainVal * 0.55f);
		return ((float) ((broadSwell * 1.75 + mesoHump * 0.78) * swellEnv) + ogiveUndul) * swellMask;
	}

	static float computeSnowPatch(int wx, int wz, long worldSeed) {
		double spWarpX = WorldgenMath.fastSin(wx * 0.027 - wz * 0.021 + ((worldSeed >>> 17) & 255)) * 7.5;
		double spWarpZ = WorldgenMath.fastCos(wx * 0.023 + wz * 0.029 + ((worldSeed >>> 25) & 255)) * 7.5;
		return (float) (WorldgenMath.fastSin((wx + spWarpX) * 0.044 + (wz + spWarpZ) * 0.036 + ((worldSeed >>> 22) & 255)) * 0.14
				+ WorldgenMath.fastCos((wx + spWarpX) * 0.024 - (wz + spWarpZ) * 0.031 + ((worldSeed >>> 28) & 255)) * 0.10
				+ WorldgenMath.fastSin(wx * 0.092 - wz * 0.078 + ((worldSeed >>> 9) & 255)) * 0.05);
	}

	static float computeBareIceHummock(int wx, int wz, long worldSeed) {
		double bWarpX = WorldgenMath.fastSin(wx * 0.041 - wz * 0.033 + ((worldSeed >>> 5) & 255)) * 4.5;
		double bWarpZ = WorldgenMath.fastCos(wx * 0.037 + wz * 0.044 + ((worldSeed >>> 15) & 255)) * 4.5;
		return (float) (WorldgenMath.fastSin((wx + bWarpX) * 0.125 + (wz + bWarpZ) * 0.095 + ((worldSeed >>> 6) & 255)) * 0.38
				+ WorldgenMath.fastCos((wx + bWarpX) * 0.195 - (wz + bWarpZ) * 0.165 + ((worldSeed >>> 14) & 255)) * 0.24
				+ WorldgenMath.fastSin(wx * 0.068 - wz * 0.082 + ((worldSeed >>> 24) & 255)) * 0.24);
	}
}
