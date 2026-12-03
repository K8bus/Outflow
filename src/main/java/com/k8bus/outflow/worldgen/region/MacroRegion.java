package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.feature.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.feature.OutflowRiverSystem;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;

/**
 * Poziom 2 — Region skali dolin i niecek ({@code 512x512} w Vanilla, {@code 1024x1024} w Lithosphere).
 *
 * <p>Łączy ze sobą:
 * <ul>
 *   <li>korytarze zlewniowe, reżimy {@link CryoRegime}, przepływy i portale {@link BoundaryPortal} z nadrzędnego {@link MegaRegion},</li>
 *   <li>rozwiązane jeziora z {@link AlpineTarnFeature#getResolvedGridWaterworks} (wyrównane 1:1 z granicami Macro:
 *       {@code 512x512} w Vanilla / {@code 1024x1024} w Lithosphere), zachowując 9-slotowe równoległe rozgrzewanie
 *       surowych siatek dla C2ME oraz pełną zgodność z {@code LakeStructureGuard},</li>
 *   <li>zunifikowane pole lodowców alpejskich 2D SIA ({@link SiaGlacierField}) rozwiązane na poszerzonej siatce
 *       terenu i jezior regionu Macro oraz równinne torosy {@link CryoRegime#ICE_SHOVE_PLAINS}.</li>
 * </ul>
 *
 * <p>Indeksuje wszystkie aktywne jeziora, rzeki, lodowce i portale w przestrzennych kubełkach {@link NanoBucket}
 * dla poszczególnych kafelków {@link NanoRegion}, dzięki czemu puste kafelki {@code 64x64} są pomijane w czasie {@code O(1)}.
 */
public final class MacroRegion {
	// Pamięć podręczna bez blokad (zgodna z RESOLVED_GRID_CACHE): pozwala współbieżnym wątkom C2ME
	// równolegle rozgrzewać 9 surowych siatek jezior AlpineTarnFeature z rotowanymi wskazówkami chunków.
	private static final Cache<MacroCacheKey, MacroRegion> CACHE = CacheBuilder.newBuilder()
			.maximumSize(512L)
			.concurrencyLevel(32)
			.build();

	/** Współdzielona pusta tablica korytarzy rzecznych. */
	public static final RiverCorridor[] EMPTY_RIVERS = new RiverCorridor[0];
	/** Współdzielona pusta tablica stref lodowcowych. */
	public static final GlacierZone[] EMPTY_GLACIERS = new GlacierZone[0];
	/** Współdzielona pusta tablica portali granicznych. */
	public static final BoundaryPortal[] EMPTY_PORTALS = new BoundaryPortal[0];
	/** Współdzielona pusta tablica reżimów jezior. */
	public static final CryoRegime[] EMPTY_REGIMES = new CryoRegime[0];
	/** Współdzielona pusta tablica planów torosów/lodowców jeziornych. */
	public static final BasinGlacierSystem.BasinGlacierPlan[] EMPTY_LAKE_GLACIERS = new BasinGlacierSystem.BasinGlacierPlan[0];
	/** Współdzielony pusty kubełek Nano używany dla kafelków bez żadnych cech. */
	public static final NanoBucket EMPTY_BUCKET = new NanoBucket(
			AlpineTarnFeature.EMPTY_LAKES, EMPTY_LAKE_GLACIERS, EMPTY_LAKE_GLACIERS,
			EMPTY_RIVERS, RegionalRiverSystem.EMPTY_RIVERS, OutflowRiverSystem.EMPTY_RIVERS, EMPTY_GLACIERS, EMPTY_PORTALS, null
	);

	/** Klucz pamięci podręcznej identyfikujący region Macro po ziarnie świata, współrzędnych i profilu. */
	private record MacroCacheKey(long seed, int macroX, int macroZ, RegionProfile profile) {
	}

	/**
	 * Dominujący styl morfologiczny strefy lodowcowej w obrębie regionu Macro.
	 */
	public enum GlacierStyle {
		/** Lodowiec dolinny lub pływowy spływający korytarzem i zakończony pionowym klifem z niebieskiego lodu. */
		VALLEY_WALL,
		/** Bardzo zimna niecka górska lub płaskowyż wypełnione wypukłą kopułą lodowca i ścianą czołową zamiast jeziora. */
		BASIN_ICE_CAP,
		/** Stroma alpejska półka z lodowcem wiszącym lub lodospadem. */
		HANGING_ICEFALL,
		/** Bardzo zimna, płaska niecka jeziora równinnego z pionowymi spiętrzeniami lodu (torosami) na brzegach. */
		PLAINS_ICE_SHOVE
	}

