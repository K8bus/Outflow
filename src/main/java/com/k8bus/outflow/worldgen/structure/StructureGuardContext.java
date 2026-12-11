package com.k8bus.outflow.worldgen.structure;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.lake.BasinProfile;
import com.k8bus.outflow.worldgen.lake.BasinProfileResolver;
import com.k8bus.outflow.worldgen.lake.ResolvedGridWaterworks;
import com.k8bus.outflow.worldgen.region.MacroRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.HolderGetter;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.SinglePieceStructure;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasureStructure;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidStructure;
import net.minecraft.world.level.levelgen.structure.structures.EndCityStructure;
import net.minecraft.world.level.levelgen.structure.structures.IglooStructure;
import net.minecraft.world.level.levelgen.structure.structures.JungleTempleStructure;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftStructure;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure;
import net.minecraft.world.level.levelgen.structure.structures.NetherFossilStructure;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentStructure;
import net.minecraft.world.level.levelgen.structure.structures.OceanRuinStructure;
import net.minecraft.world.level.levelgen.structure.structures.RuinedPortalStructure;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckStructure;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdStructure;
import net.minecraft.world.level.levelgen.structure.structures.SwampHutStructure;
import net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionStructure;

/**
 * Zarządza wątkowym kontekstem ochrony struktur, filtracją typów chronionych struktur,
 * stałymi marginesów/promieni oraz logowaniem diagnostycznym odrzuceń i relokacji.
 */
public final class StructureGuardContext {
	/** Minimalna wysokość Y, na której mogą występować wody generowane przez Outflow. */
	static final int MIN_OUTFLOW_WATER_Y = 62;
	/** Minimalna miąższość lodu SIA (w blokach) w punkcie startowym uruchamiająca zepchnięcie struktury z lodowca. */
	static final float GLACIER_START_MIN_THICKNESS = 1.0f;
	/** Maksymalna akceptowana miąższość lodu SIA (w blokach) w docelowym punkcie po relokacji (czysty teren bez lodu). */
	static final float GLACIER_TARGET_CLEAR_THICKNESS = 0.5f;
	/** Minimalna miąższość lodu SIA (w blokach) blokująca rozbudowę elementów potomnych struktur Jigsaw na lodowiec. */
	static final float GLACIER_JIGSAW_MIN_THICKNESS = 1.5f;
	/** Minimalna miąższość lodu SIA (w blokach) odrzucana w końcowej walidacji {@code StructureStart}. */
	static final float GLACIER_PIECE_MIN_THICKNESS = 2.5f;
	/** Maksymalny promień spiralnego wyszukiwania (w chunkach) dla małych struktur (igloo, portale, świątynie). */
	static final int MAX_RELOCATION_RADIUS_CHUNKS = 5;
	/**
	 * Maksymalna bezpieczna odległość elementów zepchniętej struktury od oryginalnego chunka (w chunkach).
	 * Minecraft skanuje {@code STRUCTURE_REFERENCES} w promieniu ±8 chunków; 7 daje pełny 1-chunkowy zapas dla Beardifiera.
	 */
	static final int SAFE_STRUCTURE_REF_MARGIN_CHUNKS = 7;

	/** Kontekst aktywnie generowanej struktury przypisany do bieżącego wątku. */
	private static final ThreadLocal<ActiveContext> ACTIVE_CONTEXT = new ThreadLocal<>();
	/** Klucz wymiaru sprawdzanego przez bieżący wątek (np. podczas {@code /locate}). */
	private static final ThreadLocal<ResourceKey<Level>> CHECK_DIMENSION = new ThreadLocal<>();
	/** Flaga chroniąca przed rekurencyjnym wywołaniem relokacji podczas testowania kandydackich chunków. */
	private static final ThreadLocal<Boolean> IN_RELOCATION = new ThreadLocal<>();
	/** Licznik zalogowanych przypadków odrzucenia zalanych struktur (ogranicza spam w logach). */
	private static final AtomicInteger LOGGED_REJECTIONS = new AtomicInteger(0);
	/** Licznik zalogowanych przypadków zepchnięcia struktury z lodowca (ogranicza spam w logach). */
	private static final AtomicInteger LOGGED_RELOCATIONS = new AtomicInteger(0);

	private StructureGuardContext() {
	}

	/**
	 * Wątkowy kontekst weryfikacji kolizji struktury z jeziorami, rzekami i lodowcami Outflow.
	 * Utrzymuje jednoelementową pamięć podręczną ostatnio odpytywanego regionu {@link MacroRegion}.
	 */
	public static final class ActiveContext {
		/** Aktualnie generowana lub sprawdzana struktura. */
		final Structure structure;
		/** Dostęp do rejestrów świata (m.in. funkcji gęstości i biomów). */
		final HolderGetter.Provider registryAccess;
		/** Zakres wysokości świata używany do próbkowania terenu. */
		final LevelHeightAccessor heightAccessor;
		/** Generator chunków dostarczający wysokość terenu i źródło biomów. */
		final ChunkGenerator chunkGenerator;
		/** Stan szumu i generatorów losowych świata. */
		final RandomState randomState;
		/** Ziarno świata. */
		final long seed;
		/** Współrzędna X oryginalnego chunka będącego właścicielem {@code StructureStart}. */
		final int originChunkX;
		/** Współrzędna Z oryginalnego chunka będącego właścicielem {@code StructureStart}. */
		final int originChunkZ;
		/** Profil skali niecek (waniliowy lub Lithosphere) dopasowany do danego świata. */
		final BasinProfile profile;
		/** Współdzielony kontekst regionów Outflow (Mega -> Macro -> Nano). */
		final RegionPos.RegionContext regionContext;
		/** Flaga ustawiana na {@code true}, gdy punkt startowy tej struktury został zepchnięty z lodowca. */
		boolean relocated;

