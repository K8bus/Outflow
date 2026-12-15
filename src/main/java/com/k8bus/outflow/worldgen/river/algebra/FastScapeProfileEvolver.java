package com.k8bus.outflow.worldgen.river.algebra;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.util.ParallelRowExecutor;

/**
 * Niejawna ewolucja profilu podłużnego FastScape (Braun &amp; Willett 2013, {@code O(N)},
 * wklęsły profil Flinta {@code S = k_s A^(-0.45)}) zarówno na 2D drzewie zlewni,
 * jak i na 1D krzywych dolinowych, wraz z przycinaniem gałęzi przebijających głębokie wąwozy lub klify 3D.
 */
public final class FastScapeProfileEvolver {
	public static final double FASTSCAPE_M = 0.45;
	public static final int FASTSCAPE_ITERS = 8;

	private FastScapeProfileEvolver() {
	}

	public record NetworkProfileResult(float[] fastScapeZ, int[] groundY3D) {
	}

	/**
	 * Wylicza maksymalną zdolność erozyjnego wcięcia wgłębnego (w blokach) jako funkcję przepływu {@code Q}.
	 * Małe cieki płyną blisko powierzchni terenu, a duże rzeki potrafią wycinać głębokie doliny i przełomy.
	 */
	public static double computeErosiveCapacity(float dischargeQ, boolean isLitho) {
		double qEff = Math.max(1.0, dischargeQ);
		double base = isLitho ? 6.0 : 5.0;
		double scale = isLitho ? 3.1 : 2.5;
		double cap = isLitho ? 54.0 : 38.0;
		return base + Math.min(cap, Math.pow(qEff, 0.38) * scale);
	}

	/**
	 * Próbkuje wysokości 3D wyłącznie na aktywnych węzłach drzewa rzecznego,
	 * wykonuje niejawną ewolucję FastScape i przycina gałęzie wymuszające głębokie wąwozy/klify 3D.
	 */
	public static NetworkProfileResult evolveOnDrainageTree(
			RegionPos.RegionContext ctx,
			int side,
			int haloCells,
			int cellShift,
			int cellSize,
			int minBlockX,
			int minBlockZ,
			int seaLevel,
			int oceanWaterY,
			boolean isLitho,
			byte[] sinkType,
			int[] flowTo,
			int[] topoOrder,
			int topoCount,
			float[] dischargeQ,
			float[] slopeS,
			boolean[] active,
			int activeNodeCount
	) {
		int area = side * side;
		int[] groundY3D = new int[area];
		double[] zProfile = new double[area];
		boolean[] lockedOcean = new boolean[area];

		int[] activeIndices = new int[activeNodeCount];
		int actPos = 0;
		for (int i = 0; i < area; i++) {
			if (active[i]) {
				activeIndices[actPos++] = i;
			}
		}
		int actTotal = actPos;
		int actChunks = Math.max(1, (actTotal + 63) >>> 6);
		ParallelRowExecutor.runParallelRows(actChunks, chunkIdx -> {
			FastHeightSampler s = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			int start = chunkIdx << 6;
			int end = Math.min(actTotal, start + 64);
			for (int k = start; k < end; k++) {
				int i = activeIndices[k];
				int px = i % side;
				int pz = i / side;
				int wx = minBlockX + ((px - haloCells) << cellShift) + (cellSize >> 1);
				int wz = minBlockZ + ((pz - haloCells) << cellShift) + (cellSize >> 1);
				int surfY = s.sampleHeightQuantized(wx, wz);
				int gY = surfY - 1;
				groundY3D[i] = gY;

				boolean openSea3D = surfY <= seaLevel
						&& !s.isSolid(wx, oceanWaterY, wz)
						&& !s.isSolid(wx, oceanWaterY - 1, wz);
				if (sinkType[i] == DrainageSinkType.SINK_OCEAN || openSea3D) {
					lockedOcean[i] = true;
					zProfile[i] = oceanWaterY;
				} else {
					zProfile[i] = Math.max((double) oceanWaterY, gY - 1.0);
				}
			}
		});

		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (!active[i]) continue;
			int j = flowTo[i];
			if (j >= 0 && active[j] && !lockedOcean[j]) {
				if (zProfile[j] > zProfile[i]) {
					zProfile[j] = Math.max((double) oceanWaterY, zProfile[i]);
				}
			}
		}

