package com.k8bus.outflow.worldgen.river.algebra;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.river.geometry.PolylineSimplifier;
import com.k8bus.outflow.worldgen.river.geometry.PolylineTerrainFitter;
import com.k8bus.outflow.worldgen.util.LongIntMap;
import com.k8bus.outflow.worldgen.util.MinDoubleHeap;
import java.util.Arrays;

/**
 * Trasowanie osi rzeki po rzeczywistym terenie 3D (krok 4b Vanilla / 8b Lithosphere):
 * kotwiczenie węzłów w lokalnym thalwegu, 8-spójny A* w korytarzu dolinowym między kotwicami
 * oraz zagęszczanie z dopasowaniem do korytarza Viterbiego i 1D profilem FastScape.
 */
public final class ValleyPathRouter {
	private ValleyPathRouter() {
	}

	private record SpanTrace(float[] x, float[] z, float[] w, float[] q, float[] s, boolean[] ocean, int len) {
	}

	/**
	 * Deterministycznie wyszukuje najniższy rzeczywisty punkt terenu 3D w obrębie komórki siatki Mega.
	 * Zwraca spakowane {@code (wx << 32) | (wz & 0xFFFFFFFFL)}.
	 */
	public static long snapCellToLocalThalweg(
			SolvedDrainageNetwork net,
			int node,
			FastHeightSampler heightSampler
	) {
		int baseX = Math.round(net.cellCenterX(node));
		int baseZ = Math.round(net.cellCenterZ(node));
		int step = Math.max(4, net.cellSize / 4);
		int bestX = baseX;
		int bestZ = baseZ;
		float bestScore = (heightSampler.sampleHeightQuantized(baseX, baseZ) - 1);
		for (int dz = -2; dz <= 2; dz++) {
			for (int dx = -2; dx <= 2; dx++) {
				if (dx == 0 && dz == 0) continue;
				int sx = baseX + dx * step;
				int sz = baseZ + dz * step;
				int g = heightSampler.sampleHeightQuantized(sx, sz) - 1;
				float dist = (float) Math.hypot(dx * step, dz * step);
				float score = g + dist * 0.025f;
				if (score < bestScore) {
					bestScore = score;
					bestX = sx;
					bestZ = sz;
				}
			}
		}
		return (((long) bestX) << 32) | (bestZ & 0xFFFFFFFFL);
	}