		// Jednoelementowy cache regionu Macro: większość struktur mieści się w jednym regionie (512 lub 1024 bloki)
		private int lastMacroX = Integer.MIN_VALUE;
		private int lastMacroZ = Integer.MIN_VALUE;
		private MacroRegion lastMacro;

		/**
		 * Tworzy nowy kontekst weryfikacji dla wskazanej struktury i parametrów generatora świata.
		 */
		ActiveContext(
				Structure structure,
				HolderGetter.Provider registryAccess,
				LevelHeightAccessor heightAccessor,
				ChunkGenerator chunkGenerator,
				RandomState randomState,
				long seed,
				int originChunkX,
				int originChunkZ
		) {
			this.structure = structure;
			this.registryAccess = registryAccess;
			this.heightAccessor = heightAccessor;
			this.chunkGenerator = chunkGenerator;
			this.randomState = randomState;
			this.seed = seed;
			this.originChunkX = originChunkX;
			this.originChunkZ = originChunkZ;
			this.profile = BasinProfileResolver.resolveProfile(registryAccess, seed);
			this.regionContext = RegionPos.RegionContext.of(registryAccess, heightAccessor, chunkGenerator, randomState, seed);
		}

		/**
		 * Zwraca buforowany {@link MacroRegion} dla podanych współrzędnych siatki Macro,
		 * współdzielony pomiędzy sprawdzaniem jezior, rzek, lodowców SIA oraz torosów.
		 */
		MacroRegion getMacro(int macroX, int macroZ) {
			if (lastMacro != null && macroX == lastMacroX && macroZ == lastMacroZ) {
				return lastMacro;
			}
			int hintChunkX = regionContext.profile().macroMinBlock(macroX) >> 4;
			int hintChunkZ = regionContext.profile().macroMinBlock(macroZ) >> 4;
			MacroRegion macro = MacroRegion.getOrCompute(regionContext, macroX, macroZ, hintChunkX, hintChunkZ);
			lastMacroX = macroX;
			lastMacroZ = macroZ;
			lastMacro = macro;
			return macro;
		}

		/**
		 * Zwraca rozwiązaną sieć jezior i rzek dla podanej komórki siatki (zgodnej 1:1 z regionem Macro).
		 */
		ResolvedGridWaterworks getWaterworks(int gridX, int gridZ) {
			return getMacro(gridX, gridZ).lakeWaterworks;
		}
	}

	/**
	 * Określa, czy dana struktura powinna być chroniona przed zalaniem przez powierzchniowe wody Outflow.
	 * Pomija inne wymiary niż Overworld oraz struktury stricte podziemne lub wodne.
	 */
	public static boolean shouldProtectStructure(
			Structure structure,
			ChunkGenerator chunkGenerator,
			ResourceKey<Level> dimension
	) {
		if (!OutflowConfig.main().structureGuardEnabled) {
			return false;
		}
		if (!(chunkGenerator instanceof NoiseBasedChunkGenerator noiseGen)) {
			return false;
		}
		// Sprawdzenie wymiaru bezpośrednio albo heurystycznie na podstawie poziomu morza i ustawień szumu
		if (dimension != null) {
			if (!Level.OVERWORLD.equals(dimension)) {
				return false;
			}
		} else {
			if (noiseGen.getSeaLevel() != 63
					|| noiseGen.generatorSettings().is(NoiseGeneratorSettings.NETHER)
					|| noiseGen.generatorSettings().is(NoiseGeneratorSettings.END)) {
				return false;
			}
		}

		// Struktury wyłącznie podziemne lub z założenia podwodne nigdy nie powinny być blokowane przez jeziora powierzchniowe
		if (structure.step() == GenerationStep.Decoration.UNDERGROUND_DECORATION) {
			return false;
		}
		return !(structure instanceof StrongholdStructure
				|| structure instanceof MineshaftStructure
				|| structure instanceof OceanMonumentStructure
				|| structure instanceof OceanRuinStructure
				|| structure instanceof ShipwreckStructure
				|| structure instanceof BuriedTreasureStructure
				|| structure instanceof NetherFortressStructure
				|| structure instanceof NetherFossilStructure
				|| structure instanceof EndCityStructure);
	}

	static ActiveContext currentContext() {
		return ACTIVE_CONTEXT.get();
	}

	static ResourceKey<Level> currentCheckDimension() {
		return CHECK_DIMENSION.get();
	}

