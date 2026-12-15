package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import com.google.common.cache.Cache;
import com.k8bus.outflow.config.OutflowConfig;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialHydrologyData;
import com.k8bus.outflow.worldgen.region.MacroRegion;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Rozwiązane, niemutowalne pole lodowcowe SIA (Shallow Ice Approximation) dla pojedynczego
 * regionu {@link MacroRegion} wraz z pamięcią podręczną, metodami zapytań oraz fasadą delegującą
 * ewaluację kolumn, umieszczanie w chunku i post-processing warstw lodu i śniegu.
 */
public final class SiaGlacierField {
	/** Przesunięcie bitowe rozmiaru pojedynczej komórki siatki SIA ({@code 1 << 3 = 8x8} bloków). */
	public static final int CELL_SHIFT = SiaGlacierConfig.CELL_SHIFT;
	/** Długość boku jednej komórki siatki SIA w blokach (8 bloków). */
	public static final int CELL_SIZE = SiaGlacierConfig.CELL_SIZE;
	/** Maksymalny margines wygaszania (w blokach) wokół struktur powierzchniowych. */
	public static final int STRUCTURE_MARGIN_BLOCKS = SiaGlacierConfig.STRUCTURE_MARGIN_BLOCKS;

	/** Współdzielona pusta instancja zwracana dla regionów Macro bez alpejskich lodowców SIA. */
	public static final SiaGlacierField EMPTY = new SiaGlacierField();

	/** Liczba aktywnie trwających obliczeń pól lodowcowych SIA (używana w ekranie ładowania). */
	public static final AtomicInteger calculatingGlacierworks = new AtomicInteger(0);
	/** Bieżący opis tekstowy etapu obliczeń lodowców SIA dla ekranu postępu / diagnostyki. */
	public static volatile String currentGlacierworksStatus = "Initializing...";

	/** Pamięć podręczna surowych pól SIA (przed zszyciem granic). */
	private static final Cache<SiaCacheKey, SiaGlacierField> RAW_CACHE = CacheBuilder.newBuilder()
			.maximumSize(512L)
			.concurrencyLevel(32)
			.build();
	/** Deduplikacja równoległych obliczeń surowych pól SIA pod C2ME. */
	private static final ConcurrentHashMap<SiaCacheKey, CompletableFuture<SiaGlacierField>> RAW_IN_FLIGHT = new ConcurrentHashMap<>();

	/** Pamięć podręczna rozwiązanych (zszytych) pól lodowcowych SIA indeksowana regionem Macro i mnożnikiem skali. */
	private static final Cache<SiaCacheKey, SiaGlacierField> CACHE = CacheBuilder.newBuilder()
			.maximumSize(512L)
			.concurrencyLevel(32)
			.build();
	/** Deduplikacja równoległych obliczeń tego samego regionu Macro pod C2ME (likwiduje efekt thundering herd). */
	private static final ConcurrentHashMap<SiaCacheKey, CompletableFuture<SiaGlacierField>> IN_FLIGHT = new ConcurrentHashMap<>();

	/** Klucz pamięci podręcznej pola SIA uwzględniający ziarno świata, współrzędne Macro, profil i skalę ścian. */
	private record SiaCacheKey(long seed, int macroX, int macroZ, RegionProfile profile, int scaleKey) {
	}

