package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.config.OutflowConfig;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.List;

/**
 * Ekstraktor deterministycznych par portali granicznych (wychodzący i wchodzący) na wspólnych
 * krawędziach podrzędnych {@link MacroRegion} dla poziomu {@link MegaRegion}.
 */
final class MegaPortalExtractor {
	private MegaPortalExtractor() {
	}

	/**
	 * Wyodrębnia deterministyczne pary portali granicznych (wychodzący i wchodzący) na granicach regionów Macro,
	 * deduplikuje bliskie równoległe przecięcia (z priorytetem dla silniejszego strumienia) i raz próbkuje
	 * dokładną wysokość 3D na wspólnej krawędzi. Zwraca parę liczników {@code [riverPortals, glacierPortals]}.
	 */
	static int[] extractBoundaryPortals(
			RegionProfile profile,
			int minBlockX,
			int minBlockZ,
			int baseMacroX,
			int baseMacroZ,
			int side,
			int halo,
			int[] flowTo,
			byte[] regime,
			float[] waterFlux,
			float[] iceFlux,
			FastHeightSampler heightSampler,
			List<BoundaryPortal>[] portalBuckets
	) {
		int macroAxis = profile.macrosPerMegaAxis;
		int cellShift = profile.megaCellShift;
		int halfCell = profile.megaCellSize >> 1;
		int mergeDist = profile.megaCellSize + (profile.megaCellSize >> 1);
		float portalScale = OutflowConfig.main().portalFluxScale;
		float minRiverFlux = profile.minRiverPortalFlux * portalScale;
		float minGlacierFlux = profile.minGlacierPortalFlux * portalScale;

		List<RawCrossing> candidates = new ArrayList<>(64);
		int minP = Math.max(0, halo - 1);
		int maxP = Math.min(side - 1, halo + profile.megaCoreCells);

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
				boolean river = wf >= minRiverFlux && regime[v] != CryoRegime.OCEAN_SINK.id;
				boolean glacier = icf >= minGlacierFlux && CryoRegime.byId(regime[v]).isGlacial();
				if (!river && !glacier) {
					continue;
				}

				int wxV = minBlockX + ((px - halo) << cellShift) + halfCell;
				int ux = u % side;
				int uz = u / side;
				int wxU = minBlockX + ((ux - halo) << cellShift) + halfCell;
				int wzU = minBlockZ + ((uz - halo) << cellShift) + halfCell;

				int mxV = profile.blockToMacro(wxV);
				int mzV = profile.blockToMacro(wzV);
				int mxU = profile.blockToMacro(wxU);
				int mzU = profile.blockToMacro(wzU);
				if (mxV == mxU && mzV == mzU) {
					continue;
				}

				boolean vInMega = mxV >= baseMacroX && mxV < baseMacroX + macroAxis
						&& mzV >= baseMacroZ && mzV < baseMacroZ + macroAxis;
				boolean uInMega = mxU >= baseMacroX && mxU < baseMacroX + macroAxis
						&& mzU >= baseMacroZ && mzU < baseMacroZ + macroAxis;
				if (!vInMega && !uInMega) {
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
				int dstMx = mxU;
				int dstMz = mzU;
				if (dmx != 0 && (dmz == 0 || Math.abs(dx) >= Math.abs(dz))) {
					outSide = dmx > 0 ? BoundaryPortal.EdgeSide.EAST : BoundaryPortal.EdgeSide.WEST;
					int borderMacroX = dmx > 0 ? mxV + 1 : mxV;
					crossX = profile.macroMinBlock(borderMacroX);
					int edgeMinZ = profile.macroMinBlock(mzV);
					crossZ = Math.max(edgeMinZ, Math.min(edgeMinZ + profile.macroSize - 1, (wzV + wzU) >> 1));
					dstMx = mxV + (dmx > 0 ? 1 : -1);
					dstMz = mzV;
				} else {
					outSide = dmz > 0 ? BoundaryPortal.EdgeSide.SOUTH : BoundaryPortal.EdgeSide.NORTH;
					int borderMacroZ = dmz > 0 ? mzV + 1 : mzV;
					int edgeMinX = profile.macroMinBlock(mxV);
					crossX = Math.max(edgeMinX, Math.min(edgeMinX + profile.macroSize - 1, (wxV + wxU) >> 1));
					crossZ = profile.macroMinBlock(borderMacroZ);
					dstMx = mxV;
					dstMz = mzV + (dmz > 0 ? 1 : -1);
				}

				int corridorId = (int) WorldgenMath.mix64(((long) crossX << 32) ^ (crossZ & 0xFFFFFFFFL));
				if (river) {
					candidates.add(new RawCrossing(
							BoundaryPortal.PortalKind.RIVER, outSide,
							mxV, mzV, dstMx, dstMz, crossX, crossZ, wf, icf, dirX, dirZ, corridorId
					));
				}
				if (glacier) {
					candidates.add(new RawCrossing(
							BoundaryPortal.PortalKind.GLACIER_FLOW, outSide,
							mxV, mzV, dstMx, dstMz, crossX, crossZ, wf, icf, dirX, dirZ, corridorId ^ 0x474C4143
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
			int exactY = heightSampler.sampleHeight(
					heightSampler.quantizeCoord(c.crossX),
					heightSampler.quantizeCoord(c.crossZ)
			);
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

			if (c.srcMx >= baseMacroX && c.srcMx < baseMacroX + macroAxis
					&& c.srcMz >= baseMacroZ && c.srcMz < baseMacroZ + macroAxis) {
				portalBuckets[profile.macroLocalIndexInMega(c.srcMx, c.srcMz)].add(outgoing);
			}
			if (c.dstMx >= baseMacroX && c.dstMx < baseMacroX + macroAxis
					&& c.dstMz >= baseMacroZ && c.dstMz < baseMacroZ + macroAxis) {
				portalBuckets[profile.macroLocalIndexInMega(c.dstMx, c.dstMz)].add(incoming);
			}

			if (c.kind == BoundaryPortal.PortalKind.RIVER) {
				riverPortalCount++;
			} else {
				glacierPortalCount++;
			}
		}

		return new int[]{riverPortalCount, glacierPortalCount};
	}

	/** Sprawdza, czy dwa kandydackie przekroczenia leżą na tej samej wspólnej krawędzi między parą regionów Macro. */
	private static boolean sameSharedEdge(RawCrossing a, RawCrossing b) {
		return (a.srcMx == b.srcMx && a.srcMz == b.srcMz && a.dstMx == b.dstMx && a.dstMz == b.dstMz)
				|| (a.srcMx == b.dstMx && a.srcMz == b.dstMz && a.dstMx == b.srcMx && a.dstMz == b.srcMz);
	}

	/** Wewnętrzny rekord roboczy opisujący kandydackie przekroczenie granicy przed deduplikacją i próbkowaniem 3D. */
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
		/** Zwraca główny strumień (wodny lub lodowy) używany do sortowania kandydatów przy deduplikacji. */
		float primaryFlux() {
			return kind == BoundaryPortal.PortalKind.RIVER ? waterFlux : iceFlux;
		}
	}
}
