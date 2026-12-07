package com.k8bus.outflow.worldgen.structure;

import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.region.MacroRegion;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;
import net.minecraft.world.level.levelgen.structure.SinglePieceStructure;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.IglooStructure;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.phys.AABB;

/**
 * Publiczna fasada ochrony powierzchniowych wiosek i struktur w Overworldzie przed zalewaniem
 * przez deterministyczne jeziora i rzeki Outflow oraz przed wycinaniem pionowych dziur
 * w alpejskich lodowcach SIA ({@link SiaGlacierField}) i torosach lodowych.
 *
 * <p>Odpytuje buforowany {@link MacroRegion} już na etapie {@code STRUCTURE_STARTS} oraz podczas {@code /locate}:
 * spycha punkty startowe z lodowców na najbliższy suchy teren, odrzuca zalane punkty startowe,
 * kieruje rozbudowę elementów potomnych Jigsaw z dala od wody i lodu oraz waliduje końcowy {@link StructureStart}.
 */
public final class LakeStructureGuard {
	private LakeStructureGuard() {
	}

	/** Określa, czy dana struktura powinna być chroniona przed zalaniem przez powierzchniowe wody Outflow. */
	public static boolean shouldProtectStructure(
			Structure structure,
			ChunkGenerator chunkGenerator,
			ResourceKey<Level> dimension
	) {
		return StructureGuardContext.shouldProtectStructure(structure, chunkGenerator, dimension);
	}

	/** Ustawia nowy kontekst ochrony struktury dla bieżącego wątku i zwraca poprzedni do późniejszego przywrócenia. */
	public static StructureGuardContext.ActiveContext pushContext(
			Structure structure,
			RegistryAccess registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long seed,
			int originChunkX,
			int originChunkZ
	) {
		return StructureGuardContext.pushContext(
				structure, registryAccess, heightAccessor, chunkGenerator, randomState, seed, originChunkX, originChunkZ
		);
	}

	/** Przywraca poprzedni kontekst ochrony struktury na bieżącym wątku lub usuwa wpis, gdy {@code prev == null}. */
	public static void popContext(StructureGuardContext.ActiveContext prev) {
		StructureGuardContext.popContext(prev);
	}

	/** Ustawia aktualnie sprawdzany wymiar w zmiennej wątkowej i zwraca poprzednią wartość. */
	public static ResourceKey<Level> pushCheckDimension(ResourceKey<Level> dimension) {
		return StructureGuardContext.pushCheckDimension(dimension);
	}

	/** Przywraca poprzednio ustawiony wymiar w zmiennej wątkowej lub usuwa wpis, gdy {@code prev == null}. */
	public static void popCheckDimension(ResourceKey<Level> prev) {
		StructureGuardContext.popCheckDimension(prev);
	}

	/** Zwraca aktualnie sprawdzany wymiar w zmiennej wątkowej (lub {@code null}, jeśli nie ustawiono). */
	public static ResourceKey<Level> currentCheckDimension() {
		return StructureGuardContext.currentCheckDimension();
	}

	/** Zwraca {@code true}, jeśli bieżący wątek znajduje się właśnie wewnątrz rekurencyjnego testu relokacji. */
	public static boolean isRelocating() {
		return StructureGuardContext.isRelocating();
	}

