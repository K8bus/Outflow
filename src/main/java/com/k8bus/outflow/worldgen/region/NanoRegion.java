package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.feature.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.feature.OutflowRiverSystem;
import java.util.concurrent.CompletableFuture;

/**
 * Poziom 3 — Lokalny kafelek rzeźbienia terenu {@code 64x64} bloków ({@code 4x4} chunki) współdzielony przez 16 chunków.
 *
 * <p>Zarówno w profilu Vanilla, jak i Lithosphere ma zawsze stały rozmiar {@code 64x64} bloków,
 * dzięki czemu jego bufory kolumnowe o rozdzielczości 1 bloku ({@code 4096} komórek) pozostają małe
 * i przyjazne dla pamięci podręcznej L2 procesora. Kafelki, których {@link MacroRegion.NanoBucket}
 * jest pusty, natychmiast zwracają współdzielony obiekt {@link #EMPTY} bez alokacji na stercie.
 *
 * <p>Przechowuje zunifikowane pola kolumnowe do rzeźbienia oraz bezpośrednie referencje do kubełka dla:
 * <ul>
 *   <li>jezior wypełnionych algorytmem Priority-Flood oraz ich stref brzegowych ({@link AlpineTarnFeature.LakeBasinData}),</li>
 *   <li>rzek i wodospadów (mikromeandry, poziomy dna i lustra wody, strefy brzegowe),</li>
 *   <li>alpejskich lodowców z 2D przybliżenia płytkiego lodu ({@link SiaGlacierField}),</li>
 *   <li>spiętrzeń lodu (torosów) na brzegach zimnych jezior równinnych (wałów bazowych i intensywności płyt).</li>
 * </ul>
 */
public final class NanoRegion {
	/** Przesunięcie bitowe rozmiaru kafelka Nano ({@code 1 << 6 = 64} bloki). */
	public static final int NANO_SHIFT = 6;
	/** Długość boku kafelka Nano w blokach (64 bloki = 4x4 chunki). */
	public static final int NANO_SIZE = 1 << NANO_SHIFT;
	/** Maska bitowa do wyznaczania lokalnej współrzędnej w obrębie kafelka (0..63). */
	public static final int NANO_MASK = NANO_SIZE - 1;
	/** Liczba kolumn 1x1 w pojedynczym kafelku Nano (4096 kolumn). */
	public static final int NANO_AREA = NANO_SIZE * NANO_SIZE;

	/** Flaga kolumny: koryto lub nurt rzeki. */
	public static final short FLAG_RIVER = 1 << 0;
	/** Flaga kolumny: strefa wodospadu. */
	public static final short FLAG_WATERFALL = 1 << 1;
	/** Flaga kolumny: pokrywa lodu lodowcowego lub torosu. */
	public static final short FLAG_GLACIER = 1 << 2;
	/** Flaga kolumny: pionowa ściana (klif) cielenia lodowca. */
	public static final short FLAG_ICE_WALL = 1 << 3;
	/** Flaga kolumny: równinne spiętrzenie lodu brzegowego (toros). */
	public static final short FLAG_ICE_SHOVE = 1 << 4;
	/** Flaga kolumny: punkt przejścia lodowca przez portal graniczny. */
	public static final short FLAG_ICE_PORTAL = 1 << 5;
	/** Flaga kolumny: szczelina lodowcowa (crevasse). */
	public static final short FLAG_CREVASSE = 1 << 6;
	/** Flaga kolumny: wnętrze niecki jeziora. */
	public static final short FLAG_LAKE = 1 << 7;
	/** Flaga kolumny: strefa brzegowa (linia brzegowa) jeziora. */
	public static final short FLAG_LAKE_EDGE = 1 << 8;

	/** Współdzielona pusta instancja zwracana dla kafelków Nano bez żadnych obiektów hydro- i glacjalnych. */
	public static final NanoRegion EMPTY = new NanoRegion();

	/** Pamięć podręczna obliczonych kafelków Nano z deduplikacją współbieżnych obliczeń przez {@link CompletableFuture}. */
	private static final Cache<NanoCacheKey, CompletableFuture<NanoRegion>> CACHE = CacheBuilder.newBuilder()
			.maximumSize(2048L)
			.concurrencyLevel(32)
			.build();

