package com.k8bus.outflow.worldgen.lake;

/**
 * Dokładna naturalna niecka terenu zalana algorytmem Priority-Flood na siatce komórek profilu
 * (4x4 w Vanilla, 8x8 w Lithosphere). Przechowuje maskę z 1-komórkowym marginesem oraz pole wysokości
 * narożników, dzięki czemu umieszczanie wody podąża dokładnie za naturalną linią brzegową (interpolacja
 * dwuliniowa / marching squares) bez wycinania wzgórz.
 */
public final class LakeBasinData {
	/** Pusta tablica jezior współdzielona przez regiony bez żadnych niecek. */
	public static final LakeBasinData[] EMPTY_LAKES = new LakeBasinData[0];

	/** Współrzędna X (w blokach) najgłębszego punktu niecki, służąca również jako jej identyfikator. */
	public final int startX;
	/** Współrzędna Z (w blokach) najgłębszego punktu niecki. */
	public final int startZ;
	/** Najniższa wysokość terenu (dno) wewnątrz niecki. */
	public final int minBasinY;
	/** Poziom lustra wody w jeziorze. */
	public final int waterLevel;
	/** Liczba komórek siatki należących do wnętrza niecki. */
	public final int basinCellCount;
	/** Przesunięcie bitowe rozmiaru komórki ({@code 2} dla 4x4, {@code 3} dla 8x8). */
	public final int cellShift;
	/** Minimalna współrzędna X siatki komórek maski (z 1-komórkowym marginesem). */
	public final int cellMinX;
	/** Minimalna współrzędna Z siatki komórek maski (z 1-komórkowym marginesem). */
	public final int cellMinZ;
	/** Szerokość tablicy maski i wysokości w komórkach (oś X). */
	public final int gridW;
	/** Wysokość tablicy maski i wysokości w komórkach (oś Z). */
	public final int gridH;
	/** Minimalna współrzędna X obwiedni niecki w blokach świata. */
	public final int minBlockX;
	/** Maksymalna współrzędna X obwiedni niecki w blokach świata. */
	public final int maxBlockX;
	/** Minimalna współrzędna Z obwiedni niecki w blokach świata. */
	public final int minBlockZ;
	/** Maksymalna współrzędna Z obwiedni niecki w blokach świata. */
	public final int maxBlockZ;
	/** Wymagany minimalny odstęp suchego lądu (w komórkach) od sąsiednich jezior. */
	public final int spacingPadCells;
	/** Koszt tej niecki w regionalnym budżecie jezior. */
	public final int budgetCost;
	/** Archetyp ekologiczny biomu przypisany do tej niecki. */
	public final BiomeLakeArchetype archetype;
	/** Czy dla niecki wyznaczono naturalny punkt przelewu (siodło wododziałowe). */
	public final boolean hasSpillPoint;
	/** Współrzędna X punktu przelewu w blokach świata. */
	public final int spillX;
	/** Współrzędna Z punktu przelewu w blokach świata. */
	public final int spillZ;
	/** Składowa X wektora kierunku odpływu z punktu przelewu. */
	public final int spillOutDx;
	/** Składowa Z wektora kierunku odpływu z punktu przelewu. */
	public final int spillOutDz;
	/** Spłaszczona maska przynależności komórek do niecki (1 = w niecce, 0 = poza niecką). */
	public final byte[] inBasin;
	/** Spłaszczona tablica wysokości powierzchni (Y) dla każdego narożnika maski. */
	public final short[] cornerHeights;
	/**
	 * Opcjonalne górne ograniczenie temperatury otoczenia wyliczane z biomów otaczających linię brzegową
	 * (zapobiega pozostawaniu niezamarzniętych ciepłych kieszeni biomu {@code meadow} uwięzionych w zimowych kotłach górskich).
	 */
	public volatile float ambientTempCap = Float.POSITIVE_INFINITY;

