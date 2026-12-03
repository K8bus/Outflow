package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.feature.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;

/**
 * Poziom 1 — Region skali kontynentalnej i zlewniowej ({@code 4096x4096} w Vanilla, {@code 8192x8192} w Lithosphere).
 *
 * <p>Wykorzystuje WYŁĄCZNIE ultraszybkie próbkowanie 2D ({@link FastHeightSampler#samplePrelimHeight} + {@link BiomeResolver})
 * na poszerzonej zgrubnej siatce (rdzeń {@code 64x64} + margines halo {@code 12} komórek = {@code 88x88}),
 * spięte od góry z nadrzędnym routerem {@link PetaRegion} (portale kontynentalne {@code Mega ↔ Mega} i ciągły budżet
 * przepływu), aby uruchomić bezcykliczny algorytm wypełniania depresji Barnesa (Priority-Flood) oraz przebieg akumulacji
 * hydrologiczno-kriologicznej D8.
 *
 * <p>Płaskie niziny przybrzeżne ({@code Y=63/64}) NIE są przedwcześnie przerywane jako ujścia — rzeki spływają przez
 * nie aż do faktycznego biomu oceanu ({@link CryoRegime#OCEAN_SINK}) lub kontynentalnego portalu wyjściowego Peta,
 * dzięki czemu mogą tworzyć organiczne nizinne meandry i estuaria na styku z oceanem ({@code Y=62}).
 */
public final class MegaRegion {
	/** Przesunięcia X dla 8 sąsiadów w modelu spływu D8 (4 kierunki kardynalne + 4 przekątne). */
	private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	/** Przesunięcia Z dla 8 sąsiadów w modelu spływu D8 (4 kierunki kardynalne + 4 przekątne). */
	private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
	/** Przesunięcie (bias) wysokości zapewniające nieujemny klucz podczas pakowania wpisów do kopca binarnego. */
	private static final int HEAP_HEIGHT_BIAS = 4096;

	/** Pamięć podręczna regionów Mega z deduplikacją współbieżnych obliczeń przez {@link CompletableFuture}. */
	private static final Cache<MegaCacheKey, CompletableFuture<MegaRegion>> CACHE = CacheBuilder.newBuilder()
			.maximumSize(64L)
			.concurrencyLevel(32)
			.build();
	/** Licznik ograniczający liczbę logów podsumowujących obliczenia MegaRegion do pierwszych 4 regionów. */
	private static final AtomicInteger LOGGED_SUMMARIES = new AtomicInteger(0);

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

