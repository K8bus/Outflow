package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasureStructure;
import net.minecraft.world.level.levelgen.structure.structures.EndCityStructure;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftStructure;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure;
import net.minecraft.world.level.levelgen.structure.structures.NetherFossilStructure;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentStructure;
import net.minecraft.world.level.levelgen.structure.structures.OceanRuinStructure;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckStructure;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdStructure;

/**
 * Zbieranie obwiedni chronionych struktur powierzchniowych oraz płynne wygaszanie
 * miąższości lodowców wokół wiosek, posterunków i innych struktur naziemnych.
 */
public final class SiaStructureProtection {
	private SiaStructureProtection() {
	}

	/**
	 * Zbiera obwiednie chronionych powierzchniowych {@link StructurePiece} w promieniu
	 * {@link SiaGlacierConfig#STRUCTURE_MARGIN_BLOCKS} bloków od bieżącego chunka, odczytując
	 * bezblokadowo sąsiedztwo 3x3 chunków w {@link WorldGenLevel}.
	 * Zwraca {@code null} (bez alokacji), gdy żadna struktura nie nachodzi na to sąsiedztwo.
	 */
	public static List<BoundingBox> collectNearbyStructureBoxes(
			WorldGenLevel level,
			int chunkX,
			int chunkZ,
			int chunkMinX,
			int chunkMinZ
	) {
		int padMinX = chunkMinX - SiaGlacierConfig.STRUCTURE_MARGIN_BLOCKS;
		int padMaxX = chunkMinX + 15 + SiaGlacierConfig.STRUCTURE_MARGIN_BLOCKS;
		int padMinZ = chunkMinZ - SiaGlacierConfig.STRUCTURE_MARGIN_BLOCKS;
		int padMaxZ = chunkMinZ + 15 + SiaGlacierConfig.STRUCTURE_MARGIN_BLOCKS;

		Set<StructureStart> seenStarts = null;
		List<BoundingBox> boxes = null;

		for (int dx = -1; dx <= 1; dx++) {
			int cx = chunkX + dx;
			for (int dz = -1; dz <= 1; dz++) {
				int cz = chunkZ + dz;
				if (!level.hasChunk(cx, cz)) continue;
				ChunkAccess c = level.getChunk(cx, cz, ChunkStatus.STRUCTURE_REFERENCES, false);
				if (c == null) continue;

				Map<Structure, StructureStart> starts = c.getAllStarts();
				if (!starts.isEmpty()) {
					for (Map.Entry<Structure, StructureStart> entry : starts.entrySet()) {
						Structure structure = entry.getKey();
						if (!shouldMaskStructure(structure)) continue;
						StructureStart start = entry.getValue();
						if (start == null || start.getPieces().isEmpty()) continue;
						if (seenStarts == null) {
							seenStarts = Collections.newSetFromMap(new IdentityHashMap<>());
						}
						if (seenStarts.add(start)) {
							boxes = appendOverlappingPieces(start, padMinX, padMaxX, padMinZ, padMaxZ, boxes);
						}
					}
				}

				Map<Structure, LongSet> refs = c.getAllReferences();
				if (refs.isEmpty()) continue;
				for (Map.Entry<Structure, LongSet> entry : refs.entrySet()) {
					Structure structure = entry.getKey();
					if (!shouldMaskStructure(structure)) continue;
					LongSet refChunks = entry.getValue();
					if (refChunks == null || refChunks.isEmpty()) continue;
					LongIterator it = refChunks.iterator();
					while (it.hasNext()) {
						long packed = it.nextLong();
						int rx = ChunkPos.getX(packed);
						int rz = ChunkPos.getZ(packed);
						if (!level.hasChunk(rx, rz)) continue;
						ChunkAccess refChunk = level.getChunk(rx, rz, ChunkStatus.STRUCTURE_STARTS, false);
						if (refChunk == null) continue;
						StructureStart start = refChunk.getStartForStructure(structure);
						if (start == null || start.getPieces().isEmpty()) continue;
						if (seenStarts == null) {
							seenStarts = Collections.newSetFromMap(new IdentityHashMap<>());
						}
						if (seenStarts.add(start)) {
							boxes = appendOverlappingPieces(start, padMinX, padMaxX, padMinZ, padMaxZ, boxes);
						}
					}
				}
			}
		}

		return boxes;
	}

