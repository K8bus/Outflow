package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.lake.LakeWaterworksCache;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Poziom 1 — Region skali kontynentalnej i zlewniowej ({@code 4096x4096} w Vanilla, {@code 8192x8192} w Lithosphere).
 *
 * <p>Przechowuje obliczone pola 2D poziomu Mega, pamięć podręczną single-flight oraz deterministyczne
 * portale graniczne {@link BoundaryPortal} dla podrzędnych {@link MacroRegion}.
 * Samo rozwiązywanie delegowane jest do {@link MegaRegionSolver} i {@link MegaPortalExtractor}.
 */
public final class MegaRegion {
	/** Pamięć podręczna regionów Mega z deduplikacją współbieżnych obliczeń przez {@link CompletableFuture}. */
	private static final Cache<MegaCacheKey, CompletableFuture<MegaRegion>> CACHE = CacheBuilder.newBuilder()
			.maximumSize(64L)
			.concurrencyLevel(32)
			.build();

	/** Klucz pamięci podręcznej identyfikujący region Mega po ziarnie świata, współrzędnych i profilu. */
	private record MegaCacheKey(long seed, int megaX, int megaZ, RegionProfile profile) {
	}

	/** Współrzędna X regionu w siatce Mega. */
	public final int megaX;
	/** Współrzędna Z regionu w siatce Mega. */
	public final int megaZ;
	/** Profil skali regionów użyty do obliczenia tego regionu Mega. */
	public final RegionProfile profile;
	/** Referencja do nadrzędnego kontynentalnego routera {@link PetaRegion}. */
	public final PetaRegion parentPeta;
	/** Kontynentalne portale graniczne na krawędziach tego regionu Mega wyznaczone przez {@link PetaRegion}. */
	public final List<BoundaryPortal> petaPortals;
	/** Minimalna współrzędna X bloku świata należąca do rdzenia tego regionu Mega. */
	public final int minBlockX;
	/** Minimalna współrzędna Z bloku świata należąca do rdzenia tego regionu Mega. */
	public final int minBlockZ;
	/** Poziom morza w danym wymiarze (pierwszy blok powietrza nad oceanem, np. 63; lustro wody oceanu = {@code seaLevel - 1 = 62}). */
	public final int seaLevel;
	/** Liczba komórek wzdłuż boku poszerzonej siatki Mega (rdzeń + obustronny margines halo, np. 88). */
	public final int side;
	/** Szerokość marginesu (halo) w komórkach po każdej ze stron rdzenia. */
	public final int halo;

	/** Zgrubna wstępna wysokość 2D powierzchni terenu w każdej komórce siatki. */
	private final short[] prelimY;
	/** Wysokość terenu po wypełnieniu depresji algorytmem Priority-Flood Barnesa. */
	private final short[] filledY;
	/** Zakodowany identyfikator {@link CryoRegime#id} dla każdej komórki siatki. */
	private final byte[] regime;
	/** Indeks docelowej komórki sąsiedniej w lesie rozpinającym spływu D8 ({@code -1} dla ujść brzegowych/oceanicznych). */
	private final int[] flowTo;
	/** Skumulowany strumień wody ciekłej przepływający przez każdą komórkę. */
	private final float[] waterFlux;
	/** Skumulowany strumień mas lodu przepływający przez każdą komórkę. */
	private final float[] iceFlux;
	/** Składowa X wygładzonego i znormalizowanego wektora naporu lodu w każdej komórce. */
	private final float[] pushDirX;
	/** Składowa Z wygładzonego i znormalizowanego wektora naporu lodu w każdej komórce. */
	private final float[] pushDirZ;

	/** Tablica niemutowalnych list portali granicznych indeksowana lokalnym indeksem regionu Macro w tym Mega. */
	private final List<BoundaryPortal>[] macroPortals;
	/** Łączna liczba wyodrębnionych portali rzecznych na granicach regionów Macro w tym Mega. */
	public final int totalRiverPortals;
	/** Łączna liczba wyodrębnionych portali lodowcowych na granicach regionów Macro w tym Mega. */
	public final int totalGlacierPortals;
	/** Maksymalna wartość strumienia wody zarejestrowana w tym regionie Mega. */
	public final float maxWaterFlux;
	/** Maksymalna wartość strumienia lodu zarejestrowana w tym regionie Mega. */
	public final float maxIceFlux;
	/** Czas obliczenia regionu Mega w nanosekundach (do diagnostyki). */
	public final long computeNanos;