	/** Czy pole lodowcowe jest puste (brak aktywnych komórek lodu ani strefy proglacjalnej). */
	public final boolean empty;
	/** Współrzędna X regionu Macro. */
	public final int macroX;
	/** Współrzędna Z regionu Macro. */
	public final int macroZ;
	/** Profil skali regionów użyty do obliczeń. */
	public final RegionProfile profile;
	/** Ziarno świata używane do deterministycznych szumów detali powierzchni i gór lodowych. */
	public final long worldSeed;
	/** Prekomputowana składowa X jednostkowego wektora wiatru (zaspy śnieżne i sastrugi). */
	final double windX;
	/** Prekomputowana składowa Z jednostkowego wektora wiatru (zaspy śnieżne i sastrugi). */
	final double windZ;
	/** Minimalna współrzędna X bloku świata należąca do rdzenia tego Macro. */
	public final int minBlockX;
	/** Minimalna współrzędna Z bloku świata należąca do rdzenia tego Macro. */
	public final int minBlockZ;
	/** Maksymalna współrzędna X bloku świata należąca do rdzenia tego Macro (włącznie). */
	public final int maxBlockX;
	/** Maksymalna współrzędna Z bloku świata należąca do rdzenia tego Macro (włącznie). */
	public final int maxBlockZ;
	/** Liczba komórek SIA wzdłuż boku rdzenia Macro (64 w Vanilla, 128 w Lithosphere). */
	public final int coreCells;
	/** Liczba wierzchołków wzdłuż boku przechowywanej siatki ({@code coreCells + 1}) dla dokładnej interpolacji na krawędziach. */
	public final int storeSide;

	// Kompaktowe tablice wierzchołkowe rdzeń+1 (długość = storeSide * storeSide)
	final float[] bed;
	final float[] iceH;
	final int surfPadSide;
	final float[] smoothSurfPad;
	final short[] lakeWaterY;
	final short[] impoundedWaterY;
	final byte[] calvingFactor;
	final byte[] cliffBackDist;
	final short[] proglacialDist;
	final int proglacialPadSide;
	final short[] proglacialPad;
	final byte[] rockDist;
	final byte[] flowDirX;
	final byte[] flowDirZ;
	final byte[] zoneIndex;
	final byte[] strainIndex;
	final byte[] moraineLoad;
	final byte[] snoutMoraine;
	final byte[] collisionIntensity;
	final byte[] collisionSide;
	final boolean[] activeNanos;
	/** Rozwiązany trójwymiarowy system hydrologii glacjalnej (supraglacjalnej, englacjalnej, podglacjalnej i proglacjalnej). */
	public final GlacialHydrologyData hydrology;

	// Statystyki diagnostyczne wypisywane przez komendę /outflow glacier
	public final int glacierCellCount;
	public final int firnCellCount;
	public final int tongueCellCount;
	public final int calvingCellCount;
	public final int moraineCellCount;
	public final int impoundedCellCount;
	public final int collisionCellCount;
	public final float maxThickness;
	public final int maxTopY;
	public final int samplePeakX;
	public final int samplePeakY;
	public final int samplePeakZ;
	public final int sampleCliffX;
	public final int sampleCliffY;
	public final int sampleCliffZ;
	public final int sampleImpoundX;
	public final int sampleImpoundY;
	public final int sampleImpoundZ;
	public final int sampleCollisionX;
	public final int sampleCollisionY;
	public final int sampleCollisionZ;
	public final long computeNanos;
	public final long sampleNanos;
	public final long setupNanos;
	public final long siaLoopNanos;
	public final long impoundNanos;
	public final long postNanos;

	/** Konstruktor tworzący współdzieloną pustą instancję {@link #EMPTY}. */
	private SiaGlacierField() {
		this.empty = true;
		this.macroX = 0;
		this.macroZ = 0;
		this.profile = RegionProfile.VANILLA;
		this.worldSeed = 0L;
		this.windX = 1.0;
		this.windZ = 0.0;
		this.minBlockX = 0;
		this.minBlockZ = 0;
		this.maxBlockX = -1;
		this.maxBlockZ = -1;
		this.coreCells = 0;
		this.storeSide = 0;
		this.bed = null;
		this.iceH = null;
		this.surfPadSide = 0;
		this.smoothSurfPad = null;
		this.lakeWaterY = null;
		this.impoundedWaterY = null;
		this.calvingFactor = null;
		this.cliffBackDist = null;
		this.proglacialDist = null;
		this.proglacialPadSide = 0;
		this.proglacialPad = null;
		this.rockDist = null;
		this.flowDirX = null;
		this.flowDirZ = null;
		this.zoneIndex = null;
		this.strainIndex = null;
		this.moraineLoad = null;
		this.snoutMoraine = null;
		this.collisionIntensity = null;
		this.collisionSide = null;
		this.activeNanos = null;
		this.hydrology = GlacialHydrologyData.EMPTY;
		this.glacierCellCount = 0;
		this.firnCellCount = 0;
		this.tongueCellCount = 0;
		this.calvingCellCount = 0;
		this.moraineCellCount = 0;
		this.impoundedCellCount = 0;
		this.collisionCellCount = 0;
		this.maxThickness = 0.0f;
		this.maxTopY = 0;
		this.samplePeakX = 0;
		this.samplePeakY = 0;
		this.samplePeakZ = 0;
		this.sampleCliffX = 0;
		this.sampleCliffY = 0;
		this.sampleCliffZ = 0;
		this.sampleImpoundX = 0;
		this.sampleImpoundY = 0;
		this.sampleImpoundZ = 0;
		this.sampleCollisionX = 0;
		this.sampleCollisionY = 0;
		this.sampleCollisionZ = 0;
		this.computeNanos = 0L;
		this.sampleNanos = 0L;
		this.setupNanos = 0L;
		this.siaLoopNanos = 0L;
		this.impoundNanos = 0L;
		this.postNanos = 0L;
	}

