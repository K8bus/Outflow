package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;

/**
 * Wygładzanie wektorowego pola kierunków spływu lodu oraz izotropowa analiza kolizji
 * i sutur nasunięcia dwóch zderzających się lodowców dolinnych.
 */
final class SiaCollisionAnalyzer {
	private SiaCollisionAnalyzer() {
	}

	/**
	 * Wygładza wektorowe pole kierunków spływu lodu ({@code vx}, {@code vz}) w dwóch przebiegach
	 * z ponowną normalizacją długości wektora w każdej komórce pokrytej lodem.
	 */
	static void smoothFlowField(float[] vx, float[] vz, float[] ice, int w, int h) {
		int area = w * h;
		float[] tx = new float[area];
		float[] tz = new float[area];
		for (int pass = 0; pass < 2; pass++) {
			for (int z = 1; z < h - 1; z++) {
				int row = z * w;
				for (int x = 1; x < w - 1; x++) {
					int idx = row + x;
					if (ice[idx] <= 0.0f) continue;
					float sx = vx[idx] * 2.0f + vx[idx - 1] + vx[idx + 1] + vx[idx - w] + vx[idx + w];
					float sz = vz[idx] * 2.0f + vz[idx - 1] + vz[idx + 1] + vz[idx - w] + vz[idx + w];
					float len = WorldgenMath.fastHypot(sx, sz);
					if (len > 1.0e-4f) {
						tx[idx] = sx / len;
						tz[idx] = sz / len;
					} else {
						tx[idx] = vx[idx];
						tz[idx] = vz[idx];
					}
				}
			}
			System.arraycopy(tx, 0, vx, 0, area);
			System.arraycopy(tz, 0, vz, 0, area);
		}
	}

