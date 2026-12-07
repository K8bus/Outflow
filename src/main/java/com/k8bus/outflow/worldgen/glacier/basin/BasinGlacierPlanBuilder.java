package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import com.k8bus.outflow.worldgen.feature.CachingBiomeResolver;

/**
 * Budowniczy kompletnego {@link BasinGlacierPlan} dla niecki jeziornej ({@link CryoRegime#GLACIAL_WALL}
 * lub {@link CryoRegime#ICE_SHOVE_PLAINS}): wyznacza pole odległości od brzegu, wygładzone normalne brzegowe,
 * kierunek spływu lodowca, parametry klifu cielenia lub rampy torosów oraz siatkę doliny zasilającej.
 */
final class BasinGlacierPlanBuilder {
	private static final int[] DX4 = {1, -1, 0, 0};
	private static final int[] DZ4 = {0, 0, 1, -1};

	private BasinGlacierPlanBuilder() {
	}

	/**
	 * Buduje kompletny plan lodowca lub strefy torosów dla danego basenu jeziora:
	 * <ol>
	 *   <li>Liczy BFS-em pole odległości od brzegu, środek ciężkości i kowariancję kształtu niecki.</li>
	 *   <li>Wyznacza wygładzone normalne brzegowe (skierowane od wody ku brzegowi).</li>
	 *   <li>Dla {@code GLACIAL_WALL} dopracowuje kierunek spływu (od szczytów ku najniższemu siodłu i wzdłuż osi doliny),
	 *       ustawia pozycję klifu cielenia, mierzy ściany boczne, trasuje kręgosłup doliny zasilającej i zalewa siatkę.</li>
	 *   <li>Dla {@code ICE_SHOVE_PLAINS} wylicza wysokość i długość rampy spiętrzeń brzegowych (torosów).</li>
	 * </ol>
	 */
	static BasinGlacierPlan buildPlan(
			RegionPos.RegionContext ctx,
			MegaRegion hintMega,
			LakeBasinData lake,
			CryoRegime mode
	) {
		RegionProfile profile = ctx.profile();
		int megaX = profile.blockToMega(lake.startX);
		int megaZ = profile.blockToMega(lake.startZ);
		MegaRegion mega = (hintMega != null && hintMega.megaX == megaX && hintMega.megaZ == megaZ)
				? hintMega
				: MegaRegion.getOrCompute(ctx, megaX, megaZ);

		float[] push = new float[2];
		mega.samplePushVector(lake.startX, lake.startZ, push);
		float megaPushX = push[0];
		float megaPushZ = push[1];
		float iceFlux = mega.sampleIceFlux(lake.startX, lake.startZ);

		long lakeSeed = WorldgenMath.mix64(ctx.worldSeed()
				^ ((long) lake.startX * 0x9E3779B97F4A7C15L)
				^ ((long) lake.startZ * 0xBF58476D1CE4E5B9L));

		int gridW = lake.gridW;
		int gridH = lake.gridH;
		int gridArea = gridW * gridH;
		int cellShift = lake.cellShift;
		int cellSize = 1 << cellShift;
		int halfCell = cellSize >> 1;
		byte[] inBasin = lake.inBasin;
		short[] cornerHeights = lake.cornerHeights;

		// 1. Wielozródłowy BFS od komórek zewnętrznych (inBasin == 0) do wnętrza -> pole odległości od brzegu
		short[] distBlocks = new short[gridArea];
		Arrays.fill(distBlocks, (short) -1);
		int[] queue = new int[gridArea];
		int qHead = 0;
		int qTail = 0;

		long sumX = 0L;
		long sumZ = 0L;
		int basinCount = 0;

		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			int wz = ((lake.cellMinZ + gz) << cellShift) + halfCell;
			for (int gx = 0; gx < gridW; gx++) {
				int idx = row + gx;
				if (inBasin[idx] == 0) {
					distBlocks[idx] = 0;
					queue[qTail++] = idx;
				} else {
					int wx = ((lake.cellMinX + gx) << cellShift) + halfCell;
					sumX += wx;
					sumZ += wz;
					basinCount++;
				}
			}
		}

		float centroidX = basinCount > 0 ? (float) sumX / basinCount : lake.startX;
		float centroidZ = basinCount > 0 ? (float) sumZ / basinCount : lake.startZ;

