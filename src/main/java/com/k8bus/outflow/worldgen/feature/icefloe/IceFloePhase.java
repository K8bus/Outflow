package com.k8bus.outflow.worldgen.feature.icefloe;

import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Orkiestrator chunkowy fazy kier lodowych ({@code ref/img_12.png}).
 *
 * <p>Przekształca płaskie tafle zamarzniętej wody w chunku w wielokątne, trójwymiarowe pływające kry lodowe
 * przy użyciu {@link IceFloeVoronoiSampler} oraz {@link IceFloeBlockPlacer}.
 */
public final class IceFloePhase {
	/** Predykat sprawdzający, czy dany stan bloku jest zwykłym lodem. */
	private static final Predicate<BlockState> IS_ICE = state -> state.is(Blocks.ICE);

	private IceFloePhase() {
	}

	/**
	 * Przetwarza chunk {@code (chunkX, chunkZ)}, zamieniając płaskie tafle lodu na powierzchni wody
	 * w wielokątne kry lodowe z naturalnymi szczelinami, miękkim przejściem przybrzeżnym oraz kilem podwodnym.
	 */
	public static void apply(WorldGenLevel level, int chunkX, int chunkZ, long seed) {
		ChunkAccess chunk = level.getChunk(chunkX, chunkZ);
		int highestSection = chunk.getHighestFilledSectionIndex();
		if (highestSection < 0) {
			return;
		}

		// Szybkie wyjście, jeśli chunk nie zawiera bloków zwykłego lodu w żadnej wypełnionej sekcji
		LevelChunkSection[] sections = chunk.getSections();
		boolean hasIce = false;
		for (int i = 0; i <= highestSection; i++) {
			LevelChunkSection section = sections[i];
			if (!section.hasOnlyAir() && section.maybeHas(IS_ICE)) {
				hasIce = true;
				break;
			}
		}
		if (!hasIce) {
			return;
		}

		int minX = chunkX << 4;
		int minZ = chunkZ << 4;
		int minY = chunk.getMinY();
		int maxY = chunk.getMaxY();
		int minSectionY = chunk.getMinSectionY();

		// Inicjalizacja mapy wysokości powierzchni świata oraz wielokrotnie używanych buforów
		chunk.getHeight(Heightmap.Types.WORLD_SURFACE, 0, 0);
		Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE);

		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		FloePlateSample plate = new FloePlateSample();
		// Cache biomu FROZEN_RIVER w rozdzielczości 4x4 (0 = nieznany, 1 = inny biom, 2 = FROZEN_RIVER)
		byte[] quartFrozenRiver = new byte[16];

