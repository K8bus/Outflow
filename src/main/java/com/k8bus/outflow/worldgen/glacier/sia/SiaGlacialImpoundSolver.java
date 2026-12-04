package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;

/**
 * Solver jezior zaporowych piętrzonych przez zapory lodowcowe (ice-dammed lakes)
 * oparty na algorytmie 4-spójnego Priority-Flood (Barnes Pit-Queue) oraz weryfikacji
 * szczelności skalnej i kryterium flotacji (jökulhlaup).
 */
final class SiaGlacialImpoundSolver {
	/** Wynik kroku 7b: siatka podniesionych/spiętrzonych luster wody oraz maska komórek zapory lodowcowej. */
	record GlacialImpoundResult(short[] impoundedWater, boolean[] damWallMask, boolean anyImpounded) {
	}

	private SiaGlacialImpoundSolver() {
	}

	/**
	 * Rozwiązuje piętrzenie wody przez zapory lodowcowe (ice-dammed lakes) na poszerzonej siatce SIA:
	 * porównuje bare-rock Priority-Flood ({@code rockFill}) z Priority-Flood z udziałem zapór lodowych
	 * ({@code damH = max(bed, iceTop - 3)}).
	 */
	static GlacialImpoundResult solveGlacialImpoundedBasins(
			float[] bed,
			float[] ice,
			float[] hydBed,
			short[] lakeW,
			byte[] biomeFlags,
			float[] baseTemp,
			float[] effTempArr,
			float[] yElaArr,
			float[] massBalance,
			long worldSeed,
			int originBlockX,
			int originBlockZ,
			int gridW,
			int gridH,
			int seaLevel,
			FastHeightSampler heightSampler,
			boolean isLitho
	) {
		int area = gridW * gridH;
		short[] impoundedWater = new short[area];
		Arrays.fill(impoundedWater, SiaGlacierConfig.UNSET_LAKE);

		boolean hasDamIce = false;
		boolean[] damIceMask = new boolean[area];
		float[] origIceTop = new float[area];
		for (int i = 0; i < area; i++) {
			if (ice[i] >= SiaGlacierConfig.GLACIER_DAM_MIN_THICKNESS) {
				hasDamIce = true;
				damIceMask[i] = true;
				origIceTop[i] = hydBed[i] + ice[i];
			}
		}
		if (!hasDamIce) {
			return new GlacialImpoundResult(impoundedWater, null, false);
		}

		float[] rockFill = runBoundaryPriorityFlood(bed, biomeFlags, gridW, gridH, seaLevel);

		float[] damH = new float[area];
		for (int i = 0; i < area; i++) {
			float b = bed[i];
			if (damIceMask[i]) {
				float iceDamTop = origIceTop[i] - SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE;
				damH[i] = Math.max(b, iceDamTop);
			} else {
				damH[i] = b;
			}
		}
		float[] damFill = runBoundaryPriorityFlood(damH, biomeFlags, gridW, gridH, seaLevel);

		int maxRaise = isLitho ? SiaGlacierConfig.MAX_GLACIAL_RAISE_LITHO : SiaGlacierConfig.MAX_GLACIAL_RAISE_VANILLA;
		boolean[] compVisited = new boolean[area];
		int[] bfsQueue = new int[area];
		int[] activeStamp = new int[area];
		int[] glacierRingStamp = new int[area];
		int[] subQueue = new int[area];
		int ringStampCounter = 0;
		int stampCounter = 0;
		boolean[] damWallMask = null;
		boolean anyImpounded = false;

		for (int startIdx = 0; startIdx < area; startIdx++) {
			if (compVisited[startIdx]) continue;
			if (damIceMask[startIdx] || (biomeFlags[startIdx] & 4) != 0) continue;
			float startSpill = damFill[startIdx];
			if (startSpill <= bed[startIdx] + 0.5f || startSpill <= seaLevel + 2.0f) continue;

			int qHead = 0;
			int qTail = 0;
			compVisited[startIdx] = true;
			bfsQueue[qTail++] = startIdx;

			boolean touchesHaloBorder = false;
			short maxOrigLakeW = SiaGlacierConfig.UNSET_LAKE;
			float maxRockSpill = Float.NEGATIVE_INFINITY;
			float compMinBed = Float.POSITIVE_INFINITY;
			float tempSum = 0.0f;
			boolean anyNoPrecip = false;
			int touchingGlacierCount = 0;

			while (qHead < qTail) {
				int cur = bfsQueue[qHead++];
				int cx = cur % gridW;
				int cz = cur / gridW;
				if (cx <= 2 || cx >= gridW - 3 || cz <= 2 || cz >= gridH - 3) {
					touchesHaloBorder = true;
				}
				float cb = bed[cur];
				if (cb < compMinBed) compMinBed = cb;
				if (rockFill[cur] > maxRockSpill) maxRockSpill = rockFill[cur];
				short olw = lakeW[cur];
				if (olw != SiaGlacierConfig.UNSET_LAKE && (maxOrigLakeW == SiaGlacierConfig.UNSET_LAKE || olw > maxOrigLakeW)) {
					maxOrigLakeW = olw;
				}
				tempSum += baseTemp[cur];
				if ((biomeFlags[cur] & 2) == 0) {
					anyNoPrecip = true;
				}

				for (int d = 0; d < 4; d++) {
					int nx = cx + SiaGlacierConfig.DX4[d];
					int nz = cz + SiaGlacierConfig.DZ4[d];
					if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
					int nIdx = nz * gridW + nx;
					if (damIceMask[nIdx]) {
						if (bed[nIdx] < startSpill) {
							touchingGlacierCount++;
						}
						continue;
					}
					if (!compVisited[nIdx]
							&& (biomeFlags[nIdx] & 4) == 0
							&& damFill[nIdx] > bed[nIdx] + 0.5f
							&& Math.abs(damFill[nIdx] - startSpill) < 0.75f) {
						compVisited[nIdx] = true;
						bfsQueue[qTail++] = nIdx;
					}
				}
			}

			if (touchesHaloBorder || touchingGlacierCount < 2) {
				continue;
			}

			boolean isExistingLake = maxOrigLakeW != SiaGlacierConfig.UNSET_LAKE;
			float avgTemp = tempSum / Math.max(1, qTail);
			if (!isExistingLake) {
				if (startSpill < maxRockSpill + 2.0f || qTail < SiaGlacierConfig.MIN_NEW_IMPOUND_CELLS || avgTemp > 0.65f || anyNoPrecip) {
					continue;
				}
			}

			int baseRefY = isExistingLake ? maxOrigLakeW : Math.round(maxRockSpill);
			int targetY = Math.min((int) Math.floor(startSpill) - 1, baseRefY + maxRaise);
			if (isExistingLake && targetY <= maxOrigLakeW) {
				continue;
			}
			if (targetY <= (int) Math.floor(compMinBed) + 2 || targetY <= seaLevel + 3) {
				continue;
			}

			int activeCount = 0;
			float activeMinBed = Float.POSITIVE_INFINITY;
			int activeGlacierContacts = 0;
			boolean rimFailed = false;
			boolean converged = false;

			for (int iter = 0; iter < 8; iter++) {
				int prevTargetY = targetY;
				stampCounter++;
				activeCount = 0;
				activeMinBed = Float.POSITIVE_INFINITY;
				for (int k = 0; k < qTail; k++) {
					int idx = bfsQueue[k];
					if (bed[idx] < targetY) {
						activeStamp[idx] = stampCounter;
						activeCount++;
						if (bed[idx] < activeMinBed) activeMinBed = bed[idx];
					}
				}
				if (activeCount == 0 || (isExistingLake && targetY <= maxOrigLakeW)
						|| (!isExistingLake && activeCount < SiaGlacierConfig.MIN_NEW_IMPOUND_CELLS)) {
					rimFailed = true;
					break;
				}

				activeGlacierContacts = 0;
				int hollowRimCount = 0;
				for (int k = 0; k < qTail; k++) {
					int idx = bfsQueue[k];
					if (activeStamp[idx] != stampCounter) continue;
					int cx = idx % gridW;
					int cz = idx / gridW;
					for (int d = 0; d < 4; d++) {
						int nx = cx + SiaGlacierConfig.DX4[d];
						int nz = cz + SiaGlacierConfig.DZ4[d];
						if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
						int nIdx = nz * gridW + nx;
						if (activeStamp[nIdx] == stampCounter) continue;

						if (damIceMask[nIdx]) {
							if (bed[nIdx] < targetY) {
								activeGlacierContacts++;
								int gCap = (int) Math.floor(origIceTop[nIdx] - SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE);
								if (gCap < targetY) {
									targetY = gCap;
								}
							}
						} else {
							int rBed = (int) Math.floor(bed[nIdx]);
							if (rBed <= targetY) {
								targetY = Math.min(targetY, rBed - 1);
							}
							int rx = originBlockX + (nx << SiaGlacierConfig.CELL_SHIFT);
							int rz = originBlockZ + (nz << SiaGlacierConfig.CELL_SHIFT);
							int perpX = SiaGlacierConfig.DZ4[d] != 0 ? 4 : 0;
							int perpZ = SiaGlacierConfig.DX4[d] != 0 ? 4 : 0;
							int midA = heightSampler.sampleHeight(rx + perpX, rz + perpZ);
							int midB = heightSampler.sampleHeight(rx - perpX, rz - perpZ);
							int minMid = Math.min(midA, midB);
							if (minMid <= targetY) {
								targetY = Math.min(targetY, minMid - 1);
							}
							if (rBed <= targetY + 4 && !heightSampler.isSolid(rx, targetY - 1, rz)
									&& !heightSampler.isSolid(rx, targetY, rz)) {
								hollowRimCount++;
							}
						}
					}
				}
				if (hollowRimCount > 2) {
					rimFailed = true;
					break;
				}
				if (targetY == prevTargetY) {
					converged = true;
					break;
				}
			}

			if (rimFailed || !converged || activeCount == 0) {
				continue;
			}
			int maxTargetY = targetY;
			if (isExistingLake) {
				if (maxTargetY <= maxOrigLakeW || activeGlacierContacts < 1) {
					continue;
				}
			} else {
				if (activeCount < SiaGlacierConfig.MIN_NEW_IMPOUND_CELLS
						|| (maxTargetY - activeMinBed) < 3.0f
						|| maxTargetY <= seaLevel + 4
						|| activeGlacierContacts < 2) {
					continue;
				}
			}

			ringStampCounter++;
			int damContactCells = 0;
			float damThickSum = 0.0f;
			float damBackingSum = 0.0f;
			float minFlotationY = Float.POSITIVE_INFINITY;
			float totalMeltSupply = 0.0f;
			float anchorMinBed = Float.POSITIVE_INFINITY;
			int anchorWx = Integer.MAX_VALUE;
			int anchorWz = Integer.MAX_VALUE;

			for (int k = 0; k < qTail; k++) {
				int idx = bfsQueue[k];
				if (activeStamp[idx] != stampCounter) continue;
				int cx = idx % gridW;
				int cz = idx / gridW;
				int wx = originBlockX + (cx << SiaGlacierConfig.CELL_SHIFT);
				int wz = originBlockZ + (cz << SiaGlacierConfig.CELL_SHIFT);
				float cb = bed[idx];
				if (cb < anchorMinBed - 0.01f
						|| (Math.abs(cb - anchorMinBed) <= 0.01f && (wx < anchorWx || (wx == anchorWx && wz < anchorWz)))) {
					anchorMinBed = cb;
					anchorWx = wx;
					anchorWz = wz;
				}

				for (int d = 0; d < 4; d++) {
					int nx = cx + SiaGlacierConfig.DX4[d];
					int nz = cz + SiaGlacierConfig.DZ4[d];
					if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
					int gIdx = nz * gridW + nx;
					if (!damIceMask[gIdx] || bed[gIdx] >= maxTargetY) continue;

					float damHCell = Math.max(SiaGlacierConfig.GLACIER_DAM_MIN_THICKNESS, origIceTop[gIdx] - bed[gIdx]);
					int backing = 0;
					for (int bz = -2; bz <= 2; bz++) {
						int gy = nz + bz;
						if (gy < 0 || gy >= gridH) continue;
						int gRow = gy * gridW;
						for (int bx = -2; bx <= 2; bx++) {
							if (bx == 0 && bz == 0) continue;
							int gx = nx + bx;
							if (gx >= 0 && gx < gridW && damIceMask[gRow + gx]) {
								backing++;
							}
						}
					}
					float backingFrac = backing / 24.0f;
					damThickSum += damHCell;
					damBackingSum += backingFrac;
					damContactCells++;

					if (bed[gIdx] < maxTargetY - 2.0f) {
						float sealRatio = 0.76f + 0.14f * backingFrac;
						float floatY = bed[gIdx] + damHCell * sealRatio;
						if (floatY < minFlotationY) {
							minFlotationY = floatY;
						}
					}
				}

				for (int dz = -2; dz <= 2; dz++) {
					int nz = cz + dz;
					if (nz < 0 || nz >= gridH) continue;
					int nRow = nz * gridW;
					for (int dx = -2; dx <= 2; dx++) {
						int nx = cx + dx;
						if (nx < 0 || nx >= gridW) continue;
						int gIdx = nRow + nx;
						if (!damIceMask[gIdx] || glacierRingStamp[gIdx] == ringStampCounter) continue;
						glacierRingStamp[gIdx] = ringStampCounter;
						float ab = massBalance[gIdx] < 0.0f ? -massBalance[gIdx] : 0.0f;
						float belowEla = Math.max(0.0f, yElaArr[gIdx] - origIceTop[gIdx]);
						float warmMelt = WorldgenMath.clamp((effTempArr[gIdx] + 0.10f) * 1.4f, 0.05f, 1.5f);
						totalMeltSupply += 0.06f + ab * 1.8f + WorldgenMath.clamp(belowEla / 45.0f, 0.0f, 0.85f) * warmMelt;
					}
				}
			}

			int lowerY = isExistingLake
					? maxOrigLakeW
					: Math.max((int) Math.floor(maxRockSpill), (int) Math.floor(activeMinBed) + 2);
			int effectiveUpperY = maxTargetY;
			if (Float.isFinite(minFlotationY)) {
				effectiveUpperY = Math.min(effectiveUpperY, Math.max(lowerY + 1, (int) Math.floor(minFlotationY)));
			}
			if (effectiveUpperY <= lowerY) {
				continue;
			}

			float avgDamThick = damContactCells > 0 ? damThickSum / damContactCells : SiaGlacierConfig.GLACIER_DAM_MIN_THICKNESS;
			float avgDamBacking = damContactCells > 0 ? damBackingSum / damContactCells : 0.35f;
			float thicknessScore = (float) WorldgenMath.smoothstep(5.0, 26.0, avgDamThick);
			float plugScore = (float) WorldgenMath.smoothstep(0.15, 0.82, avgDamBacking);
			float damScore = 0.45f * thicknessScore + 0.55f * plugScore;

			float meltDensity = totalMeltSupply / (float) Math.pow(Math.max(1, activeCount), 0.72);
			float meltSupplyScore = (float) WorldgenMath.smoothstep(0.18, 2.20, meltDensity);

			float contactRatio = activeGlacierContacts / (float) Math.max(1, activeCount);
			float displacementScore = (float) WorldgenMath.smoothstep(0.08, 0.75, contactRatio);

			long phaseHash = WorldgenMath.mix64(worldSeed
					^ (anchorWx * 0x9E3779B97F4A7C15L)
					^ (anchorWz * 0xBF58476D1CE4E5B9L)
					^ 0x517CC1B727220A95L);
			float phaseUnit = ((phaseHash >>> 40) & 0xFFFFFFL) / (float) 0x1000000L;
			float phaseOffset = (phaseUnit - 0.5f) * 0.24f;

			float fillFrac = WorldgenMath.clamp(
					0.24f + 0.34f * damScore + 0.32f * meltSupplyScore + 0.16f * displacementScore + phaseOffset,
					0.20f, 1.0f
			);

			int span = effectiveUpperY - lowerY;
			int chosenY = Math.min(effectiveUpperY, lowerY + Math.max(1, Math.round(span * fillFrac)));
			targetY = chosenY;

			if (chosenY < maxTargetY) {
				int prevStamp = stampCounter;
				stampCounter++;
				int sHead = 0;
				int sTail = 0;
				int subCount = 0;
				float subMinBed = Float.POSITIVE_INFINITY;
				int subGlacierContacts = 0;

				for (int k = 0; k < qTail; k++) {
					int idx = bfsQueue[k];
					if (activeStamp[idx] != prevStamp || bed[idx] >= chosenY) continue;
					int cx = idx % gridW;
					int cz = idx / gridW;
					boolean seedCell = isExistingLake && lakeW[idx] != SiaGlacierConfig.UNSET_LAKE;
					for (int d = 0; d < 4; d++) {
						int nx = cx + SiaGlacierConfig.DX4[d];
						int nz = cz + SiaGlacierConfig.DZ4[d];
						if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
						int nIdx = nz * gridW + nx;
						if (damIceMask[nIdx] && bed[nIdx] < chosenY) {
							seedCell = true;
							break;
						}
					}
					if (seedCell) {
						activeStamp[idx] = stampCounter;
						subQueue[sTail++] = idx;
					}
				}

				while (sHead < sTail) {
					int cur = subQueue[sHead++];
					subCount++;
					if (bed[cur] < subMinBed) subMinBed = bed[cur];
					int cx = cur % gridW;
					int cz = cur / gridW;
					for (int d = 0; d < 4; d++) {
						int nx = cx + SiaGlacierConfig.DX4[d];
						int nz = cz + SiaGlacierConfig.DZ4[d];
						if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
						int nIdx = nz * gridW + nx;
						if (damIceMask[nIdx] && bed[nIdx] < chosenY) {
							subGlacierContacts++;
							continue;
						}
						if (activeStamp[nIdx] == prevStamp && bed[nIdx] < chosenY) {
							activeStamp[nIdx] = stampCounter;
							subQueue[sTail++] = nIdx;
						}
					}
				}

				if (subCount == 0) {
					continue;
				}
				if (isExistingLake) {
					if (chosenY <= maxOrigLakeW || subGlacierContacts < 1) {
						continue;
					}
				} else {
					if (subCount < SiaGlacierConfig.MIN_NEW_IMPOUND_CELLS
							|| (chosenY - subMinBed) < 3.0f
							|| chosenY <= seaLevel + 4
							|| subGlacierContacts < 2) {
						continue;
					}
				}
			}

			if (damWallMask == null) {
				damWallMask = new boolean[area];
			}
			anyImpounded = true;
			short targetShort = (short) targetY;

			for (int k = 0; k < qTail; k++) {
				int idx = bfsQueue[k];
				if (activeStamp[idx] != stampCounter) continue;
				lakeW[idx] = targetShort;
				hydBed[idx] = SiaGridHelpers.hydBedAt(bed[idx], targetShort);
				impoundedWater[idx] = targetShort;
				if (ice[idx] > 0.0f && ice[idx] < SiaGlacierConfig.GLACIER_DAM_MIN_THICKNESS) {
					ice[idx] = 0.0f;
				}

				int cx = idx % gridW;
				int cz = idx / gridW;
				for (int dz = -2; dz <= 2; dz++) {
					int nz = cz + dz;
					if (nz < 0 || nz >= gridH) continue;
					int nRow = nz * gridW;
					for (int dx = -2; dx <= 2; dx++) {
						int nx = cx + dx;
						if (nx < 0 || nx >= gridW) continue;
						int gIdx = nRow + nx;
						if (damIceMask[gIdx] && bed[gIdx] < targetY) {
							damWallMask[gIdx] = true;
							boolean directContact = Math.abs(dx) + Math.abs(dz) == 1;
							if (directContact || lakeW[gIdx] != SiaGlacierConfig.UNSET_LAKE) {
								float oldTop = origIceTop[gIdx];
								if (oldTop >= targetY + SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE
										&& (lakeW[gIdx] == SiaGlacierConfig.UNSET_LAKE || targetShort > lakeW[gIdx])) {
									lakeW[gIdx] = targetShort;
									hydBed[gIdx] = SiaGridHelpers.hydBedAt(bed[gIdx], targetShort);
									ice[gIdx] = Math.max(SiaGlacierConfig.GLACIER_IMPOUND_EDGE_CLEARANCE, oldTop - hydBed[gIdx]);
								}
							}
						}
					}
				}
			}
		}

		return new GlacialImpoundResult(impoundedWater, damWallMask, anyImpounded);
	}

