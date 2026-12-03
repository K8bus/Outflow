package com.k8bus.outflow.worldgen.feature;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.region.RiverGeometry;
import com.k8bus.outflow.worldgen.region.SiaGlacierField;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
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
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Optymalne, organiczne rzeki odpływowe podążające dolinami, wodospady klifowe oraz kotły eworsyjne u ich podnóża.
 *
 * <p>Każde jezioro uruchamia ograniczone hydrologiczne wyszukiwanie najmniejszego kosztu (celowane A* z karą
 * za zmianę kierunku eliminującą schodkowanie kraty) z całego swojego obrzeża, szukając najłagodniejszej naturalnej
 * drogi doliną do niższego jeziora albo poziomu morza / waniliowej rzeki (Y <= 63). Wyznaczona oś podlega
 * zabezpieczonej terenowo relaksacji, gładkim meandrom (tłumionym w sposób ciągły przy zboczach), gęstemu
 * próbkowaniu krzywą dośrodkową Catmull-Rom (~2,5 b) oraz difeomorficznemu domain warpingowi podczas rzeźbienia.
 */
public final class OutflowRiverSystem {
	/** Poziom pierwszego bloku powietrza nad oceanem (próg wysokości {@link FastHeightSampler#sampleHeight}). */
	private static final int SEA_LEVEL_SURFACE = 63;
	/** Inkluzywna wysokość Y najwyższego bloku wody oceanu (w Minecraft 62, nie 63!). */
	private static final int OCEAN_WATER_Y = SEA_LEVEL_SURFACE - 1;

	/** Domyślny stan bloku powietrza używany przy oczyszczaniu koryta i przestrzeni nad wodą. */
	private static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	/** Domyślny stan bloku wody wypełniającej koryto, wodospady i kotły. */
	private static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	/** Domyślny stan bloku kamienia używany jako podstawowa skała podłoża. */
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	/** Domyślny stan bruku do obudowy brzegów i dna przy wodospadach. */
	private static final BlockState COBBLESTONE_STATE = Blocks.COBBLESTONE.defaultBlockState();
	/** Domyślny stan zamszonego bruku stosowany w wilgotnym otoczeniu wodospadów. */
	private static final BlockState MOSSY_COBBLESTONE_STATE = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
	/** Domyślny stan żwiru na dnie i na samej linii brzegowej. */
	private static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	/** Domyślny stan ziemi jako zapasowe podłoże brzegu. */
	private static final BlockState DIRT_STATE = Blocks.DIRT.defaultBlockState();
	/** Domyślny stan warstwy śniegu odtwarzanej na zaśnieżonych brzegach. */
	private static final BlockState SNOW_LAYER_STATE = Blocks.SNOW.defaultBlockState();
	/** Domyślny stan trawy morskiej umieszczanej losowo w głębszych korytach. */
	private static final BlockState SEAGRASS_STATE = Blocks.SEAGRASS.defaultBlockState();
	/** Domyślny stan niebieskiego lodu dla nadlodowcowych koryt i sklepień tuneli w lodowcu. */
	private static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();

	// 8-spójne sąsiedztwo zapewniające naturalne prowadzenie dolin po przekątnych
	/** Przesunięcia po osi X dla 8 kierunków przeszukiwania. */
	private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	/** Przesunięcia po osi Z dla 8 kierunków przeszukiwania. */
	private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
	/** Koszty kroków (1 dla osi głównych, sqrt(2) dla przekątnych). */
	private static final float[] STEP_COST8 = {1.0f, 1.0f, 1.0f, 1.0f, 1.4142f, 1.4142f, 1.4142f, 1.4142f};

	/** Pusta tablica rzek współdzielona przez komórki siatki bez rzek odpływowych. */
	public static final OutflowRiverData[] EMPTY_RIVERS = new OutflowRiverData[0];

	/**
	 * Klucz pamięci podręcznej identyfikujący jednoznacznie rzekę odpływową danego jeziora.
	 */
	private record RiverCacheKey(long seed, int lakeStartX, int lakeStartZ, AlpineTarnFeature.BasinProfile profile) {
	}

	// Globalny cache single-flight na jezioro: optymalny odpływ każdego jeziora obliczany jest co najwyżej raz
	private static final Cache<RiverCacheKey, CompletableFuture<OutflowRiverData>> RIVER_CACHE = CacheBuilder.newBuilder()
			.maximumSize(4096L)
			.concurrencyLevel(32)
			.build();

	/** Czyści pamięć podręczną wyznaczonych rzek odpływowych (np. przy przełączaniu flagi rzek lub zmianie świata). */
	public static void clearCache() {
		RIVER_CACHE.invalidateAll();
	}

	// Wartość strażnicza zapisywana w CompletableFuture, gdy jezioro nie ma naturalnej trasy odpływu
	private static final OutflowRiverData NO_RIVER = new OutflowRiverData(
			0, 0, 0,
			new float[0], new float[0], new float[0], new int[0], new float[0], new float[0], new boolean[0],
			new PlungePool[0],
			0, -1, 0, -1, 0
	);

	/**
	 * Parametry kotła eworsyjnego (basenu uderzeniowego) tworzonego u podnóża wysokiego wodospadu.
	 */
	public static final class PlungePool {
		/** Współrzędna X środka kotła w blokach świata. */
		public final int centerX;
		/** Współrzędna Z środka kotła w blokach świata. */
		public final int centerZ;
		/** Poziom lustra wody w kotle. */
		public final int waterY;
		/** Promień lustra wody kotła w blokach. */
		public final float radius;
		/** Maksymalna głębokość kotła poniżej poziomu wody. */
		public final int depth;

		/** Tworzy opis kotła eworsyjnego o podanym położeniu, poziomie wody, promieniu i głębokości. */
		PlungePool(int centerX, int centerZ, int waterY, float radius, int depth) {
			this.centerX = centerX;
			this.centerZ = centerZ;
			this.waterY = waterY;
			this.radius = radius;
			this.depth = depth;
		}
	}

	/**
	 * Kompletny, niezmienny opis wyznaczonej rzeki odpływowej w przestrzeni świata:
	 * gęsto próbkowana krzywa Catmull-Rom ({@code float[]}), ciągły profil wysokości lustra wody,
	 * zmienna półszerokość, gładka krzywizna zakrętów, znaczniki wodospadów, kotły eworsyjne oraz obwiednia 2D.
	 */
	public static final class OutflowRiverData {
		/** Współrzędna X najgłębszego punktu (identyfikatora) jeziora źródłowego. */
		public final int sourceLakeStartX;
		/** Współrzędna Z najgłębszego punktu (identyfikatora) jeziora źródłowego. */
		public final int sourceLakeStartZ;
		/** Poziom lustra wody jeziora źródłowego. */
		public final int sourceWaterLevel;
		/** Podpikselowe współrzędne X kolejnych węzłów krzywej Catmull-Rom (~2,5 b odstępu). */
		public final float[] nodeX;
		/** Podpikselowe współrzędne Z kolejnych węzłów krzywej Catmull-Rom (~2,5 b odstępu). */
		public final float[] nodeZ;
		/** Ciągły, monotonicznie nierosnący profil wysokości lustra wody (do organicznych bystrzy). */
		public final float[] waterYFloat;
		/** Całkowite, monotonicznie nierosnące poziomy lustra wody Y w kolejnych węzłach trasy. */
		public final int[] waterY;
		/** Półszerokość koryta wodnego w blokach dla każdego węzła trasy. */
		public final float[] halfWidth;
		/** Gładka, znakowana krzywizna zakrętu ({@code [-1..1]}) do naturalnej asymetrii głębokości nurtu. */
		public final float[] curvature;
		/** Flagi określające, czy dany segment między węzłami {@code i} i {@code i + 1} jest wodospadem. */
		public final boolean[] segWaterfall;
		/** Tablica kotłów eworsyjnych utworzonych u podnóża wykrytych wodospadów. */
		public final PlungePool[] pools;
		/** Minimalna współrzędna X obwiedni rzeki wraz z marginesem brzegów i kotłów. */
		public final int minBlockX;
		/** Maksymalna współrzędna X obwiedni rzeki wraz z marginesem brzegów i kotłów. */
		public final int maxBlockX;
		/** Minimalna współrzędna Z obwiedni rzeki wraz z marginesem brzegów i kotłów. */
		public final int minBlockZ;
		/** Maksymalna współrzędna Z obwiedni rzeki wraz z marginesem brzegów i kotłów. */
		public final int maxBlockZ;
		/** Łączna liczba wysokich wodospadów (>= 4 bloki spadku) wzdłuż tej rzeki. */
		public final int waterfallCount;
		/** Stała bezpieczna skala domain warpingu dla tej rzeki (gwarancja difeomorfizmu). */
		final float warpScale;

		/** Tworzy obiekt danych rzeki odpływowej na podstawie wyliczonej geometrii i statystyk. */
		OutflowRiverData(
				int sourceLakeStartX,
				int sourceLakeStartZ,
				int sourceWaterLevel,
				float[] nodeX,
				float[] nodeZ,
				float[] waterYFloat,
				int[] waterY,
				float[] halfWidth,
				float[] curvature,
				boolean[] segWaterfall,
				PlungePool[] pools,
				int minBlockX,
				int maxBlockX,
				int minBlockZ,
				int maxBlockZ,
				int waterfallCount
		) {
			this.sourceLakeStartX = sourceLakeStartX;
			this.sourceLakeStartZ = sourceLakeStartZ;
			this.sourceWaterLevel = sourceWaterLevel;
			this.nodeX = nodeX;
			this.nodeZ = nodeZ;
			this.waterYFloat = waterYFloat;
			this.waterY = waterY;
			this.halfWidth = halfWidth;
			this.curvature = curvature;
			this.segWaterfall = segWaterfall;
			this.pools = pools;
			this.minBlockX = minBlockX;
			this.maxBlockX = maxBlockX;
			this.minBlockZ = minBlockZ;
			this.maxBlockZ = maxBlockZ;
			this.waterfallCount = waterfallCount;
			float meanHw = 2.0f;
			if (halfWidth.length > 0) {
				float sum = 0.0f;
				for (float hw : halfWidth) {
					sum += hw;
				}
				meanHw = sum / halfWidth.length;
			}
			this.warpScale = Math.min(2.2f, RiverGeometry.warpScaleForWidth(meanHw));
		}

		/** Zwraca {@code true}, jeśli rzeka nie ma co najmniej dwóch węzłów (np. strażnik {@link #NO_RIVER}). */
		public boolean isEmpty() {
			return nodeX.length < 2;
		}

