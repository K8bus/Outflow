package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.icefloe.FloePlateSample;
import com.k8bus.outflow.worldgen.feature.icefloe.IceFloeVoronoiSampler;
import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Ewaluator Nano pojedynczej kolumny świata {@code (wx, wz)} dla {@link BasinGlacierPlan}:
 * obsługuje tryb pełnodolinowy {@link CryoRegime#GLACIAL_WALL} (lodowiec, klif cielenia, jezioro proglacjalne)
 * oraz tryb równinnych spiętrzeń brzegowych {@link CryoRegime#ICE_SHOVE_PLAINS} (torosy).
 */
public final class BasinGlacierColumnEvaluator {
	private BasinGlacierColumnEvaluator() {
	}

	/**
	 * Główna funkcja ewaluacji Nano dla pojedynczej kolumny świata {@code (wx, wz)}.
	 * Dla trybu {@code GLACIAL_WALL} deleguje do {@link #evaluateGlacialWallColumn},
	 * a dla {@code ICE_SHOVE_PLAINS} interpoluje dwuliniowo dane basenu jeziora i wywołuje {@link #evaluateIceShoveColumn}.
	 */
	public static void evaluateColumn(BasinGlacierPlan plan, int wx, int wz, BasinGlacierColumnSample out) {
		out.reset();
		if (wx < plan.minBlockX || wx > plan.maxBlockX || wz < plan.minBlockZ || wz > plan.maxBlockZ) {
			return;
		}
		if (plan.mode == CryoRegime.GLACIAL_WALL) {
			evaluateGlacialWallColumn(plan, wx, wz, out);
			return;
		}

		LakeBasinData lake = plan.lake;
		if (wx < lake.minBlockX || wx > lake.maxBlockX || wz < lake.minBlockZ || wz > lake.maxBlockZ) {
			return;
		}
		int cellShift = lake.cellShift;
		int gx = (wx >> cellShift) - lake.cellMinX;
		int gz = (wz >> cellShift) - lake.cellMinZ;
		int gridW = lake.gridW;
		int gridH = lake.gridH;
		if (gx < 0 || gx + 1 >= gridW || gz < 0 || gz + 1 >= gridH) {
			return;
		}

		int idx00 = gz * gridW + gx;
		int idx01 = idx00 + gridW;
		byte b00 = lake.inBasin[idx00];
		byte b10 = lake.inBasin[idx00 + 1];
		byte b01 = lake.inBasin[idx01];
		byte b11 = lake.inBasin[idx01 + 1];
		int basinCorners = b00 + b10 + b01 + b11;
		if (basinCorners == 0) {
			return;
		}

		int cellSize = 1 << cellShift;
		int cellMask = cellSize - 1;
		double invCellSize = 1.0 / cellSize;
		double fx = (wx & cellMask) * invCellSize;
		double fz = (wz & cellMask) * invCellSize;

		double w0 = b00 + (b10 - b00) * fx;
		double w1 = b01 + (b11 - b01) * fx;
		double basinWeight = w0 + (w1 - w0) * fz;

		double h0 = lake.cornerHeights[idx00] + (lake.cornerHeights[idx00 + 1] - lake.cornerHeights[idx00]) * fx;
		double h1 = lake.cornerHeights[idx01] + (lake.cornerHeights[idx01 + 1] - lake.cornerHeights[idx01]) * fx;
		double interpH = h0 + (h1 - h0) * fz;

		double d0 = plan.distFromRimBlocks[idx00] + (plan.distFromRimBlocks[idx00 + 1] - plan.distFromRimBlocks[idx00]) * fx;
		double d1 = plan.distFromRimBlocks[idx01] + (plan.distFromRimBlocks[idx01 + 1] - plan.distFromRimBlocks[idx01]) * fx;
		double distFromRim = d0 + (d1 - d0) * fz;

		double nx0 = plan.edgeNormalX[idx00] + (plan.edgeNormalX[idx00 + 1] - plan.edgeNormalX[idx00]) * fx;
		double nx1 = plan.edgeNormalX[idx01] + (plan.edgeNormalX[idx01 + 1] - plan.edgeNormalX[idx01]) * fx;
		double nz0 = plan.edgeNormalZ[idx00] + (plan.edgeNormalZ[idx00 + 1] - plan.edgeNormalZ[idx00]) * fx;
		double nz1 = plan.edgeNormalZ[idx01] + (plan.edgeNormalZ[idx01 + 1] - plan.edgeNormalZ[idx01]) * fx;
		double enx = nx0 + (nx1 - nx0) * fz;
		double enz = nz0 + (nz1 - nz0) * fz;
		double nLen = Math.hypot(enx, enz);
		if (nLen > 1.0e-4) {
			enx /= nLen;
			enz /= nLen;
		} else {
			enx = plan.pushDirX;
			enz = plan.pushDirZ;
		}
		evaluateIceShoveColumn(plan, wx, wz, cellSize, basinCorners, basinWeight, interpH, distFromRim, enx, enz, out);
	}

	/**
	 * Ewaluuje kolumnę trybu {@code GLACIAL_WALL}:
	 * <ul>
	 *   <li>Za klifem cielenia (lub dla samodzielnego lodowca): interpoluje siatkę dolinną, dodaje falowanie
	 *       firnu/ogiwów, poprzeczne szczeliny lodowcowe, żłobienia klifu, smugi moreny i kwantyzację na warstwy śniegu.</li>
	 *   <li>Przed klifem cielenia (tylko wewnątrz konturu jeziora): generuje jezioro proglacjalne ze śryżem (brash ice)
	 *       przy klifie, górami lodowymi, growlerami oraz głazami brzegowymi.</li>
	 * </ul>
	 */
	private static void evaluateGlacialWallColumn(
			BasinGlacierPlan plan,
			int wx,
			int wz,
			BasinGlacierColumnSample out
	) {
		LakeBasinData lake = plan.lake;
		int waterLevel = plan.baseLevel;
		int cellShift = plan.cellShift;
		int cellSize = 1 << cellShift;
		int cellMask = cellSize - 1;
		double invCellSize = 1.0 / cellSize;
		double fx = (wx & cellMask) * invCellSize;
		double fz = (wz & cellMask) * invCellSize;

		float dx = wx - plan.centroidX;
		float dz = wz - plan.centroidZ;
		float proj = dx * plan.pushDirX + dz * plan.pushDirZ;
		float perp = -dx * plan.pushDirZ + dz * plan.pushDirX;
		out.flowProj = proj;

		// Zakrzywione czoło klifu typu Perito Moreno + głębokie pionowe żłobienia (filary i szczeliny)
		float flowSpan = Math.max(16.0f, plan.maxFlowProj - plan.minFlowProj);
		float baseFront = ValleyGlacierFieldBuilder.computeEffectiveFront(plan.frontProj, flowSpan, plan.maxPerpSpan, perp, plan.arcPhaseOffset);

		double fluteWaveA = Math.abs(Math.sin(perp * 0.22 + plan.arcPhaseOffset * 0.7));
		double fluteWaveB = Math.abs(Math.sin(perp * 0.47 - plan.arcPhaseOffset * 1.9 + Math.sin(perp * 0.11) * 1.4));
		double fluteOffset = (fluteWaveA * 3.8 + fluteWaveB * 2.0) - 2.9;
		boolean inFluteRecess = fluteWaveA < 0.32 || fluteWaveB < 0.26;

		float effectiveFront = baseFront + (float) fluteOffset;
		float distBehindCliff = effectiveFront - proj;
		out.faceDist = distBehindCliff;
		out.isFluteRecess = inFluteRecess;

		// =========================================================================
		// KRĘTY LODOWIEC DOLINNY (LUB CZĘŚĆ ZA KLIFEM CIELENIA DLA LODOWCA JEZIORNEGO)
		// =========================================================================
		if (lake == null || distBehindCliff >= 0.0f) {
			if (plan.valleyGlacierMask == null || plan.vGridW <= 1 || plan.vGridH <= 1) {
				return;
			}
			int vx = (wx >> cellShift) - plan.vCellMinX;
			int vz = (wz >> cellShift) - plan.vCellMinZ;
			if (vx < 0 || vx + 1 >= plan.vGridW || vz < 0 || vz + 1 >= plan.vGridH) {
				return;
			}
			int vIdx00 = vz * plan.vGridW + vx;
			int vIdx01 = vIdx00 + plan.vGridW;
			byte m00 = plan.valleyGlacierMask[vIdx00];
			byte m10 = plan.valleyGlacierMask[vIdx00 + 1];
			byte m01 = plan.valleyGlacierMask[vIdx01];
			byte m11 = plan.valleyGlacierMask[vIdx01 + 1];
			int gCorners = m00 + m10 + m01 + m11;
			if (gCorners == 0) {
				return;
			}

			double mw0 = m00 + (m10 - m00) * fx;
			double mw1 = m01 + (m11 - m01) * fx;
			double glacierWeight = mw0 + (mw1 - mw0) * fz;
			if (gCorners < 4 && glacierWeight < 0.05) {
				return;
			}

			double top0 = plan.valleyIceTopY[vIdx00] + (plan.valleyIceTopY[vIdx00 + 1] - plan.valleyIceTopY[vIdx00]) * fx;
			double top1 = plan.valleyIceTopY[vIdx01] + (plan.valleyIceTopY[vIdx01 + 1] - plan.valleyIceTopY[vIdx01]) * fx;
			double baseTopY = top0 + (top1 - top0) * fz;

			double th0 = plan.valleyTerrainH[vIdx00] + (plan.valleyTerrainH[vIdx00 + 1] - plan.valleyTerrainH[vIdx00]) * fx;
			double th1 = plan.valleyTerrainH[vIdx01] + (plan.valleyTerrainH[vIdx01 + 1] - plan.valleyTerrainH[vIdx01]) * fx;
			double interpTerrainH = th0 + (th1 - th0) * fz;

			double dw0 = plan.valleyDistFromWallBlocks[vIdx00] + (plan.valleyDistFromWallBlocks[vIdx00 + 1] - plan.valleyDistFromWallBlocks[vIdx00]) * fx;
			double dw1 = plan.valleyDistFromWallBlocks[vIdx01] + (plan.valleyDistFromWallBlocks[vIdx01 + 1] - plan.valleyDistFromWallBlocks[vIdx01]) * fx;
			double distFromWall = dw0 + (dw1 - dw0) * fz;

			// Zakrzywione współrzędne spływu (flowS = długość wzdłuż osi doliny, curvedPerp = przesunięcie w bok od osi!)
			float flowCoord = proj;
			float perpCoord = perp;
			if (plan.valleyFlowS != null && plan.valleyPerp != null) {
				double fs0 = plan.valleyFlowS[vIdx00] + (plan.valleyFlowS[vIdx00 + 1] - plan.valleyFlowS[vIdx00]) * fx;
				double fs1 = plan.valleyFlowS[vIdx01] + (plan.valleyFlowS[vIdx01 + 1] - plan.valleyFlowS[vIdx01]) * fx;
				flowCoord = (float) (fs0 + (fs1 - fs0) * fz);

				double fp0 = plan.valleyPerp[vIdx00] + (plan.valleyPerp[vIdx00 + 1] - plan.valleyPerp[vIdx00]) * fx;
				double fp1 = plan.valleyPerp[vIdx01] + (plan.valleyPerp[vIdx01 + 1] - plan.valleyPerp[vIdx01]) * fx;
				perpCoord = (float) (fp0 + (fp1 - fp0) * fz);
			}
			out.flowProj = flowCoord;

			double approxThickness = baseTopY - Math.min(waterLevel, interpTerrainH);
			if (baseTopY < interpTerrainH - 14.0 && gCorners < 4) {
				return;
			}

			// Skalujemy rzeźbę powierzchni względem lokalnej grubości lodu, aby cienkie nosy jęzorów były gładkie
			float localIceDepth = (float) Math.max(0.0, baseTopY - interpTerrainH);
			float reliefScale = (float) WorldgenMath.smoothstep(2.0, 12.0, Math.max(localIceDepth, approxThickness * 0.45));

			// Współrzędne odkształcone ścinaniem prędkości (środek płynie szybciej niż boki przy ścianach -> łuki!)
			float perpNorm = Math.min(1.25f, Math.abs(perpCoord) / Math.max(18.0f, plan.valleyHalfWidth));
			double shearArc = perpNorm * perpNorm * Math.min(18.0, plan.valleyHalfWidth * 0.22);
			double warpP = shearArc
					+ Math.sin(perpCoord * 0.055 + plan.arcPhaseOffset) * 3.8
					+ Math.cos(flowCoord * 0.048 - plan.arcPhaseOffset) * 2.4;

			// Płynne, rzeźbione wiatrem fale firnu i ogiwów na dachu lodowca (bez schodkowych artefaktów)
			double waveA = Math.sin((flowCoord + warpP * 0.85) * 0.055 + plan.arcPhaseOffset);
			double waveB = Math.sin(perpCoord * 0.048 - flowCoord * 0.022 + plan.arcPhaseOffset * 1.7);
			double waveC = Math.cos((flowCoord - perpCoord * 0.45) * 0.095 - plan.arcPhaseOffset * 0.6);
			double smoothSwell = waveA * 0.50 + waveB * 0.32 + waveC * 0.18;
			float maxDeckAmp = Math.min(1.65f, Math.max(0.65f, plan.wallHeight * 0.055f));
			float seracRelief = (float) (smoothSwell * maxDeckAmp) * reliefScale;

			// Łukowate, poprzeczne szczeliny lodowcowe (blue ice) tnące w poprzek spływu doliny
			double crevPhase = Math.abs(Math.sin((flowCoord + warpP * 1.05) * 0.14));
			boolean isCrevasse = false;
			float crevCut = 0.0f;
			float distFromTerminus = lake != null ? distBehindCliff : Math.max(0.0f, plan.spineLength - flowCoord);
			if (plan.wallHeight >= 8.0f && distFromTerminus > 3.5f && distFromWall > 6.0 && localIceDepth > 6.5f) {
				if (crevPhase < 0.085) {
					isCrevasse = true;
					float t = (float) (1.0 - crevPhase / 0.085);
					crevCut = (t * t) * Math.min(3.6f, Math.min(localIceDepth * 0.35f, plan.wallHeight * 0.16f));
				}
			}

			// Rzeźbione wcięcia w linii korony klifu na żłobieniach (tylko dla lodowców jeziornych)
			float fluteSkyline = (lake != null && distBehindCliff < 4.8f && inFluteRecess)
					? -Math.min(2.2f, plan.wallHeight * 0.09f) * reliefScale
					: 0.0f;

			// Ciemny gruz moreny bocznej wzdłuż ścian skalnych + kręta wstęga moreny środkowej
			boolean moraineStreak = false;
			if (plan.valleyHalfWidth >= 20.0f && plan.wallHeight >= 9.0f && distFromTerminus > 8.0f && !isCrevasse && smoothSwell > -0.25) {
				double streakPos = perpNorm + Math.sin(flowCoord * 0.038 + plan.arcPhaseOffset) * 0.085;
				if ((distFromWall < 8.5 && distFromWall > 1.0 && Math.sin(flowCoord * 0.10 + perpCoord * 0.07) > 0.10)
						|| (plan.valleyHalfWidth >= 30.0f && Math.abs(streakPos - 0.42) < 0.052 && Math.sin(flowCoord * 0.08 - perpCoord * 0.06) > 0.02)) {
					moraineStreak = true;
				}
			}

			// Lodowce jeziorne mają pionowy klif cielenia; samodzielne jęzory w suchych dolinach mają łagodne, zaokrąglone czoło
			boolean sheerFace = lake != null && distBehindCliff <= 4.2f;

			// Kwantyzacja wysokości dachu do 1/8 bloku -> liczba warstw śniegu (0..7) daje gładkie krzywizny!
			double exactTopY = baseTopY + seracRelief + fluteSkyline - crevCut;
			int qEighths = (int) Math.round(exactTopY * 8.0);
			int topY = Math.floorDiv(qEighths, 8);
			int snowCapLayers = (!sheerFace && !isCrevasse && !moraineStreak) ? Math.floorMod(qEighths, 8) : 0;

			out.hasIce = true;
			out.isCrevasse = isCrevasse;
			out.isMoraineStreak = moraineStreak;
			out.isSheerFace = sheerFace;
			out.iceTopY = topY;
			out.snowCapLayers = snowCapLayers;
			out.iceBottomY = Math.min(waterLevel - 2, (int) Math.floor(interpTerrainH) - 2);
			out.wallIntensity = (byte) Math.min(100, Math.max(18, Math.round((localIceDepth / Math.max(1.0f, plan.wallHeight)) * 85.0f)));
			return;
		}

		// =========================================================================
		// PRZED KLIFEM CIELENIA -> JEZIORO PROGLACJALNE (ŚCIŚLE WEWNĄTRZ BASENU!)
		// Suche zbocza doliny przed klifem pozostają nienaruszonym naturalnym lasem/skałą!
		// =========================================================================
		if (lake == null || wx < lake.minBlockX || wx > lake.maxBlockX || wz < lake.minBlockZ || wz > lake.maxBlockZ) {
			return;
		}
		int gx = (wx >> cellShift) - lake.cellMinX;
		int gz = (wz >> cellShift) - lake.cellMinZ;
		int gridW = lake.gridW;
		int gridH = lake.gridH;
		if (gx < 0 || gx + 1 >= gridW || gz < 0 || gz + 1 >= gridH) {
			return;
		}
		int idx00 = gz * gridW + gx;
		int idx01 = idx00 + gridW;
		byte b00 = lake.inBasin[idx00];
		byte b10 = lake.inBasin[idx00 + 1];
		byte b01 = lake.inBasin[idx01];
		byte b11 = lake.inBasin[idx01 + 1];
		int basinCorners = b00 + b10 + b01 + b11;
		if (basinCorners == 0) {
			return;
		}

		double w0 = b00 + (b10 - b00) * fx;
		double w1 = b01 + (b11 - b01) * fx;
		double basinWeight = w0 + (w1 - w0) * fz;

		double h0 = lake.cornerHeights[idx00] + (lake.cornerHeights[idx00 + 1] - lake.cornerHeights[idx00]) * fx;
		double h1 = lake.cornerHeights[idx01] + (lake.cornerHeights[idx01 + 1] - lake.cornerHeights[idx01]) * fx;
		double interpH = h0 + (h1 - h0) * fz;

		boolean inLakeContour = basinCorners == 4 || (basinWeight >= 0.30 && interpH <= waterLevel + 1.5);
		if (!inLakeContour) {
			return;
		}

		double d0 = plan.distFromRimBlocks[idx00] + (plan.distFromRimBlocks[idx00 + 1] - plan.distFromRimBlocks[idx00]) * fx;
		double d1 = plan.distFromRimBlocks[idx01] + (plan.distFromRimBlocks[idx01 + 1] - plan.distFromRimBlocks[idx01]) * fx;
		double distFromRim = d0 + (d1 - d0) * fz;

		out.isLagoon = true;
		float distInFront = -distBehindCliff;

		// 1. Pas białego śryżu / gruzu lodowego (brash ice) na linii wody przy samej stopie klifu (0..7.5 bloku)
		if (distInFront <= 7.5f) {
			double brashEdge = 3.2 + Math.sin(perp * 0.16 + plan.arcPhaseOffset) * 2.2
					+ Math.cos(perp * 0.37 - plan.arcPhaseOffset) * 1.4;
			if (distInFront <= brashEdge) {
				double brashNoise = WorldgenMath.sampleVoronoiRidge(wx * 0.34, wz * 0.34, plan.lakeSeed ^ 0xB4A5L);
				if (brashNoise > (distInFront / Math.max(1.0, brashEdge)) * 0.55) {
					out.isBrashApron = true;
				}
			}
		}

		// 2. Rzeźbione, asymetryczne góry lodowe odłupane od klifu z podwodnymi półkami niebieskiego lodu
		if (distInFront >= 4.0f && distFromRim >= 4.5) {
			GlacialIcebergSampler.sampleCalvedIceberg(wx, wz, plan.lakeSeed, distInFront, plan.wallHeight, waterLevel, interpH, out);
		}

		// 3. Świeżo odłupane odłamy lodu (growlery) blisko czoła (dalej na jeziorze IceFloePhase tnie wielokątne kry!)
		if (!out.isIceberg && distInFront >= 1.5f && distInFront <= 26.0f && distFromRim >= 1.0) {
			GlacialIcebergSampler.sampleFloatingGrowlers(wx, wz, plan.lakeSeed, distInFront, distFromRim, waterLevel, interpH, out);
		}

		// 4. Pojedyncze ciemne głazy polodowcowe wystające z bardzo płytkiego żwirowego brzegu
		if (!out.isIceberg && !out.isGrowler && distFromRim < 3.2 && interpH >= waterLevel - 1.6 && interpH <= waterLevel + 0.4) {
			long bh = WorldgenMath.mix64(plan.lakeSeed ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L) ^ 0x570AE1L);
			if (((bh >>> 48) & 0xFFL) < 11L) {
				out.isShoreBoulder = true;
			}
		}
	}

	/**
	 * Ewaluuje schodkowe, wielokątne spiętrzenia lodu na brzegu (torosy – tryb {@code ICE_SHOVE_PLAINS}):
	 * współdzieli siatkę kier Woronoja z {@link IceFloePhase}, schodkowo podnosi kolejne płyty ku nawietrznemu
	 * brzegowi i opiera je litym lodem aż do gruntu (bez podcięć ani warstwy ziemi).
	 */
	private static void evaluateIceShoveColumn(
			BasinGlacierPlan plan,
			int wx,
			int wz,
			int cellSize,
			int basinCorners,
			double basinWeight,
			double interpH,
			double distFromRim,
			double edgeNormalX,
			double edgeNormalZ,
			BasinGlacierColumnSample out
	) {
		int waterLevel = plan.lake.waterLevel;
		if (basinWeight < 0.04) {
			return;
		}
		// Nigdy nie zasypuj wysokich suchych pagórków ponad taflą zamarzniętego jeziora
		if (interpH > waterLevel + 4.5 && basinCorners < 4) {
			return;
		}

		// Zgodność normalnej tego odcinka brzegu z regionalnym kierunkiem naporu lodu z MegaRegion
		double pushAlign = edgeNormalX * plan.pushDirX + edgeNormalZ * plan.pushDirZ;
		double angle = Math.atan2(wz - plan.centroidZ, wx - plan.centroidX);
		double arcWave = Math.sin(angle * 2.0 + plan.arcPhaseOffset) * 0.40
				+ Math.cos(angle * 3.0 - plan.arcPhaseOffset * 1.3) * 0.25
				+ Math.sin(angle * 5.0 + plan.arcPhaseOffset * 0.7) * 0.14;

		double rawStrength = (pushAlign * 0.72 + 0.28) + arcWave * 0.48;
		float arcStrength = (float) WorldgenMath.smoothstep(0.14, 0.78, rawStrength);
		if (arcStrength <= 0.03f) {
			return;
		}

		// Czy kolumna leży w konturze wody jeziora czy już na lądowym brzegu (shore lip)
		boolean inWaterContour = basinCorners == 4 || (basinWeight >= 0.35 && interpH <= waterLevel + 0.5);
		double relX = wx - plan.centroidX;
		double relZ = wz - plan.centroidZ;
		out.flowProj = (float) (relX * plan.pushDirX + relZ * plan.pushDirZ);

		// Siatka wielokątów Woronoja współdzielona z IceFloePhase:
		// każda kra dostaje JEDNĄ stałą, płaską wysokość liczoną w swoim środku (cellCenterX, cellCenterZ),
		// dzięki czemu płyty schodkowo pną się coraz wyżej ku brzegowi z wyraźnymi szczelinami między nimi!
		FloePlateSample plate = out.plateScratch;
		IceFloeVoronoiSampler.sampleFloePlate(wx, wz, plan.worldSeed, plate);

		// Próbkujemy odległość od brzegu i kierunek naporu w ŚRODKU TEJ KRY, żeby cała miała płaski wierzch!
		double cPx = plate.cellCenterX;
		double cPz = plate.cellCenterZ;
		float rCenter = samplePlanSignedRimDist(plan, cPx, cPz);
		double cAngle = Math.atan2(cPz - plan.centroidZ, cPx - plan.centroidX);
		double cArcWave = Math.sin(cAngle * 2.0 + plan.arcPhaseOffset) * 0.40
				+ Math.cos(cAngle * 3.0 - plan.arcPhaseOffset * 1.3) * 0.25
				+ Math.sin(cAngle * 5.0 + plan.arcPhaseOffset * 0.7) * 0.14;
		float[] cNorm = out.normScratch;
		samplePlanEdgeNormal(plan, cPx, cPz, cNorm);
		double cPushAlign = cNorm[0] * plan.pushDirX + cNorm[1] * plan.pushDirZ;
		float cArcStrength = (float) WorldgenMath.smoothstep(0.14, 0.78, (cPushAlign * 0.72 + 0.28) + cArcWave * 0.48);
		if (cArcStrength <= 0.05f) {
			return;
		}

		float rampLen = plan.shoveRampLength * (0.75f + 0.30f * cArcStrength);
		if (rCenter > rampLen) {
			return;
		}
		// Trzymamy spiętrzone kry ściśle wewnątrz basenu + na bezpośrednim pasie brzegu
		if (!inWaterContour && basinWeight < 0.10) {
			return;
		}

		double broadCrest = 0.88
				+ 0.15 * Math.sin(cPx * 0.045 - cPz * 0.052 + plan.arcPhaseOffset)
				+ 0.09 * Math.cos(cPx * 0.088 + cPz * 0.071);
		float peakH = plan.wallHeight * cArcStrength * (float) broadCrest;
		if (peakH < 1.3f) {
			return;
		}

		// Postęp rampy t: 0.0 daleko na tafli jeziora -> 1.0 na samym grzbiecie spiętrzenia przy brzegu
		float t = Math.max(0.0f, Math.min(1.0f, 1.0f - (Math.max(0.0f, rCenter) / Math.max(2.0f, rampLen))));
		float rampCurve = 0.20f * t + 0.80f * (float) Math.pow(t, 1.45);
		// Delikatna losowość per kra, żeby sąsiednie płyty układały się na wyraźnych stopniach (+1, +2, +3, +4...)
		float cellJitter = ((((plate.cellHash >>> 16) & 0xFFL) / 255.0f) - 0.45f) * (0.85f + 0.55f * t);
		float rawSlabHeight = peakH * rampCurve + cellJitter;
		if (rawSlabHeight < 0.95f) {
			// Zostawiamy otwartą taflę dla IceFloePhase, który wyrenderuje zwykłe płaskie kry!
			return;
		}

		double gapThresh = t < 0.35f ? 0.105 : 0.085;
		boolean isPlateSeam = plate.edgeDist < gapThresh;
		boolean isPlateIceRim = plate.edgeDist < gapThresh + 0.085;
		boolean isBareIceSlab = ((plate.cellHash >>> 48) & 7L) < 3L;
		if (isPlateSeam && t < 0.30f && inWaterContour) {
			return;
		}

		int slabBlocksAbove = Math.max(1, Math.round(rawSlabHeight));
		if (isPlateSeam) {
			slabBlocksAbove = Math.max(1, slabBlocksAbove - 1);
		}

		boolean shoreLip = !inWaterContour;

		out.hasIce = true;
		out.isShoreLip = shoreLip;
		out.isSheerFace = shoreLip;
		out.isFluteRecess = isPlateSeam || isPlateIceRim;
		out.isCrevasse = isBareIceSlab;
		out.overhangUndercutHeight = 0;
		out.faceDist = Math.max(0.0f, rCenter);
		out.iceTopY = waterLevel + slabBlocksAbove;
		out.snowCapLayers = 0;
		double inset = Math.max(0.0, plate.edgeDist - gapThresh);
		double centerNorm = Math.min(1.0, inset / 0.30);
		long spikeHash = WorldgenMath.mix64(plan.worldSeed ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L));
		double spikeRoll = (spikeHash & 0xFFFFL) / 65536.0;
		int extraSpike = spikeRoll > 0.85 ? 3 : (spikeRoll > 0.62 ? 2 : (spikeRoll > 0.42 ? 1 : 0));
		int dynamicKeel = Math.min(6, Math.max(1, (int) Math.round(centerNorm * (1.8 + slabBlocksAbove * 0.45)) + extraSpike));
		out.iceBottomY = waterLevel - dynamicKeel;
		out.wallIntensity = (byte) Math.min(100, Math.max(12, Math.round((slabBlocksAbove / Math.max(1.0f, plan.wallHeight)) * 85.0f)));
	}

	/** Interpoluje dwuliniowo odległość punktu {@code (wx, wz)} od brzegu basenu jeziora (w blokach). */
	private static float samplePlanSignedRimDist(BasinGlacierPlan plan, double wx, double wz) {
		LakeBasinData lake = plan.lake;
		double gxF = wx / (1 << lake.cellShift) - lake.cellMinX;
		double gzF = wz / (1 << lake.cellShift) - lake.cellMinZ;
		int gx0 = (int) Math.floor(gxF);
		int gz0 = (int) Math.floor(gzF);
		if (gx0 < 0 || gx0 + 1 >= lake.gridW || gz0 < 0 || gz0 + 1 >= lake.gridH) {
			return 0.0f;
		}
		double fx = gxF - gx0;
		double fz = gzF - gz0;
		int idx00 = gz0 * lake.gridW + gx0;
		int idx01 = idx00 + lake.gridW;
		double d0 = plan.distFromRimBlocks[idx00] + (plan.distFromRimBlocks[idx00 + 1] - plan.distFromRimBlocks[idx00]) * fx;
		double d1 = plan.distFromRimBlocks[idx01] + (plan.distFromRimBlocks[idx01 + 1] - plan.distFromRimBlocks[idx01]) * fx;
		return (float) (d0 + (d1 - d0) * fz);
	}

	/** Interpoluje dwuliniowo i normalizuje wygładzoną normalną brzegową w punkcie {@code (wx, wz)} do tablicy {@code outNorm}. */
	private static void samplePlanEdgeNormal(BasinGlacierPlan plan, double wx, double wz, float[] outNorm) {
		LakeBasinData lake = plan.lake;
		double gxF = wx / (1 << lake.cellShift) - lake.cellMinX;
		double gzF = wz / (1 << lake.cellShift) - lake.cellMinZ;
		int gx0 = Math.max(0, Math.min(lake.gridW - 2, (int) Math.floor(gxF)));
		int gz0 = Math.max(0, Math.min(lake.gridH - 2, (int) Math.floor(gzF)));
		double fx = Math.max(0.0, Math.min(1.0, gxF - gx0));
		double fz = Math.max(0.0, Math.min(1.0, gzF - gz0));
		int idx00 = gz0 * lake.gridW + gx0;
		int idx01 = idx00 + lake.gridW;
		double nx0 = plan.edgeNormalX[idx00] + (plan.edgeNormalX[idx00 + 1] - plan.edgeNormalX[idx00]) * fx;
		double nx1 = plan.edgeNormalX[idx01] + (plan.edgeNormalX[idx01 + 1] - plan.edgeNormalX[idx01]) * fx;
		double nz0 = plan.edgeNormalZ[idx00] + (plan.edgeNormalZ[idx00 + 1] - plan.edgeNormalZ[idx00]) * fx;
		double nz1 = plan.edgeNormalZ[idx01] + (plan.edgeNormalZ[idx01 + 1] - plan.edgeNormalZ[idx01]) * fx;
		float nx = (float) (nx0 + (nx1 - nx0) * fz);
		float nz = (float) (nz0 + (nz1 - nz0) * fz);
		float len = (float) Math.hypot(nx, nz);
		if (len > 1.0e-4f) {
			outNorm[0] = nx / len;
			outNorm[1] = nz / len;
		} else {
			outNorm[0] = plan.pushDirX;
			outNorm[1] = plan.pushDirZ;
		}
	}
}
