package com.k8bus.outflow.worldgen.feature.icefloe;

import com.k8bus.outflow.config.OutflowConfig;

/**
 * Hierarchiczny, obrócony i organicznie zakrzywiony próbnik wieloskalowego pola kier Woronoja.
 *
 * <p>Współdzielony przez {@link IceFloePhase}, {@code BasinGlacierColumnEvaluator} oraz {@code SiaProglacialEvaluator},
 * dzięki czemu wszystkie systemy lodowcowe i kry używają dokładnie tej samej siatki wielokątów bez szwów.
 */
public final class IceFloeVoronoiSampler {
	/** Rozmiar komórki makroskalowej siatki Woronoja (wielkie kry lodowe). */
	private static final double MACRO_CELL_SIZE = 16.5;
	/** Rozmiar komórki średniej skali siatki Woronoja (średnie płyty lodowe). */
	private static final double MEDIUM_CELL_SIZE = 9.0;
	/** Rozmiar komórki małej skali siatki Woronoja (drobne odłamki w skupiskach). */
	private static final double SMALL_CELL_SIZE = 5.4;
	/** Skala normalizująca odległość od szczeliny (w blokach) do współdzielonej metryki {@code edgeDist}. */
	private static final double EDGE_NORM_SCALE = 1.0 / 9.0;

	private IceFloeVoronoiSampler() {
	}

