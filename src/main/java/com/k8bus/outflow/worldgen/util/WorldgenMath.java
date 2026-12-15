package com.k8bus.outflow.worldgen.util;

/**
 * Wspólne deterministyczne funkcje matematyczne, interpolacyjne, haszujące oraz szumy proceduralne
 * współdzielone przez wszystkie podsystemy generowania świata (rzeki, lodowce, jeziora, regiony).
 */
public final class WorldgenMath {
	/** Tablica LUT 4096 próbek z interpolacją liniową dla fastSin/fastCos (maks. błąd < 3e-7, 100% deterministyczna). */
	private static final int TRIG_LUT_BITS = 12;
	private static final int TRIG_LUT_SIZE = 1 << TRIG_LUT_BITS;
	private static final int TRIG_LUT_MASK = TRIG_LUT_SIZE - 1;
	private static final double INV_TWO_PI_LUT = TRIG_LUT_SIZE / (Math.PI * 2.0);
	private static final float[] SIN_LUT = new float[TRIG_LUT_SIZE + 1];

	static {
		for (int i = 0; i <= TRIG_LUT_SIZE; i++) {
			SIN_LUT[i] = (float) Math.sin(i * (Math.PI * 2.0 / TRIG_LUT_SIZE));
		}
	}

	private WorldgenMath() {
	}

	public static int clampInt(int v, int lo, int hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}

	public static float clamp(float v, float lo, float hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}

	public static double clamp(double v, double lo, double hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}

	public static double clampDouble(double v, double lo, double hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}

	/** Gładka interpolacja Hermite'a (smoothstep) w zakresie [0, 1] między {@code edge0} a {@code edge1}. */
	public static double smoothstep(double edge0, double edge1, double x) {
		double t = (x - edge0) / (edge1 - edge0);
		if (t <= 0.0) return 0.0;
		if (t >= 1.0) return 1.0;
		return t * t * (3.0 - 2.0 * t);
	}

	/** Kwintyczny smoothstep klasy C² (Perlin smootherstep): {@code 6t^5 - 15t^4 + 10t^3}. */
	public static double smootherstep(double edge0, double edge1, double x) {
		double t = (x - edge0) / (edge1 - edge0);
		if (t <= 0.0) return 0.0;
		if (t >= 1.0) return 1.0;
		return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
	}

	/** Kwintyczny smoothstep klasy C² w wersji {@code float}. */
	public static float smootherstep(float edge0, float edge1, float x) {
		float t = clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
		return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f);
	}

	/** Kwintyczny smoothstep w przedziale {@code [0, 1]}. */
	public static float smootherstep01(float t) {
		t = clamp(t, 0.0f, 1.0f);
		return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f);
	}

	/** Szybki sinus z 4096-elementowej tablicy LUT z interpolacją liniową. */
	public static double fastSin(double rad) {
		double scaled = rad * INV_TWO_PI_LUT;
		long floor = (long) Math.floor(scaled);
		float frac = (float) (scaled - floor);
		int idx = (int) (floor & TRIG_LUT_MASK);
		float a = SIN_LUT[idx];
		return a + (SIN_LUT[idx + 1] - a) * frac;
	}

	/** Szybki cosinus oparty o {@link #fastSin(double)}. */
	public static double fastCos(double rad) {
		return fastSin(rad + (Math.PI * 0.5));
	}

	public static float fastHypot(float x, float z) {
		return (float) Math.sqrt((double) x * x + (double) z * z);
	}

	public static double fastHypot(double x, double z) {
		return Math.sqrt(x * x + z * z);
	}

	/** Funkcja mieszająca SplitMix64 (64-bitowy deterministyczny hash). */
	public static long mix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}

	/** Ciągły szum wartościowy 2D z kwintyczną interpolacją C² (brak artefaktów osiowych). */
	public static float valueNoise2D(double x, double z, long seed) {
		int ix = (int) Math.floor(x);
		int iz = (int) Math.floor(z);
		double fx = x - ix;
		double fz = z - iz;
		double ux = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
		double uz = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);
		double n00 = hash01(ix, iz, seed);
		double n10 = hash01(ix + 1, iz, seed);
		double n01 = hash01(ix, iz + 1, seed);
		double n11 = hash01(ix + 1, iz + 1, seed);
		double a = n00 + (n10 - n00) * ux;
		double b = n01 + (n11 - n01) * ux;
		return (float) (a + (b - a) * uz);
	}

	private static double hash01(int x, int z, long seed) {
		long h = mix64(seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xBF58476D1CE4E5B9L));
		return ((h >>> 40) & 0xFFFFFFL) / (double) 0x1000000L;
	}

	/** Dwuliniowy odczyt z siatki {@code float[w * h]} we współrzędnych zmiennoprzecinkowych komórek. */
	public static float sampleBilinearGrid(float[] grid, int w, int h, float fx, float fz) {
		int x0 = Math.max(0, Math.min(w - 2, (int) Math.floor(fx)));
		int z0 = Math.max(0, Math.min(h - 2, (int) Math.floor(fz)));
		float tx = clamp(fx - x0, 0.0f, 1.0f);
		float tz = clamp(fz - z0, 0.0f, 1.0f);
		int row0 = z0 * w + x0;
		int row1 = row0 + w;
		float v0 = grid[row0] + (grid[row0 + 1] - grid[row0]) * tx;
		float v1 = grid[row1] + (grid[row1 + 1] - grid[row1]) * tx;
		return v0 + (v1 - v0) * tz;
	}

	/**
	 * Deterministyczna wartość grzbietu komórkowego Woronoja ({@code F2 - F1}, ograniczona do [0, 1])
	 * wykorzystywana m.in. do generowania pęknięć i szczelin lodowcowych.
	 */
	public static double sampleVoronoiRidge(double x, double z, long seed) {
		int ix = (int) Math.floor(x);
		int iz = (int) Math.floor(z);
		double d1 = 1e9;
		double d2 = 1e9;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int cx = ix + dx;
				int cz = iz + dz;
				long h = mix64(seed ^ (cx * 0x9E3779B97F4A7C15L) ^ (cz * 0xBF58476D1CE4E5B9L));
				double px = cx + 0.12 + 0.76 * (((h >>> 40) & 0xFFFFL) / 65536.0);
				double pz = cz + 0.12 + 0.76 * (((h >>> 24) & 0xFFFFL) / 65536.0);
				double distSq = (x - px) * (x - px) + (z - pz) * (z - pz);
				if (distSq < d1) {
					d2 = d1;
					d1 = distSq;
				} else if (distSq < d2) {
					d2 = distSq;
				}
			}
		}
		return Math.min(1.0, (Math.sqrt(d2) - Math.sqrt(d1)) * 1.45);
	}

	/** Wielooktawowy, obracany nieokresowy szum fBm 2D z przedziału {@code [0..1]}. */
	public static double fbm2D(double x, double z, long seed, int octaves) {
		double sum = 0.0;
		double amp = 0.5;
		double norm = 0.0;
		double px = x;
		double pz = z;
		for (int i = 0; i < octaves; i++) {
			sum += valueNoise2D(px, pz, seed + i * 0x9E3779B97F4A7C15L) * amp;
			norm += amp;
			double nx = (px * 0.80 - pz * 0.60) * 2.07;
			double nz = (px * 0.60 + pz * 0.80) * 2.07;
			px = nx;
			pz = nz;
			amp *= 0.5;
		}
		return norm > 0.0 ? sum / norm : 0.5;
	}
}