	/**
	 * Dodaje do listy {@code boxes} obwiednie poszczególnych elementów struktury {@code start},
	 * które przecinają zadany prostokąt {@code [padMinX..padMaxX] x [padMinZ..padMaxZ]}.
	 */
	private static List<BoundingBox> appendOverlappingPieces(
			StructureStart start,
			int padMinX,
			int padMaxX,
			int padMinZ,
			int padMaxZ,
			List<BoundingBox> boxes
	) {
		BoundingBox total = start.getBoundingBox();
		if (total.maxX() < padMinX || total.minX() > padMaxX
				|| total.maxZ() < padMinZ || total.minZ() > padMaxZ) {
			return boxes;
		}
		List<StructurePiece> pieces = start.getPieces();
		for (int i = 0, n = pieces.size(); i < n; i++) {
			BoundingBox pb = pieces.get(i).getBoundingBox();
			if (pb.maxX() < padMinX || pb.minX() > padMaxX
					|| pb.maxZ() < padMinZ || pb.minZ() > padMaxZ) {
				continue;
			}
			if (boxes == null) {
				boxes = new ArrayList<>(8);
			}
			boxes.add(pb);
		}
		return boxes;
	}

	/**
	 * Rozstrzyga, czy dana struktura powinna być chroniona przed przykryciem przez lodowiec
	 * (pomija struktury podziemne, oceaniczne oraz struktury innych wymiarów).
	 */
	private static boolean shouldMaskStructure(Structure structure) {
		if (structure.step() == GenerationStep.Decoration.UNDERGROUND_DECORATION
				|| structure.step() == GenerationStep.Decoration.UNDERGROUND_STRUCTURES) {
			return false;
		}
		return !(structure instanceof StrongholdStructure
				|| structure instanceof MineshaftStructure
				|| structure instanceof OceanMonumentStructure
				|| structure instanceof OceanRuinStructure
				|| structure instanceof ShipwreckStructure
				|| structure instanceof BuriedTreasureStructure
				|| structure instanceof NetherFortressStructure
				|| structure instanceof NetherFossilStructure
				|| structure instanceof EndCityStructure);
	}

	/**
	 * Płynnie wygasza miąższość lodowca do {@code 0} wewnątrz oraz w pasie {@code 2..outerMargin} bloków
	 * wokół dowolnego elementu struktury powierzchniowej, skalując szerokość stoku wygaszania (8..16 bloków)
	 * proporcjonalnie do lokalnej grubości lodu, aby nigdy nie powstawały pionowe wyrwy w lodowcu.
	 */
	public static float computeStructureMask(List<BoundingBox> boxes, int wx, int wz, int surfaceY, float localThickness) {
		double outerMargin = Math.min(SiaGlacierConfig.STRUCTURE_MARGIN_BLOCKS, Math.max(8.0, 4.0 + localThickness * 1.25));
		float minDistSq = Float.POSITIVE_INFINITY;
		for (int i = 0, n = boxes.size(); i < n; i++) {
			BoundingBox pb = boxes.get(i);
			if (pb.maxY() < surfaceY - 14) continue;
			int dx = wx < pb.minX() ? (pb.minX() - wx) : (wx > pb.maxX() ? (wx - pb.maxX()) : 0);
			int dz = wz < pb.minZ() ? (pb.minZ() - wz) : (wz > pb.maxZ() ? (wz - pb.maxZ()) : 0);
			float dSq = dx * dx + dz * dz;
			if (dSq == 0.0f) {
				return 0.0f;
			}
			if (dSq < minDistSq) {
				minDistSq = dSq;
			}
		}
		if (minDistSq >= outerMargin * outerMargin) {
			return 1.0f;
		}
		double dist = Math.sqrt(minDistSq);
		return (float) WorldgenMath.smoothstep(2.0, outerMargin, dist);
	}
}
