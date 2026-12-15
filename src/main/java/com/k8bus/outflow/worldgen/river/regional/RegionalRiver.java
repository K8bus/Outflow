package com.k8bus.outflow.worldgen.river.regional;

import com.k8bus.outflow.worldgen.river.geometry.RiverChannelNoise;

/**
 * Niemutowalny opis pojedynczej gęsto próbkowanej (Catmull-Rom) rzeki algebraicznej lub starorzecza.
 */
public final class RegionalRiver {
	public final int riverId;
	public final int strahlerOrder;
	public final int shreveMagnitude;
	public final boolean isOxbow;
	public final boolean isLakeOutflow;
	public final int sourceLakeStartX;
	public final int sourceLakeStartZ;
	public final float[] nodeX;
	public final float[] nodeZ;
	/** Ciągły profil wysokości lustra wody (FastScape + korekta brzegowa). */
	public final float[] waterYFloat;
	/** Inkluzywna wysokość Y najwyższego bloku wody w każdym węźle (dla oceanu {@code seaLevel - 1 = 62}). */
	public final int[] waterY;
	public final float[] halfWidth;
	public final float[] depth;
	/** Znakowana gładka krzywizna osi w węźle ({@code > 0} łuk w prawo -> prawa strona to łacha odkładcza). */
	public final float[] curvature;
	/** Krytyczna średnica ziarna Shieldsa {@code D_crit} [m] w każdym węźle (steruje sortowaniem osadów dna). */
	public final float[] shieldsGrainD;
	/** Czy węzeł leży w strefie estuarium/ujścia oceanicznego. */
	public final boolean[] isEstuary;
	public final float peakFlux;
	public final boolean isCoastalMeander;
	public final boolean reachesOcean;
	public final int minBlockX;
	public final int maxBlockX;
	public final int minBlockZ;
	public final int maxBlockZ;
	/** Maksymalny zasięg boczny zboczy doliny erozyjnej tej rzeki (w blokach od krawędzi lustra wody). */
	public final int bankPad;
	/** Maksymalna głębokość wcięcia erozyjnego obsługiwana przez zbocza tej rzeki. */
	public final float maxIncision;
	/** Stała bezpieczna skala difeomorficznego domain warpingu tej rzeki. */
	public final float warpScale;

	public RegionalRiver(
			int riverId,
			int strahlerOrder,
			int shreveMagnitude,
			boolean isOxbow,
			float[] nodeX,
			float[] nodeZ,
			float[] waterYFloat,
			int[] waterY,
			float[] halfWidth,
			float[] depth,
			float[] curvature,
			float[] shieldsGrainD,
			boolean[] isEstuary,
			float peakFlux,
			boolean isCoastalMeander,
			boolean reachesOcean,
			int minBlockX,
			int maxBlockX,
			int minBlockZ,
			int maxBlockZ
	) {
		this(
				riverId, strahlerOrder, shreveMagnitude, isOxbow,
				false, 0, 0,
				nodeX, nodeZ, waterYFloat, waterY, halfWidth, depth, curvature, shieldsGrainD, isEstuary,
				peakFlux, isCoastalMeander, reachesOcean,
				minBlockX, maxBlockX, minBlockZ, maxBlockZ,
				RiverChannelNoise.MAX_BANK_PAD, 14.0f
		);
	}

	public RegionalRiver(
			int riverId,
			int strahlerOrder,
			int shreveMagnitude,
			boolean isOxbow,
			boolean isLakeOutflow,
			int sourceLakeStartX,
			int sourceLakeStartZ,
			float[] nodeX,
			float[] nodeZ,
			float[] waterYFloat,
			int[] waterY,
			float[] halfWidth,
			float[] depth,
			float[] curvature,
			float[] shieldsGrainD,
			boolean[] isEstuary,
			float peakFlux,
			boolean isCoastalMeander,
			boolean reachesOcean,
			int minBlockX,
			int maxBlockX,
			int minBlockZ,
			int maxBlockZ
	) {
		this(
				riverId, strahlerOrder, shreveMagnitude, isOxbow,
				isLakeOutflow, sourceLakeStartX, sourceLakeStartZ,
				nodeX, nodeZ, waterYFloat, waterY, halfWidth, depth, curvature, shieldsGrainD, isEstuary,
				peakFlux, isCoastalMeander, reachesOcean,
				minBlockX, maxBlockX, minBlockZ, maxBlockZ,
				RiverChannelNoise.MAX_BANK_PAD, 14.0f
		);
	}

