package com.k8bus.outflow.worldgen.feature.icefloe;

import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Hierarchiczny, obrócony i kanciasto-spękany próbnik wieloskalowego pola kier Woronoja.
 *
 * <p>Współdzielony przez {@link IceFloePhase}, {@code BasinGlacierColumnEvaluator} oraz {@code SiaProglacialEvaluator},
 * dzięki czemu wszystkie systemy lodowcowe i kry używają dokładnie tej samej siatki kanciastych płyt bez szwów.
 */
public final class IceFloeVoronoiSampler {
	/** Rozmiar komórki makroskalowej siatki Woronoja (wielkie tafle i płyty lodowe). */
	private static final double MACRO_CELL_SIZE = 18.0;
	/** Rozmiar komórki średniej skali siatki Woronoja (średnie kry). */
	private static final double MEDIUM_CELL_SIZE = 10.5;
	/** Rozmiar komórki małej skali siatki Woronoja (mniejsze kry w skupiskach — bez drobnicy 1x1). */
	private static final double SMALL_CELL_SIZE = 6.4;
	/** Skala normalizująca odległość od szczeliny (w blokach) do współdzielonej metryki {@code edgeDist}. */
	private static final double EDGE_NORM_SCALE = 1.0 / 9.0;

	private IceFloeVoronoiSampler() {
	}

