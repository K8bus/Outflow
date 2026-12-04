package com.k8bus.outflow.worldgen.region;

/**
 * Korytarz rzeczny przycięty do granic bieżącego {@link MacroRegion} — wstępnie wyznaczony ze szkieletu
 * spływu D8 i portali granicznych poziomu Mega, gotowy do zagęszczenia algorytmem 3D.
 */
public final class MacroRiverCorridor {
	/** Współdzielona pusta tablica korytarzy rzecznych. */
	public static final MacroRiverCorridor[] EMPTY = new MacroRiverCorridor[0];

	/** Identyfikator korytarza (powiązany z komórką źródłową siatki Mega). */
	public final int corridorId;
	/** Współrzędne X kolejnych węzłów osi korytarza w blokach świata. */
	public final int[] nodeX;
	/** Współrzędne Z kolejnych węzłów osi korytarza w blokach świata. */
	public final int[] nodeZ;
	/** Szacowane wysokości Y powierzchni w kolejnych węzłach korytarza. */
	public final int[] estY;
	/** Szacowane połowy szerokości koryta (w blokach) w kolejnych węzłach. */
	public final float[] halfWidth;
	/** Maksymalny strumień wody zarejestrowany w tym odcinku korytarza. */
	public final float peakFlux;
	/** Minimalna współrzędna X obwiedni (AABB) korytarza. */
	public final int minBlockX;
	/** Maksymalna współrzędna X obwiedni (AABB) korytarza. */
	public final int maxBlockX;
	/** Minimalna współrzędna Z obwiedni (AABB) korytarza. */
	public final int minBlockZ;
	/** Maksymalna współrzędna Z obwiedni (AABB) korytarza. */
	public final int maxBlockZ;

	/** Tworzy niemutowalny opis korytarza rzecznego wraz z jego obwiednią AABB. */
	public MacroRiverCorridor(
			int corridorId,
			int[] nodeX,
			int[] nodeZ,
			int[] estY,
			float[] halfWidth,
			float peakFlux,
			int minBlockX,
			int maxBlockX,
			int minBlockZ,
			int maxBlockZ
	) {
		this.corridorId = corridorId;
		this.nodeX = nodeX;
		this.nodeZ = nodeZ;
		this.estY = estY;
		this.halfWidth = halfWidth;
		this.peakFlux = peakFlux;
		this.minBlockX = minBlockX;
		this.maxBlockX = maxBlockX;
		this.minBlockZ = minBlockZ;
		this.maxBlockZ = maxBlockZ;
	}

	/** Sprawdza, czy obwiednia AABB korytarza przecina zadany prostokąt w płaszczyźnie XZ. */
	public boolean intersectsBox(int x0, int x1, int z0, int z1) {
		return maxBlockX >= x0 && minBlockX <= x1 && maxBlockZ >= z0 && minBlockZ <= z1;
	}
}
