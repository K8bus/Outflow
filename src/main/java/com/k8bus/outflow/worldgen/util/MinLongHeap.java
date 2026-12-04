package com.k8bus.outflow.worldgen.util;

import java.util.Arrays;

/**
 * Prymitywny kopiec binarny typu min-heap przechowujący spakowane wpisy {@code long} bez narzutu boksowania,
 * wykorzystywany m.in. przez algorytm Priority-Flood Barnesa.
 */
public final class MinLongHeap {
	private long[] data;
	private int size;

	public MinLongHeap(int capacity) {
		this.data = new long[Math.max(16, capacity)];
	}

	public int size() {
		return size;
	}

	public boolean isEmpty() {
		return size == 0;
	}

	public void push(long val) {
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

	public long pop() {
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
