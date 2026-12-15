package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.Fluids;

/**
 * Lokalizuje i waliduje stanowiska pod studnie lodowcowe (mouliny) oraz sonduje otwarte komory jaskiń pod lodowcem,
 * zlecając właściwe rzeźbienie spiralnego kanału do {@link SiaMoulinChuteCarver}.
 *
 * <p>Każdy moulin ma środek w bezpiecznym wnętrzu chunka ({@code lx, lz in [4..11]}),
 * dzięki czemu cały przekrój szybu wraz z kołnierzem mieści się w jednym chunku bez przecięć na granicach.
 * Szyb powstaje wyłącznie wtedy, gdy bezpośrednia sonda w podłożu potwierdzi istnienie
 * realnej, otwartej jaskini pod spodem bez kolizji z lawą lub jeziorami na powierzchni.
 */
final class SiaMoulinCarver {
	private static final int MIN_GLACIER_THICKNESS = 5;
	private static final int MIN_ROCK_ROOF_BLOCKS = 9;
	private static final int MIN_CAVE_HEIGHT_DRY = 6;
	private static final int MIN_CAVE_HEIGHT_WATER = 5;
	private static final int MIN_ROCK_PENETRATION = 10;
	private static final int[] RING_PROBE_DX = {2, -2, 0, 0};
	private static final int[] RING_PROBE_DZ = {0, 0, 2, -2};
	private static final int[] DIAG_PROBE_DX = {3, -3, 1, -1};
	private static final int[] DIAG_PROBE_DZ = {1, -1, -3, 3};

	private SiaMoulinCarver() {
	}

	record CaveHit(int rockTopY, int caveCeilY, int caveFloorY, boolean hasAquiferWater) {
	}

