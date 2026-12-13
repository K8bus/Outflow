package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.config.OutflowConfig;

import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialHydrologyData;
import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialHydrologySystem;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;

/**
 * Etapy 9–11 oraz 14b solvera SIA: wyznaczanie stref cielenia i proglacjalnych (BFS),
 * pól morfologii glacjologicznej (spływ, strefy firn/ablacja, naprężenia, adwekcja moren),
 * pakowanie kompaktowych tablic rdzeń+1, hydrologii 3D oraz maski aktywnych kafelków Nano.
 */
final class SiaMorphologyBuilder {
	private SiaMorphologyBuilder() {
	}

	static SiaGlacierField buildField(
			int macroX,
			int macroZ,
			RegionProfile profile,
			long seed,
			int macroMinX,
			int macroMinZ,
			int coreCells,
			int halo,
			int gridW,
			int gridH,
			int seaLevel,
			boolean isLitho,
			float baseAcc,
			float[] bed,
			float[] hydBed,
			float[] ice,
			float[] surf,
			short[] lakeW,
			short[] impoundedWaterFull,
			float[] massBalance,
			float[] meanSmall,
			float[] yElaArr,
			float[] slopeArr,
			long startNanos,
			long sampleNanos,
			long setupNanos,
			long siaLoopNanos,
			long impoundNanos,
			long tPostStart
	) {
		int area = gridW * gridH;

		// 9. Oznaczanie komórek klifów cielenia oraz izotropowy BFS 8-sąsiedzki dla strefy proglacjalnej
		byte[] calvingFull = new byte[area];
		byte[] cliffBackFull = new byte[area];
		Arrays.fill(cliffBackFull, (byte) 127);
		short[] proglacialFull = new short[area];
		Arrays.fill(proglacialFull, SiaGlacierConfig.UNSET_PROGLACIAL);

		int[] bfsQueue = new int[area];
		int qHead = 0;
		int qTail = 0;
		int[] backQueue = new int[area * 2];
		int bqHead = 0;
		int bqTail = 0;

		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f) continue;

