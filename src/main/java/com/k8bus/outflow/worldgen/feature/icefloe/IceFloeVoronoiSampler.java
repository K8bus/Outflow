package com.k8bus.outflow.worldgen.feature.icefloe;

import com.k8bus.outflow.config.OutflowConfig;

/**
 * Hierarchiczny, obrócony i kanciasto-spękany próbnik wieloskalowego pola kier Woronoja.
 *
 * <p>Współdzielony przez {@link IceFloePhase}, {@code BasinGlacierColumnEvaluator} oraz {@code SiaProglacialEvaluator},
 * dzięki czemu wszystkie systemy lodowcowe i kry używają dokładnie tej samej siatki kanciastych płyt bez szwów.
 */
public final class IceFloeVoronoiSampler {
	/** Rozmiar komórki makroskalowej siatki Woronoja (wielkie tafle i płyty lodowe). */
	private static final double MACRO_CELL_SIZE = 18.5;
	/** Rozmiar komórki średniej skali siatki Woronoja (średnie kanciaste kry). */
	private static final double MEDIUM_CELL_SIZE = 9.5;
	/** Rozmiar komórki małej skali siatki Woronoja (drobny gruz i odłamy lodowe). */
	private static final double SMALL_CELL_SIZE = 4.6;
	/** Skala normalizująca odległość od szczeliny (w blokach) do współdzielonej metryki {@code edgeDist}. */
	private static final double EDGE_NORM_SCALE = 1.0 / 9.0;

	private IceFloeVoronoiSampler() {
	}