	/**
	 * Globalny 4-spójny Priority-Flood (Barnes) startujący z granic siatki i komórek oceanu/poziomu morza.
	 * Zwraca dokładną wysokość przelewową ({@code spillover}) każdej niecki w polu wysokości {@code elev[]}.
	 */
	private static float[] runBoundaryPriorityFlood(float[] elev, byte[] biomeFlags, int w, int h, int seaLevel) {
		int area = w * h;
		float[] fill = new float[area];
		boolean[] visited = new boolean[area];
		int[] heapCell = new int[area];
		float[] heapKey = new float[area];
		int heapSize = 0;
		int[] pitQueue = new int[area];
		int pitHead = 0;
		int pitTail = 0;
		float pitVal = Float.NEGATIVE_INFINITY;

		for (int gz = 0; gz < h; gz++) {
			int row = gz * w;
			boolean borderZ = (gz == 0 || gz == h - 1);
			for (int gx = 0; gx < w; gx++) {
				int idx = row + gx;
				if (borderZ || gx == 0 || gx == w - 1 || (biomeFlags[idx] & 4) != 0 || elev[idx] <= seaLevel + 1.0f) {
					float v = elev[idx];
					visited[idx] = true;
					fill[idx] = v;
					int pos = heapSize++;
					while (pos > 0) {
						int parent = (pos - 1) >>> 1;
						if (heapKey[parent] <= v) break;
						heapCell[pos] = heapCell[parent];
						heapKey[pos] = heapKey[parent];
						pos = parent;
					}
					heapCell[pos] = idx;
					heapKey[pos] = v;
				}
			}
		}

		while (pitHead < pitTail || heapSize > 0) {
			int cur;
			float curVal;
			if (pitHead < pitTail) {
				cur = pitQueue[pitHead++];
				curVal = pitVal;
			} else {
				cur = heapCell[0];
				curVal = heapKey[0];
				pitVal = curVal;
				heapSize--;
				if (heapSize > 0) {
					int lastCell = heapCell[heapSize];
					float lastKey = heapKey[heapSize];
					int pos = 0;
					while (true) {
						int left = (pos << 1) + 1;
						if (left >= heapSize) break;
						int right = left + 1;
						int best = (right < heapSize && heapKey[right] < heapKey[left]) ? right : left;
						if (lastKey <= heapKey[best]) break;
						heapCell[pos] = heapCell[best];
						heapKey[pos] = heapKey[best];
						pos = best;
					}
					heapCell[pos] = lastCell;
					heapKey[pos] = lastKey;
				}
			}

			int cx = cur % w;
			int cz = cur / w;
			for (int d = 0; d < 4; d++) {
				int nx = cx + SiaGlacierConfig.DX4[d];
				int nz = cz + SiaGlacierConfig.DZ4[d];
				if (nx < 0 || nx >= w || nz < 0 || nz >= h) continue;
				int nIdx = nz * w + nx;
				if (visited[nIdx]) continue;
				visited[nIdx] = true;
				float ne = elev[nIdx];
				if (ne <= curVal) {
					fill[nIdx] = curVal;
					pitQueue[pitTail++] = nIdx;
				} else {
					fill[nIdx] = ne;
					int pos = heapSize++;
					while (pos > 0) {
						int parent = (pos - 1) >>> 1;
						if (heapKey[parent] <= ne) break;
						heapCell[pos] = heapCell[parent];
						heapKey[pos] = heapKey[parent];
						pos = parent;
					}
					heapCell[pos] = nIdx;
					heapKey[pos] = ne;
				}
			}
		}
		return fill;
	}
}
