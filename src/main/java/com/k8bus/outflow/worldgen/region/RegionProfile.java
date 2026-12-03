package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.Outflow;
import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;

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
 *   LITHOSPHERE:
 *     Peta  = 65536x65536 (krok 1024 -> rdzeń 64x64 + margines 12 komórek = 88x88 próbek 2D min-pool)
 *     Mega  =  8192x8192  (krok 128  -> 8x8 regionów Mega na Peta, rdzeń 64x64 + halo 12 = 88x88)
 *     Macro =  1024x1024  (krok 8    -> 8x8 regionów Macro na Mega, zgodne z BasinProfile.LITHOSPHERE)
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
			160    // glacierExtentPad (w blokach) dla bezszwowych jęzorów lodowcowych przekraczających granice Macro
	),
	/** Preset o większej skali dla świata z modem lub datapackiem Lithosphere. */
	LITHOSPHERE(
			16, // petaShift -> 65536 bloków
			10, // petaCellShift -> 1024 bloki (rdzeń 64x64 komórek)
			12, // petaHaloCells -> margines +/-12288 bloków dla wielkich kontynentów Lithosphere
			13, // megaShift -> 8192 bloki (8x8 regionów Mega na Peta)
			7,  // megaCellShift -> 128 bloków (rdzeń 64x64 komórek)
			12, // megaHaloCells -> margines +/-1536 bloków
			10, // macroShift -> 1024 bloki (8x8 regionów Macro na Mega)
			3,  // macroCellShift -> 8 bloków (128x128 komórek 3D)
			6,  // nanoShift -> 64 bloki (4x4 chunki, 16x16 kafelków Nano na Macro)
			5.0f,  // minPetaRiverPortalFlux
			5.0f,  // minPetaGlacierPortalFlux
			10.0f, // minRiverPortalFlux
			8.0f,  // minGlacierPortalFlux
			32.0f, // baseMaxIceWallHeight (skala wysokości klifów lodowcowych dopasowana do dolin Lithosphere)
			256    // glacierExtentPad (w blokach) dla bezszwowych jęzorów lodowcowych przekraczających granice Macro
	);

	/** Klucz funkcji gęstości używany do wykrywania datapacku Lithosphere w rejestrach świata. */
	private static final ResourceKey<DensityFunction> LITHOSPHERE_FINAL_DENSITY = ResourceKey.create(
			Registries.DENSITY_FUNCTION,
			Identifier.fromNamespaceAndPath("lithosphere", "density/final_density")
	);
	/**
	 * Tymczasowy główny przełącznik wszystkich niestandardowych rzek Outflow:
	 * rzek odpływowych z jezior ({@code OutflowRiverSystem}), rzek regionalnych i meandrów przybrzeżnych
	 * ({@link RegionalRiverSystem}) oraz 3D rzek glacjalnych ({@link GlacialHydrologySystem}).
	 * <p>Hierarchia {@link PetaRegion} / {@link MegaRegion} / {@link MacroRegion} / {@link NanoRegion},
	 * jeziora oraz lodowce SIA pozostają aktywne niezależnie od tej flagi.
	 * Można ją również przełączać w locie komendą {@code /outflow river on|off|toggle}.
	 */
	public static volatile boolean ENABLE_RIVERS = true;

	/** Zwraca {@code true}, jeśli generowanie wszystkich systemów rzecznych Outflow jest włączone. */
	public static boolean areRiversEnabled() {
		return ENABLE_RIVERS;
	}

	/** Włącza lub wyłącza wszystkie systemy rzeczne Outflow i czyści pamięci podręczne regionów. */
	public static void setRiversEnabled(boolean enabled) {
		ENABLE_RIVERS = enabled;
		OutflowRegions.clearAllCaches();
	}

	/** Flaga wskazująca, czy mod Lithosphere został załadowany przez Fabric Loader. */
	private static final boolean LITHOSPHERE_MOD_LOADED =
			FabricLoader.getInstance().isModLoaded("mr_lithosphere")
					|| FabricLoader.getInstance().isModLoaded("lithosphere");
	/** Zapobiega wielokrotnemu wypisywaniu informacji o wybranym profilu w logach. */
	private static final AtomicBoolean LOGGED_PROFILE = new AtomicBoolean(false);
	/** Ziarno świata, dla którego zapamiętano wynik {@link #cachedProfile}. */
	private static volatile long cachedSeed = Long.MIN_VALUE;
	/** Zapamiętany profil dla ostatnio rozwiązanego ziarna świata. */
	private static volatile RegionProfile cachedProfile = VANILLA;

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
			int glacierExtentPad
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
	}

	/**
	 * Rozpoznaje właściwy profil hierarchii regionów dla aktualnego świata.
	 * Sprawdza obecność modu lub datapacku Lithosphere i zapamiętuje wynik dla danego ziarna świata.
	 */
	public static RegionProfile resolve(RegistryAccess registryAccess, long seed) {
		if (LITHOSPHERE_MOD_LOADED) {
			if (LOGGED_PROFILE.compareAndSet(false, true)) {
				Outflow.LOGGER.info("[Outflow] Region hierarchy using LITHOSPHERE preset (Peta 65536 / Mega 8192 / Macro 1024 / Nano 64).");
			}
			return LITHOSPHERE;
		}
		if (seed == cachedSeed) {
			return cachedProfile;
		}
		boolean hasLithoDatapack = registryAccess
				.lookup(Registries.DENSITY_FUNCTION)
				.map(reg -> reg.get(LITHOSPHERE_FINAL_DENSITY).isPresent())
				.orElse(false);
		RegionProfile resolved = hasLithoDatapack ? LITHOSPHERE : VANILLA;
		cachedProfile = resolved;
		cachedSeed = seed;
		if (LOGGED_PROFILE.compareAndSet(false, true)) {
			Outflow.LOGGER.info(
					"[Outflow] Region hierarchy using {} preset (Peta {} / Mega {} / Macro {} / Nano {}).",
					resolved.name(), resolved.petaSize, resolved.megaSize, resolved.macroSize, resolved.nanoSize
			);
		}
		return resolved;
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