	/**
	 * Oblicza hierarchiczne, obrócone wieloskalowe pole kanciastych płyt lodowych Woronoja w punkcie {@code (wx, wz)}.
	 * <ul>
	 *   <li>Minimalne promienie zaokrąglenia narożników ({@code ~0.04–0.05 × cellSize}) zachowują wyraźne,
	 *       ostre pęknięcia i wielokątne krawędzie zamiast okrągłych „placków”.</li>
	 *   <li>Lekkie kierunkowe rozciągnięcie i mikro-wyszczerbienie wzdłuż krawędzi nadają brzegom kier naturalny,
	 *       postrzępiony charakter łamanego lodu.</li>
	 * </ul>
	 */
	public static void sampleFloePlate(int wx, int wz, long seed, FloePlateSample out) {
		// Subtelne, wielooktawowe załamanie linii pęknięć bez zaokrąglania całych płyt w owale
		double warpX = Math.sin(wx * 0.031 + wz * 0.024 + ((seed >>> 4) & 63)) * 1.10
				+ Math.cos(wz * 0.072 - wx * 0.049) * 0.45;
		double warpZ = Math.cos(wz * 0.029 - wx * 0.026 + ((seed >>> 10) & 63)) * 1.10
				+ Math.sin(wx * 0.068 + wz * 0.053) * 0.45;
		double wwx = wx + warpX;
		double wwz = wz + warpZ;

		// Lekkie anizotropowe wydłużenie w osi lokalnego dryfu (ok. 1.16x) — realne kry rzadko są izotropowe
		double rotDriftX = wwx * 0.848048 + wwz * 0.529919;
		double rotDriftZ = (-wwx * 0.529919 + wwz * 0.848048) * 1.16;

		// Mikro-wyszczerbienie krawędzi łamania lodu w skali 1–2 bloków (wyłącznie dla obrysu krawędzi, bez przesuwania środków)
		double edgeChipBlocks = (Math.sin(wx * 0.56 + wz * 0.41 + ((seed >>> 18) & 255)) * 0.54
				+ Math.cos(wx * 0.39 - wz * 0.63 + ((seed >>> 26) & 255)) * 0.46) * 0.38;

		double floeScale = OutflowConfig.features().iceFloeScale;
		double macroSize = MACRO_CELL_SIZE * floeScale;
		double mediumSize = MEDIUM_CELL_SIZE * floeScale;
		double smallSize = SMALL_CELL_SIZE * floeScale;

		// 1. Makroskalowy Woronoj obrócony o ~37° (ostre wielokątne krawędzie, cornerRadius = 4.5% cellSize)
		double rxM = rotDriftX * 0.9659258 + rotDriftZ * 0.2588190;
		double rzM = -rotDriftX * 0.2588190 + rotDriftZ * 0.9659258;
		evalAngularVoronoi(rxM, rzM, macroSize, macroSize * 0.045, seed ^ 0x243F6A8885A308D3L, out);
		double macroCenterX = out.cellCenterX;
		double macroCenterZ = out.cellCenterZ;
		double macroEdgeBlocks = out.edgeDist;
		long macroHash = out.cellHash;

		// Odwrotna transformacja środka komórki z powrotem do współrzędnych świata
		double mDriftX = macroCenterX * 0.9659258 - macroCenterZ * 0.2588190;
		double mDriftZ = (macroCenterX * 0.2588190 + macroCenterZ * 0.9659258) / 1.16;
		double macroWorldX = mDriftX * 0.848048 - mDriftZ * 0.529919;
		double macroWorldZ = mDriftX * 0.529919 + mDriftZ * 0.848048;

		double chippedMacroEdge = Math.max(0.0, macroEdgeBlocks + edgeChipBlocks);
		out.macroEdgeDist = chippedMacroEdge * EDGE_NORM_SCALE;

		// Regionalne odchylenie grupowania: strefy wielkich tafli vs. strefy spękanych odłamów
		double clusterBias = 0.5
				+ 0.32 * Math.sin(macroWorldX * 0.020 + macroWorldZ * 0.015 + ((seed >>> 16) & 255))
				+ 0.24 * Math.cos(macroWorldX * 0.013 - macroWorldZ * 0.024 + ((seed >>> 24) & 255));
		double macroRoll = ((macroHash >>> 40) & 0xFFFFL) / 65536.0;
		double adjustedRoll = macroRoll * 0.72 + clusterBias * 0.28;

		if (adjustedRoll < 0.36) {
			// Pozostaw jako jedną wielką, kanciastą płytę lodową (~15–24 bloki szerokości)
			out.cellCenterX = macroWorldX;
			out.cellCenterZ = macroWorldZ;
			out.edgeDist = out.macroEdgeDist;
			out.cellHash = macroHash;
			out.sizeClass = 2;
			return;
		}

		if (adjustedRoll < 0.72) {
			// Podziel na 2–4 średnie wielokątne płyty (~8–12 bloków), obrócone o ~53°
			double rx2 = rotDriftX * 0.7660444 + rotDriftZ * 0.6427876;
			double rz2 = -rotDriftX * 0.6427876 + rotDriftZ * 0.7660444;
			evalAngularVoronoi(rx2, rz2, mediumSize, mediumSize * 0.050, seed ^ 0x6A09E667F3BCC909L, out);
			double medX = out.cellCenterX;
			double medZ = out.cellCenterZ;
			double dX = medX * 0.7660444 - medZ * 0.6427876;
			double dZ = (medX * 0.6427876 + medZ * 0.7660444) / 1.16;
			out.cellCenterX = dX * 0.848048 - dZ * 0.529919;
			out.cellCenterZ = dX * 0.529919 + dZ * 0.848048;
			double combinedEdge = smin(macroEdgeBlocks, out.edgeDist, 0.55) + edgeChipBlocks;
			out.edgeDist = Math.max(0.0, combinedEdge) * EDGE_NORM_SCALE;
			out.cellHash ^= 0x9E3779B97F4A7C15L;
			out.sizeClass = 1;
			return;
		}

		// Rozbij na skupisko kanciastych odłamków (~3–6 bloków), obrócone o ~23°
		double rx3 = rotDriftX * 0.9205049 - rotDriftZ * 0.3907311;
		double rz3 = rotDriftX * 0.3907311 + rotDriftZ * 0.9205049;
		evalAngularVoronoi(rx3, rz3, smallSize, smallSize * 0.042, seed ^ 0xBB67AE8584CAA73BL, out);
		double smallX = out.cellCenterX;
		double smallZ = out.cellCenterZ;
		double dX = smallX * 0.9205049 + smallZ * 0.3907311;
		double dZ = (-smallX * 0.3907311 + smallZ * 0.9205049) / 1.16;
		out.cellCenterX = dX * 0.848048 - dZ * 0.529919;
		out.cellCenterZ = dX * 0.529919 + dZ * 0.848048;
		double combinedEdge = smin(macroEdgeBlocks, out.edgeDist, 0.35) + edgeChipBlocks * 0.85;
		out.edgeDist = Math.max(0.0, combinedEdge) * EDGE_NORM_SCALE;
		out.cellHash ^= 0xBF58476D1CE4E5B9L;
		out.sizeClass = 0;
	}