	/**
	 * Wykrywa zderzenia dwóch niezależnych lodowców pod dowolnym kątem ({@code 0°..180°}):
	 * zarówno podłużne sutury środkowe, jak i zderzenia skośne T oraz czołowe.
	 */
	static void computeGlacierCollisions(
			float[] bed,
			float[] surf,
			float[] ice,
			float[] flowXFull,
			float[] flowZFull,
			float[] slopeArr,
			short[] lakeW,
			short[] impoundedWaterFull,
			byte[] calvingFull,
			int seaLevel,
			int w,
			int h,
			float[] outIntensity,
			float[] outSide
	) {
		int area = w * h;
		final byte MAX_WATER_HALF = 12;
		byte[] waterDistHalf = new byte[area];
		for (int i = 0; i < area; i++) {
			boolean isOpenWater = (lakeW[i] != SiaGlacierConfig.UNSET_LAKE && bed[i] < lakeW[i])
					|| impoundedWaterFull[i] != SiaGlacierConfig.UNSET_LAKE
					|| bed[i] < seaLevel;
			waterDistHalf[i] = isOpenWater ? (byte) 0 : MAX_WATER_HALF;
		}
		for (int z = 0; z < h; z++) {
			int row = z * w;
			for (int x = 0; x < w; x++) {
				int idx = row + x;
				int d = waterDistHalf[idx];
				if (d == 0) continue;
				if (x > 0) d = Math.min(d, waterDistHalf[idx - 1] + 2);
				if (z > 0) {
					int up = idx - w;
					d = Math.min(d, waterDistHalf[up] + 2);
					if (x > 0) d = Math.min(d, waterDistHalf[up - 1] + 3);
					if (x + 1 < w) d = Math.min(d, waterDistHalf[up + 1] + 3);
				}
				waterDistHalf[idx] = (byte) d;
			}
		}
		for (int z = h - 1; z >= 0; z--) {
			int row = z * w;
			for (int x = w - 1; x >= 0; x--) {
				int idx = row + x;
				int d = waterDistHalf[idx];
				if (d == 0) continue;
				if (x + 1 < w) d = Math.min(d, waterDistHalf[idx + 1] + 2);
				if (z + 1 < h) {
					int dn = idx + w;
					d = Math.min(d, waterDistHalf[dn] + 2);
					if (x + 1 < w) d = Math.min(d, waterDistHalf[dn + 1] + 3);
					if (x > 0) d = Math.min(d, waterDistHalf[dn - 1] + 3);
				}
				waterDistHalf[idx] = (byte) d;
			}
		}

		float[] fvx = new float[area];
		float[] fvz = new float[area];
		for (int z = 1; z < h - 1; z++) {
			int row = z * w;
			for (int x = 1; x < w - 1; x++) {
				int idx = row + x;
				if (ice[idx] <= 1.5f || waterDistHalf[idx] == 0) continue;
				float cw = 2.0f * (float) WorldgenMath.smoothstep(1.5, 7.5, ice[idx]);
				float sx = flowXFull[idx] * cw;
				float sz = flowZFull[idx] * cw;
				for (int d = 0; d < 8; d++) {
					int nIdx = idx + SiaGlacierConfig.DZ8[d] * w + SiaGlacierConfig.DX8[d];
					if (ice[nIdx] <= 1.5f || waterDistHalf[nIdx] == 0) continue;
					float wt = (d < 4 ? 1.0f : 0.5f) * (float) WorldgenMath.smoothstep(1.5, 7.5, ice[nIdx]);
					sx += flowXFull[nIdx] * wt;
					sz += flowZFull[nIdx] * wt;
				}
				float len = WorldgenMath.fastHypot(sx, sz);
				if (len > 1.0e-4f) {
					fvx[idx] = sx / len;
					fvz[idx] = sz / len;
				}
			}
		}

		float[] seamVx = new float[area];
		float[] seamVz = new float[area];
		final int maxSteps = w > 140 ? 18 : 15;
		final float probeR = 2.25f;
		final float initSpan = 2.0f * probeR;
		final float[] axisUx = {1.0f, 0.0f, 0.70710678f, 0.70710678f};
		final float[] axisUz = {0.0f, 1.0f, 0.70710678f, -0.70710678f};

		for (int z = 3; z < h - 3; z++) {
			int row = z * w;
			for (int x = 3; x < w - 3; x++) {
				int idx = row + x;
				float iceC = ice[idx];
				if (iceC <= 4.5f || waterDistHalf[idx] == 0 || calvingFull[idx] >= 95) continue;
				if (slopeArr[idx] >= 0.72f) continue;
				int wdC = waterDistHalf[idx];
				float valleySlopeGate = 1.0f - (float) WorldgenMath.smoothstep(0.45, 0.72, slopeArr[idx]);

				float sumVx = 0.0f;
				float sumVz = 0.0f;
				for (int a = 0; a < 4; a++) {
					float ax = axisUx[a];
					float az = axisUz[a];
					float lx = x - ax * probeR;
					float lz = z - az * probeR;
					float rx = x + ax * probeR;
					float rz = z + az * probeR;
					if (lx < 1.0f || lx >= w - 2.0f || lz < 1.0f || lz >= h - 2.0f
							|| rx < 1.0f || rx >= w - 2.0f || rz < 1.0f || rz >= h - 2.0f) {
						continue;
					}

					int lIdx0 = Math.round(lz) * w + Math.round(lx);
					int rIdx0 = Math.round(rz) * w + Math.round(rx);
					if (waterDistHalf[lIdx0] == 0 || waterDistHalf[rIdx0] == 0) continue;
					float iceL0 = WorldgenMath.sampleBilinearGrid(ice, w, h, lx, lz);
					float iceR0 = WorldgenMath.sampleBilinearGrid(ice, w, h, rx, rz);
					if (iceL0 <= 4.0f || iceR0 <= 4.0f) continue;

					float vxL0 = WorldgenMath.sampleBilinearGrid(fvx, w, h, lx, lz);
					float vzL0 = WorldgenMath.sampleBilinearGrid(fvz, w, h, lx, lz);
					float vxR0 = WorldgenMath.sampleBilinearGrid(fvx, w, h, rx, rz);
					float vzR0 = WorldgenMath.sampleBilinearGrid(fvz, w, h, rx, rz);
					float lenL0 = WorldgenMath.fastHypot(vxL0, vzL0);
					float lenR0 = WorldgenMath.fastHypot(vxR0, vzR0);
					float surfL0 = WorldgenMath.sampleBilinearGrid(surf, w, h, lx, lz);
					float surfR0 = WorldgenMath.sampleBilinearGrid(surf, w, h, rx, rz);

					boolean aliveL = true;
					boolean aliveR = true;
					int stepsL = 0;
					int stepsR = 0;
					float sumSurfL = 0.0f;
					float sumSurfR = 0.0f;
					float sumIceL = 0.0f;
					float sumIceR = 0.0f;
					float lastIceL = iceL0;
					float lastIceR = iceR0;
					float lastSurfL = surfL0;
					float lastSurfR = surfR0;
					float lastBedL = WorldgenMath.sampleBilinearGrid(bed, w, h, lx, lz);
					float lastBedR = WorldgenMath.sampleBilinearGrid(bed, w, h, rx, rz);
					float divideAccum = 0.0f;
					float waterBetweenSteps = 0.0f;

					for (int step = 1; step <= maxSteps; step++) {
						if (aliveL) {
							float vxL = WorldgenMath.sampleBilinearGrid(fvx, w, h, lx, lz);
							float vzL = WorldgenMath.sampleBilinearGrid(fvz, w, h, lx, lz);
							float vLenL = WorldgenMath.fastHypot(vxL, vzL);
							if (vLenL < 0.18f) {
								aliveL = false;
							} else {
								float nlx = lx - vxL / vLenL;
								float nlz = lz - vzL / vLenL;
								if (nlx < 1.0f || nlx >= w - 2.0f || nlz < 1.0f || nlz >= h - 2.0f) {
									aliveL = false;
								} else {
									int nIdx = Math.round(nlz) * w + Math.round(nlx);
									float nIce = WorldgenMath.sampleBilinearGrid(ice, w, h, nlx, nlz);
									if (waterDistHalf[nIdx] == 0 || nIce < 2.8f) {
										aliveL = false;
									} else {
										lx = nlx;
										lz = nlz;
										stepsL++;
										lastIceL = nIce;
										lastBedL = WorldgenMath.sampleBilinearGrid(bed, w, h, lx, lz);
										lastSurfL = WorldgenMath.sampleBilinearGrid(surf, w, h, lx, lz);
										sumSurfL += lastSurfL;
										sumIceL += nIce;
									}
								}
							}
						}
						if (aliveR) {
							float vxR = WorldgenMath.sampleBilinearGrid(fvx, w, h, rx, rz);
							float vzR = WorldgenMath.sampleBilinearGrid(fvz, w, h, rx, rz);
							float vLenR = WorldgenMath.fastHypot(vxR, vzR);
							if (vLenR < 0.18f) {
								aliveR = false;
							} else {
								float nrx = rx - vxR / vLenR;
								float nrz = rz - vzR / vLenR;
								if (nrx < 1.0f || nrx >= w - 2.0f || nrz < 1.0f || nrz >= h - 2.0f) {
									aliveR = false;
								} else {
									int nIdx = Math.round(nrz) * w + Math.round(nrx);
									float nIce = WorldgenMath.sampleBilinearGrid(ice, w, h, nrx, nrz);
									if (waterDistHalf[nIdx] == 0 || nIce < 2.8f) {
										aliveR = false;
									} else {
										rx = nrx;
										rz = nrz;
										stepsR++;
										lastIceR = nIce;
										lastBedR = WorldgenMath.sampleBilinearGrid(bed, w, h, rx, rz);
										lastSurfR = WorldgenMath.sampleBilinearGrid(surf, w, h, rx, rz);
										sumSurfR += lastSurfR;
										sumIceR += nIce;
									}
								}
							}
						}
						if (!aliveL && !aliveR) {
							break;
						}
						if (step >= 2) {
							boolean hitWater = false;
							float bestDiv = 0.0f;
							float minSideIce = Math.max(1.0f, Math.min(lastIceL, lastIceR));
							float maxSideBed = Math.max(lastBedL, lastBedR);
							for (int s = 1; s <= 3; s++) {
								float u = s * 0.25f;
								float mx = lx + (rx - lx) * u;
								float mz = lz + (rz - lz) * u;
								int mIdx = Math.round(mz) * w + Math.round(mx);
								if (waterDistHalf[mIdx] == 0) {
									hitWater = true;
									break;
								}
								float mIce = WorldgenMath.sampleBilinearGrid(ice, w, h, mx, mz);
								float rockDiv = (float) WorldgenMath.smoothstep(3.5, 0.5, mIce);
								float mBed = WorldgenMath.sampleBilinearGrid(bed, w, h, mx, mz);
								float bedRidge = mBed - maxSideBed;
								float ridgeDiv = (bedRidge > 5.5f && mIce < minSideIce * 0.68f)
										? (float) (WorldgenMath.smoothstep(5.5, 14.0, bedRidge) * WorldgenMath.smoothstep(0.68, 0.28, mIce / minSideIce))
										: 0.0f;
								float dVal = Math.max(rockDiv, ridgeDiv);
								if (dVal > bestDiv) {
									bestDiv = dVal;
								}
							}
							if (hitWater) {
								waterBetweenSteps += 1.0f;
							} else {
								divideAccum += bestDiv;
							}
						}
					}

					if (stepsL < 5 || stepsR < 5) continue;
					float endDist = WorldgenMath.fastHypot(rx - lx, rz - lz);
					if (endDist <= initSpan + 1.5f) continue;

					float avgIceL = sumIceL / stepsL;
					float avgIceR = sumIceR / stepsR;
					float iceStartGate = (float) WorldgenMath.smoothstep(4.5, 9.5, Math.min(iceC, Math.min(iceL0, iceR0)));
					float iceUpGate = (float) WorldgenMath.smoothstep(4.5, 9.5, Math.min(avgIceL, avgIceR));
					float noWaterDivGate = 1.0f - (float) WorldgenMath.smoothstep(0.5, 2.5, waterBetweenSteps);
					float domL = (sumSurfL / stepsL) + avgIceL * 0.55f;
					float domR = (sumSurfR / stepsR) + avgIceR * 0.55f;
					float rawDomDiff = domR - domL;

					float spurScore = 0.0f;
					if (divideAccum > 1.5f) {
						float divideGate = (float) WorldgenMath.smoothstep(1.5, 4.8, divideAccum);
						float sepGate = (float) WorldgenMath.smoothstep(initSpan + 1.5, initSpan + 6.5, endDist);
						spurScore = iceStartGate * iceUpGate * divideGate * noWaterDivGate * sepGate * valleySlopeGate;
					}

					float headOnScore = 0.0f;
					if (wdC >= 10 && stepsL >= 6 && stepsR >= 6 && lenL0 > 0.25f && lenR0 > 0.25f
							&& endDist > initSpan + 6.0f && Math.abs(rawDomDiff) > 3.5f) {
						float uxL = vxL0 / lenL0;
						float uzL = vzL0 / lenL0;
						float uxR = vxR0 / lenR0;
						float uzR = vzR0 / lenR0;
						float pushL = (uxL * ax + uzL * az);
						float pushR = -(uxR * ax + uzR * az);
						float dotLR = uxL * uxR + uzL * uzR;
						float dropL = lastSurfL - surfL0;
						float dropR = lastSurfR - surfR0;
						if (pushL > 0.30f && pushR > 0.30f && dotLR < 0.25f && dropL > 2.5f && dropR > 2.5f) {
							float pGate = (float) WorldgenMath.smoothstep(0.30, 0.65, pushL)
									* (float) WorldgenMath.smoothstep(0.30, 0.65, pushR);
							float angGate = (float) WorldgenMath.smoothstep(0.25, -0.35, dotLR);
							float farSepGate = (float) WorldgenMath.smoothstep(initSpan + 6.0, initSpan + 13.0, endDist);
							float dropGate = (float) WorldgenMath.smoothstep(2.5, 8.0, Math.min(dropL, dropR));
							float asymGate = (float) WorldgenMath.smoothstep(3.5, 14.0, Math.abs(rawDomDiff));
							float waterBufGate = (float) WorldgenMath.smoothstep(10.0, 12.0, wdC);
							headOnScore = iceStartGate * iceUpGate * noWaterDivGate * valleySlopeGate
									* pGate * angGate * farSepGate * dropGate * asymGate * waterBufGate;
						}
					}

					float score = Math.max(spurScore, headOnScore);
					if (score <= 1.0e-4f) continue;

					float domDiff = rawDomDiff + ((rx - lx) * 0.08f + (rz - lz) * 0.055f);
					float dirStrength = (float) Math.tanh(domDiff / 2.2);
					sumVx += ax * dirStrength * score;
					sumVz += az * dirStrength * score;
				}
				seamVx[idx] = sumVx;
				seamVz[idx] = sumVz;
			}
		}

		float[] tmpX = new float[area];
		float[] tmpZ = new float[area];
		for (int pass = 0; pass < 2; pass++) {
			Arrays.fill(tmpX, 0.0f);
			Arrays.fill(tmpZ, 0.0f);
			for (int z = 1; z < h - 1; z++) {
				int row = z * w;
				for (int x = 1; x < w - 1; x++) {
					int idx = row + x;
					float sx = seamVx[idx] * 2.0f;
					float sz = seamVz[idx] * 2.0f;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + SiaGlacierConfig.DZ8[d] * w + SiaGlacierConfig.DX8[d];
						float wt = d < 4 ? 1.0f : 0.5f;
						sx += seamVx[nIdx] * wt;
						sz += seamVz[nIdx] * wt;
					}
					tmpX[idx] = sx * 0.125f;
					tmpZ[idx] = sz * 0.125f;
				}
			}
			System.arraycopy(tmpX, 0, seamVx, 0, area);
			System.arraycopy(tmpZ, 0, seamVz, 0, area);
		}

