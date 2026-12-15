package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.config.MegaPresetDetector;
import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.lake.BasinProfile;
import net.minecraft.core.HolderGetter;

/**
 * Zagnieżdżone presety hierarchii przestrzennej (o wymiarach będących potęgami dwójki)
 * dla 4-poziomowego silnika hydrologii i kriologii Outflow:
 * <pre>
 *   VANILLA:
 *     Peta  = 32768x32768 (krok 512  -> rdzeń 64x64 + margines 12 komórek = 88x88 próbek 2D min-pool)
 *     Mega  =  4096x4096  (krok 64   -> 8x8 regionów Mega na Peta, rdzeń 64x64 + halo 12 = 88x88)
 *     Macro =   512x512   (krok 4    -> 8x8 regionów Macro na Mega, zgodne z BasinProfile.VANILLA)
 *     Nano  =    64x64    (krok 1    -> 8x8 kafelków Nano na Macro, 4x4 chunki)
 *
 *   MEGA (Tectonic / Lithosphere / Terratonic / JJ Thunder To The Max):
 *     Peta  = 65536x65536 (krok 1024 -> rdzeń 64x64 + margines 12 komórek = 88x88 próbek 2D min-pool)
 *     Mega  =  8192x8192  (krok 128  -> 8x8 regionów Mega na Peta, rdzeń 64x64 + halo 12 = 88x88)
 *     Macro =  1024x1024  (krok 8    -> 8x8 regionów Macro na Mega, zgodne z BasinProfile.MEGA)
 *     Nano  =    64x64    (krok 1    -> 16x16 kafelków Nano na Macro, 4x4 chunki)
 * </pre>
 */
public enum RegionProfile {
	/** Preset dla standardowego generatora świata (Vanilla). */
	VANILLA(
			15, // petaShift -> 32768 bloków
			9,  // petaCellShift -> 512 bloków (rdzeń 64x64 komórek)
			12, // petaHaloCells -> margines +/-6144 bloków dla kontynentalnych działów wodnych
			12, // megaShift -> 4096 bloków (8x8 regionów Mega na Peta)
			6,  // megaCellShift -> 64 bloki (rdzeń 64x64 komórek)
			12, // megaHaloCells -> margines +/-768 bloków dla czystego trasowania na granicach
			9,  // macroShift -> 512 bloków (8x8 regionów Macro na Mega)
			2,  // macroCellShift -> 4 bloki (128x128 komórek 3D)
			6,  // nanoShift -> 64 bloki (4x4 chunki, 8x8 kafelków Nano na Macro)
			5.0f,  // minPetaRiverPortalFlux (w jednostkach komórek Peta; 1 komórka Peta = 64 komórki Mega)
			5.0f,  // minPetaGlacierPortalFlux
			10.0f, // minRiverPortalFlux (w jednostkach komórek Mega)
			8.0f,  // minGlacierPortalFlux
			22.0f, // baseMaxIceWallHeight (skala wysokości alpejskich klifów lodowcowych, konfigurowalna)
			160,   // glacierExtentPad (w blokach) dla bezszwowych jęzorów lodowcowych przekraczających granice Macro
			false, // megaGrid (512 / 4x4)
			0.0f   // scaleBlend
	),
	/** Preset pośredni dla wzmocnionego terenu / Amplified na precyzyjnej siatce 512 / 4x4. */
	MEDIUM(
			15, // petaShift -> 32768 bloków
			9,  // petaCellShift -> 512 bloków
			12, // petaHaloCells
			12, // megaShift -> 4096 bloków
			6,  // megaCellShift -> 64 bloki
			12, // megaHaloCells
			9,  // macroShift -> 512 bloków
			2,  // macroCellShift -> 4 bloki
			6,  // nanoShift -> 64 bloki
			5.0f,
			5.0f,
			10.0f,
			8.0f,
			25.5f,
			192,
			false,
			0.35f
	),
	/** Preset duży dla światów Tectonic / Terratonic i rozległych gór na siatce 1024 / 8x8. */
	LARGE(
			16, // petaShift -> 65536 bloków
			10, // petaCellShift -> 1024 bloki
			12, // petaHaloCells
			13, // megaShift -> 8192 bloków
			7,  // megaCellShift -> 128 bloków
			12, // megaHaloCells
			10, // macroShift -> 1024 bloki
			3,  // macroCellShift -> 8 bloków
			6,  // nanoShift -> 64 bloki
			5.0f,
			5.0f,
			10.0f,
			8.0f,
			28.5f,
			224,
			true,
			0.70f
	),
	/** Preset wielkoskalowy dla światów Lithosphere, JJ Thunder To The Max lub wymuszenia MEGA. */
	MEGA(
			16, // petaShift -> 65536 bloków
			10, // petaCellShift -> 1024 bloki (rdzeń 64x64 komórek)
			12, // petaHaloCells -> margines +/-12288 bloków dla wielkich kontynentów
			13, // megaShift -> 8192 bloków (8x8 regionów Mega na Peta)
			7,  // megaCellShift -> 128 bloków (rdzeń 64x64 komórek)
			12, // megaHaloCells -> margines +/-1536 bloków
			10, // macroShift -> 1024 bloki (8x8 regionów Macro na Mega)
			3,  // macroCellShift -> 8 bloków (128x128 komórek 3D)
			6,  // nanoShift -> 64 bloki (4x4 chunki, 16x16 kafelków Nano na Macro)
			5.0f,  // minPetaRiverPortalFlux
			5.0f,  // minPetaGlacierPortalFlux
			10.0f, // minRiverPortalFlux
			8.0f,  // minGlacierPortalFlux
			32.0f, // baseMaxIceWallHeight (skala wysokości klifów lodowcowych dopasowana do wielkich dolin)
			256,   // glacierExtentPad (w blokach) dla bezszwowych jęzorów lodowcowych przekraczających granice Macro
			true,  // megaGrid (1024 / 8x8)
			1.0f   // scaleBlend
	);

