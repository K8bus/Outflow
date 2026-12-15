package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

/**
 * Rzeźbi 3D spiralny, ukośny lub wygięty kanał moulinu glacjalnego ({@link SiaMoulinCarver})
 * wraz z lejkiem wlotowym z niebieskiego lodu oraz uszczelnieniem warstw wodonośnych lokalną skałą jaskiniową.
 */
final class SiaMoulinChuteCarver {
	private static final BlockState DEEPSLATE_FALLBACK_STATE = Blocks.DEEPSLATE.defaultBlockState();
	private static final BlockState STONE_FALLBACK_STATE = Blocks.STONE.defaultBlockState();
	private static final int[] VERTICAL_SEAL_DY = {-1, 1};

	private SiaMoulinChuteCarver() {
	}

	static void carveMoulinChute(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int maxY,
			Heightmap wsHeightmap,
			int chunkMinX,
			int chunkMinZ,
			int cxLocal,
			int czLocal,
			int caveLx,
			int caveLz,
			int siteSurfY,
			int iceCoreTopY,
			SiaMoulinCarver.CaveHit cave,
			float baseRadius,
			long mHash,
			BlockPos.MutableBlockPos pos
	) {
		int shaftBottomY = Math.max(minY + 4, cave.caveFloorY() + 1);
		int spineMaxY = Math.min(maxY - 2, siteSurfY + 4);
		int spineLen = Math.max(1, spineMaxY - shaftBottomY + 1);
		float[] spineX = new float[spineLen];
		float[] spineZ = new float[spineLen];
		float[] spineTiltBoost = new float[spineLen];

		float phase = (((mHash >>> 4) & 255L) / 255.0f) * (float) (Math.PI * 2.0);
		double mouthAngle = (((mHash >>> 12) & 255L) / 255.0) * Math.PI;
		float curvePow = 0.72f + (((mHash >>> 20) & 255L) / 255.0f) * 0.72f; // [0.72..1.44] -> łuk w górę lub w dół
		float bowSigned = ((((mHash >>> 28) & 1L) == 0L ? 1.0f : -1.0f))
				* (0.85f + (((mHash >>> 29) & 63L) / 63.0f) * 1.15f);
		float dShiftX = caveLx - cxLocal;
		float dShiftZ = caveLz - czLocal;
		float shiftLen = WorldgenMath.fastHypot(dShiftX, dShiftZ);
		float perpX = shiftLen > 0.25f ? (-dShiftZ / shiftLen) : (float) WorldgenMath.fastCos(phase + 1.1f);
		float perpZ = shiftLen > 0.25f ? (dShiftX / shiftLen) : (float) WorldgenMath.fastSin(phase + 1.1f);
		float totalDrop = Math.max(6.0f, siteSurfY - shaftBottomY);

		float minSpineX = cxLocal;
		float maxSpineX = cxLocal;
		float minSpineZ = czLocal;
		float maxSpineZ = czLocal;

		for (int i = 0; i < spineLen; i++) {
			int y = shaftBottomY + i;
			float depth = Math.max(0.0f, siteSurfY - y);
			float t = WorldgenMath.clamp(depth / totalDrop, 0.0f, 1.0f);
			float leanT = (float) Math.pow(t, curvePow);
			float bow = (float) WorldgenMath.fastSin(t * Math.PI) * bowSigned;
			float spiralRamp = (float) WorldgenMath.smoothstep(2.0, 12.0, depth) * (1.0f - 0.55f * t * t);
			double driftAng = depth * 0.088 + phase;
			float meanderX = (float) (WorldgenMath.fastSin(driftAng) * 0.55 + WorldgenMath.fastCos(depth * 0.041 + phase * 1.3) * 0.25) * spiralRamp;
			float meanderZ = (float) (WorldgenMath.fastCos(driftAng) * 0.55 + WorldgenMath.fastSin(depth * 0.045 - phase * 1.1) * 0.25) * spiralRamp;

			float sx = WorldgenMath.clamp(cxLocal + dShiftX * leanT + perpX * bow + meanderX, 3.3f, 11.7f);
			float sz = WorldgenMath.clamp(czLocal + dShiftZ * leanT + perpZ * bow + meanderZ, 3.3f, 11.7f);
			spineX[i] = sx;
			spineZ[i] = sz;
			if (sx < minSpineX) minSpineX = sx;
			if (sx > maxSpineX) maxSpineX = sx;
			if (sz < minSpineZ) minSpineZ = sz;
			if (sz > maxSpineZ) maxSpineZ = sz;
		}
		for (int i = 0; i < spineLen; i++) {
			float prevX = spineX[Math.max(0, i - 1)];
			float nextX = spineX[Math.min(spineLen - 1, i + 1)];
			float prevZ = spineZ[Math.max(0, i - 1)];
			float nextZ = spineZ[Math.min(spineLen - 1, i + 1)];
			float stepHoriz = WorldgenMath.fastHypot(nextX - prevX, nextZ - prevZ) * 0.5f;
			// Lekko poszerz przekrój na bardziej ukośnych odcinkach, by prześwit tunelu był ciągły i gładki
			spineTiltBoost[i] = Math.min(0.45f, stepHoriz * 0.55f);
		}

		int x0 = Math.max(1, (int) Math.floor(Math.min(cxLocal - 4, minSpineX - 3.5f)));
		int x1 = Math.min(14, (int) Math.ceil(Math.max(cxLocal + 4, maxSpineX + 3.5f)));
		int z0 = Math.max(1, (int) Math.floor(Math.min(czLocal - 4, minSpineZ - 3.5f)));
		int z1 = Math.min(14, (int) Math.ceil(Math.max(czLocal + 4, maxSpineZ + 3.5f)));
		float guaranteedCoreR = 0.95f;
		double cosM = Math.cos(mouthAngle);
		double sinM = Math.sin(mouthAngle);

		for (int lx = x0; lx <= x1; lx++) {
			int wx = chunkMinX + lx;
			float dx0 = lx - cxLocal;
			for (int lz = z0; lz <= z1; lz++) {
				int wz = chunkMinZ + lz;
				float dz0 = lz - czLocal;

				int colTopY = Math.min(maxY - 2, Math.max(wsHeightmap.getFirstAvailable(lx, lz), iceCoreTopY + 5));
				while (colTopY > cave.caveCeilY() && ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, colTopY, lz).isAir()) {
					colTopY--;
				}
				if (colTopY <= cave.caveCeilY()) {
					continue;
				}

				// Asymetryczny lejek wlotowy: wytopiony niebieski lód w niecce wokół gardzieli
				double mAlong = dx0 * cosM + dz0 * sinM;
				double mAcross = -dx0 * sinM + dz0 * cosM;
				float feedShift = mAlong < 0.0 ? 0.82f : 1.08f;
				float mouthDist = WorldgenMath.fastHypot((float) (mAlong * 0.86 * feedShift), (float) (mAcross * 1.14));
				float mouthWobble = (WorldgenMath.valueNoise2D(wx * 0.24, wz * 0.24, mHash ^ 0x3A17L) - 0.5f) * 0.75f;
				float mouthRad = baseRadius + 2.35f + mouthWobble;

				if (mouthDist <= mouthRad) {
					float bowlT = 1.0f - mouthDist / Math.max(0.5f, mouthRad);
					int meltCut = Math.max(1, Math.round(bowlT * bowlT * 3.4f));
					int targetLipY = Math.max(cave.rockTopY() + 1, colTopY - meltCut);
					for (int y = colTopY; y > targetLipY; y--) {
						BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
						if (!st.isAir()) {
							pos.set(wx, y, wz);
							chunk.setBlockState(pos, SiaBlockPalette.AIR_STATE, false);
						}
					}
					for (int y = targetLipY; y >= Math.max(cave.rockTopY(), targetLipY - 2); y--) {
						BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
						if (SiaBlockPalette.isGlacierSnowOrIce(st) || st.is(Blocks.SNOW)) {
							long h = WorldgenMath.mix64(mHash ^ ((long) wx * 73856093L) ^ ((long) wz * 19349663L) ^ y);
							BlockState iceMat = (y == targetLipY || (h & 3L) != 0L)
									? SiaBlockPalette.BLUE_ICE_STATE
									: SiaBlockPalette.PACKED_ICE_STATE;
							pos.set(wx, y, wz);
							chunk.setBlockState(pos, iceMat, false);
						} else if (ChunkColumnUtil.isSolidRender(st)) {
							break;
						}
					}
					colTopY = targetLipY;
				}

				// Ukośno-wygięty kanał schodzący od lejka lodowego aż do wnętrza najbliższej jaskini (bez wody na dnie)
				for (int y = colTopY; y >= shaftBottomY; y--) {
					int sIdx = Math.min(spineLen - 1, Math.max(0, y - shaftBottomY));
					float dx = lx - spineX[sIdx];
					float dz = lz - spineZ[sIdx];
					if (Math.abs(dx) > 3.8f || Math.abs(dz) > 3.8f) {
						continue;
					}

					float depth = Math.max(0.0f, siteSurfY - y);
					double twistAngle = mouthAngle + depth * 0.032;
					double cosT = WorldgenMath.fastCos(twistAngle);
					double sinT = WorldgenMath.fastSin(twistAngle);
					double uAlong = dx * cosT + dz * sinT;
					double uAcross = -dx * sinT + dz * cosT;
					float shapeDist = WorldgenMath.fastHypot((float) (uAlong * 0.84), (float) (uAcross * 1.16));
					double localAng = Math.atan2(uAcross, uAlong);

					float funnel = y >= iceCoreTopY - 4
							? (float) Math.pow(WorldgenMath.smoothstep(iceCoreTopY - 5, colTopY, y), 1.35) * 0.70f
							: 0.0f;
					float flutes = (float) WorldgenMath.fastSin(3.0 * localAng + depth * 0.16 + phase) * 0.30f
							+ (float) WorldgenMath.fastCos(5.0 * localAng - depth * 0.11 + phase * 0.7) * 0.18f
							+ (WorldgenMath.valueNoise2D(wx * 0.31 + y * 0.15, wz * 0.31 - y * 0.13, mHash) - 0.5f) * 0.45f;
					float effR = Math.max(guaranteedCoreR, baseRadius + funnel + flutes + spineTiltBoost[sIdx]);

					if (shapeDist <= effR) {
						BlockState cur = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
						if (y <= cave.caveCeilY() && cur.getFluidState().is(Fluids.WATER)) {
							continue;
						}
						if (!cur.isAir()) {
							pos.set(wx, y, wz);
							chunk.setBlockState(pos, SiaBlockPalette.AIR_STATE, false);
						}
					} else if (shapeDist <= effR + 1.0f && y >= cave.rockTopY() - 9) {
						BlockState cur = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
						if ((ChunkColumnUtil.isSolidRender(cur) || (y > cave.caveCeilY() + 2 && cur.getFluidState().is(Fluids.WATER)))
								&& !SiaBlockPalette.IS_SNOW_OR_SNOW_BLOCK.test(cur)) {
							long wh = WorldgenMath.mix64(mHash ^ ((long) wx * 73856093L) ^ ((long) wz * 19349663L) ^ (y * 83492791L));
							BlockState wallState;
							if (y >= cave.rockTopY()) {
								wallState = (wh & 3L) == 0L ? SiaBlockPalette.PACKED_ICE_STATE : SiaBlockPalette.BLUE_ICE_STATE;
							} else {
								int frostRoll = (int) ((wh >>> 4) & 7L);
								if (frostRoll <= 2 && y >= cave.rockTopY() - 5) {
									wallState = SiaBlockPalette.BLUE_ICE_STATE;
								} else if (frostRoll <= 3 && y >= cave.rockTopY() - 8) {
									wallState = SiaBlockPalette.PACKED_ICE_STATE;
								} else if (cur.getFluidState().is(Fluids.WATER)) {
									wallState = pickSurroundingRockState(sections, minSectionY, minY, maxY, lx, y, lz, cave.rockTopY());
								} else {
									continue;
								}
							}
							pos.set(wx, y, wz);
							chunk.setBlockState(pos, wallState, false);
						}
					} else if (shapeDist <= effR + 1.0f && y > cave.caveCeilY() + 2) {
						BlockState cur = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
						if (cur.getFluidState().is(Fluids.WATER)) {
							pos.set(wx, y, wz);
							chunk.setBlockState(pos, pickSurroundingRockState(sections, minSectionY, minY, maxY, lx, y, lz, cave.rockTopY()), false);
						}
					}
				}
			}
		}
	}

	/**
	 * Wybiera naturalny blok skalny z bezpośredniego otoczenia (w granicach chunka),
	 * aby uszczelnienia przed wodą podziemną stapiały się z lokalnym biomem jaskiniowym.
	 */
	private static BlockState pickSurroundingRockState(
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int maxY,
			int lx,
			int y,
			int lz,
			int rockTopY
	) {
		for (int radius = 1; radius <= 3; radius++) {
			int minDy = radius == 1 ? 0 : -radius;
			int maxDy = radius == 1 ? 0 : radius;
			for (int dy = minDy; dy <= maxDy; dy++) {
				int py = y + dy;
				if (py <= minY + 1 || py >= maxY - 1) {
					continue;
				}
				for (int dx = -radius; dx <= radius; dx++) {
					int px = lx + dx;
					if (px < 0 || px > 15) {
						continue;
					}
					for (int dz = -radius; dz <= radius; dz++) {
						if (Math.abs(dx) != radius && Math.abs(dz) != radius && Math.abs(dy) != radius) {
							continue;
						}
						int pz = lz + dz;
						if (pz < 0 || pz > 15) {
							continue;
						}
						BlockState candidate = ChunkColumnUtil.getBlockFast(sections, minSectionY, px, py, pz);
						if (isNaturalSealMaterial(candidate)) {
							return candidate;
						}
					}
				}
			}
			if (radius == 1) {
				for (int dy : VERTICAL_SEAL_DY) {
					int py = y + dy;
					if (py > minY + 1 && py < maxY - 1) {
						BlockState candidate = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, py, lz);
						if (isNaturalSealMaterial(candidate)) {
							return candidate;
						}
					}
				}
			}
		}

		for (int dist = 1; dist <= 16; dist++) {
			int yDown = y - dist;
			if (yDown > minY + 2) {
				BlockState below = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, yDown, lz);
				if (isNaturalSealMaterial(below)) {
					return below;
				}
			}
			int yUp = y + dist;
			if (yUp <= rockTopY && yUp < maxY - 2) {
				BlockState above = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, yUp, lz);
				if (isNaturalSealMaterial(above)) {
					return above;
				}
			}
		}

		return y < 0 ? DEEPSLATE_FALLBACK_STATE : STONE_FALLBACK_STATE;
	}

	private static boolean isNaturalSealMaterial(BlockState st) {
		return SiaMoulinCarver.isRockSolid(st)
				&& !st.is(Blocks.BEDROCK)
				&& !(st.getBlock() instanceof FallingBlock);
	}
}
