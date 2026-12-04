package com.k8bus.outflow.worldgen.river.algebra;

/**
 * Rozwiązana sieć hydrograficzna na siatce algebraicznej całego {@code MegaRegion}.
 */
public final class SolvedDrainageNetwork {
	public final int side;
	public final int coreCells;
	public final int haloCells;
	public final int cellShift;
	public final int cellSize;
	public final int minBlockX;
	public final int minBlockZ;
	public final int seaLevel;
	public final int oceanWaterY;

	public final short[] prelimY;
	public final double[] filledZ;
	public final byte[] sinkType;
	public final int[] flowTo;
	public final int[] topoOrder;
	public final float[] dischargeQ;
	public final float[] areaMfd;
	public final float[] slopeS;
	public final boolean[] active;
	public final boolean[] incomingPortal;
	public final int[] strahler;
	public final int[] shreve;
	public final float[] fastScapeZ;
	public final int[] groundY3D;

	public final int maxStrahler;
	public final int activeNodeCount;
	public final float hortonRb;

	public SolvedDrainageNetwork(
			int side, int coreCells, int haloCells, int cellShift, int cellSize,
			int minBlockX, int minBlockZ, int seaLevel, int oceanWaterY,
			short[] prelimY, double[] filledZ, byte[] sinkType, int[] flowTo, int[] topoOrder,
			float[] dischargeQ, float[] areaMfd, float[] slopeS,
			boolean[] active, boolean[] incomingPortal,
			int[] strahler, int[] shreve, float[] fastScapeZ, int[] groundY3D,
			int maxStrahler, int activeNodeCount, float hortonRb
	) {
		this.side = side;
		this.coreCells = coreCells;
		this.haloCells = haloCells;
		this.cellShift = cellShift;
		this.cellSize = cellSize;
		this.minBlockX = minBlockX;
		this.minBlockZ = minBlockZ;
		this.seaLevel = seaLevel;
		this.oceanWaterY = oceanWaterY;
		this.prelimY = prelimY;
		this.filledZ = filledZ;
		this.sinkType = sinkType;
		this.flowTo = flowTo;
		this.topoOrder = topoOrder;
		this.dischargeQ = dischargeQ;
		this.areaMfd = areaMfd;
		this.slopeS = slopeS;
		this.active = active;
		this.incomingPortal = incomingPortal;
		this.strahler = strahler;
		this.shreve = shreve;
		this.fastScapeZ = fastScapeZ;
		this.groundY3D = groundY3D;
		this.maxStrahler = maxStrahler;
		this.activeNodeCount = activeNodeCount;
		this.hortonRb = hortonRb;
	}

	public float cellCenterX(int idx) {
		int px = idx % side;
		return minBlockX + ((px - haloCells) << cellShift) + (cellSize * 0.5f);
	}

	public float cellCenterZ(int idx) {
		int pz = idx / side;
		return minBlockZ + ((pz - haloCells) << cellShift) + (cellSize * 0.5f);
	}

	public boolean isInCore(int idx) {
		int px = idx % side;
		int pz = idx / side;
		return px >= haloCells && px < haloCells + coreCells
				&& pz >= haloCells && pz < haloCells + coreCells;
	}
}
