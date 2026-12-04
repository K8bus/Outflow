package com.k8bus.outflow.worldgen.glacier.hydrology;

import java.util.Arrays;

/**
 * 3D próbkowanie krzywą dośrodkową Catmull-Rom ({@code α = 0.5}), wygładzanie podglacjalnego profilu dna
 * oraz finalizacja obwiedni AABB i instancji {@link GlacialConduit}.
 */
final class GlacialConduitSpline3D {
	private GlacialConduitSpline3D() {
	}

	/** Wynik 3D próbkowania krzywą dośrodkową Catmull-Rom (Centripetal α = 0.5). */
	static final class Resampled3D {
		final int n;
		final float[] x;
		final float[] y;
		final float[] z;
		final float[] radius;
		final float[] archHeight;
		final float[] aux;
		final boolean[] isMoulin;
		final boolean[] isSupercooled;

		Resampled3D(
				int n,
				float[] x,
				float[] y,
				float[] z,
				float[] radius,
				float[] archHeight,
				float[] aux,
				boolean[] isMoulin,
				boolean[] isSupercooled
		) {
			this.n = n;
			this.x = x;
			this.y = y;
			this.z = z;
			this.radius = radius;
			this.archHeight = archHeight;
			this.aux = aux;
			this.isMoulin = isMoulin;
			this.isSupercooled = isSupercooled;
		}
	}

	static void smoothSubglacialBedProfile(float[] y) {
		if (y.length < 4) return;
		float[] tmp = new float[y.length];
		tmp[0] = y[0];
		tmp[y.length - 1] = y[y.length - 1];
		for (int i = 1; i < y.length - 1; i++) {
			tmp[i] = 0.20f * y[i - 1] + 0.60f * y[i] + 0.20f * y[i + 1];
		}
		System.arraycopy(tmp, 0, y, 0, y.length);
	}