	/**
	 * Weryfikuje proponowany punkt startowy struktury ({@code GenerationStub}) pod kątem kolizji z lodowcami,
	 * jeziorami oraz rzekami Outflow:
	 * <ul>
	 *   <li>Jeśli punkt leży na lodowcu SIA lub torosach lodowych, próbuje <b>zepchnąć</b> strukturę spiralnie
	 *       na najbliższy suchy, bezlodowcowy, bezjeziorny i w miarę płaski teren o poprawnym biomie.</li>
	 *   <li>Zwraca {@code null}, jeśli oryginalny {@code stub} jest poprawny i nie wymaga zmiany.</li>
	 *   <li>Zwraca {@code Optional.of(relocatedStub)}, jeśli relokacja się powiodła.</li>
	 *   <li>Zwraca {@code Optional.empty()}, jeśli punkt jest zalany przez jezioro/rzekę lub brak bezpiecznego miejsca obok lodowca.</li>
	 * </ul>
	 */
	public static Optional<Structure.GenerationStub> validateOrRelocateGenerationStub(
			Structure structure,
			Structure.GenerationContext context,
			Structure.GenerationStub stub
	) {
		StructureGuardContext.ActiveContext ctx = StructureGuardContext.currentContext();
		if (ctx == null) {
			ResourceKey<Level> dim = StructureGuardContext.currentCheckDimension();
			if (!StructureGuardContext.shouldProtectStructure(structure, context.chunkGenerator(), dim)) {
				return null;
			}
		}

		// Wyznaczenie pionowego przedziału kontroli z rozróżnieniem struktur częściowo podziemnych i powierzchniowych
		BlockPos pos = stub.position();
		int posY = pos.getY();
		boolean undergroundStep = structure.step() == GenerationStep.Decoration.UNDERGROUND_STRUCTURES;
		int checkMinY;
		int checkMaxY;
		if (undergroundStep) {
			// Ruiny Szlaku zaczynają się ~15 bloków pod ziemią i sięgają powierzchni; Komnaty Prób leżą głęboko pod ziemią
			if (posY < 44) {
				return null;
			}
			checkMinY = posY;
			checkMaxY = posY + 24;
		} else {
			if (posY < 60) {
				return null;
			}
			checkMinY = posY - 2;
			checkMaxY = posY + 12;
		}

		if (ctx == null) {
			ChunkPos cp = context.chunkPos();
			ctx = new StructureGuardContext.ActiveContext(
					structure,
					context.registryAccess(),
					context.heightAccessor(),
					context.chunkGenerator(),
					context.randomState(),
					context.seed(),
					cp.x,
					cp.z
			);
		}

		// 1. Najpierw sprawdzamy lodowce: jeśli punkt startowy trafia w lodowiec, próbujemy zepchnąć strukturę na najbliższy suchy teren
		int radius = StructureGuardContext.getStartCheckRadius(structure);
		boolean onGlacier = StructureGlacierChecker.isBoxOnGlacier(
				ctx,
				pos.getX() - radius,
				checkMinY,
				pos.getZ() - radius,
				pos.getX() + radius,
				checkMaxY,
				pos.getZ() + radius,
				0,
				StructureGuardContext.GLACIER_START_MIN_THICKNESS,
				false
		);
		if (onGlacier) {
			Optional<Structure.GenerationStub> relocated = StructureGlacierRelocator.tryRelocateOffGlacier(
					structure, context, ctx, undergroundStep, radius
			);
			if (relocated.isPresent()) {
				return relocated;
			}
			StructureGuardContext.logRejection("glacier-start", structure, pos.getX(), posY, pos.getZ());
			return Optional.empty();
		}

		// 2. Jeśli punkt nie leży na lodowcu, sprawdzamy zalanie przez jeziora wysokogórskie i rzeki odpływowe
		boolean flooded = StructureFloodChecker.isBoxFlooded(
				ctx,
				pos.getX() - radius,
				checkMinY,
				pos.getZ() - radius,
				pos.getX() + radius,
				checkMaxY,
				pos.getZ() + radius,
				0,
				2.5,
				false,
				false
		);
		if (flooded) {
			StructureGuardContext.logRejection("start", structure, pos.getX(), posY, pos.getZ());
			return Optional.empty();
		}
		return null;
	}

	/**
	 * Sprawdza, czy kandydacki element struktury Jigsaw koliduje z zalanym obszarem jeziora/rzeki,
	 * nachodzi na gruby lód lodowca lub wykracza poza bezpieczny promień referencji po relokacji.
	 * Wykorzystywane podczas układania elementów potomnych, by kierować rozbudowę osady w głąb suchego brzegu.
	 */
	public static boolean isActiveJigsawPieceFlooded(AABB candidateBounds) {
		StructureGuardContext.ActiveContext ctx = StructureGuardContext.currentContext();
		if (ctx == null) {
			return false;
		}
		int maxY = Mth.floor(candidateBounds.maxY);
		if (maxY < StructureGuardContext.MIN_OUTFLOW_WATER_Y) {
			return false;
		}
		int minX = Mth.floor(candidateBounds.minX);
		int minY = Mth.floor(candidateBounds.minY);
		int minZ = Mth.floor(candidateBounds.minZ);
		int maxX = Mth.floor(candidateBounds.maxX);
		int maxZ = Mth.floor(candidateBounds.maxZ);

		// Jeśli wioska została zepchnięta z lodowca, pilnujemy, by żaden jej element nie wyszedł poza ±7 chunków
		// od oryginalnego chunka właściciela (gwarantuje spójność z 8-chunkowym oknem STRUCTURE_REFERENCES).
		if (ctx.relocated && StructureGuardContext.isOutsideSafeReferenceRange(ctx, minX, minZ, maxX, maxZ)) {
			return true;
		}

		// Odrzuca każdy niepodziemny element Jigsaw, którego poszerzony obrys nachodzi na zalaną kolumnę jeziora/rzeki.
		if (StructureFloodChecker.isBoxFlooded(ctx, minX, minY, minZ, maxX, maxY, maxZ, 2, 2.5, true, false)) {
			return true;
		}
		// Blokuje także wchodzenie budynków i dróg potomnych z powrotem na gruby lód lodowca SIA lub torosy
		return StructureGlacierChecker.isBoxOnGlacier(
				ctx, minX, minY, minZ, maxX, maxY, maxZ, 2, StructureGuardContext.GLACIER_JIGSAW_MIN_THICKNESS, false
		);
	}