	/**
	 * Tworzy kompletny opis niecki jeziora i wylicza jej dokładne granice blokowe w płaszczyźnie XZ.
	 */
	public LakeBasinData(
			int startX,
			int startZ,
			int minBasinY,
			int waterLevel,
			int basinCellCount,
			int cellShift,
			int cellMinX,
			int cellMinZ,
			int gridW,
			int gridH,
			int spacingPadCells,
			int budgetCost,
			BiomeLakeArchetype archetype,
			boolean hasSpillPoint,
			int spillX,
			int spillZ,
			int spillOutDx,
			int spillOutDz,
			byte[] inBasin,
			short[] cornerHeights
	) {
		this.startX = startX;
		this.startZ = startZ;
		this.minBasinY = minBasinY;
		this.waterLevel = waterLevel;
		this.basinCellCount = basinCellCount;
		this.cellShift = cellShift;
		this.cellMinX = cellMinX;
		this.cellMinZ = cellMinZ;
		this.gridW = gridW;
		this.gridH = gridH;
		this.minBlockX = cellMinX << cellShift;
		this.maxBlockX = ((cellMinX + gridW - 1) << cellShift) - 1;
		this.minBlockZ = cellMinZ << cellShift;
		this.maxBlockZ = ((cellMinZ + gridH - 1) << cellShift) - 1;
		this.spacingPadCells = spacingPadCells;
		this.budgetCost = budgetCost;
		this.archetype = archetype;
		this.hasSpillPoint = hasSpillPoint;
		this.spillX = spillX;
		this.spillZ = spillZ;
		this.spillOutDx = spillOutDx;
		this.spillOutDz = spillOutDz;
		this.inBasin = inBasin;
		this.cornerHeights = cornerHeights;
	}

	/**
	 * Sprawdza szybko na podstawie maski komórkowej, czy kolumna {@code (wx, wz)} należy do wnętrza niecki.
	 */
	public boolean containsBlock(int wx, int wz) {
		if (wx < minBlockX || wx > maxBlockX || wz < minBlockZ || wz > maxBlockZ) {
			return false;
		}
		int gx = (wx >> cellShift) - cellMinX;
		int gz = (wz >> cellShift) - cellMinZ;
		if (gx < 0 || gx >= gridW || gz < 0 || gz >= gridH) {
			return false;
		}
		return inBasin[gz * gridW + gx] != 0;
	}

	/**
	 * Zwraca współrzędną X (w blokach) komórki zakotwiczonej WEWNĄTRZ tafli jeziora, bezpośrednio przylegającej
	 * do punktu przelewu {@code (spillX, spillZ)}. Gwarantuje bezszwowe połączenie lustra rzeki z jeziorem.
	 */
	public int spillAnchorX() {
		int scx = spillX >> cellShift;
		int scz = spillZ >> cellShift;
		int gx = scx - cellMinX;
		int gz = scz - cellMinZ;
		int inGx = findAdjacentBasinGx(gx, gz, -spillOutDx, -spillOutDz);
		return (cellMinX + inGx) << cellShift;
	}

	/**
	 * Zwraca współrzędną Z (w blokach) komórki zakotwiczonej WEWNĄTRZ tafli jeziora, bezpośrednio przylegającej
	 * do punktu przelewu {@code (spillX, spillZ)}.
	 */
	public int spillAnchorZ() {
		int scx = spillX >> cellShift;
		int scz = spillZ >> cellShift;
		int gx = scx - cellMinX;
		int gz = scz - cellMinZ;
		int inGz = findAdjacentBasinGz(gx, gz, -spillOutDx, -spillOutDz);
		return (cellMinZ + inGz) << cellShift;
	}

	private int findAdjacentBasinGx(int gx, int gz, int prefDx, int prefDz) {
		if (isInBasinCell(gx + prefDx, gz + prefDz)) return gx + prefDx;
		if (prefDx != 0 && isInBasinCell(gx + prefDx, gz)) return gx + prefDx;
		if (prefDz != 0 && isInBasinCell(gx, gz + prefDz)) return gx;
		if (isInBasinCell(gx - 1, gz)) return gx - 1;
		if (isInBasinCell(gx + 1, gz)) return gx + 1;
		if (isInBasinCell(gx, gz - 1)) return gx;
		if (isInBasinCell(gx, gz + 1)) return gx;
		return gx;
	}

	private int findAdjacentBasinGz(int gx, int gz, int prefDx, int prefDz) {
		if (isInBasinCell(gx + prefDx, gz + prefDz)) return gz + prefDz;
		if (prefDx != 0 && isInBasinCell(gx + prefDx, gz)) return gz;
		if (prefDz != 0 && isInBasinCell(gx, gz + prefDz)) return gz + prefDz;
		if (isInBasinCell(gx - 1, gz)) return gz;
		if (isInBasinCell(gx + 1, gz)) return gz;
		if (isInBasinCell(gx, gz - 1)) return gz - 1;
		if (isInBasinCell(gx, gz + 1)) return gz + 1;
		return gz;
	}

	private boolean isInBasinCell(int gx, int gz) {
		return gx >= 0 && gx < gridW && gz >= 0 && gz < gridH && inBasin[gz * gridW + gx] != 0;
	}

