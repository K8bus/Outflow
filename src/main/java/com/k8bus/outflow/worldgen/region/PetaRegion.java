package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.lake.LakeWaterworksCache;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Poziom 0 — Kontynentalny router zlewni ({@code 32768x32768} w Vanilla, {@code 65536x65536} w Lithosphere).
 *
 * <p>Przechowuje obliczone pola 2D poziomu Peta, pamięć podręczną single-flight oraz deterministyczne
 * portale graniczne {@link BoundaryPortal} dla podrzędnych {@link MegaRegion}.
 * Samo rozwiązywanie delegowane jest do {@link PetaRegionSolver} i {@link PetaPortalExtractor}.
 */
public final class PetaRegion {
	/** Pamięć podręczna regionów Peta z deduplikacją single-flight. */
	private static final Cache<PetaCacheKey, CompletableFuture<PetaRegion>> CACHE = CacheBuilder.newBuilder()
			.maximumSize(16L)
			.concurrencyLevel(16)
			.build();

	/** Klucz pamięci podręcznej regionu Peta. */
	private record PetaCacheKey(long seed, int petaX, int petaZ, RegionProfile profile) {
	}

	/** Współrzędna X regionu Peta. */
	public final int petaX;
	/** Współrzędna Z regionu Peta. */
	public final int petaZ;
	/** Aktywny profil skali. */
	public final RegionProfile profile;
	/** Minimalna współrzędna X bloku świata należąca do rdzenia regionu Peta. */
	public final int minBlockX;
	/** Minimalna współrzędna Z bloku świata należąca do rdzenia regionu Peta. */
	public final int minBlockZ;
	/** Poziom morza w danym wymiarze. */
	public final int seaLevel;
	/** Długość boku poszerzonej siatki Peta (rdzeń + obustronne halo). */
	public final int side;
	/** Szerokość marginesu halo w komórkach. */
	public final int halo;

	/** Minimalna wysokość 2D (min-pooling 2x2) w każdej komórce Peta. */
	private final short[] minPrelimY;
	/** Wysokość po wypełnieniu depresji Priority-Flood. */
	private final short[] filledY;
	/** Zakodowany identyfikator {@link CryoRegime#id}. */
	private final byte[] regime;
	/** Indeks komórki docelowej D8 ({@code -1} dla ujść oceanicznych/brzegowych). */
	private final int[] flowTo;
	/** Skumulowany kontynentalny strumień wody (w jednostkach komórek Peta). */
	private final float[] waterFlux;
	/** Skumulowany kontynentalny strumień lodu (w jednostkach komórek Peta). */
	private final float[] iceFlux;
	/** Niemutowalne listy portali granicznych dla każdego podrzędnego {@link MegaRegion}. */
	private final List<BoundaryPortal>[] megaPortals;

	/** Łączna liczba kontynentalnych portali rzecznych na krawędziach Mega↔Mega. */
	public final int totalMegaRiverPortals;
	/** Łączna liczba kontynentalnych portali lodowcowych na krawędziach Mega↔Mega. */
	public final int totalMegaGlacierPortals;
	/** Liczba komórek oceanicznych wykrytych w tym regionie Peta. */
	public final int oceanCellCount;
	/** Maksymalny strumień wody (w jednostkach komórek Peta). */
	public final float maxWaterFlux;
	/** Maksymalny strumień lodu (w jednostkach komórek Peta). */
	public final float maxIceFlux;
	/** Czas obliczenia regionu Peta w nanosekundach. */
	public final long computeNanos;

