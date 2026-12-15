package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Deterministyczny, niezmienniczy względem translacji i granic chunków profil 3D ściany klifu cielenia:
 * zastępuje płaską pionową ścianę 90° ciągłą linią termicznych podcięć przy tafli wody,
 * wklęsłych zatok i blizn cielenia, pionowych pęknięć oraz wysuniętych żeber seraków z przewieszkami.
 */
final class SiaCliffProfile3D {
	private SiaCliffProfile3D() {
	}

	/**
	 * Wyznacza i zapisuje w {@code out} ciągłe w płaszczyźnie (wx, wz) parametry profilu 3D klifu
	 * dla kolumny leżącej w komórce cielenia, sprzężone z {@code ribFactor}
	 * ({@code +1} = wysunięte żebro seraka, {@code -1} = wklęsła zatoka cielenia).
	 */
	static void populateCliffColumnParams(
			int wx,
			int wz,
			float groundedWeight,
			float cliffThreshold,
			float freeboard,
			float waterDepth,
			float calvingBlend,
			double fluteWave,
			float ribFactor,
			boolean anyImpounded,
			boolean isWallCrack,
			long worldSeed,
			SiaColumnSample out
	) {
		float cliffFrontSigned = (groundedWeight - cliffThreshold) * SiaGlacierConfig.CELL_SIZE;
		out.cliffFrontSigned = cliffFrontSigned;
		out.cliffRibFactor = ribFactor;

		float calvingMask = (float) WorldgenMath.smoothstep(0.15, 0.55, calvingBlend);
		float waterDepthMask = (float) WorldgenMath.smoothstep(0.5, 3.0, waterDepth);
		float damSafety = anyImpounded ? 0.35f : 1.0f;
		out.cliffDamSafety = damSafety;

		float wallFade = cliffFrontSigned >= 0.0f
				? (float) WorldgenMath.smoothstep(0.96, 0.78, groundedWeight)
				: (float) WorldgenMath.smoothstep(0.06, 0.16, groundedWeight);
		out.cliffWallFade = wallFade * calvingMask;

		// Wklęsłe zatoki mają głębszą grotę podcięcia termicznego na linii wody,
		// a wysunięte żebra seraków zachowują mocniejsze podparcie przy tafli wody.
		float bayWeight = WorldgenMath.clamp(0.5f - ribFactor * 0.5f, 0.0f, 1.0f);
		float ribWeight = 1.0f - bayWeight;

		double grottoA = WorldgenMath.fastSin(wx * 0.092 + wz * 0.074 + ((worldSeed >>> 6) & 255));
		double grottoB = WorldgenMath.fastCos(wx * 0.056 - wz * 0.104 + ((worldSeed >>> 14) & 255));
		float grottoRaw = 0.5f + 0.5f * (float) (grottoA * 0.62 + grottoB * 0.38);
		float fluteStrength = WorldgenMath.clamp((float) ((fluteWave + 0.09) / 0.18), 0.0f, 1.0f);
		float alcoveFactor = WorldgenMath.clamp(0.32f + 0.38f * grottoRaw + 0.20f * fluteStrength + 0.25f * bayWeight, 0.32f, 1.15f);

		float heightScale = (float) WorldgenMath.smoothstep(3.0, 9.5, freeboard);
		out.cliffUndercutDepth = (1.50f + 2.35f * alcoveFactor) * heightScale * waterDepthMask * damSafety;
		out.cliffUndercutArchH = Math.min(Math.max(1.8f, freeboard * 0.42f), 2.2f + 2.6f * alcoveFactor);

		// Wysunięte żebra seraków i górne przewieszki na wysokich ścianach nad głęboką wodą
		double ribWave = WorldgenMath.fastSin(wx * 0.132 - wz * 0.112 + ((worldSeed >>> 9) & 255)) * 0.60
				+ WorldgenMath.fastCos(wx * 0.080 + wz * 0.142 + ((worldSeed >>> 17) & 255)) * 0.40;
		float ribNorm = WorldgenMath.clamp((float) (ribWave * 0.5 + 0.5), 0.0f, 1.0f);
		float tallMask = (float) WorldgenMath.smoothstep(6.0, 13.5, freeboard);
		float crackSuppress = isWallCrack ? 0.0f : 1.0f;
		float buttressBoost = 0.55f + 0.90f * ribWeight;
		out.cliffOverhangReach = (0.28f + 1.25f * ribNorm) * buttressBoost * tallMask * waterDepthMask * crackSuppress;

		out.cliffWarp = (float) (WorldgenMath.fastSin(wx * 0.055 + wz * 0.048 + ((worldSeed >>> 11) & 255)) * 1.4);
	}

