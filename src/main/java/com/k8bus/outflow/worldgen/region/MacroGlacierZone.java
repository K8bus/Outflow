package com.k8bus.outflow.worldgen.region;

/**
 * Strefa lodowcowa lub strefa równinnych spiętrzeń lodu wewnątrz {@link MacroRegion}, przechowująca
 * regionalny budżet masy lodu, wektor naporu oraz docelową wysokość ściany dla rzeźbienia 3D poziomu Nano.
 */
public final class MacroGlacierZone {
	/** Współdzielona pusta tablica stref lodowcowych. */
	public static final MacroGlacierZone[] EMPTY = new MacroGlacierZone[0];

	/** Styl morfologiczny strefy lodowcowej. */
	public final MacroGlacierStyle style;
	/** Średnia współrzędna X środka strefy w blokach świata. */
	public final int centerX;
	/** Średnia współrzędna Z środka strefy w blokach świata. */
	public final int centerZ;
	/** Średnia wysokość bazowa Y strefy. */
	public final int baseY;
	/** Maksymalny strumień lodu z poziomu Mega w obrębie strefy. */
	public final float iceFlux;
	/** Docelowa wysokość ściany czołowej (w blokach) przeskalowana względem profilu. */
	public final float targetWallHeight;
	/** Składowa X znormalizowanego wektora naporu lodu. */
	public final float pushDirX;
	/** Składowa Z znormalizowanego wektora naporu lodu. */
	public final float pushDirZ;
	/** Minimalna współrzędna X obwiedni (AABB) strefy. */
	public final int minBlockX;
	/** Maksymalna współrzędna X obwiedni (AABB) strefy. */
	public final int maxBlockX;
	/** Minimalna współrzędna Z obwiedni (AABB) strefy. */
	public final int minBlockZ;
	/** Maksymalna współrzędna Z obwiedni (AABB) strefy. */
	public final int maxBlockZ;

	/** Tworzy opis strefy lodowcowej wraz z parametrami naporu i obwiednią AABB. */
	public MacroGlacierZone(
			MacroGlacierStyle style,
			int centerX,
			int centerZ,
			int baseY,
			float iceFlux,
			float targetWallHeight,
			float pushDirX,
			float pushDirZ,
			int minBlockX,
			int maxBlockX,
			int minBlockZ,
			int maxBlockZ
	) {
		this.style = style;
		this.centerX = centerX;
		this.centerZ = centerZ;
		this.baseY = baseY;
		this.iceFlux = iceFlux;
		this.targetWallHeight = targetWallHeight;
		this.pushDirX = pushDirX;
		this.pushDirZ = pushDirZ;
		this.minBlockX = minBlockX;
		this.maxBlockX = maxBlockX;
		this.minBlockZ = minBlockZ;
		this.maxBlockZ = maxBlockZ;
	}

	/** Sprawdza, czy obwiednia AABB strefy przecina zadany prostokąt w płaszczyźnie XZ. */
	public boolean intersectsBox(int x0, int x1, int z0, int z1) {
		return maxBlockX >= x0 && minBlockX <= x1 && maxBlockZ >= z0 && minBlockZ <= z1;
	}
}
