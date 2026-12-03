package com.k8bus.outflow.worldgen.feature;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.region.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.region.MacroRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.region.RegionalRiverSystem;
import com.k8bus.outflow.worldgen.region.SiaGlacierField;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;
import net.minecraft.world.level.levelgen.structure.SinglePieceStructure;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasureStructure;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidStructure;
import net.minecraft.world.level.levelgen.structure.structures.EndCityStructure;
import net.minecraft.world.level.levelgen.structure.structures.IglooStructure;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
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
import net.minecraft.world.phys.AABB;

/**
 * Zapobiega generowaniu powierzchniowych wiosek i struktur w Overworldzie pod wodą (efekt „Atlantydy”)
 * wewnątrz deterministycznych jezior wysokogórskich i rzek odpływowych oraz wycinaniu pionowych dziur
 * w alpejskich lodowcach SIA i torosach lodowych moda Outflow.
 *
 * <p>Ponieważ wykrywanie niecek, rzek i lodowców SIA w Outflow jest w 100% deterministyczne na podstawie
 * funkcji gęstości szumu i biomów (bez odczytu bloków chunka), struktury mogą odpytywać dokładnie ten sam
 * buforowany {@link MacroRegion} już na etapie {@code STRUCTURE_STARTS} oraz podczas {@code /locate}:
 * <ul>
 *   <li>Struktury, których punkt startowy wypada na lodowcu, są deterministycznie <b>spychane</b> spiralnym
 *       przeszukiwaniem sąsiednich chunków na najbliższy suchy, wolny od lodu i jezior, stosunkowo płaski teren
 *       o poprawnym biomie (w bezpiecznym promieniu mieszczącym się w limicie 8 chunków {@code STRUCTURE_REFERENCES}).
 *       Jeśli w zasięgu brak takiego terenu (np. środek rozległego pola lodowego), struktura jest czysto odrzucana.</li>
 *   <li>Punkty startowe wypadające wewnątrz jeziora są natychmiast odrzucane w {@code findValidGenerationPoint}.</li>
 *   <li>Wioski i osady Jigsaw rozpoczynające się obok jeziora lub zepchnięte z lodowca na suchy brzeg omijają
 *       wodę i gruby lód dla elementów potomnych w {@code JigsawPlacement$Placer} (i nie przekraczają bezpiecznego
 *       zasięgu referencji struktur).</li>
 *   <li>Końcowe obwiednie elementów {@link StructureStart} są weryfikowane w {@code Structure.generate}
 *       jako uniwersalna siatka bezpieczeństwa dla struktur waniliowych oraz z modów, a ewentualne muśnięcia
 *       cienkich krawędzi lodowca są łagodnie wygaszane w {@link SiaGlacierField}.</li>
 * </ul>
 */
public final class LakeStructureGuard {
	/** Minimalna wysokość Y, na której mogą występować wody generowane przez Outflow. */
	private static final int MIN_OUTFLOW_WATER_Y = 62;
	/** Minimalna miąższość lodu SIA (w blokach) w punkcie startowym uruchamiająca zepchnięcie struktury z lodowca. */
	private static final float GLACIER_START_MIN_THICKNESS = 1.0f;
	/** Maksymalna akceptowana miąższość lodu SIA (w blokach) w docelowym punkcie po relokacji (czysty teren bez lodu). */
	private static final float GLACIER_TARGET_CLEAR_THICKNESS = 0.5f;
	/** Minimalna miąższość lodu SIA (w blokach) blokująca rozbudowę elementów potomnych struktur Jigsaw na lodowiec. */
	private static final float GLACIER_JIGSAW_MIN_THICKNESS = 1.5f;
	/** Minimalna miąższość lodu SIA (w blokach) odrzucana w końcowej walidacji {@link StructureStart}. */
	private static final float GLACIER_PIECE_MIN_THICKNESS = 2.5f;
	/** Maksymalny promień spiralnego wyszukiwania (w chunkach) dla małych struktur (igloo, portale, świątynie). */
	private static final int MAX_RELOCATION_RADIUS_CHUNKS = 5;
	/**
	 * Maksymalna bezpieczna odległość elementów zepchniętej struktury od oryginalnego chunka (w chunkach).
	 * Minecraft skanuje {@code STRUCTURE_REFERENCES} w promieniu ±8 chunków; 7 daje pełny 1-chunkowy zapas dla Beardifiera.
	 */
	private static final int SAFE_STRUCTURE_REF_MARGIN_CHUNKS = 7;
	/**
	 * Prekomputowana tabela przesunięć chunków {@code (dx, dz)} w promieniu {@link #MAX_RELOCATION_RADIUS_CHUNKS},
	 * posortowana deterministycznie rosnąco według odległości euklidesowej od oryginalnego chunka.
	 */
	private static final int[][] SPIRAL_OFFSETS = buildSpiralOffsets(MAX_RELOCATION_RADIUS_CHUNKS);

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

	/** Prywatny konstruktor — klasa zawiera wyłącznie metody statyczne. */
	private LakeStructureGuard() {
	}

