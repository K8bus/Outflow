package com.k8bus.outflow.worldgen.river.geometry;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;

/**
 * Gęste próbkowanie łamanych krzywą dośrodkową Catmull-Rom ({@code α = 0.5})
 * oraz wyznaczanie wygładzonej krzywizny zakrętów rzeki.
 */
public final class SplineResampler {
	private SplineResampler() {
	}

	public static ResampledCurve resampleCatmullRom(
			float[] inX,
			float[] inZ,
			float[] inWaterY,
			float[] inHalfW,
			float[] inDepth,
			float[] inAux,
			int n,
			float targetSpacing,
			float minWaterY
	) {
		if (n < 2) {
			return new ResampledCurve(
					Arrays.copyOf(inX, n),
					Arrays.copyOf(inZ, n),
					Arrays.copyOf(inWaterY, n),
					Arrays.copyOf(inHalfW, n),
					Arrays.copyOf(inDepth, n),
					inAux != null ? Arrays.copyOf(inAux, n) : new float[n],
					new float[n]
			);
		}

		float[] cx = new float[n];
		float[] cz = new float[n];
		float[] cy = new float[n];
		float[] chw = new float[n];
		float[] cd = new float[n];
		float[] ca = new float[n];
		int m = 0;
		for (int i = 0; i < n; i++) {
			if (m > 0 && i < n - 1) {
				float dx = inX[i] - cx[m - 1];
				float dz = inZ[i] - cz[m - 1];
				if (dx * dx + dz * dz < 0.25f) {
					continue;
				}
			}
			cx[m] = inX[i];
			cz[m] = inZ[i];
			cy[m] = inWaterY[i];
			chw[m] = inHalfW[i];
			cd[m] = inDepth[i];
			ca[m] = inAux != null ? inAux[i] : 0.0f;
			m++;
		}
		if (m < 2) {
			cx[0] = inX[0];
			cz[0] = inZ[0];
			cy[0] = inWaterY[0];
			chw[0] = inHalfW[0];
			cd[0] = inDepth[0];
			ca[0] = inAux != null ? inAux[0] : 0.0f;
			cx[1] = inX[n - 1];
			cz[1] = inZ[n - 1];
			cy[1] = inWaterY[n - 1];
			chw[1] = inHalfW[n - 1];
			cd[1] = inDepth[n - 1];
			ca[1] = inAux != null ? inAux[n - 1] : 0.0f;
			m = 2;
		}

		int estCap = Math.max(16, m * 4);
		float[] outX = new float[estCap];
		float[] outZ = new float[estCap];
		float[] outY = new float[estCap];
		float[] outHw = new float[estCap];
		float[] outD = new float[estCap];
		float[] outAux = new float[estCap];
		int outLen = 0;

		for (int i = 0; i < m - 1; i++) {
			float x1 = cx[i];
			float z1 = cz[i];
			float x2 = cx[i + 1];
			float z2 = cz[i + 1];

			float x0 = (i > 0) ? cx[i - 1] : (2.0f * x1 - x2);
			float z0 = (i > 0) ? cz[i - 1] : (2.0f * z1 - z2);
			float x3 = (i + 2 < m) ? cx[i + 2] : (2.0f * x2 - x1);
			float z3 = (i + 2 < m) ? cz[i + 2] : (2.0f * z2 - z1);

			float segLen = (float) Math.hypot(x2 - x1, z2 - z1);
			boolean steepDrop = Math.abs(cy[i] - cy[i + 1]) >= 3.5f;
			int steps = Math.max(1, Math.min(12, Math.round(segLen / Math.max(1.0f, targetSpacing))));

			float dt0 = (float) Math.sqrt(Math.max(0.04, Math.hypot(x1 - x0, z1 - z0)));
			float dt1 = (float) Math.sqrt(Math.max(0.04, segLen));
			float dt2 = (float) Math.sqrt(Math.max(0.04, Math.hypot(x3 - x2, z3 - z2)));
			float t0 = 0.0f;
			float t1 = dt0;
			float t2 = t1 + dt1;
			float t3 = t2 + dt2;

			int startStep = (i == 0) ? 0 : 1;
			for (int s = startStep; s <= steps; s++) {
				float u = (float) s / (float) steps;
				float px;
				float pz;
				if (steepDrop || m == 2) {
					px = x1 + (x2 - x1) * u;
					pz = z1 + (z2 - z1) * u;
				} else {
					float t = t1 + (t2 - t1) * u;
					px = evalCentripetalCatmullRom(x0, x1, x2, x3, t0, t1, t2, t3, t);
					pz = evalCentripetalCatmullRom(z0, z1, z2, z3, t0, t1, t2, t3, t);
				}

				float uSmooth = u * u * (3.0f - 2.0f * u);
				float py = cy[i] + (cy[i + 1] - cy[i]) * (steepDrop ? u : uSmooth);
				float phw = chw[i] + (chw[i + 1] - chw[i]) * uSmooth;
				float pd = cd[i] + (cd[i + 1] - cd[i]) * uSmooth;
				float paux = ca[i] + (ca[i + 1] - ca[i]) * u;

				if (outLen == outX.length) {
					int newCap = outX.length << 1;
					outX = Arrays.copyOf(outX, newCap);
					outZ = Arrays.copyOf(outZ, newCap);
					outY = Arrays.copyOf(outY, newCap);
					outHw = Arrays.copyOf(outHw, newCap);
					outD = Arrays.copyOf(outD, newCap);
					outAux = Arrays.copyOf(outAux, newCap);
				}
				if (outLen > 0 && py > outY[outLen - 1]) {
					py = outY[outLen - 1];
				}
				if (py < minWaterY) {
					py = minWaterY;
				}
				outX[outLen] = px;
				outZ[outLen] = pz;
				outY[outLen] = py;
				outHw[outLen] = phw;
				outD[outLen] = pd;
				outAux[outLen] = paux;
				outLen++;
			}
		}

		outX = Arrays.copyOf(outX, outLen);
		outZ = Arrays.copyOf(outZ, outLen);
		outY = Arrays.copyOf(outY, outLen);
		outHw = Arrays.copyOf(outHw, outLen);
		outD = Arrays.copyOf(outD, outLen);
		outAux = Arrays.copyOf(outAux, outLen);

		float[] curvature = computeSmoothCurvature(outX, outZ, outLen, 6);
		return new ResampledCurve(outX, outZ, outY, outHw, outD, outAux, curvature);
	}

