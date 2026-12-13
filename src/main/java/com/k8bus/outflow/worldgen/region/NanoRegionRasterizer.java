package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierColumnSample;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.glacier.sia.SiaColumnSample;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverData;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiver;

/**
 * Rasteryzator cech z kubełka {@link NanoBucket} (jeziora, torosy, lodowce SIA,
 * rzeki regionalne, korytarze rzeczne oraz rzeki odpływowe) do płaskich buforów kolumnowych 64x64 kafelka {@link NanoRegion}.
 */
final class NanoRegionRasterizer {
	private NanoRegionRasterizer() {
	}

	/**
	 * Rasteryzuje wszystkie obiekty z kubełka {@link NanoBucket} do płaskich buforów kolumnowych 64x64.
	 */
	static NanoRegion compute(
			MacroRegion macro,
			NanoBucket bucket,
			int nanoX,
			int nanoZ,
			RegionProfile profile
	) {
		long startNanos = System.nanoTime();
		int minX = nanoX << NanoRegion.NANO_SHIFT;
		int minZ = nanoZ << NanoRegion.NANO_SHIFT;

		short[] flags = new short[NanoRegion.NANO_AREA];
		short[] lakeWaterY = new short[NanoRegion.NANO_AREA];
		short[] riverWaterY = new short[NanoRegion.NANO_AREA];
		short[] riverBedY = new short[NanoRegion.NANO_AREA];
		short[] iceBottomY = new short[NanoRegion.NANO_AREA];
		short[] iceTopY = new short[NanoRegion.NANO_AREA];
		byte[] wallIntensity = new byte[NanoRegion.NANO_AREA];

		// 1. Rasteryzacja konturów jezior i ich linii brzegowych oraz wałów torosów ICE_SHOVE_PLAINS
		rasterizeLakesAndIceShove(bucket, minX, minZ, flags, lakeWaterY, iceBottomY, iceTopY, wallIntensity);

		// 2. Rasteryzacja pola alpejskiego lodowca 2D SIA do kolumn kafelka Nano
		rasterizeSiaGlacier(bucket.siaGlacier(), minX, minZ, flags, lakeWaterY, iceBottomY, iceTopY, wallIntensity);

		// 3. Rasteryzacja zagęszczonych rzek regionalnych i przybrzeżnych meandrów do kolumn kafelka Nano
		rasterizeRegionalOrCorridorRivers(bucket, minX, minZ, flags, riverWaterY, riverBedY);

		// 4. Rasteryzacja rzek odpływowych z jezior (OutflowRiverSystem) do kolumn kafelka Nano
		rasterizeOutflowRivers(bucket.outflowRivers(), minX, minZ, flags, riverWaterY, riverBedY);

		long elapsed = System.nanoTime() - startNanos;
		return new NanoRegion(
				nanoX, nanoZ, profile, macro, bucket,
				flags, lakeWaterY, riverWaterY, riverBedY, iceBottomY, iceTopY, wallIntensity,
				elapsed
		);
	}