		/** Sprawdza, czy obwiednia 2D rzeki przecina się z podanym prostokątem w płaszczyźnie XZ. */
		public boolean intersectsBox(int boxMinX, int boxMaxX, int boxMinZ, int boxMaxZ) {
			return !isEmpty()
					&& maxBlockX >= boxMinX && minBlockX <= boxMaxX
					&& maxBlockZ >= boxMinZ && minBlockZ <= boxMaxZ;
		}

		/** Sprawdza, czy obwiednia rzeki przecina chunk o minimalnych współrzędnych {@code (chunkMinX, chunkMinZ)}. */
		public boolean intersectsChunk(int chunkMinX, int chunkMinZ) {
			return intersectsBox(chunkMinX, chunkMinX + 15, chunkMinZ, chunkMinZ + 15);
		}

		/**
		 * Sprawdza, czy w kolumnie {@code (wx, wz)} koryto rzeki lub kocioł eworsyjny zalewa
		 * przedział wysokości {@code [boxMinY, boxMaxY]} (wykorzystywane m.in. przez {@link LakeStructureGuard}).
		 */
		public boolean floodsVerticalRangeAt(int wx, int wz, int boxMinY, int boxMaxY, boolean ignoreTopLimit, boolean snapsToSurface) {
			if (isEmpty() || wx < minBlockX || wx > maxBlockX || wz < minBlockZ || wz > maxBlockZ) {
				return false;
			}
			// Najpierw test bliskości wobec kotłów eworsyjnych
			for (int p = 0; p < pools.length; p++) {
				PlungePool pool = pools[p];
				double dx = wx - pool.centerX;
				double dz = wz - pool.centerZ;
				double reach = pool.radius + 3.5;
				if (dx * dx + dz * dz <= reach * reach) {
					if (snapsToSurface || (boxMaxY >= pool.waterY - pool.depth - 2 && (ignoreTopLimit || boxMinY <= pool.waterY + 6))) {
						return true;
					}
				}
			}
			// Następnie test odległości punktu (wx, wz) od każdego odcinka krzywej koryta (z marginesem na domain warp)
			int nodeCount = nodeX.length;
			for (int i = 0; i < nodeCount - 1; i++) {
				float x0 = nodeX[i];
				float z0 = nodeZ[i];
				float x1 = nodeX[i + 1];
				float z1 = nodeZ[i + 1];
				float maxHW = Math.max(halfWidth[i], halfWidth[i + 1]) + warpScale + 3.0f;
				if (wx < Math.min(x0, x1) - maxHW || wx > Math.max(x0, x1) + maxHW
						|| wz < Math.min(z0, z1) - maxHW || wz > Math.max(z0, z1) + maxHW) {
					continue;
				}
				double dx = x1 - x0;
				double dz = z1 - z0;
				double lenSq = dx * dx + dz * dz;
				double t = lenSq > 1.0e-6 ? ((wx - x0) * dx + (wz - z0) * dz) / lenSq : 0.0;
				if (t < 0.0) {
					t = 0.0;
				} else if (t > 1.0) {
					t = 1.0;
				}
				double px = x0 + dx * t;
				double pz = z0 + dz * t;
				double dist = Math.hypot(wx - px, wz - pz);
				double hw = halfWidth[i] + (halfWidth[i + 1] - halfWidth[i]) * t;
				if (dist <= hw + warpScale + 2.5) {
					int segWaterY = (int) Math.round(waterYFloat[i] + (waterYFloat[i + 1] - waterYFloat[i]) * t);
					if (snapsToSurface || (boxMaxY >= segWaterY - 4 && (ignoreTopLimit || boxMinY <= segWaterY + 6))) {
						return true;
					}
				}
			}
			return false;
		}
	}

	/**
	 * Lekki binarny kopiec minimalny (float -> int) bez boksowania obiektów,
	 * wykorzystywany jako kolejka priorytetowa w algorytmie A*.
	 */
	private static final class MinFloatHeap {
		private float[] keys;
		private int[] values;
		int size;

		MinFloatHeap(int initialCapacity) {
			this.keys = new float[initialCapacity];
			this.values = new int[initialCapacity];
		}

		void push(float key, int value) {
			int i = size++;
			if (i == keys.length) {
				int newCap = keys.length * 2;
				keys = Arrays.copyOf(keys, newCap);
				values = Arrays.copyOf(values, newCap);
			}
			while (i > 0) {
				int p = (i - 1) >>> 1;
				if (keys[p] <= key) {
					break;
				}
				keys[i] = keys[p];
				values[i] = values[p];
				i = p;
			}
			keys[i] = key;
			values[i] = value;
		}

		int popValue() {
			int result = values[0];
			int n = --size;
			if (n > 0) {
				float key = keys[n];
				int val = values[n];
				int i = 0;
				int half = n >>> 1;
				while (i < half) {
					int c = (i << 1) + 1;
					int r = c + 1;
					if (r < n && keys[r] < keys[c]) {
						c = r;
					}
					if (key <= keys[c]) {
						break;
					}
					keys[i] = keys[c];
					values[i] = values[c];
					i = c;
				}
				keys[i] = key;
				values[i] = val;
			}
			return result;
		}
	}

	/** Prywatny konstruktor — klasa narzędziowa zawierająca wyłącznie metody statyczne. */
	private OutflowRiverSystem() {
	}

	/**
	 * Pobiera z globalnej pamięci podręcznej lub jednorazowo (wzorzec single-flight) wyznacza
	 * optymalną rzekę odpływową dla podanego jeziora. Zwraca {@code null}, jeśli jezioro leży zbyt nisko,
	 * nie wylosowało odpływu albo nie istnieje naturalna trasa spływu.
	 */
	static OutflowRiverData getOrComputeRiver(
			RegistryAccess registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long worldSeed,
			AlpineTarnFeature.LakeBasinData lake,
			AlpineTarnFeature.BasinProfile profile
	) {
		if (lake.waterLevel < OCEAN_WATER_Y + 2) {
			return null;
		}
		if (!shouldLakeHaveOutflow(worldSeed, lake, profile)) {
			return null;
		}

		RiverCacheKey key = new RiverCacheKey(worldSeed, lake.startX, lake.startZ, profile);
		CompletableFuture<OutflowRiverData> existing = RIVER_CACHE.getIfPresent(key);
		if (existing != null) {
			try {
				OutflowRiverData data = existing.join();
				return data == NO_RIVER ? null : data;
			} catch (Exception ignored) {
				return null;
			}
		}

		CompletableFuture<OutflowRiverData> created = new CompletableFuture<>();
		CompletableFuture<OutflowRiverData> racer = RIVER_CACHE.asMap().putIfAbsent(key, created);
		if (racer != null) {
			try {
				OutflowRiverData data = racer.join();
				return data == NO_RIVER ? null : data;
			} catch (Exception ignored) {
				return null;
			}
		}

		try {
			OutflowRiverData computed = findOptimalOutflowRiver(registryAccess, heightAccessor, chunkGenerator, randomState, worldSeed, lake, profile);
			OutflowRiverData stored = computed != null ? computed : NO_RIVER;
			created.complete(stored);
			return computed;
		} catch (Throwable t) {
			RIVER_CACHE.invalidate(key);
			created.completeExceptionally(t);
			Outflow.LOGGER.error("[Outflow] Failed finding optimal outflow river for lake ({}, {})", lake.startX, lake.startZ, t);
			return null;
		}
	}

	/**
	 * Deterministycznie rozstrzyga, czy dane jezioro powinno próbować wygenerować rzekę odpływową,
	 * z uwzględnieniem archetypu biomu, wielkości niecki i wysokości lustra wody.
	 */
	private static boolean shouldLakeHaveOutflow(
			long worldSeed,
			AlpineTarnFeature.LakeBasinData lake,
			AlpineTarnFeature.BasinProfile profile
	) {
		float chance = switch (lake.archetype) {
			case ALPINE -> 0.95f;
			case WETLAND_JUNGLE -> 0.80f;
			case TEMPERATE -> 0.72f;
			case TAIGA -> 0.65f;
			case TUNDRA -> 0.68f;
			case ARID -> lake.basinCellCount >= (profile == AlpineTarnFeature.BasinProfile.LITHOSPHERE ? 320 : 200) ? 0.35f : 0.16f;
		};
		if (lake.waterLevel >= 105 && lake.archetype != AlpineTarnFeature.BiomeLakeArchetype.ARID) {
			chance = Math.max(chance, 0.96f);
		}
		return deterministicRiverRoll(worldSeed, lake.startX, lake.startZ) <= chance;
	}

	/**
	 * Wyznacza deterministyczną wartość pseudolosową z przedziału {@code [0, 1)} na podstawie
	 * ziarna świata oraz współrzędnych źródłowych jeziora (funkcja mieszająca SplitMix64).
	 */
	private static float deterministicRiverRoll(long worldSeed, int x, int z) {
		long h = (worldSeed ^ 0x517CC1B727220A95L)
				^ ((long) x * 0x9E3779B97F4A7C15L)
				^ ((long) z * 0x94D049BB133111EBL);
		h ^= h >>> 30;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 27;
		h *= 0x94D049BB133111EBL;
		h ^= h >>> 31;
		return ((h >>> 40) & 0xFFFFFFL) / (float) (1 << 24);
	}