	static boolean carveChunkMoulins(
			SiaGlacierField field,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkX,
			int chunkZ,
			int chunkMinX,
			int chunkMinZ,
			List<BoundingBox> structureBoxes,
			BlockPos.MutableBlockPos mutablePos
	) {
		if (!OutflowConfig.glaciers().moulinsEnabled) {
			return false;
		}
		long worldSeed = field.worldSeed;
		// Deterministyczny rozstaw sektorowy 6x6 chunków (96x96 bloków):
		// maksymalnie 1 kandydat na sektor, zawsze wewnątrz strefy [1..4]x[1..4],
		// co gwarantuje min. 32 bloki odstępu między moulinami z sąsiednich sektorów.
		int sectorX = Math.floorDiv(chunkX, 6);
		int sectorZ = Math.floorDiv(chunkZ, 6);
		long sectorHash = WorldgenMath.mix64(
				worldSeed ^ ((long) sectorX * 0x9E3779B97F4A7C15L) ^ ((long) sectorZ * 0xBF58476D1CE4E5B9L) ^ 0x4D011E7L
		);
		// ~55% aktywnych sektorów -> max ~1.5% chunków sonduje podłoże (zamiast ~18%)
		if (((sectorHash >>> 8) & 255L) >= 140L) {
			return false;
		}
		int targetLocalX = 1 + (int) (((sectorHash >>> 16) & 255L) % 4L);
		int targetLocalZ = 1 + (int) (((sectorHash >>> 24) & 255L) % 4L);
		if (Math.floorMod(chunkX, 6) != targetLocalX || Math.floorMod(chunkZ, 6) != targetLocalZ) {
			return false;
		}

		long chunkHash = WorldgenMath.mix64(
				sectorHash ^ ((long) chunkX * 0x94D049BB133111EBL) ^ ((long) chunkZ * 0xD6E8FEB86659FD93L)
		);

		SiaColumnSample sample = new SiaColumnSample();
		for (int attempt = 0; attempt < 3; attempt++) {
			long aHash = WorldgenMath.mix64(chunkHash ^ (attempt * 0x517CC1B727220A95L));
			int cxLocal = 5 + (int) (((aHash >>> 16) & 255L) % 6L); // [5..10] -> cała spirala i lejek w [1..14]
			int czLocal = 5 + (int) (((aHash >>> 24) & 255L) % 6L);
			int sx = chunkMinX + cxLocal;
			int sz = chunkMinZ + czLocal;

			if (!isValidGlacierMoulinSite(field, sx, sz, structureBoxes, sample)) {
				continue;
			}
			int siteSurfY = findSurfaceSolidY(chunk, sections, minSectionY, minY, maxY, wsHeightmap, cxLocal, czLocal, sx, sz, sample);
			if (siteSurfY <= sample.iceBottomY + MIN_GLACIER_THICKNESS) {
				continue;
			}
			int mouthIceCoreTopY = sample.iceCoreTopY;

			// Dobierz opcjonalne odchylenie poziome (lekki kąt / łuk w zakresie [4..11], w całości wewnątrz chunka)
			boolean curvedLean = ((aHash >>> 38) & 3L) != 0L;
			double leanAng = (((aHash >>> 40) & 255L) / 255.0) * (Math.PI * 2.0);
			float leanDist = curvedLean
					? (2.6f + (((aHash >>> 48) & 255L) / 255.0f) * 3.6f)
					: ((((aHash >>> 48) & 255L) / 255.0f) * 1.4f);
			int caveLx = cxLocal + Math.round((float) (Math.cos(leanAng) * leanDist));
			int caveLz = czLocal + Math.round((float) (Math.sin(leanAng) * leanDist));
			if (caveLx < 4 || caveLx > 11) {
				caveLx = cxLocal - Math.round((float) (Math.cos(leanAng) * leanDist));
			}
			if (caveLz < 4 || caveLz > 11) {
				caveLz = czLocal - Math.round((float) (Math.sin(leanAng) * leanDist));
			}
			caveLx = Math.max(4, Math.min(11, caveLx));
			caveLz = Math.max(4, Math.min(11, caveLz));

			int caveWx = chunkMinX + caveLx;
			int caveWz = chunkMinZ + caveLz;
			if (caveLx != cxLocal || caveLz != czLocal) {
				SiaColumnEvaluator.evaluateColumn(field, caveWx, caveWz, sample);
				if (!sample.hasIce
						|| sample.isIceberg
						|| sample.isGrowler
						|| sample.isSubmergedShelf
						|| sample.isOverLake
						|| sample.isImpoundedLake
						|| sample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE
						|| ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, caveWx, sample.iceBottomY, sample.iceTopY, caveWz)) {
					// Fallback do pionowego zejścia w (cxLocal, czLocal), jeśli kierunek wychodzi poza lodowiec/pod jezioro
					caveLx = cxLocal;
					caveLz = czLocal;
					caveWx = sx;
					caveWz = sz;
					SiaColumnEvaluator.evaluateColumn(field, sx, sz, sample);
				}
			}

			CaveHit cave = findCaveDirectlyBelow(
					chunk, sections, minSectionY, minY, maxY,
					caveLx, caveLz, caveWx, caveWz, sample.iceBottomY, (int) Math.floor(sample.bedInterp), mutablePos
			);
			if (cave == null) {
				continue;
			}

			float baseRadius = 1.45f + (((aHash >>> 32) & 255L) / 255.0f) * 0.50f; // organiczny skręcony kanał w [1..14]
			SiaMoulinChuteCarver.carveMoulinChute(
					chunk, sections, minSectionY, minY, maxY, wsHeightmap,
					chunkMinX, chunkMinZ, cxLocal, czLocal, caveLx, caveLz, siteSurfY,
					mouthIceCoreTopY, cave, baseRadius, aHash, mutablePos
			);
			return true;
		}
		return false;
	}

	private static boolean isValidGlacierMoulinSite(
			SiaGlacierField field,
			int sx,
			int sz,
			List<BoundingBox> structureBoxes,
			SiaColumnSample sample
	) {
		SiaColumnEvaluator.evaluateColumn(field, sx, sz, sample);
		if (!sample.hasIce
				|| sample.isIceberg
				|| sample.isGrowler
				|| sample.isSubmergedShelf
				|| sample.isOverLake
				|| sample.isImpoundedLake
				|| sample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE
				|| sample.isSheerCliff
				|| sample.isCliffOverhang
				|| sample.isThrustCliff
				|| sample.isCrevasse
				|| sample.isSnoutEdge
				|| sample.renderThickness < MIN_GLACIER_THICKNESS
				|| sample.iceCoreTopY - sample.bedInterp < MIN_GLACIER_THICKNESS) {
			return false;
		}
		if (ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, sx, sample.iceBottomY, sample.iceTopY, sz)) {
			return false;
		}

		// Omiń strome zbocza, brzegi klifów cielenia i strefy przy strukturach wokół całego szybu
		float centerSurf = sample.topYFloat;
		for (int i = 0; i < 4; i++) {
			int px = sx + RING_PROBE_DX[i];
			int pz = sz + RING_PROBE_DZ[i];
			SiaColumnEvaluator.evaluateColumn(field, px, pz, sample);
			if (!sample.hasIce
					|| sample.isOverLake
					|| sample.isImpoundedLake
					|| sample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE
					|| sample.isSheerCliff
					|| sample.isThrustCliff
					|| sample.renderThickness < 3.5f
					|| Math.abs(sample.topYFloat - centerSurf) > 2.2f) {
				return false;
			}
			if (ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, px, sample.iceBottomY, sample.iceTopY, pz)) {
				return false;
			}
		}
		// Odtwórz sample dla środka (sx, sz)
		SiaColumnEvaluator.evaluateColumn(field, sx, sz, sample);
		return true;
	}

	private static int findSurfaceSolidY(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int maxY,
			Heightmap wsHeightmap,
			int lx,
			int lz,
			int wx,
			int wz,
			SiaColumnSample sample
	) {
		int topWS = Math.max(wsHeightmap.getFirstAvailable(lx, lz), sample.iceTopY + 3);
		int y = Math.min(maxY - 2, topWS);
		while (y > minY + 2) {
			BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
			if (!st.isAir() && st.getFluidState().isEmpty()) {
				return y;
			}
			y--;
		}
		return minY;
	}

	private static CaveHit findCaveDirectlyBelow(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int maxY,
			int lx,
			int lz,
			int wx,
			int wz,
			int iceBottomY,
			int bedY,
			BlockPos.MutableBlockPos pos
	) {
		int startY = Math.min(maxY - 3, Math.max(iceBottomY, bedY + 1));
		// Zejdź poniżej lodu do litej skały/ziemi pod lodowcem
		int y = startY;
		int rockTopY = Integer.MIN_VALUE;
		while (y > minY + 16) {
			BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
			if (!SiaBlockPalette.isGlacierSnowOrIce(st) && !st.isAir() && st.getFluidState().isEmpty() && ChunkColumnUtil.isSolidRender(st)) {
				rockTopY = y;
				break;
			}
			y--;
		}
		if (rockTopY == Integer.MIN_VALUE) {
			return null;
		}

		int minFloorAllowed = minY + 16;
		int solidRoofCount = 0;
		y = rockTopY;
		while (y > minFloorAllowed + MIN_CAVE_HEIGHT_DRY) {
			BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
			if (st.getFluidState().is(Fluids.LAVA)) {
				break; // Zatrzymaj przed warstwą lawy
			}
			if (isRockSolid(st)) {
				solidRoofCount++;
				y--;
				continue;
			}

			// Napotkano pustkę lub wodę pod litym stropem skalnym
			if (solidRoofCount < MIN_ROCK_ROOF_BLOCKS || (rockTopY - y) < MIN_ROCK_PENETRATION) {
				// Płytka kieszeń blisko podłoża lodowca: przebij ją i szukaj pierwszej sensownej jaskini poniżej
				while (y > minFloorAllowed) {
					BlockState pSt = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
					if (isRockSolid(pSt)) {
						break;
					}
					if (pSt.getFluidState().is(Fluids.LAVA)) {
						return null;
					}
					y--;
				}
				solidRoofCount = 0;
				continue;
			}

			int caveCeilY = y;
			boolean hasWater = false;
			boolean hitLava = false;
			int floorY = Integer.MIN_VALUE;
			for (int cy = caveCeilY; cy >= minFloorAllowed; cy--) {
				BlockState cst = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, cy, lz);
				if (cst.getFluidState().is(Fluids.LAVA)) {
					hitLava = true;
					break;
				}
				if (cst.getFluidState().is(Fluids.WATER)) {
					hasWater = true;
					continue;
				}
				if (ChunkColumnUtil.isSolidRender(cst) && !cst.is(Blocks.SNOW)) {
					floorY = cy;
					break;
				}
			}
			if (hitLava || floorY == Integer.MIN_VALUE) {
				break;
			}

			int openingH = caveCeilY - floorY;
			int minReqH = hasWater ? MIN_CAVE_HEIGHT_WATER : MIN_CAVE_HEIGHT_DRY;
			if (openingH >= minReqH
					&& !hasNearbyLava(sections, minSectionY, minY, maxY, lx, lz, floorY, caveCeilY)
					&& hasWideCaveChamber(sections, minSectionY, minY, maxY, lx, lz, floorY, caveCeilY)) {
				// Zatrzymaj się na najbliższej od góry w miarę dużej komorze jaskiniowej (nie przebijaj do samego bedrocka)
				return new CaveHit(rockTopY, caveCeilY, floorY, hasWater);
			}

			// Za mała komora — szukaj dalej w dół najbliższej większej jaskini
			y = floorY - 1;
			solidRoofCount = 0;
		}
		return null;
	}

	static boolean isRockSolid(BlockState st) {
		return ChunkColumnUtil.isSolidRender(st) && !SiaBlockPalette.isGlacierSnowOrIce(st) && !st.is(Blocks.SNOW);
	}

	private static boolean hasNearbyLava(
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int maxY,
			int lx,
			int lz,
			int floorY,
			int ceilY
	) {
		int yLo = Math.max(minY + 1, floorY - 2);
		int yHi = Math.min(maxY - 2, ceilY + 1);
		int x0 = Math.max(0, lx - 2);
		int x1 = Math.min(15, lx + 2);
		int z0 = Math.max(0, lz - 2);
		int z1 = Math.min(15, lz + 2);
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				for (int y = yLo; y <= yHi; y++) {
					if (ChunkColumnUtil.getBlockFast(sections, minSectionY, x, y, z).getFluidState().is(Fluids.LAVA)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static boolean hasWideCaveChamber(
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int maxY,
			int lx,
			int lz,
			int floorY,
			int ceilY
	) {
		int yLo = Math.max(minY + 2, floorY - 1);
		int yHi = Math.min(maxY - 2, ceilY + 1);
		int openNear = countOpenProbes(sections, minSectionY, lx, lz, RING_PROBE_DX, RING_PROBE_DZ, yLo, yHi, 4);
		if (openNear < 3) {
			return false;
		}
		int openWide = countOpenProbes(sections, minSectionY, lx, lz, DIAG_PROBE_DX, DIAG_PROBE_DZ, yLo, yHi, 4);
		return openWide >= 2;
	}

	private static int countOpenProbes(
			LevelChunkSection[] sections,
			int minSectionY,
			int lx,
			int lz,
			int[] dxArr,
			int[] dzArr,
			int yLo,
			int yHi,
			int minRun
	) {
		int openSides = 0;
		for (int i = 0; i < dxArr.length; i++) {
			int px = lx + dxArr[i];
			int pz = lz + dzArr[i];
			if (px < 0 || px > 15 || pz < 0 || pz > 15) {
				continue;
			}
			int voidRun = 0;
			int bestRun = 0;
			for (int y = yLo; y <= yHi; y++) {
				BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, px, y, pz);
				if (!ChunkColumnUtil.isSolidRender(st) || st.getFluidState().is(Fluids.WATER)) {
					voidRun++;
					if (voidRun > bestRun) {
						bestRun = voidRun;
					}
				} else {
					voidRun = 0;
				}
			}
			if (bestRun >= minRun) {
				openSides++;
			}
		}
		return openSides;
	}
}