	/**
	 * Główny przełącznik wszystkich niestandardowych rzek Outflow:
	 * rzek odpływowych z jezior ({@code OutflowRiverSystem}), rzek regionalnych i meandrów przybrzeżnych
	 * ({@link com.k8bus.outflow.worldgen.river.regional.RegionalRiverSystem}) oraz 3D rzek glacjalnych
	 * ({@link com.k8bus.outflow.worldgen.glacier.hydrology.GlacialHydrologySystem}).
	 * <p>Wyłączony na stałe w kodzie w wydaniu Beta 10; hierarchia {@link PetaRegion} / {@link MegaRegion} /
	 * {@link MacroRegion} / {@link NanoRegion}, jeziora oraz lodowce SIA pozostają w pełni aktywne.
	 */
	public static final boolean ENABLE_RIVERS = false;

	/** Zwraca {@code true}, jeśli generowanie wszystkich systemów rzecznych Outflow jest włączone. */
	public static boolean areRiversEnabled() {
		return ENABLE_RIVERS;
	}

	/** Włącza lub wyłącza wszystkie systemy rzeczne Outflow, zapisuje {@code rivers.json} i czyści cache regionów. */
	public static void setRiversEnabled(boolean enabled) {
		OutflowConfig.setRiversEnabled(enabled);
	}

	/** Przesunięcie bitowe rozmiaru regionu Peta (rozmiar w blokach = {@code 1 << petaShift}). */
	public final int petaShift;
	/** Długość boku regionu Peta w blokach. */
	public final int petaSize;
	/** Przesunięcie bitowe rozmiaru jednej komórki siatki Peta. */
	public final int petaCellShift;
	/** Rozmiar pojedynczej komórki siatki Peta w blokach. */
	public final int petaCellSize;
	/** Liczba rdzeniowych komórek wzdłuż jednego boku regionu Peta (bez marginesu halo). */
	public final int petaCoreCells;
	/** Liczba dodatkowych komórek marginesu (halo) po każdej stronie rdzenia Peta. */
	public final int petaHaloCells;
	/** Łączna liczba komórek wzdłuż boku siatki Peta wraz z obustronnym marginesem halo. */
	public final int petaPaddedCells;
	/** Przesunięcie bitowe liczby regionów Mega przypadających na jeden bok regionu Peta. */
	public final int megasPerPetaShift;
	/** Liczba regionów Mega wzdłuż jednego boku regionu Peta. */
	public final int megasPerPetaAxis;
	/** Maska bitowa wyznaczająca lokalny indeks regionu Mega w obrębie regionu Peta. */
	public final int megasPerPetaMask;
	/** Liczba komórek Mega (2D powierzchnia) mieszczących się w pojedynczej komórce Peta (przelicznik strumienia flux). */
	public final float megaCellsPerPetaCellArea;

