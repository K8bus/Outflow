package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;

/**
 * Budowniczy gęstej siatki zalanego lodowcem koryta doliny wokół kręgosłupa {@link ValleySpine}:
 * realizuje BFS rozlewania lodu do ścian skalnych, BFS odległości od ścian i otwartych krawędzi,
 * wygaszanie brzegów, wygładzanie 2D powierzchni lodu oraz uszczelnianie styku ze skałą.
 */
final class ValleyGlacierFieldBuilder {
	/** Wartość wartownicza oznaczająca, że wysokość terenu w danej komórce siatki nie została jeszcze spróbkowana. */
	private static final short UNSET_HEIGHT = Short.MIN_VALUE;
	private static final int[] DX4 = {1, -1, 0, 0};
	private static final int[] DZ4 = {0, 0, 1, -1};

	private ValleyGlacierFieldBuilder() {
	}

	/**
	 * Wynik zalania koryta doliny lodowcem przez {@link #buildCurvedValleyGlacierField}:
	 * ciasno spakowana siatka maski, terenu, wysokości wierzchu lodu, odległości od ścian,
	 * współrzędnych kręgosłupa oraz statystyk kontaktu ze ścianami vs ucieczki na otwarty teren.
	 */
	record ValleyFloodResult(
			int vCellMinX,
			int vCellMinZ,
			int vGridW,
			int vGridH,
			byte[] mask,
			short[] terrainH,
			float[] iceTopY,
			short[] distFromWallBlocks,
			float[] flowS,
			float[] perp,
			float valleyHalfWidth,
			int glacierCellCount,
			int maxGlacierTopY,
			int wallContactCount,
			int openEscapeCount
	) {
	}

