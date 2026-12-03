package com.k8bus.outflow.worldgen.feature;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.region.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.region.CryoRegime;
import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.region.RegionalRiverSystem;
import com.k8bus.outflow.worldgen.region.SiaGlacierField;
import com.k8bus.outflow.worldgen.region.SiaTerrainTileCache;
import com.mojang.serialization.MapCodec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.feature.Feature;

/**
 * Główna cecha generowania świata (Feature) odpowiedzialna za wykrywanie naturalnych niecek
 * wysokogórskich i regionalnych metodą Priority-Flood, ich ekologię zależną od biomu,
 * napełnianie wodą/lodem z dopasowanym dnem oraz orkiestrację powiązanych lodowców i rzek odpływowych.
 */
public class AlpineTarnFeature implements Feature {
	/** Singleton cechy rejestrowany w rejestrze cech Minecrafta. */
	public static final AlpineTarnFeature INSTANCE = new AlpineTarnFeature();
	/** Kodek jednostkowy zwracający zawsze instancję {@link #INSTANCE}. */
	public static final MapCodec<AlpineTarnFeature> CODEC = MapCodec.unit(INSTANCE);
	/** Liczba aktywnie trwających obliczeń siatek wodnych (używana w diagnostyce/HUD). */
	public static final AtomicInteger calculatingWaterworks = new AtomicInteger(0);
	/** Znacznik czasu (w milisekundach) rozpoczęcia ostatniego obliczenia siatki wodnej. */
	public static volatile long lastCalculationTime = 0L;
	/** Bieżący opis tekstowy etapu obliczeń sieci wodnej dla ekranu postępu / diagnostyki. */
	public static volatile String currentWaterworksStatus = "Initializing...";

	/**
	 * Flaga starszego systemu A* rzek odpływowych ({@link OutflowRiverSystem}).
	 * Wyłączona domyślnie, ponieważ rzeki wypływające dokładnie z punktów przelewowych jezior (spillover point)
	 * są obecnie zunifikowane w algebrze rzek ({@link com.k8bus.outflow.worldgen.region.RegionalRiverSystem}).
	 */
	private static final boolean ENABLE_OUTFLOW_RIVERS = false;

	/** Zwraca {@code true}, jeśli rzeki odpływowe z jezior są włączone (z uwzględnieniem globalnego {@link RegionProfile#ENABLE_RIVERS}). */
	private static boolean areOutflowRiversEnabled() {
		return ENABLE_OUTFLOW_RIVERS && RegionProfile.ENABLE_RIVERS;
	}
	/** Maksymalny łączny budżet wagowy jezior przypadający na pojedynczą komórkę siatki. */
	private static final int GRID_LAKE_BUDGET = 100;
	/** Stałe przesunięcie wysokości dodawane przy pakowaniu kluczy do kopca binarnego, aby wartości były nieujemne. */
	private static final int HEAP_HEIGHT_BIAS = 1024;
	/** Klucz funkcji gęstości używany do wykrywania datapacka Lithosphere w rejestrach świata. */
	private static final ResourceKey<DensityFunction> LITHOSPHERE_FINAL_DENSITY = ResourceKey.create(
			Registries.DENSITY_FUNCTION,
			Identifier.fromNamespaceAndPath("lithosphere", "density/final_density")
	);
	/** Czy w środowisku uruchomieniowym załadowany jest mod Lithosphere. */
	private static final boolean LITHOSPHERE_MOD_LOADED =
			FabricLoader.getInstance().isModLoaded("mr_lithosphere")
					|| FabricLoader.getInstance().isModLoaded("lithosphere");
	/** Jednorazowa flaga zapobiegająca wielokrotnemu logowaniu wykrycia profilu Lithosphere. */
	private static final AtomicBoolean LOGGED_LITHOSPHERE_PROFILE = new AtomicBoolean(false);
	/** Licznik zalogowanych podsumowań obliczeń siatek jezior (maksymalnie 5 wpisów). */
	private static final AtomicInteger LOGGED_GRID_SUMMARIES = new AtomicInteger(0);
	/** Licznik zalogowanych podsumowań obliczeń rzek odpływowych (maksymalnie 5 wpisów). */
	private static final AtomicInteger LOGGED_RIVER_SUMMARIES = new AtomicInteger(0);
	/** Ziarno świata, dla którego ostatnio wyznaczono profil skali niecek. */
	private static volatile long cachedProfileSeed = Long.MIN_VALUE;
	/** Zapamiętany profil skali niecek dla świata o ziarnie {@link #cachedProfileSeed}. */
	private static volatile BasinProfile cachedProfile = BasinProfile.VANILLA;

	/**
	 * Dwa dedykowane profile skali zalewania niecek (Priority-Flood):
	 * <ul>
	 *   <li>{@code VANILLA}: siatka komórek 4x4 w regionach 512x512, jeziora do ~352x352 bloków (~41 tys. bloków²).</li>
	 *   <li>{@code LITHOSPHERE}: włączany automatycznie po wykryciu moda lub datapacka Lithosphere;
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
				0      // largeBasinMaxHollowRimCells -> limit pustych komórek obrzeża dla dużych niecek
		),
		/** Profil wielkoskalowy dla generatora Lithosphere (siatka 1024x1024, komórki 8x8). */
		LITHOSPHERE(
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
				2      // largeBasinMaxHollowRimCells -> pojedyncza kieszeń jaskiniowa nie odrzuci wielkiego jeziora dolinowego
		);

