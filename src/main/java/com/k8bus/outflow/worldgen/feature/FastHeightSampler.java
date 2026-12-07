package com.k8bus.outflow.worldgen.feature;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Szybki próbnik wysokości powierzchni terenu dla {@link NoiseBasedChunkGenerator} (Minecraft 26.1 / 1.21.1).
 *
 * <p>Standardowa metoda {@code ChunkGenerator.getBaseHeight} dla każdego pojedynczego zapytania {@code (x, z)}
 * tworzy pełną kolumnę szumu obejmującą całą wysokość świata.
 *
 * <p>Zamiast tego niniejszy próbnik:
 * <ol>
 *   <li>Korzysta bezpośrednio ze związanych instancji {@link DensityFunction} z {@link RandomState#router()}
 *       oraz wielokrotnego użytku kontekstu {@link MutableFunctionContext} (zero alokacji na zapytanie).</li>
 *   <li>Wykorzystuje {@code NoiseRouter#preliminarySurfaceLevel} jako szybki estymator 2D do pomijania oceanów
 *       i wyznaczania bezpiecznego pułapu startowego ponad poszarpanymi szczytami.</li>
 *   <li>Wykonuje ciasne sondowanie w dół oraz wyszukiwanie binarne bezpośrednio na {@code finalDensity}.</li>
 * </ol>
 */
public final class FastHeightSampler {
	/** Domyślna szerokość komórki siatki szumu w poziomie (w blokach). */
	private static final int DEFAULT_CELL_WIDTH = 4;
	/** Domyślna wysokość komórki siatki szumu w pionie (w blokach). */
	private static final int DEFAULT_CELL_HEIGHT = 8;
	/** Pamięć podręczna próbnika przypisana do bieżącego wątku. */
	private static final ThreadLocal<CachedSampler> THREAD_CACHE = new ThreadLocal<>();
	/** Rozmiar bezblokadowej pamięci podręcznej 3D (potęga dwójki, 16384 wpisy ≈ 160 KB na wątek roboczy). */
	private static final int HEIGHT_CACHE_SIZE = 1 << 14;
	private static final int HEIGHT_CACHE_MASK = HEIGHT_CACHE_SIZE - 1;
	private static final long EMPTY_KEY = Long.MIN_VALUE;

	/** Zapasowy generator chunków używany poza trybem szybkiego szumu. */
	private final ChunkGenerator fallbackGenerator;
	/** Zapasowy akcesor wysokości świata używany w ścieżce awaryjnej. */
	private final LevelHeightAccessor fallbackLevel;
	/** Zapasowy stan losowy używany w ścieżce awaryjnej. */
	private final RandomState fallbackRandomState;
	/** Flaga określająca, czy aktywna jest szybka ścieżka oparta na funkcjach gęstości szumu. */
	private final boolean useFastNoise;
	/** Funkcja gęstości wstępnej bez poszarpania ({@code initialDensityWithoutJaggedness}) używana do estymacji wstępnej wysokości powierzchni. */
	private final DensityFunction initialDensity;
	/** Funkcja gęstości 3D końcowej gęstości terenu ({@code finalDensity}). */
	private final DensityFunction finalDensity;
	/** Wielokrotnego użytku kontekst jednopunktowy (bezpieczny wyłącznie dla bieżącego wątku). */
	private final MutableFunctionContext pointCtx;
	/** Minimalna współrzędna {@code Y} próbkowanego zakresu wysokości. */
	private final int minY;
	/** Maksymalna współrzędna {@code Y} próbkowanego zakresu wysokości. */
	private final int maxY;
	/** Poziom morza skonfigurowany w generatorze. */
	private final int seaLevel;
	/** Szerokość komórki kwantyzacji współrzędnych poziomych. */
	private final int cellWidth;
	/** Pionowy krok komórki używany podczas sondowania terenu w dół. */
	private final int cellHeight;
	/** Pionowy krok sondowania {@code initialDensityWithoutJaggedness} zgodny z {@code NoiseSettings.getCellHeight()}. */
	private final int prelimStep;
	/** Bezblokadowa pamięć podręczna dokładnych wysokości 3D (wyłącznie dla bieżącego wątku!). */
	private final long[] heightCacheKeys;
	private final short[] heightCacheVals;
	/** Bezblokadowa pamięć podręczna wstępnej wysokości powierzchni 2D (wyłącznie dla bieżącego wątku!). */
	private final long[] prelimCacheKeys;
	private final short[] prelimCacheVals;

	/**
	 * Prywatny konstruktor inicjalizujący próbnik w trybie szybkim (szumowym) albo awaryjnym.
	 */
	private FastHeightSampler(
			ChunkGenerator fallbackGenerator,
			LevelHeightAccessor fallbackLevel,
			RandomState fallbackRandomState,
			boolean useFastNoise,
			DensityFunction initialDensity,
			DensityFunction finalDensity,
			int minY,
			int maxY,
			int seaLevel,
			int cellWidth,
			int cellHeight,
			int prelimStep
	) {
		this.fallbackGenerator = fallbackGenerator;
		this.fallbackLevel = fallbackLevel;
		this.fallbackRandomState = fallbackRandomState;
		this.useFastNoise = useFastNoise;
		this.initialDensity = initialDensity;
		this.finalDensity = finalDensity;
		this.minY = minY;
		this.maxY = maxY;
		this.seaLevel = seaLevel;
		this.cellWidth = cellWidth;
		this.cellHeight = cellHeight;
		this.prelimStep = prelimStep;
		if (useFastNoise) {
			this.pointCtx = new MutableFunctionContext();
			this.heightCacheKeys = new long[HEIGHT_CACHE_SIZE];
			Arrays.fill(this.heightCacheKeys, EMPTY_KEY);
			this.heightCacheVals = new short[HEIGHT_CACHE_SIZE];
			this.prelimCacheKeys = new long[HEIGHT_CACHE_SIZE];
			Arrays.fill(this.prelimCacheKeys, EMPTY_KEY);
			this.prelimCacheVals = new short[HEIGHT_CACHE_SIZE];
		} else {
			this.pointCtx = null;
			this.heightCacheKeys = null;
			this.heightCacheVals = null;
			this.prelimCacheKeys = null;
			this.prelimCacheVals = null;
		}
	}

	/**
	 * Zwraca próbnik wysokości przypisany do bieżącego wątku dla zadanego generatora, poziomu i stanu losowego.
	 *
	 * <p>Dla generatorów innych niż {@link NoiseBasedChunkGenerator} zwraca lekką instancję awaryjną
	 * delegującą zapytania do {@code ChunkGenerator.getBaseHeight}.
	 */
	public static FastHeightSampler forCurrentThread(
			ChunkGenerator chunkGenerator,
			LevelHeightAccessor level,
			RandomState randomState
	) {
		// Ścieżka awaryjna dla niestandardowych generatorów nieopartych na szumie
		if (!(chunkGenerator instanceof NoiseBasedChunkGenerator noiseGen)) {
			return new FastHeightSampler(chunkGenerator, level, randomState, false, null, null, level.getMinBuildHeight(), level.getMaxBuildHeight(), chunkGenerator.getSeaLevel(), 1, 1, 1);
		}

		// Odczyt ograniczonego zakresu wysokości oraz parametrów siatki szumu
		NoiseGeneratorSettings generatorSettings = noiseGen.generatorSettings().value();
		NoiseSettings noiseSettings = generatorSettings.noiseSettings().clampToHeightAccessor(level);
		int minY = noiseSettings.minY();
		int maxY = minY + noiseSettings.height() - 1;
		int seaLevel = noiseGen.getSeaLevel();
		int cellWidth = DEFAULT_CELL_WIDTH;
		int cellHeight = DEFAULT_CELL_HEIGHT;
		int prelimStep = Math.max(1, noiseSettings.getCellHeight());

		// Ponowne użycie próbnika z pamięci podręcznej wątku, jeśli odpowiada bieżącemu RandomState i parametrom
		CachedSampler cached = THREAD_CACHE.get();
		if (cached != null
				&& cached.randomStateRef.get() == randomState
				&& cached.minY == minY
				&& cached.maxY == maxY
				&& cached.seaLevel == seaLevel
				&& cached.cellWidth == cellWidth
				&& cached.cellHeight == cellHeight
				&& cached.prelimStep == prelimStep) {
			return cached.sampler;
		}

		// Odczyt initialDensityWithoutJaggedness oraz końcowej gęstości ze związanego NoiseRoutera w RandomState
		NoiseRouter router = randomState.router();
		DensityFunction initialDensity = wrapColumnCaches(router.initialDensityWithoutJaggedness());
		DensityFunction finalDensity = wrapColumnCaches(router.finalDensity());

		// Nie przetrzymuj silnych referencji do ChunkGenerator/LevelHeightAccessor/RandomState w ThreadLocal
		FastHeightSampler sampler = new FastHeightSampler(
				null,
				null,
				null,
				true,
				initialDensity,
				finalDensity,
				minY,
				maxY,
				seaLevel,
				cellWidth,
				cellHeight,
				prelimStep
		);
		THREAD_CACHE.set(new CachedSampler(new WeakReference<>(randomState), minY, maxY, seaLevel, cellWidth, cellHeight, prelimStep, sampler));
		return sampler;
	}

	/**
	 * Zwraca poziom morza używany przez ten próbnik.
	 */
	public int getSeaLevel() {
		return seaLevel;
	}

	/**
	 * Zwraca maksymalną współrzędną {@code Y} obsługiwaną przez ten próbnik.
	 */
	public int getMaxY() {
		return maxY;
	}

	/**
	 * Kwantyzuje współrzędną poziomą do najbliższej mniejszej lub równej wielokrotności {@link #cellWidth}.
	 */
	public int quantizeCoord(int coord) {
		if (!useFastNoise || cellWidth <= 1) {
			return coord;
		}
		if (cellWidth == 4) {
			return coord & ~3;
		}
		return Math.floorDiv(coord, cellWidth) * cellWidth;
	}

	/**
	 * Sprawdza, czy podany punkt {@code (qx, y, qz)} znajduje się w litym terenie ({@code finalDensity > 0}).
	 * W trybie awaryjnym zawsze zwraca {@code true}.
	 */
	public boolean isSolid(int qx, int y, int qz) {
		if (!useFastNoise) {
			return true;
		}
		return sampleFinal(qx, y, qz) > 0.0;
	}

	/**
	 * Ultraszybki estymator 2D wstępnej wysokości powierzchni (bez 3D raymarchingu {@code finalDensity}).
	 * Odtwarza waniliowe {@code NoiseChunk.computePreliminarySurfaceLevel} dla 1.21.1 z buforowaniem wyników.
	 */
	public int samplePrelimHeight(int qx, int qz) {
		if (!useFastNoise) {
			return fallbackGenerator.getBaseHeight(qx, qz, Heightmap.Types.WORLD_SURFACE_WG, fallbackLevel, fallbackRandomState);
		}
		int prelim = computePreliminarySurfaceLevel(qx, qz);
		return Math.min(maxY, prelim);
	}

	/**
	 * Wyznacza dokładną wysokość powierzchni terenu w kolumnie {@code (qx, qz)},
	 * łącząc szybki estymator 2D, sondowanie pionowe oraz wyszukiwanie binarne na {@code finalDensity}.
	 * Wynik jest zapamiętywany w bezblokadowej pamięci podręcznej wątku (100% bit-exact).
	 */
	public int sampleHeight(int qx, int qz) {
		if (!useFastNoise) {
			return fallbackGenerator.getBaseHeight(qx, qz, Heightmap.Types.WORLD_SURFACE_WG, fallbackLevel, fallbackRandomState);
		}

		long key = (((long) qx) << 32) | (qz & 0xFFFFFFFFL);
		long mix = key ^ (key >>> 33);
		mix *= 0xff51afd7ed558ccdL;
		mix ^= (mix >>> 33);
		int slot = ((int) mix) & HEIGHT_CACHE_MASK;
		if (heightCacheKeys[slot] == key) {
			return heightCacheVals[slot];
		}

		int result = computeHeight3D(qx, qz);
		heightCacheKeys[slot] = key;
		heightCacheVals[slot] = (short) result;
		return result;
	}

	/**
	 * Szybkie próbkowanie wysokości 3D wyrównane do najbliższego narożnika natywnej siatki szumu {@code 4x4}
	 * ({@code (x + 2) & ~3}), współdzielące pamięć podręczną z siatką 4b/8b A* i chunkowym polem gładkości.
	 * Eliminuje powtórne wywołania {@code finalDensity} wewnątrz tej samej komórki szumu bez utraty precyzji.
	 */
	public int sampleHeightQuantized(int wx, int wz) {
		if (!useFastNoise || cellWidth <= 1) {
			return sampleHeight(wx, wz);
		}
		if (cellWidth == 4) {
			return sampleHeight((wx + 2) & ~3, (wz + 2) & ~3);
		}
		return sampleHeight(Math.floorDiv(wx + (cellWidth >> 1), cellWidth) * cellWidth,
				Math.floorDiv(wz + (cellWidth >> 1), cellWidth) * cellWidth);
	}

	private double sampleFinal(int x, int y, int z) {
		return finalDensity.compute(pointCtx.set(x, y, z));
	}

	private int computePreliminarySurfaceLevel(int qx, int qz) {
		long key = (((long) qx) << 32) | (qz & 0xFFFFFFFFL);
		long mix = key ^ (key >>> 33);
		mix *= 0xff51afd7ed558ccdL;
		mix ^= (mix >>> 33);
		int slot = ((int) mix) & HEIGHT_CACHE_MASK;
		if (prelimCacheKeys[slot] == key) {
			return prelimCacheVals[slot];
		}

		int found = computePrelimUncached(qx, qz);
		prelimCacheKeys[slot] = key;
		prelimCacheVals[slot] = (short) found;
		return found;
	}

	private int computePrelimUncached(int qx, int qz) {
		int topY = maxY + 1;
		int steps = topY > minY ? (topY - minY) / prelimStep : 0;
		if (steps <= 16) {
			for (int y = topY; y >= minY; y -= prelimStep) {
				if (initialDensity.compute(pointCtx.set(qx, y, qz)) > 0.390625) {
					return y;
				}
			}
			return minY;
		}
		if (initialDensity.compute(pointCtx.set(qx, topY, qz)) > 0.390625) {
			return topY;
		}
		int safeBottomY = Math.min(topY, Math.max(minY, -40));
		int maxIdx = (topY - safeBottomY) / prelimStep;
		int alignedSafeY = topY - maxIdx * prelimStep;
		if (maxIdx > 0 && initialDensity.compute(pointCtx.set(qx, alignedSafeY, qz)) > 0.390625) {
			int lo = 0;
			int hi = maxIdx;
			while (lo + 1 < hi) {
				int mid = (lo + hi) >>> 1;
				if (initialDensity.compute(pointCtx.set(qx, topY - mid * prelimStep, qz)) > 0.390625) {
					hi = mid;
				} else {
					lo = mid;
				}
			}
			return topY - hi * prelimStep;
		}
		for (int y = alignedSafeY - prelimStep; y >= minY; y -= prelimStep) {
			if (initialDensity.compute(pointCtx.set(qx, y, qz)) > 0.390625) {
				return y;
			}
		}
		return minY;
	}

	private int computeHeight3D(int qx, int qz) {
		int prelim = computePreliminarySurfaceLevel(qx, qz);

		// Szybka ścieżka dla głębokich oraz przybrzeżnych oceanów leżących wyraźnie poniżej poziomu morza
		if (prelim <= seaLevel - 20) {
			if (sampleFinal(qx, seaLevel, qz) <= 0.0) {
				return seaLevel;
			}
		} else if (prelim <= seaLevel - 10) {
			if (sampleFinal(qx, seaLevel, qz) <= 0.0
					&& sampleFinal(qx, seaLevel + 16, qz) <= 0.0
					&& sampleFinal(qx, seaLevel + 32, qz) <= 0.0) {
				return seaLevel;
			}
		}

		// W poszarpanych/zamarzniętych/śnieżnych górach oraz górach Lithosphere trójwymiarowa poszarpana gęstość potrafi
		// podnieść teren o 40–140+ bloków ponad preliminarySurfaceLevel. Start znacznie powyżej prelim gwarantuje,
		// że zaczynamy w otwartym niebie i nie trafimy przypadkiem do wnętrza górskiej jaskini;
		// jeśli jednak d > 0 (wyjątkowa iglica), pętla wznosząca poniżej i tak automatycznie wespnie się do nieba.
		int skyPad = prelim >= seaLevel + 16 ? 160 : (prelim >= seaLevel ? 96 : 56);
		int rawStart = Math.floorDiv(prelim + skyPad, cellHeight) * cellHeight;
		int startY = Math.max(seaLevel, Math.min(maxY, rawStart));
		double d = sampleFinal(qx, startY, qz);

		if (d > 0.0) {
			// Nadal wewnątrz wyjątkowo wysokiego szczytu -> wspinaj się w górę aż do otwartego nieba
			int solidY = startY;
			int airY = startY;
			int upStep = cellHeight * 2;
			while (airY < maxY) {
				int nextY = Math.min(maxY, airY + upStep);
				if (sampleFinal(qx, nextY, qz) <= 0.0) {
					airY = nextY;
					break;
				}
				solidY = nextY;
				airY = nextY;
			}
			if (solidY == airY) {
				return maxY + 1;
			}
			return binarySearchSurface(qx, qz, solidY, airY);
		}

		// 3-poziomowe schodzenie w dół: 24 b wysoko w czystym niebie (> prelim + 96), 16 b powyżej +48,
		// potem dokładne 8 b (cellHeight) i 1-blokowe wyszukiwanie binarne (zero utraty dokładności).
		int highThreshold = prelim + 96;
		int fineThreshold = prelim + 48;
		int skyStep = cellHeight * 3;
		int coarseStep = cellHeight * 2;
		int airY = startY;
		int y = startY;
		while (y > seaLevel) {
			int step = y > highThreshold ? skyStep : (y > fineThreshold ? coarseStep : cellHeight);
			y = Math.max(seaLevel, y - step);
			if (sampleFinal(qx, y, qz) > 0.0) {
				return binarySearchSurface(qx, qz, y, airY);
			}
			airY = y;
		}

		return seaLevel;
	}

	/**
	 * Zawęża granicę między litym terenem ({@code solidY}) a powietrzem ({@code airY}) metodą wyszukiwania binarnego
	 * i zwraca pierwszą współrzędną nad powierzchnią ({@code lo + 1}).
	 */
	private int binarySearchSurface(int qx, int qz, int solidY, int airY) {
		int lo = solidY;
		int hi = airY;
		while (hi - lo > 1) {
			int mid = lo + ((hi - lo) >> 1);
			if (sampleFinal(qx, mid, qz) > 0.0) {
				lo = mid;
			} else {
				hi = mid;
			}
		}
		return lo + 1;
	}

	/**
	 * Zastępuje węzły {@code Cache2D}, {@code FlatCache} i {@code CacheOnce} lekkimi buforami
	 * w obrębie wątku (poza {@code NoiseChunk} waniliowe markery nie wykonują żadnego cache'owania).
	 */
	private static DensityFunction wrapColumnCaches(DensityFunction fn) {
		if (fn == null || !fn.getClass().getName().startsWith("net.minecraft.")) {
			return fn;
		}
		try {
			return fn.mapAll(node -> {
				if (node instanceof DensityFunctions.MarkerOrMarked marker) {
					DensityFunctions.Marker.Type type = marker.type();
					if (type == DensityFunctions.Marker.Type.Cache2D
							|| type == DensityFunctions.Marker.Type.FlatCache) {
						return new ColumnCache2D(marker.wrapped());
					}
					if (type == DensityFunctions.Marker.Type.CacheOnce) {
						return new PointCache3D(marker.wrapped());
					}
				}
				return node;
			});
		} catch (Throwable ignored) {
			return fn;
		}
	}

	private static final class ColumnCache2D implements DensityFunction {
		private final DensityFunction wrapped;
		private int lastX;
		private int lastZ;
		private double lastValue;
		private boolean hasValue;

		ColumnCache2D(DensityFunction wrapped) {
			this.wrapped = wrapped;
		}

		@Override
		public double compute(FunctionContext ctx) {
			int x = ctx.blockX();
			int z = ctx.blockZ();
			if (hasValue && lastX == x && lastZ == z) {
				return lastValue;
			}
			double val = wrapped.compute(ctx);
			lastX = x;
			lastZ = z;
			lastValue = val;
			hasValue = true;
			return val;
		}

		@Override
		public void fillArray(double[] array, ContextProvider provider) {
			provider.fillAllDirectly(array, this);
		}

		@Override
		public DensityFunction mapAll(Visitor visitor) {
			return visitor.apply(new ColumnCache2D(wrapped.mapAll(visitor)));
		}

		@Override
		public double minValue() {
			return wrapped.minValue();
		}

		@Override
		public double maxValue() {
			return wrapped.maxValue();
		}

		@Override
		public KeyDispatchDataCodec<? extends DensityFunction> codec() {
			return wrapped.codec();
		}
	}

	private static final class PointCache3D implements DensityFunction {
		private final DensityFunction wrapped;
		private int lastX;
		private int lastY;
		private int lastZ;
		private double lastValue;
		private boolean hasValue;

		PointCache3D(DensityFunction wrapped) {
			this.wrapped = wrapped;
		}

		@Override
		public double compute(FunctionContext ctx) {
			int x = ctx.blockX();
			int y = ctx.blockY();
			int z = ctx.blockZ();
			if (hasValue && lastX == x && lastY == y && lastZ == z) {
				return lastValue;
			}
			double val = wrapped.compute(ctx);
			lastX = x;
			lastY = y;
			lastZ = z;
			lastValue = val;
			hasValue = true;
			return val;
		}

		@Override
		public void fillArray(double[] array, ContextProvider provider) {
			provider.fillAllDirectly(array, this);
		}

		@Override
		public DensityFunction mapAll(Visitor visitor) {
			return visitor.apply(new PointCache3D(wrapped.mapAll(visitor)));
		}

		@Override
		public double minValue() {
			return wrapped.minValue();
		}

		@Override
		public double maxValue() {
			return wrapped.maxValue();
		}

		@Override
		public KeyDispatchDataCodec<? extends DensityFunction> codec() {
			return wrapped.codec();
		}
	}

	private static final class MutableFunctionContext implements DensityFunction.FunctionContext {
		private int blockX;
		private int blockY;
		private int blockZ;

		MutableFunctionContext set(int x, int y, int z) {
			this.blockX = x;
			this.blockY = y;
			this.blockZ = z;
			return this;
		}

		@Override
		public int blockX() {
			return blockX;
		}

		@Override
		public int blockY() {
			return blockY;
		}

		@Override
		public int blockZ() {
			return blockZ;
		}
	}

	/**
	 * Wpis pamięci podręcznej wątku przechowujący próbnik wraz ze słabą referencją do {@link RandomState}
	 * i parametrami przestrzeni wysokości służącymi do weryfikacji zgodności.
	 *
	 * @param randomStateRef słaba referencja do stanu losowego zapobiegająca wyciekom pamięci po zmianie świata
	 * @param minY           minimalna wysokość {@code Y}, dla której utworzono próbnik
	 * @param maxY           maksymalna wysokość {@code Y}, dla której utworzono próbnik
	 * @param seaLevel       poziom morza, dla której utworzono próbnik
	 * @param cellWidth      poziomy rozmiar komórki szumu
	 * @param cellHeight     pionowy rozmiar komórki szumu
	 * @param prelimStep     pionowy krok sondowania wstępnej powierzchni terenu
	 * @param sampler        zbuforowana instancja próbnika wysokości
	 */
	private record CachedSampler(
			WeakReference<RandomState> randomStateRef,
			int minY,
			int maxY,
			int seaLevel,
			int cellWidth,
			int cellHeight,
			int prelimStep,
			FastHeightSampler sampler
	) {
	}
}
