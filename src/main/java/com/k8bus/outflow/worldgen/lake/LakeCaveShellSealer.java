package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.worldgen.glacier.sia.SiaColumnSample;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Uszczelnia jaskinie i pustki pod nieckami jezior oraz wokół ich obrzeży w etapie 2.1
 * ({@link AlpineTarnFeature}), wyznaczając trójwymiarową skorupę na podstawie odległości poziomej
 * od maski {@link NanoRegion#FLAG_LAKE}.
 *
 * <p>Skorupa składa się z twardego uszczelnienia (~2 bloki gwarantujące pełną wodoszczelność)
 * oraz miękkiego wypełnienia (0–6 bloków) o nieregularnym brzegu i erozji, sięgając maksymalnie
 * do wysokości lustra {@code lakeWaterY} (powyżej lustra teren pozostaje bez zmian).
 */
final class LakeCaveShellSealer {
	/** Maksymalny zasięg poziomy i pionowy skorupy w blokach (2 twarde + 6 miękkich). */
	static final int MAX_SHELL_RADIUS = 8;
	private static final int HARD_RADIUS_SQ = 4;
	private static final int MAX_RADIUS_SQ = MAX_SHELL_RADIUS * MAX_SHELL_RADIUS;
	private static final int WIN_SIZE = 16 + MAX_SHELL_RADIUS * 2;
	private static final int WIN_AREA = WIN_SIZE * WIN_SIZE;
	private static final int MAX_PARETO_CANDIDATES = 64;

	/**
	 * Przesunięcia (dx, dz) w kole o promieniu 8 bloków posortowane rosnąco według kwadratu odległości {@code d2}.
	 * Pozwala wyznaczyć najbliższą komórkę {@code FLAG_LAKE} oraz zdominowane kandydaty w jednym przebiegu.
	 */
	private static final int[] DISK_DX;
	private static final int[] DISK_DZ;
	private static final int[] DISK_D2;

	static {
		int count = 0;
		for (int dz = -MAX_SHELL_RADIUS; dz <= MAX_SHELL_RADIUS; dz++) {
			for (int dx = -MAX_SHELL_RADIUS; dx <= MAX_SHELL_RADIUS; dx++) {
				if (dx * dx + dz * dz <= MAX_RADIUS_SQ) {
					count++;
				}
			}
		}
		int[] tmpDx = new int[count];
		int[] tmpDz = new int[count];
		int[] tmpD2 = new int[count];
		int idx = 0;
		for (int d2Target = 0; d2Target <= MAX_RADIUS_SQ; d2Target++) {
			for (int dz = -MAX_SHELL_RADIUS; dz <= MAX_SHELL_RADIUS; dz++) {
				for (int dx = -MAX_SHELL_RADIUS; dx <= MAX_SHELL_RADIUS; dx++) {
					int d2 = dx * dx + dz * dz;
					if (d2 == d2Target) {
						tmpDx[idx] = dx;
						tmpDz[idx] = dz;
						tmpD2[idx] = d2;
						idx++;
					}
				}
			}
		}
		DISK_DX = tmpDx;
		DISK_DZ = tmpDz;
		DISK_D2 = tmpD2;
	}

	private static final ThreadLocal<ShellWorkspace> WORKSPACE = ThreadLocal.withInitial(ShellWorkspace::new);

	private static final class ShellWorkspace {
		final NanoRegion[] nanos = new NanoRegion[4];
		final byte[] winHasLake = new byte[WIN_AREA];
		final short[] winWaterY = new short[WIN_AREA];
		final short[] winBedTopY = new short[WIN_AREA];
		final byte[] winPendingImpounded = new byte[WIN_AREA];
		final int[] candD2 = new int[MAX_PARETO_CANDIDATES];
		final short[] candBedTopY = new short[MAX_PARETO_CANDIDATES];
		final short[] candWaterY = new short[MAX_PARETO_CANDIDATES];
		final SiaColumnSample siaSample = new SiaColumnSample();
	}

	private LakeCaveShellSealer() {
	}

	/**
	 * Buduje skorupę uszczelniającą jaskinie pod dnem i wokół niecek jezior przed wylaniem wody.
	 */
	static boolean applyShell(
			RegionPos.RegionContext regionCtx,
			NanoRegion centerNano,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			BasinProfile profile,
			long worldSeed,
			boolean[] colPlacedWater,
			short[] colWaterLevel,
			short[] colWaterFloorY,
			int[] colGroundYs,
			BlockState[] colOrigTops,
			LakeBedTheme[] colBedThemes,
			BlockState[] colSurfaceCaps,
			Holder<Biome>[] quartBiomes,
			LakeBedTheme[] quartBedThemes,
			BlockPos.MutableBlockPos mutablePos
	) {
		ShellWorkspace ws = WORKSPACE.get();
		int winMinX = chunkMinX - MAX_SHELL_RADIUS;
		int winMinZ = chunkMinZ - MAX_SHELL_RADIUS;
		int nX0 = winMinX >> NanoRegion.NANO_SHIFT;
		int nX1 = (chunkMinX + 15 + MAX_SHELL_RADIUS) >> NanoRegion.NANO_SHIFT;
		int nZ0 = winMinZ >> NanoRegion.NANO_SHIFT;
		int nZ1 = (chunkMinZ + 15 + MAX_SHELL_RADIUS) >> NanoRegion.NANO_SHIFT;

		ws.nanos[0] = resolveNano(regionCtx, centerNano, nX0, nZ0);
		ws.nanos[1] = (nX1 == nX0) ? ws.nanos[0] : resolveNano(regionCtx, centerNano, nX1, nZ0);
		ws.nanos[2] = (nZ1 == nZ0) ? ws.nanos[0] : resolveNano(regionCtx, centerNano, nX0, nZ1);
		ws.nanos[3] = (nX1 == nX0 && nZ1 == nZ0)
				? ws.nanos[0]
				: (nX1 == nX0 ? ws.nanos[2] : (nZ1 == nZ0 ? ws.nanos[1] : resolveNano(regionCtx, centerNano, nX1, nZ1)));

		// Szybkie wyjście, jeśli wszystkie nakładające się kafelki Nano nie mają jezior ani pól SIA
		boolean anySource = false;
		for (int i = 0; i < 4; i++) {
			NanoRegion nr = ws.nanos[i];
			if (!nr.isEmpty() && (nr.lakes().length > 0 || (nr.siaGlacier() != null && !nr.siaGlacier().isEmpty()))) {
				anySource = true;
				break;
			}
		}
		if (!anySource) {
			return false;
		}

		Arrays.fill(ws.winHasLake, (byte) 0);
		Arrays.fill(ws.winPendingImpounded, (byte) 0);
		int floorGuardOffset = profile.cellSize + 4;
		boolean anyLakeFlag = false;

		for (int lz = 0; lz < WIN_SIZE; lz++) {
			int wz = winMinZ + lz;
			int nrZ = (wz >> NanoRegion.NANO_SHIFT) == nZ0 ? 0 : 2;
			int wRow = lz * WIN_SIZE;
			int clz = wz - chunkMinZ;
			boolean inChunkZ = clz >= 0 && clz < 16;

			for (int lx = 0; lx < WIN_SIZE; lx++) {
				int wx = winMinX + lx;
				int nrX = (wx >> NanoRegion.NANO_SHIFT) == nX0 ? 0 : 1;
				NanoRegion nr = ws.nanos[nrZ | nrX];
				if (nr.isEmpty() || !nr.hasFlag(wx, wz, NanoRegion.FLAG_LAKE)) {
					continue;
				}
				int wIdx = wRow + lx;
				short waterY = (short) nr.lakeWaterYAt(wx, wz);
				if (waterY == Short.MIN_VALUE) {
					continue;
				}
				anyLakeFlag = true;
				ws.winHasLake[wIdx] = 1;
				ws.winWaterY[wIdx] = waterY;

				int clx = wx - chunkMinX;
				if (inChunkZ && clx >= 0 && clx < 16) {
					int cIdx = (clx << 4) | clz;
					if (colPlacedWater[cIdx]) {
						ws.winWaterY[wIdx] = colWaterLevel[cIdx];
						ws.winBedTopY[wIdx] = (short) (colWaterFloorY[cIdx] - 1);
						continue;
					}
				}

				short estBedTop = estimateNeighborBedTopY(
						nr, wx, wz, waterY, minY, floorGuardOffset, ws.siaSample, ws.winPendingImpounded, wIdx
				);
				ws.winBedTopY[wIdx] = estBedTop;
			}
		}

		if (!anyLakeFlag) {
			return false;
		}

		boolean placedAny = false;
		int[] candD2 = ws.candD2;
		short[] candBedTopY = ws.candBedTopY;
		short[] candWaterY = ws.candWaterY;

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				int colIdx = (lx << 4) | lz;
				int centerWinIdx = ((lz + MAX_SHELL_RADIUS) * WIN_SIZE) + (lx + MAX_SHELL_RADIUS);

				// Zbierz niezdominowanych kandydatów FLAG_LAKE w zasięgu 8 bloków (posortowanych po d2 rosnąco)
				int candCount = 0;
				int minHorizD2 = Integer.MAX_VALUE;
				int minReachBedTop = Integer.MAX_VALUE;
				int maxReachWaterY = Integer.MIN_VALUE;

				for (int i = 0; i < DISK_DX.length; i++) {
					int wIdx = centerWinIdx + DISK_DZ[i] * WIN_SIZE + DISK_DX[i];
					if (ws.winHasLake[wIdx] == 0) {
						continue;
					}
					int d2 = DISK_D2[i];
					short cBedTop = ws.winBedTopY[wIdx];
					short cWaterY = ws.winWaterY[wIdx];
					if (d2 < minHorizD2) {
						minHorizD2 = d2;
					}
					if (cBedTop < minReachBedTop) {
						minReachBedTop = cBedTop;
					}
					if (cWaterY > maxReachWaterY) {
						maxReachWaterY = cWaterY;
					}

					boolean dominated = false;
					for (int c = 0; c < candCount; c++) {
						if (candD2[c] <= d2 && candBedTopY[c] <= cBedTop && candWaterY[c] >= cWaterY) {
							dominated = true;
							break;
						}
					}
					if (!dominated && candCount < MAX_PARETO_CANDIDATES) {
						candD2[candCount] = d2;
						candBedTopY[candCount] = cBedTop;
						candWaterY[candCount] = cWaterY;
						candCount++;
					}
				}

				if (candCount == 0) {
					continue;
				}

				boolean isWaterCol = colPlacedWater[colIdx];
				boolean isPendingImpoundedCol = !isWaterCol && ws.winPendingImpounded[centerWinIdx] != 0;

				int groundY = colGroundYs[colIdx];
				BlockState origTop = colOrigTops[colIdx];
				LakeBedTheme bedTheme = colBedThemes[colIdx];
				BlockState surfaceCap = colSurfaceCaps[colIdx];

				if (!isWaterCol && !isPendingImpoundedCol) {
					if (groundY == Integer.MIN_VALUE) {
						int topWS = wsHeightmap.getFirstAvailable(lx, lz);
						groundY = findSolidTerrainY(sections, minSectionY, minY, lx, lz, topWS);
						colGroundYs[colIdx] = groundY;
						origTop = groundY > minY
								? ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY, lz)
								: LakeBedPalette.STONE_STATE;
						colOrigTops[colIdx] = origTop;
					}
					if (bedTheme == null || surfaceCap == null) {
						int quartSlot = (bx << 2) | (lz >> 2);
						Holder<Biome> origBiome = quartBiomes[quartSlot];
						if (origBiome == null) {
							origBiome = chunk.getNoiseBiome(bx, maxReachWaterY >> 2, lz >> 2);
							quartBiomes[quartSlot] = origBiome;
						}
						if (bedTheme == null) {
							bedTheme = quartBedThemes[quartSlot];
							if (bedTheme == null) {
								bedTheme = LakeBedTheme.classify(origBiome, maxReachWaterY);
								quartBedThemes[quartSlot] = bedTheme;
							}
							colBedThemes[colIdx] = bedTheme;
						}
						if (surfaceCap == null) {
							float baseTemp = origBiome.value().getBaseTemperature();
							float elevTemp = maxReachWaterY > 80 ? baseTemp - (maxReachWaterY - 80) * 0.00125f : baseTemp;
							surfaceCap = LakeChunkPlacer.selectShoreSurfaceCap(bedTheme, elevTemp);
							colSurfaceCaps[colIdx] = surfaceCap;
						}
					}
				}

				int shellLowY = Math.max(minY + 1, minReachBedTop - MAX_SHELL_RADIUS);
				int shellHighY;
				if (isWaterCol) {
					shellHighY = colWaterFloorY[colIdx] - 1;
				} else if (isPendingImpoundedCol) {
					shellHighY = ws.winBedTopY[centerWinIdx];
				} else {
					shellHighY = minHorizD2 <= HARD_RADIUS_SQ
							? maxReachWaterY
							: Math.min(maxReachWaterY, groundY);

					// Jeśli kolumnę przykrywa jęzor lodowca SIA schodzący poniżej lustra jeziora,
					// nie wypełniamy skałą przestrzeni zarezerwowanej w etapie 2.3 dla lodu lodowcowego.
					int nrX = (wx >> NanoRegion.NANO_SHIFT) == nX0 ? 0 : 1;
					int nrZ = (wz >> NanoRegion.NANO_SHIFT) == nZ0 ? 0 : 2;
					NanoRegion colNano = ws.nanos[nrZ | nrX];
					if (!colNano.isEmpty() && colNano.hasFlag(wx, wz, NanoRegion.FLAG_GLACIER)) {
						int iceBotY = colNano.iceBottomYAt(wx, wz);
						if (iceBotY != Short.MIN_VALUE && iceBotY <= shellHighY) {
							shellHighY = Math.min(shellHighY, Math.min(groundY, iceBotY - 1));
						}
					}
				}

				shellHighY = Math.min(maxY - 1, shellHighY);
				if (shellLowY > shellHighY) {
					continue;
				}

				for (int y = shellLowY; y <= shellHighY; y++) {
					BlockState existing = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
					if (isShellSolid(existing)) {
						continue;
					}

					int minD3DSq = Integer.MAX_VALUE;
					int minHorizD2AtY = Integer.MAX_VALUE;
					int activeWaterY = Integer.MIN_VALUE;
					for (int c = 0; c < candCount; c++) {
						short cWaterY = candWaterY[c];
						if (y > cWaterY) {
							continue;
						}
						int d2 = candD2[c];
						if (d2 < minHorizD2AtY) {
							minHorizD2AtY = d2;
						}
						int dDown = y < candBedTopY[c] ? (candBedTopY[c] - y) : 0;
						int d3Sq = d2 + dDown * dDown;
						if (d3Sq < minD3DSq || (d3Sq == minD3DSq && cWaterY > activeWaterY)) {
							minD3DSq = d3Sq;
							activeWaterY = cWaterY;
						}
					}

					if (minD3DSq > MAX_RADIUS_SQ) {
						continue;
					}
					// Poza twardą 2-blokową ścianą nie budujemy skalnych półek w otwartym powietrzu ponad terenem
					if (!isWaterCol && !isPendingImpoundedCol && minHorizD2AtY > HARD_RADIUS_SQ && y > groundY) {
						continue;
					}
					if (minD3DSq > HARD_RADIUS_SQ) {
						double dist = Math.sqrt(minD3DSq);
						if (!isInsideSoftErodedShell(worldSeed, wx, y, wz, dist)) {
							continue;
						}
					}

					BlockState fillState;
					if (!isWaterCol && !isPendingImpoundedCol && y == activeWaterY && y > groundY && minHorizD2AtY <= HARD_RADIUS_SQ) {
						fillState = (groundY >= activeWaterY - 2 && origTop != null && LakeBedPalette.isSolidTerrainBlock(origTop))
								? origTop
								: (surfaceCap != null ? surfaceCap : LakeBedPalette.GRASS_BLOCK_STATE);
					} else {
						fillState = selectCaveSealRock(bedTheme, y, activeWaterY);
					}

					mutablePos.set(wx, y, wz);
					chunk.setBlockState(mutablePos, fillState, 2);
					placedAny = true;
				}
			}
		}

		return placedAny;
	}

	private static NanoRegion resolveNano(
			RegionPos.RegionContext regionCtx,
			NanoRegion centerNano,
			int nanoX,
			int nanoZ
	) {
		if (!centerNano.isEmpty() && centerNano.nanoX == nanoX && centerNano.nanoZ == nanoZ) {
			return centerNano;
		}
		return OutflowRegions.getNano(regionCtx, nanoX, nanoZ);
	}

	private static short estimateNeighborBedTopY(
			NanoRegion nr,
			int wx,
			int wz,
			short waterY,
			int minY,
			int floorGuardOffset,
			SiaColumnSample siaScratch,
			byte[] winPendingImpounded,
			int wIdx
	) {
		LakeBasinData[] lakes = nr.lakes();
		for (int i = 0; i < lakes.length; i++) {
			LakeBasinData lake = lakes[i];
			if (wx < lake.minBlockX || wx > lake.maxBlockX || wz < lake.minBlockZ || wz > lake.maxBlockZ) {
				continue;
			}
			int cellShift = lake.cellShift;
			int gx = (wx >> cellShift) - lake.cellMinX;
			int gz = (wz >> cellShift) - lake.cellMinZ;
			if (gx < 0 || gx + 1 >= lake.gridW || gz < 0 || gz + 1 >= lake.gridH) {
				continue;
			}
			int idx00 = gz * lake.gridW + gx;
			int idx01 = idx00 + lake.gridW;
			byte b00 = lake.inBasin[idx00];
			byte b10 = lake.inBasin[idx00 + 1];
			byte b01 = lake.inBasin[idx01];
			byte b11 = lake.inBasin[idx01 + 1];
			int basinCorners = b00 + b10 + b01 + b11;
			if (basinCorners == 0) {
				continue;
			}
			int cellMask = (1 << cellShift) - 1;
			double invCellSize = 1.0 / (1 << cellShift);
			double fx = (wx & cellMask) * invCellSize;
			double fz = (wz & cellMask) * invCellSize;
			double h0 = lake.cornerHeights[idx00] + (lake.cornerHeights[idx00 + 1] - lake.cornerHeights[idx00]) * fx;
			double h1 = lake.cornerHeights[idx01] + (lake.cornerHeights[idx01 + 1] - lake.cornerHeights[idx01]) * fx;
			double interpH = h0 + (h1 - h0) * fz;
			double w0 = b00 + (b10 - b00) * fx;
			double w1 = b01 + (b11 - b01) * fx;
			double basinWeight = w0 + (w1 - w0) * fz;
			boolean inWaterContour = basinCorners == 4 || (basinWeight >= 0.35 && interpH <= lake.waterLevel + 0.5);
			if (inWaterContour) {
				int estFloor = Math.max(
						minY + 4,
						Math.max(lake.minBasinY - 2, (int) Math.floor(interpH) - floorGuardOffset)
				);
				if (estFloor > waterY) {
					estFloor = waterY;
				}
				return (short) (estFloor - 1);
			}
		}

		SiaGlacierField sia = nr.siaGlacier();
		if (sia != null && !sia.isEmpty()) {
			sia.evaluateColumn(wx, wz, siaScratch);
			if (siaScratch.isImpoundedLake) {
				winPendingImpounded[wIdx] = 1;
				int estFloor = Math.max(minY + 4, Math.min(waterY, (int) Math.floor(siaScratch.bedInterp)));
				return (short) (estFloor - 1);
			}
		}

		return (short) Math.max(minY + 3, waterY - 4);
	}

	private static int findSolidTerrainY(
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int lx,
			int lz,
			int startY
	) {
		int y = startY;
		while (y > minY) {
			int secIdx = (y >> 4) - minSectionY;
			if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
				y = (y & ~15) - 1;
				continue;
			}
			BlockState state = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
			if (LakeBedPalette.isSolidTerrainBlock(state)) {
				return y;
			}
			y--;
		}
		return minY;
	}

	private static boolean isShellSolid(BlockState state) {
		return state.isSolidRender()
				&& state.getFluidState().isEmpty()
				&& !state.is(Blocks.POWDER_SNOW)
				&& !state.is(Blocks.ICE)
				&& !state.is(BlockTags.LOGS)
				&& !state.is(BlockTags.LEAVES);
	}

	/**
	 * Wyznacza w 3D nieregularną granicę oraz erozję miękkiej warstwy skorupy (0–6 bloków poza twardą 2-blokową ścianą).
	 */
	private static boolean isInsideSoftErodedShell(long seed, int wx, int y, int wz, double dist) {
		double lobeA = WorldgenMath.valueNoise2D(wx * 0.13 + y * 0.08, wz * 0.13 - y * 0.07, seed ^ 0x4A7C159E3779B97FL);
		double lobeB = WorldgenMath.valueNoise2D(wx * 0.27 - y * 0.17, wz * 0.27 + y * 0.15, seed ^ 0xBF58476D1CE4E5B9L);
		double lobe = lobeA * 0.65 + lobeB * 0.35;
		double normalizedLobe = WorldgenMath.clampDouble((lobe - 0.18) / 0.64, 0.0, 1.0);
		double rawSoft = normalizedLobe * 6.0;

		double erosionNoise = WorldgenMath.valueNoise2D(
				wx * 0.55 + y * 0.41,
				wz * 0.55 - y * 0.37,
				seed ^ 0x94D049BB133111EBL
		);
		double shellReach = 2.0 + Math.max(0.0, rawSoft - erosionNoise * 1.4);
		if (dist > shellReach) {
			return false;
		}
		if (dist > shellReach - 1.1 && dist > 2.15) {
			long h = WorldgenMath.mix64(seed ^ (wx * 73856093L) ^ (y * 83492791L) ^ (wz * 19349663L));
			double chipProb = (dist - (shellReach - 1.1)) / 1.1;
			double roll = ((h >>> 40) & 0xFFFFL) / 65536.0;
			if (roll < chipProb * 0.55) {
				return false;
			}
		}
		return true;
	}

	private static BlockState selectCaveSealRock(LakeBedTheme theme, int y, int waterY) {
		if (y < 0) {
			return LakeBedPalette.DEEPSLATE_STATE;
		}
		if (theme != null && y >= 48 && y >= waterY - 8) {
			if (theme == LakeBedTheme.BADLANDS) {
				return LakeBedPalette.TERRACOTTA_STATE;
			}
			if (theme == LakeBedTheme.DESERT) {
				return LakeBedPalette.SANDSTONE_STATE;
			}
		}
		return LakeBedPalette.STONE_STATE;
	}
}