	/**
	 * Zalewa krętą dolinę górską lodowcem od ściany do ściany wokół wyznaczonego kręgosłupa {@link ValleySpine}.
	 * Rozszerza maskę BFS-em w boki aż do styku z litymi zboczami (100% szczelnie bez szpar!),
	 * jednocześnie blokując przelewanie się przez niskie przełęcze i powstawanie wiszącego lodu nad nizinami.
	 */
	static ValleyFloodResult buildCurvedValleyGlacierField(
			RegionProfile profile,
			LakeBasinData lake,
			int baseLevel,
			int cellShift,
			FastHeightSampler heightSampler,
			ValleySpine spine,
			float centroidX,
			float centroidZ,
			float flowX,
			float flowZ,
			float minProj,
			float maxProj,
			float frontProj,
			float maxAbsPerp,
			float wallHeight,
			float arcPhaseOffset
	) {
		int cellSize = 1 << cellShift;
		int halfCell = cellSize >> 1;
		int waterLevel = baseLevel;
		float flowSpan = Math.max(16.0f, maxProj - minProj);

		// Ciasny bounding box obejmujący kręgosłup (+ basen jeziora jeśli istnieje) z marginesem na szerokość doliny
		float maxSpineHW = 28.0f;
		float minSX = Float.POSITIVE_INFINITY;
		float maxSX = Float.NEGATIVE_INFINITY;
		float minSZ = Float.POSITIVE_INFINITY;
		float maxSZ = Float.NEGATIVE_INFINITY;
		for (int i = 0; i < spine.count(); i++) {
			if (spine.x()[i] < minSX) minSX = spine.x()[i];
			if (spine.x()[i] > maxSX) maxSX = spine.x()[i];
			if (spine.z()[i] < minSZ) minSZ = spine.z()[i];
			if (spine.z()[i] > maxSZ) maxSZ = spine.z()[i];
			if (spine.maxHalfW()[i] > maxSpineHW) maxSpineHW = spine.maxHalfW()[i];
		}
		int pad = (int) Math.ceil(maxSpineHW * 1.25f) + cellSize * 3;
		int minWX = Math.round(minSX) - pad;
		int maxWX = Math.round(maxSX) + pad;
		int minWZ = Math.round(minSZ) - pad;
		int maxWZ = Math.round(maxSZ) + pad;
		if (lake != null) {
			minWX = Math.min(minWX, lake.minBlockX - cellSize * 2);
			maxWX = Math.max(maxWX, lake.maxBlockX + cellSize * 2);
			minWZ = Math.min(minWZ, lake.minBlockZ - cellSize * 2);
			maxWZ = Math.max(maxWZ, lake.maxBlockZ + cellSize * 2);
		}

		int sCellMinX = (minWX >> cellShift) - 1;
		int sCellMaxX = (maxWX >> cellShift) + 1;
		int sCellMinZ = (minWZ >> cellShift) - 1;
		int sCellMaxZ = (maxWZ >> cellShift) + 1;

		// Ograniczamy okno robocze do 128x128 komórek (wystarcza na szerokie doliny i chroni pamięć/czas CPU)
		int maxSide = 128;
		if (sCellMaxX - sCellMinX + 1 > maxSide) {
			int centerCx = Math.round((minSX + maxSX) * 0.5f) >> cellShift;
			sCellMinX = centerCx - (maxSide >> 1);
			sCellMaxX = sCellMinX + maxSide - 1;
		}
		if (sCellMaxZ - sCellMinZ + 1 > maxSide) {
			int centerCz = Math.round((minSZ + maxSZ) * 0.5f) >> cellShift;
			sCellMinZ = centerCz - (maxSide >> 1);
			sCellMaxZ = sCellMinZ + maxSide - 1;
		}

		int sW = sCellMaxX - sCellMinX + 1;
		int sH = sCellMaxZ - sCellMinZ + 1;
		int sArea = sW * sH;

		short[] sTerrainH = new short[sArea];
		Arrays.fill(sTerrainH, UNSET_HEIGHT);
		byte[] sMask = new byte[sArea];
		// Stan komórki: 0 = nieodwiedzona, 1 = zalana lodowcem, 2 = styk ze ścianą górską, 3 = otwarta krawędź ucieczki
		byte[] sState = new byte[sArea];
		byte[] sCoreProtected = new byte[sArea];
		float[] sRawTargetY = new float[sArea];
		float[] sFlowS = new float[sArea];
		float[] sPerp = new float[sArea];
		Arrays.fill(sFlowS, Float.NaN);

		// Kopiujemy już spróbkowane wysokości narożników jeziora (zero zbędnych wywołań gęstości 3D!)
		if (lake != null) {
			for (int lz = 0; lz < lake.gridH; lz++) {
				int sz = (lake.cellMinZ + lz) - sCellMinZ;
				if (sz < 0 || sz >= sH) continue;
				int lRow = lz * lake.gridW;
				int sRow = sz * sW;
				for (int lx = 0; lx < lake.gridW; lx++) {
					int sx = (lake.cellMinX + lx) - sCellMinX;
					if (sx < 0 || sx >= sW) continue;
					sTerrainH[sRow + sx] = lake.cornerHeights[lRow + lx];
				}
			}
		}

		float frontBuffer = cellSize * 1.5f;
		float headPad = cellSize * 1.25f;
		float tipPad = lake != null ? frontBuffer : cellSize * 1.0f;
		int maxGlacierCells = profile == RegionProfile.MEGA ? 2400 : 1400;

		int[] queue = new int[sArea];
		int qHead = 0;
		int qTail = 0;
		int glacierCount = 0;
		int wallContactCount = 0;
		int openEscapeCount = 0;
		ValleySpine.SpineProjection projOut = new ValleySpine.SpineProjection();

		// 1a. Zasiewamy kolejkę BFS wzdłuż każdego odcinka kręgosłupa doliny (od góry do dołu!)
		for (int seg = 0; seg < spine.count() - 1; seg++) {
			float x0 = spine.x()[seg];
			float z0 = spine.z()[seg];
			float dx = spine.x()[seg + 1] - x0;
			float dz = spine.z()[seg + 1] - z0;
			float segLen = (float) Math.hypot(dx, dz);
			int steps = Math.max(1, (int) Math.ceil(segLen / Math.max(2.0f, cellSize * 0.65f)));
			for (int st = 0; st <= steps; st++) {
				float u = st / (float) steps;
				float px = x0 + dx * u;
				float pz = z0 + dz * u;
				int cx = Math.round(px) >> cellShift;
				int cz = Math.round(pz) >> cellShift;
				int sx = cx - sCellMinX;
				int sz = cz - sCellMinZ;
				if (sx <= 1 || sx >= sW - 2 || sz <= 1 || sz >= sH - 2) continue;
				int sIdx = sz * sW + sx;
				if (sState[sIdx] != 0) continue;

				int wx = (cx << cellShift) + halfCell;
				int wz = (cz << cellShift) + halfCell;
				if (lake != null) {
					float ldx = wx - centroidX;
					float ldz = wz - centroidZ;
					float lProj = ldx * flowX + ldz * flowZ;
					float lPerp = -ldx * flowZ + ldz * flowX;
					float effFront = computeEffectiveFront(frontProj, flowSpan, maxAbsPerp, lPerp, arcPhaseOffset);
					if (effFront - lProj < -frontBuffer) continue;
				}
				spine.projectPoint(wx, wz, headPad, tipPad, projOut);
				float pNorm = Math.min(1.3f, projOut.absPerp / Math.max(16.0f, projOut.maxHalfW));
				float crown = (1.0f - pNorm * pNorm * 0.55f) * Math.min(2.0f, projOut.thickness * 0.09f);
				float targetY = projOut.iceTopY + crown;

				int nh = sTerrainH[sIdx];
				if (nh == UNSET_HEIGHT) {
					nh = heightSampler.sampleHeight(cx << cellShift, cz << cellShift);
					sTerrainH[sIdx] = (short) nh;
				}
				if (nh < targetY) {
					sState[sIdx] = 1;
					sMask[sIdx] = 1;
					sRawTargetY[sIdx] = targetY;
					sFlowS[sIdx] = projOut.s;
					sPerp[sIdx] = projOut.perp;
					queue[qTail++] = sIdx;
					glacierCount++;
				}
			}
		}

		// 1b. Dla lodowców jeziornych zasiewamy też górną część basenu za klifem cielenia (i oznaczamy ją jako chroniony rdzeń)
		if (lake != null) {
			for (int lz = 0; lz < lake.gridH; lz++) {
				int cz = lake.cellMinZ + lz;
				int sz = cz - sCellMinZ;
				if (sz <= 0 || sz >= sH - 1) continue;
				int lRow = lz * lake.gridW;
				int sRow = sz * sW;
				int wz = (cz << cellShift) + halfCell;
				for (int lx = 0; lx < lake.gridW; lx++) {
					if (lake.inBasin[lRow + lx] == 0) continue;
					int cx = lake.cellMinX + lx;
					int sx = cx - sCellMinX;
					if (sx <= 0 || sx >= sW - 1) continue;
					int wx = (cx << cellShift) + halfCell;
					float dx = wx - centroidX;
					float dz = wz - centroidZ;
					float proj = dx * flowX + dz * flowZ;
					float perp = -dx * flowZ + dz * flowX;
					float effFront = computeEffectiveFront(frontProj, flowSpan, maxAbsPerp, perp, arcPhaseOffset);
					float distBehind = effFront - proj;
					if (distBehind >= -frontBuffer) {
						int sIdx = sRow + sx;
						sCoreProtected[sIdx] = 1;
						if (sState[sIdx] == 0) {
							spine.projectPoint(wx, wz, headPad, tipPad, projOut);
							float pNorm = Math.min(1.3f, projOut.absPerp / Math.max(16.0f, projOut.maxHalfW));
							float crown = (1.0f - pNorm * pNorm * 0.55f) * Math.min(3.2f, wallHeight * 0.11f);
							sState[sIdx] = 1;
							sMask[sIdx] = 1;
							sRawTargetY[sIdx] = Math.max(waterLevel + wallHeight * 0.85f, projOut.iceTopY) + crown;
							sFlowS[sIdx] = projOut.s;
							sPerp[sIdx] = projOut.perp;
							queue[qTail++] = sIdx;
							glacierCount++;
						}
					}
				}
			}
		}

		// Śledzimy ciasny prostokąt i maksymalną połowę szerokości faktycznie zalanego lodowca
		int minFloodX = sW;
		int maxFloodX = -1;
		int minFloodZ = sH;
		int maxFloodZ = -1;
		float maxFloodPerp = maxAbsPerp;

		// Przebieg 1: 4-kierunkowy flood-fill rozlewający lód w boki od kręgosłupa aż do ścian doliny
		while (qHead < qTail) {
			int idx = queue[qHead++];
			int sx = idx % sW;
			int sz = idx / sW;
			if (sx < minFloodX) minFloodX = sx;
			if (sx > maxFloodX) maxFloodX = sx;
			if (sz < minFloodZ) minFloodZ = sz;
			if (sz > maxFloodZ) maxFloodZ = sz;

			for (int d = 0; d < 4; d++) {
				int nx = sx + DX4[d];
				int nz = sz + DZ4[d];
				if (nx < 0 || nx >= sW || nz < 0 || nz >= sH) continue;
				int nIdx = nz * sW + nx;
				if (sState[nIdx] != 0) continue;

				int ncx = sCellMinX + nx;
				int ncz = sCellMinZ + nz;
				int nwx = (ncx << cellShift) + halfCell;
				int nwz = (ncz << cellShift) + halfCell;

				if (lake != null) {
					float dx = nwx - centroidX;
					float dz = nwz - centroidZ;
					float proj = dx * flowX + dz * flowZ;
					float lPerp = -dx * flowZ + dz * flowX;
					float effFront = computeEffectiveFront(frontProj, flowSpan, maxAbsPerp, lPerp, arcPhaseOffset);
					// Nie wychodzimy poza bufor czoła klifu -> dzięki temu ściana cielenia zostaje idealnie pionowa!
					if (effFront - proj < -frontBuffer) {
						continue;
					}
				}

				spine.projectPoint(nwx, nwz, headPad, tipPad, projOut);
				if (projOut.beyondHead || (lake == null && projOut.beyondTip)) {
					sState[nIdx] = 3;
					// Zamierzona granica wygaszania przy kotle lub nosie jęzora (NIE liczy się jako niekontrolowana ucieczka!)
					continue;
				}

				float pNorm = Math.min(1.3f, projOut.absPerp / Math.max(16.0f, projOut.maxHalfW));
				float crown = (1.0f - pNorm * pNorm * 0.55f) * Math.min(2.0f, projOut.thickness * 0.09f);
				float targetY = projOut.iceTopY + crown;
				sRawTargetY[nIdx] = targetY;
				sFlowS[nIdx] = projOut.s;
				sPerp[nIdx] = projOut.perp;

				int nh = sTerrainH[nIdx];
				if (nh == UNSET_HEIGHT) {
					nh = heightSampler.sampleHeight(ncx << cellShift, ncz << cellShift);
					sTerrainH[nIdx] = (short) nh;
				}

				// Naturalne zbocze / ściana doliny wystaje ponad lód -> szczelny styk ze skałą!
				if (nh >= targetY) {
					sState[nIdx] = 2; // styk ze ścianą górską (pełna wysokość lodu wchodzi wprost w skałę!)
					wallContactCount++;
					continue;
				}

				// Sprawdzamy, czy komórka leży wewnątrz pierwotnego basenu jeziora
				boolean inLake = false;
				if (lake != null) {
					int lGx = ncx - lake.cellMinX;
					int lGz = ncz - lake.cellMinZ;
					if (lGx >= 0 && lGx < lake.gridW && lGz >= 0 && lGz < lake.gridH) {
						inLake = lake.inBasin[lGz * lake.gridW + lGx] != 0;
					}
				}

				// Szeroki zasięg boczny wyliczony z realnej odległości do ścian -> zawsze domyka dolinę od ściany do ściany!
				float t = projOut.s / Math.max(1.0f, spine.totalLength());
				float endTaper = lake == null && t > 0.80f
						? (float) Math.sqrt(Math.max(0.25, 1.0 - Math.pow((t - 0.80) / 0.24, 2.0)))
						: 1.0f;
				float allowedHalfW = Math.max(28.0f, projOut.maxHalfW * 1.15f * endTaper);

				// Zabezpieczenie przed wylaniem na boki: wypełnia U-kształtne doliny, ale blokuje wiszące ściany lodu!
				float maxDryThickness = Math.max(34.0f, projOut.thickness * 2.20f);
				boolean tooThickOverDryGround = !inLake && (targetY - nh) > maxDryThickness;
				boolean hitsSearchEdge = (nx <= 1 || nx >= sW - 2 || nz <= 1 || nz >= sH - 2);
				boolean dropsBelowValley = !inLake && nh < projOut.floorY - 22.0f;
				boolean exceedsWidth = projOut.absPerp > allowedHalfW;
				boolean exceedsBudget = glacierCount >= maxGlacierCells;

				if (hitsSearchEdge || dropsBelowValley || tooThickOverDryGround || exceedsWidth || exceedsBudget) {
					sState[nIdx] = 3; // otwarta krawędź ucieczki -> łagodnie wygasimy lód do gruntu!
					// Każda boczna granica, która nie trafiła w skałę, zlicza się jako ucieczka poza koryto
					openEscapeCount++;
					continue;
				}

				sState[nIdx] = 1;
				sMask[nIdx] = 1;
				if (projOut.absPerp > maxFloodPerp) {
					maxFloodPerp = projOut.absPerp;
				}
				queue[qTail++] = nIdx;
				glacierCount++;
			}
		}

		// Zabezpieczenie awaryjne, gdyby nic się nie zalało
		if (glacierCount == 0 || maxFloodX < minFloodX || maxFloodZ < minFloodZ) {
			int fallbackCellX = lake != null ? lake.cellMinX : (Math.round(centroidX) >> cellShift);
			int fallbackCellZ = lake != null ? lake.cellMinZ : (Math.round(centroidZ) >> cellShift);
			return new ValleyFloodResult(
					fallbackCellX, fallbackCellZ, 0, 0,
					null, null, null, null, null, null, maxAbsPerp, 0, waterLevel, 0, 0
			);
		}

		// Przepakowujemy wynik do ciasnej siatki końcowej z marginesem 1 komórki z każdej strony
		int padMinX = Math.max(0, minFloodX - 1);
		int padMaxX = Math.min(sW - 1, maxFloodX + 1);
		int padMinZ = Math.max(0, minFloodZ - 1);
		int padMaxZ = Math.min(sH - 1, maxFloodZ + 1);

		int vW = padMaxX - padMinX + 1;
		int vH = padMaxZ - padMinZ + 1;
		int vArea = vW * vH;
		int vCellMinX = sCellMinX + padMinX;
		int vCellMinZ = sCellMinZ + padMinZ;

		byte[] vMask = new byte[vArea];
		byte[] vProtected = new byte[vArea];
		short[] vTerrainH = new short[vArea];
		float[] vIceTopY = new float[vArea];
		short[] vDistWall = new short[vArea];
		float[] vFlowS = new float[vArea];
		float[] vPerp = new float[vArea];
		short[] openEdgeDist = new short[vArea];
		Arrays.fill(vDistWall, (short) -1);
		Arrays.fill(openEdgeDist, (short) -1);

		int[] wallQ = new int[vArea];
		int wallHead = 0;
		int wallTail = 0;

		int[] openQ = new int[vArea];
		int openHead = 0;
		int openTail = 0;

		for (int vz = 0; vz < vH; vz++) {
			int sz = padMinZ + vz;
			int sRow = sz * sW;
			int vRow = vz * vW;
			int ncz = vCellMinZ + vz;
			int nwz = (ncz << cellShift) + halfCell;
			for (int vx = 0; vx < vW; vx++) {
				int sx = padMinX + vx;
				int sIdx = sRow + sx;
				int vIdx = vRow + vx;

				byte st = sState[sIdx];
				vMask[vIdx] = sMask[sIdx];
				vProtected[vIdx] = sCoreProtected[sIdx];

				int th = sTerrainH[sIdx];
				if (th == UNSET_HEIGHT) {
					int ncx = vCellMinX + vx;
					th = heightSampler.sampleHeight(ncx << cellShift, ncz << cellShift);
				}
				vTerrainH[vIdx] = (short) th;

				float targetY = sRawTargetY[sIdx];
				float fS = sFlowS[sIdx];
				float fP = sPerp[sIdx];
				if (Float.isNaN(fS) || targetY == 0.0f) {
					int ncx = vCellMinX + vx;
					int nwx = (ncx << cellShift) + halfCell;
					spine.projectPoint(nwx, nwz, headPad, tipPad, projOut);
					float pNorm = Math.min(1.3f, projOut.absPerp / Math.max(16.0f, projOut.maxHalfW));
					float crown = (1.0f - pNorm * pNorm * 0.55f) * Math.min(2.0f, projOut.thickness * 0.09f);
					targetY = projOut.iceTopY + crown;
					fS = projOut.s;
					fP = projOut.perp;
				}
				vIceTopY[vIdx] = targetY;
				vFlowS[vIdx] = fS;
				vPerp[vIdx] = fP;

				if (st == 3) {
					// Otwarta krawędź ucieczki -> źródło BFS do łagodnego wygaszania brzegów jęzora
					openEdgeDist[vIdx] = 0;
					openQ[openTail++] = vIdx;
				}
				if (st == 2 || st == 3) {
					// Krawędź boczna / skalna -> źródło BFS odległości od ścian (pod pasy moreny bocznej)
					vDistWall[vIdx] = 0;
					wallQ[wallTail++] = vIdx;
				}
			}
		}

		// Przebieg 2a: BFS odległości do wnętrza WYŁĄCZNIE od otwartych krawędzi (nie rusza klifu cielenia ani ścian skalnych!)
		float featherDist = profile == RegionProfile.MEGA ? 24.0f : 16.0f;
		int maxFeatherBlocks = (int) Math.ceil(featherDist) + cellSize;
		while (openHead < openTail) {
			int idx = openQ[openHead++];
			int nextD = openEdgeDist[idx] + cellSize;
			if (nextD > maxFeatherBlocks) continue;
			int vx = idx % vW;
			int vz = idx / vW;
			for (int d = 0; d < 4; d++) {
				int nx = vx + DX4[d];
				int nz = vz + DZ4[d];
				if (nx < 0 || nx >= vW || nz < 0 || nz >= vH) continue;
				int nIdx = nz * vW + nx;
				if (openEdgeDist[nIdx] < 0 && vMask[nIdx] != 0) {
					openEdgeDist[nIdx] = (short) nextD;
					openQ[openTail++] = nIdx;
				}
			}
		}

		// Przebieg 2b: BFS odległości w głąb lodowca od skalnych ścian doliny (dla smug moreny bocznej)
		while (wallHead < wallTail) {
			int idx = wallQ[wallHead++];
			int nextD = vDistWall[idx] + cellSize;
			int vx = idx % vW;
			int vz = idx / vW;
			for (int d = 0; d < 4; d++) {
				int nx = vx + DX4[d];
				int nz = vz + DZ4[d];
				if (nx < 0 || nx >= vW || nz < 0 || nz >= vH) continue;
				int nIdx = nz * vW + nx;
				if (vDistWall[nIdx] < 0 && vMask[nIdx] != 0) {
					vDistWall[nIdx] = (short) nextD;
					wallQ[wallTail++] = nIdx;
				}
			}
		}

		// Przebieg 3: Łagodne wygaszenie powierzchni lodu do gruntu TYLKO tam, gdzie openEdgeDist < featherDist
		int maxTopY = waterLevel;
		for (int i = 0; i < vArea; i++) {
			if (vDistWall[i] < 0) {
				vDistWall[i] = (short) 256;
			}
			int od = openEdgeDist[i];
			if (od >= 0 && od < featherDist) {
				float f = (float) WorldgenMath.smoothstep(0.0, featherDist, od);
				if (vProtected[i] != 0) {
					// Rdzeń doliny i klif cielenia zachowują wysokość nawet jeśli brzeg niecki opada w pobliżu
					float minCoreY = waterLevel + wallHeight * 0.72f;
					float feathered = Math.max(minCoreY, (vTerrainH[i] - 1.5f) + (vIceTopY[i] - (vTerrainH[i] - 1.5f)) * f);
					vIceTopY[i] = Math.min(vIceTopY[i], feathered);
				} else {
					float groundAnchor = vTerrainH[i] - 1.5f;
					vIceTopY[i] = groundAnchor + (vIceTopY[i] - groundAnchor) * f;
				}
			}
		}

		// Przebieg 3b: Dwukrotne wygładzenie 2D powierzchni lodowca dla płynnej, naturalnej krzywizny alpejskiej
		// (zostawia otwartą krawędź przyklejoną do gruntu, wygładzając wnętrze i przejścia przy ścianach!)
		float[] smoothTmp = new float[vArea];
		for (int pass = 0; pass < 2; pass++) {
			System.arraycopy(vIceTopY, 0, smoothTmp, 0, vArea);
			for (int vz = 1; vz < vH - 1; vz++) {
				int vRow = vz * vW;
				for (int vx = 1; vx < vW - 1; vx++) {
					int vIdx = vRow + vx;
					if (vMask[vIdx] == 0 || openEdgeDist[vIdx] == 0) continue;
					float sum = vIceTopY[vIdx] * 4.0f;
					float wSum = 4.0f;
					for (int d = 0; d < 4; d++) {
						int nIdx = vIdx + DX4[d] + DZ4[d] * vW;
						if (vMask[nIdx] != 0 || sState[(padMinZ + (nIdx / vW)) * sW + (padMinX + (nIdx % vW))] == 2) {
							sum += vIceTopY[nIdx];
							wSum += 1.0f;
						}
					}
					smoothTmp[vIdx] = sum / wSum;
				}
			}
			System.arraycopy(smoothTmp, 0, vIceTopY, 0, vArea);
		}

		// Przebieg 3c: 1-komórkowa „uszczelka" na komórkach styku ze skałą (st == 2) sąsiadujących z lodem.
		// Ponieważ placeGlacialWallInChunk pomija kolumny gdzie groundY >= topY, lód wypełnia każdą
		// 1-blokową wnękę skalną na styk bez szpar i bez nadpisywania skały!
		byte[] sealedMask = Arrays.copyOf(vMask, vArea);
		for (int vz = 0; vz < vH; vz++) {
			int sz = padMinZ + vz;
			int sRow = sz * sW;
			int vRow = vz * vW;
			for (int vx = 0; vx < vW; vx++) {
				int vIdx = vRow + vx;
				if (vMask[vIdx] != 0) continue;
				if (sState[sRow + (padMinX + vx)] != 2) continue;
				boolean touchesIce = false;
				for (int d = 0; d < 4; d++) {
					int nx = vx + DX4[d];
					int nz = vz + DZ4[d];
					if (nx >= 0 && nx < vW && nz >= 0 && nz < vH && vMask[nz * vW + nx] != 0) {
						touchesIce = true;
						break;
					}
				}
				if (touchesIce) {
					sealedMask[vIdx] = 1;
				}
			}
		}
		vMask = sealedMask;

		for (int i = 0; i < vArea; i++) {
			if (vMask[i] != 0) {
				int roundedTop = Math.round(vIceTopY[i]);
				if (roundedTop > maxTopY) {
					maxTopY = roundedTop;
				}
			}
		}

		return new ValleyFloodResult(
				vCellMinX, vCellMinZ, vW, vH,
				vMask, vTerrainH, vIceTopY, vDistWall, vFlowS, vPerp,
				maxFloodPerp, glacierCount, maxTopY,
				wallContactCount, openEscapeCount
		);
	}

	/**
	 * Wylicza zakrzywioną linię czoła klifu cielenia w funkcji przesunięcia bocznego {@code perp}:
	 * delikatne wybrzuszenie pośrodku doliny (szybszy środek strumienia) + dwie szerokie fale zatok.
	 */
	static float computeEffectiveFront(
			float frontProj,
			float flowSpan,
			float maxPerpSpan,
			float perp,
			float arcPhaseOffset
	) {
		float perpNorm = Math.min(1.25f, Math.abs(perp) / Math.max(18.0f, maxPerpSpan * 1.15f));
		float lobeBulge = (1.0f - perpNorm * perpNorm * 0.55f) * Math.min(18.0f, flowSpan * 0.12f);
		double broadBays = Math.sin(perp * 0.042 + arcPhaseOffset) * 5.8
				+ Math.cos(perp * 0.098 - arcPhaseOffset * 1.4) * 2.8;
		return frontProj + lobeBulge + (float) broadBays;
	}
}
