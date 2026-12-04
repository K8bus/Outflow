package com.k8bus.outflow.worldgen.river.geometry;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;

/**
 * Decymacja oraz terenowo bezpieczne upraszczanie (terrain-aware Ramer-Douglas-Peucker)
 * gęstych ścieżek kratowych A* z pełnym zachowaniem punktów zakotwiczonych.
 */
public final class PolylineSimplifier {
	private PolylineSimplifier() {
	}

	/**
	 * Upraszczanie / decymacja zbyt gęstych węzłów kratowych A* do gładkich punktów kontrolnych
	 * oddalonych o min. {@code minSpacing} bloków.
	 */
	public static int decimateControlPoints(
			float[] x,
			float[] z,
			float[] waterY,
			float[] halfW,
			float[] depth,
			float[] aux,
			boolean[] pinned,
			int n,
			float minSpacing
	) {
		if (n <= 4 || minSpacing <= 1.0f) {
			return n;
		}
		int out = 0;
		float lastX = x[0];
		float lastZ = z[0];
		out++;
		for (int i = 1; i < n - 1; i++) {
			boolean mustKeep = (pinned != null && pinned[i]);
			float dist = (float) Math.hypot(x[i] - lastX, z[i] - lastZ);
			if (mustKeep || dist >= minSpacing) {
				x[out] = x[i];
				z[out] = z[i];
				waterY[out] = waterY[i];
				if (halfW != null) halfW[out] = halfW[i];
				if (depth != null) depth[out] = depth[i];
				if (aux != null) aux[out] = aux[i];
				if (pinned != null) pinned[out] = pinned[i];
				lastX = x[i];
				lastZ = z[i];
				out++;
			}
		}
		x[out] = x[n - 1];
		z[out] = z[n - 1];
		waterY[out] = waterY[n - 1];
		if (halfW != null) halfW[out] = halfW[n - 1];
		if (depth != null) depth[out] = depth[n - 1];
		if (aux != null) aux[out] = aux[n - 1];
		if (pinned != null) pinned[out] = pinned[n - 1];
		return out + 1;
	}

	/**
	 * Terenowo bezpieczne upraszczanie (terrain-aware Ramer-Douglas-Peucker) gęstej ścieżki z A*.
	 */
	public static int simplifyTerrainSafe(
			float[] x,
			float[] z,
			float[] waterY,
			boolean[] pinned,
			int n,
			float maxDeviation,
			float minKeepDist,
			FastHeightSampler heightSampler
	) {
		if (n <= 3) {
			return n;
		}
		boolean[] keep = new boolean[n];
		keep[0] = true;
		keep[n - 1] = true;
		int[] gCache = new int[n];
		for (int i = 0; i < n; i++) {
			gCache[i] = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
			if (i > 0 && i < n - 1) {
				boolean mustKeep = (pinned != null && pinned[i]);
				if (mustKeep) {
					keep[i] = true;
				}
			}
		}

		int segStart = 0;
		for (int i = 1; i < n; i++) {
			if (keep[i]) {
				rdpTerrainRecursive(x, z, waterY, gCache, keep, segStart, i, maxDeviation, minKeepDist, heightSampler);
				segStart = i;
			}
		}

		int out = 0;
		for (int i = 0; i < n; i++) {
			if (!keep[i]) continue;
			x[out] = x[i];
			z[out] = z[i];
			waterY[out] = waterY[i];
			if (pinned != null) pinned[out] = pinned[i];
			out++;
		}
		return out;
	}

	private static void rdpTerrainRecursive(
			float[] x,
			float[] z,
			float[] waterY,
			int[] gCache,
			boolean[] keep,
			int a,
			int b,
			float maxDeviation,
			float minKeepDist,
			FastHeightSampler heightSampler
	) {
		if (b <= a + 1) {
			return;
		}
		float ax = x[a];
		float az = z[a];
		float dx = x[b] - ax;
		float dz = z[b] - az;
		float segLen = (float) Math.hypot(dx, dz);
		if (segLen < minKeepDist) {
			return;
		}
		float invLen = 1.0f / segLen;
		float maxDist = -1.0f;
		int splitIdx = -1;
		for (int i = a + 1; i < b; i++) {
			float d = Math.abs((x[i] - ax) * dz - (z[i] - az) * dx) * invLen;
			if (d > maxDist) {
				maxDist = d;
				splitIdx = i;
			}
		}
		boolean needSplit = maxDist > maxDeviation;
		if (!needSplit && segLen > minKeepDist * 1.6f) {
			int refG = Math.max(gCache[a], gCache[b]);
			float refW = Math.max(waterY[a], waterY[b]);
			int midG = heightSampler.sampleHeightQuantized(Math.round(ax + dx * 0.5f), Math.round(az + dz * 0.5f)) - 1;
			if (midG > refG + 1 && midG > refW + 2.0f) {
				needSplit = true;
			} else if (segLen > 24.0f) {
				int q1G = heightSampler.sampleHeightQuantized(Math.round(ax + dx * 0.25f), Math.round(az + dz * 0.25f)) - 1;
				int q3G = heightSampler.sampleHeightQuantized(Math.round(ax + dx * 0.75f), Math.round(az + dz * 0.75f)) - 1;
				if ((q1G > refG + 2 && q1G > refW + 2.0f) || (q3G > refG + 2 && q3G > refW + 2.0f)) {
					needSplit = true;
				}
			}
		}
		if (needSplit) {
			if (splitIdx <= a || splitIdx >= b) {
				splitIdx = (a + b) >>> 1;
			}
			keep[splitIdx] = true;
			rdpTerrainRecursive(x, z, waterY, gCache, keep, a, splitIdx, maxDeviation, minKeepDist, heightSampler);
			rdpTerrainRecursive(x, z, waterY, gCache, keep, splitIdx, b, maxDeviation, minKeepDist, heightSampler);
		}
	}
}
