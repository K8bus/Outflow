package com.k8bus.outflow.worldgen.structure;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionStructure;

/**
 * Deterministycznie spycha struktury rozpoczynające się na lodowcu na najbliższy suchy,
 * bezlodowcowy, bezjeziorny i odpowiednio płaski teren o poprawnym biomie w bezpiecznym promieniu chunków.
 */
final class StructureGlacierRelocator {
	/**
	 * Prekomputowana tabela przesunięć chunków {@code (dx, dz)} w promieniu
	 * {@link StructureGuardContext#MAX_RELOCATION_RADIUS_CHUNKS}, posortowana deterministycznie
	 * rosnąco według odległości euklidesowej od oryginalnego chunka.
	 */
	private static final int[][] SPIRAL_OFFSETS = buildSpiralOffsets(StructureGuardContext.MAX_RELOCATION_RADIUS_CHUNKS);

	private StructureGlacierRelocator() {
	}

	/**
	 * Buduje deterministyczną, posortowaną według odległości euklidesowej listę przesunięć chunków {@code (dx, dz)}
	 * w kole o promieniu {@code maxRadius} chunków (z pominięciem punktu {@code (0, 0)}).
	 */
	private static int[][] buildSpiralOffsets(int maxRadius) {
		int maxDistSq = maxRadius * maxRadius + 1;
		List<int[]> list = new ArrayList<>();
		for (int dx = -maxRadius; dx <= maxRadius; dx++) {
			for (int dz = -maxRadius; dz <= maxRadius; dz++) {
				if (dx == 0 && dz == 0) continue;
				int distSq = dx * dx + dz * dz;
				if (distSq <= maxDistSq) {
					list.add(new int[]{dx, dz});
				}
			}
		}
		list.sort(Comparator
				.comparingInt((int[] o) -> o[0] * o[0] + o[1] * o[1])
				.thenComparingInt(o -> Math.max(Math.abs(o[0]), Math.abs(o[1])))
				.thenComparingInt(o -> o[0])
				.thenComparingInt(o -> o[1]));
		return list.toArray(new int[0][]);
	}

	/**
	 * Spiralnie przeszukuje sąsiednie chunki wokół punktu startowego na lodowcu w poszukiwaniu najbliższego
	 * suchego, wolnego od lodu i jezior, stosunkowo płaskiego terenu o poprawnym biomie dla danej struktury.
	 */
	static Optional<Structure.GenerationStub> tryRelocateOffGlacier(
			Structure structure,
			Structure.GenerationContext context,
			StructureGuardContext.ActiveContext ctx,
			boolean undergroundStep,
			int checkRadius
	) {
		int maxShift = StructureGuardContext.getMaxGlacierRelocationChunks(structure);
		int maxShiftSq = maxShift * maxShift + 1;
		ChunkPos originChunk = context.chunkPos();
		int origCx = originChunk.x();
		int origCz = originChunk.z();

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				context.chunkGenerator(), context.heightAccessor(), context.randomState()
		);
		int seaLevel = heightSampler.getSeaLevel();

