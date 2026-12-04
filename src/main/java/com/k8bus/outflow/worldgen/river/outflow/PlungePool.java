package com.k8bus.outflow.worldgen.river.outflow;

/**
 * Parametry kotła eworsyjnego (basenu uderzeniowego) tworzonego u podnóża wysokiego wodospadu.
 */
public final class PlungePool {
	/** Współrzędna X środka kotła w blokach świata. */
	public final int centerX;
	/** Współrzędna Z środka kotła w blokach świata. */
	public final int centerZ;
	/** Poziom lustra wody w kotle. */
	public final int waterY;
	/** Promień lustra wody kotła w blokach. */
	public final float radius;
	/** Maksymalna głębokość kotła poniżej poziomu wody. */
	public final int depth;

	/** Tworzy opis kotła eworsyjnego o podanym położeniu, poziomie wody, promieniu i głębokości. */
	public PlungePool(int centerX, int centerZ, int waterY, float radius, int depth) {
		this.centerX = centerX;
		this.centerZ = centerZ;
		this.waterY = waterY;
		this.radius = radius;
		this.depth = depth;
	}
}