	/** Konstruktor inicjalizujący gotowe, niemutowalne pole lodowcowe SIA. */
	SiaGlacierField(
			int macroX,
			int macroZ,
			RegionProfile profile,
			long worldSeed,
			int coreCells,
			int storeSide,
			float[] bed,
			float[] iceH,
			int surfPadSide,
			float[] smoothSurfPad,
			short[] lakeWaterY,
			short[] impoundedWaterY,
			byte[] calvingFactor,
			byte[] cliffBackDist,
			short[] proglacialDist,
			int proglacialPadSide,
			short[] proglacialPad,
			byte[] rockDist,
			byte[] flowDirX,
			byte[] flowDirZ,
			byte[] zoneIndex,
			byte[] strainIndex,
			byte[] moraineLoad,
			byte[] snoutMoraine,
			byte[] collisionIntensity,
			byte[] collisionSide,
			boolean[] activeNanos,
			GlacialHydrologyData hydrology,
			int glacierCellCount,
			int firnCellCount,
			int tongueCellCount,
			int calvingCellCount,
			int moraineCellCount,
			int impoundedCellCount,
			int collisionCellCount,
			float maxThickness,
			int maxTopY,
			int samplePeakX,
			int samplePeakY,
			int samplePeakZ,
			int sampleCliffX,
			int sampleCliffY,
			int sampleCliffZ,
			int sampleImpoundX,
			int sampleImpoundY,
			int sampleImpoundZ,
			int sampleCollisionX,
			int sampleCollisionY,
			int sampleCollisionZ,
			long computeNanos,
			long sampleNanos,
			long setupNanos,
			long siaLoopNanos,
			long impoundNanos,
			long postNanos
	) {
		this.empty = false;
		this.macroX = macroX;
		this.macroZ = macroZ;
		this.profile = profile;
		this.worldSeed = worldSeed;
		double windAngle = ((worldSeed >>> 16) & 0xFFFFL) * (Math.PI * 2.0 / 65536.0);
		this.windX = Math.cos(windAngle);
		this.windZ = Math.sin(windAngle);
		this.minBlockX = profile.macroMinBlock(macroX);
		this.minBlockZ = profile.macroMinBlock(macroZ);
		this.maxBlockX = this.minBlockX + profile.macroSize - 1;
		this.maxBlockZ = this.minBlockZ + profile.macroSize - 1;
		this.coreCells = coreCells;
		this.storeSide = storeSide;
		this.bed = bed;
		this.iceH = iceH;
		this.surfPadSide = surfPadSide;
		this.smoothSurfPad = smoothSurfPad;
		this.lakeWaterY = lakeWaterY;
		this.impoundedWaterY = impoundedWaterY;
		this.calvingFactor = calvingFactor;
		this.cliffBackDist = cliffBackDist;
		this.proglacialDist = proglacialDist;
		this.proglacialPadSide = proglacialPadSide;
		this.proglacialPad = proglacialPad;
		this.rockDist = rockDist;
		this.flowDirX = flowDirX;
		this.flowDirZ = flowDirZ;
		this.zoneIndex = zoneIndex;
		this.strainIndex = strainIndex;
		this.moraineLoad = moraineLoad;
		this.snoutMoraine = snoutMoraine;
		this.collisionIntensity = collisionIntensity;
		this.collisionSide = collisionSide;
		this.activeNanos = activeNanos;
		this.hydrology = hydrology != null ? hydrology : GlacialHydrologyData.EMPTY;
		this.glacierCellCount = glacierCellCount;
		this.firnCellCount = firnCellCount;
		this.tongueCellCount = tongueCellCount;
		this.calvingCellCount = calvingCellCount;
		this.moraineCellCount = moraineCellCount;
		this.impoundedCellCount = impoundedCellCount;
		this.collisionCellCount = collisionCellCount;
		this.maxThickness = maxThickness;
		this.maxTopY = maxTopY;
		this.samplePeakX = samplePeakX;
		this.samplePeakY = samplePeakY;
		this.samplePeakZ = samplePeakZ;
		this.sampleCliffX = sampleCliffX;
		this.sampleCliffY = sampleCliffY;
		this.sampleCliffZ = sampleCliffZ;
		this.sampleImpoundX = sampleImpoundX;
		this.sampleImpoundY = sampleImpoundY;
		this.sampleImpoundZ = sampleImpoundZ;
		this.sampleCollisionX = sampleCollisionX;
		this.sampleCollisionY = sampleCollisionY;
		this.sampleCollisionZ = sampleCollisionZ;
		this.computeNanos = computeNanos;
		this.sampleNanos = sampleNanos;
		this.setupNanos = setupNanos;
		this.siaLoopNanos = siaLoopNanos;
		this.impoundNanos = impoundNanos;
		this.postNanos = postNanos;
	}