	/** Klucz pamięci podręcznej identyfikujący kafelek Nano po ziarnie świata, współrzędnych i profilu. */
	private record NanoCacheKey(long seed, int nanoX, int nanoZ, RegionProfile profile) {
	}

	/** Czy kafelek jest pusty (nie zawiera żadnych jezior, rzek ani lodowców). */
	public final boolean empty;
	/** Współrzędna X kafelka w siatce Nano. */
	public final int nanoX;
	/** Współrzędna Z kafelka w siatce Nano. */
	public final int nanoZ;
	/** Minimalna współrzędna X bloku świata objętego tym kafelkiem. */
	public final int minBlockX;
	/** Minimalna współrzędna Z bloku świata objętego tym kafelkiem. */
	public final int minBlockZ;
	/** Profil skali regionów użyty podczas obliczania kafelka. */
	public final RegionProfile profile;
	/** Referencja do nadrzędnego regionu {@link MacroRegion}. */
	public final MacroRegion parentMacro;
	/** Przestrzenny kubełek cech z poziomu Macro nakładających się na ten kafelek Nano. */
	public final MacroRegion.NanoBucket bucket;
	/** Czas obliczenia kafelka w nanosekundach (do celów diagnostycznych). */
	public final long computeNanos;

	/** Maska bitowa flag cech ({@code FLAG_*}) dla każdej z 4096 kolumn kafelka. */
	private final short[] flags;
	/** Wysokość lustra wody jeziora w każdej kolumnie. */
	private final short[] lakeWaterY;
	/** Wysokość lustra wody rzeki w każdej kolumnie. */
	private final short[] riverWaterY;
	/** Wysokość dna koryta rzeki w każdej kolumnie. */
	private final short[] riverBedY;
	/** Dolna granica Y bryły lodu lodowcowego lub torosu w każdej kolumnie. */
	private final short[] iceBottomY;
	/** Górna granica Y bryły lodu lodowcowego lub torosu w każdej kolumnie. */
	private final short[] iceTopY;
	/** Intensywność ściany/spiętrzenia lodu (0..100) wykorzystywana przy rzeźbieniu 3D. */
	private final byte[] wallIntensity;

	/** Konstruktor tworzący współdzielony pusty kafelek {@link #EMPTY}. */
	private NanoRegion() {
		this.empty = true;
		this.nanoX = 0;
		this.nanoZ = 0;
		this.minBlockX = 0;
		this.minBlockZ = 0;
		this.profile = RegionProfile.VANILLA;
		this.parentMacro = null;
		this.bucket = MacroRegion.EMPTY_BUCKET;
		this.computeNanos = 0L;
		this.flags = null;
		this.lakeWaterY = null;
		this.riverWaterY = null;
		this.riverBedY = null;
		this.iceBottomY = null;
		this.iceTopY = null;
		this.wallIntensity = null;
	}

	/** Konstruktor inicjalizujący aktywny kafelek Nano gotowymi buforami kolumnowymi. */
	private NanoRegion(
			int nanoX,
			int nanoZ,
			RegionProfile profile,
			MacroRegion parentMacro,
			MacroRegion.NanoBucket bucket,
			short[] flags,
			short[] lakeWaterY,
			short[] riverWaterY,
			short[] riverBedY,
			short[] iceBottomY,
			short[] iceTopY,
			byte[] wallIntensity,
			long computeNanos
	) {
		this.empty = false;
		this.nanoX = nanoX;
		this.nanoZ = nanoZ;
		this.minBlockX = nanoX << NANO_SHIFT;
		this.minBlockZ = nanoZ << NANO_SHIFT;
		this.profile = profile;
		this.parentMacro = parentMacro;
		this.bucket = bucket;
		this.flags = flags;
		this.lakeWaterY = lakeWaterY;
		this.riverWaterY = riverWaterY;
		this.riverBedY = riverBedY;
		this.iceBottomY = iceBottomY;
		this.iceTopY = iceTopY;
		this.wallIntensity = wallIntensity;
		this.computeNanos = computeNanos;
	}

