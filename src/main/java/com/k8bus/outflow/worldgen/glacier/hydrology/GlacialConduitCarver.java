package com.k8bus.outflow.worldgen.glacier.hydrology;

import com.k8bus.outflow.worldgen.river.geometry.RiverChannelNoise;
import com.k8bus.outflow.worldgen.river.geometry.RiverbedMaterialPalette;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Wolumetryczne (3D) rzeźbienie wszystkich 4 typów kanałów glacjalnych w bieżącym chunku:
 * kanionów supraglacjalnych i studni moulin LEFM, tuneli englacjalnych 3D, półkolistych jaskiń
 * podglacjalnych Röthlisbergera ze strefami przechłodzenia Clausiusa–Clapeyrona oraz sandrów
 * proglacjalnych z sortowaniem osadów wg kryterium Shieldsa.
 */
final class GlacialConduitCarver {
	private static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	private static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	private static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();
	private static final BlockState PACKED_ICE_STATE = Blocks.PACKED_ICE.defaultBlockState();
	private static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();

	private GlacialConduitCarver() {
	}

	static boolean placeInChunk(
			GlacialHydrologyData data,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			List<BoundingBox> structureBoxes,
			BlockPos.MutableBlockPos mutablePos
	) {
		if (data == null || data.isEmpty()) {
			return false;
		}
		int chunkMaxX = chunkMinX + 15;
		int chunkMaxZ = chunkMinZ + 15;
		boolean placedAny = false;

		for (int ci = 0; ci < data.conduits.length; ci++) {
			GlacialConduit conduit = data.conduits[ci];
			if (!conduit.intersectsBox(chunkMinX, chunkMaxX, chunkMinZ, chunkMaxZ)) {
				continue;
			}
			int n = conduit.nodeX.length;
			if (n < 2) {
				continue;
			}

			boolean allowWarp = conduit.kind == GlacialConduitKind.SUPRAGLACIAL
					|| conduit.kind == GlacialConduitKind.PROGLACIAL_OUTWASH;
			float warpPad = allowWarp ? 2.5f : 1.0f;

			// Odfiltruj segmenty przecinające bieżący chunk z bezpiecznym marginesem warpu i brzegów
			int[] segs = new int[32];
			int segCount = 0;
			for (int s = 0; s < n - 1; s++) {
				float maxR = Math.max(conduit.radius[s], conduit.radius[s + 1]) + 2.5f + warpPad;
				int pad = (int) Math.ceil(maxR);
				int sx0 = (int) Math.floor(Math.min(conduit.nodeX[s], conduit.nodeX[s + 1])) - pad;
				int sx1 = (int) Math.ceil(Math.max(conduit.nodeX[s], conduit.nodeX[s + 1])) + pad;
				int sz0 = (int) Math.floor(Math.min(conduit.nodeZ[s], conduit.nodeZ[s + 1])) - pad;
				int sz1 = (int) Math.ceil(Math.max(conduit.nodeZ[s], conduit.nodeZ[s + 1])) + pad;
				if (sx1 >= chunkMinX && sx0 <= chunkMaxX && sz1 >= chunkMinZ && sz0 <= chunkMaxZ) {
					if (segCount == segs.length) {
						segs = Arrays.copyOf(segs, segs.length << 1);
					}
					segs[segCount++] = s;
				}
			}
			if (segCount == 0) {
				continue;
			}

			for (int lx = 0; lx < 16; lx++) {
				int wx = chunkMinX + lx;
				for (int lz = 0; lz < 16; lz++) {
					int wz = chunkMinZ + lz;
					if (isInsideProtectedStructure(structureBoxes, wx, wz)) {
						continue;
					}

					// Difeomorficzny domain warping współrzędnych zapytania dla organicznej linii brzegowej
					float qx = wx;
					float qz = wz;
					if (allowWarp) {
						float warpScale = conduit.kind == GlacialConduitKind.PROGLACIAL_OUTWASH ? 1.45f : 1.15f;
						qx += RiverChannelNoise.warpOffsetX(wx, wz, warpScale);
						qz += RiverChannelNoise.warpOffsetZ(wx, wz, warpScale);
					}

					// Najbliższy odcinek kanału w płaszczyźnie XZ
					float bestDist = Float.POSITIVE_INFINITY;
					float bestRad = 0.0f;
					float bestArch = 0.0f;
					float bestY = 0.0f;
					float bestAux = 0.0f;
					boolean bestMoulin = false;
					boolean bestSupercooled = false;

					for (int si = 0; si < segCount; si++) {
						int s = segs[si];
						float ax = conduit.nodeX[s];
						float az = conduit.nodeZ[s];
						float dx = conduit.nodeX[s + 1] - ax;
						float dz = conduit.nodeZ[s + 1] - az;
						float lenSq = dx * dx + dz * dz;
						float t = lenSq > 1.0e-5f ? ((qx - ax) * dx + (qz - az) * dz) / lenSq : 0.0f;
						if (t < 0.0f) t = 0.0f;
						else if (t > 1.0f) t = 1.0f;
						float px = ax + dx * t;
						float pz = az + dz * t;
						float dist = (float) Math.hypot(qx - px, qz - pz);
						if (dist < bestDist) {
							bestDist = dist;
							bestRad = conduit.radius[s] + (conduit.radius[s + 1] - conduit.radius[s]) * t;
							bestArch = conduit.archHeight[s] + (conduit.archHeight[s + 1] - conduit.archHeight[s]) * t;
							bestY = conduit.nodeY[s] + (conduit.nodeY[s + 1] - conduit.nodeY[s]) * t;
							bestAux = conduit.incisionOrGrain[s] + (conduit.incisionOrGrain[s + 1] - conduit.incisionOrGrain[s]) * t;
							bestMoulin = conduit.isMoulin[s] || conduit.isMoulin[s + 1];
							bestSupercooled = conduit.isSupercooled[s] || conduit.isSupercooled[s + 1];
						}
					}

					if (bestDist > bestRad + 2.2f) {
						continue;
					}

					switch (conduit.kind) {
						case SUPRAGLACIAL -> {
							if (carveSupraglacialColumn(
									chunk, sections, minY, maxY, minSectionY,
									wx, wz, lx, lz, bestDist, bestRad, bestY, bestAux, bestMoulin, mutablePos
							)) {
								placedAny = true;
							}
						}
						case ENGLACIAL -> {
							if (carveEnglacialColumn3D(
									chunk, sections, minY, maxY, minSectionY,
									wx, wz, lx, lz, bestDist, bestRad, bestArch, bestY, bestMoulin, mutablePos
							)) {
								placedAny = true;
							}
						}
						case SUBGLACIAL -> {
							if (carveSubglacialColumn3D(
									chunk, sections, minY, maxY, minSectionY,
									wx, wz, lx, lz, bestDist, bestRad, bestArch, bestY,
									bestAux, bestSupercooled, mutablePos
							)) {
								placedAny = true;
							}
						}
						case PROGLACIAL_OUTWASH -> {
							if (carveProglacialColumn(
									chunk, sections, wsHeightmap, minY, maxY, minSectionY,
									wx, wz, lx, lz, bestDist, bestRad, bestY, bestAux, mutablePos
							)) {
								placedAny = true;
							}
						}
					}
				}
			}
		}
		return placedAny;
	}