	/**
	 * Pobiera z pamięci podręcznej lub oblicza surowe (niezszyte) pole lodowcowe SIA dla regionu Macro {@code (macroX, macroZ)}.
	 */
	static SiaGlacierField getRawOrCompute(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			int macroX,
			int macroZ,
			LakeBasinData[] macroLakes
	) {
		if (!OutflowConfig.glaciers().enabled) {
			return EMPTY;
		}
		RegionProfile profile = ctx.profile();
		int scaleKey = Math.round(BasinGlacierSystem.wallHeightScale * 100.0f);
		SiaCacheKey key = new SiaCacheKey(ctx.worldSeed(), macroX, macroZ, profile, scaleKey);
		SiaGlacierField cached = RAW_CACHE.getIfPresent(key);
		if (cached != null) {
			return cached;
		}

		CompletableFuture<SiaGlacierField> created = new CompletableFuture<>();
		CompletableFuture<SiaGlacierField> existing = RAW_IN_FLIGHT.putIfAbsent(key, created);
		if (existing != null) {
			return existing.join();
		}
		calculatingGlacierworks.incrementAndGet();
		currentGlacierworksStatus = "Screening alpine peaks...";
		try {
			SiaGlacierField computed = SiaGlacierSolver.compute(ctx, mega, macroX, macroZ, macroLakes);
			RAW_CACHE.put(key, computed);
			created.complete(computed);
			return computed;
		} catch (Throwable t) {
			created.completeExceptionally(t);
			throw t;
		} finally {
			calculatingGlacierworks.decrementAndGet();
			RAW_IN_FLIGHT.remove(key, created);
		}
	}

