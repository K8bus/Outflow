package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Pomocniczy ewaluator cech powierzchniowych kolumny SIA: klifów kolizyjnych i płaskowyżów lodowych,
 * wywianych przez wiatr ostańców z niebieskiego lodu, falowania powierzchni, zasp śnieżnych i mikro-reliefu.
 */
final class SiaColumnSurfaceFeatures {
	private SiaColumnSurfaceFeatures() {
	}

	/**
	 * Wyznacza ciągłą podłogę bezpieczeństwa powyżej podłoża oraz lustra wody jeziora z płynnym przejściem
	 * względem {@code lakeWeight}, eliminując skoki wysokości na krawędziach komórek {@code 8x8}.
	 */
	static float computeSafeLakeFloor(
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
	static float computeLakeAndCalvingSurfaceEnv(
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

	/**
	 * Oblicza nasunięcia kolizyjne (płaskowyże z klifami 360° i przewieszkami) oraz skupione ostańce
	 * wywiane przez wiatr, zapisując wynik bezalokacyjnie w polach roboczych {@code out}.
	 */
	static void evalCollisionAndPillars(
			SiaGlacierField field,
			int wx,
			int wz,
			long worldSeed,
			int idx00,
			int idx10,
			int idx01,
			int idx11,
			float fx,
			float fz,
			float w00,
			float w10,
			float w01,
			float w11,
			float bedInterp,
			float hRender,
			float rockD,
			float surfGradX,
			float surfGradZ,
			float calvingBlend,
			float worldWaveA,
			float worldWaveB,
			int bestLakeW,
			float lakeWeight,
			float appliedReliefOut,
			float initialTopYFloat,
			SiaColumnSample out
	) {
		float topYFloat = initialTopYFloat;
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
		int pillarWallIntensity = 0;

		if (SiaGlacierConfig.ENABLE_GLACIER_COLLISIONS
				&& field.collisionIntensity != null && field.collisionSide != null
				&& calvingBlend < 0.40f && hRender >= 4.0f) {
			float rawCollInt = (field.collisionIntensity[idx00] * w00 + field.collisionIntensity[idx10] * w10
					+ field.collisionIntensity[idx01] * w01 + field.collisionIntensity[idx11] * w11) * 0.01f;
			rawCollIntVal = rawCollInt;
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
		float surfaceLakeCalvEnv = computeLakeAndCalvingSurfaceEnv(topYFloat, bestLakeW, lakeWeight, calvingBlend);
		if (SiaGlacierConfig.ENABLE_GLACIER_COLLISIONS && rawCollIntVal > 0.02f && surfaceLakeCalvEnv > 0.02f
				&& hRender >= 3.8f && rockD >= 6.0f
				&& !isThrustCliff && !isThrustOverhang && plateauTopMask < 0.04f) {
			float floorSlope = WorldgenMath.fastHypot(surfGradX, surfGradZ);
			if (floorSlope < 0.44f) {
				float clusterMask = (float) WorldgenMath.smoothstep(0.02, 0.12, rawCollIntVal) * surfaceLakeCalvEnv;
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

		out.collTopYFloat = topYFloat;
		out.collThrustCliff = isThrustCliff;
		out.collThrustPrecipice = isThrustPrecipice;
		out.collThrustFlute = isThrustFlute;
		out.collThrustCrack = isThrustCrack;
		out.collThrustOverhang = isThrustOverhang;
		out.collThrustOverhangBotY = thrustOverhangBotY;
		out.collThrustRefBaseY = thrustRefBaseY;
		out.collThrustShoulderSnowFade = thrustShoulderSnowFade;
		out.collOstaniecSnowFactor = ostaniecSnowFactor;
		out.collPlateauTopMask = plateauTopMask;
		out.collPillarWallIntensity = pillarWallIntensity;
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
		int count = 1 + (int) (Math.abs(gh >>> 8) % 3L);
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
			float eDist = WorldgenMath.fastHypot(along / alongScale, across / 0.88f);

			double phi = Math.atan2(across / 0.88f, along / alongScale);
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

	/** Wyznacza poprawkę wysokości zasp nawiewowych i sastrugów wiatrowych dla zaśnieżonej powierzchni lodowca. */
	static float evalSnowDriftDelta(
			SiaGlacierField field,
			int wx,
			int wz,
			long worldSeed,
			float rockD,
			float driftAmp
	) {
		double alongW = wx * field.windX + wz * field.windZ;
		double acrossW = -wx * field.windZ + wz * field.windX;

		double driftCluster = 0.5 + 0.5 * WorldgenMath.fastSin(alongW * 0.020 + WorldgenMath.fastSin(acrossW * 0.026 + ((worldSeed >>> 11) & 255)) * 1.35 + ((worldSeed >>> 3) & 255));
		double crossBank = 0.5 + 0.5 * WorldgenMath.fastCos(acrossW * 0.032 + WorldgenMath.fastSin(alongW * 0.018) * 1.10 + ((worldSeed >>> 21) & 255));
		float clusterMask = (float) WorldgenMath.smoothstep(0.16, 0.74, driftCluster * 0.58 + crossBank * 0.42);

		double dunePhase = alongW * 0.082 + WorldgenMath.fastSin(acrossW * 0.044 + ((worldSeed >>> 13) & 255)) * 1.80 + ((worldSeed >>> 25) & 255);
		double duneSkew = 0.5 + 0.5 * WorldgenMath.fastSin(dunePhase + 0.62 * WorldgenMath.fastSin(dunePhase));
		double duneShape = Math.pow(duneSkew, 1.28);
		double troughShape = Math.pow(1.0 - duneSkew, 1.65);
		double lobeMask = 0.5 + 0.5 * WorldgenMath.fastSin(acrossW * 0.058 - alongW * 0.016 + ((worldSeed >>> 29) & 255));
		float bigDrift = (float) (duneShape * (0.58 + 0.42 * lobeMask) * clusterMask);
		float scourTrough = (float) (troughShape * (0.50 + 0.50 * (1.0 - lobeMask)) * clusterMask);

		double sastrugiPatch = 0.35 + 0.65 * (0.5 + 0.5 * WorldgenMath.fastCos(acrossW * 0.041 + alongW * 0.025 + ((worldSeed >>> 16) & 255)));
		double sastrugiPhase = alongW * 0.175 + WorldgenMath.fastSin(acrossW * 0.095 + ((worldSeed >>> 8) & 255)) * 1.25;
		double sastrugiWave = 0.5 + 0.5 * WorldgenMath.fastSin(sastrugiPhase + 0.55 * WorldgenMath.fastSin(sastrugiPhase));
		float fineSastrugi = (float) ((sastrugiWave * sastrugiWave - 0.32) * sastrugiPatch) * 0.85f;

		float wallShelter = (float) (WorldgenMath.smoothstep(4.0, 12.0, rockD) * (1.0 - WorldgenMath.smoothstep(20.0, 40.0, rockD)));
		return (bigDrift * (1.80f + wallShelter * 0.95f) - scourTrough * 1.25f + fineSastrugi) * driftAmp;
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