	/**
	 * Pobiera z pamięci podręcznej lub oblicza kafelek Nano o współrzędnych {@code (nanoX, nanoZ)},
	 * używając jego narożnego chunka jako wskazówki dla równoległego rozgrzewania siatek jezior.
	 */
	public static NanoRegion getOrCompute(RegionPos.RegionContext ctx, int nanoX, int nanoZ) {
		int hintChunkX = (nanoX << NANO_SHIFT) >> 4;
		int hintChunkZ = (nanoZ << NANO_SHIFT) >> 4;
		return getOrCompute(ctx, nanoX, nanoZ, hintChunkX, hintChunkZ);
	}

	/**
	 * Pobiera z pamięci podręcznej lub oblicza kafelek Nano z jawną wskazówką chunka {@code (hintChunkX, hintChunkZ)}.
	 * Natychmiast zwraca {@link #EMPTY}, jeśli odpowiadający mu kubełek w {@link MacroRegion} jest pusty.
	 */
	public static NanoRegion getOrCompute(
			RegionPos.RegionContext ctx,
			int nanoX,
			int nanoZ,
			int hintChunkX,
			int hintChunkZ
	) {
		RegionProfile profile = ctx.profile();
		int macroX = profile.nanoToMacro(nanoX);
		int macroZ = profile.nanoToMacro(nanoZ);
		MacroRegion macro = MacroRegion.getOrCompute(ctx, macroX, macroZ, hintChunkX, hintChunkZ);
		MacroRegion.NanoBucket bucket = macro.getNanoBucket(nanoX, nanoZ);
		if (bucket.isEmpty()) {
			return EMPTY;
		}

		NanoCacheKey key = new NanoCacheKey(ctx.worldSeed(), nanoX, nanoZ, profile);
		CompletableFuture<NanoRegion> existing = CACHE.getIfPresent(key);
		if (existing != null) {
			return existing.join();
		}

		CompletableFuture<NanoRegion> created = new CompletableFuture<>();
		CompletableFuture<NanoRegion> racer = CACHE.asMap().putIfAbsent(key, created);
		if (racer != null) {
			return racer.join();
		}

		try {
			NanoRegion computed = compute(macro, bucket, nanoX, nanoZ, profile);
			created.complete(computed);
			return computed;
		} catch (Throwable t) {
			CACHE.invalidate(key);
			created.completeExceptionally(t);
			throw t;
		}
	}

	/** Czyści pamięć podręczną wszystkich kafelków Nano. */
	public static void clearCache() {
		CACHE.invalidateAll();
	}

	/** Zwraca {@code true}, jeśli kafelek nie zawiera żadnych cech wodnych ani lodowcowych. */
	public boolean isEmpty() {
		return empty;
	}

	/** Zwraca tablicę jezior nakładających się na ten kafelek Nano. */
	public AlpineTarnFeature.LakeBasinData[] lakes() {
		return bucket.lakes();
	}

	/** Zwraca tablicę planów torosów/lodowców powiązanych z jeziorami w tym kafelku Nano. */
	public BasinGlacierSystem.BasinGlacierPlan[] lakeGlaciers() {
		return bucket.lakeGlaciers();
	}

	/** Zwraca tablicę planów samodzielnych lodowców dolinnych w tym kafelku Nano. */
	public BasinGlacierSystem.BasinGlacierPlan[] valleyGlaciers() {
		return bucket.valleyGlaciers();
	}

	/** Zwraca pole lodowcowe SIA nakładające się na ten kafelek lub {@code null}, gdy brak lodu SIA. */
	public SiaGlacierField siaGlacier() {
		return bucket.siaGlacier();
	}

	/** Zwraca zagęszczone rzeki regionalne i przybrzeżne meandrujące przecinające ten kafelek Nano. */
	public RegionalRiverSystem.RegionalRiver[] regionalRivers() {
		return bucket.regionalRivers();
	}

	/** Zwraca rzeki odpływowe z jezior przecinające ten kafelek Nano. */
	public OutflowRiverSystem.OutflowRiverData[] outflowRivers() {
		return bucket.outflowRivers();
	}

	/** Przelicza współrzędne świata {@code (wx, wz)} na płaski indeks kolumny (0..4095) w buforach kafelka. */
	public int localIndex(int wx, int wz) {
		return ((wz & NANO_MASK) << NANO_SHIFT) | (wx & NANO_MASK);
	}