		// Liczymy macierz kowariancji 2D kształtu basenu, aby wyrównać lodowiec wzdłuż osi wydłużonej doliny
		double covXX = 0.0;
		double covXZ = 0.0;
		double covZZ = 0.0;
		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			double dz = (((lake.cellMinZ + gz) << cellShift) + halfCell) - centroidZ;
			for (int gx = 0; gx < gridW; gx++) {
				if (inBasin[row + gx] == 0) continue;
				double dx = (((lake.cellMinX + gx) << cellShift) + halfCell) - centroidX;
				covXX += dx * dx;
				covXZ += dx * dz;
				covZZ += dz * dz;
			}
		}

		int maxDist = 0;
		while (qHead < qTail) {
			int idx = queue[qHead++];
			int dNext = distBlocks[idx] + cellSize;
			int gx = idx % gridW;
			int gz = idx / gridW;
			for (int dir = 0; dir < 4; dir++) {
				int nx = gx + DX4[dir];
				int nz = gz + DZ4[dir];
				if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
				int nIdx = nz * gridW + nx;
				if (distBlocks[nIdx] < 0) {
					distBlocks[nIdx] = (short) dNext;
					if (dNext > maxDist) maxDist = dNext;
					queue[qTail++] = nIdx;
				}
			}
		}

		// 2. Normalne brzegowe skierowane na zewnątrz (od wody w stronę najbliższego brzegu)
		float[] normX = new float[gridArea];
		float[] normZ = new float[gridArea];
		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			for (int gx = 0; gx < gridW; gx++) {
				int idx = row + gx;
				int left = gx > 0 ? distBlocks[idx - 1] : 0;
				int right = gx + 1 < gridW ? distBlocks[idx + 1] : 0;
				int up = gz > 0 ? distBlocks[idx - gridW] : 0;
				int down = gz + 1 < gridH ? distBlocks[idx + gridW] : 0;
				normX[idx] = left - right;
				normZ[idx] = up - down;
			}
		}
		smoothAndNormalize(normX, normZ, gridW, gridH, megaPushX, megaPushZ);

		double basinAreaBlocks = (double) Math.max(1, lake.basinCellCount) * cellSize * cellSize;
		float equivRadius = (float) Math.sqrt(basinAreaBlocks / Math.PI);
		float arcPhaseOffset = (((lakeSeed >>> 20) & 0xFFFFL) / 65536.0f) * (float) (Math.PI * 2.0);

		// 3. Dopracowanie wektora spływu dla GLACIAL_WALL:
		//    lód spływa w dół doliny OD najwyższego ośnieżonego masywu W STRONĘ najniższego wylotu niecki,
		//    z wyrównaniem do głównej osi doliny, aby klif cielenia rozciągał się od ściany do ściany!
		FastHeightSampler heightSampler = null;
		float flowX = megaPushX;
		float flowZ = megaPushZ;
		if (mode == CryoRegime.GLACIAL_WALL) {
			heightSampler = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			CachingBiomeResolver biomeResolver = CachingBiomeResolver.create(ctx.chunkGenerator().getBiomeSource(), ctx.randomState());
			int seaLevel = heightSampler.getSeaLevel();

			// 3a. Kierunek najniższego siodła na krawędzi niecki (naturalny wylot doliny)
			int minRimH = Integer.MAX_VALUE;
			for (int gz = 1; gz < gridH - 1; gz++) {
				int row = gz * gridW;
				for (int gx = 1; gx < gridW - 1; gx++) {
					int idx = row + gx;
					if (inBasin[idx] != 0) continue;
					if (inBasin[idx - 1] != 0 || inBasin[idx + 1] != 0
							|| inBasin[idx - gridW] != 0 || inBasin[idx + gridW] != 0) {
						int ch = cornerHeights[idx];
						if (ch < minRimH) minRimH = ch;
					}
				}
			}
			float lowRimDirX = 0.0f;
			float lowRimDirZ = 0.0f;
			int lowRimCount = 0;
			int rimBand = minRimH + 8;
			for (int gz = 1; gz < gridH - 1; gz++) {
				int row = gz * gridW;
				int wz = ((lake.cellMinZ + gz) << cellShift) + halfCell;
				for (int gx = 1; gx < gridW - 1; gx++) {
					int idx = row + gx;
					if (inBasin[idx] != 0 || cornerHeights[idx] > rimBand) continue;
					if (inBasin[idx - 1] != 0 || inBasin[idx + 1] != 0
							|| inBasin[idx - gridW] != 0 || inBasin[idx + gridW] != 0) {
						int wx = ((lake.cellMinX + gx) << cellShift) + halfCell;
						float vx = wx - centroidX;
						float vz = wz - centroidZ;
						float len = (float) Math.hypot(vx, vz);
						if (len > 1.0f) {
							lowRimDirX += vx / len;
							lowRimDirZ += vz / len;
							lowRimCount++;
						}
					}
				}
			}
			if (lowRimCount > 0) {
				float len = (float) Math.hypot(lowRimDirX, lowRimDirZ);
				if (len > 1.0e-3f) {
					lowRimDirX /= len;
					lowRimDirZ /= len;
				}
			}

			// 3b. Kierunek spływu od tylnej ściany górskiej (skierowany OD najwyższych zaśnieżonych/lodowych szczytów!)
			float headDownX = 0.0f;
			float headDownZ = 0.0f;
			float r1 = Math.max(equivRadius * 1.45f, profile == RegionProfile.MEGA ? 68.0f : 44.0f);
			float r2 = Math.max(equivRadius * 2.55f, profile == RegionProfile.MEGA ? 164.0f : 96.0f);
			for (int k = 0; k < 16; k++) {
				double ang = k * (Math.PI / 8.0);
				float ca = (float) Math.cos(ang);
				float sa = (float) Math.sin(ang);
				int sx1 = Math.round(centroidX + ca * r1);
				int sz1 = Math.round(centroidZ + sa * r1);
				int sx2 = Math.round(centroidX + ca * r2);
				int sz2 = Math.round(centroidZ + sa * r2);
				int h1 = heightSampler.sampleHeight(sx1, sz1);
				int h2 = heightSampler.sampleHeight(sx2, sz2);
				int peakH = Math.max(h1, h2);
				int rise = peakH - lake.waterLevel;
				if (rise > 14) {
					int px = h2 >= h1 ? sx2 : sx1;
					int pz = h2 >= h1 ? sz2 : sz1;
					Holder<Biome> pb = biomeResolver.getNoiseBiome(px >> 2, Math.max(seaLevel + 16, peakH) >> 2, pz >> 2);
					float glacialBoost = CryoRegimeClassifier.isGlacialPeakBiome(pb, peakH, seaLevel) ? 1.65f : 1.0f;
					float w = (rise - 10) * glacialBoost;
					headDownX -= ca * w;
					headDownZ -= sa * w;
				}
			}
			float hLen = (float) Math.hypot(headDownX, headDownZ);
			if (hLen > 1.0e-3f) {
				headDownX /= hLen;
				headDownZ /= hLen;
			}

			float bx = megaPushX * 0.22f
					+ (lowRimCount > 0 ? lowRimDirX * 0.28f : 0.0f)
					+ (hLen > 1.0e-3f ? headDownX * 0.50f : 0.0f);
			float bz = megaPushZ * 0.22f
					+ (lowRimCount > 0 ? lowRimDirZ * 0.28f : 0.0f)
					+ (hLen > 1.0e-3f ? headDownZ * 0.50f : 0.0f);
			float bLen = (float) Math.hypot(bx, bz);
			if (bLen > 1.0e-3f) {
				flowX = bx / bLen;
				flowZ = bz / bLen;
			}

			// 3c. Płynne wyrównanie do głównej osi wydłużenia doliny (PCA z kowariancji), gdy niecka jest podłużna
			if (basinCount >= 8) {
				double trace = covXX + covZZ;
				double diff = covXX - covZZ;
				double disc = Math.sqrt(Math.max(0.0, diff * diff + 4.0 * covXZ * covXZ));
				double lambda1 = 0.5 * (trace + disc);
				double lambda2 = Math.max(1.0, 0.5 * (trace - disc));
				double elongation = Math.sqrt(lambda1 / lambda2);
				if (elongation >= 1.32) {
					double angle = 0.5 * Math.atan2(2.0 * covXZ, covXX - covZZ);
					float ax = (float) Math.cos(angle);
					float az = (float) Math.sin(angle);
					if (ax * flowX + az * flowZ < 0.0f) {
						ax = -ax;
						az = -az;
					}
					float axisWeight = (float) Math.min(0.75, (elongation - 1.25) * 0.85);
					float mx = ax * axisWeight + flowX * (1.0f - axisWeight);
					float mz = az * axisWeight + flowZ * (1.0f - axisWeight);
					float mLen = (float) Math.hypot(mx, mz);
					if (mLen > 1.0e-3f) {
						flowX = mx / mLen;
						flowZ = mz / mLen;
					}
				}
			}
		}

		// 4. Rzutujemy basen jeziora na oś spływu, żeby ustawić czoło klifu cielenia w poprzek doliny
		float minProj = Float.POSITIVE_INFINITY;
		float maxProj = Float.NEGATIVE_INFINITY;
		float maxAbsPerp = 8.0f;
		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			float dz = (((lake.cellMinZ + gz) << cellShift) + halfCell) - centroidZ;
			for (int gx = 0; gx < gridW; gx++) {
				if (inBasin[row + gx] == 0) continue;
				float dx = (((lake.cellMinX + gx) << cellShift) + halfCell) - centroidX;
				float proj = dx * flowX + dz * flowZ;
				float perp = Math.abs(-dx * flowZ + dz * flowX);
				if (proj < minProj) minProj = proj;
				if (proj > maxProj) maxProj = proj;
				if (perp > maxAbsPerp) maxAbsPerp = perp;
			}
		}
		if (!Float.isFinite(minProj) || !Float.isFinite(maxProj) || maxProj <= minProj) {
			minProj = -16.0f;
			maxProj = 16.0f;
		}

		float flowSpan = maxProj - minProj;
		float rand01 = ((lakeSeed >>> 40) & 0xFFFFL) / 65536.0f;
		// Zostawiamy spore otwarte jezioro proglacjalne (~44-55% długości basenu) przed wysokim klifem cielenia
		float frontFrac = flowSpan < 44.0f ? 0.58f : (0.45f + rand01 * 0.11f);
		float frontProj = minProj + flowSpan * frontFrac;

		// 5. Proporcje zależne od rozmiaru doliny i strumienia lodu (potężne lodowce w głębokich kanionach, zgrabne w małych kotłach)
		float sizeFactor = Math.min(1.0f, Math.max(0.0f, (equivRadius - 8.0f) / (profile == RegionProfile.MEGA ? 105.0f : 56.0f)));
		float fluxFactor = Math.min(1.0f, (float) Math.sqrt(Math.max(1.0f, iceFlux) / 40.0f));
		float combined = 0.72f * sizeFactor + 0.28f * fluxFactor;

		float wallHeight;
		float slopeRisePerBlock;
		float maxSlopeRise;
		float shoveRampLength;

		int vCellMinX = 0;
		int vCellMinZ = 0;
		int vGridW = 0;
		int vGridH = 0;
		byte[] valleyGlacierMask = null;
		short[] valleyTerrainH = null;
		float[] valleyIceTopY = null;
		short[] valleyDistFromWallBlocks = null;
		float[] valleyFlowS = null;
		float[] valleyPerp = null;
		float spineLength = 0.0f;
		float valleyHalfWidth = maxAbsPerp;
		int glacierCellCount = 0;
		int maxGlacierTopY = lake.waterLevel;

		if (mode == CryoRegime.GLACIAL_WALL) {
			// Mierzymy wysokość otaczających ścian bocznych i tylnej ściany nad lustrem wody, by lodowiec naturalnie wypełnił dolinę
			float perpX = -flowZ;
			float perpZ = flowX;
			float leftWallAbove = 14.0f;
			float rightWallAbove = 14.0f;
			float headWallAbove = 24.0f;

			float flankStep = profile == RegionProfile.MEGA ? 36.0f : 24.0f;
			float anchorProj = (minProj + frontProj) * 0.5f;
			float anchorX = centroidX + flowX * anchorProj;
			float anchorZ = centroidZ + flowZ * anchorProj;

			for (int s = 1; s <= 4; s++) {
				float dist = maxAbsPerp * 0.85f + s * flankStep;
				int lh = heightSampler.sampleHeight(
						Math.round(anchorX - perpX * dist), Math.round(anchorZ - perpZ * dist)
				);
				int rh = heightSampler.sampleHeight(
						Math.round(anchorX + perpX * dist), Math.round(anchorZ + perpZ * dist)
				);
				leftWallAbove = Math.max(leftWallAbove, lh - lake.waterLevel);
				rightWallAbove = Math.max(rightWallAbove, rh - lake.waterLevel);
			}
			for (int s = 1; s <= 4; s++) {
				float upDist = Math.max(0.0f, frontProj - minProj) * 0.60f + s * (flankStep * 1.20f);
				for (int lat = -1; lat <= 1; lat++) {
					float latOff = lat * Math.max(20.0f, maxAbsPerp * 0.50f);
					int uh = heightSampler.sampleHeight(
							Math.round(centroidX - flowX * upDist + perpX * latOff),
							Math.round(centroidZ - flowZ * upDist + perpZ * latOff)
					);
					headWallAbove = Math.max(headWallAbove, uh - lake.waterLevel);
				}
			}

			float flankWallHeight = Math.min(leftWallAbove, rightWallAbove);
			float maxFlankAbove = Math.max(leftWallAbove, rightWallAbove);
			float minReqLowFlank = profile == RegionProfile.MEGA ? 8.0f : 5.0f;
			float minReqHighFlank = profile == RegionProfile.MEGA ? 16.0f : 11.0f;
			float minReqHead = profile == RegionProfile.MEGA ? 18.0f : 12.0f;
			if (flankWallHeight < minReqLowFlank || maxFlankAbove < minReqHighFlank || headWallAbove < minReqHead) {
				return null; // Za płytka dolina -> zostawiamy jako naturalne zamarznięte jezioro alpejskie!
			}

			float baseMin = profile == RegionProfile.MEGA ? 9.0f : 6.5f;
			float baseMax = profile.baseMaxIceWallHeight;
			float rawH = baseMin + combined * Math.max(6.0f, baseMax - baseMin);
			float containmentCap = Math.max(6.5f, flankWallHeight * 0.52f);
			float spanCap = Math.max(6.5f, Math.min(flowSpan, maxAbsPerp * 2.0f) * 0.44f);
			float valleyFillTarget = Math.min(baseMax, Math.max(rawH, Math.min(flankWallHeight * 0.45f, baseMax)));
			wallHeight = Math.min(valleyFillTarget, Math.min(containmentCap, spanCap)) * BasinGlacierSystem.wallHeightScale;

			slopeRisePerBlock = profile == RegionProfile.MEGA ? 0.082f : 0.105f;
			maxSlopeRise = Math.min(
					profile == RegionProfile.MEGA ? 48.0f : 30.0f,
					Math.min(headWallAbove * 0.62f, Math.max(wallHeight * 1.45f, flankWallHeight * 0.80f))
			) * Math.min(1.4f, BasinGlacierSystem.wallHeightScale);
			shoveRampLength = 0.0f;

			// 6. Zakrzywiony kręgosłup doliny (z góry na dół) -> lodowiec grawitacyjny spływający do jeziora od ściany do ściany:
			//    szukamy górnego koryta górskiego zasilającego jezioro, a potem zalewamy dno aż po żłobiony klif cielenia!
			ValleySpine spine = ValleySpineTracer.traceLakeFeedingSpine(
					profile, heightSampler, lake,
					centroidX, centroidZ, flowX, flowZ,
					minProj, maxProj, frontProj, maxAbsPerp,
					wallHeight, maxSlopeRise
			);
			ValleyGlacierFieldBuilder.ValleyFloodResult vfr = ValleyGlacierFieldBuilder.buildCurvedValleyGlacierField(
					profile, lake, lake.waterLevel, lake.cellShift, heightSampler, spine,
					centroidX, centroidZ, flowX, flowZ,
					minProj, maxProj, frontProj, maxAbsPerp,
					wallHeight, arcPhaseOffset
			);
			if (vfr.glacierCellCount() < 8
					|| vfr.mask() == null
					|| vfr.wallContactCount() < 6
					|| vfr.openEscapeCount() > Math.max(12, vfr.wallContactCount())) {
				return null; // Otwarta misa na płaskowyżu (brak ścian) -> zostawiamy zwykłe jezioro zamiast lodowego krateru!
			}
			vCellMinX = vfr.vCellMinX();
			vCellMinZ = vfr.vCellMinZ();
			vGridW = vfr.vGridW();
			vGridH = vfr.vGridH();
			valleyGlacierMask = vfr.mask();
			valleyTerrainH = vfr.terrainH();
			valleyIceTopY = vfr.iceTopY();
			valleyDistFromWallBlocks = vfr.distFromWallBlocks();
			valleyFlowS = vfr.flowS();
			valleyPerp = vfr.perp();
			spineLength = spine.totalLength();
			valleyHalfWidth = Math.max(maxAbsPerp, vfr.valleyHalfWidth());
			glacierCellCount = vfr.glacierCellCount();
			maxGlacierTopY = vfr.maxGlacierTopY();
		} else {
			// ICE_SHOVE_PLAINS: naturalne spiętrzenia kier lodu / torosy (~2-4.8 bloku Vanilla, ~2-6.5 bloku Litho)
			float baseMin = 2.0f;
			float baseMax = profile == RegionProfile.MEGA ? 6.5f : 4.8f;
			float rawShove = baseMin + combined * (baseMax - baseMin);
			float shoveSpanCap = Math.max(2.0f, equivRadius * 0.16f);
			wallHeight = Math.min(rawShove, shoveSpanCap) * BasinGlacierSystem.wallHeightScale;
			slopeRisePerBlock = 0.0f;
			maxSlopeRise = 0.0f;
			// Stopniowa rampa spiętrzania zaczynająca się daleko na tafli jeziora (~10-34 bloki przed brzegiem)
			shoveRampLength = Math.max(10.0f, Math.min(34.0f, Math.max(wallHeight * 4.2f, equivRadius * 0.42f)));
		}

		return new BasinGlacierPlan(
				mode,
				lake,
				lake.waterLevel,
				lake.cellShift,
				ctx.worldSeed(),
				lakeSeed,
				flowX,
				flowZ,
				iceFlux,
				wallHeight,
				slopeRisePerBlock,
				maxSlopeRise,
				shoveRampLength,
				centroidX,
				centroidZ,
				minProj,
				maxProj,
				frontProj,
				maxAbsPerp,
				Math.max(cellSize, maxDist),
				distBlocks,
				normX,
				normZ,
				arcPhaseOffset,
				vCellMinX,
				vCellMinZ,
				vGridW,
				vGridH,
				valleyGlacierMask,
				valleyTerrainH,
				valleyIceTopY,
				valleyDistFromWallBlocks,
				valleyFlowS,
				valleyPerp,
				spineLength,
				valleyHalfWidth,
				glacierCellCount,
				maxGlacierTopY
		);
	}

	/**
	 * Wygładza pole 2D wektorów {@code (vx, vz)} 5-punktowym filtrem (waga 2 w środku + po 1 od 4 sąsiadów)
	 * i normalizuje każdy wektor do długości 1 (dla wektorów bliskich zeru wstawia wektor zapasowy {@code fallback}).
	 */
	private static void smoothAndNormalize(float[] vx, float[] vz, int w, int h, float fallbackX, float fallbackZ) {
		int area = w * h;
		float[] tx = new float[area];
		float[] tz = new float[area];
		for (int z = 0; z < h; z++) {
			int row = z * w;
			for (int x = 0; x < w; x++) {
				int idx = row + x;
				float sx = vx[idx] * 2.0f;
				float sz = vz[idx] * 2.0f;
				if (x > 0) { sx += vx[idx - 1]; sz += vz[idx - 1]; }
				if (x + 1 < w) { sx += vx[idx + 1]; sz += vz[idx + 1]; }
				if (z > 0) { sx += vx[idx - w]; sz += vz[idx - w]; }
				if (z + 1 < h) { sx += vx[idx + w]; sz += vz[idx + w]; }
				tx[idx] = sx;
				tz[idx] = sz;
			}
		}
		for (int i = 0; i < area; i++) {
			float len = (float) Math.hypot(tx[i], tz[i]);
			if (len > 1.0e-4f) {
				vx[i] = tx[i] / len;
				vz[i] = tz[i] / len;
			} else {
				vx[i] = fallbackX;
				vz[i] = fallbackZ;
			}
		}
	}
}
