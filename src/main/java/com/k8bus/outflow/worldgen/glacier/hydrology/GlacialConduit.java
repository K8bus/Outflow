package com.k8bus.outflow.worldgen.glacier.hydrology;

/**
 * Niemutowalny opis trójwymiarowego kanału/rzeki glacjalnej wraz z obwiednią 2D i parametrami fizycznymi GlaDS.
 */
public final class GlacialConduit {
	public final GlacialConduitKind kind;
	public final float[] nodeX;
	public final float[] nodeY;
	public final float[] nodeZ;
	public final float[] radius;
	public final float[] archHeight;
	public final boolean[] isMoulin;
	/**
	 * Dla {@link GlacialConduitKind#SUPRAGLACIAL}: głębokość termicznego wcięcia kanionu [bloki];
	 * dla {@link GlacialConduitKind#SUBGLACIAL} i {@link GlacialConduitKind#PROGLACIAL_OUTWASH}: krytyczna średnica ziarna
	 * Shieldsa {@code D_crit} [m] sterująca sortowaniem osadów dna.
	 */
	public final float[] incisionOrGrain;
	/** Flaga przechłodzenia glacjohydraulicznego Clausiusa–Clapeyrona ({@code Π > Ξ}) na stromym podjeździe podłoża. */
	public final boolean[] isSupercooled;
	/** {@code true}, gdy tunel englacjalny powstał w mechanizmie cut-and-closure z prawa płynięcia Glena. */
	public final boolean isCutAndClosure;
	/** Rząd Strahlera {@code ω} w dendrytycznym drzewie kanałów podglacjalnych. */
	public final int strahlerOrder;
	public final float peakFlux;
	public final int minBlockX;
	public final int maxBlockX;
	public final int minBlockZ;
	public final int maxBlockZ;
	/** Współrzędna bramy lodowcowej lub wylotu (do diagnostyki i komend). */
	public final int outletX;
	public final int outletY;
	public final int outletZ;

	public GlacialConduit(
			GlacialConduitKind kind,
			float[] nodeX,
			float[] nodeY,
			float[] nodeZ,
			float[] radius,
			float[] archHeight,
			boolean[] isMoulin,
			float peakFlux,
			int minBlockX,
			int maxBlockX,
			int minBlockZ,
			int maxBlockZ,
			int outletX,
			int outletY,
			int outletZ
	) {
		this(
				kind, nodeX, nodeY, nodeZ, radius, archHeight, isMoulin,
				new float[nodeX.length], new boolean[nodeX.length], false, 1,
				peakFlux, minBlockX, maxBlockX, minBlockZ, maxBlockZ, outletX, outletY, outletZ
		);
	}

	public GlacialConduit(
			GlacialConduitKind kind,
			float[] nodeX,
			float[] nodeY,
			float[] nodeZ,
			float[] radius,
			float[] archHeight,
			boolean[] isMoulin,
			float[] incisionOrGrain,
			boolean[] isSupercooled,
			boolean isCutAndClosure,
			int strahlerOrder,
			float peakFlux,
			int minBlockX,
			int maxBlockX,
			int minBlockZ,
			int maxBlockZ,
			int outletX,
			int outletY,
			int outletZ
	) {
		this.kind = kind;
		this.nodeX = nodeX;
		this.nodeY = nodeY;
		this.nodeZ = nodeZ;
		this.radius = radius;
		this.archHeight = archHeight;
		this.isMoulin = isMoulin;
		this.incisionOrGrain = incisionOrGrain;
		this.isSupercooled = isSupercooled;
		this.isCutAndClosure = isCutAndClosure;
		this.strahlerOrder = strahlerOrder;
		this.peakFlux = peakFlux;
		this.minBlockX = minBlockX;
		this.maxBlockX = maxBlockX;
		this.minBlockZ = minBlockZ;
		this.maxBlockZ = maxBlockZ;
		this.outletX = outletX;
		this.outletY = outletY;
		this.outletZ = outletZ;
	}

	public boolean intersectsBox(int x0, int x1, int z0, int z1) {
		return maxBlockX >= x0 && minBlockX <= x1 && maxBlockZ >= z0 && minBlockZ <= z1;
	}

	public boolean intersectsChunk(int chunkMinX, int chunkMinZ) {
		return intersectsBox(chunkMinX, chunkMinX + 15, chunkMinZ, chunkMinZ + 15);
	}
}