	private static void rasterizeLakesAndIceShove(
			NanoBucket bucket,
			int minX,
			int minZ,
			short[] flags,
			short[] lakeWaterY,
			short[] iceBottomY,
			short[] iceTopY,
			byte[] wallIntensity
	) {
		LakeBasinData[] lakes = bucket.lakes();
		BasinGlacierPlan[] lakeGlaciers = bucket.lakeGlaciers();
		BasinGlacierColumnSample glacierSample = new BasinGlacierColumnSample();
		for (int l = 0; l < lakes.length; l++) {
			LakeBasinData lake = lakes[l];
			BasinGlacierPlan glacierPlan = l < lakeGlaciers.length ? lakeGlaciers[l] : null;
			if (glacierPlan != null && glacierPlan.mode == CryoRegime.ICE_SHOVE_PLAINS) {
				int gx0 = Math.max(0, glacierPlan.minBlockX - minX);
				int gx1 = Math.min(NanoRegion.NANO_SIZE - 1, glacierPlan.maxBlockX - minX);
				int gz0 = Math.max(0, glacierPlan.minBlockZ - minZ);
				int gz1 = Math.min(NanoRegion.NANO_SIZE - 1, glacierPlan.maxBlockZ - minZ);
				if (gx0 <= gx1 && gz0 <= gz1) {
					short modeFlag = (short) (NanoRegion.FLAG_GLACIER | NanoRegion.FLAG_ICE_SHOVE);
					for (int lz = gz0; lz <= gz1; lz++) {
						int wz = minZ + lz;
						int row = lz << NanoRegion.NANO_SHIFT;
						for (int lx = gx0; lx <= gx1; lx++) {
							int wx = minX + lx;
							BasinGlacierSystem.evaluateColumn(glacierPlan, wx, wz, glacierSample);
							if (glacierSample.hasIce) {
								int colIdx = row | lx;
								short colFlags = glacierSample.isSheerFace
										? (short) (modeFlag | NanoRegion.FLAG_ICE_WALL)
										: modeFlag;
								if (glacierSample.isCrevasse || glacierSample.isFluteRecess) {
									colFlags |= NanoRegion.FLAG_CREVASSE;
								}
								flags[colIdx] |= colFlags;
								short bY = (short) glacierSample.iceBottomY;
								short tY = (short) glacierSample.iceTopY;
								if (iceBottomY[colIdx] == 0 || bY < iceBottomY[colIdx]) {
									iceBottomY[colIdx] = bY;
								}
								if (tY > iceTopY[colIdx]) {
									iceTopY[colIdx] = tY;
								}
								if (glacierSample.wallIntensity > wallIntensity[colIdx]) {
									wallIntensity[colIdx] = glacierSample.wallIntensity;
								}
							}
						}
					}
				}
			}

			// Wyznacz okno nakładania się jeziora na kafelek Nano i interpoluj dwuliniowo jego dno i maskę niecki
			int lx0 = Math.max(0, lake.minBlockX - minX);
			int lx1 = Math.min(NanoRegion.NANO_SIZE - 1, lake.maxBlockX - minX);
			int lz0 = Math.max(0, lake.minBlockZ - minZ);
			int lz1 = Math.min(NanoRegion.NANO_SIZE - 1, lake.maxBlockZ - minZ);
			if (lx0 > lx1 || lz0 > lz1) {
				continue;
			}
			int cellShift = lake.cellShift;
			int cellMask = (1 << cellShift) - 1;
			double invCellSize = 1.0 / (1 << cellShift);
			int lakeCellMinX = lake.cellMinX;
			int lakeCellMinZ = lake.cellMinZ;
			int gridW = lake.gridW;
			int gridH = lake.gridH;
			byte[] inBasin = lake.inBasin;
			short[] cornerHeights = lake.cornerHeights;
			int waterLevel = lake.waterLevel;
			short waterLevelShort = (short) waterLevel;

			for (int lz = lz0; lz <= lz1; lz++) {
				int wz = minZ + lz;
				int gz = (wz >> cellShift) - lakeCellMinZ;
				if (gz < 0 || gz + 1 >= gridH) {
					continue;
				}
				double fz = (wz & cellMask) * invCellSize;
				int row = lz << NanoRegion.NANO_SHIFT;
				int gRow = gz * gridW;

				for (int lx = lx0; lx <= lx1; lx++) {
					int wx = minX + lx;
					int gx = (wx >> cellShift) - lakeCellMinX;
					if (gx < 0 || gx + 1 >= gridW) {
						continue;
					}
					int idx00 = gRow + gx;
					int idx01 = idx00 + gridW;
					byte b00 = inBasin[idx00];
					byte b10 = inBasin[idx00 + 1];
					byte b01 = inBasin[idx01];
					byte b11 = inBasin[idx01 + 1];
					int basinCorners = b00 + b10 + b01 + b11;
					if (basinCorners == 0) {
						continue;
					}

					double fx = (wx & cellMask) * invCellSize;
					double h0 = cornerHeights[idx00] + (cornerHeights[idx00 + 1] - cornerHeights[idx00]) * fx;
					double h1 = cornerHeights[idx01] + (cornerHeights[idx01 + 1] - cornerHeights[idx01]) * fx;
					double interpH = h0 + (h1 - h0) * fz;

					double w0 = b00 + (b10 - b00) * fx;
					double w1 = b01 + (b11 - b01) * fx;
					double basinWeight = w0 + (w1 - w0) * fz;

					boolean inWaterContour = basinCorners == 4 || (basinWeight >= 0.35 && interpH <= waterLevel + 0.5);
					int colIdx = row | lx;
					if (inWaterContour) {
						flags[colIdx] |= NanoRegion.FLAG_LAKE;
						if (basinCorners < 4 || waterLevel - interpH <= 3.5) {
							flags[colIdx] |= NanoRegion.FLAG_LAKE_EDGE;
						}
						if (lakeWaterY[colIdx] == 0 || waterLevelShort > lakeWaterY[colIdx]) {
							lakeWaterY[colIdx] = waterLevelShort;
						}
					} else if (basinWeight >= 0.20 && interpH <= waterLevel + 1.8) {
						flags[colIdx] |= NanoRegion.FLAG_LAKE_EDGE;
						if (lakeWaterY[colIdx] == 0 || waterLevelShort > lakeWaterY[colIdx]) {
							lakeWaterY[colIdx] = waterLevelShort;
						}
					}
				}
			}
		}
	}

