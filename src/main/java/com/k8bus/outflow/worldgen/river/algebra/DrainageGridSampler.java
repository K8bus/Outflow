package com.k8bus.outflow.worldgen.river.algebra;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.BoundaryPortal;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.util.ParallelRowExecutor;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import com.k8bus.outflow.worldgen.feature.CachingBiomeResolver;

/**
 * Równoległy próbnik siatki algebraicznej {@link MegaRegion}:
 * 5-punktowy min-pooling terenu (współdzielone narożniki + środek komórki),
 * klasyfikacja ujść oceanicznych i halo, szacowanie opadów/spływu lokalnego oraz kotwiczenie portali PetaRegion.
 */
public final class DrainageGridSampler {
	private DrainageGridSampler() {
	}

	public record SampledDrainageGrid(
			short[] prelimY,
			byte[] sinkType,
			float[] localRunoff,
			float[] portalInflow,
			boolean[] incomingPortal
	) {
	}

	public static SampledDrainageGrid sampleGrid(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			int side,
			int haloCells,
			int cellShift,
			int cellSize,
			int minBlockX,
			int minBlockZ,
			int seaLevel,
			int oceanWaterY
	) {
		int area = side * side;
		short[] prelimY = new short[area];
		byte[] sinkType = new byte[area];
		float[] localRunoff = new float[area];
		boolean[] incomingPortal = new boolean[area];

		int cornerSide = side + 1;
		short[] cornerY = new short[cornerSide * cornerSide];
		int cornerStripes = 16;
		ParallelRowExecutor.runParallelRows(cornerStripes, stripe -> {
			FastHeightSampler s = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			int cz0 = (stripe * cornerSide) / cornerStripes;
			int cz1 = ((stripe + 1) * cornerSide) / cornerStripes;
			for (int cz = cz0; cz < cz1; cz++) {
				int wz = minBlockZ + ((cz - haloCells) << cellShift);
				int row = cz * cornerSide;
				for (int cx = 0; cx < cornerSide; cx++) {
					int wx = minBlockX + ((cx - haloCells) << cellShift);
					cornerY[row + cx] = (short) s.samplePrelimHeight(wx, wz);
				}
			}
		});

		int cellStripes = 16;
		ParallelRowExecutor.runParallelRows(cellStripes, stripe -> {
			FastHeightSampler s = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			CachingBiomeResolver br = CachingBiomeResolver.create(ctx.chunkGenerator().getBiomeSource(), ctx.randomState());
			int pz0 = (stripe * side) / cellStripes;
			int pz1 = ((stripe + 1) * side) / cellStripes;
			for (int pz = pz0; pz < pz1; pz++) {
				int wz = minBlockZ + ((pz - haloCells) << cellShift) + (cellSize >> 1);
				int row = pz * side;
				int cRow0 = pz * cornerSide;
				int cRow1 = cRow0 + cornerSide;
				boolean edgeZ = (pz == 0 || pz == side - 1);
				for (int px = 0; px < side; px++) {
					int idx = row + px;
					int wx = minBlockX + ((px - haloCells) << cellShift) + (cellSize >> 1);
					int h = s.samplePrelimHeight(wx, wz);

					boolean edge = edgeZ || px == 0 || px == side - 1;
					Holder<Biome> biome = br.getNoiseBiome(wx >> 2, Math.max(seaLevel, h) >> 2, wz >> 2);
					boolean oceanBiome = biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_DEEP_OCEAN);
					boolean trueOcean = h <= seaLevel - 3
							|| (oceanBiome && h <= seaLevel && !s.isSolid(wx, oceanWaterY, wz));

					if (trueOcean) {
						prelimY[idx] = (short) h;
						sinkType[idx] = DrainageSinkType.SINK_OCEAN;
						localRunoff[idx] = 0.0f;
					} else {
						int hMin = h;
						int c00 = cornerY[cRow0 + px];
						int c10 = cornerY[cRow0 + px + 1];
						int c01 = cornerY[cRow1 + px];
						int c11 = cornerY[cRow1 + px + 1];
						if (c00 < hMin) hMin = c00;
						if (c10 < hMin) hMin = c10;
						if (c01 < hMin) hMin = c01;
						if (c11 < hMin) hMin = c11;
						prelimY[idx] = (short) hMin;
						if (edge) {
							sinkType[idx] = DrainageSinkType.SINK_HALO;
						}
						boolean dry = !biome.value().hasPrecipitation();
						float precip = dry ? 0.24f : 1.0f;
						if (h > seaLevel + 28) {
							precip += Math.min(0.85f, (h - seaLevel - 28) * 0.011f);
						}
						CryoRegime regime = mega.sampleCryoRegime(wx, wz);
						if (regime == CryoRegime.ALPINE_MIXED) {
							precip += 0.35f + Math.min(1.5f, mega.sampleIceFlux(wx, wz) * 0.06f);
						} else if (regime == CryoRegime.GLACIAL_WALL) {
							precip *= 0.45f;
						}
						localRunoff[idx] = precip * 0.25f;
					}
				}
			}
		});

		float[] portalInflow = new float[area];
		List<BoundaryPortal> petaPortals = mega.petaPortals;
		for (int i = 0, n = petaPortals.size(); i < n; i++) {
			BoundaryPortal p = petaPortals.get(i);
			if (p.kind() != BoundaryPortal.PortalKind.RIVER) {
				continue;
			}
			if (p.outgoing()) {
				int outWx = p.blockX() + Math.round(p.flowDirX() * (haloCells * cellSize));
				int outWz = p.blockZ() + Math.round(p.flowDirZ() * (haloCells * cellSize));
				int cx = WorldgenMath.clampInt(((outWx - minBlockX) >> cellShift) + haloCells, 0, side - 1);
				int cz = WorldgenMath.clampInt(((outWz - minBlockZ) >> cellShift) + haloCells, 0, side - 1);
				int outIdx = cz * side + cx;
				if (sinkType[outIdx] != DrainageSinkType.SINK_OCEAN) {
					sinkType[outIdx] = DrainageSinkType.SINK_PORTAL;
				}
			} else {
				int inWx = p.blockX() + Math.round(p.flowDirX() * (cellSize * 0.5f));
				int inWz = p.blockZ() + Math.round(p.flowDirZ() * (cellSize * 0.5f));
				int cx = WorldgenMath.clampInt(((inWx - minBlockX) >> cellShift) + haloCells, 1, side - 2);
				int cz = WorldgenMath.clampInt(((inWz - minBlockZ) >> cellShift) + haloCells, 1, side - 2);
				int inIdx = cz * side + cx;
				portalInflow[inIdx] = Math.max(portalInflow[inIdx], p.waterFlux() * 4.0f);
				incomingPortal[inIdx] = true;
			}
		}

		return new SampledDrainageGrid(prelimY, sinkType, localRunoff, portalInflow, incomingPortal);
	}
}
