package com.k8bus.outflow.worldgen.river.algebra;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.river.geometry.PolylineTerrainFitter;
import com.k8bus.outflow.worldgen.river.geometry.RiverChannelNoise;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Silnik planimetrycznej ewolucji meandrów Ikedy-Parkera-Sawaia (IPS / Howard-Knutson):
 * frenetowska krzywizna {@code κ(s)}, splot wykładniczy w górę rzeki tłumiony ścianami doliny 3D
 * oraz fizyczne odcinanie starorzeczy przy zbliżeniu szyi meandra (Neck Cutoff).
 */
public final class MeanderEvolutionEngine {
	private static final double IPS_OMEGA = -1.0;
	private static final double IPS_GAMMA = 2.5;
	private static final int IPS_STEPS = 12;

	private MeanderEvolutionEngine() {
	}

	public record EvolvedResult(
			float[] x, float[] z, float[] waterY, float[] q, float[] s,
			float[] halfWidth, float[] depth, float[] shieldsGrainD,
			boolean[] pinned, boolean[] isOcean,
			List<AlgebraicReach> oxbows
	) {
	}

	public static EvolvedResult evolveMeandersIPS(
			SubdividedCurve sub,
			HydraulicGeometry.Hydraulics hyd,
			int oceanWaterY,
			boolean isLitho,
			long worldSeed,
			int reachId,
			boolean allowOxbowCutoff,
			FastHeightSampler heightSampler
	) {
		int n = sub.len();
		float[] x = Arrays.copyOf(sub.x(), n);
		float[] z = Arrays.copyOf(sub.z(), n);
		float[] wy = Arrays.copyOf(sub.waterY(), n);
		float[] q = Arrays.copyOf(sub.q(), n);
		float[] s = Arrays.copyOf(sub.s(), n);
		float[] hw = Arrays.copyOf(hyd.halfWidth(), n);
		float[] depth = Arrays.copyOf(hyd.depth(), n);
		float[] shieldsD = Arrays.copyOf(hyd.shieldsGrainD(), n);
		boolean[] pin = Arrays.copyOf(sub.pinned(), n);
		boolean[] ocean = Arrays.copyOf(sub.isOcean(), n);

		if (n < 7) {
			return new EvolvedResult(x, z, wy, q, s, hw, depth, shieldsD, pin, ocean, List.of());
		}

		float[] arc = new float[n];
		for (int i = 1; i < n; i++) {
			arc[i] = arc[i - 1] + (float) Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
		}
		float[] distToPin = new float[n];
		Arrays.fill(distToPin, Float.POSITIVE_INFINITY);
		float lastPinArc = Float.NEGATIVE_INFINITY;
		for (int i = 0; i < n; i++) {
			if (pin[i] || ocean[i]) lastPinArc = arc[i];
			if (lastPinArc > Float.NEGATIVE_INFINITY) {
				distToPin[i] = Math.min(distToPin[i], arc[i] - lastPinArc);
			}
		}
		float nextPinArc = Float.POSITIVE_INFINITY;
		for (int i = n - 1; i >= 0; i--) {
			if (pin[i] || ocean[i]) nextPinArc = arc[i];
			if (nextPinArc < Float.POSITIVE_INFINITY) {
				distToPin[i] = Math.min(distToPin[i], nextPinArc - arc[i]);
			}
		}

		for (int i = 1; i < n - 1; i++) {
			if (pin[i] || ocean[i] || distToPin[i] < 12.0f) continue;
			float tx = x[i + 1] - x[i - 1];
			float tz = z[i + 1] - z[i - 1];
			float tLen = (float) Math.hypot(tx, tz);
			if (tLen < 1.0e-3f) continue;
			float nx = -tz / tLen;
			float nz = tx / tLen;
			int curG = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
			float flatMask = 1.0f - WorldgenMath.smootherstep(1.5f, 5.0f, curG - wy[i]);
			if (flatMask <= 0.05f) continue;
			float wavelength = Math.max(48.0f, hw[i] * 18.0f);
			float seedWave = RiverChannelNoise.worldSpaceMeanderWave(x[i], z[i], wavelength, worldSeed);
			float pinFade = WorldgenMath.smootherstep(10.0f, 34.0f, distToPin[i]);
			float amp = Math.min(2.6f, 0.75f + hw[i] * 0.22f) * pinFade * flatMask;
			float cx = x[i] + nx * seedWave * amp;
			float cz = z[i] + nz * seedWave * amp;
			int candG = heightSampler.sampleHeightQuantized(Math.round(cx), Math.round(cz)) - 1;
			if (candG <= wy[i] + 2.5f) {
				x[i] = cx;
				z[i] = cz;
			}
		}

		double[] kappa = new double[n];
		float[] normX = new float[n];
		float[] normZ = new float[n];
		float[] dispX = new float[n];
		float[] dispZ = new float[n];
		float[] cachedValleyOpenness = new float[n];
		int[] stepCurG = new int[n];

		for (int step = 0; step < IPS_STEPS; step++) {
			boolean refreshOpenness = (step % 3 == 0);
			kappa[0] = 0.0;
			kappa[n - 1] = 0.0;
			for (int i = 1; i < n - 1; i++) {
				double ds1 = Math.max(1.0, Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]));
				double ds2 = Math.max(1.0, Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i]));
				double dsMean = 0.5 * (ds1 + ds2);
				double xp = (x[i + 1] - x[i - 1]) / (ds1 + ds2);
				double zp = (z[i + 1] - z[i - 1]) / (ds1 + ds2);
				double xpp = ((x[i + 1] - x[i]) / ds2 - (x[i] - x[i - 1]) / ds1) / dsMean;
				double zpp = ((z[i + 1] - z[i]) / ds2 - (z[i] - z[i - 1]) / ds1) / dsMean;
				double denom = Math.pow(xp * xp + zp * zp, 1.5);
				double k = denom > 1.0e-6 ? (xp * zpp - zp * xpp) / denom : 0.0;
				kappa[i] = WorldgenMath.clampDouble(k, -0.09, 0.09);

				double tLen = Math.hypot(xp, zp);
				if (tLen > 1.0e-5) {
					normX[i] = (float) (-zp / tLen);
					normZ[i] = (float) (xp / tLen);
				} else {
					normX[i] = 0.0f;
					normZ[i] = 0.0f;
				}
			}

			double conv = 0.0;
			double weightSum = 0.0;
			for (int i = 1; i < n - 1; i++) {
				double ds = Math.max(1.0, Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]));
				double alpha = 0.14 / Math.max(1.2, depth[i] * 0.85 + hw[i] * 0.18);
				double decay = Math.exp(-alpha * ds);
				conv = conv * decay + kappa[i] * (1.0 - decay);
				weightSum = weightSum * decay + (1.0 - decay);
				double avgUpstreamK = weightSum > 1.0e-6 ? (conv / weightSum) : kappa[i];

				if (pin[i] || ocean[i] || distToPin[i] < 10.0f) {
					dispX[i] = 0.0f;
					dispZ[i] = 0.0f;
					continue;
				}

				double r1 = IPS_OMEGA * kappa[i] + IPS_GAMMA * avgUpstreamK;

				if (refreshOpenness) {
					float flankProbe = hw[i] + 9.0f;
					int gLeft = heightSampler.sampleHeightQuantized(
							Math.round(x[i] + normX[i] * flankProbe), Math.round(z[i] + normZ[i] * flankProbe)
					) - 1;
					int gRight = heightSampler.sampleHeightQuantized(
							Math.round(x[i] - normX[i] * flankProbe), Math.round(z[i] - normZ[i] * flankProbe)
					) - 1;
					float minFlankOver = Math.max(0.0f, Math.min(gLeft, gRight) - wy[i]);
					float maxFlankOver = Math.max(0.0f, Math.max(gLeft, gRight) - wy[i]);
					cachedValleyOpenness[i] = 1.0f - WorldgenMath.smootherstep(2.0f, 8.0f, 0.45f * minFlankOver + 0.55f * maxFlankOver);
				}
				float valleyOpenness = cachedValleyOpenness[i];

				float slopeMask = 1.0f - WorldgenMath.smootherstep(0.004f, 0.045f, s[i]);
				float alluvialE0 = (0.12f + 0.88f * slopeMask) * (0.18f + 0.82f * valleyOpenness);
				float pinMask = WorldgenMath.smootherstep(10.0f, 36.0f, distToPin[i]);
				double stepScale = (isLitho ? 28.0 : 22.0) * alluvialE0 * pinMask;
				double shift = WorldgenMath.clampDouble(r1 * stepScale, -1.6, 1.6);

				float candX = x[i] + normX[i] * (float) shift;
				float candZ = z[i] + normZ[i] * (float) shift;
				int curG = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
				stepCurG[i] = curG;
				int candG = heightSampler.sampleHeightQuantized(Math.round(candX), Math.round(candZ)) - 1;
				if (candG > curG) {
					float wallExcess = candG - (wy[i] + 1.0f);
					if (wallExcess > 0.0f) {
						float wallDamp = 1.0f - WorldgenMath.smootherstep(0.0f, 2.5f, wallExcess);
						shift *= wallDamp;
					}
				}
				dispX[i] = normX[i] * (float) shift;
				dispZ[i] = normZ[i] * (float) shift;
			}

			for (int i = 1; i < n - 1; i++) {
				if (pin[i] || ocean[i]) continue;
				float nx = x[i] + dispX[i];
				float nz = z[i] + dispZ[i];
				float midX = 0.5f * (x[i - 1] + x[i + 1]);
				float midZ = 0.5f * (z[i - 1] + z[i + 1]);
				float bx = nx * 0.86f + midX * 0.14f;
				float bz = nz * 0.86f + midZ * 0.14f;
				int curG = (distToPin[i] < 10.0f)
						? (heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1)
						: stepCurG[i];
				int blendG = heightSampler.sampleHeightQuantized(Math.round(bx), Math.round(bz)) - 1;
				if (blendG <= curG + 1 || blendG <= wy[i] + 2.5f) {
					x[i] = bx;
					z[i] = bz;
				} else {
					int rawG = heightSampler.sampleHeightQuantized(Math.round(nx), Math.round(nz)) - 1;
					if (rawG <= curG + 1 || rawG <= wy[i] + 2.5f) {
						x[i] = nx;
						z[i] = nz;
					}
				}
			}
		}

		List<AlgebraicReach> oxbows = null;
		if (allowOxbowCutoff && n >= 20) {
			float[] curArc = new float[n];
			for (int i = 1; i < n; i++) {
				curArc[i] = curArc[i - 1] + (float) Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
			}

			boolean[] removed = new boolean[n];
			int i = 2;
			while (i < n - 12) {
				if (removed[i] || pin[i] || ocean[i]) {
					i++;
					continue;
				}
				float wChan = Math.max(4.0f, hw[i] * 2.0f);
				float minLoopArc = Math.max(52.0f, wChan * 5.0f);
				float cutoffDist = Math.max(8.5f, wChan * 1.20f);
				int cutJ = -1;

				for (int j = i + 8; j < n - 2; j++) {
					if (pin[j] || ocean[j]) {
						break;
					}
					if (curArc[j] - curArc[i] < minLoopArc) continue;
					if (curArc[j] - curArc[i] > 260.0f) break;
					float d = (float) Math.hypot(x[j] - x[i], z[j] - z[i]);
					if (d <= cutoffDist) {
						cutJ = j;
						break;
					}
				}

				if (cutJ > 0) {
					int oxStart = i + 2;
					int oxEnd = cutJ - 2;
					int oxLen = oxEnd - oxStart + 1;
					if (oxLen >= 5) {
						float oxWaterY = Math.max((float) oceanWaterY, Math.min(wy[i], wy[cutJ]));
						float[] oxX = new float[oxLen];
						float[] oxZ = new float[oxLen];
						float[] oxW = new float[oxLen];
						float[] oxQ = new float[oxLen];
						float[] oxS = new float[oxLen];
						float[] oxHw = new float[oxLen];
						float[] oxD = new float[oxLen];
						float[] oxSh = new float[oxLen];
						boolean[] oxPin = new boolean[oxLen];
						boolean[] oxOc = new boolean[oxLen];
						for (int k = 0; k < oxLen; k++) {
							int src = oxStart + k;
							float endFade = WorldgenMath.smootherstep(0.0f, 2.0f, k)
									* WorldgenMath.smootherstep(0.0f, 2.0f, (oxLen - 1) - k);
							oxX[k] = x[src];
							oxZ[k] = z[src];
							oxW[k] = oxWaterY;
							oxQ[k] = q[src] * 0.35f;
							oxS[k] = 0.0002f;
							oxHw[k] = Math.max(1.4f, hw[src] * (0.45f + 0.45f * endFade));
							oxD[k] = Math.max(1.2f, Math.min(2.8f, depth[src] * (0.45f + 0.35f * endFade)));
							oxSh[k] = 0.0008f;
							oxPin[k] = (k == 0 || k == oxLen - 1);
							oxOc[k] = false;
						}
						if (oxbows == null) oxbows = new ArrayList<>(2);
						oxbows.add(new AlgebraicReach(
								reachId ^ (i * 0x9E3779B9), 1, 1,
								true, false, false, true,
								q[i] * 0.35f,
								oxX, oxZ, oxW, oxQ, oxS, oxHw, oxD, oxSh, oxPin, oxOc
						));
					}
					for (int k = i + 1; k < cutJ; k++) {
						removed[k] = true;
					}
					i = cutJ + 1;
				} else {
					i++;
				}
			}

			int kept = 0;
			for (int k = 0; k < n; k++) {
				if (!removed[k]) kept++;
			}
			if (kept < n && kept >= 4) {
				float[] nx = new float[kept];
				float[] nz = new float[kept];
				float[] nwy = new float[kept];
				float[] nq = new float[kept];
				float[] ns = new float[kept];
				float[] nhw = new float[kept];
				float[] nd = new float[kept];
				float[] nsh = new float[kept];
				boolean[] npin = new boolean[kept];
				boolean[] noc = new boolean[kept];
				int wIdx = 0;
				for (int k = 0; k < n; k++) {
					if (removed[k]) continue;
					nx[wIdx] = x[k];
					nz[wIdx] = z[k];
					nwy[wIdx] = wy[k];
					nq[wIdx] = q[k];
					ns[wIdx] = s[k];
					nhw[wIdx] = hw[k];
					nd[wIdx] = depth[k];
					nsh[wIdx] = shieldsD[k];
					npin[wIdx] = pin[k];
					noc[wIdx] = ocean[k];
					wIdx++;
				}
				x = nx;
				z = nz;
				wy = nwy;
				q = nq;
				s = ns;
				hw = nhw;
				depth = nd;
				shieldsD = nsh;
				pin = npin;
				ocean = noc;
				n = kept;
			}
		}

		PolylineTerrainFitter.centerPolylineInValley(
				x, z, wy, hw, pin, n, 2,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				heightSampler
		);

		for (int i = 0; i < n; i++) {
			if (ocean[i]) {
				wy[i] = oceanWaterY;
				continue;
			}
			int gY = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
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

		return new EvolvedResult(
				x, z, wy, q, s, hw, depth, shieldsD, pin, ocean,
				oxbows == null ? List.of() : oxbows
		);
	}
}