	/**
	 * Korytarz rzeczny przycięty do granic bieżącego {@link MacroRegion} — wstępnie wyznaczony ze szkieletu
	 * spływu D8 i portali granicznych poziomu Mega, gotowy do zagęszczenia algorytmem 3D.
	 */
	public static final class RiverCorridor {
		/** Identyfikator korytarza (powiązany z komórką źródłową siatki Mega). */
		public final int corridorId;
		/** Współrzędne X kolejnych węzłów osi korytarza w blokach świata. */
		public final int[] nodeX;
		/** Współrzędne Z kolejnych węzłów osi korytarza w blokach świata. */
		public final int[] nodeZ;
		/** Szacowane wysokości Y powierzchni w kolejnych węzłach korytarza. */
		public final int[] estY;
		/** Szacowane połowy szerokości koryta (w blokach) w kolejnych węzłach. */
		public final float[] halfWidth;
		/** Maksymalny strumień wody zarejestrowany w tym odcinku korytarza. */
		public final float peakFlux;
		/** Minimalna współrzędna X obwiedni (AABB) korytarza. */
		public final int minBlockX;
		/** Maksymalna współrzędna X obwiedni (AABB) korytarza. */
		public final int maxBlockX;
		/** Minimalna współrzędna Z obwiedni (AABB) korytarza. */
		public final int minBlockZ;
		/** Maksymalna współrzędna Z obwiedni (AABB) korytarza. */
		public final int maxBlockZ;

		/** Tworzy niemutowalny opis korytarza rzecznego wraz z jego obwiednią AABB. */
		public RiverCorridor(
				int corridorId,
				int[] nodeX,
				int[] nodeZ,
				int[] estY,
				float[] halfWidth,
				float peakFlux,
				int minBlockX,
				int maxBlockX,
				int minBlockZ,
				int maxBlockZ
		) {
			this.corridorId = corridorId;
			this.nodeX = nodeX;
			this.nodeZ = nodeZ;
			this.estY = estY;
			this.halfWidth = halfWidth;
			this.peakFlux = peakFlux;
			this.minBlockX = minBlockX;
			this.maxBlockX = maxBlockX;
			this.minBlockZ = minBlockZ;
			this.maxBlockZ = maxBlockZ;
		}

		/** Sprawdza, czy obwiednia AABB korytarza przecina zadany prostokąt w płaszczyźnie XZ. */
		public boolean intersectsBox(int x0, int x1, int z0, int z1) {
			return maxBlockX >= x0 && minBlockX <= x1 && maxBlockZ >= z0 && minBlockZ <= z1;
		}
	}

	/**
	 * Strefa lodowcowa lub strefa równinnych spiętrzeń lodu wewnątrz {@link MacroRegion}, przechowująca
	 * regionalny budżet masy lodu, wektor naporu oraz docelową wysokość ściany dla rzeźbienia 3D poziomu Nano.
	 */
	public static final class GlacierZone {
		/** Styl morfologiczny strefy lodowcowej. */
		public final GlacierStyle style;
		/** Średnia współrzędna X środka strefy w blokach świata. */
		public final int centerX;
		/** Średnia współrzędna Z środka strefy w blokach świata. */
		public final int centerZ;
		/** Średnia wysokość bazowa Y strefy. */
		public final int baseY;
		/** Maksymalny strumień lodu z poziomu Mega w obrębie strefy. */
		public final float iceFlux;
		/** Docelowa wysokość ściany czołowej (w blokach) przeskalowana względem profilu. */
		public final float targetWallHeight;
		/** Składowa X znormalizowanego wektora naporu lodu. */
		public final float pushDirX;
		/** Składowa Z znormalizowanego wektora naporu lodu. */
		public final float pushDirZ;
		/** Minimalna współrzędna X obwiedni (AABB) strefy. */
		public final int minBlockX;
		/** Maksymalna współrzędna X obwiedni (AABB) strefy. */
		public final int maxBlockX;
		/** Minimalna współrzędna Z obwiedni (AABB) strefy. */
		public final int minBlockZ;
		/** Maksymalna współrzędna Z obwiedni (AABB) strefy. */
		public final int maxBlockZ;

