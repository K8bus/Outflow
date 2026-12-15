package com.k8bus.outflow.worldgen.lake;

/**
 * Dwa dedykowane profile skali zalewania niecek (Priority-Flood):
 * <ul>
 *   <li>{@code VANILLA}: siatka komórek 4x4 w regionach 512x512, jeziora do ~352x352 bloków (~41 tys. bloków²).</li>
 *   <li>{@code MEGA}: włączany automatycznie po wykryciu wielkoskalowego generatora terenu
 *       (Tectonic, Lithosphere, Terratonic, JJ Thunder To The Max) lub ręcznie w konfiguracji;
 *       siatka komórek 8x8 w regionach 1024x1024, wypełniająca rozległe doliny górskie do ~1024x1024 bloków
 *       (~307 tys. bloków²) i głębokości do 160 bloków przy zachowaniu wysokiej szybkości generowania chunków.</li>
 * </ul>
 */
public enum BasinProfile {
	/** Profil standardowy dla terenu waniliowego (siatka 512x512, komórki 4x4). */
	VANILLA(
			512,   // gridSize (w blokach)
			8,     // maxLakesPerGrid -> górny limit bezpieczeństwa; właściwą liczbę steruje budżet biomowy (GRID_LAKE_BUDGET)
			2,     // cellShift -> siatka komórek 4x4 bloki
			2,     // scanStepCells -> skanowanie co 8 bloków
			16,    // maxDescentSteps -> maksymalnie 64 bloki zejścia w dół stoku
			44,    // floodRadiusCells -> +/-176 bloków (maks. rozpiętość 352x352)
			2600,  // maxBasinCells -> do ~41 600 bloków^2
			3400,  // maxExploreCells -> limit eksplorowanych komórek
			10,    // minBasinCells -> najniższe minimum (tajga ~160 bloków^2); archetypy biomów narzucają dokładne progi
			3,     // minBasinSpanCells -> minimalna rozpiętość w komórkach (>=12 bloków)
			2,     // minRimHeight -> minimalna wysokość obrzeża; archetypy biomów narzucają dokładne progi głębokości
			12,    // spacingPadCells -> domyślny zapasowy odstęp między jeziorami
			600,   // flatAbortCells -> próg szybkiego przerwania na płaskim terenie
			64,    // maxLakeDepth -> maksymalna głębokość jeziora
			14,    // singleBlockFreeboardMaxRim -> maksymalna wysokość obrzeża z 1-blokowym zapasem brzegu
			0,     // largeBasinMaxHollowRimCells -> limit pustych komórek obrzeża dla dużych niecek
			false, // megaGrid (512 / 4x4)
			0.0f   // scaleBlend
	),
	/** Profil pośredni dla większych dolin na dokładnej siatce 512x512, komórki 4x4. */
	MEDIUM(
			512,   // gridSize
			8,     // maxLakesPerGrid
			2,     // cellShift -> 4x4 bloki
			2,     // scanStepCells -> co 8 bloków
			24,    // maxDescentSteps -> do 96 bloków zejścia
			60,    // floodRadiusCells -> +/-240 bloków (maks. rozpiętość 480x480)
			5400,  // maxBasinCells -> do ~86 400 bloków^2
			6800,  // maxExploreCells
			11,    // minBasinCells
			3,     // minBasinSpanCells
			2,     // minRimHeight
			13,    // spacingPadCells
			720,   // flatAbortCells
			96,    // maxLakeDepth
			18,    // singleBlockFreeboardMaxRim
			1,     // largeBasinMaxHollowRimCells
			false, // megaGrid (512 / 4x4)
			0.35f  // scaleBlend
	),
	/** Profil duży dla generatorów typu Tectonic / Terratonic (siatka 1024x1024, komórki 8x8). */
	LARGE(
			1024,  // gridSize
			8,     // maxLakesPerGrid
			3,     // cellShift -> 8x8 bloków
			2,     // scanStepCells -> co 16 bloków
			36,    // maxDescentSteps -> do 288 bloków zejścia
			48,    // floodRadiusCells -> +/-384 bloków (maks. rozpiętość 768x768)
			2800,  // maxBasinCells -> do ~179 200 bloków^2
			4600,  // maxExploreCells
			12,    // minBasinCells
			3,     // minBasinSpanCells
			3,     // minRimHeight
			15,    // spacingPadCells
			820,   // flatAbortCells
			128,   // maxLakeDepth
			22,    // singleBlockFreeboardMaxRim
			2,     // largeBasinMaxHollowRimCells
			true,  // megaGrid (1024 / 8x8)
			0.70f  // scaleBlend
	),
	/** Profil wielkoskalowy dla generatorów Mega (Lithosphere, JJ Thunder To The Max; siatka 1024x1024, komórki 8x8). */
	MEGA(
			1024,  // gridSize (w blokach) — amortyzuje skan na 4096 chunków i gwarantuje ciągłość 3x3 dla niecek +/-512
			8,     // maxLakesPerGrid -> górny limit bezpieczeństwa; właściwą liczbę steruje budżet biomowy (GRID_LAKE_BUDGET)
			3,     // cellShift -> siatka komórek 8x8 bloków (4x większa powierzchnia na próbkę wysokości)
			2,     // scanStepCells -> skanowanie co 16 bloków (dokładnie tyle samo próbek 66x66 co w Vanilla)
			48,    // maxDescentSteps -> do 384 bloków zejścia w dół wielkich stoków górskich
			64,    // floodRadiusCells -> +/-512 bloków (maks. rozpiętość 1024x1024)
			4800,  // maxBasinCells -> do ~307 200 bloków^2 (dziesiątki do setek tysięcy bloków)
			7600,  // maxExploreCells -> limit eksplorowanych komórek
			12,    // minBasinCells -> najniższe minimum (tajga ~768 bloków^2); archetypy biomów narzucają dokładne progi
			3,     // minBasinSpanCells -> minimalna rozpiętość w komórkach (>=24 bloki)
			3,     // minRimHeight -> minimalna wysokość obrzeża; archetypy biomów narzucają dokładne progi głębokości
			16,    // spacingPadCells -> domyślny zapasowy odstęp między jeziorami
			900,   // flatAbortCells -> próg szybkiego przerwania na płaskim terenie
			160,   // maxLakeDepth -> głębokie górskie jeziora polodowcowe
			24,    // singleBlockFreeboardMaxRim -> maksymalna wysokość obrzeża z 1-blokowym zapasem brzegu
			2,     // largeBasinMaxHollowRimCells -> pojedyncza kieszeń jaskiniowa nie odrzuci wielkiego jeziora dolinowego
			true,  // megaGrid (1024 / 8x8)
			1.0f   // scaleBlend
	);

