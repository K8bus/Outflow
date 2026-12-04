package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;

/**
 * Kompletny, gotowy do ewaluacji per-kolumna plan pojedynczego lodowca lub strefy torosów.
 * Przechowuje geometrię basenu jeziora (jeśli istnieje), kierunek spływu, parametry wysokości
 * oraz (dla {@link CryoRegime#GLACIAL_WALL}) gęstą siatkę zalanego lodowcem koryta doliny.
 */
public final class BasinGlacierPlan {
	/** Tryb pracy planu: {@code GLACIAL_WALL} (lodowiec dolinny) albo {@code ICE_SHOVE_PLAINS} (torosy). */
	public final CryoRegime mode;
	/** Powiązany basen jeziora lub {@code null} dla samodzielnego lodowca dolinnego bez jeziora. */
	public final LakeBasinData lake;
	/** Bazowa wysokość odniesienia (poziom wody jeziora lub wysokość dna na końcu jęzora). */
	public final int baseLevel;
	/** Przesunięcie bitowe rozmiaru komórki siatki (np. 2 = komórka 4x4 bloki, 3 = komórka 8x8 bloków). */
	public final int cellShift;
	/** Seed całego świata. */
	public final long worldSeed;
	/** Deterministyczny seed konkretnego jeziora / lodowca (używany do szumów, gór lodowych, moren). */
	public final long lakeSeed;
	/** Znormalizowany wektor kierunku spływu / naporu lodu (składowe X i Z). */
	public final float pushDirX;
	public final float pushDirZ;
	/** Strumień lodu spróbkowany z regionu Mega (wpływa na skalę i wysokość lodowca). */
	public final float iceFlux;
	/** Docelowa wysokość klifu cielenia (GLACIAL_WALL) lub maksymalna wysokość torosów (ICE_SHOVE_PLAINS). */
	public final float wallHeight;
	/** Przyrost wysokości powierzchni lodowca na 1 blok w górę doliny. */
	public final float slopeRisePerBlock;
	/** Maksymalny łączny wzrost wysokości powierzchni lodu w górę doliny ponad klif. */
	public final float maxSlopeRise;
	/** Długość rampy spiętrzania kier lodu (w blokach od brzegu w głąb jeziora; używane w ICE_SHOVE_PLAINS). */
	public final float shoveRampLength;
	/** Środek ciężkości basenu (lub środek kręgosłupa doliny dla lodowca samodzielnego) w blokach świata. */
	public final float centroidX;
	public final float centroidZ;
	/** Zakres rzutów basenu na oś spływu ({@code minFlowProj..maxFlowProj}) oraz pozycja klifu cielenia ({@code frontProj}). */
	public final float minFlowProj;
	public final float maxFlowProj;
	public final float frontProj;
	/** Maksymalna połowa szerokości basenu prostopadle do kierunku spływu. */
	public final float maxPerpSpan;
	/** Maksymalna odległość od brzegu do środka basenu (w blokach). */
	public final float maxDistFromRim;
	/** Pole odległości każdej komórki basenu od brzegu (w blokach, policzone BFS-em). */
	public final short[] distFromRimBlocks;
	/** Wygładzone normalne brzegowe (skierowane od wody ku najbliższemu brzegowi) dla każdej komórki basenu. */
	public final float[] edgeNormalX;
	public final float[] edgeNormalZ;
	/** Losowe przesunięcie fazowe (0..2π) dla falowania klifu, zatok i torosów. */
	public final float arcPhaseOffset;

	// Siatka rozszerzonego lodowca dolinnego i jego nachylonej powierzchni (wypełniane dla GLACIAL_WALL)
	/** Początek siatki dolinnej w koordynatach komórek oraz jej wymiary (szerokość × wysokość w komórkach). */
	public final int vCellMinX;
	public final int vCellMinZ;
	public final int vGridW;
	public final int vGridH;
	/** Maska obecności lodu w siatce dolinnej (1 = lodowiec, 0 = brak lodu). */
	public final byte[] valleyGlacierMask;
	/** Spróbkowana wysokość naturalnego terenu dla każdego węzła siatki dolinnej. */
	public final short[] valleyTerrainH;
	/** Docelowa, wygładzona wysokość górnej powierzchni lodu dla każdego węzła siatki dolinnej. */
	public final float[] valleyIceTopY;
	/** Odległość (w blokach) od skalnych ścian doliny – służy m.in. do rysowania pasów moreny bocznej. */
	public final short[] valleyDistFromWallBlocks;
	/** Zakrzywiona współrzędna wzdłuż osi doliny (dystans od kotła w dół) dla każdego węzła. */
	public final float[] valleyFlowS;
	/** Zakrzywiona współrzędna poprzeczna (odległość w bok od kręgosłupa doliny) dla każdego węzła. */
	public final float[] valleyPerp;
	/** Całkowita długość kręgosłupa doliny w blokach. */
	public final float spineLength;
	/** Szacowana połowa szerokości całej doliny lodowcowej w blokach. */
	public final float valleyHalfWidth;
	/** Liczba zalanych komórek lodowca (używana do filtrowania zbyt małych lodowców i priorytetu deduplikacji). */
	public final int glacierCellCount;
	/** Najwyższy zaokrąglony poziom Y lodu w całym planie. */
	public final int maxGlacierTopY;