	private static void rasterizeSiaGlacier(
			SiaGlacierField sia,
			int minX,
			int minZ,
			short[] flags,
			short[] lakeWaterY,
			short[] iceBottomY,
			short[] iceTopY,
			byte[] wallIntensity
	) {
		if (sia == null || sia.isEmpty()) {
			return;
		}
		SiaColumnSample siaSample = new SiaColumnSample();
		for (int lz = 0; lz < NanoRegion.NANO_SIZE; lz++) {
			int wz = minZ + lz;
			int row = lz << NanoRegion.NANO_SHIFT;
			for (int lx = 0; lx < NanoRegion.NANO_SIZE; lx++) {
				int wx = minX + lx;
				sia.evaluateColumn(wx, wz, siaSample);
				if (siaSample.hasIce) {
					int colIdx = row | lx;
					boolean isIceWall = siaSample.isSheerCliff || siaSample.isThrustCliff;
					flags[colIdx] |= isIceWall
							? (short) (NanoRegion.FLAG_GLACIER | NanoRegion.FLAG_ICE_WALL)
							: NanoRegion.FLAG_GLACIER;
					if (siaSample.isCrevasse) {
						flags[colIdx] |= NanoRegion.FLAG_CREVASSE;
					}
					short bY = (short) siaSample.iceBottomY;
					short tY = (short) siaSample.iceTopY;
					if (iceBottomY[colIdx] == 0 || bY < iceBottomY[colIdx]) {
						iceBottomY[colIdx] = bY;
					}
					if (tY > iceTopY[colIdx]) {
						iceTopY[colIdx] = tY;
					}
					if (siaSample.wallIntensity > wallIntensity[colIdx]) {
						wallIntensity[colIdx] = siaSample.wallIntensity;
					}
				} else if (siaSample.isImpoundedLake && siaSample.impoundedWaterY != Short.MIN_VALUE) {
					int colIdx = row | lx;
					short impY = (short) siaSample.impoundedWaterY;
					flags[colIdx] |= NanoRegion.FLAG_LAKE;
					if (lakeWaterY[colIdx] == 0 || impY > lakeWaterY[colIdx]) {
						lakeWaterY[colIdx] = impY;
					}
				}
			}
		}
	}

