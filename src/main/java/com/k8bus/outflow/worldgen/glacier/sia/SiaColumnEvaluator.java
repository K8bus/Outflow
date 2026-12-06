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

		// Pionowa ściana (klif na klifie) z białego lodu na zderzeniu wyższego i niższego lodowca —
		// geometria wzorowana na klifach cielenia nad jeziorami (łukowa sylwetka, pionowe żłobienia,
		// wcinające się pęknięcia Woronoja i zaokrąglona śnieżna korona), lecz opadająca prosto w niższy lodowiec.
		boolean isThrustCliff = false;
		boolean isThrustPrecipice = false;
		boolean isThrustFlute = false;
		float thrustShoulderSnowFade = 1.0f;
		float minSafeCrevY = Math.max(bedInterp + 2.5f,
				bestLakeW != SiaGlacierConfig.UNSET_LAKE
						? bestLakeW + (anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.5f)
						: Float.NEGATIVE_INFINITY);
		if (SiaGlacierConfig.ENABLE_GLACIER_COLLISIONS
				&& field.collisionIntensity != null && field.collisionSide != null
				&& calvingBlend < 0.40f && hRender >= 4.0f) {
			float rawCollInt = (field.collisionIntensity[idx00] * w00 + field.collisionIntensity[idx10] * w10
					+ field.collisionIntensity[idx01] * w01 + field.collisionIntensity[idx11] * w11) * 0.01f;
			float collInt = rawCollInt
					* (1.0f - (float) WorldgenMath.smoothstep(0.10, 0.38, calvingBlend))
					* (float) WorldgenMath.smoothstep(4.0, 9.5, hRender);
			if (collInt > 0.02f) {
				float collSide = (field.collisionSide[idx00] * w00 + field.collisionSide[idx10] * w10
						+ field.collisionSide[idx01] * w01 + field.collisionSide[idx11] * w11) * 0.01f;

				double cArc = WorldgenMath.fastSin(wx * 0.040 + wz * 0.034 + ((worldSeed >>> 9) & 255)) * 0.058
						+ WorldgenMath.fastCos(wx * 0.029 - wz * 0.044 + ((worldSeed >>> 19) & 255)) * 0.038;
				double cFlute = WorldgenMath.fastSin(worldWaveA * 1.75 + ((worldSeed >>> 7) & 255)) * 0.026
						+ WorldgenMath.fastCos(worldWaveB * 2.95 - ((worldSeed >>> 15) & 255)) * 0.015;
				double cCrackRidge = WorldgenMath.sampleVoronoiRidge(wx * (1.0 / 26.0), wz * (1.0 / 26.0), worldSeed ^ 0x7C011D51AL);
				double cCrackGateWave = WorldgenMath.fastSin(wx * 0.041 - wz * 0.035 + ((worldSeed >>> 23) & 255)) * 0.62
						+ WorldgenMath.fastCos(wx * 0.027 + wz * 0.047 + ((worldSeed >>> 12) & 255)) * 0.38;
				float cCrackGate = (float) WorldgenMath.smoothstep(-0.08, 0.42, cCrackGateWave);
				float cCrackNotch = (cCrackRidge < 0.14 && cCrackGate > 0.05f)
						? (float) ((1.0 - cCrackRidge / 0.14) * 0.052 * cCrackGate)
						: 0.0f;
				float cliffThreshold = (float) (cArc + cFlute) + cCrackNotch;
				float distIntoCliff = collSide - cliffThreshold;

				float rawWallH = WorldgenMath.clamp(6.0f + hRender * 0.28f, 6.5f, 12.5f)
						* (float) WorldgenMath.smootherstep(0.14, 0.85, collInt);
				if (rawWallH > 0.05f) {
					float tipSoft = (float) WorldgenMath.smootherstep(5.5, 1.0, rawWallH);
					float stepHalfW = 0.008f + tipSoft * 0.075f;
					float cliffRise = (float) WorldgenMath.smootherstep(-stepHalfW, stepHalfW, distIntoCliff);
					float backRamp = 1.0f - (float) WorldgenMath.smootherstep(0.14, 0.96, distIntoCliff);
					float uplift = cliffRise * backRamp * rawWallH;

					boolean isThrustCrack = false;
					if (distIntoCliff >= 0.0f && rawWallH >= 3.5f) {
						if (distIntoCliff < 0.112f) {
							float edgeT = 1.0f - WorldgenMath.clamp(distIntoCliff / 0.112f, 0.0f, 1.0f);
							float crownDrop = Math.min(1.8f, rawWallH * 0.16f) * edgeT * edgeT * (1.25f - 0.25f * edgeT);
							double bevelWave = WorldgenMath.fastSin(wx * 0.08 + wz * 0.06 + ((worldSeed >>> 11) & 255)) * 0.20 * edgeT;
							uplift = Math.max(0.0f, uplift - crownDrop + (float) bevelWave);
						}
						if (cCrackRidge < 0.16 && cCrackGate > 0.18f && distIntoCliff < 0.085f && rawWallH >= 4.5f) {
							float crackCenter = (float) WorldgenMath.smoothstep(0.16, 0.02, cCrackRidge);
							float depthFade = 1.0f - (float) WorldgenMath.smoothstep(0.020, 0.085, distIntoCliff);
							float crackStrength = crackCenter * depthFade * cCrackGate;
							if (crackStrength > 0.20f) {
								float cut = crackStrength * Math.min(3.8f, rawWallH * 0.36f);
								if (cut > 0.45f) {
									uplift = Math.max(0.0f, uplift - cut);
									isThrustCrack = cCrackRidge < 0.115 && depthFade * cCrackGate > 0.45f;
								}
							}
						}
					} else if (distIntoCliff < 0.0f && distIntoCliff > -0.14f && rawWallH >= 4.0f) {
						float footT = (float) WorldgenMath.smootherstep(-0.14, -0.005, distIntoCliff);
						double footWave = 0.72 + 0.28 * WorldgenMath.fastSin(wx * 0.13 - wz * 0.11 + ((worldSeed >>> 5) & 255));
						uplift += (float) (footT * footWave) * Math.min(1.4f, rawWallH * 0.12f);
					}

					topYFloat += uplift;
					isThrustCliff = rawWallH >= 3.0f && distIntoCliff >= -0.005f && distIntoCliff < 0.062f;
					isThrustPrecipice = rawWallH >= 3.0f && ((distIntoCliff >= -0.005f && distIntoCliff < 0.028f) || isThrustCrack);
					isThrustFlute = isThrustCliff && (cFlute > 0.010 || isThrustCrack);
					if (rawWallH >= 3.0f && distIntoCliff >= 0.0f && distIntoCliff < 0.072f) {
						thrustShoulderSnowFade = (float) WorldgenMath.smoothstep(0.026, 0.072, distIntoCliff);
					}
				}
			}
		}

		// Wieloskalowe falowanie powierzchni lodowca (kopuły i niecki lodowe + poprzeczne fale ciśnieniowe ogiwów):
		// wspólne i identyczne dla śniegu ORAZ nagiego lodu — obie warstwy wyginają się razem bez skoków wysokości!
		float swellCrestSignal = 0.0f;
		if (hRender >= 2.4f) {
			float swellMask = (float) WorldgenMath.smootherstep(2.4, 8.0, hRender)
					* (1.0f - (float) WorldgenMath.smootherstep(0.35, 0.70, calvingBlend));
			if (swellMask > 0.01f) {
				float reliefOut = computeGlacialRelief(wx, wz, worldSeed, ogiveWave, strainVal, swellMask);
				float minSafeReliefY = Math.max(bedInterp + 1.25f,
						bestLakeW != SiaGlacierConfig.UNSET_LAKE
								? bestLakeW + (anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f)
								: Float.NEGATIVE_INFINITY);
				topYFloat = Math.max(minSafeReliefY, topYFloat + reliefOut);
				swellCrestSignal = computeSwellCrestSignal(wx, wz, worldSeed);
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
				float safeCrownFloor = Math.max(bedInterp + 1.5f,
						bestLakeW != SiaGlacierConfig.UNSET_LAKE
								? bestLakeW + (anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 4.0f)
								: Float.NEGATIVE_INFINITY);
				topYFloat = Math.max(safeCrownFloor, topYFloat - broadCrownDrop);
			}
		}

		// Pęknięcia i szczeliny wcinające się w głąb lodowca z normowaniem odległości w blokach świata (SDF),
		// gwarantującym ciągłą szerokość >= 2 bloków pod każdym kątem (zero 1x1 dziur i pasów poziomicowych).
		boolean isCrevasse = false;
		float crevasseLipFade = 1.0f;
		if (hRender >= 8.0f && !isThrustCliff && topYFloat > minSafeCrevY + 1.0f) {
			float maxSafeCut = Math.min(4.6f, topYFloat - minSafeCrevY);
			float thickScale = (float) WorldgenMath.smoothstep(8.0, 17.0, hRender);

			// 1. Pęknięcia napięciowe równoległe za ścianą cielenia (do 2 ciągłych pęknięć w odległości ~10,5 i ~22,5 bloku)
			float crackCut = 0.0f;
			if (calvingBlend >= 0.25f) {
				float distBack = SiaBicubicSampler.sampleCliffBackDist(
						field, idx00, idx10, idx01, idx11, w00, w10, w01, w11, 0.45f
				);
				if (distBack > 4.0f && distBack < 30.0f) {
					double backWarp = WorldgenMath.fastSin(wx * 0.045 + wz * 0.039 + ((worldSeed >>> 7) & 255)) * 1.8
							+ WorldgenMath.fastCos(wx * 0.031 - wz * 0.048 + ((worldSeed >>> 17) & 255)) * 1.1;
					float uBack = distBack + (float) backWarp;
					float d1 = Math.abs(uBack - 10.5f);
					float d2 = Math.abs(uBack - 22.5f);
					float bDist = Math.min(d1, d2);
					int slotId = d1 <= d2 ? 1 : 2;
					if (bDist < 2.75f) {
						long bHash = WorldgenMath.mix64(worldSeed ^ (slotId * 0x517CC1B727220A95L));
						double bAlong1 = WorldgenMath.fastSin(wx * 0.048 + wz * 0.042 + (bHash & 1023L) * 0.01);
						double bAlong2 = WorldgenMath.fastCos(wx * 0.029 - wz * 0.053 + ((bHash >>> 12) & 1023L) * 0.01);
						float bLenEnv = (float) WorldgenMath.smoothstep(0.18, 0.65, bAlong1 * 0.62 + bAlong2 * 0.38);
						float bCalvEnv = (float) WorldgenMath.smoothstep(0.25, 0.60, calvingBlend);
						float bStrength = bLenEnv * bCalvEnv * (0.65f + 0.35f * thickScale);
						if (bStrength > 0.30f) {
							float bRamp = (float) WorldgenMath.smootherstep(0.30, 0.56, bStrength);
							float lipT = (float) WorldgenMath.smoothstep(2.75, 1.15, bDist);
							float coreT = (float) WorldgenMath.smoothstep(1.30, 0.55, bDist);
							float cut = (lipT * 1.0f + coreT * 3.4f) * bStrength * bRamp;
							crackCut = Math.max(crackCut, cut);
							crevasseLipFade = Math.min(crevasseLipFade, 1.0f - lipT * 0.28f * bStrength * bRamp);
							if (bStrength >= 0.48f && bDist <= 1.15f) {
								isCrevasse = true;
							}
						}
					}
				}
			}

			// 2. Skupiska poprzecznych szczelin w strefach realnych naprężeń i załamań spadku (z normowaniem szerokości w blokach)
			if (strainVal >= 0.28f) {
				float slopeMag = WorldgenMath.fastHypot(surfGradX, surfGradZ);
				if (slopeMag >= 0.18f) {
					double a1 = wx * 0.028 + wz * 0.021 + ((worldSeed >>> 10) & 255);
					double a2 = wx * 0.019 - wz * 0.031 + ((worldSeed >>> 18) & 255);
					double dwDx = WorldgenMath.fastCos(a1) * (1.15 * 0.028) - WorldgenMath.fastSin(a2) * (0.75 * 0.019);
					double dwDz = WorldgenMath.fastCos(a1) * (1.15 * 0.021) + WorldgenMath.fastSin(a2) * (0.75 * 0.031);
					double phi = topYFloat * 0.22 + warp * 0.55 + ((worldSeed >>> 12) & 255);
					double dPhiDx = surfGradX * 0.22 + dwDx * 0.55;
					double dPhiDz = surfGradZ * 0.22 + dwDz * 0.55;
					double gradMag = WorldgenMath.fastHypot(dPhiDx, dPhiDz);
					if (gradMag >= 0.045) {
						double halfSpacing = (Math.PI * 0.5) / gradMag;
						if (halfSpacing >= 5.0) {
							long crevId = Math.round(phi / Math.PI);
							double phaseDist = Math.abs(phi - crevId * Math.PI);
							float distBlocks = (float) (phaseDist / gradMag);
							if (distBlocks < 2.75f) {
								long cHash = WorldgenMath.mix64(worldSeed ^ (crevId * 0x9E3779B97F4A7C15L));
								double cAlong1 = WorldgenMath.fastSin(wx * 0.045 - wz * 0.039 + (cHash & 1023L) * 0.01);
								double cAlong2 = WorldgenMath.fastCos(wx * 0.027 + wz * 0.051 + ((cHash >>> 12) & 1023L) * 0.01);
								float lenEnv = (float) WorldgenMath.smoothstep(0.24, 0.72, cAlong1 * 0.62 + cAlong2 * 0.38);
								float strainEnv = (float) WorldgenMath.smoothstep(0.28, 0.58, strainVal);
								float slopeEnv = (float) WorldgenMath.smoothstep(0.18, 0.30, slopeMag);
								float spacingEnv = (float) WorldgenMath.smoothstep(5.0, 8.5, halfSpacing);
								float strength = lenEnv * strainEnv * slopeEnv * spacingEnv * thickScale;
								if (strength > 0.04f) {
									float lipT = (float) WorldgenMath.smoothstep(2.75, 1.10, distBlocks);
									float coreT = (float) WorldgenMath.smoothstep(1.25, 0.55, distBlocks);
									float cut = (lipT * 1.0f + coreT * 3.4f) * strength;
									crackCut = Math.max(crackCut, cut);
									crevasseLipFade = Math.min(crevasseLipFade, 1.0f - lipT * 0.28f * strength);
									if (strength >= 0.52f && distBlocks <= 1.10f) {
										isCrevasse = true;
									}
								}
							}
						}
					}
				}
			}

			if (crackCut > 0.01f) {
				topYFloat -= Math.min(maxSafeCut, crackCut);
			}
		}

		// Ciągła maska pokrywy śnieżnej z szerokim, nawiewowym pasem przejścia i wiatrowym wywiewaniem śniegu z wypukłych grzbietów
		float snowSignal = zoneVal
				+ ogiveWave * 0.10f
				- swellCrestSignal * 0.14f
				- strainVal * 0.14f
				+ computeSnowPatch(wx, wz, worldSeed);
		float snowCover = (isCrevasse || isThrustPrecipice) ? 0.0f
				: (float) WorldgenMath.smoothstep(-0.22, 0.16, snowSignal) * crevasseLipFade * thrustShoulderSnowFade * snoutSnowFade;
		boolean hasSnowLayer = !isCrevasse && !isThrustPrecipice && snowCover >= SiaGlacierConfig.SNOW_LAYER_MIN_COVER;
		boolean hasSurfaceSnow = !isCrevasse && !isThrustPrecipice && snowCover >= SiaGlacierConfig.SNOW_LAYER_FULL_COVER;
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
					* (1.0f - (float) WorldgenMath.smoothstep(0.25, 0.55, calvingBlend));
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
				float minSafeDriftY = Math.max(bedInterp + 1.25f,
						bestLakeW != SiaGlacierConfig.UNSET_LAKE
								? bestLakeW + (anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f)
								: Float.NEGATIVE_INFINITY);
				topYFloat = Math.max(minSafeDriftY, topYFloat + driftDelta);
			}
		}

		// Subtelny organiczny mikro-relief ablacyjny na nagim lodzie (dodany NA wspólne falowanie glacialRelief,
		// dzięki czemu nagi lód wygina się płynnie razem ze śniegiem bez skoków i schodów na granicy)
		float bareWeight = 1.0f - (float) WorldgenMath.smootherstep(0.05, 0.45, snowCover);
		if (bareWeight > 0.01f && !isCrevasse && !isThrustCliff && hRender >= 2.5f) {
			float hummock = computeBareIceHummock(wx, wz, worldSeed);
			float reliefAmp = bareWeight * (float) WorldgenMath.smootherstep(2.5, 6.5, hRender);
			float minSafeBareY = Math.max(bedInterp + 1.25f,
					bestLakeW != SiaGlacierConfig.UNSET_LAKE
							? bestLakeW + (anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f)
							: Float.NEGATIVE_INFINITY);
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
			float minSafeSnowY = Math.max(bedInterp + 1.0f,
					bestLakeW != SiaGlacierConfig.UNSET_LAKE
							? bestLakeW + (anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f)
							: Float.NEGATIVE_INFINITY);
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
		if (isOverLake && bestLakeW != SiaGlacierConfig.UNSET_LAKE) {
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
		out.isThrustCliff = isThrustCliff;
		out.isFluteRecess = isThrustFlute;
		out.isCrevasse = isCrevasse;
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
		out.wallIntensity = (byte) Math.min(95, Math.max(8, Math.round(hRender * 3.0f)));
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
