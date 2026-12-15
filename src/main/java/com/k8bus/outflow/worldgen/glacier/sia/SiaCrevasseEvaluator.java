package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Ewaluator szczelin lodowcowych, spękań napięciowych za ścianą cielenia, rojów kulisowych (en-echelon)
 * oraz rzadkich głównych rys Voronoi w kolumnie lodowca SIA.
 */
final class SiaCrevasseEvaluator {
	private SiaCrevasseEvaluator() {
	}

	/**
	 * Wyznacza spękania i szczeliny dla kolumny trzonu lodowca w {@code SiaColumnEvaluator},
	 * zapisując wynik cięcia i parametry krawędzi w polach roboczych {@code out}.
	 */
	static boolean evalFieldColumnCrevasses(
			SiaGlacierField field,
			int wx,
			int wz,
			long worldSeed,
			int idx00,
			int idx10,
			int idx01,
			int idx11,
			float w00,
			float w10,
			float w01,
			float w11,
			float preCrevTopY,
			float hRender,
			float rockD,
			float strainVal,
			float surfGradX,
			float surfGradZ,
			float surfSlopeMag,
			double warp,
			float calvingBlend,
			int bestLakeW,
			float lakeWeight,
			float minSafeCrevY,
			boolean initialIsCrevasse,
			SiaColumnSample out
	) {
		float maxSafeCut = Math.max(0.0f, preCrevTopY - minSafeCrevY);
		float thickScale = (float) WorldgenMath.smoothstep(2.8, 10.5, hRender);
		boolean isCrevasse = initialIsCrevasse;
		boolean hitCliffWall = false;
		int gorgeWallBaseY = Math.round(minSafeCrevY);
		float crackCut = 0.0f;
		float crevasseLipFade = 1.0f;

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
				float widthT = (float) WorldgenMath.smoothstep(0.24, 0.76, wNoise);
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
						float dNoise = (float) WorldgenMath.fbm2D(wx * 0.020, wz * 0.020, bHash ^ 0x85EBCA6BL, 2);
						float eNoise = (float) WorldgenMath.fbm2D(wx * 0.017, wz * 0.017, bHash ^ 0xC2B2AE35L, 2);
						float depthT = (float) Math.sqrt(WorldgenMath.smoothstep(0.20, 0.80, dNoise));
						float elevT = (float) WorldgenMath.smoothstep(0.22, 0.78, eNoise);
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

		// 2–4. Szczeliny napięciowe, roje en-echelon oraz główne rysy Voronoi — wygaszane płynnie na klifach i cienkim lodzie nad wodą
		float crevSurfaceEnv = SiaColumnSurfaceFeatures.computeLakeAndCalvingSurfaceEnv(
				preCrevTopY, bestLakeW, lakeWeight, calvingBlend
		);
		out.crevasseCutScratch = crackCut;
		out.crevasseLipFadeScratch = crevasseLipFade;
		out.crevasseHitWallScratch = hitCliffWall;
		out.crevasseWallBaseYScratch = gorgeWallBaseY;
		if (crevSurfaceEnv > 0.02f) {
			if (evalSharedCrevassesRiftsAndCanyons(
					wx, wz, worldSeed, preCrevTopY, hRender, rockD, strainVal,
					surfGradX, surfGradZ, true, warp, minSafeCrevY, thickScale, crevSurfaceEnv, out
			)) {
				isCrevasse = true;
			}
		}
		return isCrevasse;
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

		// Spójne roje szczelin en-echelon na płaskich i łagodnych polach lodowca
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
		// uc^2.75 = uc^2 * uc^(3/4) przy użyciu sprzętowego pierwiastka zamiast Math.pow
		return 1.0f - uc * uc * (float) Math.sqrt(uc * Math.sqrt(uc));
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
				double cosT = WorldgenMath.fastCos(theta);
				double sinT = WorldgenMath.fastSin(theta);
				double along = rx * cosT + rz * sinT;
				double across = -rx * sinT + rz * cosT;

				double rAlong = 42.0 + (((sHash >>> 42) & 255L) / 255.0) * 44.0;
				double rAcross = 30.0 + (((sHash >>> 50) & 255L) / 255.0) * 38.0;
				double rawEllipSq = (along * along) / (rAlong * rAlong) + (across * across) / (rAcross * rAcross);
				if (rawEllipSq >= 1.37) {
					continue;
				}
				double edgeWobble = (WorldgenMath.fbm2D(wx * 0.020, wz * 0.020, sHash ^ 0x7A21C3L, 2) - 0.5) * 0.34;
				double ellipDist = Math.sqrt(rawEllipSq) + edgeWobble;
				if (ellipDist >= 1.0) {
					continue;
				}
				float swarmEnv = (float) WorldgenMath.smootherstep(1.0, 0.50, ellipDist) * fieldZoneBase;
				if (swarmEnv <= 0.04f) {
					continue;
				}

				float swarmScaleStyle = ((sHash >>> 1) & 255L) / 255.0f;
				float spacing = 9.0f + swarmScaleStyle * 10.5f;
				double arcPhase = (((sHash >>> 2) & 255L) / 255.0) * (Math.PI * 2.0);
				double arcAmp = 3.2 + (((sHash >>> 10) & 63L) / 63.0) * 6.8;
				double arc = WorldgenMath.fastSin(along * 0.023 + arcPhase) * arcAmp
						+ WorldgenMath.fastCos(along * 0.011 - arcPhase * 0.5) * (arcAmp * 0.55)
						+ (WorldgenMath.fbm2D(wx * 0.034, wz * 0.034, sHash ^ 0x4B21L, 2) - 0.5) * 3.8;
				double uAcross = across + arc;
				long centerBand = Math.round(uAcross / spacing);
				double arcCos = WorldgenMath.fastCos(along * 0.023 + arcPhase) * (arcAmp * 0.023)
						- WorldgenMath.fastSin(along * 0.011 - arcPhase * 0.5) * (arcAmp * 0.55 * 0.011);

				for (long bandId = centerBand - 2; bandId <= centerBand + 2; bandId++) {
					long bHash = WorldgenMath.mix64(sHash ^ (bandId * 0x9E3779B97F4A7C15L));
					if (((bHash >>> 4) & 255L) < 48L) {
						continue;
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

					double dArcDAlong = arcCos + bandSkew;
					double perpNorm = 1.0 / Math.sqrt(1.0 + dArcDAlong * dArcDAlong);
					float distBlocks = (float) (Math.abs(uAcross - (bandId * spacing + bandOffset - along * bandSkew)) * perpNorm);

					float wRand = ((segHash >>> 14) & 255L) / 255.0f;
					float pinchWave = 0.5f + 0.5f * (float) WorldgenMath.fastSin(along * 0.085 + (segHash & 1023L) * 0.01);
					float wNoise = (float) WorldgenMath.fbm2D(wx * 0.026, wz * 0.026, segHash ^ 0x4C11DB7L, 2);
					float widthT = (float) WorldgenMath.smoothstep(0.12, 0.86, wRand * 0.45f + wNoise * 0.35f + pinchWave * 0.20f);
					float baseHalfW = 0.78f + (1.45f + swarmScaleStyle * 0.85f) * (widthT * widthT);
					float effHalfW = baseHalfW * (0.36f + 0.64f * segTipEnv);
					if (distBlocks >= effHalfW) {
						continue;
					}

					float dRand = ((segHash >>> 22) & 255L) / 255.0f;
					float dNoise = (float) WorldgenMath.fbm2D(wx * 0.021, wz * 0.021, segHash ^ 0xA29E13C7L, 2);
					float depthT = (float) Math.sqrt(WorldgenMath.smoothstep(0.10, 0.88, dRand * 0.55f + dNoise * 0.45f));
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

		double rWx = (WorldgenMath.fbm2D(wx * 0.009, wz * 0.009, worldSeed ^ 0x2B71C409L, 2) - 0.5) * 28.0
				+ (WorldgenMath.fbm2D(wx * 0.032, wz * 0.032, worldSeed ^ 0x5A1C3E8BL, 2) - 0.5) * 11.0
				+ (WorldgenMath.fbm2D(wx * 0.085, wz * 0.085, worldSeed ^ 0x13D8F2A1L, 2) - 0.5) * 3.5;
		double rWz = (WorldgenMath.fbm2D(wx * 0.009, wz * 0.009, worldSeed ^ 0x6E95A13DL, 2) - 0.5) * 28.0
				+ (WorldgenMath.fbm2D(wx * 0.032, wz * 0.032, worldSeed ^ 0xB4719C2EL, 2) - 0.5) * 11.0
				+ (WorldgenMath.fbm2D(wx * 0.085, wz * 0.085, worldSeed ^ 0x7E49C02DL, 2) - 0.5) * 3.5;

		boolean hitAny = false;

		double ridge = WorldgenMath.sampleVoronoiRidge((wx + rWx) * 0.0068, (wz + rWz) * 0.0068, worldSeed ^ 0xC4EA55E5L) * 0.85;
		double pinchMod = 0.5 + 0.5 * WorldgenMath.fastSin(wx * 0.052 - wz * 0.044 + ((worldSeed >>> 11) & 255));
		double wBase = WorldgenMath.fbm2D(wx * 0.017, wz * 0.017, worldSeed ^ 0x4C11DB7L, 2);
		float rWidthT = (float) WorldgenMath.smoothstep(0.14, 0.84, wBase * 0.72 + pinchMod * 0.28);
		double ridgeLimit = 0.016 + 0.068 * (rWidthT * rWidthT);
		if (ridge < ridgeLimit) {
			float rDepthT = (float) Math.sqrt(WorldgenMath.smoothstep(0.12, 0.86,
					WorldgenMath.fbm2D(wx * 0.015, wz * 0.015, worldSeed ^ 0x9E3779B1L, 2) * 0.75 + wBase * 0.25));
			float u = (float) (ridge / ridgeLimit);
			float vProfile = steepFracturedProfile(u, wx, wz, worldSeed ^ 0xC4EA55E5L);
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
}
