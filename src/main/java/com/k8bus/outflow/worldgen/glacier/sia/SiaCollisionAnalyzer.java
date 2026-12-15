package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Wygładzanie wektorowego pola kierunków spływu lodu oraz generowanie zróżnicowanych,
 * poszarpanych skupisk płaskowyżów lodowcowych na płaskich polach lodowców SIA.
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
		for (int pass = 0; pass < 1; pass++) {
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

	private record PlateauLobe(
			float cx, float cz, float rx, float rz, float cosT, float sinT,
			float bend, float sBend, float crossBend, float targetY,
			float phaseA, float phaseB, float phaseC,
			float jaggedAmp, long priorityHash
	) {
	}

	/**
	 * Zastępuje wykrywanie zderzeń deterministycznym systemem zgrupowanych, silnie zróżnicowanych
	 * i poszarpanych płaskowyżów lodowych (od małych wysokich wież po rozległe szerokie stoły)
	 * z klifem z każdej strony i płaską śnieżną koroną.
	 */
	static void computeGlacierCollisions(
			long worldSeed,
			int originCellX,
			int originCellZ,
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

		final int CLUSTER_CELL = 22;
		int minLatX = Math.floorDiv(originCellX, CLUSTER_CELL) - 1;
		int maxLatX = Math.floorDiv(originCellX + w - 1, CLUSTER_CELL) + 1;
		int minLatZ = Math.floorDiv(originCellZ, CLUSTER_CELL) - 1;
		int maxLatZ = Math.floorDiv(originCellZ + h - 1, CLUSTER_CELL) + 1;

		ArrayList<PlateauLobe> allLobes = new ArrayList<>();
		for (int cz = minLatZ; cz <= maxLatZ; cz++) {
			for (int cx = minLatX; cx <= maxLatX; cx++) {
				long cellHash = WorldgenMath.mix64(worldSeed ^ (cx * 0x9E3779B97F4A7C15L) ^ (cz * 0xBF58476D1CE4E5B9L) ^ 0x51A91A73AL);
				// Umiarkowane występowanie skupisk (~34% na rzadszej siatce 22x22), by nie zagęszczać całego lodowca
				if (Math.abs((cellHash >>> 8) % 100L) >= 34L) {
					continue;
				}
				float anchorWx = cx * CLUSTER_CELL + 4.0f + unit(cellHash >>> 16, 8) * 14.0f;
				float anchorWz = cz * CLUSTER_CELL + 4.0f + unit(cellHash >>> 24, 8) * 14.0f;
				float ax = anchorWx - originCellX;
				float az = anchorWz - originCellZ;
				if (ax < 12.0f || ax >= w - 12.0f || az < 12.0f || az >= h - 12.0f) {
					continue;
				}
				if (Float.isNaN(sampleFlatGlacierPatchMaxSurf(
						surf, ice, slopeArr, waterDistHalf, impoundedWaterFull, calvingFull,
						w, h, Math.round(ax), Math.round(az), 2, 0.41f, 7.0f))) {
					continue;
				}

				float vx = WorldgenMath.sampleBilinearGrid(flowXFull, w, h, ax, az);
				float vz = WorldgenMath.sampleBilinearGrid(flowZFull, w, h, ax, az);
				float vLen = WorldgenMath.fastHypot(vx, vz);
				float baseAngle = vLen > 0.12f
						? (float) Math.atan2(vz, vx)
						: unit(cellHash >>> 32, 10) * (float) (Math.PI * 2.0);

				int archetype = (int) (Math.abs(cellHash >>> 42) % 100L);
				int lobeCount = 3 + (int) (Math.abs(cellHash >>> 50) % 7L); // 3..9 płaskowyżów w skupisku

				ArrayList<PlateauLobe> localLobes = new ArrayList<>(lobeCount);
				int maxAttempts = lobeCount * 5;
				for (int attempt = 0; attempt < maxAttempts && localLobes.size() < lobeCount; attempt++) {
					long lh = WorldgenMath.mix64(cellHash ^ (attempt * 0x94D049BB133111EBL));
					int idxInCluster = localLobes.size();

					float rx;
					float rz;
					float cliffH;
					float jaggedAmp;
					if (archetype < 30) {
						if (idxInCluster == 0) {
							rx = 6.2f + unit(lh >>> 4, 8) * 4.5f;  // duży szeroki stół (50..86b)
							rz = 4.4f + unit(lh >>> 12, 8) * 3.6f;
							cliffH = 6.0f + unit(lh >>> 20, 8) * 5.2f;
							jaggedAmp = 0.22f + unit(lh >>> 28, 6) * 0.14f;
						} else {
							rx = 1.25f + unit(lh >>> 4, 8) * 1.65f; // mały satelita (10..23b)
							rz = 1.15f + unit(lh >>> 12, 8) * 1.45f;
							cliffH = 7.5f + unit(lh >>> 20, 8) * 7.2f; // wysoki (7.5..14.7b)
							jaggedAmp = 0.24f + unit(lh >>> 28, 6) * 0.14f;
						}
					} else if (archetype < 50) {
						if (idxInCluster < 2) {
							boolean elongated = ((lh >>> 34) & 1L) != 0L;
							rx = elongated
									? (5.5f + unit(lh >>> 4, 8) * 4.8f)
									: (4.6f + unit(lh >>> 4, 8) * 3.8f);
							rz = elongated
									? (3.0f + unit(lh >>> 12, 8) * 2.2f)
									: (3.8f + unit(lh >>> 12, 8) * 3.0f);
							cliffH = 5.5f + unit(lh >>> 20, 8) * 7.5f;
						} else {
							rx = 1.25f + unit(lh >>> 4, 8) * 1.55f;
							rz = 1.15f + unit(lh >>> 12, 8) * 1.45f;
							cliffH = 7.2f + unit(lh >>> 20, 8) * 7.3f;
						}
						jaggedAmp = 0.22f + unit(lh >>> 28, 6) * 0.14f;
					} else if (archetype < 85) {
						// Gęsto rozrzucone małe i wysokie mini-płaskowyże obok siebie
						rx = 1.25f + unit(lh >>> 4, 8) * 1.75f; // 10..24b
						rz = 1.15f + unit(lh >>> 12, 8) * 1.65f;
						cliffH = 6.2f + unit(lh >>> 20, 8) * 8.8f; // 6.2..15.0b!
						jaggedAmp = 0.24f + unit(lh >>> 28, 6) * 0.16f;
					} else {
						float sizeRoll = unit(lh >>> 2, 8);
						if (sizeRoll < 0.56f) {
							rx = 1.25f + unit(lh >>> 4, 8) * 1.65f;
							rz = 1.15f + unit(lh >>> 12, 8) * 1.55f;
							cliffH = 6.8f + unit(lh >>> 20, 8) * 8.0f;
						} else if (sizeRoll < 0.84f) {
							rx = 3.2f + unit(lh >>> 4, 8) * 2.6f;
							rz = 2.4f + unit(lh >>> 12, 8) * 2.2f;
							cliffH = 5.8f + unit(lh >>> 20, 8) * 7.2f;
						} else {
							rx = 6.0f + unit(lh >>> 4, 8) * 4.4f;
							rz = 3.8f + unit(lh >>> 12, 8) * 3.4f;
							cliffH = 6.0f + unit(lh >>> 20, 8) * 6.8f;
						}
						jaggedAmp = 0.22f + unit(lh >>> 28, 6) * 0.16f;
					}

					float spreadMax = (archetype >= 50 && archetype < 85) ? 14.5f : 18.5f;
					float relAng = baseAngle + unit(lh >>> 36, 10) * (float) (Math.PI * 2.0);
					float distFromAnchor = idxInCluster == 0
							? unit(lh >>> 46, 8) * 2.5f
							: (2.8f + (float) Math.sqrt(unit(lh >>> 46, 8)) * spreadMax);
					float lx = ax + (float) Math.cos(relAng) * distFromAnchor;
					float lz = az + (float) Math.sin(relAng) * distFromAnchor;
					float maxExtent = Math.max(rx, rz) * 1.45f;
					if (lx < maxExtent + 4.0f || lx >= w - maxExtent - 4.0f
							|| lz < maxExtent + 4.0f || lz >= h - maxExtent - 4.0f) {
						continue;
					}

					float lobeAngle = baseAngle + (unit(lh >>> 54, 8) - 0.5f) * (float) Math.PI;
					float cosT = (float) Math.cos(lobeAngle);
					float sinT = (float) Math.sin(lobeAngle);

					boolean overlapsSibling = false;
					for (int s = 0; s < localLobes.size(); s++) {
						if (lobesTooClose(lx, lz, rx, rz, cosT, sinT, localLobes.get(s))) {
							overlapsSibling = true;
							break;
						}
					}
					if (overlapsSibling) {
						continue;
					}

					float bend = (unit(lh >>> 10, 6) - 0.5f) * 1.95f;
					float sBend = (unit(lh >>> 14, 6) - 0.5f) * 1.65f;
					float crossBend = (unit(lh >>> 22, 6) - 0.5f) * 1.45f;
					float phaseA = unit(lh >>> 16, 8) * (float) (Math.PI * 2.0);
					float phaseB = unit(lh >>> 24, 8) * (float) (Math.PI * 2.0);
					float phaseC = unit(lh >>> 40, 8) * (float) (Math.PI * 2.0);
					float targetY = validateLobeAndComputeTargetY(
							worldSeed, originCellX, originCellZ,
							surf, ice, slopeArr, waterDistHalf, impoundedWaterFull, calvingFull,
							w, h, lx, lz, rx, rz, cosT, sinT, bend, sBend, crossBend,
							phaseA, phaseB, phaseC, jaggedAmp, cliffH
					);
					if (Float.isNaN(targetY)) {
						continue;
					}
					localLobes.add(new PlateauLobe(
							lx, lz, rx, rz, cosT, sinT, bend, sBend, crossBend, targetY,
							phaseA, phaseB, phaseC, jaggedAmp, lh ^ cellHash
					));
				}
				allLobes.addAll(localLobes);
			}
		}

		if (allLobes.isEmpty()) {
			return;
		}

		int lobeCount = allLobes.size();
		boolean[] activeLobe = new boolean[lobeCount];
		Arrays.fill(activeLobe, true);
		for (int i = 0; i < lobeCount; i++) {
			if (!activeLobe[i]) continue;
			PlateauLobe a = allLobes.get(i);
			for (int j = i + 1; j < lobeCount; j++) {
				if (!activeLobe[j]) continue;
				PlateauLobe b = allLobes.get(j);
				if (lobesTooClose(a.cx, a.cz, a.rx, a.rz, a.cosT, a.sinT, b)) {
					if (Long.compareUnsigned(a.priorityHash, b.priorityHash) >= 0) {
						activeLobe[j] = false;
					} else {
						activeLobe[i] = false;
						break;
					}
				}
			}
		}

		float[] bestPriority = new float[area];
		float[] clusterInt = new float[area];
		float[] clusterSide = new float[area];
		boolean[] hasClusterSide = new boolean[area];

		for (int li = 0; li < lobeCount; li++) {
			if (!activeLobe[li]) continue;
			PlateauLobe lobe = allLobes.get(li);
			float maxR = Math.max(lobe.rx, lobe.rz) * 2.25f + 4.0f;
			float meanR = 0.5f * (lobe.rx + lobe.rz);
			int x0 = Math.max(3, (int) Math.floor(lobe.cx - maxR));
			int x1 = Math.min(w - 4, (int) Math.ceil(lobe.cx + maxR));
			int z0 = Math.max(3, (int) Math.floor(lobe.cz - maxR));
			int z1 = Math.min(h - 4, (int) Math.ceil(lobe.cz + maxR));

			for (int z = z0; z <= z1; z++) {
				float dz = z - lobe.cz;
				int row = z * w;
				for (int x = x0; x <= x1; x++) {
					int idx = row + x;
					float dx = x - lobe.cx;
					float rNorm = evalLobeRNorm(
							worldSeed, originCellX + x, originCellZ + z,
							dx, dz, lobe.rx, lobe.rz, lobe.cosT, lobe.sinT,
							lobe.bend, lobe.sBend, lobe.crossBend,
							lobe.phaseA, lobe.phaseB, lobe.phaseC, lobe.jaggedAmp
					);
					if (rNorm > 2.15f) {
						continue;
					}
					float insideDist = (1.0f - rNorm) * meanR;
					float cliffSide = WorldgenMath.clamp(insideDist * 0.65f, -1.0f, 1.0f);
					float liftBlocks = Math.max(5.5f, lobe.targetY - surf[idx]);
					float outerFade = rNorm <= 1.85f ? 1.0f : (float) WorldgenMath.smoothstep(2.15, 1.85, rNorm);
					float lobeInt = WorldgenMath.clamp(liftBlocks / 17.5f, 0.0f, 1.0f) * outerFade;

					float priority = insideDist > -0.35f
							? (1.0f + liftBlocks)
							: Math.max(0.01f, 0.9f + insideDist * 0.35f);
					if (priority > bestPriority[idx]) {
						bestPriority[idx] = priority;
						clusterInt[idx] = lobeInt;
						clusterSide[idx] = cliffSide;
						hasClusterSide[idx] = true;
					}
				}
			}
		}

		for (int i = 0; i < area; i++) {
			if (hasClusterSide[i]) {
				outSide[i] = clusterSide[i];
				if (clusterInt[i] > 0.005f) {
					outIntensity[i] = clusterInt[i];
				}
			}
		}
	}

	private static boolean lobesTooClose(
			float ax, float az, float arx, float arz, float acos, float asin, PlateauLobe b
	) {
		float dx = b.cx - ax;
		float dz = b.cz - az;
		float dist = WorldgenMath.fastHypot(dx, dz);
		if (dist < 0.01f) {
			return true;
		}
		float nx = dx / dist;
		float nz = dz / dist;
		float ua = nx * acos + nz * asin;
		float va = -nx * asin + nz * acos;
		float extA = WorldgenMath.fastHypot(ua * arx, va * arz);
		float ub = nx * b.cosT + nz * b.sinT;
		float vb = -nx * b.sinT + nz * b.cosT;
		float extB = WorldgenMath.fastHypot(ub * b.rx, vb * b.rz);
		return dist < (extA + extB) * 1.24f + 1.8f;
	}

	private static float evalLobeRNorm(
			long worldSeed, int worldWx, int worldWz,
			float dx, float dz, float rx, float rz, float cosT, float sinT,
			float bend, float sBend, float crossBend,
			float phaseA, float phaseB, float phaseC, float jaggedAmp
	) {
		float meanR = 0.5f * (rx + rz);
		float warpAmp = meanR * 0.34f;
		float wDx = dx + (float) (WorldgenMath.fbm2D(worldWx * 0.085, worldWz * 0.085, worldSeed ^ 0xA1E3B5C7L, 2) - 0.5) * 2.0f * warpAmp;
		float wDz = dz + (float) (WorldgenMath.fbm2D(worldWx * 0.085, worldWz * 0.085, worldSeed ^ 0x4D9F2E13L, 2) - 0.5) * 2.0f * warpAmp;
		float u = wDx * cosT + wDz * sinT;
		float v = -wDx * sinT + wDz * cosT;
		float uNorm = u / Math.max(1.5f, rx);
		float vNorm = v / Math.max(1.5f, rz);
		float uWarped = u + bend * (vNorm * vNorm - 0.35f) * rx * 0.72f
				+ sBend * (float) WorldgenMath.fastSin(vNorm * 2.6 + phaseA) * rx * 0.45f;
		float vWarped = v + crossBend * (float) WorldgenMath.fastSin(uNorm * 2.4 + phaseB) * rz * 0.45f;
		double phi = Math.atan2(vWarped, uWarped);
		double ridge = WorldgenMath.sampleVoronoiRidge(worldWx * 0.13, worldWz * 0.13, worldSeed ^ 0x4A99ED7BL);
		float ridgeBay = (float) WorldgenMath.smoothstep(0.32, 0.0, ridge) * 0.22f;
		float angularJag = 0.16f * (float) WorldgenMath.fastSin(2.0 * phi + phaseA)
				+ 0.14f * (float) WorldgenMath.fastCos(3.0 * phi + phaseB)
				+ 0.10f * (float) WorldgenMath.fastSin(4.0 * phi - phaseC)
				+ 0.09f * (float) WorldgenMath.fastSin(5.0 * phi + phaseC)
				+ 0.06f * (float) WorldgenMath.fastCos(7.0 * phi - phaseA);
		float wobble = WorldgenMath.clamp(angularJag * (jaggedAmp / 0.26f) + ridgeBay - 0.06f, -0.44f, 0.46f);
		return WorldgenMath.fastHypot(uWarped / rx, vWarped / rz) + wobble;
	}

	/**
	 * Weryfikuje cały obwód płaskowyżu (brak skał, drzew, jezior oraz stromości) i wyznacza wysokość korony
	 * tak, by z każdej strony (360°) ściana klifu miała co najmniej 5.5 bloku wysokości, a góra była płaska.
	 */
	private static float validateLobeAndComputeTargetY(
			long worldSeed, int originCellX, int originCellZ,
			float[] surf, float[] ice, float[] slopeArr,
			byte[] waterDistHalf, short[] impoundedWaterFull, byte[] calvingFull,
			int w, int h, float cx, float cz, float rx, float rz, float cosT, float sinT,
			float bend, float sBend, float crossBend,
			float phaseA, float phaseB, float phaseC, float jaggedAmp, float cliffH
	) {
		float maxR = Math.max(rx, rz) * 1.62f + 2.0f;
		int x0 = (int) Math.floor(cx - maxR);
		int x1 = (int) Math.ceil(cx + maxR);
		int z0 = (int) Math.floor(cz - maxR);
		int z1 = (int) Math.ceil(cz + maxR);
		if (x0 < 3 || x1 >= w - 3 || z0 < 3 || z1 >= h - 3) {
			return Float.NaN;
		}
		float minS = Float.POSITIVE_INFINITY;
		float maxS = Float.NEGATIVE_INFINITY;
		float sumSlope = 0.0f;
		int count = 0;
		for (int z = z0; z <= z1; z++) {
			float dz = z - cz;
			int row = z * w;
			for (int x = x0; x <= x1; x++) {
				float dx = x - cx;
				float rNorm = evalLobeRNorm(
						worldSeed, originCellX + x, originCellZ + z,
						dx, dz, rx, rz, cosT, sinT, bend, sBend, crossBend,
						phaseA, phaseB, phaseC, jaggedAmp
				);
				if (rNorm > 1.25f) {
					continue;
				}
				int idx = row + x;
				if (ice[idx] < 3.0f || waterDistHalf[idx] < 3
						|| impoundedWaterFull[idx] != SiaGlacierConfig.UNSET_LAKE || calvingFull[idx] >= 25) {
					return Float.NaN;
				}
				if (rNorm <= 1.10f) {
					float s = surf[idx];
					if (s < minS) minS = s;
					if (s > maxS) maxS = s;
					sumSlope += slopeArr[idx];
					count++;
				}
			}
		}
		if (count == 0) return Float.NaN;
		float spread = maxS - minS;
		if ((sumSlope / count) > 0.42f || spread > 8.5f) {
			return Float.NaN;
		}
		float minCliffOnHighSide = 5.5f;
		float cappedCliff = Math.max(minCliffOnHighSide, Math.min(cliffH, 16.5f - spread));
		return maxS + cappedCliff;
	}

	private static float sampleFlatGlacierPatchMaxSurf(
			float[] surf,
			float[] ice,
			float[] slopeArr,
			byte[] waterDistHalf,
			short[] impoundedWaterFull,
			byte[] calvingFull,
			int w,
			int h,
			int cx,
			int cz,
			int r,
			float maxAvgSlope,
			float maxSurfSpread
	) {
		float minS = Float.POSITIVE_INFINITY;
		float maxS = Float.NEGATIVE_INFINITY;
		float sumSlope = 0.0f;
		int count = 0;
		for (int dz = -r; dz <= r; dz++) {
			int z = cz + dz;
			if (z < 2 || z >= h - 2) return Float.NaN;
			int row = z * w;
			for (int dx = -r; dx <= r; dx++) {
				if (dx * dx + dz * dz > r * r + 1) continue;
				int x = cx + dx;
				if (x < 2 || x >= w - 2) return Float.NaN;
				int idx = row + x;
				if (ice[idx] < 3.4f || waterDistHalf[idx] < 4
						|| impoundedWaterFull[idx] != SiaGlacierConfig.UNSET_LAKE || calvingFull[idx] >= 25) {
					return Float.NaN;
				}
				float s = surf[idx];
				if (s < minS) minS = s;
				if (s > maxS) maxS = s;
				sumSlope += slopeArr[idx];
				count++;
			}
		}
		if (count == 0 || (sumSlope / count) > maxAvgSlope || (maxS - minS) > maxSurfSpread) {
			return Float.NaN;
		}
		return maxS;
	}

	private static float unit(long shiftedHash, int bits) {
		long mask = (1L << bits) - 1L;
		return (shiftedHash & mask) / (float) mask;
	}
}