		// Przetwarzanie każdej kolumny 16x16 w chunku
		for (int lx = 0; lx < 16; lx++) {
			int wx = minX + lx;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int wz = minZ + lz;
				int y = worldSurface.getFirstAvailable(lx, lz) - 1;
				if (y <= minY) {
					continue;
				}
				int secIdx = (y >> 4) - minSectionY;
				if (secIdx < 0 || secIdx >= sections.length) {
					continue;
				}
				LevelChunkSection section = sections[secIdx];
				if (section.hasOnlyAir()) {
					continue;
				}
				BlockState state = section.getBlockState(lx, y & 15, lz);
				boolean hadSnowCap = false;
				if (state.is(Blocks.SNOW)) {
					// Jeśli na lodzie leży warstwa śniegu, zejdź o 1 blok w dół, aby sprawdzić taflę pod spodem
					hadSnowCap = true;
					y--;
					if (y <= minY) {
						continue;
					}
					secIdx = (y >> 4) - minSectionY;
					if (secIdx < 0 || secIdx >= sections.length) {
						continue;
					}
					section = sections[secIdx];
					if (section.hasOnlyAir()) {
						continue;
					}
					state = section.getBlockState(lx, y & 15, lz);
				}
				if (!state.is(Blocks.ICE)) {
					continue;
				}

				// Sprawdź, co znajduje się bezpośrednio pod lodem: pomijamy ściany lodowców, spiętrzenia i odłamy (lity lód poniżej),
				// ale dopuszczamy płytki, jednoblokowy lód przybrzeżny nad dnem jeziora, aby uniknąć płaskiej fosy z lodu przy brzegu
				int belowY = y - 1;
				int belowSecIdx = (belowY >> 4) - minSectionY;
				if (belowSecIdx < 0 || belowSecIdx >= sections.length) {
					continue;
				}
				LevelChunkSection belowSection = sections[belowSecIdx];
				if (belowSection.hasOnlyAir()) {
					continue;
				}
				BlockState belowState = belowSection.getBlockState(lx, belowY & 15, lz);
				if (belowState.is(Blocks.ICE) || belowState.is(Blocks.PACKED_ICE) || belowState.is(Blocks.BLUE_ICE)) {
					continue;
				}
				boolean waterBelow = !belowState.getFluidState().isEmpty();

				int quartSlot = (bx << 2) | (lz >> 2);
				byte riverFlag = quartFrozenRiver[quartSlot];
				if (riverFlag == 0) {
					Holder<Biome> colBiome = chunk.getNoiseBiome(bx, y >> 2, lz >> 2);
					riverFlag = (byte) (colBiome.is(Biomes.FROZEN_RIVER) ? 2 : 1);
					quartFrozenRiver[quartSlot] = riverFlag;
				}
				boolean isFrozenRiver = riverFlag == 2;

				// Wyznaczenie parametrów wielokątnej płyty Woronoja dla bieżącej kolumny
				IceFloeVoronoiSampler.sampleFloePlate(wx, wz, seed, plate);

				// Obliczenie gęstości paku lodowego w ŚRODKU KOMÓRKI, aby każdy wielokąt w całości istniał albo w całości się roztopił
				double ccx = plate.cellCenterX;
				double ccz = plate.cellCenterZ;
				double packField = 0.50
						+ 0.32 * Math.sin(ccx * 0.013 + ccz * 0.009 + (seed & 255))
						+ 0.24 * Math.cos(ccx * 0.008 - ccz * 0.016 + ((seed >>> 8) & 255))
						+ 0.10 * Math.sin(ccx * 0.028 + ccz * 0.024);

				// Lokalna, organiczna zmienność szerokości szczelin (miejscami węższe, miejscami szersze odstępy między krami)
				double leadWave = 0.5
						+ 0.30 * Math.sin(wx * 0.036 - wz * 0.027 + ((seed >>> 12) & 255))
						+ 0.20 * Math.cos(wx * 0.062 + wz * 0.051);
				double cellRand = ((plate.cellHash >>> 32) & 0xFFFFL) / 65536.0;
				double cellGapJitter = ((((plate.cellHash >>> 16) & 255L) / 255.0) - 0.45) * 0.12;
				// Drobne odłamki w skupiskach mają ciaśniejsze szczeliny, dzięki czemu 5–8 małych kier przetrwa tuż obok wielkich płyt
				double sizeGapScale = plate.sizeClass == 0 ? 0.62 : (plate.sizeClass == 1 ? 0.88 : 1.10);

				boolean openWater;
				double gapThresh;
				if (packField < 0.24) {
					// Otwarta woda arktyczna z szeroko rozproszonymi krami i sporadycznymi luźnymi skupiskami drobnych płyt
					double keepProb = Math.max(0.20, 0.24 + packField * 2.2);
					gapThresh = Math.max(0.08, (0.22 + (0.24 - packField) * 0.42 + cellGapJitter) * sizeGapScale);
					openWater = cellRand > keepProb || plate.edgeDist < gapThresh;
				} else if (packField < 0.58) {
					// Strefa przejściowa: część kier dryfuje luźniej, a inne zbijają się bliżej siebie
					double t = (packField - 0.24) / 0.34;
					double baseGap = (0.22 - t * 0.14) + (leadWave - 0.5) * 0.11 + cellGapJitter;
					gapThresh = Math.max(0.045, baseGap * sizeGapScale);
					// Okazjonalne wytopienie pojedynczej komórki w średnim paku tworzy naturalne oczka otwartej wody
					boolean pocketDrop = leadWave > 0.78 && cellRand > 0.62;
					openWater = pocketDrop || plate.edgeDist < gapThresh;
				} else {
					// Gęsty, zwarty pak lodowy: wąskie pęknięcia w ciasnych miejscach i szersze kręte przejścia tam, gdzie rośnie leadWave
					double baseGap = 0.065 + Math.max(0.0, leadWave - 0.42) * 0.16 + Math.max(0.0, cellGapJitter * 0.6);
					gapThresh = Math.max(0.04, baseGap * sizeGapScale);
					openWater = plate.edgeDist < gapThresh;
				}

				// Na płynących zamarzniętych rzekach (FROZEN_RIVER) zachowujemy nieco szerszy nurt otwartej wody
				if (isFrozenRiver && waterBelow && !openWater && plate.edgeDist < gapThresh + 0.08) {
					openWater = true;
				}

				// Wstawienie otwartej wody, przejścia przybrzeżnego albo właściwej kry lodowej z czapą śnieżną
				if (openWater) {
					boolean nearLand = IceFloeBlockPlacer.isNearShoreInChunk(section, minX, minZ, wx, y, wz);
					if (waterBelow && !nearLand) {
						if (hadSnowCap) {
							pos.set(wx, y + 1, wz);
							chunk.setBlockState(pos, IceFloeBlockPlacer.AIR_STATE, 2);
						}
						pos.set(wx, y, wz);
						chunk.setBlockState(pos, IceFloeBlockPlacer.WATER_STATE, 2);
					} else if (!waterBelow) {
						// Płytki, jednoblokowy brzeg w szczelinie: łagodne przejście w zaśnieżony brzeg zamiast surowej fosy z lodu
						IceFloeBlockPlacer.placeShallowShoreBlend(chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, plate.cellHash, pos);
					} else {
						// Jednoblokowy pas przymarznięty do brzegu nad głębszą wodą: łagodne przejście z przyprószoną śniegiem krawędzią
						IceFloeBlockPlacer.placeShallowShoreBlend(chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, plate.cellHash, pos);
					}
				} else if (isFrozenRiver) {
					// Płaska, cienka kra rzeczna (bez blokowych czap SNOW_BLOCK i 6-blokowych kilów blokujących koryto rzeki)
					boolean isOuterRim = plate.edgeDist < gapThresh + 0.14;
					IceFloeBlockPlacer.placeRiverIcePan(chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, plate.cellHash, isOuterRim, pos);
				} else {
					boolean isOuterRim = plate.edgeDist < gapThresh + 0.095;
					IceFloeBlockPlacer.placeSnowCappedFloe(chunk, sections, minY, minSectionY, maxY, wx, lx, y, wz, lz, plate, gapThresh, isOuterRim, waterBelow, seed, pos);
				}
			}
		}
	}
}