	private static void rasterizeRegionalOrCorridorRivers(
			NanoBucket bucket,
			int minX,
			int minZ,
			short[] flags,
			short[] riverWaterY,
			short[] riverBedY
	) {
		RegionalRiver[] regionalRivers = bucket.regionalRivers();
		if (regionalRivers.length > 0) {
			for (int r = 0; r < regionalRivers.length; r++) {
				RegionalRiver river = regionalRivers[r];
				int nodeCount = river.nodeX.length;
				for (int s = 0; s < nodeCount - 1; s++) {
					float x0 = river.nodeX[s];
					float z0 = river.nodeZ[s];
					float x1 = river.nodeX[s + 1];
					float z1 = river.nodeZ[s + 1];
					float hw0 = river.halfWidth[s];
					float hw1 = river.halfWidth[s + 1];
					float maxHw = Math.max(hw0, hw1);
					int pad = (int) Math.ceil(maxHw) + 2;

					int lx0 = Math.max(0, (int) Math.floor(Math.min(x0, x1)) - pad - minX);
					int lx1 = Math.min(NanoRegion.NANO_SIZE - 1, (int) Math.ceil(Math.max(x0, x1)) + pad - minX);
					int lz0 = Math.max(0, (int) Math.floor(Math.min(z0, z1)) - pad - minZ);
					int lz1 = Math.min(NanoRegion.NANO_SIZE - 1, (int) Math.ceil(Math.max(z0, z1)) + pad - minZ);
					if (lx0 > lx1 || lz0 > lz1) {
						continue;
					}

					double dx = x1 - x0;
					double dz = z1 - z0;
					double lenSq = dx * dx + dz * dz;
					boolean waterfallSeg = Math.abs(river.waterY[s] - river.waterY[s + 1]) >= 2;

					for (int lz = lz0; lz <= lz1; lz++) {
						int wz = minZ + lz;
						int row = lz << NanoRegion.NANO_SHIFT;
						for (int lx = lx0; lx <= lx1; lx++) {
							int wx = minX + lx;
							double t = lenSq > 1.0e-6 ? ((wx - x0) * dx + (wz - z0) * dz) / lenSq : 0.0;
							if (t < 0.0) t = 0.0;
							else if (t > 1.0) t = 1.0;

							double px = x0 + dx * t;
							double pz = z0 + dz * t;
							double dist = Math.hypot(wx - px, wz - pz);
							double hw = hw0 + (hw1 - hw0) * t;
							if (dist <= hw) {
								int idx = row | lx;
								int wy = (int) Math.round(river.waterY[s] + (river.waterY[s + 1] - river.waterY[s]) * t);
								double dInterp = river.depth[s] + (river.depth[s + 1] - river.depth[s]) * t;
								int depth = Math.max(1, (int) Math.round((1.0 - dist / Math.max(1.0, hw)) * dInterp));
								flags[idx] |= waterfallSeg ? (short) (NanoRegion.FLAG_RIVER | NanoRegion.FLAG_WATERFALL) : NanoRegion.FLAG_RIVER;
								riverWaterY[idx] = (short) wy;
								riverBedY[idx] = (short) (wy - depth);
							}
						}
					}
				}
			}
		} else {
			MacroRiverCorridor[] rivers = bucket.rivers();
			for (int r = 0; r < rivers.length; r++) {
				MacroRiverCorridor river = rivers[r];
				int nodeCount = river.nodeX.length;
				for (int s = 0; s < nodeCount - 1; s++) {
					int x0 = river.nodeX[s];
					int z0 = river.nodeZ[s];
					int x1 = river.nodeX[s + 1];
					int z1 = river.nodeZ[s + 1];
					float hw0 = river.halfWidth[s];
					float hw1 = river.halfWidth[s + 1];
					float maxHw = Math.max(hw0, hw1);
					int pad = (int) Math.ceil(maxHw) + 2;

					int lx0 = Math.max(0, Math.min(x0, x1) - pad - minX);
					int lx1 = Math.min(NanoRegion.NANO_SIZE - 1, Math.max(x0, x1) + pad - minX);
					int lz0 = Math.max(0, Math.min(z0, z1) - pad - minZ);
					int lz1 = Math.min(NanoRegion.NANO_SIZE - 1, Math.max(z0, z1) + pad - minZ);
					if (lx0 > lx1 || lz0 > lz1) {
						continue;
					}

					double dx = x1 - x0;
					double dz = z1 - z0;
					double lenSq = dx * dx + dz * dz;

					for (int lz = lz0; lz <= lz1; lz++) {
						int wz = minZ + lz;
						int row = lz << NanoRegion.NANO_SHIFT;
						for (int lx = lx0; lx <= lx1; lx++) {
							int wx = minX + lx;
							double t = lenSq > 1.0e-6 ? ((wx - x0) * dx + (wz - z0) * dz) / lenSq : 0.0;
							if (t < 0.0) t = 0.0;
							else if (t > 1.0) t = 1.0;

							double px = x0 + dx * t;
							double pz = z0 + dz * t;
							double dist = Math.hypot(wx - px, wz - pz);
							double hw = hw0 + (hw1 - hw0) * t;
							if (dist <= hw) {
								int idx = row | lx;
								int wy = (int) Math.round(river.estY[s] + (river.estY[s + 1] - river.estY[s]) * t);
								int depth = Math.max(2, (int) Math.round((1.0 - dist / Math.max(1.0, hw)) * Math.min(8.0, 2.0 + hw * 0.35)));
								flags[idx] |= NanoRegion.FLAG_RIVER;
								riverWaterY[idx] = (short) wy;
								riverBedY[idx] = (short) (wy - depth);
							}
						}
					}
				}
			}
		}
	}