	/**
	 * Wykonuje końcową walidację wszystkich elementów złożonego {@link StructureStart},
	 * wychwytując zalane części, kolizje z grubym lodem lodowca oraz wyjście poza okno referencji po relokacji.
	 */
	public static boolean isStructureStartFlooded(Structure structure, StructureStart start) {
		StructureGuardContext.ActiveContext ctx = StructureGuardContext.currentContext();
		if (ctx == null) {
			return false;
		}
		boolean structureSnapsToSurface = structure instanceof SinglePieceStructure
				|| structure instanceof IglooStructure;
		BoundingBox totalBox = start.getBoundingBox();
		if (!structureSnapsToSurface && totalBox.maxY() < StructureGuardContext.MIN_OUTFLOW_WATER_Y) {
			return false;
		}

		// Ochrona granic chunków dla struktur przesuniętych z lodowca: cały StructureStart musi zmieścić się w ±7 chunkach
		if (ctx.relocated && StructureGuardContext.isOutsideSafeReferenceRange(
				ctx, totalBox.minX(), totalBox.minZ(), totalBox.maxX(), totalBox.maxZ())) {
			StructureGuardContext.logRejection("relocated-bounds", structure, totalBox.getCenter().getX(), totalBox.minY(), totalBox.getCenter().getZ());
			return true;
		}

		// Przegląd wszystkich składowych elementów struktury z uwzględnieniem ich sposobu dopasowania do terenu
		List<StructurePiece> pieces = start.getPieces();
		boolean isJigsaw = structure instanceof JigsawStructure;
		for (int i = 0, n = pieces.size(); i < n; i++) {
			StructurePiece piece = pieces.get(i);
			BoundingBox pb = piece.getBoundingBox();
			boolean terrainMatching = piece instanceof PoolElementStructurePiece poolPiece
					&& poolPiece.getElement().getProjection() == StructureTemplatePool.Projection.TERRAIN_MATCHING;
			boolean snapsToSurface = structureSnapsToSurface
					|| terrainMatching
					|| piece instanceof ScatteredFeaturePiece;
			if (!snapsToSurface && pb.maxY() < StructureGuardContext.MIN_OUTFLOW_WATER_Y) {
				continue;
			}
			int padXZ = (isJigsaw && i > 0) ? 1 : 2;
			double shoreMargin = (isJigsaw && i > 0) ? 2.0 : 2.5;
			if (StructureFloodChecker.isBoxFlooded(ctx, pb.minX(), pb.minY(), pb.minZ(), pb.maxX(), pb.maxY(), pb.maxZ(), padXZ, shoreMargin, snapsToSurface, snapsToSurface)) {
				StructureGuardContext.logRejection("pieces", structure, totalBox.getCenter().getX(), pb.minY(), totalBox.getCenter().getZ());
				return true;
			}
			// Końcowa siatka bezpieczeństwa przed grubym lodem (cienkie obrzeża < 2,5 bloku wygładzi maska w SiaGlacierField)
			if (StructureGlacierChecker.isBoxOnGlacier(ctx, pb.minX(), pb.minY(), pb.minZ(), pb.maxX(), pb.maxY(), pb.maxZ(), padXZ, StructureGuardContext.GLACIER_PIECE_MIN_THICKNESS, snapsToSurface)) {
				StructureGuardContext.logRejection("glacier-pieces", structure, totalBox.getCenter().getX(), pb.minY(), totalBox.getCenter().getZ());
				return true;
			}
		}
		return false;
	}
}