	MegaRegion(
			int megaX,
			int megaZ,
			RegionProfile profile,
			PetaRegion parentPeta,
			List<BoundaryPortal> petaPortals,
			int seaLevel,
			short[] prelimY,
			short[] filledY,
			byte[] regime,
			int[] flowTo,
			float[] waterFlux,
			float[] iceFlux,
			float[] pushDirX,
			float[] pushDirZ,
			List<BoundaryPortal>[] macroPortals,
			int totalRiverPortals,
			int totalGlacierPortals,
			float maxWaterFlux,
			float maxIceFlux,
			long computeNanos
	) {
		this.megaX = megaX;
		this.megaZ = megaZ;
		this.profile = profile;
		this.parentPeta = parentPeta;
		this.petaPortals = petaPortals;
		this.minBlockX = profile.megaMinBlock(megaX);
		this.minBlockZ = profile.megaMinBlock(megaZ);
		this.seaLevel = seaLevel;
		this.side = profile.megaPaddedCells;
		this.halo = profile.megaHaloCells;
		this.prelimY = prelimY;
		this.filledY = filledY;
		this.regime = regime;
		this.flowTo = flowTo;
		this.waterFlux = waterFlux;
		this.iceFlux = iceFlux;
		this.pushDirX = pushDirX;
		this.pushDirZ = pushDirZ;
		this.macroPortals = macroPortals;
		this.totalRiverPortals = totalRiverPortals;
		this.totalGlacierPortals = totalGlacierPortals;
		this.maxWaterFlux = maxWaterFlux;
		this.maxIceFlux = maxIceFlux;
		this.computeNanos = computeNanos;
	}

	/**
	 * Pobiera z pamięci podręcznej lub oblicza {@link MegaRegion} dla podanych współrzędnych Mega,
	 * zapewniając jednokrotne obliczenie przy współbieżnym dostępie wielu wątków.
	 */
	public static MegaRegion getOrCompute(RegionPos.RegionContext ctx, int megaX, int megaZ) {
		MegaCacheKey key = new MegaCacheKey(ctx.worldSeed(), megaX, megaZ, ctx.profile());
		CompletableFuture<MegaRegion> existing = CACHE.getIfPresent(key);
		if (existing != null) {
			return existing.join();
		}

		CompletableFuture<MegaRegion> created = new CompletableFuture<>();
		CompletableFuture<MegaRegion> racer = CACHE.asMap().putIfAbsent(key, created);
		if (racer != null) {
			return racer.join();
		}

		LakeWaterworksCache.calculatingWaterworks.incrementAndGet();
		LakeWaterworksCache.lastCalculationTime = System.currentTimeMillis();
		LakeWaterworksCache.currentWaterworksStatus = "Analyzing continental watersheds...";
		try {
			MegaRegion computed = MegaRegionSolver.compute(ctx, megaX, megaZ);
			created.complete(computed);
			return computed;
		} catch (Throwable t) {
			CACHE.invalidate(key);
			created.completeExceptionally(t);
			throw t;
		} finally {
			LakeWaterworksCache.calculatingWaterworks.decrementAndGet();
		}
	}

	/** Czyści pamięć podręczną wszystkich regionów Mega. */
	public static void clearCache() {
		CACHE.invalidateAll();
	}

	/** Przelicza współrzędne bloku świata {@code (blockX, blockZ)} na płaski indeks komórki w poszerzonej siatce Mega. */
	public int cellIndexForBlock(int blockX, int blockZ) {
		int cx = ((blockX - minBlockX) >> profile.megaCellShift) + halo;
		int cz = ((blockZ - minBlockZ) >> profile.megaCellShift) + halo;
		cx = Math.max(0, Math.min(side - 1, cx));
		cz = Math.max(0, Math.min(side - 1, cz));
		return cz * side + cx;
	}

	/** Zwraca współrzędną X środka komórki o lokalnym indeksie {@code px} w blokach świata. */
	public int cellCenterBlockX(int px) {
		return minBlockX + ((px - halo) << profile.megaCellShift) + (profile.megaCellSize >> 1);
	}

