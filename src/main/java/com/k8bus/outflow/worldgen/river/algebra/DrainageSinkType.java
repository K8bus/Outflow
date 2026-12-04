package com.k8bus.outflow.worldgen.river.algebra;

/**
 * Stałe klasyfikacji ujść (korzeni drzewa zlewni) oraz 8-spójnego sąsiedztwa D8/MFD
 * współdzielone przez solver sieci spływu, trasowanie dolinowe A* oraz router przelewów jezior.
 */
public final class DrainageSinkType {
	/** Brak ujścia (węzeł wewnętrzny). */
	public static final byte SINK_NONE = 0;
	/** Prawdziwe ujście do otwartego oceanu (korzeń drzewa). */
	public static final byte SINK_OCEAN = 1;
	/** Kontynentalny portal wyjściowy PetaRegion (korzeń drzewa). */
	public static final byte SINK_PORTAL = 2;
	/** Wyjście poza zewnętrzny margines halo MegaRegionu (korzeń drzewa). */
	public static final byte SINK_HALO = 3;

	/** 8-spójne sąsiedztwo D8/MFD (oś X). */
	public static final int[] DX8 = {-1, 0, 1, -1, 1, -1, 0, 1};
	/** 8-spójne sąsiedztwo D8/MFD (oś Z). */
	public static final int[] DZ8 = {-1, -1, -1, 0, 0, 1, 1, 1};
	/** Odległości euklidesowe w komórkach dla 8 kierunków sąsiedztwa. */
	public static final double[] STEP_DIST8 = {
			Math.sqrt(2.0), 1.0, Math.sqrt(2.0),
			1.0,                 1.0,
			Math.sqrt(2.0), 1.0, Math.sqrt(2.0)
	};

	private DrainageSinkType() {
	}

	public static double distCells(int x0, int z0, int x1, int z1) {
		int dx = Math.abs(x1 - x0);
		int dz = Math.abs(z1 - z0);
		return (dx != 0 && dz != 0) ? Math.sqrt(2.0) : 1.0;
	}
}