	/**
	 * Uruchamia wieloźródłowe celowane A* z całego naturalnego obrzeża jeziora, aby znaleźć najłagodniejszą
	 * trasę dolinową do niższego jeziora w sąsiedztwie 3x3 lub do poziomu morza / waniliowej rzeki (Y <= 63).
	 * Następnie przekształca ścieżkę w organiczną krzywą Catmull-Rom z gładkimi meandrami.
	 */
	private static OutflowRiverData findOptimalOutflowRiver(
			RegistryAccess registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long worldSeed,
			AlpineTarnFeature.LakeBasinData lake,
			AlpineTarnFeature.BasinProfile profile
	) {
		boolean litho = profile == AlpineTarnFeature.BasinProfile.LITHOSPHERE;
		int cellShift = profile.cellShift; // 3 (komórki 8x8) w Lithosphere, 2 (komórki 4x4) w Vanilla
		int cellSize = profile.cellSize;

		int searchRadiusCells = Math.min(litho ? 120 : 114, (profile.gridSize - 48) >> cellShift);
		int side = searchRadiusCells * 2 + 1;
		int area = side * side;
		int originCx = (lake.startX >> cellShift) - searchRadiusCells;
		int originCz = (lake.startZ >> cellShift) - searchRadiusCells;

		int searchMinBlockX = originCx << cellShift;
		int searchMaxBlockX = ((originCx + side) << cellShift) - 1;
		int searchMinBlockZ = originCz << cellShift;
		int searchMaxBlockZ = ((originCz + side) << cellShift) - 1;

		int lakeGridX = Math.floorDiv(lake.startX, profile.gridSize);
		int lakeGridZ = Math.floorDiv(lake.startZ, profile.gridSize);
		List<AlpineTarnFeature.LakeBasinData> allRawLakes = new ArrayList<>(16);
		for (int gx = lakeGridX - 1; gx <= lakeGridX + 1; gx++) {
			for (int gz = lakeGridZ - 1; gz <= lakeGridZ + 1; gz++) {
				List<AlpineTarnFeature.LakeBasinData> raw = AlpineTarnFeature.getOrComputeRawGrid(
						registryAccess, heightAccessor, chunkGenerator, randomState, worldSeed, gx, gz, profile
				);
				if (!raw.isEmpty()) {
					allRawLakes.addAll(raw);
				}
			}
		}
		allRawLakes.sort(AlpineTarnFeature::compareLakePriority);
		List<AlpineTarnFeature.LakeBasinData> activeNeighborhoodLakes = new ArrayList<>(allRawLakes.size());
		for (int i = 0, n = allRawLakes.size(); i < n; i++) {
			AlpineTarnFeature.LakeBasinData cand = allRawLakes.get(i);
			boolean overlaps = false;
			for (int j = 0, m = activeNeighborhoodLakes.size(); j < m; j++) {
				AlpineTarnFeature.LakeBasinData ex = activeNeighborhoodLakes.get(j);
				int pad = AlpineTarnFeature.effectiveSpacingPad(cand, ex);
				if (cand.overlapsOrTouches(ex, pad)) {
					overlaps = true;
					break;
				}
			}
			if (!overlaps) {
				activeNeighborhoodLakes.add(cand);
			}
		}
		List<AlpineTarnFeature.LakeBasinData> targetLakes = new ArrayList<>(8);
		for (int i = 0, n = activeNeighborhoodLakes.size(); i < n; i++) {
			AlpineTarnFeature.LakeBasinData other = activeNeighborhoodLakes.get(i);
			if (other.waterLevel >= lake.waterLevel - 1) {
				continue;
			}
			if (other.startX == lake.startX && other.startZ == lake.startZ) {
				continue;
			}
			if (other.maxBlockX < searchMinBlockX || other.minBlockX > searchMaxBlockX
					|| other.maxBlockZ < searchMinBlockZ || other.minBlockZ > searchMaxBlockZ) {
				continue;
			}
			targetLakes.add(other);
		}

		FastHeightSampler sampler = FastHeightSampler.forCurrentThread(chunkGenerator, heightAccessor, randomState);
		BiomeResolver biomeResolver = chunkGenerator.getBiomeSource().createCachingResolver(randomState);

		int maxGoals = targetLakes.size() * 2 + 24;
		int[] goalCx = new int[maxGoals];
		int[] goalCz = new int[maxGoals];
		float[] goalWeight = new float[maxGoals];
		int goalCount = 0;
		for (int i = 0, n = targetLakes.size(); i < n; i++) {
			AlpineTarnFeature.LakeBasinData other = targetLakes.get(i);
			int midCx = ((other.minBlockX + other.maxBlockX) >> 1) >> cellShift;
			int midCz = ((other.minBlockZ + other.maxBlockZ) >> 1) >> cellShift;
			goalCx[goalCount] = midCx;
			goalCz[goalCount] = midCz;
			goalWeight[goalCount] = 0.92f;
			goalCount++;
			int stCx = other.startX >> cellShift;
			int stCz = other.startZ >> cellShift;
			if (stCx != midCx || stCz != midCz) {
				goalCx[goalCount] = stCx;
				goalCz[goalCount] = stCz;
				goalWeight[goalCount] = 0.95f;
				goalCount++;
			}
		}
		int scanStride = Math.max(4, 32 >> cellShift);
		int oceanRiverFound = 0;
		for (int lz = 2; lz < side - 2 && oceanRiverFound < 24; lz += scanStride) {
			int cz = originCz + lz;
			int bz = cz << cellShift;
			for (int lx = 2; lx < side - 2 && oceanRiverFound < 24; lx += scanStride) {
				int cx = originCx + lx;
				int bx = cx << cellShift;
				if (lake.containsBlock(bx, bz)) continue;
				Holder<Biome> b = biomeResolver.getNoiseBiome(bx >> 2, SEA_LEVEL_SURFACE >> 2, bz >> 2);
				boolean isOcean = b.is(BiomeTags.IS_OCEAN) || b.is(BiomeTags.IS_DEEP_OCEAN);
				boolean isVanillaRiver = b.is(Biomes.RIVER) || b.is(Biomes.FROZEN_RIVER);
				if (isOcean || isVanillaRiver) {
					int sh = sampler.sampleHeight(bx, bz);
					boolean hasRealSeaWater = !sampler.isSolid(bx, OCEAN_WATER_Y, bz) || sampler.samplePrelimHeight(bx, bz) <= OCEAN_WATER_Y - 1;
					if (sh <= SEA_LEVEL_SURFACE && hasRealSeaWater) {
						goalCx[goalCount] = cx;
						goalCz[goalCount] = cz;
						goalWeight[goalCount] = isVanillaRiver ? 0.98f : 1.04f;
						goalCount++;
						oceanRiverFound++;
					}
				}
			}
		}

		// Zakaz wspinania się pod górę, ale z tolerancją drobnych 1-2 blokowych nierówności dna doliny
		int maxRimStartCut = 3;
		int maxPostLipCuts = 4;
		int maxExpandedNodes = litho ? 20000 : 16000;

		float[] bestCost = new float[area];
		Arrays.fill(bestCost, Float.POSITIVE_INFINITY);
		boolean[] closed = new boolean[area];
		short[] cellHeight = new short[area];
		Arrays.fill(cellHeight, Short.MIN_VALUE);
		short[] nodeWaterY = new short[area];
		short[] cutCellsUsed = new short[area];
		short[] stepsFromRim = new short[area];
		byte[] inDir = new byte[area];
		Arrays.fill(inDir, (byte) -1);
		int[] parent = new int[area];
		Arrays.fill(parent, -1);

		MinFloatHeap heap = new MinFloatHeap(1024);

		int lakeGridW = lake.gridW;
		int lakeGridH = lake.gridH;
		byte[] inBasin = lake.inBasin;
		short[] cornerHeights = lake.cornerHeights;
		if (!lake.hasSpillPoint) {
			return null;
		}
		int spillCx = lake.spillX >> cellShift;
		int spillCz = lake.spillZ >> cellShift;
		float heuristicWeight = goalCount > 0 ? 0.56f : 0.0f;

		for (int gz = 0; gz < lakeGridH; gz++) {
			int row = gz * lakeGridW;
			for (int gx = 0; gx < lakeGridW; gx++) {
				int bIdx = row + gx;
				if (inBasin[bIdx] != 0) {
					continue;
				}
				int cx = lake.cellMinX + gx;
				int cz = lake.cellMinZ + gz;
				// Rzeka odpływowa może startować WYŁĄCZNIE z dokładnego punktu przelewu (spillover point) jeziora!
				if (cx != spillCx || cz != spillCz) {
					continue;
				}
				int inDx = 0;
				int inDz = 0;
				boolean adj = false;
				if (gx > 0 && inBasin[bIdx - 1] != 0) {
					inDx -= 1;
					adj = true;
				}
				if (gx + 1 < lakeGridW && inBasin[bIdx + 1] != 0) {
					inDx += 1;
					adj = true;
				}
				if (gz > 0 && inBasin[bIdx - lakeGridW] != 0) {
					inDz -= 1;
					adj = true;
				}
				if (gz + 1 < lakeGridH && inBasin[bIdx + lakeGridW] != 0) {
					inDz += 1;
					adj = true;
				}
				if (!adj || (inDx == 0 && inDz == 0)) {
					continue;
				}

				int rimH = cornerHeights[bIdx];
				int rimCut = Math.max(0, (rimH - 1) - lake.waterLevel);
				if (rimCut > maxRimStartCut + 2) {
					continue;
				}

				int lx = cx - originCx;
				int lz = cz - originCz;
				if (lx < 1 || lx >= side - 1 || lz < 1 || lz >= side - 1) {
					continue;
				}

				int idx = lz * side + lx;
				cellHeight[idx] = (short) rimH;
				float startCost = rimCut * rimCut * 6.0f + rimCut * 3.0f;
				if (startCost < bestCost[idx]) {
					bestCost[idx] = startCost;
					nodeWaterY[idx] = (short) lake.waterLevel;
					cutCellsUsed[idx] = 0;
					stepsFromRim[idx] = 0;
					inDir[idx] = -1;
					int anchorLx = lx + Integer.signum(inDx);
					int anchorLz = lz + Integer.signum(inDz);
					parent[idx] = -(anchorLz * side + anchorLx + 2);
					float h = heuristicWeight > 0.0f
							? computeGoalHeuristic(cx, cz, goalCx, goalCz, goalWeight, goalCount) * heuristicWeight
							: 0.0f;
					heap.push(startCost + h, idx);
				}
			}
		}

		if (heap.size == 0) {
			return null;
		}

		int targetIdx = -1;
		int targetWaterLevel = OCEAN_WATER_Y;
		AlpineTarnFeature.LakeBasinData reachedLake = null;
		int expanded = 0;

		while (heap.size > 0 && expanded < maxExpandedNodes) {
			int uIdx = heap.popValue();
			if (closed[uIdx]) {
				continue;
			}
			closed[uIdx] = true;
			float curCost = bestCost[uIdx];
			expanded++;

			int ulx = uIdx % side;
			int ulz = uIdx / side;
			int uCx = originCx + ulx;
			int uCz = originCz + ulz;
			int uWaterY = nodeWaterY[uIdx];
			int uCuts = cutCellsUsed[uIdx];
			int uStep = stepsFromRim[uIdx];
			int uGroundY = cellHeight[uIdx] - 1;
			byte prevDir = inDir[uIdx];

			int uBlockX = uCx << cellShift;
			int uBlockZ = uCz << cellShift;

			if (parent[uIdx] >= 0) {
				AlpineTarnFeature.LakeBasinData hitLake = findContainingLake(targetLakes, uBlockX, uBlockZ, uWaterY);
				if (hitLake != null && uGroundY < hitLake.waterLevel) {
					targetIdx = uIdx;
					targetWaterLevel = hitLake.waterLevel;
					reachedLake = hitLake;
					break;
				}
				int uh = cellHeight[uIdx];
				// Uwaga: FastHeightSampler.sampleHeight() zwraca minimalnie SEA_LEVEL_SURFACE (63)!
				// Prawdziwa otwarta woda to uh <= SEA_LEVEL_SURFACE ORAZ brak litego terenu na Y=62 i Y=61 (min. 2 bloki wody).
				boolean hasOpenSeaWater = uh <= SEA_LEVEL_SURFACE
						&& !sampler.isSolid(uBlockX, OCEAN_WATER_Y, uBlockZ)
						&& !sampler.isSolid(uBlockX, OCEAN_WATER_Y - 1, uBlockZ);
				if (hasOpenSeaWater) {
					Holder<Biome> uBiome = biomeResolver.getNoiseBiome(uBlockX >> 2, SEA_LEVEL_SURFACE >> 2, uBlockZ >> 2);
					boolean isOcean = uBiome.is(BiomeTags.IS_OCEAN) || uBiome.is(BiomeTags.IS_DEEP_OCEAN);
					boolean isVanillaRiver = uBiome.is(Biomes.RIVER) || uBiome.is(Biomes.FROZEN_RIVER);
					if (isOcean || !sampler.isSolid(uBlockX, OCEAN_WATER_Y - 2, uBlockZ) || isVanillaRiver) {
						targetIdx = uIdx;
						targetWaterLevel = OCEAN_WATER_Y;
						break;
					}
				}
			}

			for (int d = 0; d < 8; d++) {
				int nlx = ulx + DX8[d];
				int nlz = ulz + DZ8[d];
				if (nlx < 1 || nlx >= side - 1 || nlz < 1 || nlz >= side - 1) {
					continue;
				}
				int nIdx = nlz * side + nlx;
				int nCx = originCx + nlx;
				int nCz = originCz + nlz;
				int nBlockX = nCx << cellShift;
				int nBlockZ = nCz << cellShift;

				if (lake.containsBlock(nBlockX, nBlockZ)) {
					continue;
				}

				int nh = cellHeight[nIdx];
				if (nh == Short.MIN_VALUE) {
					nh = sampler.sampleHeight(nBlockX, nBlockZ);
					cellHeight[nIdx] = (short) nh;
				}

				int groundSurfaceY = nh - 1;
				int cut = Math.max(0, groundSurfaceY - uWaterY);
				int nextStep = uStep + 1;
				int nextCuts = uCuts;
				if (nextStep <= 2) {
					if (cut > 2) {
						continue;
					}
				} else {
					if (cut > 2) {
						continue;
					}
					if (cut > 0) {
						if (uGroundY > uWaterY || uCuts + cut > maxPostLipCuts) {
							continue;
						}
						nextCuts = uCuts + cut;
					}
				}

				int nextWaterY = Math.max(OCEAN_WATER_Y, Math.min(uWaterY, groundSurfaceY));

				float stepCost = STEP_COST8[d];
				// Delikatna kara za skręt + wyraźna preferencja najniższego dna doliny i organiczna modulacja na jednorodnych stokach
				float turnPenalty = (prevDir >= 0 && prevDir != d) ? 0.10f : 0.0f;
				float cutPenalty = 0.0f;
				if (cut > 0) {
					if (nextStep <= 2) {
						cutPenalty = cut * 10.0f;
					} else {
						cutPenalty = cut == 1 ? 22.0f : 65.0f;
					}
				}
				float flatPenalty = (cut == 0 && groundSurfaceY >= uGroundY) ? 0.18f : 0.0f;
				int drop = uWaterY - nextWaterY;
				float dropDiscount = drop > 0 ? Math.min(0.68f, drop * 0.13f) : 0.0f;
				float organicBias = (RiverGeometry.valueNoise2D(nBlockX * 0.024, nBlockZ * 0.024, 0x94D049BB133111EBL) - 0.5f) * 0.34f;
				float newCost = curCost + Math.max(0.32f, stepCost + turnPenalty + flatPenalty + organicBias - dropDiscount) + cutPenalty;

				if (newCost < bestCost[nIdx]) {
					bestCost[nIdx] = newCost;
					nodeWaterY[nIdx] = (short) nextWaterY;
					cutCellsUsed[nIdx] = (short) nextCuts;
					stepsFromRim[nIdx] = (short) nextStep;
					inDir[nIdx] = (byte) d;
					parent[nIdx] = uIdx;
					float h = heuristicWeight > 0.0f
							? computeGoalHeuristic(nCx, nCz, goalCx, goalCz, goalWeight, goalCount) * heuristicWeight
							: 0.0f;
					heap.push(newCost + h, nIdx);
				}
			}
		}

		if (targetIdx < 0) {
			return null;
		}

		// Odtworzenie ścieżki komórek od celu z powrotem do brzegu jeziora źródłowego oraz kotwicy wewnątrz jeziora
		int[] revIdx = new int[512];
		int revLen = 0;
		int cur = targetIdx;
		int anchorIdx = -1;
		while (cur >= 0) {
			if (revLen == revIdx.length) {
				revIdx = Arrays.copyOf(revIdx, revIdx.length * 2);
			}
			revIdx[revLen++] = cur;
			int p = parent[cur];
			if (p < -1) {
				anchorIdx = -(p + 2);
				break;
			}
			cur = p;
		}

		int totalDrop = lake.waterLevel - targetWaterLevel;
		if (revLen < 3 && totalDrop < 4) {
			return null;
		}

		// Złożenie zgrubnej łamanej w koordynatach świata: [kotwicaWewnętrzna, startNaObrzeżu, ..., ujście, przedłużenieDoWody]
		int baseCoarse = revLen + (anchorIdx >= 0 ? 1 : 0);
		int coarseCount = baseCoarse + 1;
		float[] cX = new float[coarseCount];
		float[] cZ = new float[coarseCount];
		float[] cY = new float[coarseCount];
		int out = 0;
		if (anchorIdx >= 0) {
			cX[out] = (originCx + (anchorIdx % side)) << cellShift;
			cZ[out] = (originCz + (anchorIdx / side)) << cellShift;
			cY[out] = lake.waterLevel;
			out++;
		}
		for (int i = revLen - 1; i >= 0; i--) {
			int idx = revIdx[i];
			cX[out] = (originCx + (idx % side)) << cellShift;
			cZ[out] = (originCz + (idx / side)) << cellShift;
			cY[out] = (i == 0) ? Math.min(nodeWaterY[idx], targetWaterLevel) : nodeWaterY[idx];
			out++;
		}
		// Płynne przedłużenie końcówki w głąb jeziora docelowego lub oceanu (jeszcze przed relaksacją i splajnem!)
		float tailDx = cX[baseCoarse - 1] - cX[baseCoarse - 2];
		float tailDz = cZ[baseCoarse - 1] - cZ[baseCoarse - 2];
		float tailLen = (float) Math.hypot(tailDx, tailDz);
		float extDist = reachedLake != null ? Math.max(10.0f, cellSize * 1.5f) : Math.max(14.0f, cellSize * 2.0f);
		float extX = cX[baseCoarse - 1] + (tailLen > 1.0e-3f ? (tailDx / tailLen) * extDist : 0.0f);
		float extZ = cZ[baseCoarse - 1] + (tailLen > 1.0e-3f ? (tailDz / tailLen) * extDist : 0.0f);
		if (reachedLake != null) {
			float toCenterX = reachedLake.startX - cX[baseCoarse - 1];
			float toCenterZ = reachedLake.startZ - cZ[baseCoarse - 1];
			float toCenterLen = (float) Math.hypot(toCenterX, toCenterZ);
			if (toCenterLen > 1.0e-3f) {
				boolean foundIn = false;
				float[] tryDists = {extDist, 8.0f, 5.0f};
				for (float td : tryDists) {
					float inX = cX[baseCoarse - 1] + (toCenterX / toCenterLen) * Math.min(td, toCenterLen);
					float inZ = cZ[baseCoarse - 1] + (toCenterZ / toCenterLen) * Math.min(td, toCenterLen);
					if (reachedLake.containsBlock(Math.round(inX), Math.round(inZ))) {
						extX = inX;
						extZ = inZ;
						foundIn = true;
						break;
					}
				}
				if (!foundIn && !reachedLake.containsBlock(Math.round(extX), Math.round(extZ))) {
					extX = cX[baseCoarse - 1];
					extZ = cZ[baseCoarse - 1];
				}
			}
		} else if (sampler.sampleHeight(Math.round(extX), Math.round(extZ)) - 1 > SEA_LEVEL_SURFACE + 1) {
			extX = cX[baseCoarse - 1] + (tailLen > 1.0e-3f ? (tailDx / tailLen) * 6.0f : 0.0f);
			extZ = cZ[baseCoarse - 1] + (tailLen > 1.0e-3f ? (tailDz / tailLen) * 6.0f : 0.0f);
		}
		cX[baseCoarse] = extX;
		cZ[baseCoarse] = extZ;
		cY[baseCoarse] = cY[baseCoarse - 1];

		// Wymuszenie monotonicznie nierosnącego profilu wysokości waterY na zgrubnej trasie
		for (int i = 1; i < coarseCount; i++) {
			if (cY[i] > cY[i - 1]) {
				cY[i] = cY[i - 1];
			}
		}

		// Zakotwiczenie końców (wypływ z jeziora źródłowego, ujście do celu) oraz krawędzi wodospadów
		boolean[] pinned = new boolean[coarseCount];
		pinned[0] = true;
		if (coarseCount > 1) pinned[1] = true;
		pinned[coarseCount - 1] = true;
		if (coarseCount > 2) pinned[coarseCount - 2] = true;
		for (int i = 1; i < coarseCount - 1; i++) {
			if (cY[i - 1] - cY[i] >= 3.5f || cY[i] - cY[i + 1] >= 3.5f) {
				pinned[i] = true;
			}
		}

		// 1. Silna relaksacja z zaokrąglaniem ostrych narożników 90° (6 przebiegów) + dociągnięcie do dna doliny (thalwegu)
		RiverGeometry.relaxPolylineTerrainSafe(cX, cZ, cY, pinned, coarseCount, 6, 3, sampler);
		RiverGeometry.centerPolylineInValley(
				cX, cZ, cY, null, pinned, coarseCount, 3,
				searchMinBlockX + 16, searchMaxBlockX - 16,
				searchMinBlockZ + 16, searchMaxBlockZ - 16,
				sampler
		);

		// 2. Gładkie, ciągłe meandry (łagodne w płaskich dolinach śródlądowych, wyraziste na nizinach nadmorskich)
		boolean drainsToSea = (reachedLake == null);
		float[] arcAt = new float[coarseCount];
		float totalArcLen = 0.0f;
		for (int i = 1; i < coarseCount; i++) {
			totalArcLen += (float) Math.hypot(cX[i] - cX[i - 1], cZ[i] - cZ[i - 1]);
			arcAt[i] = totalArcLen;
		}
		if (coarseCount >= 6 && totalArcLen >= 26.0f) {
			int[] valleyGroundY = new int[coarseCount];
			float[] rawOffset = new float[coarseCount];
			for (int i = 0; i < coarseCount; i++) {
				valleyGroundY[i] = sampler.sampleHeight(Math.round(cX[i]), Math.round(cZ[i])) - 1;
			}
			for (int i = 2; i < coarseCount - 2; i++) {
				if (pinned[i]) {
					continue;
				}
				float segDist = (float) Math.hypot(cX[i + 1] - cX[i - 1], cZ[i + 1] - cZ[i - 1]);
				float localSlope = segDist > 1.0f ? Math.max(0.0f, cY[i - 1] - cY[i + 1]) / segDist : 1.0f;
				if (localSlope >= 0.36f) {
					continue;
				}
				float distEnd = totalArcLen - arcAt[i];
				float endFade = RiverGeometry.smootherstep01(arcAt[i] / 22.0f) * RiverGeometry.smootherstep01(distEnd / 18.0f);
				float slopeFade = 1.0f - RiverGeometry.smootherstep(0.08f, 0.34f, localSlope);
				boolean coastalFlat = drainsToSea && cY[i] <= OCEAN_WATER_Y + 3.0f && valleyGroundY[i] <= SEA_LEVEL_SURFACE + 2;
				float wavelength = coastalFlat ? (litho ? 84.0f : 58.0f) : (litho ? 62.0f : 44.0f);
				float maxAmp = coastalFlat ? (litho ? 11.0f : 7.5f) : (litho ? 6.5f : 4.6f);
				float wave = RiverGeometry.worldSpaceMeanderWave(cX[i], cZ[i], wavelength, worldSeed ^ 0x5DEECE66DL);
				rawOffset[i] = wave * maxAmp * endFade * slopeFade;
			}
			RiverGeometry.applySmoothMeanders(
					cX, cZ, valleyGroundY, rawOffset, pinned, coarseCount,
					2,
					searchMinBlockX + 16, searchMaxBlockX - 16,
					searchMinBlockZ + 16, searchMaxBlockZ - 16,
					sampler
			);
		}

		// 2b. Aktualizacja zgrubnego profilu lustra wody po relaksacji i meandrach (nigdy nie zostawiaj starej wysokości z kraty A*!)
		for (int i = 2; i < coarseCount; i++) {
			int gy = sampler.sampleHeight(Math.round(cX[i]), Math.round(cZ[i])) - 1;
			float updated = Math.max((float) targetWaterLevel, Math.min(cY[i], (float) (gy - 1)));
			if (updated > cY[i - 1]) {
				updated = cY[i - 1];
			}
			cY[i] = Math.max((float) OCEAN_WATER_Y, updated);
		}

		// 3. Profil szerokości i głębokości w węzłach kontrolnych przed próbkowaniem krzywą Catmull-Rom
		float baseHalfWidth = computeBaseHalfWidth(lake, profile);
		float[] cHalfW = new float[coarseCount];
		float[] cDepth = new float[coarseCount];
		for (int i = 0; i < coarseCount; i++) {
			float progress = i / (float) Math.max(1, coarseCount - 1);
			float w = baseHalfWidth + progress * (litho ? 1.35f : 0.80f);
			// Naturalna, spójna w przestrzeni świata zmienność szerokości koryta
			float wNoise = (RiverGeometry.valueNoise2D(cX[i] * 0.045, cZ[i] * 0.045, worldSeed ^ 0xA5A5A5A5L) - 0.5f) * 0.85f;
			w += wNoise;
			boolean steepNode = (i > 0 && cY[i - 1] - cY[i] >= 3.0f) || (i + 1 < coarseCount && cY[i] - cY[i + 1] >= 3.0f);
			if (steepNode) {
				w *= 0.82f;
			}
			if (i == 0) {
				w = Math.max(w, baseHalfWidth + 0.65f);
			}
			float maxW = litho ? 5.2f : 3.5f;
			float distEnd = totalArcLen - arcAt[i];
			if (drainsToSea && cY[i] <= OCEAN_WATER_Y + 1.5f && distEnd <= 32.0f) {
				float estFrac = RiverGeometry.smootherstep01(1.0f - distEnd / 32.0f);
				w *= (1.0f + estFrac * 0.58f);
				maxW *= 1.48f;
			}
			cHalfW[i] = clampFloat(w, litho ? 1.85f : 1.45f, maxW);
			cDepth[i] = cHalfW[i] >= 3.2f ? 3.2f : 2.3f;
		}

		// 3b. Decymacja nadmiarowych węzłów kraty A* przed splajnem — tworzy płynne łuki zamiast schodkowania
		int ctrlCount = RiverGeometry.decimateControlPoints(
				cX, cZ, cY, cHalfW, cDepth, null, pinned, coarseCount, litho ? 13.0f : 10.0f
		);

		// 4. Gęste próbkowanie krzywą dośrodkową Catmull-Rom (α = 0.5, krok ~2,5 b -> całkowicie organiczny nurt)
		RiverGeometry.ResampledCurve curve = RiverGeometry.resampleCatmullRom(
				cX, cZ, cY, cHalfW, cDepth, null, ctrlCount, 2.5f, (float) OCEAN_WATER_Y
		);
		float[] nodeX = curve.x;
		float[] nodeZ = curve.z;
		float[] waterYFloat = curve.waterY;
		float[] halfWidth = curve.halfWidth;
		float[] curvature = curve.curvature;
		int count = nodeX.length;
		if (count < 2) {
			return null;
		}

		// 4b. KRYTYCZNA KOREKTA BRZEGOWA: zagłębienie lustra wody pod oba sąsiednie brzegi (start od indeksu 2,
		// aby zachować płynny poziom przelewu przy jeziorze źródłowym). Eliminuje wylewanie się rzeki na trawiaste stoki!
		RiverGeometry.recessWaterProfileToBanks(
				nodeX, nodeZ, halfWidth, waterYFloat, count, Math.min(3, count - 1), (float) Math.max(OCEAN_WATER_Y, targetWaterLevel), sampler
		);

		int[] waterY = new int[count];
		for (int k = 0; k < count; k++) {
			int wy = Math.max(OCEAN_WATER_Y, Math.round(waterYFloat[k]));
			if (k > 0 && wy > waterY[k - 1]) {
				wy = waterY[k - 1];
			}
			waterY[k] = wy;
		}

		// 5. Wykrywanie pełnoprawnych wodospadów klifowych na gęstej krzywej (strome ciągi o łącznym spadku >= 3,5 b)
		boolean[] rawSteep = new boolean[count - 1];
		for (int i = 0; i < count - 1; i++) {
			float fDrop = waterYFloat[i] - waterYFloat[i + 1];
			float hDist = Math.max(1.0f, (float) Math.hypot(nodeX[i + 1] - nodeX[i], nodeZ[i + 1] - nodeZ[i]));
			rawSteep[i] = fDrop >= 1.15f && (fDrop / hDist) >= 0.62f;
		}
		for (int i = 1; i < count - 2; i++) {
			if (!rawSteep[i] && rawSteep[i - 1] && rawSteep[i + 1] && (waterYFloat[i] - waterYFloat[i + 1]) >= 0.5f) {
				rawSteep[i] = true;
			}
		}

		boolean[] segWaterfall = new boolean[count - 1];
		List<PlungePool> poolList = new ArrayList<>(4);
		int waterfallCount = 0;
		int idx = 0;
		while (idx < count - 1) {
			if (rawSteep[idx]) {
				int startIdx = idx;
				while (idx < count - 1 && rawSteep[idx]) {
					idx++;
				}
				int endIdx = idx;
				int fallHeight = waterY[startIdx] - waterY[endIdx];
				if (fallHeight >= 3) {
					for (int s = startIdx; s < endIdx; s++) {
						segWaterfall[s] = true;
					}
				}
				if (fallHeight >= 4) {
					waterfallCount++;
					float poolRadius = clampFloat(3.2f + fallHeight * 0.13f + baseHalfWidth * 0.30f, 3.6f, litho ? 8.5f : 6.0f);
					int poolDepth = clampInt(3 + fallHeight / 6, 3, litho ? 7 : 5);
					poolList.add(new PlungePool(Math.round(nodeX[endIdx]), Math.round(nodeZ[endIdx]), waterY[endIdx], poolRadius, poolDepth));
				}
			} else {
				idx++;
			}
		}

		PlungePool[] pools = poolList.isEmpty() ? new PlungePool[0] : poolList.toArray(new PlungePool[0]);

		// 6. Dokładna obwiednia 2D uwzględniająca maksymalną szerokość naturalnych zboczy doliny i domain warp
		int minX = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (int k = 0; k < count; k++) {
			int pad = (int) Math.ceil(halfWidth[k] + RiverGeometry.MAX_BANK_PAD) + 4;
			int nx = Math.round(nodeX[k]);
			int nz = Math.round(nodeZ[k]);
			minX = Math.min(minX, nx - pad);
			maxX = Math.max(maxX, nx + pad);
			minZ = Math.min(minZ, nz - pad);
			maxZ = Math.max(maxZ, nz + pad);
		}
		for (PlungePool pool : pools) {
			int pad = (int) Math.ceil(pool.radius + 7.0f) + 3;
			minX = Math.min(minX, pool.centerX - pad);
			maxX = Math.max(maxX, pool.centerX + pad);
			minZ = Math.min(minZ, pool.centerZ - pad);
			maxZ = Math.max(maxZ, pool.centerZ + pad);
		}

		return new OutflowRiverData(
				lake.startX,
				lake.startZ,
				lake.waterLevel,
				nodeX,
				nodeZ,
				waterYFloat,
				waterY,
				halfWidth,
				curvature,
				segWaterfall,
				pools,
				minX,
				maxX,
				minZ,
				maxZ,
				waterfallCount
		);
	}

