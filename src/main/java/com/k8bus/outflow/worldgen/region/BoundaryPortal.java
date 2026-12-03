package com.k8bus.outflow.worldgen.region;

/**
 * Deterministyczny punkt przekroczenia granicy przez rzekę lub lodowiec, wyznaczany przez
 * {@link MegaRegion} dokładnie na wspólnej krawędzi dwóch sąsiednich regionów {@link MacroRegion}.
 *
 * <p>Ponieważ {@link MegaRegion} raz wyznacza zarówno poziome współrzędne przekroczenia, jak i
 * zweryfikowaną w 3D wysokość powierzchni {@code surfaceY} na wspólnej krawędzi, sąsiednie
 * {@link MacroRegion} mogą rozwiązywać swoje wewnętrzne przebiegi całkowicie niezależnie i
 * równolegle (brak cyklicznych zależności, brak zakleszczeń w C2ME oraz bezszwowe, wielotysięczne
 * rzeki i lodowce).
 *
 * @param kind       rodzaj przepływu przekraczającego granicę (rzeka lub jęzor lodowcowy)
 * @param side       krawędź regionu {@link MacroRegion}, na której leży portal
 * @param outgoing   {@code true}, jeśli przepływ wychodzi z danego regionu Macro; {@code false}, jeśli do niego wpływa
 * @param blockX     współrzędna X punktu przekroczenia w blokach świata
 * @param blockZ     współrzędna Z punktu przekroczenia w blokach świata
 * @param surfaceY   zweryfikowana w 3D wysokość powierzchni terenu w punkcie przekroczenia
 * @param waterFlux  skumulowany strumień wody z poziomu {@link MegaRegion}
 * @param iceFlux    skumulowany strumień lodu z poziomu {@link MegaRegion}
 * @param flowDirX   składowa X znormalizowanego kierunku przepływu przez krawędź
 * @param flowDirZ   składowa Z znormalizowanego kierunku przepływu przez krawędź
 * @param corridorId deterministyczny identyfikator korytarza przepływu łączący oba sąsiednie regiony
 */
public record BoundaryPortal(
		PortalKind kind,
		EdgeSide side,
		boolean outgoing,
		int blockX,
		int blockZ,
		int surfaceY,
		float waterFlux,
		float iceFlux,
		float flowDirX,
		float flowDirZ,
		int corridorId
) {
	/**
	 * Rodzaj przepływu reprezentowanego przez portal graniczny.
	 */
	public enum PortalKind {
		/** Przepływ rzeczny (woda ciekła). */
		RIVER,
		/** Przepływ mas lodu (lodowiec dolinny). */
		GLACIER_FLOW
	}

	/**
	 * Strona (krawędź) regionu {@link MacroRegion}, przez którą przechodzi portal.
	 */
	public enum EdgeSide {
		/** Zachodnia krawędź regionu (mniejsze X). */
		WEST,
		/** Wschodnia krawędź regionu (większe X). */
		EAST,
		/** Północna krawędź regionu (mniejsze Z). */
		NORTH,
		/** Południowa krawędź regionu (większe Z). */
		SOUTH;

		/**
		 * Zwraca przeciwną krawędź (odpowiadającą stronie tego samego portalu w sąsiednim regionie).
		 */
		public EdgeSide opposite() {
			return switch (this) {
				case WEST -> EAST;
				case EAST -> WEST;
				case NORTH -> SOUTH;
				case SOUTH -> NORTH;
			};
		}
	}

	/**
	 * Szacowana połowa szerokości rzeki (w blokach) wyliczana płynnie ze skumulowanego strumienia wody z poziomu Mega.
	 */
	public float estimatedRiverHalfWidth() {
		float flux = Math.max(1.0f, waterFlux);
		return Math.min(22.0f, 2.0f + (float) Math.sqrt(flux) * 0.72f);
	}

	/**
	 * Szacowana wysokość czołowego klifu lodowca (w blokach) wyliczana ze skumulowanego strumienia lodu z poziomu Mega
	 * i skalowana parametrem {@link RegionProfile#baseMaxIceWallHeight} aktywnego profilu.
	 */
	public float estimatedGlacierWallHeight(RegionProfile profile) {
		float normalized = Math.min(1.0f, (float) Math.sqrt(Math.max(1.0f, iceFlux) / 64.0f));
		return 12.0f + normalized * (profile.baseMaxIceWallHeight - 12.0f);
	}
}