	/**
	 * Sprawdza z użyciem interpolacji dwuliniowej maski i wysokości, czy w punkcie {@code (wx, wz)}
	 * jezioro zalewa przedział pionowy {@code [boxMinY, boxMaxY]} (wykorzystywane przez ochronę struktur).
	 */
	public boolean floodsVerticalRangeAt(
			int wx,
			int wz,
			int boxMinY,
			int boxMaxY,
			double shoreHeightMargin,
			boolean ignoreTopLimit,
			boolean snapsToSurface
	) {
		if (wx < minBlockX || wx > maxBlockX || wz < minBlockZ || wz > maxBlockZ) {
			return false;
		}
		int gx = (wx >> cellShift) - cellMinX;
		int gz = (wz >> cellShift) - cellMinZ;
		if (gx < 0 || gx + 1 >= gridW || gz < 0 || gz + 1 >= gridH) {
			return false;
		}
		int idx00 = gz * gridW + gx;
		int idx01 = idx00 + gridW;
		byte b00 = inBasin[idx00];
		byte b10 = inBasin[idx00 + 1];
		byte b01 = inBasin[idx01];
		byte b11 = inBasin[idx01 + 1];
		int basinCorners = b00 + b10 + b01 + b11;
		if (basinCorners == 0) {
			return false;
		}

		// Interpolacja dwuliniowa przynależności do niecki oraz wysokości naturalnego podłoża
		int cellSize = 1 << cellShift;
		int cellMask = cellSize - 1;
		double invCellSize = 1.0 / cellSize;
		double fx = (wx & cellMask) * invCellSize;
		double fz = (wz & cellMask) * invCellSize;

		double w0 = b00 + (b10 - b00) * fx;
		double w1 = b01 + (b11 - b01) * fx;
		double basinWeight = w0 + (w1 - w0) * fz;
		if (basinCorners < 4 && basinWeight < 0.18) {
			return false;
		}

		double h00 = cornerHeights[idx00];
		double h10 = cornerHeights[idx00 + 1];
		double h01 = cornerHeights[idx01];
		double h11 = cornerHeights[idx01 + 1];
		double h0 = h00 + (h10 - h00) * fx;
		double h1 = h01 + (h11 - h01) * fx;
		double interpH = h0 + (h1 - h0) * fz;

		// Naturalne suche wyspy oraz krawędzie klifów wyraźnie ponad poziomem wody nie są zalane
		if (interpH > waterLevel + shoreHeightMargin) {
			return false;
		}

		// Elementy dopasowywane do powierzchni (drogi TERRAIN_MATCHING, piramidy/świątynie/chatki ScatteredFeaturePiece,
		// igloo) są rzutowane na powierzchnię dopiero w postProcess, niezależnie od tymczasowego zakresu Y w obwiedni.
		if (snapsToSurface) {
			return true;
		}

		// Struktury zakopane całkowicie poniżej naturalnego dna jeziora są podziemne, a nie zalane
		int approxGroundY = (int) Math.floor(interpH) - 1;
		if (boxMaxY < approxGroundY - 3) {
			return false;
		}

		if (!ignoreTopLimit && boxMinY > waterLevel + 8) {
			return false;
		}
		return true;
	}

