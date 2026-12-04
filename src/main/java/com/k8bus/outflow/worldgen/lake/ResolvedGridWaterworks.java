package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverData;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverSystem;

/**
 * Rozwiązany zestaw niecek jezior oraz rzek odpływowych obowiązujący w danej komórce siatki
 * po deduplikacji między sąsiednimi komórkami 3x3 i filtracji względem granic regionu.
 */
public record ResolvedGridWaterworks(
		LakeBasinData[] lakes,
		OutflowRiverData[] rivers,
		LakeBasinData[] neighborhoodLakes
) {
	/** Pusty obiekt sieci wodnej zwracany, gdy w regionie nie ma ani jezior, ani rzek. */
	public static final ResolvedGridWaterworks EMPTY = new ResolvedGridWaterworks(
			LakeBasinData.EMPTY_LAKES,
			OutflowRiverSystem.EMPTY_RIVERS,
			LakeBasinData.EMPTY_LAKES
	);
}
