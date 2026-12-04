package com.k8bus.outflow.worldgen.lake;

import java.util.Arrays;

/**
 * Wielokrotnego użytku, bezalokacyjne bufory robocze dla algorytmu zlewniowego Watershed Priority-Flood.
 */
final class LakeFloodWorkspace {
	/** Stałe przesunięcie wysokości dodawane przy pakowaniu kluczy do kopca binarnego, aby wartości były nieujemne. */
	static final int HEAP_HEIGHT_BIAS = 1024;

	/** Binarny kopiec minimalny przechowujący spakowane pary {@code (wysokość + bias, localIdx)}. */
	final long[] heap;
	/** Tablica znaczników odwiedzin eliminująca konieczność zerowania całej tablicy między przebiegami. */
	final int[] visitedStamp;
	/** Lokalne wysokości komórek zapamiętane w bieżącym oknie zalewania. */
	final short[] localHeights;
	/** Kolejność zdejmowanych z kopca indeksów lokalnych komórek. */
	final int[] poppedIdx;
	/** Monotonicznie niemalejący poziom wody ({@code maxH}) w momencie zdjęcia danej komórki z kopca. */
	final short[] poppedLevel;
	/** Aktualny numer generacji znacznika odwiedzin (inkrementowany przy każdym resecie). */
	int stamp = 1;
	/** Bieżąca liczba elementów na kopcu. */
	int heapSize = 0;

	/** Alokuje tablice robocze o rozmiarze dopasowanym do wybranego profilu skali. */
	LakeFloodWorkspace(BasinProfile profile) {
		this.heap = new long[profile.floodArea + 1];
		this.visitedStamp = new int[profile.floodArea];
		this.localHeights = new short[profile.floodArea];
		this.poppedIdx = new int[profile.maxExploreCells + 1];
		this.poppedLevel = new short[profile.maxExploreCells + 1];
	}

	/** Resetuje stan kopca i inkrementuje znacznik odwiedzin w czasie O(1) przed kolejnym kandydatem. */
	void reset() {
		heapSize = 0;
		stamp++;
		if (stamp == Integer.MAX_VALUE) {
			Arrays.fill(visitedStamp, 0);
			stamp = 1;
		}
	}

	/** Wstawia komórkę {@code localIdx} o wysokości {@code height} do binarnego kopca minimalnego. */
	void heapPush(int height, int localIdx) {
		long entry = ((long) (height + HEAP_HEIGHT_BIAS) << 20) | (localIdx & 0xFFFFFL);
		int i = heapSize++;
		while (i > 0) {
			int parent = (i - 1) >>> 1;
			long pVal = heap[parent];
			if (pVal <= entry) {
				break;
			}
			heap[i] = pVal;
			i = parent;
		}
		heap[i] = entry;
	}

	/** Zdejmuje i zwraca ze szczytu kopca spakowany wpis komórki o najniższej wysokości. */
	long heapPop() {
		long min = heap[0];
		int n = --heapSize;
		if (n > 0) {
			long last = heap[n];
			int i = 0;
			int half = n >>> 1;
			while (i < half) {
				int left = (i << 1) + 1;
				int right = left + 1;
				int smallest = (right < n && heap[right] < heap[left]) ? right : left;
				if (last <= heap[smallest]) {
					break;
				}
				heap[i] = heap[smallest];
				i = smallest;
			}
			heap[i] = last;
		}
		return min;
	}
}