	public RegionalRiver(
			int riverId,
			int strahlerOrder,
			int shreveMagnitude,
			boolean isOxbow,
			boolean isLakeOutflow,
			int sourceLakeStartX,
			int sourceLakeStartZ,
			float[] nodeX,
			float[] nodeZ,
			float[] waterYFloat,
			int[] waterY,
			float[] halfWidth,
			float[] depth,
			float[] curvature,
			float[] shieldsGrainD,
			boolean[] isEstuary,
			float peakFlux,
			boolean isCoastalMeander,
			boolean reachesOcean,
			int minBlockX,
			int maxBlockX,
			int minBlockZ,
			int maxBlockZ,
			int bankPad,
			float maxIncision
	) {
		this.riverId = riverId;
		this.strahlerOrder = strahlerOrder;
		this.shreveMagnitude = shreveMagnitude;
		this.isOxbow = isOxbow;
		this.isLakeOutflow = isLakeOutflow;
		this.sourceLakeStartX = sourceLakeStartX;
		this.sourceLakeStartZ = sourceLakeStartZ;
		this.nodeX = nodeX;
		this.nodeZ = nodeZ;
		this.waterYFloat = waterYFloat;
		this.waterY = waterY;
		this.halfWidth = halfWidth;
		this.depth = depth;
		this.curvature = curvature;
		this.shieldsGrainD = shieldsGrainD;
		this.isEstuary = isEstuary;
		this.peakFlux = peakFlux;
		this.isCoastalMeander = isCoastalMeander;
		this.reachesOcean = reachesOcean;
		this.minBlockX = minBlockX;
		this.maxBlockX = maxBlockX;
		this.minBlockZ = minBlockZ;
		this.maxBlockZ = maxBlockZ;
		this.bankPad = bankPad;
		this.maxIncision = maxIncision;
		float meanHw = 3.0f;
		if (halfWidth.length > 0) {
			float sum = 0.0f;
			for (float hw : halfWidth) {
				sum += hw;
			}
			meanHw = sum / halfWidth.length;
		}
		this.warpScale = RiverChannelNoise.warpScaleForWidth(meanHw) * (isOxbow ? 0.65f : 1.0f);
	}

	public boolean intersectsBox(int x0, int x1, int z0, int z1) {
		if (maxBlockX < x0 || minBlockX > x1 || maxBlockZ < z0 || minBlockZ > z1) {
			return false;
		}
		int n = nodeX.length;
		if (n < 2) {
			return true;
		}
		float extra = bankPad + warpScale + 4.0f;
		for (int s = 0; s < n - 1; s++) {
			float pad = Math.max(halfWidth[s], halfWidth[s + 1]) + extra;
			float sx0 = Math.min(nodeX[s], nodeX[s + 1]) - pad;
			float sx1 = Math.max(nodeX[s], nodeX[s + 1]) + pad;
			float sz0 = Math.min(nodeZ[s], nodeZ[s + 1]) - pad;
			float sz1 = Math.max(nodeZ[s], nodeZ[s + 1]) + pad;
			if (sx1 >= x0 && sx0 <= x1 && sz1 >= z0 && sz0 <= z1) {
				return true;
			}
		}
		return false;
	}

	public boolean intersectsChunk(int chunkMinX, int chunkMinZ) {
		return intersectsBox(chunkMinX, chunkMinX + 15, chunkMinZ, chunkMinZ + 15);
	}

	/**
	 * Sprawdza dla {@code LakeStructureGuard}, czy koryto rzeki przecina kolumnę {@code (wx, wz)}
	 * w zakresie pionowym {@code [minY, maxY]}.
	 */
	public boolean floodsVerticalRangeAt(int wx, int wz, int minY, int maxY) {
		if (wx < minBlockX || wx > maxBlockX || wz < minBlockZ || wz > maxBlockZ) {
			return false;
		}
		int n = nodeX.length;
		for (int s = 0; s < n - 1; s++) {
			float ax = nodeX[s];
			float az = nodeZ[s];
			float bx = nodeX[s + 1];
			float bz = nodeZ[s + 1];
			float maxHw = Math.max(halfWidth[s], halfWidth[s + 1]) + warpScale + 3.0f;
			if (wx < Math.min(ax, bx) - maxHw || wx > Math.max(ax, bx) + maxHw
					|| wz < Math.min(az, bz) - maxHw || wz > Math.max(az, bz) + maxHw) {
				continue;
			}
			float dx = bx - ax;
			float dz = bz - az;
			float lenSq = dx * dx + dz * dz;
			float t = lenSq > 1.0e-5f ? ((wx - ax) * dx + (wz - az) * dz) / lenSq : 0.0f;
			if (t < 0.0f) t = 0.0f;
			else if (t > 1.0f) t = 1.0f;
			float px = ax + dx * t;
			float pz = az + dz * t;
			float dist = (float) Math.hypot(wx - px, wz - pz);
			float hw = halfWidth[s] + (halfWidth[s + 1] - halfWidth[s]) * t;
			if (dist <= hw + warpScale + 1.8f) {
				int wy = Math.round(waterYFloat[s] + (waterYFloat[s + 1] - waterYFloat[s]) * t);
				float d = depth[s] + (depth[s + 1] - depth[s]) * t;
				int bedY = wy - (int) Math.ceil(d) - 1;
				if (maxY >= bedY && minY <= wy + 4) {
					return true;
				}
			}
		}
		return false;
	}
}