	private static AlpineTarnFeature.LakeBasinData findContainingLake(
			List<AlpineTarnFeature.LakeBasinData> targetLakes,
			int wx,
			int wz,
			int curWaterY
	) {
		for (int i = 0, n = targetLakes.size(); i < n; i++) {
			AlpineTarnFeature.LakeBasinData other = targetLakes.get(i);
			if (other.waterLevel <= curWaterY && other.containsBlock(wx, wz)) {
				return other;
			}
		}
		return null;
	}

	private static float computeGoalHeuristic(
			int cx,
			int cz,
			int[] goalCx,
			int[] goalCz,
			float[] goalWeight,
			int goalCount
	) {
		float best = Float.POSITIVE_INFINITY;
		for (int i = 0; i < goalCount; i++) {
			float d = (float) Math.hypot(cx - goalCx[i], cz - goalCz[i]) * goalWeight[i];
			if (d < best) {
				best = d;
			}
		}
		return best < Float.POSITIVE_INFINITY ? best : 0.0f;
	}

	private static float computeBaseHalfWidth(
			AlpineTarnFeature.LakeBasinData lake,
			AlpineTarnFeature.BasinProfile profile
	) {
		boolean litho = profile == AlpineTarnFeature.BasinProfile.LITHOSPHERE;
		double areaBlocks = (double) lake.basinCellCount * (profile.cellSize * profile.cellSize);
		float logScale = (float) Math.max(0.0, Math.log10(Math.max(100.0, areaBlocks)) - 2.3);
		float base = (litho ? 1.90f : 1.45f) + logScale * (litho ? 0.75f : 0.58f);
		return switch (lake.archetype) {
			case WETLAND_JUNGLE -> clampFloat(base + 0.40f, litho ? 2.2f : 1.7f, litho ? 4.4f : 3.4f);
			case TAIGA -> clampFloat(base * 0.88f, litho ? 1.8f : 1.4f, litho ? 3.5f : 2.8f);
			case ARID -> clampFloat(base * 0.85f, litho ? 1.8f : 1.4f, litho ? 3.4f : 2.8f);
			default -> clampFloat(base, litho ? 1.9f : 1.5f, litho ? 4.2f : 3.2f);
		};
	}

