package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Ewaluator kolumny granicy czoła cielenia nad jeziorem (Przypadek A):
 * wyznacza pionowy, żłobiony klif 90° opadający do głębokiej wody z zaokrągloną koroną,
 * pęknięciami Woronoja i podwodnym kilem, albo kolumnę proglacjalną tuż przed ścianą.
 */
final class SiaCliffColumnEvaluator {
	private SiaCliffColumnEvaluator() {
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

		// Łagodne łukowe zaokrąglenia sylwetki ściany + żłobienia seraków + niezmiennicze względem translacji pęknięcia w ścianie
		double arcWave = WorldgenMath.fastSin(wx * 0.048 + wz * 0.041 + ((worldSeed >>> 5) & 255)) * 0.065
				+ WorldgenMath.fastCos(wx * 0.037 - wz * 0.052 + ((worldSeed >>> 14) & 255)) * 0.045;
		double fluteWave = WorldgenMath.fastSin(worldWaveA * 1.35 + ((worldSeed >>> 8) & 255)) * 0.055
				+ WorldgenMath.fastCos(worldWaveB * 2.15 - ((worldSeed >>> 16) & 255)) * 0.025;
		double wallCrackRidge = WorldgenMath.sampleVoronoiRidge(wx * (1.0 / 24.0), wz * (1.0 / 24.0), worldSeed ^ 0x51A7C4AC1L);
		double wallCrackGateWave = WorldgenMath.fastSin(wx * 0.043 - wz * 0.037 + ((worldSeed >>> 21) & 255)) * 0.65
				+ WorldgenMath.fastCos(wx * 0.029 + wz * 0.049 + ((worldSeed >>> 13) & 255)) * 0.35;
		float wallCrackGate = (float) WorldgenMath.smoothstep(-0.05, 0.45, wallCrackGateWave);
		float crackNotch = (wallCrackRidge < 0.14 && wallCrackGate > 0.05f)
				? (float) ((1.0 - wallCrackRidge / 0.14) * 0.12 * wallCrackGate)
				: 0.0f;
		float cliffThreshold = 0.45f + (float) (arcWave + fluteWave) + crackNotch;

		if (groundedWeight >= cliffThreshold && groundedWeight > 0.01f) {
			// Hydrostatyczna powierzchnia S liczona tylko z narożników z lodem utrzymuje koronę klifu wysoko aż po samą krawędź
			float sGrounded = groundedSurfSum / groundedWeight;
			float hGrounded = (h00 * w00 + h10 * w10 + h01 * w01 + h11 * w11) / groundedWeight;
			float distIntoCliff = groundedWeight - cliffThreshold;
			boolean isSheerFace = distIntoCliff < 0.17f;
			boolean isFluteRecess = isSheerFace && fluteWave > 0.022;

			float topYFloat = sGrounded;
			if (anyImpounded && topYFloat < bestLakeW + SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE) {
				topYFloat = bestLakeW + SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE;
			}

			// Wygaszenie rzeźbienia korony przed tylną granicą komórki 8x8 (groundedWeight -> 1.0),
			// aby między strefą klifu (Przypadek A) a trzonem lodowca (Przypadek C) nie powstawał prosty schodek.
			float borderFade = (float) WorldgenMath.smoothstep(0.95, 0.72, groundedWeight);

			// Proporcjonalne do wysokości, wyraźne zaokrąglenie górnej korony ściany w dół (~15-20% wysokości ściany):
			// 1) szeroki, ciągły łuk korony przechodzący bezszwowo w Przypadek C (oparty na distBackBroad),
			// 2) ciaśniejsze zawinięcie samego nosa klifu przy krawędzi urwiska (wygaszane przed granicą z Przypadkiem C).
			float availFreeboard = Math.max(0.0f, topYFloat - bestLakeW);
			float safeFloorFreeboard = anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 4.0f;
			float wallRefH = Math.max(0.0f, hGrounded - 1.5f);
			float distBackBroad = SiaBicubicSampler.sampleCliffBackDist(
					field, idx00, idx10, idx01, idx11, w00, w10, w01, w11, 0.45f + (float) arcWave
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
			float totalCrownDrop = broadCrownDrop + lipDrop;
			if (totalCrownDrop > 0.005f && availFreeboard > safeFloorFreeboard) {
				topYFloat = Math.max(bestLakeW + safeFloorFreeboard, topYFloat - totalCrownDrop);
			}

			// Wyraźne pionowe pęknięcie (2..3 bloki szerokości) wcinające się 2..5 bloków w głąb ściany klifu (bez przebijania zapory jeziora)
			boolean isWallCrack = false;
			if (wallCrackRidge < 0.18 && wallCrackGate > 0.15f && distIntoCliff < 0.56f && borderFade > 0.01f) {
				float crackCenter = (float) WorldgenMath.smoothstep(0.18, 0.02, wallCrackRidge);
				float depthFade = (1.0f - (float) WorldgenMath.smootherstep(0.06, 0.56, distIntoCliff)) * borderFade;
				float crackStrength = crackCenter * depthFade * wallCrackGate;
				if (crackStrength > 0.18f) {
					float maxCrackCut = Math.max(0.0f, (topYFloat - bestLakeW) - safeFloorFreeboard);
					float cut = Math.min(maxCrackCut, crackStrength * Math.min(2.6f, availFreeboard * 0.24f));
					if (cut > 0.45f) {
						topYFloat -= cut;
						isWallCrack = wallCrackRidge < 0.125 && depthFade * wallCrackGate > 0.45f;
					}
				}
			}

			float cliffOgiveCoord = sGrounded * 0.44f + Math.min(28.0f, rockD) * 0.20f;
			double cliffWarp = WorldgenMath.fastSin(wx * 0.028 + wz * 0.021 + ((worldSeed >>> 10) & 255)) * 1.15
					+ WorldgenMath.fastCos(wx * 0.019 - wz * 0.031 + ((worldSeed >>> 18) & 255)) * 0.75;
			float cliffOgiveWave = (float) WorldgenMath.fastSin(cliffOgiveCoord * 0.34 + cliffWarp);
			out.ogiveWave = cliffOgiveWave;

			double cliffSnowPatch = WorldgenMath.fastSin(wx * 0.032 + wz * 0.027 + ((worldSeed >>> 22) & 255)) * 0.09
					+ WorldgenMath.fastCos(wx * 0.017 - wz * 0.023 + ((worldSeed >>> 28) & 255)) * 0.06;
			float cliffSnowSignal = zoneVal + cliffOgiveWave * 0.06f + (float) cliffSnowPatch;
			// Ciągła pokrywa śnieżna korony klifu aż po sam skraj urwiska (bez płaskich wycięć PACKED_ICE na zaśnieżonym lodowcu)
			float cliffSnowCover = isWallCrack ? 0.0f : (float) WorldgenMath.smoothstep(-0.22, 0.16, cliffSnowSignal);

			// Organiczny mikro-relief ablacyjny na nagim lodzie korony klifu (spójny z Przypadkiem C na tylnej granicy)
			float cliffBareWeight = 1.0f - (float) WorldgenMath.smoothstep(0.05, 0.45, cliffSnowCover);
			float cliffReliefRamp = (float) WorldgenMath.smoothstep(0.12, 0.32, distIntoCliff) * borderFade;
			if (cliffBareWeight > 0.01f && !isWallCrack && cliffReliefRamp > 0.01f && hGrounded >= 2.5f) {
				double cWarpX = WorldgenMath.fastSin(wx * 0.041 - wz * 0.033 + ((worldSeed >>> 5) & 255)) * 4.5;
				double cWarpZ = WorldgenMath.fastCos(wx * 0.037 + wz * 0.044 + ((worldSeed >>> 15) & 255)) * 4.5;
				double hummock = WorldgenMath.fastSin((wx + cWarpX) * 0.125 + (wz + cWarpZ) * 0.095 + ((worldSeed >>> 6) & 255)) * 0.38
						+ WorldgenMath.fastCos((wx + cWarpX) * 0.195 - (wz + cWarpZ) * 0.165 + ((worldSeed >>> 14) & 255)) * 0.24
						+ WorldgenMath.fastSin(wx * 0.068 - wz * 0.082 + ((worldSeed >>> 24) & 255)) * 0.24;
				float reliefAmp = cliffBareWeight * cliffReliefRamp * (float) WorldgenMath.smoothstep(2.5, 6.0, hGrounded);
				float candidateTop = topYFloat + (float) hummock * reliefAmp;
				if (candidateTop > bestLakeW + safeFloorFreeboard) {
					topYFloat = candidateTop;
				}
			}

			float freeboard = Math.max(anyImpounded ? SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE : 8.0f, topYFloat - bestLakeW);

			float distBack = SiaBicubicSampler.sampleCliffBackDist(
					field, idx00, idx10, idx01, idx11, w00, w10, w01, w11, cliffThreshold
			);
			int keelBotY = SiaBicubicSampler.computeUnderwaterKeelBottomY(wx, wz, bestLakeW, distBack, worldSeed);

			out.hasIce = true;
			out.isSheerCliff = isSheerFace;
			out.isFluteRecess = isFluteRecess;
			out.isCrevasse = isWallCrack;
			out.snowCover = cliffSnowCover;
			boolean hasSnowLayer = !isWallCrack && cliffSnowCover >= SiaGlacierConfig.SNOW_LAYER_MIN_COVER;
			out.hasSnowLayer = hasSnowLayer;
			out.hasSnowSurface = !isWallCrack && cliffSnowCover >= SiaGlacierConfig.SNOW_LAYER_FULL_COVER;
			out.rawThickness = freeboard;
			out.renderThickness = freeboard;
			if (hasSnowLayer) {
				// Płynne wyrównanie wysokości śniegu na granicy z nagim lodem: przy snowCover -> 0.18 średni poziom
				// śniegu pokrywa się dokładnie ze średnią wysokością bloków lodu (topYFloat + 0.5), a w głąb czapy narasta o +0.5b
				float snowRamp = (float) WorldgenMath.smoothstep(SiaGlacierConfig.SNOW_LAYER_MIN_COVER, 0.70, cliffSnowCover);
				float snowSurfF = Math.max(bestLakeW + safeFloorFreeboard, topYFloat - 0.50f * (1.0f - snowRamp));
				out.topYFloat = snowSurfF;
				int totalEighths = Math.round(snowSurfF * 8.0f);
				out.iceTopY = Math.floorDiv(totalEighths, 8);
				out.snowCapLayers = totalEighths - out.iceTopY * 8;
				// Niezależna wysokość warstwy lodu (rdzenia pod śniegiem) z własnym zaokrągleniem przy krawędzi klifu
				float baseSnowDepth = isFluteRecess
						? 2.0f
						: (2.0f + (float) WorldgenMath.smoothstep(SiaGlacierConfig.SNOW_LAYER_MIN_COVER, 0.90, cliffSnowCover) * 0.85f);
				float snowDepth = Math.max(1.5f, baseSnowDepth * (1.0f - 0.25f * cliffEdgeT * cliffEdgeT));
				float iceBevelDrop = Math.min(0.85f, cliffLipDrop * 0.45f + broadCrownDrop * 0.10f) * cliffEdgeT * cliffEdgeT;
				float minIceCoreY = Math.min(out.iceTopY - 1.0f, bestLakeW + 2.0f);
				float iceCoreF = Math.max(minIceCoreY, snowSurfF - snowDepth - iceBevelDrop);
				out.iceCoreTopYFloat = Math.min(snowSurfF - 1.5f, iceCoreF);
				out.iceCoreTopY = Math.min(out.iceTopY - 1, (int) Math.floor(out.iceCoreTopYFloat));
			} else {
				out.topYFloat = topYFloat;
				out.iceTopY = (int) Math.floor(topYFloat);
				out.snowCapLayers = 0;
				out.iceCoreTopYFloat = topYFloat;
				out.iceCoreTopY = out.iceTopY;
			}
			out.iceBottomY = keelBotY;
			out.wallIntensity = (byte) Math.min(100, Math.max(55, Math.round(freeboard * 3.8f)));
		} else {
			// Bezpośrednio przed ścianą cielenia: fosa wody roztopowej, kasza lodowa, góry lodowe, odłamki i kry
			// (na suchych skalnych brzegach fiordu, gdzie groundY >= waterLevel, placeInChunk pomija strefę proglacjalną)
			if (bestImpW != SiaGlacierConfig.UNSET_LAKE) {
				out.isImpoundedLake = true;
				out.impoundedWaterY = bestImpW;
			}
			float cliffWallH = groundedWeight > 0.01f ? (groundedSurfSum / groundedWeight - bestLakeW) : 16.0f;
			float distFront = Math.max(0.5f, (cliffThreshold - groundedWeight) * SiaGlacierConfig.CELL_SIZE * 1.15f);
			SiaProglacialEvaluator.evaluateProglacialWaterColumn(
					field, wx, wz, distFront, bestLakeW, bedInterp, Math.max(12.0f, cliffWallH), out
			);
		}
	}
}
