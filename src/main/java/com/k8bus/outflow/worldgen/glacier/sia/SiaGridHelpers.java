package com.k8bus.outflow.worldgen.glacier.sia;

import java.util.Arrays;

/**
 * Pomocnicze operacje na płaskich siatkach 2D solvera SIA: hydrostatyczne podłoże nad jeziorami,
 * odległości BFS od linii brzegowej, rozmycie pudełkowe O(W*H) oraz wielokierunkowa wklęsłość przekrojowa.
 */
final class SiaGridHelpers {
	private SiaGridHelpers() {
	}

	/**
	 * Wyznacza wysokość hydrostatycznego podłoża pod lodem — nad głębokimi jeziorami podnosi je tuż poniżej lustra wody,
	 * aby solver SIA traktował pływające czoło zgodnie z wypornością.
	 */
	static float hydBedAt(float b, short lw) {
		return (lw != SiaGlacierConfig.UNSET_LAKE && b < lw) ? (lw - Math.min(2.5f, (lw - b) * 0.08f)) : b;
	}

	/**
	 * Oblicza izotropową odległość 8-sąsiedzką (w blokach) od suchego brzegu w głąb zalanych komórek jezior Priority-Flood.
	 */
	static short[] computeLakeShoreDistance(short[] lakeW, float[] bed, int w, int h) {
		int area = w * h;
		short[] dist = new short[area];
		Arrays.fill(dist, (short) 1000);
		int[] queue = new int[area * 2];
		int head = 0;
		int tail = 0;

		for (int i = 0; i < area; i++) {
			short lw = lakeW[i];
			if (lw == SiaGlacierConfig.UNSET_LAKE || bed[i] >= lw) {
				dist[i] = 0;
				queue[tail++] = i;
			}
		}

		while (head < tail) {
			int cur = queue[head++];
			int curD = dist[cur];
			if (curD >= 96) continue;
			int cx = cur % w;
			int cz = cur / w;
			for (int d = 0; d < 8; d++) {
				int nx = cx + SiaGlacierConfig.DX8[d];
				int nz = cz + SiaGlacierConfig.DZ8[d];
				if (nx < 0 || nx >= w || nz < 0 || nz >= h) continue;
				int nIdx = nz * w + nx;
				int nextD = curD + (d < 4 ? 8 : 11);
				if (dist[nIdx] > nextD) {
					dist[nIdx] = (short) nextD;
					if (tail < queue.length) {
						queue[tail++] = nIdx;
					}
				}
			}
		}
		return dist;
	}

	/**
	 * Oblicza odległość (w blokach, do 24 bloków) od zalanych komórek jeziora na przyległy brzeg lądowy.
	 */
	static short[] computeLandToLakeDistance(short[] lakeW, float[] bed, int w, int h) {
		int area = w * h;
		short[] dist = new short[area];
		Arrays.fill(dist, (short) 1000);
		int[] queue = new int[area];
		int head = 0;
		int tail = 0;

		for (int i = 0; i < area; i++) {
			short lw = lakeW[i];
			if (lw != SiaGlacierConfig.UNSET_LAKE && bed[i] < lw - 0.5f) {
				dist[i] = 0;
				queue[tail++] = i;
			}
		}

		while (head < tail) {
			int cur = queue[head++];
			int nextD = dist[cur] + SiaGlacierConfig.CELL_SIZE;
			if (nextD > 24) continue;
			int cx = cur % w;
			int cz = cur / w;
			for (int d = 0; d < 8; d++) {
				int nx = cx + SiaGlacierConfig.DX8[d];
				int nz = cz + SiaGlacierConfig.DZ8[d];
				if (nx < 0 || nx >= w || nz < 0 || nz >= h) continue;
				int nIdx = nz * w + nx;
				if (dist[nIdx] > nextD) {
					dist[nIdx] = (short) nextD;
					queue[tail++] = nIdx;
				}
			}
		}
		return dist;
	}