	/**
	 * Oblicza hierarchiczne, obrócone i organicznie zakrzywione wieloskalowe pole kier Woronoja w punkcie {@code (wx, wz)}.
	 * <ul>
	 *   <li>Obrócone siatki próbkowania ({@code 37°}, {@code 53°}, {@code 23°}), losowe rozrzucenie punktów
	 *       oraz płynne dwuoktawowe zakrzywienie domeny całkowicie eliminują wrażenie kwadratowej siatki i sztucznych trójkątów.</li>
	 *   <li>Każdy makroregion ({@code ~16.5} bloku) niezależnie pozostaje jedną wielką niepopękaną krą (~30%),
	 *       dzieli się na 2–4 średnie kry (~35%) albo rozpada na skupisko 5–9 drobnych kier (~35%),
	 *       czysto wpisanych w granicę makroregionu ({@code smin(macroEdge, subEdge)}).</li>
	 * </ul>
	 */
	public static void sampleFloePlate(int wx, int wz, long seed, FloePlateSample out) {
		// Płynne dwuoktawowe zakrzywienie organiczne rozbija proste osie siatki w naturalne kształty dryfujących kier
		double warpX = Math.sin(wx * 0.044 + wz * 0.029) * 2.4 + Math.cos(wz * 0.088 - wx * 0.039) * 0.9;
		double warpZ = Math.cos(wz * 0.042 - wx * 0.033) * 2.4 + Math.sin(wx * 0.084 + wz * 0.045) * 0.9;
		double wwx = wx + warpX;
		double wwz = wz + warpZ;

		double floeScale = OutflowConfig.features().iceFloeScale;
		double macroSize = MACRO_CELL_SIZE * floeScale;
		double mediumSize = MEDIUM_CELL_SIZE * floeScale;
		double smallSize = SMALL_CELL_SIZE * floeScale;

		// 1. Makroskalowy Woronoj obrócony o ~37° (cos=0.7986, sin=0.6018) — usuwa wyrównanie względem osi X/Z
		double rxM = wwx * 0.7986355 + wwz * 0.6018150;
		double rzM = -wwx * 0.6018150 + wwz * 0.7986355;
		evalOrganicVoronoi(rxM, rzM, macroSize, macroSize * 0.25, seed ^ 0x243F6A8885A308D3L, out);
		double macroCenterX = out.cellCenterX;
		double macroCenterZ = out.cellCenterZ;
		double macroEdgeBlocks = out.edgeDist;
		long macroHash = out.cellHash;
		// Odwrotny obrót środka komórki z powrotem do współrzędnych świata
		double macroWorldX = macroCenterX * 0.7986355 - macroCenterZ * 0.6018150;
		double macroWorldZ = macroCenterX * 0.6018150 + macroCenterZ * 0.7986355;

		// Regionalne odchylenie grupowania: jedne rejony sprzyjają wielkim niepopękanym krom, a inne gęstym skupiskom małych
		double clusterBias = 0.5
				+ 0.32 * Math.sin(macroWorldX * 0.022 + macroWorldZ * 0.017 + ((seed >>> 16) & 255))
				+ 0.24 * Math.cos(macroWorldX * 0.014 - macroWorldZ * 0.026 + ((seed >>> 24) & 255));
		double macroRoll = ((macroHash >>> 40) & 0xFFFFL) / 65536.0;
		double adjustedRoll = macroRoll * 0.72 + clusterBias * 0.28;

		if (adjustedRoll < 0.34) {
			// Pozostaw jako jedną wielką, niepopękaną krę o organicznym kształcie (~13–22 bloki szerokości)
			out.cellCenterX = macroWorldX;
			out.cellCenterZ = macroWorldZ;
			out.edgeDist = Math.max(0.0, macroEdgeBlocks) * EDGE_NORM_SCALE;
			out.cellHash = macroHash;
			out.sizeClass = 2;
			return;
		}

		if (adjustedRoll < 0.68) {
			// Podziel na 2–4 średnie kry (~7–11 bloków szerokości), obrócone o ~53° (cos=0.6018, sin=0.7986)
			double rx2 = wwx * 0.6018150 + wwz * 0.7986355;
			double rz2 = -wwx * 0.7986355 + wwz * 0.6018150;
			evalOrganicVoronoi(rx2, rz2, mediumSize, mediumSize * 0.26, seed ^ 0x6A09E667F3BCC909L, out);
			double medX = out.cellCenterX;
			double medZ = out.cellCenterZ;
			out.cellCenterX = medX * 0.6018150 - medZ * 0.7986355;
			out.cellCenterZ = medX * 0.7986355 + medZ * 0.6018150;
			// Gładkie minimum zaokrągla ostre kliny w miejscach styku podkomórek z granicą makroregionu
			out.edgeDist = Math.max(0.0, smin(macroEdgeBlocks, out.edgeDist, 2.5)) * EDGE_NORM_SCALE;
			out.cellHash ^= 0x9E3779B97F4A7C15L;
			out.sizeClass = 1;
			return;
		}

		// Rozbij na naturalne skupisko 5–9 małych kier (~3–6 bloków szerokości), obrócone o ~23° (cos=0.9205, sin=0.3907)
		double rx3 = wwx * 0.9205049 + wwz * 0.3907311;
		double rz3 = -wwx * 0.3907311 + wwz * 0.9205049;
		evalOrganicVoronoi(rx3, rz3, smallSize, smallSize * 0.22, seed ^ 0xBB67AE8584CAA73BL, out);
		double smallX = out.cellCenterX;
		double smallZ = out.cellCenterZ;
		out.cellCenterX = smallX * 0.9205049 - smallZ * 0.3907311;
		out.cellCenterZ = smallX * 0.3907311 + smallZ * 0.9205049;
		out.edgeDist = Math.max(0.0, smin(macroEdgeBlocks, out.edgeDist, 1.4)) * EDGE_NORM_SCALE;
		out.cellHash ^= 0xBF58476D1CE4E5B9L;
		out.sizeClass = 0;
	}

	/**
	 * Wyznacza najbliższą komórkę Woronoja w sąsiedztwie 3x3 oraz zaokrągloną odległość od jej krawędzi.
	 * Wynik zapisywany jest bezpośrednio do przekazanego obiektu {@code out}.
	 */
	private static void evalOrganicVoronoi(double x, double z, double cellSize, double cornerRadius, long seed, FloePlateSample out) {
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

				// Organiczny rozrzut [0.10..0.90] daje naturalne 5-, 6- i 7-kątne kształty z mniejszą liczbą bardzo wąskich odłamków
				double px = (cx + 0.10 + 0.80 * ((h & 65535L) / 65536.0)) * cellSize;
				double pz = (cz + 0.10 + 0.80 * (((h >>> 16) & 65535L) / 65536.0)) * cellSize;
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

		// Gładkie minimum po wszystkich 8 sąsiednich symetralnych: zachowuje wyraźne krawędzie i łagodnie zaokrągla ostre narożniki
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
	 * Wielomianowe gładkie minimum (smooth-min), płynnie zaokrąglające przejście między {@code a} i {@code b} w promieniu {@code k}.
	 */
	private static double smin(double a, double b, double k) {
		double h = Math.max(k - Math.abs(a - b), 0.0) / k;
		return Math.min(a, b) - h * h * k * 0.25;
	}
}
