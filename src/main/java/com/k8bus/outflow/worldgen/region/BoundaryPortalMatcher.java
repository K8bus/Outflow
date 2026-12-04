package com.k8bus.outflow.worldgen.region;

import java.util.List;

/**
 * Dopasowanie odcinków tras rzecznych do portali granicznych {@link BoundaryPortal}
 * na czterech krawędziach regionu (np. MegaRegion / MacroRegion).
 */
public final class BoundaryPortalMatcher {
	private BoundaryPortalMatcher() {
	}

	/**
	 * Szuka portalu rzecznego {@link BoundaryPortal} przecinanego przez segment {@code (x0, z0) -> (x1, z1)}
	 * na jednej z 4 ścian regionu {@code [regionMinX..regionMaxX] x [regionMinZ..regionMaxZ]}.
	 */
	public static BoundaryPortal findCrossedRiverPortal(
			float x0, float z0, float x1, float z1,
			int regionMinX, int regionMaxX, int regionMinZ, int regionMaxZ,
			List<BoundaryPortal> portals
	) {
		if (portals == null || portals.isEmpty()) {
			return null;
		}
		float edgeMaxX = regionMaxX + 1.0f;
		float edgeMaxZ = regionMaxZ + 1.0f;
		BoundaryPortal best = null;
		float bestDist = 96.0f;

		for (int i = 0, sz = portals.size(); i < sz; i++) {
			BoundaryPortal p = portals.get(i);
			if (p.kind() != BoundaryPortal.PortalKind.RIVER) {
				continue;
			}
			boolean crossed = false;
			float ix = 0.0f;
			float iz = 0.0f;
			switch (p.side()) {
				case WEST -> {
					if ((x0 < regionMinX) != (x1 < regionMinX)) {
						float t = (regionMinX - x0) / (x1 - x0);
						ix = regionMinX;
						iz = z0 + (z1 - z0) * t;
						crossed = true;
					}
				}
				case EAST -> {
					if ((x0 >= edgeMaxX) != (x1 >= edgeMaxX)) {
						float t = (edgeMaxX - x0) / (x1 - x0);
						ix = edgeMaxX;
						iz = z0 + (z1 - z0) * t;
						crossed = true;
					}
				}
				case NORTH -> {
					if ((z0 < regionMinZ) != (z1 < regionMinZ)) {
						float t = (regionMinZ - z0) / (z1 - z0);
						ix = x0 + (x1 - x0) * t;
						iz = regionMinZ;
						crossed = true;
					}
				}
				case SOUTH -> {
					if ((z0 >= edgeMaxZ) != (z1 >= edgeMaxZ)) {
						float t = (edgeMaxZ - z0) / (z1 - z0);
						ix = x0 + (x1 - x0) * t;
						iz = edgeMaxZ;
						crossed = true;
					}
				}
			}
			if (crossed) {
				float dist = (float) Math.hypot(p.blockX() - ix, p.blockZ() - iz);
				if (dist < bestDist) {
					bestDist = dist;
					best = p;
				}
			}
		}
		return best;
	}
}