	/**
	 * Organicznie rzeźbi w danym chunku koryta rzek odpływowych z difeomorficznym domain warpingiem,
	 * naturalnymi zakrzywionymi progami bystrzy, szerokimi łagodnymi zboczami doliny, wodospadami oraz kotłami eworsyjnymi.
	 */
	static boolean placeRiversInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			OutflowRiverData[] rivers,
			int riverCount,
			AlpineTarnFeature.LakeBasinData[] chunkLakes,
			int chunkLakeCount,
			SiaGlacierField siaGlacier,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		boolean placedAny = false;
		int chunkMaxX = chunkMinX + 15;
		int chunkMaxZ = chunkMinZ + 15;
		int maxWorldY = minY + (sections.length << 4) - 1;
		int chunkX = chunkMinX >> 4;
		int chunkZ = chunkMinZ >> 4;

		List<BoundingBox> structureBoxes = SiaGlacierField.collectNearbyStructureBoxes(
				level, chunkX, chunkZ, chunkMinX, chunkMinZ
		);
		Registry<Biome> biomeRegistry = level.registryAccess().lookupOrThrow(Registries.BIOME);
		Holder.Reference<Biome> riverBiome = biomeRegistry.getOrThrow(Biomes.RIVER);
		Holder.Reference<Biome> frozenRiverBiome = biomeRegistry.getOrThrow(Biomes.FROZEN_RIVER);
		long[] writtenBiomeQuarts = new long[sections.length];
		SiaGlacierField.ColumnSample glacierSample = (siaGlacier != null && !siaGlacier.empty)
				? new SiaGlacierField.ColumnSample()
				: null;