	/** Rozmiar boku komórki siatki regionalnej w blokach. */
	public final int gridSize;
	/** Twardy górny limit liczby jezior na jedną komórkę siatki. */
	public final int maxLakesPerGrid;
	/** Przesunięcie bitowe rozmiaru pojedynczej komórki próbkowania ({@code cellSize = 1 << cellShift}). */
	public final int cellShift;
	/** Rozmiar pojedynczej komórki próbkowania w blokach (4 lub 8). */
	public final int cellSize;
	/** Maska bitowa do wyliczania przesunięcia lokalnego wewnątrz komórki ({@code cellSize - 1}). */
	public final int cellMask;
	/** Odwrotność rozmiaru komórki ({@code 1.0 / cellSize}) do interpolacji dwuliniowej. */
	public final double invCellSize;
	/** Krok zgrubnego skanowania minimów wysokości wyrażony w komórkach. */
	public final int scanStepCells;
	/** Maksymalna liczba kroków schodzenia w dół (steepest descent) do dna doliny. */
	public final int maxDescentSteps;
	/** Promień okna lokalnego dla algorytmu Priority-Flood w komórkach. */
	public final int floodRadiusCells;
	/** Długość boku kwadratowego okna Priority-Flood ({@code 2 * floodRadiusCells + 1}). */
	public final int floodSide;
	/** Całkowita liczba komórek w oknie Priority-Flood ({@code floodSide * floodSide}). */
	public final int floodArea;
	/** Maksymalna liczba komórek tworzących pojedynczą nieckę jeziora. */
	public final int maxBasinCells;
	/** Maksymalna liczba komórek przetworzonych podczas jednego przebiegu Priority-Flood. */
	public final int maxExploreCells;
	/** Globalne minimum liczby komórek niecki przed zastosowaniem reguł biomu. */
	public final int minBasinCells;
	/** Globalne minimum rozpiętości niecki w osi X i Z (w komórkach). */
	public final int minBasinSpanCells;
	/** Globalne minimum wysokości obrzeża ponad dnem niecki (w blokach). */
	public final int minRimHeight;
	/** Domyślny margines suchego lądu między jeziorami (w komórkach). */
	public final int spacingPadCells;
	/** Liczba komórek po której zalewanie przerywane jest na zupełnie płaskich równinach. */
	public final int flatAbortCells;
	/** Maksymalna dopuszczalna głębokość lustra wody względem najniższego punktu dna. */
	public final int maxLakeDepth;
	/** Próg wysokości obrzeża, do którego stosuje się 1 blok zapasu (freeboard) zamiast 2. */
	public final int singleBlockFreeboardMaxRim;
	/** Liczba dopuszczalnych wydrążonych komórek obrzeża dla dużych niecek. */
	public final int largeBasinMaxHollowRimCells;
	/** Czy profil korzysta z siatki wielkoskalowej ({@code gridSize = 1024}, {@code cellShift = 3}). */
	public final boolean megaGrid;
	/** Znormalizowany współczynnik skali [0..1] pomiędzy {@link #VANILLA} (0) a {@link #MEGA} (1). */
	public final float scaleBlend;

