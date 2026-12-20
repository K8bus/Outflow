package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.biome.Biomes;

/**
 * Wstępne sito alpejskie, rasteryzacja nakładających się jezior Priority-Flood
 * oraz budowa wieloskalowego bilansu masy {@code M_i} z lawinowym zrzutem MFD.
 */
final class SiaMassBalanceModel {
	record MassBalanceResult(
			boolean anyPositiveBalance,
			float[] massBalance,
			float[] meanSmall,
			float[] yElaArr,
			float[] effTempArr,
			float[] trueRidgeArr,
			float[] slopeArr
	) {
	}

	private SiaMassBalanceModel() {
	}

	/**
	 * Ultraszybkie wstępne sito 2D + zgrubny test biomów na poszerzonym oknie regionu Macro.
	 * Pomija płaskie równiny, oceany, pustynie i niskie obszary umiarkowane w &lt;0,08 ms bez próbkowania 3D.
	 */
	static boolean passesAlpinePreScreen(
			MegaRegion mega,
			FastHeightSampler heightSampler,
			NoiseBiomeResolver NoiseBiomeResolver,
			int originBlockX,
			int originBlockZ,
			int spanBlocks,
			float minScreenElev,
			boolean isLitho
	) {
		int step = isLitho ? 64 : 48;
		int startX = Math.floorDiv(originBlockX, step) * step;
		int startZ = Math.floorDiv(originBlockZ, step) * step;
		int endX = originBlockX + spanBlocks;
		int endZ = originBlockZ + spanBlocks;
		int seaLevel = mega.seaLevel;

		for (int wz = startZ; wz <= endZ; wz += step) {
			if (wz < originBlockZ) continue;
			int qz = wz >> 2;
			for (int wx = startX; wx <= endX; wx += step) {
				if (wx < originBlockX) continue;
				int prelim = heightSampler.samplePrelimHeight(wx, wz);
				if (prelim < minScreenElev - 14.0f) continue;

				Holder<Biome> biome = NoiseBiomeResolver.getNoiseBiome(wx >> 2, Math.max(seaLevel, prelim) >> 2, qz);
				Biome bVal = biome.value();
				if (!bVal.hasPrecipitation()) continue;
				boolean isStonyPeaks = biome.is(Biomes.STONY_PEAKS);
				if (!isStonyPeaks && bVal.getBaseTemperature() > 0.36f) continue;
				if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_DEEP_OCEAN)
						|| biome.is(Biomes.SNOWY_PLAINS) || biome.is(Biomes.ICE_SPIKES)) {
					continue;
				}
				return true;
			}
		}
		return false;
	}

	/**
	 * Rasteryzuje nakładające się jeziora Priority-Flood na poszerzoną siatkę SIA,
	 * wykorzystując zapisane w cache wysokości narożników jezior.
	 */
	static void rasterizeLakes(
			LakeBasinData[] macroLakes,
			int originBlockX,
			int originBlockZ,
			int gridW,
			int gridH,
			float[] bed,
			short[] lakeW
	) {
		if (macroLakes == null || macroLakes.length == 0) {
			return;
		}
		for (int l = 0; l < macroLakes.length; l++) {
			LakeBasinData lake = macroLakes[l];
			int lakeCellShift = lake.cellShift;
			int lx0 = Math.max(0, ((lake.minBlockX - originBlockX) >> SiaGlacierConfig.CELL_SHIFT));
			int lx1 = Math.min(gridW - 1, ((lake.maxBlockX - originBlockX) >> SiaGlacierConfig.CELL_SHIFT) + 1);
			int lz0 = Math.max(0, ((lake.minBlockZ - originBlockZ) >> SiaGlacierConfig.CELL_SHIFT));
			int lz1 = Math.min(gridH - 1, ((lake.maxBlockZ - originBlockZ) >> SiaGlacierConfig.CELL_SHIFT) + 1);
			if (lx0 > lx1 || lz0 > lz1) continue;

			short wl = (short) lake.waterLevel;
			for (int gz = lz0; gz <= lz1; gz++) {
				int wz = originBlockZ + (gz << SiaGlacierConfig.CELL_SHIFT);
				int lgz = (wz >> lakeCellShift) - lake.cellMinZ;
				if (lgz < 0 || lgz >= lake.gridH) continue;
				int gRow = gz * gridW;
				int lRow = lgz * lake.gridW;
				for (int gx = lx0; gx <= lx1; gx++) {
					int wx = originBlockX + (gx << SiaGlacierConfig.CELL_SHIFT);
					int lgx = (wx >> lakeCellShift) - lake.cellMinX;
					if (lgx < 0 || lgx >= lake.gridW) continue;
					int lIdx = lRow + lgx;
					int idx = gRow + gx;
					short ch = lake.cornerHeights[lIdx];
					if (ch > Short.MIN_VALUE + 64) {
						bed[idx] = ch;
					}
					if (lake.inBasin[lIdx] != 0) {
						if (lakeW[idx] == SiaGlacierConfig.UNSET_LAKE || wl > lakeW[idx]) {
							lakeW[idx] = wl;
						}
					}
				}
			}
		}
	}

	/**
	 * Wyznacza wieloskalowy TPI, sprzężenie klimatu zimnych szczytów, lokalną linię ELA
	 * oraz pole bilansu masy {@code M_i} z lawinowym zrzutem MFD i ablacją na jeziorach oraz w ciepłych biomach.
	 */
	static MassBalanceResult computeMassBalance(
			float[] bed,
			float[] baseTemp,
			byte[] biomeFlags,
			short[] lakeW,
			short[] lakeShoreDist,
			short[] landToLakeDist,
			int originBlockX,
			int originBlockZ,
			int gridW,
			int gridH,
			int seaLevel,
			long seed,
			float baseEla,
			float baseAcc,
			boolean isLitho
	) {
		int area = gridW * gridH;
		int tpiLargeRadius = isLitho ? SiaGlacierConfig.TPI_LARGE_RADIUS_LITHO : SiaGlacierConfig.TPI_LARGE_RADIUS_VANILLA;
		int climateRadius = isLitho ? SiaGlacierConfig.CLIMATE_BLUR_LITHO : SiaGlacierConfig.CLIMATE_BLUR_VANILLA;
		int wideTroughRadius = isLitho ? SiaGlacierConfig.TROUGH_WIDE_LITHO : SiaGlacierConfig.TROUGH_WIDE_VANILLA;
		float[] meanSmall = SiaGridHelpers.computeBoxBlur(bed, gridW, gridH, SiaGlacierConfig.TPI_SMALL_RADIUS);
		float[] meanLarge = SiaGridHelpers.computeBoxBlur(bed, gridW, gridH, tpiLargeRadius);
		float[] smoothTemp = SiaGridHelpers.computeBoxBlur(baseTemp, gridW, gridH, climateRadius);
		float[] coldSourceMask = new float[area];
		for (int i = 0; i < area; i++) {
			if ((biomeFlags[i] & 1) != 0 && bed[i] >= baseEla - 16.0f) {
				coldSourceMask[i] = 1.0f;
			}
		}
		float[] coldInfluence = SiaGridHelpers.computeBoxBlur(coldSourceMask, gridW, gridH, climateRadius);

		float[] massBalance = new float[area];
		float[] snowFlux = new float[area];
		float[] avalancheDeposit = new float[area];
		float[] bowlArr = new float[area];
		float[] slopeKeepArr = new float[area];
		float[] yElaArr = new float[area];
		float[] effTempArr = new float[area];
		float[] basinDepthArr = new float[area];
		float[] troughDepthArr = new float[area];
		float[] trueRidgeArr = new float[area];
		float[] convexArr = new float[area];
		float[] slopeArr = new float[area];

		float maxCellAcc = baseAcc * 1.45f;
		double phaseA = ((seed >>> 8) & 0xFFFFL) * 0.0017;
		double phaseB = ((seed >>> 24) & 0xFFFFL) * 0.0019;

		boolean anyPositiveBalance = false;
		for (int gz = 1; gz < gridH - 1; gz++) {
			int wz = originBlockZ + (gz << SiaGlacierConfig.CELL_SHIFT);
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int wx = originBlockX + (gx << SiaGlacierConfig.CELL_SHIFT);
				int idx = row + gx;

				float b = bed[idx];
				float temp = baseTemp[idx];
				byte bf = biomeFlags[idx];
				boolean isColdAlpine = (bf & 1) != 0;
				boolean isAlpineMeadow = (bf & 8) != 0;
				float cInf = coldInfluence[idx];

				float effTemp = temp;
				if (isAlpineMeadow) {
					if (cInf >= 0.08f) {
						float chill = WorldgenMath.clamp((cInf - 0.06f) * 2.5f, 0.0f, 0.90f);
						effTemp = temp + (Math.min(temp, smoothTemp[idx]) - temp) * chill;
						if (b > baseEla - 16.0f) {
							effTemp -= WorldgenMath.clamp((b - (baseEla - 16.0f)) * 0.0045f, 0.0f, 0.22f);
						}
					} else if (b > baseEla - 36.0f) {
						effTemp = Math.min(effTemp, 0.34f);
					}
				}
				if (landToLakeDist[idx] <= 16 && cInf >= 0.02f && temp <= 0.78f && (bf & 4) == 0) {
					effTemp = Math.min(effTemp, 0.32f);
				}
				effTempArr[idx] = effTemp;

				float elaNoise = (float) (
						Math.sin(wx * 0.0052 + wz * 0.0031 + phaseA) * 4.8
						+ Math.cos(wx * 0.0029 - wz * 0.0061 + phaseB) * 2.7
				);
				float tempElaShift = WorldgenMath.clamp((effTemp + 0.25f) * 18.0f, -12.0f, 26.0f);
				float yEla = baseEla + elaNoise + tempElaShift;
				yElaArr[idx] = yEla;

				float tpiSmall = b - meanSmall[idx];
				float tpiLarge = b - meanLarge[idx];
				float basinDepth = Math.max(-tpiLarge * 0.75f, -tpiSmall);
				float convexity = Math.max(tpiSmall, tpiLarge * 0.55f);
				basinDepthArr[idx] = basinDepth;
				convexArr[idx] = convexity;

				long cSmallPacked = SiaGridHelpers.sampleCrossConcavityMinMax(bed, gridW, gridH, gx, gz, SiaGlacierConfig.TPI_SMALL_RADIUS, 2, b);
				float minCSmall = Float.intBitsToFloat((int) cSmallPacked);
				float maxCSmall = Float.intBitsToFloat((int) (cSmallPacked >>> 32));
				long cMidPacked = SiaGridHelpers.sampleCrossConcavityMinMax(bed, gridW, gridH, gx, gz, SiaGlacierConfig.TROUGH_MID_RADIUS, 4, b);
				float minCMid = Float.intBitsToFloat((int) cMidPacked);
				float maxCMid = Float.intBitsToFloat((int) (cMidPacked >>> 32));
				float maxCWide = SiaGridHelpers.sampleMaxCrossConcavity(bed, gridW, gridH, gx, gz, wideTroughRadius, isLitho ? 8 : 6, b);

				float troughDepth = Math.max(basinDepth,
						Math.max(maxCSmall * 0.95f, Math.max(maxCMid * 0.88f, maxCWide * 0.74f)));
				float trueRidge = Math.max(0.0f, -maxCSmall) * 0.65f
						+ Math.max(0.0f, -minCSmall - Math.max(0.0f, maxCSmall * 1.35f)) * 0.48f
						+ Math.max(0.0f, -minCMid - Math.max(0.0f, maxCMid * 1.35f)) * 0.30f;
				troughDepthArr[idx] = troughDepth;
				trueRidgeArr[idx] = trueRidge;

				float dBdx = (bed[idx + 1] - bed[idx - 1]) * (0.5f * SiaGlacierConfig.INV_CELL_SIZE);
				float dBdz = (bed[idx + gridW] - bed[idx - gridW]) * (0.5f * SiaGlacierConfig.INV_CELL_SIZE);
				float slope = WorldgenMath.fastHypot(dBdx, dBdz);
				slopeArr[idx] = slope;

				float ridgeReject = 1.0f - (float) WorldgenMath.smoothstep(1.2, 5.2, trueRidge);
				float bowlFactor = (float) WorldgenMath.smoothstep(1.3, 6.2, troughDepth) * ridgeReject;
				float maxStableSlope = 0.28f + WorldgenMath.clamp(troughDepth * 0.032f, 0.0f, 0.40f);
				float slopeKeep = 1.0f - (float) WorldgenMath.smoothstep(maxStableSlope, maxStableSlope + 0.26, slope);
				bowlArr[idx] = bowlFactor;
				slopeKeepArr[idx] = slopeKeep;

				boolean isStonyPeak = (bf & SiaTerrainTileCache.FLAG_STONY_PEAK) != 0;
				if (isColdAlpine && b > yEla) {
					float elevFactor = WorldgenMath.clamp((b - yEla) / 26.0f, 0.0f, 1.25f);
					float coldFactor = WorldgenMath.clamp((0.35f - effTemp) / 0.85f, 0.35f, 1.15f);
					float rawSnow = baseAcc * elevFactor * coldFactor;
					if (isStonyPeak) {
						// Małe lodowce kotłowe / pola firnowe wyłącznie w zagłębieniach i żlebach między nagimi skałami
						if (bowlFactor >= 0.30f && slope <= 0.58f) {
							float localStay = bowlFactor * slopeKeep;
							float localAcc = rawSnow * localStay * 0.42f;
							massBalance[idx] = localAcc;
							if (localAcc > 0.01f) {
								anyPositiveBalance = true;
							}
						}
						snowFlux[idx] = rawSnow * 0.35f;
					} else {
						float localStay = bowlFactor * slopeKeep;
						float localAcc = rawSnow * localStay * (1.0f + WorldgenMath.clamp(troughDepth / 15.0f, 0.0f, 0.65f));
						massBalance[idx] = localAcc;
						if (localAcc > 0.01f) {
							anyPositiveBalance = true;
						}
						snowFlux[idx] = rawSnow * (1.0f - localStay) * 0.88f;
					}
				} else if (isAlpineMeadow && cInf >= 0.16f && effTemp <= 0.30f && b > yEla - 8.0f && bowlFactor > 0.22f) {
					float elevFactor = WorldgenMath.clamp((b - (yEla - 8.0f)) / 24.0f, 0.20f, 1.05f);
					float coldFactor = WorldgenMath.clamp((0.38f - effTemp) / 0.85f, 0.30f, 0.95f);
					float rawSnow = baseAcc * elevFactor * coldFactor * WorldgenMath.clamp(cInf * 2.4f, 0.30f, 1.0f);
					float localAcc = rawSnow * bowlFactor * slopeKeep;
					massBalance[idx] = localAcc;
					if (localAcc > 0.01f) {
						anyPositiveBalance = true;
					}
				}
			}
		}

		// Etap 5b: Sortowany po wysokości w czasie O(N) wielokierunkowy (MFD) spływ nawianego śniegu i lawin
		final int minBucket = -64;
		final int maxBucket = 384;
		final int numBuckets = maxBucket - minBucket + 1;
		int[] bucketCounts = new int[numBuckets];
		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int yb = Math.max(0, Math.min(numBuckets - 1, Math.round(bed[row + gx]) - minBucket));
				bucketCounts[yb]++;
			}
		}
		int[] bucketCursor = new int[numBuckets];
		int sortedTotal = 0;
		for (int yb = numBuckets - 1; yb >= 0; yb--) {
			bucketCursor[yb] = sortedTotal;
			sortedTotal += bucketCounts[yb];
		}
		int[] sortedCells = new int[sortedTotal];
		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				int yb = Math.max(0, Math.min(numBuckets - 1, Math.round(bed[idx]) - minBucket));
				sortedCells[bucketCursor[yb]++] = idx;
			}
		}

		for (int k = 0; k < sortedTotal; k++) {
			int idx = sortedCells[k];
			float flux = snowFlux[idx];
			if (flux <= 0.004f) continue;

			byte bf = biomeFlags[idx];
			boolean isColdAlpine = (bf & 1) != 0;
			boolean hasPrecip = (bf & 2) != 0;
			boolean isOcean = (bf & 4) != 0;
			boolean isAlpineMeadow = (bf & 8) != 0;
			boolean isWarmHard = (bf & 16) != 0;
			float b = bed[idx];
			float yEla = yElaArr[idx];
			if (isWarmHard || isOcean || !hasPrecip || b < yEla - 28.0f) {
				continue;
			}

			boolean canTrap = (isColdAlpine || (isAlpineMeadow && coldInfluence[idx] >= 0.15f))
					&& b >= yEla - 24.0f && bowlArr[idx] > 0.18f && slopeKeepArr[idx] > 0.20f;
			if (canTrap) {
				float depFrac = WorldgenMath.clamp(bowlArr[idx] * slopeKeepArr[idx] * 0.58f, 0.0f, 0.80f);
				avalancheDeposit[idx] += flux * depFrac;
				flux *= (1.0f - depFrac) * 0.80f;
			} else {
				flux *= 0.84f;
			}
			if (flux <= 0.004f) continue;

			float sumWeight = 0.0f;
			for (int d = 0; d < 8; d++) {
				int nIdx = idx + SiaGlacierConfig.DZ8[d] * gridW + SiaGlacierConfig.DX8[d];
				float drop = b - bed[nIdx];
				if (drop > 0.25f) {
					sumWeight += drop / SiaGlacierConfig.DIST8[d];
				}
			}
			if (sumWeight > 1.0e-5f) {
				float inv = flux / sumWeight;
				for (int d = 0; d < 8; d++) {
					int nIdx = idx + SiaGlacierConfig.DZ8[d] * gridW + SiaGlacierConfig.DX8[d];
					float drop = b - bed[nIdx];
					if (drop > 0.25f) {
						snowFlux[nIdx] += (drop / SiaGlacierConfig.DIST8[d]) * inv;
					}
				}
			}
		}

		// Etap 5c: Doliczenie depozytów lawinowych (z limitem) oraz przypisanie wywiewania/ablacji pozostałym komórkom
		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				boolean isStonyPeak = (biomeFlags[idx] & SiaTerrainTileCache.FLAG_STONY_PEAK) != 0;
				float cellAccCap = isStonyPeak ? maxCellAcc * 0.45f : maxCellAcc;
				float dep = avalancheDeposit[idx];
				if (dep > 0.0f) {
					massBalance[idx] = Math.min(cellAccCap, massBalance[idx] + (isStonyPeak ? dep * 0.45f : dep));
				} else if (massBalance[idx] > cellAccCap) {
					massBalance[idx] = cellAccCap;
				}
				if (massBalance[idx] > 0.01f) {
					anyPositiveBalance = true;
					continue;
				}

				byte bf = biomeFlags[idx];
				boolean hasPrecip = (bf & 2) != 0;
				boolean isOcean = (bf & 4) != 0;
				boolean isAlpineMeadow = (bf & 8) != 0;
				float b = bed[idx];
				short lw = lakeW[idx];
				float surfaceElev = (lw != SiaGlacierConfig.UNSET_LAKE && lw > b) ? lw : b;
				float yEla = yElaArr[idx];
				float effTemp = effTempArr[idx];
				float troughD = troughDepthArr[idx];
				float trueRidge = trueRidgeArr[idx];

				if (surfaceElev >= yEla && effTemp <= 0.25f && hasPrecip && !isOcean) {
					if (trueRidge >= 2.0f || slopeArr[idx] >= 0.72f) {
						massBalance[idx] = -(0.05f + slopeArr[idx] * 0.12f + trueRidge * 0.035f);
					} else if (troughD >= 0.8f && slopeArr[idx] <= 0.52f) {
						massBalance[idx] = 0.02f * WorldgenMath.clamp(troughD * 0.35f, 0.2f, 1.0f);
					} else {
						massBalance[idx] = -(0.025f + slopeArr[idx] * 0.08f);
					}
				} else if (lw != SiaGlacierConfig.UNSET_LAKE && b < lw && !isOcean && hasPrecip && baseTemp[idx] <= 0.78f) {
					int maxAdvance = isLitho ? 48 : 32;
					int shoreD = lakeShoreDist[idx];
					float lakeWarm = 1.0f + Math.max(0.0f, baseTemp[idx] - 0.30f) * 1.35f;
					float melt = (0.028f + Math.min(shoreD, maxAdvance) * 0.0020f) * lakeWarm;
					if (shoreD > maxAdvance) {
						melt += (shoreD - maxAdvance) * 0.068f;
					}
					massBalance[idx] = -melt;
				} else {
					float belowEla = Math.max(0.0f, yEla - surfaceElev);
					float warmExcess = Math.max(0.0f, effTemp - (isAlpineMeadow ? 0.30f : 0.22f));
					float warmMult = Math.min(40.0f, (float) Math.exp(warmExcess * 3.6f));
					float shadeMult;
					if (troughD >= 1.8f && effTemp <= 0.38f) {
						shadeMult = 1.0f - WorldgenMath.clamp((troughD - 1.8f) * 0.055f, 0.0f, 0.62f);
					} else {
						shadeMult = 1.0f + WorldgenMath.clamp(trueRidge * 0.07f, 0.0f, 0.60f);
					}
					float baseMelt = (0.020f + belowEla * 0.0052f) * shadeMult;
					if (warmExcess > 0.14f) {
						baseMelt += (warmExcess - 0.14f) * 0.95f;
					}
					float melt = baseMelt * warmMult;
					if (!hasPrecip) {
						melt *= 2.5f;
					}
					if (isOcean && surfaceElev <= seaLevel + 2.0f) {
						melt += 2.5f;
					}
					massBalance[idx] = -melt;
				}
			}
		}

		return new MassBalanceResult(anyPositiveBalance, massBalance, meanSmall, yElaArr, effTempArr, trueRidgeArr, slopeArr);
	}
}
