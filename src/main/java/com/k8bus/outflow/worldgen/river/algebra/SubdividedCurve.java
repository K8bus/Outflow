package com.k8bus.outflow.worldgen.river.algebra;

/**
 * Zagęszczona krzywa dolinowa (krok ~8 bloków) przekazywana pomiędzy routerem 3D A*,
 * kalkulatorem hydrauliki Leopolda-Maddocka oraz silnikiem meandrowania IPS.
 */
public record SubdividedCurve(
		float[] x,
		float[] z,
		float[] waterY,
		float[] q,
		float[] s,
		boolean[] pinned,
		boolean[] isOcean,
		int len
) {
}