	/** Przesunięcie bitowe rozmiaru regionu Mega (rozmiar w blokach = {@code 1 << megaShift}). */
	public final int megaShift;
	/** Długość boku regionu Mega w blokach. */
	public final int megaSize;
	/** Przesunięcie bitowe rozmiaru jednej zgrubnej komórki siatki Mega. */
	public final int megaCellShift;
	/** Rozmiar pojedynczej komórki siatki Mega w blokach. */
	public final int megaCellSize;
	/** Liczba rdzeniowych komórek wzdłuż jednego boku regionu Mega (bez marginesu halo). */
	public final int megaCoreCells;
	/** Liczba dodatkowych komórek marginesu (halo) po każdej stronie rdzenia Mega. */
	public final int megaHaloCells;
	/** Łączna liczba komórek wzdłuż boku siatki Mega wraz z obustronnym marginesem halo. */
	public final int megaPaddedCells;

	/** Przesunięcie bitowe rozmiaru regionu Macro (rozmiar w blokach = {@code 1 << macroShift}). */
	public final int macroShift;
	/** Długość boku regionu Macro w blokach. */
	public final int macroSize;
	/** Przesunięcie bitowe rozmiaru komórki siatki 3D na poziomie Macro. */
	public final int macroCellShift;
	/** Rozmiar pojedynczej komórki siatki 3D na poziomie Macro w blokach. */
	public final int macroCellSize;
	/** Przesunięcie bitowe liczby regionów Macro przypadających na jeden bok regionu Mega. */
	public final int macrosPerMegaShift;
	/** Liczba regionów Macro wzdłuż jednego boku regionu Mega. */
	public final int macrosPerMegaAxis;
	/** Maska bitowa wyznaczająca lokalny indeks regionu Macro w obrębie regionu Mega. */
	public final int macrosPerMegaMask;
	/** Liczba zgrubnych komórek siatki Mega pokrywających jeden bok regionu Macro. */
	public final int megaCellsPerMacro;

	/** Przesunięcie bitowe rozmiaru kafelka Nano (rozmiar w blokach = {@code 1 << nanoShift}). */
	public final int nanoShift;
	/** Długość boku kafelka Nano w blokach. */
	public final int nanoSize;
	/** Przesunięcie bitowe liczby kafelków Nano przypadających na jeden bok regionu Macro. */
	public final int nanosPerMacroShift;
	/** Liczba kafelków Nano wzdłuż jednego boku regionu Macro. */
	public final int nanosPerMacroAxis;
	/** Maska bitowa wyznaczająca lokalny indeks kafelka Nano w obrębie regionu Macro. */
	public final int nanosPerMacroMask;
	/** Łączna liczba kafelków Nano mieszczących się w jednym regionie Macro. */
	public final int nanosPerMacroCount;

