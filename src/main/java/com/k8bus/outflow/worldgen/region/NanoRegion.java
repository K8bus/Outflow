package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverData;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiver;
import java.util.concurrent.CompletableFuture;

/**
 * Poziom 3 — Lokalny kafelek rzeźbienia terenu {@code 64x64} bloków ({@code 4x4} chunki) współdzielony przez 16 chunków.
 *
 * <p>Przechowuje płaskie bufory kolumnowe obliczone przez {@link NanoRegionRasterizer}, pamięć podręczną single-flight
 * oraz szybkie metody odczytu kolumnowego. Kafelki o pustym {@link NanoBucket} zwracają współdzielony obiekt {@link #EMPTY}.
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
	public final NanoBucket bucket;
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
		this.bucket = NanoBucket.EMPTY;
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
	NanoRegion(
			int nanoX,
			int nanoZ,
			RegionProfile profile,
			MacroRegion parentMacro,
			NanoBucket bucket,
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
		NanoBucket bucket = macro.getNanoBucket(nanoX, nanoZ);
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
			NanoRegion computed = NanoRegionRasterizer.compute(macro, bucket, nanoX, nanoZ, profile);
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
	public LakeBasinData[] lakes() {
		return bucket.lakes();
	}

	/** Zwraca tablicę planów torosów/lodowców powiązanych z jeziorami w tym kafelku Nano. */
	public BasinGlacierPlan[] lakeGlaciers() {
		return bucket.lakeGlaciers();
	}

	/** Zwraca tablicę planów samodzielnych lodowców dolinnych w tym kafelku Nano. */
	public BasinGlacierPlan[] valleyGlaciers() {
		return bucket.valleyGlaciers();
	}

	/** Zwraca pole lodowcowe SIA nakładające się na ten kafelek lub {@code null}, gdy brak lodu SIA. */
	public SiaGlacierField siaGlacier() {
		return bucket.siaGlacier();
	}

	/** Zwraca zagęszczone rzeki regionalne i przybrzeżne meandrujące przecinające ten kafelek Nano. */
	public RegionalRiver[] regionalRivers() {
		return bucket.regionalRivers();
	}

	/** Zwraca rzeki odpływowe z jezior przecinające ten kafelek Nano. */
	public OutflowRiverData[] outflowRivers() {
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

	/** Sprawdza, czy w kolumnie świata {@code (wx, wz)} znajduje się szczelina lub spękanie lodowca ({@link #FLAG_CREVASSE}). */
	public boolean isCrevasseAt(int wx, int wz) {
		return hasFlag(wx, wz, FLAG_CREVASSE);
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
}