		int[] activeSegIndices = new int[64];
		PlungePool[] activePools = new PlungePool[16];

		for (int rIdx = 0; rIdx < riverCount; rIdx++) {
			OutflowRiverData river = rivers[rIdx];
			if (!river.intersectsChunk(chunkMinX, chunkMinZ)) {
				continue;
			}

			int segCount = 0;
			int nodeCount = river.nodeX.length;
			for (int i = 0; i < nodeCount - 1; i++) {
				float x0 = river.nodeX[i];
				float z0 = river.nodeZ[i];
				float x1 = river.nodeX[i + 1];
				float z1 = river.nodeZ[i + 1];
				float maxHW = Math.max(river.halfWidth[i], river.halfWidth[i + 1]);
				int pad = (int) Math.ceil(maxHW + RiverGeometry.MAX_BANK_PAD + river.warpScale) + 3;
				float sMinX = Math.min(x0, x1) - pad;
				float sMaxX = Math.max(x0, x1) + pad;
				float sMinZ = Math.min(z0, z1) - pad;
				float sMaxZ = Math.max(z0, z1) + pad;
				if (sMaxX >= chunkMinX && sMinX <= chunkMaxX && sMaxZ >= chunkMinZ && sMinZ <= chunkMaxZ) {
					if (segCount == activeSegIndices.length) {
						activeSegIndices = Arrays.copyOf(activeSegIndices, activeSegIndices.length * 2);
					}
					activeSegIndices[segCount++] = i;
				}
			}

			int poolCount = 0;
			for (int p = 0; p < river.pools.length; p++) {
				PlungePool pool = river.pools[p];
				int pad = (int) Math.ceil(pool.radius + 7.0f) + 3;
				if (pool.centerX + pad >= chunkMinX && pool.centerX - pad <= chunkMaxX
						&& pool.centerZ + pad >= chunkMinZ && pool.centerZ - pad <= chunkMaxZ) {
					if (poolCount == activePools.length) {
						activePools = Arrays.copyOf(activePools, activePools.length * 2);
					}
					activePools[poolCount++] = pool;
				}
			}

			if (segCount == 0 && poolCount == 0) {
				continue;
			}

			@SuppressWarnings("unchecked")
			Holder<Biome>[] quartBiomes = new Holder[16];
			float warpScale = river.warpScale;

			for (int lx = 0; lx < 16; lx++) {
				int wx = chunkMinX + lx;
				int bx = lx >> 2;
				for (int lz = 0; lz < 16; lz++) {
					int wz = chunkMinZ + lz;

					if (isInsideProtectedStructure(structureBoxes, wx, wz)) {
						continue;
					}

					// Wykrywanie lodu lodowca SIA
					boolean onGlacier = false;
					int glacierIceTopY = Integer.MIN_VALUE;
					int glacierBedY = Integer.MIN_VALUE;
					if (glacierSample != null) {
						siaGlacier.evaluateColumn(wx, wz, glacierSample);
						if (glacierSample.hasIce && glacierSample.renderThickness >= 1.5f) {
							onGlacier = true;
							glacierIceTopY = glacierSample.iceTopY;
							glacierBedY = glacierSample.iceBottomY;
						}
					}

					// Difeomorficzny domain warp kolumny — przełamuje wygląd kapsuł i prostych brzegów bez przerywania nurtu
					double qwx = wx + RiverGeometry.warpOffsetX(wx, wz, warpScale);
					double qwz = wz + RiverGeometry.warpOffsetZ(wx, wz, warpScale);

					double bestNormDist = Double.POSITIVE_INFINITY;
					double bestDist = Double.POSITIVE_INFINITY;
					float bestHalfW = 0.0f;
					int bestSegIdx = -1;
					double bestT = 0.0;
					double bestSignedSide = 0.0;

					for (int s = 0; s < segCount; s++) {
						int seg = activeSegIndices[s];
						double ax = river.nodeX[seg];
						double az = river.nodeZ[seg];
						double dx = river.nodeX[seg + 1] - ax;
						double dz = river.nodeZ[seg + 1] - az;
						double lenSq = dx * dx + dz * dz;
						double t = lenSq > 1.0e-6 ? ((qwx - ax) * dx + (qwz - az) * dz) / lenSq : 0.0;
						if (t < 0.0) {
							t = 0.0;
						} else if (t > 1.0) {
							t = 1.0;
						}
						double px = ax + dx * t;
						double pz = az + dz * t;
						double rx = qwx - px;
						double rz = qwz - pz;
						double dist = Math.hypot(rx, rz);
						float hw = (float) (river.halfWidth[seg] + (river.halfWidth[seg + 1] - river.halfWidth[seg]) * t);
						double norm = dist / hw;
						if (norm < bestNormDist) {
							bestNormDist = norm;
							bestDist = dist;
							bestHalfW = hw;
							bestSegIdx = seg;
							bestT = t;
							double segLen = Math.sqrt(Math.max(1.0e-6, lenSq));
							bestSignedSide = (dx * rz - dz * rx) / segLen;
						}
					}

					PlungePool bestPool = null;
					double bestPoolDist = Double.POSITIVE_INFINITY;
					for (int p = 0; p < poolCount; p++) {
						PlungePool pool = activePools[p];
						double d = Math.hypot(qwx - pool.centerX, qwz - pool.centerZ);
						if (d <= pool.radius + 7.0 && d < bestPoolDist) {
							bestPoolDist = d;
							bestPool = pool;
						}
					}

					// Szybkie odrzucenie poza maksymalnym zasięgiem naturalnego brzegu
					boolean nearRiverMax = bestSegIdx >= 0 && bestDist <= bestHalfW + RiverGeometry.MAX_BANK_PAD + 1.5;
					boolean inPoolZone = bestPool != null;
					if (!nearRiverMax && !inPoolZone) {
						continue;
					}

					// Subtelna modulacja linii brzegowej (zatoczki i przewężenia), wygaszona na kurtynie wodospadu
					boolean segIsFall = bestSegIdx >= 0 && river.segWaterfall[bestSegIdx];
					float widthJitter = segIsFall ? 0.0f : RiverGeometry.shorelineWidthJitter(wx, wz, bestHalfW);
					float effHalfW = Math.max(1.25f, bestHalfW + widthJitter);

					// Odczyt rzeczywistej wysokości gruntu (potrzebny również do adaptacyjnej szerokości naturalnego zbocza doliny)
					int topWS = wsHeightmap.getFirstAvailable(lx, lz);
					int groundY = topWS;
					BlockState origTop = STONE_STATE;
					BlockState origSub = DIRT_STATE;
					boolean hadSnow = false;
					boolean hitGlacierIce = false;

					while (groundY > minY) {
						int secIdx = (groundY >> 4) - minSectionY;
						if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
							groundY = (groundY & ~15) - 1;
							continue;
						}
						BlockState st = getBlockFast(sections, minSectionY, lx, groundY, lz);
						if (st.is(Blocks.PACKED_ICE) || st.is(Blocks.BLUE_ICE)) {
							hitGlacierIce = true;
							break;
						}
						if (st.is(Blocks.SNOW) || st.is(Blocks.POWDER_SNOW)) {
							hadSnow = true;
						}
						if (isSolidTerrainBlock(st)) {
							origTop = st;
							BlockState below = getBlockFast(sections, minSectionY, lx, groundY - 1, lz);
							origSub = isSolidTerrainBlock(below) ? below : DIRT_STATE;
							break;
						}
						groundY--;
					}

					// Wyznaczenie wstępnego poziomu wody kolumny i adaptacyjnej szerokości zbocza
					float interpWaterY = bestSegIdx >= 0
							? (float) (river.waterYFloat[bestSegIdx] + (river.waterYFloat[bestSegIdx + 1] - river.waterYFloat[bestSegIdx]) * bestT)
							: (float) bestPool.waterY;
					int estWaterY = Math.max(OCEAN_WATER_Y, Math.round(interpWaterY));
					int overburden = Math.max(0, groundY - estWaterY);
					float bankWidth = bestSegIdx >= 0
							? RiverGeometry.computeNaturalBankWidth(effHalfW, overburden)
							: 6.5f;

					boolean inRiverZone = bestSegIdx >= 0 && bestDist <= effHalfW + bankWidth;
					if (!inRiverZone && !inPoolZone) {
						continue;
					}

					// Wyznaczenie docelowych parametrów kolumny: wodospad, kocioł eworsyjny albo standardowe koryto
					boolean isWaterfallCol = false;
					int colWaterTopY;
					int colWaterBotY;
					int bedDepth;
					boolean inWaterChannel;
					double bankFraction;
					double radialDistNorm = 0.0;

					if (inRiverZone && segIsFall && bestDist <= effHalfW + 3.0) {
						isWaterfallCol = true;
						int y0 = river.waterY[bestSegIdx];
						int y1 = river.waterY[bestSegIdx + 1];
						double tTop = Math.max(0.0, bestT - 0.30);
						double tBot = Math.min(1.0, bestT + 0.40);
						colWaterTopY = (int) Math.ceil(y0 + (y1 - y0) * tTop);
						colWaterBotY = (int) Math.floor(y0 + (y1 - y0) * tBot);
						if (colWaterBotY > colWaterTopY) {
							colWaterBotY = colWaterTopY;
						}
						inWaterChannel = bestDist <= effHalfW;
						bankFraction = inWaterChannel ? 0.0 : Math.min(1.0, (bestDist - effHalfW) / 3.0);
						bedDepth = 2;
					} else if (inPoolZone && (!inRiverZone || bestPoolDist / bestPool.radius < bestDist / effHalfW)) {
						colWaterTopY = bestPool.waterY;
						colWaterBotY = bestPool.waterY;
						inWaterChannel = bestPoolDist <= bestPool.radius;
						bankFraction = inWaterChannel ? 0.0 : Math.min(1.0, (bestPoolDist - bestPool.radius) / 7.0);
						radialDistNorm = Math.min(1.0, bestPoolDist / Math.max(1.0, bestPool.radius));
						bedDepth = Math.max(1, (int) Math.round(bestPool.depth * (1.0 - radialDistNorm * radialDistNorm * 0.72)));
					} else {
						boolean hasSlope = (river.waterYFloat[bestSegIdx] - river.waterYFloat[bestSegIdx + 1]) > 0.12f;
						int organicY = RiverGeometry.organicWaterY(interpWaterY, hasSlope, OCEAN_WATER_Y, wx, wz);
						colWaterTopY = organicY;
						colWaterBotY = organicY;
						inWaterChannel = bestDist <= effHalfW;
						bankFraction = inWaterChannel ? 0.0 : Math.min(1.0, (bestDist - effHalfW) / bankWidth);

						// Asymetria nurtu na zakrętach: głębsza strona zewnętrzna (thalweg), płytsza strona wewnętrzna
						float curv = (float) (river.curvature[bestSegIdx] + (river.curvature[bestSegIdx + 1] - river.curvature[bestSegIdx]) * bestT);
						double thalwegShift = curv * effHalfW * 0.32;
						double shiftedSide = bestSignedSide - thalwegShift;
						radialDistNorm = Math.min(1.0, Math.abs(shiftedSide) / Math.max(1.0, effHalfW));
						float baseMaxDepth = effHalfW >= 3.4f ? 3.2f : (effHalfW >= 2.2f ? 2.4f : 1.8f);
						float bedUndulation = (RiverGeometry.valueNoise2D(wx * 0.15, wz * 0.15, 0x7F4A7C15L) - 0.5f) * 0.55f;
						double depthProfile = Math.max(0.0, 1.0 - radialDistNorm * radialDistNorm * 0.80);
						bedDepth = Math.max(1, (int) Math.round(baseMaxDepth * depthProfile + bedUndulation));
					}

					// Ustępujemy czysto innym jeziorom i chronimy wnętrze jeziora źródłowego poza strefą przelewu
					boolean blockedByLake = false;
					boolean insideSourceLake = false;
					int lakeSurfaceFloor = Integer.MIN_VALUE;
					for (int li = 0; li < chunkLakeCount; li++) {
						AlpineTarnFeature.LakeBasinData lake = chunkLakes[li];
						if (!lake.containsBlock(wx, wz)) {
							continue;
						}
						boolean isSourceLake = lake.startX == river.sourceLakeStartX && lake.startZ == river.sourceLakeStartZ;
						if (isSourceLake) {
							if (bestSegIdx > 10) {
								blockedByLake = true;
								break;
							}
							insideSourceLake = true;
						} else {
							if (lake.waterLevel > colWaterTopY + 1) {
								blockedByLake = true;
								break;
							}
							if (lake.waterLevel >= colWaterTopY
									&& getBlockFast(sections, minSectionY, lx, lake.waterLevel, lz).is(Blocks.WATER)) {
								blockedByLake = true;
								break;
							}
							lakeSurfaceFloor = Math.max(lakeSurfaceFloor, lake.waterLevel);
						}
					}
					if (blockedByLake) {
						continue;
					}
					if (lakeSurfaceFloor > Integer.MIN_VALUE && colWaterBotY < lakeSurfaceFloor) {
						colWaterBotY = lakeSurfaceFloor;
					}

					// Przejście rzeki przez lodowiec: nadlodowcowe koryto w niebieskim lodzie albo 3D sklepiony tunel
					if (onGlacier) {
						if (!inWaterChannel) {
							continue;
						}
						if (colWaterTopY >= glacierIceTopY - 3) {
							int surfWaterY = clampInt(Math.max(colWaterTopY, glacierIceTopY - 1), minY + 3, maxWorldY - 2);
							int surfBedY = Math.max(minY + 2, Math.max(glacierBedY, surfWaterY - Math.min(2, bedDepth)));
							int clearTop = Math.min(maxWorldY, Math.max(topWS, glacierIceTopY + 3));
							for (int y = clearTop; y > surfWaterY; y--) {
								BlockState cur = getBlockFast(sections, minSectionY, lx, y, lz);
								if (!cur.isAir() && !cur.is(Blocks.WATER)) {
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, AIR_STATE, 2);
								}
							}
							for (int y = surfWaterY; y > surfBedY; y--) {
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, WATER_STATE, 2);
							}
							mutablePos.set(wx, surfBedY, wz);
							chunk.setBlockState(mutablePos, BLUE_ICE_STATE, 2);
						} else {
							double rad = Math.min(1.0, bestDist / Math.max(1.0, effHalfW));
							int archHeight = Math.max(1, (int) Math.round(3.4 * Math.sqrt(Math.max(0.0, 1.0 - rad * rad))));
							int tunnelWaterY = clampInt(Math.max(glacierBedY + 1, colWaterTopY), minY + 3, glacierIceTopY - 2);
							int ceilY = Math.min(glacierIceTopY - 1, tunnelWaterY + archHeight);
							int tunnelBedY = Math.max(minY + 2, tunnelWaterY - Math.min(2, bedDepth));
							for (int y = ceilY; y > tunnelWaterY; y--) {
								BlockState cur = getBlockFast(sections, minSectionY, lx, y, lz);
								if (!cur.isAir() && !cur.is(Blocks.WATER)) {
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, AIR_STATE, 2);
								}
							}
							if (ceilY + 1 <= glacierIceTopY && ceilY + 1 <= maxWorldY) {
								mutablePos.set(wx, ceilY + 1, wz);
								chunk.setBlockState(mutablePos, BLUE_ICE_STATE, 2);
							}
							for (int y = tunnelWaterY; y > tunnelBedY; y--) {
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, WATER_STATE, 2);
							}
							BlockState tunnelBed = tunnelBedY <= glacierBedY + 1 ? GRAVEL_STATE : BLUE_ICE_STATE;
							mutablePos.set(wx, tunnelBedY, wz);
							chunk.setBlockState(mutablePos, tunnelBed, 2);
							if (tunnelBedY - 1 > minY) {
								BlockState sub = getBlockFast(sections, minSectionY, lx, tunnelBedY - 1, lz);
								if (!isSolidTerrainBlock(sub)) {
									mutablePos.set(wx, tunnelBedY - 1, wz);
									chunk.setBlockState(mutablePos, tunnelBedY <= glacierBedY + 1 ? STONE_STATE : BLUE_ICE_STATE, 2);
								}
							}
						}
						setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx,
								Math.max(minY + 2, colWaterTopY - bedDepth), lz >> 2, frozenRiverBiome);
						placedAny = true;
						continue;
					}

					if (hitGlacierIce && !inWaterChannel) {
						continue;
					}

					boolean hasExistingWaterAtLevel = getBlockFast(sections, minSectionY, lx, colWaterTopY, lz).is(Blocks.WATER);

					// Zabezpieczenie wyłącznie przed skrajnie pionowymi urwiskami (> 20-24 bloków),
					// bez kwadratowego ucinania koryta na zwykłych 7-12 blokowych zboczach dolin!
					int maxOverburden = inWaterChannel
							? (isWaterfallCol ? 22 : 18)
							: (isWaterfallCol ? 22 : 24);
					if (groundY > colWaterTopY + maxOverburden) {
						continue;
					}
					if (colWaterTopY <= OCEAN_WATER_Y && hasExistingWaterAtLevel && groundY < colWaterTopY) {
						continue;
					}

					int bz = lz >> 2;
					int quartSlot = (bx << 2) | bz;
					Holder<Biome> biome = quartBiomes[quartSlot];
					if (biome == null) {
						biome = chunk.getNoiseBiome(bx, colWaterTopY >> 2, bz);
						quartBiomes[quartSlot] = biome;
					}
					boolean isBadlands = biome.is(BiomeTags.IS_BADLANDS);
					boolean isSwampOrJungle = biome.is(BiomeTags.IS_JUNGLE) || biome.is(BiomeTags.HAS_SWAMP_HUT);
					boolean isDesert = biome.is(BiomeTags.HAS_DESERT_PYRAMID) || !biome.value().hasPrecipitation();
					boolean isCold = biome.value().getBaseTemperature() < 0.15f;
					boolean isColdAlpine = isCold && colWaterTopY >= 92;

					boolean allowSand = isDesert || isBadlands
							|| (colWaterTopY <= SEA_LEVEL_SURFACE + 6 && effHalfW >= 4.0 && !isColdAlpine);
					BlockState rockState = RiverGeometry.pickCliffRockState(wx, wz, colWaterBotY, isBadlands, isDesert, origTop);
					boolean isTurbulent = isWaterfallCol || bestPool != null;
					boolean isShallowEdge = !inWaterChannel || radialDistNorm > 0.70 || bedDepth <= 1;
					BlockState bedState = RiverGeometry.pickCoherentRiverbedState(
							wx, wz, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, isTurbulent, isShallowEdge, allowSand, rockState
					);

					if (isWaterfallCol) {
						if (inWaterChannel) {
							int effectiveBotY = colWaterBotY;
							if (groundY < effectiveBotY && groundY >= river.waterY[bestSegIdx + 1] - 2) {
								effectiveBotY = Math.max(river.waterY[bestSegIdx + 1], groundY);
							}
							if (lakeSurfaceFloor > Integer.MIN_VALUE && effectiveBotY < lakeSurfaceFloor) {
								effectiveBotY = lakeSurfaceFloor;
							}

							for (int y = colWaterTopY + 1; y <= topWS; y++) {
								BlockState cur = getBlockFast(sections, minSectionY, lx, y, lz);
								if (!cur.isAir() && !cur.is(Blocks.WATER)) {
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, AIR_STATE, 2);
								}
							}

							for (int y = colWaterTopY; y >= effectiveBotY; y--) {
								if (y <= minY + 1) {
									break;
								}
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, WATER_STATE, 2);
							}

							int splashY = effectiveBotY - 1;
							if (splashY > minY && lakeSurfaceFloor == Integer.MIN_VALUE) {
								BlockState below = getBlockFast(sections, minSectionY, lx, splashY, lz);
								if (!isSolidTerrainBlock(below) && !below.is(Blocks.WATER)) {
									mutablePos.set(wx, splashY, wz);
									chunk.setBlockState(mutablePos, bedState, 2);
								}
							}
							setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, effectiveBotY, bz,
									isCold ? frozenRiverBiome : riverBiome);
							placedAny = true;
						} else if (groundY >= colWaterBotY - 1 && groundY <= colWaterTopY + 5) {
							float flankNoise = RiverGeometry.valueNoise2D(wx * 0.22, wz * 0.22, 0xC6A4A7935BD1E995L);
							BlockState flank = (isBadlands || isDesert)
									? rockState
									: (flankNoise < 0.34f ? MOSSY_COBBLESTONE_STATE : (flankNoise < 0.64f ? COBBLESTONE_STATE : rockState));
							mutablePos.set(wx, groundY, wz);
							chunk.setBlockState(mutablePos, flank, 2);
							placedAny = true;
						}
					} else if (inWaterChannel) {
						int waterLevel = colWaterTopY;
						if (!hasExistingWaterAtLevel && groundY < waterLevel - 2) {
							waterLevel = Math.max(OCEAN_WATER_Y, groundY);
						}
						int bedY = Math.max(minY + 2, waterLevel - bedDepth);

						for (int y = topWS; y > waterLevel; y--) {
							int secIdx = (y >> 4) - minSectionY;
							if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
								y = (y & ~15);
								continue;
							}
							BlockState cur = getBlockFast(sections, minSectionY, lx, y, lz);
							if (!cur.isAir() && !cur.is(Blocks.WATER)) {
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, AIR_STATE, 2);
							}
						}

						boolean preserveSourceLakeDepth = insideSourceLake
								&& hasExistingWaterAtLevel
								&& groundY < bedY;
						if (!preserveSourceLakeDepth) {
							for (int y = waterLevel; y > bedY; y--) {
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, WATER_STATE, 2);
							}

							mutablePos.set(wx, bedY, wz);
							chunk.setBlockState(mutablePos, bedState, 2);
							if (bedY - 1 > minY) {
								BlockState sub = getBlockFast(sections, minSectionY, lx, bedY - 1, lz);
								if (!isSolidTerrainBlock(sub)) {
									mutablePos.set(wx, bedY - 1, wz);
									chunk.setBlockState(mutablePos, rockState, 2);
								}
							}
						}

						if (bedDepth >= 2 && waterLevel < 105 && !isDesert && random.nextInt(14) == 0) {
							mutablePos.set(wx, bedY + 1, wz);
							if (getBlockFast(sections, minSectionY, lx, bedY + 1, lz).is(Blocks.WATER)) {
								chunk.setBlockState(mutablePos, SEAGRASS_STATE, 2);
							}
						}
						setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, bedY, bz,
								isCold ? frozenRiverBiome : riverBiome);
						placedAny = true;
					} else {
						// Szeroka, naturalna erozja zbocza doliny (kwintyczny smootherstep C² + organiczna modulacja poziomic)
						int waterLevel = colWaterTopY;
						float contourWobble = (RiverGeometry.valueNoise2D(wx * 0.14, wz * 0.14, 0x9E3779B97F4A7C15L) - 0.5f) * 0.10f;
						float s = RiverGeometry.clamp((float) bankFraction + contourWobble, 0.0f, 1.0f);
						float smooth = RiverGeometry.smootherstep01(s);
						if (groundY > waterLevel + 14) {
							float fade = RiverGeometry.smootherstep(14.0f, 24.0f, (float) (groundY - waterLevel));
							smooth = smooth + (1.0f - smooth) * (fade * 0.72f);
						}

						if (groundY > waterLevel) {
							int desiredY = waterLevel + Math.round(smooth * (groundY - waterLevel));
							if (desiredY < groundY) {
								for (int y = topWS; y > desiredY; y--) {
									BlockState cur = getBlockFast(sections, minSectionY, lx, y, lz);
									if (!cur.isAir() && !cur.is(Blocks.WATER)) {
										mutablePos.set(wx, y, wz);
										chunk.setBlockState(mutablePos, AIR_STATE, 2);
									}
								}
								int cutAmount = groundY - desiredY;
								BlockState bankTop;
								if (s < 0.22f && desiredY <= waterLevel + 1) {
									// Naturalna linia brzegowa (trawa/ziemia/żwir/błoto — zero 1-blokowego krawężnika z piasku!)
									bankTop = RiverGeometry.pickBankEdgeState(
											wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, allowSand
									);
								} else if (cutAmount >= 9 && s < 0.25f
										&& RiverGeometry.valueNoise2D(wx * 0.12, wz * 0.12, 0x94D049BB133111EBL) > 0.45f) {
									// Odsłonięcie skały wyłącznie na naprawdę stromych urwiskach (zero szarych trójkątów w lesie!)
									bankTop = rockState;
								} else {
									bankTop = origTop;
								}
								mutablePos.set(wx, desiredY, wz);
								chunk.setBlockState(mutablePos, bankTop, 2);
								if (desiredY - 1 > minY && bankTop != rockState) {
									mutablePos.set(wx, desiredY - 1, wz);
									chunk.setBlockState(mutablePos, origSub, 2);
								}
								if (hadSnow && s >= 0.28f && bankTop != rockState && desiredY + 1 <= maxWorldY) {
									mutablePos.set(wx, desiredY + 1, wz);
									chunk.setBlockState(mutablePos, SNOW_LAYER_STATE, 2);
								}
								placedAny = true;
							} else if (s < 0.20f && groundY <= waterLevel + 1) {
								mutablePos.set(wx, groundY, wz);
								chunk.setBlockState(mutablePos, RiverGeometry.pickBankEdgeState(
										wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, allowSand
								), 2);
								placedAny = true;
							}
						} else if (groundY < waterLevel && groundY >= waterLevel - 2 && s < 0.26f && !hasExistingWaterAtLevel) {
							// Łagodne, naturalne domknięcie płytkiego (1–2 b) zagłębienia przy linii wody, żeby rzeka nie wylewała się na stok
							float rimFade = RiverGeometry.smootherstep01(s / 0.26f);
							int rimY = Math.round(waterLevel - (waterLevel - groundY) * rimFade);
							if (rimY > groundY) {
								BlockState rimTop = RiverGeometry.pickBankEdgeState(
										wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, allowSand
								);
								for (int y = groundY + 1; y < rimY; y++) {
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, origSub, 2);
								}
								mutablePos.set(wx, rimY, wz);
								chunk.setBlockState(mutablePos, rimTop, 2);
								placedAny = true;
							}
						}
						if (s < 0.35f) {
							setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, waterLevel, bz,
									isCold ? frozenRiverBiome : riverBiome);
						}
					}
				}
			}
		}

		return placedAny;
	}

	private static boolean isInsideProtectedStructure(List<BoundingBox> boxes, int wx, int wz) {
		if (boxes == null || boxes.isEmpty()) {
			return false;
		}
		for (int i = 0, n = boxes.size(); i < n; i++) {
			BoundingBox bb = boxes.get(i);
			if (wx >= bb.minX() - 2 && wx <= bb.maxX() + 2
					&& wz >= bb.minZ() - 2 && wz <= bb.maxZ() + 2) {
				return true;
			}
		}
		return false;
	}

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

	private static boolean isSolidTerrainBlock(BlockState state) {
		return state.isSolidRender()
				&& !state.is(Blocks.ICE)
				&& !state.is(Blocks.POWDER_SNOW)
				&& !state.is(BlockTags.LOGS)
				&& !state.is(BlockTags.LEAVES)
				&& !state.is(BlockTags.PLANKS);
	}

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

	private static float clampFloat(float v, float min, float max) {
		return Math.max(min, Math.min(max, v));
	}

	private static int clampInt(int v, int min, int max) {
		return Math.max(min, Math.min(max, v));
	}
}