	/**
	 * Prowadzi 8-spójny A* między każdą parą kotwic (źródła, zlewiska, portale, ujścia),
	 * zagęszcza trasę do ~8 b i przelicza 1D profil równowagi FastScape na rzeczywistym terenie 3D.
	 */
	public static SubdividedCurve routeReachAlongReal3DValley(
			float[] cx, float[] cz, float[] cW, float[] cQ, float[] cS,
			boolean[] cPin, boolean[] cOcean, int cn,
			int oceanWaterY, boolean isLitho, FastHeightSampler heightSampler
	) {
		if (cn < 2) {
			return subdivideAndSnapToValley(cx, cz, cW, cQ, cS, cPin, cOcean, cn, oceanWaterY, isLitho ? 44.0f : 32.0f, 8, heightSampler);
		}
		int fineShift = isLitho ? 3 : 2;
		int fineStep = 1 << fineShift;
		float corridorR = isLitho ? 52.0f : 36.0f;

		int cap = cn * 8 + 16;
		float[] rx = new float[cap];
		float[] rz = new float[cap];
		float[] rw = new float[cap];
		float[] rq = new float[cap];
		float[] rs = new float[cap];
		boolean[] rPin = new boolean[cap];
		boolean[] rOcean = new boolean[cap];
		int rLen = 0;

		int spanStart = 0;
		for (int i = 1; i < cn; i++) {
			if (!cPin[i] && i < cn - 1) {
				continue;
			}
			int spanEnd = i;
			SpanTrace traced = routeSpanAStar3D(
					cx, cz, cW, cQ, cS, cOcean, spanStart, spanEnd,
					oceanWaterY, fineShift, fineStep, corridorR, isLitho, heightSampler
			);
			int startK = (rLen == 0) ? 0 : 1;
			for (int k = startK; k < traced.len; k++) {
				if (rLen == rx.length) {
					int nCap = rx.length << 1;
					rx = Arrays.copyOf(rx, nCap);
					rz = Arrays.copyOf(rz, nCap);
					rw = Arrays.copyOf(rw, nCap);
					rq = Arrays.copyOf(rq, nCap);
					rs = Arrays.copyOf(rs, nCap);
					rPin = Arrays.copyOf(rPin, nCap);
					rOcean = Arrays.copyOf(rOcean, nCap);
				}
				rx[rLen] = traced.x[k];
				rz[rLen] = traced.z[k];
				rw[rLen] = traced.w[k];
				rq[rLen] = traced.q[k];
				rs[rLen] = traced.s[k];
				rPin[rLen] = (k == 0 && cPin[spanStart]) || (k == traced.len - 1 && cPin[spanEnd]);
				rOcean[rLen] = traced.ocean[k];
				rLen++;
			}
			spanStart = spanEnd;
		}

		if (rLen < 3) {
			return subdivideAndSnapToValley(cx, cz, cW, cQ, cS, cPin, cOcean, cn, oceanWaterY, isLitho ? 44.0f : 32.0f, 8, heightSampler);
		}

		float targetStep = 8.0f;
		int est = rLen * 2 + 16;
		float[] x = new float[est];
		float[] z = new float[est];
		float[] wy = new float[est];
		float[] q = new float[est];
		float[] s = new float[est];
		boolean[] pin = new boolean[est];
		boolean[] ocean = new boolean[est];
		int len = 0;
		for (int i = 0; i < rLen - 1; i++) {
			float segLen = (float) Math.hypot(rx[i + 1] - rx[i], rz[i + 1] - rz[i]);
			int subs = Math.max(1, Math.round(segLen / targetStep));
			int kEnd = (i == rLen - 2) ? subs : (subs - 1);
			for (int k = 0; k <= kEnd; k++) {
				if (len == x.length) {
					int nCap = x.length << 1;
					x = Arrays.copyOf(x, nCap);
					z = Arrays.copyOf(z, nCap);
					wy = Arrays.copyOf(wy, nCap);
					q = Arrays.copyOf(q, nCap);
					s = Arrays.copyOf(s, nCap);
					pin = Arrays.copyOf(pin, nCap);
					ocean = Arrays.copyOf(ocean, nCap);
				}
				float t = (float) k / (float) subs;
				x[len] = rx[i] + (rx[i + 1] - rx[i]) * t;
				z[len] = rz[i] + (rz[i + 1] - rz[i]) * t;
				wy[len] = rw[i] + (rw[i + 1] - rw[i]) * t;
				q[len] = rq[i] + (rq[i + 1] - rq[i]) * t;
				s[len] = rs[i] + (rs[i + 1] - rs[i]) * t;
				pin[len] = (k == 0 && rPin[i]) || (k == subs && rPin[i + 1]);
				ocean[len] = (t < 0.5f) ? rOcean[i] : rOcean[i + 1];
				len++;
			}
		}

		PolylineTerrainFitter.relaxPolylineTerrainSafe(x, z, wy, pin, len, 2, 1, heightSampler);
		PolylineTerrainFitter.centerPolylineInValley(
				x, z, wy, null, pin, len, 2,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				heightSampler
		);

		double[] zProf = new double[len];
		int[] gYReal = new int[len];
		for (int i = 0; i < len; i++) {
			int gY = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
			gYReal[i] = gY;
			if (ocean[i]) {
				zProf[i] = oceanWaterY;
			} else if (pin[i]) {
				zProf[i] = Math.max((double) oceanWaterY, wy[i]);
			} else {
				zProf[i] = Math.max((double) oceanWaterY, Math.min(wy[i], gY - 1.0));
			}
			if (i > 0 && zProf[i] > zProf[i - 1]) {
				zProf[i] = zProf[i - 1];
			}
		}
		FastScapeProfileEvolver.evolvePolyline1D(x, z, q, pin, ocean, gYReal, zProf, 1, len - 2, oceanWaterY, isLitho, 6.0);

		for (int i = 0; i < len; i++) {
			double maxRouteCut = FastScapeProfileEvolver.computeErosiveCapacity(q[i], isLitho) + 6.0;
			if (!ocean[i] && (gYReal[i] - zProf[i]) > maxRouteCut) {
				return new SubdividedCurve(new float[0], new float[0], new float[0], new float[0], new float[0], new boolean[0], new boolean[0], 0);
			}
			if (i > 0 && !ocean[i]) {
				double dSeg = Math.max(4.0, Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]));
				double drop = zProf[i - 1] - zProf[i];
				if (drop > Math.max(6.0, dSeg * 0.85)) {
					return new SubdividedCurve(new float[0], new float[0], new float[0], new float[0], new float[0], new boolean[0], new boolean[0], 0);
				}
			}
		}
		for (int i = 0; i < len; i++) {
			wy[i] = (float) zProf[i];
			if (i < len - 1) {
				double dIJ = Math.max(4.0, Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i]));
				s[i] = (float) Math.max(2.0e-4, (zProf[i] - zProf[i + 1]) / dIJ);
			} else {
				s[i] = i > 0 ? s[i - 1] : 2.0e-4f;
			}
		}

		return new SubdividedCurve(
				Arrays.copyOf(x, len), Arrays.copyOf(z, len),
				Arrays.copyOf(wy, len), Arrays.copyOf(q, len), Arrays.copyOf(s, len),
				Arrays.copyOf(pin, len), Arrays.copyOf(ocean, len), len
		);
	}

	private static SpanTrace routeSpanAStar3D(
			float[] cx, float[] cz, float[] cW, float[] cQ, float[] cS, boolean[] cOcean,
			int spanStart, int spanEnd,
			int oceanWaterY, int fineShift, int fineStep, float corridorR,
			boolean isLitho, FastHeightSampler heightSampler
	) {
		float spanArcLen = 0.0f;
		for (int i = spanStart; i < spanEnd; i++) {
			spanArcLen += (float) Math.hypot(cx[i + 1] - cx[i], cz[i + 1] - cz[i]);
		}
		boolean allOcean = true;
		for (int i = spanStart; i <= spanEnd; i++) {
			if (!cOcean[i]) {
				allOcean = false;
				break;
			}
		}
		if (allOcean || spanArcLen < fineStep * 2.5f) {
			return fallbackSpanTrace(cx, cz, cW, cQ, cS, cOcean, spanStart, spanEnd);
		}

		int startGx = Math.round(cx[spanStart] / fineStep);
		int startGz = Math.round(cz[spanStart] / fineStep);
		int goalGx = Math.round(cx[spanEnd] / fineStep);
		int goalGz = Math.round(cz[spanEnd] / fineStep);
		if (startGx == goalGx && startGz == goalGz) {
			return fallbackSpanTrace(cx, cz, cW, cQ, cS, cOcean, spanStart, spanEnd);
		}

		float startX = cx[spanStart];
		float startZ = cz[spanStart];
		float goalX = cx[spanEnd];
		float goalZ = cz[spanEnd];
		float corridorRSq = corridorR * corridorR;
		float endPinRadSq = (fineStep * 3.0f) * (fineStep * 3.0f);

		int maxNodes = Math.min(12000, Math.max(1600, (int) (spanArcLen * (isLitho ? 2.8f : 6.0f))));
		int initCap = Math.min(maxNodes, 2048);
		LongIntMap cellMap = new LongIntMap(initCap << 1);
		int[] nGx = new int[initCap];
		int[] nGz = new int[initCap];
		short[] nH3d = new short[initCap];
		float[] nRefW = new float[initCap];
		float[] nRefQ = new float[initCap];
		float[] nRefS = new float[initCap];
		boolean[] nRefOcean = new boolean[initCap];
		int[] nSegIdx = new int[initCap];
		float[] nG = new float[initCap];
		int[] nParent = new int[initCap];
		byte[] nInDir = new byte[initCap];
		boolean[] nClosed = new boolean[initCap];
		int nodeCount = 0;

		MinDoubleHeap heap = new MinDoubleHeap(1024);

		int sWx = startGx << fineShift;
		int sWz = startGz << fineShift;
		long startKey = (((long) startGx) << 32) | (startGz & 0xFFFFFFFFL);
		cellMap.put(startKey, 0);
		nGx[0] = startGx;
		nGz[0] = startGz;
		nH3d[0] = (short) (heightSampler.sampleHeight(sWx, sWz) - 1);
		nRefW[0] = cW[spanStart];
		nRefQ[0] = cQ[spanStart];
		nRefS[0] = cS[spanStart];
		nRefOcean[0] = cOcean[spanStart];
		nSegIdx[0] = spanStart;
		nG[0] = 0.0f;
		nParent[0] = -1;
		nInDir[0] = -1;
		nClosed[0] = false;
		nodeCount = 1;
		heap.push(0.88 * Math.hypot((goalGx - startGx) * (double) fineStep, (goalGz - startGz) * (double) fineStep), 0);

		int goalNode = -1;
		while (!heap.isEmpty()) {
			int u = heap.popValue();
			if (nClosed[u]) continue;
			nClosed[u] = true;

			int uGx = nGx[u];
			int uGz = nGz[u];
			if (uGx == goalGx && uGz == goalGz) {
				goalNode = u;
				break;
			}
			int uH = nH3d[u];
			float uG = nG[u];
			byte prevDir = nInDir[u];
			int uSeg = nSegIdx[u];

			for (int d = 0; d < 8; d++) {
				int vGx = uGx + DrainageSinkType.DX8[d];
				int vGz = uGz + DrainageSinkType.DZ8[d];
				long vKey = (((long) vGx) << 32) | (vGz & 0xFFFFFFFFL);
				int v = cellMap.get(vKey);
				if (v >= 0 && nClosed[v]) continue;

				int vWx = vGx << fineShift;
				int vWz = vGz << fineShift;
				float distSqToPoly = Float.POSITIVE_INFINITY;
				float refW = cW[spanStart];
				float refQ = cQ[spanStart];
				float refS = cS[spanStart];
				boolean refOc = false;

				if (v < 0) {
					int bestSi = uSeg;
					int winLo = Math.max(spanStart, uSeg - 3);
					int winHi = Math.min(spanEnd - 1, uSeg + 5);
					for (int si = winLo; si <= winHi; si++) {
						float ax = cx[si];
						float az = cz[si];
						float dx = cx[si + 1] - ax;
						float dz = cz[si + 1] - az;
						float lenSq = dx * dx + dz * dz;
						float t = lenSq > 1.0e-5f ? ((vWx - ax) * dx + (vWz - az) * dz) / lenSq : 0.0f;
						if (t < 0.0f) t = 0.0f;
						else if (t > 1.0f) t = 1.0f;
						float px = ax + dx * t;
						float pz = az + dz * t;
						float dSq = (vWx - px) * (vWx - px) + (vWz - pz) * (vWz - pz);
						if (dSq < distSqToPoly) {
							distSqToPoly = dSq;
							bestSi = si;
							refW = cW[si] + (cW[si + 1] - cW[si]) * t;
							refQ = cQ[si] + (cQ[si + 1] - cQ[si]) * t;
							refS = cS[si] + (cS[si + 1] - cS[si]) * t;
							refOc = (t < 0.5f) ? cOcean[si] : cOcean[si + 1];
						}
					}
					if (distSqToPoly > corridorRSq && (winLo > spanStart || winHi < spanEnd - 1)) {
						for (int si = spanStart; si < spanEnd; si++) {
							if (si >= winLo && si <= winHi) continue;
							float ax = cx[si];
							float az = cz[si];
							float dx = cx[si + 1] - ax;
							float dz = cz[si + 1] - az;
							float lenSq = dx * dx + dz * dz;
							float t = lenSq > 1.0e-5f ? ((vWx - ax) * dx + (vWz - az) * dz) / lenSq : 0.0f;
							if (t < 0.0f) t = 0.0f;
							else if (t > 1.0f) t = 1.0f;
							float px = ax + dx * t;
							float pz = az + dz * t;
							float dSq = (vWx - px) * (vWx - px) + (vWz - pz) * (vWz - pz);
							if (dSq < distSqToPoly) {
								distSqToPoly = dSq;
								bestSi = si;
								refW = cW[si] + (cW[si + 1] - cW[si]) * t;
								refQ = cQ[si] + (cQ[si + 1] - cQ[si]) * t;
								refS = cS[si] + (cS[si + 1] - cS[si]) * t;
								refOc = (t < 0.5f) ? cOcean[si] : cOcean[si + 1];
							}
						}
					}
					if (distSqToPoly > corridorRSq) {
						float dStartSq = (vWx - startX) * (vWx - startX) + (vWz - startZ) * (vWz - startZ);
						float dGoalSq = (vWx - goalX) * (vWx - goalX) + (vWz - goalZ) * (vWz - goalZ);
						if (dStartSq > endPinRadSq && dGoalSq > endPinRadSq) {
							continue;
						}
					}
					if (nodeCount >= maxNodes) {
						continue;
					}
					if (nodeCount == nGx.length) {
						int nCap = nGx.length << 1;
						nGx = Arrays.copyOf(nGx, nCap);
						nGz = Arrays.copyOf(nGz, nCap);
						nH3d = Arrays.copyOf(nH3d, nCap);
						nRefW = Arrays.copyOf(nRefW, nCap);
						nRefQ = Arrays.copyOf(nRefQ, nCap);
						nRefS = Arrays.copyOf(nRefS, nCap);
						nRefOcean = Arrays.copyOf(nRefOcean, nCap);
						nSegIdx = Arrays.copyOf(nSegIdx, nCap);
						nG = Arrays.copyOf(nG, nCap);
						nParent = Arrays.copyOf(nParent, nCap);
						nInDir = Arrays.copyOf(nInDir, nCap);
						nClosed = Arrays.copyOf(nClosed, nCap);
					}
					v = nodeCount++;
					cellMap.put(vKey, v);
					nGx[v] = vGx;
					nGz[v] = vGz;
					nH3d[v] = (short) (heightSampler.sampleHeight(vWx, vWz) - 1);
					nRefW[v] = refW;
					nRefQ[v] = refQ;
					nRefS[v] = refS;
					nRefOcean[v] = refOc;
					nSegIdx[v] = bestSi;
					nG[v] = Float.POSITIVE_INFINITY;
					nParent[v] = -1;
					nInDir[v] = -1;
					nClosed[v] = false;
				} else {
					refW = nRefW[v];
					refQ = nRefQ[v];
					refOc = nRefOcean[v];
					distSqToPoly = 0.0f;
				}

				double stepDist = fineStep * DrainageSinkType.STEP_DIST8[d];
				int vH = nH3d[v];
				float over = vH - refW;
				float maxAStarCut = (float) FastScapeProfileEvolver.computeErosiveCapacity(refQ, isLitho) + 4.0f;
				if (!refOc && over > maxAStarCut) {
					float dStartSq = (vWx - startX) * (vWx - startX) + (vWz - startZ) * (vWz - startZ);
					float dGoalSq = (vWx - goalX) * (vWx - goalX) + (vWz - goalZ) * (vWz - goalZ);
					if (dStartSq > endPinRadSq && dGoalSq > endPinRadSq) {
						continue;
					}
				}
				double terrainMult;
				if (refOc && vH <= oceanWaterY) {
					terrainMult = 0.88;
				} else if (over > 0.0f) {
					terrainMult = 1.0 + 1.30 * over + 0.22 * over * over;
				} else {
					terrainMult = Math.max(0.88, 1.0 + 0.025 * over);
				}
				double uphillPen = (vH > uH && vH > refW + 1.0f) ? (vH - uH) * 0.45 : 0.0;
				double cliffDropPen = (uH - vH >= 4) ? (uH - vH - 3) * 2.5 : 0.0;
				double turnPen = 0.0;
				if (prevDir >= 0 && prevDir != d) {
					double dot = (DrainageSinkType.DX8[prevDir] * DrainageSinkType.DX8[d]
							+ DrainageSinkType.DZ8[prevDir] * DrainageSinkType.DZ8[d])
							/ (DrainageSinkType.STEP_DIST8[prevDir] * DrainageSinkType.STEP_DIST8[d]);
					if (dot < 0.1) {
						turnPen = stepDist * 1.1;
					} else if (dot < 0.72) {
						turnPen = stepDist * 0.25;
					} else {
						turnPen = stepDist * 0.06;
					}
				}
				double centerPen = distSqToPoly > 0.0f ? (distSqToPoly / corridorRSq) * stepDist * 0.08 : 0.0;
				float newG = (float) (uG + stepDist * terrainMult + uphillPen + cliffDropPen + turnPen + centerPen);
				if (newG + 1.0e-4f < nG[v]) {
					nG[v] = newG;
					nParent[v] = u;
					nInDir[v] = (byte) d;
					double h = 0.88 * Math.hypot((goalGx - vGx) * (double) fineStep, (goalGz - vGz) * (double) fineStep);
					heap.push(newG + h, v);
				}
			}
		}

		if (goalNode < 0) {
			return fallbackSpanTrace(cx, cz, cW, cQ, cS, cOcean, spanStart, spanEnd);
		}

		int[] rev = new int[128];
		int revLen = 0;
		int cur = goalNode;
		while (cur >= 0) {
			if (revLen == rev.length) {
				rev = Arrays.copyOf(rev, rev.length << 1);
			}
			rev[revLen++] = cur;
			cur = nParent[cur];
		}
		if (revLen < 2) {
			return fallbackSpanTrace(cx, cz, cW, cQ, cS, cOcean, spanStart, spanEnd);
		}

		float[] tx = new float[revLen];
		float[] tz = new float[revLen];
		float[] tw = new float[revLen];
		float[] tq = new float[revLen];
		float[] ts = new float[revLen];
		boolean[] tPin = new boolean[revLen];
		boolean[] tOc = new boolean[revLen];
		for (int i = 0; i < revLen; i++) {
			int id = rev[revLen - 1 - i];
			tx[i] = nGx[id] << fineShift;
			tz[i] = nGz[id] << fineShift;
			tw[i] = nRefW[id];
			tq[i] = nRefQ[id];
			ts[i] = nRefS[id];
			tOc[i] = nRefOcean[id];
		}
		tx[0] = startX;
		tz[0] = startZ;
		tw[0] = cW[spanStart];
		tq[0] = cQ[spanStart];
		ts[0] = cS[spanStart];
		tOc[0] = cOcean[spanStart];
		tPin[0] = true;

		tx[revLen - 1] = goalX;
		tz[revLen - 1] = goalZ;
		tw[revLen - 1] = cW[spanEnd];
		tq[revLen - 1] = cQ[spanEnd];
		ts[revLen - 1] = cS[spanEnd];
		tOc[revLen - 1] = cOcean[spanEnd];
		tPin[revLen - 1] = true;

		float[] origX = Arrays.copyOf(tx, revLen);
		float[] origZ = Arrays.copyOf(tz, revLen);
		int simpLen = PolylineSimplifier.simplifyTerrainSafe(
				tx, tz, tw, tPin, revLen,
				isLitho ? 3.5f : 2.5f,
				isLitho ? 9.0f : 6.5f,
				heightSampler
		);
		float[] outQ = new float[simpLen];
		float[] outS = new float[simpLen];
		boolean[] outOc = new boolean[simpLen];
		int scan = 0;
		for (int i = 0; i < simpLen; i++) {
			while (scan + 1 < revLen && (Math.abs(origX[scan] - tx[i]) > 0.01f || Math.abs(origZ[scan] - tz[i]) > 0.01f)) {
				scan++;
			}
			outQ[i] = tq[scan];
			outS[i] = ts[scan];
			outOc[i] = tOc[scan];
		}
		return new SpanTrace(
				Arrays.copyOf(tx, simpLen), Arrays.copyOf(tz, simpLen),
				Arrays.copyOf(tw, simpLen), outQ, outS, outOc, simpLen
		);
	}

	private static SpanTrace fallbackSpanTrace(
			float[] cx, float[] cz, float[] cW, float[] cQ, float[] cS, boolean[] cOcean,
			int spanStart, int spanEnd
	) {
		int len = spanEnd - spanStart + 1;
		float[] tx = new float[len];
		float[] tz = new float[len];
		float[] tw = new float[len];
		float[] tq = new float[len];
		float[] ts = new float[len];
		boolean[] toc = new boolean[len];
		for (int i = 0; i < len; i++) {
			int idx = spanStart + i;
			tx[i] = cx[idx];
			tz[i] = cz[idx];
			tw[i] = cW[idx];
			tq[i] = cQ[idx];
			ts[i] = cS[idx];
			toc[i] = cOcean[idx];
		}
		return new SpanTrace(tx, tz, tw, tq, ts, toc, len);
	}

	public static SubdividedCurve subdivideAndSnapToValley(
			float[] cx, float[] cz, float[] cW, float[] cQ, float[] cS,
			boolean[] cPin, boolean[] cOcean, int cn,
			int oceanWaterY, float corridorHalfWidth, int corridorHalfSteps, FastHeightSampler heightSampler
	) {
		float targetStep = 8.0f;
		int est = cn * 6 + 8;
		float[] x = new float[est];
		float[] z = new float[est];
		float[] wy = new float[est];
		float[] q = new float[est];
		float[] s = new float[est];
		boolean[] pin = new boolean[est];
		boolean[] ocean = new boolean[est];
		int len = 0;

		for (int i = 0; i < cn - 1; i++) {
			float segLen = (float) Math.hypot(cx[i + 1] - cx[i], cz[i + 1] - cz[i]);
			int subs = Math.max(1, Math.round(segLen / targetStep));
			int kEnd = (i == cn - 2) ? subs : (subs - 1);
			for (int k = 0; k <= kEnd; k++) {
				if (len == x.length) {
					int nCap = x.length << 1;
					x = Arrays.copyOf(x, nCap);
					z = Arrays.copyOf(z, nCap);
					wy = Arrays.copyOf(wy, nCap);
					q = Arrays.copyOf(q, nCap);
					s = Arrays.copyOf(s, nCap);
					pin = Arrays.copyOf(pin, nCap);
					ocean = Arrays.copyOf(ocean, nCap);
				}
				float t = (float) k / (float) subs;
				x[len] = cx[i] + (cx[i + 1] - cx[i]) * t;
				z[len] = cz[i] + (cz[i + 1] - cz[i]) * t;
				wy[len] = cW[i] + (cW[i + 1] - cW[i]) * t;
				q[len] = cQ[i] + (cQ[i + 1] - cQ[i]) * t;
				s[len] = cS[i] + (cS[i + 1] - cS[i]) * t;
				pin[len] = (k == 0 && cPin[i]) || (k == subs && cPin[i + 1]);
				ocean[len] = (t < 0.5f) ? cOcean[i] : cOcean[i + 1];
				len++;
			}
		}

		PolylineTerrainFitter.snapPolylineToValleyCorridor(
				x, z, wy, pin, len, corridorHalfWidth, corridorHalfSteps, heightSampler
		);
		PolylineTerrainFitter.relaxPolylineTerrainSafe(x, z, wy, pin, len, 2, 1, heightSampler);
		PolylineTerrainFitter.centerPolylineInValley(
				x, z, wy, null, pin, len, 3,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				heightSampler
		);

		for (int i = 0; i < len; i++) {
			if (ocean[i]) {
				wy[i] = oceanWaterY;
				continue;
			}
			int gY = heightSampler.sampleHeight(Math.round(x[i]), Math.round(z[i])) - 1;
			if (!pin[i] && gY - 1 < wy[i]) {
				wy[i] = Math.max((float) oceanWaterY, gY - 1.0f);
			}
			if (i > 0 && wy[i] > wy[i - 1]) {
				wy[i] = wy[i - 1];
			}
			if (wy[i] < oceanWaterY) {
				wy[i] = oceanWaterY;
			}
		}

		return new SubdividedCurve(
				Arrays.copyOf(x, len), Arrays.copyOf(z, len),
				Arrays.copyOf(wy, len), Arrays.copyOf(q, len), Arrays.copyOf(s, len),
				Arrays.copyOf(pin, len), Arrays.copyOf(ocean, len), len
		);
	}
}