	/**
	 * Wyznacza najbliższą komórkę Woronoja w sąsiedztwie 3x3 oraz kanciastą odległość od jej symetralnych granic.
	 * Wynik zapisywany jest bezpośrednio do przekazanego obiektu {@code out}.
	 */
	private static void evalAngularVoronoi(double x, double z, double cellSize, double cornerRadius, long seed, FloePlateSample out) {
		double inv = 1.0 / cellSize;
		double gx = x * inv;
		double gz = z * inv;
		int ix = (int) Math.floor(gx);
		int iz = (int) Math.floor(gz);

		double[] pxs = out.pxScratch;
		double[] pzs = out.pzScratch;
		double[] d2s = out.d2Scratch;

		double d1 = Double.MAX_VALUE;
		int bestIdx = 0;
		double bestPx = x;
		double bestPz = z;
		long bestHash = 0L;

		int idx = 0;
		for (int dx = -1; dx <= 1; dx++) {
			int cx = ix + dx;
			long hx = seed * 6364136223846793005L + cx * 1442695040888963407L;
			for (int dz = -1; dz <= 1; dz++) {
				int cz = iz + dz;
				long h = hx * 6364136223846793005L + cz * 1442695040888963407L;
				h ^= h >>> 33;
				h *= -49064778989728563L;
				h ^= h >>> 33;

				// Szeroki rozrzut [0.08..0.92] tworzy zróżnicowane 4-, 5-, 6- i 7-kątne płyty i kliny
				double px = (cx + 0.08 + 0.84 * ((h & 65535L) / 65536.0)) * cellSize;
				double pz = (cz + 0.08 + 0.84 * (((h >>> 16) & 65535L) / 65536.0)) * cellSize;
				double vx = x - px;
				double vz = z - pz;
				double distSq = vx * vx + vz * vz;
				pxs[idx] = px;
				pzs[idx] = pz;
				d2s[idx] = distSq;
				if (distSq < d1) {
					d1 = distSq;
					bestIdx = idx;
					bestPx = px;
					bestPz = pz;
					bestHash = h;
				}
				idx++;
			}
		}

		// Ciasne smin zachowuje wyraźne kanciaste narożniki bez nadmiernego „topienia” płyt w koła
		double edgeBlocks = Double.MAX_VALUE;
		for (int i = 0; i < 9; i++) {
			if (i == bestIdx) continue;
			double sep = Math.hypot(pxs[i] - bestPx, pzs[i] - bestPz);
			if (sep > 1.0e-4) {
				double e = (d2s[i] - d1) / (2.0 * sep);
				edgeBlocks = smin(edgeBlocks, e, cornerRadius);
			}
		}
		out.cellCenterX = bestPx;
		out.cellCenterZ = bestPz;
		out.edgeDist = edgeBlocks == Double.MAX_VALUE ? 0.0 : edgeBlocks;
		out.cellHash = bestHash;
	}

	/**
	 * Wielomianowe gładkie minimum (smooth-min) w niewielkim promieniu {@code k} zapobiegające mikro-szpilkom.
	 */
	private static double smin(double a, double b, double k) {
		double h = Math.max(k - Math.abs(a - b), 0.0) / k;
		return Math.min(a, b) - h * h * k * 0.25;
	}
}