	/**
	 * Pobiera z pamięci podręcznej lub oblicza zszyte na granicach pole lodowcowe SIA dla regionu Macro {@code (macroX, macroZ)},
	 * z uwzględnieniem aktualnego mnożnika {@link BasinGlacierSystem#wallHeightScale}.
	 */
	public static SiaGlacierField getOrCompute(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			int macroX,
			int macroZ,
			LakeBasinData[] macroLakes
	) {
		if (!OutflowConfig.glaciers().enabled) {
			return EMPTY;
		}
		RegionProfile profile = ctx.profile();
		int scaleKey = Math.round(BasinGlacierSystem.wallHeightScale * 100.0f);
		SiaCacheKey key = new SiaCacheKey(ctx.worldSeed(), macroX, macroZ, profile, scaleKey);
		SiaGlacierField cached = CACHE.getIfPresent(key);
		if (cached != null) {
			return cached;
		}

		// Deduplikacja równoległych wątków (C2ME): tylko jeden wątek liczy dany MacroRegion, pozostałe współdzielą wynik
		CompletableFuture<SiaGlacierField> created = new CompletableFuture<>();
		CompletableFuture<SiaGlacierField> existing = IN_FLIGHT.putIfAbsent(key, created);
		if (existing != null) {
			return existing.join();
		}
		try {
			SiaGlacierField raw = getRawOrCompute(ctx, mega, macroX, macroZ, macroLakes);
			SiaGlacierField computed = raw.isEmpty() ? EMPTY : SiaBoundaryStitcher.stitch(ctx, raw);
			CACHE.put(key, computed);
			created.complete(computed);
			return computed;
		} catch (Throwable t) {
			created.completeExceptionally(t);
			throw t;
		} finally {
			IN_FLIGHT.remove(key, created);
		}
	}

	/** Czyści pamięć podręczną wszystkich pól lodowcowych SIA. */
	public static void clearCache() {
		CACHE.invalidateAll();
		IN_FLIGHT.clear();
		RAW_CACHE.invalidateAll();
		RAW_IN_FLIGHT.clear();
		SiaTerrainTileCache.clearCache();
	}

	/** Zwraca {@code true}, jeśli w tym regionie Macro nie występują żadne lodowce SIA. */
	public boolean isEmpty() {
		return empty;
	}

	/** Zwraca {@code true}, jeśli wskazany lokalny kafelek Nano zawiera lód SIA lub wodę proglacjalną. */
	public boolean isNanoActive(int localNanoIdx) {
		return !empty && localNanoIdx >= 0 && localNanoIdx < activeNanos.length && activeNanos[localNanoIdx];
	}

	/** Zwraca {@code true}, jeśli pole zawiera przynajmniej jedną komórkę aktywnego klifu cielenia. */
	public boolean hasCalvingCliff() {
		return calvingCellCount > 0;
	}

	/** Zwraca {@code true}, jeśli w polu występują niecki z wodą podniesioną lub spiętrzoną przez lodowiec. */
	public boolean hasImpoundedLakes() {
		return impoundedCellCount > 0;
	}

	/** Zwraca {@code true}, jeśli w polu wykryto strefę kolizji / nasunięcia dwóch lodowców. */
	public boolean hasCollisionThrust() {
		return collisionCellCount > 0;
	}