		for (int i = 0; i < SPIRAL_OFFSETS.length; i++) {
			int dx = SPIRAL_OFFSETS[i][0];
			int dz = SPIRAL_OFFSETS[i][1];
			int distSq = dx * dx + dz * dz;
			if (distSq > maxShiftSq) {
				// Tabela SPIRAL_OFFSETS jest posortowana rosnąco po distSq — dalsze wpisy również przekroczą limit
				break;
			}
			if (Math.abs(dx) > maxShift || Math.abs(dz) > maxShift) {
				continue;
			}

			int candCx = origCx + dx;
			int candCz = origCz + dz;
			int candX = (candCx << 4) + 8;
			int candZ = (candCz << 4) + 8;

			// Wstępny test 1: kandydat musi leżeć całkowicie poza lodowcem (z 4-blokowym buforem bezpieczeństwa)
			if (StructureGlacierChecker.isBoxOnGlacier(
					ctx,
					candX - checkRadius,
					Integer.MIN_VALUE,
					candZ - checkRadius,
					candX + checkRadius,
					Integer.MAX_VALUE,
					candZ + checkRadius,
					4,
					StructureGuardContext.GLACIER_TARGET_CLEAR_THICKNESS,
					true
			)) {
				continue;
			}

			// Wstępny test 2: wysokość nad poziomem morza i rozsądne nachylenie terenu (omijamy strome ściany kanionów)
			int centerY = heightSampler.sampleHeight(candX, candZ);
			if (!undergroundStep && centerY < seaLevel) {
				continue;
			}
			if (!isTerrainFlatEnoughForStructure(heightSampler, structure, candX, candZ, centerY, seaLevel, undergroundStep)) {
				continue;
			}

			// Wstępny test 3: szybka kontrola biomu przed kosztowniejszym uruchomieniem findValidGenerationPoint
			if (!undergroundStep) {
				if (!context.validBiome().test(context.noiseBiomeResolver().getNoiseBiome(
						QuartPos.fromBlock(candX), QuartPos.fromBlock(centerY), QuartPos.fromBlock(candZ)
				))) {
					continue;
				}
			}

			// Wstępny test 4: kandydat nie może wpadać w jezioro ani rzekę odpływową
			int preMinY = undergroundStep ? centerY - 16 : centerY - 2;
			int preMaxY = centerY + 12;
			if (StructureFloodChecker.isBoxFlooded(
					ctx,
					candX - checkRadius,
					preMinY,
					candZ - checkRadius,
					candX + checkRadius,
					preMaxY,
					candZ + checkRadius,
					2,
					2.5,
					false,
					false
			)) {
				continue;
			}

			// Właściwa weryfikacja waniliową logiką struktury na przesuniętym chunku (z deterministycznym seedem chunka)
			ChunkPos candChunkPos = new ChunkPos(candCx, candCz);
			WorldgenRandom candRandom = new WorldgenRandom(new LegacyRandomSource(0L));
			candRandom.setLargeFeatureSeed(context.seed(), candCx, candCz);
			Structure.GenerationContext shiftedCtx = new Structure.GenerationContext(
					context.registryAccess(),
					context.chunkGenerator(),
					context.biomeSource(),
					context.climateSampler(),
					context.noiseBiomeResolver(),
					context.randomState(),
					context.structureTemplateManager(),
					candRandom,
					context.seed(),
					candChunkPos,
					context.heightAccessor(),
					context.validBiome()
			);

			Optional<Structure.GenerationStub> shiftedOpt;
			StructureGuardContext.beginRelocation();
			try {
				shiftedOpt = structure.findValidGenerationPoint(shiftedCtx);
			} finally {
				StructureGuardContext.endRelocation();
			}
			if (shiftedOpt == null || shiftedOpt.isEmpty()) {
				continue;
			}

			// Dokładna weryfikacja faktycznie wylosowanej pozycji startowej (np. Jigsaw używa rogu chunka zamiast środka)
			Structure.GenerationStub candStub = shiftedOpt.get();
			BlockPos sp = candStub.position();
			int spY = sp.getY();
			int stubMinY = undergroundStep ? spY : spY - 2;
			int stubMaxY = undergroundStep ? spY + 24 : spY + 12;
			if (StructureGlacierChecker.isBoxOnGlacier(
					ctx,
					sp.getX() - checkRadius,
					stubMinY,
					sp.getZ() - checkRadius,
					sp.getX() + checkRadius,
					stubMaxY,
					sp.getZ() + checkRadius,
					2,
					StructureGuardContext.GLACIER_TARGET_CLEAR_THICKNESS,
					false
			)) {
				continue;
			}
			if (StructureFloodChecker.isBoxFlooded(
					ctx,
					sp.getX() - checkRadius,
					stubMinY,
					sp.getZ() - checkRadius,
					sp.getX() + checkRadius,
					stubMaxY,
					sp.getZ() + checkRadius,
					1,
					2.5,
					false,
					false
			)) {
				continue;
			}

			ctx.relocated = true;
			StructureGuardContext.logRelocation(structure, origCx, origCz, sp.getX(), spY, sp.getZ());
			return Optional.of(candStub);
		}
		return Optional.empty();
	}

	/**
	 * Sprawdza, czy teren wokół kandydata {@code (centerX, centerZ)} jest wystarczająco łagodny,
	 * aby nie spychać struktur na pionowe klify lub strome ściany kanionów.
	 */
	private static boolean isTerrainFlatEnoughForStructure(
			FastHeightSampler heightSampler,
			Structure structure,
			int centerX,
			int centerZ,
			int centerY,
			int seaLevel,
			boolean undergroundStep
	) {
		int slopeRadius = structure instanceof WoodlandMansionStructure ? 16
				: (structure instanceof JigsawStructure ? 10 : 8);
		int maxSlope = (undergroundStep || structure instanceof JigsawStructure || structure instanceof WoodlandMansionStructure)
				? 14
				: 10;

		int hE = heightSampler.sampleHeight(centerX + slopeRadius, centerZ);
		int hW = heightSampler.sampleHeight(centerX - slopeRadius, centerZ);
		int hS = heightSampler.sampleHeight(centerX, centerZ + slopeRadius);
		int hN = heightSampler.sampleHeight(centerX, centerZ - slopeRadius);

		int minH = Math.min(centerY, Math.min(Math.min(hE, hW), Math.min(hS, hN)));
		int maxH = Math.max(centerY, Math.max(Math.max(hE, hW), Math.max(hS, hN)));
		if (!undergroundStep && minH < seaLevel - 1) {
			return false;
		}
		return (maxH - minH) <= maxSlope;
	}
}
