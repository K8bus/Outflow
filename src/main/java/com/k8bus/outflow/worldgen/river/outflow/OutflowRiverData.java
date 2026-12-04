package com.k8bus.outflow.worldgen.river.outflow;

import com.k8bus.outflow.worldgen.river.geometry.RiverChannelNoise;

/**
 * Kompletny, niezmienny opis wyznaczonej rzeki odpływowej w przestrzeni świata:
 * gęsto próbkowana krzywa Catmull-Rom ({@code float[]}), ciągły profil wysokości lustra wody,
 * zmienna półszerokość, gładka krzywizna zakrętów, znaczniki wodospadów, kotły eworsyjne oraz obwiednia 2D.
 */
public final class OutflowRiverData {
	/** Współrzędna X najgłębszego punktu (identyfikatora) jeziora źródłowego. */
	public final int sourceLakeStartX;
	/** Współrzędna Z najgłębszego punktu (identyfikatora) jeziora źródłowego. */
	public final int sourceLakeStartZ;
	/** Poziom lustra wody jeziora źródłowego. */
	public final int sourceWaterLevel;
	/** Podpikselowe współrzędne X kolejnych węzłów krzywej Catmull-Rom (~2,5 b odstępu). */
	public final float[] nodeX;
	/** Podpikselowe współrzędne Z kolejnych węzłów krzywej Catmull-Rom (~2,5 b odstępu). */
	public final float[] nodeZ;
	/** Ciągły, monotonicznie nierosnący profil wysokości lustra wody (do organicznych bystrzy). */
	public final float[] waterYFloat;
	/** Całkowite, monotonicznie nierosnące poziomy lustra wody Y w kolejnych węzłach trasy. */
	public final int[] waterY;
	/** Półszerokość koryta wodnego w blokach dla każdego węzła trasy. */
	public final float[] halfWidth;
	/** Gładka, znakowana krzywizna zakrętu ({@code [-1..1]}) do naturalnej asymetrii głębokości nurtu. */
	public final float[] curvature;
	/** Flagi określające, czy dany segment między węzłami {@code i} i {@code i + 1} jest wodospadem. */
	public final boolean[] segWaterfall;
	/** Tablica kotłów eworsyjnych utworzonych u podnóża wykrytych wodospadów. */
	public final PlungePool[] pools;
	/** Minimalna współrzędna X obwiedni rzeki wraz z marginesem brzegów i kotłów. */
	public final int minBlockX;
	/** Maksymalna współrzędna X obwiedni rzeki wraz z marginesem brzegów i kotłów. */
	public final int maxBlockX;
	/** Minimalna współrzędna Z obwiedni rzeki wraz z marginesem brzegów i kotłów. */
	public final int minBlockZ;
	/** Maksymalna współrzędna Z obwiedni rzeki wraz z marginesem brzegów i kotłów. */
	public final int maxBlockZ;
	/** Łączna liczba wysokich wodospadów (>= 4 bloki spadku) wzdłuż tej rzeki. */
	public final int waterfallCount;
	/** Stała bezpieczna skala domain warpingu dla tej rzeki (gwarancja difeomorfizmu). */
	public final float warpScale;

	/** Tworzy obiekt danych rzeki odpływowej na podstawie wyliczonej geometrii i statystyk. */
	public OutflowRiverData(
			int sourceLakeStartX,
			int sourceLakeStartZ,
			int sourceWaterLevel,
			float[] nodeX,
			float[] nodeZ,
			float[] waterYFloat,
			int[] waterY,
			float[] halfWidth,
			float[] curvature,
			boolean[] segWaterfall,
			PlungePool[] pools,
			int minBlockX,
			int maxBlockX,
			int minBlockZ,
			int maxBlockZ,
			int waterfallCount
	) {
		this.sourceLakeStartX = sourceLakeStartX;
		this.sourceLakeStartZ = sourceLakeStartZ;
		this.sourceWaterLevel = sourceWaterLevel;
		this.nodeX = nodeX;
		this.nodeZ = nodeZ;
		this.waterYFloat = waterYFloat;
		this.waterY = waterY;
		this.halfWidth = halfWidth;
		this.curvature = curvature;
		this.segWaterfall = segWaterfall;
		this.pools = pools;
		this.minBlockX = minBlockX;
		this.maxBlockX = maxBlockX;
		this.minBlockZ = minBlockZ;
		this.maxBlockZ = maxBlockZ;
		this.waterfallCount = waterfallCount;
		float meanHw = 2.0f;
		if (halfWidth.length > 0) {
			float sum = 0.0f;
			for (float hw : halfWidth) {
				sum += hw;
			}
			meanHw = sum / halfWidth.length;
		}
		this.warpScale = Math.min(2.2f, RiverChannelNoise.warpScaleForWidth(meanHw));
	}