	/**
	 * Wyznacza parametry profilu 3D dla czoła lodowca B nasuwającego się na niższy lodowiec A
	 * (styl klifu cielenia: podcięcie w strefie kontaktu z lodowcem A, pionowe żebra seraków i przewieszki).
	 */
	static void populateThrustCliffParams(
			int wx,
			int wz,
			float distIntoCliff,
			float wallH,
			double fluteWave,
			float ribFactor,
			boolean isThrustCrack,
			long worldSeed,
			SiaColumnSample out
	) {
		float frontSigned = distIntoCliff * (4.0f * SiaGlacierConfig.CELL_SIZE);
		out.cliffFrontSigned = frontSigned;
		out.cliffRibFactor = ribFactor;
		out.cliffDamSafety = 1.0f;

		float wallMask = (float) WorldgenMath.smoothstep(3.8, 7.2, wallH);
		float wallFade = frontSigned >= 0.0f
				? (1.0f - (float) WorldgenMath.smoothstep(0.055, 0.095, distIntoCliff))
				: (float) WorldgenMath.smoothstep(-0.065, -0.012, distIntoCliff);
		out.cliffWallFade = wallFade * wallMask;

		float bayWeight = WorldgenMath.clamp(0.5f - ribFactor * 0.5f, 0.0f, 1.0f);
		float ribWeight = 1.0f - bayWeight;

		double grottoA = WorldgenMath.fastSin(wx * 0.092 + wz * 0.074 + ((worldSeed >>> 6) & 255));
		double grottoB = WorldgenMath.fastCos(wx * 0.056 - wz * 0.104 + ((worldSeed >>> 14) & 255));
		float grottoRaw = 0.5f + 0.5f * (float) (grottoA * 0.62 + grottoB * 0.38);
		float fluteStrength = WorldgenMath.clamp((float) ((fluteWave + 0.045) / 0.09), 0.0f, 1.0f);
		float alcoveFactor = WorldgenMath.clamp(0.28f + 0.36f * grottoRaw + 0.18f * fluteStrength + 0.22f * bayWeight, 0.28f, 1.05f);

		float heightScale = (float) WorldgenMath.smoothstep(4.5, 10.5, wallH);
		out.cliffUndercutDepth = (0.65f + 1.05f * alcoveFactor) * heightScale;
		out.cliffUndercutArchH = Math.min(Math.max(1.6f, wallH * 0.32f), 1.8f + 1.9f * alcoveFactor);

		double ribWave = WorldgenMath.fastSin(wx * 0.132 - wz * 0.112 + ((worldSeed >>> 9) & 255)) * 0.60
				+ WorldgenMath.fastCos(wx * 0.080 + wz * 0.142 + ((worldSeed >>> 17) & 255)) * 0.40;
		float ribNorm = WorldgenMath.clamp((float) (ribWave * 0.5 + 0.5), 0.0f, 1.0f);
		float tallMask = (float) WorldgenMath.smoothstep(6.0, 12.0, wallH);
		float crackSuppress = isThrustCrack ? 0.0f : 1.0f;
		float buttressBoost = 0.55f + 0.90f * ribWeight;
		out.cliffOverhangReach = (0.28f + 1.15f * ribNorm) * buttressBoost * tallMask * crackSuppress;

		out.cliffWarp = (float) (WorldgenMath.fastSin(wx * 0.055 + wz * 0.048 + ((worldSeed >>> 11) & 255)) * 1.4);
	}