	/**
	 * Gęste 3D próbkowanie krzywą dośrodkową Catmull-Rom ({@code α = 0.5}), eliminujące kanciastość
	 * siatki 8-blokowej przy zachowaniu dokładnych współrzędnych wlotów, węzłów i bram lodowcowych.
	 * Dla {@code monotonicY == false} (kanały podglacjalne R-channels) dopuszcza fizyczny spływ pod
	 * górę przez progi podłoża skalnego sterowany potencjałem Shreve'a!
	 */
	static Resampled3D resampleCatmullRom3D(
			float[] inX,
			float[] inY,
			float[] inZ,
			float[] inRad,
			float[] inArch,
			float[] inAux,
			boolean[] inMoulin,
			boolean[] inSuper,
			float targetSpacing,
			boolean monotonicY,
			boolean keepSteepStart
	) {
		int m = inX.length;
		if (m < 2) {
			return new Resampled3D(m, inX, inY, inZ, inRad, inArch, inAux, inMoulin, inSuper);
		}
		int cap = Math.max(16, m * 4);
		float[] ox = new float[cap];
		float[] oy = new float[cap];
		float[] oz = new float[cap];
		float[] orad = new float[cap];
		float[] oarch = new float[cap];
		float[] oaux = new float[cap];
		boolean[] omoulin = new boolean[cap];
		boolean[] osuper = new boolean[cap];
		int len = 0;

		for (int i = 0; i < m - 1; i++) {
			float x1 = inX[i], y1 = inY[i], z1 = inZ[i];
			float x2 = inX[i + 1], y2 = inY[i + 1], z2 = inZ[i + 1];

			float x0 = i > 0 ? inX[i - 1] : (2.0f * x1 - x2);
			float y0 = i > 0 ? inY[i - 1] : (2.0f * y1 - y2);
			float z0 = i > 0 ? inZ[i - 1] : (2.0f * z1 - z2);
			float x3 = i + 2 < m ? inX[i + 2] : (2.0f * x2 - x1);
			float y3 = i + 2 < m ? inY[i + 2] : (2.0f * y2 - y1);
			float z3 = i + 2 < m ? inZ[i + 2] : (2.0f * z2 - z1);

			float segLen = (float) Math.hypot(x2 - x1, z2 - z1);
			int steps = Math.max(1, Math.min(10, Math.round(segLen / Math.max(1.2f, targetSpacing))));

			float dt0 = (float) Math.sqrt(Math.max(0.04, Math.hypot(x1 - x0, z1 - z0)));
			float dt1 = (float) Math.sqrt(Math.max(0.04, segLen));
			float dt2 = (float) Math.sqrt(Math.max(0.04, Math.hypot(x3 - x2, z3 - z2)));
			float t0 = 0.0f;
			float t1 = dt0;
			float t2 = t1 + dt1;
			float t3 = t2 + dt2;

			boolean linearOnly = (keepSteepStart && i == 0) || m == 2;
			int startStep = i == 0 ? 0 : 1;

			for (int s = startStep; s <= steps; s++) {
				float u = s / (float) steps;
				float uSmooth = u * u * (3.0f - 2.0f * u);
				float px;
				float py;
				float pz;
				if (linearOnly) {
					px = x1 + (x2 - x1) * u;
					py = y1 + (y2 - y1) * u;
					pz = z1 + (z2 - z1) * u;
				} else {
					float t = t1 + (t2 - t1) * u;
					px = evalCentripetalCR(x0, x1, x2, x3, t0, t1, t2, t3, t);
					pz = evalCentripetalCR(z0, z1, z2, z3, t0, t1, t2, t3, t);
					// Interpolacja wysokości bez przerzutów splajnu
					py = y1 + (y2 - y1) * uSmooth;
				}
				if (monotonicY && len > 0 && py > oy[len - 1]) {
					py = oy[len - 1];
				}
				float prad = inRad[i] + (inRad[i + 1] - inRad[i]) * uSmooth;
				float parch = inArch[i] + (inArch[i + 1] - inArch[i]) * uSmooth;
				float paux = inAux[i] + (inAux[i + 1] - inAux[i]) * u;
				boolean pm = (u <= 0.35f && inMoulin[i]) || (u >= 0.65f && inMoulin[i + 1]);
				boolean ps = (u <= 0.5f ? inSuper[i] : inSuper[i + 1]);

				if (len == ox.length) {
					int ncap = ox.length << 1;
					ox = Arrays.copyOf(ox, ncap);
					oy = Arrays.copyOf(oy, ncap);
					oz = Arrays.copyOf(oz, ncap);
					orad = Arrays.copyOf(orad, ncap);
					oarch = Arrays.copyOf(oarch, ncap);
					oaux = Arrays.copyOf(oaux, ncap);
					omoulin = Arrays.copyOf(omoulin, ncap);
					osuper = Arrays.copyOf(osuper, ncap);
				}
				ox[len] = px;
				oy[len] = py;
				oz[len] = pz;
				orad[len] = prad;
				oarch[len] = parch;
				oaux[len] = paux;
				omoulin[len] = pm;
				osuper[len] = ps;
				len++;
			}
		}

		return new Resampled3D(
				len,
				Arrays.copyOf(ox, len),
				Arrays.copyOf(oy, len),
				Arrays.copyOf(oz, len),
				Arrays.copyOf(orad, len),
				Arrays.copyOf(oarch, len),
				Arrays.copyOf(oaux, len),
				Arrays.copyOf(omoulin, len),
				Arrays.copyOf(osuper, len)
		);
	}

	private static float evalCentripetalCR(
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

	static GlacialConduit finishConduit(
			GlacialConduitKind kind,
			Resampled3D sm,
			float peakFlux,
			boolean isCutAndClosure,
			int strahlerOrder
	) {
		int minX = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (int i = 0; i < sm.n; i++) {
			int pad = (int) Math.ceil(sm.radius[i]) + 5;
			minX = Math.min(minX, (int) Math.floor(sm.x[i]) - pad);
			maxX = Math.max(maxX, (int) Math.ceil(sm.x[i]) + pad);
			minZ = Math.min(minZ, (int) Math.floor(sm.z[i]) - pad);
			maxZ = Math.max(maxZ, (int) Math.ceil(sm.z[i]) + pad);
		}
		int last = sm.n - 1;
		return new GlacialConduit(
				kind,
				sm.x, sm.y, sm.z,
				sm.radius, sm.archHeight, sm.isMoulin,
				sm.aux, sm.isSupercooled, isCutAndClosure, strahlerOrder,
				peakFlux,
				minX, maxX, minZ, maxZ,
				Math.round(sm.x[last]), Math.round(sm.y[last]), Math.round(sm.z[last])
		);
	}
}
