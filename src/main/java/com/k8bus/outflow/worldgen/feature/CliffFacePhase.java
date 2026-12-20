package com.k8bus.outflow.worldgen.feature;

import com.k8bus.outflow.config.OutflowConfig;

import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Faza przetwarzania końcowego chunku odsłaniająca gołą skałę na stromych zboczach i klifach.
 *
 * <p>Dla kolumn terenu o dużym nachyleniu (z wyłączeniem biomów badlands oraz lodu lodowcowego)
 * zdejmuje miękką warstwę wierzchnią i zastępuje ją kamieniem lub łupkiem.
 */
public final class CliffFacePhase {
	/** Maksymalna głębokość (w blokach), na jaką zdejmowana jest miękka warstwa wierzchnia. */
	private static final int STRIP_DEPTH = 8;
	/** Domyślny stan bloku kamienia używany na klifach od poziomu {@code y >= 0}. */
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	/** Domyślny stan bloku łupku używany na klifach poniżej poziomu {@code y = 0}. */
	private static final BlockState DEEPSLATE_STATE = Blocks.DEEPSLATE.defaultBlockState();
	/** Predykat sprawdzający, czy dany stan bloku jest miękką warstwą wierzchnią. */
	private static final Predicate<BlockState> IS_SOFT_TOPSOIL = CliffFacePhase::isSoftTopsoil;

	/**
	 * Prywatny konstruktor klasy narzędziowej uniemożliwiający tworzenie instancji.
	 */
	private CliffFacePhase() {
	}