		float[] seamMag = new float[area];
		float[] seamNx = new float[area];
		float[] seamNz = new float[area];
		for (int i = 0; i < area; i++) {
			float len = WorldgenMath.fastHypot(seamVx[i], seamVz[i]);
			if (len > 0.28f) {
				float mag = (float) WorldgenMath.smoothstep(0.28, 1.15, len);
				if (mag > 1.0e-4f) {
					seamMag[i] = mag;
					seamNx[i] = seamVx[i] / len;
					seamNz[i] = seamVz[i] / len;
				}
			}
		}

		float[] maxIntArr = new float[area];
		float[] sumSideArr = new float[area];
		float[] sumAbsSideArr = new float[area];
		float[] sumWArr = new float[area];
		final int propR = 5;
		final int propR2Max = 27;
		for (int sz = 0; sz < h; sz++) {
			int sRow = sz * w;
			for (int sx = 0; sx < w; sx++) {
				int sIdx = sRow + sx;
				float sc = seamMag[sIdx];
				if (sc <= 0.001f) continue;
				float snx = seamNx[sIdx];
				float snz = seamNz[sIdx];
				float scIce = sc * (float) WorldgenMath.smoothstep(4.5, 10.5, ice[sIdx]);
				int zMin = Math.max(propR, sz - propR);
				int zMax = Math.min(h - 1 - propR, sz + propR);
				int xMin = Math.max(propR, sx - propR);
				int xMax = Math.min(w - 1 - propR, sx + propR);
				for (int z = zMin; z <= zMax; z++) {
					int dz = z - sz;
					int dz2 = dz * dz;
					int row = z * w;
					for (int x = xMin; x <= xMax; x++) {
						int dx = x - sx;
						int d2 = dx * dx + dz2;
						if (d2 > propR2Max) continue;
						float dist = (float) Math.sqrt(d2);
						int idx = row + x;
						if (scIce > 0.0f) {
							float falloff = 1.0f - (float) WorldgenMath.smootherstep(1.45, 5.10, dist);
							float localInt = scIce * falloff;
							if (localInt > maxIntArr[idx]) {
								maxIntArr[idx] = localInt;
							}
						}
						float signedCells = dx * snx + dz * snz;
						float signedNorm = WorldgenMath.clamp(signedCells / 5.0f, -1.0f, 1.0f);
						float wt = sc * (float) Math.exp(-d2 * 0.42);
						sumSideArr[idx] += wt * signedNorm;
						sumAbsSideArr[idx] += wt * Math.abs(signedNorm);
						sumWArr[idx] += wt;
					}
				}
			}
		}
		for (int z = propR; z < h - propR; z++) {
			int row = z * w;
			for (int x = propR; x < w - propR; x++) {
				int idx = row + x;
				float sw = sumWArr[idx];
				if (sw <= 1.0e-5f) continue;
				float meanSigned = WorldgenMath.clamp(sumSideArr[idx] / sw, -1.0f, 1.0f);
				float meanAbs = sumAbsSideArr[idx] / sw;
				outSide[idx] = meanSigned;
				float maxInt = maxIntArr[idx];
				if (maxInt > 0.01f && waterDistHalf[idx] > 0 && impoundedWaterFull[idx] == SiaGlacierConfig.UNSET_LAKE) {
					float conflict = Math.max(0.0f, meanAbs - Math.abs(meanSigned));
					float conflictGate = 1.0f - (float) WorldgenMath.smootherstep(0.10, 0.34, conflict);
					float localIceGate = (float) WorldgenMath.smoothstep(4.5, 10.5, ice[idx]);
					float nonCalvingGate = 1.0f - (float) WorldgenMath.smoothstep(45.0, 95.0, calvingFull[idx]);
					float finalInt = WorldgenMath.clamp(maxInt * conflictGate * localIceGate * nonCalvingGate, 0.0f, 1.0f);
					if (finalInt > 0.01f) {
						outIntensity[idx] = finalInt;
					}
				}
			}
		}
	}
}