	/** Minimalny strumień wody (w jednostkach komórek Peta) wymagany do utworzenia kontynentalnego portalu Mega↔Mega. */
	public final float minPetaRiverPortalFlux;
	/** Minimalny strumień lodu (w jednostkach komórek Peta) wymagany do utworzenia lodowcowego portalu Mega↔Mega. */
	public final float minPetaGlacierPortalFlux;
	/** Minimalny strumień wody wymagany do utworzenia rzecznego portalu granicznego Macro↔Macro. */
	public final float minRiverPortalFlux;
	/** Minimalny strumień lodu wymagany do utworzenia lodowcowego portalu granicznego Macro↔Macro. */
	public final float minGlacierPortalFlux;
	/** Bazowa maksymalna wysokość ściany czołowej lodowca (w blokach) dla danego profilu. */
	public final float baseMaxIceWallHeight;
	/** Margines zasięgu lodowców (w blokach) zapewniający bezszwowe przejścia przez granice regionów Macro. */
	public final int glacierExtentPad;
	/** Czy profil używa powiększonej siatki bazowej ({@code Macro = 1024}, komórka {@code 8x8}). */
	public final boolean megaGrid;
	/** Znormalizowany współczynnik skali [0..1] pomiędzy {@link #VANILLA} (0) a {@link #MEGA} (1). */
	public final float scaleBlend;