	/** Inicjalizuje stałe geometryczne i limity obliczeniowe wybranego profilu skali. */
	BasinProfile(
			int gridSize,
			int maxLakesPerGrid,
			int cellShift,
			int scanStepCells,
			int maxDescentSteps,
			int floodRadiusCells,
			int maxBasinCells,
			int maxExploreCells,
			int minBasinCells,
			int minBasinSpanCells,
			int minRimHeight,
			int spacingPadCells,
			int flatAbortCells,
			int maxLakeDepth,
			int singleBlockFreeboardMaxRim,
			int largeBasinMaxHollowRimCells,
			boolean megaGrid,
			float scaleBlend
	) {
		this.gridSize = gridSize;
		this.maxLakesPerGrid = maxLakesPerGrid;
		this.cellShift = cellShift;
		this.cellSize = 1 << cellShift;
		this.cellMask = this.cellSize - 1;
		this.invCellSize = 1.0 / this.cellSize;
		this.scanStepCells = scanStepCells;
		this.maxDescentSteps = maxDescentSteps;
		this.floodRadiusCells = floodRadiusCells;
		this.floodSide = floodRadiusCells * 2 + 1;
		this.floodArea = this.floodSide * this.floodSide;
		this.maxBasinCells = maxBasinCells;
		this.maxExploreCells = maxExploreCells;
		this.minBasinCells = minBasinCells;
		this.minBasinSpanCells = minBasinSpanCells;
		this.minRimHeight = minRimHeight;
		this.spacingPadCells = spacingPadCells;
		this.flatAbortCells = flatAbortCells;
		this.maxLakeDepth = maxLakeDepth;
		this.singleBlockFreeboardMaxRim = singleBlockFreeboardMaxRim;
		this.largeBasinMaxHollowRimCells = largeBasinMaxHollowRimCells;
		this.megaGrid = megaGrid;
		this.scaleBlend = scaleBlend;
	}

	/** Czy profil korzysta z siatki wielkoskalowej ({@code LARGE} / {@code MEGA}). */
	public boolean isMegaGrid() {
		return megaGrid;
	}

	/** Interpoluje liniowo między wartością {@code VANILLA} a {@code MEGA} według {@link #scaleBlend}. */
	public float lerp(float vanillaVal, float megaVal) {
		return vanillaVal + (megaVal - vanillaVal) * scaleBlend;
	}

	/** Zaokrąglona interpolacja liniowa między wartością {@code VANILLA} a {@code MEGA}. */
	public int lerpRound(float vanillaVal, float megaVal) {
		return Math.round(lerp(vanillaVal, megaVal));
	}
}
