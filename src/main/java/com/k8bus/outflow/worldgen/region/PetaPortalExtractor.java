package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.config.OutflowConfig;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.List;

/**
 * Ekstraktor kontynentalnych portali granicznych na wspólnych krawędziach {@code Mega ↔ Mega}
 * dla poziomu {@link PetaRegion}.
 */
final class PetaPortalExtractor {
	private PetaPortalExtractor() {
	}

	/**
	 * Wyodrębnia deterministyczne pary portali granicznych na krawędziach sąsiednich {@link MegaRegion},
	 * przeliczając kontynentalny strumień z jednostek komórek Peta na jednostki komórek Mega.
	 */
	static int[] extractMegaPortals(
			RegionProfile profile,
			int minBlockX,
			int minBlockZ,
			int baseMegaX,
			int baseMegaZ,
			int side,
			int halo,
			int[] flowTo,
			byte[] regime,
			float[] waterFlux,
			float[] iceFlux,
			FastHeightSampler heightSampler,
			List<BoundaryPortal>[] portalBuckets
	) {
		int megaAxis = profile.megasPerPetaAxis;
		int cellShift = profile.petaCellShift;
		int halfCell = profile.petaCellSize >> 1;
		int mergeDist = profile.petaCellSize + (profile.petaCellSize >> 1);
		float fluxScaleToMega = profile.megaCellsPerPetaCellArea;
		float portalScale = OutflowConfig.main().portalFluxScale;
		float minPetaRiverFlux = profile.minPetaRiverPortalFlux * portalScale;
		float minPetaGlacierFlux = profile.minPetaGlacierPortalFlux * portalScale;

		List<RawCrossing> candidates = new ArrayList<>(64);
		int minP = Math.max(0, halo - 1);
		int maxP = Math.min(side - 1, halo + profile.petaCoreCells);

		for (int pz = minP; pz <= maxP; pz++) {
			int wzV = minBlockZ + ((pz - halo) << cellShift) + halfCell;
			int row = pz * side;
			for (int px = minP; px <= maxP; px++) {
				int v = row + px;
				int u = flowTo[v];
				if (u < 0) {
					continue;
				}
				float wf = waterFlux[v];
				float icf = iceFlux[v];
				boolean river = wf >= minPetaRiverFlux && regime[v] != CryoRegime.OCEAN_SINK.id;
				boolean glacier = icf >= minPetaGlacierFlux && CryoRegime.byId(regime[v]).isGlacial();
				if (!river && !glacier) {
					continue;
				}

				int wxV = minBlockX + ((px - halo) << cellShift) + halfCell;
				int ux = u % side;
				int uz = u / side;
				int wxU = minBlockX + ((ux - halo) << cellShift) + halfCell;
				int wzU = minBlockZ + ((uz - halo) << cellShift) + halfCell;

				int mxV = profile.blockToMega(wxV);
				int mzV = profile.blockToMega(wzV);
				int mxU = profile.blockToMega(wxU);
				int mzU = profile.blockToMega(wzU);
				if (mxV == mxU && mzV == mzU) {
					continue;
				}

				boolean vInPeta = mxV >= baseMegaX && mxV < baseMegaX + megaAxis
						&& mzV >= baseMegaZ && mzV < baseMegaZ + megaAxis;
				boolean uInPeta = mxU >= baseMegaX && mxU < baseMegaX + megaAxis
						&& mzU >= baseMegaZ && mzU < baseMegaZ + megaAxis;
				if (!vInPeta && !uInPeta) {
					continue;
				}

				int dmx = mxU - mxV;
				int dmz = mzU - mzV;
				float dx = wxU - wxV;
				float dz = wzU - wzV;
				float len = (float) Math.hypot(dx, dz);
				float dirX = len > 1.0e-4f ? dx / len : dmx;
				float dirZ = len > 1.0e-4f ? dz / len : dmz;

				BoundaryPortal.EdgeSide outSide;
				int crossX;
				int crossZ;
				int dstMx;
				int dstMz;
				if (dmx != 0 && (dmz == 0 || Math.abs(dx) >= Math.abs(dz))) {
					outSide = dmx > 0 ? BoundaryPortal.EdgeSide.EAST : BoundaryPortal.EdgeSide.WEST;
					int borderMegaX = dmx > 0 ? mxV + 1 : mxV;
					crossX = profile.megaMinBlock(borderMegaX);
					int edgeMinZ = profile.megaMinBlock(mzV);
					int rawZ = Math.max(edgeMinZ + profile.megaCellSize, Math.min(edgeMinZ + profile.megaSize - profile.megaCellSize, (wzV + wzU) >> 1));
					// Wyszukaj lokalnie najniższą dolinę wzdłuż krawędzi (5 próbek co megaCellSize), aby uniknąć aliasingu przełęczy
					crossZ = snapToLowestValleyOnEdge(heightSampler, crossX, rawZ, false, profile.megaCellSize, edgeMinZ, edgeMinZ + profile.megaSize - 1);
					dstMx = mxV + (dmx > 0 ? 1 : -1);
					dstMz = mzV;
				} else {
					outSide = dmz > 0 ? BoundaryPortal.EdgeSide.SOUTH : BoundaryPortal.EdgeSide.NORTH;
					int borderMegaZ = dmz > 0 ? mzV + 1 : mzV;
					int edgeMinX = profile.megaMinBlock(mxV);
					int rawX = Math.max(edgeMinX + profile.megaCellSize, Math.min(edgeMinX + profile.megaSize - profile.megaCellSize, (wxV + wxU) >> 1));
					crossZ = profile.megaMinBlock(borderMegaZ);
					crossX = snapToLowestValleyOnEdge(heightSampler, rawX, crossZ, true, profile.megaCellSize, edgeMinX, edgeMinX + profile.megaSize - 1);
					dstMx = mxV;
					dstMz = mzV + (dmz > 0 ? 1 : -1);
				}

				int corridorId = (int) WorldgenMath.mix64(((long) crossX << 32) ^ (crossZ & 0xFFFFFFFFL) ^ 0x50455441L);
				float scaledWf = wf * fluxScaleToMega;
				float scaledIcf = icf * fluxScaleToMega;
				if (river) {
					candidates.add(new RawCrossing(
							BoundaryPortal.PortalKind.RIVER, outSide,
							mxV, mzV, dstMx, dstMz, crossX, crossZ, scaledWf, scaledIcf, dirX, dirZ, corridorId
					));
				}
				if (glacier) {
					candidates.add(new RawCrossing(
							BoundaryPortal.PortalKind.GLACIER_FLOW, outSide,
							mxV, mzV, dstMx, dstMz, crossX, crossZ, scaledWf, scaledIcf, dirX, dirZ, corridorId ^ 0x474C4143
					));
				}
			}
		}

		candidates.sort((a, b) -> Float.compare(b.primaryFlux(), a.primaryFlux()));

		List<RawCrossing> accepted = new ArrayList<>(candidates.size());
		for (int i = 0, n = candidates.size(); i < n; i++) {
			RawCrossing c = candidates.get(i);
			boolean duplicate = false;
			for (int j = 0, m = accepted.size(); j < m; j++) {
				RawCrossing ex = accepted.get(j);
				if (ex.kind != c.kind) continue;
				if (!sameSharedEdge(ex, c)) continue;
				int dist = Math.abs(ex.crossX - c.crossX) + Math.abs(ex.crossZ - c.crossZ);
				if (dist <= mergeDist) {
					duplicate = true;
					break;
				}
			}
			if (!duplicate) {
				accepted.add(c);
			}
		}

		int riverPortalCount = 0;
		int glacierPortalCount = 0;
		for (int i = 0, n = accepted.size(); i < n; i++) {
			RawCrossing c = accepted.get(i);
			int exactY = heightSampler.samplePrelimHeight(c.crossX, c.crossZ);
			BoundaryPortal outgoing = new BoundaryPortal(
					c.kind, c.outSide, true,
					c.crossX, c.crossZ, exactY,
					c.waterFlux, c.iceFlux, c.dirX, c.dirZ, c.corridorId
			);
			BoundaryPortal incoming = new BoundaryPortal(
					c.kind, c.outSide.opposite(), false,
					c.crossX, c.crossZ, exactY,
					c.waterFlux, c.iceFlux, c.dirX, c.dirZ, c.corridorId
			);

			if (c.srcMx >= baseMegaX && c.srcMx < baseMegaX + megaAxis
					&& c.srcMz >= baseMegaZ && c.srcMz < baseMegaZ + megaAxis) {
				portalBuckets[profile.megaLocalIndexInPeta(c.srcMx, c.srcMz)].add(outgoing);
			}
			if (c.dstMx >= baseMegaX && c.dstMx < baseMegaX + megaAxis
					&& c.dstMz >= baseMegaZ && c.dstMz < baseMegaZ + megaAxis) {
				portalBuckets[profile.megaLocalIndexInPeta(c.dstMx, c.dstMz)].add(incoming);
			}

			if (c.kind == BoundaryPortal.PortalKind.RIVER) {
				riverPortalCount++;
			} else {
				glacierPortalCount++;
			}
		}

		return new int[]{riverPortalCount, glacierPortalCount};
	}