	/**
	 * Inicjalizuje wszystkie wymiary, przesunięcia bitowe, maski oraz progi fizyczne dla presetu.
	 */
	RegionProfile(
			int petaShift,
			int petaCellShift,
			int petaHaloCells,
			int megaShift,
			int megaCellShift,
			int megaHaloCells,
			int macroShift,
			int macroCellShift,
			int nanoShift,
			float minPetaRiverPortalFlux,
			float minPetaGlacierPortalFlux,
			float minRiverPortalFlux,
			float minGlacierPortalFlux,
			float baseMaxIceWallHeight,
			int glacierExtentPad,
			boolean megaGrid,
			float scaleBlend
	) {
		this.petaShift = petaShift;
		this.petaSize = 1 << petaShift;
		this.petaCellShift = petaCellShift;
		this.petaCellSize = 1 << petaCellShift;
		this.petaCoreCells = 1 << (petaShift - petaCellShift);
		this.petaHaloCells = petaHaloCells;
		this.petaPaddedCells = this.petaCoreCells + (petaHaloCells << 1);
		this.megasPerPetaShift = petaShift - megaShift;
		this.megasPerPetaAxis = 1 << this.megasPerPetaShift;
		this.megasPerPetaMask = this.megasPerPetaAxis - 1;
		int ratio = 1 << (petaCellShift - megaCellShift);
		this.megaCellsPerPetaCellArea = (float) (ratio * ratio);

		this.megaShift = megaShift;
		this.megaSize = 1 << megaShift;
		this.megaCellShift = megaCellShift;
		this.megaCellSize = 1 << megaCellShift;
		this.megaCoreCells = 1 << (megaShift - megaCellShift);
		this.megaHaloCells = megaHaloCells;
		this.megaPaddedCells = this.megaCoreCells + (megaHaloCells << 1);

		this.macroShift = macroShift;
		this.macroSize = 1 << macroShift;
		this.macroCellShift = macroCellShift;
		this.macroCellSize = 1 << macroCellShift;
		this.macrosPerMegaShift = megaShift - macroShift;
		this.macrosPerMegaAxis = 1 << this.macrosPerMegaShift;
		this.macrosPerMegaMask = this.macrosPerMegaAxis - 1;
		this.megaCellsPerMacro = 1 << (macroShift - megaCellShift);

		this.nanoShift = nanoShift;
		this.nanoSize = 1 << nanoShift;
		this.nanosPerMacroShift = macroShift - nanoShift;
		this.nanosPerMacroAxis = 1 << this.nanosPerMacroShift;
		this.nanosPerMacroMask = this.nanosPerMacroAxis - 1;
		this.nanosPerMacroCount = this.nanosPerMacroAxis * this.nanosPerMacroAxis;

		this.minPetaRiverPortalFlux = minPetaRiverPortalFlux;
		this.minPetaGlacierPortalFlux = minPetaGlacierPortalFlux;
		this.minRiverPortalFlux = minRiverPortalFlux;
		this.minGlacierPortalFlux = minGlacierPortalFlux;
		this.baseMaxIceWallHeight = baseMaxIceWallHeight;
		this.glacierExtentPad = glacierExtentPad;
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

	/** Zwraca odpowiadający profil niecek jeziorowych {@link BasinProfile}. */
	public BasinProfile basinProfile() {
		return switch (this) {
			case VANILLA -> BasinProfile.VANILLA;
			case MEDIUM -> BasinProfile.MEDIUM;
			case LARGE -> BasinProfile.LARGE;
			case MEGA -> BasinProfile.MEGA;
		};
	}

	/**
	 * Rozpoznaje właściwy profil hierarchii regionów dla aktualnego świata
	 * z uwzględnieniem konfiguracji {@code config/outflow/outflow.json} oraz automatycznego wykrywania.
	 */
	public static RegionProfile resolve(HolderGetter.Provider registryAccess, long seed) {
		return MegaPresetDetector.resolve(registryAccess, seed).profile();
	}

	/** Przelicza współrzędną bloku na współrzędną regionu Peta. */
	public int blockToPeta(int blockCoord) {
		return blockCoord >> petaShift;
	}

	/** Przelicza współrzędną bloku na współrzędną regionu Mega. */
	public int blockToMega(int blockCoord) {
		return blockCoord >> megaShift;
	}

	/** Przelicza współrzędną bloku na współrzędną regionu Macro. */
	public int blockToMacro(int blockCoord) {
		return blockCoord >> macroShift;
	}

	/** Przelicza współrzędną bloku na współrzędną kafelka Nano. */
	public int blockToNano(int blockCoord) {
		return blockCoord >> nanoShift;
	}

	/** Przelicza współrzędną regionu Mega na współrzędną nadrzędnego regionu Peta. */
	public int megaToPeta(int megaCoord) {
		return megaCoord >> megasPerPetaShift;
	}

	/** Przelicza współrzędną regionu Macro na współrzędną nadrzędnego regionu Mega. */
	public int macroToMega(int macroCoord) {
		return macroCoord >> macrosPerMegaShift;
	}

	/** Przelicza współrzędną kafelka Nano na współrzędną nadrzędnego regionu Macro. */
	public int nanoToMacro(int nanoCoord) {
		return nanoCoord >> nanosPerMacroShift;
	}

	/** Zwraca płaski indeks (0..{@code megasPerPetaAxis^2 - 1}) regionu Mega wewnątrz jego regionu Peta. */
	public int megaLocalIndexInPeta(int megaX, int megaZ) {
		int lx = megaX & megasPerPetaMask;
		int lz = megaZ & megasPerPetaMask;
		return (lz << megasPerPetaShift) | lx;
	}

	/** Zwraca płaski indeks (0..{@code macrosPerMegaAxis^2 - 1}) regionu Macro wewnątrz jego regionu Mega. */
	public int macroLocalIndexInMega(int macroX, int macroZ) {
		int lx = macroX & macrosPerMegaMask;
		int lz = macroZ & macrosPerMegaMask;
		return (lz << macrosPerMegaShift) | lx;
	}

	/** Zwraca płaski indeks (0..{@code nanosPerMacroCount - 1}) kafelka Nano wewnątrz jego regionu Macro. */
	public int nanoLocalIndexInMacro(int nanoX, int nanoZ) {
		int lx = nanoX & nanosPerMacroMask;
		int lz = nanoZ & nanosPerMacroMask;
		return (lz << nanosPerMacroShift) | lx;
	}

	/** Zwraca minimalną współrzędną bloku należącą do regionu Peta o zadanej współrzędnej. */
	public int petaMinBlock(int petaCoord) {
		return petaCoord << petaShift;
	}

	/** Zwraca minimalną współrzędną bloku należącą do regionu Mega o zadanej współrzędnej. */
	public int megaMinBlock(int megaCoord) {
		return megaCoord << megaShift;
	}

	/** Zwraca minimalną współrzędną bloku należącą do regionu Macro o zadanej współrzędnej. */
	public int macroMinBlock(int macroCoord) {
		return macroCoord << macroShift;
	}

	/** Zwraca minimalną współrzędną bloku należącą do kafelka Nano o zadanej współrzędnej. */
	public int nanoMinBlock(int nanoCoord) {
		return nanoCoord << nanoShift;
	}
}