		double kDt = isLitho ? 5.2 : 4.0;
		for (int iter = 0; iter < FASTSCAPE_ITERS; iter++) {
			for (int t = topoCount - 1; t >= 0; t--) {
				int i = topoOrder[t];
				if (!active[i] || lockedOcean[i]) continue;
				int j = flowTo[i];
				if (j < 0 || !active[j]) continue;

				double dIJ = cellSize * DrainageSinkType.distCells(i % side, i / side, j % side, j / side);
				double aPowM = Math.pow(Math.max(1.0, dischargeQ[i]), FASTSCAPE_M);
				double factor = kDt * aPowM / dIJ;
				double zNew = (zProfile[i] + factor * zProfile[j]) / (1.0 + factor);
				double nodeCap = computeErosiveCapacity(dischargeQ[i], isLitho);
				double terrainFloor = Math.max((double) oceanWaterY, groundY3D[i] - nodeCap);

				if (lockedOcean[j] && groundY3D[i] <= seaLevel + 1) {
					zNew = oceanWaterY;
				} else {
					zNew = Math.max(zProfile[j], Math.max(terrainFloor, zNew));
				}
				zNew = Math.min(zNew, Math.max((double) oceanWaterY, groundY3D[i] - 0.5));
				zProfile[i] = Math.max((double) oceanWaterY, zNew);
			}
		}

		float[] fastScapeZ = new float[area];
		for (int i = 0; i < area; i++) {
			if (!active[i]) continue;
			fastScapeZ[i] = (float) zProfile[i];
			int j = flowTo[i];
			if (j >= 0 && active[j]) {
				double dIJ = cellSize * DrainageSinkType.distCells(i % side, i / side, j % side, j / side);
				slopeS[i] = (float) Math.max(2.0e-4, (zProfile[i] - zProfile[j]) / dIJ);
			} else {
				slopeS[i] = 2.0e-4f;
			}
		}

		boolean[] blockedBy3DWall = new boolean[area];
		FastHeightSampler localSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		for (int t = topoCount - 1; t >= 0; t--) {
			int i = topoOrder[t];
			if (!active[i]) continue;
			int j = flowTo[i];
			if (j >= 0 && active[j] && blockedBy3DWall[j]) {
				blockedBy3DWall[i] = true;
				active[i] = false;
				continue;
			}
			if (!lockedOcean[i] && j >= 0 && active[j]) {
				double dIJ = cellSize * DrainageSinkType.distCells(i % side, i / side, j % side, j / side);
				if ((fastScapeZ[i] - fastScapeZ[j]) / dIJ > 0.78) {
					blockedBy3DWall[i] = true;
					active[i] = false;
					continue;
				}
			}
			float max3DGorge = (float) (computeErosiveCapacity(dischargeQ[i], isLitho) + 6.0);
			if (!lockedOcean[i] && (groundY3D[i] - fastScapeZ[i]) > max3DGorge) {
				int wx = Math.round(minBlockX + (((i % side) - haloCells) << cellShift) + (cellSize * 0.5f));
				int wz = Math.round(minBlockZ + (((i / side) - haloCells) << cellShift) + (cellSize * 0.5f));
				int minLocalG = groundY3D[i];
				int probe = cellSize >> 1;
				minLocalG = Math.min(minLocalG, localSampler.sampleHeightQuantized(wx + probe, wz) - 1);
				minLocalG = Math.min(minLocalG, localSampler.sampleHeightQuantized(wx - probe, wz) - 1);
				minLocalG = Math.min(minLocalG, localSampler.sampleHeightQuantized(wx, wz + probe) - 1);
				minLocalG = Math.min(minLocalG, localSampler.sampleHeightQuantized(wx, wz - probe) - 1);
				if ((minLocalG - fastScapeZ[i]) > max3DGorge) {
					blockedBy3DWall[i] = true;
					active[i] = false;
				}
			}
		}

		return new NetworkProfileResult(fastScapeZ, groundY3D);
	}

	/**
	 * Niejawna ewolucja 1D FastScape wzdłuż odcinka rzeki (od {@code endIdx} w górę do {@code startIdx}).
	 */
	public static void evolvePolyline1D(
			float[] x,
			float[] z,
			float[] q,
			boolean[] pin,
			boolean[] ocean,
			int[] gYReal,
			double[] zProf,
			int startIdx,
			int endIdx,
			int oceanWaterY,
			boolean isLitho,
			double maxIncision
	) {
		double kDt = isLitho ? 5.2 : 4.0;
		for (int iter = 0; iter < FASTSCAPE_ITERS; iter++) {
			for (int i = endIdx; i >= startIdx; i--) {
				if (pin[i] || ocean[i]) continue;
				double dIJ = Math.max(4.0, Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i]));
				double aPowM = Math.pow(Math.max(1.0, q[i]), FASTSCAPE_M);
				double factor = kDt * aPowM / dIJ;
				double zNew = (zProf[i] + factor * zProf[i + 1]) / (1.0 + factor);
				double nodeIncision = Math.max(maxIncision, computeErosiveCapacity(q[i], isLitho));
				double terrainFloor = Math.max((double) oceanWaterY, gYReal[i] - nodeIncision);
				zNew = Math.max(zProf[i + 1], Math.max(terrainFloor, zNew));
				zNew = Math.min(zNew, Math.max((double) oceanWaterY, gYReal[i] - 0.5));
				zNew = Math.min(zNew, zProf[i - 1]);
				zProf[i] = Math.max((double) oceanWaterY, zNew);
			}
		}
	}
}
