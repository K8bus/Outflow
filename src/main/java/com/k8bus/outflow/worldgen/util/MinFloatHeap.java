package com.k8bus.outflow.worldgen.util;

import java.util.Arrays;

/**
 * Lekki kopiec binarny typu min-heap ({@code float -> int}) bez alokacji boksowania,
 * wykorzystywany jako kolejka priorytetowa w algorytmach wyszukiwania ścieżek A*.
 */
public final class MinFloatHeap {
	private float[] keys;
	private int[] values;
	private int size;

	public MinFloatHeap(int initialCapacity) {
		int cap = Math.max(16, initialCapacity);
		this.keys = new float[cap];
		this.values = new int[cap];
	}

	public int size() {
		return size;
	}

	public boolean isEmpty() {
		return size == 0;
	}

	public void push(float key, int value) {
		int i = size++;
		if (i == keys.length) {
			int newCap = keys.length << 1;
			keys = Arrays.copyOf(keys, newCap);
			values = Arrays.copyOf(values, newCap);
		}
		while (i > 0) {
			int p = (i - 1) >>> 1;
			if (keys[p] <= key) {
				break;
			}
			keys[i] = keys[p];
			values[i] = values[p];
			i = p;
		}
		keys[i] = key;
		values[i] = value;
	}

	public int popValue() {
		int result = values[0];
		int n = --size;
		if (n > 0) {
			float key = keys[n];
			int val = values[n];
			int i = 0;
			int half = n >>> 1;
			while (i < half) {
				int c = (i << 1) + 1;
				int r = c + 1;
				if (r < n && keys[r] < keys[c]) {
					c = r;
				}
				if (key <= keys[c]) {
					break;
				}
				keys[i] = keys[c];
				values[i] = values[c];
				i = c;
			}
			keys[i] = key;
			values[i] = val;
		}
		return result;
	}
}