	/**
	 * Sprawdza, czy w prostokącie {@code [x0..x1] x [z0..z1]} występuje woda jeziora spiętrzonego przez lodowiec
	 * przecinająca się z zakresem wysokości {@code [minY..maxY]} (używane przez {@code LakeStructureGuard}).
	 */
	public boolean hasImpoundedWaterInBox(
			int x0,
			int x1,
			int z0,
			int z1,
			int minY,
			int maxY,
			boolean ignoreVertical
	) {
		if (empty || impoundedCellCount == 0 || impoundedWaterY == null) {
			return false;
		}
		int bx0 = Math.max(x0, minBlockX);
		int bx1 = Math.min(x1, maxBlockX);
		int bz0 = Math.max(z0, minBlockZ);
		int bz1 = Math.min(z1, maxBlockZ);
		if (bx0 > bx1 || bz0 > bz1) {
			return false;
		}
		int gx0 = Math.max(0, (bx0 - minBlockX) >> CELL_SHIFT);
		int gx1 = Math.min(storeSide - 1, ((bx1 - minBlockX) >> CELL_SHIFT) + 1);
		int gz0 = Math.max(0, (bz0 - minBlockZ) >> CELL_SHIFT);
		int gz1 = Math.min(storeSide - 1, ((bz1 - minBlockZ) >> CELL_SHIFT) + 1);
		for (int sz = gz0; sz <= gz1; sz++) {
			int row = sz * storeSide;
			for (int sx = gx0; sx <= gx1; sx++) {
				int idx = row + sx;
				short iw = impoundedWaterY[idx];
				if (iw != SiaGlacierConfig.UNSET_LAKE && bed[idx] < iw) {
					if (ignoreVertical || (maxY >= Math.floor(bed[idx]) - 2 && minY <= iw + 4)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/**
	 * Szybki, bezalokacyjny odczyt zinterpolowanej dwuliniowo miąższości lodu SIA (w blokach)
	 * w kolumnie {@code (wx, wz)}. Zwraca {@code 0.0f}, gdy pole jest puste lub poza rdzeniem Macro.
	 */
	public float sampleIceThicknessAt(int wx, int wz) {
		if (empty || wx < minBlockX || wx > maxBlockX || wz < minBlockZ || wz > maxBlockZ) {
			return 0.0f;
		}
		int relX = wx - minBlockX;
		int relZ = wz - minBlockZ;
		int gx = relX >> CELL_SHIFT;
		int gz = relZ >> CELL_SHIFT;
		if (gx < 0 || gx >= coreCells || gz < 0 || gz >= coreCells) {
			return 0.0f;
		}
		int idx00 = gz * storeSide + gx;
		float h00 = iceH[idx00];
		float h10 = iceH[idx00 + 1];
		float h01 = iceH[idx00 + storeSide];
		float h11 = iceH[idx00 + storeSide + 1];
		if (h00 <= 0.0f && h10 <= 0.0f && h01 <= 0.0f && h11 <= 0.0f) {
			return 0.0f;
		}
		float fx = (relX & SiaGlacierConfig.CELL_MASK) * SiaGlacierConfig.INV_CELL_SIZE;
		float fz = (relZ & SiaGlacierConfig.CELL_MASK) * SiaGlacierConfig.INV_CELL_SIZE;
		float w00 = (1.0f - fx) * (1.0f - fz);
		float w10 = fx * (1.0f - fz);
		float w01 = (1.0f - fx) * fz;
		float w11 = fx * fz;
		return h00 * w00 + h10 * w10 + h01 * w01 + h11 * w11;
	}

	/**
	 * Sprawdza, czy w prostokącie {@code [x0..x1] x [z0..z1]} występuje lód lodowca SIA o miąższości
	 * co najmniej {@code minThickness} bloków i przecinający się pionowo z zakresem {@code [minY..maxY]}.
	 */
	public boolean hasGlacierIceInBox(
			int x0,
			int x1,
			int z0,
			int z1,
			int minY,
			int maxY,
			float minThickness,
			boolean ignoreVertical
	) {
		if (empty) {
			return false;
		}
		int bx0 = Math.max(x0, minBlockX);
		int bx1 = Math.min(x1, maxBlockX);
		int bz0 = Math.max(z0, minBlockZ);
		int bz1 = Math.min(z1, maxBlockZ);
		if (bx0 > bx1 || bz0 > bz1) {
			return false;
		}

		int gx0 = Math.max(0, (bx0 - minBlockX) >> CELL_SHIFT);
		int gx1 = Math.min(storeSide - 1, ((bx1 - minBlockX) >> CELL_SHIFT) + 1);
		int gz0 = Math.max(0, (bz0 - minBlockZ) >> CELL_SHIFT);
		int gz1 = Math.min(storeSide - 1, ((bz1 - minBlockZ) >> CELL_SHIFT) + 1);
		boolean anyVertexIce = false;
		float minBed = Float.POSITIVE_INFINITY;
		for (int sz = gz0; sz <= gz1; sz++) {
			int row = sz * storeSide;
			for (int sx = gx0; sx <= gx1; sx++) {
				int idx = row + sx;
				if (iceH[idx] > 0.25f) {
					anyVertexIce = true;
					float b = bed[idx];
					if (b < minBed) {
						minBed = b;
					}
				}
			}
		}
		if (!anyVertexIce) {
			return false;
		}
		if (!ignoreVertical && maxY < minBed - 14.0f) {
			return false;
		}

		for (int wx = bx0; ; wx += 4) {
			if (wx > bx1) wx = bx1;
			for (int wz = bz0; ; wz += 4) {
				if (wz > bz1) wz = bz1;
				if (sampleIceThicknessAt(wx, wz) >= minThickness) {
					return true;
				}
				if (wz == bz1) break;
			}
			if (wx == bx1) break;
		}
		return false;
	}

	/** Szybki test O(1), czy w jakimkolwiek wierzchołku siatki 8×8 pokrywającym chunk {@code (chunkMinX, chunkMinZ)} leży lód. */
	boolean hasGlacierIceInChunk(int chunkMinX, int chunkMinZ) {
		if (empty || chunkMinX + 15 < minBlockX || chunkMinX > maxBlockX
				|| chunkMinZ + 15 < minBlockZ || chunkMinZ > maxBlockZ) {
			return false;
		}
		int gx0 = Math.max(0, (chunkMinX - minBlockX) >> CELL_SHIFT);
		int gx1 = Math.min(storeSide - 1, ((chunkMinX + 15 - minBlockX) >> CELL_SHIFT) + 1);
		int gz0 = Math.max(0, (chunkMinZ - minBlockZ) >> CELL_SHIFT);
		int gz1 = Math.min(storeSide - 1, ((chunkMinZ + 15 - minBlockZ) >> CELL_SHIFT) + 1);
		for (int sz = gz0; sz <= gz1; sz++) {
			int row = sz * storeSide;
			for (int sx = gx0; sx <= gx1; sx++) {
				if (iceH[row + sx] > 0.0f) {
					return true;
				}
			}
		}
		return false;
	}

	/** Ewaluuje pojedynczą kolumnę {@code (wx, wz)} w polu lodowcowym SIA. */
	public void evaluateColumn(int wx, int wz, SiaColumnSample out) {
		SiaColumnEvaluator.evaluateColumn(this, wx, wz, out);
	}

	/** Umieszcza rozwiązane pole lodowca SIA oraz detale strefy proglacjalnej w pojedynczym chunku 16x16. */
	public boolean placeInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkX,
			int chunkZ,
			BlockPos.MutableBlockPos mutablePos
	) {
		return SiaChunkPlacer.placeInChunk(
				this, level, chunk, sections, wsHeightmap, minY, maxY, minSectionY, chunkX, chunkZ, mutablePos
		);
	}

	/**
	 * Przebieg wygładzania lodu i śniegu na lodowcach oraz stokach górskich uruchamiany w etapie
	 * {@code TOP_LAYER_MODIFICATION}.
	 */
	public static void smoothGlacierSnowInChunk(
			WorldGenLevel level,
			ChunkGenerator chunkGenerator,
			int chunkX,
			int chunkZ
	) {
		SiaSnowPostSmoother.smoothGlacierSnowInChunk(level, chunkGenerator, chunkX, chunkZ);
	}

	/** Zbiera obwiednie chronionych powierzchniowych struktur wokół bieżącego chunka. */
	public static List<BoundingBox> collectNearbyStructureBoxes(
			WorldGenLevel level,
			int chunkX,
			int chunkZ,
			int chunkMinX,
			int chunkMinZ
	) {
		return SiaStructureProtection.collectNearbyStructureBoxes(level, chunkX, chunkZ, chunkMinX, chunkMinZ);
	}

	/** Płynnie wygasza miąższość lodowca wokół elementów chronionych struktur powierzchniowych. */
	public static float computeStructureMask(
			List<BoundingBox> boxes,
			int wx,
			int wz,
			int surfaceY,
			float localThickness
	) {
		return SiaStructureProtection.computeStructureMask(boxes, wx, wz, surfaceY, localThickness);
	}

	/**
	 * Wyznacza lokalną odległość od klifu cielenia, w obrębie której proglacjalna laguna pozostaje
	 * otwartą wodą z rozdzielonymi krami (bez ciągłej tafli {@code ICE}).
	 */
	public static double computeProglacialClearEdge(int wx, int wz, long worldSeed) {
		return 96.0 + (WorldgenMath.fbm2D(wx * 0.014, wz * 0.014, worldSeed ^ 0x31F2C409L, 2) - 0.5) * 26.0;
	}
}
