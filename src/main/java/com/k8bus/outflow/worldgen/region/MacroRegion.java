package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.lake.ResolvedGridWaterworks;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiver;
import java.util.List;

/**
 * Poziom 2 — Region skali dolin i niecek ({@code 512x512} w Vanilla, {@code 1024x1024} w Lithosphere).
 *
 * <p>Przechowuje niemutowalne wyniki rozwiązane przez {@link MacroRegionBuilder} oraz bezblokadową pamięć podręczną.
 * Indeksuje wszystkie aktywne jeziora, rzeki, lodowce i portale w przestrzennych kubełkach {@link NanoBucket}
 * dla poszczególnych kafelków {@link NanoRegion}.
 */
public final class MacroRegion {
	// Pamięć podręczna bez blokad (zgodna z RESOLVED_GRID_CACHE): pozwala współbieżnym wątkom C2ME
	// równolegle rozgrzewać 9 surowych siatek jezior z rotowanymi wskazówkami chunków.
	private static final Cache<MacroCacheKey, MacroRegion> CACHE = CacheBuilder.newBuilder()
			.maximumSize(512L)
			.concurrencyLevel(32)
			.build();

	/** Współdzielona pusta tablica portali granicznych. */
	public static final BoundaryPortal[] EMPTY_PORTALS = new BoundaryPortal[0];
	/** Współdzielona pusta tablica reżimów jezior. */
	public static final CryoRegime[] EMPTY_REGIMES = new CryoRegime[0];
	/** Współdzielona pusta tablica planów torosów/lodowców jeziornych. */
	public static final BasinGlacierPlan[] EMPTY_LAKE_GLACIERS = new BasinGlacierPlan[0];

	/** Klucz pamięci podręcznej identyfikujący region Macro po ziarnie świata, współrzędnych i profilu. */
	private record MacroCacheKey(long seed, int macroX, int macroZ, RegionProfile profile) {
	}

	/** Współrzędna X regionu w siatce Macro. */
	public final int macroX;
	/** Współrzędna Z regionu w siatce Macro. */
	public final int macroZ;
	/** Profil skali regionów użyty podczas budowy tego Macro. */
	public final RegionProfile profile;
	/** Minimalna współrzędna X bloku świata objętego tym regionem Macro. */
	public final int minBlockX;
	/** Minimalna współrzędna Z bloku świata objętego tym regionem Macro. */
	public final int minBlockZ;
	/** Maksymalna współrzędna X bloku świata objętego tym regionem Macro (włącznie). */
	public final int maxBlockX;
	/** Maksymalna współrzędna Z bloku świata objętego tym regionem Macro (włącznie). */
	public final int maxBlockZ;

	/** Referencja do nadrzędnego regionu {@link MegaRegion}. */
	public final MegaRegion parentMega;
	/** Dominujący reżim {@link CryoRegime} wyznaczony na podstawie histogramu komórek Mega w tym regionie. */
	public final CryoRegime dominantRegime;
	/** Rozwiązane dane hydrograficzne jezior wyrównane z tym regionem Macro. */
	public final ResolvedGridWaterworks lakeWaterworks;
	/** Tablica wszystkich jezior wykrytych w tym regionie Macro. */
	public final LakeBasinData[] lakes;
	/** Tablica sklasyfikowanych reżimów {@link CryoRegime} odpowiadająca 1:1 tablicy {@link #lakes}. */
	public final CryoRegime[] lakeRegimes;
	/** Tablica planów spiętrzeń lodu (torosów) odpowiadająca 1:1 tablicy {@link #lakes} ({@code null}, gdy brak torosu). */
	public final BasinGlacierPlan[] lakeGlaciers;
	/** Tablica samodzielnych lodowców dolinnych (zastąpiona przez {@link #siaGlacier}). */
	public final BasinGlacierPlan[] valleyGlaciers;
	/** Zunifikowane pole alpejskich lodowców 2D SIA rozwiązane dla tego regionu Macro. */
	public final SiaGlacierField siaGlacier;
	/** Lista portali granicznych na krawędziach tego regionu Macro. */
	public final List<BoundaryPortal> portals;
	/** Tablica korytarzy rzecznych przecinających ten region Macro. */
	public final MacroRiverCorridor[] rivers;
	/** Tablica zagęszczonych rzek regionalnych i przybrzeżnych meandrujących w tym regionie Macro. */
	public final RegionalRiver[] regionalRivers;
	/** Tablica regionalnych stref lodowcowych podsumowanych z poziomu Mega. */
	public final MacroGlacierZone[] glaciers;
	/** Maksymalny strumień wody zaobserwowany w rdzeniowych komórkach Mega tego regionu. */
	public final float maxWaterFlux;
	/** Maksymalny strumień lodu zaobserwowany w rdzeniowych komórkach Mega tego regionu. */
	public final float maxIceFlux;
	/** Liczba niepustych kafelków Nano w obrębie tego regionu Macro. */
	public final int activeNanoCount;
	/** Liczba kafelków Nano zawierających co najmniej jedno jezioro. */
	public final int lakeNanoCount;
	/** Czas obliczenia regionu Macro w nanosekundach (do diagnostyki). */
	public final long computeNanos;