				boolean touchesOpenLake = false;
				for (int d = 0; d < 8; d++) {
					int nIdx = idx + SiaGlacierConfig.DZ8[d] * gridW + SiaGlacierConfig.DX8[d];
					if (lakeW[nIdx] != SiaGlacierConfig.UNSET_LAKE && ice[nIdx] <= 0.0f && bed[nIdx] < lakeW[nIdx]) {
						touchesOpenLake = true;
						if (proglacialFull[nIdx] == SiaGlacierConfig.UNSET_PROGLACIAL) {
							proglacialFull[nIdx] = 0;
							bfsQueue[qTail++] = nIdx;
						}
						if (cliffBackFull[nIdx] != 0) {
							cliffBackFull[nIdx] = 0;
							backQueue[bqTail++] = nIdx;
						}
					}
				}
				if (touchesOpenLake) {
					calvingFull[idx] = 100;
				}
			}
		}

		while (bqHead < bqTail) {
			int cur = backQueue[bqHead++];
			int curDist = cliffBackFull[cur];
			int cx = cur % gridW;
			int cz = cur / gridW;
			for (int d = 0; d < 8; d++) {
				int nx = cx + SiaGlacierConfig.DX8[d];
				int nz = cz + SiaGlacierConfig.DZ8[d];
				if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
				int nIdx = nz * gridW + nx;
				int nextDist = curDist + (d < 4 ? 8 : 11);
				if (nextDist <= 96 && cliffBackFull[nIdx] > nextDist && ice[nIdx] > 0.0f) {
					cliffBackFull[nIdx] = (byte) nextDist;
					if (bqTail < backQueue.length) {
						backQueue[bqTail++] = nIdx;
					}
				}
			}
		}

		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f || calvingFull[idx] == 100) continue;
				for (int d = 0; d < 4; d++) {
					int nIdx = idx + SiaGlacierConfig.DZ4[d] * gridW + SiaGlacierConfig.DX4[d];
					if (calvingFull[nIdx] == 100) {
						calvingFull[idx] = 75;
						break;
					}
				}
			}
		}
		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f || calvingFull[idx] >= 75) continue;
				for (int d = 0; d < 4; d++) {
					int nIdx = idx + SiaGlacierConfig.DZ4[d] * gridW + SiaGlacierConfig.DX4[d];
					if (calvingFull[nIdx] == 75) {
						calvingFull[idx] = 40;
						break;
					}
				}
			}
		}

		int[] distQueue = new int[area * 2];
		int dqHead = 0;
		int dqTail = qTail;
		System.arraycopy(bfsQueue, 0, distQueue, 0, qTail);
		while (dqHead < dqTail) {
			int cur = distQueue[dqHead++];
			int curDist = proglacialFull[cur];
			int cx = cur % gridW;
			int cz = cur / gridW;
			for (int d = 0; d < 8; d++) {
				int nx = cx + SiaGlacierConfig.DX8[d];
				int nz = cz + SiaGlacierConfig.DZ8[d];
				if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
				int nIdx = nz * gridW + nx;
				int stepBlocks = d < 4 ? 8 : 11;
				int nextDist = curDist + stepBlocks;
				if (nextDist <= SiaGlacierConfig.PROGLACIAL_MAX_BLOCKS
						&& proglacialFull[nIdx] > nextDist
						&& lakeW[nIdx] != SiaGlacierConfig.UNSET_LAKE
						&& ice[nIdx] <= 0.0f
						&& bed[nIdx] < lakeW[nIdx]) {
					proglacialFull[nIdx] = (short) nextDist;
					if (dqTail < distQueue.length) {
						distQueue[dqTail++] = nIdx;
					}
				}
			}
		}

		// 10. Obliczanie pól morfologii glacjologicznej z rozwiązanej powierzchni SIA S = B + H
		float[] flowXFull = new float[area];
		float[] flowZFull = new float[area];
		byte[] rockDistFull = new byte[area];
		float[] zoneFull = new float[area];
		float[] strainFull = new float[area];
		float[] debris = new float[area];
		float[] rockDebrisSeed = new float[area];
		Arrays.fill(rockDistFull, (byte) 127);
		qHead = 0;
		qTail = 0;
		for (int i = 0; i < area; i++) surf[i] = hydBed[i] + ice[i];

		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f) continue;

				float myS = surf[idx];
				float sE = surf[idx + 1];
				float sW = surf[idx - 1];
				float sS = surf[idx + gridW];
				float sN = surf[idx - gridW];
				float vx = -(sE - sW);
				float vz = -(sS - sN);
				float len = WorldgenMath.fastHypot(vx, vz);
				if (len > 1.0e-4f) {
					flowXFull[idx] = vx / len;
					flowZFull[idx] = vz / len;
				}

				float mbSignal = WorldgenMath.clamp(massBalance[idx] / Math.max(0.05f, baseAcc * 0.55f), -1.0f, 1.0f);
				float elevSignal = WorldgenMath.clamp((myS - (yElaArr[idx] + 2.0f)) / 18.0f, -1.0f, 1.0f);
				zoneFull[idx] = WorldgenMath.clamp(mbSignal * 0.65f + elevSignal * 0.35f, -1.0f, 1.0f);

				// Nie traktuj pionowej ściany klifu nad otwartym jeziorem jako nachylenia powierzchni lodowca
				boolean openLakeE = ice[idx + 1] <= 0.0f && lakeW[idx + 1] != SiaGlacierConfig.UNSET_LAKE;
				boolean openLakeW = ice[idx - 1] <= 0.0f && lakeW[idx - 1] != SiaGlacierConfig.UNSET_LAKE;
				boolean openLakeS = ice[idx + gridW] <= 0.0f && lakeW[idx + gridW] != SiaGlacierConfig.UNSET_LAKE;
				boolean openLakeN = ice[idx - gridW] <= 0.0f && lakeW[idx - gridW] != SiaGlacierConfig.UNSET_LAKE;
				float dSdx = (openLakeE && openLakeW) ? 0.0f
						: (openLakeE ? (myS - sW) * SiaGlacierConfig.INV_CELL_SIZE
						: (openLakeW ? (sE - myS) * SiaGlacierConfig.INV_CELL_SIZE : (sE - sW) * (0.5f * SiaGlacierConfig.INV_CELL_SIZE)));
				float dSdz = (openLakeS && openLakeN) ? 0.0f
						: (openLakeS ? (myS - sN) * SiaGlacierConfig.INV_CELL_SIZE
						: (openLakeN ? (sS - myS) * SiaGlacierConfig.INV_CELL_SIZE : (sS - sN) * (0.5f * SiaGlacierConfig.INV_CELL_SIZE)));
				float surfSlope = WorldgenMath.fastHypot(dSdx, dSdz);
				float bedConvexStep = Math.max(0.0f, bed[idx] - meanSmall[idx]);
				strainFull[idx] = WorldgenMath.clamp((surfSlope - 0.14f) * 2.4f + bedConvexStep * 0.08f, 0.0f, 1.0f);

				boolean bordersRockWall = false;
				boolean bordersHighRock = false;
				for (int d = 0; d < 4; d++) {
					int nIdx = idx + SiaGlacierConfig.DZ4[d] * gridW + SiaGlacierConfig.DX4[d];
					if (ice[nIdx] <= 0.0f && lakeW[nIdx] == SiaGlacierConfig.UNSET_LAKE) {
						if (bed[nIdx] >= myS - 4.0f) {
							bordersRockWall = true;
						}
						if (bed[nIdx] >= myS - 1.5f) {
							bordersHighRock = true;
						}
					}
				}
				if (bordersRockWall) {
					rockDistFull[idx] = 0;
					bfsQueue[qTail++] = idx;
				}
				if (bordersHighRock) {
					rockDebrisSeed[idx] = 1.0f;
					debris[idx] = 1.0f;
				}
			}
		}
		SiaCollisionAnalyzer.smoothFlowField(flowXFull, flowZFull, ice, gridW, gridH);
		float[] collIntFull = null;
		float[] collSideFull = null;
		if (SiaGlacierConfig.ENABLE_GLACIER_COLLISIONS) {
			collIntFull = new float[area];
			collSideFull = new float[area];
			int originCellX = (macroMinX >> SiaGlacierConfig.CELL_SHIFT) - halo;
			int originCellZ = (macroMinZ >> SiaGlacierConfig.CELL_SHIFT) - halo;
			SiaCollisionAnalyzer.computeGlacierCollisions(
					seed, originCellX, originCellZ,
					bed, surf, ice, flowXFull, flowZFull, slopeArr,
					lakeW, impoundedWaterFull, calvingFull, seaLevel,
					gridW, gridH, collIntFull, collSideFull
			);
		}

		while (qHead < qTail) {
			int cur = bfsQueue[qHead++];
			int nextDist = rockDistFull[cur] + SiaGlacierConfig.CELL_SIZE;
			if (nextDist > 48) continue;
			int cx = cur % gridW;
			int cz = cur / gridW;
			for (int d = 0; d < 4; d++) {
				int nx = cx + SiaGlacierConfig.DX4[d];
				int nz = cz + SiaGlacierConfig.DZ4[d];
				if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
				int nIdx = nz * gridW + nx;
				if (ice[nIdx] > 0.0f && rockDistFull[nIdx] > nextDist) {
					rockDistFull[nIdx] = (byte) nextDist;
					bfsQueue[qTail++] = nIdx;
				}
			}
		}

		float[] zoneSmooth = new float[area];
		for (int zPass = 0; zPass < 4; zPass++) {
			Arrays.fill(zoneSmooth, 0.0f);
			for (int gz = 1; gz < gridH - 1; gz++) {
				int row = gz * gridW;
				for (int gx = 1; gx < gridW - 1; gx++) {
					int idx = row + gx;
					if (ice[idx] <= 0.0f) continue;
					float sum = zoneFull[idx] * 2.0f;
					float wSum = 2.0f;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + SiaGlacierConfig.DZ8[d] * gridW + SiaGlacierConfig.DX8[d];
						if (ice[nIdx] > 0.0f) {
							float w = d < 4 ? 1.0f : 0.5f;
							sum += zoneFull[nIdx] * w;
							wSum += w;
						}
					}
					zoneSmooth[idx] = sum / wSum;
				}
			}
			float[] zTmp = zoneFull;
			zoneFull = zoneSmooth;
			zoneSmooth = zTmp;
		}

		float[] debrisNext = new float[area];
		for (int step = 0; step < SiaGlacierConfig.DEBRIS_ADVECTION_STEPS; step++) {
			Arrays.fill(debrisNext, 0.0f);
			for (int gz = 1; gz < gridH - 1; gz++) {
				int row = gz * gridW;
				for (int gx = 1; gx < gridW - 1; gx++) {
					int idx = row + gx;
					float deb = debris[idx];
					if (deb <= 0.01f || ice[idx] <= 0.0f) continue;
					float s = surf[idx];
					float sumW = 0.0f;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + SiaGlacierConfig.DZ8[d] * gridW + SiaGlacierConfig.DX8[d];
						if (ice[nIdx] <= 0.0f) continue;
						float drop = s - surf[nIdx];
						if (drop > 0.05f) {
							sumW += drop / SiaGlacierConfig.DIST8[d];
						}
					}
					if (sumW > 1.0e-5f) {
						float move = deb * 0.72f;
						debrisNext[idx] += deb * 0.25f;
						float inv = move / sumW;
						for (int d = 0; d < 8; d++) {
							int nIdx = idx + SiaGlacierConfig.DZ8[d] * gridW + SiaGlacierConfig.DX8[d];
							if (ice[nIdx] <= 0.0f) continue;
							float drop = s - surf[nIdx];
							if (drop > 0.05f) {
								debrisNext[nIdx] += (drop / SiaGlacierConfig.DIST8[d]) * inv;
							}
						}
					} else {
						debrisNext[idx] += deb * 0.90f;
					}
				}
			}
			for (int i = 0; i < area; i++) {
				debris[i] = Math.min(1.0f, Math.max(debrisNext[i], rockDebrisSeed[i]));
			}
		}

		byte[] snoutMoraineFull = new byte[area];

		// 11. Wyodrębnienie kompaktowej siatki rdzeń+1 i maski aktywnych kafelków Nano
		int storeSide = coreCells + 1;
		int storeArea = storeSide * storeSide;
		float[] outBed = new float[storeArea];
		float[] outIceH = new float[storeArea];
		int surfPadSide = storeSide + 2;
		float[] outSurfPad = new float[surfPadSide * surfPadSide];
		for (int pz = 0; pz < surfPadSide; pz++) {
			int srcRow = (pz + halo - 1) * gridW + (halo - 1);
			int dstRow = pz * surfPadSide;
			for (int px = 0; px < surfPadSide; px++) {
				int fIdx = srcRow + px;
				outSurfPad[dstRow + px] = hydBed[fIdx] + ice[fIdx];
			}
		}
		short[] outLakeW = new short[storeArea];
		short[] outImpoundedW = new short[storeArea];
		byte[] outCalving = new byte[storeArea];
		byte[] outCliffBack = new byte[storeArea];
		short[] outProglacial = new short[storeArea];
		int proglacialPadSide = storeSide + (SiaGlacierConfig.PROGLACIAL_PAD_CELLS << 1);
		short[] outProglacialPad = new short[proglacialPadSide * proglacialPadSide];
		for (int pz = 0; pz < proglacialPadSide; pz++) {
			int srcRow = (pz + halo - SiaGlacierConfig.PROGLACIAL_PAD_CELLS) * gridW + (halo - SiaGlacierConfig.PROGLACIAL_PAD_CELLS);
			System.arraycopy(proglacialFull, srcRow, outProglacialPad, pz * proglacialPadSide, proglacialPadSide);
		}
		byte[] outRockDist = new byte[storeArea];
		byte[] outFlowX = new byte[storeArea];
		byte[] outFlowZ = new byte[storeArea];
		byte[] outZone = new byte[storeArea];
		byte[] outStrain = new byte[storeArea];
		byte[] outMoraine = new byte[storeArea];
		byte[] outSnoutMoraine = new byte[storeArea];
		byte[] outCollisionInt = SiaGlacierConfig.ENABLE_GLACIER_COLLISIONS ? new byte[storeArea] : null;
		byte[] outCollisionSide = SiaGlacierConfig.ENABLE_GLACIER_COLLISIONS ? new byte[storeArea] : null;

		int glacierCellCount = 0;
		int firnCellCount = 0;
		int tongueCellCount = 0;
		int calvingCellCount = 0;
		int moraineCellCount = 0;
		int impoundedCellCount = 0;
		int collisionCellCount = 0;
		float maxThick = 0.0f;
		int maxTopY = 0;
		int samplePeakX = 0;
		int samplePeakY = 0;
		int samplePeakZ = 0;
		int sampleCliffX = 0;
		int sampleCliffY = 0;
		int sampleCliffZ = 0;
		float bestCliffH = 0.0f;
		int sampleImpoundX = 0;
		int sampleImpoundY = 0;
		int sampleImpoundZ = 0;
		float bestImpoundDepth = 0.0f;
		int sampleCollisionX = 0;
		int sampleCollisionY = 0;
		int sampleCollisionZ = 0;
		float bestCollisionScore = 0.0f;

		for (int sz = 0; sz < storeSide; sz++) {
			int fullRow = (sz + halo) * gridW + halo;
			int outRow = sz * storeSide;
			int wz = macroMinZ + (sz << SiaGlacierConfig.CELL_SHIFT);
			for (int sx = 0; sx < storeSide; sx++) {
				int fIdx = fullRow + sx;
				int oIdx = outRow + sx;
				float b = bed[fIdx];
				float h = ice[fIdx];
				short lw = lakeW[fIdx];
				short iw = impoundedWaterFull[fIdx];
				byte cf = calvingFull[fIdx];
				short pd = proglacialFull[fIdx];
				byte zByte = (byte) Math.round(WorldgenMath.clamp(zoneFull[fIdx], -1.0f, 1.0f) * 100.0f);
				byte sByte = (byte) Math.round(WorldgenMath.clamp(strainFull[fIdx], 0.0f, 1.0f) * 100.0f);
				byte mByte = (byte) Math.round(WorldgenMath.clamp(debris[fIdx], 0.0f, 1.0f) * 100.0f);
				byte smByte = snoutMoraineFull[fIdx];
				byte ciByte = collIntFull != null ? (byte) Math.round(WorldgenMath.clamp(collIntFull[fIdx], 0.0f, 1.0f) * 100.0f) : 0;
				byte csByte = collSideFull != null ? (byte) Math.round(WorldgenMath.clamp(collSideFull[fIdx], -1.0f, 1.0f) * 100.0f) : 0;

				outBed[oIdx] = b;
				outIceH[oIdx] = h;
				outLakeW[oIdx] = lw;
				outImpoundedW[oIdx] = iw;
				outCalving[oIdx] = cf;
				outCliffBack[oIdx] = cliffBackFull[fIdx];
				outProglacial[oIdx] = pd;
				outRockDist[oIdx] = rockDistFull[fIdx];
				outFlowX[oIdx] = (byte) Math.round(WorldgenMath.clamp(flowXFull[fIdx], -1.0f, 1.0f) * 127.0f);
				outFlowZ[oIdx] = (byte) Math.round(WorldgenMath.clamp(flowZFull[fIdx], -1.0f, 1.0f) * 127.0f);
				outZone[oIdx] = zByte;
				outStrain[oIdx] = sByte;
				outMoraine[oIdx] = mByte;
				outSnoutMoraine[oIdx] = smByte;
				if (outCollisionInt != null) {
					outCollisionInt[oIdx] = ciByte;
					outCollisionSide[oIdx] = csByte;
				}

				if (sx < coreCells && sz < coreCells && h > 0.0f) {
					glacierCellCount++;
					if (zByte >= 15) {
						firnCellCount++;
					} else {
						tongueCellCount++;
					}
					int wx = macroMinX + (sx << SiaGlacierConfig.CELL_SHIFT);
					int topY = Math.round(hydBed[fIdx] + h);
					if (topY > maxTopY) {
						maxTopY = topY;
					}
					if (h > maxThick) {
						maxThick = h;
						samplePeakX = wx;
						samplePeakY = topY;
						samplePeakZ = wz;
					}
					if (cf >= 90) {
						calvingCellCount++;
						float cliffFreeboard = (hydBed[fIdx] + h) - (lw != SiaGlacierConfig.UNSET_LAKE ? lw : b);
						if (cliffFreeboard > bestCliffH) {
							bestCliffH = cliffFreeboard;
							sampleCliffX = wx;
							sampleCliffY = topY;
							sampleCliffZ = wz;
						}
					}
					if (mByte >= 45 && zByte < 25) {
						moraineCellCount++;
					}
					if (ciByte >= 24 && Math.abs(csByte) <= 25) {
						collisionCellCount++;
						float seamProximity = 1.0f - Math.abs(csByte) * 0.025f;
						float score = ciByte * Math.max(0.25f, seamProximity);
						if (score > bestCollisionScore) {
							bestCollisionScore = score;
							sampleCollisionX = wx;
							sampleCollisionY = topY + 10;
							sampleCollisionZ = wz;
						}
					}
				} else if (sx < coreCells && sz < coreCells && smByte >= 25) {
					moraineCellCount++;
				}
				if (sx < coreCells && sz < coreCells && iw != SiaGlacierConfig.UNSET_LAKE && h <= 0.0f && b < iw) {
					impoundedCellCount++;
					float depth = iw - b;
					if (depth > bestImpoundDepth) {
						bestImpoundDepth = depth;
						sampleImpoundX = macroMinX + (sx << SiaGlacierConfig.CELL_SHIFT);
						sampleImpoundY = iw;
						sampleImpoundZ = wz;
					}
				}
			}
		}

		// 14b. Hydrologia glacjalna 3D
		int macroMaxX = macroMinX + profile.macroSize - 1;
		int macroMaxZ = macroMinZ + profile.macroSize - 1;
		GlacialHydrologyData hydrology = (RegionProfile.ENABLE_RIVERS && OutflowConfig.glaciers().glacialHydrologyEnabled && glacierCellCount > 0)
				? GlacialHydrologySystem.solveOnSiaGrid(
						macroMinX, macroMinZ, macroMaxX, macroMaxZ,
						gridW, halo, seaLevel, isLitho,
						bed, hydBed, ice, lakeW, zoneFull, strainFull
				)
				: GlacialHydrologyData.EMPTY;

		boolean[] activeNanos = new boolean[profile.nanosPerMacroCount];
		int cellsPerNano = profile.nanoSize >> SiaGlacierConfig.CELL_SHIFT;
		boolean anyActiveNano = false;

		for (int nz = 0; nz < profile.nanosPerMacroAxis; nz++) {
			int cz0 = nz * cellsPerNano;
			int cz1 = cz0 + cellsPerNano;
			int nRow = nz << profile.nanosPerMacroShift;
			for (int nx = 0; nx < profile.nanosPerMacroAxis; nx++) {
				int cx0 = nx * cellsPerNano;
				int cx1 = cx0 + cellsPerNano;
				boolean active = false;
				outer:
				for (int sz = cz0; sz <= cz1; sz++) {
					int oRow = sz * storeSide;
					for (int sx = cx0; sx <= cx1; sx++) {
						int oIdx = oRow + sx;
						if (outIceH[oIdx] > 0.0f || outProglacial[oIdx] < SiaGlacierConfig.UNSET_PROGLACIAL
								|| outSnoutMoraine[oIdx] > 0 || outImpoundedW[oIdx] != SiaGlacierConfig.UNSET_LAKE) {
							active = true;
							break outer;
						}
					}
				}
				if (active) {
					activeNanos[nRow | nx] = true;
					anyActiveNano = true;
				}
			}
		}
		if (!hydrology.isEmpty()) {
			GlacialHydrologySystem.markActiveNanos(hydrology, macroMinX, macroMinZ, profile, activeNanos);
			anyActiveNano = true;
		}

		if (!anyActiveNano && glacierCellCount == 0 && hydrology.isEmpty()) {
			return SiaGlacierField.EMPTY;
		}

		long postNanos = System.nanoTime() - tPostStart;
		long elapsed = System.nanoTime() - startNanos;
		return new SiaGlacierField(
				macroX, macroZ, profile, seed, coreCells, storeSide,
				outBed, outIceH, surfPadSide, outSurfPad, outLakeW, outImpoundedW, outCalving, outCliffBack, outProglacial, proglacialPadSide, outProglacialPad, outRockDist, outFlowX, outFlowZ,
				outZone, outStrain, outMoraine, outSnoutMoraine,
				outCollisionInt, outCollisionSide,
				activeNanos, hydrology,
				glacierCellCount, firnCellCount, tongueCellCount, calvingCellCount, moraineCellCount, impoundedCellCount, collisionCellCount,
				maxThick, maxTopY,
				samplePeakX, samplePeakY, samplePeakZ,
				sampleCliffX, sampleCliffY, sampleCliffZ,
				sampleImpoundX, sampleImpoundY, sampleImpoundZ,
				sampleCollisionX, sampleCollisionY, sampleCollisionZ,
				elapsed,
				sampleNanos, setupNanos, siaLoopNanos, impoundNanos, postNanos
		);
	}
}
