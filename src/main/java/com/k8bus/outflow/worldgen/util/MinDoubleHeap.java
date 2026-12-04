package com.k8bus.outflow.worldgen.util;

import java.util.Arrays;

/**
 * Lekki kopiec binarny typu min-heap o podwójnej precyzji klucza ({@code double -> int}) bez alokacji boksowania,
 * wykorzystywany m.in. przez Priority-Flood oraz algorytmy wyszukiwania ścieżek A*.
 */
public final class MinDoubleHeap {
	private double[] keys;
	private int[] vals;
	private int size;

	public MinDoubleHeap(int capacity) {
		int cap = Math.max(16, capacity);
		this.keys = new double[cap];
		this.vals = new int[cap];
	}

	public int size() {
		return size;
	}

	public boolean isEmpty() {
		return size == 0;
	}

	public void push(double key, int val) {
		int i = size++;
		if (i == keys.length) {
			int newCap = keys.length << 1;
			keys = Arrays.copyOf(keys, newCap);
			vals = Arrays.copyOf(vals, newCap);
		}
		while (i > 0) {
			int p = (i - 1) >>> 1;
			if (keys[p] <= key) {
				break;
			}
			keys[i] = keys[p];
			vals[i] = vals[p];
			i = p;
		}
		keys[i] = key;
		vals[i] = val;
	}

	public double peekKey() {
		return keys[0];
	}

	public int popValue() {
		int res = vals[0];
		int n = --size;
		if (n > 0) {
			double k = keys[n];
			int v = vals[n];
			int i = 0;
			int half = n >>> 1;
			while (i < half) {
				int c = (i << 1) + 1;
				int r = c + 1;
				if (r < n && keys[r] < keys[c]) {
					c = r;
				}
				if (k <= keys[c]) {
					break;
				}
				keys[i] = keys[c];
				vals[i] = vals[c];
				i = c;
			}
			keys[i] = k;
			vals[i] = v;
		}
		return res;
	}
}