	/** Zwraca współrzędną Z środka komórki o lokalnym indeksie {@code pz} w blokach świata. */
	public int cellCenterBlockZ(int pz) {
		return minBlockZ + ((pz - halo) << profile.megaCellShift) + (profile.megaCellSize >> 1);
	}

	/** Zwraca wstępną wysokość 2D terenu w komórce o płaskim indeksie {@code idx}. */
	public int getPrelimY(int idx) {
		return prelimY[idx];
	}

	/** Zwraca wysokość po wypełnieniu depresji w komórce o płaskim indeksie {@code idx}. */
	public int getFilledY(int idx) {
		return filledY[idx];
	}

	/** Zwraca reżim {@link CryoRegime} komórki o płaskim indeksie {@code idx}. */
	public CryoRegime getRegime(int idx) {
		return CryoRegime.byId(regime[idx]);
	}

	/** Zwraca {@code true}, jeśli komórka stanowi prawdziwe ujście oceaniczne (a nie nizinę przybrzeżną Y=63/64). */
	public boolean isTrueOceanCell(int idx) {
		return regime[idx] == CryoRegime.OCEAN_SINK.id || prelimY[idx] <= seaLevel - 3;
	}

	/** Zwraca indeks komórki docelowej spływu D8 dla komórki {@code idx} (lub {@code -1} dla ujścia). */
	public int getFlowTo(int idx) {
		return flowTo[idx];
	}

	/** Zwraca skumulowany strumień wody w komórce o indeksie {@code idx}. */
	public float getWaterFlux(int idx) {
		return waterFlux[idx];
	}

	/** Zwraca skumulowany strumień lodu w komórce o indeksie {@code idx}. */
	public float getIceFlux(int idx) {
		return iceFlux[idx];
	}

	/** Zwraca składową X wektora naporu lodu w komórce o indeksie {@code idx}. */
	public float getPushDirX(int idx) {
		return pushDirX[idx];
	}

	/** Zwraca składową Z wektora naporu lodu w komórce o indeksie {@code idx}. */
	public float getPushDirZ(int idx) {
		return pushDirZ[idx];
	}

	/** Próbkuje wstępną wysokość 2D terenu w zadanym punkcie świata {@code (blockX, blockZ)}. */
	public int samplePrelimY(int blockX, int blockZ) {
		return prelimY[cellIndexForBlock(blockX, blockZ)];
	}

	/** Próbkuje wysokość po wypełnieniu depresji w zadanym punkcie świata {@code (blockX, blockZ)}. */
	public int sampleFilledY(int blockX, int blockZ) {
		return filledY[cellIndexForBlock(blockX, blockZ)];
	}

	/** Próbkuje reżim {@link CryoRegime} w zadanym punkcie świata {@code (blockX, blockZ)}. */
	public CryoRegime sampleCryoRegime(int blockX, int blockZ) {
		return CryoRegime.byId(regime[cellIndexForBlock(blockX, blockZ)]);
	}

	/** Próbkuje skumulowany strumień wody w zadanym punkcie świata {@code (blockX, blockZ)}. */
	public float sampleWaterFlux(int blockX, int blockZ) {
		return waterFlux[cellIndexForBlock(blockX, blockZ)];
	}

	/** Próbkuje skumulowany strumień lodu w zadanym punkcie świata {@code (blockX, blockZ)}. */
	public float sampleIceFlux(int blockX, int blockZ) {
		return iceFlux[cellIndexForBlock(blockX, blockZ)];
	}

	/** Zapisuje do tablicy {@code outXZ} (długość >= 2) składowe X i Z wektora naporu lodu w punkcie {@code (blockX, blockZ)}. */
	public void samplePushVector(int blockX, int blockZ, float[] outXZ) {
		int idx = cellIndexForBlock(blockX, blockZ);
		outXZ[0] = pushDirX[idx];
		outXZ[1] = pushDirZ[idx];
	}

	/**
	 * Zwraca niemutowalną listę portali granicznych dla podrzędnego regionu Macro o współrzędnych
	 * {@code (macroX, macroZ)}, lub pustą listę, jeśli Macro leży poza tym regionem Mega.
	 */
	public List<BoundaryPortal> getPortalsForMacro(int macroX, int macroZ) {
		if (profile.macroToMega(macroX) != megaX || profile.macroToMega(macroZ) != megaZ) {
			return List.of();
		}
		return macroPortals[profile.macroLocalIndexInMega(macroX, macroZ)];
	}
}
