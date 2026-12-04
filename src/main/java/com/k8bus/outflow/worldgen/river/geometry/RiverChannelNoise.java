package com.k8bus.outflow.worldgen.river.geometry;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Funkcje szumowe i geometryczne linii brzegowej rzek: difeomorficzny domain warping,
 * modulacja szerokości brzegu, organiczne progi wodne oraz światowa fala meandrów.
 */
public final class RiverChannelNoise {
	/** Maksymalna szerokość strefy wygładzania brzegu uwzględniana w obwiedniach AABB. */
	public static final int MAX_BANK_PAD = 16;

	private RiverChannelNoise() {
	}

	public static float warpOffsetX(double wx, double wz, float scale) {
		float w1 = (WorldgenMath.valueNoise2D(wx * 0.018, wz * 0.018, 0x517CC1B727220A95L) - 0.5f) * 2.0f;
		float w2 = (WorldgenMath.valueNoise2D(wx * 0.048 + 13.7, wz * 0.048 - 7.3, 0x9E3779B97F4A7C15L) - 0.5f) * 2.0f;
		float w3 = (WorldgenMath.valueNoise2D(wx * 0.11 - 5.1, wz * 0.11 + 19.4, 0xBF58476D1CE4E5B9L) - 0.5f) * 2.0f;
		return (w1 * 0.76f + w2 * 0.19f + w3 * 0.05f) * scale;
	}

	public static float warpOffsetZ(double wx, double wz, float scale) {
		float w1 = (WorldgenMath.valueNoise2D(wx * 0.018 + 41.3, wz * 0.018 - 29.1, 0x94D049BB133111EBL) - 0.5f) * 2.0f;
		float w2 = (WorldgenMath.valueNoise2D(wx * 0.048 - 17.9, wz * 0.048 + 31.2, 0x2545F4914F6CDD1DL) - 0.5f) * 2.0f;
		float w3 = (WorldgenMath.valueNoise2D(wx * 0.11 + 8.6, wz * 0.11 - 11.8, 0xD1B54A32D192ED03L) - 0.5f) * 2.0f;
		return (w1 * 0.76f + w2 * 0.19f + w3 * 0.05f) * scale;
	}

	public static float warpScaleForWidth(float halfWidth) {
		return WorldgenMath.clamp(0.38f + halfWidth * 0.15f, 0.48f, 1.35f);
	}

	public static float shorelineWidthJitter(double wx, double wz, float halfWidth) {
		float broad = (WorldgenMath.valueNoise2D(wx * 0.032 + 7.2, wz * 0.032 - 11.4, 0x6A09E667F3BCC909L) - 0.5f) * 2.0f;
		float fine = (WorldgenMath.valueNoise2D(wx * 0.095 - 3.8, wz * 0.095 + 14.1, 0xBB67AE8584CAA73BL) - 0.5f) * 2.0f;
		float amp = WorldgenMath.clamp(halfWidth * 0.09f, 0.20f, 0.65f);
		return (broad * 0.78f + fine * 0.22f) * amp;
	}

	public static int organicWaterY(float waterYFloat, boolean hasSlope, int minWaterY, int wx, int wz) {
		if (!hasSlope || waterYFloat <= minWaterY + 0.05f) {
			return Math.max(minWaterY, Math.round(waterYFloat));
		}
		float riffle = (WorldgenMath.valueNoise2D(wx * 0.11, wz * 0.11, 0x3C6EF372FE94F82BL) - 0.5f) * 0.32f;
		return Math.max(minWaterY, Math.round(waterYFloat + riffle));
	}

	public static float computeNaturalBankWidth(float halfWidth, int overburden) {
		float base = WorldgenMath.clamp(halfWidth * 1.15f, 4.0f, 8.5f);
		float extra = overburden > 1 ? WorldgenMath.clamp((overburden - 1) * 0.75f, 0.0f, 7.5f) : 0.0f;
		return Math.min((float) MAX_BANK_PAD, base + extra);
	}

	public static float worldSpaceMeanderWave(double wx, double wz, float wavelength, long worldSeed) {
		double invL = 1.0 / Math.max(24.0, wavelength);
		float primary = (WorldgenMath.valueNoise2D(wx * invL * 1.65, wz * invL * 1.65, worldSeed ^ 0x517CC1B727220A95L) - 0.5f) * 2.0f;
		float secondary = (WorldgenMath.valueNoise2D(wx * invL * 3.4 + 19.1, wz * invL * 3.4 - 23.7, worldSeed ^ 0x94D049BB133111EBL) - 0.5f) * 2.0f;
		return WorldgenMath.clamp(primary * 1.15f + secondary * 0.35f, -1.25f, 1.25f);
	}
}