	// Zunifikowane granice AABB w blokach świata (suma obszaru jeziora i rozszerzonego lodowca dolinnego)
	public final int minBlockX;
	public final int maxBlockX;
	public final int minBlockZ;
	public final int maxBlockZ;

	public BasinGlacierPlan(
			CryoRegime mode,
			LakeBasinData lake,
			int baseLevel,
			int cellShift,
			long worldSeed,
			long lakeSeed,
			float pushDirX,
			float pushDirZ,
			float iceFlux,
			float wallHeight,
			float slopeRisePerBlock,
			float maxSlopeRise,
			float shoveRampLength,
			float centroidX,
			float centroidZ,
			float minFlowProj,
			float maxFlowProj,
			float frontProj,
			float maxPerpSpan,
			float maxDistFromRim,
			short[] distFromRimBlocks,
			float[] edgeNormalX,
			float[] edgeNormalZ,
			float arcPhaseOffset,
			int vCellMinX,
			int vCellMinZ,
			int vGridW,
			int vGridH,
			byte[] valleyGlacierMask,
			short[] valleyTerrainH,
			float[] valleyIceTopY,
			short[] valleyDistFromWallBlocks,
			float[] valleyFlowS,
			float[] valleyPerp,
			float spineLength,
			float valleyHalfWidth,
			int glacierCellCount,
			int maxGlacierTopY
	) {
		this.mode = mode;
		this.lake = lake;
		this.baseLevel = baseLevel;
		this.cellShift = cellShift;
		this.worldSeed = worldSeed;
		this.lakeSeed = lakeSeed;
		this.pushDirX = pushDirX;
		this.pushDirZ = pushDirZ;
		this.iceFlux = iceFlux;
		this.wallHeight = wallHeight;
		this.slopeRisePerBlock = slopeRisePerBlock;
		this.maxSlopeRise = maxSlopeRise;
		this.shoveRampLength = shoveRampLength;
		this.centroidX = centroidX;
		this.centroidZ = centroidZ;
		this.minFlowProj = minFlowProj;
		this.maxFlowProj = maxFlowProj;
		this.frontProj = frontProj;
		this.maxPerpSpan = maxPerpSpan;
		this.maxDistFromRim = maxDistFromRim;
		this.distFromRimBlocks = distFromRimBlocks;
		this.edgeNormalX = edgeNormalX;
		this.edgeNormalZ = edgeNormalZ;
		this.arcPhaseOffset = arcPhaseOffset;

		this.vCellMinX = vCellMinX;
		this.vCellMinZ = vCellMinZ;
		this.vGridW = vGridW;
		this.vGridH = vGridH;
		this.valleyGlacierMask = valleyGlacierMask;
		this.valleyTerrainH = valleyTerrainH;
		this.valleyIceTopY = valleyIceTopY;
		this.valleyDistFromWallBlocks = valleyDistFromWallBlocks;
		this.valleyFlowS = valleyFlowS;
		this.valleyPerp = valleyPerp;
		this.spineLength = spineLength;
		this.valleyHalfWidth = valleyHalfWidth;
		this.glacierCellCount = glacierCellCount;
		this.maxGlacierTopY = maxGlacierTopY;

		if (valleyGlacierMask != null && vGridW > 1 && vGridH > 1) {
			int vMinBX = vCellMinX << cellShift;
			int vMaxBX = ((vCellMinX + vGridW - 1) << cellShift) - 1;
			int vMinBZ = vCellMinZ << cellShift;
			int vMaxBZ = ((vCellMinZ + vGridH - 1) << cellShift) - 1;
			if (lake != null) {
				this.minBlockX = Math.min(lake.minBlockX, vMinBX);
				this.maxBlockX = Math.max(lake.maxBlockX, vMaxBX);
				this.minBlockZ = Math.min(lake.minBlockZ, vMinBZ);
				this.maxBlockZ = Math.max(lake.maxBlockZ, vMaxBZ);
			} else {
				this.minBlockX = vMinBX;
				this.maxBlockX = vMaxBX;
				this.minBlockZ = vMinBZ;
				this.maxBlockZ = vMaxBZ;
			}
		} else if (lake != null) {
			this.minBlockX = lake.minBlockX;
			this.maxBlockX = lake.maxBlockX;
			this.minBlockZ = lake.minBlockZ;
			this.maxBlockZ = lake.maxBlockZ;
		} else {
			int cx = Math.round(centroidX);
			int cz = Math.round(centroidZ);
			this.minBlockX = cx;
			this.maxBlockX = cx;
			this.minBlockZ = cz;
			this.maxBlockZ = cz;
		}
	}