	/**
	 * Oblicza hierarchiczne, obrócone i organicznie zakrzywione wieloskalowe pole kier Woronoja w punkcie {@code (wx, wz)}.
	 * <ul>
	 *   <li>Wielooktawowe zakrzywienie domeny oraz umiarkowane promienie narożników ({@code 0.15–0.17 × cellSize})
	 *       eliminują sztuczne proste linie i siatkę wielokątów, zachowując naturalny charakter łamanego lodu.</li>
	 *   <li>Brak wysokoczęstotliwościowego szumu krawędziowego zapobiega pikselozie i pojedynczym blokom 1×1 w wodzie.</li>
	 * </ul>
	 */
	public static void sampleFloePlate(int wx, int wz, long seed, FloePlateSample out) {
		// Nieokresowe, wieloskalowe zakrzywienie domeny fBm rozbijające powtarzalną siatkę i proste krawędzie Woronoja
		double broadWx = (WorldgenMath.fbm2D(wx * 0.011, wz * 0.011, seed ^ 0x1A2B3C4DL, 2) - 0.5) * 16.0;
		double broadWz = (WorldgenMath.fbm2D(wx * 0.011, wz * 0.011, seed ^ 0x5E6F7A8BL, 2) - 0.5) * 16.0;
		double medWx = (WorldgenMath.fbm2D(wx * 0.038, wz * 0.038, seed ^ 0x9C0D1E2FL, 2) - 0.5) * 7.6;
		double medWz = (WorldgenMath.fbm2D(wx * 0.038, wz * 0.038, seed ^ 0x3A4B5C6DL, 2) - 0.5) * 7.6;
		double fineWx = (WorldgenMath.fbm2D(wx * 0.095, wz * 0.095, seed ^ 0x2F41A8C3L, 2) - 0.5) * 2.6;
		double fineWz = (WorldgenMath.fbm2D(wx * 0.095, wz * 0.095, seed ^ 0x8D14E57BL, 2) - 0.5) * 2.6;
		double wwx = wx + broadWx + medWx + fineWx;
		double wwz = wz + broadWz + medWz + fineWz;

		// Lekkie anizotropowe wydłużenie w osi lokalnego dryfu (ok. 1.22x)
		double rotDriftX = wwx * 0.848048 + wwz * 0.529919;
		double rotDriftZ = (-wwx * 0.529919 + wwz * 0.848048) * 1.22;

		// Nieokresowa falistość linii brzegowej łamiąca proste cięcia bez pojedynczych pikseli 1x1
		double shoreWaveBlocks = (WorldgenMath.fbm2D(wx * 0.092, wz * 0.092, seed ^ 0x71B3E5F9L, 2) - 0.5) * 1.55;

		double floeScale = OutflowConfig.features().iceFloeScale;
		double macroSize = MACRO_CELL_SIZE * floeScale;
		double mediumSize = MEDIUM_CELL_SIZE * floeScale;
		double smallSize = SMALL_CELL_SIZE * floeScale;

		// 1. Makroskalowy Woronoj obrócony o ~19° z wyraźnie zaokrąglonymi narożnikami
		double rxM = rotDriftX * 0.9455186 + rotDriftZ * 0.3255682;
		double rzM = -rotDriftX * 0.3255682 + rotDriftZ * 0.9455186;
		evalOrganicVoronoi(rxM, rzM, macroSize, macroSize * 0.22, seed ^ 0x243F6A8885A308D3L, out);
		double macroCenterX = out.cellCenterX;
		double macroCenterZ = out.cellCenterZ;
		double macroEdgeBlocks = out.edgeDist;
		long macroHash = out.cellHash;

		// Odwrotna transformacja środka komórki z powrotem do współrzędnych świata
		double mDriftX = macroCenterX * 0.9455186 - macroCenterZ * 0.3255682;
		double mDriftZ = (macroCenterX * 0.3255682 + macroCenterZ * 0.9455186) / 1.22;
		double macroWorldX = mDriftX * 0.848048 - mDriftZ * 0.529919;
		double macroWorldZ = mDriftX * 0.529919 + mDriftZ * 0.848048;

		out.macroEdgeDist = Math.max(0.0, macroEdgeBlocks + shoreWaveBlocks) * EDGE_NORM_SCALE;

		// Nieokresowe strefy wielkich tafli vs. strefy drobniejszych kier (brak okresowych pasów)
		double clusterBias = WorldgenMath.fbm2D(macroWorldX * 0.0085, macroWorldZ * 0.0085, seed ^ 0x4F2A9D17L, 3);
		double macroRoll = ((macroHash >>> 40) & 0xFFFFL) / 65536.0;
		double adjustedRoll = macroRoll * 0.65 + clusterBias * 0.35;

		if (adjustedRoll < 0.38) {
			// Jedna duża, organicznie załamana kra (~14–22 bloki szerokości)
			out.cellCenterX = macroWorldX;
			out.cellCenterZ = macroWorldZ;
			out.edgeDist = out.macroEdgeDist;
			out.cellHash = macroHash;
			out.sizeClass = 2;
			return;
		}

		if (adjustedRoll < 0.74) {
			// Podział na 2–4 średnie kry (~8–12 bloków), ukośnie względem osi świata (~47° bezpośrednio na wwx/wwz)
			double rx2 = wwx * 0.6819984 + wwz * 0.7313537;
			double rz2 = (-wwx * 0.7313537 + wwz * 0.6819984) * 1.15;
			evalOrganicVoronoi(rx2, rz2, mediumSize, mediumSize * 0.22, seed ^ 0x6A09E667F3BCC909L, out);
			double medX = out.cellCenterX;
			double medZ = out.cellCenterZ / 1.15;
			out.cellCenterX = medX * 0.6819984 - medZ * 0.7313537;
			out.cellCenterZ = medX * 0.7313537 + medZ * 0.6819984;
			double combinedEdge = smin(macroEdgeBlocks, out.edgeDist, 2.2) + shoreWaveBlocks;
			out.edgeDist = Math.max(0.0, combinedEdge) * EDGE_NORM_SCALE;
			out.cellHash ^= 0x9E3779B97F4A7C15L;
			out.sizeClass = 1;
			return;
		}

		// Skupisko spójnych mniejszych kier (~5–8 bloków), ukośnie względem osi świata (~-38° bezpośrednio na wwx/wwz)
		double rx3 = wwx * 0.7880108 - wwz * 0.6156615;
		double rz3 = (wwx * 0.6156615 + wwz * 0.7880108) * 1.18;
		evalOrganicVoronoi(rx3, rz3, smallSize, smallSize * 0.20, seed ^ 0xBB67AE8584CAA73BL, out);
		double smallX = out.cellCenterX;
		double smallZ = out.cellCenterZ / 1.18;
		out.cellCenterX = smallX * 0.7880108 + smallZ * 0.6156615;
		out.cellCenterZ = -smallX * 0.6156615 + smallZ * 0.7880108;
		double combinedEdge = smin(macroEdgeBlocks, out.edgeDist, 1.5) + shoreWaveBlocks * 0.85;
		out.edgeDist = Math.max(0.0, combinedEdge) * EDGE_NORM_SCALE;
		out.cellHash ^= 0xBF58476D1CE4E5B9L;
		out.sizeClass = 0;
	}

	/**
	 * Wyznacza najbliższą komórkę Woronoja w sąsiedztwie 3x3 oraz organicznie wygładzoną odległość od jej granic.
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

				// Rozszerzony rozrzut [0.06..0.94] eliminuje regularną kratkę środków komórek
				double px = (cx + 0.06 + 0.88 * ((h & 65535L) / 65536.0)) * cellSize;
				double pz = (cz + 0.06 + 0.88 * (((h >>> 16) & 65535L) / 65536.0)) * cellSize;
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
