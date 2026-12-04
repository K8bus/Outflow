package com.k8bus.outflow.worldgen.river.algebra;

import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.config.RiverConfig;
import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Kalkulator geometrii hydraulicznej koryta rzecznego oparty o prawa Leopolda-Maddocka
 * ({@code W = a Q^b, H = c Q^f, v = k Q^m}), korektę równaniem Manninga
 * oraz kryterium transportu osadów Shieldsa ({@code D_crit = R_h S / 0.0825}).
 */
public final class HydraulicGeometry {
	private static final double LM_B = 0.50;
	private static final double LM_F = 0.40;
	private static final double LM_M = 0.10;
	private static final double MANNING_N = 0.035;
	private static final double SHIELDS_DENOM = 0.0825;

	private HydraulicGeometry() {
	}

	public record Hydraulics(float[] halfWidth, float[] depth, float[] shieldsGrainD) {
	}

	public static Hydraulics evaluateHydraulics(
			float[] x, float[] z, float[] waterY, float[] qCells, float[] slopeS, boolean[] isOcean, int len,
			boolean isTrueSource, boolean endsInOcean, boolean isMega
	) {
		float[] arc = new float[len];
		float totalArc = 0.0f;
		int firstOceanIdx = -1;
		for (int i = 0; i < len; i++) {
			if (i > 0) {
				totalArc += (float) Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
			}
			arc[i] = totalArc;
			if (isOcean[i] && firstOceanIdx < 0) {
				firstOceanIdx = i;
			}
		}

		float[] halfW = new float[len];
		float[] depth = new float[len];
		float[] shieldsD = new float[len];

		RiverConfig riverCfg = OutflowConfig.rivers();
		float widthScale = riverCfg.widthScale;
		float depthScale = riverCfg.depthScale;

		double aCoef = isMega ? 1.62 : 1.44;
		double cCoef = 0.72;
		double kCoef = 1.0 / (aCoef * cCoef);
		double qScale = isMega ? 0.34 : 0.22;
		float maxHalfW = (isMega ? 14.5f : 11.5f) * widthScale;
		float maxDepth = (isMega ? 6.8f : 5.5f) * depthScale;

		for (int i = 0; i < len; i++) {
			double Q = Math.max(2.0, qCells[i] * qScale);
			double W = aCoef * Math.pow(Q, LM_B);
			double H = cCoef * Math.pow(Q, LM_F);
			double vLM = kCoef * Math.pow(Q, LM_M);

			int i0 = Math.max(0, i - 3);
			int i1 = Math.min(len - 1, i + 3);
			double ds = Math.max(6.0, arc[i1] - arc[i0]);
			double localS = Math.max(slopeS[i] * 0.5, Math.max(3.0e-4, (waterY[i0] - waterY[i1]) / ds));

			double rh = (W * H) / Math.max(0.5, W + 2.0 * H);
			double vManning = (1.0 / MANNING_N) * Math.pow(rh, 2.0 / 3.0) * Math.sqrt(localS);
			double velRatio = WorldgenMath.clampDouble(vManning / Math.max(0.35, vLM), 0.72, 1.48);

			double wEff = (W / Math.pow(velRatio, 0.35)) * widthScale;
			double hEff = (H / Math.pow(velRatio, 0.15)) * depthScale;

			float hw = (float) WorldgenMath.clampDouble(wEff * 0.5, 1.0, maxHalfW);
			float d = (float) WorldgenMath.clampDouble(hEff, 1.0, maxDepth);

			if (isTrueSource && arc[i] < 38.0f) {
				float headTaper = 0.30f + 0.70f * WorldgenMath.smootherstep(0.0f, 38.0f, arc[i]);
				hw = Math.max(1.0f, hw * headTaper);
				d = Math.max(1.0f, d * (0.50f + 0.50f * WorldgenMath.smootherstep(0.0f, 30.0f, arc[i])));
			}

			if (endsInOcean) {
				float mouthArc = firstOceanIdx >= 0 ? arc[firstOceanIdx] : totalArc;
				float distToMouth = mouthArc - arc[i];
				if (distToMouth <= 68.0f) {
					float est = 1.0f - WorldgenMath.smootherstep(-10.0f, 68.0f, distToMouth);
					hw *= (1.0f + est * 0.80f);
					d += est * 1.35f * depthScale;
				}
			}

			double rhEff = (2.0 * hw * d) / Math.max(0.5, 2.0 * hw + 2.0 * d);
			double dCrit = (rhEff * localS) / SHIELDS_DENOM;

			halfW[i] = hw;
			depth[i] = d;
			shieldsD[i] = (float) WorldgenMath.clampDouble(dCrit, 0.0005, 2.5);
		}

		return new Hydraulics(halfW, depth, shieldsD);
	}
}
