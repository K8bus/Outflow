package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.glacier.sia.SiaTerrainTileCache;
import java.util.Arrays;

/**
 * Lekka prymitywna mapa otwartego adresowania ({@code long -> int}) bez alokacji obiektów,
 * buforująca próbkowane wysokości terenu dla komórek {@code (cx, cz)} w trakcie skanowania siatki
 * z bezkosztowym odczytem kafelków 8x8 z {@link SiaTerrainTileCache}.
 */
public final class LakeHeightCache {
	/** Wartość strażnicza oznaczająca pusty slot w tablicy kluczy. */
	private static final long EMPTY = Long.MIN_VALUE;
	/** Przesunięcie bitowe zamieniające indeks komórki na współrzędną bloku świata. */
	private final int cellShift;
	/** Ziarno świata do bezkosztowego odpytywania współdzielonej pamięci kafelków 8x8. */
	private final long worldSeed;
	/** Poziom morza używany w kluczu pamięci kafelków terenu. */
	private final int seaLevel;
	/** Lokalny jednopozycyjny bufor ostatnio trafionego kafelka {@link SiaTerrainTileCache}. */
	private int lastTileX = Integer.MIN_VALUE;
	private int lastTileZ = Integer.MIN_VALUE;
	private short[] lastTileHeights;
	/** Tablica spakowanych kluczy współrzędnych {@code (cx, cz)}. */
	private long[] keys;
	/** Tablica zapamiętanych wysokości terenu odpowiadających kluczom. */
	private int[] values;
	/** Maska bitowa do indeksowania tablicy o rozmiarze będącym potęgą dwójki. */
	private int mask;
	/** Liczba aktualnie zapisanych wpisów. */
	private int size;
	/** Próg zapełnienia (75%), po przekroczeniu którego tablica zostaje podwojona. */
	private int threshold;

	/** Tworzy mapę buforującą wysokości o przewidywanej pojemności i rozdzielczości komórek. */
	public LakeHeightCache(int expectedCapacity, int cellShift) {
		this(expectedCapacity, cellShift, 0L, Integer.MIN_VALUE);
	}

	/** Tworzy mapę buforującą wysokości połączoną ze współdzielonym cache'em kafelków 8-blokowych. */
	public LakeHeightCache(int expectedCapacity, int cellShift, long worldSeed, int seaLevel) {
		this.cellShift = cellShift;
		this.worldSeed = worldSeed;
		this.seaLevel = seaLevel;
		int cap = Integer.highestOneBit(Math.max(16, expectedCapacity * 2) - 1) << 1;
		this.keys = new long[cap];
		this.values = new int[cap];
		Arrays.fill(this.keys, EMPTY);
		this.mask = cap - 1;
		this.threshold = (cap * 3) / 4;
	}

	/**
	 * Zwraca wysokość terenu dla komórki {@code (cx, cz)} z lokalnego cache'u,
	 * a w przypadku braku wpisu próbkuje ją przez {@code sampler} i zapisuje w mapie.
	 */
	public int getCellHeight(int cx, int cz, FastHeightSampler sampler) {
		long key = ((long) cx & 0xFFFFFFFFL) | (((long) cz & 0xFFFFFFFFL) << 32);
		int idx = mix(key) & mask;
		while (true) {
			long k = keys[idx];
			if (k == key) {
				return values[idx];
			}
			if (k == EMPTY) {
				int wx = cx << cellShift;
				int wz = cz << cellShift;
				int h;
				if (seaLevel != Integer.MIN_VALUE && ((wx | wz) & 7) == 0) {
					int tx = wx >> (SiaTerrainTileCache.TILE_CELLS_SHIFT + SiaTerrainTileCache.CELL_SHIFT);
					int tz = wz >> (SiaTerrainTileCache.TILE_CELLS_SHIFT + SiaTerrainTileCache.CELL_SHIFT);
					short[] heights;
					if (tx == lastTileX && tz == lastTileZ) {
						heights = lastTileHeights;
					} else {
						heights = SiaTerrainTileCache.tryGetCachedTileHeights(worldSeed, seaLevel, tx, tz);
						lastTileX = tx;
						lastTileZ = tz;
						lastTileHeights = heights;
					}
					if (heights != null) {
						int lx = (wx >> SiaTerrainTileCache.CELL_SHIFT) & SiaTerrainTileCache.TILE_CELL_MASK;
						int lz = (wz >> SiaTerrainTileCache.CELL_SHIFT) & SiaTerrainTileCache.TILE_CELL_MASK;
						h = heights[(lz << SiaTerrainTileCache.TILE_CELLS_SHIFT) | lx];
					} else {
						h = sampler.sampleHeight(wx, wz);
					}
				} else {
					h = sampler.sampleHeight(wx, wz);
				}
				put(idx, key, h);
				return h;
			}
			idx = (idx + 1) & mask;
		}
	}

	/** Zapisuje w mapie wstępnie wyliczoną (np. równolegle) wysokość komórki {@code (cx, cz)}. */
	public void putKnownHeight(int cx, int cz, int h) {
		long key = ((long) cx & 0xFFFFFFFFL) | (((long) cz & 0xFFFFFFFFL) << 32);
		int idx = mix(key) & mask;
		while (true) {
			long k = keys[idx];
			if (k == key) {
				return;
			}
			if (k == EMPTY) {
				put(idx, key, h);
				return;
			}
			idx = (idx + 1) & mask;
		}
	}

	/** Wstawia wpis pod znalezionym pustym indeksem i powiększa tablicę po osiągnięciu progu. */
	private void put(int idx, long key, int val) {
		keys[idx] = key;
		values[idx] = val;
		if (++size >= threshold) {
			rehash();
		}
	}

	/** Podwaja pojemność tablicy mieszającej i ponownie rozmieszcza wszystkie istniejące wpisy. */
	private void rehash() {
		long[] oldKeys = keys;
		int[] oldValues = values;
		int newCap = oldKeys.length << 1;
		long[] newKeys = new long[newCap];
		int[] newValues = new int[newCap];
		Arrays.fill(newKeys, EMPTY);
		int newMask = newCap - 1;
		for (int i = 0; i < oldKeys.length; i++) {
			long k = oldKeys[i];
			if (k != EMPTY) {
				int idx = mix(k) & newMask;
				while (newKeys[idx] != EMPTY) {
					idx = (idx + 1) & newMask;
				}
				newKeys[idx] = k;
				newValues[idx] = oldValues[i];
			}
		}
		this.keys = newKeys;
		this.values = newValues;
		this.mask = newMask;
		this.threshold = (newCap * 3) / 4;
	}

	/** Szybka funkcja mieszająca MurmurHash3 (64 -> 32 bit) rozpraszająca klucze współrzędnych. */
	private static int mix(long z) {
		z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
		z = (z ^ (z >>> 33)) * 0xc4ceb9fe1a85ec53L;
		return (int) (z ^ (z >>> 33));
	}
}