	/**
	 * Sprawdza, czy dowolna zalana komórka niecki nachodzi na wskazany prostokąt w płaszczyźnie XZ.
	 */
	public boolean intersectsBox(int boxMinX, int boxMaxX, int boxMinZ, int boxMaxZ) {
		if (boxMaxX < minBlockX || boxMinX > maxBlockX || boxMaxZ < minBlockZ || boxMinZ > maxBlockZ) {
			return false;
		}
		int cMinX = Math.max(0, (boxMinX >> cellShift) - cellMinX);
		int cMaxX = Math.min(gridW - 1, ((boxMaxX >> cellShift) + 1) - cellMinX);
		int cMinZ = Math.max(0, (boxMinZ >> cellShift) - cellMinZ);
		int cMaxZ = Math.min(gridH - 1, ((boxMaxZ >> cellShift) + 1) - cellMinZ);
		for (int gz = cMinZ; gz <= cMaxZ; gz++) {
			int row = gz * gridW;
			for (int gx = cMinX; gx <= cMaxX; gx++) {
				if (inBasin[row + gx] != 0) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Sprawdza, czy niecka przecina chunk o minimalnych współrzędnych {@code (chunkMinX, chunkMinZ)}.
	 */
	public boolean intersectsChunk(int chunkMinX, int chunkMinZ) {
		return intersectsBox(chunkMinX, chunkMinX + 15, chunkMinZ, chunkMinZ + 15);
	}

	/**
	 * Sprawdza, czy ta niecka pokrywa się z inną niecką lub zbliża się do niej na odległość
	 * mniejszą lub równą {@code padCells} komórek siatki.
	 */
	public boolean overlapsOrTouches(LakeBasinData other, int padCells) {
		return overlapsOrTouches(this.cellMinX, this.cellMinZ, this.gridW, this.gridH, this.inBasin, other, padCells);
	}

	static boolean overlapsOrTouches(
			int aCellMinX,
			int aCellMinZ,
			int aGridW,
			int aGridH,
			byte[] aInBasin,
			LakeBasinData other,
			int padCells
	) {
		int aMinX = aCellMinX + 1;
		int aMaxX = aCellMinX + aGridW - 2;
		int aMinZ = aCellMinZ + 1;
		int aMaxZ = aCellMinZ + aGridH - 2;
		int bMinX = other.cellMinX + 1;
		int bMaxX = other.cellMinX + other.gridW - 2;
		int bMinZ = other.cellMinZ + 1;
		int bMaxZ = other.cellMinZ + other.gridH - 2;

		if (aMaxX + padCells < bMinX || aMinX - padCells > bMaxX
				|| aMaxZ + padCells < bMinZ || aMinZ - padCells > bMaxZ) {
			return false;
		}

		int overlapMinX = Math.max(aMinX, bMinX - padCells);
		int overlapMaxX = Math.min(aMaxX, bMaxX + padCells);
		int overlapMinZ = Math.max(aMinZ, bMinZ - padCells);
		int overlapMaxZ = Math.min(aMaxZ, bMaxZ + padCells);

		int innerStep = padCells >= 6 ? 2 : 1;
		for (int cz = overlapMinZ; cz <= overlapMaxZ; cz++) {
			int az = cz - aCellMinZ;
			int aRow = az * aGridW;
			for (int cx = overlapMinX; cx <= overlapMaxX; cx++) {
				int ax = cx - aCellMinX;
				int aIdx = aRow + ax;
				if (aInBasin[aIdx] == 0) {
					continue;
				}
				// Najpierw test bezpośredniego nakładania się masek
				int directBx = cx - other.cellMinX;
				int directBz = cz - other.cellMinZ;
				if (directBx >= 0 && directBx < other.gridW && directBz >= 0 && directBz < other.gridH
						&& other.inBasin[directBz * other.gridW + directBx] != 0) {
					return true;
				}
				// Przy badaniu marginesu odstępu wystarczy sprawdzać komórki brzegowe tej niecki
				if (padCells > 1
						&& aInBasin[aIdx - 1] != 0
						&& aInBasin[aIdx + 1] != 0
						&& aInBasin[aIdx - aGridW] != 0
						&& aInBasin[aIdx + aGridW] != 0) {
					continue;
				}
				int bzMin = Math.max(0, (cz - padCells) - other.cellMinZ);
				int bzMax = Math.min(other.gridH - 1, (cz + padCells) - other.cellMinZ);
				int bxMin = Math.max(0, (cx - padCells) - other.cellMinX);
				int bxMax = Math.min(other.gridW - 1, (cx + padCells) - other.cellMinX);
				for (int bz = bzMin; bz <= bzMax; bz += innerStep) {
					int bRow = bz * other.gridW;
					for (int bx = bxMin; bx <= bxMax; bx += innerStep) {
						if (other.inBasin[bRow + bx] != 0) {
							return true;
						}
					}
				}
			}
		}
		return false;
	}

	/**
	 * Oblicza wskaźnik wyrazistości niecki (powierzchnia pomnożona przez ograniczoną głębokość),
	 * używany do deterministycznego wyboru najważniejszych jezior przy konfliktach i limitach budżetu.
	 */
	public long prominenceScore() {
		int depth = Math.max(1, Math.min(24, waterLevel - minBasinY));
		return (long) basinCellCount * depth;
	}

	/**
	 * Deterministyczny komparator priorytetu jezior: wyżej stawiane są jeziora bardziej wyraziste
	 * (większe i głębsze), następnie o większej powierzchni, niższym poziomie wody i mniejszych współrzędnych.
	 */
	public static int comparePriority(LakeBasinData a, LakeBasinData b) {
		int byScore = Long.compare(b.prominenceScore(), a.prominenceScore());
		if (byScore != 0) {
			return byScore;
		}
		if (a.basinCellCount != b.basinCellCount) {
			return Integer.compare(b.basinCellCount, a.basinCellCount);
		}
		if (a.waterLevel != b.waterLevel) {
			return Integer.compare(a.waterLevel, b.waterLevel);
		}
		if (a.startX != b.startX) {
			return Integer.compare(a.startX, b.startX);
		}
		return Integer.compare(a.startZ, b.startZ);
	}

	/**
	 * Wyznacza gładką, dwuliniowo interpolowaną wysokość bezpiecznego dna w punkcie {@code (gx + fx, gz + fz)},
	 * zastępując jedynie pojedyncze narożniki {@link #cornerHeights}, które gwałtownie wpadły w jaskinię,
	 * średnią z otaczających ścian (±) i nieuszkodzonego dna (bez schodków siatki 4x4/8x8).
	 */
	public double estimateCaveSafeInterpH(int gx, int gz, double fx, double fz) {
		double h00 = estimateCaveSafeCornerH(gx, gz);
		double h10 = estimateCaveSafeCornerH(gx + 1, gz);
		double h01 = estimateCaveSafeCornerH(gx, gz + 1);
		double h11 = estimateCaveSafeCornerH(gx + 1, gz + 1);
		double h0 = h00 + (h10 - h00) * fx;
		double h1 = h01 + (h11 - h01) * fx;
		return h0 + (h1 - h0) * fz;
	}

	/**
	 * Zwraca wysokość narożnika {@code (cx, cz)} — oryginalną, jeśli teren jest ciągły,
	 * albo średnią z okolicznych ścian (±) i dna, jeśli narożnik gwałtownie zapadł się w jaskinię.
	 */
	private int estimateCaveSafeCornerH(int cx, int cz) {
		int rawH = cornerHeights[cz * gridW + cx];
		int x0 = Math.max(0, cx - 2);
		int x1 = Math.min(gridW - 1, cx + 2);
		int z0 = Math.max(0, cz - 2);
		int z1 = Math.min(gridH - 1, cz + 2);

		int maxNeighborH = Integer.MIN_VALUE;
		for (int nz = z0; nz <= z1; nz++) {
			int row = nz * gridW;
			for (int nx = x0; nx <= x1; nx++) {
				if (nx == cx && nz == cz) {
					continue;
				}
				int idx = row + nx;
				int nh = cornerHeights[idx];
				int ch = inBasin[idx] != 0 ? Math.min(nh, waterLevel - 1) : Math.min(nh, waterLevel);
				if (ch > maxNeighborH) {
					maxNeighborH = ch;
				}
			}
		}

		int maxAllowedDrop = cellShift >= 3 ? 18 : 11;
		if (maxNeighborH == Integer.MIN_VALUE || rawH >= maxNeighborH - maxAllowedDrop) {
			return rawH;
		}

		int outlierFloor = maxNeighborH - maxAllowedDrop;
		long weightedSum = 0L;
		long weightTotal = 0L;
		for (int nz = z0; nz <= z1; nz++) {
			int row = nz * gridW;
			int dz = nz - cz;
			for (int nx = x0; nx <= x1; nx++) {
				if (nx == cx && nz == cz) {
					continue;
				}
				int idx = row + nx;
				int nh = cornerHeights[idx];
				int ch = inBasin[idx] != 0 ? Math.min(nh, waterLevel - 1) : Math.min(nh, waterLevel);
				if (ch < outlierFloor) {
					continue;
				}
				int dx = nx - cx;
				int d2 = dx * dx + dz * dz;
				int w = d2 <= 2 ? 3 : 1;
				weightedSum += (long) ch * w;
				weightTotal += w;
			}
		}

		if (weightTotal <= 0L) {
			return rawH;
		}
		int avg = (int) Math.round((double) weightedSum / weightTotal);
		return Math.max(rawH, Math.min(waterLevel, avg));
	}

	/**
	 * Wyznacza efektywny margines poziomy (w komórkach) między dwoma jeziorami.
	 * Dla piętrowych jezior alpejskich (kaskady paternoster pnące się w górę dolin aż do granicy lodowców),
	 * które różnią się wysokością lustra o co najmniej 10 bloków, zmniejsza wymaganą separację poziomą,
	 * pozwalając im układać się tarasowo jedno nad drugim i przelewać rzekami odpływowymi.
	 */
	public static int effectiveSpacingPad(LakeBasinData a, LakeBasinData b) {
		int basePad = (a.spacingPadCells + b.spacingPadCells) >> 1;
		int elevDiff = Math.abs(a.waterLevel - b.waterLevel);
		boolean alpineTerrace = a.archetype == BiomeLakeArchetype.ALPINE
				|| b.archetype == BiomeLakeArchetype.ALPINE
				|| Math.max(a.waterLevel, b.waterLevel) >= 95;
		if (alpineTerrace && elevDiff >= 10) {
			return Math.max(2, basePad / 3);
		}
		return basePad;
	}
}
