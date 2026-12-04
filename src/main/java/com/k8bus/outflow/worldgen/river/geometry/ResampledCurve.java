package com.k8bus.outflow.worldgen.river.geometry;

/**
 * Wynik gęstego próbkowania krzywej koryta rzecznego splajnem dośrodkowym Catmull-Rom.
 */
public final class ResampledCurve {
	public final float[] x;
	public final float[] z;
	public final float[] waterY;
	public final float[] halfWidth;
	public final float[] depth;
	/** Wartość pomocnicza (np. współczynnik estuarium lub flaga wodospadu w zakresie 0..1). */
	public final float[] aux;
	public final float[] curvature;

	public ResampledCurve(
			float[] x,
			float[] z,
			float[] waterY,
			float[] halfWidth,
			float[] depth,
			float[] aux,
			float[] curvature
	) {
		this.x = x;
		this.z = z;
		this.waterY = waterY;
		this.halfWidth = halfWidth;
		this.depth = depth;
		this.aux = aux;
		this.curvature = curvature;
	}
}