	/** Zwraca maskę flag cech ({@code FLAG_*}) dla kolumny świata {@code (wx, wz)}. */
	public short flagsAt(int wx, int wz) {
		return empty ? 0 : flags[localIndex(wx, wz)];
	}

	/** Sprawdza, czy w kolumnie świata {@code (wx, wz)} ustawiona jest wskazana flaga. */
	public boolean hasFlag(int wx, int wz, short flag) {
		return !empty && (flags[localIndex(wx, wz)] & flag) != 0;
	}

	/** Zwraca wysokość lustra jeziora w kolumnie {@code (wx, wz)} lub {@link Short#MIN_VALUE}, jeśli brak jeziora. */
	public int lakeWaterYAt(int wx, int wz) {
		if (empty) return Short.MIN_VALUE;
		int idx = localIndex(wx, wz);
		return (flags[idx] & (FLAG_LAKE | FLAG_LAKE_EDGE)) != 0 ? lakeWaterY[idx] : Short.MIN_VALUE;
	}

	/** Zwraca wysokość lustra rzeki w kolumnie {@code (wx, wz)} lub {@link Short#MIN_VALUE}, jeśli brak rzeki. */
	public int riverWaterYAt(int wx, int wz) {
		if (empty) return Short.MIN_VALUE;
		int idx = localIndex(wx, wz);
		return (flags[idx] & FLAG_RIVER) != 0 ? riverWaterY[idx] : Short.MIN_VALUE;
	}

	/** Zwraca wysokość dna koryta rzeki w kolumnie {@code (wx, wz)} lub {@link Short#MIN_VALUE}, jeśli brak rzeki. */
	public int riverBedYAt(int wx, int wz) {
		if (empty) return Short.MIN_VALUE;
		int idx = localIndex(wx, wz);
		return (flags[idx] & FLAG_RIVER) != 0 ? riverBedY[idx] : Short.MIN_VALUE;
	}

	/** Zwraca dolny poziom Y lodu w kolumnie {@code (wx, wz)} lub {@link Short#MIN_VALUE}, jeśli brak lodu. */
	public int iceBottomYAt(int wx, int wz) {
		if (empty) return Short.MIN_VALUE;
		int idx = localIndex(wx, wz);
		return (flags[idx] & FLAG_GLACIER) != 0 ? iceBottomY[idx] : Short.MIN_VALUE;
	}

	/** Zwraca górny poziom Y lodu w kolumnie {@code (wx, wz)} lub {@link Short#MIN_VALUE}, jeśli brak lodu. */
	public int iceTopYAt(int wx, int wz) {
		if (empty) return Short.MIN_VALUE;
		int idx = localIndex(wx, wz);
		return (flags[idx] & FLAG_GLACIER) != 0 ? iceTopY[idx] : Short.MIN_VALUE;
	}

	/** Zwraca intensywność ściany/spiętrzenia z zakresu {@code 0..100} używaną przez rzeźbiarze 3D poziomu Nano. */
	public int wallIntensityAt(int wx, int wz) {
		return empty ? 0 : (wallIntensity[localIndex(wx, wz)] & 0xFF);
	}