	/**
	 * Buduje deterministyczną, posortowaną według odległości euklidesowej listę przesunięć chunków {@code (dx, dz)}
	 * w kole o promieniu {@code maxRadius} chunków (z pominięciem punktu {@code (0, 0)}).
	 */
	private static int[][] buildSpiralOffsets(int maxRadius) {
		int maxDistSq = maxRadius * maxRadius + 1;
		List<int[]> list = new ArrayList<>();
		for (int dx = -maxRadius; dx <= maxRadius; dx++) {
			for (int dz = -maxRadius; dz <= maxRadius; dz++) {
				if (dx == 0 && dz == 0) continue;
				int distSq = dx * dx + dz * dz;
				if (distSq <= maxDistSq) {
					list.add(new int[]{dx, dz});
				}
			}
		}
		list.sort(Comparator
				.comparingInt((int[] o) -> o[0] * o[0] + o[1] * o[1])
				.thenComparingInt(o -> Math.max(Math.abs(o[0]), Math.abs(o[1])))
				.thenComparingInt(o -> o[0])
				.thenComparingInt(o -> o[1]));
		return list.toArray(new int[0][]);
	}

	/**
	 * Wątkowy kontekst weryfikacji kolizji struktury z jeziorami, rzekami i lodowcami Outflow.
	 * Utrzymuje jednoelementową pamięć podręczną ostatnio odpytywanego regionu {@link MacroRegion}.
	 */
	public static final class ActiveContext {
		/** Aktualnie generowana lub sprawdzana struktura. */
		final Structure structure;
		/** Dostęp do rejestrów świata (m.in. funkcji gęstości i biomów). */
		final RegistryAccess registryAccess;
		/** Zakres wysokości świata używany do próbkowania terenu. */
		final LevelHeightAccessor heightAccessor;
		/** Generator chunków dostarczający wysokość terenu i źródło biomów. */
		final ChunkGenerator chunkGenerator;
		/** Stan szumu i generatorów losowych świata. */
		final RandomState randomState;
		/** Ziarno świata. */
		final long seed;
		/** Współrzędna X oryginalnego chunka będącego właścicielem {@link StructureStart}. */
		final int originChunkX;
		/** Współrzędna Z oryginalnego chunka będącego właścicielem {@link StructureStart}. */
		final int originChunkZ;
		/** Profil skali niecek (waniliowy lub Lithosphere) dopasowany do danego świata. */
		final AlpineTarnFeature.BasinProfile profile;
		/** Współdzielony kontekst regionów Outflow (Mega -> Macro -> Nano). */
		final RegionPos.RegionContext regionContext;
		/** Flaga ustawiana na {@code true}, gdy punkt startowy tej struktury został zepchnięty z lodowca. */
		boolean relocated;

		// Jednoelementowy cache regionu Macro: większość struktur mieści się w jednym regionie (512 lub 1024 bloki)
		/** Współrzędna X ostatnio odpytanego regionu Macro. */
		private int lastMacroX = Integer.MIN_VALUE;
		/** Współrzędna Z ostatnio odpytanego regionu Macro. */
		private int lastMacroZ = Integer.MIN_VALUE;
		/** Zbuforowany {@link MacroRegion} zawierający jeziora, rzeki, pole SIA i torosy lodowe. */
		private MacroRegion lastMacro;