	private static boolean carveSupraglacialColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int maxY,
			int minSectionY,
			int wx,
			int wz,
			int lx,
			int lz,
			float dist,
			float rad,
			float centerY,
			float incisionDepth,
			boolean isMoulin,
			BlockPos.MutableBlockPos pos
	) {
		int topIceY = findTopIceY(sections, minSectionY, minY, maxY, lx, lz, Math.round(centerY) + 8);
		if (topIceY == Integer.MIN_VALUE) {
			return false;
		}
		float edgeNoise = (WorldgenMath.valueNoise2D(wx * 0.24, wz * 0.24, 0x9E3779B97F4A7C15L) - 0.5f) * 0.45f;
		float effRad = Math.max(0.85f, rad + edgeNoise);

		if (dist > effRad) {
			if (dist <= effRad + 1.15f) {
				pos.set(wx, topIceY, wz);
				chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
				return true;
			}
			return false;
		}

		float u = dist / Math.max(0.5f, effRad);
		float targetDepth = isMoulin ? Math.max(5.0f, incisionDepth + 2.2f) : Math.max(1.4f, incisionDepth);
		int troughDepth = Math.max(1, Math.round((1.0f - u * u) * targetDepth));
		int airCanyonCut = isMoulin ? 1 : (targetDepth >= 2.8f ? 2 : 1);
		int waterY = Math.max(minY + 4, topIceY - airCanyonCut);
		int floorY = Math.max(minY + 3, topIceY - troughDepth);
		if (floorY >= waterY) {
			floorY = waterY - 1;
		}

		for (int y = topIceY + 1; y > waterY; y--) {
			BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
			if (!st.isAir()) {
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
		}
		for (int y = waterY; y > floorY; y--) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, WATER_STATE, 2);
		}
		pos.set(wx, floorY, wz);
		chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
		return true;
	}

	private static boolean carveEnglacialColumn3D(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int maxY,
			int minSectionY,
			int wx,
			int wz,
			int lx,
			int lz,
			float dist,
			float rad,
			float archH,
			float floorYFloat,
			boolean isMoulin,
			BlockPos.MutableBlockPos pos
	) {
		float scallop = (WorldgenMath.valueNoise2D(wx * 0.28 + 4.1, wz * 0.28 - 7.3, 0x517CC1B727220A95L) - 0.5f) * 0.55f;
		float effRad = Math.max(1.0f, rad + scallop);
		if (dist > effRad + 1.0f) {
			return false;
		}
		int floorY = Math.max(minY + 3, Math.round(floorYFloat));
		float u = Math.min(1.0f, dist / Math.max(0.5f, effRad));
		float archProfile = (float) Math.sqrt(Math.max(0.0f, 1.0f - u * u));
		float effArch = Math.max(2.0f, archH + scallop * 0.7f);
		int ceilY = Math.min(maxY - 2, floorY + Math.max(2, Math.round(effArch * archProfile)));

		int checkY = Math.min(maxY - 1, floorY + 1);
		BlockState midState = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, checkY, lz);
		BlockState ceilState = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, Math.min(maxY - 1, ceilY + 1), lz);
		if (!isGlacierIce(midState) && !isGlacierIce(ceilState)) {
			return false;
		}

		if (isMoulin && dist <= effRad) {
			int topIceY = findTopIceY(sections, minSectionY, minY, maxY, lx, lz, Math.min(maxY - 2, ceilY + 28));
			if (topIceY > ceilY) {
				ceilY = topIceY + 1;
			}
		}

		if (dist <= effRad) {
			int waterTopY = floorY + (u < 0.65f ? 1 : 0);
			for (int y = floorY; y <= ceilY; y++) {
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, y <= waterTopY ? WATER_STATE : AIR_STATE, 2);
			}
			if (floorY - 1 > minY) {
				BlockState below = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, floorY - 1, lz);
				if (isGlacierIce(below) || below.isAir()) {
					pos.set(wx, floorY - 1, wz);
					chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
				}
			}
			if (!isMoulin && ceilY + 1 < maxY) {
				BlockState above = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, ceilY + 1, lz);
				if (isGlacierIce(above)) {
					pos.set(wx, ceilY + 1, wz);
					chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
				}
			}
			return true;
		} else {
			boolean touched = false;
			for (int y = floorY; y <= ceilY; y++) {
				BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
				if (isGlacierIce(st)) {
					pos.set(wx, y, wz);
					chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
					touched = true;
				}
			}
			return touched;
		}
	}

	private static boolean carveSubglacialColumn3D(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int maxY,
			int minSectionY,
			int wx,
			int wz,
			int lx,
			int lz,
			float dist,
			float rad,
			float archH,
			float bedYFloat,
			float shieldsGrainD,
			boolean isSupercooled,
			BlockPos.MutableBlockPos pos
	) {
		float scallop = (WorldgenMath.valueNoise2D(wx * 0.22 - 9.2, wz * 0.22 + 3.7, 0xBF58476D1CE4E5B9L) - 0.5f) * 0.65f;
		float effRad = Math.max(1.1f, rad + scallop);
		if (dist > effRad + 1.15f) {
			return false;
		}

		int bedY = Math.max(minY + 3, Math.round(bedYFloat));
		boolean hasOverlyingIce = false;
		for (int dy = 1; dy <= Math.min(20, Math.round(archH) + 6); dy++) {
			int y = bedY + dy;
			if (y >= maxY) break;
			if (isGlacierIce(ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz))) {
				hasOverlyingIce = true;
				break;
			}
		}
		if (!hasOverlyingIce) {
			return false;
		}

		float u = Math.min(1.0f, dist / Math.max(0.5f, effRad));
		float archProfile = (float) Math.sqrt(Math.max(0.0f, 1.0f - u * u));
		float effArch = Math.max(2.2f, archH + scallop * 0.75f);
		int ceilY = Math.min(maxY - 2, bedY + Math.max(2, Math.round(effArch * archProfile)));

		if (dist <= effRad) {
			int waterTopY = bedY + (u < 0.72f ? 1 : 0);

			pos.set(wx, bedY - 1, wz);
			BlockState bedMat = isSupercooled && u > 0.62f
					? PACKED_ICE_STATE
					: RiverbedMaterialPalette.pickShieldsRiverbedState(
							wx, wz, Math.max(0.04f, shieldsGrainD),
							false, false, false, false, true, u > 0.72f, false, STONE_STATE
					);
			chunk.setBlockState(pos, bedMat, 2);
			if (bedY - 2 > minY && ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, bedY - 2, lz).isAir()) {
				pos.set(wx, bedY - 2, wz);
				chunk.setBlockState(pos, STONE_STATE, 2);
			}

			for (int y = bedY; y <= ceilY; y++) {
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, y <= waterTopY ? WATER_STATE : AIR_STATE, 2);
			}

			if (ceilY + 1 < maxY && isGlacierIce(ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, ceilY + 1, lz))) {
				pos.set(wx, ceilY + 1, wz);
				chunk.setBlockState(pos, isSupercooled ? ICE_STATE : BLUE_ICE_STATE, 2);
			}
			return true;
		} else {
			boolean touched = false;
			BlockState wallIce = isSupercooled ? PACKED_ICE_STATE : BLUE_ICE_STATE;
			for (int y = bedY; y <= ceilY; y++) {
				BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
				if (isGlacierIce(st)) {
					pos.set(wx, y, wz);
					chunk.setBlockState(pos, wallIce, 2);
					touched = true;
				}
			}
			return touched;
		}
	}

	private static boolean carveProglacialColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int wx,
			int wz,
			int lx,
			int lz,
			float dist,
			float rad,
			float waterYFloat,
			float shieldsGrainD,
			BlockPos.MutableBlockPos pos
	) {
		int topWS = wsHeightmap.getFirstAvailable(lx, lz);
		int groundY = topWS;
		BlockState origTop = STONE_STATE;
		while (groundY > minY) {
			BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY, lz);
			if (isGlacierIce(st)) {
				return false;
			}
			if (st.isSolidRender() && !st.is(BlockTags.LOGS) && !st.is(BlockTags.LEAVES)) {
				origTop = st;
				break;
			}
			groundY--;
		}

		int waterY = Math.max(minY + 3, Math.round(waterYFloat));
		boolean hasWaterAtTarget = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, waterY, lz).is(Blocks.WATER);
		if (!hasWaterAtTarget && groundY < waterY) {
			waterY = groundY;
		}
		if (waterY <= minY + 2 || groundY > waterY + 18) {
			return false;
		}

		float jitter = RiverChannelNoise.shorelineWidthJitter(wx, wz, rad) * 0.65f;
		float effRad = Math.max(1.1f, rad + jitter);

		if (dist <= effRad) {
			float u = dist / Math.max(0.5f, effRad);
			int depth = Math.max(1, Math.round((1.0f - u * u) * Math.min(3.0f, 1.5f + effRad * 0.25f)));
			int bedY = Math.max(minY + 2, waterY - depth);
			int clearTop = Math.min(maxY - 1, topWS);
			for (int y = clearTop; y > waterY; y--) {
				BlockState cur = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
				if (!cur.isAir() && !cur.is(Blocks.WATER)) {
					pos.set(wx, y, wz);
					chunk.setBlockState(pos, AIR_STATE, 2);
				}
			}
			for (int y = waterY; y > bedY; y--) {
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, WATER_STATE, 2);
			}
			BlockState bedMat = RiverbedMaterialPalette.pickShieldsRiverbedState(
					wx, wz, Math.max(0.008f, shieldsGrainD),
					false, false, false, false, true, u > 0.70f, false, STONE_STATE
			);
			pos.set(wx, bedY, wz);
			chunk.setBlockState(pos, bedMat, 2);
			if (bedY - 1 > minY && !ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, bedY - 1, lz).isSolidRender()) {
				pos.set(wx, bedY - 1, wz);
				chunk.setBlockState(pos, STONE_STATE, 2);
			}
			return true;
		} else if (dist <= effRad + 2.2f && groundY <= waterY + 3) {
			float bankT = WorldgenMath.smootherstep(effRad, effRad + 2.2f, dist);
			int targetBankY = Math.round(waterY + bankT * Math.max(0, groundY - waterY));
			if (targetBankY < groundY) {
				for (int y = Math.min(maxY - 1, topWS); y > targetBankY; y--) {
					BlockState cur = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
					if (!cur.isAir() && !cur.is(Blocks.WATER)) {
						pos.set(wx, y, wz);
						chunk.setBlockState(pos, AIR_STATE, 2);
					}
				}
				groundY = targetBankY;
			}
			BlockState bankMat = RiverbedMaterialPalette.pickBankEdgeState(
					wx, wz, origTop, false, false, false, true, false
			);
			pos.set(wx, groundY, wz);
			chunk.setBlockState(pos, bankMat, 2);
			return true;
		}
		return false;
	}

	private static boolean isInsideProtectedStructure(List<BoundingBox> boxes, int wx, int wz) {
		if (boxes == null || boxes.isEmpty()) {
			return false;
		}
		for (int i = 0, n = boxes.size(); i < n; i++) {
			BoundingBox b = boxes.get(i);
			if (wx >= b.minX() - 3 && wx <= b.maxX() + 3 && wz >= b.minZ() - 3 && wz <= b.maxZ() + 3) {
				return true;
			}
		}
		return false;
	}

	private static int findTopIceY(
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int maxY,
			int lx,
			int lz,
			int startY
	) {
		int top = Math.min(maxY - 1, startY);
		int bot = Math.max(minY + 1, startY - 36);
		for (int y = top; y >= bot; y--) {
			if (isGlacierIce(ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz))) {
				return y;
			}
		}
		return Integer.MIN_VALUE;
	}

	private static boolean isGlacierIce(BlockState st) {
		return st.is(Blocks.BLUE_ICE) || st.is(Blocks.PACKED_ICE) || st.is(Blocks.ICE)
				|| st.is(Blocks.SNOW_BLOCK) || st.is(Blocks.POWDER_SNOW);
	}
}