	/**
	 * Przesuwa punkt portalu Peta wzdłuż wspólnej krawędzi Mega↔Mega do lokalnego minimum wysokości 2D
	 * (w oknie ±3 komórek Mega), eliminując aliasing gruboziarnistej siatki Peta na wąskich dolinach.
	 */
	private static int snapToLowestValleyOnEdge(
			FastHeightSampler heightSampler,
			int baseX,
			int baseZ,
			boolean varyX,
			int step,
			int minCoord,
			int maxCoord
	) {
		int bestCoord = varyX ? baseX : baseZ;
		int bestH = Integer.MAX_VALUE;
		for (int k = -3; k <= 3; k++) {
			int cand = Math.max(minCoord, Math.min(maxCoord, (varyX ? baseX : baseZ) + k * step));
			int h = varyX
					? heightSampler.samplePrelimHeight(cand, baseZ)
					: heightSampler.samplePrelimHeight(baseX, cand);
			if (h < bestH) {
				bestH = h;
				bestCoord = cand;
			}
		}
		return bestCoord;
	}

	private static boolean sameSharedEdge(RawCrossing a, RawCrossing b) {
		return (a.srcMx == b.srcMx && a.srcMz == b.srcMz && a.dstMx == b.dstMx && a.dstMz == b.dstMz)
				|| (a.srcMx == b.dstMx && a.srcMz == b.dstMz && a.dstMx == b.srcMx && a.dstMz == b.srcMz);
	}

	private record RawCrossing(
			BoundaryPortal.PortalKind kind,
			BoundaryPortal.EdgeSide outSide,
			int srcMx,
			int srcMz,
			int dstMx,
			int dstMz,
			int crossX,
			int crossZ,
			float waterFlux,
			float iceFlux,
			float dirX,
			float dirZ,
			int corridorId
	) {
		float primaryFlux() {
			return kind == BoundaryPortal.PortalKind.RIVER ? waterFlux : iceFlux;
		}
	}
}