	/** Jednowymiarowy schemat Barry'ego-Goldmana dla krzywej dośrodkowej Catmull-Rom. */
	public static float evalCentripetalCatmullRom(
			float p0, float p1, float p2, float p3,
			float t0, float t1, float t2, float t3,
			float t
	) {
		float a1 = ((t1 - t) / (t1 - t0)) * p0 + ((t - t0) / (t1 - t0)) * p1;
		float a2 = ((t2 - t) / (t2 - t1)) * p1 + ((t - t1) / (t2 - t1)) * p2;
		float a3 = ((t3 - t) / (t3 - t2)) * p2 + ((t - t2) / (t3 - t2)) * p3;
		float b1 = ((t2 - t) / (t2 - t0)) * a1 + ((t - t0) / (t2 - t0)) * a2;
		float b2 = ((t3 - t) / (t3 - t1)) * a2 + ((t - t1) / (t3 - t1)) * a3;
		return ((t2 - t) / (t2 - t1)) * b1 + ((t - t1) / (t2 - t1)) * b2;
	}

	public static float[] computeSmoothCurvature(float[] x, float[] z, int n, int chordSpan) {
		float[] curv = new float[n];
		if (n < 3) {
			return curv;
		}
		int span = Math.max(1, Math.min(chordSpan, (n - 1) / 2));
		for (int i = 1; i < n - 1; i++) {
			int i0 = Math.max(0, i - span);
			int i1 = Math.min(n - 1, i + span);
			float ax = x[i] - x[i0];
			float az = z[i] - z[i0];
			float bx = x[i1] - x[i];
			float bz = z[i1] - z[i];
			float la = (float) Math.hypot(ax, az);
			float lb = (float) Math.hypot(bx, bz);
			if (la > 1.0e-3f && lb > 1.0e-3f) {
				ax /= la;
				az /= la;
				bx /= lb;
				bz /= lb;
				float cross = ax * bz - az * bx;
				curv[i] = WorldgenMath.clamp(cross * 1.9f, -1.0f, 1.0f);
			}
		}
		float[] tmp = new float[n];
		for (int pass = 0; pass < 3; pass++) {
			tmp[0] = curv[0] * 0.5f;
			tmp[n - 1] = curv[n - 1] * 0.5f;
			for (int i = 1; i < n - 1; i++) {
				tmp[i] = 0.25f * curv[i - 1] + 0.50f * curv[i] + 0.25f * curv[i + 1];
			}
			System.arraycopy(tmp, 0, curv, 0, n);
		}
		return curv;
	}
}
