package com.k8bus.outflow.worldgen.river.algebra;

/**
 * Pojedynczy ciągły odcinek rzeki wyodrębniony z drzewa zlewni (dekompozycja ciężkich ścieżek)
 * przed lub po ewolucji meandrowej IPS.
 */
public final class AlgebraicReach {
	public final int reachId;
	public final int strahlerOrder;
	public final int shreveMagnitude;
	public final boolean isTrueSource;
	public final boolean endsInOcean;
	public final boolean endsAtConfluence;
	public final boolean isOxbow;
	public final boolean startsAtLake;
	public final int sourceLakeStartX;
	public final int sourceLakeStartZ;
	public final float peakFlux;
	public final float[] x;
	public final float[] z;
	public final float[] waterY;
	public final float[] dischargeQ;
	public final float[] slopeS;
	public final float[] halfWidth;
	public final float[] depth;
	public final float[] shieldsGrainD;
	public final boolean[] pinned;
	public final boolean[] isOcean;

	public AlgebraicReach(
			int reachId, int strahlerOrder, int shreveMagnitude,
			boolean isTrueSource, boolean endsInOcean, boolean endsAtConfluence, boolean isOxbow,
			float peakFlux,
			float[] x, float[] z, float[] waterY, float[] dischargeQ, float[] slopeS,
			float[] halfWidth, float[] depth, float[] shieldsGrainD,
			boolean[] pinned, boolean[] isOcean
	) {
		this(
				reachId, strahlerOrder, shreveMagnitude,
				isTrueSource, endsInOcean, endsAtConfluence, isOxbow,
				false, 0, 0,
				peakFlux,
				x, z, waterY, dischargeQ, slopeS,
				halfWidth, depth, shieldsGrainD,
				pinned, isOcean
		);
	}

	public AlgebraicReach(
			int reachId, int strahlerOrder, int shreveMagnitude,
			boolean isTrueSource, boolean endsInOcean, boolean endsAtConfluence, boolean isOxbow,
			boolean startsAtLake, int sourceLakeStartX, int sourceLakeStartZ,
			float peakFlux,
			float[] x, float[] z, float[] waterY, float[] dischargeQ, float[] slopeS,
			float[] halfWidth, float[] depth, float[] shieldsGrainD,
			boolean[] pinned, boolean[] isOcean
	) {
		this.reachId = reachId;
		this.strahlerOrder = strahlerOrder;
		this.shreveMagnitude = shreveMagnitude;
		this.isTrueSource = isTrueSource;
		this.endsInOcean = endsInOcean;
		this.endsAtConfluence = endsAtConfluence;
		this.isOxbow = isOxbow;
		this.startsAtLake = startsAtLake;
		this.sourceLakeStartX = sourceLakeStartX;
		this.sourceLakeStartZ = sourceLakeStartZ;
		this.peakFlux = peakFlux;
		this.x = x;
		this.z = z;
		this.waterY = waterY;
		this.dischargeQ = dischargeQ;
		this.slopeS = slopeS;
		this.halfWidth = halfWidth;
		this.depth = depth;
		this.shieldsGrainD = shieldsGrainD;
		this.pinned = pinned;
		this.isOcean = isOcean;
	}
}
