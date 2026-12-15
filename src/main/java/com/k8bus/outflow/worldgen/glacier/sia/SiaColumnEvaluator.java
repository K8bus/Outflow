package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Główny ewaluator pojedynczej kolumny bloku {@code (wx, wz)} w polu lodowcowym SIA:
 * rozstrzyga między strefą proglacjalną (Przypadek B), strefą klifu cielenia (Przypadek A)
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

		// Szybkie wyjście dla kolumn bez lodu (strefa proglacjalna / otwarte jezioro) zanim policzymy calving/zone/strain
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

		float hb00 = SiaGridHelpers.hydBedAt(field.bed[idx00], lw00);
		float hb10 = SiaGridHelpers.hydBedAt(field.bed[idx10], lw10);
		float hb01 = SiaGridHelpers.hydBedAt(field.bed[idx01], lw01);
		float hb11 = SiaGridHelpers.hydBedAt(field.bed[idx11], lw11);
		float hydBedInterp = hb00 * w00 + hb10 * w10 + hb01 * w01 + hb11 * w11;
		float s00 = hb00 + h00;
		float s10 = hb10 + h10;
		float s01 = hb01 + h01;
		float s11 = hb11 + h11;

		int cf00 = field.calvingFactor[idx00];
		int cf10 = field.calvingFactor[idx10];
		int cf01 = field.calvingFactor[idx01];
		int cf11 = field.calvingFactor[idx11];
		boolean hasCalvingCorner = cf00 >= 90 || cf10 >= 90 || cf01 >= 90 || cf11 >= 90;
		boolean hasOpenLakeCorner = (lw00 != SiaGlacierConfig.UNSET_LAKE && field.bed[idx00] < lw00 && h00 <= 0.0f)
				|| (lw10 != SiaGlacierConfig.UNSET_LAKE && field.bed[idx10] < lw10 && h10 <= 0.0f)
				|| (lw01 != SiaGlacierConfig.UNSET_LAKE && field.bed[idx01] < lw01 && h01 <= 0.0f)
				|| (lw11 != SiaGlacierConfig.UNSET_LAKE && field.bed[idx11] < lw11 && h11 <= 0.0f);

		float rockD = field.rockDist[idx00] * w00 + field.rockDist[idx10] * w10 + field.rockDist[idx01] * w01 + field.rockDist[idx11] * w11;
		float zoneVal = (field.zoneIndex[idx00] * w00 + field.zoneIndex[idx10] * w10 + field.zoneIndex[idx01] * w01 + field.zoneIndex[idx11] * w11) * 0.01f;
		float strainVal = (field.strainIndex[idx00] * w00 + field.strainIndex[idx10] * w10 + field.strainIndex[idx01] * w01 + field.strainIndex[idx11] * w11) * 0.01f;
		float moraineVal = (field.moraineLoad[idx00] * w00 + field.moraineLoad[idx10] * w10 + field.moraineLoad[idx01] * w01 + field.moraineLoad[idx11] * w11) * 0.01f;

		out.zoneValue = zoneVal;
		out.strainValue = strainVal;
		out.moraineValue = moraineVal;
		float worldWaveA = (float) (wx * 0.19 + wz * 0.13);
		float worldWaveB = (float) (wx * 0.11 - wz * 0.21);
		out.flowPhase = (hydBedInterp + hRaw) * 1.4f;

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

		if (hRaw <= 0.25f) {
			return;
		}

		// Przypadek C: Gładki trzon lodowca i ściśle monotonicznie wygaszane czoło lądowe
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

		float surfS = hydBedInterp + hRaw;
		float ogiveCoord = surfS * 0.44f + Math.min(28.0f, rockD) * 0.20f;
		double warp = WorldgenMath.fastSin(wx * 0.028 + wz * 0.021 + ((worldSeed >>> 10) & 255)) * 1.15
				+ WorldgenMath.fastCos(wx * 0.019 - wz * 0.031 + ((worldSeed >>> 18) & 255)) * 0.75;
		float ogiveWave = (float) WorldgenMath.fastSin(ogiveCoord * 0.34 + warp);
		out.ogiveWave = ogiveWave;

		float snoutSnowFade = SiaColumnSurfaceFeatures.computeSnoutSnowFade(isOverLake, calvingBlend, hRaw, zoneVal);
		out.isFirnField = zoneVal >= 0.32f && snoutSnowFade > 0.5f;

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

		// Wieloskalowe falowanie powierzchni lodowca (wspólne dla śniegu i nagiego lodu)
		float swellCrestSignal = 0.0f;
		float appliedReliefOut = 0.0f;
		if (hRender >= 2.4f) {
			float swellMask = (float) WorldgenMath.smootherstep(2.4, 8.0, hRender)
					* (1.0f - (float) WorldgenMath.smootherstep(0.35, 0.70, calvingBlend));
			if (swellMask > 0.01f) {
				float reliefOut = SiaColumnSurfaceFeatures.computeGlacialRelief(wx, wz, worldSeed, ogiveWave, strainVal, swellMask);
				float minSafeReliefY = SiaColumnSurfaceFeatures.computeSafeLakeFloor(
						bedInterp, 1.25f, bestLakeW, lakeWeight,
						anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f
				);
				float prevTop = topYFloat;
				topYFloat = Math.max(minSafeReliefY, topYFloat + reliefOut);
				appliedReliefOut = topYFloat - prevTop;
				swellCrestSignal = SiaColumnSurfaceFeatures.computeSwellCrestSignal(wx, wz, worldSeed);
			}
		}

		float minSafeCrevY = SiaColumnSurfaceFeatures.computeSafeLakeFloor(
				bedInterp, 1.5f, bestLakeW, lakeWeight,
				anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.5f
		);

		// Czoło kolizji (płaskowyże z klifami 360° i przewieszkami) oraz skupione ostańce z niebieskiego lodu
		SiaColumnSurfaceFeatures.evalCollisionAndPillars(
				field, wx, wz, worldSeed,
				idx00, idx10, idx01, idx11,
				fx, fz, w00, w10, w01, w11,
				bedInterp, hRender, rockD, surfGradX, surfGradZ, calvingBlend,
				worldWaveA, worldWaveB, bestLakeW, lakeWeight, appliedReliefOut, topYFloat, out
		);
		topYFloat = out.collTopYFloat;
		boolean isThrustCliff = out.collThrustCliff;
		boolean isThrustPrecipice = out.collThrustPrecipice;
		boolean isThrustFlute = out.collThrustFlute;
		boolean isThrustOverhang = out.collThrustOverhang;
		int thrustOverhangBotY = out.collThrustOverhangBotY;
		int thrustRefBaseY = out.collThrustRefBaseY;
		float thrustShoulderSnowFade = out.collThrustShoulderSnowFade;
		float ostaniecSnowFactor = out.collOstaniecSnowFactor;
		float plateauTopMask = out.collPlateauTopMask;
		int pillarWallIntensity = out.collPillarWallIntensity;

		// Wyoblenie korony lodowca za ścianą cielenia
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
				float safeCrownFloor = SiaColumnSurfaceFeatures.computeSafeLakeFloor(
						bedInterp, 1.5f, bestLakeW, lakeWeight,
						anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 4.0f
				);
				topYFloat = Math.max(safeCrownFloor, topYFloat - broadCrownDrop);
			}
		}

		// Pęknięcia i szczeliny poza klifami nad jeziorem oraz poza mocnymi stokami
		boolean isCrevasse = out.collThrustCrack;
		float crevasseLipFade = 1.0f;
		float appliedCrackCut = 0.0f;
		float surfSlopeMag = WorldgenMath.fastHypot(surfGradX, surfGradZ);
		if (hRender >= 2.8f && surfSlopeMag < 0.42f && topYFloat > minSafeCrevY + 0.35f) {
			float preCrevTopY = topYFloat;
			float maxSafeCut = Math.max(0.0f, preCrevTopY - minSafeCrevY);
			isCrevasse = SiaCrevasseEvaluator.evalFieldColumnCrevasses(
					field, wx, wz, worldSeed,
					idx00, idx10, idx01, idx11,
					w00, w10, w01, w11,
					preCrevTopY, hRender, rockD, strainVal, surfGradX, surfGradZ, surfSlopeMag,
					warp, calvingBlend, bestLakeW, lakeWeight, minSafeCrevY, isCrevasse, out
			);
			float crackCut = out.crevasseCutScratch;
			crevasseLipFade = out.crevasseLipFadeScratch;
			boolean hitCliffWall = out.crevasseHitWallScratch;
			int gorgeWallBaseY = out.crevasseWallBaseYScratch;

			if (crackCut > 0.01f) {
				float actualCut = Math.min(maxSafeCut, crackCut);
				appliedCrackCut = actualCut;
				topYFloat -= actualCut;
				if (!isOverLake && (bestLakeW == SiaGlacierConfig.UNSET_LAKE || lakeWeight <= 0.01f)) {
					out.crevassePreTopYFloat = preCrevTopY;
					out.crevasseCutRatio = WorldgenMath.clamp(actualCut / Math.max(0.5f, maxSafeCut), 0.0f, 1.0f);
				}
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

		// Ciągła maska pokrywy śnieżnej
		float snowSignal = zoneVal
				+ ogiveWave * 0.10f
				- swellCrestSignal * 0.14f
				- strainVal * 0.14f
				+ plateauTopMask * 0.38f
				+ SiaColumnSurfaceFeatures.computeSnowPatch(wx, wz, worldSeed);
		float snowCover = (isCrevasse || isThrustPrecipice) ? 0.0f
				: (float) WorldgenMath.smoothstep(-0.22, 0.16, snowSignal)
						* crevasseLipFade * thrustShoulderSnowFade * snoutSnowFade * ostaniecSnowFactor;
		boolean hasSurfaceSnow = !isCrevasse && !isThrustPrecipice && snowCover >= SiaGlacierConfig.SNOW_LAYER_FULL_COVER;
		boolean hasSnowLayer = !isCrevasse && !isThrustPrecipice && (!isThrustCliff || hasSurfaceSnow)
				&& snowCover >= SiaGlacierConfig.SNOW_LAYER_MIN_COVER;
		out.snowCover = snowCover;
		out.hasSnowLayer = hasSnowLayer;
		out.hasSnowSurface = hasSurfaceSnow;

		float iceSurfaceBaseY = topYFloat;

		// Zaspy śnieżne, niecki wywiewania i sastrugi na zaśnieżonej powierzchni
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
				float driftDelta = SiaColumnSurfaceFeatures.evalSnowDriftDelta(field, wx, wz, worldSeed, rockD, driftAmp);
				float minSafeDriftY = SiaColumnSurfaceFeatures.computeSafeLakeFloor(
						bedInterp, 1.25f, bestLakeW, lakeWeight,
						anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f
				);
				topYFloat = Math.max(minSafeDriftY, topYFloat + driftDelta);
			}
		}

		// Mikro-relief ablacyjny na nagim lodzie
		float bareWeight = 1.0f - (float) WorldgenMath.smootherstep(0.05, 0.45, snowCover);
		float crackRimSuppression = 1.0f - (float) WorldgenMath.smoothstep(0.15, 0.95, appliedCrackCut);
		if (bareWeight > 0.01f && !isCrevasse && !isThrustCliff && crackRimSuppression > 0.01f && hRender >= 2.5f) {
			float hummock = SiaColumnSurfaceFeatures.computeBareIceHummock(wx, wz, worldSeed);
			float reliefAmp = bareWeight * crackRimSuppression
					* (float) WorldgenMath.smootherstep(2.5, 6.5, hRender) * (1.0f - 0.85f * plateauTopMask);
			float minSafeBareY = SiaColumnSurfaceFeatures.computeSafeLakeFloor(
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
			float minSafeSnowY = SiaColumnSurfaceFeatures.computeSafeLakeFloor(
					bedInterp, 1.0f, bestLakeW, lakeWeight,
					anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f
			);
			topYFloat = Math.max(minSafeSnowY, topYFloat);
			int totalEighths = Math.round(topYFloat * 8.0f);
			topY = Math.floorDiv(totalEighths, 8);
			snowLayers = totalEighths - topY * 8;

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
}