	/**
	 * Rasteryzuje wszystkie obiekty z kubełka {@link MacroRegion.NanoBucket} (jeziora, torosy,
	 * lodowce SIA oraz korytarze rzeczne) do płaskich buforów kolumnowych 64x64.
	 */
	private static NanoRegion compute(
			MacroRegion macro,
			MacroRegion.NanoBucket bucket,
			int nanoX,
			int nanoZ,
			RegionProfile profile
	) {
		long startNanos = System.nanoTime();
		int minX = nanoX << NANO_SHIFT;
		int minZ = nanoZ << NANO_SHIFT;

		short[] flags = new short[NANO_AREA];
		short[] lakeWaterY = new short[NANO_AREA];
		short[] riverWaterY = new short[NANO_AREA];
		short[] riverBedY = new short[NANO_AREA];
		short[] iceBottomY = new short[NANO_AREA];
		short[] iceTopY = new short[NANO_AREA];
		byte[] wallIntensity = new byte[NANO_AREA];

		// 1. Rasteryzacja konturów jezior i ich linii brzegowych oraz wałów torosów ICE_SHOVE_PLAINS
		AlpineTarnFeature.LakeBasinData[] lakes = bucket.lakes();
		BasinGlacierSystem.BasinGlacierPlan[] lakeGlaciers = bucket.lakeGlaciers();
		BasinGlacierSystem.ColumnSample glacierSample = new BasinGlacierSystem.ColumnSample();
		for (int l = 0; l < lakes.length; l++) {
			AlpineTarnFeature.LakeBasinData lake = lakes[l];
			BasinGlacierSystem.BasinGlacierPlan glacierPlan = l < lakeGlaciers.length ? lakeGlaciers[l] : null;
			if (glacierPlan != null && glacierPlan.mode == CryoRegime.ICE_SHOVE_PLAINS) {
				int gx0 = Math.max(0, glacierPlan.minBlockX - minX);
				int gx1 = Math.min(NANO_SIZE - 1, glacierPlan.maxBlockX - minX);
				int gz0 = Math.max(0, glacierPlan.minBlockZ - minZ);
				int gz1 = Math.min(NANO_SIZE - 1, glacierPlan.maxBlockZ - minZ);
				if (gx0 <= gx1 && gz0 <= gz1) {
					short modeFlag = (short) (FLAG_GLACIER | FLAG_ICE_SHOVE);
					for (int lz = gz0; lz <= gz1; lz++) {
						int wz = minZ + lz;
						int row = lz << NANO_SHIFT;
						for (int lx = gx0; lx <= gx1; lx++) {
							int wx = minX + lx;
							BasinGlacierSystem.evaluateColumn(glacierPlan, wx, wz, glacierSample);
							if (glacierSample.hasIce) {
								int colIdx = row | lx;
								flags[colIdx] |= modeFlag;
								short bY = (short) glacierSample.iceBottomY;
								short tY = (short) glacierSample.iceTopY;
								if (iceBottomY[colIdx] == 0 || bY < iceBottomY[colIdx]) {
									iceBottomY[colIdx] = bY;
								}
								if (tY > iceTopY[colIdx]) {
									iceTopY[colIdx] = tY;
								}
								if (glacierSample.wallIntensity > wallIntensity[colIdx]) {
									wallIntensity[colIdx] = glacierSample.wallIntensity;
								}
							}
						}
					}
				}
			}

			// Wyznacz okno nakładania się jeziora na kafelek Nano i interpoluj dwuliniowo jego dno i maskę niecki
			int lx0 = Math.max(0, lake.minBlockX - minX);
			int lx1 = Math.min(NANO_SIZE - 1, lake.maxBlockX - minX);
			int lz0 = Math.max(0, lake.minBlockZ - minZ);
			int lz1 = Math.min(NANO_SIZE - 1, lake.maxBlockZ - minZ);
			if (lx0 > lx1 || lz0 > lz1) {
				continue;
			}
			int cellShift = lake.cellShift;
			int cellMask = (1 << cellShift) - 1;
			double invCellSize = 1.0 / (1 << cellShift);
			int lakeCellMinX = lake.cellMinX;
			int lakeCellMinZ = lake.cellMinZ;
			int gridW = lake.gridW;
			int gridH = lake.gridH;
			byte[] inBasin = lake.inBasin;
			short[] cornerHeights = lake.cornerHeights;
			int waterLevel = lake.waterLevel;
			short waterLevelShort = (short) waterLevel;

			for (int lz = lz0; lz <= lz1; lz++) {
				int wz = minZ + lz;
				int gz = (wz >> cellShift) - lakeCellMinZ;
				if (gz < 0 || gz + 1 >= gridH) {
					continue;
				}
				double fz = (wz & cellMask) * invCellSize;
				int row = lz << NANO_SHIFT;
				int gRow = gz * gridW;

				for (int lx = lx0; lx <= lx1; lx++) {
					int wx = minX + lx;
					int gx = (wx >> cellShift) - lakeCellMinX;
					if (gx < 0 || gx + 1 >= gridW) {
						continue;
					}
					int idx00 = gRow + gx;
					int idx01 = idx00 + gridW;
					byte b00 = inBasin[idx00];
					byte b10 = inBasin[idx00 + 1];
					byte b01 = inBasin[idx01];
					byte b11 = inBasin[idx01 + 1];
					int basinCorners = b00 + b10 + b01 + b11;
					if (basinCorners == 0) {
						continue;
					}

					double fx = (wx & cellMask) * invCellSize;
					double h0 = cornerHeights[idx00] + (cornerHeights[idx00 + 1] - cornerHeights[idx00]) * fx;
					double h1 = cornerHeights[idx01] + (cornerHeights[idx01 + 1] - cornerHeights[idx01]) * fx;
					double interpH = h0 + (h1 - h0) * fz;

					double w0 = b00 + (b10 - b00) * fx;
					double w1 = b01 + (b11 - b01) * fx;
					double basinWeight = w0 + (w1 - w0) * fz;

					boolean inWaterContour = basinCorners == 4 || (basinWeight >= 0.35 && interpH <= waterLevel + 0.5);
					int colIdx = row | lx;
					if (inWaterContour) {
						flags[colIdx] |= FLAG_LAKE;
						if (basinCorners < 4 || waterLevel - interpH <= 3.5) {
							flags[colIdx] |= FLAG_LAKE_EDGE;
						}
						if (lakeWaterY[colIdx] == 0 || waterLevelShort > lakeWaterY[colIdx]) {
							lakeWaterY[colIdx] = waterLevelShort;
						}
					} else if (basinWeight >= 0.20 && interpH <= waterLevel + 1.8) {
						flags[colIdx] |= FLAG_LAKE_EDGE;
						if (lakeWaterY[colIdx] == 0 || waterLevelShort > lakeWaterY[colIdx]) {
							lakeWaterY[colIdx] = waterLevelShort;
						}
					}
				}
			}
		}

		// 2. Rasteryzacja pola alpejskiego lodowca 2D SIA do kolumn kafelka Nano
		SiaGlacierField sia = bucket.siaGlacier();
		if (sia != null && !sia.isEmpty()) {
			SiaGlacierField.ColumnSample siaSample = new SiaGlacierField.ColumnSample();
			for (int lz = 0; lz < NANO_SIZE; lz++) {
				int wz = minZ + lz;
				int row = lz << NANO_SHIFT;
				for (int lx = 0; lx < NANO_SIZE; lx++) {
					int wx = minX + lx;
					sia.evaluateColumn(wx, wz, siaSample);
					if (siaSample.hasIce) {
						int colIdx = row | lx;
						flags[colIdx] |= siaSample.isSheerCliff
								? (short) (FLAG_GLACIER | FLAG_ICE_WALL)
								: FLAG_GLACIER;
						if (siaSample.isCrevasse) {
							flags[colIdx] |= FLAG_CREVASSE;
						}
						short bY = (short) siaSample.iceBottomY;
						short tY = (short) siaSample.iceTopY;
						if (iceBottomY[colIdx] == 0 || bY < iceBottomY[colIdx]) {
							iceBottomY[colIdx] = bY;
						}
						if (tY > iceTopY[colIdx]) {
							iceTopY[colIdx] = tY;
						}
						if (siaSample.wallIntensity > wallIntensity[colIdx]) {
							wallIntensity[colIdx] = siaSample.wallIntensity;
						}
					} else if (siaSample.isImpoundedLake && siaSample.impoundedWaterY != Short.MIN_VALUE) {
						int colIdx = row | lx;
						short impY = (short) siaSample.impoundedWaterY;
						flags[colIdx] |= FLAG_LAKE;
						if (lakeWaterY[colIdx] == 0 || impY > lakeWaterY[colIdx]) {
							lakeWaterY[colIdx] = impY;
						}
					}
				}
			}
		}

		// 3. Rasteryzacja zagęszczonych rzek regionalnych i przybrzeżnych meandrów do kolumn kafelka Nano
		RegionalRiverSystem.RegionalRiver[] regionalRivers = bucket.regionalRivers();
		if (regionalRivers.length > 0) {
			for (int r = 0; r < regionalRivers.length; r++) {
				RegionalRiverSystem.RegionalRiver river = regionalRivers[r];
				int nodeCount = river.nodeX.length;
				for (int s = 0; s < nodeCount - 1; s++) {
					float x0 = river.nodeX[s];
					float z0 = river.nodeZ[s];
					float x1 = river.nodeX[s + 1];
					float z1 = river.nodeZ[s + 1];
					float hw0 = river.halfWidth[s];
					float hw1 = river.halfWidth[s + 1];
					float maxHw = Math.max(hw0, hw1);
					int pad = (int) Math.ceil(maxHw) + 2;

					int lx0 = Math.max(0, (int) Math.floor(Math.min(x0, x1)) - pad - minX);
					int lx1 = Math.min(NANO_SIZE - 1, (int) Math.ceil(Math.max(x0, x1)) + pad - minX);
					int lz0 = Math.max(0, (int) Math.floor(Math.min(z0, z1)) - pad - minZ);
					int lz1 = Math.min(NANO_SIZE - 1, (int) Math.ceil(Math.max(z0, z1)) + pad - minZ);
					if (lx0 > lx1 || lz0 > lz1) {
						continue;
					}

					double dx = x1 - x0;
					double dz = z1 - z0;
					double lenSq = dx * dx + dz * dz;
					boolean waterfallSeg = Math.abs(river.waterY[s] - river.waterY[s + 1]) >= 2;

					for (int lz = lz0; lz <= lz1; lz++) {
						int wz = minZ + lz;
						int row = lz << NANO_SHIFT;
						for (int lx = lx0; lx <= lx1; lx++) {
							int wx = minX + lx;
							double t = lenSq > 1.0e-6 ? ((wx - x0) * dx + (wz - z0) * dz) / lenSq : 0.0;
							if (t < 0.0) t = 0.0;
							else if (t > 1.0) t = 1.0;

							double px = x0 + dx * t;
							double pz = z0 + dz * t;
							double dist = Math.hypot(wx - px, wz - pz);
							double hw = hw0 + (hw1 - hw0) * t;
							if (dist <= hw) {
								int idx = row | lx;
								int wy = (int) Math.round(river.waterY[s] + (river.waterY[s + 1] - river.waterY[s]) * t);
								double dInterp = river.depth[s] + (river.depth[s + 1] - river.depth[s]) * t;
								int depth = Math.max(1, (int) Math.round((1.0 - dist / Math.max(1.0, hw)) * dInterp));
								flags[idx] |= waterfallSeg ? (short) (FLAG_RIVER | FLAG_WATERFALL) : FLAG_RIVER;
								riverWaterY[idx] = (short) wy;
								riverBedY[idx] = (short) (wy - depth);
							}
						}
					}
				}
			}
		} else {
			MacroRegion.RiverCorridor[] rivers = bucket.rivers();
			for (int r = 0; r < rivers.length; r++) {
				MacroRegion.RiverCorridor river = rivers[r];
				int nodeCount = river.nodeX.length;
				for (int s = 0; s < nodeCount - 1; s++) {
					int x0 = river.nodeX[s];
					int z0 = river.nodeZ[s];
					int x1 = river.nodeX[s + 1];
					int z1 = river.nodeZ[s + 1];
					float hw0 = river.halfWidth[s];
					float hw1 = river.halfWidth[s + 1];
					float maxHw = Math.max(hw0, hw1);
					int pad = (int) Math.ceil(maxHw) + 2;

					int lx0 = Math.max(0, Math.min(x0, x1) - pad - minX);
					int lx1 = Math.min(NANO_SIZE - 1, Math.max(x0, x1) + pad - minX);
					int lz0 = Math.max(0, Math.min(z0, z1) - pad - minZ);
					int lz1 = Math.min(NANO_SIZE - 1, Math.max(z0, z1) + pad - minZ);
					if (lx0 > lx1 || lz0 > lz1) {
						continue;
					}

					double dx = x1 - x0;
					double dz = z1 - z0;
					double lenSq = dx * dx + dz * dz;

					for (int lz = lz0; lz <= lz1; lz++) {
						int wz = minZ + lz;
						int row = lz << NANO_SHIFT;
						for (int lx = lx0; lx <= lx1; lx++) {
							int wx = minX + lx;
							double t = lenSq > 1.0e-6 ? ((wx - x0) * dx + (wz - z0) * dz) / lenSq : 0.0;
							if (t < 0.0) t = 0.0;
							else if (t > 1.0) t = 1.0;

							double px = x0 + dx * t;
							double pz = z0 + dz * t;
							double dist = Math.hypot(wx - px, wz - pz);
							double hw = hw0 + (hw1 - hw0) * t;
							if (dist <= hw) {
								int idx = row | lx;
								int wy = (int) Math.round(river.estY[s] + (river.estY[s + 1] - river.estY[s]) * t);
								int depth = Math.max(2, (int) Math.round((1.0 - dist / Math.max(1.0, hw)) * Math.min(8.0, 2.0 + hw * 0.35)));
								flags[idx] |= FLAG_RIVER;
								riverWaterY[idx] = (short) wy;
								riverBedY[idx] = (short) (wy - depth);
							}
						}
					}
				}
			}
		}

		// 4. Rasteryzacja rzek odpływowych z jezior (OutflowRiverSystem) do kolumn kafelka Nano
		OutflowRiverSystem.OutflowRiverData[] outflowRivers = bucket.outflowRivers();
		for (int r = 0; r < outflowRivers.length; r++) {
			OutflowRiverSystem.OutflowRiverData river = outflowRivers[r];
			int nodeCount = river.nodeX.length;
			for (int s = 0; s < nodeCount - 1; s++) {
				float x0 = river.nodeX[s];
				float z0 = river.nodeZ[s];
				float x1 = river.nodeX[s + 1];
				float z1 = river.nodeZ[s + 1];
				float hw0 = river.halfWidth[s];
				float hw1 = river.halfWidth[s + 1];
				float maxHw = Math.max(hw0, hw1);
				int pad = (int) Math.ceil(maxHw) + 2;

				int lx0 = Math.max(0, (int) Math.floor(Math.min(x0, x1)) - pad - minX);
				int lx1 = Math.min(NANO_SIZE - 1, (int) Math.ceil(Math.max(x0, x1)) + pad - minX);
				int lz0 = Math.max(0, (int) Math.floor(Math.min(z0, z1)) - pad - minZ);
				int lz1 = Math.min(NANO_SIZE - 1, (int) Math.ceil(Math.max(z0, z1)) + pad - minZ);
				if (lx0 > lx1 || lz0 > lz1) {
					continue;
				}

				double dx = x1 - x0;
				double dz = z1 - z0;
				double lenSq = dx * dx + dz * dz;
				boolean waterfallSeg = river.segWaterfall[s];

				for (int lz = lz0; lz <= lz1; lz++) {
					int wz = minZ + lz;
					int row = lz << NANO_SHIFT;
					for (int lx = lx0; lx <= lx1; lx++) {
						int wx = minX + lx;
						double t = lenSq > 1.0e-6 ? ((wx - x0) * dx + (wz - z0) * dz) / lenSq : 0.0;
						if (t < 0.0) t = 0.0;
						else if (t > 1.0) t = 1.0;

						double px = x0 + dx * t;
						double pz = z0 + dz * t;
						double dist = Math.hypot(wx - px, wz - pz);
						double hw = hw0 + (hw1 - hw0) * t;
						if (dist <= hw) {
							int idx = row | lx;
							int wy = (int) Math.round(river.waterYFloat[s] + (river.waterYFloat[s + 1] - river.waterYFloat[s]) * t);
							int depth = Math.max(1, (int) Math.round((1.0 - dist / Math.max(1.0, hw)) * (hw >= 3.2 ? 3.0 : 2.0)));
							flags[idx] |= waterfallSeg ? (short) (FLAG_RIVER | FLAG_WATERFALL) : FLAG_RIVER;
							riverWaterY[idx] = (short) wy;
							riverBedY[idx] = (short) (wy - depth);
						}
					}
				}
			}
		}

		long elapsed = System.nanoTime() - startNanos;
		return new NanoRegion(
				nanoX, nanoZ, profile, macro, bucket,
				flags, lakeWaterY, riverWaterY, riverBedY, iceBottomY, iceTopY, wallIntensity,
				elapsed
		);
	}
}
