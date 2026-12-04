package com.k8bus.outflow.worldgen.util;

import java.util.Arrays;

/**
 * Lekka prymitywna tablica haszująca {@code long -> int} (adresowanie otwarte, zero boksowania).
 */
public final class LongIntMap {
	private static final long EMPTY = Long.MIN_VALUE;

	private long[] keys;
	private int[] vals;
	private int mask;
	private int size;
	private int resizeAt;

	public LongIntMap(int minCapacity) {
		int cap = 16;
		while (cap < minCapacity) {
			cap <<= 1;
		}
		this.keys = new long[cap];
		this.vals = new int[cap];
		Arrays.fill(this.keys, EMPTY);
		this.mask = cap - 1;
		this.resizeAt = (int) (cap * 0.65f);
	}

	public int get(long key) {
		int slot = mix(key) & mask;
		while (true) {
			long k = keys[slot];
			if (k == key) {
				return vals[slot];
			}
			if (k == EMPTY) {
				return -1;
			}
			slot = (slot + 1) & mask;
		}
	}

	public void put(long key, int val) {
		if (size >= resizeAt) {
			rehash(keys.length << 1);
		}
		int slot = mix(key) & mask;
		while (true) {
			long k = keys[slot];
			if (k == EMPTY) {
				keys[slot] = key;
				vals[slot] = val;
				size++;
				return;
			}
			if (k == key) {
				vals[slot] = val;
				return;
			}
			slot = (slot + 1) & mask;
		}
	}

	private void rehash(int newCap) {
		long[] oldKeys = keys;
		int[] oldVals = vals;
		keys = new long[newCap];
		vals = new int[newCap];
		Arrays.fill(keys, EMPTY);
		mask = newCap - 1;
		resizeAt = (int) (newCap * 0.65f);
		for (int i = 0; i < oldKeys.length; i++) {
			long k = oldKeys[i];
			if (k != EMPTY) {
				int slot = mix(k) & mask;
				while (keys[slot] != EMPTY) {
					slot = (slot + 1) & mask;
				}
				keys[slot] = k;
				vals[slot] = oldVals[i];
			}
		}
	}

	private static int mix(long z) {
		z ^= (z >>> 33);
		z *= 0xff51afd7ed558ccdL;
		z ^= (z >>> 33);
		return (int) z;
	}
}