	/**
	 * Konstruktor inicjalizujący gotowy, niemutowalny {@link MegaRegion}.
	 */
	private MegaRegion(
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

		AlpineTarnFeature.calculatingWaterworks.incrementAndGet();
		AlpineTarnFeature.lastCalculationTime = System.currentTimeMillis();
		AlpineTarnFeature.currentWaterworksStatus = "Analyzing continental watersheds...";
		try {
			MegaRegion computed = compute(ctx, megaX, megaZ);
			created.complete(computed);
			return computed;
		} catch (Throwable t) {
			CACHE.invalidate(key);
			created.completeExceptionally(t);
			throw t;
		} finally {
			AlpineTarnFeature.calculatingWaterworks.decrementAndGet();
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

	/**
	 * Wykonuje pełny 6-etapowy potok obliczeń poziomu Mega z integracją kontynentalnych portali {@link PetaRegion}.
	 */
	private static MegaRegion compute(RegionPos.RegionContext ctx, int megaX, int megaZ) {
		long startNanos = System.nanoTime();
		RegionProfile profile = ctx.profile();
		PetaRegion parentPeta = PetaRegion.getOrCompute(ctx, profile.megaToPeta(megaX), profile.megaToPeta(megaZ));
		List<BoundaryPortal> petaPortals = parentPeta.getPortalsForMega(megaX, megaZ);

		int side = profile.megaPaddedCells;
		int area = side * side;
		int halo = profile.megaHaloCells;
		int cellShift = profile.megaCellShift;
		int halfCell = profile.megaCellSize >> 1;
		int minBlockX = profile.megaMinBlock(megaX);
		int minBlockZ = profile.megaMinBlock(megaZ);

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		BiomeResolver biomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
		int seaLevel = heightSampler.getSeaLevel();
		int oceanFloorThreshold = seaLevel - 3;

		short[] prelimY = new short[area];
		short[] filledY = new short[area];
		byte[] regime = new byte[area];
		float[] localWaterYield = new float[area];
		float[] localIceYield = new float[area];

		// Etap 1: Szybkie próbkowanie wstępnych wysokości 2D na poszerzonej siatce 88x88
		for (int pz = 0; pz < side; pz++) {
			int wz = minBlockZ + ((pz - halo) << cellShift) + halfCell;
			int row = pz * side;
			for (int px = 0; px < side; px++) {
				int wx = minBlockX + ((px - halo) << cellShift) + halfCell;
				prelimY[row + px] = (short) heightSampler.samplePrelimHeight(wx, wz);
			}
		}

		// Etap 2: Klasyfikacja CryoRegime oraz wyznaczenie lokalnego dopływu opadów wody i akumulacji lodu
		for (int pz = 0; pz < side; pz++) {
			int wz = minBlockZ + ((pz - halo) << cellShift) + halfCell;
			int row = pz * side;
			for (int px = 0; px < side; px++) {
				int idx = row + px;
				int h = prelimY[idx];
				int relief = 0;
				if (px > 0) relief = Math.max(relief, Math.abs(h - prelimY[idx - 1]));
				if (px + 1 < side) relief = Math.max(relief, Math.abs(h - prelimY[idx + 1]));
				if (pz > 0) relief = Math.max(relief, Math.abs(h - prelimY[idx - side]));
				if (pz + 1 < side) relief = Math.max(relief, Math.abs(h - prelimY[idx + side]));

				int wx = minBlockX + ((px - halo) << cellShift) + halfCell;
				Holder<Biome> biome = biomeResolver.getNoiseBiome(wx >> 2, Math.max(seaLevel, h) >> 2, wz >> 2);
				CryoRegime r = CryoRegime.classify(biome, h, relief, seaLevel);
				regime[idx] = r.id;

				switch (r) {
					case OCEAN_SINK -> {
						localWaterYield[idx] = 0.0f;
						localIceYield[idx] = 0.0f;
					}
					case LIQUID -> {
						boolean dry = biome != null && !biome.value().hasPrecipitation();
						localWaterYield[idx] = dry ? 0.25f : 1.0f;
						localIceYield[idx] = 0.0f;
					}
					case ALPINE_MIXED -> {
						localWaterYield[idx] = 1.15f;
						localIceYield[idx] = h >= seaLevel + 56 ? 0.90f : 0.30f;
					}
					case GLACIAL_WALL -> {
						localWaterYield[idx] = 0.20f;
						localIceYield[idx] = 1.85f + Math.max(0.0f, (h - seaLevel) * 0.008f);
					}
					case ICE_SHOVE_PLAINS -> {
						localWaterYield[idx] = 0.70f;
						localIceYield[idx] = 1.15f;
					}
				}
			}
		}

		// Etap 3: Priority-Flood Barnesa — zasiewamy krawędzie zewnętrzne halo, prawdziwe oceany OCEAN_SINK
		// oraz kontynentalne portale wyjściowe z PetaRegion. Płaskie niziny przybrzeżne Y=63/64 NIE są ucinane jako sink!
		int[] flowTo = new int[area];
		Arrays.fill(flowTo, -1);
		boolean[] visited = new boolean[area];
		int[] popOrder = new int[area];
		int popCount = 0;

		MinLongHeap heap = new MinLongHeap(area + 1);
		for (int pz = 0; pz < side; pz++) {
			int row = pz * side;
			boolean edgeZ = (pz == 0 || pz == side - 1);
			for (int px = 0; px < side; px++) {
				int idx = row + px;
				boolean edge = edgeZ || px == 0 || px == side - 1;
				boolean trueOcean = regime[idx] == CryoRegime.OCEAN_SINK.id || prelimY[idx] <= oceanFloorThreshold;
				if (edge || trueOcean) {
					visited[idx] = true;
					// Prawdziwe oceany dostają priorytet (seaLevel - 2), a zwykłe krawędzie lądowe (seaLevel)
					short seedH = trueOcean
							? (short) (seaLevel - 2)
							: (short) Math.max(seaLevel, prelimY[idx]);
					filledY[idx] = seedH;
					heap.push(packHeap(seedH, idx));
				}
			}
		}

		// Zakotwiczenie kontynentalnych portali WYJŚCIOWYCH z PetaRegion na krawędzi halo, aby rzeki płynęły przez szew Mega↔Mega
		for (int i = 0, n = petaPortals.size(); i < n; i++) {
			BoundaryPortal p = petaPortals.get(i);
			if (!p.outgoing() || p.kind() != BoundaryPortal.PortalKind.RIVER) {
				continue;
			}
			int targetWx = p.blockX() + Math.round(p.flowDirX() * (halo * profile.megaCellSize));
			int targetWz = p.blockZ() + Math.round(p.flowDirZ() * (halo * profile.megaCellSize));
			int cx = Math.max(0, Math.min(side - 1, ((targetWx - minBlockX) >> cellShift) + halo));
			int cz = Math.max(0, Math.min(side - 1, ((targetWz - minBlockZ) >> cellShift) + halo));
			int outIdx = cz * side + cx;
			short portalSeed = (short) (seaLevel - 2);
			if (!visited[outIdx] || portalSeed < filledY[outIdx]) {
				visited[outIdx] = true;
				filledY[outIdx] = portalSeed;
				flowTo[outIdx] = -1;
				heap.push(packHeap(portalSeed, outIdx));
			}
		}

		while (heap.size > 0) {
			long entry = heap.pop();
			int uFilled = unpackHeight(entry);
			int u = unpackIdx(entry);
			if (uFilled > filledY[u]) {
				continue;
			}
			popOrder[popCount++] = u;

			int ux = u % side;
			int uz = u / side;
			for (int d = 0; d < 8; d++) {
				int vx = ux + DX8[d];
				int vz = uz + DZ8[d];
				if (vx < 0 || vx >= side || vz < 0 || vz >= side) {
					continue;
				}
				int v = vz * side + vx;
				if (visited[v]) {
					continue;
				}
				visited[v] = true;
				int vElev = Math.max(seaLevel - 1, prelimY[v]);
				int vFilled = Math.max(vElev, uFilled);
				filledY[v] = (short) vFilled;
				flowTo[v] = u;
				heap.push(packHeap(vFilled, v));
			}
		}

		// Etap 4: Odwrotna akumulacja topologiczna strumieni waterFlux i iceFlux (z kontynentalnym zastrzykiem z PetaRegion)
		float[] waterFlux = new float[area];
		float[] iceFlux = new float[area];
		float maxWaterFlux = 0.0f;
		float maxIceFlux = 0.0f;

		// Wstrzyknięcie nadwyżki kontynentalnego strumienia dla portali WCHODZĄCYCH z PetaRegion,
		// aby rzeki przekraczające granicę Mega↔Mega zachowały pełną szerokość dorzecza aż do oceanu
		float[] petaInWater = new float[area];
		float[] petaInIce = new float[area];
		for (int i = 0, n = petaPortals.size(); i < n; i++) {
			BoundaryPortal p = petaPortals.get(i);
			if (p.outgoing()) {
				continue;
			}
			int inWx = p.blockX() + Math.round(p.flowDirX() * halfCell);
			int inWz = p.blockZ() + Math.round(p.flowDirZ() * halfCell);
			int cx = Math.max(0, Math.min(side - 1, ((inWx - minBlockX) >> cellShift) + halo));
			int cz = Math.max(0, Math.min(side - 1, ((inWz - minBlockZ) >> cellShift) + halo));
			int inIdx = cz * side + cx;
			if (p.kind() == BoundaryPortal.PortalKind.RIVER) {
				petaInWater[inIdx] = Math.max(petaInWater[inIdx], p.waterFlux());
			} else {
				petaInIce[inIdx] = Math.max(petaInIce[inIdx], p.iceFlux());
			}
		}

		for (int i = popCount - 1; i >= 0; i--) {
			int v = popOrder[i];
			float wf = waterFlux[v] + localWaterYield[v];
			float icf = iceFlux[v] + localIceYield[v];
			// Podnieś lokalny strumień do pełnego poziomu kontynentalnego z Peta (bez podwójnego zliczania halo)
			if (petaInWater[v] > wf) {
				wf = petaInWater[v];
			}
			if (petaInIce[v] > icf) {
				icf = petaInIce[v];
			}
			waterFlux[v] = wf;
			iceFlux[v] = icf;

			if (wf > maxWaterFlux) maxWaterFlux = wf;
			if (icf > maxIceFlux) maxIceFlux = icf;

			int u = flowTo[v];
			if (u < 0) {
				continue;
			}
			waterFlux[u] += wf;
			CryoRegime targetRegime = CryoRegime.byId(regime[u]);
			if (targetRegime == CryoRegime.GLACIAL_WALL || targetRegime == CryoRegime.ICE_SHOVE_PLAINS) {
				iceFlux[u] += icf * 0.96f;
			} else if (targetRegime == CryoRegime.ALPINE_MIXED) {
				// Częściowe topnienie lodowca w chłodnej strefie alpejskiej zasila rzeki roztopowe
				iceFlux[u] += icf * 0.65f;
				waterFlux[u] += icf * 0.35f;
			} else {
				// Strefa ablacji / czoło cielenia: pozostały lód lodowcowy przechodzi w odpływ wód roztopowych
				waterFlux[u] += icf;
			}
		}

		// Etap 5: Wygładzone regionalne pole wektorów naporu lodu (steruje lodowcami dolinnymi i równinnymi torosami)
		float[] pushDirX = new float[area];
		float[] pushDirZ = new float[area];
		long seedHash = mix64(ctx.worldSeed() ^ ((long) megaX * 0x9E3779B97F4A7C15L) ^ ((long) megaZ * 0xBF58476D1CE4E5B9L));
		double windAngle = ((seedHash >>> 40) & 0xFFFFFFL) * (Math.PI * 2.0 / (1 << 24));
		float fallbackWindX = (float) Math.cos(windAngle);
		float fallbackWindZ = (float) Math.sin(windAngle);

		for (int idx = 0; idx < area; idx++) {
			int u = flowTo[idx];
			if (u >= 0) {
				int dx = (u % side) - (idx % side);
				int dz = (u / side) - (idx / side);
				float len = (float) Math.hypot(dx, dz);
				if (len > 1.0e-4f) {
					float weight = 1.0f + Math.min(8.0f, iceFlux[idx] * 0.25f);
					pushDirX[idx] = (dx / len) * weight;
					pushDirZ[idx] = (dz / len) * weight;
					continue;
				}
			}
			pushDirX[idx] = fallbackWindX * 0.5f;
			pushDirZ[idx] = fallbackWindZ * 0.5f;
		}
		smoothAndNormalizeVectorField(pushDirX, pushDirZ, side, fallbackWindX, fallbackWindZ);

		// Etap 6: Ekstrakcja deterministycznych portali granicznych na wszystkich krawędziach podrzędnych Macro
		int macroAxis = profile.macrosPerMegaAxis;
		int macroCount = macroAxis * macroAxis;
		@SuppressWarnings("unchecked")
		List<BoundaryPortal>[] portalBuckets = new List[macroCount];
		for (int i = 0; i < macroCount; i++) {
			portalBuckets[i] = new ArrayList<>(4);
		}

		int baseMacroX = megaX << profile.macrosPerMegaShift;
		int baseMacroZ = megaZ << profile.macrosPerMegaShift;
		int[] portalCounts = extractBoundaryPortals(
				profile, minBlockX, minBlockZ, baseMacroX, baseMacroZ,
				side, halo, flowTo, regime, waterFlux, iceFlux,
				heightSampler, portalBuckets
		);

		@SuppressWarnings("unchecked")
		List<BoundaryPortal>[] immutablePortals = new List[macroCount];
		for (int i = 0; i < macroCount; i++) {
			immutablePortals[i] = portalBuckets[i].isEmpty()
					? List.of()
					: Collections.unmodifiableList(portalBuckets[i]);
		}

		long elapsed = System.nanoTime() - startNanos;
		MegaRegion result = new MegaRegion(
				megaX, megaZ, profile, parentPeta, petaPortals, seaLevel,
				prelimY, filledY, regime, flowTo, waterFlux, iceFlux, pushDirX, pushDirZ,
				immutablePortals, portalCounts[0], portalCounts[1], maxWaterFlux, maxIceFlux, elapsed
		);

		if (LOGGED_SUMMARIES.get() < 4 && LOGGED_SUMMARIES.getAndIncrement() < 4) {
			Outflow.LOGGER.info(
					"[Outflow] MegaRegion ({}, {}) [{}] computed in {} ms — petaPortals={}, riverPortals={}, glacierPortals={}, maxWaterFlux={}, maxIceFlux={}",
					megaX, megaZ, profile.name(),
					String.format("%.2f", elapsed / 1_000_000.0),
					petaPortals.size(), portalCounts[0], portalCounts[1],
					String.format("%.1f", maxWaterFlux),
					String.format("%.1f", maxIceFlux)
			);
		}
		return result;
	}

	/**
	 * Wyodrębnia deterministyczne pary portali granicznych (wychodzący i wchodzący) na granicach regionów Macro,
	 * deduplikuje bliskie równoległe przecięcia (z priorytetem dla silniejszego strumienia) i raz próbkuje
	 * dokładną wysokość 3D na wspólnej krawędzi. Zwraca parę liczników {@code [riverPortals, glacierPortals]}.
	 */
	private static int[] extractBoundaryPortals(
			RegionProfile profile,
			int minBlockX,
			int minBlockZ,
			int baseMacroX,
			int baseMacroZ,
			int side,
			int halo,
			int[] flowTo,
			byte[] regime,
			float[] waterFlux,
			float[] iceFlux,
			FastHeightSampler heightSampler,
			List<BoundaryPortal>[] portalBuckets
	) {
		int macroAxis = profile.macrosPerMegaAxis;
		int cellShift = profile.megaCellShift;
		int halfCell = profile.megaCellSize >> 1;
		int mergeDist = profile.megaCellSize + (profile.megaCellSize >> 1);

		List<RawCrossing> candidates = new ArrayList<>(64);
		int minP = Math.max(0, halo - 1);
		int maxP = Math.min(side - 1, halo + profile.megaCoreCells);

		for (int pz = minP; pz <= maxP; pz++) {
			int wzV = minBlockZ + ((pz - halo) << cellShift) + halfCell;
			int row = pz * side;
			for (int px = minP; px <= maxP; px++) {
				int v = row + px;
				int u = flowTo[v];
				if (u < 0) {
					continue;
				}
				float wf = waterFlux[v];
				float icf = iceFlux[v];
				boolean river = wf >= profile.minRiverPortalFlux && regime[v] != CryoRegime.OCEAN_SINK.id;
				boolean glacier = icf >= profile.minGlacierPortalFlux && CryoRegime.byId(regime[v]).isGlacial();
				if (!river && !glacier) {
					continue;
				}

				int wxV = minBlockX + ((px - halo) << cellShift) + halfCell;
				int ux = u % side;
				int uz = u / side;
				int wxU = minBlockX + ((ux - halo) << cellShift) + halfCell;
				int wzU = minBlockZ + ((uz - halo) << cellShift) + halfCell;

				int mxV = profile.blockToMacro(wxV);
				int mzV = profile.blockToMacro(wzV);
				int mxU = profile.blockToMacro(wxU);
				int mzU = profile.blockToMacro(wzU);
				if (mxV == mxU && mzV == mzU) {
					continue;
				}

				boolean vInMega = mxV >= baseMacroX && mxV < baseMacroX + macroAxis
						&& mzV >= baseMacroZ && mzV < baseMacroZ + macroAxis;
				boolean uInMega = mxU >= baseMacroX && mxU < baseMacroX + macroAxis
						&& mzU >= baseMacroZ && mzU < baseMacroZ + macroAxis;
				if (!vInMega && !uInMega) {
					continue;
				}

				int dmx = mxU - mxV;
				int dmz = mzU - mzV;
				float dx = wxU - wxV;
				float dz = wzU - wzV;
				float len = (float) Math.hypot(dx, dz);
				float dirX = len > 1.0e-4f ? dx / len : dmx;
				float dirZ = len > 1.0e-4f ? dz / len : dmz;

				BoundaryPortal.EdgeSide outSide;
				int crossX;
				int crossZ;
				int dstMx = mxU;
				int dstMz = mzU;
				if (dmx != 0 && (dmz == 0 || Math.abs(dx) >= Math.abs(dz))) {
					outSide = dmx > 0 ? BoundaryPortal.EdgeSide.EAST : BoundaryPortal.EdgeSide.WEST;
					int borderMacroX = dmx > 0 ? mxV + 1 : mxV;
					crossX = profile.macroMinBlock(borderMacroX);
					int edgeMinZ = profile.macroMinBlock(mzV);
					crossZ = Math.max(edgeMinZ, Math.min(edgeMinZ + profile.macroSize - 1, (wzV + wzU) >> 1));
					dstMx = mxV + (dmx > 0 ? 1 : -1);
					dstMz = mzV;
				} else {
					outSide = dmz > 0 ? BoundaryPortal.EdgeSide.SOUTH : BoundaryPortal.EdgeSide.NORTH;
					int borderMacroZ = dmz > 0 ? mzV + 1 : mzV;
					int edgeMinX = profile.macroMinBlock(mxV);
					crossX = Math.max(edgeMinX, Math.min(edgeMinX + profile.macroSize - 1, (wxV + wxU) >> 1));
					crossZ = profile.macroMinBlock(borderMacroZ);
					dstMx = mxV;
					dstMz = mzV + (dmz > 0 ? 1 : -1);
				}

				int corridorId = (int) mix64(((long) crossX << 32) ^ (crossZ & 0xFFFFFFFFL));
				if (river) {
					candidates.add(new RawCrossing(
							BoundaryPortal.PortalKind.RIVER, outSide,
							mxV, mzV, dstMx, dstMz, crossX, crossZ, wf, icf, dirX, dirZ, corridorId
					));
				}
				if (glacier) {
					candidates.add(new RawCrossing(
							BoundaryPortal.PortalKind.GLACIER_FLOW, outSide,
							mxV, mzV, dstMx, dstMz, crossX, crossZ, wf, icf, dirX, dirZ, corridorId ^ 0x474C4143
					));
				}
			}
		}

		candidates.sort((a, b) -> Float.compare(b.primaryFlux(), a.primaryFlux()));

		List<RawCrossing> accepted = new ArrayList<>(candidates.size());
		for (int i = 0, n = candidates.size(); i < n; i++) {
			RawCrossing c = candidates.get(i);
			boolean duplicate = false;
			for (int j = 0, m = accepted.size(); j < m; j++) {
				RawCrossing ex = accepted.get(j);
				if (ex.kind != c.kind) continue;
				if (!sameSharedEdge(ex, c)) continue;
				int dist = Math.abs(ex.crossX - c.crossX) + Math.abs(ex.crossZ - c.crossZ);
				if (dist <= mergeDist) {
					duplicate = true;
					break;
				}
			}
			if (!duplicate) {
				accepted.add(c);
			}
		}

		int riverPortalCount = 0;
		int glacierPortalCount = 0;
		for (int i = 0, n = accepted.size(); i < n; i++) {
			RawCrossing c = accepted.get(i);
			int exactY = heightSampler.sampleHeight(
					heightSampler.quantizeCoord(c.crossX),
					heightSampler.quantizeCoord(c.crossZ)
			);
			BoundaryPortal outgoing = new BoundaryPortal(
					c.kind, c.outSide, true,
					c.crossX, c.crossZ, exactY,
					c.waterFlux, c.iceFlux, c.dirX, c.dirZ, c.corridorId
			);
			BoundaryPortal incoming = new BoundaryPortal(
					c.kind, c.outSide.opposite(), false,
					c.crossX, c.crossZ, exactY,
					c.waterFlux, c.iceFlux, c.dirX, c.dirZ, c.corridorId
			);

			if (c.srcMx >= baseMacroX && c.srcMx < baseMacroX + macroAxis
					&& c.srcMz >= baseMacroZ && c.srcMz < baseMacroZ + macroAxis) {
				portalBuckets[profile.macroLocalIndexInMega(c.srcMx, c.srcMz)].add(outgoing);
			}
			if (c.dstMx >= baseMacroX && c.dstMx < baseMacroX + macroAxis
					&& c.dstMz >= baseMacroZ && c.dstMz < baseMacroZ + macroAxis) {
				portalBuckets[profile.macroLocalIndexInMega(c.dstMx, c.dstMz)].add(incoming);
			}

			if (c.kind == BoundaryPortal.PortalKind.RIVER) {
				riverPortalCount++;
			} else {
				glacierPortalCount++;
			}
		}

		return new int[]{riverPortalCount, glacierPortalCount};
	}

	/** Sprawdza, czy dwa kandydackie przekroczenia leżą na tej samej wspólnej krawędzi między parą regionów Macro. */
	private static boolean sameSharedEdge(RawCrossing a, RawCrossing b) {
		return (a.srcMx == b.srcMx && a.srcMz == b.srcMz && a.dstMx == b.dstMx && a.dstMz == b.dstMz)
				|| (a.srcMx == b.dstMx && a.srcMz == b.dstMz && a.dstMx == b.srcMx && a.dstMz == b.srcMz);
	}

	/** Wewnętrzny rekord roboczy opisujący kandydackie przekroczenie granicy przed deduplikacją i próbkowaniem 3D. */
	private record RawCrossing(
			BoundaryPortal.PortalKind kind,
			BoundaryPortal.EdgeSide outSide,
			int srcMx,
			int srcMz,
			int dstMx,
			int dstMz,
			int crossX,
			int crossZ,
			float waterFlux,
			float iceFlux,
			float dirX,
			float dirZ,
			int corridorId
	) {
		/** Zwraca główny strumień (wodny lub lodowy) używany do sortowania kandydatów przy deduplikacji. */
		float primaryFlux() {
			return kind == BoundaryPortal.PortalKind.RIVER ? waterFlux : iceFlux;
		}
	}

	/**
	 * Dwukrotnie wygładza pole wektorowe filtrem 5-punktowym i normalizuje wektory do długości jednostkowej,
	 * podstawiając kierunek zapasowego wiatru dla wektorów o zanikającej długości.
	 */
	private static void smoothAndNormalizeVectorField(
			float[] vx, float[] vz, int side, float fallbackX, float fallbackZ
	) {
		int area = side * side;
		float[] tmpX = new float[area];
		float[] tmpZ = new float[area];
		for (int pass = 0; pass < 2; pass++) {
			for (int z = 0; z < side; z++) {
				int row = z * side;
				for (int x = 0; x < side; x++) {
					int idx = row + x;
					float sx = vx[idx] * 2.0f;
					float sz = vz[idx] * 2.0f;
					if (x > 0) { sx += vx[idx - 1]; sz += vz[idx - 1]; }
					if (x + 1 < side) { sx += vx[idx + 1]; sz += vz[idx + 1]; }
					if (z > 0) { sx += vx[idx - side]; sz += vz[idx - side]; }
					if (z + 1 < side) { sx += vx[idx + side]; sz += vz[idx + side]; }
					tmpX[idx] = sx;
					tmpZ[idx] = sz;
				}
			}
			System.arraycopy(tmpX, 0, vx, 0, area);
			System.arraycopy(tmpZ, 0, vz, 0, area);
		}
		for (int i = 0; i < area; i++) {
			float len = (float) Math.hypot(vx[i], vz[i]);
			if (len > 1.0e-4f) {
				vx[i] /= len;
				vz[i] /= len;
			} else {
				vx[i] = fallbackX;
				vz[i] = fallbackZ;
			}
		}
	}

	/** Pakuje wysokość (starsze bity) oraz indeks komórki (20 młodszych bitów) w jeden klucz typu {@code long} dla kopca. */
	private static long packHeap(int height, int idx) {
		return ((long) (height + HEAP_HEIGHT_BIAS) << 20) | (idx & 0xFFFFFL);
	}

	/** Odczytuje wysokość zakodowaną w kluczu kopca. */
	private static int unpackHeight(long entry) {
		return (int) (entry >>> 20) - HEAP_HEIGHT_BIAS;
	}

	/** Odczytuje płaski indeks komórki zakodowany w 20 młodszych bitach klucza kopca. */
	private static int unpackIdx(long entry) {
		return (int) (entry & 0xFFFFFL);
	}

	/** Deterministyczna funkcja mieszająca SplitMix64 (64-bitowy hash). */
	private static long mix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}

	/**
	 * Prymitywny kopiec binarny typu min-heap przechowujący spakowane wpisy {@code long} bez narzutu boksowania,
	 * wykorzystywany przez algorytm Priority-Flood Barnesa.
	 */
	private static final class MinLongHeap {
		/** Tablica przechowująca elementy kopca. */
		private long[] data;
		/** Aktualna liczba elementów w kopcu. */
		int size;

		/** Tworzy kopiec o zadanej początkowej pojemności. */
		MinLongHeap(int capacity) {
			this.data = new long[capacity];
		}

		/** Wstawia nowy wpis i przywraca własność kopca minimalnego w górę drzewa. */
		void push(long val) {
			int i = size++;
			if (i == data.length) {
				data = Arrays.copyOf(data, data.length << 1);
			}
			while (i > 0) {
				int p = (i - 1) >>> 1;
				long pVal = data[p];
				if (pVal <= val) {
					break;
				}
				data[i] = pVal;
				i = p;
			}
			data[i] = val;
		}

		/** Zdejmuje i zwraca minimalny wpis z korzenia kopca, przywracając jego porządek w dół drzewa. */
		long pop() {
			long min = data[0];
			int n = --size;
			if (n > 0) {
				long last = data[n];
				int i = 0;
				int half = n >>> 1;
				while (i < half) {
					int c = (i << 1) + 1;
					int r = c + 1;
					if (r < n && data[r] < data[c]) {
						c = r;
					}
					if (last <= data[c]) {
						break;
					}
					data[i] = data[c];
					i = c;
				}
				data[i] = last;
			}
			return min;
		}
	}
}