	PetaRegion(
			int petaX,
			int petaZ,
			RegionProfile profile,
			int seaLevel,
			short[] minPrelimY,
			short[] filledY,
			byte[] regime,
			int[] flowTo,
			float[] waterFlux,
			float[] iceFlux,
			List<BoundaryPortal>[] megaPortals,
			int totalMegaRiverPortals,
			int totalMegaGlacierPortals,
			int oceanCellCount,
			float maxWaterFlux,
			float maxIceFlux,
			long computeNanos
	) {
		this.petaX = petaX;
		this.petaZ = petaZ;
		this.profile = profile;
		this.minBlockX = profile.petaMinBlock(petaX);
		this.minBlockZ = profile.petaMinBlock(petaZ);
		this.seaLevel = seaLevel;
		this.side = profile.petaPaddedCells;
		this.halo = profile.petaHaloCells;
		this.minPrelimY = minPrelimY;
		this.filledY = filledY;
		this.regime = regime;
		this.flowTo = flowTo;
		this.waterFlux = waterFlux;
		this.iceFlux = iceFlux;
		this.megaPortals = megaPortals;
		this.totalMegaRiverPortals = totalMegaRiverPortals;
		this.totalMegaGlacierPortals = totalMegaGlacierPortals;
		this.oceanCellCount = oceanCellCount;
		this.maxWaterFlux = maxWaterFlux;
		this.maxIceFlux = maxIceFlux;
		this.computeNanos = computeNanos;
	}

	/** Pobiera z pamięci podręcznej lub jednokrotnie oblicza {@link PetaRegion}. */
	public static PetaRegion getOrCompute(RegionPos.RegionContext ctx, int petaX, int petaZ) {
		PetaCacheKey key = new PetaCacheKey(ctx.worldSeed(), petaX, petaZ, ctx.profile());
		CompletableFuture<PetaRegion> existing = CACHE.getIfPresent(key);
		if (existing != null) {
			return existing.join();
		}

		CompletableFuture<PetaRegion> created = new CompletableFuture<>();
		CompletableFuture<PetaRegion> racer = CACHE.asMap().putIfAbsent(key, created);
		if (racer != null) {
			return racer.join();
		}

		LakeWaterworksCache.calculatingWaterworks.incrementAndGet();
		LakeWaterworksCache.lastCalculationTime = System.currentTimeMillis();
		LakeWaterworksCache.currentWaterworksStatus = "Routing continental basins...";
		try {
			PetaRegion computed = PetaRegionSolver.compute(ctx, petaX, petaZ);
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

	/** Czyści pamięć podręczną wszystkich regionów Peta. */
	public static void clearCache() {
		CACHE.invalidateAll();
	}

	/** Przelicza współrzędne bloku na płaski indeks komórki w siatce Peta. */
	public int cellIndexForBlock(int blockX, int blockZ) {
		int cx = ((blockX - minBlockX) >> profile.petaCellShift) + halo;
		int cz = ((blockZ - minBlockZ) >> profile.petaCellShift) + halo;
		cx = Math.max(0, Math.min(side - 1, cx));
		cz = Math.max(0, Math.min(side - 1, cz));
		return cz * side + cx;
	}

	/** Próbkuje minimalną wysokość 2D terenu w punkcie {@code (blockX, blockZ)}. */
	public int sampleMinPrelimY(int blockX, int blockZ) {
		return minPrelimY[cellIndexForBlock(blockX, blockZ)];
	}

	/** Próbkuje wysokość po wypełnieniu depresji w punkcie {@code (blockX, blockZ)}. */
	public int sampleFilledY(int blockX, int blockZ) {
		return filledY[cellIndexForBlock(blockX, blockZ)];
	}

	/** Próbkuje reżim {@link CryoRegime} na poziomie kontynentalnym. */
	public CryoRegime sampleCryoRegime(int blockX, int blockZ) {
		return CryoRegime.byId(regime[cellIndexForBlock(blockX, blockZ)]);
	}

	/** Próbkuje kontynentalny strumień wody (w jednostkach komórek Mega dla spójności skali). */
	public float sampleContinentalWaterFluxInMegaUnits(int blockX, int blockZ) {
		return waterFlux[cellIndexForBlock(blockX, blockZ)] * profile.megaCellsPerPetaCellArea;
	}

	/** Zwraca niemutowalną listę portali kontynentalnych dla podrzędnego {@link MegaRegion}. */
	public List<BoundaryPortal> getPortalsForMega(int megaX, int megaZ) {
		if (profile.megaToPeta(megaX) != petaX || profile.megaToPeta(megaZ) != petaZ) {
			return List.of();
		}
		return megaPortals[profile.megaLocalIndexInPeta(megaX, megaZ)];
	}
}
