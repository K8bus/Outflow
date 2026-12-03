package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.feature.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.feature.IceFloePhase;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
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
 * Zgrubny solver 2D lodowców alpejskich w przybliżeniu płytkiego lodu (Shallow Ice Approximation — SIA)
 * obliczany dla każdego regionu {@link MacroRegion}.
 *
 * <p>Zastępuje jednowymiarowe splajny dolinne lepką dyfuzją górnej powierzchni lodu ({@code S = B + H})
 * na prymitywnych tablicach {@code float[]} w rozdzielczości 8-blokowych komórek (rdzeń {@code 64x64} + halo
 * w Vanilla, rdzeń {@code 128x128} + halo w Lithosphere):
 * <ol>
 *   <li><b>Bilans masy {@code M_i}</b>: wysokość linii równowagi ({@code Y_ELA}) modulowana szumem i temperaturą
 *       biomu (brak akumulacji na płaskich równinach), wklęsłość kotłów mierzona wskaźnikiem TPI
 *       ({@code TPI = B - mean(B)}) oraz wieloskalową wklęsłością przekrojową, zrzut lawinowy ze stromych ścian
 *       i wykładnicza ablacja w ciepłych biomach, dzięki czemu jęzory topnieją zanim dotrą do lasów dębowych.</li>
 *   <li><b>Izotropowa 8-sąsiedzka dyfuzja SIA</b>: zachowujący masę krok aktualizacji z lepkością inspirowaną
 *       prawem Glena {@code q = k * H^2 * max(0, S_i - S_j)} oraz ograniczeniem stabilności CFL. Naturalnie wypełnia
 *       niecki, spływa dolinami alpejskimi i rozlewa się w przedgórskie loby.</li>
 *   <li><b>Wykończenie powierzchni</b>: wygładzone czoło lądowe z podblokowym wygładzaniem warstwami śniegu (1/8 bloku),
 *       cielenie na jeziorach Priority-Flood zachowujące pionowe żłobione klify {@code BLUE_ICE} z podwodnym kilem
 *       oraz strefą proglacjalnych gór lodowych, odłamków i kry, a także płynne maskowanie wokół wiosek i struktur.</li>
 * </ol>
 */
public final class SiaGlacierField {
	/** Przesunięcie bitowe rozmiaru pojedynczej komórki siatki SIA ({@code 1 << 3 = 8x8} bloków). */
	public static final int CELL_SHIFT = 3;
	/** Długość boku jednej komórki siatki SIA w blokach (8 bloków). */
	public static final int CELL_SIZE = 1 << CELL_SHIFT;
	/** Maska bitowa do wyznaczania pozycji lokalnej (0..7) wewnątrz komórki SIA. */
	private static final int CELL_MASK = CELL_SIZE - 1;
	/** Odwrotność rozmiaru komórki SIA używana przy interpolacji dwuliniowej i obliczaniu nachyleń. */
	private static final float INV_CELL_SIZE = 1.0f / CELL_SIZE;

	/** Szerokość marginesu (halo) w komórkach dla Vanilla (224 bloki) zapewniająca bezszwowość między Macro. */
	private static final int VANILLA_HALO_CELLS = 28;
	/** Szerokość marginesu (halo) w komórkach dla Lithosphere (288 bloków) dla rozległych sieci dolinnych. */
	private static final int LITHOSPHERE_HALO_CELLS = 36;
	/** Liczba lat symulacji bilansu masy SIA dla profilu Vanilla. */
	private static final int VANILLA_YEARS = 28;
	/** Liczba lat symulacji bilansu masy SIA dla profilu Lithosphere. */
	private static final int LITHOSPHERE_YEARS = 38;
	/** Liczba podkroków lepkiego pełzania lodu przypadających na jeden rok bilansu masy. */
	private static final int SIA_SUBSTEPS = 2;
	/** Liczba przebiegów zasklepiania wąskich przerw na zbiegu łączących się dopływów dolinnych. */
	private static final int CONFLUENCE_BRIDGE_PASSES = 2;
	/** Liczba czystych przebiegów relaksacji lepkiej ({@code M_i = 0}) wygładzających górną powierzchnię lodu. */
	private static final int RELAXATION_ITERATIONS = 10;
	/** Liczba kroków adwekcji materiału skalnego w dół lodowca (tworzenie moren bocznych i środkowych). */
	private static final int DEBRIS_ADVECTION_STEPS = 18;
	/** Mały promień TPI (24 bloki) do wykrywania ciasnych kotłów lodowcowych i żlebów. */
	private static final int TPI_SMALL_RADIUS = 3;
	/** Średni promień przekrojowy (48 bloków) do wykrywania przełęczy i dolin bocznych. */
	private static final int TROUGH_MID_RADIUS = 6;
	/** Duży promień TPI dla Vanilla (56 bloków) do wykrywania szerokich niecek firnowych. */
	private static final int TPI_LARGE_RADIUS_VANILLA = 7;
	/** Duży promień TPI dla Lithosphere (80 bloków) do wykrywania rozległych pól firnowych. */
	private static final int TPI_LARGE_RADIUS_LITHO = 10;
	/** Szeroki promień przekrojowy dla Vanilla (72 bloki) wykrywający główne zbiegi dolin. */
	private static final int TROUGH_WIDE_VANILLA = 9;
	/** Szeroki promień przekrojowy dla Lithosphere (88 bloków) wykrywający główne zbiegi dolin. */
	private static final int TROUGH_WIDE_LITHO = 11;
	/** Promień rozmycia wpływu chłodnych szczytów dla Vanilla (56 bloków). */
	private static final int CLIMATE_BLUR_VANILLA = 7;
	/** Promień rozmycia wpływu chłodnych szczytów dla Lithosphere (72 bloki). */
	private static final int CLIMATE_BLUR_LITHO = 9;
	/** Współczynnik lepkości SIA regulujący płynność pełzania i łączenie się jęzorów w dolinach. */
	private static final float SIA_VISCOSITY_K = 0.0062f;
	/** Maksymalny ułamek grubości lodu mogący odpłynąć z komórki w jednym kroku (warunek stabilności CFL). */
	private static final float CFL_MAX_OUT_FRAC = 0.30f;
	/** Waga sąsiadów przekątnych w 9-punktowym izotropowym schemacie dyfuzji. */
	private static final float DIAG_WEIGHT = 0.5f;
	/** Minimalna grubość lodu w komórce (poniżej tej wartości śladowy lód jest zerowany po symulacji). */
	private static final float MIN_CELL_ICE = 0.85f;
	/** Minimalna liczba komórek spójnego lodowca w Vanilla, by nie został odrzucony jako łatka śniegu. */
	private static final int MIN_GLACIER_CELLS_VANILLA = 30;
	/** Minimalna liczba komórek spójnego lodowca w Lithosphere. */
	private static final int MIN_GLACIER_CELLS_LITHO = 46;
	/** Minimalna liczba komórek spójnego fragmentu lodu pozostawiana po odcięciu cienkich obrzeży na jeziorze. */
	private static final int POST_CALVING_MIN_CELLS = 10;
	/** Minimalna rozpiętość pozioma (w blokach) prawdziwego lodowca w Vanilla. */
	private static final float MIN_GLACIER_SPAN_VANILLA = 48.0f;
	/** Minimalna rozpiętość pozioma (w blokach) prawdziwego lodowca w Lithosphere. */
	private static final float MIN_GLACIER_SPAN_LITHO = 64.0f;
	/** Minimalna maksymalna miąższość lodu (w blokach) wymagana do zachowania lodowca w Vanilla. */
	private static final float MIN_GLACIER_PEAK_ICE_VANILLA = 5.5f;
	/** Minimalna maksymalna miąższość lodu (w blokach) wymagana do zachowania lodowca w Lithosphere. */
	private static final float MIN_GLACIER_PEAK_ICE_LITHO = 7.0f;
	/** Minimalna sumaryczna objętość komórek lodu w Vanilla. */
	private static final float MIN_GLACIER_VOLUME_VANILLA = 95.0f;
	/** Minimalna sumaryczna objętość komórek lodu w Lithosphere. */
	private static final float MIN_GLACIER_VOLUME_LITHO = 175.0f;
	/** Minimalna deniwelacja powierzchni lodowca względem najniższego podłoża w Vanilla. */
	private static final float MIN_GLACIER_RELIEF_VANILLA = 14.0f;
	/** Minimalna deniwelacja powierzchni lodowca względem najniższego podłoża w Lithosphere. */
	private static final float MIN_GLACIER_RELIEF_LITHO = 18.0f;
	/** Minimalny spadek wysokości podłoża wzdłuż lodowca w Vanilla. */
	private static final float MIN_GLACIER_BED_DROP_VANILLA = 8.0f;
	/** Minimalny spadek wysokości podłoża wzdłuż lodowca w Lithosphere. */
	private static final float MIN_GLACIER_BED_DROP_LITHO = 12.0f;
	/** Minimalna liczba wysoko położonych komórek zasilających powyżej ELA w Vanilla. */
	private static final int MIN_SOURCE_CELLS_VANILLA = 4;
	/** Minimalna liczba wysoko położonych komórek zasilających powyżej ELA w Lithosphere. */
	private static final int MIN_SOURCE_CELLS_LITHO = 6;
	/** Maksymalny zasięg strefy proglacjalnej w komórkach SIA (22 komórki = 176 bloków gór lodowych i kry). */
	private static final int PROGLACIAL_MAX_CELLS = 22;
	/** Maksymalny zasięg strefy proglacjalnej wyrażony w blokach (176 bloków). */
	private static final int PROGLACIAL_MAX_BLOCKS = PROGLACIAL_MAX_CELLS * CELL_SIZE;
	/** Margines siatki proglacjalnej w komórkach (24 bloki) do bezszwowego odczytu środków płyt Woronoja. */
	private static final int PROGLACIAL_PAD_CELLS = 3;
	/** Maksymalny margines wygaszania (w blokach) wokół struktur powierzchniowych (mieści się w sąsiedztwie 3x3 chunków). */
	public static final int STRUCTURE_MARGIN_BLOCKS = 16;
	/** Wartość wartownicza oznaczająca brak jeziora w danej komórce siatki. */
	private static final short UNSET_LAKE = Short.MIN_VALUE;
	/** Wartość wartownicza oznaczająca brak strefy proglacjalnej w danej komórce siatki. */
	private static final short UNSET_PROGLACIAL = 1000;
	/** Minimalna miąższość lodowca (w blokach), aby mógł działać jako szczelna zapora piętrząca wodę w niecce. */
	private static final float GLACIER_DAM_MIN_THICKNESS = 4.5f;
	/** Minimalny zapas wysokości (w blokach) krawędzi lodowca ponad spiętrzonym lustrem wody. */
	private static final float GLACIER_IMPOUND_EDGE_CLEARANCE = 3.0f;
	/** Maksymalne podniesienie poziomu wody przez zaporę lodowcową w profilu Vanilla. */
	private static final int MAX_GLACIAL_RAISE_VANILLA = 22;
	/** Maksymalne podniesienie poziomu wody przez zaporę lodowcową w profilu Lithosphere. */
	private static final int MAX_GLACIAL_RAISE_LITHO = 32;
	/** Minimalna liczba komórek SIA (8x8) dla nowo utworzonego jeziora zaporowego w dolinie przegrodzonej lodowcem. */
	private static final int MIN_NEW_IMPOUND_CELLS = 6;
	/** Czy generować pionowe klify nasunięcia na zderzeniach dwóch lodowców (wyłączone — gładkie łączenie jęzorów). */
	private static final boolean ENABLE_GLACIER_COLLISIONS = false;
	/** Minimalny współczynnik pokrywy śnieżnej, od którego nad rdzeniem lodowym budowana jest osobna warstwa śniegu. */
	private static final float SNOW_LAYER_MIN_COVER = 0.18f;
	/** Próg pełnej grubości czapy śnieżnej (2-3 bloki SNOW_BLOCK + pełne warstwy 1..7). */
	private static final float SNOW_LAYER_FULL_COVER = 0.45f;

	// Stałe stanów bloków wykorzystywane przy budowie lodowca, warstw śniegu, moren i wód proglacjalnych
	private static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	private static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	private static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	private static final BlockState PACKED_ICE_STATE = Blocks.PACKED_ICE.defaultBlockState();
	private static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();
	private static final BlockState SNOW_BLOCK_STATE = Blocks.SNOW_BLOCK.defaultBlockState();
	private static final BlockState POWDER_SNOW_STATE = Blocks.POWDER_SNOW.defaultBlockState();
	/** Tablica stanów cienkich warstw śniegu (0 = powietrze, 1..7 = warstwy do podblokowego wygładzania powierzchni). */
	private static final BlockState[] SNOW_LAYERS = {
			Blocks.AIR.defaultBlockState(),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 1),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 3),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 5),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 6),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 7)
	};
	private static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	private static final BlockState TUFF_STATE = Blocks.TUFF.defaultBlockState();
	private static final BlockState COBBLESTONE_STATE = Blocks.COBBLESTONE.defaultBlockState();
	private static final BlockState ANDESITE_STATE = Blocks.ANDESITE.defaultBlockState();
	private static final BlockState COARSE_DIRT_STATE = Blocks.COARSE_DIRT.defaultBlockState();
	private static final BlockState CLAY_STATE = Blocks.CLAY.defaultBlockState();
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	private static final Predicate<BlockState> IS_SNOW_OR_SNOW_BLOCK = state -> state.is(Blocks.SNOW)
			|| state.is(Blocks.SNOW_BLOCK)
			|| state.is(Blocks.POWDER_SNOW);
	private static final Predicate<BlockState> IS_LOG_OR_LEAVES = state -> state.is(BlockTags.LOGS)
			|| state.is(BlockTags.LEAVES);

	/** Przesunięcia X dla 4 sąsiadów kardynalnych (E, W, S, N). */
	private static final int[] DX4 = {1, -1, 0, 0};
	/** Przesunięcia Z dla 4 sąsiadów kardynalnych (E, W, S, N). */
	private static final int[] DZ4 = {0, 0, 1, -1};
	/** Przesunięcia X dla 8 sąsiadów (4 kardynalne + 4 przekątne). */
	private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	/** Przesunięcia Z dla 8 sąsiadów (4 kardynalne + 4 przekątne). */
	private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
	/** Odległości euklidesowe (w jednostkach komórek) do każdego z 8 sąsiadów. */
	private static final float[] DIST8 = {1.0f, 1.0f, 1.0f, 1.0f, 1.4142135f, 1.4142135f, 1.4142135f, 1.4142135f};

	/** Tablica LUT 4096 próbek z interpolacją liniową dla fastSin/fastCos (maks. błąd < 3e-7, 100% deterministyczna). */
	private static final int TRIG_LUT_BITS = 12;
	private static final int TRIG_LUT_SIZE = 1 << TRIG_LUT_BITS;
	private static final int TRIG_LUT_MASK = TRIG_LUT_SIZE - 1;
	private static final double INV_TWO_PI_LUT = TRIG_LUT_SIZE / (Math.PI * 2.0);
	private static final float[] SIN_LUT = new float[TRIG_LUT_SIZE + 1];
	static {
		for (int i = 0; i <= TRIG_LUT_SIZE; i++) {
			SIN_LUT[i] = (float) Math.sin(i * (Math.PI * 2.0 / TRIG_LUT_SIZE));
		}
	}

	/** Współdzielona pusta instancja zwracana dla regionów Macro bez alpejskich lodowców SIA. */
	public static final SiaGlacierField EMPTY = new SiaGlacierField();

	/** Pamięć podręczna rozwiązanych pól lodowcowych SIA indeksowana regionem Macro i mnożnikiem skali. */
	private static final Cache<SiaCacheKey, SiaGlacierField> CACHE = CacheBuilder.newBuilder()
			.maximumSize(512L)
			.concurrencyLevel(32)
			.build();
	/** Deduplikacja równoległych obliczeń tego samego regionu Macro pod C2ME (likwiduje efekt thundering herd). */
	private static final ConcurrentHashMap<SiaCacheKey, CompletableFuture<SiaGlacierField>> IN_FLIGHT = new ConcurrentHashMap<>();

	/** Klucz pamięci podręcznej pola SIA uwzględniający ziarno świata, współrzędne Macro, profil i skalę ścian. */
	private record SiaCacheKey(long seed, int macroX, int macroZ, RegionProfile profile, int scaleKey) {
	}

	/** Czy pole lodowcowe jest puste (brak aktywnych komórek lodu ani strefy proglacjalnej). */
	public final boolean empty;
	/** Współrzędna X regionu Macro. */
	public final int macroX;
	/** Współrzędna Z regionu Macro. */
	public final int macroZ;
	/** Profil skali regionów użyty do obliczeń. */
	public final RegionProfile profile;
	/** Ziarno świata używane do deterministycznych szumów detali powierzchni i gór lodowych. */
	public final long worldSeed;
	/** Prekomputowana składowa X jednostkowego wektora wiatru (zaspy śnieżne i sastrugi). */
	private final double windX;
	/** Prekomputowana składowa Z jednostkowego wektora wiatru (zaspy śnieżne i sastrugi). */
	private final double windZ;
	/** Minimalna współrzędna X bloku świata należąca do rdzenia tego Macro. */
	public final int minBlockX;
	/** Minimalna współrzędna Z bloku świata należąca do rdzenia tego Macro. */
	public final int minBlockZ;
	/** Maksymalna współrzędna X bloku świata należąca do rdzenia tego Macro (włącznie). */
	public final int maxBlockX;
	/** Maksymalna współrzędna Z bloku świata należąca do rdzenia tego Macro (włącznie). */
	public final int maxBlockZ;
	/** Liczba komórek SIA wzdłuż boku rdzenia Macro (64 w Vanilla, 128 w Lithosphere). */
	public final int coreCells;
	/** Liczba wierzchołków wzdłuż boku przechowywanej siatki ({@code coreCells + 1}) dla dokładnej interpolacji na krawędziach. */
	public final int storeSide;

	// Kompaktowe tablice wierzchołkowe rdzeń+1 (długość = storeSide * storeSide)
	/** Wysokość podłoża skalnego B w wierzchołkach siatki. */
	private final float[] bed;
	/** Rozwiązana miąższość lodu H w wierzchołkach siatki. */
	private final float[] iceH;
	/** Długość boku poszerzonej o 1 komórkę siatki powierzchni ({@code storeSide + 2}) dla bezszwowego Catmull-Rom. */
	private final int surfPadSide;
	/** Poszerzona o 1 pierścień halo powierzchnia {@code hydBed + iceH} do dwusześciennego wygładzania C1. */
	private final float[] smoothSurfPad;
	/** Poziom lustra wody nakładającego się jeziora ({@link #UNSET_LAKE}, gdy brak jeziora). */
	private final short[] lakeWaterY;
	/** Podniesiony lub spiętrzony przez zaporę lodowcową poziom lustra wody ({@link #UNSET_LAKE}, gdy brak spiętrzenia). */
	private final short[] impoundedWaterY;
	/** Współczynnik bliskości strefy cielenia (0..100: 100 = krawędź klifu, 75/40 = zaplecze za klifem). */
	private final byte[] calvingFactor;
	/** Odległość w głąb lodowca od otwartej wody jeziora (0..127 bloków) sterująca profilem podwodnego kila. */
	private final byte[] cliffBackDist;
	/** Odległość po otwartej wodzie jeziora od klifu cielenia (0..176 bloków; {@link #UNSET_PROGLACIAL} = brak). */
	private final short[] proglacialDist;
	/** Długość boku poszerzonej siatki proglacjalnej ({@code storeSide + 2 * PROGLACIAL_PAD_CELLS}). */
	private final int proglacialPadSide;
	/** Poszerzona mapa odległości proglacjalnych do bezszwowego odpytywania środków płyt kry lodowej. */
	private final short[] proglacialPad;
	/** Odległość w blokach (0..127) od bocznej ściany skalnej doliny. */
	private final byte[] rockDist;
	/** Zakodowana składowa X kierunku spływu powierzchni lodu (-127..127). */
	private final byte[] flowDirX;
	/** Zakodowana składowa Z kierunku spływu powierzchni lodu (-127..127). */
	private final byte[] flowDirZ;
	/** Wskaźnik strefy glacjalnej: -100 (nagi jęzor ablacyjny) .. 0 (linia firnu) .. +100 (pole firnowe). */
	private final byte[] zoneIndex;
	/** Wskaźnik naprężeń rozciągających / intensywności lodospadu (0..100). */
	private final byte[] strainIndex;
	/** Natężenie materiału moreny bocznej i środkowej przemieszczanego w dół lodowca (0..100). */
	private final byte[] moraineLoad;
	/** Natężenie lądowej moreny czołowej / sandru przed czołem lodowca (0..100). */
	private final byte[] snoutMoraine;
	/** Natężenie strefy kolizji i spiętrzenia dwóch zderzających się lodowców (0..100). */
	private final byte[] collisionIntensity;
	/** Podpisana strona kolizji lodowców (-100 = lodowiec podsuwany, 0 = szew klifu, +100 = lodowiec nasuwający się). */
	private final byte[] collisionSide;
	/** Maska aktywności kafelków Nano w obrębie Macro (długość = {@code nanosPerMacroCount}). */
	private final boolean[] activeNanos;
	/** Rozwiązany trójwymiarowy system hydrologii glacjalnej (supraglacjalnej, englacjalnej, podglacjalnej i proglacjalnej). */
	public final GlacialHydrologySystem.GlacialHydrologyData hydrology;

	// Statystyki diagnostyczne wypisywane przez komendę /outflow glacier
	/** Liczba rdzeniowych komórek SIA pokrytych lodem. */
	public final int glacierCellCount;
	/** Liczba komórek zaklasyfikowanych jako strefa akumulacji (pole firnowe). */
	public final int firnCellCount;
	/** Liczba komórek zaklasyfikowanych jako jęzor ablacyjny. */
	public final int tongueCellCount;
	/** Liczba komórek stanowiących aktywną krawędź klifu cielenia. */
	public final int calvingCellCount;
	/** Liczba komórek ze znacznym ładunkiem morenowym. */
	public final int moraineCellCount;
	/** Liczba rdzeniowych komórek SIA z wodą spiętrzoną / podniesioną przez zaporę lodowcową. */
	public final int impoundedCellCount;
	/** Liczba rdzeniowych komórek SIA w strefie kolizji / klifu nasunięcia dwóch lodowców. */
	public final int collisionCellCount;
	/** Maksymalna miąższość lodu (w blokach) w rdzeniu Macro. */
	public final float maxThickness;
	/** Najwyższa osiągnięta wysokość Y górnej powierzchni lodu w rdzeniu Macro. */
	public final int maxTopY;
	/** Współrzędna X punktu o największej miąższości lodu (do diagnostyki). */
	public final int samplePeakX;
	/** Współrzędna Y punktu o największej miąższości lodu (do diagnostyki). */
	public final int samplePeakY;
	/** Współrzędna Z punktu o największej miąższości lodu (do diagnostyki). */
	public final int samplePeakZ;
	/** Współrzędna X najwyższego wykrytego klifu cielenia (do diagnostyki). */
	public final int sampleCliffX;
	/** Współrzędna Y najwyższego wykrytego klifu cielenia (do diagnostyki). */
	public final int sampleCliffY;
	/** Współrzędna Z najwyższego wykrytego klifu cielenia (do diagnostyki). */
	public final int sampleCliffZ;
	/** Przykładowa współrzędna X jeziora spiętrzonego przez lodowiec (do diagnostyki). */
	public final int sampleImpoundX;
	/** Przykładowa wysokość Y lustra wody jeziora spiętrzonego przez lodowiec (do diagnostyki). */
	public final int sampleImpoundY;
	/** Przykładowa współrzędna Z jeziora spiętrzonego przez lodowiec (do diagnostyki). */
	public final int sampleImpoundZ;
	/** Przykładowa współrzędna X najsilniejszego klifu kolizji dwóch lodowców (do diagnostyki). */
	public final int sampleCollisionX;
	/** Przykładowa współrzędna Y najsilniejszego klifu kolizji dwóch lodowców (do diagnostyki). */
	public final int sampleCollisionY;
	/** Przykładowa współrzędna Z najsilniejszego klifu kolizji dwóch lodowców (do diagnostyki). */
	public final int sampleCollisionZ;
	/** Czas obliczenia pola SIA w nanosekundach. */
	public final long computeNanos;
	/** Czas pobierania/próbkowania kafelków terenu i biomów w nanosekundach. */
	public final long sampleNanos;
	/** Czas przygotowania TPI, wklęsłości przekrojowej i bilansu masy (lawiny MFD) w nanosekundach. */
	public final long setupNanos;
	/** Czas samej pętli lepkiej dyfuzji SIA w nanosekundach. */
	public final long siaLoopNanos;
	/** Czas rozwiązywania jezior zaporowych (Priority-Flood) w nanosekundach. */
	public final long impoundNanos;
	/** Czas etapów końcowych (cielenie, wygładzanie, kolizje, pakowanie) w nanosekundach. */
	public final long postNanos;

	/** Konstruktor tworzący współdzieloną pustą instancję {@link #EMPTY}. */
	private SiaGlacierField() {
		this.empty = true;
		this.macroX = 0;
		this.macroZ = 0;
		this.profile = RegionProfile.VANILLA;
		this.worldSeed = 0L;
		this.windX = 1.0;
		this.windZ = 0.0;
		this.minBlockX = 0;
		this.minBlockZ = 0;
		this.maxBlockX = -1;
		this.maxBlockZ = -1;
		this.coreCells = 0;
		this.storeSide = 0;
		this.bed = null;
		this.iceH = null;
		this.surfPadSide = 0;
		this.smoothSurfPad = null;
		this.lakeWaterY = null;
		this.impoundedWaterY = null;
		this.calvingFactor = null;
		this.cliffBackDist = null;
		this.proglacialDist = null;
		this.proglacialPadSide = 0;
		this.proglacialPad = null;
		this.rockDist = null;
		this.flowDirX = null;
		this.flowDirZ = null;
		this.zoneIndex = null;
		this.strainIndex = null;
		this.moraineLoad = null;
		this.snoutMoraine = null;
		this.collisionIntensity = null;
		this.collisionSide = null;
		this.activeNanos = null;
		this.hydrology = GlacialHydrologySystem.GlacialHydrologyData.EMPTY;
		this.glacierCellCount = 0;
		this.firnCellCount = 0;
		this.tongueCellCount = 0;
		this.calvingCellCount = 0;
		this.moraineCellCount = 0;
		this.impoundedCellCount = 0;
		this.collisionCellCount = 0;
		this.maxThickness = 0.0f;
		this.maxTopY = 0;
		this.samplePeakX = 0;
		this.samplePeakY = 0;
		this.samplePeakZ = 0;
		this.sampleCliffX = 0;
		this.sampleCliffY = 0;
		this.sampleCliffZ = 0;
		this.sampleImpoundX = 0;
		this.sampleImpoundY = 0;
		this.sampleImpoundZ = 0;
		this.sampleCollisionX = 0;
		this.sampleCollisionY = 0;
		this.sampleCollisionZ = 0;
		this.computeNanos = 0L;
		this.sampleNanos = 0L;
		this.setupNanos = 0L;
		this.siaLoopNanos = 0L;
		this.impoundNanos = 0L;
		this.postNanos = 0L;
	}

	/** Konstruktor inicjalizujący gotowe, niemutowalne pole lodowcowe SIA. */
	private SiaGlacierField(
			int macroX,
			int macroZ,
			RegionProfile profile,
			long worldSeed,
			int coreCells,
			int storeSide,
			float[] bed,
			float[] iceH,
			int surfPadSide,
			float[] smoothSurfPad,
			short[] lakeWaterY,
			short[] impoundedWaterY,
			byte[] calvingFactor,
			byte[] cliffBackDist,
			short[] proglacialDist,
			int proglacialPadSide,
			short[] proglacialPad,
			byte[] rockDist,
			byte[] flowDirX,
			byte[] flowDirZ,
			byte[] zoneIndex,
			byte[] strainIndex,
			byte[] moraineLoad,
			byte[] snoutMoraine,
			byte[] collisionIntensity,
			byte[] collisionSide,
			boolean[] activeNanos,
			GlacialHydrologySystem.GlacialHydrologyData hydrology,
			int glacierCellCount,
			int firnCellCount,
			int tongueCellCount,
			int calvingCellCount,
			int moraineCellCount,
			int impoundedCellCount,
			int collisionCellCount,
			float maxThickness,
			int maxTopY,
			int samplePeakX,
			int samplePeakY,
			int samplePeakZ,
			int sampleCliffX,
			int sampleCliffY,
			int sampleCliffZ,
			int sampleImpoundX,
			int sampleImpoundY,
			int sampleImpoundZ,
			int sampleCollisionX,
			int sampleCollisionY,
			int sampleCollisionZ,
			long computeNanos,
			long sampleNanos,
			long setupNanos,
			long siaLoopNanos,
			long impoundNanos,
			long postNanos
	) {
		this.empty = false;
		this.macroX = macroX;
		this.macroZ = macroZ;
		this.profile = profile;
		this.worldSeed = worldSeed;
		double windAngle = ((worldSeed >>> 16) & 0xFFFFL) * (Math.PI * 2.0 / 65536.0);
		this.windX = Math.cos(windAngle);
		this.windZ = Math.sin(windAngle);
		this.minBlockX = profile.macroMinBlock(macroX);
		this.minBlockZ = profile.macroMinBlock(macroZ);
		this.maxBlockX = this.minBlockX + profile.macroSize - 1;
		this.maxBlockZ = this.minBlockZ + profile.macroSize - 1;
		this.coreCells = coreCells;
		this.storeSide = storeSide;
		this.bed = bed;
		this.iceH = iceH;
		this.surfPadSide = surfPadSide;
		this.smoothSurfPad = smoothSurfPad;
		this.lakeWaterY = lakeWaterY;
		this.impoundedWaterY = impoundedWaterY;
		this.calvingFactor = calvingFactor;
		this.cliffBackDist = cliffBackDist;
		this.proglacialDist = proglacialDist;
		this.proglacialPadSide = proglacialPadSide;
		this.proglacialPad = proglacialPad;
		this.rockDist = rockDist;
		this.flowDirX = flowDirX;
		this.flowDirZ = flowDirZ;
		this.zoneIndex = zoneIndex;
		this.strainIndex = strainIndex;
		this.moraineLoad = moraineLoad;
		this.snoutMoraine = snoutMoraine;
		this.collisionIntensity = collisionIntensity;
		this.collisionSide = collisionSide;
		this.activeNanos = activeNanos;
		this.hydrology = hydrology != null ? hydrology : GlacialHydrologySystem.GlacialHydrologyData.EMPTY;
		this.glacierCellCount = glacierCellCount;
		this.firnCellCount = firnCellCount;
		this.tongueCellCount = tongueCellCount;
		this.calvingCellCount = calvingCellCount;
		this.moraineCellCount = moraineCellCount;
		this.impoundedCellCount = impoundedCellCount;
		this.collisionCellCount = collisionCellCount;
		this.maxThickness = maxThickness;
		this.maxTopY = maxTopY;
		this.samplePeakX = samplePeakX;
		this.samplePeakY = samplePeakY;
		this.samplePeakZ = samplePeakZ;
		this.sampleCliffX = sampleCliffX;
		this.sampleCliffY = sampleCliffY;
		this.sampleCliffZ = sampleCliffZ;
		this.sampleImpoundX = sampleImpoundX;
		this.sampleImpoundY = sampleImpoundY;
		this.sampleImpoundZ = sampleImpoundZ;
		this.sampleCollisionX = sampleCollisionX;
		this.sampleCollisionY = sampleCollisionY;
		this.sampleCollisionZ = sampleCollisionZ;
		this.computeNanos = computeNanos;
		this.sampleNanos = sampleNanos;
		this.setupNanos = setupNanos;
		this.siaLoopNanos = siaLoopNanos;
		this.impoundNanos = impoundNanos;
		this.postNanos = postNanos;
	}

	/** Czyści pamięć podręczną wszystkich pól lodowcowych SIA. */
	public static void clearCache() {
		CACHE.invalidateAll();
		IN_FLIGHT.clear();
		SiaTerrainTileCache.clearCache();
	}

	/** Zwraca {@code true}, jeśli w tym regionie Macro nie występują żadne lodowce SIA. */
	public boolean isEmpty() {
		return empty;
	}

	/** Zwraca {@code true}, jeśli wskazany lokalny kafelek Nano zawiera lód SIA lub wodę proglacjalną. */
	public boolean isNanoActive(int localNanoIdx) {
		return !empty && localNanoIdx >= 0 && localNanoIdx < activeNanos.length && activeNanos[localNanoIdx];
	}

	/** Zwraca {@code true}, jeśli pole zawiera przynajmniej jedną komórkę aktywnego klifu cielenia. */
	public boolean hasCalvingCliff() {
		return calvingCellCount > 0;
	}

	/** Zwraca {@code true}, jeśli w polu występują niecki z wodą podniesioną lub spiętrzoną przez lodowiec. */
	public boolean hasImpoundedLakes() {
		return impoundedCellCount > 0;
	}

	/** Zwraca {@code true}, jeśli w polu wykryto strefę kolizji / nasunięcia dwóch lodowców. */
	public boolean hasCollisionThrust() {
		return collisionCellCount > 0;
	}

	/**
	 * Sprawdza, czy w prostokącie {@code [x0..x1] x [z0..z1]} występuje woda jeziora spiętrzonego przez lodowiec
	 * przecinająca się z zakresem wysokości {@code [minY..maxY]} (używane przez {@code LakeStructureGuard}).
	 */
	public boolean hasImpoundedWaterInBox(
			int x0,
			int x1,
			int z0,
			int z1,
			int minY,
			int maxY,
			boolean ignoreVertical
	) {
		if (empty || impoundedCellCount == 0 || impoundedWaterY == null) {
			return false;
		}
		int bx0 = Math.max(x0, minBlockX);
		int bx1 = Math.min(x1, maxBlockX);
		int bz0 = Math.max(z0, minBlockZ);
		int bz1 = Math.min(z1, maxBlockZ);
		if (bx0 > bx1 || bz0 > bz1) {
			return false;
		}
		int gx0 = Math.max(0, (bx0 - minBlockX) >> CELL_SHIFT);
		int gx1 = Math.min(storeSide - 1, ((bx1 - minBlockX) >> CELL_SHIFT) + 1);
		int gz0 = Math.max(0, (bz0 - minBlockZ) >> CELL_SHIFT);
		int gz1 = Math.min(storeSide - 1, ((bz1 - minBlockZ) >> CELL_SHIFT) + 1);
		for (int sz = gz0; sz <= gz1; sz++) {
			int row = sz * storeSide;
			for (int sx = gx0; sx <= gx1; sx++) {
				int idx = row + sx;
				short iw = impoundedWaterY[idx];
				if (iw != UNSET_LAKE && bed[idx] < iw) {
					if (ignoreVertical || (maxY >= Math.floor(bed[idx]) - 2 && minY <= iw + 4)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/**
	 * Szybki, bezalokacyjny odczyt zinterpolowanej dwuliniowo miąższości lodu SIA (w blokach)
	 * w kolumnie {@code (wx, wz)}. Zwraca {@code 0.0f}, gdy pole jest puste lub poza rdzeniem Macro.
	 */
	public float sampleIceThicknessAt(int wx, int wz) {
		if (empty || wx < minBlockX || wx > maxBlockX || wz < minBlockZ || wz > maxBlockZ) {
			return 0.0f;
		}
		int relX = wx - minBlockX;
		int relZ = wz - minBlockZ;
		int gx = relX >> CELL_SHIFT;
		int gz = relZ >> CELL_SHIFT;
		if (gx < 0 || gx >= coreCells || gz < 0 || gz >= coreCells) {
			return 0.0f;
		}
		int idx00 = gz * storeSide + gx;
		float h00 = iceH[idx00];
		float h10 = iceH[idx00 + 1];
		float h01 = iceH[idx00 + storeSide];
		float h11 = iceH[idx00 + storeSide + 1];
		if (h00 <= 0.0f && h10 <= 0.0f && h01 <= 0.0f && h11 <= 0.0f) {
			return 0.0f;
		}
		float fx = (relX & CELL_MASK) * INV_CELL_SIZE;
		float fz = (relZ & CELL_MASK) * INV_CELL_SIZE;
		float w00 = (1.0f - fx) * (1.0f - fz);
		float w10 = fx * (1.0f - fz);
		float w01 = (1.0f - fx) * fz;
		float w11 = fx * fz;
		return h00 * w00 + h10 * w10 + h01 * w01 + h11 * w11;
	}

	/**
	 * Sprawdza, czy w prostokącie {@code [x0..x1] x [z0..z1]} występuje lód lodowca SIA o miąższości
	 * co najmniej {@code minThickness} bloków i przecinający się pionowo z zakresem {@code [minY..maxY]}.
	 * Wykorzystywane przez {@code LakeStructureGuard} na etapie {@code STRUCTURE_STARTS} i {@code /locate}.
	 */
	public boolean hasGlacierIceInBox(
			int x0,
			int x1,
			int z0,
			int z1,
			int minY,
			int maxY,
			float minThickness,
			boolean ignoreVertical
	) {
		if (empty) {
			return false;
		}
		int bx0 = Math.max(x0, minBlockX);
		int bx1 = Math.min(x1, maxBlockX);
		int bz0 = Math.max(z0, minBlockZ);
		int bz1 = Math.min(z1, maxBlockZ);
		if (bx0 > bx1 || bz0 > bz1) {
			return false;
		}

		// Szybkie wstępne odrzucenie po wierzchołkach siatki SIA pokrywających badany prostokąt
		int gx0 = Math.max(0, (bx0 - minBlockX) >> CELL_SHIFT);
		int gx1 = Math.min(storeSide - 1, ((bx1 - minBlockX) >> CELL_SHIFT) + 1);
		int gz0 = Math.max(0, (bz0 - minBlockZ) >> CELL_SHIFT);
		int gz1 = Math.min(storeSide - 1, ((bz1 - minBlockZ) >> CELL_SHIFT) + 1);
		boolean anyVertexIce = false;
		float minBed = Float.POSITIVE_INFINITY;
		for (int sz = gz0; sz <= gz1; sz++) {
			int row = sz * storeSide;
			for (int sx = gx0; sx <= gx1; sx++) {
				int idx = row + sx;
				if (iceH[idx] > 0.25f) {
					anyVertexIce = true;
					float b = bed[idx];
					if (b < minBed) {
						minBed = b;
					}
				}
			}
		}
		if (!anyVertexIce) {
			return false;
		}
		// Głęboko podziemne elementy (poniżej podłoża skalnego pod lodowcem) nie kolidują z lodem powierzchniowym
		if (!ignoreVertical && maxY < minBed - 14.0f) {
			return false;
		}

		for (int wx = bx0; ; wx += 4) {
			if (wx > bx1) wx = bx1;
			for (int wz = bz0; ; wz += 4) {
				if (wz > bz1) wz = bz1;
				if (sampleIceThicknessAt(wx, wz) >= minThickness) {
					return true;
				}
				if (wz == bz1) break;
			}
			if (wx == bx1) break;
		}
		return false;
	}

	/**
	 * Wielokrotnego użytku struktura wynikowa ewaluacji pojedynczej kolumny bloku {@code (wx, wz)}
	 * bez dodatkowych alokacji na stercie.
	 */
	public static final class ColumnSample {
		/** Czy w kolumnie występuje lód (lodowiec, klif, góra lodowa lub odłamek). */
		public boolean hasIce;
		/** Czy kolumna należy do pionowej ściany czołowej klifu cielenia. */
		public boolean isSheerCliff;
		/** Czy kolumna należy do klifu nasunięcia z białego lodu na kolizji dwóch lodowców. */
		public boolean isThrustCliff;
		/** Czy kolumna leży w żłobionej wnęce klifu cielenia (podcinanej przy linii wody). */
		public boolean isFluteRecess;
		/** Czy w kolumnie wycięto poprzeczną szczelinę lodowcową (crevasse). */
		public boolean isCrevasse;
		/** Czy kolumna oznacza szczelinę brzeżną (bergschrund). */
		public boolean isBergschrund;
		/** Czy kolumna należy do stromego lodospadu (icefall). */
		public boolean isIcefall;
		/** Czy kolumna oznacza powierzchniowy kanał wód roztopowych. */
		public boolean isMeltChannel;
		/** Czy w kolumnie przebiega smuga moreny bocznej lub środkowej. */
		public boolean isMoraineStreak;
		/** Czy kolumna leży w górnej strefie akumulacji (polu firnowym). */
		public boolean isFirnField;
		/** Czy wierzch lodowca w tej kolumnie powinien być przykryty blokami i warstwami śniegu. */
		public boolean hasSnowSurface;
		/** Czy nad rdzeniem lodowym tej kolumny leży osobna warstwa pokrywy śnieżnej (SNOW_BLOCK + warstwy 1..7). */
		public boolean hasSnowLayer;
		/** Czy kolumna leży na cienkim, wygaszającym się brzegu lądowego czoła lodowca. */
		public boolean isSnoutEdge;
		/** Czy w kolumnie należy postawić wał lądowej moreny czołowej. */
		public boolean isTerminalMoraine;
		/** Czy na powierzchni kolumny należy umieścić osad żwirowo-piaszczysty (sandr). */
		public boolean isOutwashGravel;
		/** Czy kolumna leży nad obszarem jeziora Priority-Flood. */
		public boolean isOverLake;
		/** Czy w kolumnie występuje woda podniesiona lub spiętrzona przez zaporę lodowcową. */
		public boolean isImpoundedLake;
		/** Czy kolumna leży w strefie proglacjalnej przed klifem cielenia. */
		public boolean isProglacialZone;
		/** Czy na lustrze wody bezpośrednio pod klifem występuje kasza lodowa (brash ice). */
		public boolean isBrashApron;
		/** Czy w kolumnie znajduje się wyrzeźbiona dryfująca góra lodowa. */
		public boolean isIceberg;
		/** Czy w kolumnie znajduje się mniejszy świeżo odłamany kawał lodu (growler). */
		public boolean isGrowler;
		/** Czy góra lodowa ma domieszkę osadów morenowych. */
		public boolean isDirtyIceberg;
		/** Czy kolumna stanowi zanurzoną półkę lodową pod powierzchnią wody. */
		public boolean isSubmergedShelf;
		/** Czy na powierzchni wody należy zasiać lód dla fazy {@link IceFloePhase} (wielokątne kry). */
		public boolean seedFloeIce;
		/** Surowa, zinterpolowana dwuliniowo miąższość lodu przed wygaszaniem krawędzi. */
		public float rawThickness;
		/** Efektywna miąższość lodu używana przy umieszczaniu bloków. */
		public float renderThickness;
		/** Zinterpolowana dwuliniowo wysokość podłoża skalnego B. */
		public float bedInterp;
		/** Zinterpolowany wskaźnik strefy (-1 = ablacja, +1 = pole firnowe). */
		public float zoneValue;
		/** Zinterpolowany wskaźnik naprężeń rozciągających (0..1). */
		public float strainValue;
		/** Zinterpolowany ładunek morenowy (0..1). */
		public float moraineValue;
		/** Wartość fali ogiwów (łukowatych pasm przepływu lodu) z zakresu -1..1. */
		public float ogiveWave;
		/** Docelowa wysokość wału lądowej moreny czołowej w blokach. */
		public float terminalMoraineHeight;
		/** Dokładna zmiennoprzecinkowa wysokość górnej powierzchni lodu (używana do doboru 1..7 warstw śniegu). */
		public float topYFloat;
		/** Całkowitoliczbowa wysokość Y górnego pełnego bloku lodu/śniegu. */
		public int iceTopY;
		/** Dokładna zmiennoprzecinkowa wysokość górnej powierzchni warstwy lodu (rdzenia pod śniegiem). */
		public float iceCoreTopYFloat;
		/** Całkowitoliczbowa wysokość Y górnego pełnego bloku warstwy lodu (rdzenia pod śniegiem). */
		public int iceCoreTopY;
		/** Całkowitoliczbowa wysokość Y dolnej granicy lodu (lub spodu podwodnego kila). */
		public int iceBottomY;
		/** Poziom lustra wody jeziora w tej kolumnie (lub {@link #UNSET_LAKE}). */
		public int lakeWaterY;
		/** Podniesiony przez zaporę lodowcową poziom lustra wody (lub {@link #UNSET_LAKE}). */
		public int impoundedWaterY;
		/** Liczba cienkich warstw śniegu (0..7) do ułożenia na {@link #iceTopY} + 1. */
		public int snowCapLayers;
		/** Ciągły współczynnik pokrywy śnieżnej powierzchni lodowca (0 = nagi lód, 1 = pełna czapa śnieżna). */
		public float snowCover;
		/** Odległość od klifu cielenia w blokach (dla kolumn proglacjalnych). */
		public float proglacialDist;
		/** Faza przepływu wykorzystywana do rysowania warstw (strat) niebieskiego i zbitego lodu. */
		public float flowPhase;
		/** Intensywność ściany/grubości lodu (0..100) przekazywana do kafelka {@link NanoRegion}. */
		public byte wallIntensity;
		/** Bufor roboczy do bezalokacyjnego próbkowania wielokątnych płyt kry z {@link IceFloePhase}. */
		final IceFloePhase.FloePlateSample floeScratch = new IceFloePhase.FloePlateSample();

		/** Zeruje wszystkie pola przed ponowną ewaluacją kolejnej kolumny. */
		public void reset() {
			hasIce = false;
			isSheerCliff = false;
			isThrustCliff = false;
			isFluteRecess = false;
			isCrevasse = false;
			isBergschrund = false;
			isIcefall = false;
			isMeltChannel = false;
			isMoraineStreak = false;
			isFirnField = false;
			hasSnowSurface = false;
			hasSnowLayer = false;
			isSnoutEdge = false;
			isTerminalMoraine = false;
			isOutwashGravel = false;
			isOverLake = false;
			isImpoundedLake = false;
			isProglacialZone = false;
			isBrashApron = false;
			isIceberg = false;
			isGrowler = false;
			isDirtyIceberg = false;
			isSubmergedShelf = false;
			seedFloeIce = false;
			rawThickness = 0.0f;
			renderThickness = 0.0f;
			bedInterp = 0.0f;
			zoneValue = 0.0f;
			strainValue = 0.0f;
			moraineValue = 0.0f;
			ogiveWave = 0.0f;
			terminalMoraineHeight = 0.0f;
			topYFloat = 0.0f;
			iceTopY = 0;
			iceCoreTopYFloat = 0.0f;
			iceCoreTopY = 0;
			iceBottomY = 0;
			lakeWaterY = UNSET_LAKE;
			impoundedWaterY = UNSET_LAKE;
			snowCapLayers = 0;
			snowCover = 0.0f;
			proglacialDist = UNSET_PROGLACIAL;
			flowPhase = 0.0f;
			wallIntensity = 0;
		}
	}

	/**
	 * Pobiera z pamięci podręcznej lub oblicza pole lodowcowe SIA dla regionu Macro {@code (macroX, macroZ)},
	 * z uwzględnieniem aktualnego mnożnika {@link BasinGlacierSystem#wallHeightScale}.
	 */
	public static SiaGlacierField getOrCompute(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			int macroX,
			int macroZ,
			AlpineTarnFeature.LakeBasinData[] macroLakes
	) {
		RegionProfile profile = ctx.profile();
		int scaleKey = Math.round(BasinGlacierSystem.wallHeightScale * 100.0f);
		SiaCacheKey key = new SiaCacheKey(ctx.worldSeed(), macroX, macroZ, profile, scaleKey);
		SiaGlacierField cached = CACHE.getIfPresent(key);
		if (cached != null) {
			return cached;
		}

		// Deduplikacja równoległych wątków (C2ME): tylko jeden wątek liczy dany MacroRegion, pozostałe współdzielą wynik
		CompletableFuture<SiaGlacierField> created = new CompletableFuture<>();
		CompletableFuture<SiaGlacierField> existing = IN_FLIGHT.putIfAbsent(key, created);
		if (existing != null) {
			return existing.join();
		}
		try {
			SiaGlacierField computed = compute(ctx, mega, macroX, macroZ, macroLakes);
			CACHE.put(key, computed);
			created.complete(computed);
			return computed;
		} catch (Throwable t) {
			created.completeExceptionally(t);
			throw t;
		} finally {
			IN_FLIGHT.remove(key, created);
		}
	}

	/**
	 * Uruchamia kompletny 11-etapowy solver 2D SIA na poszerzonej siatce regionu Macro:
	 * wstępne sito alpejskie, rasteryzacja jezior, próbkowanie podłoża i biomów, wieloskalowy TPI,
	 * bilans masy z lawinami MFD, dyfuzja lepka SIA, odcinanie drobnych łat, klify cielenia i wygładzanie.
	 */
	private static SiaGlacierField compute(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			int macroX,
			int macroZ,
			AlpineTarnFeature.LakeBasinData[] macroLakes
	) {
		long startNanos = System.nanoTime();
		RegionProfile profile = ctx.profile();
		boolean isLitho = profile == RegionProfile.LITHOSPHERE;
		long seed = ctx.worldSeed();

		int macroMinX = profile.macroMinBlock(macroX);
		int macroMinZ = profile.macroMinBlock(macroZ);
		int coreCells = profile.macroSize >> CELL_SHIFT; // 64 w Vanilla / 128 w Lithosphere
		int halo = isLitho ? LITHOSPHERE_HALO_CELLS : VANILLA_HALO_CELLS;
		int gridW = coreCells + 1 + (halo << 1); // +1 dla symetrii wierzchołków brzegowych rdzeń+1
		int gridH = gridW;
		int area = gridW * gridH;
		int originBlockX = macroMinX - (halo << CELL_SHIFT);
		int originBlockZ = macroMinZ - (halo << CELL_SHIFT);
		int spanBlocks = (gridW - 1) << CELL_SHIFT;

		float baseEla = isLitho ? 148.0f : 130.0f;
		float minScreenElev = baseEla - 28.0f;

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		BiomeResolver biomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());

		// 1. Ultraszybkie wstępne sito: pomija płaskie, ciepłe i oceaniczne Macro bez próbkowania 3D (<0.08 ms)
		if (!passesAlpinePreScreen(mega, heightSampler, biomeResolver, originBlockX, originBlockZ, spanBlocks, minScreenElev, isLitho)) {
			return EMPTY;
		}

		// 2. Rasteryzacja nakładających się jezior Priority-Flood na poszerzoną siatkę SIA (w 100% bezszwowa)
		short[] lakeW = new short[area];
		Arrays.fill(lakeW, UNSET_LAKE);
		float[] bed = new float[area];
		Arrays.fill(bed, Float.NaN);

		if (macroLakes != null && macroLakes.length > 0) {
			for (int l = 0; l < macroLakes.length; l++) {
				AlpineTarnFeature.LakeBasinData lake = macroLakes[l];
				int lakeCellShift = lake.cellShift;
				int lx0 = Math.max(0, ((lake.minBlockX - originBlockX) >> CELL_SHIFT));
				int lx1 = Math.min(gridW - 1, ((lake.maxBlockX - originBlockX) >> CELL_SHIFT) + 1);
				int lz0 = Math.max(0, ((lake.minBlockZ - originBlockZ) >> CELL_SHIFT));
				int lz1 = Math.min(gridH - 1, ((lake.maxBlockZ - originBlockZ) >> CELL_SHIFT) + 1);
				if (lx0 > lx1 || lz0 > lz1) continue;

				short wl = (short) lake.waterLevel;
				for (int gz = lz0; gz <= lz1; gz++) {
					int wz = originBlockZ + (gz << CELL_SHIFT);
					int lgz = (wz >> lakeCellShift) - lake.cellMinZ;
					if (lgz < 0 || lgz >= lake.gridH) continue;
					int gRow = gz * gridW;
					int lRow = lgz * lake.gridW;
					for (int gx = lx0; gx <= lx1; gx++) {
						int wx = originBlockX + (gx << CELL_SHIFT);
						int lgx = (wx >> lakeCellShift) - lake.cellMinX;
						if (lgx < 0 || lgx >= lake.gridW) continue;
						int lIdx = lRow + lgx;
						int idx = gRow + gx;
						// Wykorzystaj zapisaną w cache wysokość 3D narożnika jeziora (oszczędza powtórne próbkowanie)
						short ch = lake.cornerHeights[lIdx];
						if (ch > Short.MIN_VALUE + 64) {
							bed[idx] = ch;
						}
						if (lake.inBasin[lIdx] != 0) {
							if (lakeW[idx] == UNSET_LAKE || wl > lakeW[idx]) {
								lakeW[idx] = wl;
							}
						}
					}
				}
			}
		}

		// 3. Wypełnienie tablicy wysokości podłoża bed[] oraz tablic klimatu biomów na poszerzonej siatce
		float[] baseTemp = new float[area];
		// bit 0 (1): isColdAlpine, bit 1 (2): hasPrecip, bit 2 (4): isOcean,
		// bit 3 (8): isAlpineMeadow, bit 4 (16): isWarmHard (lasy/równiny/ciepłe szczyty/pustynie)
		byte[] biomeFlags = new byte[area];
		int seaLevel = mega.seaLevel;
		long tSampleStart = System.nanoTime();
		int coldHighCells = SiaTerrainTileCache.fillGrid(
				ctx, seaLevel, originBlockX, originBlockZ, gridW, gridH, minScreenElev,
				bed, baseTemp, biomeFlags
		);
		long sampleNanos = System.nanoTime() - tSampleStart;

		if (coldHighCells == 0) {
			return EMPTY;
		}
		long tSetupStart = System.nanoTime();

		// Hydrostatyczna powierzchnia nośna nad jeziorami Priority-Flood (bed < lakeW): SIA spływa po
		// hydBed ~= lakeW zamiast zapadać się w podwodną nieckę, dzięki czemu jęzory wysuwają się
		// poza trawiasty brzeg w głęboką wodę i tworzą pionowe klify cielenia.
		short[] lakeShoreDist = computeLakeShoreDistance(lakeW, bed, gridW, gridH);
		short[] landToLakeDist = computeLandToLakeDistance(lakeW, bed, gridW, gridH);
		float[] hydBed = new float[area];
		for (int i = 0; i < area; i++) {
			hydBed[i] = hydBedAt(bed[i], lakeW[i]);
		}

		// 4. Wieloskalowy TPI (ciasne kotły + szerokie niecki firnowe) oraz sprzężenie klimatu zimnych szczytów
		int tpiLargeRadius = isLitho ? TPI_LARGE_RADIUS_LITHO : TPI_LARGE_RADIUS_VANILLA;
		int climateRadius = isLitho ? CLIMATE_BLUR_LITHO : CLIMATE_BLUR_VANILLA;
		int wideTroughRadius = isLitho ? TROUGH_WIDE_LITHO : TROUGH_WIDE_VANILLA;
		float[] meanSmall = computeBoxBlur(bed, gridW, gridH, TPI_SMALL_RADIUS);
		float[] meanLarge = computeBoxBlur(bed, gridW, gridH, tpiLargeRadius);
		float[] smoothTemp = computeBoxBlur(baseTemp, gridW, gridH, climateRadius);
		float[] coldSourceMask = new float[area];
		for (int i = 0; i < area; i++) {
			if ((biomeFlags[i] & 1) != 0 && bed[i] >= baseEla - 16.0f) {
				coldSourceMask[i] = 1.0f;
			}
		}
		float[] coldInfluence = computeBoxBlur(coldSourceMask, gridW, gridH, climateRadius);

		// 5. Budowa lokalnego bilansu masy M_i:
		//    - Eksponowane wypukłe granie i płaskie stoki górskie NIE tworzą czap lodowcowych;
		//      zamiast tego zrzucają nawiany i lawinowy śnieg w dół do wklęsłych kotłów firnowych.
		//    - Wklęsłe kotły, przełęcze i otoczone chłodem niecki alpejskie zatrzymują śnieg i zasilają jęzory SIA.
		//    - Ciepłe lasy, równiny i odizolowane łąki zachowują silną wykładniczą ablację.
		float[] massBalance = new float[area];
		float[] snowFlux = new float[area];
		float[] avalancheDeposit = new float[area];
		float[] bowlArr = new float[area];
		float[] slopeKeepArr = new float[area];
		float[] yElaArr = new float[area];
		float[] effTempArr = new float[area];
		float[] basinDepthArr = new float[area];
		float[] troughDepthArr = new float[area];
		float[] trueRidgeArr = new float[area];
		float[] convexArr = new float[area];
		float[] slopeArr = new float[area];

		float scale = BasinGlacierSystem.wallHeightScale;
		float baseAcc = (isLitho ? 0.50f : 0.42f) * scale;
		float maxCellAcc = baseAcc * 1.45f;
		float maxThickness = (isLitho ? 56.0f : 36.0f) * Math.max(0.5f, scale);
		double phaseA = ((seed >>> 8) & 0xFFFFL) * 0.0017;
		double phaseB = ((seed >>> 24) & 0xFFFFL) * 0.0019;

		// Etap 5a: lokalna wklęsłość topograficzna, efektywna temperatura sprzężona z chłodem szczytów i początkowy opad śniegu
		boolean anyPositiveBalance = false;
		for (int gz = 1; gz < gridH - 1; gz++) {
			int wz = originBlockZ + (gz << CELL_SHIFT);
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int wx = originBlockX + (gx << CELL_SHIFT);
				int idx = row + gx;

				float b = bed[idx];
				float temp = baseTemp[idx];
				byte bf = biomeFlags[idx];
				boolean isColdAlpine = (bf & 1) != 0;
				boolean isAlpineMeadow = (bf & 8) != 0;
				float cInf = coldInfluence[idx];

				// Alpejska łąka (meadow) otoczona chłodnymi szczytami przejmuje lokalny górski chłód
				// (samodzielne ciepłe łąki otoczone lasami/równinami mają cInf == 0 i pozostają ciepłe)
				float effTemp = temp;
				if (isAlpineMeadow) {
					if (cInf >= 0.08f) {
						float chill = clamp((cInf - 0.06f) * 2.5f, 0.0f, 0.90f);
						effTemp = temp + (Math.min(temp, smoothTemp[idx]) - temp) * chill;
						if (b > baseEla - 16.0f) {
							effTemp -= clamp((b - (baseEla - 16.0f)) * 0.0045f, 0.0f, 0.22f);
						}
					} else if (b > baseEla - 36.0f) {
						// Wysoko położona dolinna łąka alpejska pozostaje chłodno-umiarkowana zamiast gorącej jak las dębowy
						effTemp = Math.min(effTemp, 0.34f);
					}
				}
				// Wiatr katabatyczny spływający z lodowca nad jezioro górskie wychładza pas 16 bloków przy brzegu,
				// dzięki czemu wąski pasek lasu lub łąki nie odcina jęzora tuż przed lustrem wody.
				if (landToLakeDist[idx] <= 16 && cInf >= 0.02f && temp <= 0.78f && (bf & 4) == 0) {
					effTemp = Math.min(effTemp, 0.32f);
				}
				effTempArr[idx] = effTemp;

				// Płynna modulacja niskoczęstotliwościowa ELA (+/- 7,5 bloku) + przesunięcie od temperatury biomu
				float elaNoise = (float) (
						Math.sin(wx * 0.0052 + wz * 0.0031 + phaseA) * 4.8
						+ Math.cos(wx * 0.0029 - wz * 0.0061 + phaseB) * 2.7
				);
				float tempElaShift = clamp((effTemp + 0.25f) * 18.0f, -12.0f, 26.0f);
				float yEla = baseEla + elaNoise + tempElaShift;
				yElaArr[idx] = yEla;

				float tpiSmall = b - meanSmall[idx];
				float tpiLarge = b - meanLarge[idx];
				float basinDepth = Math.max(-tpiLarge * 0.75f, -tpiSmall); // dodatnia wewnątrz wklęsłych kotłów i niecek firnowych
				float convexity = Math.max(tpiSmall, tpiLarge * 0.55f);    // dodatnia na wypukłych graniach i szczytach
				basinDepthArr[idx] = basinDepth;
				convexArr[idx] = convexity;

				// Wieloskalowa 4-osiowa wklęsłość przekrojowa dolin, przełęczy i żlebów:
				// w przeciwieństwie do kołowego TPI (które rozbija lodowce na okrągłe plamy i dławi przełęcze),
				// kierunkowa wklęsłość przekrojowa pozostaje silnie dodatnia w kotłach, na przełęczach (transfluencja),
				// w pochyłych żlebach, na progach skalnych i zbiegach dolin, a <= 0 na szczytach, ostrych graniach
				// i płaskich zboczach górskich.
				long cSmallPacked = sampleCrossConcavityMinMax(bed, gridW, gridH, gx, gz, TPI_SMALL_RADIUS, 2, b);
				float minCSmall = Float.intBitsToFloat((int) cSmallPacked);
				float maxCSmall = Float.intBitsToFloat((int) (cSmallPacked >>> 32));
				long cMidPacked = sampleCrossConcavityMinMax(bed, gridW, gridH, gx, gz, TROUGH_MID_RADIUS, 4, b);
				float minCMid = Float.intBitsToFloat((int) cMidPacked);
				float maxCMid = Float.intBitsToFloat((int) (cMidPacked >>> 32));
				float maxCWide = sampleMaxCrossConcavity(bed, gridW, gridH, gx, gz, wideTroughRadius, isLitho ? 8 : 6, b);

				float troughDepth = Math.max(basinDepth,
						Math.max(maxCSmall * 0.95f, Math.max(maxCMid * 0.88f, maxCWide * 0.74f)));
				// Prawdziwe szczyty i granie działowe mają silnie ujemne minC BEZ dużej wklęsłości poprzecznej maxC;
				// przełęcze i progi dolinne mają duże dodatnie maxC, więc trueRidge pozostaje równe 0 i odnogi się łączą.
				float trueRidge = Math.max(0.0f, -maxCSmall) * 0.65f
						+ Math.max(0.0f, -minCSmall - Math.max(0.0f, maxCSmall * 1.35f)) * 0.48f
						+ Math.max(0.0f, -minCMid - Math.max(0.0f, maxCMid * 1.35f)) * 0.30f;
				troughDepthArr[idx] = troughDepth;
				trueRidgeArr[idx] = trueRidge;

				float dBdx = (bed[idx + 1] - bed[idx - 1]) * (0.5f * INV_CELL_SIZE);
				float dBdz = (bed[idx + gridW] - bed[idx - gridW]) * (0.5f * INV_CELL_SIZE);
				float slope = fastHypot(dBdx, dBdz);
				slopeArr[idx] = slope;

				// Odrzuć ostre szczyty/granie i otwarte płaskie zbocza; premiuj połączone doliny, przełęcze i kotły
				float ridgeReject = 1.0f - (float) smoothstep(1.2, 5.2, trueRidge);
				float bowlFactor = (float) smoothstep(1.3, 6.2, troughDepth) * ridgeReject;
				// Żleby i progi ograniczone ścianami utrzymują płynący lód przy większym nachyleniu niż otwarte stoki
				float maxStableSlope = 0.28f + clamp(troughDepth * 0.032f, 0.0f, 0.40f);
				float slopeKeep = 1.0f - (float) smoothstep(maxStableSlope, maxStableSlope + 0.26, slope);
				bowlArr[idx] = bowlFactor;
				slopeKeepArr[idx] = slopeKeep;

				if (isColdAlpine && b > yEla) {
					float elevFactor = clamp((b - yEla) / 26.0f, 0.0f, 1.25f);
					float coldFactor = clamp((0.35f - effTemp) / 0.85f, 0.35f, 1.15f);
					float rawSnow = baseAcc * elevFactor * coldFactor;
					float localStay = bowlFactor * slopeKeep;
					float localAcc = rawSnow * localStay * (1.0f + clamp(troughDepth / 15.0f, 0.0f, 0.65f));
					massBalance[idx] = localAcc;
					if (localAcc > 0.01f) {
						anyPositiveBalance = true;
					}
					// Śnieg z odsłoniętych grani i otwartych stoków zsuwa się lawinowo i nawiewa w dół do żlebów i niecek
					snowFlux[idx] = rawSnow * (1.0f - localStay) * 0.88f;
				} else if (isAlpineMeadow && cInf >= 0.16f && effTemp <= 0.30f && b > yEla - 8.0f && bowlFactor > 0.22f) {
					// Wklęsła, otoczona chłodem niecka lub przełęcz alpejska bezpośrednio akumuluje śnieg
					float elevFactor = clamp((b - (yEla - 8.0f)) / 24.0f, 0.20f, 1.05f);
					float coldFactor = clamp((0.38f - effTemp) / 0.85f, 0.30f, 0.95f);
					float rawSnow = baseAcc * elevFactor * coldFactor * clamp(cInf * 2.4f, 0.30f, 1.0f);
					float localAcc = rawSnow * bowlFactor * slopeKeep;
					massBalance[idx] = localAcc;
					if (localAcc > 0.01f) {
						anyPositiveBalance = true;
					}
				}
			}
		}

		// Etap 5b: Sortowany po wysokości w czasie O(N) wielokierunkowy (MFD) spływ nawianego śniegu i lawin
		final int minBucket = -64;
		final int maxBucket = 384;
		final int numBuckets = maxBucket - minBucket + 1;
		int[] bucketCounts = new int[numBuckets];
		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int yb = Math.max(0, Math.min(numBuckets - 1, Math.round(bed[row + gx]) - minBucket));
				bucketCounts[yb]++;
			}
		}
		int[] bucketCursor = new int[numBuckets];
		int sortedTotal = 0;
		for (int yb = numBuckets - 1; yb >= 0; yb--) {
			bucketCursor[yb] = sortedTotal;
			sortedTotal += bucketCounts[yb];
		}
		int[] sortedCells = new int[sortedTotal];
		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				int yb = Math.max(0, Math.min(numBuckets - 1, Math.round(bed[idx]) - minBucket));
				sortedCells[bucketCursor[yb]++] = idx;
			}
		}

		for (int k = 0; k < sortedTotal; k++) {
			int idx = sortedCells[k];
			float flux = snowFlux[idx];
			if (flux <= 0.004f) continue;

			byte bf = biomeFlags[idx];
			boolean isColdAlpine = (bf & 1) != 0;
			boolean hasPrecip = (bf & 2) != 0;
			boolean isOcean = (bf & 4) != 0;
			boolean isAlpineMeadow = (bf & 8) != 0;
			boolean isWarmHard = (bf & 16) != 0;
			float b = bed[idx];
			float yEla = yElaArr[idx];
			if (isWarmHard || isOcean || !hasPrecip || b < yEla - 28.0f) {
				continue;
			}

			boolean canTrap = (isColdAlpine || (isAlpineMeadow && coldInfluence[idx] >= 0.15f))
					&& b >= yEla - 24.0f && bowlArr[idx] > 0.18f && slopeKeepArr[idx] > 0.20f;
			if (canTrap) {
				float depFrac = clamp(bowlArr[idx] * slopeKeepArr[idx] * 0.58f, 0.0f, 0.80f);
				avalancheDeposit[idx] += flux * depFrac;
				flux *= (1.0f - depFrac) * 0.80f;
			} else {
				flux *= 0.84f;
			}
			if (flux <= 0.004f) continue;

			float sumWeight = 0.0f;
			for (int d = 0; d < 8; d++) {
				int nIdx = idx + DZ8[d] * gridW + DX8[d];
				float drop = b - bed[nIdx];
				if (drop > 0.25f) {
					sumWeight += drop / DIST8[d];
				}
			}
			if (sumWeight > 1.0e-5f) {
				float inv = flux / sumWeight;
				for (int d = 0; d < 8; d++) {
					int nIdx = idx + DZ8[d] * gridW + DX8[d];
					float drop = b - bed[nIdx];
					if (drop > 0.25f) {
						snowFlux[nIdx] += (drop / DIST8[d]) * inv;
					}
				}
			}
		}

		// Etap 5c: Doliczenie depozytów lawinowych (z limitem) oraz przypisanie wywiewania/ablacji pozostałym komórkom
		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				float dep = avalancheDeposit[idx];
				if (dep > 0.0f) {
					massBalance[idx] = Math.min(maxCellAcc, massBalance[idx] + dep);
				} else if (massBalance[idx] > maxCellAcc) {
					massBalance[idx] = maxCellAcc;
				}
				if (massBalance[idx] > 0.01f) {
					anyPositiveBalance = true;
					continue;
				}

				byte bf = biomeFlags[idx];
				boolean hasPrecip = (bf & 2) != 0;
				boolean isOcean = (bf & 4) != 0;
				boolean isAlpineMeadow = (bf & 8) != 0;
				float b = bed[idx];
				short lw = lakeW[idx];
				float surfaceElev = (lw != UNSET_LAKE && lw > b) ? lw : b;
				float yEla = yElaArr[idx];
				float effTemp = effTempArr[idx];
				float troughD = troughDepthArr[idx];
				float trueRidge = trueRidgeArr[idx];

				if (surfaceElev >= yEla && effTemp <= 0.25f && hasPrecip && !isOcean) {
					if (trueRidge >= 2.0f || slopeArr[idx] >= 0.72f) {
						// Ostre granie działowe, skaliste szczyty (nunataki) i urwiska zrzucają śnieg, pozostawiając nagą skałę
						massBalance[idx] = -(0.05f + slopeArr[idx] * 0.12f + trueRidge * 0.035f);
					} else if (troughD >= 0.8f && slopeArr[idx] <= 0.52f) {
						// Łagodne przełęcze i progi dolinne powyżej ELA zachowują lekko dodatni bilans, łącząc odnogi
						massBalance[idx] = 0.02f * clamp(troughD * 0.35f, 0.2f, 1.0f);
					} else {
						// Otwarte płaskie zbocza powyżej ELA: lekkie wywiewanie zapobiega czapom śnieżnym bez rozrywania przełęczy
						massBalance[idx] = -(0.025f + slopeArr[idx] * 0.08f);
					}
				} else if (lw != UNSET_LAKE && b < lw && !isOcean && hasPrecip && baseTemp[idx] <= 0.78f) {
					// Zalana niecka jeziora górskiego/przedgórskiego: zimne wody roztopowe utrzymują niską ablację
					// w pasie 32-48 bloków od brzegu, aby jęzory wchodziły w głęboką wodę, a dalej gwałtownie zwiększają
					// topnienie cielenia, pozostawiając otwartą taflę arktycznego jeziora z dryfującą krą.
					int maxAdvance = isLitho ? 48 : 32;
					int shoreD = lakeShoreDist[idx];
					float lakeWarm = 1.0f + Math.max(0.0f, baseTemp[idx] - 0.30f) * 1.35f;
					float melt = (0.028f + Math.min(shoreD, maxAdvance) * 0.0020f) * lakeWarm;
					if (shoreD > maxAdvance) {
						melt += (shoreD - maxAdvance) * 0.068f;
					}
					massBalance[idx] = -melt;
				} else {
					// Strefa ablacji: poniżej ELA lub w biomie ciepłym/suchym/oceanicznym -> ujemny bilans masy
					float belowEla = Math.max(0.0f, yEla - surfaceElev);
					float warmExcess = Math.max(0.0f, effTemp - (isAlpineMeadow ? 0.30f : 0.22f));
					// Wykładnicze topnienie w ciepłych biomach zapobiega wkraczaniu jęzorów do lasów dębowych i na równiny
					float warmMult = Math.min(40.0f, (float) Math.exp(warmExcess * 3.6f));
					float shadeMult;
					if (troughD >= 1.8f && effTemp <= 0.38f) {
						// Spływ zimnego powietrza katabatycznego i cień ścian doliny ułatwiają łączenie się jęzorów w rynnach
						shadeMult = 1.0f - clamp((troughD - 1.8f) * 0.055f, 0.0f, 0.62f);
					} else {
						shadeMult = 1.0f + clamp(trueRidge * 0.07f, 0.0f, 0.60f);
					}
					float baseMelt = (0.020f + belowEla * 0.0052f) * shadeMult;
					if (warmExcess > 0.14f) {
						baseMelt += (warmExcess - 0.14f) * 0.95f;
					}
					float melt = baseMelt * warmMult;
					if (!hasPrecip) {
						melt *= 2.5f;
					}
					if (isOcean && surfaceElev <= seaLevel + 2.0f) {
						melt += 2.5f;
					}
					massBalance[idx] = -melt;
				}
			}
		}

		if (!anyPositiveBalance) {
			return EMPTY;
		}

		long setupNanos = System.nanoTime() - tSetupStart;
		long tSiaStart = System.nanoTime();

		// 6. Pętla zachowującej masę 8-sąsiedzkiej dyfuzji lepkiej SIA z podkrokami:
		//    każdy rok symulacji raz dodaje bilans masy M_i, po czym wykonuje SIA_SUBSTEPS kroków pełzania,
		//    dzięki czemu niecki firnowe płynnie zasilają dolinne jęzory lodowcowe.
		float[] ice = new float[area];
		float[] nextIce = new float[area];
		float[] surf = new float[area];
		int[] rowMinX = new int[gridH];
		int[] rowMaxX = new int[gridH];
		int years = isLitho ? LITHOSPHERE_YEARS : VANILLA_YEARS;
		int activeSteps = years * SIA_SUBSTEPS;
		int totalIterations = activeSteps + RELAXATION_ITERATIONS;

		for (int iter = 0; iter < totalIterations; iter++) {
			// Tuż przed końcowymi przebiegami relaksacji zasklep wąskie 1-2-komórkowe przerwy na zbiegach dolin,
			// gdzie sąsiednie jęzory spotykają się na dnie doliny (zostawiając skaliste granie i nunataki odsłonięte).
			if (iter == activeSteps) {
				bridgeConfluenceGaps(ice, nextIce, hydBed, biomeFlags, effTempArr, trueRidgeArr, gridW, gridH);
			}

			boolean applyMassBalance = (iter < activeSteps) && (iter % SIA_SUBSTEPS == 0);
			// Krok A: zastosuj lokalny bilans masy M_i (w końcowych iteracjach czysta relaksacja) i wyznacz S = B + H
			// z jednoczesnym wyznaczeniem aktywnego przedziału kolumn [rowMinX..rowMaxX] dla Kroku B (100% bit-exact)
			for (int gz = 0; gz < gridH; gz++) {
				int row = gz * gridW;
				int rMin = gridW;
				int rMax = -1;
				for (int gx = 0; gx < gridW; gx++) {
					int i = row + gx;
					float h = ice[i];
					if (applyMassBalance) {
						float mb = massBalance[i];
						if (mb < 0.0f && h > 0.5f && (biomeFlags[i] & (4 | 16)) == 0 && effTempArr[i] <= 0.38f) {
							// Sprzężenie zwrotne wysokości powierzchni i albedo: grube pnie dolinne leżą wyżej (S = B + H)
							// i odbijają słońce, co utrzymuje spójność złączonych gałęzi zamiast dzielić je na osobne płaty.
							float albedoKeep = 1.0f - clamp(h * 0.045f, 0.0f, 0.50f);
							mb *= albedoKeep;
						}
						h += mb;
					}
					if (h < 0.0f) {
						h = 0.0f;
					} else if (h > maxThickness) {
						h = maxThickness;
					}
					ice[i] = h;
					nextIce[i] = h;
					surf[i] = hydBed[i] + h;
					if (h > 0.01f) {
						if (gx < rMin) rMin = gx;
						rMax = gx;
					}
				}
				rowMinX[gz] = Math.max(1, rMin);
				rowMaxX[gz] = Math.min(gridW - 2, rMax);
			}

			// Krok B: izotropowa 8-sąsiedzka dyfuzja wzdłuż górnej powierzchni S = B + H z limitem stabilności CFL
			for (int gz = 1; gz < gridH - 1; gz++) {
				int x0 = rowMinX[gz];
				int x1 = rowMaxX[gz];
				if (x0 > x1) continue;
				int row = gz * gridW;
				for (int gx = x0; gx <= x1; gx++) {
					int idx = row + gx;
					float h = ice[idx];
					if (h <= 0.01f) continue;

					float s = surf[idx];

					int idxN = idx - gridW;
					int idxS = idx + gridW;
					int idxW = idx - 1;
					int idxE = idx + 1;
					int idxNW = idxN - 1;
					int idxNE = idxN + 1;
					int idxSW = idxS - 1;
					int idxSE = idxS + 1;

					float dN = s - surf[idxN];
					if (dN < 0.0f) dN = 0.0f;
					float dS = s - surf[idxS];
					if (dS < 0.0f) dS = 0.0f;
					float dW = s - surf[idxW];
					if (dW < 0.0f) dW = 0.0f;
					float dE = s - surf[idxE];
					if (dE < 0.0f) dE = 0.0f;

					float dNW = s - surf[idxNW];
					dNW = dNW > 0.0f ? dNW * DIAG_WEIGHT : 0.0f;
					float dNE = s - surf[idxNE];
					dNE = dNE > 0.0f ? dNE * DIAG_WEIGHT : 0.0f;
					float dSW = s - surf[idxSW];
					dSW = dSW > 0.0f ? dSW * DIAG_WEIGHT : 0.0f;
					float dSE = s - surf[idxSE];
					dSE = dSE > 0.0f ? dSE * DIAG_WEIGHT : 0.0f;

					float sumSlope = dN + dS + dW + dE + dNW + dNE + dSW + dSE;
					if (sumSlope <= 1.0e-5f) continue;

					float coeff = SIA_VISCOSITY_K * h * h;
					float totalOut = coeff * sumSlope;
					float limit = CFL_MAX_OUT_FRAC * h;
					if (totalOut > limit) {
						coeff = limit / sumSlope;
						totalOut = limit;
					}

					nextIce[idx] -= totalOut;
					nextIce[idxN] += coeff * dN;
					nextIce[idxS] += coeff * dS;
					nextIce[idxW] += coeff * dW;
					nextIce[idxE] += coeff * dE;
					nextIce[idxNW] += coeff * dNW;
					nextIce[idxNE] += coeff * dNE;
					nextIce[idxSW] += coeff * dSW;
					nextIce[idxSE] += coeff * dSE;
				}
			}

			// Otwarty warunek brzegowy odpływu na zewnętrznej krawędzi marginesu halo
			for (int gx = 0; gx < gridW; gx++) {
				nextIce[gx] = 0.0f;
				nextIce[(gridH - 1) * gridW + gx] = 0.0f;
			}
			for (int gz = 0; gz < gridH; gz++) {
				nextIce[gz * gridW] = 0.0f;
				nextIce[gz * gridW + (gridW - 1)] = 0.0f;
			}

			float[] tmp = ice;
			ice = nextIce;
			nextIce = tmp;
		}

		// 7. Czyszczenie po symulacji SIA: usunięcie śladowego lodu oraz drobnych łat śniegu (zostają pełnowartościowe lodowce)
		for (int i = 0; i < area; i++) {
			if (ice[i] < MIN_CELL_ICE) {
				ice[i] = 0.0f;
			} else if (ice[i] > maxThickness) {
				ice[i] = maxThickness;
			}
		}
		pruneWeakGlaciers(ice, bed, hydBed, lakeW, gridW, gridH, baseEla, isLitho);
		long siaLoopNanos = System.nanoTime() - tSiaStart;
		long tImpoundStart = System.nanoTime();

		// 7b. Piętrzenie wody przez zapory lodowcowe (ice-dammed lakes):
		//     lodowiec wypełniający lub przegradzający nieckę może podnieść lustro wody od normalnego
		//     progu przelewowego (spillover) w górę — zawsze poniżej nieprzegrodzonego progu skalnego
		//     oraz co najmniej 3 bloki poniżej krawędzi samego lodowca.
		GlacialImpoundResult impound = solveGlacialImpoundedBasins(
				bed, ice, hydBed, lakeW, biomeFlags, baseTemp, effTempArr, yElaArr, massBalance,
				seed, originBlockX, originBlockZ, gridW, gridH, seaLevel, heightSampler, isLitho
		);
		short[] impoundedWaterFull = impound.impoundedWater;
		if (impound.anyImpounded) {
			lakeShoreDist = computeLakeShoreDistance(lakeW, bed, gridW, gridH);
		}
		long impoundNanos = System.nanoTime() - tImpoundStart;
		long tPostStart = System.nanoTime();

		// 8. Cielenie w głębokiej wodzie i formowanie wyniosłych klifów typu Perito Moreno:
		//    - odcina cienkie pływające obrzeża ponad maksymalny zasięg cielenia,
		//    - wysuwa czoła nadjeziorne o 1-2 komórki (8-16 bloków) za linię brzegową W GŁĄB wody (przykrywając trawę brzegu),
		//    - rzutuje górną powierzchnię doliny łagodnym spadkiem aż do pionowego klifu 12-25 bloków nad wodą.
		advanceAndSculptCalvingCliffs(ice, bed, hydBed, lakeW, lakeShoreDist, impound.damWallMask, surf, nextIce, gridW, gridH, scale, maxThickness, isLitho);

		// 8b. Wygładzanie górnej powierzchni lodowca: wypełnia drobne wewnętrzne zagłębienia i płynnie spływa
		//     nad pagórkami podłoża, eliminując kratery, schodki i szpiczaste artefakty.
		smoothGlacierSurface(ice, bed, hydBed, lakeW, surf, nextIce, gridW, gridH, scale, maxThickness);

		// 9. Oznaczanie komórek klifów cielenia (lód stykający się z otwartą wodą) oraz izotropowy BFS 8-sąsiedzki dla strefy proglacjalnej
		byte[] calvingFull = new byte[area];
		byte[] cliffBackFull = new byte[area];
		Arrays.fill(cliffBackFull, (byte) 127);
		short[] proglacialFull = new short[area];
		Arrays.fill(proglacialFull, UNSET_PROGLACIAL);

		int[] bfsQueue = new int[area];
		int qHead = 0;
		int qTail = 0;
		int[] backQueue = new int[area * 2];
		int bqHead = 0;
		int bqTail = 0;

		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f) continue;

				boolean touchesOpenLake = false;
				for (int d = 0; d < 8; d++) {
					int nIdx = idx + DZ8[d] * gridW + DX8[d];
					if (lakeW[nIdx] != UNSET_LAKE && ice[nIdx] <= 0.0f && bed[nIdx] < lakeW[nIdx]) {
						touchesOpenLake = true;
						if (proglacialFull[nIdx] == UNSET_PROGLACIAL) {
							proglacialFull[nIdx] = 0;
							bfsQueue[qTail++] = nIdx;
						}
						if (cliffBackFull[nIdx] != 0) {
							cliffBackFull[nIdx] = 0;
							backQueue[bqTail++] = nIdx;
						}
					}
				}
				if (touchesOpenLake) {
					calvingFull[idx] = 100;
				}
			}
		}
		// Izotropowy 8-sąsiedzki BFS Chamfera w głąb lodowca od otwartej wody (0..96 bloków),
		// aby podwodne spody klifów wyginały się w gładko nachylony wypornościowy kil zamiast pionowej kurtyny 90°.
		while (bqHead < bqTail) {
			int cur = backQueue[bqHead++];
			int curDist = cliffBackFull[cur];
			int cx = cur % gridW;
			int cz = cur / gridW;
			for (int d = 0; d < 8; d++) {
				int nx = cx + DX8[d];
				int nz = cz + DZ8[d];
				if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
				int nIdx = nz * gridW + nx;
				int nextDist = curDist + (d < 4 ? 8 : 11);
				if (nextDist <= 96 && cliffBackFull[nIdx] > nextDist && ice[nIdx] > 0.0f) {
					cliffBackFull[nIdx] = (byte) nextDist;
					if (bqTail < backQueue.length) {
						backQueue[bqTail++] = nIdx;
					}
				}
			}
		}
		// Dwukomórkowy pas zaplecza za klifem gwarantujący, że jęzor bezpośrednio za krawędzią nie opada przedwcześnie
		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f || calvingFull[idx] == 100) continue;
				for (int d = 0; d < 4; d++) {
					int nIdx = idx + DZ4[d] * gridW + DX4[d];
					if (calvingFull[nIdx] == 100) {
						calvingFull[idx] = 75;
						break;
					}
				}
			}
		}
		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f || calvingFull[idx] >= 75) continue;
				for (int d = 0; d < 4; d++) {
					int nIdx = idx + DZ4[d] * gridW + DX4[d];
					if (calvingFull[nIdx] == 75) {
						calvingFull[idx] = 40;
						break;
					}
				}
			}
		}

		// Kołowo-izotropowy 8-sąsiedzki BFS Chamfera do 176 bloków po otwartej wodzie jeziora
		// (steruje rozmieszczeniem gór lodowych, odłamków, kaszy lodowej i wielokątnych kier IceFloePhase).
		int[] distQueue = new int[area * 2];
		int dqHead = 0;
		int dqTail = qTail;
		System.arraycopy(bfsQueue, 0, distQueue, 0, qTail);
		while (dqHead < dqTail) {
			int cur = distQueue[dqHead++];
			int curDist = proglacialFull[cur];
			int cx = cur % gridW;
			int cz = cur / gridW;
			for (int d = 0; d < 8; d++) {
				int nx = cx + DX8[d];
				int nz = cz + DZ8[d];
				if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
				int nIdx = nz * gridW + nx;
				int stepBlocks = d < 4 ? 8 : 11;
				int nextDist = curDist + stepBlocks;
				if (nextDist <= PROGLACIAL_MAX_BLOCKS
						&& proglacialFull[nIdx] > nextDist
						&& lakeW[nIdx] != UNSET_LAKE
						&& ice[nIdx] <= 0.0f
						&& bed[nIdx] < lakeW[nIdx]) {
					proglacialFull[nIdx] = (short) nextDist;
					if (dqTail < distQueue.length) {
						distQueue[dqTail++] = nIdx;
					}
				}
			}
		}

		// 10. Obliczanie pól morfologii glacjologicznej z rozwiązanej powierzchni SIA S = B + H:
		//     - wektory spływu górnej powierzchni (-grad S),
		//     - wskaźnik strefy: akumulacja (pole firnowe) vs ablacja (nagi jęzor z niebieskiego lodu),
		//     - wskaźnik naprężeń rozciągających / lodospadów (nachylenie powierzchni + wypukłe progi podłoża),
		//     - adwekcja materiału moren bocznych i środkowych wzdłuż linii prądu,
		//     - lądowe moreny czołowe i przedpole sandrowe.
		float[] flowXFull = new float[area];
		float[] flowZFull = new float[area];
		byte[] rockDistFull = new byte[area];
		float[] zoneFull = new float[area];
		float[] strainFull = new float[area];
		float[] debris = new float[area];
		float[] rockDebrisSeed = new float[area];
		Arrays.fill(rockDistFull, (byte) 127);
		qHead = 0;
		qTail = 0;
		for (int i = 0; i < area; i++) surf[i] = hydBed[i] + ice[i];

		for (int gz = 1; gz < gridH - 1; gz++) {
			int row = gz * gridW;
			for (int gx = 1; gx < gridW - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f) continue;

				float myS = surf[idx];
				float sE = surf[idx + 1];
				float sW = surf[idx - 1];
				float sS = surf[idx + gridW];
				float sN = surf[idx - gridW];
				float vx = -(sE - sW);
				float vz = -(sS - sN);
				float len = fastHypot(vx, vz);
				if (len > 1.0e-4f) {
					flowXFull[idx] = vx / len;
					flowZFull[idx] = vz / len;
				}

				// Pole firnowe (+1) -> linia firnu (0) -> nagi jęzor ablacyjny (-1)
				float mbSignal = clamp(massBalance[idx] / Math.max(0.05f, baseAcc * 0.55f), -1.0f, 1.0f);
				float elevSignal = clamp((myS - (yElaArr[idx] + 2.0f)) / 18.0f, -1.0f, 1.0f);
				zoneFull[idx] = clamp(mbSignal * 0.65f + elevSignal * 0.35f, -1.0f, 1.0f);

				// Naprężenia rozciągające i intensywność lodospadów wynikające z nachylenia powierzchni oraz progu podłoża
				float surfSlope = len * (0.5f * INV_CELL_SIZE);
				float bedConvexStep = Math.max(0.0f, bed[idx] - meanSmall[idx]);
				strainFull[idx] = clamp((surfSlope - 0.14f) * 2.4f + bedConvexStep * 0.08f, 0.0f, 1.0f);

				// Zarodki ścian dolinnych: komórki lodowca stykające się z wyższą suchą skałą (nie z wodą jeziora)
				boolean bordersRockWall = false;
				boolean bordersHighRock = false;
				for (int d = 0; d < 4; d++) {
					int nIdx = idx + DZ4[d] * gridW + DX4[d];
					if (ice[nIdx] <= 0.0f && lakeW[nIdx] == UNSET_LAKE) {
						if (bed[nIdx] >= myS - 4.0f) {
							bordersRockWall = true;
						}
						if (bed[nIdx] >= myS - 1.5f) {
							bordersHighRock = true;
						}
					}
				}
				if (bordersRockWall) {
					rockDistFull[idx] = 0;
					bfsQueue[qTail++] = idx;
				}
				if (bordersHighRock) {
					rockDebrisSeed[idx] = 1.0f;
					debris[idx] = 1.0f;
				}
			}
		}
		smoothFlowField(flowXFull, flowZFull, ice, gridW, gridH);
		float[] collIntFull = null;
		float[] collSideFull = null;
		if (ENABLE_GLACIER_COLLISIONS) {
			collIntFull = new float[area];
			collSideFull = new float[area];
			computeGlacierCollisions(
					bed, surf, ice, flowXFull, flowZFull, slopeArr,
					lakeW, impoundedWaterFull, calvingFull, seaLevel,
					gridW, gridH, collIntFull, collSideFull
			);
		}

		while (qHead < qTail) {
			int cur = bfsQueue[qHead++];
			int nextDist = rockDistFull[cur] + CELL_SIZE;
			if (nextDist > 48) continue;
			int cx = cur % gridW;
			int cz = cur / gridW;
			for (int d = 0; d < 4; d++) {
				int nx = cx + DX4[d];
				int nz = cz + DZ4[d];
				if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
				int nIdx = nz * gridW + nx;
				if (ice[nIdx] > 0.0f && rockDistFull[nIdx] > nextDist) {
					rockDistFull[nIdx] = (byte) nextDist;
					bfsQueue[qTail++] = nIdx;
				}
			}
		}

		// Wygładź wskaźnik strefy na aktywnych komórkach (4 przebiegi), aby linia firnu tworzyła płynny łuk bez poszarpanych łat
		float[] zoneSmooth = new float[area];
		for (int zPass = 0; zPass < 4; zPass++) {
			Arrays.fill(zoneSmooth, 0.0f);
			for (int gz = 1; gz < gridH - 1; gz++) {
				int row = gz * gridW;
				for (int gx = 1; gx < gridW - 1; gx++) {
					int idx = row + gx;
					if (ice[idx] <= 0.0f) continue;
					float sum = zoneFull[idx] * 2.0f;
					float wSum = 2.0f;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + DZ8[d] * gridW + DX8[d];
						if (ice[nIdx] > 0.0f) {
							float w = d < 4 ? 1.0f : 0.5f;
							sum += zoneFull[nIdx] * w;
							wSum += w;
						}
					}
					zoneSmooth[idx] = sum / wSum;
				}
			}
			float[] zTmp = zoneFull;
			zoneFull = zoneSmooth;
			zoneSmooth = zTmp;
		}

		// Adwekcja materiału skalnego ze ścian dolin w dół przepływu -> naturalne moreny boczne i środkowe
		float[] debrisNext = new float[area];
		for (int step = 0; step < DEBRIS_ADVECTION_STEPS; step++) {
			Arrays.fill(debrisNext, 0.0f);
			for (int gz = 1; gz < gridH - 1; gz++) {
				int row = gz * gridW;
				for (int gx = 1; gx < gridW - 1; gx++) {
					int idx = row + gx;
					float deb = debris[idx];
					if (deb <= 0.01f || ice[idx] <= 0.0f) continue;
					float s = surf[idx];
					float sumW = 0.0f;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + DZ8[d] * gridW + DX8[d];
						if (ice[nIdx] <= 0.0f) continue;
						float drop = s - surf[nIdx];
						if (drop > 0.05f) {
							sumW += drop / DIST8[d];
						}
					}
					if (sumW > 1.0e-5f) {
						float move = deb * 0.72f;
						debrisNext[idx] += deb * 0.25f;
						float inv = move / sumW;
						for (int d = 0; d < 8; d++) {
							int nIdx = idx + DZ8[d] * gridW + DX8[d];
							if (ice[nIdx] <= 0.0f) continue;
							float drop = s - surf[nIdx];
							if (drop > 0.05f) {
								debrisNext[nIdx] += (drop / DIST8[d]) * inv;
							}
						}
					} else {
						debrisNext[idx] += deb * 0.90f;
					}
				}
			}
			for (int i = 0; i < area; i++) {
				debris[i] = Math.min(1.0f, Math.max(debrisNext[i], rockDebrisSeed[i]));
			}
		}

		// Pozostaw lądowe czoła lodowców czyste i lodowe (bez kamienistych kopców bruku/żwiru przed czołem)
		byte[] snoutMoraineFull = new byte[area];
		// 11. Wyodrębnienie kompaktowej siatki rdzeń+1 (65x65 Vanilla / 129x129 Lithosphere) i maski aktywnych kafelków Nano
		int storeSide = coreCells + 1;
		int storeArea = storeSide * storeSide;
		float[] outBed = new float[storeArea];
		float[] outIceH = new float[storeArea];
		int surfPadSide = storeSide + 2;
		float[] outSurfPad = new float[surfPadSide * surfPadSide];
		for (int pz = 0; pz < surfPadSide; pz++) {
			int srcRow = (pz + halo - 1) * gridW + (halo - 1);
			int dstRow = pz * surfPadSide;
			for (int px = 0; px < surfPadSide; px++) {
				int fIdx = srcRow + px;
				outSurfPad[dstRow + px] = hydBed[fIdx] + ice[fIdx];
			}
		}
		short[] outLakeW = new short[storeArea];
		short[] outImpoundedW = new short[storeArea];
		byte[] outCalving = new byte[storeArea];
		byte[] outCliffBack = new byte[storeArea];
		short[] outProglacial = new short[storeArea];
		int proglacialPadSide = storeSide + (PROGLACIAL_PAD_CELLS << 1);
		short[] outProglacialPad = new short[proglacialPadSide * proglacialPadSide];
		for (int pz = 0; pz < proglacialPadSide; pz++) {
			int srcRow = (pz + halo - PROGLACIAL_PAD_CELLS) * gridW + (halo - PROGLACIAL_PAD_CELLS);
			System.arraycopy(proglacialFull, srcRow, outProglacialPad, pz * proglacialPadSide, proglacialPadSide);
		}
		byte[] outRockDist = new byte[storeArea];
		byte[] outFlowX = new byte[storeArea];
		byte[] outFlowZ = new byte[storeArea];
		byte[] outZone = new byte[storeArea];
		byte[] outStrain = new byte[storeArea];
		byte[] outMoraine = new byte[storeArea];
		byte[] outSnoutMoraine = new byte[storeArea];
		byte[] outCollisionInt = ENABLE_GLACIER_COLLISIONS ? new byte[storeArea] : null;
		byte[] outCollisionSide = ENABLE_GLACIER_COLLISIONS ? new byte[storeArea] : null;

		int glacierCellCount = 0;
		int firnCellCount = 0;
		int tongueCellCount = 0;
		int calvingCellCount = 0;
		int moraineCellCount = 0;
		int impoundedCellCount = 0;
		int collisionCellCount = 0;
		float maxThick = 0.0f;
		int maxTopY = 0;
		int samplePeakX = 0;
		int samplePeakY = 0;
		int samplePeakZ = 0;
		int sampleCliffX = 0;
		int sampleCliffY = 0;
		int sampleCliffZ = 0;
		float bestCliffH = 0.0f;
		int sampleImpoundX = 0;
		int sampleImpoundY = 0;
		int sampleImpoundZ = 0;
		float bestImpoundDepth = 0.0f;
		int sampleCollisionX = 0;
		int sampleCollisionY = 0;
		int sampleCollisionZ = 0;
		float bestCollisionScore = 0.0f;

		for (int sz = 0; sz < storeSide; sz++) {
			int fullRow = (sz + halo) * gridW + halo;
			int outRow = sz * storeSide;
			int wz = macroMinZ + (sz << CELL_SHIFT);
			for (int sx = 0; sx < storeSide; sx++) {
				int fIdx = fullRow + sx;
				int oIdx = outRow + sx;
				float b = bed[fIdx];
				float h = ice[fIdx];
				short lw = lakeW[fIdx];
				short iw = impoundedWaterFull[fIdx];
				byte cf = calvingFull[fIdx];
				short pd = proglacialFull[fIdx];
				byte zByte = (byte) Math.round(clamp(zoneFull[fIdx], -1.0f, 1.0f) * 100.0f);
				byte sByte = (byte) Math.round(clamp(strainFull[fIdx], 0.0f, 1.0f) * 100.0f);
				byte mByte = (byte) Math.round(clamp(debris[fIdx], 0.0f, 1.0f) * 100.0f);
				byte smByte = snoutMoraineFull[fIdx];
				byte ciByte = collIntFull != null ? (byte) Math.round(clamp(collIntFull[fIdx], 0.0f, 1.0f) * 100.0f) : 0;
				byte csByte = collSideFull != null ? (byte) Math.round(clamp(collSideFull[fIdx], -1.0f, 1.0f) * 100.0f) : 0;

				outBed[oIdx] = b;
				outIceH[oIdx] = h;
				outLakeW[oIdx] = lw;
				outImpoundedW[oIdx] = iw;
				outCalving[oIdx] = cf;
				outCliffBack[oIdx] = cliffBackFull[fIdx];
				outProglacial[oIdx] = pd;
				outRockDist[oIdx] = rockDistFull[fIdx];
				outFlowX[oIdx] = (byte) Math.round(clamp(flowXFull[fIdx], -1.0f, 1.0f) * 127.0f);
				outFlowZ[oIdx] = (byte) Math.round(clamp(flowZFull[fIdx], -1.0f, 1.0f) * 127.0f);
				outZone[oIdx] = zByte;
				outStrain[oIdx] = sByte;
				outMoraine[oIdx] = mByte;
				outSnoutMoraine[oIdx] = smByte;
				if (outCollisionInt != null) {
					outCollisionInt[oIdx] = ciByte;
					outCollisionSide[oIdx] = csByte;
				}

				if (sx < coreCells && sz < coreCells && h > 0.0f) {
					glacierCellCount++;
					if (zByte >= 15) {
						firnCellCount++;
					} else {
						tongueCellCount++;
					}
					int wx = macroMinX + (sx << CELL_SHIFT);
					int topY = Math.round(hydBed[fIdx] + h);
					if (topY > maxTopY) {
						maxTopY = topY;
					}
					if (h > maxThick) {
						maxThick = h;
						samplePeakX = wx;
						samplePeakY = topY;
						samplePeakZ = wz;
					}
					if (cf >= 90) {
						calvingCellCount++;
						float cliffFreeboard = (hydBed[fIdx] + h) - (lw != UNSET_LAKE ? lw : b);
						if (cliffFreeboard > bestCliffH) {
							bestCliffH = cliffFreeboard;
							sampleCliffX = wx;
							sampleCliffY = topY;
							sampleCliffZ = wz;
						}
					}
					if (mByte >= 45 && zByte < 25) {
						moraineCellCount++;
					}
					if (ciByte >= 24 && Math.abs(csByte) <= 25) {
						collisionCellCount++;
						float seamProximity = 1.0f - Math.abs(csByte) * 0.025f;
						float score = ciByte * Math.max(0.25f, seamProximity);
						if (score > bestCollisionScore) {
							bestCollisionScore = score;
							sampleCollisionX = wx;
							sampleCollisionY = topY + 10;
							sampleCollisionZ = wz;
						}
					}
				} else if (sx < coreCells && sz < coreCells && smByte >= 25) {
					moraineCellCount++;
				}
				if (sx < coreCells && sz < coreCells && iw != UNSET_LAKE && h <= 0.0f && b < iw) {
					impoundedCellCount++;
					float depth = iw - b;
					if (depth > bestImpoundDepth) {
						bestImpoundDepth = depth;
						sampleImpoundX = macroMinX + (sx << CELL_SHIFT);
						sampleImpoundY = iw;
						sampleImpoundZ = wz;
					}
				}
			}
		}

		// 14b. Rozwiąż 3D hydrologię glacjalną (rzeki supraglacjalne, englacjalne/innerglacjalne ze studniami moulin,
		//      kanały podglacjalne wg potencjału Shreve'a oraz strumienie proglacjalne z bramy lodowcowej)
		int macroMaxX = macroMinX + profile.macroSize - 1;
		int macroMaxZ = macroMinZ + profile.macroSize - 1;
		GlacialHydrologySystem.GlacialHydrologyData hydrology = (RegionProfile.ENABLE_RIVERS && glacierCellCount > 0)
				? GlacialHydrologySystem.solveOnSiaGrid(
						macroMinX, macroMinZ, macroMaxX, macroMaxZ,
						gridW, halo, seaLevel, isLitho,
						bed, hydBed, ice, lakeW, zoneFull, strainFull
				)
				: GlacialHydrologySystem.GlacialHydrologyData.EMPTY;

		// Oznacz każdy kafelek 64x64 NanoRegion zawierający lód lodowcowy, wodę proglacjalną lub morenę czołową
		boolean[] activeNanos = new boolean[profile.nanosPerMacroCount];
		int cellsPerNano = profile.nanoSize >> CELL_SHIFT; // 64 / 8 = 8 komórek
		boolean anyActiveNano = false;

		for (int nz = 0; nz < profile.nanosPerMacroAxis; nz++) {
			int cz0 = nz * cellsPerNano;
			int cz1 = cz0 + cellsPerNano; // włącznie (+1 wierzchołek dla dwuliniowej krawędzi)
			int nRow = nz << profile.nanosPerMacroShift;
			for (int nx = 0; nx < profile.nanosPerMacroAxis; nx++) {
				int cx0 = nx * cellsPerNano;
				int cx1 = cx0 + cellsPerNano;
				boolean active = false;
				outer:
				for (int sz = cz0; sz <= cz1; sz++) {
					int oRow = sz * storeSide;
					for (int sx = cx0; sx <= cx1; sx++) {
						int oIdx = oRow + sx;
						if (outIceH[oIdx] > 0.0f || outProglacial[oIdx] < UNSET_PROGLACIAL
								|| outSnoutMoraine[oIdx] > 0 || outImpoundedW[oIdx] != UNSET_LAKE) {
							active = true;
							break outer;
						}
					}
				}
				if (active) {
					activeNanos[nRow | nx] = true;
					anyActiveNano = true;
				}
			}
		}
		if (!hydrology.isEmpty()) {
			GlacialHydrologySystem.markActiveNanos(hydrology, macroMinX, macroMinZ, profile, activeNanos);
			anyActiveNano = true;
		}

		if (!anyActiveNano && glacierCellCount == 0 && hydrology.isEmpty()) {
			return EMPTY;
		}

		long postNanos = System.nanoTime() - tPostStart;
		long elapsed = System.nanoTime() - startNanos;
		return new SiaGlacierField(
				macroX, macroZ, profile, seed, coreCells, storeSide,
				outBed, outIceH, surfPadSide, outSurfPad, outLakeW, outImpoundedW, outCalving, outCliffBack, outProglacial, proglacialPadSide, outProglacialPad, outRockDist, outFlowX, outFlowZ,
				outZone, outStrain, outMoraine, outSnoutMoraine,
				outCollisionInt, outCollisionSide,
				activeNanos, hydrology,
				glacierCellCount, firnCellCount, tongueCellCount, calvingCellCount, moraineCellCount, impoundedCellCount, collisionCellCount,
				maxThick, maxTopY,
				samplePeakX, samplePeakY, samplePeakZ,
				sampleCliffX, sampleCliffY, sampleCliffZ,
				sampleImpoundX, sampleImpoundY, sampleImpoundZ,
				sampleCollisionX, sampleCollisionY, sampleCollisionZ,
				elapsed,
				sampleNanos, setupNanos, siaLoopNanos, impoundNanos, postNanos
		);
	}

	/**
	 * Ultraszybkie wstępne sito 2D + zgrubny test biomów na poszerzonym oknie regionu Macro.
	 * Pomija płaskie równiny, oceany, pustynie i niskie obszary umiarkowane w &lt;0,08 ms bez próbkowania 3D.
	 */
	private static boolean passesAlpinePreScreen(
			MegaRegion mega,
			FastHeightSampler heightSampler,
			BiomeResolver biomeResolver,
			int originBlockX,
			int originBlockZ,
			int spanBlocks,
			float minScreenElev,
			boolean isLitho
	) {
		int samples = isLitho ? 24 : 20;
		int step = Math.max(16, spanBlocks / samples);
		int seaLevel = mega.seaLevel;

		for (int wz = originBlockZ; wz <= originBlockZ + spanBlocks; wz += step) {
			int qz = wz >> 2;
			for (int wx = originBlockX; wx <= originBlockX + spanBlocks; wx += step) {
				int prelim = heightSampler.samplePrelimHeight(wx, wz);
				if (prelim < minScreenElev - 14.0f) continue;

				Holder<Biome> biome = biomeResolver.getNoiseBiome(wx >> 2, Math.max(seaLevel, prelim) >> 2, qz);
				Biome bVal = biome.value();
				if (!bVal.hasPrecipitation()) continue;
				if (bVal.getBaseTemperature() > 0.36f) continue;
				if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_DEEP_OCEAN)
						|| biome.is(Biomes.SNOWY_PLAINS) || biome.is(Biomes.ICE_SPIKES)
						|| biome.is(Biomes.STONY_PEAKS)) {
					continue;
				}
				return true;
			}
		}
		return false;
	}

	/**
	 * Wyznacza w rozdzielczości 1 bloku dokładną wysokość lodowca, geometrię klifu cielenia, szczeliny,
	 * moreny oraz proglacjalne góry lodowe i odłamki dla współrzędnych świata {@code (wx, wz)}.
	 */
	public void evaluateColumn(int wx, int wz, ColumnSample out) {
		out.reset();
		if (empty) return;
		if (wx < minBlockX || wx > maxBlockX || wz < minBlockZ || wz > maxBlockZ) return;

		int relX = wx - minBlockX;
		int relZ = wz - minBlockZ;
		int gx = relX >> CELL_SHIFT;
		int gz = relZ >> CELL_SHIFT;
		if (gx < 0 || gx >= coreCells || gz < 0 || gz >= coreCells) return;

		int idx00 = gz * storeSide + gx;
		int idx10 = idx00 + 1;
		int idx01 = idx00 + storeSide;
		int idx11 = idx01 + 1;

		float h00 = iceH[idx00];
		float h10 = iceH[idx10];
		float h01 = iceH[idx01];
		float h11 = iceH[idx11];

		int pd00 = proglacialDist[idx00];
		int pd10 = proglacialDist[idx10];
		int pd01 = proglacialDist[idx01];
		int pd11 = proglacialDist[idx11];

		int sm00 = snoutMoraine[idx00];
		int sm10 = snoutMoraine[idx10];
		int sm01 = snoutMoraine[idx01];
		int sm11 = snoutMoraine[idx11];

		short iw00 = impoundedWaterY != null ? impoundedWaterY[idx00] : UNSET_LAKE;
		short iw10 = impoundedWaterY != null ? impoundedWaterY[idx10] : UNSET_LAKE;
		short iw01 = impoundedWaterY != null ? impoundedWaterY[idx01] : UNSET_LAKE;
		short iw11 = impoundedWaterY != null ? impoundedWaterY[idx11] : UNSET_LAKE;

		boolean anyIceCorner = h00 > 0.0f || h10 > 0.0f || h01 > 0.0f || h11 > 0.0f;
		boolean anyProglacial = pd00 < UNSET_PROGLACIAL || pd10 < UNSET_PROGLACIAL
				|| pd01 < UNSET_PROGLACIAL || pd11 < UNSET_PROGLACIAL;
		boolean anySnoutMoraine = sm00 > 0 || sm10 > 0 || sm01 > 0 || sm11 > 0;
		boolean anyImpounded = iw00 != UNSET_LAKE || iw10 != UNSET_LAKE || iw01 != UNSET_LAKE || iw11 != UNSET_LAKE;
		if (!anyIceCorner && !anyProglacial && !anySnoutMoraine && !anyImpounded) {
			return;
		}

		float fx = (relX & CELL_MASK) * INV_CELL_SIZE;
		float fz = (relZ & CELL_MASK) * INV_CELL_SIZE;
		float w00 = (1.0f - fx) * (1.0f - fz);
		float w10 = fx * (1.0f - fz);
		float w01 = (1.0f - fx) * fz;
		float w11 = fx * fz;

		float bedInterp = bed[idx00] * w00 + bed[idx10] * w10 + bed[idx01] * w01 + bed[idx11] * w11;
		out.bedInterp = bedInterp;

		// Określ przynależność do jeziora oraz poziom lustra wody na podstawie 4 narożników komórki
		short lw00 = lakeWaterY[idx00];
		short lw10 = lakeWaterY[idx10];
		short lw01 = lakeWaterY[idx01];
		short lw11 = lakeWaterY[idx11];
		float hb00 = hydBedAt(bed[idx00], lw00);
		float hb10 = hydBedAt(bed[idx10], lw10);
		float hb01 = hydBedAt(bed[idx01], lw01);
		float hb11 = hydBedAt(bed[idx11], lw11);
		float hydBedInterp = hb00 * w00 + hb10 * w10 + hb01 * w01 + hb11 * w11;
		float s00 = hb00 + h00;
		float s10 = hb10 + h10;
		float s01 = hb01 + h01;
		float s11 = hb11 + h11;

		float lakeWeight = (lw00 != UNSET_LAKE ? w00 : 0.0f)
				+ (lw10 != UNSET_LAKE ? w10 : 0.0f)
				+ (lw01 != UNSET_LAKE ? w01 : 0.0f)
				+ (lw11 != UNSET_LAKE ? w11 : 0.0f);
		int bestLakeW = UNSET_LAKE;
		if (lw00 != UNSET_LAKE && lw00 > bestLakeW) bestLakeW = lw00;
		if (lw10 != UNSET_LAKE && lw10 > bestLakeW) bestLakeW = lw10;
		if (lw01 != UNSET_LAKE && lw01 > bestLakeW) bestLakeW = lw01;
		if (lw11 != UNSET_LAKE && lw11 > bestLakeW) bestLakeW = lw11;
		boolean isOverLake = bestLakeW != UNSET_LAKE && lakeWeight >= 0.30f;
		out.isOverLake = isOverLake;
		out.lakeWaterY = bestLakeW;

		float impWeight = (iw00 != UNSET_LAKE ? w00 : 0.0f)
				+ (iw10 != UNSET_LAKE ? w10 : 0.0f)
				+ (iw01 != UNSET_LAKE ? w01 : 0.0f)
				+ (iw11 != UNSET_LAKE ? w11 : 0.0f);
		int bestImpW = UNSET_LAKE;
		if (iw00 != UNSET_LAKE && iw00 > bestImpW) bestImpW = iw00;
		if (iw10 != UNSET_LAKE && iw10 > bestImpW) bestImpW = iw10;
		if (iw01 != UNSET_LAKE && iw01 > bestImpW) bestImpW = iw01;
		if (iw11 != UNSET_LAKE && iw11 > bestImpW) bestImpW = iw11;
		if (bestImpW != UNSET_LAKE && impWeight >= 0.35f) {
			out.isImpoundedLake = true;
			out.impoundedWaterY = bestImpW;
		}

		// Sprawdź, czy ta komórka obejmuje granicę cielenia między osadzonym lodem a otwartą wodą jeziora
		int cf00 = calvingFactor[idx00];
		int cf10 = calvingFactor[idx10];
		int cf01 = calvingFactor[idx01];
		int cf11 = calvingFactor[idx11];
		boolean hasCalvingCorner = cf00 >= 90 || cf10 >= 90 || cf01 >= 90 || cf11 >= 90;
		boolean hasOpenLakeCorner = (lw00 != UNSET_LAKE && bed[idx00] < lw00 && h00 <= 0.0f)
				|| (lw10 != UNSET_LAKE && bed[idx10] < lw10 && h10 <= 0.0f)
				|| (lw01 != UNSET_LAKE && bed[idx01] < lw01 && h01 <= 0.0f)
				|| (lw11 != UNSET_LAKE && bed[idx11] < lw11 && h11 <= 0.0f);

		// Wygładzony kierunek przepływu dla szczelin, żłobień i warstwowania lodu
		float dirX = (flowDirX[idx00] * w00 + flowDirX[idx10] * w10 + flowDirX[idx01] * w01 + flowDirX[idx11] * w11) / 127.0f;
		float dirZ = (flowDirZ[idx00] * w00 + flowDirZ[idx10] * w10 + flowDirZ[idx01] * w01 + flowDirZ[idx11] * w11) / 127.0f;
		float dirLen = fastHypot(dirX, dirZ);
		if (dirLen > 0.05f) {
			dirX /= dirLen;
			dirZ /= dirLen;
		} else {
			dirX = 1.0f;
			dirZ = 0.0f;
		}

		float rockD = rockDist[idx00] * w00 + rockDist[idx10] * w10 + rockDist[idx01] * w01 + rockDist[idx11] * w11;
		float zoneVal = (zoneIndex[idx00] * w00 + zoneIndex[idx10] * w10 + zoneIndex[idx01] * w01 + zoneIndex[idx11] * w11) * 0.01f;
		float strainVal = (strainIndex[idx00] * w00 + strainIndex[idx10] * w10 + strainIndex[idx01] * w01 + strainIndex[idx11] * w11) * 0.01f;
		float moraineVal = (moraineLoad[idx00] * w00 + moraineLoad[idx10] * w10 + moraineLoad[idx01] * w01 + moraineLoad[idx11] * w11) * 0.01f;
		float snoutVal = (sm00 * w00 + sm10 * w10 + sm01 * w01 + sm11 * w11) * 0.01f;

		out.zoneValue = zoneVal;
		out.strainValue = strainVal;
		out.moraineValue = moraineVal;
		// Niezmiennicza względem translacji faza klifu i pasm (unika koncentrycznych zniekształceń daleko od (0,0))
		float worldWaveA = (float) (wx * 0.19 + wz * 0.13);
		float worldWaveB = (float) (wx * 0.11 - wz * 0.21);
		out.flowPhase = (hydBedInterp + (h00 * w00 + h10 * w10 + h01 * w01 + h11 * w11)) * 1.4f;

		// Przypadek A: Granica czoła cielenia nad jeziorem — ostry, żłobiony pionowy klif 90° opadający do głębokiej wody
		if (hasCalvingCorner && hasOpenLakeCorner && bestLakeW != UNSET_LAKE) {
			float groundedWeight = (h00 > 0.0f ? w00 : 0.0f)
					+ (h10 > 0.0f ? w10 : 0.0f)
					+ (h01 > 0.0f ? w01 : 0.0f)
					+ (h11 > 0.0f ? w11 : 0.0f);
			float groundedSurfSum = (h00 > 0.0f ? s00 * w00 : 0.0f)
					+ (h10 > 0.0f ? s10 * w10 : 0.0f)
					+ (h01 > 0.0f ? s01 * w01 : 0.0f)
					+ (h11 > 0.0f ? s11 * w11 : 0.0f);

			// Łagodne łukowe zaokrąglenia sylwetki ściany + żłobienia seraków + niezmiennicze względem translacji pęknięcia w ścianie
			double arcWave = fastSin(wx * 0.048 + wz * 0.041 + ((worldSeed >>> 5) & 255)) * 0.065
					+ fastCos(wx * 0.037 - wz * 0.052 + ((worldSeed >>> 14) & 255)) * 0.045;
			double fluteWave = fastSin(worldWaveA * 1.35 + ((worldSeed >>> 8) & 255)) * 0.055
					+ fastCos(worldWaveB * 2.15 - ((worldSeed >>> 16) & 255)) * 0.025;
			double wallCrackRidge = sampleVoronoiRidge(wx * (1.0 / 24.0), wz * (1.0 / 24.0), worldSeed ^ 0x51A7C4AC1L);
			double wallCrackGateWave = fastSin(wx * 0.043 - wz * 0.037 + ((worldSeed >>> 21) & 255)) * 0.65
					+ fastCos(wx * 0.029 + wz * 0.049 + ((worldSeed >>> 13) & 255)) * 0.35;
			float wallCrackGate = (float) smoothstep(-0.05, 0.45, wallCrackGateWave);
			float crackNotch = (wallCrackRidge < 0.14 && wallCrackGate > 0.05f)
					? (float) ((1.0 - wallCrackRidge / 0.14) * 0.12 * wallCrackGate)
					: 0.0f;
			float cliffThreshold = 0.45f + (float) (arcWave + fluteWave) + crackNotch;

			if (groundedWeight >= cliffThreshold && groundedWeight > 0.01f) {
				// Hydrostatyczna powierzchnia S liczona tylko z narożników z lodem utrzymuje koronę klifu wysoko aż po samą krawędź
				float sGrounded = groundedSurfSum / groundedWeight;
				float hGrounded = (h00 * w00 + h10 * w10 + h01 * w01 + h11 * w11) / groundedWeight;
				float distIntoCliff = groundedWeight - cliffThreshold;
				boolean isSheerFace = distIntoCliff < 0.17f;
				boolean isFluteRecess = isSheerFace && fluteWave > 0.022;

				float topYFloat = sGrounded;
				if (anyImpounded && topYFloat < bestLakeW + GLACIER_IMPOUND_EDGE_CLEARANCE) {
					topYFloat = bestLakeW + GLACIER_IMPOUND_EDGE_CLEARANCE;
				}

				// Wygaszenie rzeźbienia korony przed tylną granicą komórki 8x8 (groundedWeight -> 1.0),
				// aby między strefą klifu (Przypadek A) a trzonem lodowca (Przypadek C) nie powstawał prosty schodek.
				float borderFade = (float) smoothstep(0.95, 0.72, groundedWeight);

				// Proporcjonalne do wysokości, wyraźne zaokrąglenie górnej korony ściany w dół (~15-20% wysokości ściany):
				// 1) szeroki, ciągły łuk korony przechodzący bezszwowo w Przypadek C (oparty na distBackBroad),
				// 2) ciaśniejsze zawinięcie samego nosa klifu przy krawędzi urwiska (wygaszane przed granicą z Przypadkiem C).
				float availFreeboard = Math.max(0.0f, topYFloat - bestLakeW);
				float safeFloorFreeboard = anyImpounded ? GLACIER_IMPOUND_EDGE_CLEARANCE : 4.0f;
				float wallRefH = Math.max(0.0f, hGrounded - 1.5f);
				float distBackBroad = sampleCliffBackDist(idx00, idx10, idx01, idx11, w00, w10, w01, w11, 0.45f + (float) arcWave);
				float broadCrownDrop = computeCliffCrownBroadDrop(distBackBroad, wallRefH, wx, wz, worldSeed);
				float cliffEdgeT = 0.0f;
				float cliffLipDrop = 0.0f;
				float lipDrop = 0.0f;
				if (distIntoCliff < 0.36f && borderFade > 0.001f && availFreeboard > safeFloorFreeboard + 0.5f) {
					float edgeT = (1.0f - (float) smootherstep(0.0, 0.36, distIntoCliff)) * borderFade;
					float lipMax = Math.min(1.65f, Math.max(0.0f, wallRefH - 3.5f) * 0.055f) * (float) smoothstep(2.5, 5.5, wallRefH);
					cliffEdgeT = edgeT;
					cliffLipDrop = lipMax;
					lipDrop = lipMax * (float) Math.pow(edgeT, 2.35);
					double bevelWave = fastSin(wx * 0.08 + wz * 0.06 + ((worldSeed >>> 11) & 255)) * 0.18 * edgeT * (1.0f - 0.35f * edgeT);
					lipDrop -= (float) bevelWave;
				}
				float totalCrownDrop = broadCrownDrop + lipDrop;
				if (totalCrownDrop > 0.005f && availFreeboard > safeFloorFreeboard) {
					topYFloat = Math.max(bestLakeW + safeFloorFreeboard, topYFloat - totalCrownDrop);
				}

				// Wyraźne pionowe pęknięcie (2..3 bloki szerokości) wcinające się 2..5 bloków w głąb ściany klifu (bez przebijania zapory jeziora)
				boolean isWallCrack = false;
				if (wallCrackRidge < 0.18 && wallCrackGate > 0.15f && distIntoCliff < 0.56f && borderFade > 0.01f) {
					float crackCenter = (float) smoothstep(0.18, 0.02, wallCrackRidge);
					float depthFade = (1.0f - (float) smootherstep(0.06, 0.56, distIntoCliff)) * borderFade;
					float crackStrength = crackCenter * depthFade * wallCrackGate;
					if (crackStrength > 0.18f) {
						float maxCrackCut = Math.max(0.0f, (topYFloat - bestLakeW) - safeFloorFreeboard);
						float cut = Math.min(maxCrackCut, crackStrength * Math.min(2.6f, availFreeboard * 0.24f));
						if (cut > 0.45f) {
							topYFloat -= cut;
							isWallCrack = wallCrackRidge < 0.125 && depthFade * wallCrackGate > 0.45f;
						}
					}
				}

				float cliffOgiveCoord = sGrounded * 0.44f + Math.min(28.0f, rockD) * 0.20f;
				double cliffWarp = fastSin(wx * 0.028 + wz * 0.021 + ((worldSeed >>> 10) & 255)) * 1.15
						+ fastCos(wx * 0.019 - wz * 0.031 + ((worldSeed >>> 18) & 255)) * 0.75;
				float cliffOgiveWave = (float) fastSin(cliffOgiveCoord * 0.34 + cliffWarp);
				out.ogiveWave = cliffOgiveWave;

				double cliffSnowPatch = fastSin(wx * 0.032 + wz * 0.027 + ((worldSeed >>> 22) & 255)) * 0.09
						+ fastCos(wx * 0.017 - wz * 0.023 + ((worldSeed >>> 28) & 255)) * 0.06;
				float cliffSnowSignal = zoneVal + cliffOgiveWave * 0.06f + (float) cliffSnowPatch;
				// Ciągła pokrywa śnieżna korony klifu aż po sam skraj urwiska (bez płaskich wycięć PACKED_ICE na zaśnieżonym lodowcu)
				float cliffSnowCover = isWallCrack ? 0.0f : (float) smoothstep(-0.22, 0.16, cliffSnowSignal);

				// Organiczny mikro-relief ablacyjny na nagim lodzie korony klifu (spójny z Przypadkiem C na tylnej granicy)
				float cliffBareWeight = 1.0f - (float) smoothstep(0.05, 0.45, cliffSnowCover);
				float cliffReliefRamp = (float) smoothstep(0.12, 0.32, distIntoCliff) * borderFade;
				if (cliffBareWeight > 0.01f && !isWallCrack && cliffReliefRamp > 0.01f && hGrounded >= 2.5f) {
					double cWarpX = fastSin(wx * 0.041 - wz * 0.033 + ((worldSeed >>> 5) & 255)) * 4.5;
					double cWarpZ = fastCos(wx * 0.037 + wz * 0.044 + ((worldSeed >>> 15) & 255)) * 4.5;
					double hummock = fastSin((wx + cWarpX) * 0.125 + (wz + cWarpZ) * 0.095 + ((worldSeed >>> 6) & 255)) * 0.38
							+ fastCos((wx + cWarpX) * 0.195 - (wz + cWarpZ) * 0.165 + ((worldSeed >>> 14) & 255)) * 0.24
							+ fastSin(wx * 0.068 - wz * 0.082 + ((worldSeed >>> 24) & 255)) * 0.24;
					float reliefAmp = cliffBareWeight * cliffReliefRamp * (float) smoothstep(2.5, 6.0, hGrounded);
					float candidateTop = topYFloat + (float) hummock * reliefAmp;
					if (candidateTop > bestLakeW + safeFloorFreeboard) {
						topYFloat = candidateTop;
					}
				}

				float freeboard = Math.max(anyImpounded ? GLACIER_IMPOUND_EDGE_CLEARANCE : 8.0f, topYFloat - bestLakeW);

				float distBack = sampleCliffBackDist(idx00, idx10, idx01, idx11, w00, w10, w01, w11, cliffThreshold);
				int keelBotY = computeUnderwaterKeelBottomY(wx, wz, bestLakeW, distBack, worldSeed);

				out.hasIce = true;
				out.isSheerCliff = isSheerFace;
				out.isFluteRecess = isFluteRecess;
				out.isCrevasse = isWallCrack;
				out.snowCover = cliffSnowCover;
				boolean hasSnowLayer = !isWallCrack && cliffSnowCover >= SNOW_LAYER_MIN_COVER;
				out.hasSnowLayer = hasSnowLayer;
				out.hasSnowSurface = !isWallCrack && cliffSnowCover >= SNOW_LAYER_FULL_COVER;
				out.rawThickness = freeboard;
				out.renderThickness = freeboard;
				if (hasSnowLayer) {
					// Płynne wyrównanie wysokości śniegu na granicy z nagim lodem: przy snowCover -> 0.18 średni poziom
					// śniegu pokrywa się dokładnie ze średnią wysokością bloków lodu (topYFloat + 0.5), a w głąb czapy narasta o +0.5b
					float snowRamp = (float) smoothstep(SNOW_LAYER_MIN_COVER, 0.70, cliffSnowCover);
					float snowSurfF = Math.max(bestLakeW + safeFloorFreeboard, topYFloat - 0.50f * (1.0f - snowRamp));
					out.topYFloat = snowSurfF;
					int totalEighths = Math.round(snowSurfF * 8.0f);
					out.iceTopY = Math.floorDiv(totalEighths, 8);
					out.snowCapLayers = totalEighths - out.iceTopY * 8;
					// Niezależna wysokość warstwy lodu (rdzenia pod śniegiem) z własnym zaokrągleniem przy krawędzi klifu
					float baseSnowDepth = isFluteRecess ? 2.0f : (2.0f + (float) smoothstep(SNOW_LAYER_MIN_COVER, 0.90, cliffSnowCover) * 0.85f);
					float snowDepth = Math.max(1.5f, baseSnowDepth * (1.0f - 0.25f * cliffEdgeT * cliffEdgeT));
					float iceBevelDrop = Math.min(0.85f, cliffLipDrop * 0.45f + broadCrownDrop * 0.10f) * cliffEdgeT * cliffEdgeT;
					float minIceCoreY = Math.min(out.iceTopY - 1.0f, bestLakeW + 2.0f);
					float iceCoreF = Math.max(minIceCoreY, snowSurfF - snowDepth - iceBevelDrop);
					out.iceCoreTopYFloat = Math.min(snowSurfF - 1.5f, iceCoreF);
					out.iceCoreTopY = Math.min(out.iceTopY - 1, (int) Math.floor(out.iceCoreTopYFloat));
				} else {
					out.topYFloat = topYFloat;
					out.iceTopY = (int) Math.floor(topYFloat);
					out.snowCapLayers = 0;
					out.iceCoreTopYFloat = topYFloat;
					out.iceCoreTopY = out.iceTopY;
				}
				out.iceBottomY = keelBotY;
				out.wallIntensity = (byte) Math.min(100, Math.max(55, Math.round(freeboard * 3.8f)));
				return;
			} else {
				// Bezpośrednio przed ścianą cielenia: fosa wody roztopowej, kasza lodowa, góry lodowe, odłamki i kry
				// (na suchych skalnych brzegach fiordu, gdzie groundY >= waterLevel, placeInChunk pomija strefę proglacjalną)
				if (bestImpW != UNSET_LAKE) {
					out.isImpoundedLake = true;
					out.impoundedWaterY = bestImpW;
				}
				float cliffWallH = groundedWeight > 0.01f ? (groundedSurfSum / groundedWeight - bestLakeW) : 16.0f;
				float distFront = Math.max(0.5f, (cliffThreshold - groundedWeight) * CELL_SIZE * 1.15f);
				evaluateProglacialWaterColumn(wx, wz, distFront, bestLakeW, bedInterp, Math.max(12.0f, cliffWallH), out);
				return;
			}
		}

		// Przypadek B: Czysta strefa proglacjalna na otwartym jeziorze (góry lodowe, odłamki i kry IceFloePhase do 176 bloków)
		float hRaw = h00 * w00 + h10 * w10 + h01 * w01 + h11 * w11;
		if (!anyIceCorner || (isOverLake && hRaw < 0.85f && anyProglacial)) {
			if (isOverLake && bestLakeW != UNSET_LAKE && anyProglacial) {
				int c00 = Math.min(PROGLACIAL_MAX_BLOCKS + 8, pd00);
				int c10 = Math.min(PROGLACIAL_MAX_BLOCKS + 8, pd10);
				int c01 = Math.min(PROGLACIAL_MAX_BLOCKS + 8, pd01);
				int c11 = Math.min(PROGLACIAL_MAX_BLOCKS + 8, pd11);
				float distFront = c00 * w00 + c10 * w10 + c01 * w01 + c11 * w11;
				if (distFront <= PROGLACIAL_MAX_BLOCKS) {
					evaluateProglacialWaterColumn(wx, wz, Math.max(2.0f, distFront), bestLakeW, bedInterp, 16.0f, out);
				}
			}
			return;
		}

		if (hRaw <= 0.25f) {
			return;
		}

		// Przypadek C: Gładki trzon lodowca i ściśle monotonicznie wygaszane czoło lądowe (bez uwypukleń nad pagórkami)
		boolean allIceCorners = h00 > 0.0f && h10 > 0.0f && h01 > 0.0f && h11 > 0.0f;
		float calvingBlend = (cf00 * w00 + cf10 * w10 + cf01 * w01 + cf11 * w11) * 0.01f;
		float lakeLock = isOverLake ? 1.0f : clamp(calvingBlend * 1.6f, 0.0f, 1.0f);
		float toeFade = (float) Math.pow(smoothstep(0.18, 2.45, hRaw), 0.80);
		float effFactor = toeFade + (1.0f - toeFade) * lakeLock;
		float hRender = hRaw * effFactor;
		out.isSnoutEdge = !allIceCorners && !isOverLake && calvingBlend < 0.25f;

		if (hRender < 0.14f) {
			return;
		}

		// Niezmiennicze względem translacji paraboliczne pasma przepływu (ogiwy) i szwy zbiegu sterowane powierzchnią SIA
		// oraz odległością od skalnych ścian doliny (brak pierścieni koncentrycznych przy dużych współrzędnych świata)
		float surfS = hydBedInterp + hRaw;
		float ogiveCoord = surfS * 0.44f + Math.min(28.0f, rockD) * 0.20f;
		double warp = fastSin(wx * 0.028 + wz * 0.021 + ((worldSeed >>> 10) & 255)) * 1.15
				+ fastCos(wx * 0.019 - wz * 0.031 + ((worldSeed >>> 18) & 255)) * 0.75;
		float ogiveWave = (float) fastSin(ogiveCoord * 0.34 + warp);
		out.ogiveWave = ogiveWave;

		// Górna niecka firnowa pozostaje zaśnieżona, a środkowy/dolny jęzor i zaokrąglone czoło odsłaniają czysty lód
		// Płynne C2 wygaszanie śniegu na cienkim lądowym czole (bez twardego progu binarnego powodującego schodki śnieg/lód)
		float landSnoutMask = isOverLake ? 0.0f : (1.0f - (float) smootherstep(0.08, 0.36, calvingBlend));
		float snoutThinMask = 1.0f - (float) smootherstep(2.6, 7.6, hRaw);
		float snoutZoneMask = 1.0f - (float) smootherstep(-0.08, 0.36, zoneVal);
		float snoutSnowFade = 1.0f - landSnoutMask * snoutThinMask * snoutZoneMask;
		boolean isFirn = zoneVal >= 0.32f && snoutSnowFade > 0.5f;
		out.isFirnField = isFirn;

		// Gładka górna powierzchnia lodowca (bez mikrozmarszczek i schodkowego szumu)
		// Wewnątrz pełnego lodu używamy bezszwowej interpolacji dwusześciennej Catmull-Rom C1 na siatce smoothSurfPad,
		// eliminującej 8-blokowe kanty dwuliniowe i nadającej śniegowi miękką krzywiznę.
		float topYFloat = hydBedInterp + hRender;
		float surfGradX = ((s10 - s00) * (1.0f - fz) + (s11 - s01) * fz) * INV_CELL_SIZE;
		float surfGradZ = ((s01 - s00) * (1.0f - fx) + (s11 - s10) * fx) * INV_CELL_SIZE;
		if (allIceCorners && smoothSurfPad != null && calvingBlend < 0.70f) {
			float minCornerIce = Math.min(Math.min(h00, h10), Math.min(h01, h11));
			float cubicBlend = (float) smoothstep(0.45, 2.40, minCornerIce)
					* (1.0f - (float) smoothstep(0.45, 0.70, calvingBlend));
			if (cubicBlend > 0.001f) {
				float bicubicS = sampleBicubicSurf(gx, gz, fx, fz, s00, s10, s01, s11);
				float targetBicubic = hydBedInterp + (bicubicS - hydBedInterp) * effFactor;
				topYFloat += (targetBicubic - topYFloat) * cubicBlend;
				float bDx = sampleBicubicGradX(gx, gz, fx, fz);
				float bDz = sampleBicubicGradZ(gx, gz, fx, fz);
				surfGradX += (bDx - surfGradX) * cubicBlend;
				surfGradZ += (bDz - surfGradZ) * cubicBlend;
			}
		}

		// Pionowa ściana (klif na klifie) z białego lodu na zderzeniu wyższego i niższego lodowca —
		// geometria wzorowana na klifach cielenia nad jeziorami (łukowa sylwetka, pionowe żłobienia,
		// wcinające się pęknięcia Woronoja i zaokrąglona śnieżna korona), lecz opadająca prosto w niższy lodowiec.
		boolean isThrustCliff = false;
		boolean isThrustPrecipice = false;
		boolean isThrustFlute = false;
		float thrustShoulderSnowFade = 1.0f;
		float collInt = 0.0f;
		float collSide = 0.0f;
		float minSafeCrevY = Math.max(bedInterp + 2.5f,
				bestLakeW != UNSET_LAKE ? bestLakeW + (anyImpounded ? GLACIER_IMPOUND_EDGE_CLEARANCE : 2.5f) : Float.NEGATIVE_INFINITY);
		if (ENABLE_GLACIER_COLLISIONS && collisionIntensity != null && collisionSide != null && calvingBlend < 0.40f && hRender >= 4.0f) {
			float rawCollInt = (collisionIntensity[idx00] * w00 + collisionIntensity[idx10] * w10
					+ collisionIntensity[idx01] * w01 + collisionIntensity[idx11] * w11) * 0.01f;
			collInt = rawCollInt
					* (1.0f - (float) smoothstep(0.10, 0.38, calvingBlend))
					* (float) smoothstep(4.0, 9.5, hRender);
			if (collInt > 0.02f) {
				collSide = (collisionSide[idx00] * w00 + collisionSide[idx10] * w10
						+ collisionSide[idx01] * w01 + collisionSide[idx11] * w11) * 0.01f;

				// Organiczna łukowa sylwetka ściany (~+/-4 bloki w skali R=56b), pionowe żłobienia i pęknięcia Woronoja
				double cArc = fastSin(wx * 0.040 + wz * 0.034 + ((worldSeed >>> 9) & 255)) * 0.058
						+ fastCos(wx * 0.029 - wz * 0.044 + ((worldSeed >>> 19) & 255)) * 0.038;
				double cFlute = fastSin(worldWaveA * 1.75 + ((worldSeed >>> 7) & 255)) * 0.026
						+ fastCos(worldWaveB * 2.95 - ((worldSeed >>> 15) & 255)) * 0.015;
				double cCrackRidge = sampleVoronoiRidge(wx * (1.0 / 26.0), wz * (1.0 / 26.0), worldSeed ^ 0x7C011D51AL);
				double cCrackGateWave = fastSin(wx * 0.041 - wz * 0.035 + ((worldSeed >>> 23) & 255)) * 0.62
						+ fastCos(wx * 0.027 + wz * 0.047 + ((worldSeed >>> 12) & 255)) * 0.38;
				float cCrackGate = (float) smoothstep(-0.08, 0.42, cCrackGateWave);
				float cCrackNotch = (cCrackRidge < 0.14 && cCrackGate > 0.05f)
						? (float) ((1.0 - cCrackRidge / 0.14) * 0.052 * cCrackGate)
						: 0.0f;
				float cliffThreshold = (float) (cArc + cFlute) + cCrackNotch;
				float distIntoCliff = collSide - cliffThreshold;

				// Gładkie (C2 smootherstep) wygaszanie słabych kolizji -> brak losowych szczelin/uskoków na gładkich stokach
				float rawWallH = clamp(6.0f + hRender * 0.28f, 6.5f, 12.5f) * (float) smootherstep(0.14, 0.85, collInt);
				if (rawWallH > 0.05f) {
					// Ostry pionowy uskok 90° na właściwej ścianie; na wygasających końcach (<5,5b) płynnie łagodnieje w stok
					float tipSoft = (float) smootherstep(5.5, 1.0, rawWallH);
					float stepHalfW = 0.008f + tipSoft * 0.075f;
					float cliffRise = (float) smootherstep(-stepHalfW, stepHalfW, distIntoCliff);
					// Długa, jedwabiście gładka tylna rampa C2 (~33 bloki zlewania w skali R=40b -> zero kantu i schodów)
					float backRamp = 1.0f - (float) smootherstep(0.14, 0.96, distIntoCliff);
					float uplift = cliffRise * backRamp * rawWallH;

					boolean isThrustCrack = false;
					if (distIntoCliff >= 0.0f && rawWallH >= 3.5f) {
						// Miękko wyoblona śnieżna korona klifu (~4,5 bloku szerokości z płynnymi warstwami 1/8 śniegu)
						if (distIntoCliff < 0.112f) {
							float edgeT = 1.0f - clamp(distIntoCliff / 0.112f, 0.0f, 1.0f);
							float crownDrop = Math.min(1.8f, rawWallH * 0.16f) * edgeT * edgeT * (1.25f - 0.25f * edgeT);
							double bevelWave = fastSin(wx * 0.08 + wz * 0.06 + ((worldSeed >>> 11) & 255)) * 0.20 * edgeT;
							uplift = Math.max(0.0f, uplift - crownDrop + (float) bevelWave);
						}
						// Pionowe pęknięcia Woronoja wyłącznie w samej ścianie klifu (do ~3,4 bloku w głąb -> brak dziur na płaskiej górze)
						if (cCrackRidge < 0.16 && cCrackGate > 0.18f && distIntoCliff < 0.085f && rawWallH >= 4.5f) {
							float crackCenter = (float) smoothstep(0.16, 0.02, cCrackRidge);
							float depthFade = 1.0f - (float) smoothstep(0.020, 0.085, distIntoCliff);
							float crackStrength = crackCenter * depthFade * cCrackGate;
							if (crackStrength > 0.20f) {
								float cut = crackStrength * Math.min(3.8f, rawWallH * 0.36f);
								if (cut > 0.45f) {
									uplift = Math.max(0.0f, uplift - cut);
									isThrustCrack = cCrackRidge < 0.115 && depthFade * cCrackGate > 0.45f;
								}
							}
						}
					} else if (distIntoCliff < 0.0f && distIntoCliff > -0.14f && rawWallH >= 4.0f) {
						// Szeroki, płynny kołnierz nawianego śniegu (~5,6 bloku) łagodnie osadzający podnóże ściany w niższym lodowcu
						float footT = (float) smootherstep(-0.14, -0.005, distIntoCliff);
						double footWave = 0.72 + 0.28 * fastSin(wx * 0.13 - wz * 0.11 + ((worldSeed >>> 5) & 255));
						uplift += (float) (footT * footWave) * Math.min(1.4f, rawWallH * 0.12f);
					}

					topYFloat += uplift;
					// Materiał jasnej ściany na pasie ~2,7 bloku (pokrywa skośne łuki), ale warstwy 1/8 śniegu
					// są wstrzymane wyłącznie na samej krawędzi urwiska (~1,2 bloku) i w głębokich pęknięciach
					isThrustCliff = rawWallH >= 3.0f && distIntoCliff >= -0.005f && distIntoCliff < 0.062f;
					isThrustPrecipice = rawWallH >= 3.0f && ((distIntoCliff >= -0.005f && distIntoCliff < 0.028f) || isThrustCrack);
					isThrustFlute = isThrustCliff && (cFlute > 0.010 || isThrustCrack);
					if (rawWallH >= 3.0f && distIntoCliff >= 0.0f && distIntoCliff < 0.072f) {
						thrustShoulderSnowFade = (float) smoothstep(0.026, 0.072, distIntoCliff);
					}
				}
			}
		}

		// Wieloskalowe falowanie powierzchni lodowca (kopuły i niecki lodowe + poprzeczne fale ciśnieniowe ogiwów):
		// wspólne i identyczne dla śniegu ORAZ nagiego lodu — obie warstwy wyginają się razem bez skoków wysokości!
		float swellCrestSignal = 0.0f;
		if (hRender >= 2.4f) {
			float swellMask = (float) smootherstep(2.4, 8.0, hRender)
					* (1.0f - (float) smootherstep(0.35, 0.70, calvingBlend));
			if (swellMask > 0.01f) {
				double swWarpX = fastSin(wx * 0.021 + wz * 0.017 + ((worldSeed >>> 4) & 255)) * 9.5
						+ fastCos(wx * 0.013 - wz * 0.025 + ((worldSeed >>> 12) & 255)) * 6.5;
				double swWarpZ = fastCos(wx * 0.019 - wz * 0.022 + ((worldSeed >>> 8) & 255)) * 9.5
						+ fastSin(wx * 0.024 + wz * 0.014 + ((worldSeed >>> 16) & 255)) * 6.5;
				double uwx = wx + swWarpX;
				double uwz = wz + swWarpZ;

				double broadSwell = fastSin(uwx * 0.052 + uwz * 0.039 + ((worldSeed >>> 2) & 255)) * 0.56
						+ fastCos(uwx * 0.033 - uwz * 0.058 + ((worldSeed >>> 14) & 255)) * 0.44;
				double mesoHump = fastSin(uwx * 0.105 - uwz * 0.088 + ((worldSeed >>> 20) & 255)) * 0.58
						+ fastCos(uwx * 0.082 + uwz * 0.118 + ((worldSeed >>> 26) & 255)) * 0.42;
				double swellEnv = 0.58 + 0.62 * (0.5 + 0.5 * fastSin(wx * 0.014 - wz * 0.011 + ((worldSeed >>> 7) & 255)));

				double ogiveEnv = 0.45 + 0.55 * (0.5 + 0.5 * fastSin(wx * 0.019 + wz * 0.015 + ((worldSeed >>> 18) & 255)));
				float ogiveUndul = ogiveWave * (float) ogiveEnv * (0.55f + strainVal * 0.55f);

				float glacialRelief = ((float) ((broadSwell * 1.75 + mesoHump * 0.78) * swellEnv) + ogiveUndul) * swellMask;
				float minSafeReliefY = Math.max(bedInterp + 1.25f,
						bestLakeW != UNSET_LAKE ? bestLakeW + (anyImpounded ? GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f) : Float.NEGATIVE_INFINITY);
				topYFloat = Math.max(minSafeReliefY, topYFloat + glacialRelief);
				swellCrestSignal = (float) (broadSwell * 0.65 + mesoHump * 0.35);
			}
		}

		// Ciągłe, proporcjonalne do wysokości wyoblenie korony lodowca za ścianą cielenia (100% bezszwowe z Przypadkiem A)
		if (hRender > 2.5f && (cliffBackDist[idx00] < 36 || cliffBackDist[idx10] < 36
				|| cliffBackDist[idx01] < 36 || cliffBackDist[idx11] < 36)) {
			double cArcWave = fastSin(wx * 0.048 + wz * 0.041 + ((worldSeed >>> 5) & 255)) * 0.065
					+ fastCos(wx * 0.037 - wz * 0.052 + ((worldSeed >>> 14) & 255)) * 0.045;
			float distBackBroad = sampleCliffBackDist(idx00, idx10, idx01, idx11, w00, w10, w01, w11, 0.45f + (float) cArcWave);
			float broadCrownDrop = computeCliffCrownBroadDrop(distBackBroad, Math.max(0.0f, hRender - 1.5f), wx, wz, worldSeed);
			if (broadCrownDrop > 0.005f) {
				float safeCrownFloor = Math.max(bedInterp + 1.5f,
						bestLakeW != UNSET_LAKE ? bestLakeW + (anyImpounded ? GLACIER_IMPOUND_EDGE_CLEARANCE : 4.0f) : Float.NEGATIVE_INFINITY);
				topYFloat = Math.max(safeCrownFloor, topYFloat - broadCrownDrop);
			}
		}

		// Pęknięcia i szczeliny wcinające się w głąb lodowca z normowaniem odległości w blokach świata (SDF),
		// gwarantującym ciągłą szerokość >= 2 bloków pod każdym kątem (zero 1x1 dziur i pasów poziomicowych).
		boolean isCrevasse = false;
		float crevasseLipFade = 1.0f;
		if (hRender >= 8.0f && !isThrustCliff && topYFloat > minSafeCrevY + 1.0f) {
			float maxSafeCut = Math.min(4.6f, topYFloat - minSafeCrevY);
			float thickScale = (float) smoothstep(8.0, 17.0, hRender);

			// 1. Pęknięcia napięciowe równoległe za ścianą cielenia (do 2 ciągłych pęknięć w odległości ~10,5 i ~22,5 bloku)
			float crackCut = 0.0f;
			if (calvingBlend >= 0.25f) {
				float distBack = sampleCliffBackDist(idx00, idx10, idx01, idx11, w00, w10, w01, w11, 0.45f);
				if (distBack > 4.0f && distBack < 30.0f) {
					double backWarp = fastSin(wx * 0.045 + wz * 0.039 + ((worldSeed >>> 7) & 255)) * 1.8
							+ fastCos(wx * 0.031 - wz * 0.048 + ((worldSeed >>> 17) & 255)) * 1.1;
					float uBack = distBack + (float) backWarp;
					float d1 = Math.abs(uBack - 10.5f);
					float d2 = Math.abs(uBack - 22.5f);
					float bDist = Math.min(d1, d2);
					int slotId = d1 <= d2 ? 1 : 2;
					if (bDist < 2.75f) {
						long bHash = mix64(worldSeed ^ (slotId * 0x517CC1B727220A95L));
						double bAlong1 = fastSin(wx * 0.048 + wz * 0.042 + (bHash & 1023L) * 0.01);
						double bAlong2 = fastCos(wx * 0.029 - wz * 0.053 + ((bHash >>> 12) & 1023L) * 0.01);
						float bLenEnv = (float) smoothstep(0.18, 0.65, bAlong1 * 0.62 + bAlong2 * 0.38);
						float bCalvEnv = (float) smoothstep(0.25, 0.60, calvingBlend);
						float bStrength = bLenEnv * bCalvEnv * (0.65f + 0.35f * thickScale);
						if (bStrength > 0.30f) {
							float bRamp = (float) smootherstep(0.30, 0.56, bStrength);
							float lipT = (float) smoothstep(2.75, 1.15, bDist);
							float coreT = (float) smoothstep(1.30, 0.55, bDist);
							float cut = (lipT * 1.0f + coreT * 3.4f) * bStrength * bRamp;
							crackCut = Math.max(crackCut, cut);
							crevasseLipFade = Math.min(crevasseLipFade, 1.0f - lipT * 0.28f * bStrength * bRamp);
							if (bStrength >= 0.48f && bDist <= 1.15f) {
								isCrevasse = true;
							}
						}
					}
				}
			}

			// 2. Skupiska poprzecznych szczelin w strefach realnych naprężeń i załamań spadku (z normowaniem szerokości w blokach)
			if (strainVal >= 0.28f) {
				float slopeMag = fastHypot(surfGradX, surfGradZ);
				if (slopeMag >= 0.18f) {
					double a1 = wx * 0.028 + wz * 0.021 + ((worldSeed >>> 10) & 255);
					double a2 = wx * 0.019 - wz * 0.031 + ((worldSeed >>> 18) & 255);
					double dwDx = fastCos(a1) * (1.15 * 0.028) - fastSin(a2) * (0.75 * 0.019);
					double dwDz = fastCos(a1) * (1.15 * 0.021) + fastSin(a2) * (0.75 * 0.031);
					double phi = topYFloat * 0.22 + warp * 0.55 + ((worldSeed >>> 12) & 255);
					double dPhiDx = surfGradX * 0.22 + dwDx * 0.55;
					double dPhiDz = surfGradZ * 0.22 + dwDz * 0.55;
					double gradMag = fastHypot(dPhiDx, dPhiDz);
					if (gradMag >= 0.045) {
						double halfSpacing = (Math.PI * 0.5) / gradMag;
						if (halfSpacing >= 5.0) {
							long crevId = Math.round(phi / Math.PI);
							double phaseDist = Math.abs(phi - crevId * Math.PI);
							float distBlocks = (float) (phaseDist / gradMag);
							if (distBlocks < 2.75f) {
								long cHash = mix64(worldSeed ^ (crevId * 0x9E3779B97F4A7C15L));
								double cAlong1 = fastSin(wx * 0.045 - wz * 0.039 + (cHash & 1023L) * 0.01);
								double cAlong2 = fastCos(wx * 0.027 + wz * 0.051 + ((cHash >>> 12) & 1023L) * 0.01);
								float lenEnv = (float) smoothstep(0.24, 0.72, cAlong1 * 0.62 + cAlong2 * 0.38);
								float strainEnv = (float) smoothstep(0.28, 0.58, strainVal);
								float slopeEnv = (float) smoothstep(0.18, 0.30, slopeMag);
								float spacingEnv = (float) smoothstep(5.0, 8.5, halfSpacing);
								float strength = lenEnv * strainEnv * slopeEnv * spacingEnv * thickScale;
								if (strength > 0.04f) {
									float lipT = (float) smoothstep(2.75, 1.10, distBlocks);
									float coreT = (float) smoothstep(1.25, 0.55, distBlocks);
									float cut = (lipT * 1.0f + coreT * 3.4f) * strength;
									crackCut = Math.max(crackCut, cut);
									crevasseLipFade = Math.min(crevasseLipFade, 1.0f - lipT * 0.28f * strength);
									if (strength >= 0.52f && distBlocks <= 1.10f) {
										isCrevasse = true;
									}
								}
							}
						}
					}
				}
			}

			if (crackCut > 0.01f) {
				topYFloat -= Math.min(maxSafeCut, crackCut);
			}
		}

		// Ciągła maska pokrywy śnieżnej z szerokim, nawiewowym pasem przejścia i wiatrowym wywiewaniem śniegu z wypukłych grzbietów
		double spWarpX = fastSin(wx * 0.027 - wz * 0.021 + ((worldSeed >>> 17) & 255)) * 7.5;
		double spWarpZ = fastCos(wx * 0.023 + wz * 0.029 + ((worldSeed >>> 25) & 255)) * 7.5;
		double snowPatch = fastSin((wx + spWarpX) * 0.044 + (wz + spWarpZ) * 0.036 + ((worldSeed >>> 22) & 255)) * 0.14
				+ fastCos((wx + spWarpX) * 0.024 - (wz + spWarpZ) * 0.031 + ((worldSeed >>> 28) & 255)) * 0.10
				+ fastSin(wx * 0.092 - wz * 0.078 + ((worldSeed >>> 9) & 255)) * 0.05;
		float snowSignal = zoneVal
				+ ogiveWave * 0.10f
				- swellCrestSignal * 0.14f
				- strainVal * 0.14f
				+ (float) snowPatch;
		float snowCover = (isCrevasse || isThrustPrecipice) ? 0.0f
				: (float) smoothstep(-0.22, 0.16, snowSignal) * crevasseLipFade * thrustShoulderSnowFade * snoutSnowFade;
		boolean hasSnowLayer = !isCrevasse && !isThrustPrecipice && snowCover >= SNOW_LAYER_MIN_COVER;
		boolean hasSurfaceSnow = !isCrevasse && !isThrustPrecipice && snowCover >= SNOW_LAYER_FULL_COVER;
		out.snowCover = snowCover;
		out.hasSnowLayer = hasSnowLayer;
		out.hasSnowSurface = hasSurfaceSnow;

		// Zapamiętaj bazową wysokość rdzenia lodu PRZED dodaniem zasp śnieżnych (zaspy należą wyłącznie do warstwy śniegu)
		float iceSurfaceBaseY = topYFloat;

		// Wyraziste, wyśrodkowane wokół 0 zaspy śnieżne, niecki wywiewania i sastrugi na zaśnieżonej powierzchni:
		// brak dodatniego przesunięcia poziomu względem nagiego lodu + gładkie wygaszanie C2 na granicy śnieg/lód.
		if (hasSurfaceSnow && !isCrevasse && !isThrustCliff && calvingBlend < 0.55f && hRender >= 2.4f) {
			float slopeMagDrift = fastHypot(surfGradX, surfGradZ);
			float flatMask = 1.0f - (float) smoothstep(0.42, 0.82, slopeMagDrift);
			float driftAmp = flatMask
					* (float) smootherstep(0.45, 0.96, snowCover)
					* crevasseLipFade
					* (float) smootherstep(2.4, 6.5, hRender)
					* (1.0f - (float) smoothstep(0.25, 0.55, calvingBlend));
			if (driftAmp > 0.01f) {
				double alongW = wx * windX + wz * windZ;
				double acrossW = -wx * windZ + wz * windX;

				double driftCluster = 0.5 + 0.5 * fastSin(alongW * 0.020 + fastSin(acrossW * 0.026 + ((worldSeed >>> 11) & 255)) * 1.35 + ((worldSeed >>> 3) & 255));
				double crossBank = 0.5 + 0.5 * fastCos(acrossW * 0.032 + fastSin(alongW * 0.018) * 1.10 + ((worldSeed >>> 21) & 255));
				float clusterMask = (float) smoothstep(0.16, 0.74, driftCluster * 0.58 + crossBank * 0.42);

				// Duże, łukowate wydmy i wały nawiewowe z wyraźnym profilem nawietrzny/zawietrzny oraz nieckami wywiewania
				double dunePhase = alongW * 0.082 + fastSin(acrossW * 0.044 + ((worldSeed >>> 13) & 255)) * 1.80 + ((worldSeed >>> 25) & 255);
				double duneSkew = 0.5 + 0.5 * fastSin(dunePhase + 0.62 * fastSin(dunePhase));
				double duneShape = Math.pow(duneSkew, 1.28);
				double troughShape = Math.pow(1.0 - duneSkew, 1.65);
				double lobeMask = 0.5 + 0.5 * fastSin(acrossW * 0.058 - alongW * 0.016 + ((worldSeed >>> 29) & 255));
				float bigDrift = (float) (duneShape * (0.58 + 0.42 * lobeMask) * clusterMask);
				float scourTrough = (float) (troughShape * (0.50 + 0.50 * (1.0 - lobeMask)) * clusterMask);

				// Wyraźne, podłużne grzbiety sastrugów wiatrowych (długość fali ~16-20b -> zachowują ostrość po wygładzaniu warstw)
				double sastrugiPatch = 0.35 + 0.65 * (0.5 + 0.5 * fastCos(acrossW * 0.041 + alongW * 0.025 + ((worldSeed >>> 16) & 255)));
				double sastrugiPhase = alongW * 0.175 + fastSin(acrossW * 0.095 + ((worldSeed >>> 8) & 255)) * 1.25;
				double sastrugiWave = 0.5 + 0.5 * fastSin(sastrugiPhase + 0.55 * fastSin(sastrugiPhase));
				float fineSastrugi = (float) ((sastrugiWave * sastrugiWave - 0.32) * sastrugiPatch) * 0.85f;

				float wallShelter = (float) (smoothstep(4.0, 12.0, rockD) * (1.0 - smoothstep(20.0, 40.0, rockD)));
				float driftDelta = (bigDrift * (1.80f + wallShelter * 0.95f) - scourTrough * 1.25f + fineSastrugi) * driftAmp;
				float minSafeDriftY = Math.max(bedInterp + 1.25f,
						bestLakeW != UNSET_LAKE ? bestLakeW + (anyImpounded ? GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f) : Float.NEGATIVE_INFINITY);
				topYFloat = Math.max(minSafeDriftY, topYFloat + driftDelta);
			}
		}

		// Subtelny organiczny mikro-relief ablacyjny na nagim lodzie (dodany NA wspólne falowanie glacialRelief,
		// dzięki czemu nagi lód wygina się płynnie razem ze śniegiem bez skoków i schodów na granicy)
		float bareWeight = 1.0f - (float) smootherstep(0.05, 0.45, snowCover);
		if (bareWeight > 0.01f && !isCrevasse && !isThrustCliff && hRender >= 2.5f) {
			double bWarpX = fastSin(wx * 0.041 - wz * 0.033 + ((worldSeed >>> 5) & 255)) * 4.5;
			double bWarpZ = fastCos(wx * 0.037 + wz * 0.044 + ((worldSeed >>> 15) & 255)) * 4.5;
			double hummock = fastSin((wx + bWarpX) * 0.125 + (wz + bWarpZ) * 0.095 + ((worldSeed >>> 6) & 255)) * 0.38
					+ fastCos((wx + bWarpX) * 0.195 - (wz + bWarpZ) * 0.165 + ((worldSeed >>> 14) & 255)) * 0.24
					+ fastSin(wx * 0.068 - wz * 0.082 + ((worldSeed >>> 24) & 255)) * 0.24;
			float reliefAmp = bareWeight * (float) smootherstep(2.5, 6.5, hRender);
			float minSafeBareY = Math.max(bedInterp + 1.25f,
					bestLakeW != UNSET_LAKE ? bestLakeW + (anyImpounded ? GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f) : Float.NEGATIVE_INFINITY);
			topYFloat = Math.max(minSafeBareY, topYFloat + (float) hummock * reliefAmp);
			iceSurfaceBaseY = Math.max(minSafeBareY, iceSurfaceBaseY + (float) hummock * reliefAmp);
		}
		int topY;
		int snowLayers;
		float iceCoreTopYFloat;
		int iceCoreTopY;
		if (hasSnowLayer) {
			// Wycentrowane przejście śnieg/lód: przy brzegu śniegu (snowCover -> 0.18) śnieg zrównuje się średnio
			// z poziomem bloków nagiego lodu (topYFloat + 0.5) i zachowuje pełne warstwy 1..7 w całym pasie przejścia
			float snowRamp = (float) smoothstep(SNOW_LAYER_MIN_COVER, 0.70, snowCover);
			float minSafeSnowY = Math.max(bedInterp + 1.0f,
					bestLakeW != UNSET_LAKE ? bestLakeW + (anyImpounded ? GLACIER_IMPOUND_EDGE_CLEARANCE : 2.0f) : Float.NEGATIVE_INFINITY);
			topYFloat = Math.max(minSafeSnowY, topYFloat - 0.50f * (1.0f - snowRamp));
			int totalEighths = Math.round(topYFloat * 8.0f);
			topY = Math.floorDiv(totalEighths, 8);
			snowLayers = totalEighths - topY * 8;

			// Niezależna górna powierzchnia warstwy lodu (min. 2 bloki SNOW_BLOCK zapasu dla gładkiego wyrównania brzegu śniegu)
			float baseSnowDepth = 2.0f + (zoneVal >= 0.32f ? 0.50f : 0.0f)
					+ (float) smoothstep(SNOW_LAYER_MIN_COVER, 0.96, snowCover) * 0.50f;
			float rawIceF = Math.min(topYFloat - 2.0f, iceSurfaceBaseY - baseSnowDepth);
			float minIceF = Math.min(topY - 1.0f, bedInterp - 1.0f);
			iceCoreTopYFloat = Math.max(minIceF, rawIceF);
			iceCoreTopY = Math.min(topY - 1, (int) Math.floor(iceCoreTopYFloat));
		} else {
			topY = (int) Math.floor(topYFloat);
			snowLayers = 0;
			iceCoreTopYFloat = topYFloat;
			iceCoreTopY = topY;
		}

		int iceBottomY = (int) Math.floor(bedInterp) - 1;
		if (isOverLake && bestLakeW != UNSET_LAKE) {
			float distBack = sampleCliffBackDist(idx00, idx10, idx01, idx11, w00, w10, w01, w11, 0.45f);
			int keelBotY = computeUnderwaterKeelBottomY(wx, wz, bestLakeW, distBack, worldSeed);
			if (keelBotY > iceBottomY) {
				iceBottomY = keelBotY;
			}
		}

		out.hasIce = true;
		out.isSheerCliff = false;
		out.isThrustCliff = isThrustCliff;
		out.isFluteRecess = isThrustFlute;
		out.isCrevasse = isCrevasse;
		out.isBergschrund = false;
		out.isIcefall = false;
		out.isMeltChannel = false;
		out.isMoraineStreak = false;
		out.rawThickness = hRaw;
		out.renderThickness = hRender;
		out.topYFloat = topYFloat;
		out.iceTopY = topY;
		out.iceCoreTopYFloat = iceCoreTopYFloat;
		out.iceCoreTopY = iceCoreTopY;
		out.iceBottomY = iceBottomY;
		out.snowCapLayers = snowLayers;
		out.wallIntensity = (byte) Math.min(95, Math.max(8, Math.round(hRender * 3.0f)));
	}

	/**
	 * Wyznacza detale kolumny wody w strefie proglacjalnej przed klifem cielenia: kaszę lodową u stóp ściany,
	 * rzeźbione góry lodowe, świeżo odłamane growlery oraz zarodki wielokątnych kier dla {@link IceFloePhase}.
	 */
	private void evaluateProglacialWaterColumn(
			int wx,
			int wz,
			float distInFront,
			int waterLevel,
			float bedInterp,
			float cliffScale,
			ColumnSample out
	) {
		out.isProglacialZone = true;
		out.proglacialDist = distInFront;
		out.lakeWaterY = waterLevel;
		float waterDepth = waterLevel - bedInterp;

		// 1. Pas białej kaszy lodowej (brash ice) przylegający do linii wody u samej podstawy klifu (0..6,5 bloku)
		if (distInFront <= 6.5f) {
			double brashEdge = 3.0 + Math.sin(wx * 0.14 - wz * 0.11 + ((worldSeed >>> 4) & 255)) * 2.0
					+ Math.cos(wx * 0.27 + wz * 0.23) * 1.2;
			if (distInFront <= brashEdge) {
				double n = sampleVoronoiRidge(wx * 0.34, wz * 0.34, worldSeed ^ 0xB4A5L);
				if (n > (distInFront / Math.max(1.0, brashEdge)) * 0.52) {
					out.isBrashApron = true;
				}
			}
		}

		// 2. Wyrzeźbione oderwane góry lodowe ze zwężającymi się podwodnymi kilami z niebieskiego lodu (4,5..68 bloków)
		if (distInFront >= 4.5f && distInFront <= 68.0f && waterDepth >= 3.2f) {
			sampleCalvedIceberg(wx, wz, worldSeed ^ 0x1CEBE46L, distInFront, Math.min(28.0f, Math.max(10.0f, cliffScale)), waterLevel, bedInterp, out);
		}

		// 3. Mniejsze, świeżo odłamane bryły lodu (growlery) w pobliżu klifu (2,0..30 bloków)
		if (!out.isIceberg && distInFront >= 2.0f && distInFront <= 30.0f && waterDepth >= 1.8f) {
			sampleFloatingGrowlers(wx, wz, worldSeed ^ 0x6401E4L, distInFront, waterLevel, bedInterp, out);
		}

		// 4. Całopłytowe dryfujące kry IceFloePhase rozchodzące się po otwartym jeziorze (6,5..172 bloków):
		//    odległość i smugi dryfu oceniane są w środku każdego wielokąta Woronoja, dzięki czemu całe zaśnieżone
		//    płyty kry z podwodnymi kilami powstają w całości i stopniowo rozpraszają się w głąb jeziora.
		if (!out.isIceberg && !out.isGrowler && distInFront >= 6.5f && distInFront <= 172.0f && waterDepth >= 2.6f) {
			IceFloePhase.FloePlateSample plate = out.floeScratch;
			IceFloePhase.sampleFloePlate(wx, wz, worldSeed, plate);
			// Zostaw otwartą wodę w szczelinach między wielokątami (>= 0.092), by kry pozostały wyraźnymi wyspami lodu
			if (plate.edgeDist >= 0.092) {
				float plateDist = sampleProglacialDistPadded(plate.cellCenterX, plate.cellCenterZ, distInFront);
				if (plateDist >= 6.0f && plateDist <= 172.0f) {
					double streamer = 0.5
							+ 0.30 * Math.sin(plate.cellCenterX * 0.021 + plate.cellCenterZ * 0.016 + ((worldSeed >>> 6) & 255))
							+ 0.20 * Math.cos(plate.cellCenterX * 0.014 - plate.cellCenterZ * 0.024 + ((worldSeed >>> 14) & 255));
					double distKeep = 1.0 - smoothstep(42.0, 168.0, plateDist);
					float keepProb = clamp((float) (distKeep * (0.76 + 0.38 * streamer)), 0.0f, 0.95f);
					double plateRoll = ((mix64(plate.cellHash ^ 0x51AF10EL) >>> 16) & 0xFFFFL) / 65536.0;
					if (plateRoll < keepProb) {
						out.seedFloeIce = true;
					}
				}
			}
		}
	}

	/**
	 * Umieszcza rozwiązane pole lodowca SIA oraz detale strefy proglacjalnej w pojedynczym chunku 16x16,
	 * stosując płynne 6-8-blokowe maskowanie obwiedni {@link StructureStart}, dzięki czemu lodowce omijają
	 * wioski i struktury powierzchniowe zamiast zasypywać budynki.
	 */
	public boolean placeInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkX,
			int chunkZ,
			BlockPos.MutableBlockPos mutablePos
	) {
		if (empty) return false;
		int chunkMinX = chunkX << 4;
		int chunkMinZ = chunkZ << 4;
		if (chunkMinX + 15 < minBlockX || chunkMinX > maxBlockX
				|| chunkMinZ + 15 < minBlockZ || chunkMinZ > maxBlockZ) {
			return false;
		}

		// Szybkie sprawdzenie, czy którykolwiek wierzchołek SIA pokrywający ten chunk ma lód lub strefę proglacjalną
		int gx0 = Math.max(0, (chunkMinX - minBlockX) >> CELL_SHIFT);
		int gx1 = Math.min(storeSide - 1, ((chunkMinX + 15 - minBlockX) >> CELL_SHIFT) + 1);
		int gz0 = Math.max(0, (chunkMinZ - minBlockZ) >> CELL_SHIFT);
		int gz1 = Math.min(storeSide - 1, ((chunkMinZ + 15 - minBlockZ) >> CELL_SHIFT) + 1);
		boolean chunkHasAny = false;
		scan:
		for (int sz = gz0; sz <= gz1; sz++) {
			int row = sz * storeSide;
			for (int sx = gx0; sx <= gx1; sx++) {
				int oIdx = row + sx;
				if (iceH[oIdx] > 0.0f || proglacialDist[oIdx] < UNSET_PROGLACIAL
						|| snoutMoraine[oIdx] > 0
						|| (impoundedWaterY != null && impoundedWaterY[oIdx] != UNSET_LAKE)) {
					chunkHasAny = true;
					break scan;
				}
			}
		}
		if (!chunkHasAny) {
			boolean chunkHasHydro = false;
			if (!hydrology.isEmpty()) {
				for (int hi = 0; hi < hydrology.conduits.length; hi++) {
					if (hydrology.conduits[hi].intersectsChunk(chunkMinX, chunkMinZ)) {
						chunkHasHydro = true;
						break;
					}
				}
			}
			if (!chunkHasHydro) {
				return false;
			}
		}

		// Zbierz obwiednie chronionych elementów struktur powierzchniowych w promieniu +/- 8 bloków od chunka
		List<BoundingBox> structureBoxes = collectNearbyStructureBoxes(level, chunkX, chunkZ, chunkMinX, chunkMinZ);

		Registry<Biome> biomeRegistry = level.registryAccess().lookupOrThrow(Registries.BIOME);
		Holder.Reference<Biome> glacierBiome = biomeRegistry.getOrThrow(Biomes.FROZEN_PEAKS);
		Holder.Reference<Biome> lagoonBiome = biomeRegistry.getOrThrow(Biomes.COLD_OCEAN);
		long[] writtenBiomeQuarts = new long[sections.length];

		ColumnSample sample = new ColumnSample();
		boolean placedAny = false;

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				evaluateColumn(wx, wz, sample);
				if (!sample.hasIce && !sample.isImpoundedLake && !sample.isProglacialZone
						&& !sample.isTerminalMoraine && !sample.isOutwashGravel) {
					continue;
				}

				int topWS = wsHeightmap.getFirstAvailable(lx, lz);
				int groundY = findSolidGroundY(sections, minSectionY, minY, lx, lz, topWS);
				int bz = lz >> 2;

				// Zastosuj płynne wygaszanie grubości lodu wokół wiosek i struktur powierzchniowych (2..16 bloków)
				float structMask = 1.0f;
				if (structureBoxes != null && !structureBoxes.isEmpty()) {
					float localThick = sample.hasIce ? sample.renderThickness : 4.0f;
					structMask = computeStructureMask(structureBoxes, wx, wz, Math.min(groundY, (int) sample.bedInterp), localThick);
					if (structMask < 0.05f) {
						continue;
					}
				}

				if (sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
					float hRender = sample.renderThickness * structMask;
					if (hRender < 0.14f) {
						continue;
					}

					// Tylko na zewnętrznej, wygaszanej krawędzi lądowego czoła (< 1,8 bloku) płynnie dopasuj się do groundY;
					// wewnątrz trzonu lodowca trzymaj się gładkiej powierzchni SIA S, aby nierówności gruntu nie przebijały.
					float topYFloat;
					if (sample.isSnoutEdge && !sample.isSheerCliff && !sample.isOverLake && sample.lakeWaterY == UNSET_LAKE && hRender < 1.8f) {
						float blend = (float) smoothstep(0.0, 1.8, hRender);
						float baseY = groundY + (sample.bedInterp - groundY) * blend;
						topYFloat = baseY + hRender;
					} else if (structMask < 0.999f) {
						// Łagodne obniżanie krawędzi lodowca ku groundY w sąsiedztwie struktur i wiosek
						float baseY = sample.isOverLake
								? hydBedAt(sample.bedInterp, (short) sample.lakeWaterY)
								: (groundY + (sample.bedInterp - groundY) * structMask);
						topYFloat = baseY + hRender;
					} else {
						topYFloat = sample.topYFloat;
					}

					boolean suppressSnow = (sample.isThrustCliff && !sample.hasSnowSurface) || sample.isCrevasse || sample.isMoraineStreak
							|| sample.isMeltChannel || sample.isIcefall;
					boolean hasSnowLayer = !suppressSnow && sample.hasSnowLayer;
					int topY;
					int snowLayers;
					if (hasSnowLayer) {
						int totalEighths = Math.round(topYFloat * 8.0f);
						topY = Math.min(maxY - 3, Math.floorDiv(totalEighths, 8));
						snowLayers = totalEighths - Math.floorDiv(totalEighths, 8) * 8;
					} else {
						topY = Math.min(maxY - 3, (int) Math.floor(topYFloat));
						snowLayers = 0;
					}

					// Naturalne iglice skalne (nunataki) wystające ponad powierzchnię lodowca wynurzają się z dokładnością do 1 bloku
					if (topY < groundY || (topY == groundY && snowLayers <= 0)) {
						if (!sample.isOverLake && hRender >= 0.35f && groundY - topY <= 4) {
							// Usuń odsłoniętą ziemię na brzegach nunataków i cienkich krawędziach, by z lodu nie wyrastały pojedyncze drzewa
							for (int dy = Math.max(minY + 1, groundY - 1); dy <= groundY; dy++) {
								BlockState gs = getBlockFast(sections, minSectionY, lx, dy, lz);
								if (isSoilOrGrass(gs)) {
									mutablePos.set(wx, dy, wz);
									BlockState seal = topY == groundY
											? (hasSnowLayer ? SNOW_BLOCK_STATE : PACKED_ICE_STATE)
											: STONE_STATE;
									chunk.setBlockState(mutablePos, seal, 2);
									placedAny = true;
								}
							}
							// Przemaluj również cienkie pagórki śniegu (np. w biomie GROVE) na FROZEN_PEAKS, by pojedyncze świerki nie wyrastały z lodowca
							setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, topY - 8), bz, glacierBiome);
							placedAny = true;
						}
						continue;
					}

					int waterLevel = sample.lakeWaterY != UNSET_LAKE ? sample.lakeWaterY : Integer.MIN_VALUE;
					boolean overWaterBasin = sample.isOverLake && waterLevel != Integer.MIN_VALUE && groundY < waterLevel;
					boolean nearLakeShore = waterLevel != Integer.MIN_VALUE
							&& (sample.isSheerCliff || sample.isOverLake || Math.abs(groundY - waterLevel) <= 2);
					int bottomY;
					if (overWaterBasin) {
						// Głęboki, łagodnie nachylony podwodny kil lodowca schodzący płynnie w stronę dna jeziora
						// (brak sztucznych pionowych podwodnych ścian 90°)
						int seabedY = Math.max(minY + 3, Math.min(groundY + 1, waterLevel - 2));
						bottomY = sample.iceBottomY > seabedY
								? Math.min(waterLevel - 2, sample.iceBottomY)
								: seabedY;
					} else if (nearLakeShore && groundY <= waterLevel + 3) {
						// Całkowicie zakryj brzegową trawę i ziemię pod nadjeziornymi klifami lodowca (bez zielonego paska)
						bottomY = Math.max(minY + 3, Math.min(groundY - 1, waterLevel - 2));
					} else {
						// Suchy ląd: osadź solidnie na groundY, ograniczając wnikanie w głębokie wloty jaskiń
						int caveFloorLimit = (int) Math.floor(sample.bedInterp) - 12;
						bottomY = Math.max(minY + 3, Math.max(groundY + 1, caveFloorLimit));
						if (sample.isSheerCliff) {
							bottomY = Math.max(minY + 3, bottomY - 1);
						}
					}

					// Cienkie wygaszanie krawędzi czoła wyłącznie warstwami śniegu (topY == groundY z 1..7 warstwami)
					if (topY == groundY) {
						if (snowLayers > 0 && topY + 1 < maxY) {
							if (topWS > topY) {
								clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, topY, mutablePos);
							}
							// Zastąp ziemię/trawę pod cienką krawędzią lodowca, by drzewa z grove/tajgi nie rosły na szyi lodowca
							BlockState baseGround = getBlockFast(sections, minSectionY, lx, topY, lz);
							mutablePos.set(wx, topY, wz);
							if (baseGround.is(BlockTags.DIRT) || baseGround.is(Blocks.PACKED_ICE)
									|| baseGround.is(Blocks.ICE) || baseGround.is(Blocks.POWDER_SNOW)
									|| (baseGround.isSolidRender() && !canSupportSnowLayer(chunk, mutablePos, baseGround))) {
								chunk.setBlockState(mutablePos, SNOW_BLOCK_STATE, 2);
								baseGround = SNOW_BLOCK_STATE;
							}
							if (canSupportSnowLayer(chunk, mutablePos, baseGround)) {
								mutablePos.set(wx, topY + 1, wz);
								chunk.setBlockState(mutablePos, SNOW_LAYERS[snowLayers], 2);
							}
							setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, topY - 8), bz, glacierBiome);
							placedAny = true;
						}
						continue;
					}

					if (topY < bottomY) {
						continue;
					}

					if (topWS > topY) {
						clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, topY, mutablePos);
					}

					int refBase = overWaterBasin ? waterLevel : bottomY;
					int iceCoreTop;
					if (!hasSnowLayer) {
						iceCoreTop = topY;
					} else if (structMask < 0.999f || (sample.isSnoutEdge && !sample.isSheerCliff
							&& !sample.isOverLake && sample.lakeWaterY == UNSET_LAKE && hRender < 1.8f)) {
						float snowDepth = Math.max(1.0f, sample.topYFloat - sample.iceCoreTopYFloat);
						float scaledDepth = Math.max(1.0f, snowDepth * Math.min(1.0f, structMask));
						iceCoreTop = Math.min(topY - 1, (int) Math.floor(topYFloat - scaledDepth));
					} else {
						iceCoreTop = Math.min(topY - 1, sample.iceCoreTopY);
					}
					int iceWallSpan = Math.max(1, iceCoreTop - refBase);

					// WARSTWA 1: Rdzeń lodowy (wyłącznie czysty lód: BLUE_ICE / PACKED_ICE / ICE)
					for (int y = bottomY; y <= iceCoreTop; y++) {
						if (!overWaterBasin && y <= groundY) {
							BlockState existing = getBlockFast(sections, minSectionY, lx, y, lz);
							boolean buryShoreSoil = nearLakeShore && y >= groundY - 2
									&& (existing.is(BlockTags.DIRT) || existing.is(Blocks.GRAVEL)
									|| existing.is(Blocks.SAND) || existing.is(Blocks.CLAY));
							if (isSolidTerrain(existing) && !buryShoreSoil && !(sample.isSheerCliff && y == groundY)) {
								continue;
							}
						}

						// Subtelne podcięcie przy linii wody WYŁĄCZNIE wewnątrz wciętych zatok klifu nad otwartą wodą
						if (overWaterBasin && sample.isSheerCliff && sample.isFluteRecess
								&& y >= waterLevel && y <= waterLevel + 1) {
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, y == waterLevel ? WATER_STATE : AIR_STATE, 2);
							continue;
						}

						BlockState iceBlock = selectGlacierBlock(
								wx, y, wz, refBase, waterLevel, bottomY, groundY, iceCoreTop, iceWallSpan, sample, worldSeed
						);
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, iceBlock, 2);
					}

					// WARSTWA 2: Niezależna pokrywa śnieżna nad rdzeniem lodowym (SNOW_BLOCK + warstwy 1..7)
					if (hasSnowLayer) {
						int snowStartY = Math.max(bottomY, iceCoreTop + 1);
						for (int y = snowStartY; y <= topY; y++) {
							if (!overWaterBasin && y <= groundY) {
								BlockState existing = getBlockFast(sections, minSectionY, lx, y, lz);
								boolean buryShoreSoil = nearLakeShore && y >= groundY - 2
										&& (existing.is(BlockTags.DIRT) || existing.is(Blocks.GRAVEL)
										|| existing.is(Blocks.SAND) || existing.is(Blocks.CLAY));
								if (isSolidTerrain(existing) && !buryShoreSoil && !(sample.isSheerCliff && y == groundY)) {
									continue;
								}
							}
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, SNOW_BLOCK_STATE, 2);
						}
					}

					setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, bottomY - 8), bz, glacierBiome);

					// Podblokowe wygładzanie warstwami śniegu (1..7 warstw) nadające gładką krzywiznę powierzchni lodowca
					if (hasSnowLayer && snowLayers > 0 && snowLayers < SNOW_LAYERS.length && topY + 1 < maxY) {
						mutablePos.set(wx, topY, wz);
						BlockState support = chunk.getBlockState(mutablePos);
						if (canSupportSnowLayer(chunk, mutablePos, support)) {
							mutablePos.set(wx, topY + 1, wz);
							chunk.setBlockState(mutablePos, SNOW_LAYERS[snowLayers], 2);
						}
					}
					placedAny = true;
				} else if ((sample.isTerminalMoraine || sample.isOutwashGravel) && !sample.isOverLake) {
					// Lądowa morena czołowa i proglacjalne przedpole sandrowe wokół czoła lodowca
					if (groundY <= minY + 4 || groundY >= maxY - 5) {
						continue;
					}
					BlockState groundState = getBlockFast(sections, minSectionY, lx, groundY, lz);
					if (groundState.is(Blocks.WATER) || groundState.is(Blocks.ICE)
							|| groundState.is(Blocks.PACKED_ICE) || groundState.is(Blocks.BLUE_ICE)) {
						continue;
					}
					long mh = mix64(worldSeed ^ (wx * 73856093L) ^ (wz * 19349663L));
					if (sample.isTerminalMoraine) {
						int ridgeH = Math.max(1, Math.round(sample.terminalMoraineHeight * structMask));
						int mTop = Math.min(maxY - 3, groundY + ridgeH);
						if (topWS > mTop) {
							clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, mTop, mutablePos);
						}
						for (int y = groundY; y <= mTop; y++) {
							long bh = mix64(mh ^ (y * 83492791L));
							BlockState morBlock = selectMoraineRock(bh, y == mTop);
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, morBlock, 2);
						}
						placedAny = true;
					} else if (structMask > 0.55f) {
						// Wilgotne przedpole sandrowe (żwir/gruba ziemia/glina) tuż przy krawędzi czoła
						if (topWS > groundY) {
							clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, groundY, mutablePos);
						}
						int r4 = (int) (mh & 3L);
						BlockState outwash = r4 == 0 ? COARSE_DIRT_STATE : (r4 == 1 ? CLAY_STATE : GRAVEL_STATE);
						mutablePos.set(wx, groundY, wz);
						chunk.setBlockState(mutablePos, outwash, 2);
						placedAny = true;
					}
				} else {
					// Wypełnienie wody spiętrzonej / podniesionej przez zaporę lodowcową (od normalnego spillover
					// w górę, max. 3 bloki poniżej krawędzi lodowca i nigdy ponad nieprzegrodzony próg skalny)
					if (sample.isImpoundedLake && sample.impoundedWaterY != UNSET_LAKE && structMask >= 0.50f) {
						int impWaterY = sample.impoundedWaterY;
						if (groundY > minY + 3 && groundY < impWaterY) {
							int clearTop = Math.min(maxY - 2, Math.max(topWS, impWaterY + 16));
							clearImpoundedWaterCover(chunk, sections, minSectionY, wx, lx, wz, lz, clearTop, impWaterY, mutablePos);
							int floorY = Math.max(minY + 4, groundY + 1);
							for (int y = floorY; y <= impWaterY; y++) {
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, WATER_STATE, 2);
							}
							// Zamień zalaną trawę/ziemię/śnieg na naturalne alpejskie dno i doszczelnij ewentualne pustki pod spodem
							BlockState bedState = getBlockFast(sections, minSectionY, lx, groundY, lz);
							if (bedState.is(BlockTags.DIRT) || bedState.is(Blocks.GRASS_BLOCK)
									|| bedState.is(Blocks.PODZOL) || bedState.is(Blocks.MYCELIUM)
									|| bedState.is(Blocks.SNOW_BLOCK)) {
								long bh = mix64(worldSeed ^ (wx * 73856093L) ^ (wz * 19349663L));
								int r4 = (int) (bh & 3L);
								BlockState bedMat = r4 == 0 ? CLAY_STATE : (r4 == 1 ? ANDESITE_STATE : GRAVEL_STATE);
								mutablePos.set(wx, groundY, wz);
								chunk.setBlockState(mutablePos, bedMat, 2);
							}
							int solidBelow = 0;
							for (int d = 1; d <= 3; d++) {
								int subY = groundY - d;
								if (subY <= minY + 1) break;
								BlockState sub = getBlockFast(sections, minSectionY, lx, subY, lz);
								if (!sub.isSolidRender() || !sub.getFluidState().isEmpty()
										|| sub.is(Blocks.POWDER_SNOW) || sub.is(BlockTags.LOGS) || sub.is(BlockTags.LEAVES)) {
									mutablePos.set(wx, subY, wz);
									chunk.setBlockState(mutablePos, STONE_STATE, 2);
									solidBelow = 0;
								} else if (++solidBelow >= 2) {
									break;
								}
							}
							setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);
							placedAny = true;
						}
					}
					if (sample.isProglacialZone && sample.lakeWaterY != UNSET_LAKE) {
					int waterLevel = sample.lakeWaterY;
					if (groundY >= waterLevel) {
						continue;
					}
					// Rzeźb detale proglacjalne tylko tam, gdzie AlpineTarnFeature faktycznie umieścił wodę lub lód
					BlockState atWater = getBlockFast(sections, minSectionY, lx, waterLevel, lz);
					if (!atWater.is(Blocks.WATER) && !atWater.is(Blocks.ICE) && !atWater.is(Blocks.PACKED_ICE)) {
						continue;
					}

					int floorY = Math.max(minY + 4, Math.min(waterLevel, groundY + 1));
					if (sample.isIceberg || sample.isGrowler) {
						int bTop = Math.min(maxY - 3, sample.iceTopY);
						int bBot = Math.max(floorY, sample.iceBottomY);
						if (topWS > bTop) {
							clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, bTop, mutablePos);
						}
						for (int y = bBot; y <= bTop; y++) {
							long bh = mix64(worldSeed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ (y * 83492791L));
							int r4 = (int) (bh & 3L);
							BlockState state;
							if (sample.isGrowler) {
								if (y < waterLevel) {
									state = (bh & 1L) == 0L ? BLUE_ICE_STATE : PACKED_ICE_STATE;
								} else if (y == waterLevel) {
									state = r4 == 0 ? BLUE_ICE_STATE : (r4 == 1 ? ICE_STATE : PACKED_ICE_STATE);
								} else if (y == bTop && sample.snowCapLayers == 0) {
									state = r4 == 0 ? SNOW_BLOCK_STATE : PACKED_ICE_STATE;
								} else {
									state = r4 == 0 ? ICE_STATE : PACKED_ICE_STATE;
								}
							} else {
								if (y < waterLevel) {
									state = BLUE_ICE_STATE;
								} else if (y == waterLevel) {
									state = r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
								} else if (y == bTop && bTop >= waterLevel + 2) {
									state = r4 == 0 ? PACKED_ICE_STATE : SNOW_BLOCK_STATE;
								} else {
									state = (y == waterLevel + 1 && r4 == 0) ? BLUE_ICE_STATE : PACKED_ICE_STATE;
								}
							}
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, state, 2);
						}
						if (sample.snowCapLayers > 0 && sample.snowCapLayers < SNOW_LAYERS.length && bTop + 1 < maxY) {
							mutablePos.set(wx, bTop, wz);
							BlockState support = chunk.getBlockState(mutablePos);
							if (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE) || support.is(Blocks.POWDER_SNOW)) {
								chunk.setBlockState(mutablePos, SNOW_BLOCK_STATE, 2);
								support = SNOW_BLOCK_STATE;
							}
							if (canSupportSnowLayer(chunk, mutablePos, support)) {
								mutablePos.set(wx, bTop + 1, wz);
								chunk.setBlockState(mutablePos, SNOW_LAYERS[sample.snowCapLayers], 2);
							}
						}
						setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, Math.min(floorY, bBot), bz, lagoonBiome);
						placedAny = true;
					} else if (sample.proglacialDist <= 6.2f) {
						// Wyraźna ciemna fosa wody roztopowej i biała kasza lodowa bezpośrednio u stóp klifu cielenia
						if (topWS > waterLevel) {
							clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
						}
						BlockState surf = sample.isBrashApron
								? (((wx * 17 + wz * 31) & 3) == 0 ? PACKED_ICE_STATE : ICE_STATE)
								: WATER_STATE;
						mutablePos.set(wx, waterLevel, wz);
						chunk.setBlockState(mutablePos, surf, 2);
						setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);
						placedAny = true;
					} else if (sample.seedFloeIce && groundY <= waterLevel - 2 && atWater.is(Blocks.WATER)) {
						// Zasiej ICE_STATE na otwartej wodzie jeziora, aby faza IceFloePhase (TOP_LAYER_MODIFICATION)
						// wyrzeźbiła pełne, zaśnieżone wielokątne kry z lodowymi brzegami i podwodnymi kilami.
						if (topWS > waterLevel) {
							clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
						}
						mutablePos.set(wx, waterLevel, wz);
						chunk.setBlockState(mutablePos, ICE_STATE, 2);
						setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);
						placedAny = true;
					}
					}
				}
			}
		}

		// Wolumetryczne rzeźbienie 3D rzek glacjalnych (supraglacjalnych, englacjalnych z moulinami,
		// podglacjalnych kanałów Shreve'a z bramami lodowcowymi i strumieni proglacjalnych)
		if (RegionProfile.ENABLE_RIVERS && !hydrology.isEmpty()) {
			if (GlacialHydrologySystem.placeInChunk(
					hydrology, chunk, sections, wsHeightmap,
					minY, maxY, minSectionY,
					chunkMinX, chunkMinZ, structureBoxes, mutablePos
			)) {
				placedAny = true;
			}
		}

		return placedAny;
	}

	/**
	 * Przebieg wygładzania śniegu na lodowcach oraz stokach górskich uruchamiany w etapie {@code TOP_LAYER_MODIFICATION}
	 * (bezpośrednio po waniliowym {@code minecraft:freeze_top_layer}):
	 * <ol>
	 *   <li>Usuwa płaskie waniliowe warstwy {@code SNOW[layers=1]} narzucone przez {@code SnowAndFreezeFeature}
	 *       na nagie jęzory lodowe, szczeliny, klify cielenia i pełnoblokowe kroki śniegu ({@code layers == 0}).</li>
	 *   <li>Wykonuje 3 przebiegi zachowującego krawędzie 2D wygładzania wysokości śniegu z dokładnością 1/8 bloku
	 *       (z 2-blokowym marginesem sąsiednich chunków), tworząc jedwabiście płynne przejścia warstw 1..7
	 *       zarówno na całym lodowcu, jak i na sąsiednich oraz górskich stokach śnieżnych.</li>
	 * </ol>
	 */
	public static void smoothGlacierSnowInChunk(
			WorldGenLevel level,
			ChunkGenerator chunkGenerator,
			int chunkX,
			int chunkZ
	) {
		if (!(level.getLevel() instanceof ServerLevel serverLevel)) {
			return;
		}
		ChunkAccess centerChunk = level.getChunk(chunkX, chunkZ);
		int highestSection = centerChunk.getHighestFilledSectionIndex();
		LevelChunkSection[] centerSections = centerChunk.getSections();
		boolean hasSnowInChunk = false;
		boolean hasTreeBlocksInChunk = false;
		for (int i = 0; i <= highestSection; i++) {
			LevelChunkSection sec = centerSections[i];
			if (sec.hasOnlyAir()) continue;
			if (!hasSnowInChunk && sec.maybeHas(IS_SNOW_OR_SNOW_BLOCK)) {
				hasSnowInChunk = true;
			}
			if (!hasTreeBlocksInChunk && sec.maybeHas(IS_LOG_OR_LEAVES)) {
				hasTreeBlocksInChunk = true;
			}
			if (hasSnowInChunk && hasTreeBlocksInChunk) {
				break;
			}
		}

		RandomState randomState = serverLevel.getChunkSource().randomState();
		RegistryAccess registryAccess = level.registryAccess();
		RegionPos.RegionContext regionCtx = RegionPos.RegionContext.of(
				registryAccess, level, chunkGenerator, randomState, level.getSeed()
		);
		NanoRegion nano = OutflowRegions.getNanoForChunk(regionCtx, chunkX, chunkZ);
		SiaGlacierField sia = nano != null ? nano.siaGlacier() : null;
		boolean hasSia = sia != null && !sia.isEmpty();
		if (!hasSia && !hasSnowInChunk && !hasTreeBlocksInChunk) {
			return;
		}

		int chunkMinX = chunkX << 4;
		int chunkMinZ = chunkZ << 4;
		int minY = centerChunk.getMinY();
		int maxY = centerChunk.getMaxY();

		// Szybki pre-scan: pomiń chunki, w których nie ma lodu trzonu lodowca
		ColumnSample sample = new ColumnSample();
		boolean anyGlacier = false;
		if (hasSia) {
			for (int lx = 0; lx < 16 && !anyGlacier; lx++) {
				for (int lz = 0; lz < 16; lz++) {
					sia.evaluateColumn(chunkMinX + lx, chunkMinZ + lz, sample);
					if (sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
						anyGlacier = true;
						break;
					}
				}
			}
		}
		boolean nearSia = hasSia && chunkMinX + 19 >= sia.minBlockX && chunkMinX - 4 <= sia.maxBlockX
				&& chunkMinZ + 19 >= sia.minBlockZ && chunkMinZ - 4 <= sia.maxBlockZ;
		if (!anyGlacier && !hasSnowInChunk && !(hasTreeBlocksInChunk && nearSia)) {
			return;
		}

		List<BoundingBox> structureBoxes = (hasSnowInChunk || anyGlacier || (hasTreeBlocksInChunk && nearSia))
				? collectNearbyStructureBoxes(level, chunkX, chunkZ, chunkMinX, chunkMinZ)
				: null;

		// Usuń drzewa (np. świerki z biomu GROVE wyrosłe przez przeciek Voronoi na granicy chunków), które wyrosły
		// bezpośrednio na powierzchni lodowca w etapie VEGETAL_DECORATION — przed wygładzaniem warstw śniegu.
		if (hasTreeBlocksInChunk && (anyGlacier || nearSia)) {
			removeTreesOnGlacierInChunk(level, centerChunk, regionCtx, sia, hasSia, chunkMinX, chunkMinZ, minY, maxY, structureBoxes);
		}
		if (!anyGlacier && !hasSnowInChunk) {
			return;
		}

		// ETAP 1: Niezależne 2D wygładzanie warstwy lodu (rdzenia lodowca) — wyłącznie lód z lodem,
		// w tym przymusowe zaokrąglanie krawędzi klifów cielenia (isSheerCliff). Nie rusza wierzchu śniegu.
		int[] finalIceTopY = anyGlacier
				? smoothGlacierIceLayerInChunk(level, centerChunk, regionCtx, sia, hasSia, chunkMinX, chunkMinZ, minY, maxY, structureBoxes)
				: null;

		// ETAP 2: Niezależne 2D wygładzanie warstwy śniegu nad już wygładzonym lodem — wyłącznie śnieg ze śniegiem,
		// z twardym ograniczeniem targetSolidY >= finalIceTopY + 1 (nigdy nie przycina ani nie zamienia bloków lodu).
		final int M = 3; // 3-blokowy margines (równy liczbie przebiegów = 100% bezszwowość granic 16x16)
		final int W = 16 + M * 2;
		float[] h = new float[W * W];
		float[] origH = new float[W * W];
		float[] nextH = new float[W * W];
		boolean[] valid = new boolean[W * W];
		boolean[] canSmooth = new boolean[W * W];
		boolean[] solidOrSnow = new boolean[W * W];
		boolean[] canLowerSolid = new boolean[W * W];
		boolean[] isGlacierCol = new boolean[W * W];
		boolean[] isBareIceCol = new boolean[W * W];
		boolean[] glacierSnowSurface = new boolean[W * W];
		boolean[] isSheerCliffCol = new boolean[W * W];
		boolean[] snowZone = new boolean[W * W];
		boolean[] underCanopy = new boolean[W * W];
		int[] origSolidY = new int[W * W];
		int[] origTopBlockY = new int[W * W];
		int[] origLayers = new int[W * W];
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

		int lastNeighborChunkX = Integer.MIN_VALUE;
		int lastNeighborChunkZ = Integer.MIN_VALUE;
		SiaGlacierField lastNeighborSia = null;
		int seaLevel = level.getSeaLevel();

		boolean anySmoothable = false;
		for (int gz = 0; gz < W; gz++) {
			int wz = chunkMinZ + gz - M;
			int cZ = wz >> 4;
			for (int gx = 0; gx < W; gx++) {
				int wx = chunkMinX + gx - M;
				int cX = wx >> 4;
				int idx = gz * W + gx;
				boolean inCenter = gx >= M && gx < M + 16 && gz >= M && gz < M + 16;
				if (!inCenter && !level.hasChunk(cX, cZ)) {
					continue;
				}
				ChunkAccess c = inCenter ? centerChunk : level.getChunk(cX, cZ);
				boolean insideSia = hasSia && wx >= sia.minBlockX && wx <= sia.maxBlockX
						&& wz >= sia.minBlockZ && wz <= sia.maxBlockZ;
				if (insideSia) {
					sia.evaluateColumn(wx, wz, sample);
				} else if (!inCenter) {
					if (cX != lastNeighborChunkX || cZ != lastNeighborChunkZ) {
						lastNeighborChunkX = cX;
						lastNeighborChunkZ = cZ;
						NanoRegion neighborNano = OutflowRegions.getNanoForChunk(regionCtx, cX, cZ);
						lastNeighborSia = neighborNano != null ? neighborNano.siaGlacier() : null;
					}
					if (lastNeighborSia != null && !lastNeighborSia.isEmpty()
							&& wx >= lastNeighborSia.minBlockX && wx <= lastNeighborSia.maxBlockX
							&& wz >= lastNeighborSia.minBlockZ && wz <= lastNeighborSia.maxBlockZ) {
						lastNeighborSia.evaluateColumn(wx, wz, sample);
					} else {
						sample.reset();
					}
				} else {
					sample.reset();
				}

				// Użyj żywej mapy WORLD_SURFACE + wysokości lodowca SIA i wyjdź aż pod otwarte niebo,
				// aby nigdy nie zacząć od terenu POD lodowcem (WORLD_SURFACE_WG bywa zamrożone przed LOCAL_MODIFICATIONS).
				int topWs = Math.max(
						c.getHeight(Heightmap.Types.WORLD_SURFACE, wx & 15, wz & 15),
						c.getHeight(Heightmap.Types.WORLD_SURFACE_WG, wx & 15, wz & 15)
				);
				int surfY = Math.min(maxY - 2, sample.hasIce ? Math.max(topWs, sample.iceTopY + 4) : topWs);
				while (surfY < maxY - 2 && !c.getBlockState(pos.set(wx, surfY + 1, wz)).isAir()) {
					surfY++;
				}
				BlockState topState = AIR_STATE;
				while (surfY > minY + 2) {
					pos.set(wx, surfY, wz);
					topState = c.getBlockState(pos);
					if (!topState.isAir()) {
						break;
					}
					surfY--;
				}
				boolean topIsFluidOrAir = topState.isAir() || !topState.getFluidState().isEmpty();
				boolean glacierBody = sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf;
				if (topIsFluidOrAir && (inCenter || !glacierBody)) {
					continue;
				}

				boolean isSnowLayer = !topIsFluidOrAir && topState.is(Blocks.SNOW);
				int existingLayers = isSnowLayer ? topState.getValue(SnowLayerBlock.LAYERS) : 0;
				int solidY = isSnowLayer ? surfY - 1 : surfY;
				BlockState solidState = topIsFluidOrAir ? AIR_STATE : (isSnowLayer ? c.getBlockState(pos.set(wx, solidY, wz)) : topState);
				if (!topIsFluidOrAir && !solidState.getFluidState().isEmpty() && (inCenter || !glacierBody)) {
					continue;
				}
				float exactH = topIsFluidOrAir ? (sample.topYFloat + 1.0f)
						: (isSnowLayer ? (surfY + existingLayers * 0.125f) : (surfY + 1.0f));

				boolean isGlacierMat = isGlacierSnowOrIce(solidState);

				boolean isFoliage = topState.is(BlockTags.LEAVES) || topState.is(BlockTags.LOGS)
						|| solidState.is(BlockTags.LEAVES) || solidState.is(BlockTags.LOGS);

				boolean isBareIceMat = isPureIce(solidState);

				boolean suppressSnow = (sample.isThrustCliff && !sample.hasSnowSurface) || sample.isCrevasse || sample.isMoraineStreak
						|| sample.isMeltChannel || sample.isIcefall;
				boolean hasSnowLayer = glacierBody && !suppressSnow && sample.hasSnowLayer;

				// Dla marginesu sąsiednich chunków (!inCenter) wyznacz niezmienniczą względem kolejności generacji
				// wysokość lodowca wprost z analitycznego pola SIA — dzięki temu granice 16x16 są w 100% symetryczne
				// nawet gdy sąsiedni chunk (+X/+Z) nie wykonał jeszcze LOCAL_MODIFICATIONS / FEATURES.
				if (!inCenter && glacierBody) {
					float structMask = (structureBoxes != null && !structureBoxes.isEmpty())
							? computeStructureMask(structureBoxes, wx, wz, Math.min(solidY, (int) sample.bedInterp), sample.renderThickness)
							: 1.0f;
					boolean nunatakAbove = !topIsFluidOrAir && !isGlacierMat && !isFoliage
							&& solidState.isSolidRender() && solidY > sample.iceTopY;
					if (structMask >= 0.999f && !nunatakAbove) {
						float analyticTop = sample.topYFloat;
						if (sample.isSnoutEdge && !sample.isSheerCliff && !sample.isOverLake
								&& sample.lakeWaterY == UNSET_LAKE && sample.renderThickness < 1.8f && !topIsFluidOrAir) {
							int gY = solidY;
							if (isGlacierMat) {
								for (int step = 0; step < 4 && gY > minY + 2; step++) {
									BlockState st = c.getBlockState(pos.set(wx, gY, wz));
									if (!isGlacierSnowOrIce(st) && !st.is(Blocks.SNOW)) {
										break;
									}
									gY--;
								}
							}
							float blend = (float) smoothstep(0.0, 1.8, sample.renderThickness);
							float baseY = gY + (sample.bedInterp - gY) * blend;
							analyticTop = baseY + sample.renderThickness;
						}
						if (!hasSnowLayer) {
							exactH = (int) Math.floor(analyticTop) + 1.0f;
							isBareIceCol[idx] = true;
						} else {
							exactH = analyticTop + 1.0f;
							canSmooth[idx] = true;
							isSheerCliffCol[idx] = sample.isSheerCliff;
						}
						valid[idx] = true;
						solidOrSnow[idx] = true;
						isGlacierCol[idx] = true;
						glacierSnowSurface[idx] = hasSnowLayer && sample.hasSnowSurface;
						canLowerSolid[idx] = hasSnowLayer;
						h[idx] = exactH;
						origH[idx] = exactH;
						origSolidY[idx] = solidY;
						origTopBlockY[idx] = surfY;
						origLayers[idx] = existingLayers;
						continue;
					}
				}

				if (glacierBody && !hasSnowLayer) {
					// Nagi lód (wygładzony już niezależnie w Etapie 1): usuń wyłącznie niechciany waniliowy naleśnik SNOW[1]
					isBareIceCol[idx] = true;
					if (isSnowLayer && existingLayers == 1 && (isBareIceMat || sample.isThrustCliff || sample.isSheerCliff || sample.isCrevasse)) {
						if (inCenter) {
							pos.set(wx, surfY, wz);
							centerChunk.setBlockState(pos, AIR_STATE, 2);
						}
						exactH = solidY + 1.0f;
						isSnowLayer = false;
						existingLayers = 0;
						surfY = solidY;
					}
				} else if (glacierBody && hasSnowLayer && !isFoliage && !isBareIceMat
						&& (solidState.is(Blocks.SNOW_BLOCK) || solidState.is(Blocks.POWDER_SNOW)
						|| (isSnowLayer && canSupportSnowLayer(c, pos.set(wx, solidY, wz), solidState)))) {
					// Warstwa śniegu na lodowcu (pełna czapa lub pas przejścia 0.18..0.45, w tym zaśnieżony klif isSheerCliff):
					// wygładzana niezależnie wyłącznie z sąsiednim śniegiem, bez naruszania rdzenia lodowego poniżej
					boolean thinSnout = sample.isSnoutEdge && !sample.isSheerCliff && !sample.isOverLake
							&& sample.lakeWaterY == UNSET_LAKE && sample.renderThickness < 1.8f;
					float idealH = sample.topYFloat + 1.0f;
					float tol = sample.isSheerCliff ? 1.5f : 1.25f;
					if (!thinSnout && Math.abs(exactH - idealH) <= tol) {
						exactH = idealH;
					} else if (isSnowLayer && existingLayers == 1 && sample.snowCapLayers == 0 && solidY == sample.iceTopY) {
						exactH = solidY + 1.0f;
					}
					canSmooth[idx] = true;
					isSheerCliffCol[idx] = sample.isSheerCliff;
					if (inCenter) {
						anySmoothable = true;
					}
				} else if (!glacierBody) {
					// Stoki naturalne poza lodowcem: niezmiennicza wysokość bazowa solidY (nigdy nie zmieniamy pełnych bloków),
					// dzięki czemu chunki wygładzają się identycznie niezależnie od kolejności generowania sąsiadów.
					if (isFoliage) {
						// W lasach (np. snowy_taiga, grove) zejdź przez koronę drzewa (liście/pnie/śnieg na liściach/powietrze)
						// aż do rzeczywistego gruntu poniżej — bez tego drzewa wybijają dziury w mapie wysokości stoku
						// i zerują wygładzanie w całej tajdze.
						int minSearchY = Math.max(minY + 2, solidY - 42);
						int groundY = solidY;
						BlockState groundState = solidState;
						BlockState aboveGroundState = topState;
						int y = solidY - 1;
						BlockState prev = solidState;
						while (y >= minSearchY) {
							BlockState st = c.getBlockState(pos.set(wx, y, wz));
							if (st.isAir() || st.is(BlockTags.LEAVES) || st.is(BlockTags.LOGS)
									|| st.is(Blocks.SNOW) || st.is(Blocks.VINE)) {
								prev = st;
								y--;
								continue;
							}
							groundY = y;
							groundState = st;
							aboveGroundState = prev;
							break;
						}
						if (y < minSearchY || !groundState.getFluidState().isEmpty()) {
							continue;
						}
						underCanopy[idx] = true;
						isFoliage = false;
						if (!groundState.isSolidRender()) {
							// Roślinność naziemna pod drzewem (paprocie, trawa, jagody): odczytaj wysokość gruntu pod spodem
							// dla ciągłości stoków, ale nigdy nie nadpisuj samej rośliny.
							int terrainY = groundY;
							BlockState terrainState = groundState;
							for (int step = 0; step < 2 && terrainY > minY + 2 && !terrainState.isSolidRender(); step++) {
								terrainY--;
								terrainState = c.getBlockState(pos.set(wx, terrainY, wz));
							}
							if (!terrainState.getFluidState().isEmpty()) {
								continue;
							}
							solidY = terrainY;
							solidState = terrainState;
							surfY = terrainY;
							isSnowLayer = false;
							existingLayers = 0;
							exactH = solidY + 1.0f;
							boolean nearProglacialWater = sample.isProglacialZone
									&& sample.lakeWaterY != UNSET_LAKE && solidY <= sample.lakeWaterY + 3;
							if (!sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf
									&& !nearProglacialWater && !sample.isImpoundedLake
									&& !sample.isTerminalMoraine && !sample.isOutwashGravel
									&& isNaturalSnowSlopeBase(solidState)
									&& !isInsideStructureBoxes(structureBoxes, wx, solidY, surfY, wz)
									&& level.getBiome(pos.set(wx, solidY + 1, wz)).value().coldEnoughToSnow(pos, seaLevel)) {
								snowZone[idx] = true;
							}
						} else {
							solidY = groundY;
							solidState = groundState;
							boolean groundHasSnow = aboveGroundState.is(Blocks.SNOW);
							boolean groundOpenAir = aboveGroundState.isAir();
							isSnowLayer = groundHasSnow;
							existingLayers = groundHasSnow ? aboveGroundState.getValue(SnowLayerBlock.LAYERS) : 0;
							surfY = groundHasSnow ? groundY + 1 : groundY;
							exactH = solidY + 1.0f;
							boolean nearProglacialWater = sample.isProglacialZone
									&& sample.lakeWaterY != UNSET_LAKE && solidY <= sample.lakeWaterY + 3;
							boolean coldAtGround = level.getBiome(pos.set(wx, solidY + 1, wz)).value()
									.coldEnoughToSnow(pos, seaLevel);
							boolean naturalColdGround = !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf
									&& !nearProglacialWater && !sample.isImpoundedLake
									&& !sample.isTerminalMoraine && !sample.isOutwashGravel
									&& (groundHasSnow || coldAtGround)
									&& isNaturalSnowSlopeBase(solidState)
									&& !isInsideStructureBoxes(structureBoxes, wx, solidY, surfY, wz);
							if (naturalColdGround) {
								snowZone[idx] = true;
								if ((groundOpenAir || groundHasSnow)
										&& (solidState.is(Blocks.POWDER_SNOW)
										|| canSupportSnowLayer(c, pos.set(wx, solidY, wz), solidState))) {
									canSmooth[idx] = true;
									if (inCenter) {
										anySmoothable = true;
									}
								}
							}
						}
					} else if (!isSnowLayer && !solidState.isSolidRender()) {
						// Otwarta roślinność naziemna (paprocie, trawa, kwiaty, krzaki jagód): zachowaj roślinę bez zmian,
						// ale odczytaj grunt pod spodem, aby nie tworzyła sztucznych wyrw na stokach i w masce polany.
						int terrainY = solidY;
						BlockState terrainState = solidState;
						for (int step = 0; step < 2 && terrainY > minY + 2 && !terrainState.isSolidRender(); step++) {
							terrainY--;
							terrainState = c.getBlockState(pos.set(wx, terrainY, wz));
						}
						if (!terrainState.getFluidState().isEmpty()) {
							continue;
						}
						solidY = terrainY;
						solidState = terrainState;
						surfY = terrainY;
						exactH = solidY + 1.0f;
						boolean nearProglacialWater = sample.isProglacialZone
								&& sample.lakeWaterY != UNSET_LAKE && solidY <= sample.lakeWaterY + 3;
						if (!sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf
								&& !nearProglacialWater && !sample.isImpoundedLake
								&& !sample.isTerminalMoraine && !sample.isOutwashGravel
								&& isNaturalSnowSlopeBase(solidState)
								&& !isInsideStructureBoxes(structureBoxes, wx, solidY, surfY, wz)
								&& level.getBiome(pos.set(wx, solidY + 1, wz)).value().coldEnoughToSnow(pos, seaLevel)) {
							snowZone[idx] = true;
						}
					} else {
						boolean hasSnowOnSlope = isSnowLayer || topState.is(Blocks.SNOW_BLOCK) || topState.is(Blocks.POWDER_SNOW);
						boolean nearProglacialWater = sample.isProglacialZone
								&& sample.lakeWaterY != UNSET_LAKE && solidY <= sample.lakeWaterY + 3;
						boolean coldMargin = !inCenter && !hasSnowOnSlope
								&& !c.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES)
								&& isNaturalSnowSlopeBase(solidState)
								&& level.getBiome(pos.set(wx, solidY + 1, wz)).value()
										.coldEnoughToSnow(pos, seaLevel);
						if (!sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf
								&& !nearProglacialWater && !sample.isImpoundedLake
								&& !sample.isTerminalMoraine && !sample.isOutwashGravel
								&& (hasSnowOnSlope || coldMargin)
								&& isNaturalSnowSlopeBase(solidState)
								&& (solidState.is(Blocks.POWDER_SNOW) || canSupportSnowLayer(c, pos.set(wx, solidY, wz), solidState))
								&& !isInsideStructureBoxes(structureBoxes, wx, solidY, surfY, wz)) {
							canSmooth[idx] = true;
							snowZone[idx] = true;
							if (inCenter) {
								anySmoothable = true;
							}
						}
						exactH = solidY + 1.0f;
					}
				}

				valid[idx] = true;
				solidOrSnow[idx] = !isFoliage && (isGlacierMat || isSnowLayer || solidState.isSolidRender());
				isGlacierCol[idx] = glacierBody;
				glacierSnowSurface[idx] = hasSnowLayer && sample.hasSnowSurface;
				canLowerSolid[idx] = hasSnowLayer && (solidState.is(Blocks.SNOW_BLOCK) || solidState.is(Blocks.POWDER_SNOW));
				h[idx] = exactH;
				origH[idx] = exactH;
				origSolidY[idx] = solidY;
				origTopBlockY[idx] = surfY;
				origLayers[idx] = existingLayers;
			}
		}

		if (!anySmoothable) {
			return;
		}

		// Gładka, 100% niezmiennicza między chunkami maska nachylenia stoków naturalnych (0 = równina, 1 = stok):
		// pozwala wygładzać naturalne schodki w obie strony i podnosić samą poduszkę śniegu bez ruszania pełnych bloków.
		float[] slope = new float[W * W];
		float[] nextSlope = new float[W * W];
		// Maska otwartej przestrzeni śnieżnej (1 = otwarta polana/równina, 0 = przy wodzie/drzewach/strukturach/granicy biomu),
		// płynnie wygaszająca nawiewy na równinach przy przeszkodach i granicach z zachowaniem symetrii chunków 16x16.
		float[] openSnow = new float[W * W];
		float[] nextOpenSnow = new float[W * W];
		// Maska prześwitu koron drzew (1.0 = otwarte niebo, 0.60 = pod koroną świerków), rozmywana płynnie,
		// aby śnieg w tajdze był naturalnie nieco płytszy pod koronami i głębszy na prześwitach bez skoków > 1/8 bloku.
		float[] canopyOpen = new float[W * W];
		float[] nextCanopyOpen = new float[W * W];
		for (int i = 0; i < W * W; i++) {
			openSnow[i] = snowZone[i] ? 1.0f : 0.0f;
			canopyOpen[i] = underCanopy[i] ? 0.60f : 1.0f;
		}
		for (int op = 0; op < 2; op++) {
			System.arraycopy(openSnow, 0, nextOpenSnow, 0, W * W);
			System.arraycopy(canopyOpen, 0, nextCanopyOpen, 0, W * W);
			int oLo = op + 1;
			int oHi = W - 1 - op;
			for (int gz = oLo; gz < oHi; gz++) {
				int row = gz * W;
				for (int gx = oLo; gx < oHi; gx++) {
					int idx = row + gx;
					if (isGlacierCol[idx] || !snowZone[idx]) continue;
					float oSum = openSnow[idx] * 2.0f;
					float cSum = canopyOpen[idx] * 2.0f;
					float oWSum = 2.0f;
					for (int dz = -1; dz <= 1; dz++) {
						int nRow = (gz + dz) * W;
						for (int dx = -1; dx <= 1; dx++) {
							if (dx == 0 && dz == 0) continue;
							float wt = (dx == 0 || dz == 0) ? 2.0f : 1.0f;
							oSum += openSnow[nRow + (gx + dx)] * wt;
							cSum += canopyOpen[nRow + (gx + dx)] * wt;
							oWSum += wt;
						}
					}
					nextOpenSnow[idx] = oSum / oWSum;
					nextCanopyOpen[idx] = cSum / oWSum;
				}
			}
			float[] oTmp = openSnow;
			openSnow = nextOpenSnow;
			nextOpenSnow = oTmp;
			float[] cTmp = canopyOpen;
			canopyOpen = nextCanopyOpen;
			nextCanopyOpen = cTmp;
		}
		for (int gz = 1; gz < W - 1; gz++) {
			int row = gz * W;
			for (int gx = 1; gx < W - 1; gx++) {
				int idx = row + gx;
				if (!valid[idx] || !solidOrSnow[idx] || isGlacierCol[idx]) continue;
				float cur = origH[idx];
				boolean step = false;
				for (int dz = -1; dz <= 1 && !step; dz++) {
					int nRow = (gz + dz) * W;
					for (int dx = -1; dx <= 1; dx++) {
						if (dx == 0 && dz == 0) continue;
						int nIdx = nRow + (gx + dx);
						if (!valid[nIdx] || !solidOrSnow[nIdx]) continue;
						float diff = Math.abs(origH[nIdx] - cur);
						if (diff > 0.5f && diff <= 2.05f) {
							step = true;
							break;
						}
					}
				}
				slope[idx] = step ? 1.0f : 0.0f;
			}
		}
		for (int sp = 0; sp < 2; sp++) {
			System.arraycopy(slope, 0, nextSlope, 0, W * W);
			int sLo = sp + 2;
			int sHi = W - 2 - sp;
			for (int gz = sLo; gz < sHi; gz++) {
				int row = gz * W;
				for (int gx = sLo; gx < sHi; gx++) {
					int idx = row + gx;
					if (!valid[idx] || !solidOrSnow[idx] || isGlacierCol[idx]) continue;
					float sSum = slope[idx] * 2.0f;
					float sWSum = 2.0f;
					for (int dz = -1; dz <= 1; dz++) {
						int nRow = (gz + dz) * W;
						for (int dx = -1; dx <= 1; dx++) {
							if (dx == 0 && dz == 0) continue;
							int nIdx = nRow + (gx + dx);
							if (!valid[nIdx] || !solidOrSnow[nIdx]) continue;
							float wt = (dx == 0 || dz == 0) ? 2.0f : 1.0f;
							sSum += slope[nIdx] * wt;
							sWSum += wt;
						}
					}
					nextSlope[idx] = sSum / sWSum;
				}
			}
			float[] sTmp = slope;
			slope = nextSlope;
			nextSlope = sTmp;
		}

		// Maska przymusowego wzmocnionego wygładzania krawędzi klifów cielenia (1.0 na isSheerCliff, 0.65 na bezpośrednim ramieniu)
		// liczona ściśle wewnątrz [1..W-2] z deterministycznych sąsiadów [0..W-1] (100% symetria granic chunków 16x16).
		float[] cliffEdge = new float[W * W];
		for (int i = 0; i < W * W; i++) {
			if (isSheerCliffCol[i]) {
				cliffEdge[i] = 1.0f;
			}
		}
		for (int gz = 1; gz < W - 1; gz++) {
			int row = gz * W;
			for (int gx = 1; gx < W - 1; gx++) {
				int idx = row + gx;
				if (cliffEdge[idx] > 0.0f || !isGlacierCol[idx] || isBareIceCol[idx] || !valid[idx] || !solidOrSnow[idx]) continue;
				boolean nearSheer = false;
				for (int dz = -1; dz <= 1 && !nearSheer; dz++) {
					int nRow = (gz + dz) * W;
					for (int dx = -1; dx <= 1; dx++) {
						if (isSheerCliffCol[nRow + (gx + dx)]) {
							nearSheer = true;
							break;
						}
					}
				}
				if (nearSheer) {
					cliffEdge[idx] = 0.65f;
				}
			}
		}

		// Maska granicy śnieg/lód: śnieg bezpośrednio stykający się z nagim lodem wyrównuje swój brzeg do
		// finalnego poziomu lodu (wyłącznie odczyt wysokości lodu — same bloki lodu są w 100% nietykalne).
		float[] iceBorderEdge = new float[W * W];
		for (int gz = 1; gz < W - 1; gz++) {
			int row = gz * W;
			for (int gx = 1; gx < W - 1; gx++) {
				int idx = row + gx;
				if (!isGlacierCol[idx] || isBareIceCol[idx] || !canSmooth[idx]) continue;
				boolean touchesBareIce = false;
				for (int dz = -1; dz <= 1 && !touchesBareIce; dz++) {
					int nRow = (gz + dz) * W;
					for (int dx = -1; dx <= 1; dx++) {
						if (dx == 0 && dz == 0) continue;
						if (isBareIceCol[nRow + (gx + dx)]) {
							touchesBareIce = true;
							break;
						}
					}
				}
				if (touchesBareIce) {
					iceBorderEdge[idx] = 1.0f;
				}
			}
		}

		// 3 przebiegi zachowującego krawędzie 2D wygładzania z zawężającym się oknem [1..W-2] -> [2..W-3] -> [3..W-4]
		// (matematycznie identyczne wartości na granicach 16x16 bez żadnej kratki między chunkami)
		for (int pass = 0; pass < 3; pass++) {
			System.arraycopy(h, 0, nextH, 0, W * W);
			int lo = pass + 1;
			int hi = W - 1 - pass;
			for (int gz = lo; gz < hi; gz++) {
				int row = gz * W;
				for (int gx = lo; gx < hi; gx++) {
					int idx = row + gx;
					if (!canSmooth[idx]) continue;
					float cur = h[idx];
					boolean sheerCol = isSheerCliffCol[idx];
					float ce = cliffEdge[idx];
					float be = iceBorderEdge[idx];
					float centerW = isGlacierCol[idx] ? Math.max(1.0f, 3.5f - 2.5f * ce - 1.7f * be) : 1.5f;
					float maxDiff = sheerCol ? 2.25f : (1.5f + 0.75f * ce);
					float sum = cur * centerW;
					float wSum = centerW;
					for (int dz = -1; dz <= 1; dz++) {
						int nRow = (gz + dz) * W;
						for (int dx = -1; dx <= 1; dx++) {
							if (dx == 0 && dz == 0) continue;
							int nIdx = nRow + (gx + dx);
							boolean ortho = (dx == 0 || dz == 0);
							if (!valid[nIdx] || !solidOrSnow[nIdx]) {
								if (sheerCol) {
									float wt = ortho ? 1.35f : 0.65f;
									sum += (cur - 0.90f) * wt;
									wSum += wt;
								}
								continue;
							}
							float nh = h[nIdx];
							float diff = Math.abs(nh - cur);
							if (diff > maxDiff) {
								if (!isGlacierCol[idx] && diff <= 2.05f && nh > cur) {
									float wt = ortho ? 0.55f : 0.25f;
									sum += (cur + 1.0f) * wt;
									wSum += wt;
								} else if (sheerCol && cur - nh > maxDiff) {
									float wt = ortho ? 1.35f : 0.65f;
									sum += (cur - 0.90f) * wt;
									wSum += wt;
								}
								continue;
							}
							// Sąsiedni nagi lód pełni rolę stałego, niezmiennego punktu odniesienia dla wyrównania brzegu śniegu
							float wt = (isGlacierCol[idx] && isBareIceCol[nIdx])
									? (ortho ? 3.0f : 1.4f)
									: (ortho ? 2.0f : 1.0f);
							sum += nh * wt;
							wSum += wt;
						}
					}
					float avg = sum / wSum;
					if (isGlacierCol[idx]) {
						float lim = 0.625f + Math.max(0.375f * ce, 0.25f * be);
						nextH[idx] = clamp(avg, origH[idx] - lim, origH[idx] + lim);
					} else {
						// Dwustronne wygładzanie wysokości stoku (poduszka śniegu +0,48b dodawana przy zapisie),
						// dzięki czemu stoki 1:1, 1:2 i 1:3 nigdy nie tracą wygładzenia ani nie tworzą szwów 16x16.
						nextH[idx] = clamp(avg, origH[idx] - 0.55f, origH[idx] + 0.55f);
					}
				}
			}
			float[] tmp = h;
			h = nextH;
			nextH = tmp;
		}

		// Wykładnicza krzywa wygładzania na lodowcu: szeroki płaski zakres praktycznie zeruje korektę
		// (nie ścina lodu/płaskich półek o 1 blok i nie tworzy wtórnych schodków), a na wyraźnych krawędziach
		// gwałtownie rośnie, zachowując miękkie zaokrąglenie progów warstwami śniegu.
		final float glacierExpRef = 0.34f;
		final double glacierExpK = 5.0;
		final double glacierExpNorm = Math.expm1(glacierExpK);
		final long worldSeed = level.getSeed();

		// Zapisz dokładnie wygładzone warstwy śniegu (0..7) do kolumn 16x16 bieżącego chunku
		for (int gz = M; gz < M + 16; gz++) {
			int wz = chunkMinZ + gz - M;
			int row = gz * W;
			for (int gx = M; gx < M + 16; gx++) {
				int idx = row + gx;
				if (!canSmooth[idx]) continue;
				int wx = chunkMinX + gx - M;
				int baseSolidY = origSolidY[idx];
				int prevTopY = origTopBlockY[idx];

				int targetSolidY;
				int targetLayers;
				if (isGlacierCol[idx]) {
					float ce = cliffEdge[idx];
					float be = iceBorderEdge[idx];
					float lim = 0.625f + Math.max(0.375f * ce, 0.25f * be);
					float rawDelta = h[idx] - origH[idx];
					float absDelta = Math.abs(rawDelta);
					float finalH = origH[idx];
					if (ce >= 0.99f) {
						// Przymusowe pełne wygładzanie na krawędzi isSheerCliff (z pominięciem płaskiej strefy wykładniczej)
						finalH = clamp(h[idx], origH[idx] - lim, origH[idx] + lim);
					} else if (absDelta > 1.0e-5f) {
						float t = Math.min(1.0f, absDelta / glacierExpRef);
						float expGain = (float) (Math.expm1(glacierExpK * t) / glacierExpNorm);
						float edgeBypass = Math.max(ce, be * 0.95f);
						float gain = expGain + (1.0f - expGain) * edgeBypass;
						float shapedDelta = Math.copySign(absDelta * gain, rawDelta);
						finalH = clamp(origH[idx] + shapedDelta, origH[idx] - lim, origH[idx] + lim);
					}
					int targetEighths = Math.round(finalH * 8.0f);
					targetSolidY = Math.floorDiv(targetEighths, 8) - 1;
					targetLayers = targetEighths - (targetSolidY + 1) * 8;
				} else {
					targetSolidY = baseSolidY;
					float sm = slope[idx];
					float open = openSnow[idx];
					float plainDrift = computePlainSnowDrift(wx, wz, worldSeed) * open * canopyOpen[idx];
					// Płynne, organiczne nawiewy 1..4 warstw na zaśnieżonych polanach i równinach,
					// przechodzące bezszwowo w 1..7-warstwowe wygładzanie na stokach i pagórkach.
					float driftH = h[idx] + 0.48f * sm + plainDrift * (1.0f - 0.70f * sm);
					int rawL = Math.round((driftH - (baseSolidY + 1.0f)) * 8.0f);
					int minL = (origLayers[idx] > 0 || underCanopy[idx]) ? 1 : 0;
					targetLayers = Math.min(7, Math.max(minL, rawL));
				}
				if (targetSolidY < baseSolidY - 1) {
					targetSolidY = baseSolidY - 1;
					targetLayers = 0;
				} else if (targetSolidY > baseSolidY + 1) {
					targetSolidY = baseSolidY + 1;
					targetLayers = 7;
				}
				if (targetSolidY < baseSolidY && !canLowerSolid[idx]) {
					targetSolidY = baseSolidY;
					targetLayers = 0;
				}
				// Twarda izolacja warstw: wygładzanie śniegu nigdy nie może zejść w obręb rdzenia lodowego (y <= finalIceTopY)
				if (isGlacierCol[idx] && finalIceTopY != null) {
					int iceFloor = finalIceTopY[(gz - M) * 16 + (gx - M)];
					if (iceFloor != Integer.MIN_VALUE && targetSolidY < iceFloor + 1) {
						targetSolidY = iceFloor + 1;
						targetLayers = 0;
					}
				}
				if (targetSolidY <= minY + 3 || targetSolidY + 1 >= maxY - 1) {
					continue;
				}
				if (targetSolidY < baseSolidY) {
					BlockState lowerState = centerChunk.getBlockState(pos.set(wx, targetSolidY, wz));
					if ((isGlacierCol[idx] && isPureIce(lowerState))
							|| !lowerState.isSolidRender() || !lowerState.getFluidState().isEmpty()
							|| (!isGlacierSnowOrIce(lowerState) && !canSupportSnowLayer(centerChunk, pos, lowerState))) {
						targetSolidY = baseSolidY;
						targetLayers = 0;
					}
				}
				if (targetSolidY == baseSolidY && targetLayers == origLayers[idx]) {
					continue;
				}

				// Wypełnij dodatkowy pełny blok SNOW_BLOCK, jeśli wygładzona wysokość podniosła się ponad pełny próg
				for (int y = baseSolidY + 1; y <= targetSolidY; y++) {
					pos.set(wx, y, wz);
					centerChunk.setBlockState(pos, SNOW_BLOCK_STATE, 2);
				}
				if (targetLayers > 0 || (glacierSnowSurface[idx] && targetSolidY < baseSolidY)) {
					// Upewnij się, że blok pod warstwą śniegu jest pełnym, stabilnym podłożem (SNOW_BLOCK zamiast PACKED_ICE/ICE/POWDER_SNOW)
					pos.set(wx, targetSolidY, wz);
					BlockState support = centerChunk.getBlockState(pos);
					boolean replaceDirtWithSnow = isSoilOrGrass(support) && isGlacierCol[idx];
					// Na lodowcu nigdy nie podmieniamy bloków warstwy lodu na SNOW_BLOCK (izolacja obu warstw)
					boolean replaceNonGlacierIce = !isGlacierCol[idx] && (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE));
					if (replaceNonGlacierIce
							|| support.is(Blocks.POWDER_SNOW) || support.is(Blocks.SNOW)
							|| replaceDirtWithSnow) {
						centerChunk.setBlockState(pos, SNOW_BLOCK_STATE, 2);
						support = SNOW_BLOCK_STATE;
					}
					if (targetLayers > 0 && !canSupportSnowLayer(centerChunk, pos, support)) {
						targetLayers = 0;
					} else if (targetLayers > 0 && support.hasProperty(BlockStateProperties.SNOWY)
							&& !support.getValue(BlockStateProperties.SNOWY)) {
						centerChunk.setBlockState(pos, support.setValue(BlockStateProperties.SNOWY, true), 2);
					}
				}
				// Ustaw dokładną warstwę śniegu (1..7) lub wyczyść do powietrza przy 0 warstw
				pos.set(wx, targetSolidY + 1, wz);
				centerChunk.setBlockState(pos, targetLayers > 0 ? SNOW_LAYERS[targetLayers] : AIR_STATE, 2);
				// Wyczyść ewentualne wyższe bloki śniegu, jeśli wygładzanie obniżyło kolumnę
				for (int y = targetSolidY + 2; y <= prevTopY; y++) {
					pos.set(wx, y, wz);
					BlockState old = centerChunk.getBlockState(pos);
					if (old.is(Blocks.SNOW) || old.is(Blocks.SNOW_BLOCK)) {
						centerChunk.setBlockState(pos, AIR_STATE, 2);
					}
				}
			}
		}
	}

	/**
	 * Etap 1 dwuwarstwowego wygładzania lodowca: niezależne 2D wygładzanie wyłącznie warstwy lodu
	 * (rdzenia lodowca {@code BLUE_ICE / PACKED_ICE / ICE}) względem sąsiednich kolumn lodu,
	 * z przymusowym zaokrąglaniem krawędzi klifów cielenia ({@code isSheerCliff}) oraz krzywą wykładniczą
	 * chroniącą płaskie partie przed powstawaniem schodków.
	 * <p>
	 * Nigdy nie odczytuje wysokości pokrywy śnieżnej i nie modyfikuje wierzchu śniegu.
	 * Zwraca tablicę 16×16 finalnych wysokości Y górnego bloku lodu w bieżącym chunku
	 * (lub {@link Integer#MIN_VALUE}, gdy kolumna nie posiada rdzenia lodowego) dla twardej izolacji Etapu 2.
	 */
	private static int[] smoothGlacierIceLayerInChunk(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			RegionPos.RegionContext regionCtx,
			SiaGlacierField sia,
			boolean hasSia,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			List<BoundingBox> structureBoxes
	) {
		final int M = 3;
		final int W = 16 + M * 2;
		int[] finalIceTopY = new int[16 * 16];
		Arrays.fill(finalIceTopY, Integer.MIN_VALUE);

		float[] iceH = new float[W * W];
		float[] origIceH = new float[W * W];
		float[] nextIceH = new float[W * W];
		boolean[] validIce = new boolean[W * W];
		boolean[] canSmoothIce = new boolean[W * W];
		boolean[] iceSheerCliff = new boolean[W * W];
		boolean[] hasSnowAbove = new boolean[W * W];
		int[] origIceY = new int[W * W];

		ColumnSample sample = new ColumnSample();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int lastNeighborChunkX = Integer.MIN_VALUE;
		int lastNeighborChunkZ = Integer.MIN_VALUE;
		SiaGlacierField lastNeighborSia = null;
		boolean anyIceSmoothable = false;

		for (int gz = 0; gz < W; gz++) {
			int wz = chunkMinZ + gz - M;
			int cZ = wz >> 4;
			for (int gx = 0; gx < W; gx++) {
				int wx = chunkMinX + gx - M;
				int cX = wx >> 4;
				int idx = gz * W + gx;
				boolean inCenter = gx >= M && gx < M + 16 && gz >= M && gz < M + 16;
				if (!inCenter && !level.hasChunk(cX, cZ)) {
					continue;
				}
				ChunkAccess c = inCenter ? centerChunk : level.getChunk(cX, cZ);
				boolean insideSia = hasSia && wx >= sia.minBlockX && wx <= sia.maxBlockX
						&& wz >= sia.minBlockZ && wz <= sia.maxBlockZ;
				if (insideSia) {
					sia.evaluateColumn(wx, wz, sample);
				} else if (!inCenter) {
					if (cX != lastNeighborChunkX || cZ != lastNeighborChunkZ) {
						lastNeighborChunkX = cX;
						lastNeighborChunkZ = cZ;
						NanoRegion neighborNano = OutflowRegions.getNanoForChunk(regionCtx, cX, cZ);
						lastNeighborSia = neighborNano != null ? neighborNano.siaGlacier() : null;
					}
					if (lastNeighborSia != null && !lastNeighborSia.isEmpty()
							&& wx >= lastNeighborSia.minBlockX && wx <= lastNeighborSia.maxBlockX
							&& wz >= lastNeighborSia.minBlockZ && wz <= lastNeighborSia.maxBlockZ) {
						lastNeighborSia.evaluateColumn(wx, wz, sample);
					} else {
						sample.reset();
					}
				} else {
					sample.reset();
				}

				boolean glacierBody = sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf;
				if (!glacierBody) {
					continue;
				}

				int topWs = Math.max(
						c.getHeight(Heightmap.Types.WORLD_SURFACE, wx & 15, wz & 15),
						c.getHeight(Heightmap.Types.WORLD_SURFACE_WG, wx & 15, wz & 15)
				);
				int surfY = Math.min(maxY - 2, Math.max(topWs, sample.iceTopY + 4));
				while (surfY < maxY - 2 && !c.getBlockState(pos.set(wx, surfY + 1, wz)).isAir()) {
					surfY++;
				}
				BlockState topState = AIR_STATE;
				while (surfY > minY + 2) {
					pos.set(wx, surfY, wz);
					topState = c.getBlockState(pos);
					if (!topState.isAir()) {
						break;
					}
					surfY--;
				}
				boolean topIsFluidOrAir = topState.isAir() || !topState.getFluidState().isEmpty();
				boolean isSnowLayer = !topIsFluidOrAir && topState.is(Blocks.SNOW);
				int solidY = isSnowLayer ? surfY - 1 : surfY;
				BlockState solidState = topIsFluidOrAir ? AIR_STATE : (isSnowLayer ? c.getBlockState(pos.set(wx, solidY, wz)) : topState);
				boolean isGlacierMat = isGlacierSnowOrIce(solidState);
				boolean isFoliage = topState.is(BlockTags.LEAVES) || topState.is(BlockTags.LOGS)
						|| solidState.is(BlockTags.LEAVES) || solidState.is(BlockTags.LOGS);
				boolean suppressSnow = (sample.isThrustCliff && !sample.hasSnowSurface) || sample.isCrevasse || sample.isMoraineStreak
						|| sample.isMeltChannel || sample.isIcefall;
				boolean expectedSnowLayer = !suppressSnow && sample.hasSnowLayer;

				// Dla marginesu sąsiednich chunków (!inCenter) wyznacz niezmienniczą wysokość warstwy lodu wprost z SIA
				if (!inCenter) {
					float structMask = (structureBoxes != null && !structureBoxes.isEmpty())
							? computeStructureMask(structureBoxes, wx, wz, Math.min(solidY, (int) sample.bedInterp), sample.renderThickness)
							: 1.0f;
					boolean nunatakAbove = !topIsFluidOrAir && !isGlacierMat && !isFoliage
							&& solidState.isSolidRender() && solidY > sample.iceCoreTopY;
					if (structMask >= 0.999f && !nunatakAbove) {
						int analyticIceY = sample.iceCoreTopY;
						boolean hasIceCore = analyticIceY >= sample.iceBottomY;
						if (sample.isSnoutEdge && !sample.isSheerCliff && !sample.isOverLake
								&& sample.lakeWaterY == UNSET_LAKE && sample.renderThickness < 1.8f) {
							if (expectedSnowLayer) {
								hasIceCore = false;
							} else if (!topIsFluidOrAir) {
								int gY = solidY;
								if (isGlacierMat) {
									for (int step = 0; step < 4 && gY > minY + 2; step++) {
										BlockState st = c.getBlockState(pos.set(wx, gY, wz));
										if (!isGlacierSnowOrIce(st) && !st.is(Blocks.SNOW)) {
											break;
										}
										gY--;
									}
								}
								float blend = (float) smoothstep(0.0, 1.8, sample.renderThickness);
								float baseY = gY + (sample.bedInterp - gY) * blend;
								analyticIceY = (int) Math.floor(baseY + sample.renderThickness);
								hasIceCore = analyticIceY > gY;
							}
						} else if (expectedSnowLayer && !sample.isOverLake && analyticIceY <= (int) Math.floor(sample.bedInterp)) {
							hasIceCore = false;
						}
						if (hasIceCore) {
							float hVal = analyticIceY + 1.0f;
							validIce[idx] = true;
							canSmoothIce[idx] = !sample.isCrevasse && !sample.isThrustCliff;
							iceSheerCliff[idx] = sample.isSheerCliff && !sample.isCrevasse;
							iceH[idx] = hVal;
							origIceH[idx] = hVal;
							origIceY[idx] = analyticIceY;
						}
						continue;
					}
				}

				if (topIsFluidOrAir) {
					continue;
				}

				// Zlokalizuj rzeczywisty strop warstwy lodu pod ewentualną pokrywą SNOW / SNOW_BLOCK
				int scanY = surfY;
				boolean sawSnowBlock = false;
				int foundIceY = Integer.MIN_VALUE;
				for (int step = 0; step < 9 && scanY > minY + 2; step++) {
					BlockState st = c.getBlockState(pos.set(wx, scanY, wz));
					if (st.is(Blocks.SNOW)) {
						scanY--;
						continue;
					}
					if (st.is(Blocks.SNOW_BLOCK) || st.is(Blocks.POWDER_SNOW)) {
						sawSnowBlock = true;
						scanY--;
						continue;
					}
					if (isPureIce(st)) {
						foundIceY = scanY;
					}
					break;
				}
				if (foundIceY == Integer.MIN_VALUE) {
					continue;
				}
				if (inCenter) {
					finalIceTopY[(gz - M) * 16 + (gx - M)] = foundIceY;
				}

				float hVal = foundIceY + 1.0f;
				validIce[idx] = true;
				origIceY[idx] = foundIceY;
				iceH[idx] = hVal;
				origIceH[idx] = hVal;
				hasSnowAbove[idx] = sawSnowBlock;
				if (!isFoliage && !sample.isCrevasse && !sample.isThrustCliff) {
					canSmoothIce[idx] = true;
					iceSheerCliff[idx] = sample.isSheerCliff;
					if (inCenter) {
						anyIceSmoothable = true;
					}
				}
			}
		}

		if (!anyIceSmoothable) {
			return finalIceTopY;
		}

		// Maska przymusowego wzmocnionego zaokrąglania krawędzi klifów cielenia na warstwie lodu
		float[] iceCliffEdge = new float[W * W];
		for (int i = 0; i < W * W; i++) {
			if (iceSheerCliff[i]) {
				iceCliffEdge[i] = 1.0f;
			}
		}
		for (int gz = 1; gz < W - 1; gz++) {
			int row = gz * W;
			for (int gx = 1; gx < W - 1; gx++) {
				int idx = row + gx;
				if (iceCliffEdge[idx] > 0.0f || !validIce[idx]) continue;
				boolean nearSheer = false;
				for (int dz = -1; dz <= 1 && !nearSheer; dz++) {
					int nRow = (gz + dz) * W;
					for (int dx = -1; dx <= 1; dx++) {
						if (iceSheerCliff[nRow + (gx + dx)]) {
							nearSheer = true;
							break;
						}
					}
				}
				if (nearSheer) {
					iceCliffEdge[idx] = 0.65f;
				}
			}
		}

		// 3 przebiegi wygładzania 2D z zawężającym się oknem [1..W-2] -> [2..W-3] -> [3..W-4] (wyłącznie lód z lodem)
		for (int pass = 0; pass < 3; pass++) {
			System.arraycopy(iceH, 0, nextIceH, 0, W * W);
			int lo = pass + 1;
			int hi = W - 1 - pass;
			for (int gz = lo; gz < hi; gz++) {
				int row = gz * W;
				for (int gx = lo; gx < hi; gx++) {
					int idx = row + gx;
					if (!canSmoothIce[idx]) continue;
					float cur = iceH[idx];
					boolean sheerCol = iceSheerCliff[idx];
					float ce = iceCliffEdge[idx];
					float centerW = 3.5f - 2.5f * ce;
					float maxDiff = sheerCol ? 2.25f : (1.5f + 0.75f * ce);
					float sum = cur * centerW;
					float wSum = centerW;
					for (int dz = -1; dz <= 1; dz++) {
						int nRow = (gz + dz) * W;
						for (int dx = -1; dx <= 1; dx++) {
							if (dx == 0 && dz == 0) continue;
							int nIdx = nRow + (gx + dx);
							boolean ortho = (dx == 0 || dz == 0);
							if (!validIce[nIdx]) {
								if (sheerCol) {
									float wt = ortho ? 1.35f : 0.65f;
									sum += (cur - 1.15f) * wt;
									wSum += wt;
								}
								continue;
							}
							float nh = iceH[nIdx];
							float diff = Math.abs(nh - cur);
							if (diff > maxDiff) {
								if (sheerCol && cur - nh > maxDiff) {
									float wt = ortho ? 1.35f : 0.65f;
									sum += (cur - 1.15f) * wt;
									wSum += wt;
								}
								continue;
							}
							float wt = ortho ? 2.0f : 1.0f;
							sum += nh * wt;
							wSum += wt;
						}
					}
					float avg = sum / wSum;
					float lim = 0.625f + 0.375f * ce;
					nextIceH[idx] = clamp(avg, origIceH[idx] - lim, origIceH[idx] + lim);
				}
			}
			float[] tmp = iceH;
			iceH = nextIceH;
			nextIceH = tmp;
		}

		final float glacierExpRef = 0.34f;
		final double glacierExpK = 5.0;
		final double glacierExpNorm = Math.expm1(glacierExpK);

		// Zapisz wygładzony kształt wyłącznie warstwy lodu w bieżącym chunku 16x16
		for (int gz = M; gz < M + 16; gz++) {
			int wz = chunkMinZ + gz - M;
			int row = gz * W;
			for (int gx = M; gx < M + 16; gx++) {
				int idx = row + gx;
				if (!canSmoothIce[idx]) continue;
				int wx = chunkMinX + gx - M;
				int baseIceY = origIceY[idx];
				float ce = iceCliffEdge[idx];
				float lim = 0.625f + 0.375f * ce;
				float rawDelta = iceH[idx] - origIceH[idx];
				float absDelta = Math.abs(rawDelta);
				float finalH = origIceH[idx];
				if (ce >= 0.99f) {
					// Przymusowe pełne zaokrąglanie warstwy lodu na krawędzi isSheerCliff
					finalH = clamp(iceH[idx], origIceH[idx] - lim, origIceH[idx] + lim);
				} else if (absDelta > 1.0e-5f) {
					float t = Math.min(1.0f, absDelta / glacierExpRef);
					float expGain = (float) (Math.expm1(glacierExpK * t) / glacierExpNorm);
					float gain = expGain + (1.0f - expGain) * ce;
					float shapedDelta = Math.copySign(absDelta * gain, rawDelta);
					finalH = clamp(origIceH[idx] + shapedDelta, origIceH[idx] - lim, origIceH[idx] + lim);
				}

				int targetIceY = Math.round(finalH) - 1;
				int maxIceY = hasSnowAbove[idx] ? baseIceY : (baseIceY + 1);
				targetIceY = Math.max(baseIceY - 1, Math.min(maxIceY, targetIceY));
				if (targetIceY == baseIceY || targetIceY <= minY + 3 || targetIceY + 1 >= maxY - 1) {
					continue;
				}

				if (targetIceY < baseIceY) {
					BlockState curIceState = centerChunk.getBlockState(pos.set(wx, baseIceY, wz));
					BlockState belowState = centerChunk.getBlockState(pos.set(wx, targetIceY, wz));
					if (!isPureIce(curIceState) || !belowState.isSolidRender() || !belowState.getFluidState().isEmpty()) {
						continue;
					}
					if (hasSnowAbove[idx]) {
						// Lód pod czapą śnieżną: wypełnij obniżony woksel SNOW_BLOCK, aby nie powstała pustka pod śniegiem
						// (wierzch i warstwy śniegu nad lodem pozostają w 100% nietknięte przez Etap 1)
						pos.set(wx, baseIceY, wz);
						centerChunk.setBlockState(pos, SNOW_BLOCK_STATE, 2);
					} else {
						pos.set(wx, baseIceY, wz);
						centerChunk.setBlockState(pos, AIR_STATE, 2);
						BlockState above = centerChunk.getBlockState(pos.set(wx, baseIceY + 1, wz));
						if (above.is(Blocks.SNOW)) {
							centerChunk.setBlockState(pos, AIR_STATE, 2);
						}
					}
					finalIceTopY[(gz - M) * 16 + (gx - M)] = targetIceY;
				} else {
					// Podniesienie o 1 blok wyłącznie na nagim lodzie (nigdy nie nadpisuje SNOW_BLOCK ani terenu)
					BlockState above = centerChunk.getBlockState(pos.set(wx, targetIceY, wz));
					BlockState baseIceState = centerChunk.getBlockState(pos.set(wx, baseIceY, wz));
					if ((!above.isAir() && !above.is(Blocks.SNOW)) || !isPureIce(baseIceState)) {
						continue;
					}
					BlockState raisedIce = baseIceState.is(Blocks.ICE) ? PACKED_ICE_STATE : baseIceState;
					pos.set(wx, targetIceY, wz);
					centerChunk.setBlockState(pos, raisedIce, 2);
					finalIceTopY[(gz - M) * 16 + (gx - M)] = targetIceY;
				}
			}
		}

		return finalIceTopY;
	}

	/**
	 * Usuwa drzewa (pnie, liście oraz śnieg leżący na liściach), które wyrosły na powierzchni lodowca SIA
	 * podczas etapu {@code VEGETAL_DECORATION} (głównie {@code minecraft:trees_grove} przenikające przez
	 * 3D Voronoi na granicach chunków 16×16). Zachowuje nienaruszone drzewa rosnące na gruncie poza lodowcem,
	 * na wysokich nunatakach oraz wszelkie konstrukcje struktur.
	 */
	private static void removeTreesOnGlacierInChunk(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			RegionPos.RegionContext regionCtx,
			SiaGlacierField sia,
			boolean hasSia,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			List<BoundingBox> structureBoxes
	) {
		final int R = 4; // Maks. promień korony świerków (w tym 2x2) dla bezszwowego czyszczenia granic chunków
		final int TW = 16 + R * 2;
		byte[] trunkKind = new byte[TW * TW]; // 0 = brak pnia, 1 = pień na lodowcu (do usunięcia), 2 = pień na lądzie/strukturze
		short[] trunkMinY = new short[TW * TW];
		short[] trunkMaxY = new short[TW * TW];
		short[] colIceTopY = new short[TW * TW];
		boolean[] colGlacierBody = new boolean[TW * TW];
		boolean[] colGlacierSnow = new boolean[TW * TW];

		ColumnSample sample = new ColumnSample();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int lastNeighborChunkX = Integer.MIN_VALUE;
		int lastNeighborChunkZ = Integer.MIN_VALUE;
		SiaGlacierField lastNeighborSia = null;
		int glacierTrunkCount = 0;

		for (int tz = 0; tz < TW; tz++) {
			int wz = chunkMinZ + tz - R;
			int cZ = wz >> 4;
			int row = tz * TW;
			for (int tx = 0; tx < TW; tx++) {
				int wx = chunkMinX + tx - R;
				int cX = wx >> 4;
				int tIdx = row + tx;
				boolean inCenter = tx >= R && tx < R + 16 && tz >= R && tz < R + 16;
				if (!inCenter && !level.hasChunk(cX, cZ)) {
					continue;
				}
				ChunkAccess c = inCenter ? centerChunk : level.getChunk(cX, cZ);
				LevelChunkSection[] cSecs = c.getSections();
				int cMinSecY = c.getMinSectionY();
				int lx = wx & 15;
				int lz = wz & 15;

				boolean insideSia = hasSia && wx >= sia.minBlockX && wx <= sia.maxBlockX
						&& wz >= sia.minBlockZ && wz <= sia.maxBlockZ;
				if (insideSia) {
					sia.evaluateColumn(wx, wz, sample);
				} else if (!inCenter) {
					if (cX != lastNeighborChunkX || cZ != lastNeighborChunkZ) {
						lastNeighborChunkX = cX;
						lastNeighborChunkZ = cZ;
						NanoRegion neighborNano = OutflowRegions.getNanoForChunk(regionCtx, cX, cZ);
						lastNeighborSia = neighborNano != null ? neighborNano.siaGlacier() : null;
					}
					if (lastNeighborSia != null && !lastNeighborSia.isEmpty()
							&& wx >= lastNeighborSia.minBlockX && wx <= lastNeighborSia.maxBlockX
							&& wz >= lastNeighborSia.minBlockZ && wz <= lastNeighborSia.maxBlockZ) {
						lastNeighborSia.evaluateColumn(wx, wz, sample);
					} else {
						sample.reset();
					}
				} else {
					sample.reset();
				}

				boolean glacierBody = sample.hasIce && !sample.isIceberg && !sample.isGrowler
						&& !sample.isSubmergedShelf && sample.renderThickness >= 0.14f;
				colGlacierBody[tIdx] = glacierBody;
				colGlacierSnow[tIdx] = glacierBody && sample.hasSnowLayer;
				colIceTopY[tIdx] = (short) sample.iceTopY;

				int topWs = Math.max(
						c.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz),
						c.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz)
				);
				int topScan = Math.min(maxY - 2, glacierBody ? Math.max(topWs, sample.iceTopY + 18) : topWs + 2);
				int botScan = Math.max(minY + 2, glacierBody ? Math.min(topWs - 28, sample.iceBottomY - 2) : topWs - 28);
				int secTop = Math.min(cSecs.length - 1, (topScan >> 4) - cMinSecY);
				int secBot = Math.max(0, (botScan >> 4) - cMinSecY);

				int minLogY = Integer.MAX_VALUE;
				int maxLogY = Integer.MIN_VALUE;
				for (int s = secTop; s >= secBot; s--) {
					LevelChunkSection sec = cSecs[s];
					if (sec.hasOnlyAir() || !sec.maybeHas(IS_LOG_OR_LEAVES)) {
						continue;
					}
					int secBaseY = (s + cMinSecY) << 4;
					int lyHi = Math.min(15, topScan - secBaseY);
					int lyLo = Math.max(0, botScan - secBaseY);
					for (int ly = lyHi; ly >= lyLo; ly--) {
						BlockState st = sec.getBlockState(lx, ly, lz);
						if (st.is(BlockTags.LOGS)) {
							int y = secBaseY + ly;
							if (y > maxLogY) maxLogY = y;
							if (y < minLogY) minLogY = y;
						}
					}
				}

				if (minLogY <= maxLogY) {
					boolean inStruct = isInsideStructureBoxes(structureBoxes, wx, minLogY, maxLogY, wz);
					boolean onGlacier = !inStruct
							&& glacierBody
							&& minLogY <= sample.iceTopY + 4
							&& maxLogY >= sample.iceBottomY - 2;
					trunkKind[tIdx] = onGlacier ? (byte) 1 : (byte) 2;
					trunkMinY[tIdx] = (short) minLogY;
					trunkMaxY[tIdx] = (short) maxLogY;
					if (onGlacier) {
						glacierTrunkCount++;
					}
				}
			}
		}

		// 1. Usuń pnie i liście drzew na lodowcu w bieżącym chunku (oraz osierocone liście nad lodowcem bez lądowego pnia)
		for (int tz = R; tz < R + 16; tz++) {
			int wz = chunkMinZ + tz - R;
			int row = tz * TW;
			for (int tx = R; tx < R + 16; tx++) {
				int wx = chunkMinX + tx - R;
				int tIdx = row + tx;
				if (trunkKind[tIdx] == 1) {
					int loY = trunkMinY[tIdx];
					int hiY = Math.min(maxY - 2, trunkMaxY[tIdx] + 6);
					int iceTop = colIceTopY[tIdx];
					BlockState fill = colGlacierSnow[tIdx] ? SNOW_BLOCK_STATE : PACKED_ICE_STATE;
					clearGlacierTreeColumn(centerChunk, wx, wz, loY, hiY, iceTop, fill, true, pos);
					// Jeśli drzewo zamieniło blok pod pniem na DIRT/GRASS/PODZOL, przywróć powierzchnię lodowca
					for (int dy = 1; dy <= 2; dy++) {
						int by = loY - dy;
						if (by <= minY + 1 || by > iceTop) break;
						BlockState below = centerChunk.getBlockState(pos.set(wx, by, wz));
						if (isSoilOrGrass(below)) {
							centerChunk.setBlockState(pos, fill, 2);
						} else {
							break;
						}
					}
					// Oczyść także liście tego pnia przewieszone do sąsiedniego chunku (zapobiega lewitującym liściom na granicy)
					for (int dz = -R; dz <= R; dz++) {
						int ntz = tz + dz;
						int nwz = wz + dz;
						for (int dx = -R; dx <= R; dx++) {
							int ntx = tx + dx;
							int nwx = wx + dx;
							if (ntx >= R && ntx < R + 16 && ntz >= R && ntz < R + 16) continue;
							if (dx * dx + dz * dz > R * R) continue;
							int ncX = nwx >> 4;
							int ncZ = nwz >> 4;
							if (!level.hasChunk(ncX, ncZ)) continue;
							if (hasCloserLandTrunk(trunkKind, TW, ntx, ntz, dx * dx + dz * dz)) continue;
							if (isInsideStructureBoxes(structureBoxes, nwx, loY, hiY, nwz)) continue;
							ChunkAccess nChunk = level.getChunk(ncX, ncZ);
							int nIdx = ntz * TW + ntx;
							int nIceTop = colGlacierBody[nIdx] ? colIceTopY[nIdx] : Integer.MIN_VALUE;
							BlockState nFill = colGlacierSnow[nIdx] ? SNOW_BLOCK_STATE : PACKED_ICE_STATE;
							clearGlacierTreeColumn(nChunk, nwx, nwz, Math.max(minY + 2, loY - 1), hiY, nIceTop, nFill, false, pos);
						}
					}
				} else if (trunkKind[tIdx] == 0) {
					int bestGlacierDistSq = Integer.MAX_VALUE;
					int bestLandDistSq = Integer.MAX_VALUE;
					int gMinY = Integer.MAX_VALUE;
					int gMaxY = Integer.MIN_VALUE;
					for (int dz = -R; dz <= R; dz++) {
						int nRow = (tz + dz) * TW;
						for (int dx = -R; dx <= R; dx++) {
							int dSq = dx * dx + dz * dz;
							if (dSq > R * R) continue;
							int nIdx = nRow + (tx + dx);
							byte k = trunkKind[nIdx];
							if (k == 1) {
								if (dSq < bestGlacierDistSq) bestGlacierDistSq = dSq;
								if (trunkMinY[nIdx] < gMinY) gMinY = trunkMinY[nIdx];
								if (trunkMaxY[nIdx] > gMaxY) gMaxY = trunkMaxY[nIdx];
							} else if (k == 2) {
								if (dSq < bestLandDistSq) bestLandDistSq = dSq;
							}
						}
					}
					boolean clearNearGlacierTrunk = glacierTrunkCount > 0 && bestGlacierDistSq <= R * R && bestGlacierDistSq < bestLandDistSq;
					boolean clearOrphanOverGlacier = colGlacierBody[tIdx] && bestLandDistSq > R * R;
					if (clearNearGlacierTrunk || clearOrphanOverGlacier) {
						int loY = clearNearGlacierTrunk
								? Math.max(minY + 2, gMinY - 1)
								: Math.max(minY + 2, colIceTopY[tIdx] - 1);
						int hiY = clearNearGlacierTrunk
								? Math.min(maxY - 2, gMaxY + 6)
								: Math.min(maxY - 2, colIceTopY[tIdx] + 24);
						if (!isInsideStructureBoxes(structureBoxes, wx, loY, hiY, wz)) {
							int iceTop = colGlacierBody[tIdx] ? colIceTopY[tIdx] : Integer.MIN_VALUE;
							BlockState fill = colGlacierSnow[tIdx] ? SNOW_BLOCK_STATE : PACKED_ICE_STATE;
							clearGlacierTreeColumn(centerChunk, wx, wz, loY, hiY, iceTop, fill, false, pos);
						}
					}
				}
			}
		}
	}

	/** Zwraca {@code true}, jeśli w oknie {@code trunkKind} istnieje pień lądowy bliżej niż {@code maxDistSq}. */
	private static boolean hasCloserLandTrunk(byte[] trunkKind, int tw, int cx, int cz, int maxDistSq) {
		final int R = 4;
		for (int dz = -R; dz <= R; dz++) {
			int nz = cz + dz;
			if (nz < 0 || nz >= tw) continue;
			int row = nz * tw;
			for (int dx = -R; dx <= R; dx++) {
				int nx = cx + dx;
				if (nx < 0 || nx >= tw) continue;
				if (trunkKind[row + nx] == 2 && (dx * dx + dz * dz) <= maxDistSq) {
					return true;
				}
			}
		}
		return false;
	}

	/** Czyści pnie/liście (oraz śnieg zalegający bezpośrednio na nich) w pionowym zakresie kolumny chunku. */
	private static void clearGlacierTreeColumn(
			ChunkAccess chunk,
			int wx,
			int wz,
			int loY,
			int hiY,
			int iceTopY,
			BlockState glacierFill,
			boolean removeLogs,
			BlockPos.MutableBlockPos pos
	) {
		LevelChunkSection[] secs = chunk.getSections();
		int minSecY = chunk.getMinSectionY();
		int lx = wx & 15;
		int lz = wz & 15;
		int secTop = Math.min(secs.length - 1, (hiY >> 4) - minSecY);
		int secBot = Math.max(0, (loY >> 4) - minSecY);
		for (int s = secTop; s >= secBot; s--) {
			LevelChunkSection sec = secs[s];
			if (sec.hasOnlyAir() || !sec.maybeHas(IS_LOG_OR_LEAVES)) {
				continue;
			}
			int secBaseY = (s + minSecY) << 4;
			int lyHi = Math.min(15, hiY - secBaseY);
			int lyLo = Math.max(0, loY - secBaseY);
			for (int ly = lyHi; ly >= lyLo; ly--) {
				BlockState st = sec.getBlockState(lx, ly, lz);
				boolean isLog = removeLogs && st.is(BlockTags.LOGS);
				boolean isNaturalLeaf = st.is(BlockTags.LEAVES)
						&& (!st.hasProperty(LeavesBlock.PERSISTENT) || !st.getValue(LeavesBlock.PERSISTENT));
				if (isLog || isNaturalLeaf) {
					int y = secBaseY + ly;
					BlockState replacement = (y <= iceTopY) ? glacierFill : AIR_STATE;
					chunk.setBlockState(pos.set(wx, y, wz), replacement, 2);
					if (y + 1 < chunk.getMaxY()) {
						BlockState above = chunk.getBlockState(pos.set(wx, y + 1, wz));
						if (above.is(Blocks.SNOW)) {
							chunk.setBlockState(pos, AIR_STATE, 2);
						}
					}
				}
			}
		}
	}

	/**
	 * Dwusześcienna interpolacja Catmull-Rom na poszerzonej siatce {@link #smoothSurfPad} z bezpiecznym
	 * ograniczeniem przeregulowania do zakresu {@code [minCenter - 0.35 .. maxCenter + 0.35]}.
	 */
	private float sampleBicubicSurf(
			int gx, int gz, float fx, float fz,
			float s00, float s10, float s01, float s11
	) {
		float[] pad = smoothSurfPad;
		int stride = surfPadSide;
		int r0 = gz * stride + gx;
		int r1 = r0 + stride;
		int r2 = r1 + stride;
		int r3 = r2 + stride;

		float c0 = catmullRom(pad[r0], pad[r0 + 1], pad[r0 + 2], pad[r0 + 3], fx);
		float c1 = catmullRom(pad[r1], pad[r1 + 1], pad[r1 + 2], pad[r1 + 3], fx);
		float c2 = catmullRom(pad[r2], pad[r2 + 1], pad[r2 + 2], pad[r2 + 3], fx);
		float c3 = catmullRom(pad[r3], pad[r3 + 1], pad[r3 + 2], pad[r3 + 3], fx);
		float val = catmullRom(c0, c1, c2, c3, fz);

		float minS = Math.min(Math.min(s00, s10), Math.min(s01, s11));
		float maxS = Math.max(Math.max(s00, s10), Math.max(s01, s11));
		return clamp(val, minS - 0.35f, maxS + 0.35f);
	}

	private static float catmullRom(float p0, float p1, float p2, float p3, float t) {
		float t2 = t * t;
		float t3 = t2 * t;
		return 0.5f * ((2.0f * p1)
				+ (-p0 + p2) * t
				+ (2.0f * p0 - 5.0f * p1 + 4.0f * p2 - p3) * t2
				+ (-p0 + 3.0f * p1 - 3.0f * p2 + p3) * t3);
	}

	private float sampleBicubicGradX(int gx, int gz, float fx, float fz) {
		float[] pad = smoothSurfPad;
		int stride = surfPadSide;
		int r0 = gz * stride + gx;
		int r1 = r0 + stride;
		int r2 = r1 + stride;
		int r3 = r2 + stride;

		float dc0 = catmullRomDeriv(pad[r0], pad[r0 + 1], pad[r0 + 2], pad[r0 + 3], fx);
		float dc1 = catmullRomDeriv(pad[r1], pad[r1 + 1], pad[r1 + 2], pad[r1 + 3], fx);
		float dc2 = catmullRomDeriv(pad[r2], pad[r2 + 1], pad[r2 + 2], pad[r2 + 3], fx);
		float dc3 = catmullRomDeriv(pad[r3], pad[r3 + 1], pad[r3 + 2], pad[r3 + 3], fx);
		return catmullRom(dc0, dc1, dc2, dc3, fz) * INV_CELL_SIZE;
	}

	private float sampleBicubicGradZ(int gx, int gz, float fx, float fz) {
		float[] pad = smoothSurfPad;
		int stride = surfPadSide;
		int r0 = gz * stride + gx;
		int r1 = r0 + stride;
		int r2 = r1 + stride;
		int r3 = r2 + stride;

		float c0 = catmullRom(pad[r0], pad[r0 + 1], pad[r0 + 2], pad[r0 + 3], fx);
		float c1 = catmullRom(pad[r1], pad[r1 + 1], pad[r1 + 2], pad[r1 + 3], fx);
		float c2 = catmullRom(pad[r2], pad[r2 + 1], pad[r2 + 2], pad[r2 + 3], fx);
		float c3 = catmullRom(pad[r3], pad[r3 + 1], pad[r3 + 2], pad[r3 + 3], fx);
		return catmullRomDeriv(c0, c1, c2, c3, fz) * INV_CELL_SIZE;
	}

	private static float catmullRomDeriv(float p0, float p1, float p2, float p3, float t) {
		float t2 = t * t;
		return 0.5f * ((-p0 + p2)
				+ (4.0f * p0 - 10.0f * p1 + 8.0f * p2 - 2.0f * p3) * t
				+ (-3.0f * p0 + 9.0f * p1 - 9.0f * p2 + 3.0f * p3) * t2);
	}

	/**
	 * Zbiera obwiednie chronionych powierzchniowych {@link StructurePiece} w promieniu {@link #STRUCTURE_MARGIN_BLOCKS}
	 * bloków od bieżącego chunka, odczytując bezblokadowo sąsiedztwo 3x3 chunków w {@link WorldGenLevel}.
	 * Zwraca {@code null} (bez alokacji), gdy żadna struktura nie nachodzi na to sąsiedztwo.
	 */
	public static List<BoundingBox> collectNearbyStructureBoxes(
			WorldGenLevel level,
			int chunkX,
			int chunkZ,
			int chunkMinX,
			int chunkMinZ
	) {
		int padMinX = chunkMinX - STRUCTURE_MARGIN_BLOCKS;
		int padMaxX = chunkMinX + 15 + STRUCTURE_MARGIN_BLOCKS;
		int padMinZ = chunkMinZ - STRUCTURE_MARGIN_BLOCKS;
		int padMaxZ = chunkMinZ + 15 + STRUCTURE_MARGIN_BLOCKS;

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
						if (start == null || !start.isValid()) continue;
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
						if (start == null || !start.isValid()) continue;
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
		double outerMargin = Math.min(STRUCTURE_MARGIN_BLOCKS, Math.max(8.0, 4.0 + localThickness * 1.25));
		float minDistSq = Float.POSITIVE_INFINITY;
		for (int i = 0, n = boxes.size(); i < n; i++) {
			BoundingBox pb = boxes.get(i);
			if (pb.maxY() < surfaceY - 14) continue; // głęboko położony element podziemny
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
		return (float) smoothstep(2.0, outerMargin, dist);
	}

	/**
	 * Dobiera konkretny blok lodu lub śniegu dla wokselu {@code (wx, y, wz)} w obrębie lodowca,
	 * uwzględniając podwodny kil, szczeliny, pionowy klif cielenia, czapę firnową oraz pasma ogiwów i strat.
	 */
	private static BlockState selectGlacierBlock(
			int wx,
			int y,
			int wz,
			int refBase,
			int waterLevel,
			int bottomY,
			int groundY,
			int topY,
			int wallSpan,
			ColumnSample sample,
			long seed
	) {
		long bh = mix64(seed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ (y * 83492791L));

		float relY = (float) (y - refBase) / Math.max(1.0f, wallSpan);
		double strata = fastSin(y * 0.22 + sample.flowPhase * 0.10 + fastSin(wx * 0.055 - wz * 0.05) * 1.25);

		// Rzeźbiony głęboki podwodny kil lodowca: świetlisty BLUE_ICE z subtelnym żyłkowaniem PACKED_ICE
		// oraz krystalicznymi akcentami ICE na najniżej zwisających czubkach kila
		if (waterLevel != Integer.MIN_VALUE && y < waterLevel) {
			if (y == bottomY && bottomY > groundY + 1 && (bh & 3L) == 0L) {
				return ICE_STATE;
			}
			return strata < -0.58 ? PACKED_ICE_STATE : BLUE_ICE_STATE;
		}

		if (sample.isCrevasse && y >= topY - 5) {
			return strata > -0.45 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		}

		if (sample.isThrustCliff) {
			// Pionowa ściana nasunięcia z białego/jasnego lodu lodowcowego (styl klifu cielenia w jasnej palecie):
			// gruby śnieżny nawis na koronie, chłodny cień w żłobieniach i wyraźne warstwy ścinania SNOW_BLOCK / PACKED_ICE / ICE
			if (y >= topY - 1) {
				return SNOW_BLOCK_STATE;
			}
			if (sample.isFluteRecess) {
				double fluteBand = fastSin(y * 0.34 + (wx * 0.06 - wz * 0.07));
				return fluteBand < -0.58 ? BLUE_ICE_STATE : (fluteBand > 0.35 ? ICE_STATE : PACKED_ICE_STATE);
			}
			double shearBand = fastSin(y * 0.38 + (wx * 0.07 + wz * 0.06) + fastSin(wx * 0.045 - wz * 0.055) * 1.35);
			if (y == topY - 2 && shearBand > -0.40) {
				return SNOW_BLOCK_STATE;
			}
			if (shearBand > 0.15) {
				return SNOW_BLOCK_STATE;
			}
			if (shearBand < -0.62 && (bh & 3L) != 0L) {
				return ICE_STATE;
			}
			return PACKED_ICE_STATE;
		}

		if (sample.isSheerCliff) {
			if (y <= refBase + 2) {
				return BLUE_ICE_STATE;
			}
			// Organicznie falująca linia błękitnego lodu u podstawy ściany + skośne pasma sprasowania i krystaliczne żyłki
			double wallWave = fastSin(wx * 0.075 - wz * 0.065 + ((seed >>> 13) & 255)) * 0.08
					+ fastCos(wx * 0.14 + wz * 0.11 + ((seed >>> 21) & 255)) * 0.04;
			double diagStrata = fastSin(y * 0.27 + (wx * 0.09 - wz * 0.08) + fastSin(wx * 0.045 + wz * 0.05) * 1.45);
			if (sample.isFluteRecess) {
				if (relY < 0.78f + (float) wallWave) {
					return (diagStrata < -0.68 && (bh & 3L) == 0L) ? ICE_STATE : BLUE_ICE_STATE;
				}
				return PACKED_ICE_STATE;
			}
			if (relY < 0.25f + (float) wallWave || strata > 0.64 || diagStrata > 0.74) {
				return BLUE_ICE_STATE;
			}
			if (diagStrata < -0.78 && relY > 0.30f && relY < 0.85f && (bh & 3L) != 0L) {
				return ICE_STATE;
			}
			return PACKED_ICE_STATE;
		}

		// Czysty rdzeń lodowy lodowca (warstwa śniegu jest kładziona osobno powyżej iceCoreTop):
		// Na odsłoniętym nagim jęzorze bogata mieszanka zwietrzałego PACKED_ICE, żyłek BLUE_ICE i pasm krystalicznego ICE
		if (!sample.hasSnowLayer && y >= topY - 1) {
			double veinNoise = fastSin(wx * 0.11 + wz * 0.09 + ((seed >>> 9) & 255)) * 0.42
					+ fastCos(wx * 0.19 - wz * 0.15 + ((seed >>> 19) & 255)) * 0.28;
			double glazeNoise = fastSin(wx * 0.085 - wz * 0.105 + ((seed >>> 15) & 255)) * 0.58
					+ fastCos(wx * 0.145 + wz * 0.125 + ((seed >>> 27) & 255)) * 0.42;
			float blueProb = (float) smoothstep(-0.10, -0.76, sample.ogiveWave + veinNoise);
			float dither = (bh & 255L) / 255.0f;
			if (blueProb > dither * 0.85f + 0.15f) {
				return BLUE_ICE_STATE;
			}
			if (y == topY && glazeNoise > 0.56 && (bh & 3L) != 0L) {
				return ICE_STATE;
			}
			return PACKED_ICE_STATE;
		}
		if ((waterLevel != Integer.MIN_VALUE && y <= waterLevel) || relY < 0.38f || strata > 0.45) {
			return BLUE_ICE_STATE;
		}
		return PACKED_ICE_STATE;
	}

	/** Dobiera blok skalny/osadowy dla wału moreny na podstawie deterministycznego hasha pozycji. */
	private static BlockState selectMoraineRock(long hash, boolean isTop) {
		int r = (int) (hash & 7L);
		return switch (r) {
			case 0, 1 -> GRAVEL_STATE;
			case 2, 3 -> COBBLESTONE_STATE;
			case 4 -> ANDESITE_STATE;
			case 5 -> TUFF_STATE;
			case 6 -> isTop ? COARSE_DIRT_STATE : STONE_STATE;
			default -> STONE_STATE;
		};
	}

	/**
	 * Próbkuje proceduralne, oderwane góry lodowe dryfujące w jeziorze przed klifem cielenia
	 * i w razie trafienia wpisuje ich wysokość nad taflą oraz podwodny kil do {@code out}.
	 */
	private static void sampleCalvedIceberg(
			int wx,
			int wz,
			long seed,
			float distInFront,
			float wallHeight,
			int waterLevel,
			double bedInterp,
			ColumnSample out
	) {
		double cellScale = 15.0;
		int cx = Math.floorDiv(wx, (int) cellScale);
		int cz = Math.floorDiv(wz, (int) cellScale);
		float distAtten = (float) (1.0 - smoothstep(30.0, 68.0, distInFront));
		if (distAtten <= 0.02f) return;

		float bestHeight = 0.0f;
		double bestNormDist = 1.0;

		// Sprawdzenie sąsiedztwa 3x3 komórek siatki losowania gór lodowych
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int gx = cx + dx;
				int gz = cz + dz;
				long h = mix64(seed ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
				float spawnChance = (distInFront < 24.0f ? 0.28f : 0.14f) * distAtten;
				float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
				if (roll > spawnChance) continue;

				double px = (gx + 0.18 + 0.64 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellScale;
				double pz = (gz + 0.18 + 0.64 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellScale;

				double angle = (h & 0xFFL) * (Math.PI * 2.0 / 256.0);
				double ca = fastCos(angle);
				double sa = fastSin(angle);
				double rx = (wx - px) * ca + (wz - pz) * sa;
				double rz = -(wx - px) * sa + (wz - pz) * ca;

				double radA = 2.6 + 3.4 * (((h >>> 16) & 0xFFL) / 255.0);
				double radB = radA * (0.52 + 0.38 * (((h >>> 32) & 0xFFL) / 255.0));
				double normDist = fastHypot(rx / radA, rz / radB);

				if (normDist < 1.0) {
					double tilt = 0.72 + 0.38 * (rx / radA);
					float sizeFade = 0.65f + 0.35f * distAtten;
					float peak = Math.min(8.0f, (2.2f + wallHeight * 0.18f) * sizeFade) * (float) Math.max(0.35, tilt);
					float bergH = peak * (float) Math.pow(1.0 - normDist, 0.70);
					if (bergH > bestHeight) {
						bestHeight = bergH;
						bestNormDist = normDist;
					}
				}
			}
		}

		if (bestHeight > 0.70f) {
			out.hasIce = true;
			out.isIceberg = true;
			out.isDirtyIceberg = false;
			out.iceTopY = waterLevel + Math.round(bestHeight);
			// Naturalnie zwężający się podwodny kil z BLUE_ICE bezpośrednio pod górą lodową (bez płaskiego podwodnego „talerza”)
			double centerWeight = Math.max(0.22, 1.0 - bestNormDist * 0.78);
			int keelDepth = Math.max(1, (int) Math.round(centerWeight * (1.8 + bestHeight * 0.85)));
			out.iceBottomY = Math.max((int) Math.floor(bedInterp) + 1, waterLevel - keelDepth);
			out.wallIntensity = (byte) Math.min(80, Math.round(bestHeight * 10.0f));
		}
	}

	/**
	 * Próbkuje drobne pływające bryły lodu (tzw. growlery / krę) unoszące się bliżej ściany cielenia
	 * i wypełnia wynikową próbkę kolumny wraz z ewentualną cienką czapą śniegu.
	 */
	private static void sampleFloatingGrowlers(
			int wx,
			int wz,
			long seed,
			float distInFront,
			int waterLevel,
			double bedInterp,
			ColumnSample out
	) {
		double driftWave = 0.5
				+ 0.28 * fastSin(wx * 0.065 + wz * 0.042 + ((seed >>> 12) & 255))
				+ 0.22 * fastCos(wx * 0.048 - wz * 0.075 + ((seed >>> 20) & 255));
		float distMod = (float) (1.10 * (1.0 - smoothstep(12.0, 30.0, distInFront)));
		if (distMod <= 0.05f) return;

		float bestHeight = -1.0f;

		// Rzutowanie eliptycznych brył w gęstszej siatce 7x7 bloków modulowanej falą dryfu
		int cellA = 7;
		int cx = Math.floorDiv(wx, cellA);
		int cz = Math.floorDiv(wz, cellA);
		float chanceA = (float) Math.min(0.75, (0.26 + driftWave * 0.28) * distMod);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int gx = cx + dx;
				int gz = cz + dz;
				long h = mix64(seed ^ 0x6A09E667F3BCC909L ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
				float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
				if (roll > chanceA) continue;

				double px = (gx + 0.16 + 0.68 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellA;
				double pz = (gz + 0.16 + 0.68 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellA;
				double angle = (h & 0xFFL) * (Math.PI * 2.0 / 256.0);
				double ca = fastCos(angle);
				double sa = fastSin(angle);
				double rx = (wx - px) * ca + (wz - pz) * sa;
				double rz = -(wx - px) * sa + (wz - pz) * ca;

				double radA = 1.45 + 1.55 * (((h >>> 16) & 0xFFL) / 255.0);
				double radB = radA * (0.50 + 0.42 * (((h >>> 32) & 0xFFL) / 255.0));
				double normDist = fastHypot(rx / radA, rz / radB);

				if (normDist < 1.0) {
					float peak = 0.55f + 1.45f * (((h >>> 56) & 0xFFL) / 255.0f);
					float hVal = peak * (float) Math.pow(1.0 - normDist, 0.55);
					if (hVal > bestHeight) {
						bestHeight = hVal;
					}
				}
			}
		}

		if (bestHeight >= 0.30f) {
			out.hasIce = true;
			out.isGrowler = true;
			out.isDirtyIceberg = false;
			int fullAbove = (int) Math.floor(bestHeight);
			int layers = Math.round((bestHeight - fullAbove) * 6.0f);
			if (fullAbove == 0 && layers < 2) layers = 2;
			if (layers >= 7) {
				fullAbove++;
				layers = 0;
			}
			out.iceTopY = waterLevel + fullAbove;
			out.snowCapLayers = layers;
			out.iceBottomY = Math.max((int) Math.floor(bedInterp) + 1, waterLevel - (fullAbove >= 1 ? 2 : 1));
			out.wallIntensity = (byte) Math.min(40, Math.max(8, Math.round(bestHeight * 14.0f)));
		}
	}

	/**
	 * Próbkuje dwuliniowo odległość proglacjalną (w blokach) z rozszerzonej siatki {@code proglacialPad},
	 * zwracając {@code fallbackDist} dla współrzędnych poza zakresem bufora.
	 */
	private float sampleProglacialDistPadded(double worldX, double worldZ, float fallbackDist) {
		double relCellX = (worldX - minBlockX) * INV_CELL_SIZE + PROGLACIAL_PAD_CELLS;
		double relCellZ = (worldZ - minBlockZ) * INV_CELL_SIZE + PROGLACIAL_PAD_CELLS;
		int gx = (int) Math.floor(relCellX);
		int gz = (int) Math.floor(relCellZ);
		if (gx < 0 || gx >= proglacialPadSide - 1 || gz < 0 || gz >= proglacialPadSide - 1) {
			return fallbackDist;
		}
		float fx = (float) (relCellX - gx);
		float fz = (float) (relCellZ - gz);
		int idx00 = gz * proglacialPadSide + gx;
		int idx01 = idx00 + proglacialPadSide;
		int cap = PROGLACIAL_MAX_BLOCKS + 12;
		int p00 = Math.min(cap, proglacialPad[idx00]);
		int p10 = Math.min(cap, proglacialPad[idx00 + 1]);
		int p01 = Math.min(cap, proglacialPad[idx01]);
		int p11 = Math.min(cap, proglacialPad[idx01 + 1]);
		float d0 = p00 + (p10 - p00) * fx;
		float d1 = p01 + (p11 - p01) * fx;
		return d0 + (d1 - d0) * fz;
	}

	/**
	 * Wyznacza wysokość hydrostatycznego podłoża pod lodem — nad głębokimi jeziorami podnosi je tuż poniżej lustra wody,
	 * aby solver SIA traktował pływające czoło zgodnie z wypornością.
	 */
	private static float hydBedAt(float b, short lw) {
		return (lw != UNSET_LAKE && b < lw) ? (lw - Math.min(2.5f, (lw - b) * 0.08f)) : b;
	}

	/**
	 * Próbkuje ważoną odległość w głąb lodowca od ściany cielenia na podstawie czterech narożników komórki,
	 * pomijając komórki nieobjęte strefą klifu ({@code >= 120}).
	 */
	private float sampleCliffBackDist(
			int idx00, int idx10, int idx01, int idx11,
			float w00, float w10, float w01, float w11,
			float edgeThreshold
	) {
		int cb00 = cliffBackDist[idx00];
		int cb10 = cliffBackDist[idx10];
		int cb01 = cliffBackDist[idx01];
		int cb11 = cliffBackDist[idx11];
		float sum = 0.0f;
		float wSum = 0.0f;
		if (cb00 < 120) { sum += cb00 * w00; wSum += w00; }
		if (cb10 < 120) { sum += cb10 * w10; wSum += w10; }
		if (cb01 < 120) { sum += cb01 * w01; wSum += w01; }
		if (cb11 < 120) { sum += cb11 * w11; wSum += w11; }
		if (wSum <= 0.01f) {
			return 999.0f;
		}
		return Math.max(0.0f, (sum / wSum) - edgeThreshold * CELL_SIZE);
	}

	/**
	 * Oblicza płynne, proporcjonalne do wysokości ściany wyoblenie korony lodowca w dół ({@code ~15%} wysokości
	 * z łagodną modulacją wzdłuż klifu), rozciągające się od czoła ściany ({@code distBack = 0}) w głąb lodowca
	 * na szerokość rosnącą proporcjonalnie do spadku ({@code 5.5..18.5} bloku).
	 * <p>
	 * Wywoływane z identycznymi parametrami w Przypadku A i C, dzięki czemu przejście między strefą klifu
	 * a trzonem lodowca jest w 100% ciągłe bez żadnych schodków.
	 */
	private static float computeCliffCrownBroadDrop(
			float distBack,
			float wallRefH,
			int wx,
			int wz,
			long worldSeed
	) {
		if (distBack >= 20.0f || wallRefH <= 2.5f) {
			return 0.0f;
		}
		float avail = Math.max(0.0f, wallRefH - 3.5f);
		float scaleIn = (float) smoothstep(2.5, 5.5, wallRefH);
		double alongMod = 1.0
				+ fastSin(wx * 0.036 + wz * 0.029 + ((worldSeed >>> 11) & 255)) * 0.10
				+ fastCos(wx * 0.021 - wz * 0.034 + ((worldSeed >>> 19) & 255)) * 0.06;
		float broadDrop = Math.min(7.0f, avail * 0.15f) * scaleIn * (float) alongMod;
		if (broadDrop <= 0.01f) {
			return 0.0f;
		}
		float archWidth = Math.max(5.5f, Math.min(18.5f, 4.2f + broadDrop * 1.85f));
		if (distBack >= archWidth) {
			return 0.0f;
		}
		float u = 1.0f - distBack / archWidth;
		return broadDrop * (float) Math.pow(u, 2.20);
	}

	/**
	 * Wyznacza deterministyczną, bezszwową w skali świata wysokość delikatnych nawiewów śnieżnych ({@code 0.08..0.46} bloku,
	 * tj. {@code 1..4} warstwy) dla zaśnieżonych polan, równin, tajg i łagodnych łąk poza lodowcami.
	 */
	private static float computePlainSnowDrift(int wx, int wz, long worldSeed) {
		double s1 = (worldSeed >>> 7) & 255L;
		double s2 = (worldSeed >>> 15) & 255L;
		double s3 = (worldSeed >>> 23) & 255L;
		double warpX = fastSin(wx * 0.031 + wz * 0.024 + s1) * 5.0;
		double warpZ = fastCos(wx * 0.027 - wz * 0.033 + s2) * 5.0;
		double ux = wx + warpX;
		double uz = wz + warpZ;
		double broad = 0.5 + 0.5 * (fastSin(ux * 0.095 + uz * 0.072 + s1) * 0.62
				+ fastCos(ux * 0.064 - uz * 0.108 + s2) * 0.38);
		double ripple = 0.5 + 0.5 * fastSin(ux * 0.21 - uz * 0.17 + s3);
		double val = broad * 0.78 + ripple * 0.22;
		return (float) (0.08 + 0.38 * Math.pow(val, 1.35));
	}

	/**
	 * Oblicza głęboki, organicznie nachylony (~45°) podwodny spód Y jęzora lodowca cielącego się do jeziora
	 * jako gładką funkcję odległości w głąb od czoła klifu ({@code distBack}), zastępując pionowe 90°
	 * podwodne „kurtyny” rzeźbionym, wypornym kilem z niebieskiego lodu schodzącym ku dnu jeziora.
	 */
	private static int computeUnderwaterKeelBottomY(int wx, int wz, int waterLevel, float distBack, long seed) {
		if (distBack > 44.0f) {
			return Integer.MIN_VALUE;
		}
		double bellyWave = Math.sin(wx * 0.082 + wz * 0.064 + ((seed >>> 7) & 255)) * 2.0
				+ Math.cos(wx * 0.155 - wz * 0.125 + ((seed >>> 15) & 255)) * 1.1;
		double keelRib = Math.sin(wx * 0.34 - wz * 0.29 + ((seed >>> 21) & 255)) * 0.85;
		float keelDepth = 2.8f + distBack * 1.18f + distBack * distBack * 0.018f + (float) (bellyWave + keelRib);
		return waterLevel - Math.max(2, Math.round(keelDepth));
	}

	/**
	 * Wygładza rozwiązaną przez SIA górną powierzchnię lodowca {@code S = hydBed + ice} za pomocą 8 izotropowych
	 * 9-punktowych przebiegów Laplasjanu, zasypując drobne wewnętrzne dołki i płynnie przechodząc nad nierównym
	 * podłożem, dzięki czemu pola firnowe i jęzory dolinne układają się gładko bez kraterów, pierścieni i ostrych stożków.
	 */
	private static void smoothGlacierSurface(
			float[] ice,
			float[] bed,
			float[] hydBed,
			short[] lakeW,
			float[] surf,
			float[] nextSurf,
			int w,
			int h,
			float scale,
			float maxThickness
	) {
		int area = w * h;
		float effScale = Math.max(0.5f, scale);

		// 1. Zasypanie małych, zamkniętych 1-2-komórkowych zagłębień na suchym lądzie wewnątrz niecek firnowych, aby uniknąć kraterów w lodzie
		for (int pass = 0; pass < 2; pass++) {
			System.arraycopy(ice, 0, nextSurf, 0, area);
			for (int gz = 1; gz < h - 1; gz++) {
				int row = gz * w;
				for (int gx = 1; gx < w - 1; gx++) {
					int idx = row + gx;
					if (ice[idx] > 0.0f || lakeW[idx] != UNSET_LAKE) continue;
					int iceNbrs = 0;
					float sSum = 0.0f;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + DZ8[d] * w + DX8[d];
						if (ice[nIdx] > 0.0f) {
							iceNbrs++;
							sSum += hydBed[nIdx] + ice[nIdx];
						}
					}
					if (iceNbrs >= 5) {
						float avgS = sSum / iceNbrs;
						if (avgS > hydBed[idx] + 0.8f) {
							nextSurf[idx] = Math.min(maxThickness, avgS - hydBed[idx]);
						}
					}
				}
			}
			System.arraycopy(nextSurf, 0, ice, 0, area);
		}

		// 2. Zablokowanie minimalnej wysokości krawędzi klifu cielenia, aby wygładzanie nigdy nie obniżyło wolnej burty ściany
		short[] cliffLakeRef = new short[area];
		Arrays.fill(cliffLakeRef, UNSET_LAKE);
		for (int gz = 1; gz < h - 1; gz++) {
			int row = gz * w;
			for (int gx = 1; gx < w - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f) continue;
				for (int d = 0; d < 8; d++) {
					int nIdx = idx + DZ8[d] * w + DX8[d];
					short nlw = lakeW[nIdx];
					if (nlw != UNSET_LAKE && ice[nIdx] <= 0.0f && bed[nIdx] < nlw - 0.4f) {
						if (cliffLakeRef[idx] == UNSET_LAKE || nlw > cliffLakeRef[idx]) {
							cliffLakeRef[idx] = nlw;
						}
					}
				}
			}
		}

		for (int i = 0; i < area; i++) {
			surf[i] = hydBed[i] + ice[i];
		}

		// 3. 8 izotropowych 9-punktowych przebiegów wygładzania Laplasjanem górnej powierzchni S dla wszystkich komórek z lodem
		for (int pass = 0; pass < 8; pass++) {
			System.arraycopy(surf, 0, nextSurf, 0, area);
			for (int gz = 1; gz < h - 1; gz++) {
				int row = gz * w;
				for (int gx = 1; gx < w - 1; gx++) {
					int idx = row + gx;
					if (ice[idx] <= 0.0f) continue;
					float curS = surf[idx];
					float sum = curS * 2.0f;
					float wSum = 2.0f;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + DZ8[d] * w + DX8[d];
						float baseW = d < 4 ? 1.0f : 0.5f;
						if (ice[nIdx] > 0.0f) {
							sum += surf[nIdx] * baseW;
							wSum += baseW;
						} else if (lakeW[nIdx] == UNSET_LAKE && bed[nIdx] < curS) {
							// Otwarta sucha krawędź czoła: delikatne złagodzenie brzegu w stronę dna doliny
							float edgeW = baseW * 0.28f;
							sum += bed[nIdx] * edgeW;
							wSum += edgeW;
						}
					}
					float smoothed = sum / wSum;
					short clw = cliffLakeRef[idx];
					if (clw != UNSET_LAKE) {
						smoothed = Math.max(smoothed, clw + 11.5f * effScale);
					}
					nextSurf[idx] = smoothed;
				}
			}
			System.arraycopy(nextSurf, 0, surf, 0, area);
		}

		// 4. Przeliczenie wygładzonej powierzchni S z powrotem na miąższość H; wystające iglice skalne naturalnie tworzą nunataki
		for (int i = 0; i < area; i++) {
			if (ice[i] <= 0.0f) continue;
			float newH = surf[i] - hydBed[i];
			if (cliffLakeRef[i] != UNSET_LAKE) {
				ice[i] = clamp(newH, 4.0f * effScale, maxThickness);
			} else if (newH < 0.35f) {
				ice[i] = 0.0f;
			} else {
				ice[i] = Math.min(maxThickness, newH);
			}
		}
	}

	/**
	 * Oblicza izotropową odległość 8-sąsiedzką (w blokach) od suchego brzegu w głąb zalanych komórek jezior Priority-Flood.
	 */
	private static short[] computeLakeShoreDistance(short[] lakeW, float[] bed, int w, int h) {
		int area = w * h;
		short[] dist = new short[area];
		Arrays.fill(dist, (short) 1000);
		int[] queue = new int[area * 2];
		int head = 0;
		int tail = 0;

		for (int i = 0; i < area; i++) {
			short lw = lakeW[i];
			if (lw == UNSET_LAKE || bed[i] >= lw) {
				dist[i] = 0;
				queue[tail++] = i;
			}
		}

		while (head < tail) {
			int cur = queue[head++];
			int curD = dist[cur];
			if (curD >= 96) continue;
			int cx = cur % w;
			int cz = cur / w;
			for (int d = 0; d < 8; d++) {
				int nx = cx + DX8[d];
				int nz = cz + DZ8[d];
				if (nx < 0 || nx >= w || nz < 0 || nz >= h) continue;
				int nIdx = nz * w + nx;
				int nextD = curD + (d < 4 ? 8 : 11);
				if (dist[nIdx] > nextD) {
					dist[nIdx] = (short) nextD;
					if (tail < queue.length) {
						queue[tail++] = nIdx;
					}
				}
			}
		}
		return dist;
	}

	/**
	 * Oblicza odległość (w blokach, do 24 bloków) od zalanych komórek jeziora na przyległy brzeg lądowy.
	 */
	private static short[] computeLandToLakeDistance(short[] lakeW, float[] bed, int w, int h) {
		int area = w * h;
		short[] dist = new short[area];
		Arrays.fill(dist, (short) 1000);
		int[] queue = new int[area];
		int head = 0;
		int tail = 0;

		for (int i = 0; i < area; i++) {
			short lw = lakeW[i];
			if (lw != UNSET_LAKE && bed[i] < lw - 0.5f) {
				dist[i] = 0;
				queue[tail++] = i;
			}
		}

		while (head < tail) {
			int cur = queue[head++];
			int nextD = dist[cur] + CELL_SIZE;
			if (nextD > 24) continue;
			int cx = cur % w;
			int cz = cur / w;
			for (int d = 0; d < 8; d++) {
				int nx = cx + DX8[d];
				int nz = cz + DZ8[d];
				if (nx < 0 || nx >= w || nz < 0 || nz >= h) continue;
				int nIdx = nz * w + nx;
				if (dist[nIdx] > nextD) {
					dist[nIdx] = (short) nextD;
					queue[tail++] = nIdx;
				}
			}
		}
		return dist;
	}

	/**
	 * Przebieg rzeźbiący dla alpejskich lodowców kończących się w jeziorach:
	 * <ol>
	 *   <li>Odłamuje (cieli) cienkie pływające obrzeża wysunięte zbyt daleko na jezioro.</li>
	 *   <li>Wysuwa uziemione czoła przybrzeżne o 1–2 komórki (8–16 bloków) W GŁĄB głębokiej wody jeziora,
	 *       dzięki czemu klify cielenia NIGDY nie zatrzymują się na suchym, trawiastym brzegu.</li>
	 *   <li>Rzutuje górną powierzchnię lodowca dolinnego na zewnątrz pod łagodnym nachyleniem jęzora (~0.095)
	 *       ku okazałej, pionowej ścianie cielenia o wysokości 12–25 bloków spadającej wprost do jeziora.</li>
	 * </ol>
	 */
	private static void advanceAndSculptCalvingCliffs(
			float[] ice,
			float[] bed,
			float[] hydBed,
			short[] lakeW,
			short[] lakeShoreDist,
			boolean[] damWallMask,
			float[] surfScratch,
			float[] tmpScratch,
			int w,
			int h,
			float scale,
			float maxThickness,
			boolean isLitho
	) {
		int area = w * h;
		float effScale = Math.max(0.5f, scale);
		float calveMinH = (isLitho ? 5.2f : 4.2f) * effScale;
		int maxCalveDist = isLitho ? 56 : 40;

		// 1. Odcięcie cienkich pływających obrzeży i nadmiernie wysuniętych jęzorów na jeziorze
		for (int i = 0; i < area; i++) {
			if (damWallMask != null && damWallMask[i]) {
				continue;
			}
			short lw = lakeW[i];
			if (lw != UNSET_LAKE && bed[i] < lw && ice[i] > 0.0f) {
				if (ice[i] < calveMinH || lakeShoreDist[i] > maxCalveDist) {
					ice[i] = 0.0f;
				}
			}
		}

		// 2. Wysunięcie przybrzeżnych czół lodowców o 1-2 komórki (8-16b) poza trawiasty brzeg W GŁĄB głębokiej wody
		//    (wyłącznie tam, gdzie przed czołem pozostaje otwarta głęboka woda, aby małe stawy pozostały niezamknięte)
		for (int pass = 0; pass < 2; pass++) {
			int maxStepShoreDist = pass == 0 ? 12 : 20;
			int minOpenWaterAhead = pass == 0 ? 1 : 2;
			System.arraycopy(ice, 0, tmpScratch, 0, area);
			for (int gz = 2; gz < h - 2; gz++) {
				int row = gz * w;
				for (int gx = 2; gx < w - 2; gx++) {
					int idx = row + gx;
					if (ice[idx] > 0.0f) continue;
					short lw = lakeW[idx];
					if (lw == UNSET_LAKE || bed[idx] >= lw - 0.6f || lakeShoreDist[idx] > maxStepShoreDist) {
						continue;
					}

					int glacierNeighbors = 0;
					boolean orthoGlacier = false;
					float bestParentS = Float.NEGATIVE_INFINITY;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + DZ8[d] * w + DX8[d];
						float nh = ice[nIdx];
						if (nh >= 2.8f) {
							float ns = hydBed[nIdx] + nh;
							if (ns >= lw + 3.2f) {
								glacierNeighbors++;
								if (d < 4) orthoGlacier = true;
								if (ns > bestParentS) bestParentS = ns;
							}
						}
					}
					if (!orthoGlacier && glacierNeighbors < 2) continue;

					int openAhead = 0;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + DZ8[d] * w + DX8[d];
						if (lakeW[nIdx] == lw && bed[nIdx] < lw - 1.4f && ice[nIdx] <= 0.0f
								&& lakeShoreDist[nIdx] >= lakeShoreDist[idx]) {
							openAhead++;
						}
					}
					if (openAhead >= minOpenWaterAhead) {
						float targetH = Math.max(calveMinH + 1.5f, (bestParentS - 0.75f) - hydBed[idx]);
						tmpScratch[idx] = Math.min(maxThickness, targetH);
					}
				}
			}
			System.arraycopy(tmpScratch, 0, ice, 0, area);
		}

		// 3. Usunięcie drobnych, odizolowanych skrawków przy brzegu pozostałych po cieleniu
		prunePostCalvingSpecks(ice, w, h, POST_CALVING_MIN_CELLS);

		// 4. Wielokrotny BFS w głąb lodu (0..6 komórek = 0..48b) od aktywnych komórek klifu cielenia
		byte[] cliffDist = new byte[area];
		Arrays.fill(cliffDist, (byte) 127);
		short[] refLake = new short[area];
		Arrays.fill(refLake, UNSET_LAKE);
		int[] queue = new int[area];
		int head = 0;
		int tail = 0;

		for (int gz = 1; gz < h - 1; gz++) {
			int row = gz * w;
			for (int gx = 1; gx < w - 1; gx++) {
				int idx = row + gx;
				if (ice[idx] <= 0.0f) continue;
				short touchLw = UNSET_LAKE;
				for (int d = 0; d < 8; d++) {
					int nIdx = idx + DZ8[d] * w + DX8[d];
					short nlw = lakeW[nIdx];
					if (nlw != UNSET_LAKE && ice[nIdx] <= 0.0f && bed[nIdx] < nlw - 0.4f) {
						if (touchLw == UNSET_LAKE || nlw > touchLw) {
							touchLw = nlw;
						}
					}
				}
				if (touchLw != UNSET_LAKE) {
					cliffDist[idx] = 0;
					refLake[idx] = touchLw;
					queue[tail++] = idx;
				}
			}
		}

		if (tail == 0) {
			return;
		}

		while (head < tail) {
			int cur = queue[head++];
			int nextD = cliffDist[cur] + 1;
			if (nextD > 7) continue;
			int cx = cur % w;
			int cz = cur / w;
			for (int d = 0; d < 4; d++) {
				int nx = cx + DX4[d];
				int nz = cz + DZ4[d];
				if (nx <= 0 || nx >= w - 1 || nz <= 0 || nz >= h - 1) continue;
				int nIdx = nz * w + nx;
				if (ice[nIdx] > 0.0f && cliffDist[nIdx] > nextD) {
					cliffDist[nIdx] = (byte) nextD;
					refLake[nIdx] = refLake[cur];
					queue[tail++] = nIdx;
				}
			}
		}

		// 5. Pomiar wysokości zasilającego lodowca powyżej i wyprojektowanie okazałej, łagodnie nachylonej półki cielenia
		float[] upslopePeakS = new float[area];
		for (int i = 0; i < area; i++) {
			float s = hydBed[i] + ice[i];
			surfScratch[i] = s;
			upslopePeakS[i] = s;
		}
		for (int pass = 0; pass < 6; pass++) {
			System.arraycopy(upslopePeakS, 0, tmpScratch, 0, area);
			for (int gz = 1; gz < h - 1; gz++) {
				int row = gz * w;
				for (int gx = 1; gx < w - 1; gx++) {
					int idx = row + gx;
					if (cliffDist[idx] > 6 || ice[idx] <= 0.0f) continue;
					float best = upslopePeakS[idx];
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + DZ8[d] * w + DX8[d];
						if (ice[nIdx] > 0.0f && upslopePeakS[nIdx] > best) {
							best = upslopePeakS[nIdx];
						}
					}
					tmpScratch[idx] = best;
				}
			}
			System.arraycopy(tmpScratch, 0, upslopePeakS, 0, area);
		}

		// Rzutowanie górnej powierzchni rynny lodowcowej na zewnątrz pod łagodnym spadkiem ~0.095 (~0.76b na 8-blokową komórkę)
		for (int pass = 0; pass < 5; pass++) {
			System.arraycopy(surfScratch, 0, tmpScratch, 0, area);
			for (int gz = 1; gz < h - 1; gz++) {
				int row = gz * w;
				for (int gx = 1; gx < w - 1; gx++) {
					int idx = row + gx;
					int cd = cliffDist[idx];
					if (cd > 5 || ice[idx] <= 0.0f) continue;
					float bestProj = surfScratch[idx];
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + DZ8[d] * w + DX8[d];
						if (ice[nIdx] > 0.0f && cliffDist[nIdx] >= cd) {
							float cand = surfScratch[nIdx] - DIST8[d] * 0.76f;
							if (cand > bestProj) {
								bestProj = cand;
							}
						}
					}
					float wProj = 1.0f - (float) smoothstep(2.5, 5.8, cd);
					tmpScratch[idx] = surfScratch[idx] + (bestProj - surfScratch[idx]) * wProj;
				}
			}
			System.arraycopy(tmpScratch, 0, surfScratch, 0, area);
		}

		// Wymuszenie okazałej minimalnej wolnej burty pionowego klifu cielenia (12..25b) płynnie wtopionej w górny lodowiec
		for (int i = 0; i < area; i++) {
			int cd = cliffDist[i];
			if (cd > 4 || ice[i] <= 0.0f || refLake[i] == UNSET_LAKE) continue;
			boolean isDamWall = damWallMask != null && damWallMask[i];
			float lw = refLake[i];
			float feedingRise = Math.max(0.0f, upslopePeakS[i] - lw);
			float minFreeboard = isDamWall ? GLACIER_IMPOUND_EDGE_CLEARANCE : 12.0f;
			float targetFreeboard = clamp(feedingRise * 0.50f, minFreeboard, isLitho ? 25.0f : 20.0f) * effScale;
			float capS = isDamWall
					? Math.max(lw + GLACIER_IMPOUND_EDGE_CLEARANCE, upslopePeakS[i] - 0.4f)
					: Math.max(lw + 11.5f * effScale, upslopePeakS[i] - 0.8f);
			float floorS = Math.min(capS, lw + targetFreeboard + cd * 0.72f * effScale);
			if (floorS > surfScratch[i]) {
				float wFloor = 1.0f - (float) smoothstep(1.5, 4.8, cd);
				surfScratch[i] += (floorS - surfScratch[i]) * wFloor;
			}
		}

		// 2 delikatne przebiegi wygładzania wzdłuż półki cielenia (z zachowaniem wysokiej, ostrej krawędzi klifu cd==0)
		for (int pass = 0; pass < 2; pass++) {
			System.arraycopy(surfScratch, 0, tmpScratch, 0, area);
			for (int gz = 1; gz < h - 1; gz++) {
				int row = gz * w;
				for (int gx = 1; gx < w - 1; gx++) {
					int idx = row + gx;
					int cd = cliffDist[idx];
					if (cd > 5 || ice[idx] <= 0.0f) continue;
					float sum = surfScratch[idx] * 3.0f;
					float wSum = 3.0f;
					for (int d = 0; d < 4; d++) {
						int nIdx = idx + DZ4[d] * w + DX4[d];
						if (ice[nIdx] > 0.0f) {
							sum += surfScratch[nIdx];
							wSum += 1.0f;
						}
					}
					float smoothed = sum / wSum;
					if (cd == 0 && refLake[idx] != UNSET_LAKE) {
						boolean isDamWall = damWallMask != null && damWallMask[idx];
						float minEdgeLift = isDamWall ? GLACIER_IMPOUND_EDGE_CLEARANCE : (11.5f * effScale);
						smoothed = Math.max(smoothed, refLake[idx] + minEdgeLift);
					}
					tmpScratch[idx] = smoothed;
				}
			}
			System.arraycopy(tmpScratch, 0, surfScratch, 0, area);
		}

		for (int i = 0; i < area; i++) {
			if (cliffDist[i] <= 5 && ice[i] > 0.0f) {
				boolean isDamWall = damWallMask != null && damWallMask[i];
				float minH = isDamWall
						? GLACIER_IMPOUND_EDGE_CLEARANCE
						: ((lakeW[i] != UNSET_LAKE && bed[i] < lakeW[i]) ? calveMinH : MIN_CELL_ICE);
				ice[i] = clamp(surfScratch[i] - hydBed[i], minH, maxThickness);
			}
		}
	}

	/** Wynik kroku 7b: siatka podniesionych/spiętrzonych luster wody oraz maska komórek zapory lodowcowej. */
	private record GlacialImpoundResult(short[] impoundedWater, boolean[] damWallMask, boolean anyImpounded) {
	}

	/**
	 * Rozwiązuje piętrzenie wody przez zapory lodowcowe (ice-dammed lakes) na poszerzonej siatce SIA:
	 * porównuje bare-rock Priority-Flood ({@code rockFill}) z Priority-Flood z udziałem zapór lodowych
	 * ({@code damH = max(bed, iceTop - 3)}). Pozwala to lodowcom podnosić lustro wody w nieckach, w których
	 * występują — od normalnego progu przelewowego w górę, ZAWSZE poniżej nieprzegrodzonego progu skalnego
	 * (zweryfikowanego dodatkowo w połowie komórek 4b oraz testem 3D jaskiń) i co najmniej 3 bloki poniżej
	 * krawędzi samego lodowca.
	 */
	private static GlacialImpoundResult solveGlacialImpoundedBasins(
			float[] bed,
			float[] ice,
			float[] hydBed,
			short[] lakeW,
			byte[] biomeFlags,
			float[] baseTemp,
			float[] effTempArr,
			float[] yElaArr,
			float[] massBalance,
			long worldSeed,
			int originBlockX,
			int originBlockZ,
			int gridW,
			int gridH,
			int seaLevel,
			FastHeightSampler heightSampler,
			boolean isLitho
	) {
		int area = gridW * gridH;
		short[] impoundedWater = new short[area];
		Arrays.fill(impoundedWater, UNSET_LAKE);

		// Szybkie wyjście, gdy w całym oknie brak odpowiednio grubego lodu mogącego piętrzyć wodę
		boolean hasDamIce = false;
		boolean[] damIceMask = new boolean[area];
		float[] origIceTop = new float[area];
		for (int i = 0; i < area; i++) {
			if (ice[i] >= GLACIER_DAM_MIN_THICKNESS) {
				hasDamIce = true;
				damIceMask[i] = true;
				origIceTop[i] = hydBed[i] + ice[i];
			}
		}
		if (!hasDamIce) {
			return new GlacialImpoundResult(impoundedWater, null, false);
		}

		// 1. Bare-rock Priority-Flood (normalny próg przelewowy terenu bez lodowców)
		float[] rockFill = runBoundaryPriorityFlood(bed, biomeFlags, gridW, gridH, seaLevel);

		// 2. Priority-Flood z zaporami lodowcowymi o szczelnej wysokości (iceTop - 3 bloki pod krawędzią lodu)
		float[] damH = new float[area];
		for (int i = 0; i < area; i++) {
			float b = bed[i];
			if (damIceMask[i]) {
				float iceDamTop = origIceTop[i] - GLACIER_IMPOUND_EDGE_CLEARANCE;
				damH[i] = Math.max(b, iceDamTop);
			} else {
				damH[i] = b;
			}
		}
		float[] damFill = runBoundaryPriorityFlood(damH, biomeFlags, gridW, gridH, seaLevel);

		int maxRaise = isLitho ? MAX_GLACIAL_RAISE_LITHO : MAX_GLACIAL_RAISE_VANILLA;
		boolean[] compVisited = new boolean[area];
		int[] bfsQueue = new int[area];
		int[] activeStamp = new int[area];
		int[] glacierRingStamp = new int[area];
		int[] subQueue = new int[area];
		int ringStampCounter = 0;
		int stampCounter = 0;
		boolean[] damWallMask = null;
		boolean anyImpounded = false;

		for (int startIdx = 0; startIdx < area; startIdx++) {
			if (compVisited[startIdx]) continue;
			if (damIceMask[startIdx] || (biomeFlags[startIdx] & 4) != 0) continue;
			float startSpill = damFill[startIdx];
			if (startSpill <= bed[startIdx] + 0.5f || startSpill <= seaLevel + 2.0f) continue;

			// Zbierz spójną 4-sąsiedzko nieckę o tym samym poziomie przelewowym damFill
			int qHead = 0;
			int qTail = 0;
			compVisited[startIdx] = true;
			bfsQueue[qTail++] = startIdx;

			boolean touchesHaloBorder = false;
			short maxOrigLakeW = UNSET_LAKE;
			float maxRockSpill = Float.NEGATIVE_INFINITY;
			float compMinBed = Float.POSITIVE_INFINITY;
			float tempSum = 0.0f;
			boolean anyNoPrecip = false;
			int touchingGlacierCount = 0;

			while (qHead < qTail) {
				int cur = bfsQueue[qHead++];
				int cx = cur % gridW;
				int cz = cur / gridW;
				if (cx <= 2 || cx >= gridW - 3 || cz <= 2 || cz >= gridH - 3) {
					touchesHaloBorder = true;
				}
				float cb = bed[cur];
				if (cb < compMinBed) compMinBed = cb;
				if (rockFill[cur] > maxRockSpill) maxRockSpill = rockFill[cur];
				short olw = lakeW[cur];
				if (olw != UNSET_LAKE && (maxOrigLakeW == UNSET_LAKE || olw > maxOrigLakeW)) {
					maxOrigLakeW = olw;
				}
				tempSum += baseTemp[cur];
				if ((biomeFlags[cur] & 2) == 0) {
					anyNoPrecip = true;
				}

				for (int d = 0; d < 4; d++) {
					int nx = cx + DX4[d];
					int nz = cz + DZ4[d];
					if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
					int nIdx = nz * gridW + nx;
					if (damIceMask[nIdx]) {
						if (bed[nIdx] < startSpill) {
							touchingGlacierCount++;
						}
						continue;
					}
					if (!compVisited[nIdx]
							&& (biomeFlags[nIdx] & 4) == 0
							&& damFill[nIdx] > bed[nIdx] + 0.5f
							&& Math.abs(damFill[nIdx] - startSpill) < 0.75f) {
						compVisited[nIdx] = true;
						bfsQueue[qTail++] = nIdx;
					}
				}
			}

			if (touchesHaloBorder || touchingGlacierCount < 2) {
				continue;
			}

			boolean isExistingLake = maxOrigLakeW != UNSET_LAKE;
			float avgTemp = tempSum / Math.max(1, qTail);
			if (!isExistingLake) {
				// Nowe jezioro zaporowe: wymaga faktycznego spiętrzenia przez lodowiec ponad bare-rock spillover
				if (startSpill < maxRockSpill + 2.0f || qTail < MIN_NEW_IMPOUND_CELLS || avgTemp > 0.65f || anyNoPrecip) {
					continue;
				}
			}

			int baseRefY = isExistingLake ? maxOrigLakeW : Math.round(maxRockSpill);
			int targetY = Math.min((int) Math.floor(startSpill) - 1, baseRefY + maxRaise);
			if (isExistingLake && targetY <= maxOrigLakeW) {
				continue;
			}
			if (targetY <= (int) Math.floor(compMinBed) + 2 || targetY <= seaLevel + 3) {
				continue;
			}

			// Iteracyjne dopasowanie targetY: gwarantuje (1) >= 3 bloki zapasu pod krawędziami lodowca
			// oraz (2) 100% szczelności obrzeża skalnego (z podkomórkową weryfikacją 4b i testem pustek 3D).
			int activeCount = 0;
			float activeMinBed = Float.POSITIVE_INFINITY;
			int activeGlacierContacts = 0;
			boolean rimFailed = false;
			boolean converged = false;

			for (int iter = 0; iter < 8; iter++) {
				int prevTargetY = targetY;
				stampCounter++;
				activeCount = 0;
				activeMinBed = Float.POSITIVE_INFINITY;
				for (int k = 0; k < qTail; k++) {
					int idx = bfsQueue[k];
					if (bed[idx] < targetY) {
						activeStamp[idx] = stampCounter;
						activeCount++;
						if (bed[idx] < activeMinBed) activeMinBed = bed[idx];
					}
				}
				if (activeCount == 0 || (isExistingLake && targetY <= maxOrigLakeW)
						|| (!isExistingLake && activeCount < MIN_NEW_IMPOUND_CELLS)) {
					rimFailed = true;
					break;
				}

				activeGlacierContacts = 0;
				int hollowRimCount = 0;
				for (int k = 0; k < qTail; k++) {
					int idx = bfsQueue[k];
					if (activeStamp[idx] != stampCounter) continue;
					int cx = idx % gridW;
					int cz = idx / gridW;
					for (int d = 0; d < 4; d++) {
						int nx = cx + DX4[d];
						int nz = cz + DZ4[d];
						if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
						int nIdx = nz * gridW + nx;
						if (activeStamp[nIdx] == stampCounter) continue;

						if (damIceMask[nIdx]) {
							if (bed[nIdx] < targetY) {
								activeGlacierContacts++;
								int gCap = (int) Math.floor(origIceTop[nIdx] - GLACIER_IMPOUND_EDGE_CLEARANCE);
								if (gCap < targetY) {
									targetY = gCap;
								}
							}
						} else {
							// Nieprzegrodzone obrzeże skalne: sprawdź sam wierzchołek i oba punkty pośrednie (co 4b wzdłuż krawędzi)
							int rBed = (int) Math.floor(bed[nIdx]);
							if (rBed <= targetY) {
								targetY = Math.min(targetY, rBed - 1);
							}
							int rx = originBlockX + (nx << CELL_SHIFT);
							int rz = originBlockZ + (nz << CELL_SHIFT);
							int perpX = DZ4[d] != 0 ? 4 : 0;
							int perpZ = DX4[d] != 0 ? 4 : 0;
							int midA = heightSampler.sampleHeight(rx + perpX, rz + perpZ);
							int midB = heightSampler.sampleHeight(rx - perpX, rz - perpZ);
							int minMid = Math.min(midA, midB);
							if (minMid <= targetY) {
								targetY = Math.min(targetY, minMid - 1);
							}
							if (rBed <= targetY + 4 && !heightSampler.isSolid(rx, targetY - 1, rz)
									&& !heightSampler.isSolid(rx, targetY, rz)) {
								hollowRimCount++;
							}
						}
					}
				}
				if (hollowRimCount > 2) {
					rimFailed = true;
					break;
				}
				if (targetY == prevTargetY) {
					converged = true;
					break;
				}
			}

			if (rimFailed || !converged || activeCount == 0) {
				continue;
			}
			int maxTargetY = targetY;
			if (isExistingLake) {
				if (maxTargetY <= maxOrigLakeW || activeGlacierContacts < 1) {
					continue;
				}
			} else {
				if (activeCount < MIN_NEW_IMPOUND_CELLS
						|| (maxTargetY - activeMinBed) < 3.0f
						|| maxTargetY <= seaLevel + 4
						|| activeGlacierContacts < 2) {
					continue;
				}
			}

			// Fizyczny poziom spiętrzenia w przedziale [lowerY .. effectiveUpperY]:
			// 1) kryterium wyporności (flotacji / jökulhlaup) i szerokości zapory lodowcowej,
			// 2) bilans wód roztopowych (ablacja i strefa poniżej ELA) względem powierzchni niecki,
			// 3) wypieranie objętości przez kontaktujący się lód,
			// 4) lekka deterministyczna faza cyklu opróżniania (±12%) oparta o niezmiennicze współrzędne świata.
			ringStampCounter++;
			int damContactCells = 0;
			float damThickSum = 0.0f;
			float damBackingSum = 0.0f;
			float minFlotationY = Float.POSITIVE_INFINITY;
			float totalMeltSupply = 0.0f;
			float anchorMinBed = Float.POSITIVE_INFINITY;
			int anchorWx = Integer.MAX_VALUE;
			int anchorWz = Integer.MAX_VALUE;

			for (int k = 0; k < qTail; k++) {
				int idx = bfsQueue[k];
				if (activeStamp[idx] != stampCounter) continue;
				int cx = idx % gridW;
				int cz = idx / gridW;
				int wx = originBlockX + (cx << CELL_SHIFT);
				int wz = originBlockZ + (cz << CELL_SHIFT);
				float cb = bed[idx];
				if (cb < anchorMinBed - 0.01f
						|| (Math.abs(cb - anchorMinBed) <= 0.01f && (wx < anchorWx || (wx == anchorWx && wz < anchorWz)))) {
					anchorMinBed = cb;
					anchorWx = wx;
					anchorWz = wz;
				}

				// Bezpośredni styk z zaporą lodową (4-sąsiedzki) -> grubość, szerokość korka i flotacja
				for (int d = 0; d < 4; d++) {
					int nx = cx + DX4[d];
					int nz = cz + DZ4[d];
					if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
					int gIdx = nz * gridW + nx;
					if (!damIceMask[gIdx] || bed[gIdx] >= maxTargetY) continue;

					float damHCell = Math.max(GLACIER_DAM_MIN_THICKNESS, origIceTop[gIdx] - bed[gIdx]);
					int backing = 0;
					for (int bz = -2; bz <= 2; bz++) {
						int gy = nz + bz;
						if (gy < 0 || gy >= gridH) continue;
						int gRow = gy * gridW;
						for (int bx = -2; bx <= 2; bx++) {
							if (bx == 0 && bz == 0) continue;
							int gx = nx + bx;
							if (gx >= 0 && gx < gridW && damIceMask[gRow + gx]) {
								backing++;
							}
						}
					}
					float backingFrac = backing / 24.0f;
					damThickSum += damHCell;
					damBackingSum += backingFrac;
					damContactCells++;

					if (bed[gIdx] < maxTargetY - 2.0f) {
						float sealRatio = 0.76f + 0.14f * backingFrac; // 0.76 (cienka ścianka) .. 0.90 (masywny korek)
						float floatY = bed[gIdx] + damHCell * sealRatio;
						if (floatY < minFlotationY) {
							minFlotationY = floatY;
						}
					}
				}

				// Strefa zasilania roztopowego w promieniu 2 komórek od niecki (bez dublowania komórek lodu)
				for (int dz = -2; dz <= 2; dz++) {
					int nz = cz + dz;
					if (nz < 0 || nz >= gridH) continue;
					int nRow = nz * gridW;
					for (int dx = -2; dx <= 2; dx++) {
						int nx = cx + dx;
						if (nx < 0 || nx >= gridW) continue;
						int gIdx = nRow + nx;
						if (!damIceMask[gIdx] || glacierRingStamp[gIdx] == ringStampCounter) continue;
						glacierRingStamp[gIdx] = ringStampCounter;
						float ab = massBalance[gIdx] < 0.0f ? -massBalance[gIdx] : 0.0f;
						float belowEla = Math.max(0.0f, yElaArr[gIdx] - origIceTop[gIdx]);
						float warmMelt = clamp((effTempArr[gIdx] + 0.10f) * 1.4f, 0.05f, 1.5f);
						totalMeltSupply += 0.06f + ab * 1.8f + clamp(belowEla / 45.0f, 0.0f, 0.85f) * warmMelt;
					}
				}
			}

			int lowerY = isExistingLake
					? maxOrigLakeW
					: Math.max((int) Math.floor(maxRockSpill), (int) Math.floor(activeMinBed) + 2);
			int effectiveUpperY = maxTargetY;
			if (Float.isFinite(minFlotationY)) {
				effectiveUpperY = Math.min(effectiveUpperY, Math.max(lowerY + 1, (int) Math.floor(minFlotationY)));
			}
			if (effectiveUpperY <= lowerY) {
				continue;
			}

			float avgDamThick = damContactCells > 0 ? damThickSum / damContactCells : GLACIER_DAM_MIN_THICKNESS;
			float avgDamBacking = damContactCells > 0 ? damBackingSum / damContactCells : 0.35f;
			float thicknessScore = (float) smoothstep(5.0, 26.0, avgDamThick);
			float plugScore = (float) smoothstep(0.15, 0.82, avgDamBacking);
			float damScore = 0.45f * thicknessScore + 0.55f * plugScore;

			float meltDensity = totalMeltSupply / (float) Math.pow(Math.max(1, activeCount), 0.72);
			float meltSupplyScore = (float) smoothstep(0.18, 2.20, meltDensity);

			float contactRatio = activeGlacierContacts / (float) Math.max(1, activeCount);
			float displacementScore = (float) smoothstep(0.08, 0.75, contactRatio);

			long phaseHash = mix64(worldSeed
					^ (anchorWx * 0x9E3779B97F4A7C15L)
					^ (anchorWz * 0xBF58476D1CE4E5B9L)
					^ 0x517CC1B727220A95L);
			float phaseUnit = ((phaseHash >>> 40) & 0xFFFFFFL) / (float) 0x1000000L;
			float phaseOffset = (phaseUnit - 0.5f) * 0.24f; // -0.12 .. +0.12

			float fillFrac = clamp(
					0.24f + 0.34f * damScore + 0.32f * meltSupplyScore + 0.16f * displacementScore + phaseOffset,
					0.20f, 1.0f
			);

			int span = effectiveUpperY - lowerY;
			int chosenY = Math.min(effectiveUpperY, lowerY + Math.max(1, Math.round(span * fillFrac)));
			targetY = chosenY;

			// Gdy fizyczny poziom jest niższy od maxTargetY, odfiltruj spójną nieckę stykającą się z lodowcem przy chosenY
			if (chosenY < maxTargetY) {
				int prevStamp = stampCounter;
				stampCounter++;
				int sHead = 0;
				int sTail = 0;
				int subCount = 0;
				float subMinBed = Float.POSITIVE_INFINITY;
				int subGlacierContacts = 0;

				for (int k = 0; k < qTail; k++) {
					int idx = bfsQueue[k];
					if (activeStamp[idx] != prevStamp || bed[idx] >= chosenY) continue;
					int cx = idx % gridW;
					int cz = idx / gridW;
					boolean seedCell = isExistingLake && lakeW[idx] != UNSET_LAKE;
					for (int d = 0; d < 4; d++) {
						int nx = cx + DX4[d];
						int nz = cz + DZ4[d];
						if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
						int nIdx = nz * gridW + nx;
						if (damIceMask[nIdx] && bed[nIdx] < chosenY) {
							seedCell = true;
							break;
						}
					}
					if (seedCell) {
						activeStamp[idx] = stampCounter;
						subQueue[sTail++] = idx;
					}
				}

				while (sHead < sTail) {
					int cur = subQueue[sHead++];
					subCount++;
					if (bed[cur] < subMinBed) subMinBed = bed[cur];
					int cx = cur % gridW;
					int cz = cur / gridW;
					for (int d = 0; d < 4; d++) {
						int nx = cx + DX4[d];
						int nz = cz + DZ4[d];
						if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
						int nIdx = nz * gridW + nx;
						if (damIceMask[nIdx] && bed[nIdx] < chosenY) {
							subGlacierContacts++;
							continue;
						}
						if (activeStamp[nIdx] == prevStamp && bed[nIdx] < chosenY) {
							activeStamp[nIdx] = stampCounter;
							subQueue[sTail++] = nIdx;
						}
					}
				}

				if (subCount == 0) {
					continue;
				}
				if (isExistingLake) {
					if (chosenY <= maxOrigLakeW || subGlacierContacts < 1) {
						continue;
					}
				} else {
					if (subCount < MIN_NEW_IMPOUND_CELLS
							|| (chosenY - subMinBed) < 3.0f
							|| chosenY <= seaLevel + 4
							|| subGlacierContacts < 2) {
						continue;
					}
				}
			}

			// Zatwierdzenie podniesionego lustra wody w niecce i ochrona komórek zapory lodowcowej
			if (damWallMask == null) {
				damWallMask = new boolean[area];
			}
			anyImpounded = true;
			short targetShort = (short) targetY;

			for (int k = 0; k < qTail; k++) {
				int idx = bfsQueue[k];
				if (activeStamp[idx] != stampCounter) continue;
				lakeW[idx] = targetShort;
				hydBed[idx] = hydBedAt(bed[idx], targetShort);
				impoundedWater[idx] = targetShort;
				if (ice[idx] > 0.0f && ice[idx] < GLACIER_DAM_MIN_THICKNESS) {
					ice[idx] = 0.0f;
				}

				// Zabezpiecz komórki zapory lodowcowej (w promieniu 2 komórek) przed usunięciem przez cielenie
				int cx = idx % gridW;
				int cz = idx / gridW;
				for (int dz = -2; dz <= 2; dz++) {
					int nz = cz + dz;
					if (nz < 0 || nz >= gridH) continue;
					int nRow = nz * gridW;
					for (int dx = -2; dx <= 2; dx++) {
						int nx = cx + dx;
						if (nx < 0 || nx >= gridW) continue;
						int gIdx = nRow + nx;
						if (damIceMask[gIdx] && bed[gIdx] < targetY) {
							damWallMask[gIdx] = true;
							boolean directContact = Math.abs(dx) + Math.abs(dz) == 1;
							if (directContact || lakeW[gIdx] != UNSET_LAKE) {
								float oldTop = origIceTop[gIdx];
								if (oldTop >= targetY + GLACIER_IMPOUND_EDGE_CLEARANCE
										&& (lakeW[gIdx] == UNSET_LAKE || targetShort > lakeW[gIdx])) {
									lakeW[gIdx] = targetShort;
									hydBed[gIdx] = hydBedAt(bed[gIdx], targetShort);
									ice[gIdx] = Math.max(GLACIER_IMPOUND_EDGE_CLEARANCE, oldTop - hydBed[gIdx]);
								}
							}
						}
					}
				}
			}
		}

		return new GlacialImpoundResult(impoundedWater, damWallMask, anyImpounded);
	}

	/**
	 * Globalny 4-spójny Priority-Flood (Barnes) startujący z granic siatki i komórek oceanu/poziomu morza.
	 * Zwraca dokładną wysokość przelewową ({@code spillover}) każdej niecki w polu wysokości {@code elev[]}.
	 */
	private static float[] runBoundaryPriorityFlood(float[] elev, byte[] biomeFlags, int w, int h, int seaLevel) {
		int area = w * h;
		float[] fill = new float[area];
		boolean[] visited = new boolean[area];
		int[] heapCell = new int[area];
		float[] heapKey = new float[area];
		int heapSize = 0;
		// Kolejka FIFO (Barnes 2014 Pit-Queue): komórki w depresjach (elev <= curVal) omijają kopiec binarny w O(1)
		int[] pitQueue = new int[area];
		int pitHead = 0;
		int pitTail = 0;
		float pitVal = Float.NEGATIVE_INFINITY;

		for (int gz = 0; gz < h; gz++) {
			int row = gz * w;
			boolean borderZ = (gz == 0 || gz == h - 1);
			for (int gx = 0; gx < w; gx++) {
				int idx = row + gx;
				if (borderZ || gx == 0 || gx == w - 1 || (biomeFlags[idx] & 4) != 0 || elev[idx] <= seaLevel + 1.0f) {
					float v = elev[idx];
					visited[idx] = true;
					fill[idx] = v;
					int pos = heapSize++;
					while (pos > 0) {
						int parent = (pos - 1) >>> 1;
						if (heapKey[parent] <= v) break;
						heapCell[pos] = heapCell[parent];
						heapKey[pos] = heapKey[parent];
						pos = parent;
					}
					heapCell[pos] = idx;
					heapKey[pos] = v;
				}
			}
		}

		while (pitHead < pitTail || heapSize > 0) {
			int cur;
			float curVal;
			if (pitHead < pitTail) {
				cur = pitQueue[pitHead++];
				curVal = pitVal;
			} else {
				cur = heapCell[0];
				curVal = heapKey[0];
				pitVal = curVal;
				heapSize--;
				if (heapSize > 0) {
					int lastCell = heapCell[heapSize];
					float lastKey = heapKey[heapSize];
					int pos = 0;
					while (true) {
						int left = (pos << 1) + 1;
						if (left >= heapSize) break;
						int right = left + 1;
						int best = (right < heapSize && heapKey[right] < heapKey[left]) ? right : left;
						if (lastKey <= heapKey[best]) break;
						heapCell[pos] = heapCell[best];
						heapKey[pos] = heapKey[best];
						pos = best;
					}
					heapCell[pos] = lastCell;
					heapKey[pos] = lastKey;
				}
			}

			int cx = cur % w;
			int cz = cur / w;
			for (int d = 0; d < 4; d++) {
				int nx = cx + DX4[d];
				int nz = cz + DZ4[d];
				if (nx < 0 || nx >= w || nz < 0 || nz >= h) continue;
				int nIdx = nz * w + nx;
				if (visited[nIdx]) continue;
				visited[nIdx] = true;
				float ne = elev[nIdx];
				if (ne <= curVal) {
					fill[nIdx] = curVal;
					pitQueue[pitTail++] = nIdx;
				} else {
					fill[nIdx] = ne;
					int pos = heapSize++;
					while (pos > 0) {
						int parent = (pos - 1) >>> 1;
						if (heapKey[parent] <= ne) break;
						heapCell[pos] = heapCell[parent];
						heapKey[pos] = heapKey[parent];
						pos = parent;
					}
					heapCell[pos] = nIdx;
					heapKey[pos] = ne;
				}
			}
		}
		return fill;
	}

	/**
	 * Separowalny filtr uśredniający (box blur) z oknem przesuwnym o złożoności O(W*H) niezależnej od promienia.
	 */
	private static float[] computeBoxBlur(float[] src, int w, int h, int radius) {
		int area = w * h;
		float[] horiz = new float[area];
		float[] out = new float[area];

		// Przebieg poziomy (wzdłuż osi X)
		for (int z = 0; z < h; z++) {
			int row = z * w;
			float sum = 0.0f;
			int count = 0;
			int initEnd = Math.min(w - 1, radius);
			for (int k = 0; k <= initEnd; k++) {
				sum += src[row + k];
				count++;
			}
			horiz[row] = sum / count;
			for (int x = 1; x < w; x++) {
				int add = x + radius;
				if (add < w) {
					sum += src[row + add];
					count++;
				}
				int rem = x - radius - 1;
				if (rem >= 0) {
					sum -= src[row + rem];
					count--;
				}
				horiz[row + x] = sum / count;
			}
		}
		// Przebieg pionowy (wzdłuż osi Z)
		for (int x = 0; x < w; x++) {
			float sum = 0.0f;
			int count = 0;
			int initEnd = Math.min(h - 1, radius);
			for (int k = 0; k <= initEnd; k++) {
				sum += horiz[k * w + x];
				count++;
			}
			out[x] = sum / count;
			for (int z = 1; z < h; z++) {
				int add = z + radius;
				if (add < h) {
					sum += horiz[add * w + x];
					count++;
				}
				int rem = z - radius - 1;
				if (rem >= 0) {
					sum -= horiz[rem * w + x];
					count--;
				}
				out[z * w + x] = sum / count;
			}
		}
		return out;
	}

	/**
	 * Oblicza maksymalną wklęsłość przekroju poprzecznego podłoża spośród 4 kierunków
	 * (W-E, N-S oraz dwóch przekątnych) — wykrywa rynny, żleby i doliny.
	 */
	private static float sampleMaxCrossConcavity(
			float[] bed, int w, int h, int gx, int gz, int rOrtho, int rDiag, float centerB
	) {
		int xL = Math.max(0, gx - rOrtho);
		int xR = Math.min(w - 1, gx + rOrtho);
		int zU = Math.max(0, gz - rOrtho);
		int zD = Math.min(h - 1, gz + rOrtho);
		float cEW = 0.5f * (bed[gz * w + xL] + bed[gz * w + xR]) - centerB;
		float cNS = 0.5f * (bed[zU * w + gx] + bed[zD * w + gx]) - centerB;

		int dxL = Math.max(0, gx - rDiag);
		int dxR = Math.min(w - 1, gx + rDiag);
		int dzU = Math.max(0, gz - rDiag);
		int dzD = Math.min(h - 1, gz + rDiag);
		float cD1 = 0.5f * (bed[dzU * w + dxL] + bed[dzD * w + dxR]) - centerB;
		float cD2 = 0.5f * (bed[dzU * w + dxR] + bed[dzD * w + dxL]) - centerB;
		return Math.max(Math.max(cEW, cNS), Math.max(cD1, cD2));
	}

	/**
	 * Jednoprzebiegowo oblicza jednocześnie minimalną (dolne 32 bity) i maksymalną (górne 32 bity)
	 * wklęsłość przekroju poprzecznego podłoża spośród 4 kierunków, eliminując podwójny odczyt tablicy {@code bed}.
	 */
	private static long sampleCrossConcavityMinMax(
			float[] bed, int w, int h, int gx, int gz, int rOrtho, int rDiag, float centerB
	) {
		int xL = Math.max(0, gx - rOrtho);
		int xR = Math.min(w - 1, gx + rOrtho);
		int zU = Math.max(0, gz - rOrtho);
		int zD = Math.min(h - 1, gz + rOrtho);
		int row = gz * w;
		float cEW = 0.5f * (bed[row + xL] + bed[row + xR]) - centerB;
		float cNS = 0.5f * (bed[zU * w + gx] + bed[zD * w + gx]) - centerB;

		int dxL = Math.max(0, gx - rDiag);
		int dxR = Math.min(w - 1, gx + rDiag);
		int dzU = Math.max(0, gz - rDiag);
		int dzD = Math.min(h - 1, gz + rDiag);
		float cD1 = 0.5f * (bed[dzU * w + dxL] + bed[dzD * w + dxR]) - centerB;
		float cD2 = 0.5f * (bed[dzU * w + dxR] + bed[dzD * w + dxL]) - centerB;
		float minC = Math.min(Math.min(cEW, cNS), Math.min(cD1, cD2));
		float maxC = Math.max(Math.max(cEW, cNS), Math.max(cD1, cD2));
		return (Float.floatToRawIntBits(minC) & 0xFFFFFFFFL) | (((long) Float.floatToRawIntBits(maxC)) << 32);
	}

	/**
	 * Mostkuje wąskie 1–2-komórkowe (8–16-blokowe) przerwy na zbiegu dolin, gdzie dwa lub więcej ramion lodowca
	 * spotykają się nad przełęczą lub dnem doliny bez wysokiego grzbietu skalnego (nunataka) pomiędzy nimi.
	 * Bezpośrednio po tym etapie następuje {@link #RELAXATION_ITERATIONS} lepkich iteracji SIA zapewniających płynne połączenie.
	 */
	private static void bridgeConfluenceGaps(
			float[] ice,
			float[] scratch,
			float[] bed,
			byte[] biomeFlags,
			float[] effTemp,
			float[] trueRidge,
			int w,
			int h
	) {
		final int[] axX = {1, 0, 1, 1};
		final int[] axZ = {0, 1, 1, -1};
		int area = w * h;
		for (int pass = 0; pass < CONFLUENCE_BRIDGE_PASSES; pass++) {
			System.arraycopy(ice, 0, scratch, 0, area);
			for (int gz = 2; gz < h - 2; gz++) {
				int row = gz * w;
				for (int gx = 2; gx < w - 2; gx++) {
					int idx = row + gx;
					if (ice[idx] >= 5.0f) continue;
					if ((biomeFlags[idx] & (4 | 16)) != 0 || effTemp[idx] > 0.36f || trueRidge[idx] >= 2.0f) {
						continue;
					}
					float b = bed[idx];
					float bestBridgeH = ice[idx];

					for (int a = 0; a < 4; a++) {
						int dx = axX[a];
						int dz = axZ[a];
						int p1 = idx + dz * w + dx;
						int m1 = idx - dz * w - dx;
						int p2 = idx + (dz << 1) * w + (dx << 1);
						int m2 = idx - (dz << 1) * w - (dx << 1);

						float hPos = ice[p1] >= 2.4f ? ice[p1] : (ice[p2] >= 3.2f && bed[p1] <= bed[p2] + ice[p2] ? ice[p2] * 0.88f : 0.0f);
						float sPos = ice[p1] >= 2.4f ? (bed[p1] + ice[p1]) : (bed[p2] + ice[p2]);
						float hNeg = ice[m1] >= 2.4f ? ice[m1] : (ice[m2] >= 3.2f && bed[m1] <= bed[m2] + ice[m2] ? ice[m2] * 0.88f : 0.0f);
						float sNeg = ice[m1] >= 2.4f ? (bed[m1] + ice[m1]) : (bed[m2] + ice[m2]);

						if (hPos > 0.0f && hNeg > 0.0f && sPos > b + 1.8f && sNeg > b + 1.8f) {
							float targetS = 0.5f * (sPos + sNeg);
							float candH = Math.min(9.5f, (targetS - b) * 0.76f);
							if (candH > bestBridgeH) {
								bestBridgeH = candH;
							}
						}
					}
					scratch[idx] = bestBridgeH;
				}
			}
			System.arraycopy(scratch, 0, ice, 0, area);
		}
	}

	/**
	 * Odfiltrowuje drobne płaty śnieżne i płytkie odizolowane niecki, pozostawiając wyłącznie okazałe
	 * lodowce alpejskie faktycznie biorące początek wysoko w górach i spływające do dolin lub jezior.
	 * Komponenty stykające się z zewnętrzną krawędzią halo są zawsze zachowywane, aby zapewnić
	 * w 100% bezszwową ciągłość na granicach makroregionów.
	 */
	private static void pruneWeakGlaciers(
			float[] ice,
			float[] bed,
			float[] hydBed,
			short[] lakeW,
			int w,
			int h,
			float baseEla,
			boolean isLitho
	) {
		int minCells = isLitho ? MIN_GLACIER_CELLS_LITHO : MIN_GLACIER_CELLS_VANILLA;
		float minSpan = isLitho ? MIN_GLACIER_SPAN_LITHO : MIN_GLACIER_SPAN_VANILLA;
		float minPeakIce = isLitho ? MIN_GLACIER_PEAK_ICE_LITHO : MIN_GLACIER_PEAK_ICE_VANILLA;
		float minVolume = isLitho ? MIN_GLACIER_VOLUME_LITHO : MIN_GLACIER_VOLUME_VANILLA;
		float minRelief = isLitho ? MIN_GLACIER_RELIEF_LITHO : MIN_GLACIER_RELIEF_VANILLA;
		float minBedDrop = isLitho ? MIN_GLACIER_BED_DROP_LITHO : MIN_GLACIER_BED_DROP_VANILLA;
		int minSourceCells = isLitho ? MIN_SOURCE_CELLS_LITHO : MIN_SOURCE_CELLS_VANILLA;
		float sourceElevThresh = baseEla - 6.0f;

		int area = w * h;
		boolean[] visited = new boolean[area];
		int[] queue = new int[area];

		// Analiza kolejnych spójnych składowych lodu metodą BFS
		for (int i = 0; i < area; i++) {
			if (visited[i] || ice[i] <= 0.0f) continue;
			int head = 0;
			int tail = 0;
			visited[i] = true;
			queue[tail++] = i;

			boolean touchesHaloBorder = false;
			boolean touchesLake = false;
			int minX = w, maxX = -1, minZ = h, maxZ = -1;
			float maxIce = 0.0f;
			float volSum = 0.0f;
			float minBed = Float.POSITIVE_INFINITY;
			float maxBed = Float.NEGATIVE_INFINITY;
			float maxSurf = Float.NEGATIVE_INFINITY;
			int highSourceCells = 0;

			while (head < tail) {
				int cur = queue[head++];
				int cx = cur % w;
				int cz = cur / w;
				if (cx <= 1 || cx >= w - 2 || cz <= 1 || cz >= h - 2) {
					touchesHaloBorder = true;
				}
				if (cx < minX) minX = cx;
				if (cx > maxX) maxX = cx;
				if (cz < minZ) minZ = cz;
				if (cz > maxZ) maxZ = cz;

				float hi = ice[cur];
				float bi = bed[cur];
				float hbi = hydBed[cur];
				if (hi > maxIce) maxIce = hi;
				volSum += hi;
				if (bi < minBed) minBed = bi;
				if (bi > maxBed) maxBed = bi;
				if (hbi + hi > maxSurf) maxSurf = hbi + hi;
				if (bi >= sourceElevThresh) highSourceCells++;
				if (lakeW[cur] != UNSET_LAKE) touchesLake = true;

				for (int d = 0; d < 4; d++) {
					int nx = cx + DX4[d];
					int nz = cz + DZ4[d];
					if (nx < 0 || nx >= w || nz < 0 || nz >= h) continue;
					int nIdx = nz * w + nx;
					if (lakeW[nIdx] != UNSET_LAKE) touchesLake = true;
					if (!visited[nIdx] && ice[nIdx] > 0.0f) {
						visited[nIdx] = true;
						queue[tail++] = nIdx;
					}
				}
			}

			if (touchesHaloBorder) {
				continue;
			}
			float majorSpan = fastHypot(maxX - minX + 1, maxZ - minZ + 1) * CELL_SIZE;
			float surfRelief = maxSurf - minBed;
			float bedDrop = maxBed - minBed;
			boolean realGlacier = tail >= minCells
					&& majorSpan >= minSpan
					&& maxIce >= minPeakIce
					&& volSum >= minVolume
					&& highSourceCells >= minSourceCells
					&& surfRelief >= minRelief
					&& (bedDrop >= minBedDrop || (touchesLake && maxIce >= minPeakIce + 1.5f));
			if (!realGlacier) {
				for (int k = 0; k < tail; k++) {
					ice[queue[k]] = 0.0f;
				}
			}
		}
	}

	/**
	 * Usuwa małe, odizolowane skrawki lodu o liczbie komórek mniejszej niż {@code minCells}
	 * pozostałe po etapie cielenia, z pominięciem składowych stykających się z krawędzią halo.
	 */
	private static void prunePostCalvingSpecks(float[] ice, int w, int h, int minCells) {
		int area = w * h;
		boolean[] visited = new boolean[area];
		int[] queue = new int[area];

		for (int i = 0; i < area; i++) {
			if (visited[i] || ice[i] <= 0.0f) continue;
			int head = 0;
			int tail = 0;
			visited[i] = true;
			queue[tail++] = i;
			boolean touchesHaloBorder = false;

			while (head < tail) {
				int cur = queue[head++];
				int cx = cur % w;
				int cz = cur / w;
				if (cx <= 1 || cx >= w - 2 || cz <= 1 || cz >= h - 2) {
					touchesHaloBorder = true;
				}
				for (int d = 0; d < 4; d++) {
					int nx = cx + DX4[d];
					int nz = cz + DZ4[d];
					if (nx < 0 || nx >= w || nz < 0 || nz >= h) continue;
					int nIdx = nz * w + nx;
					if (!visited[nIdx] && ice[nIdx] > 0.0f) {
						visited[nIdx] = true;
						queue[tail++] = nIdx;
					}
				}
			}

			if (!touchesHaloBorder && tail < minCells) {
				for (int k = 0; k < tail; k++) {
					ice[queue[k]] = 0.0f;
				}
			}
		}
	}

	/**
	 * Wygładza wektorowe pole kierunków spływu lodu ({@code vx}, {@code vz}) w dwóch przebiegach
	 * z ponowną normalizacją długości wektora w każdej komórce pokrytej lodem.
	 */
	private static void smoothFlowField(float[] vx, float[] vz, float[] ice, int w, int h) {
		int area = w * h;
		float[] tx = new float[area];
		float[] tz = new float[area];
		for (int pass = 0; pass < 2; pass++) {
			for (int z = 1; z < h - 1; z++) {
				int row = z * w;
				for (int x = 1; x < w - 1; x++) {
					int idx = row + x;
					if (ice[idx] <= 0.0f) continue;
					float sx = vx[idx] * 2.0f + vx[idx - 1] + vx[idx + 1] + vx[idx - w] + vx[idx + w];
					float sz = vz[idx] * 2.0f + vz[idx - 1] + vz[idx + 1] + vz[idx - w] + vz[idx + w];
					float len = fastHypot(sx, sz);
					if (len > 1.0e-4f) {
						tx[idx] = sx / len;
						tz[idx] = sz / len;
					} else {
						tx[idx] = vx[idx];
						tz[idx] = vz[idx];
					}
				}
			}
			System.arraycopy(tx, 0, vx, 0, area);
			System.arraycopy(tz, 0, vz, 0, area);
		}
	}

	/**
	 * Wykrywa zderzenia dwóch niezależnych lodowców pod <b>dowolnym kątem</b> ({@code 0°..180°}):
	 * zarówno podłużne sutury środkowe (łączące się bok-w-bok lub w Y za ostrogą skalną), jak i zderzenia
	 * skośne (T {@code 90°}) oraz czołowe ({@code 120°..180°}) ({@code outIntensity} w {@code 0..1},
	 * {@code outSide} w {@code -1..+1} odpowiadające ok. {@code +/-40} blokom w poprzek szwu).
	 *
	 * <p>Dla każdej komórki lodowca sonduje 4 izotropowe osie (E-W, N-S, NE-SW, NW-SE) podwójną parą
	 * dwuliniowych linii prądu w górę lodowca ({@code P - axis*r} i {@code P + axis*r}):
	 * <ul>
	 *   <li><b>Konfluencja podłużna / Y / T (sutura za ostrogą):</b> linie rozchodzą się w dwie oddzielne doliny,
	 *       a między nimi pojawia się sucha ostroga/grań skalna (nigdy jezioro ani otwarta woda),</li>
	 *   <li><b>Zderzenie skośne T / czołowe ({@code > 75°}):</b> oba strumienie aktywnie nacierają na siebie
	 *       z przeciwnych/prostopadłych kierunków po grubym lodzie, spływają w dół ze swoich dolin i silnie
	 *       rozchodzą się pod prąd (z buforem 40 bloków od jezior),</li>
	 *   <li>całkowity zasięg szablonu mieści się ściśle poniżej halo ({@code 25.25 &lt; 28} Vanilla /
	 *       {@code 28.25 &lt; 36} Litho) i używa wyłącznie ciągłych wag -&gt; 100% bezszwowo między {@code MacroRegion}.</li>
	 * </ul>
	 */
	private static void computeGlacierCollisions(
			float[] bed,
			float[] surf,
			float[] ice,
			float[] flowXFull,
			float[] flowZFull,
			float[] slopeArr,
			short[] lakeW,
			short[] impoundedWaterFull,
			byte[] calvingFull,
			int seaLevel,
			int w,
			int h,
			float[] outIntensity,
			float[] outSide
	) {
		int area = w * h;
		// 1. Izotropowa odległość Chamfera od WSZYSTKICH jezior, fiordów i otwartej wody (0..12 półkomórek = 0..48 bloków)
		//    -> waterDistHalf == 0 to otwarta woda (nigdy nie udaje ostrogi skalnej ani drugiego lodowca).
		final byte MAX_WATER_HALF = 12;
		byte[] waterDistHalf = new byte[area];
		for (int i = 0; i < area; i++) {
			boolean isOpenWater = (lakeW[i] != UNSET_LAKE && bed[i] < lakeW[i])
					|| impoundedWaterFull[i] != UNSET_LAKE
					|| bed[i] < seaLevel;
			waterDistHalf[i] = isOpenWater ? (byte) 0 : MAX_WATER_HALF;
		}
		for (int z = 0; z < h; z++) {
			int row = z * w;
			for (int x = 0; x < w; x++) {
				int idx = row + x;
				int d = waterDistHalf[idx];
				if (d == 0) continue;
				if (x > 0) d = Math.min(d, waterDistHalf[idx - 1] + 2);
				if (z > 0) {
					int up = idx - w;
					d = Math.min(d, waterDistHalf[up] + 2);
					if (x > 0) d = Math.min(d, waterDistHalf[up - 1] + 3);
					if (x + 1 < w) d = Math.min(d, waterDistHalf[up + 1] + 3);
				}
				waterDistHalf[idx] = (byte) d;
			}
		}
		for (int z = h - 1; z >= 0; z--) {
			int row = z * w;
			for (int x = w - 1; x >= 0; x--) {
				int idx = row + x;
				int d = waterDistHalf[idx];
				if (d == 0) continue;
				if (x + 1 < w) d = Math.min(d, waterDistHalf[idx + 1] + 2);
				if (z + 1 < h) {
					int dn = idx + w;
					d = Math.min(d, waterDistHalf[dn] + 2);
					if (x + 1 < w) d = Math.min(d, waterDistHalf[dn + 1] + 3);
					if (x > 0) d = Math.min(d, waterDistHalf[dn - 1] + 3);
				}
				waterDistHalf[idx] = (byte) d;
			}
		}

		// 2. 1 przebieg wygładzania ważonego grubością lodu (wyłącznie na aktywnym lodzie poza wodą)
		float[] fvx = new float[area];
		float[] fvz = new float[area];
		for (int z = 1; z < h - 1; z++) {
			int row = z * w;
			for (int x = 1; x < w - 1; x++) {
				int idx = row + x;
				if (ice[idx] <= 1.5f || waterDistHalf[idx] == 0) continue;
				float cw = 2.0f * (float) smoothstep(1.5, 7.5, ice[idx]);
				float sx = flowXFull[idx] * cw;
				float sz = flowZFull[idx] * cw;
				for (int d = 0; d < 8; d++) {
					int nIdx = idx + DZ8[d] * w + DX8[d];
					if (ice[nIdx] <= 1.5f || waterDistHalf[nIdx] == 0) continue;
					float wt = (d < 4 ? 1.0f : 0.5f) * (float) smoothstep(1.5, 7.5, ice[nIdx]);
					sx += flowXFull[nIdx] * wt;
					sz += flowZFull[nIdx] * wt;
				}
				float len = fastHypot(sx, sz);
				if (len > 1.0e-4f) {
					fvx[idx] = sx / len;
					fvz[idx] = sz / len;
				}
			}
		}

		// 3. Izotropowe 4-osiowe podwójne śledzenie linii prądu w górę lodowca:
		//    wykrywa zarówno podłużne sutury za ostrogami (0°..90°), jak i zderzenia skośne T / czołowe (75°..180°)
		//    niezależnie od kąta spotkania (również w punktach stagnacji, gdzie przeciwne przepływy się znoszą).
		float[] seamVx = new float[area];
		float[] seamVz = new float[area];
		final int maxSteps = w > 140 ? 18 : 15; // 120b Vanilla / 144b Litho (całość < 28/36 halo!)
		final float probeR = 2.25f;
		final float initSpan = 2.0f * probeR;
		final float[] axisUx = {1.0f, 0.0f, 0.70710678f, 0.70710678f};
		final float[] axisUz = {0.0f, 1.0f, 0.70710678f, -0.70710678f};

		for (int z = 3; z < h - 3; z++) {
			int row = z * w;
			for (int x = 3; x < w - 3; x++) {
				int idx = row + x;
				float iceC = ice[idx];
				if (iceC <= 4.5f || waterDistHalf[idx] == 0 || calvingFull[idx] >= 95) continue;
				if (slopeArr[idx] >= 0.72f) continue;
				int wdC = waterDistHalf[idx];
				float valleySlopeGate = 1.0f - (float) smoothstep(0.45, 0.72, slopeArr[idx]);

				float sumVx = 0.0f;
				float sumVz = 0.0f;
				for (int a = 0; a < 4; a++) {
					float ax = axisUx[a];
					float az = axisUz[a];
					float lx = x - ax * probeR;
					float lz = z - az * probeR;
					float rx = x + ax * probeR;
					float rz = z + az * probeR;
					if (lx < 1.0f || lx >= w - 2.0f || lz < 1.0f || lz >= h - 2.0f
							|| rx < 1.0f || rx >= w - 2.0f || rz < 1.0f || rz >= h - 2.0f) {
						continue;
					}

					int lIdx0 = Math.round(lz) * w + Math.round(lx);
					int rIdx0 = Math.round(rz) * w + Math.round(rx);
					if (waterDistHalf[lIdx0] == 0 || waterDistHalf[rIdx0] == 0) continue;
					float iceL0 = sampleBilinearGrid(ice, w, h, lx, lz);
					float iceR0 = sampleBilinearGrid(ice, w, h, rx, rz);
					if (iceL0 <= 4.0f || iceR0 <= 4.0f) continue;

					// Początkowe wektory przepływu i wysokości obu stron (dla detekcji zderzeń skośnych/czołowych)
					float vxL0 = sampleBilinearGrid(fvx, w, h, lx, lz);
					float vzL0 = sampleBilinearGrid(fvz, w, h, lx, lz);
					float vxR0 = sampleBilinearGrid(fvx, w, h, rx, rz);
					float vzR0 = sampleBilinearGrid(fvz, w, h, rx, rz);
					float lenL0 = fastHypot(vxL0, vzL0);
					float lenR0 = fastHypot(vxR0, vzR0);
					float surfL0 = sampleBilinearGrid(surf, w, h, lx, lz);
					float surfR0 = sampleBilinearGrid(surf, w, h, rx, rz);

					boolean aliveL = true;
					boolean aliveR = true;
					int stepsL = 0;
					int stepsR = 0;
					float sumSurfL = 0.0f;
					float sumSurfR = 0.0f;
					float sumIceL = 0.0f;
					float sumIceR = 0.0f;
					float lastIceL = iceL0;
					float lastIceR = iceR0;
					float lastSurfL = surfL0;
					float lastSurfR = surfR0;
					float lastBedL = sampleBilinearGrid(bed, w, h, lx, lz);
					float lastBedR = sampleBilinearGrid(bed, w, h, rx, rz);
					float divideAccum = 0.0f;
					float waterBetweenSteps = 0.0f;

					for (int step = 1; step <= maxSteps; step++) {
						if (aliveL) {
							float vxL = sampleBilinearGrid(fvx, w, h, lx, lz);
							float vzL = sampleBilinearGrid(fvz, w, h, lx, lz);
							float vLenL = fastHypot(vxL, vzL);
							if (vLenL < 0.18f) {
								aliveL = false;
							} else {
								float nlx = lx - vxL / vLenL;
								float nlz = lz - vzL / vLenL;
								if (nlx < 1.0f || nlx >= w - 2.0f || nlz < 1.0f || nlz >= h - 2.0f) {
									aliveL = false;
								} else {
									int nIdx = Math.round(nlz) * w + Math.round(nlx);
									float nIce = sampleBilinearGrid(ice, w, h, nlx, nlz);
									if (waterDistHalf[nIdx] == 0 || nIce < 2.8f) {
										aliveL = false;
									} else {
										lx = nlx;
										lz = nlz;
										stepsL++;
										lastIceL = nIce;
										lastBedL = sampleBilinearGrid(bed, w, h, lx, lz);
										lastSurfL = sampleBilinearGrid(surf, w, h, lx, lz);
										sumSurfL += lastSurfL;
										sumIceL += nIce;
									}
								}
							}
						}
						if (aliveR) {
							float vxR = sampleBilinearGrid(fvx, w, h, rx, rz);
							float vzR = sampleBilinearGrid(fvz, w, h, rx, rz);
							float vLenR = fastHypot(vxR, vzR);
							if (vLenR < 0.18f) {
								aliveR = false;
							} else {
								float nrx = rx - vxR / vLenR;
								float nrz = rz - vzR / vLenR;
								if (nrx < 1.0f || nrx >= w - 2.0f || nrz < 1.0f || nrz >= h - 2.0f) {
									aliveR = false;
								} else {
									int nIdx = Math.round(nrz) * w + Math.round(nrx);
									float nIce = sampleBilinearGrid(ice, w, h, nrx, nrz);
									if (waterDistHalf[nIdx] == 0 || nIce < 2.8f) {
										aliveR = false;
									} else {
										rx = nrx;
										rz = nrz;
										stepsR++;
										lastIceR = nIce;
										lastBedR = sampleBilinearGrid(bed, w, h, rx, rz);
										lastSurfR = sampleBilinearGrid(surf, w, h, rx, rz);
										sumSurfR += lastSurfR;
										sumIceR += nIce;
									}
								}
							}
						}
						if (!aliveL && !aliveR) {
							break;
						}
						if (step >= 2) {
							// Próbkuj 3 punkty na odcinku L <-> R: wykryj suchą ostrogę skalną lub grań dzielącą doliny
							boolean hitWater = false;
							float bestDiv = 0.0f;
							float minSideIce = Math.max(1.0f, Math.min(lastIceL, lastIceR));
							float maxSideBed = Math.max(lastBedL, lastBedR);
							for (int s = 1; s <= 3; s++) {
								float u = s * 0.25f;
								float mx = lx + (rx - lx) * u;
								float mz = lz + (rz - lz) * u;
								int mIdx = Math.round(mz) * w + Math.round(mx);
								if (waterDistHalf[mIdx] == 0) {
									hitWater = true;
									break;
								}
								float mIce = sampleBilinearGrid(ice, w, h, mx, mz);
								float rockDiv = (float) smoothstep(3.5, 0.5, mIce);
								float mBed = sampleBilinearGrid(bed, w, h, mx, mz);
								float bedRidge = mBed - maxSideBed;
								float ridgeDiv = (bedRidge > 5.5f && mIce < minSideIce * 0.68f)
										? (float) (smoothstep(5.5, 14.0, bedRidge) * smoothstep(0.68, 0.28, mIce / minSideIce))
										: 0.0f;
								float dVal = Math.max(rockDiv, ridgeDiv);
								if (dVal > bestDiv) {
									bestDiv = dVal;
								}
							}
							if (hitWater) {
								waterBetweenSteps += 1.0f;
							} else {
								divideAccum += bestDiv;
							}
						}
					}

					if (stepsL < 5 || stepsR < 5) continue;
					float endDist = fastHypot(rx - lx, rz - lz);
					if (endDist <= initSpan + 1.5f) continue; // nie rozeszły się w dwie osobne doliny

					float avgIceL = sumIceL / stepsL;
					float avgIceR = sumIceR / stepsR;
					float iceStartGate = (float) smoothstep(4.5, 9.5, Math.min(iceC, Math.min(iceL0, iceR0)));
					float iceUpGate = (float) smoothstep(4.5, 9.5, Math.min(avgIceL, avgIceR));
					float noWaterDivGate = 1.0f - (float) smoothstep(0.5, 2.5, waterBetweenSteps);
					float domL = (sumSurfL / stepsL) + avgIceL * 0.55f;
					float domR = (sumSurfR / stepsR) + avgIceR * 0.55f;
					float rawDomDiff = domR - domL;

					// A. Sutura podłużna / Y / T (dwa lodowce spływające z dolin rozdzielonych suchą ostrogą/granią)
					float spurScore = 0.0f;
					if (divideAccum > 1.5f) {
						float divideGate = (float) smoothstep(1.5, 4.8, divideAccum);
						float sepGate = (float) smoothstep(initSpan + 1.5, initSpan + 6.5, endDist);
						spurScore = iceStartGate * iceUpGate * divideGate * noWaterDivGate * sepGate * valleySlopeGate;
					}

					// B. Zderzenie skośne T / czołowe (75°..180°): oba strumienie nacierają na siebie wprost z dwóch stron
					float headOnScore = 0.0f;
					if (wdC >= 10 && stepsL >= 6 && stepsR >= 6 && lenL0 > 0.25f && lenR0 > 0.25f
							&& endDist > initSpan + 6.0f && Math.abs(rawDomDiff) > 3.5f) {
						float uxL = vxL0 / lenL0;
						float uzL = vzL0 / lenL0;
						float uxR = vxR0 / lenR0;
						float uzR = vzR0 / lenR0;
						float pushL = (uxL * ax + uzL * az);
						float pushR = -(uxR * ax + uzR * az);
						float dotLR = uxL * uxR + uzL * uzR;
						float dropL = lastSurfL - surfL0;
						float dropR = lastSurfR - surfR0;
						if (pushL > 0.30f && pushR > 0.30f && dotLR < 0.25f && dropL > 2.5f && dropR > 2.5f) {
							float pGate = (float) smoothstep(0.30, 0.65, pushL)
									* (float) smoothstep(0.30, 0.65, pushR);
							float angGate = (float) smoothstep(0.25, -0.35, dotLR);
							float farSepGate = (float) smoothstep(initSpan + 6.0, initSpan + 13.0, endDist);
							float dropGate = (float) smoothstep(2.5, 8.0, Math.min(dropL, dropR));
							float asymGate = (float) smoothstep(3.5, 14.0, Math.abs(rawDomDiff));
							float waterBufGate = (float) smoothstep(10.0, 12.0, wdC);
							headOnScore = iceStartGate * iceUpGate * noWaterDivGate * valleySlopeGate
									* pGate * angGate * farSepGate * dropGate * asymGate * waterBufGate;
						}
					}

					float score = Math.max(spurScore, headOnScore);
					if (score <= 1.0e-4f) continue;

					// Kierunek nasunięcia (wyższy/potężniejszy strumień jedzie górą nad niższym; ciągły, bez przeskoków!)
					float domDiff = rawDomDiff + ((rx - lx) * 0.08f + (rz - lz) * 0.055f);
					float dirStrength = (float) Math.tanh(domDiff / 2.2);
					sumVx += ax * dirStrength * score;
					sumVz += az * dirStrength * score;
				}
				seamVx[idx] = sumVx;
				seamVz[idx] = sumVz;
			}
		}

		// 4. Dwa liniowe przebiegi wygładzania podpisanego wektora szwu wzdłuż linii sutury
		float[] tmpX = new float[area];
		float[] tmpZ = new float[area];
		for (int pass = 0; pass < 2; pass++) {
			Arrays.fill(tmpX, 0.0f);
			Arrays.fill(tmpZ, 0.0f);
			for (int z = 1; z < h - 1; z++) {
				int row = z * w;
				for (int x = 1; x < w - 1; x++) {
					int idx = row + x;
					float sx = seamVx[idx] * 2.0f;
					float sz = seamVz[idx] * 2.0f;
					for (int d = 0; d < 8; d++) {
						int nIdx = idx + DZ8[d] * w + DX8[d];
						float wt = d < 4 ? 1.0f : 0.5f;
						sx += seamVx[nIdx] * wt;
						sz += seamVz[nIdx] * wt;
					}
					tmpX[idx] = sx * 0.125f; // / 8.0 (suma wag = 2 + 4*1 + 4*0.5 = 8)
					tmpZ[idx] = sz * 0.125f;
				}
			}
			System.arraycopy(tmpX, 0, seamVx, 0, area);
			System.arraycopy(tmpZ, 0, seamVz, 0, area);
		}

		float[] seamMag = new float[area];
		float[] seamNx = new float[area];
		float[] seamNz = new float[area];
		for (int i = 0; i < area; i++) {
			float len = fastHypot(seamVx[i], seamVz[i]);
			// Suma 4 izotropowych osi ma maks. długość ~2,414 pod każdym kątem (0° i 45° identycznie!)
			if (len > 0.28f) {
				float mag = (float) smoothstep(0.28, 1.15, len);
				if (mag > 1.0e-4f) {
					seamMag[i] = mag;
					seamNx[i] = seamVx[i] / len;
					seamNz[i] = seamVz[i] / len;
				}
			}
		}

		// 5. Gładka propagacja C2 w promieniu 5 komórek (40 bloków) z tłumieniem konfliktów między bliskimi
		//    równoległymi suturami (zero fałszywych klifów w połowie drogi między sąsiednimi szwami!).
		float[] maxIntArr = new float[area];
		float[] sumSideArr = new float[area];
		float[] sumAbsSideArr = new float[area];
		float[] sumWArr = new float[area];
		final int propR = 5;
		final int propR2Max = 27; // 5.2^2
		for (int sz = 0; sz < h; sz++) {
			int sRow = sz * w;
			for (int sx = 0; sx < w; sx++) {
				int sIdx = sRow + sx;
				float sc = seamMag[sIdx];
				if (sc <= 0.001f) continue;
				float snx = seamNx[sIdx];
				float snz = seamNz[sIdx];
				float scIce = sc * (float) smoothstep(4.5, 10.5, ice[sIdx]);
				int zMin = Math.max(propR, sz - propR);
				int zMax = Math.min(h - 1 - propR, sz + propR);
				int xMin = Math.max(propR, sx - propR);
				int xMax = Math.min(w - 1 - propR, sx + propR);
				for (int z = zMin; z <= zMax; z++) {
					int dz = z - sz;
					int dz2 = dz * dz;
					int row = z * w;
					for (int x = xMin; x <= xMax; x++) {
						int dx = x - sx;
						int d2 = dx * dx + dz2;
						if (d2 > propR2Max) continue;
						float dist = (float) Math.sqrt(d2);
						int idx = row + x;
						if (scIce > 0.0f) {
							float falloff = 1.0f - (float) smootherstep(1.45, 5.10, dist);
							float localInt = scIce * falloff;
							if (localInt > maxIntArr[idx]) {
								maxIntArr[idx] = localInt;
							}
						}
						float signedCells = dx * snx + dz * snz;
						float signedNorm = clamp(signedCells / 5.0f, -1.0f, 1.0f);
						float wt = sc * (float) Math.exp(-d2 * 0.42);
						sumSideArr[idx] += wt * signedNorm;
						sumAbsSideArr[idx] += wt * Math.abs(signedNorm);
						sumWArr[idx] += wt;
					}
				}
			}
		}
		for (int z = propR; z < h - propR; z++) {
			int row = z * w;
			for (int x = propR; x < w - propR; x++) {
				int idx = row + x;
				float sw = sumWArr[idx];
				if (sw <= 1.0e-5f) continue;
				float meanSigned = clamp(sumSideArr[idx] / sw, -1.0f, 1.0f);
				float meanAbs = sumAbsSideArr[idx] / sw;
				outSide[idx] = meanSigned;
				float maxInt = maxIntArr[idx];
				if (maxInt > 0.01f && waterDistHalf[idx] > 0 && impoundedWaterFull[idx] == UNSET_LAKE) {
					float conflict = Math.max(0.0f, meanAbs - Math.abs(meanSigned));
					float conflictGate = 1.0f - (float) smootherstep(0.10, 0.34, conflict);
					float localIceGate = (float) smoothstep(4.5, 10.5, ice[idx]);
					float nonCalvingGate = 1.0f - (float) smoothstep(45.0, 95.0, calvingFull[idx]);
					float finalInt = clamp(maxInt * conflictGate * localIceGate * nonCalvingGate, 0.0f, 1.0f);
					if (finalInt > 0.01f) {
						outIntensity[idx] = finalInt;
					}
				}
			}
		}
	}

	/** Dwuliniowy odczyt z siatki {@code float[w * h]} we współrzędnych zmiennoprzecinkowych komórek. */
	private static float sampleBilinearGrid(float[] grid, int w, int h, float fx, float fz) {
		int x0 = Math.max(0, Math.min(w - 2, (int) Math.floor(fx)));
		int z0 = Math.max(0, Math.min(h - 2, (int) Math.floor(fz)));
		float tx = clamp(fx - x0, 0.0f, 1.0f);
		float tz = clamp(fz - z0, 0.0f, 1.0f);
		int row0 = z0 * w + x0;
		int row1 = row0 + w;
		float v0 = grid[row0] + (grid[row0 + 1] - grid[row0]) * tx;
		float v1 = grid[row1] + (grid[row1 + 1] - grid[row1]) * tx;
		return v0 + (v1 - v0) * tz;
	}

	/** Szybki sinus z 4096-elementowej tablicy LUT z interpolacją liniową (błąd < 3e-7, deterministyczny). */
	private static double fastSin(double rad) {
		double scaled = rad * INV_TWO_PI_LUT;
		long floor = (long) Math.floor(scaled);
		float frac = (float) (scaled - floor);
		int idx = (int) (floor & TRIG_LUT_MASK);
		float a = SIN_LUT[idx];
		return a + (SIN_LUT[idx + 1] - a) * frac;
	}

	/** Szybki cosinus oparty o {@link #fastSin(double)}. */
	private static double fastCos(double rad) {
		return fastSin(rad + (Math.PI * 0.5));
	}

	private static float fastHypot(float x, float z) {
		return (float) Math.sqrt((double) x * x + (double) z * z);
	}

	private static double fastHypot(double x, double z) {
		return Math.sqrt(x * x + z * z);
	}

	/**
	 * Oblicza deterministyczną wartość grzbietu komórkowego Woronoja ({@code F2 - F1}, ograniczoną do [0, 1])
	 * wykorzystywaną m.in. do generowania pęknięć i szczelin lodowcowych.
	 */
	private static double sampleVoronoiRidge(double x, double z, long seed) {
		int ix = (int) Math.floor(x);
		int iz = (int) Math.floor(z);
		double d1 = 1e9;
		double d2 = 1e9;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int cx = ix + dx;
				int cz = iz + dz;
				long h = mix64(seed ^ (cx * 0x9E3779B97F4A7C15L) ^ (cz * 0xBF58476D1CE4E5B9L));
				double px = cx + 0.12 + 0.76 * (((h >>> 40) & 0xFFFFL) / 65536.0);
				double pz = cz + 0.12 + 0.76 * (((h >>> 24) & 0xFFFFL) / 65536.0);
				double distSq = (x - px) * (x - px) + (z - pz) * (z - pz);
				if (distSq < d1) {
					d2 = d1;
					d1 = distSq;
				} else if (distSq < d2) {
					d2 = distSq;
				}
			}
		}
		return Math.min(1.0, (Math.sqrt(d2) - Math.sqrt(d1)) * 1.45);
	}

	/**
	 * Wyszukuje w dół od {@code startY} pierwszą wysokość Y stałego terenu w kolumnie chunka,
	 * przeskakując całe puste sekcje powietrzne dla maksymalnej wydajności.
	 */
	private static int findSolidGroundY(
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
			BlockState state = getBlockFast(sections, minSectionY, lx, y, lz);
			if (isSolidTerrain(state)) {
				return y;
			}
			y--;
		}
		return minY;
	}

	/**
	 * Oczyszcza miękką pokrywę śnieżną i bloki niepełne ponad docelową powierzchnią lodu {@code targetTopY},
	 * pozostawiając nienaruszone pnie i liście drzew.
	 */
	private static void clearSoftCoverAbove(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int wx,
			int lx,
			int wz,
			int lz,
			int topWS,
			int targetTopY,
			BlockPos.MutableBlockPos mutablePos
	) {
		for (int y = topWS; y > targetTopY; y--) {
			int secIdx = (y >> 4) - minSectionY;
			if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
				y = (y & ~15);
				continue;
			}
			BlockState state = getBlockFast(sections, minSectionY, lx, y, lz);
			if (state.isAir() || state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES)) {
				continue;
			}
			if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW) || !state.isSolidRender()) {
				mutablePos.set(wx, y, wz);
				chunk.setBlockState(mutablePos, AIR_STATE, 2);
			}
		}
	}

	/**
	 * Oczyszcza śnieg, roślinność oraz zatopione pnie i liście ponad podniesionym lustrem jeziora zaporowego
	 * {@code targetWaterY}, aby zalany wcześniej suchy brzeg nie pozostawiał wystających z wody drzew.
	 */
	private static void clearImpoundedWaterCover(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int wx,
			int lx,
			int wz,
			int lz,
			int topClearY,
			int targetWaterY,
			BlockPos.MutableBlockPos mutablePos
	) {
		for (int y = topClearY; y > targetWaterY; y--) {
			int secIdx = (y >> 4) - minSectionY;
			if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
				y = (y & ~15);
				continue;
			}
			BlockState state = getBlockFast(sections, minSectionY, lx, y, lz);
			if (state.isAir()) {
				continue;
			}
			if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)
					|| state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES)
					|| state.is(Blocks.ICE) || !state.isSolidRender()) {
				mutablePos.set(wx, y, wz);
				chunk.setBlockState(mutablePos, AIR_STATE, 2);
			}
		}
	}

	/**
	 * Szybko ustawia podany biom we wszystkich kwartetach kolumny od wysokości {@code startY} aż po szczyt chunka,
	 * wykorzystując tablicę masek bitowych {@code writtenBiomeQuarts}, by uniknąć powtarzania zapisów
	 * w obrębie tej samej komórki 4×4×4.
	 */
	@SuppressWarnings("unchecked")
	private static void setBiomeColumnUpwardsFast(
			LevelChunkSection[] sections,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int bx,
			int startY,
			int bz,
			Holder<Biome> biome
	) {
		int rawSectionIdx = (startY >> 4) - minSectionY;
		int startSectionIdx = Math.max(0, rawSectionIdx);
		int startBy = rawSectionIdx < 0 ? 0 : ((startY & 15) >> 2);
		int colBase = (bz << 2) | bx;
		long fullColMask = 0x0001_0001_0001_0001L << colBase;

		for (int sectionIdx = startSectionIdx; sectionIdx < sections.length; sectionIdx++) {
			int by0 = (sectionIdx == startSectionIdx) ? startBy : 0;
			long neededBits = (by0 == 0) ? fullColMask : ((0x0001_0001_0001_0001L << (by0 << 4)) << colBase);
			long mask = writtenBiomeQuarts[sectionIdx];
			if ((mask & neededBits) == neededBits) {
				continue;
			}
			PalettedContainerRO<Holder<Biome>> biomesRO = sections[sectionIdx].getBiomes();
			if (biomesRO instanceof PalettedContainer<?>) {
				PalettedContainer<Holder<Biome>> biomes = (PalettedContainer<Holder<Biome>>) biomesRO;
				for (int by = by0; by < 4; by++) {
					long bit = 1L << ((by << 4) | colBase);
					if ((mask & bit) == 0L) {
						mask |= bit;
						biomes.set(bx, by, bz, biome);
					}
				}
				writtenBiomeQuarts[sectionIdx] = mask;
			}
		}
	}

	/**
	 * Zwraca {@code true}, jeśli stan bloku reprezentuje stałe podłoże skalne lub ziemne
	 * (z wyłączeniem lodu, sypkiego śniegu oraz drewna i liści).
	 */
	private static boolean isSolidTerrain(BlockState state) {
		return state.isSolidRender()
				&& !state.is(Blocks.ICE)
				&& !state.is(Blocks.PACKED_ICE)
				&& !state.is(Blocks.BLUE_ICE)
				&& !state.is(Blocks.POWDER_SNOW)
				&& !state.is(BlockTags.LOGS)
				&& !state.is(BlockTags.LEAVES)
				&& !state.is(BlockTags.PLANKS);
	}

	/**
	 * Zwraca {@code true}, jeśli stan bloku może utrzymać warstwę śniegu {@link Blocks#SNOW}
	 * bez jej odpadnięcia po aktualizacji sąsiadów w trakcie gry (zgodnie z {@code SnowLayerBlock.canSurvive}).
	 */
	private static boolean canSupportSnowLayer(ChunkAccess chunk, BlockPos pos, BlockState state) {
		if (state.isAir() || !state.getFluidState().isEmpty()) {
			return false;
		}
		if (state.is(BlockTags.CANNOT_SUPPORT_SNOW_LAYER)) {
			return false;
		}
		if (state.is(BlockTags.SUPPORT_OVERRIDE_SNOW_LAYER)) {
			return true;
		}
		if (state.is(Blocks.SNOW)) {
			return state.getValue(SnowLayerBlock.LAYERS) == 8;
		}
		return Block.isFaceFull(state.getCollisionShape(chunk, pos), Direction.UP);
	}

	/**
	 * Zwraca {@code true}, jeśli stan bloku należy do lodu lub śniegu budującego ciało lodowca.
	 */
	private static boolean isGlacierSnowOrIce(BlockState state) {
		return state.is(Blocks.SNOW_BLOCK)
				|| state.is(Blocks.PACKED_ICE)
				|| state.is(Blocks.BLUE_ICE)
				|| state.is(Blocks.ICE)
				|| state.is(Blocks.POWDER_SNOW);
	}

	/**
	 * Zwraca {@code true}, jeśli stan bloku należy wyłącznie do warstwy lodu (rdzenia lodowca), bez bloków śniegu.
	 */
	private static boolean isPureIce(BlockState state) {
		return state.is(Blocks.PACKED_ICE)
				|| state.is(Blocks.BLUE_ICE)
				|| state.is(Blocks.ICE);
	}

	/**
	 * Zwraca {@code true}, jeśli blok jest naturalną glebą lub darnią — w Minecraft 26.3 tag {@code #minecraft:dirt}
	 * obejmuje wyłącznie {@code dirt / coarse_dirt / rooted_dirt} i nie zawiera {@code grass_block}, {@code podzol},
	 * {@code mycelium}, {@code moss_block}, {@code pale_moss_block} ani {@code mud}.
	 */
	private static boolean isSoilOrGrass(BlockState state) {
		return state.is(BlockTags.DIRT)
				|| state.is(Blocks.GRASS_BLOCK)
				|| state.is(Blocks.PODZOL)
				|| state.is(Blocks.MYCELIUM)
				|| state.is(Blocks.MOSS_BLOCK)
				|| state.is(Blocks.PALE_MOSS_BLOCK)
				|| state.is(Blocks.MUD);
	}

	/**
	 * Zwraca {@code true}, jeśli blok stanowi naturalne podłoże terenowe (śnieg, skała, ziemia, żwir, glina)
	 * nadające się do wygładzania warstw śniegu na stokach górskich bez naruszania bloków budowli.
	 */
	private static boolean isNaturalSnowSlopeBase(BlockState state) {
		return state.is(Blocks.SNOW_BLOCK)
				|| state.is(Blocks.POWDER_SNOW)
				|| state.is(BlockTags.BASE_STONE_OVERWORLD)
				|| state.is(Blocks.CALCITE)
				|| state.is(Blocks.DRIPSTONE_BLOCK)
				|| isSoilOrGrass(state)
				|| state.is(BlockTags.TERRACOTTA)
				|| state.is(Blocks.GRAVEL)
				|| state.is(Blocks.SAND)
				|| state.is(Blocks.RED_SAND)
				|| state.is(Blocks.SANDSTONE)
				|| state.is(Blocks.RED_SANDSTONE)
				|| state.is(Blocks.CLAY)
				|| state.is(Blocks.PACKED_MUD);
	}

	/**
	 * Sprawdza, czy pozycja kolumny leży wewnątrz (lub w 2-blokowym marginesie) chronionej struktury powierzchniowej.
	 */
	private static boolean isInsideStructureBoxes(List<BoundingBox> boxes, int wx, int minCheckY, int maxCheckY, int wz) {
		if (boxes == null || boxes.isEmpty()) {
			return false;
		}
		for (int i = 0, n = boxes.size(); i < n; i++) {
			BoundingBox box = boxes.get(i);
			if (wx >= box.minX() - 2 && wx <= box.maxX() + 2
					&& wz >= box.minZ() - 2 && wz <= box.maxZ() + 2
					&& box.maxY() >= minCheckY - 6 && box.minY() <= maxCheckY + 6) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Szybki odczyt stanu bloku bezpośrednio z tablicy sekcji chunka z pominięciem pustych sekcji.
	 */
	private static BlockState getBlockFast(LevelChunkSection[] sections, int minSectionY, int lx, int y, int lz) {
		int sectionIdx = (y >> 4) - minSectionY;
		if (sectionIdx < 0 || sectionIdx >= sections.length) {
			return AIR_STATE;
		}
		LevelChunkSection section = sections[sectionIdx];
		if (section.hasOnlyAir()) {
			return AIR_STATE;
		}
		return section.getBlockState(lx, y & 15, lz);
	}

	/** Ogranicza wartość {@code v} do domkniętego przedziału {@code [min, max]}. */
	private static float clamp(float v, float min, float max) {
		return v < min ? min : Math.min(v, max);
	}

	/** Oblicza gładką interpolację Hermite'a (smoothstep) w zakresie [0, 1] między {@code edge0} a {@code edge1}. */
	private static double smoothstep(double edge0, double edge1, double x) {
		double t = (x - edge0) / (edge1 - edge0);
		if (t <= 0.0) return 0.0;
		if (t >= 1.0) return 1.0;
		return t * t * (3.0 - 2.0 * t);
	}

	/** Oblicza interpolację kwintyczną C2 (Perlin smootherstep) o zerowej 1. i 2. pochodnej na krańcach (brak załamań krzywizny). */
	private static double smootherstep(double edge0, double edge1, double x) {
		double t = (x - edge0) / (edge1 - edge0);
		if (t <= 0.0) return 0.0;
		if (t >= 1.0) return 1.0;
		return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
	}

	/** Funkcja mieszająca SplitMix64 przekształcająca 64-bitową wartość w dobrze rozproszony hash. */
	private static long mix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}
}