	/**
	 * Separowalny filtr uśredniający (box blur) z oknem przesuwnym o złożoności O(W*H) niezależnej od promienia.
	 */
	static float[] computeBoxBlur(float[] src, int w, int h, int radius) {
		int area = w * h;
		float[] horiz = new float[area];
		float[] out = new float[area];

		for (int z = 0; z < h; z++) {
			int row = z * w;
			float sum = 0.0f;
			int count = 0;
			int initEnd = Math.min(w - 1, radius);
			for (int k = 0; k <= initEnd; k++) {
				sum += src[row + k];
				count++;
			}
			horiz[row] = sum / count;
			for (int x = 1; x < w; x++) {
				int add = x + radius;
				if (add < w) {
					sum += src[row + add];
					count++;
				}
				int rem = x - radius - 1;
				if (rem >= 0) {
					sum -= src[row + rem];
					count--;
				}
				horiz[row + x] = sum / count;
			}
		}
		for (int x = 0; x < w; x++) {
			float sum = 0.0f;
			int count = 0;
			int initEnd = Math.min(h - 1, radius);
			for (int k = 0; k <= initEnd; k++) {
				sum += horiz[k * w + x];
				count++;
			}
			out[x] = sum / count;
			for (int z = 1; z < h; z++) {
				int add = z + radius;
				if (add < h) {
					sum += horiz[add * w + x];
					count++;
				}
				int rem = z - radius - 1;
				if (rem >= 0) {
					sum -= horiz[rem * w + x];
					count--;
				}
				out[z * w + x] = sum / count;
			}
		}
		return out;
	}

	/**
	 * Oblicza maksymalną wklęsłość przekroju poprzecznego podłoża spośród 4 kierunków
	 * (W-E, N-S oraz dwóch przekątnych) — wykrywa rynny, żleby i doliny.
	 */
	static float sampleMaxCrossConcavity(
			float[] bed, int w, int h, int gx, int gz, int rOrtho, int rDiag, float centerB
	) {
		int xL = Math.max(0, gx - rOrtho);
		int xR = Math.min(w - 1, gx + rOrtho);
		int zU = Math.max(0, gz - rOrtho);
		int zD = Math.min(h - 1, gz + rOrtho);
		float cEW = 0.5f * (bed[gz * w + xL] + bed[gz * w + xR]) - centerB;
		float cNS = 0.5f * (bed[zU * w + gx] + bed[zD * w + gx]) - centerB;

		int dxL = Math.max(0, gx - rDiag);
		int dxR = Math.min(w - 1, gx + rDiag);
		int dzU = Math.max(0, gz - rDiag);
		int dzD = Math.min(h - 1, gz + rDiag);
		float cD1 = 0.5f * (bed[dzU * w + dxL] + bed[dzD * w + dxR]) - centerB;
		float cD2 = 0.5f * (bed[dzU * w + dxR] + bed[dzD * w + dxL]) - centerB;
		return Math.max(Math.max(cEW, cNS), Math.max(cD1, cD2));
	}

	/**
	 * Jednoprzebiegowo oblicza jednocześnie minimalną (dolne 32 bity) i maksymalną (górne 32 bity)
	 * wklęsłość przekroju poprzecznego podłoża spośród 4 kierunków, eliminując podwójny odczyt tablicy {@code bed}.
	 */
	static long sampleCrossConcavityMinMax(
			float[] bed, int w, int h, int gx, int gz, int rOrtho, int rDiag, float centerB
	) {
		int xL = Math.max(0, gx - rOrtho);
		int xR = Math.min(w - 1, gx + rOrtho);
		int zU = Math.max(0, gz - rOrtho);
		int zD = Math.min(h - 1, gz + rOrtho);
		int row = gz * w;
		float cEW = 0.5f * (bed[row + xL] + bed[row + xR]) - centerB;
		float cNS = 0.5f * (bed[zU * w + gx] + bed[zD * w + gx]) - centerB;

		int dxL = Math.max(0, gx - rDiag);
		int dxR = Math.min(w - 1, gx + rDiag);
		int dzU = Math.max(0, gz - rDiag);
		int dzD = Math.min(h - 1, gz + rDiag);
		float cD1 = 0.5f * (bed[dzU * w + dxL] + bed[dzD * w + dxR]) - centerB;
		float cD2 = 0.5f * (bed[dzU * w + dxR] + bed[dzD * w + dxL]) - centerB;
		float minC = Math.min(Math.min(cEW, cNS), Math.min(cD1, cD2));
		float maxC = Math.max(Math.max(cEW, cNS), Math.max(cD1, cD2));
		return (Float.floatToRawIntBits(minC) & 0xFFFFFFFFL) | (((long) Float.floatToRawIntBits(maxC)) << 32);
	}
}