	private static void rasterizeOutflowRivers(
			OutflowRiverData[] outflowRivers,
			int minX,
			int minZ,
			short[] flags,
			short[] riverWaterY,
			short[] riverBedY
	) {
		for (int r = 0; r < outflowRivers.length; r++) {
			OutflowRiverData river = outflowRivers[r];
			int nodeCount = river.nodeX.length;
			for (int s = 0; s < nodeCount - 1; s++) {
				float x0 = river.nodeX[s];
				float z0 = river.nodeZ[s];
				float x1 = river.nodeX[s + 1];
				float z1 = river.nodeZ[s + 1];
				float hw0 = river.halfWidth[s];
				float hw1 = river.halfWidth[s + 1];
				float maxHw = Math.max(hw0, hw1);
				int pad = (int) Math.ceil(maxHw) + 2;

				int lx0 = Math.max(0, (int) Math.floor(Math.min(x0, x1)) - pad - minX);
				int lx1 = Math.min(NanoRegion.NANO_SIZE - 1, (int) Math.ceil(Math.max(x0, x1)) + pad - minX);
				int lz0 = Math.max(0, (int) Math.floor(Math.min(z0, z1)) - pad - minZ);
				int lz1 = Math.min(NanoRegion.NANO_SIZE - 1, (int) Math.ceil(Math.max(z0, z1)) + pad - minZ);
				if (lx0 > lx1 || lz0 > lz1) {
					continue;
				}

				double dx = x1 - x0;
				double dz = z1 - z0;
				double lenSq = dx * dx + dz * dz;
				boolean waterfallSeg = river.segWaterfall[s];

				for (int lz = lz0; lz <= lz1; lz++) {
					int wz = minZ + lz;
					int row = lz << NanoRegion.NANO_SHIFT;
					for (int lx = lx0; lx <= lx1; lx++) {
						int wx = minX + lx;
						double t = lenSq > 1.0e-6 ? ((wx - x0) * dx + (wz - z0) * dz) / lenSq : 0.0;
						if (t < 0.0) t = 0.0;
						else if (t > 1.0) t = 1.0;

						double px = x0 + dx * t;
						double pz = z0 + dz * t;
						double dist = Math.hypot(wx - px, wz - pz);
						double hw = hw0 + (hw1 - hw0) * t;
						if (dist <= hw) {
							int idx = row | lx;
							int wy = (int) Math.round(river.waterYFloat[s] + (river.waterYFloat[s + 1] - river.waterYFloat[s]) * t);
							int depth = Math.max(1, (int) Math.round((1.0 - dist / Math.max(1.0, hw)) * (hw >= 3.2 ? 3.0 : 2.0)));
							flags[idx] |= waterfallSeg ? (short) (NanoRegion.FLAG_RIVER | NanoRegion.FLAG_WATERFALL) : NanoRegion.FLAG_RIVER;
							riverWaterY[idx] = (short) wy;
							riverBedY[idx] = (short) (wy - depth);
						}
					}
				}
			}
		}
	}
}
