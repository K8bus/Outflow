package com.k8bus.outflow.worldgen.feature;

import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * System wielokątnych, płaskich od góry kier lodowych przykrytych śniegiem ({@code ref/img_12.png}).
 *
 * <p>Przekształca płaskie tafle zamarzniętej wody w wyraziste, trójwymiarowe pływające płyty lodowe:
 * <ul>
 *   <li>Każda komórka Woronoja tworzy czystą, płaską od góry białą płytę ({@code SNOW_BLOCK} lub równomierne,
 *       grube warstwy śniegu spoczywające na {@code PACKED_ICE}/{@code ICE} na linii wody).</li>
 *   <li>Niskoczęstotliwościowe pole gęstości paku lodowego płynnie przechodzi od ciasno zbitych wielokątnych płyt
 *       rozdzielonych szczelinami ciemnej wody o szerokości 1 bloku aż po rozległe, otwarte wody arktyczne
 *       usiane pojedynczymi dryfującymi krami z czapą śniegu.</li>
 *   <li>Udostępnia {@link #sampleFloePlate}, dzięki czemu {@code BasinGlacierSystem} może piętrzyć dokładnie te same
 *       wielokątne płyty coraz wyżej w stronę brzegów zimnych jezior bez żadnych przesunięć na szwach.</li>
 * </ul>
 */
public final class IceFloePhase {
	/** Rozmiar komórki makroskalowej siatki Woronoja (wielkie kry lodowe). */
	private static final double MACRO_CELL_SIZE = 16.5;
	/** Rozmiar komórki średniej skali siatki Woronoja (średnie płyty lodowe). */
	private static final double MEDIUM_CELL_SIZE = 9.0;
	/** Rozmiar komórki małej skali siatki Woronoja (drobne odłamki w skupiskach). */
	private static final double SMALL_CELL_SIZE = 5.4;
	/** Skala normalizująca odległość od szczeliny (w blokach) do współdzielonej metryki {@code edgeDist}. */
	private static final double EDGE_NORM_SCALE = 1.0 / 9.0;
	/** Promień (w blokach) sprawdzania sąsiedztwa lądu przy zakotwiczaniu lodu do brzegu. */
	private static final int SHORE_ANCHOR_RADIUS = 1;

	/** Domyślny stan bloku powietrza. */
	private static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	/** Domyślny stan bloku wody. */
	private static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	/** Domyślny stan bloku zwykłego lodu. */
	private static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	/** Domyślny stan bloku zbitego lodu. */
	private static final BlockState PACKED_ICE_STATE = Blocks.PACKED_ICE.defaultBlockState();
	/** Domyślny stan bloku niebieskiego lodu. */
	private static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();
	/** Domyślny stan pełnego bloku śniegu. */
	private static final BlockState SNOW_BLOCK_STATE = Blocks.SNOW_BLOCK.defaultBlockState();
	/** Stan warstwy śniegu o grubości 1. */
	private static final BlockState SNOW_LAYER_1 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 1);
	/** Stan warstwy śniegu o grubości 2. */
	private static final BlockState SNOW_LAYER_2 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2);
	/** Stan warstwy śniegu o grubości 3. */
	private static final BlockState SNOW_LAYER_3 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 3);
	/** Stan warstwy śniegu o grubości 4. */
	private static final BlockState SNOW_LAYER_4 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4);
	/** Stan warstwy śniegu o grubości 5. */
	private static final BlockState SNOW_LAYER_5 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 5);
	/** Predykat sprawdzający, czy dany stan bloku jest zwykłym lodem. */
	private static final Predicate<BlockState> IS_ICE = state -> state.is(Blocks.ICE);

	/**
	 * Prywatny konstruktor klasy narzędziowej uniemożliwiający tworzenie instancji.
	 */
	private IceFloePhase() {
	}

	/**
	 * Wielokrotnie używana struktura wynikowa dla {@link #sampleFloePlate}, eliminująca alokacje pamięci w pętli.
	 */
	public static final class FloePlateSample {
		/** Współrzędna {@code X} środka wyznaczonej komórki kry w przestrzeni świata. */
		public double cellCenterX;
		/** Współrzędna {@code Z} środka wyznaczonej komórki kry w przestrzeni świata. */
		public double cellCenterZ;
		/** Znormalizowana odległość do najbliższej granicy wielokąta ({@code 0} na szwie, {@code ~0.5+} w środku). */
		public double edgeDist;
		/** Deterministyczny skrót (hash) identyfikujący komórkę kry. */
		public long cellHash;
		/** Klasa rozmiaru kry: {@code 0} = drobny odłamek w skupisku, {@code 1} = średnia płyta, {@code 2} = wielka kra. */
		public int sizeClass;
		// Bufory robocze bez alokacji do obliczania zaokrąglonych symetralnych w sąsiedztwie 3x3 Woronoja
		/** Współrzędne {@code X} punktów generatorów 9 komórek sąsiedztwa 3x3. */
		final double[] pxScratch = new double[9];
		/** Współrzędne {@code Z} punktów generatorów 9 komórek sąsiedztwa 3x3. */
		final double[] pzScratch = new double[9];
		/** Kwadraty odległości od badanego punktu do każdego z 9 generatorów sąsiedztwa 3x3. */
		final double[] d2Scratch = new double[9];
	}

	/**
	 * Oblicza hierarchiczne, obrócone i organicznie zakrzywione wieloskalowe pole kier Woronoja w punkcie {@code (wx, wz)}.
	 * <ul>
	 *   <li>Obrócone siatki próbkowania ({@code 37°}, {@code 53°}, {@code 23°}), losowe rozrzucenie punktów
	 *       oraz płynne dwuoktawowe zakrzywienie domeny całkowicie eliminują wrażenie kwadratowej siatki i sztucznych trójkątów.</li>
	 *   <li>Każdy makroregion ({@code ~16.5} bloku) niezależnie pozostaje jedną wielką niepopękaną krą (~30%),
	 *       dzieli się na 2–4 średnie kry (~35%) albo rozpada na skupisko 5–9 drobnych kier (~35%),
	 *       czysto wpisanych w granicę makroregionu ({@code smin(macroEdge, subEdge)}).</li>
	 * </ul>
	 */
	public static void sampleFloePlate(int wx, int wz, long seed, FloePlateSample out) {
		// Płynne dwuoktawowe zakrzywienie organiczne rozbija proste osie siatki w naturalne kształty dryfujących kier
		double warpX = Math.sin(wx * 0.044 + wz * 0.029) * 2.4 + Math.cos(wz * 0.088 - wx * 0.039) * 0.9;
		double warpZ = Math.cos(wz * 0.042 - wx * 0.033) * 2.4 + Math.sin(wx * 0.084 + wz * 0.045) * 0.9;
		double wwx = wx + warpX;
		double wwz = wz + warpZ;

		// 1. Makroskalowy Woronoj obrócony o ~37° (cos=0.7986, sin=0.6018) — usuwa wyrównanie względem osi X/Z
		double rxM = wwx * 0.7986355 + wwz * 0.6018150;
		double rzM = -wwx * 0.6018150 + wwz * 0.7986355;
		evalOrganicVoronoi(rxM, rzM, MACRO_CELL_SIZE, MACRO_CELL_SIZE * 0.25, seed ^ 0x243F6A8885A308D3L, out);
		double macroCenterX = out.cellCenterX;
		double macroCenterZ = out.cellCenterZ;
		double macroEdgeBlocks = out.edgeDist;
		long macroHash = out.cellHash;
		// Odwrotny obrót środka komórki z powrotem do współrzędnych świata
		double macroWorldX = macroCenterX * 0.7986355 - macroCenterZ * 0.6018150;
		double macroWorldZ = macroCenterX * 0.6018150 + macroCenterZ * 0.7986355;

		// Regionalne odchylenie grupowania: jedne rejony sprzyjają wielkim niepopękanym krom, a inne gęstym skupiskom małych
		double clusterBias = 0.5
				+ 0.32 * Math.sin(macroWorldX * 0.022 + macroWorldZ * 0.017 + ((seed >>> 16) & 255))
				+ 0.24 * Math.cos(macroWorldX * 0.014 - macroWorldZ * 0.026 + ((seed >>> 24) & 255));
		double macroRoll = ((macroHash >>> 40) & 0xFFFFL) / 65536.0;
		double adjustedRoll = macroRoll * 0.72 + clusterBias * 0.28;

		if (adjustedRoll < 0.34) {
			// Pozostaw jako jedną wielką, niepopękaną krę o organicznym kształcie (~13–22 bloki szerokości)
			out.cellCenterX = macroWorldX;
			out.cellCenterZ = macroWorldZ;
			out.edgeDist = Math.max(0.0, macroEdgeBlocks) * EDGE_NORM_SCALE;
			out.cellHash = macroHash;
			out.sizeClass = 2;
			return;
		}

		if (adjustedRoll < 0.68) {
			// Podziel na 2–4 średnie kry (~7–11 bloków szerokości), obrócone o ~53° (cos=0.6018, sin=0.7986)
			double rx2 = wwx * 0.6018150 + wwz * 0.7986355;
			double rz2 = -wwx * 0.7986355 + wwz * 0.6018150;
			evalOrganicVoronoi(rx2, rz2, MEDIUM_CELL_SIZE, MEDIUM_CELL_SIZE * 0.26, seed ^ 0x6A09E667F3BCC909L, out);
			double medX = out.cellCenterX;
			double medZ = out.cellCenterZ;
			out.cellCenterX = medX * 0.6018150 - medZ * 0.7986355;
			out.cellCenterZ = medX * 0.7986355 + medZ * 0.6018150;
			// Gładkie minimum zaokrągla ostre kliny w miejscach styku podkomórek z granicą makroregionu
			out.edgeDist = Math.max(0.0, smin(macroEdgeBlocks, out.edgeDist, 2.5)) * EDGE_NORM_SCALE;
			out.cellHash ^= 0x9E3779B97F4A7C15L;
			out.sizeClass = 1;
			return;
		}

		// Rozbij na naturalne skupisko 5–9 małych kier (~3–6 bloków szerokości), obrócone o ~23° (cos=0.9205, sin=0.3907)
		double rx3 = wwx * 0.9205049 + wwz * 0.3907311;
		double rz3 = -wwx * 0.3907311 + wwz * 0.9205049;
		evalOrganicVoronoi(rx3, rz3, SMALL_CELL_SIZE, SMALL_CELL_SIZE * 0.22, seed ^ 0xBB67AE8584CAA73BL, out);
		double smallX = out.cellCenterX;
		double smallZ = out.cellCenterZ;
		out.cellCenterX = smallX * 0.9205049 - smallZ * 0.3907311;
		out.cellCenterZ = smallX * 0.3907311 + smallZ * 0.9205049;
		out.edgeDist = Math.max(0.0, smin(macroEdgeBlocks, out.edgeDist, 1.4)) * EDGE_NORM_SCALE;
		out.cellHash ^= 0xBF58476D1CE4E5B9L;
		out.sizeClass = 0;
	}

	/**
	 * Wyznacza najbliższą komórkę Woronoja w sąsiedztwie 3x3 oraz zaokrągloną odległość od jej krawędzi.
	 * Wynik zapisywany jest bezpośrednio do przekazanego obiektu {@code out}.
	 */
	private static void evalOrganicVoronoi(double x, double z, double cellSize, double cornerRadius, long seed, FloePlateSample out) {
		double inv = 1.0 / cellSize;
		double gx = x * inv;
		double gz = z * inv;
		int ix = (int) Math.floor(gx);
		int iz = (int) Math.floor(gz);

		double[] pxs = out.pxScratch;
		double[] pzs = out.pzScratch;
		double[] d2s = out.d2Scratch;

		double d1 = Double.MAX_VALUE;
		int bestIdx = 0;
		double bestPx = x;
		double bestPz = z;
		long bestHash = 0L;

		int idx = 0;
		for (int dx = -1; dx <= 1; dx++) {
			int cx = ix + dx;
			long hx = seed * 6364136223846793005L + cx * 1442695040888963407L;
			for (int dz = -1; dz <= 1; dz++) {
				int cz = iz + dz;
				long h = hx * 6364136223846793005L + cz * 1442695040888963407L;
				h ^= h >>> 33;
				h *= -49064778989728563L;
				h ^= h >>> 33;

				// Organiczny rozrzut [0.10..0.90] daje naturalne 5-, 6- i 7-kątne kształty z mniejszą liczbą bardzo wąskich odłamków
				double px = (cx + 0.10 + 0.80 * ((h & 65535L) / 65536.0)) * cellSize;
				double pz = (cz + 0.10 + 0.80 * (((h >>> 16) & 65535L) / 65536.0)) * cellSize;
				double vx = x - px;
				double vz = z - pz;
				double distSq = vx * vx + vz * vz;
				pxs[idx] = px;
				pzs[idx] = pz;
				d2s[idx] = distSq;
				if (distSq < d1) {
					d1 = distSq;
					bestIdx = idx;
					bestPx = px;
					bestPz = pz;
					bestHash = h;
				}
				idx++;
			}
		}

		// Gładkie minimum po wszystkich 8 sąsiednich symetralnych: zachowuje wyraźne krawędzie i łagodnie zaokrągla ostre narożniki
		double edgeBlocks = Double.MAX_VALUE;
		for (int i = 0; i < 9; i++) {
			if (i == bestIdx) continue;
			double sep = Math.hypot(pxs[i] - bestPx, pzs[i] - bestPz);
			if (sep > 1.0e-4) {
				double e = (d2s[i] - d1) / (2.0 * sep);
				edgeBlocks = smin(edgeBlocks, e, cornerRadius);
			}
		}
		out.cellCenterX = bestPx;
		out.cellCenterZ = bestPz;
		out.edgeDist = edgeBlocks == Double.MAX_VALUE ? 0.0 : edgeBlocks;
		out.cellHash = bestHash;
	}

	/**
	 * Wielomianowe gładkie minimum (smooth-min), płynnie zaokrąglające przejście między {@code a} i {@code b} w promieniu {@code k}.
	 */
	private static double smin(double a, double b, double k) {
		double h = Math.max(k - Math.abs(a - b), 0.0) / k;
		return Math.min(a, b) - h * h * k * 0.25;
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
				sampleFloePlate(wx, wz, seed, plate);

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
					boolean nearLand = isNearShoreInChunk(section, minX, minZ, wx, y, wz);
					if (waterBelow && !nearLand) {
						if (hadSnowCap) {
							pos.set(wx, y + 1, wz);
							chunk.setBlockState(pos, AIR_STATE, 2);
						}
						pos.set(wx, y, wz);
						chunk.setBlockState(pos, WATER_STATE, 2);
					} else if (!waterBelow) {
						// Płytki, jednoblokowy brzeg w szczelinie: łagodne przejście w zaśnieżony brzeg zamiast surowej fosy z lodu
						placeShallowShoreBlend(chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, plate.cellHash, pos);
					} else {
						// Jednoblokowy pas przymarznięty do brzegu nad głębszą wodą: łagodne przejście z przyprószoną śniegiem krawędzią
						placeShallowShoreBlend(chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, plate.cellHash, pos);
					}
				} else if (isFrozenRiver) {
					// Płaska, cienka kra rzeczna (bez blokowych czap SNOW_BLOCK i 6-blokowych kilów blokujących koryto rzeki)
					boolean isOuterRim = plate.edgeDist < gapThresh + 0.14;
					placeRiverIcePan(chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, plate.cellHash, isOuterRim, pos);
				} else {
					boolean isOuterRim = plate.edgeDist < gapThresh + 0.095;
					placeSnowCappedFloe(chunk, sections, minY, minSectionY, maxY, wx, lx, y, wz, lz, plate, gapThresh, isOuterRim, waterBelow, seed, pos);
				}
			}
		}
	}

	/**
	 * Łagodnie wtapia wąskie przybrzeżne szczeliny lodowe w zaśnieżoną linię brzegową,
	 * dzięki czemu płytkie jednoblokowe plaże nie wyglądają jak ostra, zapadnięta fosa z lodu ({@code ref/img_14.png}).
	 */
	private static void placeShallowShoreBlend(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int maxY,
			int wx,
			int lx,
			int y,
			int wz,
			int lz,
			long cellHash,
			BlockPos.MutableBlockPos pos
	) {
		int h = (int) (((wx * 31 + wz * 17) ^ (cellHash >>> 24)) & 7L);
		int capY = y + 1;
		if (capY >= maxY) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, h < 3 ? ICE_STATE : PACKED_ICE_STATE, 2);
			return;
		}
		int capSecIdx = (capY >> 4) - minSectionY;
		if (capSecIdx < 0 || capSecIdx >= sections.length) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, h < 3 ? ICE_STATE : PACKED_ICE_STATE, 2);
			return;
		}
		BlockState above = sections[capSecIdx].hasOnlyAir()
				? AIR_STATE
				: sections[capSecIdx].getBlockState(lx, capY & 15, lz);
		if (!above.isAir() && !above.is(Blocks.SNOW)) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, h < 3 ? ICE_STATE : PACKED_ICE_STATE, 2);
			return;
		}
		if (h >= 2) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
			pos.set(wx, capY, wz);
			chunk.setBlockState(pos, h >= 5 ? SNOW_LAYER_2 : SNOW_LAYER_1, 2);
		} else {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, ICE_STATE, 2);
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
		}
	}

	/**
	 * Umieszcza płaską, cienką krę rzeczną na {@code Biomes.FROZEN_RIVER}:
	 * naturalne gładkie płyty {@code ICE}/{@code PACKED_ICE} bez wystających bloków {@code SNOW_BLOCK}
	 * i bez głębokich kilów podwodnych, dzięki czemu nurt rzeki pozostaje czytelny i płynny.
	 */
	private static void placeRiverIcePan(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int maxY,
			int wx,
			int lx,
			int y,
			int wz,
			int lz,
			long cellHash,
			boolean isOuterRim,
			BlockPos.MutableBlockPos pos
	) {
		int style = (int) ((cellHash >>> 48) & 7L);
		BlockState baseIce = (isOuterRim || style < 4) ? ICE_STATE : PACKED_ICE_STATE;
		pos.set(wx, y, wz);
		chunk.setBlockState(pos, baseIce, 2);

		int capY = y + 1;
		if (capY >= maxY) {
			return;
		}
		int capSecIdx = (capY >> 4) - minSectionY;
		if (capSecIdx < 0 || capSecIdx >= sections.length) {
			return;
		}
		BlockState above = sections[capSecIdx].hasOnlyAir()
				? AIR_STATE
				: sections[capSecIdx].getBlockState(lx, capY & 15, lz);
		if (!above.isAir() && !above.is(Blocks.SNOW)) {
			return;
		}
		if (isOuterRim || style < 5) {
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
		} else {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
			pos.set(wx, capY, wz);
			chunk.setBlockState(pos, SNOW_LAYER_1, 2);
		}
	}

	/**
	 * Umieszcza wyrazisty, płaski od góry segment wielokątnej kry lodowej ({@code ref/img_12.png}) o wyważonej
	 * proporcji lodu do śniegu: odsłonięte lodowe obrzeża ({@code PACKED_ICE}/{@code ICE}), nagie wywiane przez wiatr
	 * płyty lodowe (~25%), nisko przyprószone płyty (~37.5%), grubsze czapy śnieżne (~37.5%)
	 * oraz zwężające się podwodne kile lodowe z poszarpanymi zwisającymi soplami pod spodem.
	 */
	private static void placeSnowCappedFloe(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			int maxY,
			int wx,
			int lx,
			int y,
			int wz,
			int lz,
			FloePlateSample plate,
			double gapThresh,
			boolean isOuterRim,
			boolean waterBelow,
			long seed,
			BlockPos.MutableBlockPos pos
	) {
		long cellHash = plate.cellHash;
		int style = (int) ((cellHash >>> 48) & 7L);
		// Odsłonięte lodowe obrzeże na linii wody wokół każdego wielokąta wyraźnie obramowuje śnieżne wnętrze płyty
		BlockState baseIce;
		if (isOuterRim) {
			baseIce = style < 3 ? ICE_STATE : PACKED_ICE_STATE;
		} else if (style == 0) {
			baseIce = ((wx * 13 + wz * 17) & 3) == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		} else {
			baseIce = PACKED_ICE_STATE;
		}
		pos.set(wx, y, wz);
		chunk.setBlockState(pos, baseIce, 2);

		// Rzeźbiony podwodny kil lodowy oraz poszarpane sople zwisające w głąb otwartej wody
		if (waterBelow) {
			placeUnderwaterKeelSpikes(chunk, sections, minY, minSectionY, wx, lx, y, wz, lz, plate.edgeDist, gapThresh, style, seed, pos);
		}

		int capY = y + 1;
		if (capY >= maxY) {
			return;
		}
		int capSecIdx = (capY >> 4) - minSectionY;
		if (capSecIdx < 0 || capSecIdx >= sections.length) {
			return;
		}
		BlockState above = sections[capSecIdx].hasOnlyAir()
				? AIR_STATE
				: sections[capSecIdx].getBlockState(lx, capY & 15, lz);
		if (!above.isAir() && !above.is(Blocks.SNOW)) {
			return;
		}

		// Zewnętrzna krawędź pozostaje nagim lodem (bez czapy śnieżnej), tworząc wyraźną lodową fazę wokół płyty.
		// Dodatkowo ~25% kier (style 0..1) stanowią całkowicie nagie, wywiane przez wiatr tafle lodu.
		if (isOuterRim || style <= 1) {
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
			return;
		}

		// Jednolita, płaska grubość śniegu na całej powierzchni pojedynczego wielokąta Woronoja:
		//   style 2..4 (~37.5%): niska warstwa śniegu (2–4 warstwy)
		//   style 5..7 (~37.5%): wyraźna, gruba czapa śnieżna (5 warstw lub pełny SNOW_BLOCK)
		BlockState capState;
		if (style == 2) {
			capState = SNOW_LAYER_2;
		} else if (style == 3) {
			capState = SNOW_LAYER_3;
		} else if (style == 4) {
			capState = SNOW_LAYER_4;
		} else if (style == 5) {
			capState = SNOW_LAYER_5;
		} else {
			capState = SNOW_BLOCK_STATE;
		}
		if (style >= 2 && style <= 5) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
		}
		pos.set(wx, capY, wz);
		chunk.setBlockState(pos, capState, 2);
	}

	/**
	 * Rzeźbi zwężający się podwodny kil lodowy wraz z poszarpanymi soplami zwisającymi pod każdą pływającą krą.
	 * Zastępuje wyłącznie bloki cieczy, dzięki czemu dno jeziora i podwodny teren pozostają nienaruszone.
	 */
	private static void placeUnderwaterKeelSpikes(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			int wx,
			int lx,
			int surfaceY,
			int wz,
			int lz,
			double edgeDist,
			double gapThresh,
			int style,
			long seed,
			BlockPos.MutableBlockPos pos
	) {
		double inset = Math.max(0.0, edgeDist - gapThresh);
		// Stożkowy kil głębszy pod środkiem wielokąta i spłycający się w stronę jego krawędzi
		double centerNorm = Math.min(1.0, inset / 0.32);
		double maxBaseKeel = style >= 5 ? 3.2 : (style >= 2 ? 2.4 : 1.8);
		double baseKeel = centerNorm * maxBaseKeel;

		// Poszarpane zwisające sople / podwodne stalaktyty lodowe
		long colHash = seed ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L);
		colHash ^= colHash >>> 30;
		colHash *= 0xBF58476D1CE4E5B9L;
		colHash ^= colHash >>> 27;
		double spikeRoll = (colHash & 0xFFFFL) / 65536.0;
		double ridgeWave = 0.5 + 0.5 * Math.sin(wx * 0.72 + wz * 0.51) * Math.cos(wx * 0.43 - wz * 0.67);

		int extraSpike = 0;
		if (inset > 0.04) {
			if (spikeRoll > 0.86) {
				// Długi, wyrazisty sopel lodowy (+2..3 bloki)
				extraSpike = ((colHash >>> 16) & 1L) != 0L ? 3 : 2;
			} else if (spikeRoll > 0.64 || ridgeWave > 0.82) {
				// Średni poszarpany sopel pod spodem (+1..2 bloki)
				extraSpike = ((colHash >>> 17) & 1L) == 0L ? 1 : 2;
			}
		} else if (spikeRoll > 0.80) {
			// Sporadyczny delikatny jednoblokowy ząb lodu w pobliżu krawędzi kry
			extraSpike = 1;
		}

		int keelDepth = Math.min(6, (int) Math.floor(baseKeel + 0.35 * ridgeWave) + extraSpike);
		if (keelDepth <= 0) {
			return;
		}

		// Budowanie kilu w dół wyłącznie w blokach zawierających płyn (wodę)
		for (int d = 1; d <= keelDepth; d++) {
			int wy = surfaceY - d;
			if (wy <= minY + 1) {
				break;
			}
			int secIdx = (wy >> 4) - minSectionY;
			if (secIdx < 0 || secIdx >= sections.length) {
				break;
			}
			LevelChunkSection sec = sections[secIdx];
			if (sec.hasOnlyAir()) {
				break;
			}
			BlockState existing = sec.getBlockState(lx, wy & 15, lz);
			// Rozwijaj sople wyłącznie w dół w wodzie (nigdy nie wcinaj się w dno ani lity teren)
			if (existing.getFluidState().isEmpty()) {
				break;
			}
			BlockState iceState;
			if (d == keelDepth && keelDepth >= 2) {
				// Krystaliczna końcówka sopla z półprzezroczystego lodu lub niebieskiego lodu
				iceState = ((colHash >>> 20) & 1L) == 0L ? ICE_STATE : BLUE_ICE_STATE;
			} else if (d >= 2) {
				iceState = BLUE_ICE_STATE;
			} else {
				iceState = ((colHash >>> 22) & 3L) == 0L ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			}
			pos.set(wx, wy, wz);
			chunk.setBlockState(pos, iceState, 2);
		}
	}

	/**
	 * Sprawdza, czy w kwadratowym sąsiedztwie o promieniu {@link #SHORE_ANCHOR_RADIUS} wewnątrz bieżącego chunku
	 * znajduje się stały ląd.
	 *
	 * <p>WAŻNE: Nie odczytujemy sąsiednich chunków, ponieważ podczas fazy {@code FEATURES} sąsiad mógł jeszcze nie
	 * wykonać {@code LOCAL_MODIFICATIONS} (wyrzeźbienia rzeki w litym terenie) — odczyt nie-wyrzeźbionego sąsiada
	 * widziałby tam lity grunt i tworzył siatkę 16×16 białych przegród lodowo-śnieżnych na granicach chunków!
	 */
	private static boolean isNearShoreInChunk(
			LevelChunkSection sameSection,
			int minX,
			int minZ,
			int x,
			int y,
			int z
	) {
		int localY = y & 15;
		int maxX = minX + 15;
		int maxZ = minZ + 15;
		for (int dx = -SHORE_ANCHOR_RADIUS; dx <= SHORE_ANCHOR_RADIUS; dx++) {
			int nx = x + dx;
			if (nx < minX || nx > maxX) continue;
			for (int dz = -SHORE_ANCHOR_RADIUS; dz <= SHORE_ANCHOR_RADIUS; dz++) {
				if (dx == 0 && dz == 0) continue;
				int nz = z + dz;
				if (nz < minZ || nz > maxZ) continue;
				BlockState state = sameSection.getBlockState(nx - minX, localY, nz - minZ);
				boolean isSolidLand = !state.isAir()
						&& !state.is(Blocks.ICE)
						&& !state.is(Blocks.PACKED_ICE)
						&& !state.is(Blocks.BLUE_ICE)
						&& state.getFluidState().isEmpty()
						&& state.isSolidRender();
				if (isSolidLand) {
					return true;
				}
			}
		}
		return false;
	}
}