		/** Tworzy opis strefy lodowcowej wraz z parametrami naporu i obwiednią AABB. */
		public GlacierZone(
				GlacierStyle style,
				int centerX,
				int centerZ,
				int baseY,
				float iceFlux,
				float targetWallHeight,
				float pushDirX,
				float pushDirZ,
				int minBlockX,
				int maxBlockX,
				int minBlockZ,
				int maxBlockZ
		) {
			this.style = style;
			this.centerX = centerX;
			this.centerZ = centerZ;
			this.baseY = baseY;
			this.iceFlux = iceFlux;
			this.targetWallHeight = targetWallHeight;
			this.pushDirX = pushDirX;
			this.pushDirZ = pushDirZ;
			this.minBlockX = minBlockX;
			this.maxBlockX = maxBlockX;
			this.minBlockZ = minBlockZ;
			this.maxBlockZ = maxBlockZ;
		}

		/** Sprawdza, czy obwiednia AABB strefy przecina zadany prostokąt w płaszczyźnie XZ. */
		public boolean intersectsBox(int x0, int x1, int z0, int z1) {
			return maxBlockX >= x0 && minBlockX <= x1 && maxBlockZ >= z0 && minBlockZ <= z1;
		}
	}

	/**
	 * Przestrzenny wycinek cech regionu Macro nakładających się na pojedynczy kafelek {@code 64x64} {@link NanoRegion}.
	 *
	 * @param lakes          jeziora zachodzące na kafelek Nano
	 * @param lakeGlaciers   plany torosów/lodowców odpowiadające 1:1 tablicy {@code lakes} (element może być {@code null})
	 * @param valleyGlaciers samodzielne lodowce dolinne (obecnie puste — obsługiwane przez {@code siaGlacier})
	 * @param rivers         korytarze rzeczne przecinające kafelek Nano
	 * @param glaciers       strefy lodowcowe z poziomu Mega przecinające kafelek Nano
	 * @param portals        portale graniczne leżące w obrębie kafelka lub jego 16-blokowego marginesu
	 * @param siaGlacier     pole lodowcowe SIA, jeśli kafelek zawiera lód SIA lub wodę proglacjalną (w przeciwnym razie {@code null})
	 */
	public record NanoBucket(
			AlpineTarnFeature.LakeBasinData[] lakes,
			BasinGlacierSystem.BasinGlacierPlan[] lakeGlaciers,
			BasinGlacierSystem.BasinGlacierPlan[] valleyGlaciers,
			RiverCorridor[] rivers,
			RegionalRiverSystem.RegionalRiver[] regionalRivers,
			OutflowRiverSystem.OutflowRiverData[] outflowRivers,
			GlacierZone[] glaciers,
			BoundaryPortal[] portals,
			SiaGlacierField siaGlacier
	) {
		/** Zwraca {@code true}, jeśli w kubełku nie ma żadnych aktywnych cech do rasteryzacji. */
		public boolean isEmpty() {
			return lakes.length == 0
					&& valleyGlaciers.length == 0
					&& rivers.length == 0
					&& regionalRivers.length == 0
					&& outflowRivers.length == 0
					&& glaciers.length == 0
					&& portals.length == 0
					&& siaGlacier == null;
		}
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
	/** Rozwiązane dane hydrograficzne jezior z {@link AlpineTarnFeature} wyrównane z tym regionem Macro. */
	public final AlpineTarnFeature.ResolvedGridWaterworks lakeWaterworks;
	/** Tablica wszystkich jezior wykrytych w tym regionie Macro. */
	public final AlpineTarnFeature.LakeBasinData[] lakes;
	/** Tablica sklasyfikowanych reżimów {@link CryoRegime} odpowiadająca 1:1 tablicy {@link #lakes}. */
	public final CryoRegime[] lakeRegimes;
	/** Tablica planów spiętrzeń lodu (torosów) odpowiadająca 1:1 tablicy {@link #lakes} ({@code null}, gdy brak torosu). */
	public final BasinGlacierSystem.BasinGlacierPlan[] lakeGlaciers;
	/** Tablica samodzielnych lodowców dolinnych (zastąpiona przez {@link #siaGlacier}). */
	public final BasinGlacierSystem.BasinGlacierPlan[] valleyGlaciers;
	/** Zunifikowane pole alpejskich lodowców 2D SIA rozwiązane dla tego regionu Macro. */
	public final SiaGlacierField siaGlacier;
	/** Lista portali granicznych na krawędziach tego regionu Macro. */
	public final List<BoundaryPortal> portals;
	/** Tablica korytarzy rzecznych przecinających ten region Macro. */
	public final RiverCorridor[] rivers;
	/** Tablica zagęszczonych rzek regionalnych i przybrzeżnych meandrujących w tym regionie Macro. */
	public final RegionalRiverSystem.RegionalRiver[] regionalRivers;
	/** Tablica regionalnych stref lodowcowych podsumowanych z poziomu Mega. */
	public final GlacierZone[] glaciers;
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

	/**
	 * Konstruktor inicjalizujący gotowy, niemutowalny {@link MacroRegion}.
	 */
	private MacroRegion(
			int macroX,
			int macroZ,
			RegionProfile profile,
			MegaRegion parentMega,
			CryoRegime dominantRegime,
			AlpineTarnFeature.ResolvedGridWaterworks lakeWaterworks,
			AlpineTarnFeature.LakeBasinData[] lakes,
			CryoRegime[] lakeRegimes,
			BasinGlacierSystem.BasinGlacierPlan[] lakeGlaciers,
			BasinGlacierSystem.BasinGlacierPlan[] valleyGlaciers,
			SiaGlacierField siaGlacier,
			List<BoundaryPortal> portals,
			RiverCorridor[] rivers,
			RegionalRiverSystem.RegionalRiver[] regionalRivers,
			GlacierZone[] glaciers,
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

		MacroRegion computed = compute(ctx, macroX, macroZ, hintChunkX, hintChunkZ);
		MacroRegion prev = CACHE.asMap().putIfAbsent(key, computed);
		return prev != null ? prev : computed;
	}

	/** Czyści pamięć podręczną wszystkich regionów Macro. */
	public static void clearCache() {
		CACHE.invalidateAll();
	}

	/**
	 * Zwraca kubełek cech dla podanych globalnych współrzędnych kafelka Nano lub {@link #EMPTY_BUCKET},
	 * jeśli kafelek nie należy do tego regionu Macro.
	 */
	public NanoBucket getNanoBucket(int nanoX, int nanoZ) {
		if (profile.nanoToMacro(nanoX) != macroX || profile.nanoToMacro(nanoZ) != macroZ) {
			return EMPTY_BUCKET;
		}
		return nanoBuckets[profile.nanoLocalIndexInMacro(nanoX, nanoZ)];
	}

	/** Zwraca {@code true}, jeśli żaden kafelek Nano w tym regionie Macro nie zawiera aktywnych cech. */
	public boolean isEmpty() {
		return activeNanoCount == 0;
	}

	/**
	 * Oblicza kompletny {@link MacroRegion}: pobiera nadrzędny {@link MegaRegion}, rozwiązuje jeziora
	 * i ich reżimy, uruchamia solver lodowców 2D SIA, ekstrahuje korytarze rzeczne oraz strefy lodowcowe
	 * z poziomu Mega, a na koniec indeksuje wszystkie cechy w kubełkach {@link NanoBucket}.
	 */
	private static MacroRegion compute(
			RegionPos.RegionContext ctx,
			int macroX,
			int macroZ,
			int hintChunkX,
			int hintChunkZ
	) {
		long startNanos = System.nanoTime();
		RegionProfile profile = ctx.profile();
		int megaX = profile.macroToMega(macroX);
		int megaZ = profile.macroToMega(macroZ);
		MegaRegion mega = MegaRegion.getOrCompute(ctx, megaX, megaZ);

		// Rozwiąż niecki jezior wyrównane 1:1 przez deduplikowaną pamięć podręczną siatki AlpineTarnFeature
		// (współdzieloną z LakeStructureGuard, z zachowaniem 9-kierunkowego równoległego rozgrzewania C2ME).
		AlpineTarnFeature.BasinProfile basinProfile = profile == RegionProfile.LITHOSPHERE
				? AlpineTarnFeature.BasinProfile.LITHOSPHERE
				: AlpineTarnFeature.BasinProfile.VANILLA;
		AlpineTarnFeature.ResolvedGridWaterworks lakeWaterworks = AlpineTarnFeature.getResolvedGridWaterworks(
				ctx.registryAccess(),
				ctx.heightAccessor(),
				ctx.chunkGenerator(),
				ctx.randomState(),
				ctx.worldSeed(),
				macroX,
				macroZ,
				hintChunkX,
				hintChunkZ,
				basinProfile
		);
		AlpineTarnFeature.LakeBasinData[] lakes = lakeWaterworks.lakes();
		CryoRegime[] lakeRegimes = lakes.length == 0 ? EMPTY_REGIMES : new CryoRegime[lakes.length];
		BasinGlacierSystem.BasinGlacierPlan[] lakeGlaciers = lakes.length == 0
				? EMPTY_LAKE_GLACIERS
				: new BasinGlacierSystem.BasinGlacierPlan[lakes.length];
		if (lakes.length > 0) {
			BiomeResolver biomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
			FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			for (int i = 0; i < lakes.length; i++) {
				AlpineTarnFeature.LakeBasinData lake = lakes[i];
				Holder<Biome> centerBiome = biomeResolver.getNoiseBiome(
						lake.startX >> 2, lake.waterLevel >> 2, lake.startZ >> 2
				);
				// Spróbkuj 8 punktów wokół brzegu, aby jezioro otoczone zimowymi biomami (np. kieszeń łąki w grove/frozen_peaks)
				// zamarzało spójnie zamiast tworzyć nienaturalnie ciepłą dziurę w ośnieżonej niecce.
				lake.ambientTempCap = computeWinterEnclosureTempCap(biomeResolver, lake);
				CryoRegime exactRegime = BasinGlacierSystem.classifyBasinRegime(
						ctx, mega, biomeResolver, heightSampler, centerBiome, lake, mega.seaLevel
				);
				// Równinne ICE_SHOVE_PLAINS korzysta z brzegowych torosów BasinGlacierSystem;
				// alpejskie lodowce dolinne i klify cielenia rozwiązuje globalnie SiaGlacierField.
				BasinGlacierSystem.BasinGlacierPlan plan = exactRegime == CryoRegime.ICE_SHOVE_PLAINS
						? BasinGlacierSystem.getOrBuildPlan(ctx, mega, lake, exactRegime)
						: null;
				lakeRegimes[i] = exactRegime;
				lakeGlaciers[i] = plan;
			}
		}

		// Zunifikowany solver alpejskich lodowców 2D SIA na obszarze regionu Macro wraz z marginesem halo
		SiaGlacierField siaGlacier = SiaGlacierField.getOrCompute(ctx, mega, macroX, macroZ, lakes);
		BasinGlacierSystem.BasinGlacierPlan[] valleyGlaciers = EMPTY_LAKE_GLACIERS;

		int minBlockX = profile.macroMinBlock(macroX);
		int minBlockZ = profile.macroMinBlock(macroZ);
		int maxBlockX = minBlockX + profile.macroSize - 1;
		int maxBlockZ = minBlockZ + profile.macroSize - 1;
		List<BoundaryPortal> portals = mega.getPortalsForMacro(macroX, macroZ);

		// Wyznacz okno zgrubnych komórek tego regionu Macro w siatce MegaRegion
		int localMacroX = macroX & profile.macrosPerMegaMask;
		int localMacroZ = macroZ & profile.macrosPerMegaMask;
		int cellsPerMacro = profile.megaCellsPerMacro;
		int startPx = mega.halo + localMacroX * cellsPerMacro;
		int startPz = mega.halo + localMacroZ * cellsPerMacro;
		int endPx = startPx + cellsPerMacro - 1;
		int endPz = startPz + cellsPerMacro - 1;
		int side = mega.side;

		int[] regimeHistogram = new int[CryoRegime.values().length];
		float maxWaterFlux = 0.0f;
		float maxIceFlux = 0.0f;

		List<RiverCorridor> riverList = new ArrayList<>();
		List<GlacierZone> glacierList = new ArrayList<>();

		// Przeskanuj komórki Mega tego regionu (z 1-komórkowym marginesem), aby zbudować odcinki rzek i strefy lodowcowe
		int scanMinPx = Math.max(0, startPx - 1);
		int scanMaxPx = Math.min(side - 1, endPx + 1);
		int scanMinPz = Math.max(0, startPz - 1);
		int scanMaxPz = Math.min(side - 1, endPz + 1);

		int glacialWallCells = 0;
		int plainsShoveCells = 0;
		long glacierSumX = 0L;
		long glacierSumZ = 0L;
		long glacierSumY = 0L;
		float glacierMaxFlux = 0.0f;
		float glacierPushX = 0.0f;
		float glacierPushZ = 0.0f;
		int glacierMinX = Integer.MAX_VALUE;
		int glacierMaxX = Integer.MIN_VALUE;
		int glacierMinZ = Integer.MAX_VALUE;
		int glacierMaxZ = Integer.MIN_VALUE;

		int cellHalf = profile.megaCellSize >> 1;
		for (int pz = scanMinPz; pz <= scanMaxPz; pz++) {
			int row = pz * side;
			boolean coreZ = pz >= startPz && pz <= endPz;
			for (int px = scanMinPx; px <= scanMaxPx; px++) {
				int idx = row + px;
				boolean inCore = coreZ && px >= startPx && px <= endPx;
				CryoRegime r = mega.getRegime(idx);
				float wf = mega.getWaterFlux(idx);
				float icf = mega.getIceFlux(idx);

				if (inCore) {
					regimeHistogram[r.id]++;
					if (wf > maxWaterFlux) maxWaterFlux = wf;
					if (icf > maxIceFlux) maxIceFlux = icf;
				}

				int wx0 = mega.cellCenterBlockX(px);
				int wz0 = mega.cellCenterBlockZ(pz);

				// Wyodrębnij skierowane odcinki korytarzy rzecznych nachodzące na ten region Macro
				if (RegionProfile.ENABLE_RIVERS && wf >= profile.minRiverPortalFlux && r != CryoRegime.OCEAN_SINK) {
					int u = mega.getFlowTo(idx);
					if (u >= 0) {
						int wx1 = mega.cellCenterBlockX(u % side);
						int wz1 = mega.cellCenterBlockZ(u / side);
						float hw0 = Math.min(22.0f, 2.0f + (float) Math.sqrt(wf) * 0.72f);
						float hw1 = Math.min(22.0f, 2.0f + (float) Math.sqrt(Math.max(wf, mega.getWaterFlux(u))) * 0.72f);
						int pad = (int) Math.ceil(Math.max(hw0, hw1)) + profile.megaCellSize / 2;
						int rMinX = Math.min(wx0, wx1) - pad;
						int rMaxX = Math.max(wx0, wx1) + pad;
						int rMinZ = Math.min(wz0, wz1) - pad;
						int rMaxZ = Math.max(wz0, wz1) + pad;
						if (rMaxX >= minBlockX && rMinX <= maxBlockX && rMaxZ >= minBlockZ && rMinZ <= maxBlockZ) {
							riverList.add(new RiverCorridor(
									idx,
									new int[]{wx0, wx1},
									new int[]{wz0, wz1},
									new int[]{mega.getPrelimY(idx), mega.getPrelimY(u)},
									new float[]{hw0, hw1},
									wf,
									rMinX, rMaxX, rMinZ, rMaxZ
							));
						}
					}
				}

				// Zliczaj i agreguj komórki glacjalne oraz równinnych torosów wewnątrz rdzenia tego regionu Macro
				if (inCore && (r == CryoRegime.GLACIAL_WALL || r == CryoRegime.ICE_SHOVE_PLAINS)) {
					if (r == CryoRegime.GLACIAL_WALL) {
						glacialWallCells++;
					} else {
						plainsShoveCells++;
					}
					glacierSumX += wx0;
					glacierSumZ += wz0;
					glacierSumY += mega.getPrelimY(idx);
					if (icf > glacierMaxFlux) glacierMaxFlux = icf;
					glacierPushX += mega.getPushDirX(idx);
					glacierPushZ += mega.getPushDirZ(idx);
					glacierMinX = Math.min(glacierMinX, wx0 - cellHalf);
					glacierMaxX = Math.max(glacierMaxX, wx0 + cellHalf);
					glacierMinZ = Math.min(glacierMinZ, wz0 - cellHalf);
					glacierMaxZ = Math.max(glacierMaxZ, wz0 + cellHalf);
				}
			}
		}

		// Wyznacz dominujący reżim w tym regionie Macro na podstawie histogramu komórek
		CryoRegime dominant = CryoRegime.LIQUID;
		int bestCount = -1;
		for (int i = 0; i < regimeHistogram.length; i++) {
			if (regimeHistogram[i] > bestCount) {
				bestCount = regimeHistogram[i];
				dominant = CryoRegime.byId(i);
			}
		}

		// Jeśli wykryto komórki glacjalne, utwórz podsumowującą strefę GlacierZone z kierunkiem naporu i wysokością ściany
		int totalGlacialCells = glacialWallCells + plainsShoveCells;
		if (totalGlacialCells > 0) {
			GlacierStyle style;
			if (glacialWallCells >= plainsShoveCells) {
				boolean hasGlacierPortal = false;
				for (int i = 0, n = portals.size(); i < n; i++) {
					if (portals.get(i).kind() == BoundaryPortal.PortalKind.GLACIER_FLOW) {
						hasGlacierPortal = true;
						break;
					}
				}
				style = hasGlacierPortal ? GlacierStyle.VALLEY_WALL : GlacierStyle.BASIN_ICE_CAP;
			} else {
				style = GlacierStyle.PLAINS_ICE_SHOVE;
			}

			float pLen = (float) Math.hypot(glacierPushX, glacierPushZ);
			float pDirX = pLen > 1.0e-4f ? glacierPushX / pLen : 1.0f;
			float pDirZ = pLen > 1.0e-4f ? glacierPushZ / pLen : 0.0f;
			float normMass = Math.min(1.0f, (float) Math.sqrt(Math.max(1.0f, glacierMaxFlux) / 64.0f));
			float wallHeight = (style == GlacierStyle.PLAINS_ICE_SHOVE ? 10.0f : 16.0f)
					+ normMass * (profile.baseMaxIceWallHeight - 12.0f);

			glacierList.add(new GlacierZone(
					style,
					(int) (glacierSumX / totalGlacialCells),
					(int) (glacierSumZ / totalGlacialCells),
					(int) (glacierSumY / totalGlacialCells),
					glacierMaxFlux,
					wallHeight,
					pDirX,
					pDirZ,
					Math.max(minBlockX, glacierMinX),
					Math.min(maxBlockX, glacierMaxX),
					Math.max(minBlockZ, glacierMinZ),
					Math.min(maxBlockZ, glacierMaxZ)
			));
		}

		RiverCorridor[] rivers = riverList.isEmpty() ? EMPTY_RIVERS : riverList.toArray(new RiverCorridor[0]);
		GlacierZone[] glaciers = glacierList.isEmpty() ? EMPTY_GLACIERS : glacierList.toArray(new GlacierZone[0]);

		// Zbuduj gładkie, bezszwowe rzeki regionalne i meandry przybrzeżne (Y=63/64 -> ocean Y=62) z grafu D8 Mega
		// oraz algebraiczne rzeki wypływające ściśle z punktów przelewowych (spillover point) jezior w sąsiedztwie 3x3
		RegionalRiverSystem.RegionalRiver[] regionalRivers = RegionProfile.ENABLE_RIVERS
				? RegionalRiverSystem.buildForMacro(ctx, mega, macroX, macroZ, portals, lakeWaterworks.neighborhoodLakes(), siaGlacier)
				: RegionalRiverSystem.EMPTY_RIVERS;

		// Zindeksuj aktywne jeziora, rzeki, strefy lodowcowe, pole SIA i portale w kubełkach 64x64 NanoRegion dla odczytu O(1)
		int nanoAxis = profile.nanosPerMacroAxis;
		int nanoCount = profile.nanosPerMacroCount;
		int nanoSize = profile.nanoSize;
		NanoBucket[] buckets = new NanoBucket[nanoCount];
		int activeNanoCount = 0;
		int lakeNanoCount = 0;

		OutflowRiverSystem.OutflowRiverData[] outflowRivers = lakeWaterworks.rivers();
		List<AlpineTarnFeature.LakeBasinData> tmpL = new ArrayList<>(4);
		List<BasinGlacierSystem.BasinGlacierPlan> tmpLG = new ArrayList<>(4);
		List<RiverCorridor> tmpR = new ArrayList<>(4);
		List<RegionalRiverSystem.RegionalRiver> tmpRR = new ArrayList<>(4);
		List<OutflowRiverSystem.OutflowRiverData> tmpOR = new ArrayList<>(4);
		List<GlacierZone> tmpG = new ArrayList<>(2);
		List<BoundaryPortal> tmpP = new ArrayList<>(2);

		for (int nz = 0; nz < nanoAxis; nz++) {
			int nMinZ = minBlockZ + (nz << profile.nanoShift);
			int nMaxZ = nMinZ + nanoSize - 1;
			int row = nz << profile.nanosPerMacroShift;
			for (int nx = 0; nx < nanoAxis; nx++) {
				int nMinX = minBlockX + (nx << profile.nanoShift);
				int nMaxX = nMinX + nanoSize - 1;
				int localNanoIdx = row | nx;

				tmpL.clear();
				tmpLG.clear();
				for (int i = 0; i < lakes.length; i++) {
					BasinGlacierSystem.BasinGlacierPlan gPlan = lakeGlaciers[i];
					if (lakes[i].intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ)
							|| (gPlan != null && gPlan.intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ))) {
						tmpL.add(lakes[i]);
						tmpLG.add(gPlan);
					}
				}
				tmpR.clear();
				for (int i = 0; i < rivers.length; i++) {
					if (rivers[i].intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ)) {
						tmpR.add(rivers[i]);
					}
				}
				tmpRR.clear();
				for (int i = 0; i < regionalRivers.length; i++) {
					if (regionalRivers[i].intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ)) {
						tmpRR.add(regionalRivers[i]);
					}
				}
				tmpOR.clear();
				for (int i = 0; i < outflowRivers.length; i++) {
					if (outflowRivers[i].intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ)) {
						tmpOR.add(outflowRivers[i]);
					}
				}
				tmpG.clear();
				for (int i = 0; i < glaciers.length; i++) {
					if (glaciers[i].intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ)) {
						tmpG.add(glaciers[i]);
					}
				}
				tmpP.clear();
				for (int i = 0, n = portals.size(); i < n; i++) {
					BoundaryPortal p = portals.get(i);
					if (p.blockX() >= nMinX - 16 && p.blockX() <= nMaxX + 16
							&& p.blockZ() >= nMinZ - 16 && p.blockZ() <= nMaxZ + 16) {
						tmpP.add(p);
					}
				}
				SiaGlacierField nanoSia = siaGlacier.isNanoActive(localNanoIdx) ? siaGlacier : null;

				if (tmpL.isEmpty() && tmpR.isEmpty() && tmpRR.isEmpty() && tmpOR.isEmpty() && tmpG.isEmpty() && tmpP.isEmpty() && nanoSia == null) {
					buckets[localNanoIdx] = EMPTY_BUCKET;
				} else {
					activeNanoCount++;
					if (!tmpL.isEmpty()) {
						lakeNanoCount++;
					}
					buckets[localNanoIdx] = new NanoBucket(
							tmpL.isEmpty() ? AlpineTarnFeature.EMPTY_LAKES : tmpL.toArray(new AlpineTarnFeature.LakeBasinData[0]),
							tmpLG.isEmpty() ? EMPTY_LAKE_GLACIERS : tmpLG.toArray(new BasinGlacierSystem.BasinGlacierPlan[0]),
							EMPTY_LAKE_GLACIERS,
							tmpR.isEmpty() ? EMPTY_RIVERS : tmpR.toArray(new RiverCorridor[0]),
							tmpRR.isEmpty() ? RegionalRiverSystem.EMPTY_RIVERS : tmpRR.toArray(new RegionalRiverSystem.RegionalRiver[0]),
							tmpOR.isEmpty() ? OutflowRiverSystem.EMPTY_RIVERS : tmpOR.toArray(new OutflowRiverSystem.OutflowRiverData[0]),
							tmpG.isEmpty() ? EMPTY_GLACIERS : tmpG.toArray(new GlacierZone[0]),
							tmpP.isEmpty() ? EMPTY_PORTALS : tmpP.toArray(new BoundaryPortal[0]),
							nanoSia
					);
				}
			}
		}

		long elapsed = System.nanoTime() - startNanos;
		return new MacroRegion(
				macroX, macroZ, profile, mega, dominant,
				lakeWaterworks, lakes, lakeRegimes, lakeGlaciers, valleyGlaciers, siaGlacier,
				portals, rivers, regionalRivers, glaciers, maxWaterFlux, maxIceFlux,
				buckets, activeNanoCount, lakeNanoCount, elapsed
		);
	}

	/**
	 * Próbkuje 8 punktów kierunkowych tuż poza linią brzegową jeziora, aby wykryć niecki otoczone zimowymi
	 * biomami (np. kieszeń biomu {@code meadow} wewnątrz {@code grove} lub {@code frozen_peaks}).
	 * Zwraca górne ograniczenie temperatury zamarzania, gdy jezioro jest otoczone zimą, lub {@link Float#POSITIVE_INFINITY}.
	 */
	private static float computeWinterEnclosureTempCap(
			BiomeResolver biomeResolver,
			AlpineTarnFeature.LakeBasinData lake
	) {
		int cx = (lake.minBlockX + lake.maxBlockX) >> 1;
		int cz = (lake.minBlockZ + lake.maxBlockZ) >> 1;
		int rx = Math.max(8, (lake.maxBlockX - lake.minBlockX) >> 1) + 8;
		int rz = Math.max(8, (lake.maxBlockZ - lake.minBlockZ) >> 1) + 8;
		int drx = (rx * 78) / 100;
		int drz = (rz * 78) / 100;
		int sampleY = lake.waterLevel + 6;
		int qy = sampleY >> 2;
		float elevLapse = sampleY > 80 ? (sampleY - 80) * 0.00125f : 0.0f;

		int[] ox = {rx, -rx, 0, 0, drx, -drx, drx, -drx};
		int[] oz = {0, 0, rz, -rz, drz, drz, -drz, -drz};

		int freezingCount = 0;
		float allSum = 0.0f;
		float coldSum = 0.0f;
		for (int k = 0; k < 8; k++) {
			Holder<Biome> b = biomeResolver.getNoiseBiome((cx + ox[k]) >> 2, qy, (cz + oz[k]) >> 2);
			float t = b.value().getBaseTemperature() - elevLapse;
			allSum += t;
			if (t < 0.15f) {
				freezingCount++;
				coldSum += t;
			}
		}
		float avgAll = allSum * 0.125f;
		if (freezingCount >= 5 || (freezingCount >= 4 && avgAll < 0.12f)) {
			return Math.min(0.0f, coldSum / freezingCount);
		}
		return Float.POSITIVE_INFINITY;
	}
}