	/** Tablica przestrzennych kubełków indeksowana lokalnym indeksem kafelka Nano w tym regionie Macro. */
	private final NanoBucket[] nanoBuckets;

	MacroRegion(
			int macroX,
			int macroZ,
			RegionProfile profile,
			MegaRegion parentMega,
			CryoRegime dominantRegime,
			ResolvedGridWaterworks lakeWaterworks,
			LakeBasinData[] lakes,
			CryoRegime[] lakeRegimes,
			BasinGlacierPlan[] lakeGlaciers,
			BasinGlacierPlan[] valleyGlaciers,
			SiaGlacierField siaGlacier,
			List<BoundaryPortal> portals,
			MacroRiverCorridor[] rivers,
			RegionalRiver[] regionalRivers,
			MacroGlacierZone[] glaciers,
			float maxWaterFlux,
			float maxIceFlux,
			NanoBucket[] nanoBuckets,
			int activeNanoCount,
			int lakeNanoCount,
			long computeNanos
	) {
		this.macroX = macroX;
		this.macroZ = macroZ;
		this.profile = profile;
		this.minBlockX = profile.macroMinBlock(macroX);
		this.minBlockZ = profile.macroMinBlock(macroZ);
		this.maxBlockX = this.minBlockX + profile.macroSize - 1;
		this.maxBlockZ = this.minBlockZ + profile.macroSize - 1;
		this.parentMega = parentMega;
		this.dominantRegime = dominantRegime;
		this.lakeWaterworks = lakeWaterworks;
		this.lakes = lakes;
		this.lakeRegimes = lakeRegimes;
		this.lakeGlaciers = lakeGlaciers;
		this.valleyGlaciers = valleyGlaciers;
		this.siaGlacier = siaGlacier;
		this.portals = portals;
		this.rivers = rivers;
		this.regionalRivers = regionalRivers;
		this.glaciers = glaciers;
		this.maxWaterFlux = maxWaterFlux;
		this.maxIceFlux = maxIceFlux;
		this.nanoBuckets = nanoBuckets;
		this.activeNanoCount = activeNanoCount;
		this.lakeNanoCount = lakeNanoCount;
		this.computeNanos = computeNanos;
	}

	/**
	 * Pobiera z pamięci podręcznej lub oblicza {@link MacroRegion}, używając jego narożnego chunka
	 * jako wskazówki dla równoległego rozgrzewania surowych siatek jezior.
	 */
	public static MacroRegion getOrCompute(RegionPos.RegionContext ctx, int macroX, int macroZ) {
		int hintChunkX = ctx.profile().macroMinBlock(macroX) >> 4;
		int hintChunkZ = ctx.profile().macroMinBlock(macroZ) >> 4;
		return getOrCompute(ctx, macroX, macroZ, hintChunkX, hintChunkZ);
	}

	/**
	 * Pobiera z pamięci podręcznej lub oblicza {@link MacroRegion} z jawną wskazówką chunka
	 * (bez blokady globalnej, co umożliwia wielowątkowe rozgrzewanie siatek w C2ME).
	 */
	public static MacroRegion getOrCompute(
			RegionPos.RegionContext ctx,
			int macroX,
			int macroZ,
			int hintChunkX,
			int hintChunkZ
	) {
		MacroCacheKey key = new MacroCacheKey(ctx.worldSeed(), macroX, macroZ, ctx.profile());
		MacroRegion cached = CACHE.getIfPresent(key);
		if (cached != null) {
			return cached;
		}

		MacroRegion computed = MacroRegionBuilder.compute(ctx, macroX, macroZ, hintChunkX, hintChunkZ);
		MacroRegion prev = CACHE.asMap().putIfAbsent(key, computed);
		return prev != null ? prev : computed;
	}

	/**
	 * Zwraca {@link MacroRegion} wyłącznie wtedy, gdy znajduje się już w pamięci podręcznej (bez wywoływania obliczeń).
	 */
	public static MacroRegion getIfCached(RegionPos.RegionContext ctx, int macroX, int macroZ) {
		MacroCacheKey key = new MacroCacheKey(ctx.worldSeed(), macroX, macroZ, ctx.profile());
		return CACHE.getIfPresent(key);
	}

	/** Czyści pamięć podręczną wszystkich regionów Macro. */
	public static void clearCache() {
		CACHE.invalidateAll();
	}

	/**
	 * Zwraca kubełek cech dla podanych globalnych współrzędnych kafelka Nano lub {@link NanoBucket#EMPTY},
	 * jeśli kafelek nie należy do tego regionu Macro.
	 */
	public NanoBucket getNanoBucket(int nanoX, int nanoZ) {
		if (profile.nanoToMacro(nanoX) != macroX || profile.nanoToMacro(nanoZ) != macroZ) {
			return NanoBucket.EMPTY;
		}
		return nanoBuckets[profile.nanoLocalIndexInMacro(nanoX, nanoZ)];
	}

	/** Zwraca {@code true}, jeśli żaden kafelek Nano w tym regionie Macro nie zawiera aktywnych cech. */
	public boolean isEmpty() {
		return activeNanoCount == 0;
	}
}
