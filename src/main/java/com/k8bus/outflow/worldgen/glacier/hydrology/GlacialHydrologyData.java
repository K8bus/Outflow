package com.k8bus.outflow.worldgen.glacier.hydrology;

/**
 * Zestaw rozwiązanych kanałów glacjalnych oraz statystyk GlaDS dla jednego pola lodowca SIA.
 */
public final class GlacialHydrologyData {
	/** Pusta tablica kanałów glacjalnych. */
	public static final GlacialConduit[] EMPTY_CONDUITS = new GlacialConduit[0];

	public static final GlacialHydrologyData EMPTY = new GlacialHydrologyData(EMPTY_CONDUITS, 0, 0, 0, 0, 0, 0, 0);

	public final GlacialConduit[] conduits;
	public final int supraglacialCount;
	public final int englacialCount;
	public final int subglacialCount;
	public final int proglacialCount;
	public final int moulinCount;
	public final int cutAndClosureCount;
	public final int supercooledSegmentCount;

	public GlacialHydrologyData(
			GlacialConduit[] conduits,
			int supraglacialCount,
			int englacialCount,
			int subglacialCount,
			int proglacialCount
	) {
		this(conduits, supraglacialCount, englacialCount, subglacialCount, proglacialCount, 0, 0, 0);
	}

	public GlacialHydrologyData(
			GlacialConduit[] conduits,
			int supraglacialCount,
			int englacialCount,
			int subglacialCount,
			int proglacialCount,
			int moulinCount,
			int cutAndClosureCount,
			int supercooledSegmentCount
	) {
		this.conduits = conduits;
		this.supraglacialCount = supraglacialCount;
		this.englacialCount = englacialCount;
		this.subglacialCount = subglacialCount;
		this.proglacialCount = proglacialCount;
		this.moulinCount = moulinCount;
		this.cutAndClosureCount = cutAndClosureCount;
		this.supercooledSegmentCount = supercooledSegmentCount;
	}

	public boolean isEmpty() {
		return conduits.length == 0;
	}
}