	public static ActiveContext pushContext(
			Structure structure,
			HolderGetter.Provider registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long seed,
			int originChunkX,
			int originChunkZ
	) {
		ActiveContext prev = ACTIVE_CONTEXT.get();
		ACTIVE_CONTEXT.set(new ActiveContext(
				structure, registryAccess, heightAccessor, chunkGenerator, randomState, seed, originChunkX, originChunkZ
		));
		return prev;
	}

	public static void popContext(ActiveContext prev) {
		if (prev == null) {
			ACTIVE_CONTEXT.remove();
		} else {
			ACTIVE_CONTEXT.set(prev);
		}
	}

	public static ResourceKey<Level> pushCheckDimension(ResourceKey<Level> dimension) {
		ResourceKey<Level> prev = CHECK_DIMENSION.get();
		CHECK_DIMENSION.set(dimension);
		return prev;
	}

	public static void popCheckDimension(ResourceKey<Level> prev) {
		if (prev == null) {
			CHECK_DIMENSION.remove();
		} else {
			CHECK_DIMENSION.set(prev);
		}
	}

	public static boolean isRelocating() {
		return Boolean.TRUE.equals(IN_RELOCATION.get());
	}

	static void beginRelocation() {
		IN_RELOCATION.set(Boolean.TRUE);
	}

	static void endRelocation() {
		IN_RELOCATION.remove();
	}

	/**
	 * Zwraca poziomy promień wstępnej kontroli punktu startowego dopasowany do rozmiaru struktury.
	 */
	static int getStartCheckRadius(Structure structure) {
		if (structure instanceof WoodlandMansionStructure) {
			return 32;
		}
		if (structure instanceof DesertPyramidStructure
				|| structure instanceof JungleTempleStructure
				|| structure instanceof SwampHutStructure
				|| structure instanceof IglooStructure) {
			return 12;
		}
		return 8;
	}

	/**
	 * Zwraca maksymalny bezpieczny promień relokacji (w chunkach) w zależności od wielkości struktury,
	 * tak aby przeniesiona struktura zawsze mieściła się wewnątrz 8-chunkowego okna {@code STRUCTURE_REFERENCES}.
	 */
	static int getMaxGlacierRelocationChunks(Structure structure) {
		if (structure instanceof IglooStructure
				|| structure instanceof RuinedPortalStructure
				|| structure instanceof DesertPyramidStructure
				|| structure instanceof JungleTempleStructure
				|| structure instanceof SwampHutStructure
				|| structure instanceof SinglePieceStructure) {
			return MAX_RELOCATION_RADIUS_CHUNKS; // 5 chunków (80 bloków)
		}
		// Duże struktury (wioski Jigsaw, rezydencje, nieznane struktury z modów): bezpieczne 3 chunki (48 bloków)
		return 3;
	}

	/**
	 * Sprawdza, czy prostokąt {@code [minX..maxX] x [minZ..maxZ]} wychodzi poza bezpieczny margines
	 * {@link #SAFE_STRUCTURE_REF_MARGIN_CHUNKS} chunków wokół oryginalnego chunka właściciela.
	 */
	static boolean isOutsideSafeReferenceRange(ActiveContext ctx, int minX, int minZ, int maxX, int maxZ) {
		int minAllowedX = (ctx.originChunkX - SAFE_STRUCTURE_REF_MARGIN_CHUNKS) << 4;
		int maxAllowedX = ((ctx.originChunkX + SAFE_STRUCTURE_REF_MARGIN_CHUNKS) << 4) + 15;
		int minAllowedZ = (ctx.originChunkZ - SAFE_STRUCTURE_REF_MARGIN_CHUNKS) << 4;
		int maxAllowedZ = ((ctx.originChunkZ + SAFE_STRUCTURE_REF_MARGIN_CHUNKS) << 4) + 15;
		return minX < minAllowedX || maxX > maxAllowedX || minZ < minAllowedZ || maxZ > maxAllowedZ;
	}

	/**
	 * Loguje maksymalnie 5 pierwszych przypadków zablokowania zalanej struktury w celach diagnostycznych.
	 */
	static void logRejection(String stage, Structure structure, int x, int y, int z) {
		if (LOGGED_REJECTIONS.get() < 5 && LOGGED_REJECTIONS.getAndIncrement() < 5) {
			Outflow.LOGGER.info(
					"[Outflow] Prevented flooded structure ({}) at ({}, {}, {}) during {} check.",
					structure.getClass().getSimpleName(), x, y, z, stage
			);
		}
	}

	/**
	 * Loguje maksymalnie 5 pierwszych przypadków zepchnięcia struktury z lodowca w celach diagnostycznych.
	 */
	static void logRelocation(Structure structure, int origCx, int origCz, int newX, int newY, int newZ) {
		if (LOGGED_RELOCATIONS.get() < 5 && LOGGED_RELOCATIONS.getAndIncrement() < 5) {
			Outflow.LOGGER.info(
					"[Outflow] Relocated {} off glacier from chunk ({}, {}) to ({}, {}, {}).",
					structure.getClass().getSimpleName(), origCx, origCz, newX, newY, newZ
			);
		}
	}
}