	/**
	 * Analizuje wskazany chunk i odsłania skalne ściany we wszystkich kolumnach o stromym nachyleniu.
	 */
	public static void apply(ChunkAccess chunk) {
		int highestSection = chunk.getHighestFilledSectionIndex();
		if (highestSection < 0) {
			return;
		}

		// Szybkie wyjście, jeśli żadna z wypełnionych sekcji chunku nie zawiera miękkiej warstwy wierzchniej
		LevelChunkSection[] sections = chunk.getSections();
		boolean hasSoftTopsoil = false;
		for (int i = 0; i <= highestSection; i++) {
			LevelChunkSection section = sections[i];
			if (!section.hasOnlyAir() && section.maybeHas(IS_SOFT_TOPSOIL)) {
				hasSoftTopsoil = true;
				break;
			}
		}
		if (!hasSoftTopsoil) {
			return;
		}

		int minX = chunk.getPos().getMinBlockX();
		int minZ = chunk.getPos().getMinBlockZ();
		int minY = chunk.getMinY();
		int maxY = chunk.getMaxY();
		int minSectionY = chunk.getMinSectionY();

		// Jednorazowa inicjalizacja mapy OCEAN_FLOOR, a następnie bezpośredni odczyt (pomija powietrze, wodę i warstwy śniegu w O(1))
		chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, 0, 0);
		Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR);

		// Wyznaczenie siatki 16x16 rzeczywistych wysokości solidnego podłoża w chunku
		int[][] heights = new int[16][16];
		for (int lx = 0; lx < 16; lx++) {
			for (int lz = 0; lz < 16; lz++) {
				int startY = Math.min(maxY, oceanFloor.getFirstAvailable(lx, lz) - 1);
				heights[lx][lz] = getRealHeight(sections, minSectionY, minY, lx, lz, startY);
			}
		}

		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		// Leniwa pamięć podręczna dla kwartów (4x4 bloki) wykluczająca biomy badlands (0 = nieznany, 1 = zwykły, 2 = badlands)
		byte[] badlandsQuarts = new byte[16];

		// Obliczenie lokalnego nachylenia terenu dla każdej kolumny i zdjęcie warstwy wierzchniej na stromych zboczach
		for (int lx = 0; lx < 16; lx++) {
			int west = Math.max(lx - 1, 0);
			int east = Math.min(lx + 1, 15);
			int spanX = east - west;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int north = Math.max(lz - 1, 0);
				int south = Math.min(lz + 1, 15);
				int spanZ = south - north;

				int hC = heights[lx][lz];
				int hN = heights[lx][north];
				int hS = heights[lx][south];
				int hW = heights[west][lz];
				int hE = heights[east][lz];
				int diffZ = hN - hS;
				int diffX = hW - hE;

				// Dokładny całkowitoliczbowy odpowiednik warunku sqrt((|diffX|/spanX)^2 + (|diffZ|/spanZ)^2) >= 2.0.
				// Ponieważ spanX i spanZ wynoszą zawsze 1 lub 2, przeskalowanie przez 2 daje (dx2/2)^2 + (dz2/2)^2 >= 4 <=> dx2^2 + dz2^2 >= 16.
				int dx2 = spanX == 2 ? diffX : (diffX << 1);
				int dz2 = spanZ == 2 ? diffZ : (diffZ << 1);
				if (dx2 * dx2 + dz2 * dz2 >= 16) {
					int maxN = Math.max(Math.max(hN, hS), Math.max(hW, hE));
					int minN = Math.min(Math.min(hN, hS), Math.min(hW, hE));
					// Płaskie dno u podnóża klifu lub pod nawisem: brak spadku poniżej hC, więc nie malujemy kamiennego paska po trawie
					if (hC - minN < 2) {
						continue;
					}
					boolean isTopRim = maxN <= hC + 1;
					// Na samej krawędzi/szczycie klifu zostawiamy 2 górne bloki darni/ziemi (nie odsłaniamy kamienia równo z trawą)
					if (isTopRim && hC - minN < 3) {
						continue;
					}
					int quartSlot = (bx << 2) | (lz >> 2);
					byte badlandsState = badlandsQuarts[quartSlot];
					if (badlandsState == 0) {
						boolean isBadlands = chunk.getNoiseBiome(bx, hC >> 2, lz >> 2).is(BiomeTags.IS_BADLANDS);
						badlandsState = isBadlands ? (byte) 2 : (byte) 1;
						badlandsQuarts[quartSlot] = badlandsState;
					}
					if (badlandsState == 2) {
						continue;
					}
					int stripOffset = isTopRim ? 2 : 0;
					stripTopsoil(chunk, sections, minSectionY, minY, minX + lx, lx, hC, stripOffset, minZ + lz, lz, pos);
				}
			}
		}
	}

	/**
	 * Szuka w dół od {@code startY} rzeczywistej wysokości solidnego podłoża (lub miękkiej warstwy wierzchniej),
	 * pomijając powietrze, wodę, lód oraz cienkie warstwy śniegu.
	 */
	private static int getRealHeight(
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int lx,
			int lz,
			int startY
	) {
		for (int y = startY; y > minY; y--) {
			int secIdx = (y >> 4) - minSectionY;
			if (secIdx < 0 || secIdx >= sections.length) {
				continue;
			}
			LevelChunkSection section = sections[secIdx];
			if (section.hasOnlyAir()) {
				// Przeskok na dół pustej sekcji (pętla zmniejszy jeszcze y o 1 przy kolejnej iteracji)
				y = (y & ~15);
				continue;
			}
			BlockState state = section.getBlockState(lx, y & 15, lz);
			if (!state.isAir() && !state.is(Blocks.WATER) && !state.is(Blocks.ICE) && !state.is(Blocks.SNOW)) {
				if (state.isSolidRender() || isSoftTopsoil(state)) {
					return y;
				}
			}
		}
		return 0;
	}

	/**
	 * Zastępuje miękką warstwę wierzchnią na stromym zboczu skałą klifu do głębokości {@link #STRIP_DEPTH}.
	 * Pomija kolumnę, jeśli warstwa śniegu spoczywa bezpośrednio na lodzie lodowcowym.
	 */
	private static void stripTopsoil(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int wx,
			int lx,
			int topY,
			int stripOffset,
			int wz,
			int lz,
			BlockPos.MutableBlockPos pos
	) {
		int stripDepth = Math.max(1, OutflowConfig.features().cliffStripDepth);
		// Nigdy nie zamieniaj w kamień śniegu spoczywającego na lodzie lodowcowym (blue_ice / packed_ice / ice)
		int checkStop = Math.max(minY - 1, topY - stripDepth - 2);
		for (int y = topY; y > checkStop; y--) {
			int secIdx = (y >> 4) - minSectionY;
			if (secIdx < 0 || secIdx >= sections.length) {
				continue;
			}
			LevelChunkSection section = sections[secIdx];
			if (section.hasOnlyAir()) {
				continue;
			}
			BlockState state = section.getBlockState(lx, y & 15, lz);
			if (state.is(Blocks.BLUE_ICE) || state.is(Blocks.PACKED_ICE) || state.is(Blocks.ICE)) {
				return;
			}
			if (!state.isAir() && !isSoftTopsoil(state) && !state.is(Blocks.POWDER_SNOW)) {
				break;
			}
		}
		// Właściwa zamiana miękkiej warstwy wierzchniej na kamień lub łupek (na górnej krawędzi zachowujemy stripOffset bloków darni/ziemi)
		int startY = topY - stripOffset;
		int stopY = Math.max(minY - 1, topY - stripDepth);
		for (int y = startY; y > stopY; y--) {
			int secIdx = (y >> 4) - minSectionY;
			if (secIdx < 0 || secIdx >= sections.length) {
				continue;
			}
			LevelChunkSection section = sections[secIdx];
			if (section.hasOnlyAir()) {
				continue;
			}
			BlockState state = section.getBlockState(lx, y & 15, lz);
			if (isSoftTopsoil(state)) {
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, cliffBlock(y), 2);
			} else if (!state.isAir()) {
				break;
			}
		}
	}

	/**
	 * Zwraca docelowy blok skalny klifu dla zadanej wysokości {@code y} (łupek poniżej zera, kamień od zera wzwyż).
	 */
	private static BlockState cliffBlock(int y) {
		return y < 0 ? DEEPSLATE_STATE : STONE_STATE;
	}

	/**
	 * Sprawdza, czy wskazany stan bloku należy do miękkiej warstwy wierzchniej podlegającej usunięciu na klifach.
	 */
	private static boolean isSoftTopsoil(BlockState state) {
		return state.is(Blocks.SNOW)
				|| state.is(Blocks.SNOW_BLOCK)
				|| state.is(Blocks.DIRT)
				|| state.is(Blocks.GRASS_BLOCK)
				|| state.is(Blocks.COARSE_DIRT)
				|| state.is(Blocks.PODZOL);
	}
}