		/** Rozmiar boku komórki siatki regionalnej w blokach. */
		final int gridSize;
		/** Twardy górny limit liczby jezior na jedną komórkę siatki. */
		final int maxLakesPerGrid;
		/** Przesunięcie bitowe rozmiaru pojedynczej komórki próbkowania ({@code cellSize = 1 << cellShift}). */
		final int cellShift;
		/** Rozmiar pojedynczej komórki próbkowania w blokach (4 lub 8). */
		final int cellSize;
		/** Maska bitowa do wyliczania przesunięcia lokalnego wewnątrz komórki ({@code cellSize - 1}). */
		final int cellMask;
		/** Odwrotność rozmiaru komórki ({@code 1.0 / cellSize}) do interpolacji dwuliniowej. */
		final double invCellSize;
		/** Krok zgrubnego skanowania minimów wysokości wyrażony w komórkach. */
		final int scanStepCells;
		/** Maksymalna liczba kroków schodzenia w dół (steepest descent) do dna doliny. */
		final int maxDescentSteps;
		/** Promień okna lokalnego dla algorytmu Priority-Flood w komórkach. */
		final int floodRadiusCells;
		/** Długość boku kwadratowego okna Priority-Flood ({@code 2 * floodRadiusCells + 1}). */
		final int floodSide;
		/** Całkowita liczba komórek w oknie Priority-Flood ({@code floodSide * floodSide}). */
		final int floodArea;
		/** Maksymalna liczba komórek tworzących pojedynczą nieckę jeziora. */
		final int maxBasinCells;
		/** Maksymalna liczba komórek przetworzonych podczas jednego przebiegu Priority-Flood. */
		final int maxExploreCells;
		/** Globalne minimum liczby komórek niecki przed zastosowaniem reguł biomu. */
		final int minBasinCells;
		/** Globalne minimum rozpiętości niecki w osi X i Z (w komórkach). */
		final int minBasinSpanCells;
		/** Globalne minimum wysokości obrzeża ponad dnem niecki (w blokach). */
		final int minRimHeight;
		/** Domyślny margines suchego lądu między jeziorami (w komórkach). */
		final int spacingPadCells;
		/** Liczba komórek po której zalewanie przerywane jest na zupełnie płaskich równinach. */
		final int flatAbortCells;
		/** Maksymalna dopuszczalna głębokość lustra wody względem najniższego punktu dna. */
		final int maxLakeDepth;
		/** Próg wysokości obrzeża, do którego stosuje się 1 blok zapasu (freeboard) zamiast 2. */
		final int singleBlockFreeboardMaxRim;
		/** Liczba dopuszczalnych wydrążonych komórek obrzeża dla dużych niecek. */
		final int largeBasinMaxHollowRimCells;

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
				int largeBasinMaxHollowRimCells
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
		}
	}

	/**
	 * Reguły ekologii jezior zależne od biomu: sterują zakresem rozmiarów jeziora, minimalną
	 * głębokością, minimalną separacją suchego lądu, szansą zachowania niecki oraz kosztem w budżecie
	 * siatki, dzięki czemu każdy biom ma własny naturalny charakter (np. częstsze mniejsze jeziora
	 * w tajdze, głębokie stawy polodowcowe w górach czy rzadkie zbiorniki kanionowe na badlandsach i pustyniach).
	 */
	public enum BiomeLakeArchetype {
		/** Tajga i zagajniki: częstsze, mniejsze i średnie jeziora borealne położone bliżej siebie (do ~6/siatkę). */
		TAIGA(
				10, 480, 3, 2, 6, 0.85f,
				12, 750, 3, 3, 6, 0.85f,
				16
		),
		/** Mokradła i dżungle: częste, kameralne i średnie laguny (do ~5/siatkę). */
		WETLAND_JUNGLE(
				12, 700, 3, 2, 7, 0.80f,
				16, 1200, 4, 3, 8, 0.80f,
				18
		),
		/** Szczyty, łąki i stoki alpejskie: piętrowe stawy polodowcowe pnące się do granicy lodowców (~4–5/siatkę). */
		ALPINE(
				12, 2600, 3, 2, 7, 0.86f,
				18, 4800, 4, 4, 9, 0.86f,
				20
		),
		/** Lasy, wzgórza i równiny strefy umiarkowanej: klasyczne, dobrze rozstawione jeziora (~2–3/siatkę). */
		TEMPERATE(
				18, 2600, 4, 3, 12, 0.58f,
				30, 4800, 5, 5, 15, 0.58f,
				34
		),
		/** Śnieżna tundra i lodowe kolce: rzadsze zamarznięte jeziora (~2/siatkę). */
		TUNDRA(
				20, 2600, 4, 3, 13, 0.45f,
				36, 4800, 5, 6, 17, 0.45f,
				40
		),
		/** Suche badlandsy, pustynie i sawanny: rzadkie, głębokie zbiorniki kanionowe i oazy (0–1/siatkę). */
		ARID(
				24, 2600, 4, 4, 16, 0.30f,
				48, 4800, 6, 7, 20, 0.32f,
				55
		);

		/** Minimalna liczba komórek niecki dla profilu Vanilla. */
		final int vanillaMinCells;
		/** Maksymalna liczba komórek niecki dla profilu Vanilla. */
		final int vanillaMaxCells;
		/** Minimalna rozpiętość niecki w osiach X i Z (w komórkach) dla profilu Vanilla. */
		final int vanillaMinSpanCells;
		/** Minimalna wysokość obrzeża ponad dnem dla profilu Vanilla. */
		final int vanillaMinRimHeight;
		/** Minimalny odstęp między jeziorami (w komórkach) dla profilu Vanilla. */
		final int vanillaSpacingPadCells;
		/** Bazowe prawdopodobieństwo zachowania wykrytej niecki dla profilu Vanilla. */
		final float vanillaKeepChance;

		/** Minimalna liczba komórek niecki dla profilu Lithosphere. */
		final int lithoMinCells;
		/** Maksymalna liczba komórek niecki dla profilu Lithosphere. */
		final int lithoMaxCells;
		/** Minimalna rozpiętość niecki w osiach X i Z (w komórkach) dla profilu Lithosphere. */
		final int lithoMinSpanCells;
		/** Minimalna wysokość obrzeża ponad dnem dla profilu Lithosphere. */
		final int lithoMinRimHeight;
		/** Minimalny odstęp między jeziorami (w komórkach) dla profilu Lithosphere. */
		final int lithoSpacingPadCells;
		/** Bazowe prawdopodobieństwo zachowania wykrytej niecki dla profilu Lithosphere. */
		final float lithoKeepChance;

		/** Koszt pojedynczego jeziora tego archetypu w regionalnym budżecie {@link #GRID_LAKE_BUDGET}. */
		final int budgetCost;

		/** Inicjalizuje progi rozmiaru, głębokości, odstępów, rzadkości i kosztu budżetowego dla obu profili. */
		BiomeLakeArchetype(
				int vanillaMinCells,
				int vanillaMaxCells,
				int vanillaMinSpanCells,
				int vanillaMinRimHeight,
				int vanillaSpacingPadCells,
				float vanillaKeepChance,
				int lithoMinCells,
				int lithoMaxCells,
				int lithoMinSpanCells,
				int lithoMinRimHeight,
				int lithoSpacingPadCells,
				float lithoKeepChance,
				int budgetCost
		) {
			this.vanillaMinCells = vanillaMinCells;
			this.vanillaMaxCells = vanillaMaxCells;
			this.vanillaMinSpanCells = vanillaMinSpanCells;
			this.vanillaMinRimHeight = vanillaMinRimHeight;
			this.vanillaSpacingPadCells = vanillaSpacingPadCells;
			this.vanillaKeepChance = vanillaKeepChance;
			this.lithoMinCells = lithoMinCells;
			this.lithoMaxCells = lithoMaxCells;
			this.lithoMinSpanCells = lithoMinSpanCells;
			this.lithoMinRimHeight = lithoMinRimHeight;
			this.lithoSpacingPadCells = lithoSpacingPadCells;
			this.lithoKeepChance = lithoKeepChance;
			this.budgetCost = budgetCost;
		}

		/** Zwraca minimalną powierzchnię niecki (w komórkach) dla zadanego profilu. */
		int minCells(BasinProfile profile) {
			return profile == BasinProfile.LITHOSPHERE ? lithoMinCells : vanillaMinCells;
		}

		/** Zwraca maksymalną powierzchnię niecki (w komórkach) dla zadanego profilu. */
		int maxCells(BasinProfile profile) {
			return profile == BasinProfile.LITHOSPHERE ? lithoMaxCells : vanillaMaxCells;
		}

		/** Zwraca minimalną rozpiętość w komórkach dla zadanego profilu. */
		int minSpanCells(BasinProfile profile) {
			return profile == BasinProfile.LITHOSPHERE ? lithoMinSpanCells : vanillaMinSpanCells;
		}

		/** Zwraca minimalną wysokość obrzeża (głębokość misy) dla zadanego profilu. */
		int minRimHeight(BasinProfile profile) {
			return profile == BasinProfile.LITHOSPHERE ? lithoMinRimHeight : vanillaMinRimHeight;
		}

		/** Zwraca wymagany odstęp suchego lądu (w komórkach) od sąsiednich jezior dla zadanego profilu. */
		int spacingPadCells(BasinProfile profile) {
			return profile == BasinProfile.LITHOSPHERE ? lithoSpacingPadCells : vanillaSpacingPadCells;
		}

		/** Zwraca bazową szansę zachowania niecki dla zadanego profilu. */
		float keepChance(BasinProfile profile) {
			return profile == BasinProfile.LITHOSPHERE ? lithoKeepChance : vanillaKeepChance;
		}
	}

	/**
	 * Klasyfikuje biom centralny niecki (z uwzględnieniem wysokości lustra wody) do odpowiedniego
	 * archetypu ekologicznego {@link BiomeLakeArchetype}.
	 */
	private static BiomeLakeArchetype classifyBiomeArchetype(Holder<Biome> biome, int waterLevel) {
		if (biome.is(BiomeTags.IS_TAIGA) || biome.is(Biomes.GROVE)) {
			return BiomeLakeArchetype.TAIGA;
		}
		if (biome.is(BiomeTags.IS_JUNGLE) || biome.is(BiomeTags.HAS_SWAMP_HUT)
				|| biome.is(Biomes.SWAMP) || biome.is(Biomes.MANGROVE_SWAMP)) {
			return BiomeLakeArchetype.WETLAND_JUNGLE;
		}
		if (biome.is(BiomeTags.IS_BADLANDS) || biome.is(BiomeTags.IS_SAVANNA)
				|| biome.is(BiomeTags.HAS_DESERT_PYRAMID) || biome.is(Biomes.DESERT)
				|| !biome.value().hasPrecipitation()) {
			return BiomeLakeArchetype.ARID;
		}
		if (biome.is(BiomeTags.IS_MOUNTAIN) || biome.is(Biomes.MEADOW) || biome.is(Biomes.CHERRY_GROVE)
				|| biome.is(Biomes.SNOWY_SLOPES) || biome.is(Biomes.JAGGED_PEAKS)
				|| biome.is(Biomes.FROZEN_PEAKS) || biome.is(Biomes.STONY_PEAKS)
				|| (biome.is(BiomeTags.IS_RIVER) && waterLevel >= 110)) {
			return BiomeLakeArchetype.ALPINE;
		}
		if (biome.is(Biomes.SNOWY_PLAINS) || biome.is(Biomes.ICE_SPIKES)
				|| biome.value().getBaseTemperature() <= 0.05f) {
			return BiomeLakeArchetype.TUNDRA;
		}
		return BiomeLakeArchetype.TEMPERATE;
	}

	/**
	 * Motyw materiałowy dna jeziora oraz roślinności wodnej przypisywany na podstawie biomu kolumny.
	 */
	private enum LakeBedTheme {
		/** Badlandsy: czerwony piasek, terakota i czerwony piaskowiec. */
		BADLANDS,
		/** Pustynie: piasek, piaskowiec i domieszki gliny. */
		DESERT,
		/** Sawanny: piasek, twarda ziemia, glina i terakota. */
		SAVANNA,
		/** Bagna i namorzyny: błoto, ziemia z korzeniami, glina i tuf. */
		SWAMP,
		/** Dżungle: piasek, błoto, glina i zamszony bruk. */
		JUNGLE,
		/** Blady ogród: żwir, błoto, glina, tuf i andezyt. */
		PALE_GARDEN,
		/** Ciemny las: błoto, twarda ziemia, żwir, glina i tuf. */
		DARK_FOREST,
		/** Tajga i zagajniki: żwir, twarda ziemia, glina i andezyt. */
		TAIGA,
		/** Biomy lodowe i mroźne: żwir, andezyt, glina oraz zbity lód. */
		FROZEN,
		/** Wysokogórskie szczyty i wietrzne wzgórza: żwir, andezyt, bruk i kalcyt. */
		ALPINE,
		/** Łąki i wiśniowe gaje: piasek, żwir, glina i kalcyt. */
		MEADOW_CHERRY,
		/** Wyspy grzybowe: błoto, glina i żwir. */
		MUSHROOM,
		/** Pozostałe biomy umiarkowane: piasek, żwir, glina i skała. */
		TEMPERATE
	}

	/**
	 * Dobiera motyw dna jeziora {@link LakeBedTheme} na podstawie biomu oraz wysokości lustra wody.
	 */
	private static LakeBedTheme classifyLakeBedTheme(Holder<Biome> biome, int waterLevel) {
		if (biome.is(BiomeTags.IS_BADLANDS)) {
			return LakeBedTheme.BADLANDS;
		}
		if (biome.is(Biomes.SWAMP) || biome.is(Biomes.MANGROVE_SWAMP) || biome.is(BiomeTags.HAS_SWAMP_HUT)) {
			return LakeBedTheme.SWAMP;
		}
		if (biome.is(BiomeTags.IS_JUNGLE)) {
			return LakeBedTheme.JUNGLE;
		}
		if (biome.is(Biomes.DESERT) || biome.is(BiomeTags.HAS_DESERT_PYRAMID)) {
			return LakeBedTheme.DESERT;
		}
		if (biome.is(BiomeTags.IS_SAVANNA)) {
			return LakeBedTheme.SAVANNA;
		}
		if (biome.is(Biomes.PALE_GARDEN)) {
			return LakeBedTheme.PALE_GARDEN;
		}
		if (biome.is(Biomes.DARK_FOREST)) {
			return LakeBedTheme.DARK_FOREST;
		}
		if (biome.is(Biomes.MUSHROOM_FIELDS)) {
			return LakeBedTheme.MUSHROOM;
		}
		if (biome.is(Biomes.ICE_SPIKES) || biome.is(Biomes.FROZEN_PEAKS) || biome.is(Biomes.SNOWY_PLAINS)
				|| biome.is(Biomes.SNOWY_SLOPES) || biome.is(Biomes.SNOWY_TAIGA)
				|| biome.value().getBaseTemperature() <= 0.05f) {
			return LakeBedTheme.FROZEN;
		}
		if (biome.is(BiomeTags.IS_TAIGA) || biome.is(Biomes.GROVE)) {
			return LakeBedTheme.TAIGA;
		}
		if (biome.is(Biomes.CHERRY_GROVE) || biome.is(Biomes.MEADOW)) {
			return LakeBedTheme.MEADOW_CHERRY;
		}
		if (biome.is(Biomes.STONY_PEAKS) || biome.is(Biomes.JAGGED_PEAKS)
				|| biome.is(Biomes.WINDSWEPT_GRAVELLY_HILLS) || biome.is(Biomes.WINDSWEPT_HILLS)
				|| biome.is(Biomes.WINDSWEPT_FOREST) || biome.is(BiomeTags.IS_MOUNTAIN)
				|| (biome.is(BiomeTags.IS_RIVER) && waterLevel >= 110)) {
			return LakeBedTheme.ALPINE;
		}
		if (!biome.value().hasPrecipitation()) {
			return biome.value().getBaseTemperature() >= 1.5f ? LakeBedTheme.DESERT : LakeBedTheme.SAVANNA;
		}
		return LakeBedTheme.TEMPERATE;
	}

	/**
	 * Wylicza deterministyczną wartość z przedziału {@code [0, 1)} na podstawie ziarna świata
	 * i współrzędnych najgłębszej komórki niecki (zapewnia spójność na granicach siatek).
	 */
	private static float deterministicBasinRoll(long worldSeed, int deepestCx, int deepestCz) {
		long h = worldSeed
				^ ((long) deepestCx * 0x9E3779B97F4A7C15L)
				^ ((long) deepestCz * 0xBF58476D1CE4E5B9L);
		h ^= h >>> 30;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 27;
		h *= 0x94D049BB133111EBL;
		h ^= h >>> 31;
		return ((h >>> 40) & 0xFFFFFFL) / (float) (1 << 24);
	}

	// 4-spójne sąsiedztwo odpowiada fizyce wody w Minecrafcie i zapobiega fałszywym przelewom po przekątnej przez wąskie granie
	/** Przesunięcia X dla 4 sąsiadów ortogonalnych. */
	private static final int[] NEIGHBOR_DX = {1, -1, 0, 0};
	/** Przesunięcia Z dla 4 sąsiadów ortogonalnych. */
	private static final int[] NEIGHBOR_DZ = {0, 0, 1, -1};
	/** Cztery kierunki ortogonalne używane przy schodzeniu w dół stoku (steepest descent). */
	private static final int[][] DESCENT_DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

	/** Domyślny stan bloku trawy (domyślna warstwa wierzchnia obrzeża). */
	private static final BlockState GRASS_BLOCK_STATE = Blocks.GRASS_BLOCK.defaultBlockState();
	/** Domyślny stan ziemi. */
	private static final BlockState DIRT_STATE = Blocks.DIRT.defaultBlockState();
	/** Domyślny stan twardej ziemi. */
	private static final BlockState COARSE_DIRT_STATE = Blocks.COARSE_DIRT.defaultBlockState();
	/** Domyślny stan ukorzenionej ziemi. */
	private static final BlockState ROOTED_DIRT_STATE = Blocks.ROOTED_DIRT.defaultBlockState();
	/** Domyślny stan błota. */
	private static final BlockState MUD_STATE = Blocks.MUD.defaultBlockState();
	/** Domyślny stan kamienia. */
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	/** Domyślny stan łupka głębinowego. */
	private static final BlockState DEEPSLATE_STATE = Blocks.DEEPSLATE.defaultBlockState();
	/** Domyślny stan andezytu. */
	private static final BlockState ANDESITE_STATE = Blocks.ANDESITE.defaultBlockState();
	/** Domyślny stan tufu. */
	private static final BlockState TUFF_STATE = Blocks.TUFF.defaultBlockState();
	/** Domyślny stan kalcytu. */
	private static final BlockState CALCITE_STATE = Blocks.CALCITE.defaultBlockState();
	/** Domyślny stan bruku. */
	private static final BlockState COBBLESTONE_STATE = Blocks.COBBLESTONE.defaultBlockState();
	/** Domyślny stan zamszonego bruku. */
	private static final BlockState MOSSY_COBBLESTONE_STATE = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
	/** Domyślny stan terakoty. */
	private static final BlockState TERRACOTTA_STATE = Blocks.TERRACOTTA.defaultBlockState();
	/** Domyślny stan piaskowca. */
	private static final BlockState SANDSTONE_STATE = Blocks.SANDSTONE.defaultBlockState();
	/** Domyślny stan czerwonego piaskowca. */
	private static final BlockState RED_SANDSTONE_STATE = Blocks.RED_SANDSTONE.defaultBlockState();
	/** Domyślny stan powietrza. */
	private static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	/** Domyślny stan zwykłego lodu pokrywającego zamarznięte lustro wody. */
	private static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	/** Domyślny stan zbitego lodu stosowanego na dnach jezior w biomach lodowych. */
	private static final BlockState PACKED_ICE_STATE = Blocks.PACKED_ICE.defaultBlockState();
	/** Domyślny stan wody. */
	private static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	/** Domyślny stan piasku. */
	private static final BlockState SAND_STATE = Blocks.SAND.defaultBlockState();
	/** Domyślny stan czerwonego piasku. */
	private static final BlockState RED_SAND_STATE = Blocks.RED_SAND.defaultBlockState();
	/** Domyślny stan żwiru. */
	private static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	/** Domyślny stan gliny. */
	private static final BlockState CLAY_STATE = Blocks.CLAY.defaultBlockState();
	/** Domyślny stan lilii wodnej generowanej na płytkich ciepłych wodach. */
	private static final BlockState LILY_PAD_STATE = Blocks.LILY_PAD.defaultBlockState();
	/** Domyślny stan trawy morskiej generowanej na dnie jezior. */
	private static final BlockState SEAGRASS_STATE = Blocks.SEAGRASS.defaultBlockState();

	/** Pusta tablica jezior współdzielona przez regiony bez żadnych niecek. */
	public static final LakeBasinData[] EMPTY_LAKES = new LakeBasinData[0];
	/** Pusty obiekt sieci wodnej zwracany, gdy w regionie nie ma ani jezior, ani rzek. */
	private static final ResolvedGridWaterworks EMPTY_WATERWORKS = new ResolvedGridWaterworks(EMPTY_LAKES, OutflowRiverSystem.EMPTY_RIVERS, EMPTY_LAKES);

	/**
	 * Rozwiązany zestaw niecek jezior oraz rzek odpływowych obowiązujący w danej komórce siatki
	 * po deduplikacji między sąsiednimi komórkami 3x3 i filtracji względem granic regionu.
	 */
	public record ResolvedGridWaterworks(
			LakeBasinData[] lakes,
			OutflowRiverSystem.OutflowRiverData[] rivers,
			LakeBasinData[] neighborhoodLakes
	) {
	}

	// Nieblokujący cache single-flight surowych list jezior dla poszczególnych komórek siatki (bez blokady segmentu Guava podczas obliczeń)
	private static final Cache<LakeCacheKey, CompletableFuture<List<LakeBasinData>>> RAW_GRID_CACHE = CacheBuilder.newBuilder()
			.maximumSize(1024L)
			.concurrencyLevel(32)
			.build();

	// Zdeduplikowana między sąsiednimi siatkami i przycięta do granic regionu lista jezior i rzek współdzielona przez wszystkie chunki w siatce
	private static final Cache<LakeCacheKey, ResolvedGridWaterworks> RESOLVED_GRID_CACHE = CacheBuilder.newBuilder()
			.maximumSize(512L)
			.concurrencyLevel(32)
			.build();

	/**
	 * Klucz pamięci podręcznej jednoznacznie identyfikujący komórkę siatki wodnej w danym świecie i profilu.
	 */
	private record LakeCacheKey(long seed, int gridX, int gridZ, BasinProfile profile) {
	}

	/**
	 * Czyści wszystkie pamięci podręczne surowych i rozwiązanych siatek wodnych (np. przy zmianie świata).
	 */
	public static void clearCaches() {
		RAW_GRID_CACHE.invalidateAll();
		RESOLVED_GRID_CACHE.invalidateAll();
		OutflowRiverSystem.clearCache();
	}

	/**
	 * Wyznacza i buforuje profil skali niecek ({@link BasinProfile#LITHOSPHERE} lub {@link BasinProfile#VANILLA})
	 * na podstawie załadowanych modów oraz obecności funkcji gęstości datapacka Lithosphere w rejestrach świata.
	 */
	public static BasinProfile resolveProfile(RegistryAccess registryAccess, long seed) {
		if (LITHOSPHERE_MOD_LOADED) {
			if (LOGGED_LITHOSPHERE_PROFILE.compareAndSet(false, true)) {
				Outflow.LOGGER.info("[Outflow] Lithosphere mod detected — enabling mega-basin flood-fill preset (1024x1024 grids, up to ~300k blocks^2 per lake).");
			}
			return BasinProfile.LITHOSPHERE;
		}
		if (seed == cachedProfileSeed) {
			return cachedProfile;
		}
		boolean hasLithosphereDatapack = registryAccess
				.lookup(Registries.DENSITY_FUNCTION)
				.map(reg -> reg.get(LITHOSPHERE_FINAL_DENSITY).isPresent())
				.orElse(false);
		BasinProfile profile = hasLithosphereDatapack ? BasinProfile.LITHOSPHERE : BasinProfile.VANILLA;
		cachedProfile = profile;
		cachedProfileSeed = seed;
		if (profile == BasinProfile.LITHOSPHERE && LOGGED_LITHOSPHERE_PROFILE.compareAndSet(false, true)) {
			Outflow.LOGGER.info("[Outflow] Lithosphere datapack detected — enabling mega-basin flood-fill preset (1024x1024 grids, up to ~300k blocks^2 per lake).");
		}
		return profile;
	}

	/**
	 * Dokładna naturalna niecka terenu zalana algorytmem Priority-Flood na siatce komórek profilu
	 * (4x4 w Vanilla, 8x8 w Lithosphere). Przechowuje maskę z 1-komórkowym marginesem oraz pole wysokości
	 * narożników, dzięki czemu umieszczanie wody podąża dokładnie za naturalną linią brzegową (interpolacja
	 * dwuliniowa / marching squares) bez wycinania wzgórz.
	 */
	public static final class LakeBasinData {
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
		LakeBasinData(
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
		 * jezioro zalewa przedział pionowy {@code [boxMinY, boxMaxY]} (wykorzystywane przez {@link LakeStructureGuard}).
		 */
		boolean floodsVerticalRangeAt(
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
			int aMinX = this.cellMinX + 1;
			int aMaxX = this.cellMinX + this.gridW - 2;
			int aMinZ = this.cellMinZ + 1;
			int aMaxZ = this.cellMinZ + this.gridH - 2;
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
				int az = cz - this.cellMinZ;
				int aRow = az * this.gridW;
				for (int cx = overlapMinX; cx <= overlapMaxX; cx++) {
					int ax = cx - this.cellMinX;
					int aIdx = aRow + ax;
					if (this.inBasin[aIdx] == 0) {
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
							&& this.inBasin[aIdx - 1] != 0
							&& this.inBasin[aIdx + 1] != 0
							&& this.inBasin[aIdx - this.gridW] != 0
							&& this.inBasin[aIdx + this.gridW] != 0) {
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
		long prominenceScore() {
			int depth = Math.max(1, Math.min(24, waterLevel - minBasinY));
			return (long) basinCellCount * depth;
		}
	}

	/**
	 * Deterministyczny komparator priorytetu jezior: wyżej stawiane są jeziora bardziej wyraziste
	 * (większe i głębsze), następnie o większej powierzchni, niższym poziomie wody i mniejszych współrzędnych.
	 */
	public static int compareLakePriority(LakeBasinData a, LakeBasinData b) {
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
	 * Lekka prymitywna mapa otwartego adresowania ({@code long -> int}) bez alokacji obiektów,
	 * buforująca próbkowane wysokości terenu dla komórek {@code (cx, cz)} w trakcie skanowania siatki.
	 */
	static final class LongIntMap {
		/** Wartość strażnicza oznaczająca pusty slot w tablicy kluczy. */
		private static final long EMPTY = Long.MIN_VALUE;
		/** Przesunięcie bitowe zamieniające indeks komórki na współrzędną bloku świata. */
		private final int cellShift;
		/** Ziarno świata do bezkosztowego odpytywania współdzielonej pamięci kafelków 8x8. */
		private final long worldSeed;
		/** Poziom morza używany w kluczu pamięci kafelków terenu. */
		private final int seaLevel;
		/** Lokalny jednopozycyjny bufor ostatnio trafionego kafelka {@link SiaTerrainTileCache}. */
		private int lastTileX = Integer.MIN_VALUE;
		private int lastTileZ = Integer.MIN_VALUE;
		private short[] lastTileHeights;
		/** Tablica spakowanych kluczy współrzędnych {@code (cx, cz)}. */
		private long[] keys;
		/** Tablica zapamiętanych wysokości terenu odpowiadających kluczom. */
		private int[] values;
		/** Maska bitowa do indeksowania tablicy o rozmiarze będącym potęgą dwójki. */
		private int mask;
		/** Liczba aktualnie zapisanych wpisów. */
		private int size;
		/** Próg zapełnienia (75%), po przekroczeniu którego tablica zostaje podwojona. */
		private int threshold;

		/** Tworzy mapę buforującą wysokości o przewidywanej pojemności i rozdzielczości komórek. */
		LongIntMap(int expectedCapacity, int cellShift) {
			this(expectedCapacity, cellShift, 0L, Integer.MIN_VALUE);
		}

		/** Tworzy mapę buforującą wysokości połączoną ze współdzielonym cache'em kafelków 8-blokowych. */
		LongIntMap(int expectedCapacity, int cellShift, long worldSeed, int seaLevel) {
			this.cellShift = cellShift;
			this.worldSeed = worldSeed;
			this.seaLevel = seaLevel;
			int cap = Integer.highestOneBit(Math.max(16, expectedCapacity * 2) - 1) << 1;
			this.keys = new long[cap];
			this.values = new int[cap];
			Arrays.fill(this.keys, EMPTY);
			this.mask = cap - 1;
			this.threshold = (cap * 3) / 4;
		}

		/**
		 * Zwraca wysokość terenu dla komórki {@code (cx, cz)} z lokalnego cache'u,
		 * a w przypadku braku wpisu próbkuje ją przez {@code sampler} i zapisuje w mapie.
		 */
		int getCellHeight(int cx, int cz, FastHeightSampler sampler) {
			long key = ((long) cx & 0xFFFFFFFFL) | (((long) cz & 0xFFFFFFFFL) << 32);
			int idx = mix(key) & mask;
			while (true) {
				long k = keys[idx];
				if (k == key) {
					return values[idx];
				}
				if (k == EMPTY) {
					int wx = cx << cellShift;
					int wz = cz << cellShift;
					int h;
					if (seaLevel != Integer.MIN_VALUE && ((wx | wz) & 7) == 0) {
						int tx = wx >> (SiaTerrainTileCache.TILE_CELLS_SHIFT + SiaTerrainTileCache.CELL_SHIFT);
						int tz = wz >> (SiaTerrainTileCache.TILE_CELLS_SHIFT + SiaTerrainTileCache.CELL_SHIFT);
						short[] heights;
						if (tx == lastTileX && tz == lastTileZ) {
							heights = lastTileHeights;
						} else {
							heights = SiaTerrainTileCache.tryGetCachedTileHeights(worldSeed, seaLevel, tx, tz);
							lastTileX = tx;
							lastTileZ = tz;
							lastTileHeights = heights;
						}
						if (heights != null) {
							int lx = (wx >> SiaTerrainTileCache.CELL_SHIFT) & SiaTerrainTileCache.TILE_CELL_MASK;
							int lz = (wz >> SiaTerrainTileCache.CELL_SHIFT) & SiaTerrainTileCache.TILE_CELL_MASK;
							h = heights[(lz << SiaTerrainTileCache.TILE_CELLS_SHIFT) | lx];
						} else {
							h = sampler.sampleHeight(wx, wz);
						}
					} else {
						h = sampler.sampleHeight(wx, wz);
					}
					put(idx, key, h);
					return h;
				}
				idx = (idx + 1) & mask;
			}
		}

		/** Zapisuje w mapie wstępnie wyliczoną (np. równolegle) wysokość komórki {@code (cx, cz)}. */
		void putKnownHeight(int cx, int cz, int h) {
			long key = ((long) cx & 0xFFFFFFFFL) | (((long) cz & 0xFFFFFFFFL) << 32);
			int idx = mix(key) & mask;
			while (true) {
				long k = keys[idx];
				if (k == key) {
					return;
				}
				if (k == EMPTY) {
					put(idx, key, h);
					return;
				}
				idx = (idx + 1) & mask;
			}
		}

		/** Wstawia wpis pod znalezionym pustym indeksem i powiększa tablicę po osiągnięciu progu. */
		private void put(int idx, long key, int val) {
			keys[idx] = key;
			values[idx] = val;
			if (++size >= threshold) {
				rehash();
			}
		}

		/** Podwaja pojemność tablicy mieszającej i ponownie rozmieszcza wszystkie istniejące wpisy. */
		private void rehash() {
			long[] oldKeys = keys;
			int[] oldValues = values;
			int newCap = oldKeys.length << 1;
			long[] newKeys = new long[newCap];
			int[] newValues = new int[newCap];
			Arrays.fill(newKeys, EMPTY);
			int newMask = newCap - 1;
			for (int i = 0; i < oldKeys.length; i++) {
				long k = oldKeys[i];
				if (k != EMPTY) {
					int idx = mix(k) & newMask;
					while (newKeys[idx] != EMPTY) {
						idx = (idx + 1) & newMask;
					}
					newKeys[idx] = k;
					newValues[idx] = oldValues[i];
				}
			}
			this.keys = newKeys;
			this.values = newValues;
			this.mask = newMask;
			this.threshold = (newCap * 3) / 4;
		}

		/** Szybka funkcja mieszająca MurmurHash3 (64 -> 32 bit) rozpraszająca klucze współrzędnych. */
		private static int mix(long z) {
			z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
			z = (z ^ (z >>> 33)) * 0xc4ceb9fe1a85ec53L;
			return (int) (z ^ (z >>> 33));
		}
	}

	/**
	 * Wielokrotnego użytku, bezalokacyjne bufory robocze dla algorytmu zlewniowego Watershed Priority-Flood.
	 */
	private static final class FloodWorkspace {
		/** Binarny kopiec minimalny przechowujący spakowane pary {@code (wysokość + bias, localIdx)}. */
		final long[] heap;
		/** Tablica znaczników odwiedzin eliminująca konieczność zerowania całej tablicy między przebiegami. */
		final int[] visitedStamp;
		/** Lokalne wysokości komórek zapamiętane w bieżącym oknie zalewania. */
		final short[] localHeights;
		/** Kolejność zdejmowanych z kopca indeksów lokalnych komórek. */
		final int[] poppedIdx;
		/** Monotonicznie niemalejący poziom wody ({@code maxH}) w momencie zdjęcia danej komórki z kopca. */
		final short[] poppedLevel;
		/** Aktualny numer generacji znacznika odwiedzin (inkrementowany przy każdym resecie). */
		int stamp = 1;
		/** Bieżąca liczba elementów na kopcu. */
		int heapSize = 0;

		/** Alokuje tablice robocze o rozmiarze dopasowanym do wybranego profilu skali. */
		FloodWorkspace(BasinProfile profile) {
			this.heap = new long[profile.floodArea + 1];
			this.visitedStamp = new int[profile.floodArea];
			this.localHeights = new short[profile.floodArea];
			this.poppedIdx = new int[profile.maxExploreCells + 1];
			this.poppedLevel = new short[profile.maxExploreCells + 1];
		}

		/** Resetuje stan kopca i inkrementuje znacznik odwiedzin w czasie O(1) przed kolejnym kandydatem. */
		void reset() {
			heapSize = 0;
			stamp++;
			if (stamp == Integer.MAX_VALUE) {
				Arrays.fill(visitedStamp, 0);
				stamp = 1;
			}
		}

		/** Wstawia komórkę {@code localIdx} o wysokości {@code height} do binarnego kopca minimalnego. */
		void heapPush(int height, int localIdx) {
			long entry = ((long) (height + HEAP_HEIGHT_BIAS) << 20) | (localIdx & 0xFFFFFL);
			int i = heapSize++;
			while (i > 0) {
				int parent = (i - 1) >>> 1;
				long pVal = heap[parent];
				if (pVal <= entry) {
					break;
				}
				heap[i] = pVal;
				i = parent;
			}
			heap[i] = entry;
		}

		/** Zdejmuje i zwraca ze szczytu kopca spakowany wpis komórki o najniższej wysokości. */
		long heapPop() {
			long min = heap[0];
			int n = --heapSize;
			if (n > 0) {
				long last = heap[n];
				int i = 0;
				int half = n >>> 1;
				while (i < half) {
					int left = (i << 1) + 1;
					int right = left + 1;
					int smallest = (right < n && heap[right] < heap[left]) ? right : left;
					if (last <= heap[smallest]) {
						break;
					}
					heap[i] = heap[smallest];
					i = smallest;
				}
				heap[i] = last;
			}
			return min;
		}
	}

	/** Prywatny konstruktor singletona cechy. */
	private AlpineTarnFeature() {
	}

	/** Zwraca jednostkowy kodek cechy wymagany przez interfejs {@link Feature}. */
	@Override
	public MapCodec<AlpineTarnFeature> codec() {
		return CODEC;
	}

	/**
	 * Sprawdza, czy stan bloku reprezentuje stałe podłoże terenowe (wykluczając lód, sypki śnieg,
	 * pnie, liście i deski).
	 */
	private static boolean isSolidTerrainBlock(BlockState state) {
		return state.isSolidRender()
				&& !state.is(Blocks.ICE)
				&& !state.is(Blocks.POWDER_SNOW)
				&& !state.is(BlockTags.LOGS)
				&& !state.is(BlockTags.LEAVES)
				&& !state.is(BlockTags.PLANKS);
	}

	/**
	 * Określa, czy naturalny wierzchni blok gruntu powinien zostać zamieniony na materiał dna jeziora
	 * (np. trawa, ziemia, piasek, żwir, śnieg, glina), w odróżnieniu od odsłoniętej litej skały.
	 */
	private static boolean isConvertibleLakeBedSurface(BlockState state) {
		return state.is(Blocks.GRASS_BLOCK)
				|| state.is(Blocks.DIRT)
				|| state.is(Blocks.COARSE_DIRT)
				|| state.is(Blocks.PODZOL)
				|| state.is(Blocks.ROOTED_DIRT)
				|| state.is(Blocks.MYCELIUM)
				|| state.is(Blocks.MOSS_BLOCK)
				|| state.is(Blocks.PALE_MOSS_BLOCK)
				|| state.is(Blocks.MUD)
				|| state.is(Blocks.SNOW_BLOCK)
				|| state.is(Blocks.SAND)
				|| state.is(Blocks.RED_SAND)
				|| state.is(Blocks.GRAVEL)
				|| state.is(Blocks.CLAY);
	}

	/**
	 * Dobiera naturalny blok dna jeziora dla danej pozycji {@code (wx, wz)} na podstawie motywu biomu,
	 * oryginalnego biomu, wysokości dna {@code floorY} oraz głębokości wody {@code waterDepth},
	 * wykorzystując deterministyczne szumy trygonometryczne do tworzenia płynnych łat osadów.
	 */
	private static BlockState selectLakeBedState(
			LakeBedTheme theme,
			Holder<Biome> origBiome,
			int wx,
			int wz,
			int floorY,
			int waterDepth
	) {
		// Deterministyczny szum podstawowy i akcentowy urozmaicający skład osadów na dnie
		double bedNoise = Math.sin(wx * 0.137 + wz * 0.083)
				+ Math.cos(wx * 0.091 - wz * 0.173)
				+ Math.sin(wx * 0.231 + wz * 0.211)
				+ Math.cos(wx * 0.043 - wz * 0.057);
		float nNorm = (float) ((bedNoise + 3.0) / 6.0);
		if (nNorm < 0.0f) {
			nNorm = 0.0f;
		} else if (nNorm > 1.0f) {
			nNorm = 1.0f;
		}
		double accentNoise = Math.sin(wx * 0.193 - wz * 0.127 + 1.3)
				+ Math.cos(wx * 0.067 + wz * 0.149 - 0.7);
		float accent = (float) ((accentNoise + 2.0) * 0.25);
		BlockState deepRock = floorY < 0 ? DEEPSLATE_STATE : STONE_STATE;

		// Dobór warstw osadowych (płycizna -> średnia głębokość -> głębina) dla każdego motywu biomu
		return switch (theme) {
			case BADLANDS -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.65f ? RED_SAND_STATE : (accent < 0.55f ? TERRACOTTA_STATE : RED_SANDSTONE_STATE);
				} else if (waterDepth <= 7) {
					yield nNorm < 0.35f ? RED_SAND_STATE : (nNorm < 0.65f ? TERRACOTTA_STATE : (nNorm < 0.85f ? RED_SANDSTONE_STATE : CLAY_STATE));
				} else if (waterDepth <= 14) {
					yield nNorm < 0.45f ? RED_SANDSTONE_STATE : (nNorm < 0.78f ? TERRACOTTA_STATE : deepRock);
				} else {
					yield floorY < 0 ? DEEPSLATE_STATE : (nNorm < 0.45f ? TERRACOTTA_STATE : STONE_STATE);
				}
			}
			case DESERT -> {
				if (waterDepth <= 3) {
					yield nNorm < 0.75f ? SAND_STATE : (accent < 0.35f ? CLAY_STATE : SANDSTONE_STATE);
				} else if (waterDepth <= 8) {
					yield nNorm < 0.42f ? SAND_STATE : (nNorm < 0.80f ? SANDSTONE_STATE : CLAY_STATE);
				} else if (waterDepth <= 14) {
					yield nNorm < 0.68f ? SANDSTONE_STATE : deepRock;
				} else {
					yield floorY < 0 ? DEEPSLATE_STATE : (nNorm < 0.45f ? SANDSTONE_STATE : STONE_STATE);
				}
			}
			case SAVANNA -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.45f ? SAND_STATE : (nNorm < 0.80f ? COARSE_DIRT_STATE : MUD_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.35f ? CLAY_STATE : (nNorm < 0.68f ? SAND_STATE : (accent < 0.45f ? TERRACOTTA_STATE : GRAVEL_STATE));
				} else if (waterDepth <= 12) {
					yield nNorm < 0.38f ? CLAY_STATE : (nNorm < 0.65f ? SANDSTONE_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case SWAMP -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.52f ? MUD_STATE : (nNorm < 0.82f ? ROOTED_DIRT_STATE : CLAY_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.48f ? MUD_STATE : (nNorm < 0.82f ? CLAY_STATE : GRAVEL_STATE);
				} else if (waterDepth <= 12) {
					yield nNorm < 0.40f ? MUD_STATE : (nNorm < 0.70f ? CLAY_STATE : (floorY < 0 ? DEEPSLATE_STATE : TUFF_STATE));
				} else {
					yield floorY < 0 ? DEEPSLATE_STATE : (nNorm < 0.45f ? TUFF_STATE : STONE_STATE);
				}
			}
			case JUNGLE -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.42f ? SAND_STATE : (nNorm < 0.78f ? MUD_STATE : CLAY_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.38f ? CLAY_STATE : (nNorm < 0.68f ? MUD_STATE : (accent < 0.55f ? MOSSY_COBBLESTONE_STATE : GRAVEL_STATE));
				} else if (waterDepth <= 12) {
					yield nNorm < 0.35f ? CLAY_STATE : (nNorm < 0.58f ? MOSSY_COBBLESTONE_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case PALE_GARDEN -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.50f ? GRAVEL_STATE : (nNorm < 0.80f ? MUD_STATE : CLAY_STATE);
				} else if (waterDepth <= 7) {
					yield nNorm < 0.35f ? CLAY_STATE : (nNorm < 0.70f ? TUFF_STATE : ANDESITE_STATE);
				} else {
					yield floorY < 0 ? DEEPSLATE_STATE : (nNorm < 0.55f ? TUFF_STATE : ANDESITE_STATE);
				}
			}
			case DARK_FOREST -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.45f ? MUD_STATE : (nNorm < 0.78f ? COARSE_DIRT_STATE : GRAVEL_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.38f ? GRAVEL_STATE : (nNorm < 0.74f ? CLAY_STATE : MUD_STATE);
				} else if (waterDepth <= 12) {
					yield nNorm < 0.35f ? CLAY_STATE : (nNorm < 0.62f ? TUFF_STATE : deepRock);
				} else {
					yield floorY < 0 ? DEEPSLATE_STATE : (nNorm < 0.40f ? TUFF_STATE : STONE_STATE);
				}
			}
			case TAIGA -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.55f ? GRAVEL_STATE : (nNorm < 0.85f ? COARSE_DIRT_STATE : MUD_STATE);
				} else if (waterDepth <= 7) {
					yield nNorm < 0.42f ? GRAVEL_STATE : (nNorm < 0.75f ? CLAY_STATE : ANDESITE_STATE);
				} else if (waterDepth <= 13) {
					yield nNorm < 0.28f ? CLAY_STATE : (nNorm < 0.62f ? ANDESITE_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case FROZEN -> {
				boolean icyBiome = origBiome.is(Biomes.ICE_SPIKES) || origBiome.is(Biomes.FROZEN_PEAKS);
				if (waterDepth <= 2) {
					yield (icyBiome && accent > 0.68f) ? PACKED_ICE_STATE : (nNorm < 0.62f ? GRAVEL_STATE : ANDESITE_STATE);
				} else if (waterDepth <= 7) {
					yield (icyBiome && accent > 0.76f) ? PACKED_ICE_STATE : (nNorm < 0.45f ? GRAVEL_STATE : (nNorm < 0.76f ? CLAY_STATE : ANDESITE_STATE));
				} else if (waterDepth <= 13) {
					yield nNorm < 0.28f ? CLAY_STATE : (nNorm < 0.60f ? ANDESITE_STATE : (floorY < 0 ? DEEPSLATE_STATE : TUFF_STATE));
				} else {
					yield deepRock;
				}
			}
			case ALPINE -> {
				boolean calciteRich = origBiome.is(Biomes.STONY_PEAKS);
				if (waterDepth <= 2) {
					yield nNorm < 0.55f ? GRAVEL_STATE : (calciteRich && accent > 0.60f ? CALCITE_STATE : (nNorm < 0.82f ? ANDESITE_STATE : COBBLESTONE_STATE));
				} else if (waterDepth <= 7) {
					yield nNorm < 0.38f ? GRAVEL_STATE : (calciteRich && accent > 0.68f ? CALCITE_STATE : (nNorm < 0.68f ? CLAY_STATE : ANDESITE_STATE));
				} else if (waterDepth <= 14) {
					yield nNorm < 0.25f ? CLAY_STATE : (nNorm < 0.55f ? ANDESITE_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case MEADOW_CHERRY -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.50f ? SAND_STATE : (nNorm < 0.85f ? GRAVEL_STATE : CLAY_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.38f ? GRAVEL_STATE : (nNorm < 0.76f ? CLAY_STATE : (accent > 0.62f ? CALCITE_STATE : STONE_STATE));
				} else if (waterDepth <= 12) {
					yield nNorm < 0.35f ? CLAY_STATE : (accent > 0.72f ? CALCITE_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case MUSHROOM -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.50f ? MUD_STATE : (nNorm < 0.82f ? CLAY_STATE : GRAVEL_STATE);
				} else if (waterDepth <= 7) {
					yield nNorm < 0.45f ? CLAY_STATE : (nNorm < 0.78f ? MUD_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case TEMPERATE -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.58f ? SAND_STATE : (nNorm < 0.88f ? GRAVEL_STATE : DIRT_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.38f ? GRAVEL_STATE : (nNorm < 0.78f ? CLAY_STATE : STONE_STATE);
				} else if (waterDepth <= 12) {
					yield nNorm < 0.30f ? CLAY_STATE : deepRock;
				} else {
					yield deepRock;
				}
			}
		};
	}

	/**
	 * Zwraca rodzaj skały używany do podścielenia i uszczelnienia dna jeziora przed jaskiniami pod spodem.
	 */
	private static BlockState selectFloorSealRock(LakeBedTheme theme, int floorY) {
		if (floorY < 0) {
			return DEEPSLATE_STATE;
		}
		return switch (theme) {
			case BADLANDS -> floorY >= 48 ? TERRACOTTA_STATE : STONE_STATE;
			case DESERT -> floorY >= 48 ? SANDSTONE_STATE : STONE_STATE;
			default -> STONE_STATE;
		};
	}

	/**
	 * Szybki bezpośredni odczyt stanu bloku z tablicy sekcji chunka, z pominięciem pustych sekcji.
	 */
	private static BlockState getBlockFast(
			LevelChunkSection[] sections,
			int minSectionY,
			int lx,
			int y,
			int lz
	) {
		int sectionIdx = (y >> 4) - minSectionY;
		if (sectionIdx < 0 || sectionIdx >= sections.length) {
			return AIR_STATE;
		}
		LevelChunkSection section = sections[sectionIdx];
		if (section.hasOnlyAir()) {
			return AIR_STATE;
		}
		return section.getBlockState(lx, y & 15, lz);
	}

	/**
	 * Pobiera z cache'u lub oblicza jednorazowo (wzorzec single-flight) surową listę niecek jezior
	 * dla pojedynczej komórki siatki {@code (curGx, curGz)}.
	 */
	public static List<LakeBasinData> getOrComputeRawGrid(
			RegistryAccess registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long seed,
			int curGx,
			int curGz,
			BasinProfile profile
	) {
		LakeCacheKey key = new LakeCacheKey(seed, curGx, curGz, profile);
		CompletableFuture<List<LakeBasinData>> existing = RAW_GRID_CACHE.getIfPresent(key);
		if (existing != null) {
			try {
				return existing.join();
			} catch (Exception ignored) {
				return List.of();
			}
		}

		// Rejestracja pojedynczego obiektu CompletableFuture, aby współbieżne wątki nie dublowały skanowania tej samej siatki
		CompletableFuture<List<LakeBasinData>> created = new CompletableFuture<>();
		CompletableFuture<List<LakeBasinData>> racer = RAW_GRID_CACHE.asMap().putIfAbsent(key, created);
		if (racer != null) {
			try {
				return racer.join();
			} catch (Exception ignored) {
				return List.of();
			}
		}

		calculatingWaterworks.incrementAndGet();
		lastCalculationTime = System.currentTimeMillis();
		try {
			List<LakeBasinData> computed = computeGridLakes(heightAccessor, chunkGenerator, randomState, seed, curGx, curGz, profile);
			created.complete(computed);
			return computed;
		} catch (Throwable t) {
			RAW_GRID_CACHE.invalidate(key);
			created.completeExceptionally(t);
			Outflow.LOGGER.error("[Outflow] Failed computing lake basins for grid ({}, {}) [{}]", curGx, curGz, profile, t);
			return List.of();
		} finally {
			calculatingWaterworks.decrementAndGet();
		}
	}

	/**
	 * Zwraca rozwiązaną sieć jezior i rzek odpływowych dla komórki siatki {@code (gridX, gridZ)}.
	 * Łączy surowe wyniki z sąsiedztwa 3x3, usuwa nakładające się duplikaty między siatkami z zachowaniem
	 * odstępów biomowych, filtruje elementy przecinające granice siatki (z marginesem dla lodowców)
	 * oraz opcjonalnie wyznacza rzeki odpływowe.
	 */
	public static ResolvedGridWaterworks getResolvedGridWaterworks(
			RegistryAccess registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long seed,
			int gridX,
			int gridZ,
			int chunkX,
			int chunkZ,
			BasinProfile profile
	) {
		LakeCacheKey gridKey = new LakeCacheKey(seed, gridX, gridZ, profile);
		ResolvedGridWaterworks cached = RESOLVED_GRID_CACHE.getIfPresent(gridKey);
		if (cached != null) {
			return cached;
		}

		// Przesunięcie kolejności iteracji między chunkami sprawia, że równoległe wątki obliczają 9 surowych siatek jednocześnie
		int rotation = Math.floorMod(chunkX * 3 + chunkZ, 9);
		List<LakeBasinData> allLakes = null;
		for (int i = 0; i < 9; i++) {
			int slot = (i + rotation) % 9;
			int gx = gridX - 1 + (slot / 3);
			int gz = gridZ - 1 + (slot % 3);
			List<LakeBasinData> gridLakes = getOrComputeRawGrid(registryAccess, heightAccessor, chunkGenerator, randomState, seed, gx, gz, profile);
			if (!gridLakes.isEmpty()) {
				if (allLakes == null) {
					allLakes = new ArrayList<>(gridLakes.size() * 2);
				}
				allLakes.addAll(gridLakes);
			}
		}

		if (allLakes == null || allLakes.isEmpty()) {
			RESOLVED_GRID_CACHE.put(gridKey, EMPTY_WATERWORKS);
			return EMPTY_WATERWORKS;
		}

		// Deterministyczny priorytet: najpierw największe i najgłębsze naturalne niecki, potem kolejność współrzędnych
		allLakes.sort(AlpineTarnFeature::compareLakePriority);

		// Eliminacja duplikatów między sąsiednimi siatkami oraz wymuszenie naturalnego odstępu suchego lądu między jeziorami
		List<LakeBasinData> activeLakes = new ArrayList<>(allLakes.size());
		for (int i = 0, n = allLakes.size(); i < n; i++) {
			LakeBasinData candidate = allLakes.get(i);
			boolean overlapsExisting = false;
			for (int j = 0, m = activeLakes.size(); j < m; j++) {
				LakeBasinData existing = activeLakes.get(j);
				int spacingPad = effectiveSpacingPad(candidate, existing);
				if (candidate.overlapsOrTouches(existing, spacingPad)) {
					overlapsExisting = true;
					break;
				}
			}
			if (!overlapsExisting) {
				activeLakes.add(candidate);
			}
		}

		// Filtrowanie wyłącznie do jezior, których obwiednia blokowa przecina bieżącą siatkę
		// (poszerzoną o maksymalny zasięg lodowca dolinowego, by lodowce przekraczające granice makroregionów nie były ucinane)
		int gridMinX = gridX * profile.gridSize;
		int gridMaxX = gridMinX + profile.gridSize - 1;
		int gridMinZ = gridZ * profile.gridSize;
		int gridMaxZ = gridMinZ + profile.gridSize - 1;
		int glacierPad = profile == BasinProfile.LITHOSPHERE ? 320 : 256;

		List<LakeBasinData> relevantLakes = new ArrayList<>(activeLakes.size());
		List<OutflowRiverSystem.OutflowRiverData> relevantRivers = null;
		int totalWaterfalls = 0;

		for (int i = 0, n = activeLakes.size(); i < n; i++) {
			LakeBasinData lake = activeLakes.get(i);
			if (lake.maxBlockX >= gridMinX - glacierPad && lake.minBlockX <= gridMaxX + glacierPad
					&& lake.maxBlockZ >= gridMinZ - glacierPad && lake.minBlockZ <= gridMaxZ + glacierPad) {
				relevantLakes.add(lake);
			}
			if (areOutflowRiversEnabled()
					&& lake.startX + profile.gridSize >= gridMinX
					&& lake.startX - profile.gridSize <= gridMaxX
					&& lake.startZ + profile.gridSize >= gridMinZ && lake.startZ - profile.gridSize <= gridMaxZ) {
				OutflowRiverSystem.OutflowRiverData river = OutflowRiverSystem.getOrComputeRiver(
						registryAccess, heightAccessor, chunkGenerator, randomState, seed, lake, profile
				);
				if (river != null && river.intersectsBox(gridMinX, gridMaxX, gridMinZ, gridMaxZ)) {
					if (relevantRivers == null) {
						relevantRivers = new ArrayList<>(4);
					}
					relevantRivers.add(river);
					totalWaterfalls += river.waterfallCount;
				}
			}
		}

		LakeBasinData[] lakeArr = relevantLakes.isEmpty() ? EMPTY_LAKES : relevantLakes.toArray(new LakeBasinData[0]);
		OutflowRiverSystem.OutflowRiverData[] riverArr = (relevantRivers == null || relevantRivers.isEmpty())
				? OutflowRiverSystem.EMPTY_RIVERS
				: relevantRivers.toArray(new OutflowRiverSystem.OutflowRiverData[0]);
		LakeBasinData[] activeArr = activeLakes.isEmpty() ? EMPTY_LAKES : activeLakes.toArray(new LakeBasinData[0]);
		ResolvedGridWaterworks result = new ResolvedGridWaterworks(lakeArr, riverArr, activeArr);
		ResolvedGridWaterworks prev = RESOLVED_GRID_CACHE.asMap().putIfAbsent(gridKey, result);

		if (areOutflowRiversEnabled() && prev == null && !relevantLakes.isEmpty()
				&& LOGGED_RIVER_SUMMARIES.get() < 5 && LOGGED_RIVER_SUMMARIES.getAndIncrement() < 5) {
			int riverCount = relevantRivers == null ? 0 : relevantRivers.size();
			int maxRiverNodes = 0;
			if (relevantRivers != null) {
				for (int i = 0; i < relevantRivers.size(); i++) {
					maxRiverNodes = Math.max(maxRiverNodes, relevantRivers.get(i).nodeX.length);
				}
			}
			Outflow.LOGGER.info(
					"[Outflow] Grid ({}, {}) [{}]: resolved {} lakes, {} outflow rivers ({} waterfalls, longest ~{} nodes).",
					gridX, gridZ, profile, relevantLakes.size(), riverCount, totalWaterfalls, maxRiverNodes
			);
		}

		return prev != null ? prev : result;
	}

	/**
	 * Umieszcza w bieżącym chunku wszystkie przecinające go elementy wodno-lodowcowe z przypisanego
	 * {@link NanoRegion}: jeziora (z dopasowanym dnem, lodem, florą i biomem), ściany lodowcowe,
	 * wały piętrzenia lodu, lodowce dolinowe, pola lodowcowe SIA oraz rzeki odpływowe.
	 */
	@Override
	@SuppressWarnings("unchecked")
	public boolean place(WorldGenLevel level, ChunkGenerator chunkGenerator, RandomSource random, BlockPos origin) {
		RandomState randomState = ((ServerLevel) level.getLevel()).getChunkSource().randomState();
		RegistryAccess registryAccess = level.registryAccess();
		long seed = level.getSeed();
		BasinProfile profile = resolveProfile(registryAccess, seed);

		int chunkX = origin.getX() >> 4;
		int chunkZ = origin.getZ() >> 4;
		int chunkMinX = chunkX << 4;
		int chunkMinZ = chunkZ << 4;

		// Pobranie wstępnie zaplanowanych danych wodnych i lodowcowych z hierarchii regionów (NanoRegion)
		RegionPos.RegionContext regionCtx = RegionPos.RegionContext.of(
				registryAccess, level, chunkGenerator, randomState, seed
		);
		NanoRegion nano = OutflowRegions.getNanoForChunk(regionCtx, chunkX, chunkZ);
		LakeBasinData[] gridLakes = nano.lakes();
		BasinGlacierSystem.BasinGlacierPlan[] gridLakeGlaciers = nano.lakeGlaciers();
		BasinGlacierSystem.BasinGlacierPlan[] gridValleyGlaciers = nano.valleyGlaciers();
		SiaGlacierField siaGlacier = nano.siaGlacier();
		RegionalRiverSystem.RegionalRiver[] gridRegionalRivers = RegionProfile.ENABLE_RIVERS
				? nano.regionalRivers()
				: RegionalRiverSystem.EMPTY_RIVERS;
		OutflowRiverSystem.OutflowRiverData[] gridRivers = areOutflowRiversEnabled()
				? nano.outflowRivers()
				: OutflowRiverSystem.EMPTY_RIVERS;
		if (gridLakes.length == 0 && gridRivers.length == 0 && gridRegionalRivers.length == 0
				&& gridValleyGlaciers.length == 0 && siaGlacier == null) {
			return false;
		}

		// Szybkie odrzucenie chunków niedotykających żadnej niecki, lodowca ani rzeki PRZED odpytywaniem rejestrów i sekcji chunka
		int touchingCount = 0;
		LakeBasinData singleLake = null;
		LakeBasinData[] touchingLakes = null;
		BasinGlacierSystem.BasinGlacierPlan singleGlacier = null;
		BasinGlacierSystem.BasinGlacierPlan[] touchingGlaciers = null;
		for (int i = 0; i < gridLakes.length; i++) {
			LakeBasinData lake = gridLakes[i];
			BasinGlacierSystem.BasinGlacierPlan plan = i < gridLakeGlaciers.length ? gridLakeGlaciers[i] : null;
			if (lake.intersectsChunk(chunkMinX, chunkMinZ)
					|| (plan != null && plan.intersectsChunk(chunkMinX, chunkMinZ))) {
				if (touchingCount == 0) {
					singleLake = lake;
					singleGlacier = plan;
				} else {
					if (touchingLakes == null) {
						touchingLakes = new LakeBasinData[gridLakes.length];
						touchingLakes[0] = singleLake;
						touchingGlaciers = new BasinGlacierSystem.BasinGlacierPlan[gridLakes.length];
						touchingGlaciers[0] = singleGlacier;
					}
					touchingLakes[touchingCount] = lake;
					touchingGlaciers[touchingCount] = plan;
				}
				touchingCount++;
			}
		}

		int touchingRiverCount = 0;
		OutflowRiverSystem.OutflowRiverData singleRiver = null;
		OutflowRiverSystem.OutflowRiverData[] touchingRivers = null;
		for (int i = 0; i < gridRivers.length; i++) {
			OutflowRiverSystem.OutflowRiverData river = gridRivers[i];
			if (river.intersectsChunk(chunkMinX, chunkMinZ)) {
				if (touchingRiverCount == 0) {
					singleRiver = river;
				} else {
					if (touchingRivers == null) {
						touchingRivers = new OutflowRiverSystem.OutflowRiverData[gridRivers.length];
						touchingRivers[0] = singleRiver;
					}
					touchingRivers[touchingRiverCount] = river;
				}
				touchingRiverCount++;
			}
		}

		int touchingValleyGlacierCount = 0;
		BasinGlacierSystem.BasinGlacierPlan singleValleyGlacier = null;
		BasinGlacierSystem.BasinGlacierPlan[] touchingValleyGlaciers = null;
		for (int i = 0; i < gridValleyGlaciers.length; i++) {
			BasinGlacierSystem.BasinGlacierPlan vg = gridValleyGlaciers[i];
			if (vg.intersectsChunk(chunkMinX, chunkMinZ)) {
				if (touchingValleyGlacierCount == 0) {
					singleValleyGlacier = vg;
				} else {
					if (touchingValleyGlaciers == null) {
						touchingValleyGlaciers = new BasinGlacierSystem.BasinGlacierPlan[gridValleyGlaciers.length];
						touchingValleyGlaciers[0] = singleValleyGlacier;
					}
					touchingValleyGlaciers[touchingValleyGlacierCount] = vg;
				}
				touchingValleyGlacierCount++;
			}
		}

		List<RegionalRiverSystem.RegionalRiver> touchingRegionalRivers = null;
		for (int i = 0; i < gridRegionalRivers.length; i++) {
			RegionalRiverSystem.RegionalRiver rr = gridRegionalRivers[i];
			if (rr.intersectsChunk(chunkMinX, chunkMinZ)) {
				if (touchingRegionalRivers == null) {
					touchingRegionalRivers = new ArrayList<>(4);
				}
				touchingRegionalRivers.add(rr);
			}
		}

		if (touchingCount == 0 && touchingRiverCount == 0 && touchingRegionalRivers == null
				&& touchingValleyGlacierCount == 0 && siaGlacier == null) {
			return false;
		}

		ChunkAccess chunk = level.getChunk(chunkX, chunkZ);
		LevelChunkSection[] sections = chunk.getSections();
		int minY = level.getMinY();
		int minSectionY = chunk.getMinSectionY();

		// Jednorazowa inicjalizacja mapy wysokości, a następnie bezpośrednie szybkie odczyty
		chunk.getHeight(Heightmap.Types.WORLD_SURFACE, 0, 0);
		Heightmap wsHeightmap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE);

		BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
		BlockState tarnMarkerState = Outflow.TARN_MARKER.defaultBlockState();

		boolean placedAny = false;

		// Etap 1: umieszczanie niecek jezior (lub zastępujących je masywów lodowcowych GLACIAL_WALL) oraz wałów lodowych
		if (touchingCount > 0) {
			Registry<Biome> biomeRegistry = level.registryAccess().lookupOrThrow(Registries.BIOME);
			Holder.Reference<Biome> frozenOcean = biomeRegistry.getOrThrow(Biomes.FROZEN_OCEAN);
			Holder.Reference<Biome> ocean = biomeRegistry.getOrThrow(Biomes.OCEAN);
			Holder.Reference<Biome> lukewarmOcean = biomeRegistry.getOrThrow(Biomes.LUKEWARM_OCEAN);

			int cellShift = profile.cellShift;
			int cellMask = profile.cellMask;
			double invCellSize = profile.invCellSize;
			int maxEdgeDrop = profile.cellSize + 2;
			int floorGuardOffset = profile.cellSize + 4;

			Holder<Biome>[] quartBiomes = new Holder[16];
			LakeBedTheme[] quartBedThemes = new LakeBedTheme[16];
			long[] writtenBiomeQuarts = new long[sections.length];

			for (int lakeIdx = 0; lakeIdx < touchingCount; lakeIdx++) {
			LakeBasinData lake = touchingCount == 1 ? singleLake : touchingLakes[lakeIdx];
			BasinGlacierSystem.BasinGlacierPlan glacierPlan = touchingCount == 1 ? singleGlacier : touchingGlaciers[lakeIdx];

			// Bardzo zimne niecki w reżimie GLACIAL_WALL zastępują jezioro potężnym masywem lodowca, urwiskiem i laguną proglacjalną
			if (glacierPlan != null && glacierPlan.mode == CryoRegime.GLACIAL_WALL) {
				if (BasinGlacierSystem.placeGlacialWallInChunk(
						level, chunk, sections, wsHeightmap,
						minY, level.getMaxY(), minSectionY,
						chunkMinX, chunkMinZ, glacierPlan, mutablePos, random
				)) {
					placedAny = true;
				}
				continue;
			}
			int waterLevel = lake.waterLevel;
			int waterLevelQuartY = waterLevel >> 2;
			int lakeCellMinX = lake.cellMinX;
			int lakeCellMinZ = lake.cellMinZ;
			int lakeGridW = lake.gridW;
			int lakeGridH = lake.gridH;
			byte[] inBasin = lake.inBasin;
			short[] cornerHeights = lake.cornerHeights;

			Arrays.fill(quartBiomes, null);
			Arrays.fill(quartBedThemes, null);
			Arrays.fill(writtenBiomeQuarts, 0L);

			for (int lx = 0; lx < 16; lx++) {
				int wx = chunkMinX + lx;
				int gx = (wx >> cellShift) - lakeCellMinX;
				if (gx < 0 || gx + 1 >= lakeGridW) {
					continue;
				}
				double fx = (wx & cellMask) * invCellSize;
				int bx = lx >> 2;

				for (int lz = 0; lz < 16; lz++) {
					int wz = chunkMinZ + lz;
					int gz = (wz >> cellShift) - lakeCellMinZ;
					if (gz < 0 || gz + 1 >= lakeGridH) {
						continue;
					}

					int idx00 = gz * lakeGridW + gx;
					int idx01 = idx00 + lakeGridW;
					byte b00 = inBasin[idx00];
					byte b10 = inBasin[idx00 + 1];
					byte b01 = inBasin[idx01];
					byte b11 = inBasin[idx01 + 1];
					int basinCorners = b00 + b10 + b01 + b11;
					if (basinCorners == 0) {
						continue;
					}

					double fz = (wz & cellMask) * invCellSize;
					double h00 = cornerHeights[idx00];
					double h10 = cornerHeights[idx00 + 1];
					double h01 = cornerHeights[idx01];
					double h11 = cornerHeights[idx01 + 1];
					double h0 = h00 + (h10 - h00) * fx;
					double h1 = h01 + (h11 - h01) * fx;
					double interpH = h0 + (h1 - h0) * fz;

					// Dwuliniowa waga przynależności do niecki zapobiega przelewaniu się przez wąskie przekątne granie górskie
					double w0 = b00 + (b10 - b00) * fx;
					double w1 = b01 + (b11 - b01) * fx;
					double basinWeight = w0 + (w1 - w0) * fz;

					// Rozstrzygnięcie, czy kolumna leży wewnątrz konturu lustra wody, czy na jego bezpośrednim obrzeżu
					boolean inWaterContour = basinCorners == 4 || (basinWeight >= 0.35 && interpH <= waterLevel + 0.5);
					if (!inWaterContour && (basinWeight < 0.20 || interpH > waterLevel + 1.8)) {
						continue;
					}

					int topWS = wsHeightmap.getFirstAvailable(lx, lz);
					int groundY = topWS;
					int topWithPowderSnow = Integer.MIN_VALUE;
					BlockState origTop = GRASS_BLOCK_STATE;
					BlockState origSub1 = DIRT_STATE;
					BlockState origSub2 = STONE_STATE;
					boolean hadSnow = false;

					int bz = lz >> 2;
					int quartSlot = (bx << 2) | bz;
					Holder<Biome> origBiome = quartBiomes[quartSlot];
					LakeBedTheme bedTheme = quartBedThemes[quartSlot];
					if (origBiome == null) {
						origBiome = chunk.getNoiseBiome(bx, waterLevelQuartY, bz);
						bedTheme = classifyLakeBedTheme(origBiome, waterLevel);
						quartBiomes[quartSlot] = origBiome;
						quartBedThemes[quartSlot] = bedTheme;
					}
					boolean isBadlands = bedTheme == LakeBedTheme.BADLANDS;
					float baseTemp = origBiome.value().getBaseTemperature();
					// Uwzględnienie wysokościowego spadku temperatury w Minecrafcie powyżej Y=80 ORAZ klimatu zimowego otoczenia niecki
					float elevTemp = waterLevel > 80 ? baseTemp - (waterLevel - 80) * 0.00125f : baseTemp;
					float temp = Math.min(elevTemp, lake.ambientTempCap);

					// Odczyt faktycznej powierzchni gruntu i trzech wierzchnich warstw bloków w kolumnie
					while (groundY > minY) {
						int secIdx = (groundY >> 4) - minSectionY;
						if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
							groundY = (groundY & ~15) - 1;
							continue;
						}
						BlockState state = getBlockFast(sections, minSectionY, lx, groundY, lz);
						if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)) {
							hadSnow = true;
							if (state.is(Blocks.POWDER_SNOW) && topWithPowderSnow == Integer.MIN_VALUE) {
								topWithPowderSnow = groundY;
							}
						}
						if (isSolidTerrainBlock(state)) {
							if (topWithPowderSnow == Integer.MIN_VALUE) {
								topWithPowderSnow = groundY;
							}
							origTop = state;
							BlockState rawSub1 = getBlockFast(sections, minSectionY, lx, groundY - 1, lz);
							BlockState rawSub2 = getBlockFast(sections, minSectionY, lx, groundY - 2, lz);
							BlockState fallbackRock;
							if (groundY < 0) {
								fallbackRock = DEEPSLATE_STATE;
							} else if (isBadlands && groundY >= 48) {
								fallbackRock = TERRACOTTA_STATE;
							} else if ((origTop.is(Blocks.SAND) || origTop.is(Blocks.SANDSTONE)) && groundY >= 48) {
								fallbackRock = SANDSTONE_STATE;
							} else {
								fallbackRock = STONE_STATE;
							}
							origSub1 = isSolidTerrainBlock(rawSub1)
									? rawSub1
									: (origTop.is(Blocks.GRASS_BLOCK) || origTop.is(Blocks.SNOW_BLOCK) ? DIRT_STATE : fallbackRock);
							origSub2 = isSolidTerrainBlock(rawSub2) ? rawSub2 : fallbackRock;
							break;
						}
						groundY--;
					}

					if (inWaterContour) {
						// Nigdy nie wycinamy wzgórz, klifów ani naturalnych wysp wystających ponad lustro wody
						if (groundY >= waterLevel) {
							continue;
						}
						// Ochrona przed jaskiniami i wąwozami z etapu carverów wcinającymi się w linię brzegową (zapobiega wiszącym kurtynom wody)
						if (basinCorners < 4 && groundY < waterLevel - maxEdgeDrop) {
							continue;
						}

						// Usuwamy jedynie lekkie pokrycie nieterenowe (np. sypki śnieg / warstwy śniegu) ponad lustrem wody wewnątrz niecki
						if (topWS > waterLevel) {
							for (int y = topWS; y > waterLevel; y--) {
								int secIdx = (y >> 4) - minSectionY;
								if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
									y = (y & ~15);
									continue;
								}
								BlockState clearState = getBlockFast(sections, minSectionY, lx, y, lz);
								if (clearState.isAir() || clearState.is(BlockTags.LOGS) || clearState.is(BlockTags.LEAVES)) {
									continue;
								}
								if (clearState.is(Blocks.SNOW) || clearState.is(Blocks.POWDER_SNOW) || !clearState.isSolidRender()) {
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, AIR_STATE, 2);
								}
							}
						}

						// Podążamy za naturalnym dnem terenu i zabezpieczamy się przed jaskiniami/wąwozami przebijającymi dno
						int minSafeFloor = Math.max(minY + 4, (int) Math.floor(interpH) - floorGuardOffset);
						int floorY = Math.max(groundY + 1, minSafeFloor);

						// Delikatnie pogłębiamy wnętrze płytkich niecek łąkowych i śnieżnych (bez naruszania linii brzegowej)
						int naturalDepth = waterLevel - groundY;
						if (basinCorners == 4 && naturalDepth < 5 && groundY + 1 >= minSafeFloor && !isBadlands) {
							double interiorFactor = Math.min(1.0, Math.max(0.0, (waterLevel - interpH) / 3.0));
							int extraDepth = (int) Math.round((5 - naturalDepth) * interiorFactor * 0.6);
							if (extraDepth > 0) {
								floorY = Math.max(minY + 4, floorY - extraDepth);
							}
						}
						if (floorY > waterLevel) {
							floorY = waterLevel;
						}

						// Dobór biomu wodnego kolumny w zależności od motywu i lokalnej temperatury
						int waterDepth = waterLevel - floorY + 1;
						Holder<Biome> lakeBiome;
						if (bedTheme == LakeBedTheme.SWAMP) {
							lakeBiome = origBiome;
						} else if (temp < 0.2f) {
							lakeBiome = frozenOcean;
						} else if (temp >= 0.85f) {
							lakeBiome = lukewarmOcean;
						} else {
							lakeBiome = ocean;
						}

						// Wypełnienie słupa wody wraz z pełnym zamarzaniem (<= 0.0) lub organicznym pasem lodu przy brzegu (0.0..0.15)
						double edgeDepth = Math.max(0.0, waterLevel - interpH);

						for (int y = floorY; y <= waterLevel; y++) {
							BlockState fluidState;
							if (y == waterLevel && temp < 0.15f) {
								if (temp <= 0.0f) {
									// Jezioro poniżej zera (zagajnik, śnieżna tajga, śnieżne równiny, linia śniegu): zamrażamy całą
									// taflę, aby IceFloePhase mogła deterministycznie wyrzeźbić kry i przereble bez losowych plam FROZEN_OCEAN
									fluidState = ICE_STATE;
								} else {
									// Jezioro graniczne na linii śniegu (0.0 .. 0.15): organiczny szelf lodowy przechodzący od brzegu w otwartą wodę
									double coldExtent = 7.0 + (0.15 - temp) * 65.0;
									if (basinCorners < 4 || edgeDepth < 2.0) {
										fluidState = ICE_STATE;
									} else if (edgeDepth < coldExtent) {
										double warpX = wx + Math.sin(wz * 0.065) * 3.0;
										double warpZ = wz + Math.cos(wx * 0.065) * 3.0;
										double packNoise = 0.55 * Math.sin(warpX * 0.095 + warpZ * 0.045)
												+ 0.45 * Math.cos(warpZ * 0.115 - warpX * 0.055)
												+ 0.35 * Math.sin(warpX * 0.21 + warpZ * 0.18);
										double tNorm = (edgeDepth - 2.0) / Math.max(1.0, coldExtent - 2.0);
										double threshold = -1.05 + tNorm * 2.35;
										fluidState = packNoise > threshold ? ICE_STATE : WATER_STATE;
									} else {
										fluidState = WATER_STATE;
									}
								}
							} else {
								fluidState = WATER_STATE;
							}
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, fluidState, 2);
						}

						// Nadpisanie biomu jeziornego od dna aż po górną granicę świata,
						// aby kolor nieba, pogoda, mgła oraz zapytania o biom nad lustrem wody pasowały do jeziora
						setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lakeBiome);

						// Naturalna powierzchnia dna dopasowana do biomu
						BlockState bedState = origTop;
						boolean convertedBed = isConvertibleLakeBedSurface(bedState);
						if (convertedBed) {
							bedState = selectLakeBedState(bedTheme, origBiome, wx, wz, floorY, waterDepth);
						}

						if (convertedBed || !isBadlands || !getBlockFast(sections, minSectionY, lx, floorY - 1, lz).isSolidRender()) {
							mutablePos.set(wx, floorY - 1, wz);
							chunk.setBlockState(mutablePos, bedState, 2);
						}

						// Roślinność wodna (lilie i trawa morska) dopasowana do motywu i temperatury biomu
						if (temp >= 0.2f) {
							float lilyChance = switch (bedTheme) {
								case SWAMP -> 0.14f;
								case JUNGLE -> 0.08f;
								case TEMPERATE, MEADOW_CHERRY -> 0.04f;
								case SAVANNA, DARK_FOREST -> 0.03f;
								default -> 0.0f;
							};
							float seagrassChance = switch (bedTheme) {
								case SWAMP, JUNGLE -> 0.35f;
								case TEMPERATE, MEADOW_CHERRY -> 0.22f;
								case SAVANNA, TAIGA, DARK_FOREST -> 0.14f;
								case DESERT, MUSHROOM -> 0.08f;
								case ALPINE, PALE_GARDEN -> 0.05f;
								case BADLANDS -> 0.03f;
								case FROZEN -> 0.0f;
							};
							int maxLilyDepth = bedTheme == LakeBedTheme.SWAMP ? 3 : 2;
							if (lilyChance > 0.0f && temp >= 0.4f && waterDepth <= maxLilyDepth && random.nextFloat() < lilyChance) {
								mutablePos.set(wx, waterLevel + 1, wz);
								chunk.setBlockState(mutablePos, LILY_PAD_STATE, 2);
							} else if (seagrassChance > 0.0f && waterDepth >= 2 && waterDepth <= 6 && random.nextFloat() < seagrassChance) {
								mutablePos.set(wx, floorY, wz);
								chunk.setBlockState(mutablePos, SEAGRASS_STATE, 2);
							}
						}

						// Cienka wodoszczelna podbudowa dna (maks. 3 bloki pod dnem), aby woda nie uciekała do jaskiń bezpośrednio pod spodem
						BlockState floorRock = selectFloorSealRock(bedTheme, floorY);
						int solidCount = 0;
						for (int d = 2; d <= 4; d++) {
							int subY = floorY - d;
							if (subY <= minY) {
								break;
							}
							BlockState subState = getBlockFast(sections, minSectionY, lx, subY, lz);
							boolean needsFill = !subState.isSolidRender()
									|| !subState.getFluidState().isEmpty()
									|| subState.is(Blocks.POWDER_SNOW)
									|| subState.is(BlockTags.LOGS)
									|| subState.is(BlockTags.LEAVES);
							if (needsFill) {
								mutablePos.set(wx, subY, wz);
								chunk.setBlockState(mutablePos, floorRock, 2);
								solidCount = 0;
							} else {
								solidCount++;
								if (solidCount >= 2) {
									break;
								}
							}
						}

						// Używamy level.setBlock dla TARN_MARKER, aby ServerLevel poprawnie zarejestrował punkt POI jeziora
						if (wx == lake.startX && wz == lake.startZ) {
							level.setBlock(new BlockPos(wx, floorY - 2, wz), tarnMarkerState, 2);
						}

						placedAny = true;
					} else {
						// Bezpośrednia krawędź obrzeża tuż poza konturem wody: zazwyczaj naturalny suchy ląd >= waterLevel.
						// Łatamy WYŁĄCZNIE drobne 1–2 blokowe obniżenia interpolacji linii brzegowej — nigdy nie budujemy mostu nad jaskinią/klifem!
						if (topWithPowderSnow >= waterLevel || groundY >= waterLevel || groundY < waterLevel - 2) {
							continue;
						}
						mutablePos.set(wx, waterLevel, wz);
						chunk.setBlockState(mutablePos, origTop, 2);
						if (waterLevel - 1 > minY && !getBlockFast(sections, minSectionY, lx, waterLevel - 1, lz).isSolidRender()) {
							mutablePos.set(wx, waterLevel - 1, wz);
							chunk.setBlockState(mutablePos, origSub1, 2);
						}
						if (waterLevel - 2 > minY && !getBlockFast(sections, minSectionY, lx, waterLevel - 2, lz).isSolidRender()) {
							mutablePos.set(wx, waterLevel - 2, wz);
							chunk.setBlockState(mutablePos, origSub2, 2);
						}
						if (hadSnow && waterLevel + 1 < level.getMaxY()) {
							mutablePos.set(wx, waterLevel + 1, wz);
							chunk.setBlockState(mutablePos, Blocks.SNOW.defaultBlockState(), 2);
						}
						placedAny = true;
					}
				}
			}

			// Niecki równin mroźnych ICE_SHOVE_PLAINS zachowują zamarznięte jezioro i spiętrzają wzdłuż brzegów pionowe wały lodowe
			if (glacierPlan != null && glacierPlan.mode == CryoRegime.ICE_SHOVE_PLAINS) {
				if (BasinGlacierSystem.placeIceShoveWallInChunk(
						level, chunk, sections, wsHeightmap,
						minY, level.getMaxY(), minSectionY,
						chunkX, chunkZ, chunkMinX, chunkMinZ, glacierPlan, mutablePos
				)) {
					placedAny = true;
				}
			}
		}
		}

		// Etap 2: umieszczanie niezależnych lodowców dolinowych przecinających ten chunk
		if (touchingValleyGlacierCount > 0) {
			for (int vgIdx = 0; vgIdx < touchingValleyGlacierCount; vgIdx++) {
				BasinGlacierSystem.BasinGlacierPlan vgPlan = touchingValleyGlacierCount == 1
						? singleValleyGlacier
						: touchingValleyGlaciers[vgIdx];
				if (BasinGlacierSystem.placeGlacialWallInChunk(
						level, chunk, sections, wsHeightmap,
						minY, level.getMaxY(), minSectionY,
						chunkMinX, chunkMinZ, vgPlan, mutablePos, random
				)) {
					placedAny = true;
				}
			}
		}

		// Etap 3: umieszczanie pola lodowcowego (model płytkiego lodu SIA), jeśli obejmuje ten chunk
		if (siaGlacier != null && !siaGlacier.isEmpty()) {
			if (siaGlacier.placeInChunk(
					level, chunk, sections, wsHeightmap,
					minY, level.getMaxY(), minSectionY,
					chunkX, chunkZ, mutablePos
			)) {
				placedAny = true;
			}
		}

		// Etap 4: umieszczanie rzek odpływowych, wodospadów i kotłów eworsyjnych
		if (touchingRiverCount > 0) {
			OutflowRiverSystem.OutflowRiverData[] riverBatch = touchingRiverCount == 1
					? new OutflowRiverSystem.OutflowRiverData[]{singleRiver}
					: touchingRivers;
			LakeBasinData[] lakeBatch = touchingCount == 0
					? EMPTY_LAKES
					: (touchingCount == 1 ? new LakeBasinData[]{singleLake} : touchingLakes);
			if (OutflowRiverSystem.placeRiversInChunk(
					level, chunk, sections, wsHeightmap,
					minY, minSectionY, chunkMinX, chunkMinZ,
					riverBatch, touchingRiverCount,
					lakeBatch, touchingCount,
					siaGlacier,
					mutablePos, random
			)) {
				placedAny = true;
			}
		}

		// Etap 5: umieszczanie regionalnych i przybrzeżnych rzek meandrujących (Y=63/64 -> ocean Y=62)
		// Wykonywane PO lodowcach SIA i jeziorach, aby rzeki płynnie ustępowały lodowcom i wyższym jeziorom.
		if (touchingRegionalRivers != null) {
			List<LakeBasinData> chunkLakeList = null;
			if (touchingCount == 1) {
				chunkLakeList = List.of(singleLake);
			} else if (touchingCount > 1) {
				chunkLakeList = new ArrayList<>(touchingCount);
				for (int i = 0; i < touchingCount; i++) {
					chunkLakeList.add(touchingLakes[i]);
				}
			}
			if (RegionalRiverSystem.placeRiversInChunk(
					level, chunk, sections, wsHeightmap,
					minY, level.getMaxY(), minSectionY,
					chunkX, chunkZ, chunkGenerator.getSeaLevel(),
					touchingRegionalRivers, chunkLakeList, siaGlacier,
					FastHeightSampler.forCurrentThread(chunkGenerator, level, randomState),
					mutablePos, random
			)) {
				placedAny = true;
			}
		}

		return placedAny;
	}

	/**
	 * Skanuje topografię pojedynczej komórki siatki {@code (curGx, curGz)}, wyszukuje lokalne minima
	 * terenu, zalewa je metodą 4-spójnego Watershed Priority-Flood, filtruje według reguł ekologii biomu
	 * i weryfikacji pełnego obrzeża 3D, a następnie wybiera końcowy zestaw jezior mieszczący się
	 * w budżecie regionalnym i wymaganych odstępach.
	 */
	private static List<LakeBasinData> computeGridLakes(
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long worldSeed,
			int curGx,
			int curGz,
			BasinProfile profile
	) {
		long startNanos = System.nanoTime();
		currentWaterworksStatus = profile == BasinProfile.LITHOSPHERE
				? "Scanning Lithosphere alpine valleys..."
				: "Scanning regional topography...";
		List<LakeBasinData> rawBasins = new ArrayList<>();
		long regionSeed = worldSeed ^ (long) curGx * 341873128712L ^ (long) curGz * 132897987541L;
		RandomSource rand = RandomSource.create(regionSeed);

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(chunkGenerator, heightAccessor, randomState);
		BiomeResolver biomeResolver = chunkGenerator.getBiomeSource().createCachingResolver(randomState);
		int seaLevel = heightSampler.getSeaLevel();
		LongIntMap heightCache = new LongIntMap(
				profile == BasinProfile.LITHOSPHERE ? 16384 : 8192,
				profile.cellShift,
				worldSeed,
				seaLevel
		);
		int maxLakeY = heightAccessor.getMaxY() - 8;

		// Etap 1: zgrubne próbkowanie wysokości siatki (66x66) i wyznaczenie lokalnych minimów jako kandydatów
		int cellShift = profile.cellShift;
		int stepCells = profile.scanStepCells;
		int gridCells = profile.gridSize >> cellShift; // 128 komórek w obu profilach
		int samples = gridCells / stepCells; // 64
		int padded = samples + 2; // 66
		int gridCellOriginX = (curGx * profile.gridSize) >> cellShift;
		int gridCellOriginZ = (curGz * profile.gridSize) >> cellShift;
		int[][] heightGrid = new int[padded][padded];

		if (chunkGenerator instanceof NoiseBasedChunkGenerator) {
			// Równoległe próbkowanie 66x66 wierszy z bezkosztowym odczytem kafelków SiaTerrainTileCache (100% bit-exact)
			final int tileShift = SiaTerrainTileCache.TILE_CELLS_SHIFT + SiaTerrainTileCache.CELL_SHIFT;
			SiaTerrainTileCache.runParallelRows(padded, i -> {
				FastHeightSampler rowSampler = FastHeightSampler.forCurrentThread(chunkGenerator, heightAccessor, randomState);
				int cx = gridCellOriginX + (i - 1) * stepCells;
				int wx = cx << cellShift;
				int tx = wx >> tileShift;
				int lx = (wx >> SiaTerrainTileCache.CELL_SHIFT) & SiaTerrainTileCache.TILE_CELL_MASK;
				boolean alignedX = (wx & 7) == 0;
				int[] col = heightGrid[i];
				int cachedTz = Integer.MIN_VALUE;
				short[] cachedHeights = null;
				for (int j = 0; j < padded; j++) {
					int cz = gridCellOriginZ + (j - 1) * stepCells;
					int wz = cz << cellShift;
					if (alignedX && (wz & 7) == 0) {
						int tz = wz >> tileShift;
						if (tz != cachedTz) {
							cachedHeights = SiaTerrainTileCache.tryGetCachedTileHeights(worldSeed, seaLevel, tx, tz);
							cachedTz = tz;
						}
						if (cachedHeights != null) {
							int lz = (wz >> SiaTerrainTileCache.CELL_SHIFT) & SiaTerrainTileCache.TILE_CELL_MASK;
							col[j] = cachedHeights[(lz << SiaTerrainTileCache.TILE_CELLS_SHIFT) | lx];
							continue;
						}
					}
					col[j] = rowSampler.sampleHeight(wx, wz);
				}
			});
			for (int i = 0; i < padded; i++) {
				int cx = gridCellOriginX + (i - 1) * stepCells;
				int[] col = heightGrid[i];
				for (int j = 0; j < padded; j++) {
					int cz = gridCellOriginZ + (j - 1) * stepCells;
					heightCache.putKnownHeight(cx, cz, col[j]);
				}
			}
		} else {
			for (int i = 0; i < padded; i++) {
				int cx = gridCellOriginX + (i - 1) * stepCells;
				for (int j = 0; j < padded; j++) {
					int cz = gridCellOriginZ + (j - 1) * stepCells;
					heightGrid[i][j] = heightCache.getCellHeight(cx, cz, heightSampler);
				}
			}
		}

		List<int[]> candidates = new ArrayList<>();
		for (int i = 1; i <= samples; i++) {
			for (int j = 1; j <= samples; j++) {
				int h = heightGrid[i][j];
				if (h > 63 && h <= maxLakeY
						&& h <= heightGrid[i - 1][j]
						&& h <= heightGrid[i + 1][j]
						&& h <= heightGrid[i][j - 1]
						&& h <= heightGrid[i][j + 1]) {
					int cx = gridCellOriginX + (i - 1) * stepCells;
					int cz = gridCellOriginZ + (j - 1) * stepCells;
					candidates.add(new int[]{cx, cz, h});
				}
			}
		}

		// Uzupełnienie puli kandydatów losowymi punktami, jeśli na zgrubnej siatce znaleziono mało minimów
		if (candidates.size() < 24) {
			for (int i = 0; i < 24; i++) {
				int cx = gridCellOriginX + rand.nextInt(gridCells);
				int cz = gridCellOriginZ + rand.nextInt(gridCells);
				int rh = heightCache.getCellHeight(cx, cz, heightSampler);
				if (rh > 63 && rh <= maxLakeY) {
					candidates.add(new int[]{cx, cz, rh});
				}
			}
		}
		// Dodatkowe próbkowanie wysokogórskich cyrków i progów polodowcowych (>= Y=98), aby jeziora pięły się aż do granicy lodowców
		for (int i = 0; i < 16; i++) {
			int cx = gridCellOriginX + rand.nextInt(gridCells);
			int cz = gridCellOriginZ + rand.nextInt(gridCells);
			int rh = heightCache.getCellHeight(cx, cz, heightSampler);
			if (rh >= 98 && rh <= maxLakeY) {
				candidates.add(new int[]{cx, cz, rh});
			}
		}

		if (candidates.isEmpty()) {
			return List.of();
		}

		// Deterministyczne przetasowanie kandydatów, aby niecki ze wszystkich ćwiartek regionu były badane równomiernie
		for (int i = candidates.size() - 1; i > 0; i--) {
			int j = rand.nextInt(i + 1);
			int[] tmp = candidates.get(i);
			candidates.set(i, candidates.get(j));
			candidates.set(j, tmp);
		}

		long[] visitedMinima = new long[candidates.size()];
		int visitedCount = 0;
		FloodWorkspace ws = new FloodWorkspace(profile);
		int floodRadius = profile.floodRadiusCells;
		int floodSide = profile.floodSide;
		int centerLocalIdx = floodRadius * floodSide + floodRadius;

		// Etap 2: dla każdego kandydata zejście do dna doliny, Priority-Flood i walidacja pełnej niecki
		for (int[] cand : candidates) {
			int curCx = cand[0];
			int curCz = cand[1];
			int curY = cand[2];

			// Zejście najstromszej ścieżki (steepest descent) po siatce komórek do najniższego punktu dna doliny
			for (int iter = 0; iter < profile.maxDescentSteps; iter++) {
				int bestCx = curCx;
				int bestCz = curCz;
				int bestY = curY;
				for (int[] dir : DESCENT_DIRS) {
					int ncx = curCx + dir[0];
					int ncz = curCz + dir[1];
					int ny = heightCache.getCellHeight(ncx, ncz, heightSampler);
					if (ny < bestY) {
						bestY = ny;
						bestCx = ncx;
						bestCz = ncz;
					}
				}
				if (bestY == curY) {
					break;
				}
				curCx = bestCx;
				curCz = bestCz;
				curY = bestY;
			}

			if (curY <= 63 || curY > maxLakeY) {
				continue;
			}

			// Pominięcie powtórzonych minimów, do których zbiegło wiele zgrubnych próbek
			long minKey = ((long) curCx & 0xFFFFFFFFL) | (((long) curCz & 0xFFFFFFFFL) << 32);
			boolean alreadyVisited = false;
			for (int v = 0; v < visitedCount; v++) {
				if (visitedMinima[v] == minKey) {
					alreadyVisited = true;
					break;
				}
			}
			if (alreadyVisited) {
				continue;
			}
			visitedMinima[visitedCount++] = minKey;

			// Szybkie pominięcie, jeśli znalezione minimum leży już wewnątrz zaakceptowanej wcześniej niecki
			boolean insideExisting = false;
			for (int i = 0, n = rawBasins.size(); i < n; i++) {
				LakeBasinData ex = rawBasins.get(i);
				int gx = curCx - ex.cellMinX;
				int gz = curCz - ex.cellMinZ;
				if (gx >= 0 && gx < ex.gridW && gz >= 0 && gz < ex.gridH && ex.inBasin[gz * ex.gridW + gx] != 0) {
					insideExisting = true;
					break;
				}
			}
			if (insideExisting) {
				continue;
			}

			// Właściwy 4-spójny Watershed Priority-Flood:
			// Woda podnosi się ponad drobne wewnętrzne progi dna i płynnie łączy podniecki, aż do momentu
			// ucieczki na poziom morza (<= 63) lub granicę okna przeszukiwania. Każda komórka zdjęta z kopca,
			// zanim maxH osiągnie wysokość siodła przelewowego spillY (poppedLevel < spillY), jest w 100% szczelnie zamknięta.
			currentWaterworksStatus = "Flood-filling natural basins...";
			ws.reset();
			int baseCx = curCx - floodRadius;
			int baseCz = curCz - floodRadius;
			int stamp = ws.stamp;

			ws.visitedStamp[centerLocalIdx] = stamp;
			ws.localHeights[centerLocalIdx] = (short) curY;
			ws.heapPush(curY, centerLocalIdx);

			int maxH = curY;
			int spillY = -1;
			int poppedCount = 0;

			while (ws.heapSize > 0) {
				long entry = ws.heapPop();
				int h = (int) (entry >>> 20) - HEAP_HEIGHT_BIAS;
				int localIdx = (int) (entry & 0xFFFFFL);

				if (h > maxH) {
					maxH = h;
				}

				// Faktyczna ucieczka wody: osiągnięto poziom morza, krawędź okna lub limit eksploracji
				if (h <= 63) {
					spillY = maxH;
					break;
				}

				int lx = localIdx % floodSide;
				int lz = localIdx / floodSide;
				if (lx == 0 || lx == floodSide - 1 || lz == 0 || lz == floodSide - 1 || poppedCount >= profile.maxExploreCells) {
					spillY = maxH;
					break;
				}

				// Szybkie przerwanie na rozległych płaskich równinach o zerowej głębokości misy
				if (poppedCount >= profile.flatAbortCells && maxH <= curY) {
					spillY = maxH;
					break;
				}

				ws.poppedIdx[poppedCount] = localIdx;
				ws.poppedLevel[poppedCount] = (short) maxH;
				poppedCount++;

				for (int d = 0; d < 4; d++) {
					int nx = lx + NEIGHBOR_DX[d];
					int nz = lz + NEIGHBOR_DZ[d];
					int nIdx = nz * floodSide + nx;
					if (ws.visitedStamp[nIdx] != stamp) {
						ws.visitedStamp[nIdx] = stamp;
						int nh = heightCache.getCellHeight(baseCx + nx, baseCz + nz, heightSampler);
						ws.localHeights[nIdx] = (short) nh;
						ws.heapPush(nh, nIdx);
					}
				}
			}

			if (spillY <= 64 || poppedCount < profile.minBasinCells) {
				continue;
			}

			// Wyznaczenie najniższego punktu dna wewnątrz zamkniętej niecki (poprawnie obsługuje doliny z wieloma zagłębieniami)
			int trueMinY = curY;
			int deepestCx = curCx;
			int deepestCz = curCz;
			for (int k = 0; k < poppedCount; k++) {
				if (ws.poppedLevel[k] >= spillY) {
					break;
				}
				int localIdx = ws.poppedIdx[k];
				int cellH = ws.localHeights[localIdx];
				if (cellH < trueMinY) {
					trueMinY = cellH;
					deepestCx = baseCx + (localIdx % floodSide);
					deepestCz = baseCz + (localIdx / floodSide);
				}
			}

			int rimHeight = spillY - trueMinY;
			if (rimHeight < profile.minRimHeight) {
				continue;
			}

			// Klasyfikacja centralnego biomu w celu nałożenia biomowych reguł ekologii (rozmiar, głębokość, odstępy, rzadkość, budżet)
			int quartShift = cellShift - 2; // 0 dla komórek 4x4, 1 dla komórek 8x8
			int centerQuartX = deepestCx << quartShift;
			int centerQuartZ = deepestCz << quartShift;
			Holder<Biome> centerBiome = biomeResolver.getNoiseBiome(
					centerQuartX,
					Math.max(64, spillY - 1) >> 2,
					centerQuartZ
			);
			BiomeLakeArchetype archetype = classifyBiomeArchetype(centerBiome, Math.max(64, spillY - 1));
			int biomeMinRimHeight = archetype.minRimHeight(profile);
			if (rimHeight < biomeMinRimHeight) {
				continue;
			}

			// Napełnienie aż do naturalnej krawędzi misy: spillY jest w konwencji (surfaceY + 1),
			// więc waterLevel = spillY - 1 licuje się z litym blokiem siodła (100% szczelności i naturalne przelewanie).
			// Jeziora alpejskie / wysokogórskie (przy granicy lodowca) napełniają się pełniej, aby przelewać się na powierzchnię.
			boolean alpineFullRim = (archetype == BiomeLakeArchetype.ALPINE || spillY >= 102);
			int freeboardLimit = alpineFullRim ? Math.max(profile.singleBlockFreeboardMaxRim, 32) : profile.singleBlockFreeboardMaxRim;
			int freeboard = rimHeight <= freeboardLimit ? 1 : 2;
			int waterLevel = Math.min(trueMinY + profile.maxLakeDepth, spillY - freeboard);
			if (waterLevel <= 63 || waterLevel <= trueMinY) {
				continue;
			}

			// Jeśli pełna zamknięta niecka przekracza maksymalny rozmiar dla biomu, obniżamy lustro wody do najwyższego szczelnego podpoziomu
			int effectiveMaxCells = Math.min(profile.maxBasinCells, archetype.maxCells(profile));
			if (poppedCount > effectiveMaxCells && ws.poppedLevel[effectiveMaxCells] <= waterLevel) {
				waterLevel = ws.poppedLevel[effectiveMaxCells] - 1;
				if (waterLevel <= 63 || waterLevel <= trueMinY) {
					continue;
				}
			}
			if (waterLevel - trueMinY < Math.max(1, biomeMinRimHeight - 1)) {
				continue;
			}

			// Zebranie dokładnych spójnych komórek niecki (wszystkie zdjęte komórki spełniające poppedLevel <= waterLevel)
			int basinCount = 0;
			int minLx = floodSide;
			int maxLx = -1;
			int minLz = floodSide;
			int maxLz = -1;
			int minBasinY = trueMinY;
			for (int k = 0; k < poppedCount; k++) {
				if (ws.poppedLevel[k] > waterLevel) {
					break; // poppedLevel jest monotonicznie niemalejące
				}
				int localIdx = ws.poppedIdx[k];
				int lx = localIdx % floodSide;
				int lz = localIdx / floodSide;
				if (lx < minLx) minLx = lx;
				if (lx > maxLx) maxLx = lx;
				if (lz < minLz) minLz = lz;
				if (lz > maxLz) maxLz = lz;
				int cellH = ws.localHeights[localIdx];
				if (cellH < minBasinY) {
					minBasinY = cellH;
				}
				basinCount++;
			}

			int spanX = maxLx - minLx + 1;
			int spanZ = maxLz - minLz + 1;
			int biomeMinCells = archetype.minCells(profile);
			int biomeMinSpan = archetype.minSpanCells(profile);
			if (basinCount < biomeMinCells || spanX < biomeMinSpan || spanZ < biomeMinSpan) {
				continue;
			}

			// Deterministyczny rzut na rzadkość niecki (haszowany po współrzędnych -> 100% spójności na granicach siatek).
			// Rozległe niecki kanionowe w suchych biomach mają podniesioną szansę zachowania, podczas gdy małe kałuże pozostają rzadkie.
			float keepChance = archetype.keepChance(profile);
			if (archetype == BiomeLakeArchetype.ARID
					&& basinCount >= (profile == BasinProfile.LITHOSPHERE ? 400 : 250)) {
				keepChance = 0.65f;
			}
			if (deterministicBasinRoll(worldSeed, deepestCx, deepestCz) > keepChance) {
				continue;
			}

			// Odrzucenie nisko położonych niecek kolidujących z rzekami poziomu morza, oceanami lub plażami.
			// Wysokie doliny alpejskie (waterLevel > 74, zwłaszcza w Lithosphere) często niosą suchy biom river/frozen_river
			// wzdłuż osi doliny (weirdness ~ 0) bez faktycznej wody — takie doliny dopuszczamy do wypełnienia.
			if (waterLevel <= 74 || minBasinY <= 68) {
				currentWaterworksStatus = "Validating basin biomes...";
				if (isDisallowedWaterBiome(centerBiome)) {
					continue;
				}
				int biomeQuartY = waterLevel >> 2;
				boolean disallowedBiome = false;
				int biomeStride = Math.max(1, basinCount / 20);
				for (int k = 0; k < basinCount; k += biomeStride) {
					int localIdx = ws.poppedIdx[k];
					int cx = baseCx + (localIdx % floodSide);
					int cz = baseCz + (localIdx / floodSide);
					if (isDisallowedWaterBiome(biomeResolver, cx << quartShift, biomeQuartY, cz << quartShift)) {
						disallowedBiome = true;
						break;
					}
				}
				if (disallowedBiome) {
					continue;
				}
			}

			// Spakowanie zwartej maski niecki z 1-komórkowym marginesem oraz dokładnych wysokości narożników dla interpolacji dwuliniowej
			int padMinLx = minLx - 1;
			int padMinLz = minLz - 1;
			int gridW = spanX + 2;
			int gridH = spanZ + 2;
			byte[] inBasin = new byte[gridW * gridH];
			short[] cornerHeights = new short[gridW * gridH];

			for (int k = 0; k < basinCount; k++) {
				int localIdx = ws.poppedIdx[k];
				int gx = (localIdx % floodSide) - padMinLx;
				int gz = (localIdx / floodSide) - padMinLz;
				inBasin[gz * gridW + gx] = 1;
			}

			int cellMinX = baseCx + padMinLx;
			int cellMinZ = baseCz + padMinLz;
			for (int gz = 0; gz < gridH; gz++) {
				int localZ = padMinLz + gz;
				int row = gz * gridW;
				for (int gx = 0; gx < gridW; gx++) {
					int localX = padMinLx + gx;
					int localIdx = localZ * floodSide + localX;
					short ch;
					if (ws.visitedStamp[localIdx] == stamp) {
						ch = ws.localHeights[localIdx];
					} else {
						ch = (short) heightCache.getCellHeight(cellMinX + gx, cellMinZ + gz, heightSampler);
					}
					cornerHeights[row + gx] = ch;
				}
			}

			// Walidacja litego obrzeża 3D: odrzuca zapadliska jaskiniowe i nawisy, pod którymi ściana obrzeża ma
			// otwartą pustkę jaskini szumowej na głębokości naporu wody przy tej komórce.
			if (!hasSolid3DRim(cellMinX, cellMinZ, gridW, gridH, inBasin, cornerHeights, waterLevel, cellShift, basinCount, profile.largeBasinMaxHollowRimCells, heightSampler)) {
				continue;
			}

			// Wyznaczenie dokładnego topologicznego punktu przelewowego (spillover point) na obrzeżu niecki.
			// Łączymy bezpośrednią kolejność przebicia z algorytmu Priority-Flood (komórki zdjęte tuż ponad waterLevel)
			// ze skanem profilu doliny na zewnątrz (dystans 1, 2 i 4 komórki + wachlarz boczny), aby trafić
			// w PRAWDZIWE najniższe siodło przelewowe opadające w dolinę.
			boolean hasSpillPoint = false;
			int spillX = 0;
			int spillZ = 0;
			int spillOutDx = 0;
			int spillOutDz = 0;
			if (RegionProfile.ENABLE_RIVERS) {
				int breachLimit = Math.min(poppedCount, basinCount + 24);
				int bestRimScore = Integer.MAX_VALUE;
				boolean foundFallback = false;
				int bestFallbackScore = Integer.MAX_VALUE;
				int fbSpillX = 0;
				int fbSpillZ = 0;
				int fbOutDx = 0;
				int fbOutDz = 0;
				for (int gz = 0; gz < gridH; gz++) {
					int row = gz * gridW;
					for (int gx = 0; gx < gridW; gx++) {
						int idx = row + gx;
						if (inBasin[idx] != 0) {
							continue;
						}
						int rimH = cornerHeights[idx];
						int rimOver = (rimH - 1) - waterLevel;
						if (rimOver > 5) {
							continue;
						}
						int outDx = 0;
						int outDz = 0;
						if (gx > 0 && inBasin[idx - 1] != 0) {
							outDx += 1;
						}
						if (gx + 1 < gridW && inBasin[idx + 1] != 0) {
							outDx -= 1;
						}
						if (gz > 0 && inBasin[idx - gridW] != 0) {
							outDz += 1;
						}
						if (gz + 1 < gridH && inBasin[idx + gridW] != 0) {
							outDz -= 1;
						}
						if (outDx == 0 && outDz == 0) {
							continue;
						}
						int stepX = Integer.signum(outDx);
						int stepZ = Integer.signum(outDz);
						int rCx = cellMinX + gx;
						int rCz = cellMinZ + gz;
						int h1 = heightCache.getCellHeight(rCx + stepX, rCz + stepZ, heightSampler);
						int h2 = heightCache.getCellHeight(rCx + stepX * 2, rCz + stepZ * 2, heightSampler);
						int h4 = heightCache.getCellHeight(rCx + stepX * 4, rCz + stepZ * 4, heightSampler);
						int h2L = heightCache.getCellHeight(rCx + stepX * 2 - stepZ, rCz + stepZ * 2 + stepX, heightSampler);
						int h2R = heightCache.getCellHeight(rCx + stepX * 2 + stepZ, rCz + stepZ * 2 - stepX, heightSampler);
						int minFarH = Math.min(Math.min(h2, h4), Math.min(h2L, h2R));

						// Premia za zgodność z dokładną komórką przelewu topologicznego z Priority-Flood
						int localIdx = (padMinLz + gz) * floodSide + (padMinLx + gx);
						int topoBonus = 0;
						for (int bk = basinCount; bk < breachLimit; bk++) {
							if (ws.poppedIdx[bk] == localIdx) {
								topoBonus = -24 + Math.min(20, (bk - basinCount) * 2);
								break;
							}
						}

						// Poziom 1: naturalne, niskie siodło przelewowe opadające w dolinę
						if (rimOver <= 3 && h1 <= rimH + 2 && (minFarH - 1) <= waterLevel + 1) {
							int score = rimH * 8 + h1 * 2 + minFarH * 3 + topoBonus;
							if (score < bestRimScore) {
								bestRimScore = score;
								hasSpillPoint = true;
								spillX = rCx << cellShift;
								spillZ = rCz << cellShift;
								spillOutDx = stepX;
								spillOutDz = stepZ;
							}
						} else if (rimOver <= 5 && (minFarH - 1) <= waterLevel + 3) {
							// Poziom 2 (zapasowy): najniższy punkt progu dla szerokich siodeł lub jezior ograniczonych maxCells
							int fbScore = rimH * 10 + h1 * 2 + minFarH * 3 + topoBonus;
							if (fbScore < bestFallbackScore) {
								bestFallbackScore = fbScore;
								foundFallback = true;
								fbSpillX = rCx << cellShift;
								fbSpillZ = rCz << cellShift;
								fbOutDx = stepX;
								fbOutDz = stepZ;
							}
						}
					}
				}
				if (!hasSpillPoint && foundFallback) {
					hasSpillPoint = true;
					spillX = fbSpillX;
					spillZ = fbSpillZ;
					spillOutDx = fbOutDx;
					spillOutDz = fbOutDz;
				}
			}

			LakeBasinData basin = new LakeBasinData(
					deepestCx << cellShift,
					deepestCz << cellShift,
					minBasinY,
					waterLevel,
					basinCount,
					cellShift,
					cellMinX,
					cellMinZ,
					gridW,
					gridH,
					archetype.spacingPadCells(profile),
					archetype.budgetCost,
					archetype,
					hasSpillPoint,
					spillX,
					spillZ,
					spillOutDx,
					spillOutDz,
					inBasin,
					cornerHeights
			);

			boolean overlaps = false;
			for (int i = 0, n = rawBasins.size(); i < n; i++) {
				if (basin.overlapsOrTouches(rawBasins.get(i), 1)) {
					overlaps = true;
					break;
				}
			}
			if (!overlaps) {
				rawBasins.add(basin);
			}
		}

		// Etap 3: wybór końcowych jezior według budżetu ważonego biomem i odstępów biomowych (np. więcej mniejszych jezior
		// w tajdze, mniej wielkich jezior w górach/równinach, rzadkie głębokie zbiorniki kanionowe na badlandsach i pustyniach)
		List<LakeBasinData> results = new ArrayList<>(Math.min(rawBasins.size(), profile.maxLakesPerGrid));
		if (!rawBasins.isEmpty()) {
			rawBasins.sort(AlpineTarnFeature::compareLakePriority);
			int usedBudget = 0;
			for (int i = 0, n = rawBasins.size(); i < n && results.size() < profile.maxLakesPerGrid; i++) {
				LakeBasinData candidate = rawBasins.get(i);
				if (!results.isEmpty() && usedBudget + candidate.budgetCost > GRID_LAKE_BUDGET) {
					continue;
				}
				boolean tooClose = false;
				for (int j = 0, m = results.size(); j < m; j++) {
					LakeBasinData existing = results.get(j);
					int spacingPad = effectiveSpacingPad(candidate, existing);
					if (candidate.overlapsOrTouches(existing, spacingPad)) {
						tooClose = true;
						break;
					}
				}
				if (!tooClose) {
					results.add(candidate);
					usedBudget += candidate.budgetCost;
				}
			}
		}

		if (LOGGED_GRID_SUMMARIES.get() < 5 && LOGGED_GRID_SUMMARIES.getAndIncrement() < 5) {
			int maxCells = 0;
			for (int i = 0, n = results.size(); i < n; i++) {
				maxCells = Math.max(maxCells, results.get(i).basinCellCount);
			}
			int cellArea = profile.cellSize * profile.cellSize;
			long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
			Outflow.LOGGER.info(
					"[Outflow] Grid ({}, {}) [{}]: kept {} of {} natural basins (largest ~{} blocks^2) in {} ms.",
					curGx, curGz, profile, results.size(), rawBasins.size(), maxCells * cellArea, elapsedMs
			);
		}

		return results.isEmpty() ? List.of() : results;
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

	/**
	 * Weryfikuje w 3D, że komórki obrzeża zamykające zalaną nieckę składają się z litej skały/terenu
	 * aż do głębokości przylegającej do nich wody — zapobiega powstawaniu jezior w nawisach wejść
	 * jaskiniowych oraz bocznym wyciekom przez otwarte jaskinie szumowe.
	 */
	private static boolean hasSolid3DRim(
			int cellMinX,
			int cellMinZ,
			int gridW,
			int gridH,
			byte[] inBasin,
			short[] cornerHeights,
			int waterLevel,
			int cellShift,
			int basinCount,
			int minLargeHollowRimCells,
			FastHeightSampler heightSampler
	) {
		int totalRimCells = 0;
		int hollowRimCells = 0;
		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			for (int gx = 0; gx < gridW; gx++) {
				int idx = row + gx;
				if (inBasin[idx] != 0) {
					continue;
				}
				// Wyznaczenie najniższej sąsiedniej komórki niecki (tylko 4-spójne obrzeże powstrzymuje napór wody)
				int lowestAdjBasinH = Integer.MAX_VALUE;
				if (gx > 0 && inBasin[idx - 1] != 0) {
					lowestAdjBasinH = Math.min(lowestAdjBasinH, cornerHeights[idx - 1]);
				}
				if (gx + 1 < gridW && inBasin[idx + 1] != 0) {
					lowestAdjBasinH = Math.min(lowestAdjBasinH, cornerHeights[idx + 1]);
				}
				if (gz > 0 && inBasin[idx - gridW] != 0) {
					lowestAdjBasinH = Math.min(lowestAdjBasinH, cornerHeights[idx - gridW]);
				}
				if (gz + 1 < gridH && inBasin[idx + gridW] != 0) {
					lowestAdjBasinH = Math.min(lowestAdjBasinH, cornerHeights[idx + gridW]);
				}
				if (lowestAdjBasinH == Integer.MAX_VALUE) {
					continue;
				}
				totalRimCells++;

				// Pionowe próbkowanie gęstości 3D w głąb ściany obrzeża co 3 bloki aż do checkBottomY
				int checkBottomY = Math.max(lowestAdjBasinH, waterLevel - 10);
				int qx = (cellMinX + gx) << cellShift;
				int qz = (cellMinZ + gz) << cellShift;
				boolean cellHollow = false;
				for (int y = waterLevel - 1; y >= checkBottomY; y -= 3) {
					if (!heightSampler.isSolid(qx, y, qz)) {
						cellHollow = true;
						break;
					}
				}
				if (!cellHollow && checkBottomY < waterLevel - 1 && !heightSampler.isSolid(qx, checkBottomY, qz)) {
					cellHollow = true;
				}
				if (cellHollow) {
					hollowRimCells++;
					if (basinCount < 80) {
						return false;
					}
				}
			}
		}
		// Duże niecki (>= 80 komórek) tolerują niewielki odsetek pojedynczych kieszeni jaskiniowych w obrzeżu
		if (hollowRimCells > 0) {
			int allowedHollow = basinCount >= 80
					? Math.max(minLargeHollowRimCells, totalRimCells / 12)
					: 0;
			if (hollowRimCells > allowedHollow) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Szybko nadpisuje biom w całej kolumnie kwart (4x4x4) od wysokości {@code startY} aż do górnej
	 * granicy chunka, śledząc zapisane kwarty w masce bitowej {@code writtenBiomeQuarts}, aby uniknąć
	 * wielokrotnych zapisów do {@link PalettedContainer}.
	 */
	@SuppressWarnings("unchecked")
	private static void setBiomeColumnUpwardsFast(
			LevelChunkSection[] sections,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int bx,
			int startY,
			int bz,
			Holder<Biome> biome
	) {
		int rawSectionIdx = (startY >> 4) - minSectionY;
		int startSectionIdx = Math.max(0, rawSectionIdx);
		int startBy = rawSectionIdx < 0 ? 0 : ((startY & 15) >> 2);
		int colBase = (bz << 2) | bx;
		long fullColMask = 0x0001_0001_0001_0001L << colBase;

		for (int sectionIdx = startSectionIdx; sectionIdx < sections.length; sectionIdx++) {
			int by0 = (sectionIdx == startSectionIdx) ? startBy : 0;
			long neededBits = (by0 == 0) ? fullColMask : ((0x0001_0001_0001_0001L << (by0 << 4)) << colBase);
			long mask = writtenBiomeQuarts[sectionIdx];
			if ((mask & neededBits) == neededBits) {
				continue;
			}
			PalettedContainerRO<Holder<Biome>> biomesRO = sections[sectionIdx].getBiomes();
			if (biomesRO instanceof PalettedContainer<?>) {
				PalettedContainer<Holder<Biome>> biomes = (PalettedContainer<Holder<Biome>>) biomesRO;
				for (int by = by0; by < 4; by++) {
					long bit = 1L << ((by << 4) | colBase);
					if ((mask & bit) == 0L) {
						mask |= bit;
						biomes.set(bx, by, bz, biome);
					}
				}
				writtenBiomeQuarts[sectionIdx] = mask;
			}
		}
	}

	/**
	 * Zwraca {@code true}, jeśli biom należy do niskopoziomowych biomów wodnych lub plażowych
	 * (rzeka, ocean, plaża), w których nie należy tworzyć nisko położonych niecek jeziornych.
	 */
	private static boolean isDisallowedWaterBiome(Holder<Biome> biome) {
		return biome.is(BiomeTags.IS_RIVER) || biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_BEACH);
	}

	/**
	 * Próbkuje biom w podanych współrzędnych kwartowych i sprawdza, czy jest to wykluczony biom wodny/plażowy.
	 */
	private static boolean isDisallowedWaterBiome(
			BiomeResolver biomeResolver,
			int quartX,
			int quartY,
			int quartZ
	) {
		Holder<Biome> biome = biomeResolver.getNoiseBiome(quartX, quartY, quartZ);
		return isDisallowedWaterBiome(biome);
	}
}