		/**
		 * Tworzy nowy kontekst weryfikacji dla wskazanej struktury i parametrów generatora świata.
		 */
		ActiveContext(
				Structure structure,
				RegistryAccess registryAccess,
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
			this.profile = AlpineTarnFeature.resolveProfile(registryAccess, seed);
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
		AlpineTarnFeature.ResolvedGridWaterworks getWaterworks(int gridX, int gridZ) {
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

	/**
	 * Ustawia nowy kontekst ochrony struktury dla bieżącego wątku i zwraca poprzedni do późniejszego przywrócenia.
	 */
	public static ActiveContext pushContext(
			Structure structure,
			RegistryAccess registryAccess,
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

	/**
	 * Przywraca poprzedni kontekst ochrony struktury na bieżącym wątku lub usuwa wpis, gdy {@code prev == null}.
	 */
	public static void popContext(ActiveContext prev) {
		if (prev == null) {
			ACTIVE_CONTEXT.remove();
		} else {
			ACTIVE_CONTEXT.set(prev);
		}
	}

	/**
	 * Ustawia aktualnie sprawdzany wymiar w zmiennej wątkowej i zwraca poprzednią wartość.
	 */
	public static ResourceKey<Level> pushCheckDimension(ResourceKey<Level> dimension) {
		ResourceKey<Level> prev = CHECK_DIMENSION.get();
		CHECK_DIMENSION.set(dimension);
		return prev;
	}

	/**
	 * Przywraca poprzednio ustawiony wymiar w zmiennej wątkowej lub usuwa wpis, gdy {@code prev == null}.
	 */
	public static void popCheckDimension(ResourceKey<Level> prev) {
		if (prev == null) {
			CHECK_DIMENSION.remove();
		} else {
			CHECK_DIMENSION.set(prev);
		}
	}

	/**
	 * Zwraca {@code true}, jeśli bieżący wątek znajduje się właśnie wewnątrz rekurencyjnego testu
	 * relokacji punktu startowego struktury z lodowca.
	 */
	public static boolean isRelocating() {
		return Boolean.TRUE.equals(IN_RELOCATION.get());
	}

	/**
	 * Weryfikuje proponowany punkt startowy struktury ({@code GenerationStub}) pod kątem kolizji z lodowcami,
	 * jeziorami oraz rzekami Outflow:
	 * <ul>
	 *   <li>Jeśli punkt leży na lodowcu SIA lub torosach lodowych, próbuje <b>zepchnąć</b> strukturę spiralnie
	 *       na najbliższy suchy, bezlodowcowy, bezjeziorny i w miarę płaski teren o poprawnym biomie.</li>
	 *   <li>Zwraca {@code null}, jeśli oryginalny {@code stub} jest poprawny i nie wymaga zmiany.</li>
	 *   <li>Zwraca {@code Optional.of(relocatedStub)}, jeśli relokacja się powiodła.</li>
	 *   <li>Zwraca {@code Optional.empty()}, jeśli punkt jest zalany przez jezioro/rzekę lub brak bezpiecznego miejsca obok lodowca.</li>
	 * </ul>
	 */
	public static Optional<Structure.GenerationStub> validateOrRelocateGenerationStub(
			Structure structure,
			Structure.GenerationContext context,
			Structure.GenerationStub stub
	) {
		ActiveContext ctx = ACTIVE_CONTEXT.get();
		if (ctx == null) {
			ResourceKey<Level> dim = CHECK_DIMENSION.get();
			if (!shouldProtectStructure(structure, context.chunkGenerator(), dim)) {
				return null;
			}
		}

		// Wyznaczenie pionowego przedziału kontroli z rozróżnieniem struktur częściowo podziemnych i powierzchniowych
		BlockPos pos = stub.position();
		int posY = pos.getY();
		boolean undergroundStep = structure.step() == GenerationStep.Decoration.UNDERGROUND_STRUCTURES;
		int checkMinY;
		int checkMaxY;
		if (undergroundStep) {
			// Ruiny Szlaku zaczynają się ~15 bloków pod ziemią i sięgają powierzchni; Komnaty Prób leżą głęboko pod ziemią
			if (posY < 44) {
				return null;
			}
			checkMinY = posY;
			checkMaxY = posY + 24;
		} else {
			if (posY < 60) {
				return null;
			}
			checkMinY = posY - 2;
			checkMaxY = posY + 12;
		}

		if (ctx == null) {
			ChunkPos cp = context.chunkPos();
			ctx = new ActiveContext(
					structure,
					context.registryAccess(),
					context.heightAccessor(),
					context.chunkGenerator(),
					context.randomState(),
					context.seed(),
					cp.x(),
					cp.z()
			);
		}

		// 1. Najpierw sprawdzamy lodowce: jeśli punkt startowy trafia w lodowiec, próbujemy zepchnąć strukturę na najbliższy suchy teren
		int radius = getStartCheckRadius(structure);
		boolean onGlacier = isBoxOnGlacier(
				ctx,
				pos.getX() - radius,
				checkMinY,
				pos.getZ() - radius,
				pos.getX() + radius,
				checkMaxY,
				pos.getZ() + radius,
				0,
				GLACIER_START_MIN_THICKNESS,
				false
		);
		if (onGlacier) {
			Optional<Structure.GenerationStub> relocated = tryRelocateOffGlacier(
					structure, context, ctx, undergroundStep, radius
			);
			if (relocated.isPresent()) {
				return relocated;
			}
			logRejection("glacier-start", structure, pos.getX(), posY, pos.getZ());
			return Optional.empty();
		}

		// 2. Jeśli punkt nie leży na lodowcu, sprawdzamy zalanie przez jeziora wysokogórskie i rzeki odpływowe
		boolean flooded = isBoxFlooded(
				ctx,
				pos.getX() - radius,
				checkMinY,
				pos.getZ() - radius,
				pos.getX() + radius,
				checkMaxY,
				pos.getZ() + radius,
				0,
				2.5,
				false,
				false
		);
		if (flooded) {
			logRejection("start", structure, pos.getX(), posY, pos.getZ());
			return Optional.empty();
		}
		return null;
	}

	/**
	 * Spiralnie przeszukuje sąsiednie chunki wokół punktu startowego na lodowcu w poszukiwaniu najbliższego
	 * suchego, wolnego od lodu i jezior, stosunkowo płaskiego terenu o poprawnym biomie dla danej struktury.
	 */
	private static Optional<Structure.GenerationStub> tryRelocateOffGlacier(
			Structure structure,
			Structure.GenerationContext context,
			ActiveContext ctx,
			boolean undergroundStep,
			int checkRadius
	) {
		int maxShift = getMaxGlacierRelocationChunks(structure);
		int maxShiftSq = maxShift * maxShift + 1;
		ChunkPos originChunk = context.chunkPos();
		int origCx = originChunk.x();
		int origCz = originChunk.z();

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				context.chunkGenerator(), context.heightAccessor(), context.randomState()
		);
		int seaLevel = heightSampler.getSeaLevel();

		for (int i = 0; i < SPIRAL_OFFSETS.length; i++) {
			int dx = SPIRAL_OFFSETS[i][0];
			int dz = SPIRAL_OFFSETS[i][1];
			int distSq = dx * dx + dz * dz;
			if (distSq > maxShiftSq) {
				// Tabela SPIRAL_OFFSETS jest posortowana rosnąco po distSq — dalsze wpisy również przekroczą limit
				break;
			}
			if (Math.abs(dx) > maxShift || Math.abs(dz) > maxShift) {
				continue;
			}

			int candCx = origCx + dx;
			int candCz = origCz + dz;
			int candX = (candCx << 4) + 8;
			int candZ = (candCz << 4) + 8;

			// Wstępny test 1: kandydat musi leżeć całkowicie poza lodowcem (z 4-blokowym buforem bezpieczeństwa)
			if (isBoxOnGlacier(
					ctx,
					candX - checkRadius,
					Integer.MIN_VALUE,
					candZ - checkRadius,
					candX + checkRadius,
					Integer.MAX_VALUE,
					candZ + checkRadius,
					4,
					GLACIER_TARGET_CLEAR_THICKNESS,
					true
			)) {
				continue;
			}

			// Wstępny test 2: wysokość nad poziomem morza i rozsądne nachylenie terenu (omijamy strome ściany kanionów)
			int centerY = heightSampler.sampleHeight(candX, candZ);
			if (!undergroundStep && centerY < seaLevel) {
				continue;
			}
			if (!isTerrainFlatEnoughForStructure(heightSampler, structure, candX, candZ, centerY, seaLevel, undergroundStep)) {
				continue;
			}

			// Wstępny test 3: szybka kontrola biomu przed kosztowniejszym uruchomieniem findValidGenerationPoint
			if (!undergroundStep) {
				if (!context.validBiome().test(context.biomeResolver().getNoiseBiome(
						QuartPos.fromBlock(candX), QuartPos.fromBlock(centerY), QuartPos.fromBlock(candZ)
				))) {
					continue;
				}
			}

			// Wstępny test 4: kandydat nie może wpadać w jezioro ani rzekę odpływową
			int preMinY = undergroundStep ? centerY - 16 : centerY - 2;
			int preMaxY = centerY + 12;
			if (isBoxFlooded(
					ctx,
					candX - checkRadius,
					preMinY,
					candZ - checkRadius,
					candX + checkRadius,
					preMaxY,
					candZ + checkRadius,
					2,
					2.5,
					false,
					false
			)) {
				continue;
			}

			// Właściwa weryfikacja waniliową logiką struktury na przesuniętym chunku (z deterministycznym seedem chunka)
			ChunkPos candChunkPos = new ChunkPos(candCx, candCz);
			WorldgenRandom candRandom = new WorldgenRandom(new LegacyRandomSource(0L));
			candRandom.setLargeFeatureSeed(context.seed(), candCx, candCz);
			Structure.GenerationContext shiftedCtx = new Structure.GenerationContext(
					context.registryAccess(),
					context.chunkGenerator(),
					context.biomeSource(),
					context.climateSampler(),
					context.biomeResolver(),
					context.randomState(),
					context.structureTemplateManager(),
					candRandom,
					context.seed(),
					candChunkPos,
					context.heightAccessor(),
					context.validBiome()
			);

			Optional<Structure.GenerationStub> shiftedOpt;
			IN_RELOCATION.set(Boolean.TRUE);
			try {
				shiftedOpt = structure.findValidGenerationPoint(shiftedCtx);
			} finally {
				IN_RELOCATION.remove();
			}
			if (shiftedOpt == null || shiftedOpt.isEmpty()) {
				continue;
			}

			// Dokładna weryfikacja faktycznie wylosowanej pozycji startowej (np. Jigsaw używa rogu chunka zamiast środka)
			Structure.GenerationStub candStub = shiftedOpt.get();
			BlockPos sp = candStub.position();
			int spY = sp.getY();
			int stubMinY = undergroundStep ? spY : spY - 2;
			int stubMaxY = undergroundStep ? spY + 24 : spY + 12;
			if (isBoxOnGlacier(
					ctx,
					sp.getX() - checkRadius,
					stubMinY,
					sp.getZ() - checkRadius,
					sp.getX() + checkRadius,
					stubMaxY,
					sp.getZ() + checkRadius,
					2,
					GLACIER_TARGET_CLEAR_THICKNESS,
					false
			)) {
				continue;
			}
			if (isBoxFlooded(
					ctx,
					sp.getX() - checkRadius,
					stubMinY,
					sp.getZ() - checkRadius,
					sp.getX() + checkRadius,
					stubMaxY,
					sp.getZ() + checkRadius,
					1,
					2.5,
					false,
					false
			)) {
				continue;
			}

			ctx.relocated = true;
			logRelocation(structure, origCx, origCz, sp.getX(), spY, sp.getZ());
			return Optional.of(candStub);
		}
		return Optional.empty();
	}

	/**
	 * Sprawdza, czy kandydacki element struktury Jigsaw koliduje z zalanym obszarem jeziora/rzeki,
	 * nachodzi na gruby lód lodowca lub wykracza poza bezpieczny promień referencji po relokacji.
	 * Wykorzystywane podczas układania elementów potomnych, by kierować rozbudowę osady w głąb suchego brzegu.
	 */
	public static boolean isActiveJigsawPieceFlooded(AABB candidateBounds) {
		ActiveContext ctx = ACTIVE_CONTEXT.get();
		if (ctx == null) {
			return false;
		}
		int maxY = Mth.floor(candidateBounds.maxY);
		if (maxY < MIN_OUTFLOW_WATER_Y) {
			return false;
		}
		int minX = Mth.floor(candidateBounds.minX);
		int minY = Mth.floor(candidateBounds.minY);
		int minZ = Mth.floor(candidateBounds.minZ);
		int maxX = Mth.floor(candidateBounds.maxX);
		int maxZ = Mth.floor(candidateBounds.maxZ);

		// Jeśli wioska została zepchnięta z lodowca, pilnujemy, by żaden jej element nie wyszedł poza ±7 chunków
		// od oryginalnego chunka właściciela (gwarantuje spójność z 8-chunkowym oknem STRUCTURE_REFERENCES).
		if (ctx.relocated && isOutsideSafeReferenceRange(ctx, minX, minZ, maxX, maxZ)) {
			return true;
		}

		// Odrzuca każdy niepodziemny element Jigsaw, którego poszerzony obrys nachodzi na zalaną kolumnę jeziora/rzeki.
		// Ustawienie ignoreTopLimit=true zapobiega zarówno spływaniu dróg TERRAIN_MATCHING do jeziora, jak i
		// stawianiu sztywnych domów (RIGID) na wysokich słupach fundamentowych Beardifiera w wodzie.
		if (isBoxFlooded(ctx, minX, minY, minZ, maxX, maxY, maxZ, 2, 2.5, true, false)) {
			return true;
		}
		// Blokuje także wchodzenie budynków i dróg potomnych z powrotem na gruby lód lodowca SIA lub torosy
		return isBoxOnGlacier(ctx, minX, minY, minZ, maxX, maxY, maxZ, 2, GLACIER_JIGSAW_MIN_THICKNESS, false);
	}

	/**
	 * Wykonuje końcową walidację wszystkich elementów złożonego {@link StructureStart},
	 * wychwytując zalane części, kolizje z grubym lodem lodowca oraz wyjście poza okno referencji po relokacji.
	 */
	public static boolean isStructureStartFlooded(Structure structure, StructureStart start) {
		ActiveContext ctx = ACTIVE_CONTEXT.get();
		if (ctx == null) {
			return false;
		}
		boolean structureSnapsToSurface = structure instanceof SinglePieceStructure
				|| structure instanceof IglooStructure;
		BoundingBox totalBox = start.getBoundingBox();
		if (!structureSnapsToSurface && totalBox.maxY() < MIN_OUTFLOW_WATER_Y) {
			return false;
		}

		// Ochrona granic chunków dla struktur przesuniętych z lodowca: cały StructureStart musi zmieścić się w ±7 chunkach
		if (ctx.relocated && isOutsideSafeReferenceRange(
				ctx, totalBox.minX(), totalBox.minZ(), totalBox.maxX(), totalBox.maxZ())) {
			logRejection("relocated-bounds", structure, totalBox.getCenter().getX(), totalBox.minY(), totalBox.getCenter().getZ());
			return true;
		}

		// Przegląd wszystkich składowych elementów struktury z uwzględnieniem ich sposobu dopasowania do terenu
		List<StructurePiece> pieces = start.getPieces();
		boolean isJigsaw = structure instanceof JigsawStructure;
		for (int i = 0, n = pieces.size(); i < n; i++) {
			StructurePiece piece = pieces.get(i);
			BoundingBox pb = piece.getBoundingBox();
			boolean terrainMatching = piece instanceof PoolElementStructurePiece poolPiece
					&& poolPiece.getElement().getProjection() == StructureTemplatePool.Projection.TERRAIN_MATCHING;
			boolean snapsToSurface = structureSnapsToSurface
					|| terrainMatching
					|| piece instanceof ScatteredFeaturePiece;
			if (!snapsToSurface && pb.maxY() < MIN_OUTFLOW_WATER_Y) {
				continue;
			}
			// Elementy potomne struktur Jigsaw zostały już odfiltrowane z marginesem pad=2 / margin=2.5 w JigsawPlacerMixin;
			// tutaj stosujemy nieco ciaśniejsze pad=1 / margin=2.0, aby nie odrzucać zdrowych wiosek nadbrzeżnych,
			// a jednocześnie nadal wychwytywać własne placery modów oraz zalane elementy startowe.
			int padXZ = (isJigsaw && i > 0) ? 1 : 2;
			double shoreMargin = (isJigsaw && i > 0) ? 2.0 : 2.5;
			if (isBoxFlooded(ctx, pb.minX(), pb.minY(), pb.minZ(), pb.maxX(), pb.maxY(), pb.maxZ(), padXZ, shoreMargin, snapsToSurface, snapsToSurface)) {
				logRejection("pieces", structure, totalBox.getCenter().getX(), pb.minY(), totalBox.getCenter().getZ());
				return true;
			}
			// Końcowa siatka bezpieczeństwa przed grubym lodem (cienkie obrzeża < 2,5 bloku wygładzi maska w SiaGlacierField)
			if (isBoxOnGlacier(ctx, pb.minX(), pb.minY(), pb.minZ(), pb.maxX(), pb.maxY(), pb.maxZ(), padXZ, GLACIER_PIECE_MIN_THICKNESS, snapsToSurface)) {
				logRejection("glacier-pieces", structure, totalBox.getCenter().getX(), pb.minY(), totalBox.getCenter().getZ());
				return true;
			}
		}
		return false;
	}

	/**
	 * Zwraca maksymalny bezpieczny promień relokacji (w chunkach) w zależności od wielkości struktury,
	 * tak aby przeniesiona struktura zawsze mieściła się wewnątrz 8-chunkowego okna {@code STRUCTURE_REFERENCES}.
	 */
	private static int getMaxGlacierRelocationChunks(Structure structure) {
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
	 * Sprawdza, czy teren wokół kandydata {@code (centerX, centerZ)} jest wystarczająco łagodny,
	 * aby nie spychać struktur na pionowe klify lub strome ściany kanionów.
	 */
	private static boolean isTerrainFlatEnoughForStructure(
			FastHeightSampler heightSampler,
			Structure structure,
			int centerX,
			int centerZ,
			int centerY,
			int seaLevel,
			boolean undergroundStep
	) {
		int slopeRadius = structure instanceof WoodlandMansionStructure ? 16
				: (structure instanceof JigsawStructure ? 10 : 8);
		int maxSlope = (undergroundStep || structure instanceof JigsawStructure || structure instanceof WoodlandMansionStructure)
				? 14
				: 10;

		int hE = heightSampler.sampleHeight(centerX + slopeRadius, centerZ);
		int hW = heightSampler.sampleHeight(centerX - slopeRadius, centerZ);
		int hS = heightSampler.sampleHeight(centerX, centerZ + slopeRadius);
		int hN = heightSampler.sampleHeight(centerX, centerZ - slopeRadius);

		int minH = Math.min(centerY, Math.min(Math.min(hE, hW), Math.min(hS, hN)));
		int maxH = Math.max(centerY, Math.max(Math.max(hE, hW), Math.max(hS, hN)));
		if (!undergroundStep && minH < seaLevel - 1) {
			return false;
		}
		return (maxH - minH) <= maxSlope;
	}

	/**
	 * Sprawdza, czy prostokąt {@code [minX..maxX] x [minZ..maxZ]} wychodzi poza bezpieczny margines
	 * {@link #SAFE_STRUCTURE_REF_MARGIN_CHUNKS} chunków wokół oryginalnego chunka właściciela.
	 */
	private static boolean isOutsideSafeReferenceRange(ActiveContext ctx, int minX, int minZ, int maxX, int maxZ) {
		int minAllowedX = (ctx.originChunkX - SAFE_STRUCTURE_REF_MARGIN_CHUNKS) << 4;
		int maxAllowedX = ((ctx.originChunkX + SAFE_STRUCTURE_REF_MARGIN_CHUNKS) << 4) + 15;
		int minAllowedZ = (ctx.originChunkZ - SAFE_STRUCTURE_REF_MARGIN_CHUNKS) << 4;
		int maxAllowedZ = ((ctx.originChunkZ + SAFE_STRUCTURE_REF_MARGIN_CHUNKS) << 4) + 15;
		return minX < minAllowedX || maxX > maxAllowedX || minZ < minAllowedZ || maxZ > maxAllowedZ;
	}

	/**
	 * Sprawdza, czy podany prostopadłościan (poszerzony o {@code padXZ} w płaszczyźnie XZ) koliduje z lodowcem SIA
	 * (o miąższości co najmniej {@code minSiaThickness}) albo z lodowymi torosami {@link BasinGlacierSystem}.
	 */
	private static boolean isBoxOnGlacier(
			ActiveContext ctx,
			int minX,
			int minY,
			int minZ,
			int maxX,
			int maxY,
			int maxZ,
			int padXZ,
			float minSiaThickness,
			boolean ignoreVertical
	) {
		if (!ignoreVertical && maxY < MIN_OUTFLOW_WATER_Y) {
			return false;
		}
		int x0 = minX - padXZ;
		int x1 = maxX + padXZ;
		int z0 = minZ - padXZ;
		int z1 = maxZ + padXZ;

		int macroSize = ctx.regionContext.profile().macroSize;
		int minMx = Math.floorDiv(x0, macroSize);
		int maxMx = Math.floorDiv(x1, macroSize);
		int minMz = Math.floorDiv(z0, macroSize);
		int maxMz = Math.floorDiv(z1, macroSize);

		for (int mx = minMx; mx <= maxMx; mx++) {
			int macroMinX = mx * macroSize;
			int macroMaxX = macroMinX + macroSize - 1;
			int gx0 = Math.max(x0, macroMinX);
			int gx1 = Math.min(x1, macroMaxX);
			for (int mz = minMz; mz <= maxMz; mz++) {
				MacroRegion macro = ctx.getMacro(mx, mz);
				int macroMinZ = mz * macroSize;
				int macroMaxZ = macroMinZ + macroSize - 1;
				int gz0 = Math.max(z0, macroMinZ);
				int gz1 = Math.min(z1, macroMaxZ);

				// 1. Sprawdzenie zunifikowanego pola alpejskich lodowców 2D SIA
				SiaGlacierField sia = macro.siaGlacier;
				if (sia != null && !sia.isEmpty()
						&& sia.hasGlacierIceInBox(gx0, gx1, gz0, gz1, minY, maxY, minSiaThickness, ignoreVertical)) {
					return true;
				}

				// 2. Sprawdzenie brzegowych torosów lodowych (ICE_SHOVE_PLAINS) powiązanych z jeziorami
				BasinGlacierSystem.BasinGlacierPlan[] lakeGlaciers = macro.lakeGlaciers;
				for (int i = 0; i < lakeGlaciers.length; i++) {
					BasinGlacierSystem.BasinGlacierPlan plan = lakeGlaciers[i];
					if (plan != null && plan.hasIceInBox(gx0, gx1, gz0, gz1, minY, maxY, ignoreVertical)) {
						return true;
					}
				}

				// 3. Sprawdzenie ewentualnych samodzielnych lodowców dolinnych
				BasinGlacierSystem.BasinGlacierPlan[] valleyGlaciers = macro.valleyGlaciers;
				for (int i = 0; i < valleyGlaciers.length; i++) {
					BasinGlacierSystem.BasinGlacierPlan plan = valleyGlaciers[i];
					if (plan != null && plan.hasIceInBox(gx0, gx1, gz0, gz1, minY, maxY, ignoreVertical)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/**
	 * Zwraca poziomy promień wstępnej kontroli punktu startowego dopasowany do rozmiaru struktury.
	 */
	private static int getStartCheckRadius(Structure structure) {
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
	 * Sprawdza, czy podany prostopadłościan (opcjonalnie poszerzony o {@code padXZ} w płaszczyźnie XZ)
	 * przecina zalany obszar dowolnego jeziora lub rzeki odpływowej w obejmowanych komórkach siatki.
	 */
	private static boolean isBoxFlooded(
			ActiveContext ctx,
			int minX,
			int minY,
			int minZ,
			int maxX,
			int maxY,
			int maxZ,
			int padXZ,
			double shoreHeightMargin,
			boolean ignoreTopLimit,
			boolean snapsToSurface
	) {
		if (!snapsToSurface && maxY < MIN_OUTFLOW_WATER_Y) {
			return false;
		}
		int x0 = minX - padXZ;
		int x1 = maxX + padXZ;
		int z0 = minZ - padXZ;
		int z1 = maxZ + padXZ;

		// Wyznaczenie zakresu komórek siatki wodnej pokrywających badany prostokąt
		int gridSize = ctx.profile.gridSize;
		int minGx = Math.floorDiv(x0, gridSize);
		int maxGx = Math.floorDiv(x1, gridSize);
		int minGz = Math.floorDiv(z0, gridSize);
		int maxGz = Math.floorDiv(z1, gridSize);

		for (int gx = minGx; gx <= maxGx; gx++) {
			int gridMinX = gx * gridSize;
			int gridMaxX = gridMinX + gridSize - 1;
			int gx0 = Math.max(x0, gridMinX);
			int gx1 = Math.min(x1, gridMaxX);
			for (int gz = minGz; gz <= maxGz; gz++) {
				MacroRegion macro = ctx.getMacro(gx, gz);
				AlpineTarnFeature.ResolvedGridWaterworks ww = macro.lakeWaterworks;
				AlpineTarnFeature.LakeBasinData[] lakes = ww.lakes();
				OutflowRiverSystem.OutflowRiverData[] rivers = RegionProfile.ENABLE_RIVERS ? ww.rivers() : OutflowRiverSystem.EMPTY_RIVERS;
				RegionalRiverSystem.RegionalRiver[] regionalRivers = RegionProfile.ENABLE_RIVERS ? macro.regionalRivers : RegionalRiverSystem.EMPTY_RIVERS;
				SiaGlacierField sia = macro.siaGlacier;
				boolean hasImpounded = sia != null && sia.hasImpoundedLakes();
				if (lakes.length == 0 && rivers.length == 0 && regionalRivers.length == 0 && !hasImpounded) {
					continue;
				}
				int gridMinZ = gz * gridSize;
				int gridMaxZ = gridMinZ + gridSize - 1;
				int gz0 = Math.max(z0, gridMinZ);
				int gz1 = Math.min(z1, gridMaxZ);

				// Weryfikacja kolizji z jeziorami spiętrzonymi przez zapory lodowcowe SIA
				if (hasImpounded && sia.hasImpoundedWaterInBox(gx0, gx1, gz0, gz1, minY, maxY, snapsToSurface || ignoreTopLimit)) {
					return true;
				}

				// Weryfikacja kolizji z jeziorami w bieżącej komórce siatki
				for (int i = 0; i < lakes.length; i++) {
					AlpineTarnFeature.LakeBasinData lake = lakes[i];
					if (gx1 < lake.minBlockX || gx0 > lake.maxBlockX || gz1 < lake.minBlockZ || gz0 > lake.maxBlockZ) {
						continue;
					}
					if (!snapsToSurface && (maxY < lake.minBasinY - 4 || (!ignoreTopLimit && minY > lake.waterLevel + 8))) {
						continue;
					}
					int lx0 = Math.max(gx0, lake.minBlockX);
					int lx1 = Math.min(gx1, lake.maxBlockX);
					int lz0 = Math.max(gz0, lake.minBlockZ);
					int lz1 = Math.min(gz1, lake.maxBlockZ);
					int step = Math.min(4, 1 << lake.cellShift);
					if (sampleLakeFloods(lake, lx0, lx1, lz0, lz1, step, minY, maxY, shoreHeightMargin, ignoreTopLimit, snapsToSurface)) {
						return true;
					}
				}

				// Weryfikacja kolizji z rzekami odpływowymi w bieżącej komórce siatki
				for (int i = 0; i < rivers.length; i++) {
					OutflowRiverSystem.OutflowRiverData river = rivers[i];
					if (!river.intersectsBox(gx0, gx1, gz0, gz1)) {
						continue;
					}
					int rx0 = Math.max(gx0, river.minBlockX);
					int rx1 = Math.min(gx1, river.maxBlockX);
					int rz0 = Math.max(gz0, river.minBlockZ);
					int rz1 = Math.min(gz1, river.maxBlockZ);
					if (sampleRiverFloods(river, rx0, rx1, rz0, rz1, minY, maxY, ignoreTopLimit, snapsToSurface)) {
						return true;
					}
				}

				// Weryfikacja kolizji z rzekami regionalnymi i przybrzeżnymi meandrami
				for (int i = 0; i < regionalRivers.length; i++) {
					RegionalRiverSystem.RegionalRiver rRiver = regionalRivers[i];
					if (!rRiver.intersectsBox(gx0, gx1, gz0, gz1)) {
						continue;
					}
					int rx0 = Math.max(gx0, rRiver.minBlockX);
					int rx1 = Math.min(gx1, rRiver.maxBlockX);
					int rz0 = Math.max(gz0, rRiver.minBlockZ);
					int rz1 = Math.min(gz1, rRiver.maxBlockZ);
					int checkMinY = (snapsToSurface || ignoreTopLimit) ? -512 : minY;
					int checkMaxY = (snapsToSurface || ignoreTopLimit) ? 512 : maxY;
					for (int wx = rx0; ; wx += 4) {
						if (wx > rx1) wx = rx1;
						for (int wz = rz0; ; wz += 4) {
							if (wz > rz1) wz = rz1;
							if (rRiver.floodsVerticalRangeAt(wx, wz, checkMinY, checkMaxY)) {
								return true;
							}
							if (wz == rz1) break;
						}
						if (wx == rx1) break;
					}
				}
			}
		}
		return false;
	}

	/**
	 * Próbkuje prostokątny obszar co {@code step} bloków (włącznie z krawędziami {@code x1} i {@code z1}),
	 * sprawdzając, czy jezioro zalewa podany zakres pionowy.
	 */
	private static boolean sampleLakeFloods(
			AlpineTarnFeature.LakeBasinData lake,
			int x0,
			int x1,
			int z0,
			int z1,
			int step,
			int minY,
			int maxY,
			double shoreHeightMargin,
			boolean ignoreTopLimit,
			boolean snapsToSurface
	) {
		for (int x = x0; ; x += step) {
			if (x > x1) {
				x = x1;
			}
			for (int z = z0; ; z += step) {
				if (z > z1) {
					z = z1;
				}
				if (lake.floodsVerticalRangeAt(x, z, minY, maxY, shoreHeightMargin, ignoreTopLimit, snapsToSurface)) {
					return true;
				}
				if (z == z1) {
					break;
				}
			}
			if (x == x1) {
				break;
			}
		}
		return false;
	}

	/**
	 * Próbkuje prostokątny obszar co 3 bloki (włącznie z krawędziami {@code x1} i {@code z1}),
	 * sprawdzając, czy rzeka odpływowa lub jej kocioł eworsyjny zalewa podany zakres pionowy.
	 */
	private static boolean sampleRiverFloods(
			OutflowRiverSystem.OutflowRiverData river,
			int x0,
			int x1,
			int z0,
			int z1,
			int minY,
			int maxY,
			boolean ignoreTopLimit,
			boolean snapsToSurface
	) {
		for (int x = x0; ; x += 3) {
			if (x > x1) {
				x = x1;
			}
			for (int z = z0; ; z += 3) {
				if (z > z1) {
					z = z1;
				}
				if (river.floodsVerticalRangeAt(x, z, minY, maxY, ignoreTopLimit, snapsToSurface)) {
					return true;
				}
				if (z == z1) {
					break;
				}
			}
			if (x == x1) {
				break;
			}
		}
		return false;
	}

	/**
	 * Loguje maksymalnie 5 pierwszych przypadków zablokowania zalanej struktury w celach diagnostycznych.
	 */
	private static void logRejection(String stage, Structure structure, int x, int y, int z) {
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
	private static void logRelocation(Structure structure, int origCx, int origCz, int newX, int newY, int newZ) {
		if (LOGGED_RELOCATIONS.get() < 5 && LOGGED_RELOCATIONS.getAndIncrement() < 5) {
			Outflow.LOGGER.info(
					"[Outflow] Relocated {} off glacier from chunk ({}, {}) to ({}, {}, {}).",
					structure.getClass().getSimpleName(), origCx, origCz, newX, newY, newZ
			);
		}
	}
}