	/**
	 * Zwraca poziome przesunięcie ściany klifu w blokach na wysokości {@code y}:
	 * wartości ujemne rzeźbią w głąb lodu (ciągłe podcięcie wodne, pionowe szczeliny i wklęsłe blizny cielenia),
	 * wartości dodatnie wysuwają spójne żebra seraków i przewieszki do przodu.
	 */
	static float evalWallShift(
			int wx,
			int y,
			int wz,
			int waterLevel,
			int iceCoreTopY,
			SiaColumnSample sample,
			long worldSeed
	) {
		float fade = sample.cliffWallFade;
		if (fade <= 0.001f) {
			return 0.0f;
		}
		int dy = y - waterLevel;
		int freeboard = Math.max(3, iceCoreTopY - waterLevel);
		float hNorm = WorldgenMath.clamp((float) dy / freeboard, 0.0f, 1.0f);

		// 1. Ciągłe łukowe podcięcie termiczne przy linii wody (z zachowaniem podwodnego kila y <= waterLevel - 2)
		float undercutShift = 0.0f;
		if (dy >= -1 && dy <= sample.cliffUndercutArchH && sample.cliffUndercutDepth > 0.05f) {
			float archFactor;
			if (dy < 0) {
				archFactor = 0.50f;
			} else if (dy == 0) {
				archFactor = 0.98f;
			} else {
				float u = (y - (waterLevel + 0.5f)) / Math.max(1.2f, sample.cliffUndercutArchH - 0.5f);
				archFactor = u < 1.0f ? (float) Math.pow(Math.max(0.0f, 1.0f - u * u), 1.35) : 0.0f;
			}
			undercutShift = -sample.cliffUndercutDepth * archFactor;
		}

		// 2. Wysunięcie górnej części żeber seraków i spójnych przewieszek powyżej strefy falowania
		float overhangRamp = (float) WorldgenMath.smootherstep(0.24, 0.76, hNorm);
		float overhangShift = sample.cliffOverhangReach * overhangRamp;

		// 3. Wklęsłe blizny cielenia, pionowe szczeliny kolumnowe i półki strat na ścianie
		float facetShift = 0.0f;
		if (dy > 0 && y <= iceCoreTopY - 2) {
			double warp = sample.cliffWarp;
			double diagScar = WorldgenMath.fastSin(y * 0.22 + (wx * 0.105 - wz * 0.095) + warp) * 0.62
					+ WorldgenMath.fastCos(y * 0.17 - (wx * 0.085 + wz * 0.115) - warp * 0.6) * 0.38;

			// Wyraźniejsze tarasowe półki strat w połowie ściany (asymetryczny uskok skośnych warstw lodu)
			double strataPhase = y * 0.44 + (wx * 0.045 - wz * 0.038) + warp * 0.75 + ((worldSeed >>> 19) & 255);
			double strataLedge = WorldgenMath.fastSin(strataPhase + 0.45 * WorldgenMath.fastSin(strataPhase)) * 0.38;

			// Pionowe spękania kolumnowe dzielące ścianę na pionowe granie (ref/img.png i ref/img_1.png)
			double vertPhase = (wx * 0.145 - wz * 0.132) + warp * 0.45 + y * 0.035;
			double vertAbs = Math.abs(WorldgenMath.fastSin(vertPhase));
			float vertFissure = vertAbs < 0.26
					? -(float) ((1.0 - vertAbs / 0.26) * 1.15 * WorldgenMath.smoothstep(1.0, 4.0, dy))
					: 0.0f;

			// Delikatny uskok półkowy w okolicy środka wysokości ściany
			double midStepWave = WorldgenMath.fastSin(wx * 0.072 + wz * 0.064 + ((worldSeed >>> 23) & 255));
			float midStep = (midStepWave > 0.15 && freeboard >= 8)
					? (hNorm < 0.48f ? 0.45f : -0.55f) * (float) WorldgenMath.smoothstep(0.15, 0.55, midStepWave)
					: 0.0f;

			float rawFacet = (float) (diagScar * 0.85 + strataLedge) + vertFissure + midStep;
			float midEnv = (float) (WorldgenMath.smoothstep(0.0, 2.2, dy)
					* (1.0 - WorldgenMath.smoothstep(iceCoreTopY - 3.0, iceCoreTopY - 1.0, y)));
			if (rawFacet < 0.0f) {
				rawFacet *= sample.cliffDamSafety;
			}
			facetShift = rawFacet * midEnv;
		} else if (dy > 0) {
			double warp = sample.cliffWarp;
			double crownJitter = WorldgenMath.fastSin(wx * 0.11 - wz * 0.09 + warp) * 0.16;
			facetShift = (float) crownJitter;
		}

		float total = (undercutShift + overhangShift + facetShift) * fade;
		// Twarda ochrona dachu korony w głębi klifu: nie wycinaj stropu na ostatnich 2 blokach rdzenia lodu
		if (sample.cliffFrontSigned >= 0.0f && y >= iceCoreTopY - 1 && total < 0.0f) {
			return 0.0f;
		}
		return total;
	}

	/**
	 * Skanuje kolumnę przed progiem 2D klifu ({@code cliffFrontSigned < 0}) w dół od {@code iceCoreTopY},
	 * szukając spójnej, co najmniej 3-blokowej górnej przewieszki lodowej zawieszonej min. 3 bloki nad wodą.
	 * Zwraca dolne Y przewieszki lub {@link Integer#MIN_VALUE}, jeśli przewieszka nie występuje.
	 */
	static int findForwardOverhangBottomY(
			int wx,
			int wz,
			int waterLevel,
			int iceCoreTopY,
			SiaColumnSample sample,
			long worldSeed
	) {
		if (sample.cliffWallFade <= 0.02f || sample.cliffOverhangReach <= 0.35f) {
			return Integer.MIN_VALUE;
		}
		int minOverhangY = waterLevel + 3;
		if (iceCoreTopY - minOverhangY < 2) {
			return Integer.MIN_VALUE;
		}
		int botY = Integer.MAX_VALUE;
		for (int y = iceCoreTopY; y >= minOverhangY; y--) {
			float shift = evalWallShift(wx, y, wz, waterLevel, iceCoreTopY, sample, worldSeed);
			if (sample.cliffFrontSigned + shift >= 0.0f) {
				botY = y;
			} else {
				break;
			}
		}
		if (botY == Integer.MAX_VALUE || iceCoreTopY - botY < 2) {
			return Integer.MIN_VALUE;
		}
		return botY;
	}
}