	/** Zwraca {@code true}, jeśli to samodzielny lodowiec dolinny bez powiązanego jeziora. */
	public boolean isStandalone() {
		return lake == null;
	}

	/**
	 * Sprawdza, czy podany prostokąt w koordynatach blokowych przecina się z jeziorem lub maską lodowca dolinnego.
	 * Najpierw robi szybki test AABB, potem sprawdza basen jeziora, a na końcu komórki maski dolinnej.
	 */
	public boolean intersectsBox(int x0, int x1, int z0, int z1) {
		if (x1 < minBlockX || x0 > maxBlockX || z1 < minBlockZ || z0 > maxBlockZ) {
			return false;
		}
		if (lake != null && lake.intersectsBox(x0, x1, z0, z1)) {
			return true;
		}
		if (valleyGlacierMask == null || vGridW <= 1 || vGridH <= 1) {
			return false;
		}
		int shift = this.cellShift;
		int cMinX = Math.max(0, (x0 >> shift) - vCellMinX);
		int cMaxX = Math.min(vGridW - 1, ((x1 >> shift) + 1) - vCellMinX);
		int cMinZ = Math.max(0, (z0 >> shift) - vCellMinZ);
		int cMaxZ = Math.min(vGridH - 1, ((z1 >> shift) + 1) - vCellMinZ);
		for (int gz = cMinZ; gz <= cMaxZ; gz++) {
			int row = gz * vGridW;
			for (int gx = cMinX; gx <= cMaxX; gx++) {
				if (valleyGlacierMask[row + gx] != 0) {
					return true;
				}
			}
		}
		return false;
	}

	/** Wygodny wrapper sprawdzający przecięcie planu z chunkiem 16×16 zaczynającym się w {@code (chunkMinX, chunkMinZ)}. */
	public boolean intersectsChunk(int chunkMinX, int chunkMinZ) {
		return intersectsBox(chunkMinX, chunkMinX + 15, chunkMinZ, chunkMinZ + 15);
	}

	/**
	 * Sprawdza, czy w prostokącie {@code [x0..x1] x [z0..z1]} ten plan lodowca lub torosów brzegowych
	 * generuje lity lód nachodzący na podany zakres pionowy {@code [minY..maxY]}.
	 */
	public boolean hasIceInBox(
			int x0,
			int x1,
			int z0,
			int z1,
			int minY,
			int maxY,
			boolean ignoreVertical
	) {
		if (!intersectsBox(x0, x1, z0, z1)) {
			return false;
		}
		int bx0 = Math.max(x0, minBlockX);
		int bx1 = Math.min(x1, maxBlockX);
		int bz0 = Math.max(z0, minBlockZ);
		int bz1 = Math.min(z1, maxBlockZ);
		BasinGlacierColumnSample sample = new BasinGlacierColumnSample();
		for (int wx = bx0; ; wx += 4) {
			if (wx > bx1) wx = bx1;
			for (int wz = bz0; ; wz += 4) {
				if (wz > bz1) wz = bz1;
				BasinGlacierColumnEvaluator.evaluateColumn(this, wx, wz, sample);
				if (sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
					if (ignoreVertical || (maxY >= sample.iceBottomY - 4 && minY <= sample.iceTopY + 4)) {
						return true;
					}
				}
				if (wz == bz1) break;
			}
			if (wx == bx1) break;
		}
		return false;
	}
}