	/** Zwraca {@code true}, jeśli rzeka nie ma co najmniej dwóch węzłów. */
	public boolean isEmpty() {
		return nodeX.length < 2;
	}

	/** Sprawdza, czy obwiednia 2D rzeki przecina się z podanym prostokątem w płaszczyźnie XZ. */
	public boolean intersectsBox(int boxMinX, int boxMaxX, int boxMinZ, int boxMaxZ) {
		return !isEmpty()
				&& maxBlockX >= boxMinX && minBlockX <= boxMaxX
				&& maxBlockZ >= boxMinZ && minBlockZ <= boxMaxZ;
	}

	/** Sprawdza, czy obwiednia rzeki przecina chunk o minimalnych współrzędnych {@code (chunkMinX, chunkMinZ)}. */
	public boolean intersectsChunk(int chunkMinX, int chunkMinZ) {
		return intersectsBox(chunkMinX, chunkMinX + 15, chunkMinZ, chunkMinZ + 15);
	}

	/**
	 * Sprawdza, czy w kolumnie {@code (wx, wz)} koryto rzeki lub kocioł eworsyjny zalewa
	 * przedział wysokości {@code [boxMinY, boxMaxY]} (wykorzystywane m.in. przez {@code LakeStructureGuard}).
	 */
	public boolean floodsVerticalRangeAt(int wx, int wz, int boxMinY, int boxMaxY, boolean ignoreTopLimit, boolean snapsToSurface) {
		if (isEmpty() || wx < minBlockX || wx > maxBlockX || wz < minBlockZ || wz > maxBlockZ) {
			return false;
		}
		// Najpierw test bliskości wobec kotłów eworsyjnych
		for (int p = 0; p < pools.length; p++) {
			PlungePool pool = pools[p];
			double dx = wx - pool.centerX;
			double dz = wz - pool.centerZ;
			double reach = pool.radius + 3.5;
			if (dx * dx + dz * dz <= reach * reach) {
				if (snapsToSurface || (boxMaxY >= pool.waterY - pool.depth - 2 && (ignoreTopLimit || boxMinY <= pool.waterY + 6))) {
					return true;
				}
			}
		}
		// Następnie test odległości punktu (wx, wz) od każdego odcinka krzywej koryta (z marginesem na domain warp)
		int nodeCount = nodeX.length;
		for (int i = 0; i < nodeCount - 1; i++) {
			float x0 = nodeX[i];
			float z0 = nodeZ[i];
			float x1 = nodeX[i + 1];
			float z1 = nodeZ[i + 1];
			float maxHW = Math.max(halfWidth[i], halfWidth[i + 1]) + warpScale + 3.0f;
			if (wx < Math.min(x0, x1) - maxHW || wx > Math.max(x0, x1) + maxHW
					|| wz < Math.min(z0, z1) - maxHW || wz > Math.max(z0, z1) + maxHW) {
				continue;
			}
			double dx = x1 - x0;
			double dz = z1 - z0;
			double lenSq = dx * dx + dz * dz;
			double t = lenSq > 1.0e-6 ? ((wx - x0) * dx + (wz - z0) * dz) / lenSq : 0.0;
			if (t < 0.0) {
				t = 0.0;
			} else if (t > 1.0) {
				t = 1.0;
			}
			double px = x0 + dx * t;
			double pz = z0 + dz * t;
			double dist = Math.hypot(wx - px, wz - pz);
			double hw = halfWidth[i] + (halfWidth[i + 1] - halfWidth[i]) * t;
			if (dist <= hw + warpScale + 2.5) {
				int segWaterY = (int) Math.round(waterYFloat[i] + (waterYFloat[i + 1] - waterYFloat[i]) * t);
				if (snapsToSurface || (boxMaxY >= segWaterY - 4 && (ignoreTopLimit || boxMinY <= segWaterY + 6))) {
					return true;
				}
			}
		}
		return false;
	}
}
