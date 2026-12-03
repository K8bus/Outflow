package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.feature.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.feature.IceFloePhase;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
/**
 * System generowania lodowców dolinnych i spiętrzeń lodu brzegowego (torosów), oparty na
 * dyskretnym modelu 2D przybliżenia płytkiego lodu (Shallow Ice Approximation – SIA) dla transportu mas lodowcowych.
 *
 * <p>Przepływ lodu jest napędzany gradientem górnej powierzchni lodu ({@code S = B + H}),
 * a nie wyłącznie nachyleniem podłoża skalnego – zgodnie z prawem płynięcia Glena.
 * Bilans masy powierzchniowej (progi wysokości linii równowagi ELA, akumulacja w wklęsłych kotłach
 * i ablacja zależna od wysokości) zaadaptowano z modeli zlodowacenia na mapach wysokości.
 *
 * <p><b>Źródła naukowe:</b>
 * <ul>
 *   <li>Argudo, O., Galin, E., Peytavie, A., Paris, A., &amp; Guérin, E. (2020).
 *       <i>Simulation, Modeling and Authoring of Glaciers</i>. Computer Graphics Forum, 39(2).</li>
 *   <li>van der Veen, C. J. (2013). <i>Fundamentals of Glacier Dynamics</i> (2nd ed.). CRC Press.</li>
 *   <li>Glen, J. W. (1955). <i>The creep of polycrystalline ice</i>.
 *       Proceedings of the Royal Society A, 228(1175).</li>
 * </ul>
 *
 * System działa w 3-poziomowej hierarchii Outflow (Mega -&gt; Macro -&gt; Nano) i obsługuje dwa tryby:
 * <ul>
 *   <li>{@link CryoRegime#GLACIAL_WALL} (lodowiec typu Perito Moreno / pełnodolinowy lodowiec alpejski):
 *       wypełnia całe zimne doliny górskie od ściany do ściany, wspina się płynnie w górę koryt
 *       ku szczytom i kończy się wysokim, żłobionym klifem cielenia (blue/packed ice) nad jeziorem
 *       proglacjalnym z dryfującymi krami i rzeźbionymi górami lodowymi. Obsługuje też samodzielne
 *       lodowce dolinne bez jeziora ({@code lake == null}).</li>
 *   <li>{@link CryoRegime#ICE_SHOVE_PLAINS} (torosy / spiętrzenia lodu na brzegach jezior równinnych):
 *       zostawia zamarznięte jezioro nienaruszone, a napierający lód spiętrza na nawietrznym brzegu
 *       w schodkowe, wielokątne kry lodu i śniegu ({@code ~2-6} bloków wysokości) oparte litym lodem
 *       aż do gruntu brzegu.</li>
 * </ul>
 */
public final class BasinGlacierSystem {
	/** Mnożnik wysokości klifów lodowcowych i torosów zmieniany w locie komendą {@code /outflow glacier scale}. */
	public static volatile float wallHeightScale = 1.0f;

	/** Wartość wartownicza oznaczająca, że wysokość terenu w danej komórce siatki nie została jeszcze spróbkowana. */
	private static final short UNSET_HEIGHT = Short.MIN_VALUE;

	// Stałe stanów bloków używanych przy budowie lodowca, warstw śniegu, moren i dna jeziora
	private static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	private static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	private static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	private static final BlockState PACKED_ICE_STATE = Blocks.PACKED_ICE.defaultBlockState();
	private static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();
	private static final BlockState SNOW_BLOCK_STATE = Blocks.SNOW_BLOCK.defaultBlockState();
	private static final BlockState SNOW_LAYER_STATE = Blocks.SNOW.defaultBlockState();
	/** Tablica stanów warstw śniegu (indeks 0 = powietrze, indeksy 1..7 = 1..7 warstw śniegu do wygładzania dachu lodowca). */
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
	private static final BlockState CLAY_STATE = Blocks.CLAY.defaultBlockState();
	private static final BlockState ANDESITE_STATE = Blocks.ANDESITE.defaultBlockState();
	private static final BlockState TUFF_STATE = Blocks.TUFF.defaultBlockState();
	private static final BlockState BASALT_STATE = Blocks.BASALT.defaultBlockState();
	private static final BlockState BLACKSTONE_STATE = Blocks.BLACKSTONE.defaultBlockState();
	private static final BlockState COBBLESTONE_STATE = Blocks.COBBLESTONE.defaultBlockState();
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	private static final BlockState DEEPSLATE_STATE = Blocks.DEEPSLATE.defaultBlockState();

	// Przesunięcia sąsiadów w 4 kierunkach (N/S/E/W) oraz 8 kierunkach (z przekątnymi)
	private static final int[] DX4 = {1, -1, 0, 0};
	private static final int[] DZ4 = {0, 0, 1, -1};
	private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};

	/** Wspólna pusta tablica planów, żeby nie alokować nowej gdy w regionie nie ma lodowców. */
	public static final BasinGlacierPlan[] EMPTY_PLANS = new BasinGlacierPlan[0];

	/** Cache planów lodowców powiązanych z basenami jezior (kluczowany seedem, startem jeziora, profilem i skalą). */
	private static final Cache<PlanCacheKey, Optional<BasinGlacierPlan>> PLAN_CACHE = CacheBuilder.newBuilder()
			.maximumSize(1024L)
			.concurrencyLevel(32)
			.build();

	/** Cache surowych (przed deduplikacją między sąsiednimi Macro) planów samodzielnych lodowców dolinnych. */
	private static final Cache<StandaloneMacroKey, BasinGlacierPlan[]> RAW_STANDALONE_CACHE = CacheBuilder.newBuilder()
			.maximumSize(1024L)
			.concurrencyLevel(32)
			.build();

	/** Klucz cache dla planu lodowca przypisanego do konkretnego basenu jeziora. */
	private record PlanCacheKey(long seed, int startX, int startZ, RegionProfile profile, int scaleKey) {
	}

	/** Klucz cache dla surowych samodzielnych lodowców wykrytych w danym regionie Macro. */
	private record StandaloneMacroKey(long seed, int macroX, int macroZ, RegionProfile profile, int scaleKey) {
	}

	private BasinGlacierSystem() {
	}

	/** Czyści oba cache planów lodowcowych (wywoływane np. przy zmianie świata lub skali wysokości). */
	public static void clearCache() {
		PLAN_CACHE.invalidateAll();
		RAW_STANDALONE_CACHE.invalidateAll();
	}

	/** Ustawia mnożnik wysokości klifów/torosów (ograniczony do 0.25..3.0) i czyści wszystkie cache regionów. */
	public static void setWallHeightScale(float scale) {
		wallHeightScale = Math.max(0.25f, Math.min(3.0f, scale));
		OutflowRegions.clearAllCaches();
	}

	/**
	 * Kompletny, gotowy do ewaluacji per-kolumna plan pojedynczego lodowca lub strefy torosów.
	 * Przechowuje geometrię basenu jeziora (jeśli istnieje), kierunek spływu, parametry wysokości
	 * oraz (dla {@link CryoRegime#GLACIAL_WALL}) gęstą siatkę zalanego lodowcem koryta doliny.
	 */
	public static final class BasinGlacierPlan {
		/** Tryb pracy planu: {@code GLACIAL_WALL} (lodowiec dolinny) albo {@code ICE_SHOVE_PLAINS} (torosy). */
		public final CryoRegime mode;
		/** Powiązany basen jeziora lub {@code null} dla samodzielnego lodowca dolinnego bez jeziora. */
		public final AlpineTarnFeature.LakeBasinData lake;
		/** Bazowa wysokość odniesienia (poziom wody jeziora lub wysokość dna na końcu jęzora). */
		public final int baseLevel;
		/** Przesunięcie bitowe rozmiaru komórki siatki (np. 2 = komórka 4x4 bloki, 3 = komórka 8x8 bloków). */
		public final int cellShift;
		/** Seed całego świata. */
		public final long worldSeed;
		/** Deterministyczny seed konkretnego jeziora / lodowca (używany do szumów, gór lodowych, moren). */
		public final long lakeSeed;
		/** Znormalizowany wektor kierunku spływu / naporu lodu (składowe X i Z). */
		public final float pushDirX;
		public final float pushDirZ;
		/** Strumień lodu spróbkowany z regionu Mega (wpływa na skalę i wysokość lodowca). */
		public final float iceFlux;
		/** Docelowa wysokość klifu cielenia (GLACIAL_WALL) lub maksymalna wysokość torosów (ICE_SHOVE_PLAINS). */
		public final float wallHeight;
		/** Przyrost wysokości powierzchni lodowca na 1 blok w górę doliny. */
		public final float slopeRisePerBlock;
		/** Maksymalny łączny wzrost wysokości powierzchni lodu w górę doliny ponad klif. */
		public final float maxSlopeRise;
		/** Długość rampy spiętrzania kier lodu (w blokach od brzegu w głąb jeziora; używane w ICE_SHOVE_PLAINS). */
		public final float shoveRampLength;
		/** Środek ciężkości basenu (lub środek kręgosłupa doliny dla lodowca samodzielnego) w blokach świata. */
		public final float centroidX;
		public final float centroidZ;
		/** Zakres rzutów basenu na oś spływu ({@code minFlowProj..maxFlowProj}) oraz pozycja klifu cielenia ({@code frontProj}). */
		public final float minFlowProj;
		public final float maxFlowProj;
		public final float frontProj;
		/** Maksymalna połowa szerokości basenu prostopadle do kierunku spływu. */
		public final float maxPerpSpan;
		/** Maksymalna odległość od brzegu do środka basenu (w blokach). */
		public final float maxDistFromRim;
		/** Pole odległości każdej komórki basenu od brzegu (w blokach, policzone BFS-em). */
		public final short[] distFromRimBlocks;
		/** Wygładzone normalne brzegowe (skierowane od wody ku najbliższemu brzegowi) dla każdej komórki basenu. */
		public final float[] edgeNormalX;
		public final float[] edgeNormalZ;
		/** Losowe przesunięcie fazowe (0..2π) dla falowania klifu, zatok i torosów. */
		public final float arcPhaseOffset;

		// Siatka rozszerzonego lodowca dolinnego i jego nachylonej powierzchni (wypełniane dla GLACIAL_WALL)
		/** Początek siatki dolinnej w koordynatach komórek oraz jej wymiary (szerokość × wysokość w komórkach). */
		public final int vCellMinX;
		public final int vCellMinZ;
		public final int vGridW;
		public final int vGridH;
		/** Maska obecności lodu w siatce dolinnej (1 = lodowiec, 0 = brak lodu). */
		public final byte[] valleyGlacierMask;
		/** Spróbkowana wysokość naturalnego terenu dla każdego węzła siatki dolinnej. */
		public final short[] valleyTerrainH;
		/** Docelowa, wygładzona wysokość górnej powierzchni lodu dla każdego węzła siatki dolinnej. */
		public final float[] valleyIceTopY;
		/** Odległość (w blokach) od skalnych ścian doliny – służy m.in. do rysowania pasów moreny bocznej. */
		public final short[] valleyDistFromWallBlocks;
		/** Zakrzywiona współrzędna wzdłuż osi doliny (dystans od kotła w dół) dla każdego węzła. */
		public final float[] valleyFlowS;
		/** Zakrzywiona współrzędna poprzeczna (odległość w bok od kręgosłupa doliny) dla każdego węzła. */
		public final float[] valleyPerp;
		/** Całkowita długość kręgosłupa doliny w blokach. */
		public final float spineLength;
		/** Szacowana połowa szerokości całej doliny lodowcowej w blokach. */
		public final float valleyHalfWidth;
		/** Liczba zalanych komórek lodowca (używana do filtrowania zbyt małych lodowców i priorytetu deduplikacji). */
		public final int glacierCellCount;
		/** Najwyższy zaokrąglony poziom Y lodu w całym planie. */
		public final int maxGlacierTopY;

		// Zunifikowane granice AABB w blokach świata (suma obszaru jeziora i rozszerzonego lodowca dolinnego)
		public final int minBlockX;
		public final int maxBlockX;
		public final int minBlockZ;
		public final int maxBlockZ;

		BasinGlacierPlan(
				CryoRegime mode,
				AlpineTarnFeature.LakeBasinData lake,
				int baseLevel,
				int cellShift,
				long worldSeed,
				long lakeSeed,
				float pushDirX,
				float pushDirZ,
				float iceFlux,
				float wallHeight,
				float slopeRisePerBlock,
				float maxSlopeRise,
				float shoveRampLength,
				float centroidX,
				float centroidZ,
				float minFlowProj,
				float maxFlowProj,
				float frontProj,
				float maxPerpSpan,
				float maxDistFromRim,
				short[] distFromRimBlocks,
				float[] edgeNormalX,
				float[] edgeNormalZ,
				float arcPhaseOffset,
				int vCellMinX,
				int vCellMinZ,
				int vGridW,
				int vGridH,
				byte[] valleyGlacierMask,
				short[] valleyTerrainH,
				float[] valleyIceTopY,
				short[] valleyDistFromWallBlocks,
				float[] valleyFlowS,
				float[] valleyPerp,
				float spineLength,
				float valleyHalfWidth,
				int glacierCellCount,
				int maxGlacierTopY
		) {
			this.mode = mode;
			this.lake = lake;
			this.baseLevel = baseLevel;
			this.cellShift = cellShift;
			this.worldSeed = worldSeed;
			this.lakeSeed = lakeSeed;
			this.pushDirX = pushDirX;
			this.pushDirZ = pushDirZ;
			this.iceFlux = iceFlux;
			this.wallHeight = wallHeight;
			this.slopeRisePerBlock = slopeRisePerBlock;
			this.maxSlopeRise = maxSlopeRise;
			this.shoveRampLength = shoveRampLength;
			this.centroidX = centroidX;
			this.centroidZ = centroidZ;
			this.minFlowProj = minFlowProj;
			this.maxFlowProj = maxFlowProj;
			this.frontProj = frontProj;
			this.maxPerpSpan = maxPerpSpan;
			this.maxDistFromRim = maxDistFromRim;
			this.distFromRimBlocks = distFromRimBlocks;
			this.edgeNormalX = edgeNormalX;
			this.edgeNormalZ = edgeNormalZ;
			this.arcPhaseOffset = arcPhaseOffset;

			this.vCellMinX = vCellMinX;
			this.vCellMinZ = vCellMinZ;
			this.vGridW = vGridW;
			this.vGridH = vGridH;
			this.valleyGlacierMask = valleyGlacierMask;
			this.valleyTerrainH = valleyTerrainH;
			this.valleyIceTopY = valleyIceTopY;
			this.valleyDistFromWallBlocks = valleyDistFromWallBlocks;
			this.valleyFlowS = valleyFlowS;
			this.valleyPerp = valleyPerp;
			this.spineLength = spineLength;
			this.valleyHalfWidth = valleyHalfWidth;
			this.glacierCellCount = glacierCellCount;
			this.maxGlacierTopY = maxGlacierTopY;

			if (valleyGlacierMask != null && vGridW > 1 && vGridH > 1) {
				int vMinBX = vCellMinX << cellShift;
				int vMaxBX = ((vCellMinX + vGridW - 1) << cellShift) - 1;
				int vMinBZ = vCellMinZ << cellShift;
				int vMaxBZ = ((vCellMinZ + vGridH - 1) << cellShift) - 1;
				if (lake != null) {
					this.minBlockX = Math.min(lake.minBlockX, vMinBX);
					this.maxBlockX = Math.max(lake.maxBlockX, vMaxBX);
					this.minBlockZ = Math.min(lake.minBlockZ, vMinBZ);
					this.maxBlockZ = Math.max(lake.maxBlockZ, vMaxBZ);
				} else {
					this.minBlockX = vMinBX;
					this.maxBlockX = vMaxBX;
					this.minBlockZ = vMinBZ;
					this.maxBlockZ = vMaxBZ;
				}
			} else if (lake != null) {
				this.minBlockX = lake.minBlockX;
				this.maxBlockX = lake.maxBlockX;
				this.minBlockZ = lake.minBlockZ;
				this.maxBlockZ = lake.maxBlockZ;
			} else {
				int cx = Math.round(centroidX);
				int cz = Math.round(centroidZ);
				this.minBlockX = cx;
				this.maxBlockX = cx;
				this.minBlockZ = cz;
				this.maxBlockZ = cz;
			}
		}

		/** Zwraca {@code true}, jeśli to samodzielny lodowiec dolinny bez powiązanego jeziora. */
		public boolean isStandalone() {
			return lake == null;
		}

		/**
		 * Sprawdza, czy podany prostokąt w koordynatach blokowych przecina się z jeziorem lub maską lodowca dolinnego.
		 * Najpierw robi szybki test AABB, potem sprawdza basen jeziora, a na końcu komórki maski dolinnej.
		 */
		public boolean intersectsBox(int x0, int x1, int z0, int z1) {
			if (x1 < minBlockX || x0 > maxBlockX || z1 < minBlockZ || z0 > maxBlockZ) {
				return false;
			}
			if (lake != null && lake.intersectsBox(x0, x1, z0, z1)) {
				return true;
			}
			if (valleyGlacierMask == null || vGridW <= 1 || vGridH <= 1) {
				return false;
			}
			int shift = this.cellShift;
			int cMinX = Math.max(0, (x0 >> shift) - vCellMinX);
			int cMaxX = Math.min(vGridW - 1, ((x1 >> shift) + 1) - vCellMinX);
			int cMinZ = Math.max(0, (z0 >> shift) - vCellMinZ);
			int cMaxZ = Math.min(vGridH - 1, ((z1 >> shift) + 1) - vCellMinZ);
			for (int gz = cMinZ; gz <= cMaxZ; gz++) {
				int row = gz * vGridW;
				for (int gx = cMinX; gx <= cMaxX; gx++) {
					if (valleyGlacierMask[row + gx] != 0) {
						return true;
					}
				}
			}
			return false;
		}

		/** Wygodny wrapper sprawdzający przecięcie planu z chunkiem 16×16 zaczynającym się w {@code (chunkMinX, chunkMinZ)}. */
		public boolean intersectsChunk(int chunkMinX, int chunkMinZ) {
			return intersectsBox(chunkMinX, chunkMinX + 15, chunkMinZ, chunkMinZ + 15);
		}

		/**
		 * Sprawdza, czy w prostokącie {@code [x0..x1] x [z0..z1]} ten plan lodowca lub torosów brzegowych
		 * generuje lity lód nachodzący na podany zakres pionowy {@code [minY..maxY]}.
		 */
		public boolean hasIceInBox(
				int x0,
				int x1,
				int z0,
				int z1,
				int minY,
				int maxY,
				boolean ignoreVertical
		) {
			if (!intersectsBox(x0, x1, z0, z1)) {
				return false;
			}
			int bx0 = Math.max(x0, minBlockX);
			int bx1 = Math.min(x1, maxBlockX);
			int bz0 = Math.max(z0, minBlockZ);
			int bz1 = Math.min(z1, maxBlockZ);
			ColumnSample sample = new ColumnSample();
			for (int wx = bx0; ; wx += 4) {
				if (wx > bx1) wx = bx1;
				for (int wz = bz0; ; wz += 4) {
					if (wz > bz1) wz = bz1;
					evaluateColumn(this, wx, wz, sample);
					if (sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
						if (ignoreVertical || (maxY >= sample.iceBottomY - 4 && minY <= sample.iceTopY + 4)) {
							return true;
						}
					}
					if (wz == bz1) break;
				}
				if (wx == bx1) break;
			}
			return false;
		}
	}

	/**
	 * Reużywalny kontener na wynik ewaluacji Nano pojedynczej kolumny {@code (wx, wz)}.
	 * Jedna instancja jest resetowana i używana wielokrotnie w pętli po chunku (zero alokacji per kolumna).
	 */
	public static final class ColumnSample {
		/** Czy w tej kolumnie ma stanąć lód (lodowiec, góra lodowa, growler lub toros). */
		public boolean hasIce;
		/** Czy kolumna leży na obszarze otwartego jeziora proglacjalnego przed klifem cielenia. */
		public boolean isLagoon;
		/** Czy w kolumnie znajduje się cielona góra lodowa. */
		public boolean isIceberg;
		/** Czy w kolumnie znajduje się mniejszy dryfujący odłam lodu (growler / bergy-bit). */
		public boolean isGrowler;
		/** Czy przy płytkim brzegu ma wystawać pojedynczy ciemny głaz polodowcowy. */
		public boolean isShoreBoulder;
		/** Czy pod powierzchnią wody jest podwodna półka z niebieskiego lodu wokół góry lodowej. */
		public boolean isSubmergedShelf;
		/** Czy kolumna leży w pasie śryżu / gruzu lodowego (brash ice) u podnóża klifu. */
		public boolean isBrashApron;
		/** Czy kolumna trafia w poprzeczną szczelinę lodowcową (lub gołą płytę lodu w ICE_SHOVE_PLAINS). */
		public boolean isCrevasse;
		/** Czy na powierzchni lodu biegnie ciemna smuga gruzu morenowego (bocznego lub środkowego). */
		public boolean isMoraineStreak;
		/** Czy kolumna należy do pionowej ściany czołowej klifu cielenia (lub krawędzi brzegowej torosu). */
		public boolean isSheerFace;
		/** Czy kolumna leży we wgłębieniu pionowego żłobienia klifu (albo w spoinie między krami torosów). */
		public boolean isFluteRecess;
		/** Czy kolumna leży na lądowym brzegu (poza konturem wody) w trybie torosów. */
		public boolean isShoreLip;
		/** Czy góra lodowa / growler zawiera wtopiony materiał morenowy (tuf/żwir). */
		public boolean isDirtyIceberg;
		/** Górna wysokość Y lodu w kolumnie (całe bloki). */
		public int iceTopY;
		/** Dolna wysokość Y lodu w kolumnie (kil podwodny lub spód lodowca). */
		public int iceBottomY;
		/** Liczba dodatkowych warstw śniegu (0..7) na szczycie kolumny do wygładzania krzywizny dachu. */
		public int snowCapLayers;
		/** Wysokość podcięcia nawisu (obecnie zarezerwowane / 0 dla torosów). */
		public int overhangUndercutHeight;
		/** Odległość od ściany czołowej klifu (dodatnia za klifem, ujemna przed klifem na jeziorze). */
		public float faceDist;
		/** Współrzędna kolumny wzdłuż osi spływu (używana m.in. do ukosowania warstw lodu). */
		public float flowProj;
		/** Znormalizowana intensywność/grubość lodu w skali 0..100. */
		public byte wallIntensity;
		/** Bufory robocze współdzielone między wywołaniami (zero alokacji w pętli). */
		final IceFloePhase.FloePlateSample plateScratch = new IceFloePhase.FloePlateSample();
		final float[] normScratch = new float[2];

		/** Zeruje wszystkie pola przed oceną kolejnej kolumny. */
		public void reset() {
			hasIce = false;
			isLagoon = false;
			isIceberg = false;
			isGrowler = false;
			isShoreBoulder = false;
			isSubmergedShelf = false;
			isBrashApron = false;
			isCrevasse = false;
			isMoraineStreak = false;
			isSheerFace = false;
			isFluteRecess = false;
			isShoreLip = false;
			isDirtyIceberg = false;
			iceTopY = Short.MIN_VALUE;
			iceBottomY = Short.MIN_VALUE;
			snowCapLayers = 0;
			overhangUndercutHeight = 0;
			faceDist = 0.0f;
			flowProj = 0.0f;
			wallIntensity = 0;
		}
	}

	/**
	 * Prosta klasyfikacja reżimu lodowego basenu wyłącznie na podstawie biomu w środku jeziora,
	 * poziomu wody i szacowanej głębokości niecki (bez skanowania otaczających szczytów).
	 */
	public static CryoRegime classifyBasinRegime(
			Holder<Biome> centerBiome,
			AlpineTarnFeature.LakeBasinData lake,
			int seaLevel
	) {
		if (centerBiome == null) {
			return CryoRegime.LIQUID;
		}
		int relief = Math.max(0, lake.waterLevel - lake.minBasinY);
		int effectiveRelief = Math.max(relief * 2, lake.waterLevel >= seaLevel + 48 ? 24 : relief);
		return CryoRegime.classify(centerBiome, lake.waterLevel, effectiveRelief, seaLevel);
	}

	/**
	 * Pełna klasyfikacja reżimu uwzględniająca otaczającą dolinę: oprócz jezior leżących wprost na
	 * lodowcowych szczytach, awansuje chłodne zamknięte doliny górskie otoczone wysokimi szczytami
	 * ({@code FROZEN_PEAKS}, {@code SNOWY_SLOPES}, {@code JAGGED_PEAKS} lub zimne szczyty) do trybu
	 * pełnodolinowego {@link CryoRegime#GLACIAL_WALL} – nawet jeśli samo dno doliny jest zalesione
	 * ({@code grove} / {@code snowy_taiga} / zimna {@code taiga}).
	 */
	public static CryoRegime classifyBasinRegime(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			BiomeResolver biomeResolver,
			FastHeightSampler heightSampler,
			Holder<Biome> centerBiome,
			AlpineTarnFeature.LakeBasinData lake,
			int seaLevel
	) {
		CryoRegime base = classifyBasinRegime(centerBiome, lake, seaLevel);
		if (base == CryoRegime.GLACIAL_WALL || base == CryoRegime.OCEAN_SINK || centerBiome == null) {
			return base;
		}

		// Awansuj tylko wyraźne, wysoko położone doliny górskie (nigdy płaskich równin ani małych oczek wodnych)
		RegionProfile profile = ctx.profile();
		int minValleyCells = profile == RegionProfile.LITHOSPHERE ? 12 : 12;
		if (lake.basinCellCount < minValleyCells || lake.waterLevel < seaLevel + 16) {
			return base;
		}
		// Nigdy nie awansuj płaskich jezior polarnych równin (snowy_plains i ice_spikes należą do ICE_SHOVE_PLAINS!)
		if (centerBiome.is(Biomes.SNOWY_PLAINS) || centerBiome.is(Biomes.ICE_SPIKES)) {
			return base;
		}

		float centerTemp = centerBiome.value().getBaseTemperature();
		float elevLapse = lake.waterLevel > 80 ? (lake.waterLevel - 80) * 0.00125f : 0.0f;
		float effTemp = Math.min(centerTemp - elevLapse, lake.ambientTempCap);
		// Dopuszczaj alpejskie łąki / gaje / chłodne doliny jeśli otaczają je lodowe szczyty,
		// ale od razu odrzucaj ciepłe niziny (pustynie, sawanny, dżungle).
		if (effTemp > 0.55f) {
			return base;
		}

		// Skanujemy 8 kierunków świata w 3 pierścieniach promieni wokół jeziora, szukając wysokich ścian i lodowych szczytów
		int cx = (lake.minBlockX + lake.maxBlockX) >> 1;
		int cz = (lake.minBlockZ + lake.maxBlockZ) >> 1;
		int cellSize = 1 << lake.cellShift;
		float equivRadius = (float) Math.sqrt((double) lake.basinCellCount * cellSize * cellSize / Math.PI);
		int r1 = Math.round(Math.max(equivRadius * 1.25f, profile == RegionProfile.LITHOSPHERE ? 56.0f : 36.0f));
		int r2 = Math.round(Math.max(equivRadius * 1.95f, profile == RegionProfile.LITHOSPHERE ? 124.0f : 76.0f));
		int r3 = Math.round(Math.max(equivRadius * 2.65f, profile == RegionProfile.LITHOSPHERE ? 200.0f : 120.0f));
		int wallRiseThreshold = profile == RegionProfile.LITHOSPHERE ? 22 : 15;
		int minPeakRise = profile == RegionProfile.LITHOSPHERE ? 30 : 20;

		int glacialPeakSectors = 0;
		int highWallSectors = 0;
		int maxWallRise = 0;

		for (int k = 0; k < 8; k++) {
			double ang = k * (Math.PI * 0.25);
			double ca = Math.cos(ang);
			double sa = Math.sin(ang);

			int bestRise = Integer.MIN_VALUE;
			int bestX = cx;
			int bestZ = cz;
			int bestH = lake.waterLevel;

			for (int ring = 0; ring < 3; ring++) {
				int rad = ring == 0 ? r1 : (ring == 1 ? r2 : r3);
				int sx = cx + (int) Math.round(ca * rad);
				int sz = cz + (int) Math.round(sa * rad);
				// KRYTYCZNE: używamy pełnego 3D sampleHeight (samplePrelimHeight zaniża ostre szczyty/Lithosphere o 40-140 bloków!)
				int ph = heightSampler.sampleHeight(sx, sz);
				int rise = ph - lake.waterLevel;
				if (rise > bestRise) {
					bestRise = rise;
					bestX = sx;
					bestZ = sz;
					bestH = ph;
				}
			}

			if (bestRise > maxWallRise) {
				maxWallRise = bestRise;
			}
			if (bestRise >= wallRiseThreshold) {
				highWallSectors++;
				Holder<Biome> peakBiome = biomeResolver.getNoiseBiome(
						bestX >> 2, Math.max(seaLevel + 16, bestH) >> 2, bestZ >> 2
				);
				if (isGlacialPeakBiome(peakBiome, bestH, seaLevel)) {
					glacialPeakSectors++;
				}
			}
		}

		if ((glacialPeakSectors >= 1 && highWallSectors >= 2 && maxWallRise >= minPeakRise)
				|| (glacialPeakSectors >= 2 && highWallSectors >= 2 && maxWallRise >= wallRiseThreshold)) {
			return CryoRegime.GLACIAL_WALL;
		}
		return base;
	}

	/** Sprawdza, czy dany biom na wysokości {@code surfaceY} liczy się jako szczyt zasilający lodowiec. */
	private static boolean isGlacialPeakBiome(Holder<Biome> biome, int surfaceY, int seaLevel) {
		if (biome == null) {
			return false;
		}
		if (biome.is(Biomes.FROZEN_PEAKS)) {
			return true;
		}
		if (biome.is(Biomes.SNOWY_SLOPES) && surfaceY >= seaLevel + 18) {
			return true;
		}
		if (biome.is(Biomes.JAGGED_PEAKS) && surfaceY >= seaLevel + 20) {
			return true;
		}
		return biome.is(BiomeTags.IS_MOUNTAIN)
				&& biome.value().getBaseTemperature() <= 0.25f
				&& surfaceY >= seaLevel + 32;
	}

	/**
	 * Sprawdza, czy dany biom i wysokość nadają się na dno chłodnej doliny alpejskiej
	 * (wyklucza oceany, płaskie równiny śnieżne, kolce lodowe i zbyt ciepłe/niskie tereny).
	 */
	private static boolean isAlpineValleyFloorBiome(Holder<Biome> biome, int surfaceY, int seaLevel) {
		if (biome == null) {
			return false;
		}
		if (biome.is(BiomeTags.IS_OCEAN)
				|| biome.is(BiomeTags.IS_DEEP_OCEAN)
				|| biome.is(Biomes.SNOWY_PLAINS)
				|| biome.is(Biomes.ICE_SPIKES)) {
			return false;
		}
		float baseTemp = biome.value().getBaseTemperature();
		float elevLapse = surfaceY > 80 ? (surfaceY - 80) * 0.00125f : 0.0f;
		float effTemp = baseTemp - elevLapse;
		return effTemp <= 0.55f && surfaceY >= seaLevel + 14;
	}

	/**
	 * Wyznacza wszystkie samodzielne lodowce dolinne (bez jeziora) nachodzące na region Macro {@code (macroX, macroZ)}.
	 * Zbiera surowe kandydatury z sąsiedztwa 3×3 Macro (gwarantuje 100% bezszwowość na granicach Macro),
	 * deduplikuje je w deterministycznej kolejności i pomija doliny zajęte już przez lodowce jeziorne.
	 */
	public static BasinGlacierPlan[] getResolvedStandaloneValleyGlaciers(
			RegionPos.RegionContext ctx,
			MegaRegion hintMega,
			int macroX,
			int macroZ,
			BasinGlacierPlan[] existingLakeGlaciers
	) {
		RegionProfile profile = ctx.profile();
		int macroMinX = profile.macroMinBlock(macroX);
		int macroMinZ = profile.macroMinBlock(macroZ);
		int macroMaxX = macroMinX + profile.macroSize - 1;
		int macroMaxZ = macroMinZ + profile.macroSize - 1;
		float minLakeGlacierDist = profile == RegionProfile.LITHOSPHERE ? 200.0f : 128.0f;
		float minLakeGlacierDistSq = minLakeGlacierDist * minLakeGlacierDist;

		List<BasinGlacierPlan> collected = null;
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				BasinGlacierPlan[] raw = getRawStandaloneValleyGlaciers(ctx, hintMega, macroX + dx, macroZ + dz);
				for (int i = 0; i < raw.length; i++) {
					BasinGlacierPlan plan = raw[i];
					if (collected == null) {
						collected = new ArrayList<>(8);
					}
					collected.add(plan);
				}
			}
		}
		if (collected == null || collected.isEmpty()) {
			return EMPTY_PLANS;
		}
		// Deterministyczny globalny porządek priorytetów w oknie 3x3 Macro -> symetryczna deduplikacja na granicach
		collected.sort((a, b) -> {
			int cmp = Integer.compare(b.glacierCellCount, a.glacierCellCount);
			if (cmp != 0) return cmp;
			cmp = Integer.compare(a.minBlockX, b.minBlockX);
			return cmp != 0 ? cmp : Integer.compare(a.minBlockZ, b.minBlockZ);
		});
		List<BasinGlacierPlan> resolved = new ArrayList<>(4);
		List<BasinGlacierPlan> acceptedAll = new ArrayList<>(collected.size());
		for (int i = 0; i < collected.size(); i++) {
			BasinGlacierPlan plan = collected.get(i);
			boolean overlapsStandalone = false;
			if (existingLakeGlaciers != null) {
				for (int k = 0; k < existingLakeGlaciers.length; k++) {
					BasinGlacierPlan lg = existingLakeGlaciers[k];
					if (lg != null && lg.intersectsBox(plan.minBlockX - 24, plan.maxBlockX + 24, plan.minBlockZ - 24, plan.maxBlockZ + 24)) {
						overlapsStandalone = true;
						break;
					}
				}
			}
			if (overlapsStandalone) {
				continue;
			}
			for (int k = 0; k < acceptedAll.size(); k++) {
				BasinGlacierPlan ex = acceptedAll.get(k);
				float ddx = plan.centroidX - ex.centroidX;
				float ddz = plan.centroidZ - ex.centroidZ;
				if (ddx * ddx + ddz * ddz < minLakeGlacierDistSq) {
					overlapsStandalone = true;
					break;
				}
			}
			if (overlapsStandalone) {
				continue;
			}
			acceptedAll.add(plan);
			if (plan.intersectsBox(macroMinX, macroMaxX, macroMinZ, macroMaxZ)) {
				resolved.add(plan);
			}
		}
		return resolved.isEmpty() ? EMPTY_PLANS : resolved.toArray(new BasinGlacierPlan[0]);
	}

	/** Zwraca z cache (lub oblicza) listę surowych samodzielnych lodowców dolinnych startujących w danym Macro. */
	private static BasinGlacierPlan[] getRawStandaloneValleyGlaciers(
			RegionPos.RegionContext ctx,
			MegaRegion hintMega,
			int macroX,
			int macroZ
	) {
		int scaleKey = Math.round(wallHeightScale * 100.0f);
		StandaloneMacroKey key = new StandaloneMacroKey(ctx.worldSeed(), macroX, macroZ, ctx.profile(), scaleKey);
		BasinGlacierPlan[] cached = RAW_STANDALONE_CACHE.getIfPresent(key);
		if (cached != null) {
			return cached;
		}
		BasinGlacierPlan[] computed = discoverStandaloneValleyGlaciers(ctx, hintMega, macroX, macroZ);
		BasinGlacierPlan[] prev = RAW_STANDALONE_CACHE.asMap().putIfAbsent(key, computed);
		return prev != null ? prev : computed;
	}

	/**
	 * Kręgosłup (oś centralna) krętej doliny lodowcowej, poprowadzony z góry (indeks 0 = kocioł)
	 * w dół (indeks {@code count - 1} = czoło jęzora / klif cielenia).
	 * Przechowuje współrzędne węzłów, narastającą długość łuku {@code s}, profil dna, wierzchu lodu,
	 * grubości, dopuszczalnej połowy szerokości oraz wysokości ścian bocznych.
	 */
	private record ValleySpine(
			int count,
			float[] x,
			float[] z,
			float[] s,
			float[] floorY,
			float[] iceTopY,
			float[] thickness,
			float[] maxHalfW,
			float[] flankWall,
			float totalLength,
			float endFlowX,
			float endFlowZ,
			float avgFlankWall,
			float maxFlankWall,
			float totalDrop
	) {
	}

	/** Reużywalny wynik rzutu punktu świata {@code (wx, wz)} na łamaną {@link ValleySpine}. */
	private static final class SpineProjection {
		/** Dystans wzdłuż kręgosłupa od początku (kotła). */
		float s;
		/** Odległość boczna ze znakiem (lewo/prawo od osi doliny). */
		float perp;
		/** Wartość bezwzględna odległości bocznej. */
		float absPerp;
		/** Zinterpolowana wysokość górnej powierzchni lodu na osi w tym miejscu. */
		float iceTopY;
		/** Zinterpolowana wysokość dna doliny na osi. */
		float floorY;
		/** Zinterpolowana grubość lodu na osi. */
		float thickness;
		/** Zinterpolowany maksymalny zasięg boczny (połowa szerokości doliny). */
		float maxHalfW;
		/** Czy punkt wychodzi poza początek (za tylną ścianę kotła) z uwzględnieniem marginesu. */
		boolean beyondHead;
		/** Czy punkt wychodzi poza koniec (przed czoło jęzora) z uwzględnieniem marginesu. */
		boolean beyondTip;
	}

	/** Kandydat na samodzielny lodowiec dolinny – punkt startowy kotła, wyznaczony kręgosłup i jego ocena punktowa. */
	private record StandaloneSpineCandidate(
			int headX,
			int headZ,
			ValleySpine spine,
			float score
	) {
	}

	/**
	 * Skanuje pojedynczy region Macro w poszukiwaniu wysokich szczytów lodowcowych ({@code FROZEN_PEAKS},
	 * {@code JAGGED_PEAKS}, {@code SNOWY_SLOPES}), osadza punkty startowe w górnych kotłach polodowcowych
	 * i trasuje grawitacyjne, zakrzywione jęzory lodowcowe spływające W DÓŁ realnymi dolinami od ściany do ściany.
	 * W ciepłych lub płaskich regionach Macro (brak zimnych biomów górskich) kończy działanie w &lt;0.05 ms.
	 */
	private static BasinGlacierPlan[] discoverStandaloneValleyGlaciers(
			RegionPos.RegionContext ctx,
			MegaRegion hintMega,
			int macroX,
			int macroZ
	) {
		RegionProfile profile = ctx.profile();
		int minX = profile.macroMinBlock(macroX);
		int minZ = profile.macroMinBlock(macroZ);
		int macroSize = profile.macroSize;

		BiomeResolver biomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		int seaLevel = heightSampler.getSeaLevel();

		// Szybki wstępny skan biomów siatką 10x10 po całym Macro (tanie odczyty noise-biome -> 0 ms na równinach/ciepłych biomach!)
		int gridN = 10;
		int stride = macroSize / gridN;
		int halfStride = stride >> 1;
		int[] seedXs = null;
		int[] seedZs = null;
		int seedCount = 0;
		boolean litho = profile == RegionProfile.LITHOSPHERE;
		int highQuartY = (seaLevel + (litho ? 116 : 76)) >> 2;
		int midQuartY = (seaLevel + (litho ? 68 : 44)) >> 2;

		for (int gz = 0; gz < gridN; gz++) {
			int wz = minZ + gz * stride + halfStride;
			for (int gx = 0; gx < gridN; gx++) {
				int wx = minX + gx * stride + halfStride;
				Holder<Biome> bHigh = biomeResolver.getNoiseBiome(wx >> 2, highQuartY, wz >> 2);
				boolean match = isColdMountainSeedBiome(bHigh);
				if (!match) {
					Holder<Biome> bMid = biomeResolver.getNoiseBiome(wx >> 2, midQuartY, wz >> 2);
					match = isColdMountainSeedBiome(bMid);
				}
				if (match) {
					if (seedXs == null) {
						seedXs = new int[gridN * gridN];
						seedZs = new int[gridN * gridN];
					}
					seedXs[seedCount] = wx;
					seedZs[seedCount] = wz;
					seedCount++;
				}
			}
		}
		if (seedCount == 0) {
			return EMPTY_PLANS;
		}

		int cirqueStep = litho ? 14 : 9;
		int minStartH = seaLevel + (litho ? 32 : 24);
		float minDrop = litho ? 12.0f : 8.0f;
		float minEntryWall = litho ? 14.0f : 9.0f;
		float maxWallScan = litho ? 180.0f : 108.0f;
		float wallStep = litho ? 10.0f : 6.0f;
		float minAnchorSpacing = litho ? 220.0f : 136.0f;
		float minAnchorSpacingSq = minAnchorSpacing * minAnchorSpacing;

		List<StandaloneSpineCandidate> candidates = new ArrayList<>(8);
		CrossSectionSample csCheck = new CrossSectionSample();

		// Z maksymalnie 24 równomiernie rozłożonych punktów startowych schodzimy z grzbietów w kotły i puszczamy lodowiec W DÓŁ!
		int seedStride = Math.max(1, seedCount / 24);
		for (int sIdx = 0; sIdx < seedCount; sIdx += seedStride) {
			int curX = seedXs[sIdx];
			int curZ = seedZs[sIdx];
			int curH = heightSampler.sampleHeight(curX, curZ);
			if (curH < minStartH) {
				continue;
			}

			// Schodzimy w dół z wypukłych szczytów/grzbietów aż trafimy do PRAWDZIWEJ wklęsłej doliny (zamkniętej z obu stron ścianami!)
			boolean inConcaveValley = false;
			for (int step = 0; step < 10; step++) {
				sampleValleyCrossSection(heightSampler, curX, curZ, curH, 1.0f, 0.0f, maxWallScan, wallStep, csCheck);
				boolean enclosedX = !csCheck.droppedLeft && !csCheck.droppedRight && csCheck.minWallRise >= minEntryWall;
				sampleValleyCrossSection(heightSampler, curX, curZ, curH, 0.0f, 1.0f, maxWallScan, wallStep, csCheck);
				boolean enclosedZ = !csCheck.droppedLeft && !csCheck.droppedRight && csCheck.minWallRise >= minEntryWall;
				if (enclosedX || enclosedZ) {
					inConcaveValley = true;
					break;
				}

				int bestX = curX;
				int bestZ = curZ;
				int bestH = curH;
				for (int d = 0; d < 8; d++) {
					int nx = curX + DX8[d] * cirqueStep;
					int nz = curZ + DZ8[d] * cirqueStep;
					int nh = heightSampler.sampleHeight(nx, nz);
					if (nh < bestH) {
						bestH = nh;
						bestX = nx;
						bestZ = nz;
					}
				}
				if (bestH >= curH - 1) {
					break;
				}
				curX = bestX;
				curZ = bestZ;
				curH = bestH;
				if (curH < minStartH) {
					break;
				}
			}
			if (!inConcaveValley) {
				continue; // Trzymamy się z dala od wypukłych grani, wierzchołków i otwartych zboczy zewnętrznych!
			}

			// Punkt startowy koryta musi leżeć wewnątrz tego Macro (100% deterministyczna własność!) i w zimnych górach
			if (curX < minX || curX >= minX + macroSize || curZ < minZ || curZ >= minZ + macroSize) {
				continue;
			}
			if (curH < minStartH) {
				continue;
			}
			Holder<Biome> headBiome = biomeResolver.getNoiseBiome(curX >> 2, curH >> 2, curZ >> 2);
			if (!isColdMountainSeedBiome(headBiome) && !isGlacialPeakBiome(headBiome, curH, seaLevel) && !isAlpineValleyFloorBiome(headBiome, curH, seaLevel)) {
				continue;
			}

			// Szybka deduplikacja względem kotłów startowych już sprawdzonych w pobliżu
			boolean nearExisting = false;
			for (int c = 0; c < candidates.size(); c++) {
				StandaloneSpineCandidate ex = candidates.get(c);
				long ddx = curX - ex.headX;
				long ddz = curZ - ex.headZ;
				if (ddx * ddx + ddz * ddz < (minAnchorSpacingSq * 0.25f)) {
					nearExisting = true;
					break;
				}
			}
			if (nearExisting) {
				continue;
			}

			// Śledzimy z góry na dół grawitacyjny, zakrzywiony kręgosłup lodowca przez realną dolinę górską!
			ValleySpine spine = traceDownhillSpine(profile, heightSampler, seaLevel, curX, curZ);
			if (spine == null
					|| spine.count < 4
					|| spine.totalDrop < minDrop
					|| spine.maxFlankWall < minEntryWall
					|| spine.avgFlankWall < (litho ? 12.0f : 8.0f)) {
				continue;
			}

			// Sprawdzamy, czy środek płynącego lodowca leży w chłodnej dolinie (nigdy na płaskiej równinie ani ciepłej nizinie)
			int midIdx = spine.count >> 1;
			int midX = Math.round(spine.x[midIdx]);
			int midZ = Math.round(spine.z[midIdx]);
			int midY = Math.round(spine.floorY[midIdx]);
			Holder<Biome> midBiome = biomeResolver.getNoiseBiome(midX >> 2, midY >> 2, midZ >> 2);
			if (!isAlpineValleyFloorBiome(midBiome, midY, seaLevel)) {
				continue;
			}

			float score = spine.maxFlankWall * 1.1f + spine.avgFlankWall * 1.2f + spine.totalDrop * 0.9f + spine.totalLength * 0.25f;
			candidates.add(new StandaloneSpineCandidate(curX, curZ, spine, score));
		}

		if (candidates.isEmpty()) {
			return EMPTY_PLANS;
		}

		candidates.sort((a, b) -> Float.compare(b.score, a.score));
		int megaX = profile.macroToMega(macroX);
		int megaZ = profile.macroToMega(macroZ);
		MegaRegion mega = (hintMega != null && hintMega.megaX == megaX && hintMega.megaZ == megaZ)
				? hintMega
				: MegaRegion.getOrCompute(ctx, megaX, megaZ);

		AlpineTarnFeature.BasinProfile basinProfile = profile == RegionProfile.LITHOSPHERE
				? AlpineTarnFeature.BasinProfile.LITHOSPHERE
				: AlpineTarnFeature.BasinProfile.VANILLA;
		AlpineTarnFeature.LakeBasinData[] homeLakes = AlpineTarnFeature.getResolvedGridWaterworks(
				ctx.registryAccess(),
				ctx.heightAccessor(),
				ctx.chunkGenerator(),
				ctx.randomState(),
				ctx.worldSeed(),
				macroX,
				macroZ,
				minX >> 4,
				minZ >> 4,
				basinProfile
		).lakes();

		int maxStandalonePerMacro = litho ? 3 : 2;
		List<BasinGlacierPlan> built = new ArrayList<>(maxStandalonePerMacro);
		for (int i = 0; i < candidates.size() && built.size() < maxStandalonePerMacro; i++) {
			StandaloneSpineCandidate c = candidates.get(i);
			int mid = c.spine.count >> 1;
			float midX = c.spine.x[mid];
			float midZ = c.spine.z[mid];
			boolean tooClose = false;
			for (int j = 0; j < built.size(); j++) {
				BasinGlacierPlan ex = built.get(j);
				float ddx = midX - ex.centroidX;
				float ddz = midZ - ex.centroidZ;
				if (ddx * ddx + ddz * ddz < minAnchorSpacingSq) {
					tooClose = true;
					break;
				}
			}
			if (tooClose) {
				continue;
			}
			BasinGlacierPlan plan = buildStandaloneValleyPlan(ctx, mega, heightSampler, c);
			if (plan == null || plan.glacierCellCount < 20) {
				continue;
			}
			// Nigdy nie zasypuj istniejącego basenu jeziora ani jeziora proglacjalnego należącego do lodowca jeziornego
			boolean overlapsLake = false;
			for (int l = 0; l < homeLakes.length; l++) {
				AlpineTarnFeature.LakeBasinData lake = homeLakes[l];
				if (lake.intersectsBox(plan.minBlockX - 24, plan.maxBlockX + 24, plan.minBlockZ - 24, plan.maxBlockZ + 24)) {
					overlapsLake = true;
					break;
				}
			}
			if (!overlapsLake) {
				built.add(plan);
			}
		}

		return built.isEmpty() ? EMPTY_PLANS : built.toArray(new BasinGlacierPlan[0]);
	}

	/** Sprawdza, czy biom jest zimnym biomem górskim odpowiednim do zasiania samodzielnego lodowca. */
	private static boolean isColdMountainSeedBiome(Holder<Biome> b) {
		if (b == null) {
			return false;
		}
		return b.is(Biomes.FROZEN_PEAKS)
				|| b.is(Biomes.JAGGED_PEAKS)
				|| b.is(Biomes.SNOWY_SLOPES)
				|| b.is(Biomes.GROVE)
				|| (b.is(BiomeTags.IS_MOUNTAIN) && b.value().getBaseTemperature() <= 0.25f);
	}

	/**
	 * Buduje gotowy {@link BasinGlacierPlan} dla samodzielnego lodowca dolinnego (bez basenu jeziora):
	 * zalewa dolinę wokół wyznaczonego kręgosłupa i odrzuca przypadki, w których lód nie opiera się
	 * na realnych ścianach skalnych lub zbyt mocno „ucieka" na otwarte boki.
	 */
	private static BasinGlacierPlan buildStandaloneValleyPlan(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			FastHeightSampler heightSampler,
			StandaloneSpineCandidate c
	) {
		RegionProfile profile = ctx.profile();
		int cellShift = profile == RegionProfile.LITHOSPHERE ? 3 : 2;
		ValleySpine spine = c.spine;
		int mid = spine.count >> 1;
		int tip = spine.count - 1;
		float centroidX = spine.x[mid];
		float centroidZ = spine.z[mid];
		int baseY = Math.round(spine.floorY[tip]);

		float iceFlux = mega != null ? Math.max(8.0f, mega.sampleIceFlux(c.headX, c.headZ)) : 18.0f;
		long seedHash = mix64(ctx.worldSeed()
				^ ((long) c.headX * 0x9E3779B97F4A7C15L)
				^ ((long) c.headZ * 0xBF58476D1CE4E5B9L));
		float arcPhaseOffset = (((seedHash >>> 20) & 0xFFFFL) / 65536.0f) * (float) (Math.PI * 2.0);

		float peakThickness = 10.0f;
		float maxHalfW = 24.0f;
		for (int i = 0; i < spine.count; i++) {
			if (spine.thickness[i] > peakThickness) peakThickness = spine.thickness[i];
			if (spine.maxHalfW[i] > maxHalfW) maxHalfW = spine.maxHalfW[i];
		}

		ValleyFloodResult vfr = buildCurvedValleyGlacierField(
				profile, null, baseY, cellShift, heightSampler, spine,
				centroidX, centroidZ, spine.endFlowX, spine.endFlowZ,
				-spine.totalLength * 0.5f, spine.totalLength * 0.5f, spine.totalLength * 0.5f, maxHalfW,
				peakThickness, arcPhaseOffset
		);
		// Ścisła kontrola zamknięcia w korycie doliny: boki muszą trafić w skalne ściany (lód nie może się rozlewać poza dolinę!)
		if (vfr.glacierCellCount < 18
				|| vfr.mask == null
				|| vfr.wallContactCount < 10
				|| vfr.openEscapeCount > Math.max(8, vfr.wallContactCount / 2)) {
			return null;
		}

		return new BasinGlacierPlan(
				CryoRegime.GLACIAL_WALL,
				null,
				baseY,
				cellShift,
				ctx.worldSeed(),
				seedHash,
				spine.endFlowX,
				spine.endFlowZ,
				iceFlux,
				peakThickness,
				spine.totalDrop / Math.max(1.0f, spine.totalLength),
				spine.totalDrop,
				0.0f,
				centroidX,
				centroidZ,
				-spine.totalLength * 0.5f,
				spine.totalLength * 0.5f,
				spine.totalLength * 0.5f,
				Math.max(maxHalfW, vfr.valleyHalfWidth),
				1 << cellShift,
				null,
				null,
				null,
				arcPhaseOffset,
				vfr.vCellMinX,
				vfr.vCellMinZ,
				vfr.vGridW,
				vfr.vGridH,
				vfr.mask,
				vfr.terrainH,
				vfr.iceTopY,
				vfr.distFromWallBlocks,
				vfr.flowS,
				vfr.perp,
				spine.totalLength,
				Math.max(maxHalfW, vfr.valleyHalfWidth),
				vfr.glacierCellCount,
				vfr.maxGlacierTopY
		);
	}

	/**
	 * Zwraca z cache (lub buduje od zera) plan lodowca / torosów powiązany z konkretnym basenem jeziora.
	 * Zwraca {@code null}, jeśli reżim to ani {@code GLACIAL_WALL}, ani {@code ICE_SHOVE_PLAINS},
	 * albo gdy niecka nie spełnia wymogów geometrycznych lodowca.
	 */
	public static BasinGlacierPlan getOrBuildPlan(
			RegionPos.RegionContext ctx,
			MegaRegion hintMega,
			AlpineTarnFeature.LakeBasinData lake,
			CryoRegime exactRegime
	) {
		if (exactRegime != CryoRegime.GLACIAL_WALL && exactRegime != CryoRegime.ICE_SHOVE_PLAINS) {
			return null;
		}
		int scaleKey = Math.round(wallHeightScale * 100.0f);
		PlanCacheKey key = new PlanCacheKey(ctx.worldSeed(), lake.startX, lake.startZ, ctx.profile(), scaleKey);
		Optional<BasinGlacierPlan> cached = PLAN_CACHE.getIfPresent(key);
		if (cached != null) {
			return cached.orElse(null);
		}

		Optional<BasinGlacierPlan> built = Optional.ofNullable(buildPlan(ctx, hintMega, lake, exactRegime));
		Optional<BasinGlacierPlan> prev = PLAN_CACHE.asMap().putIfAbsent(key, built);
		return (prev != null ? prev : built).orElse(null);
	}

	/**
	 * Buduje kompletny plan lodowca lub strefy torosów dla danego basenu jeziora:
	 * <ol>
	 *   <li>Liczy BFS-em pole odległości od brzegu, środek ciężkości i kowariancję kształtu niecki.</li>
	 *   <li>Wyznacza wygładzone normalne brzegowe (skierowane od wody ku brzegowi).</li>
	 *   <li>Dla {@code GLACIAL_WALL} dopracowuje kierunek spływu (od szczytów ku najniższemu siodłu i wzdłuż osi doliny),
	 *       ustawia pozycję klifu cielenia, mierzy ściany boczne, trasuje kręgosłup doliny zasilającej i zalewa siatkę.</li>
	 *   <li>Dla {@code ICE_SHOVE_PLAINS} wylicza wysokość i długość rampy spiętrzeń brzegowych (torosów).</li>
	 * </ol>
	 */
	private static BasinGlacierPlan buildPlan(
			RegionPos.RegionContext ctx,
			MegaRegion hintMega,
			AlpineTarnFeature.LakeBasinData lake,
			CryoRegime mode
	) {
		RegionProfile profile = ctx.profile();
		int megaX = profile.blockToMega(lake.startX);
		int megaZ = profile.blockToMega(lake.startZ);
		MegaRegion mega = (hintMega != null && hintMega.megaX == megaX && hintMega.megaZ == megaZ)
				? hintMega
				: MegaRegion.getOrCompute(ctx, megaX, megaZ);

		float[] push = new float[2];
		mega.samplePushVector(lake.startX, lake.startZ, push);
		float megaPushX = push[0];
		float megaPushZ = push[1];
		float iceFlux = mega.sampleIceFlux(lake.startX, lake.startZ);

		long lakeSeed = mix64(ctx.worldSeed()
				^ ((long) lake.startX * 0x9E3779B97F4A7C15L)
				^ ((long) lake.startZ * 0xBF58476D1CE4E5B9L));

		int gridW = lake.gridW;
		int gridH = lake.gridH;
		int gridArea = gridW * gridH;
		int cellShift = lake.cellShift;
		int cellSize = 1 << cellShift;
		int halfCell = cellSize >> 1;
		byte[] inBasin = lake.inBasin;
		short[] cornerHeights = lake.cornerHeights;

		// 1. Wielozródłowy BFS od komórek zewnętrznych (inBasin == 0) do wnętrza -> pole odległości od brzegu
		short[] distBlocks = new short[gridArea];
		Arrays.fill(distBlocks, (short) -1);
		int[] queue = new int[gridArea];
		int qHead = 0;
		int qTail = 0;

		long sumX = 0L;
		long sumZ = 0L;
		int basinCount = 0;

		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			int wz = ((lake.cellMinZ + gz) << cellShift) + halfCell;
			for (int gx = 0; gx < gridW; gx++) {
				int idx = row + gx;
				if (inBasin[idx] == 0) {
					distBlocks[idx] = 0;
					queue[qTail++] = idx;
				} else {
					int wx = ((lake.cellMinX + gx) << cellShift) + halfCell;
					sumX += wx;
					sumZ += wz;
					basinCount++;
				}
			}
		}

		float centroidX = basinCount > 0 ? (float) sumX / basinCount : lake.startX;
		float centroidZ = basinCount > 0 ? (float) sumZ / basinCount : lake.startZ;

		// Liczymy macierz kowariancji 2D kształtu basenu, aby wyrównać lodowiec wzdłuż osi wydłużonej doliny
		double covXX = 0.0;
		double covXZ = 0.0;
		double covZZ = 0.0;
		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			double dz = (((lake.cellMinZ + gz) << cellShift) + halfCell) - centroidZ;
			for (int gx = 0; gx < gridW; gx++) {
				if (inBasin[row + gx] == 0) continue;
				double dx = (((lake.cellMinX + gx) << cellShift) + halfCell) - centroidX;
				covXX += dx * dx;
				covXZ += dx * dz;
				covZZ += dz * dz;
			}
		}

		int maxDist = 0;
		while (qHead < qTail) {
			int idx = queue[qHead++];
			int dNext = distBlocks[idx] + cellSize;
			int gx = idx % gridW;
			int gz = idx / gridW;
			for (int dir = 0; dir < 4; dir++) {
				int nx = gx + DX4[dir];
				int nz = gz + DZ4[dir];
				if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridH) continue;
				int nIdx = nz * gridW + nx;
				if (distBlocks[nIdx] < 0) {
					distBlocks[nIdx] = (short) dNext;
					if (dNext > maxDist) maxDist = dNext;
					queue[qTail++] = nIdx;
				}
			}
		}

		// 2. Normalne brzegowe skierowane na zewnątrz (od wody w stronę najbliższego brzegu)
		float[] normX = new float[gridArea];
		float[] normZ = new float[gridArea];
		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			for (int gx = 0; gx < gridW; gx++) {
				int idx = row + gx;
				int left = gx > 0 ? distBlocks[idx - 1] : 0;
				int right = gx + 1 < gridW ? distBlocks[idx + 1] : 0;
				int up = gz > 0 ? distBlocks[idx - gridW] : 0;
				int down = gz + 1 < gridH ? distBlocks[idx + gridW] : 0;
				normX[idx] = left - right;
				normZ[idx] = up - down;
			}
		}
		smoothAndNormalize(normX, normZ, gridW, gridH, megaPushX, megaPushZ);

		double basinAreaBlocks = (double) Math.max(1, lake.basinCellCount) * cellSize * cellSize;
		float equivRadius = (float) Math.sqrt(basinAreaBlocks / Math.PI);
		float arcPhaseOffset = (((lakeSeed >>> 20) & 0xFFFFL) / 65536.0f) * (float) (Math.PI * 2.0);

		// 3. Dopracowanie wektora spływu dla GLACIAL_WALL:
		//    lód spływa w dół doliny OD najwyższego ośnieżonego masywu W STRONĘ najniższego wylotu niecki,
		//    z wyrównaniem do głównej osi doliny, aby klif cielenia rozciągał się od ściany do ściany!
		FastHeightSampler heightSampler = null;
		float flowX = megaPushX;
		float flowZ = megaPushZ;
		if (mode == CryoRegime.GLACIAL_WALL) {
			heightSampler = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			BiomeResolver biomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
			int seaLevel = heightSampler.getSeaLevel();

			// 3a. Kierunek najniższego siodła na krawędzi niecki (naturalny wylot doliny)
			int minRimH = Integer.MAX_VALUE;
			for (int gz = 1; gz < gridH - 1; gz++) {
				int row = gz * gridW;
				for (int gx = 1; gx < gridW - 1; gx++) {
					int idx = row + gx;
					if (inBasin[idx] != 0) continue;
					if (inBasin[idx - 1] != 0 || inBasin[idx + 1] != 0
							|| inBasin[idx - gridW] != 0 || inBasin[idx + gridW] != 0) {
						int ch = cornerHeights[idx];
						if (ch < minRimH) minRimH = ch;
					}
				}
			}
			float lowRimDirX = 0.0f;
			float lowRimDirZ = 0.0f;
			int lowRimCount = 0;
			int rimBand = minRimH + 8;
			for (int gz = 1; gz < gridH - 1; gz++) {
				int row = gz * gridW;
				int wz = ((lake.cellMinZ + gz) << cellShift) + halfCell;
				for (int gx = 1; gx < gridW - 1; gx++) {
					int idx = row + gx;
					if (inBasin[idx] != 0 || cornerHeights[idx] > rimBand) continue;
					if (inBasin[idx - 1] != 0 || inBasin[idx + 1] != 0
							|| inBasin[idx - gridW] != 0 || inBasin[idx + gridW] != 0) {
						int wx = ((lake.cellMinX + gx) << cellShift) + halfCell;
						float vx = wx - centroidX;
						float vz = wz - centroidZ;
						float len = (float) Math.hypot(vx, vz);
						if (len > 1.0f) {
							lowRimDirX += vx / len;
							lowRimDirZ += vz / len;
							lowRimCount++;
						}
					}
				}
			}
			if (lowRimCount > 0) {
				float len = (float) Math.hypot(lowRimDirX, lowRimDirZ);
				if (len > 1.0e-3f) {
					lowRimDirX /= len;
					lowRimDirZ /= len;
				}
			}

			// 3b. Kierunek spływu od tylnej ściany górskiej (skierowany OD najwyższych zaśnieżonych/lodowych szczytów!)
			float headDownX = 0.0f;
			float headDownZ = 0.0f;
			float r1 = Math.max(equivRadius * 1.45f, profile == RegionProfile.LITHOSPHERE ? 68.0f : 44.0f);
			float r2 = Math.max(equivRadius * 2.55f, profile == RegionProfile.LITHOSPHERE ? 164.0f : 96.0f);
			for (int k = 0; k < 16; k++) {
				double ang = k * (Math.PI / 8.0);
				float ca = (float) Math.cos(ang);
				float sa = (float) Math.sin(ang);
				int sx1 = Math.round(centroidX + ca * r1);
				int sz1 = Math.round(centroidZ + sa * r1);
				int sx2 = Math.round(centroidX + ca * r2);
				int sz2 = Math.round(centroidZ + sa * r2);
				int h1 = heightSampler.sampleHeight(sx1, sz1);
				int h2 = heightSampler.sampleHeight(sx2, sz2);
				int peakH = Math.max(h1, h2);
				int rise = peakH - lake.waterLevel;
				if (rise > 14) {
					int px = h2 >= h1 ? sx2 : sx1;
					int pz = h2 >= h1 ? sz2 : sz1;
					Holder<Biome> pb = biomeResolver.getNoiseBiome(px >> 2, Math.max(seaLevel + 16, peakH) >> 2, pz >> 2);
					float glacialBoost = isGlacialPeakBiome(pb, peakH, seaLevel) ? 1.65f : 1.0f;
					float w = (rise - 10) * glacialBoost;
					headDownX -= ca * w;
					headDownZ -= sa * w;
				}
			}
			float hLen = (float) Math.hypot(headDownX, headDownZ);
			if (hLen > 1.0e-3f) {
				headDownX /= hLen;
				headDownZ /= hLen;
			}

			float bx = megaPushX * 0.22f
					+ (lowRimCount > 0 ? lowRimDirX * 0.28f : 0.0f)
					+ (hLen > 1.0e-3f ? headDownX * 0.50f : 0.0f);
			float bz = megaPushZ * 0.22f
					+ (lowRimCount > 0 ? lowRimDirZ * 0.28f : 0.0f)
					+ (hLen > 1.0e-3f ? headDownZ * 0.50f : 0.0f);
			float bLen = (float) Math.hypot(bx, bz);
			if (bLen > 1.0e-3f) {
				flowX = bx / bLen;
				flowZ = bz / bLen;
			}

			// 3c. Płynne wyrównanie do głównej osi wydłużenia doliny (PCA z kowariancji), gdy niecka jest podłużna
			if (basinCount >= 8) {
				double trace = covXX + covZZ;
				double diff = covXX - covZZ;
				double disc = Math.sqrt(Math.max(0.0, diff * diff + 4.0 * covXZ * covXZ));
				double lambda1 = 0.5 * (trace + disc);
				double lambda2 = Math.max(1.0, 0.5 * (trace - disc));
				double elongation = Math.sqrt(lambda1 / lambda2);
				if (elongation >= 1.32) {
					double angle = 0.5 * Math.atan2(2.0 * covXZ, covXX - covZZ);
					float ax = (float) Math.cos(angle);
					float az = (float) Math.sin(angle);
					if (ax * flowX + az * flowZ < 0.0f) {
						ax = -ax;
						az = -az;
					}
					float axisWeight = (float) Math.min(0.75, (elongation - 1.25) * 0.85);
					float mx = ax * axisWeight + flowX * (1.0f - axisWeight);
					float mz = az * axisWeight + flowZ * (1.0f - axisWeight);
					float mLen = (float) Math.hypot(mx, mz);
					if (mLen > 1.0e-3f) {
						flowX = mx / mLen;
						flowZ = mz / mLen;
					}
				}
			}
		}

		// 4. Rzutujemy basen jeziora na oś spływu, żeby ustawić czoło klifu cielenia w poprzek doliny
		float minProj = Float.POSITIVE_INFINITY;
		float maxProj = Float.NEGATIVE_INFINITY;
		float maxAbsPerp = 8.0f;
		for (int gz = 0; gz < gridH; gz++) {
			int row = gz * gridW;
			float dz = (((lake.cellMinZ + gz) << cellShift) + halfCell) - centroidZ;
			for (int gx = 0; gx < gridW; gx++) {
				if (inBasin[row + gx] == 0) continue;
				float dx = (((lake.cellMinX + gx) << cellShift) + halfCell) - centroidX;
				float proj = dx * flowX + dz * flowZ;
				float perp = Math.abs(-dx * flowZ + dz * flowX);
				if (proj < minProj) minProj = proj;
				if (proj > maxProj) maxProj = proj;
				if (perp > maxAbsPerp) maxAbsPerp = perp;
			}
		}
		if (!Float.isFinite(minProj) || !Float.isFinite(maxProj) || maxProj <= minProj) {
			minProj = -16.0f;
			maxProj = 16.0f;
		}

		float flowSpan = maxProj - minProj;
		float rand01 = ((lakeSeed >>> 40) & 0xFFFFL) / 65536.0f;
		// Zostawiamy spore otwarte jezioro proglacjalne (~44-55% długości basenu) przed wysokim klifem cielenia
		float frontFrac = flowSpan < 44.0f ? 0.58f : (0.45f + rand01 * 0.11f);
		float frontProj = minProj + flowSpan * frontFrac;

		// 5. Proporcje zależne od rozmiaru doliny i strumienia lodu (potężne lodowce w głębokich kanionach, zgrabne w małych kotłach)
		float sizeFactor = Math.min(1.0f, Math.max(0.0f, (equivRadius - 8.0f) / (profile == RegionProfile.LITHOSPHERE ? 105.0f : 56.0f)));
		float fluxFactor = Math.min(1.0f, (float) Math.sqrt(Math.max(1.0f, iceFlux) / 40.0f));
		float combined = 0.72f * sizeFactor + 0.28f * fluxFactor;

		float wallHeight;
		float slopeRisePerBlock;
		float maxSlopeRise;
		float shoveRampLength;

		int vCellMinX = 0;
		int vCellMinZ = 0;
		int vGridW = 0;
		int vGridH = 0;
		byte[] valleyGlacierMask = null;
		short[] valleyTerrainH = null;
		float[] valleyIceTopY = null;
		short[] valleyDistFromWallBlocks = null;
		float[] valleyFlowS = null;
		float[] valleyPerp = null;
		float spineLength = 0.0f;
		float valleyHalfWidth = maxAbsPerp;
		int glacierCellCount = 0;
		int maxGlacierTopY = lake.waterLevel;

		if (mode == CryoRegime.GLACIAL_WALL) {
			// Mierzymy wysokość otaczających ścian bocznych i tylnej ściany nad lustrem wody, by lodowiec naturalnie wypełnił dolinę
			float perpX = -flowZ;
			float perpZ = flowX;
			float leftWallAbove = 14.0f;
			float rightWallAbove = 14.0f;
			float headWallAbove = 24.0f;

			float flankStep = profile == RegionProfile.LITHOSPHERE ? 36.0f : 24.0f;
			float anchorProj = (minProj + frontProj) * 0.5f;
			float anchorX = centroidX + flowX * anchorProj;
			float anchorZ = centroidZ + flowZ * anchorProj;

			for (int s = 1; s <= 4; s++) {
				float dist = maxAbsPerp * 0.85f + s * flankStep;
				int lh = heightSampler.sampleHeight(
						Math.round(anchorX - perpX * dist), Math.round(anchorZ - perpZ * dist)
				);
				int rh = heightSampler.sampleHeight(
						Math.round(anchorX + perpX * dist), Math.round(anchorZ + perpZ * dist)
				);
				leftWallAbove = Math.max(leftWallAbove, lh - lake.waterLevel);
				rightWallAbove = Math.max(rightWallAbove, rh - lake.waterLevel);
			}
			for (int s = 1; s <= 4; s++) {
				float upDist = Math.max(0.0f, frontProj - minProj) * 0.60f + s * (flankStep * 1.20f);
				for (int lat = -1; lat <= 1; lat++) {
					float latOff = lat * Math.max(20.0f, maxAbsPerp * 0.50f);
					int uh = heightSampler.sampleHeight(
							Math.round(centroidX - flowX * upDist + perpX * latOff),
							Math.round(centroidZ - flowZ * upDist + perpZ * latOff)
					);
					headWallAbove = Math.max(headWallAbove, uh - lake.waterLevel);
				}
			}

			float flankWallHeight = Math.min(leftWallAbove, rightWallAbove);
			float maxFlankAbove = Math.max(leftWallAbove, rightWallAbove);
			float minReqLowFlank = profile == RegionProfile.LITHOSPHERE ? 8.0f : 5.0f;
			float minReqHighFlank = profile == RegionProfile.LITHOSPHERE ? 16.0f : 11.0f;
			float minReqHead = profile == RegionProfile.LITHOSPHERE ? 18.0f : 12.0f;
			if (flankWallHeight < minReqLowFlank || maxFlankAbove < minReqHighFlank || headWallAbove < minReqHead) {
				return null; // Za płytka dolina -> zostawiamy jako naturalne zamarznięte jezioro alpejskie!
			}

			float baseMin = profile == RegionProfile.LITHOSPHERE ? 9.0f : 6.5f;
			float baseMax = profile.baseMaxIceWallHeight;
			float rawH = baseMin + combined * Math.max(6.0f, baseMax - baseMin);
			float containmentCap = Math.max(6.5f, flankWallHeight * 0.52f);
			float spanCap = Math.max(6.5f, Math.min(flowSpan, maxAbsPerp * 2.0f) * 0.44f);
			float valleyFillTarget = Math.min(baseMax, Math.max(rawH, Math.min(flankWallHeight * 0.45f, baseMax)));
			wallHeight = Math.min(valleyFillTarget, Math.min(containmentCap, spanCap)) * wallHeightScale;

			slopeRisePerBlock = profile == RegionProfile.LITHOSPHERE ? 0.082f : 0.105f;
			maxSlopeRise = Math.min(
					profile == RegionProfile.LITHOSPHERE ? 48.0f : 30.0f,
					Math.min(headWallAbove * 0.62f, Math.max(wallHeight * 1.45f, flankWallHeight * 0.80f))
			) * Math.min(1.4f, wallHeightScale);
			shoveRampLength = 0.0f;

			// 6. Zakrzywiony kręgosłup doliny (z góry na dół) -> lodowiec grawitacyjny spływający do jeziora od ściany do ściany:
			//    szukamy górnego koryta górskiego zasilającego jezioro, a potem zalewamy dno aż po żłobiony klif cielenia!
			ValleySpine spine = traceLakeFeedingSpine(
					profile, heightSampler, lake,
					centroidX, centroidZ, flowX, flowZ,
					minProj, maxProj, frontProj, maxAbsPerp,
					wallHeight, maxSlopeRise
			);
			ValleyFloodResult vfr = buildCurvedValleyGlacierField(
					profile, lake, lake.waterLevel, lake.cellShift, heightSampler, spine,
					centroidX, centroidZ, flowX, flowZ,
					minProj, maxProj, frontProj, maxAbsPerp,
					wallHeight, arcPhaseOffset
			);
			if (vfr.glacierCellCount < 8
					|| vfr.mask == null
					|| vfr.wallContactCount < 6
					|| vfr.openEscapeCount > Math.max(12, vfr.wallContactCount)) {
				return null; // Otwarta misa na płaskowyżu (brak ścian) -> zostawiamy zwykłe jezioro zamiast lodowego krateru!
			}
			vCellMinX = vfr.vCellMinX;
			vCellMinZ = vfr.vCellMinZ;
			vGridW = vfr.vGridW;
			vGridH = vfr.vGridH;
			valleyGlacierMask = vfr.mask;
			valleyTerrainH = vfr.terrainH;
			valleyIceTopY = vfr.iceTopY;
			valleyDistFromWallBlocks = vfr.distFromWallBlocks;
			valleyFlowS = vfr.flowS;
			valleyPerp = vfr.perp;
			spineLength = spine.totalLength;
			valleyHalfWidth = Math.max(maxAbsPerp, vfr.valleyHalfWidth);
			glacierCellCount = vfr.glacierCellCount;
			maxGlacierTopY = vfr.maxGlacierTopY;
		} else {
			// ICE_SHOVE_PLAINS: naturalne spiętrzenia kier lodu / torosy (~2-4.8 bloku Vanilla, ~2-6.5 bloku Litho)
			float baseMin = 2.0f;
			float baseMax = profile == RegionProfile.LITHOSPHERE ? 6.5f : 4.8f;
			float rawShove = baseMin + combined * (baseMax - baseMin);
			float shoveSpanCap = Math.max(2.0f, equivRadius * 0.16f);
			wallHeight = Math.min(rawShove, shoveSpanCap) * wallHeightScale;
			slopeRisePerBlock = 0.0f;
			maxSlopeRise = 0.0f;
			// Stopniowa rampa spiętrzania zaczynająca się daleko na tafli jeziora (~10-34 bloki przed brzegiem)
			shoveRampLength = Math.max(10.0f, Math.min(34.0f, Math.max(wallHeight * 4.2f, equivRadius * 0.42f)));
		}

		return new BasinGlacierPlan(
				mode,
				lake,
				lake.waterLevel,
				lake.cellShift,
				ctx.worldSeed(),
				lakeSeed,
				flowX,
				flowZ,
				iceFlux,
				wallHeight,
				slopeRisePerBlock,
				maxSlopeRise,
				shoveRampLength,
				centroidX,
				centroidZ,
				minProj,
				maxProj,
				frontProj,
				maxAbsPerp,
				Math.max(cellSize, maxDist),
				distBlocks,
				normX,
				normZ,
				arcPhaseOffset,
				vCellMinX,
				vCellMinZ,
				vGridW,
				vGridH,
				valleyGlacierMask,
				valleyTerrainH,
				valleyIceTopY,
				valleyDistFromWallBlocks,
				valleyFlowS,
				valleyPerp,
				spineLength,
				valleyHalfWidth,
				glacierCellCount,
				maxGlacierTopY
		);
	}

	/**
	 * Wynik zalania koryta doliny lodowcem przez {@link #buildCurvedValleyGlacierField}:
	 * ciasno spakowana siatka maski, terenu, wysokości wierzchu lodu, odległości od ścian,
	 * współrzędnych kręgosłupa oraz statystyk kontaktu ze ścianami vs ucieczki na otwarty teren.
	 */
	private record ValleyFloodResult(
			int vCellMinX,
			int vCellMinZ,
			int vGridW,
			int vGridH,
			byte[] mask,
			short[] terrainH,
			float[] iceTopY,
			short[] distFromWallBlocks,
			float[] flowS,
			float[] perp,
			float valleyHalfWidth,
			int glacierCellCount,
			int maxGlacierTopY,
			int wallContactCount,
			int openEscapeCount
	) {
	}

	/**
	 * Reużywalny wynik badania poprzecznego przekroju doliny po lewej i prawej stronie osi spływu.
	 */
	private static final class CrossSectionSample {
		/** Maksymalne przewyższenie lewej i prawej ściany doliny ponad wysokość środka. */
		float leftWallRise;
		float rightWallRise;
		/** Odległość (w blokach) od środka do szczytu lewej i prawej ściany. */
		float leftWallDist;
		float rightWallDist;
		/** Niższa z obu ścian bocznych – wyznacza bezpieczny limit wysokości wypełnienia doliny. */
		float minWallRise;
		/** Flagi informujące, że teren po lewej/prawej stronie opada zamiast się wznosić (brak ściany / grzbiet). */
		boolean droppedLeft;
		boolean droppedRight;
	}

	/**
	 * Krok po kroku skanuje teren w OBU kierunkach prostopadłych do osi spływu, aby potwierdzić
	 * obecność prawdziwych, ciągłych ścian doliny. Jeśli teren spada poniżej {@code centerH - 7}
	 * zanim wzbije się w zbocze, natychmiast oznacza spadek ({@code dropped}) – dzięki temu wypukłe
	 * grzbiety i otwarte stoki nigdy nie zostaną pomylone z zamkniętą doliną!
	 */
	private static void sampleValleyCrossSection(
			FastHeightSampler heightSampler,
			float cx,
			float cz,
			int centerH,
			float perpX,
			float perpZ,
			float maxScanDist,
			float stepSize,
			CrossSectionSample out
	) {
		float dropTol = 7.0f;
		for (int side = 0; side < 2; side++) {
			float dir = side == 0 ? -1.0f : 1.0f;
			float bestRise = 0.0f;
			float bestDist = stepSize;
			boolean dropped = false;
			for (float d = stepSize; d <= maxScanDist; d += stepSize) {
				int h = heightSampler.sampleHeight(
						Math.round(cx + dir * perpX * d),
						Math.round(cz + dir * perpZ * d)
				);
				float rise = h - centerH;
				if (rise < -dropTol) {
					if (bestRise < 10.0f) {
						dropped = true;
						bestRise = 0.0f;
					}
					break;
				}
				if (rise > bestRise) {
					bestRise = rise;
					bestDist = d;
				} else if (bestRise >= 14.0f && rise < bestRise - 8.0f) {
					// Przekroczyliśmy grań ściany bocznej i zaczęliśmy schodzić po drugiej stronie -> stop na naszej ścianie!
					break;
				}
			}
			if (side == 0) {
				out.leftWallRise = bestRise;
				out.leftWallDist = bestDist;
				out.droppedLeft = dropped;
			} else {
				out.rightWallRise = bestRise;
				out.rightWallDist = bestDist;
				out.droppedRight = dropped;
			}
		}
		out.minWallRise = Math.min(out.leftWallRise, out.rightWallRise);
	}

	/**
	 * Przesuwa punkt osi doliny w bok do faktycznego najniższego dna wklęsłego koryta,
	 * zatrzymując się na ścianach bocznych i urwiskach (żeby nie przeskoczyć do sąsiedniej doliny).
	 */
	private static void recenterIntoValleyBottom(
			FastHeightSampler heightSampler,
			float[] xyOut,
			int curH,
			float perpX,
			float perpZ,
			float maxShift,
			float stepSize
	) {
		float cx = xyOut[0];
		float cz = xyOut[1];
		float bestX = cx;
		float bestZ = cz;
		int bestH = curH;
		for (int side = 0; side < 2; side++) {
			float dir = side == 0 ? -1.0f : 1.0f;
			for (float d = stepSize; d <= maxShift; d += stepSize) {
				float sx = cx + dir * perpX * d;
				float sz = cz + dir * perpZ * d;
				int h = heightSampler.sampleHeight(Math.round(sx), Math.round(sz));
				if (h > curH + 14) {
					break; // Trafiono w boczną ścianę doliny -> przerywamy skan tej strony
				}
				if (h < curH - 26) {
					break; // Strome urwisko -> nie wyskakujemy poza dolinę
				}
				if (h < bestH) {
					bestH = h;
					bestX = sx;
					bestZ = sz;
				}
			}
		}
		if (bestH < curH) {
			xyOut[0] = bestX;
			xyOut[1] = bestZ;
		}
	}

	/**
	 * Trasuje grawitacyjną, wygładzoną pędem oś (kręgosłup) samodzielnego lodowca spływającego W DÓŁ
	 * z wysokiego kotła polodowcowego przez kręte koryto doliny – aż dolina się otworzy, wypłaszczy
	 * lub zejdzie w ciepłą strefę ablacji. Wylicza też monotoniczny profil dna i paraboliczny profil
	 * grubości lodu (zawsze min. ~6 bloków poniżej grani ścian bocznych).
	 */
	private static ValleySpine traceDownhillSpine(
			RegionProfile profile,
			FastHeightSampler heightSampler,
			int seaLevel,
			float startX,
			float startZ
	) {
		boolean litho = profile == RegionProfile.LITHOSPHERE;
		float stepDist = litho ? 14.0f : 9.0f;
		int maxSteps = litho ? 20 : 18;
		float dWall1 = litho ? 32.0f : 20.0f;
		float maxWallScan = litho ? 180.0f : 108.0f;
		float wallStep = litho ? 10.0f : 6.0f;
		float maxRecenter = litho ? 60.0f : 36.0f;
		float minContainmentWall = litho ? 11.0f : 7.5f;
		float minHalfW = litho ? 36.0f : 22.0f;
		float maxHalfWLimit = litho ? 168.0f : 104.0f;

		int maxNodes = maxSteps + 1;
		float[] xs = new float[maxNodes];
		float[] zs = new float[maxNodes];
		float[] rawFloor = new float[maxNodes];
		float[] flanks = new float[maxNodes];
		float[] halfWs = new float[maxNodes];

		float curX = startX;
		float curZ = startZ;
		int curH = heightSampler.sampleHeight(Math.round(curX), Math.round(curZ));
		float vx = 0.0f;
		float vz = 0.0f;
		boolean hasVel = false;

		int count = 0;
		int uphillSteps = 0;
		int flatSteps = 0;
		CrossSectionSample cs = new CrossSectionSample();
		float[] recenterBuf = new float[2];

		for (int step = 0; step <= maxSteps; step++) {
			// Wyznaczamy kierunek najszybszego spadku trzymający się dna doliny z 12 sond promieniowych
			float gradX = 0.0f;
			float gradZ = 0.0f;
			float rShort = stepDist * 1.35f;
			float rMid = stepDist * 2.75f;
			for (int k = 0; k < 12; k++) {
				double ang = k * (Math.PI / 6.0);
				float ca = (float) Math.cos(ang);
				float sa = (float) Math.sin(ang);
				if (hasVel && (ca * vx + sa * vz) < 0.18f) {
					continue; // Nigdy nie zawracaj pod górę ani nie rób agrafkowego nawrotu
				}
				int h1 = heightSampler.sampleHeight(Math.round(curX + ca * rShort), Math.round(curZ + sa * rShort));
				int h2 = heightSampler.sampleHeight(Math.round(curX + ca * rMid), Math.round(curZ + sa * rMid));
				float drop1 = Math.max(0.0f, curH - h1);
				float drop2 = Math.max(0.0f, curH - h2);
				float score = drop1 * 0.65f + drop2 * 0.35f;
				if (score > 0.25f) {
					// Lekki bonus za kierunek prowadzący środkiem wklęsłego koryta (wyższe boki po lewej i prawej)
					float px = -sa;
					float pz = ca;
					int pl = heightSampler.sampleHeight(Math.round(curX + ca * rShort - px * (dWall1 * 0.7f)),
							Math.round(curZ + sa * rShort - pz * (dWall1 * 0.7f)));
					int pr = heightSampler.sampleHeight(Math.round(curX + ca * rShort + px * (dWall1 * 0.7f)),
							Math.round(curZ + sa * rShort + pz * (dWall1 * 0.7f)));
					float troughBonus = 1.0f + Math.min(0.45f, Math.max(0.0f, (Math.min(pl, pr) - h1) * 0.025f));
					float w = score * troughBonus;
					gradX += ca * w;
					gradZ += sa * w;
				}
			}

			float gLen = (float) Math.hypot(gradX, gradZ);
			if (gLen > 1.0e-3f) {
				gradX /= gLen;
				gradZ /= gLen;
				if (hasVel) {
					float mx = vx * 0.45f + gradX * 0.55f;
					float mz = vz * 0.45f + gradZ * 0.55f;
					float mLen = (float) Math.hypot(mx, mz);
					if (mLen > 1.0e-3f) {
						vx = mx / mLen;
						vz = mz / mLen;
					}
				} else {
					vx = gradX;
					vz = gradZ;
					hasVel = true;
				}
			} else if (!hasVel) {
				return null;
			}

			// Dociągamy oś w bok do faktycznego najniższego punktu dna doliny!
			float perpX = -vz;
			float perpZ = vx;
			recenterBuf[0] = curX;
			recenterBuf[1] = curZ;
			recenterIntoValleyBottom(heightSampler, recenterBuf, curH, perpX, perpZ, maxRecenter, wallStep);
			curX = recenterBuf[0];
			curZ = recenterBuf[1];
			curH = heightSampler.sampleHeight(Math.round(curX), Math.round(curZ));

			// Raycast ścian po OBU stronach: natychmiast kończymy, jeśli KTÓREKOLWIEK zbocze opada w dół!
			sampleValleyCrossSection(heightSampler, curX, curZ, curH, perpX, perpZ, maxWallScan, wallStep, cs);
			if (cs.droppedLeft || cs.droppedRight || cs.minWallRise < minContainmentWall) {
				if (count == 0) {
					return null;
				}
				break; // Osiągnięto wylot doliny lub przerwę w grzbiecie -> STOP ściśle wewnątrz koryta!
			}
			float flankWall = cs.minWallRise;
			// Ustawiamy zasięg boczny z REALNEJ zmierzonej odległości do obu ścian (+28 bloków marginesu na szczelne dobicie!)
			float localHalfW = Math.max(minHalfW, Math.min(maxHalfWLimit, Math.max(cs.leftWallDist, cs.rightWallDist) + 28.0f));

			xs[count] = curX;
			zs[count] = curZ;
			rawFloor[count] = curH;
			flanks[count] = flankWall;
			halfWs[count] = localHalfW;
			count++;

			if (step == maxSteps) {
				break;
			}

			float nextX = curX + vx * stepDist;
			float nextZ = curZ + vz * stepDist;
			int nextH = heightSampler.sampleHeight(Math.round(nextX), Math.round(nextZ));
			if (nextH <= seaLevel + 16) {
				break; // Zejście w ciepłą strefę ablacji (topnienia)
			}
			if (nextH > curH + 3) {
				uphillSteps++;
				if (uphillSteps >= 2) {
					break; // Teren zaczął iść pod górę (przeciwległy stok / lokalne dno niecki)
				}
			} else {
				uphillSteps = 0;
			}
			if (count >= 4 && curH - nextH <= 0) {
				flatSteps++;
				if (flatSteps >= 3) {
					break; // Zatrzymanie na płaskiej półce
				}
			} else {
				flatSteps = 0;
			}

			curX = nextX;
			curZ = nextZ;
			curH = nextH;
		}

		if (count < 4) {
			return null;
		}

		// Lekko wygładzamy wewnętrzne punkty kręgosłupa, aby łuk lodowca był płynny
		smoothSpineCoords(xs, zs, count);

		float[] sArr = new float[count];
		sArr[0] = 0.0f;
		for (int i = 1; i < count; i++) {
			sArr[i] = sArr[i - 1] + (float) Math.hypot(xs[i] - xs[i - 1], zs[i] - zs[i - 1]);
		}
		float totalLen = sArr[count - 1];
		if (totalLen < (litho ? 52.0f : 32.0f)) {
			return null;
		}

		// Wygładzamy i wymuszamy monotoniczny spadek dna doliny od kotła (0) do czoła jęzora (count - 1)
		float[] floorY = new float[count];
		floorY[0] = rawFloor[0];
		floorY[count - 1] = rawFloor[count - 1];
		for (int i = 1; i < count - 1; i++) {
			floorY[i] = rawFloor[i - 1] * 0.25f + rawFloor[i] * 0.50f + rawFloor[i + 1] * 0.25f;
		}
		for (int i = count - 2; i >= 0; i--) {
			float segLen = Math.max(1.0f, sArr[i + 1] - sArr[i]);
			floorY[i] = Math.max(floorY[i], floorY[i + 1] + segLen * 0.03f);
		}

		// Liczymy fizycznie realistyczną grubość lodu wzdłuż jęzora:
		// cieńszy początek w kotle -> gruby pień wypełniający dolinę -> paraboliczny nos czołowy (profil Nye'a)!
		float[] thickness = new float[count];
		float[] iceTopY = new float[count];
		float baseMaxThick = profile.baseMaxIceWallHeight * 1.05f;
		float flankSum = 0.0f;
		float maxFlank = 0.0f;
		for (int i = 0; i < count; i++) {
			flankSum += flanks[i];
			if (flanks[i] > maxFlank) maxFlank = flanks[i];
			float t = sArr[i] / totalLen;
			float headFade = (float) smoothstep(0.0, 0.18, t);
			float snoutFade = 1.0f;
			if (t > 0.84f) {
				float u = Math.min(1.0f, (t - 0.84f) / 0.16f);
				snoutFade = (float) Math.sqrt(Math.max(0.0, 1.0 - u * u));
			}
			// Lód musi zostać poniżej OBU grani bocznych (zostawia min. 6 bloków skały wystającej ponad lód po obu stronach!)
			float safeRidgeCap = Math.max(3.0f, flanks[i] - 6.0f);
			float valleyThick = Math.min(baseMaxThick, Math.max(10.0f, flanks[i] * 0.62f)) * wallHeightScale;
			thickness[i] = Math.max(2.0f, Math.min(safeRidgeCap, valleyThick * (0.52f + 0.48f * headFade) * snoutFade));
			iceTopY[i] = floorY[i] + thickness[i];
		}
		// Wygładzamy powierzchnię lodu, pilnujemy monotonicznego spadku w dół i zakazu przelewania się przez granie!
		for (int i = 1; i < count - 1; i++) {
			iceTopY[i] = iceTopY[i - 1] * 0.25f + iceTopY[i] * 0.50f + iceTopY[i + 1] * 0.25f;
			float maxSafeY = rawFloor[i] + Math.max(3.0f, flanks[i] - 5.5f);
			if (iceTopY[i] > maxSafeY) iceTopY[i] = maxSafeY;
		}
		for (int i = count - 2; i >= 0; i--) {
			float maxSafeY = rawFloor[i] + Math.max(3.0f, flanks[i] - 5.5f);
			iceTopY[i] = Math.min(maxSafeY, Math.max(iceTopY[i], iceTopY[i + 1] + 0.25f));
			thickness[i] = Math.max(1.5f, iceTopY[i] - floorY[i]);
		}

		float ex = xs[count - 1] - xs[count - 2];
		float ez = zs[count - 1] - zs[count - 2];
		float eLen = (float) Math.hypot(ex, ez);
		float endFlowX = eLen > 1.0e-3f ? ex / eLen : vx;
		float endFlowZ = eLen > 1.0e-3f ? ez / eLen : vz;
		float avgFlank = flankSum / count;
		float totalDrop = rawFloor[0] - rawFloor[count - 1];

		return new ValleySpine(
				count,
				Arrays.copyOf(xs, count),
				Arrays.copyOf(zs, count),
				sArr,
				floorY,
				iceTopY,
				thickness,
				Arrays.copyOf(halfWs, count),
				Arrays.copyOf(flanks, count),
				totalLen,
				endFlowX,
				endFlowZ,
				avgFlank,
				maxFlank,
				totalDrop
		);
	}

	/**
	 * Trasuje krętą dolinę górską zasilającą jezioro w trybie {@code GLACIAL_WALL}:
	 * najpierw idzie POD GÓRĘ od górnego brzegu jeziora w głąb najwyższego koryta, a następnie odwraca
	 * kolejność węzłów w kręgosłup spływający W DÓŁ i kończący się pionowym klifem cielenia w jeziorze.
	 */
	private static ValleySpine traceLakeFeedingSpine(
			RegionProfile profile,
			FastHeightSampler heightSampler,
			AlpineTarnFeature.LakeBasinData lake,
			float centroidX,
			float centroidZ,
			float flowX,
			float flowZ,
			float minProj,
			float maxProj,
			float frontProj,
			float maxAbsPerp,
			float wallHeight,
			float maxSlopeRise
	) {
		boolean litho = profile == RegionProfile.LITHOSPHERE;
		float stepDist = litho ? 14.0f : 9.0f;
		int maxUpSteps = litho ? 10 : 8;
		float maxWallScan = litho ? 160.0f : 96.0f;
		float wallStep = litho ? 10.0f : 6.0f;
		float minHalfW = Math.max(maxAbsPerp * 1.05f, litho ? 36.0f : 22.0f);
		float maxHalfWLimit = Math.min(litho ? 160.0f : 96.0f, Math.max(maxAbsPerp * 1.85f, litho ? 96.0f : 58.0f));
		float flowSpan = Math.max(16.0f, maxProj - minProj);

		// Startujemy z górnego brzegu jeziora i wspinamy się w górę krętego koryta zasilającej doliny
		float startBackProj = Math.min(frontProj - 8.0f, minProj + flowSpan * 0.15f);
		float curX = centroidX + flowX * startBackProj;
		float curZ = centroidZ + flowZ * startBackProj;
		int curH = Math.max(lake.waterLevel, heightSampler.sampleHeight(Math.round(curX), Math.round(curZ)));
		float upX = -flowX;
		float upZ = -flowZ;

		float[] upXs = new float[maxUpSteps + 1];
		float[] upZs = new float[maxUpSteps + 1];
		float[] upFloor = new float[maxUpSteps + 1];
		float[] upFlank = new float[maxUpSteps + 1];
		float[] upHalfW = new float[maxUpSteps + 1];
		int upCount = 0;
		upXs[upCount] = curX;
		upZs[upCount] = curZ;
		upFloor[upCount] = curH;
		upFlank[upCount] = Math.max(16.0f, wallHeight * 1.6f);
		upHalfW[upCount] = maxHalfWLimit;
		upCount++;
		CrossSectionSample cs = new CrossSectionSample();

		for (int step = 0; step < maxUpSteps; step++) {
			float bestScore = Float.NEGATIVE_INFINITY;
			float bestDirX = upX;
			float bestDirZ = upZ;
			float bestNX = curX;
			float bestNZ = curZ;
			int bestNH = curH;
			float bestFlank = 0.0f;
			float bestReach = maxHalfWLimit;

			// Skanujemy 7 kątów w stożku w górę doliny (-60..+60°), żeby trzymać się krętego dna doliny
			for (int a = -3; a <= 3; a++) {
				double rad = a * (Math.PI / 9.0);
				float ca = (float) Math.cos(rad);
				float sa = (float) Math.sin(rad);
				float dx = upX * ca - upZ * sa;
				float dz = upX * sa + upZ * ca;
				float nx = curX + dx * stepDist;
				float nz = curZ + dz * stepDist;
				int nh = heightSampler.sampleHeight(Math.round(nx), Math.round(nz));
				int rise = nh - curH;
				if (rise < 0 || rise > 24) {
					continue;
				}
				// Kontrola ścian bocznych prostopadle do kandydata -> nigdy nie wspina się na wypukłe grzbiety!
				float px = -dz;
				float pz = dx;
				sampleValleyCrossSection(heightSampler, nx, nz, nh, px, pz, maxWallScan, wallStep, cs);
				if (cs.droppedLeft || cs.droppedRight) {
					continue;
				}
				float flank = cs.minWallRise;
				// Idealne koryto wznosi się łagodnie (~2-10 bloków na krok) przy wysokich skalnych ścianach po obu stronach!
				float idealRise = Math.max(0.0f, 12.0f - Math.abs(rise - 5.0f));
				float forwardBias = (3 - Math.abs(a)) * 1.5f;
				float score = flank * 1.35f + idealRise * 1.1f + forwardBias;
				if (score > bestScore) {
					bestScore = score;
					bestDirX = dx;
					bestDirZ = dz;
					bestNX = nx;
					bestNZ = nz;
					bestNH = nh;
					bestFlank = flank;
					bestReach = Math.max(minHalfW, Math.min(maxHalfWLimit, Math.max(cs.leftWallDist, cs.rightWallDist) + 28.0f));
				}
			}
			if (bestScore == Float.NEGATIVE_INFINITY || bestFlank < (litho ? 10.0f : 7.0f)) {
				break; // Dotarto do tylnej ściany kotła albo przełęczy!
			}
			if (bestNH - lake.waterLevel > maxSlopeRise + wallHeight * 0.9f) {
				break;
			}
			// Wygładzamy kierunek wspinaczki
			float mx = upX * 0.45f + bestDirX * 0.55f;
			float mz = upZ * 0.45f + bestDirZ * 0.55f;
			float mLen = (float) Math.hypot(mx, mz);
			if (mLen > 1.0e-3f) {
				upX = mx / mLen;
				upZ = mz / mLen;
			}
			curX = bestNX;
			curZ = bestNZ;
			curH = bestNH;
			upXs[upCount] = curX;
			upZs[upCount] = curZ;
			upFloor[upCount] = curH;
			upFlank[upCount] = bestFlank;
			upHalfW[upCount] = bestReach;
			upCount++;
		}

		// Odwracamy punkty: indeks 0 = wysoki kocioł górski -> spływ W DÓŁ prosto w klif cielenia na jeziorze!
		int count = upCount + 2;
		float[] xs = new float[count];
		float[] zs = new float[count];
		float[] rawFloor = new float[count];
		float[] flanks = new float[count];
		float[] halfWs = new float[count];
		for (int i = 0; i < upCount; i++) {
			int src = upCount - 1 - i;
			xs[i] = upXs[src];
			zs[i] = upZs[src];
			rawFloor[i] = upFloor[src];
			flanks[i] = upFlank[src];
			halfWs[i] = upHalfW[src];
		}
		// Dokładamy węzeł śródbasenowy oraz końcowy węzeł klifu cielenia wewnątrz jeziora
		float midBasinProj = (startBackProj + frontProj) * 0.5f;
		xs[upCount] = centroidX + flowX * midBasinProj;
		zs[upCount] = centroidZ + flowZ * midBasinProj;
		rawFloor[upCount] = lake.waterLevel;
		flanks[upCount] = Math.max(20.0f, wallHeight * 2.0f);
		halfWs[upCount] = maxHalfWLimit;

		xs[upCount + 1] = centroidX + flowX * frontProj;
		zs[upCount + 1] = centroidZ + flowZ * frontProj;
		rawFloor[upCount + 1] = lake.waterLevel;
		flanks[upCount + 1] = Math.max(20.0f, wallHeight * 2.0f);
		halfWs[upCount + 1] = maxHalfWLimit;

		smoothSpineCoords(xs, zs, count);

		float[] sArr = new float[count];
		sArr[0] = 0.0f;
		for (int i = 1; i < count; i++) {
			sArr[i] = sArr[i - 1] + (float) Math.hypot(xs[i] - xs[i - 1], zs[i] - zs[i - 1]);
		}
		float totalLen = Math.max(16.0f, sArr[count - 1]);

		float[] floorY = new float[count];
		float[] iceTopY = new float[count];
		float[] thickness = new float[count];
		floorY[count - 1] = lake.waterLevel;
		iceTopY[count - 1] = lake.waterLevel + wallHeight;
		thickness[count - 1] = wallHeight;

		float maxIceCeiling = lake.waterLevel + wallHeight + maxSlopeRise;
		float slopeMin = litho ? 0.045f : 0.060f;
		for (int i = count - 2; i >= 0; i--) {
			float segLen = Math.max(1.0f, sArr[i + 1] - sArr[i]);
			floorY[i] = Math.max(floorY[i + 1], rawFloor[i]);
			float t = sArr[i] / totalLen;
			float headFade = i == 0 && upCount >= 3 ? 0.45f : (float) (0.55 + 0.45 * smoothstep(0.0, 0.25, t));
			float localThick = Math.min(wallHeight * 1.05f, Math.max(7.0f, flanks[i] * 0.48f)) * headFade;
			float terrainGuided = floorY[i] + localThick;
			float minDownhillY = iceTopY[i + 1] + segLen * slopeMin;
			float ridgeContainmentCap = i < upCount ? (rawFloor[i] + Math.max(4.0f, flanks[i] - 5.5f)) : maxIceCeiling;
			float maxDryCap = i < upCount ? (floorY[i] + Math.max(10.0f, wallHeight * 1.15f)) : maxIceCeiling;
			float targetY = Math.min(ridgeContainmentCap, Math.min(maxIceCeiling, Math.min(maxDryCap, Math.max(minDownhillY, terrainGuided))));
			iceTopY[i] = Math.max(iceTopY[i + 1], targetY);
			thickness[i] = Math.max(4.0f, iceTopY[i] - floorY[i]);
		}

		float flankSum = 0.0f;
		float maxFlank = 0.0f;
		for (int i = 0; i < count; i++) {
			flankSum += flanks[i];
			if (flanks[i] > maxFlank) maxFlank = flanks[i];
		}
		return new ValleySpine(
				count, xs, zs, sArr, floorY, iceTopY, thickness, halfWs, flanks,
				totalLen, flowX, flowZ, flankSum / count, maxFlank, floorY[0] - lake.waterLevel
		);
	}

	/** 3-punktowe wygładzenie (0.22 / 0.56 / 0.22) wewnętrznych współrzędnych łamanej kręgosłupa (końce bez zmian). */
	private static void smoothSpineCoords(float[] xs, float[] zs, int count) {
		if (count < 4) {
			return;
		}
		float[] tx = new float[count];
		float[] tz = new float[count];
		tx[0] = xs[0];
		tz[0] = zs[0];
		tx[count - 1] = xs[count - 1];
		tz[count - 1] = zs[count - 1];
		for (int i = 1; i < count - 1; i++) {
			tx[i] = xs[i - 1] * 0.22f + xs[i] * 0.56f + xs[i + 1] * 0.22f;
			tz[i] = zs[i - 1] * 0.22f + zs[i] * 0.56f + zs[i + 1] * 0.22f;
		}
		System.arraycopy(tx, 0, xs, 0, count);
		System.arraycopy(tz, 0, zs, 0, count);
	}

	/**
	 * Rzutuje punkt świata {@code (wx, wz)} na najbliższy segment łamanej {@link ValleySpine}
	 * i wpisuje do {@code out} zinterpolowane parametry: dystans wzdłuż osi {@code s},
	 * przesunięcie boczne {@code perp}, docelową wysokość lodu, dno, grubość, zasięg boczny
	 * oraz flagi wyjścia poza początek/koniec doliny.
	 */
	private static void projectOntoSpine(
			ValleySpine spine,
			float wx,
			float wz,
			float headPad,
			float tipPad,
			SpineProjection out
	) {
		float bestDistSq = Float.POSITIVE_INFINITY;
		int bestSeg = 0;
		float bestU = 0.0f;
		float bestRawDot = 0.0f;
		float bestSegLen = 1.0f;
		float bestTx = spine.endFlowX;
		float bestTz = spine.endFlowZ;
		float bestPx = spine.x[0];
		float bestPz = spine.z[0];

		int lastSeg = spine.count - 2;
		for (int i = 0; i <= lastSeg; i++) {
			float x0 = spine.x[i];
			float z0 = spine.z[i];
			float dx = spine.x[i + 1] - x0;
			float dz = spine.z[i + 1] - z0;
			float segLenSq = dx * dx + dz * dz;
			if (segLenSq < 1.0e-4f) continue;
			float segLen = (float) Math.sqrt(segLenSq);
			float invLen = 1.0f / segLen;
			float tx = dx * invLen;
			float tz = dz * invLen;
			float rawDot = (wx - x0) * tx + (wz - z0) * tz;
			float u = Math.max(0.0f, Math.min(1.0f, rawDot * invLen));
			float px = x0 + dx * u;
			float pz = z0 + dz * u;
			float ex = wx - px;
			float ez = wz - pz;
			float distSq = ex * ex + ez * ez;
			if (distSq < bestDistSq) {
				bestDistSq = distSq;
				bestSeg = i;
				bestU = u;
				bestRawDot = rawDot;
				bestSegLen = segLen;
				bestTx = tx;
				bestTz = tz;
				bestPx = px;
				bestPz = pz;
			}
		}

		float s0 = spine.s[bestSeg];
		float s1 = spine.s[bestSeg + 1];
		out.s = s0 + (s1 - s0) * bestU;
		float perp = (wx - bestPx) * (-bestTz) + (wz - bestPz) * bestTx;
		out.perp = perp;
		out.absPerp = Math.abs(perp);
		out.iceTopY = spine.iceTopY[bestSeg] + (spine.iceTopY[bestSeg + 1] - spine.iceTopY[bestSeg]) * bestU;
		out.floorY = spine.floorY[bestSeg] + (spine.floorY[bestSeg + 1] - spine.floorY[bestSeg]) * bestU;
		out.thickness = spine.thickness[bestSeg] + (spine.thickness[bestSeg + 1] - spine.thickness[bestSeg]) * bestU;
		out.maxHalfW = spine.maxHalfW[bestSeg] + (spine.maxHalfW[bestSeg + 1] - spine.maxHalfW[bestSeg]) * bestU;
		out.beyondHead = (bestSeg == 0 && bestRawDot < -headPad);
		out.beyondTip = (bestSeg == lastSeg && bestRawDot > bestSegLen + tipPad);
	}

	/**
	 * Zalewa krętą dolinę górską lodowcem od ściany do ściany wokół wyznaczonego kręgosłupa {@link ValleySpine}.
	 * Rozszerza maskę BFS-em w boki aż do styku z litymi zboczami (100% szczelnie bez szpar!),
	 * jednocześnie blokując przelewanie się przez niskie przełęcze i powstawanie wiszącego lodu nad nizinami.
	 */
	private static ValleyFloodResult buildCurvedValleyGlacierField(
			RegionProfile profile,
			AlpineTarnFeature.LakeBasinData lake,
			int baseLevel,
			int cellShift,
			FastHeightSampler heightSampler,
			ValleySpine spine,
			float centroidX,
			float centroidZ,
			float flowX,
			float flowZ,
			float minProj,
			float maxProj,
			float frontProj,
			float maxAbsPerp,
			float wallHeight,
			float arcPhaseOffset
	) {
		int cellSize = 1 << cellShift;
		int halfCell = cellSize >> 1;
		int waterLevel = baseLevel;
		float flowSpan = Math.max(16.0f, maxProj - minProj);

		// Ciasny bounding box obejmujący kręgosłup (+ basen jeziora jeśli istnieje) z marginesem na szerokość doliny
		float maxSpineHW = 28.0f;
		float minSX = Float.POSITIVE_INFINITY;
		float maxSX = Float.NEGATIVE_INFINITY;
		float minSZ = Float.POSITIVE_INFINITY;
		float maxSZ = Float.NEGATIVE_INFINITY;
		for (int i = 0; i < spine.count; i++) {
			if (spine.x[i] < minSX) minSX = spine.x[i];
			if (spine.x[i] > maxSX) maxSX = spine.x[i];
			if (spine.z[i] < minSZ) minSZ = spine.z[i];
			if (spine.z[i] > maxSZ) maxSZ = spine.z[i];
			if (spine.maxHalfW[i] > maxSpineHW) maxSpineHW = spine.maxHalfW[i];
		}
		int pad = (int) Math.ceil(maxSpineHW * 1.25f) + cellSize * 3;
		int minWX = Math.round(minSX) - pad;
		int maxWX = Math.round(maxSX) + pad;
		int minWZ = Math.round(minSZ) - pad;
		int maxWZ = Math.round(maxSZ) + pad;
		if (lake != null) {
			minWX = Math.min(minWX, lake.minBlockX - cellSize * 2);
			maxWX = Math.max(maxWX, lake.maxBlockX + cellSize * 2);
			minWZ = Math.min(minWZ, lake.minBlockZ - cellSize * 2);
			maxWZ = Math.max(maxWZ, lake.maxBlockZ + cellSize * 2);
		}

		int sCellMinX = (minWX >> cellShift) - 1;
		int sCellMaxX = (maxWX >> cellShift) + 1;
		int sCellMinZ = (minWZ >> cellShift) - 1;
		int sCellMaxZ = (maxWZ >> cellShift) + 1;

		// Ograniczamy okno robocze do 128x128 komórek (wystarcza na szerokie doliny i chroni pamięć/czas CPU)
		int maxSide = 128;
		if (sCellMaxX - sCellMinX + 1 > maxSide) {
			int centerCx = Math.round((minSX + maxSX) * 0.5f) >> cellShift;
			sCellMinX = centerCx - (maxSide >> 1);
			sCellMaxX = sCellMinX + maxSide - 1;
		}
		if (sCellMaxZ - sCellMinZ + 1 > maxSide) {
			int centerCz = Math.round((minSZ + maxSZ) * 0.5f) >> cellShift;
			sCellMinZ = centerCz - (maxSide >> 1);
			sCellMaxZ = sCellMinZ + maxSide - 1;
		}

		int sW = sCellMaxX - sCellMinX + 1;
		int sH = sCellMaxZ - sCellMinZ + 1;
		int sArea = sW * sH;

		short[] sTerrainH = new short[sArea];
		Arrays.fill(sTerrainH, UNSET_HEIGHT);
		byte[] sMask = new byte[sArea];
		// Stan komórki: 0 = nieodwiedzona, 1 = zalana lodowcem, 2 = styk ze ścianą górską, 3 = otwarta krawędź ucieczki
		byte[] sState = new byte[sArea];
		byte[] sCoreProtected = new byte[sArea];
		float[] sRawTargetY = new float[sArea];
		float[] sFlowS = new float[sArea];
		float[] sPerp = new float[sArea];
		Arrays.fill(sFlowS, Float.NaN);

		// Kopiujemy już spróbkowane wysokości narożników jeziora (zero zbędnych wywołań gęstości 3D!)
		if (lake != null) {
			for (int lz = 0; lz < lake.gridH; lz++) {
				int sz = (lake.cellMinZ + lz) - sCellMinZ;
				if (sz < 0 || sz >= sH) continue;
				int lRow = lz * lake.gridW;
				int sRow = sz * sW;
				for (int lx = 0; lx < lake.gridW; lx++) {
					int sx = (lake.cellMinX + lx) - sCellMinX;
					if (sx < 0 || sx >= sW) continue;
					sTerrainH[sRow + sx] = lake.cornerHeights[lRow + lx];
				}
			}
		}

		float frontBuffer = cellSize * 1.5f;
		float headPad = cellSize * 1.25f;
		float tipPad = lake != null ? frontBuffer : cellSize * 1.0f;
		int maxGlacierCells = profile == RegionProfile.LITHOSPHERE ? 2400 : 1400;

		int[] queue = new int[sArea];
		int qHead = 0;
		int qTail = 0;
		int glacierCount = 0;
		int wallContactCount = 0;
		int openEscapeCount = 0;
		SpineProjection projOut = new SpineProjection();

		// 1a. Zasiewamy kolejkę BFS wzdłuż każdego odcinka kręgosłupa doliny (od góry do dołu!)
		for (int seg = 0; seg < spine.count - 1; seg++) {
			float x0 = spine.x[seg];
			float z0 = spine.z[seg];
			float dx = spine.x[seg + 1] - x0;
			float dz = spine.z[seg + 1] - z0;
			float segLen = (float) Math.hypot(dx, dz);
			int steps = Math.max(1, (int) Math.ceil(segLen / Math.max(2.0f, cellSize * 0.65f)));
			for (int st = 0; st <= steps; st++) {
				float u = st / (float) steps;
				float px = x0 + dx * u;
				float pz = z0 + dz * u;
				int cx = Math.round(px) >> cellShift;
				int cz = Math.round(pz) >> cellShift;
				int sx = cx - sCellMinX;
				int sz = cz - sCellMinZ;
				if (sx <= 1 || sx >= sW - 2 || sz <= 1 || sz >= sH - 2) continue;
				int sIdx = sz * sW + sx;
				if (sState[sIdx] != 0) continue;

				int wx = (cx << cellShift) + halfCell;
				int wz = (cz << cellShift) + halfCell;
				if (lake != null) {
					float ldx = wx - centroidX;
					float ldz = wz - centroidZ;
					float lProj = ldx * flowX + ldz * flowZ;
					float lPerp = -ldx * flowZ + ldz * flowX;
					float effFront = computeEffectiveFront(frontProj, flowSpan, maxAbsPerp, lPerp, arcPhaseOffset);
					if (effFront - lProj < -frontBuffer) continue;
				}
				projectOntoSpine(spine, wx, wz, headPad, tipPad, projOut);
				float pNorm = Math.min(1.3f, projOut.absPerp / Math.max(16.0f, projOut.maxHalfW));
				float crown = (1.0f - pNorm * pNorm * 0.55f) * Math.min(2.0f, projOut.thickness * 0.09f);
				float targetY = projOut.iceTopY + crown;

				int nh = sTerrainH[sIdx];
				if (nh == UNSET_HEIGHT) {
					nh = heightSampler.sampleHeight(cx << cellShift, cz << cellShift);
					sTerrainH[sIdx] = (short) nh;
				}
				if (nh < targetY) {
					sState[sIdx] = 1;
					sMask[sIdx] = 1;
					sRawTargetY[sIdx] = targetY;
					sFlowS[sIdx] = projOut.s;
					sPerp[sIdx] = projOut.perp;
					queue[qTail++] = sIdx;
					glacierCount++;
				}
			}
		}

		// 1b. Dla lodowców jeziornych zasiewamy też górną część basenu za klifem cielenia (i oznaczamy ją jako chroniony rdzeń)
		if (lake != null) {
			for (int lz = 0; lz < lake.gridH; lz++) {
				int cz = lake.cellMinZ + lz;
				int sz = cz - sCellMinZ;
				if (sz <= 0 || sz >= sH - 1) continue;
				int lRow = lz * lake.gridW;
				int sRow = sz * sW;
				int wz = (cz << cellShift) + halfCell;
				for (int lx = 0; lx < lake.gridW; lx++) {
					if (lake.inBasin[lRow + lx] == 0) continue;
					int cx = lake.cellMinX + lx;
					int sx = cx - sCellMinX;
					if (sx <= 0 || sx >= sW - 1) continue;
					int wx = (cx << cellShift) + halfCell;
					float dx = wx - centroidX;
					float dz = wz - centroidZ;
					float proj = dx * flowX + dz * flowZ;
					float perp = -dx * flowZ + dz * flowX;
					float effFront = computeEffectiveFront(frontProj, flowSpan, maxAbsPerp, perp, arcPhaseOffset);
					float distBehind = effFront - proj;
					if (distBehind >= -frontBuffer) {
						int sIdx = sRow + sx;
						sCoreProtected[sIdx] = 1;
						if (sState[sIdx] == 0) {
							projectOntoSpine(spine, wx, wz, headPad, tipPad, projOut);
							float pNorm = Math.min(1.3f, projOut.absPerp / Math.max(16.0f, projOut.maxHalfW));
							float crown = (1.0f - pNorm * pNorm * 0.55f) * Math.min(3.2f, wallHeight * 0.11f);
							sState[sIdx] = 1;
							sMask[sIdx] = 1;
							sRawTargetY[sIdx] = Math.max(waterLevel + wallHeight * 0.85f, projOut.iceTopY) + crown;
							sFlowS[sIdx] = projOut.s;
							sPerp[sIdx] = projOut.perp;
							queue[qTail++] = sIdx;
							glacierCount++;
						}
					}
				}
			}
		}

		// Śledzimy ciasny prostokąt i maksymalną połowę szerokości faktycznie zalanego lodowca
		int minFloodX = sW;
		int maxFloodX = -1;
		int minFloodZ = sH;
		int maxFloodZ = -1;
		float maxFloodPerp = maxAbsPerp;

		// Przebieg 1: 4-kierunkowy flood-fill rozlewający lód w boki od kręgosłupa aż do ścian doliny
		while (qHead < qTail) {
			int idx = queue[qHead++];
			int sx = idx % sW;
			int sz = idx / sW;
			if (sx < minFloodX) minFloodX = sx;
			if (sx > maxFloodX) maxFloodX = sx;
			if (sz < minFloodZ) minFloodZ = sz;
			if (sz > maxFloodZ) maxFloodZ = sz;

			for (int d = 0; d < 4; d++) {
				int nx = sx + DX4[d];
				int nz = sz + DZ4[d];
				if (nx < 0 || nx >= sW || nz < 0 || nz >= sH) continue;
				int nIdx = nz * sW + nx;
				if (sState[nIdx] != 0) continue;

				int ncx = sCellMinX + nx;
				int ncz = sCellMinZ + nz;
				int nwx = (ncx << cellShift) + halfCell;
				int nwz = (ncz << cellShift) + halfCell;

				if (lake != null) {
					float dx = nwx - centroidX;
					float dz = nwz - centroidZ;
					float proj = dx * flowX + dz * flowZ;
					float lPerp = -dx * flowZ + dz * flowX;
					float effFront = computeEffectiveFront(frontProj, flowSpan, maxAbsPerp, lPerp, arcPhaseOffset);
					// Nie wychodzimy poza bufor czoła klifu -> dzięki temu ściana cielenia zostaje idealnie pionowa!
					if (effFront - proj < -frontBuffer) {
						continue;
					}
				}

				projectOntoSpine(spine, nwx, nwz, headPad, tipPad, projOut);
				if (projOut.beyondHead || (lake == null && projOut.beyondTip)) {
					sState[nIdx] = 3;
					// Zamierzona granica wygaszania przy kotle lub nosie jęzora (NIE liczy się jako niekontrolowana ucieczka!)
					continue;
				}

				float pNorm = Math.min(1.3f, projOut.absPerp / Math.max(16.0f, projOut.maxHalfW));
				float crown = (1.0f - pNorm * pNorm * 0.55f) * Math.min(2.0f, projOut.thickness * 0.09f);
				float targetY = projOut.iceTopY + crown;
				sRawTargetY[nIdx] = targetY;
				sFlowS[nIdx] = projOut.s;
				sPerp[nIdx] = projOut.perp;

				int nh = sTerrainH[nIdx];
				if (nh == UNSET_HEIGHT) {
					nh = heightSampler.sampleHeight(ncx << cellShift, ncz << cellShift);
					sTerrainH[nIdx] = (short) nh;
				}

				// Naturalne zbocze / ściana doliny wystaje ponad lód -> szczelny styk ze skałą!
				if (nh >= targetY) {
					sState[nIdx] = 2; // styk ze ścianą górską (pełna wysokość lodu wchodzi wprost w skałę!)
					wallContactCount++;
					continue;
				}

				// Sprawdzamy, czy komórka leży wewnątrz pierwotnego basenu jeziora
				boolean inLake = false;
				if (lake != null) {
					int lGx = ncx - lake.cellMinX;
					int lGz = ncz - lake.cellMinZ;
					if (lGx >= 0 && lGx < lake.gridW && lGz >= 0 && lGz < lake.gridH) {
						inLake = lake.inBasin[lGz * lake.gridW + lGx] != 0;
					}
				}

				// Szeroki zasięg boczny wyliczony z realnej odległości do ścian -> zawsze domyka dolinę od ściany do ściany!
				float t = projOut.s / Math.max(1.0f, spine.totalLength);
				float endTaper = lake == null && t > 0.80f
						? (float) Math.sqrt(Math.max(0.25, 1.0 - Math.pow((t - 0.80) / 0.24, 2.0)))
						: 1.0f;
				float allowedHalfW = Math.max(28.0f, projOut.maxHalfW * 1.15f * endTaper);

				// Zabezpieczenie przed wylaniem na boki: wypełnia U-kształtne doliny, ale blokuje wiszące ściany lodu!
				float maxDryThickness = Math.max(34.0f, projOut.thickness * 2.20f);
				boolean tooThickOverDryGround = !inLake && (targetY - nh) > maxDryThickness;
				boolean hitsSearchEdge = (nx <= 1 || nx >= sW - 2 || nz <= 1 || nz >= sH - 2);
				boolean dropsBelowValley = !inLake && nh < projOut.floorY - 22.0f;
				boolean exceedsWidth = projOut.absPerp > allowedHalfW;
				boolean exceedsBudget = glacierCount >= maxGlacierCells;

				if (hitsSearchEdge || dropsBelowValley || tooThickOverDryGround || exceedsWidth || exceedsBudget) {
					sState[nIdx] = 3; // otwarta krawędź ucieczki -> łagodnie wygasimy lód do gruntu!
					// Każda boczna granica, która nie trafiła w skałę, zlicza się jako ucieczka poza koryto
					openEscapeCount++;
					continue;
				}

				sState[nIdx] = 1;
				sMask[nIdx] = 1;
				if (projOut.absPerp > maxFloodPerp) {
					maxFloodPerp = projOut.absPerp;
				}
				queue[qTail++] = nIdx;
				glacierCount++;
			}
		}

		// Zabezpieczenie awaryjne, gdyby nic się nie zalało
		if (glacierCount == 0 || maxFloodX < minFloodX || maxFloodZ < minFloodZ) {
			int fallbackCellX = lake != null ? lake.cellMinX : (Math.round(centroidX) >> cellShift);
			int fallbackCellZ = lake != null ? lake.cellMinZ : (Math.round(centroidZ) >> cellShift);
			return new ValleyFloodResult(
					fallbackCellX, fallbackCellZ, 0, 0,
					null, null, null, null, null, null, maxAbsPerp, 0, waterLevel, 0, 0
			);
		}

		// Przepakowujemy wynik do ciasnej siatki końcowej z marginesem 1 komórki z każdej strony
		int padMinX = Math.max(0, minFloodX - 1);
		int padMaxX = Math.min(sW - 1, maxFloodX + 1);
		int padMinZ = Math.max(0, minFloodZ - 1);
		int padMaxZ = Math.min(sH - 1, maxFloodZ + 1);

		int vW = padMaxX - padMinX + 1;
		int vH = padMaxZ - padMinZ + 1;
		int vArea = vW * vH;
		int vCellMinX = sCellMinX + padMinX;
		int vCellMinZ = sCellMinZ + padMinZ;

		byte[] vMask = new byte[vArea];
		byte[] vProtected = new byte[vArea];
		short[] vTerrainH = new short[vArea];
		float[] vIceTopY = new float[vArea];
		short[] vDistWall = new short[vArea];
		float[] vFlowS = new float[vArea];
		float[] vPerp = new float[vArea];
		short[] openEdgeDist = new short[vArea];
		Arrays.fill(vDistWall, (short) -1);
		Arrays.fill(openEdgeDist, (short) -1);

		int[] wallQ = new int[vArea];
		int wallHead = 0;
		int wallTail = 0;

		int[] openQ = new int[vArea];
		int openHead = 0;
		int openTail = 0;

		for (int vz = 0; vz < vH; vz++) {
			int sz = padMinZ + vz;
			int sRow = sz * sW;
			int vRow = vz * vW;
			int ncz = vCellMinZ + vz;
			int nwz = (ncz << cellShift) + halfCell;
			for (int vx = 0; vx < vW; vx++) {
				int sx = padMinX + vx;
				int sIdx = sRow + sx;
				int vIdx = vRow + vx;

				byte st = sState[sIdx];
				vMask[vIdx] = sMask[sIdx];
				vProtected[vIdx] = sCoreProtected[sIdx];

				int th = sTerrainH[sIdx];
				if (th == UNSET_HEIGHT) {
					int ncx = vCellMinX + vx;
					th = heightSampler.sampleHeight(ncx << cellShift, ncz << cellShift);
				}
				vTerrainH[vIdx] = (short) th;

				float targetY = sRawTargetY[sIdx];
				float fS = sFlowS[sIdx];
				float fP = sPerp[sIdx];
				if (Float.isNaN(fS) || targetY == 0.0f) {
					int ncx = vCellMinX + vx;
					int nwx = (ncx << cellShift) + halfCell;
					projectOntoSpine(spine, nwx, nwz, headPad, tipPad, projOut);
					float pNorm = Math.min(1.3f, projOut.absPerp / Math.max(16.0f, projOut.maxHalfW));
					float crown = (1.0f - pNorm * pNorm * 0.55f) * Math.min(2.0f, projOut.thickness * 0.09f);
					targetY = projOut.iceTopY + crown;
					fS = projOut.s;
					fP = projOut.perp;
				}
				vIceTopY[vIdx] = targetY;
				vFlowS[vIdx] = fS;
				vPerp[vIdx] = fP;

				if (st == 3) {
					// Otwarta krawędź ucieczki -> źródło BFS do łagodnego wygaszania brzegów jęzora
					openEdgeDist[vIdx] = 0;
					openQ[openTail++] = vIdx;
				}
				if (st == 2 || st == 3) {
					// Krawędź boczna / skalna -> źródło BFS odległości od ścian (pod pasy moreny bocznej)
					vDistWall[vIdx] = 0;
					wallQ[wallTail++] = vIdx;
				}
			}
		}

		// Przebieg 2a: BFS odległości do wnętrza WYŁĄCZNIE od otwartych krawędzi (nie rusza klifu cielenia ani ścian skalnych!)
		float featherDist = profile == RegionProfile.LITHOSPHERE ? 24.0f : 16.0f;
		int maxFeatherBlocks = (int) Math.ceil(featherDist) + cellSize;
		while (openHead < openTail) {
			int idx = openQ[openHead++];
			int nextD = openEdgeDist[idx] + cellSize;
			if (nextD > maxFeatherBlocks) continue;
			int vx = idx % vW;
			int vz = idx / vW;
			for (int d = 0; d < 4; d++) {
				int nx = vx + DX4[d];
				int nz = vz + DZ4[d];
				if (nx < 0 || nx >= vW || nz < 0 || nz >= vH) continue;
				int nIdx = nz * vW + nx;
				if (openEdgeDist[nIdx] < 0 && vMask[nIdx] != 0) {
					openEdgeDist[nIdx] = (short) nextD;
					openQ[openTail++] = nIdx;
				}
			}
		}

		// Przebieg 2b: BFS odległości w głąb lodowca od skalnych ścian doliny (dla smug moreny bocznej)
		while (wallHead < wallTail) {
			int idx = wallQ[wallHead++];
			int nextD = vDistWall[idx] + cellSize;
			int vx = idx % vW;
			int vz = idx / vW;
			for (int d = 0; d < 4; d++) {
				int nx = vx + DX4[d];
				int nz = vz + DZ4[d];
				if (nx < 0 || nx >= vW || nz < 0 || nz >= vH) continue;
				int nIdx = nz * vW + nx;
				if (vDistWall[nIdx] < 0 && vMask[nIdx] != 0) {
					vDistWall[nIdx] = (short) nextD;
					wallQ[wallTail++] = nIdx;
				}
			}
		}

		// Przebieg 3: Łagodne wygaszenie powierzchni lodu do gruntu TYLKO tam, gdzie openEdgeDist < featherDist
		int maxTopY = waterLevel;
		for (int i = 0; i < vArea; i++) {
			if (vDistWall[i] < 0) {
				vDistWall[i] = (short) 256;
			}
			int od = openEdgeDist[i];
			if (od >= 0 && od < featherDist) {
				float f = (float) smoothstep(0.0, featherDist, od);
				if (vProtected[i] != 0) {
					// Rdzeń doliny i klif cielenia zachowują wysokość nawet jeśli brzeg niecki opada w pobliżu
					float minCoreY = waterLevel + wallHeight * 0.72f;
					float feathered = Math.max(minCoreY, (vTerrainH[i] - 1.5f) + (vIceTopY[i] - (vTerrainH[i] - 1.5f)) * f);
					vIceTopY[i] = Math.min(vIceTopY[i], feathered);
				} else {
					float groundAnchor = vTerrainH[i] - 1.5f;
					vIceTopY[i] = groundAnchor + (vIceTopY[i] - groundAnchor) * f;
				}
			}
		}

		// Przebieg 3b: Dwukrotne wygładzenie 2D powierzchni lodowca dla płynnej, naturalnej krzywizny alpejskiej
		// (zostawia otwartą krawędź przyklejoną do gruntu, wygładzając wnętrze i przejścia przy ścianach!)
		float[] smoothTmp = new float[vArea];
		for (int pass = 0; pass < 2; pass++) {
			System.arraycopy(vIceTopY, 0, smoothTmp, 0, vArea);
			for (int vz = 1; vz < vH - 1; vz++) {
				int vRow = vz * vW;
				for (int vx = 1; vx < vW - 1; vx++) {
					int vIdx = vRow + vx;
					if (vMask[vIdx] == 0 || openEdgeDist[vIdx] == 0) continue;
					float sum = vIceTopY[vIdx] * 4.0f;
					float wSum = 4.0f;
					for (int d = 0; d < 4; d++) {
						int nIdx = vIdx + DX4[d] + DZ4[d] * vW;
						if (vMask[nIdx] != 0 || sState[(padMinZ + (nIdx / vW)) * sW + (padMinX + (nIdx % vW))] == 2) {
							sum += vIceTopY[nIdx];
							wSum += 1.0f;
						}
					}
					smoothTmp[vIdx] = sum / wSum;
				}
			}
			System.arraycopy(smoothTmp, 0, vIceTopY, 0, vArea);
		}

		// Przebieg 3c: 1-komórkowa „uszczelka" na komórkach styku ze skałą (st == 2) sąsiadujących z lodem.
		// Ponieważ placeGlacialWallInChunk pomija kolumny gdzie groundY >= topY, lód wypełnia każdą
		// 1-blokową wnękę skalną na styk bez szpar i bez nadpisywania skały!
		byte[] sealedMask = Arrays.copyOf(vMask, vArea);
		for (int vz = 0; vz < vH; vz++) {
			int sz = padMinZ + vz;
			int sRow = sz * sW;
			int vRow = vz * vW;
			for (int vx = 0; vx < vW; vx++) {
				int vIdx = vRow + vx;
				if (vMask[vIdx] != 0) continue;
				if (sState[sRow + (padMinX + vx)] != 2) continue;
				boolean touchesIce = false;
				for (int d = 0; d < 4; d++) {
					int nx = vx + DX4[d];
					int nz = vz + DZ4[d];
					if (nx >= 0 && nx < vW && nz >= 0 && nz < vH && vMask[nz * vW + nx] != 0) {
						touchesIce = true;
						break;
					}
				}
				if (touchesIce) {
					sealedMask[vIdx] = 1;
				}
			}
		}
		vMask = sealedMask;

		for (int i = 0; i < vArea; i++) {
			if (vMask[i] != 0) {
				int roundedTop = Math.round(vIceTopY[i]);
				if (roundedTop > maxTopY) {
					maxTopY = roundedTop;
				}
			}
		}

		return new ValleyFloodResult(
				vCellMinX, vCellMinZ, vW, vH,
				vMask, vTerrainH, vIceTopY, vDistWall, vFlowS, vPerp,
				maxFloodPerp, glacierCount, maxTopY,
				wallContactCount, openEscapeCount
		);
	}

	/**
	 * Wylicza zakrzywioną linię czoła klifu cielenia w funkcji przesunięcia bocznego {@code perp}:
	 * delikatne wybrzuszenie pośrodku doliny (szybszy środek strumienia) + dwie szerokie fale zatok.
	 */
	private static float computeEffectiveFront(
			float frontProj,
			float flowSpan,
			float maxPerpSpan,
			float perp,
			float arcPhaseOffset
	) {
		float perpNorm = Math.min(1.25f, Math.abs(perp) / Math.max(18.0f, maxPerpSpan * 1.15f));
		float lobeBulge = (1.0f - perpNorm * perpNorm * 0.55f) * Math.min(18.0f, flowSpan * 0.12f);
		double broadBays = Math.sin(perp * 0.042 + arcPhaseOffset) * 5.8
				+ Math.cos(perp * 0.098 - arcPhaseOffset * 1.4) * 2.8;
		return frontProj + lobeBulge + (float) broadBays;
	}

	/**
	 * Główna funkcja ewaluacji Nano dla pojedynczej kolumny świata {@code (wx, wz)}.
	 * Dla trybu {@code GLACIAL_WALL} deleguje do {@link #evaluateGlacialWallColumn},
	 * a dla {@code ICE_SHOVE_PLAINS} interpoluje dwuliniowo dane basenu jeziora i wywołuje {@link #evaluateIceShoveColumn}.
	 */
	public static void evaluateColumn(BasinGlacierPlan plan, int wx, int wz, ColumnSample out) {
		out.reset();
		if (wx < plan.minBlockX || wx > plan.maxBlockX || wz < plan.minBlockZ || wz > plan.maxBlockZ) {
			return;
		}
		if (plan.mode == CryoRegime.GLACIAL_WALL) {
			evaluateGlacialWallColumn(plan, wx, wz, out);
			return;
		}

		AlpineTarnFeature.LakeBasinData lake = plan.lake;
		if (wx < lake.minBlockX || wx > lake.maxBlockX || wz < lake.minBlockZ || wz > lake.maxBlockZ) {
			return;
		}
		int cellShift = lake.cellShift;
		int gx = (wx >> cellShift) - lake.cellMinX;
		int gz = (wz >> cellShift) - lake.cellMinZ;
		int gridW = lake.gridW;
		int gridH = lake.gridH;
		if (gx < 0 || gx + 1 >= gridW || gz < 0 || gz + 1 >= gridH) {
			return;
		}

		int idx00 = gz * gridW + gx;
		int idx01 = idx00 + gridW;
		byte b00 = lake.inBasin[idx00];
		byte b10 = lake.inBasin[idx00 + 1];
		byte b01 = lake.inBasin[idx01];
		byte b11 = lake.inBasin[idx01 + 1];
		int basinCorners = b00 + b10 + b01 + b11;
		if (basinCorners == 0) {
			return;
		}

		int cellSize = 1 << cellShift;
		int cellMask = cellSize - 1;
		double invCellSize = 1.0 / cellSize;
		double fx = (wx & cellMask) * invCellSize;
		double fz = (wz & cellMask) * invCellSize;

		double w0 = b00 + (b10 - b00) * fx;
		double w1 = b01 + (b11 - b01) * fx;
		double basinWeight = w0 + (w1 - w0) * fz;

		double h0 = lake.cornerHeights[idx00] + (lake.cornerHeights[idx00 + 1] - lake.cornerHeights[idx00]) * fx;
		double h1 = lake.cornerHeights[idx01] + (lake.cornerHeights[idx01 + 1] - lake.cornerHeights[idx01]) * fx;
		double interpH = h0 + (h1 - h0) * fz;

		double d0 = plan.distFromRimBlocks[idx00] + (plan.distFromRimBlocks[idx00 + 1] - plan.distFromRimBlocks[idx00]) * fx;
		double d1 = plan.distFromRimBlocks[idx01] + (plan.distFromRimBlocks[idx01 + 1] - plan.distFromRimBlocks[idx01]) * fx;
		double distFromRim = d0 + (d1 - d0) * fz;

		double nx0 = plan.edgeNormalX[idx00] + (plan.edgeNormalX[idx00 + 1] - plan.edgeNormalX[idx00]) * fx;
		double nx1 = plan.edgeNormalX[idx01] + (plan.edgeNormalX[idx01 + 1] - plan.edgeNormalX[idx01]) * fx;
		double nz0 = plan.edgeNormalZ[idx00] + (plan.edgeNormalZ[idx00 + 1] - plan.edgeNormalZ[idx00]) * fx;
		double nz1 = plan.edgeNormalZ[idx01] + (plan.edgeNormalZ[idx01 + 1] - plan.edgeNormalZ[idx01]) * fx;
		double enx = nx0 + (nx1 - nx0) * fz;
		double enz = nz0 + (nz1 - nz0) * fz;
		double nLen = Math.hypot(enx, enz);
		if (nLen > 1.0e-4) {
			enx /= nLen;
			enz /= nLen;
		} else {
			enx = plan.pushDirX;
			enz = plan.pushDirZ;
		}
		evaluateIceShoveColumn(plan, wx, wz, cellSize, basinCorners, basinWeight, interpH, distFromRim, enx, enz, out);
	}

	/**
	 * Ewaluuje kolumnę trybu {@code GLACIAL_WALL}:
	 * <ul>
	 *   <li>Za klifem cielenia (lub dla samodzielnego lodowca): interpoluje siatkę dolinną, dodaje falowanie
	 *       firnu/ogiwów, poprzeczne szczeliny lodowcowe, żłobienia klifu, smugi moreny i kwantyzację na warstwy śniegu.</li>
	 *   <li>Przed klifem cielenia (tylko wewnątrz konturu jeziora): generuje jezioro proglacjalne ze śryżem (brash ice)
	 *       przy klifie, górami lodowymi, growlerami oraz głazami brzegowymi.</li>
	 * </ul>
	 */
	private static void evaluateGlacialWallColumn(
			BasinGlacierPlan plan,
			int wx,
			int wz,
			ColumnSample out
	) {
		AlpineTarnFeature.LakeBasinData lake = plan.lake;
		int waterLevel = plan.baseLevel;
		int cellShift = plan.cellShift;
		int cellSize = 1 << cellShift;
		int cellMask = cellSize - 1;
		double invCellSize = 1.0 / cellSize;
		double fx = (wx & cellMask) * invCellSize;
		double fz = (wz & cellMask) * invCellSize;

		float dx = wx - plan.centroidX;
		float dz = wz - plan.centroidZ;
		float proj = dx * plan.pushDirX + dz * plan.pushDirZ;
		float perp = -dx * plan.pushDirZ + dz * plan.pushDirX;
		out.flowProj = proj;

		// Zakrzywione czoło klifu typu Perito Moreno + głębokie pionowe żłobienia (filary i szczeliny)
		float flowSpan = Math.max(16.0f, plan.maxFlowProj - plan.minFlowProj);
		float baseFront = computeEffectiveFront(plan.frontProj, flowSpan, plan.maxPerpSpan, perp, plan.arcPhaseOffset);

		double fluteWaveA = Math.abs(Math.sin(perp * 0.22 + plan.arcPhaseOffset * 0.7));
		double fluteWaveB = Math.abs(Math.sin(perp * 0.47 - plan.arcPhaseOffset * 1.9 + Math.sin(perp * 0.11) * 1.4));
		double fluteOffset = (fluteWaveA * 3.8 + fluteWaveB * 2.0) - 2.9;
		boolean inFluteRecess = fluteWaveA < 0.32 || fluteWaveB < 0.26;

		float effectiveFront = baseFront + (float) fluteOffset;
		float distBehindCliff = effectiveFront - proj;
		out.faceDist = distBehindCliff;
		out.isFluteRecess = inFluteRecess;

		// =========================================================================
		// KRĘTY LODOWIEC DOLINNY (LUB CZĘŚĆ ZA KLIFEM CIELENIA DLA LODOWCA JEZIORNEGO)
		// =========================================================================
		if (lake == null || distBehindCliff >= 0.0f) {
			if (plan.valleyGlacierMask == null || plan.vGridW <= 1 || plan.vGridH <= 1) {
				return;
			}
			int vx = (wx >> cellShift) - plan.vCellMinX;
			int vz = (wz >> cellShift) - plan.vCellMinZ;
			if (vx < 0 || vx + 1 >= plan.vGridW || vz < 0 || vz + 1 >= plan.vGridH) {
				return;
			}
			int vIdx00 = vz * plan.vGridW + vx;
			int vIdx01 = vIdx00 + plan.vGridW;
			byte m00 = plan.valleyGlacierMask[vIdx00];
			byte m10 = plan.valleyGlacierMask[vIdx00 + 1];
			byte m01 = plan.valleyGlacierMask[vIdx01];
			byte m11 = plan.valleyGlacierMask[vIdx01 + 1];
			int gCorners = m00 + m10 + m01 + m11;
			if (gCorners == 0) {
				return;
			}

			double mw0 = m00 + (m10 - m00) * fx;
			double mw1 = m01 + (m11 - m01) * fx;
			double glacierWeight = mw0 + (mw1 - mw0) * fz;
			if (gCorners < 4 && glacierWeight < 0.05) {
				return;
			}

			double top0 = plan.valleyIceTopY[vIdx00] + (plan.valleyIceTopY[vIdx00 + 1] - plan.valleyIceTopY[vIdx00]) * fx;
			double top1 = plan.valleyIceTopY[vIdx01] + (plan.valleyIceTopY[vIdx01 + 1] - plan.valleyIceTopY[vIdx01]) * fx;
			double baseTopY = top0 + (top1 - top0) * fz;

			double th0 = plan.valleyTerrainH[vIdx00] + (plan.valleyTerrainH[vIdx00 + 1] - plan.valleyTerrainH[vIdx00]) * fx;
			double th1 = plan.valleyTerrainH[vIdx01] + (plan.valleyTerrainH[vIdx01 + 1] - plan.valleyTerrainH[vIdx01]) * fx;
			double interpTerrainH = th0 + (th1 - th0) * fz;

			double dw0 = plan.valleyDistFromWallBlocks[vIdx00] + (plan.valleyDistFromWallBlocks[vIdx00 + 1] - plan.valleyDistFromWallBlocks[vIdx00]) * fx;
			double dw1 = plan.valleyDistFromWallBlocks[vIdx01] + (plan.valleyDistFromWallBlocks[vIdx01 + 1] - plan.valleyDistFromWallBlocks[vIdx01]) * fx;
			double distFromWall = dw0 + (dw1 - dw0) * fz;

			// Zakrzywione współrzędne spływu (flowS = długość wzdłuż osi doliny, curvedPerp = przesunięcie w bok od osi!)
			float flowCoord = proj;
			float perpCoord = perp;
			if (plan.valleyFlowS != null && plan.valleyPerp != null) {
				double fs0 = plan.valleyFlowS[vIdx00] + (plan.valleyFlowS[vIdx00 + 1] - plan.valleyFlowS[vIdx00]) * fx;
				double fs1 = plan.valleyFlowS[vIdx01] + (plan.valleyFlowS[vIdx01 + 1] - plan.valleyFlowS[vIdx01]) * fx;
				flowCoord = (float) (fs0 + (fs1 - fs0) * fz);

				double fp0 = plan.valleyPerp[vIdx00] + (plan.valleyPerp[vIdx00 + 1] - plan.valleyPerp[vIdx00]) * fx;
				double fp1 = plan.valleyPerp[vIdx01] + (plan.valleyPerp[vIdx01 + 1] - plan.valleyPerp[vIdx01]) * fx;
				perpCoord = (float) (fp0 + (fp1 - fp0) * fz);
			}
			out.flowProj = flowCoord;

			double approxThickness = baseTopY - Math.min(waterLevel, interpTerrainH);
			if (baseTopY < interpTerrainH - 14.0 && gCorners < 4) {
				return;
			}

			// Skalujemy rzeźbę powierzchni względem lokalnej grubości lodu, aby cienkie nosy jęzorów były gładkie
			float localIceDepth = (float) Math.max(0.0, baseTopY - interpTerrainH);
			float reliefScale = (float) smoothstep(2.0, 12.0, Math.max(localIceDepth, approxThickness * 0.45));

			// Współrzędne odkształcone ścinaniem prędkości (środek płynie szybciej niż boki przy ścianach -> łuki!)
			float perpNorm = Math.min(1.25f, Math.abs(perpCoord) / Math.max(18.0f, plan.valleyHalfWidth));
			double shearArc = perpNorm * perpNorm * Math.min(18.0, plan.valleyHalfWidth * 0.22);
			double warpP = shearArc
					+ Math.sin(perpCoord * 0.055 + plan.arcPhaseOffset) * 3.8
					+ Math.cos(flowCoord * 0.048 - plan.arcPhaseOffset) * 2.4;

			// Płynne, rzeźbione wiatrem fale firnu i ogiwów na dachu lodowca (bez schodkowych artefaktów)
			double waveA = Math.sin((flowCoord + warpP * 0.85) * 0.055 + plan.arcPhaseOffset);
			double waveB = Math.sin(perpCoord * 0.048 - flowCoord * 0.022 + plan.arcPhaseOffset * 1.7);
			double waveC = Math.cos((flowCoord - perpCoord * 0.45) * 0.095 - plan.arcPhaseOffset * 0.6);
			double smoothSwell = waveA * 0.50 + waveB * 0.32 + waveC * 0.18;
			float maxDeckAmp = Math.min(1.65f, Math.max(0.65f, plan.wallHeight * 0.055f));
			float seracRelief = (float) (smoothSwell * maxDeckAmp) * reliefScale;

			// Łukowate, poprzeczne szczeliny lodowcowe (blue ice) tnące w poprzek spływu doliny
			double crevPhase = Math.abs(Math.sin((flowCoord + warpP * 1.05) * 0.14));
			boolean isCrevasse = false;
			float crevCut = 0.0f;
			float distFromTerminus = lake != null ? distBehindCliff : Math.max(0.0f, plan.spineLength - flowCoord);
			if (plan.wallHeight >= 8.0f && distFromTerminus > 3.5f && distFromWall > 6.0 && localIceDepth > 6.5f) {
				if (crevPhase < 0.085) {
					isCrevasse = true;
					float t = (float) (1.0 - crevPhase / 0.085);
					crevCut = (t * t) * Math.min(3.6f, Math.min(localIceDepth * 0.35f, plan.wallHeight * 0.16f));
				}
			}

			// Rzeźbione wcięcia w linii korony klifu na żłobieniach (tylko dla lodowców jeziornych)
			float fluteSkyline = (lake != null && distBehindCliff < 4.8f && inFluteRecess)
					? -Math.min(2.2f, plan.wallHeight * 0.09f) * reliefScale
					: 0.0f;

			// Ciemny gruz moreny bocznej wzdłuż ścian skalnych + kręta wstęga moreny środkowej
			boolean moraineStreak = false;
			if (plan.valleyHalfWidth >= 20.0f && plan.wallHeight >= 9.0f && distFromTerminus > 8.0f && !isCrevasse && smoothSwell > -0.25) {
				double streakPos = perpNorm + Math.sin(flowCoord * 0.038 + plan.arcPhaseOffset) * 0.085;
				if ((distFromWall < 8.5 && distFromWall > 1.0 && Math.sin(flowCoord * 0.10 + perpCoord * 0.07) > 0.10)
						|| (plan.valleyHalfWidth >= 30.0f && Math.abs(streakPos - 0.42) < 0.052 && Math.sin(flowCoord * 0.08 - perpCoord * 0.06) > 0.02)) {
					moraineStreak = true;
				}
			}

			// Lodowce jeziorne mają pionowy klif cielenia; samodzielne jęzory w suchych dolinach mają łagodne, zaokrąglone czoło
			boolean sheerFace = lake != null && distBehindCliff <= 4.2f;

			// Kwantyzacja wysokości dachu do 1/8 bloku -> liczba warstw śniegu (0..7) daje gładkie krzywizny!
			double exactTopY = baseTopY + seracRelief + fluteSkyline - crevCut;
			int qEighths = (int) Math.round(exactTopY * 8.0);
			int topY = Math.floorDiv(qEighths, 8);
			int snowCapLayers = (!sheerFace && !isCrevasse && !moraineStreak) ? Math.floorMod(qEighths, 8) : 0;

			out.hasIce = true;
			out.isCrevasse = isCrevasse;
			out.isMoraineStreak = moraineStreak;
			out.isSheerFace = sheerFace;
			out.iceTopY = topY;
			out.snowCapLayers = snowCapLayers;
			out.iceBottomY = Math.min(waterLevel - 2, (int) Math.floor(interpTerrainH) - 2);
			out.wallIntensity = (byte) Math.min(100, Math.max(18, Math.round((localIceDepth / Math.max(1.0f, plan.wallHeight)) * 85.0f)));
			return;
		}

		// =========================================================================
		// PRZED KLIFEM CIELENIA -> JEZIORO PROGLACJALNE (ŚCIŚLE WEWNĄTRZ BASENU!)
		// Suche zbocza doliny przed klifem pozostają nienaruszonym naturalnym lasem/skałą!
		// =========================================================================
		if (lake == null || wx < lake.minBlockX || wx > lake.maxBlockX || wz < lake.minBlockZ || wz > lake.maxBlockZ) {
			return;
		}
		int gx = (wx >> cellShift) - lake.cellMinX;
		int gz = (wz >> cellShift) - lake.cellMinZ;
		int gridW = lake.gridW;
		int gridH = lake.gridH;
		if (gx < 0 || gx + 1 >= gridW || gz < 0 || gz + 1 >= gridH) {
			return;
		}
		int idx00 = gz * gridW + gx;
		int idx01 = idx00 + gridW;
		byte b00 = lake.inBasin[idx00];
		byte b10 = lake.inBasin[idx00 + 1];
		byte b01 = lake.inBasin[idx01];
		byte b11 = lake.inBasin[idx01 + 1];
		int basinCorners = b00 + b10 + b01 + b11;
		if (basinCorners == 0) {
			return;
		}

		double w0 = b00 + (b10 - b00) * fx;
		double w1 = b01 + (b11 - b01) * fx;
		double basinWeight = w0 + (w1 - w0) * fz;

		double h0 = lake.cornerHeights[idx00] + (lake.cornerHeights[idx00 + 1] - lake.cornerHeights[idx00]) * fx;
		double h1 = lake.cornerHeights[idx01] + (lake.cornerHeights[idx01 + 1] - lake.cornerHeights[idx01]) * fx;
		double interpH = h0 + (h1 - h0) * fz;

		boolean inLakeContour = basinCorners == 4 || (basinWeight >= 0.30 && interpH <= waterLevel + 1.5);
		if (!inLakeContour) {
			return;
		}

		double d0 = plan.distFromRimBlocks[idx00] + (plan.distFromRimBlocks[idx00 + 1] - plan.distFromRimBlocks[idx00]) * fx;
		double d1 = plan.distFromRimBlocks[idx01] + (plan.distFromRimBlocks[idx01 + 1] - plan.distFromRimBlocks[idx01]) * fx;
		double distFromRim = d0 + (d1 - d0) * fz;

		out.isLagoon = true;
		float distInFront = -distBehindCliff;

		// 1. Pas białego śryżu / gruzu lodowego (brash ice) na linii wody przy samej stopie klifu (0..7.5 bloku)
		if (distInFront <= 7.5f) {
			double brashEdge = 3.2 + Math.sin(perp * 0.16 + plan.arcPhaseOffset) * 2.2
					+ Math.cos(perp * 0.37 - plan.arcPhaseOffset) * 1.4;
			if (distInFront <= brashEdge) {
				double brashNoise = sampleOrganicFloeCell(wx * 0.34, wz * 0.34, plan.lakeSeed ^ 0xB4A5L);
				if (brashNoise > (distInFront / Math.max(1.0, brashEdge)) * 0.55) {
					out.isBrashApron = true;
				}
			}
		}

		// 2. Rzeźbione, asymetryczne góry lodowe odłupane od klifu z podwodnymi półkami niebieskiego lodu
		if (distInFront >= 4.0f && distFromRim >= 4.5) {
			sampleCalvedIceberg(wx, wz, plan.lakeSeed, distInFront, plan.wallHeight, waterLevel, interpH, out);
		}

		// 3. Świeżo odłupane odłamy lodu (growlery) blisko czoła (dalej na jeziorze IceFloePhase tnie wielokątne kry!)
		if (!out.isIceberg && distInFront >= 1.5f && distInFront <= 26.0f && distFromRim >= 1.0) {
			sampleFloatingGrowlers(wx, wz, plan.lakeSeed, distInFront, distFromRim, waterLevel, interpH, out);
		}

		// 4. Pojedyncze ciemne głazy polodowcowe wystające z bardzo płytkiego żwirowego brzegu
		if (!out.isIceberg && !out.isGrowler && distFromRim < 3.2 && interpH >= waterLevel - 1.6 && interpH <= waterLevel + 0.4) {
			long bh = mix64(plan.lakeSeed ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L) ^ 0x570AE1L);
			if (((bh >>> 48) & 0xFFL) < 11L) {
				out.isShoreBoulder = true;
			}
		}
	}

	/**
	 * Ewaluuje schodkowe, wielokątne spiętrzenia lodu na brzegu (torosy – tryb {@code ICE_SHOVE_PLAINS}):
	 * współdzieli siatkę kier Woronoja z {@link IceFloePhase}, schodkowo podnosi kolejne płyty ku nawietrznemu
	 * brzegowi i opiera je litym lodem aż do gruntu (bez podcięć ani warstwy ziemi).
	 */
	private static void evaluateIceShoveColumn(
			BasinGlacierPlan plan,
			int wx,
			int wz,
			int cellSize,
			int basinCorners,
			double basinWeight,
			double interpH,
			double distFromRim,
			double edgeNormalX,
			double edgeNormalZ,
			ColumnSample out
	) {
		int waterLevel = plan.lake.waterLevel;
		if (basinWeight < 0.04) {
			return;
		}
		// Nigdy nie zasypuj wysokich suchych pagórków ponad taflą zamarzniętego jeziora
		if (interpH > waterLevel + 4.5 && basinCorners < 4) {
			return;
		}

		// Zgodność normalnej tego odcinka brzegu z regionalnym kierunkiem naporu lodu z MegaRegion
		double pushAlign = edgeNormalX * plan.pushDirX + edgeNormalZ * plan.pushDirZ;
		double angle = Math.atan2(wz - plan.centroidZ, wx - plan.centroidX);
		double arcWave = Math.sin(angle * 2.0 + plan.arcPhaseOffset) * 0.40
				+ Math.cos(angle * 3.0 - plan.arcPhaseOffset * 1.3) * 0.25
				+ Math.sin(angle * 5.0 + plan.arcPhaseOffset * 0.7) * 0.14;

		double rawStrength = (pushAlign * 0.72 + 0.28) + arcWave * 0.48;
		float arcStrength = (float) smoothstep(0.14, 0.78, rawStrength);
		if (arcStrength <= 0.03f) {
			return;
		}

		// Czy kolumna leży w konturze wody jeziora czy już na lądowym brzegu (shore lip)
		boolean inWaterContour = basinCorners == 4 || (basinWeight >= 0.35 && interpH <= waterLevel + 0.5);
		double relX = wx - plan.centroidX;
		double relZ = wz - plan.centroidZ;
		out.flowProj = (float) (relX * plan.pushDirX + relZ * plan.pushDirZ);

		// Siatka wielokątów Woronoja współdzielona z IceFloePhase:
		// każda kra dostaje JEDNĄ stałą, płaską wysokość liczoną w swoim środku (cellCenterX, cellCenterZ),
		// dzięki czemu płyty schodkowo pną się coraz wyżej ku brzegowi z wyraźnymi szczelinami między nimi!
		IceFloePhase.FloePlateSample plate = out.plateScratch;
		IceFloePhase.sampleFloePlate(wx, wz, plan.worldSeed, plate);

		// Próbkujemy odległość od brzegu i kierunek naporu w ŚRODKU TEJ KRY, żeby cała miała płaski wierzch!
		double cPx = plate.cellCenterX;
		double cPz = plate.cellCenterZ;
		float rCenter = samplePlanSignedRimDist(plan, cPx, cPz);
		double cAngle = Math.atan2(cPz - plan.centroidZ, cPx - plan.centroidX);
		double cArcWave = Math.sin(cAngle * 2.0 + plan.arcPhaseOffset) * 0.40
				+ Math.cos(cAngle * 3.0 - plan.arcPhaseOffset * 1.3) * 0.25
				+ Math.sin(cAngle * 5.0 + plan.arcPhaseOffset * 0.7) * 0.14;
		float[] cNorm = out.normScratch;
		samplePlanEdgeNormal(plan, cPx, cPz, cNorm);
		double cPushAlign = cNorm[0] * plan.pushDirX + cNorm[1] * plan.pushDirZ;
		float cArcStrength = (float) smoothstep(0.14, 0.78, (cPushAlign * 0.72 + 0.28) + cArcWave * 0.48);
		if (cArcStrength <= 0.05f) {
			return;
		}

		float rampLen = plan.shoveRampLength * (0.75f + 0.30f * cArcStrength);
		if (rCenter > rampLen) {
			return;
		}
		// Trzymamy spiętrzone kry ściśle wewnątrz basenu + na bezpośrednim pasie brzegu
		if (!inWaterContour && basinWeight < 0.10) {
			return;
		}

		double broadCrest = 0.88
				+ 0.15 * Math.sin(cPx * 0.045 - cPz * 0.052 + plan.arcPhaseOffset)
				+ 0.09 * Math.cos(cPx * 0.088 + cPz * 0.071);
		float peakH = plan.wallHeight * cArcStrength * (float) broadCrest;
		if (peakH < 1.3f) {
			return;
		}

		// Postęp rampy t: 0.0 daleko na tafli jeziora -> 1.0 na samym grzbiecie spiętrzenia przy brzegu
		float t = Math.max(0.0f, Math.min(1.0f, 1.0f - (Math.max(0.0f, rCenter) / Math.max(2.0f, rampLen))));
		float rampCurve = 0.20f * t + 0.80f * (float) Math.pow(t, 1.45);
		// Delikatna losowość per kra, żeby sąsiednie płyty układały się na wyraźnych stopniach (+1, +2, +3, +4...)
		float cellJitter = ((((plate.cellHash >>> 16) & 0xFFL) / 255.0f) - 0.45f) * (0.85f + 0.55f * t);
		float rawSlabHeight = peakH * rampCurve + cellJitter;
		if (rawSlabHeight < 0.95f) {
			// Zostawiamy otwartą taflę dla IceFloePhase, który wyrenderuje zwykłe płaskie kry!
			return;
		}

		double gapThresh = t < 0.35f ? 0.105 : 0.085;
		boolean isPlateSeam = plate.edgeDist < gapThresh;
		boolean isPlateIceRim = plate.edgeDist < gapThresh + 0.085;
		boolean isBareIceSlab = ((plate.cellHash >>> 48) & 7L) < 3L;
		if (isPlateSeam && t < 0.30f && inWaterContour) {
			return;
		}

		int slabBlocksAbove = Math.max(1, Math.round(rawSlabHeight));
		if (isPlateSeam) {
			slabBlocksAbove = Math.max(1, slabBlocksAbove - 1);
		}

		boolean shoreLip = !inWaterContour;

		out.hasIce = true;
		out.isShoreLip = shoreLip;
		out.isSheerFace = shoreLip;
		out.isFluteRecess = isPlateSeam || isPlateIceRim;
		out.isCrevasse = isBareIceSlab;
		out.overhangUndercutHeight = 0;
		out.faceDist = Math.max(0.0f, rCenter);
		out.iceTopY = waterLevel + slabBlocksAbove;
		out.snowCapLayers = 0;
		double inset = Math.max(0.0, plate.edgeDist - gapThresh);
		double centerNorm = Math.min(1.0, inset / 0.30);
		long spikeHash = mix64(plan.worldSeed ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L));
		double spikeRoll = (spikeHash & 0xFFFFL) / 65536.0;
		int extraSpike = spikeRoll > 0.85 ? 3 : (spikeRoll > 0.62 ? 2 : (spikeRoll > 0.42 ? 1 : 0));
		int dynamicKeel = Math.min(6, Math.max(1, (int) Math.round(centerNorm * (1.8 + slabBlocksAbove * 0.45)) + extraSpike));
		out.iceBottomY = waterLevel - dynamicKeel;
		out.wallIntensity = (byte) Math.min(100, Math.max(12, Math.round((slabBlocksAbove / Math.max(1.0f, plan.wallHeight)) * 85.0f)));
	}

	/**
	 * Wstawia bloki i biomy dla trybu A ({@link CryoRegime#GLACIAL_WALL} – pełnodolinowy lodowiec alpejski
	 * + jezioro proglacjalne z górami lodowymi i dnem polodowcowym) w obrębie pojedynczego chunka.
	 */
	public static boolean placeGlacialWallInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			BasinGlacierPlan plan,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		int waterLevel = plan.baseLevel;
		Registry<Biome> biomeRegistry = level.registryAccess().lookupOrThrow(Registries.BIOME);
		// COLD_OCEAN nadaje wodzie w jeziorze proglacjalnym ciemny, arktyczny odcień
		Holder.Reference<Biome> lagoonBiome = biomeRegistry.getOrThrow(Biomes.COLD_OCEAN);
		// FROZEN_PEAKS zapewnia opady śniegu i alpejski klimat na wierzchu lodowca dolinnego
		Holder.Reference<Biome> glacierBiome = biomeRegistry.getOrThrow(Biomes.FROZEN_PEAKS);
		long[] writtenBiomeQuarts = new long[sections.length];

		List<BoundingBox> structureBoxes = SiaGlacierField.collectNearbyStructureBoxes(
				level, chunkMinX >> 4, chunkMinZ >> 4, chunkMinX, chunkMinZ
		);
		ColumnSample sample = new ColumnSample();
		boolean placedAny = false;

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			if (wx < plan.minBlockX || wx > plan.maxBlockX) continue;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				if (wz < plan.minBlockZ || wz > plan.maxBlockZ) continue;

				evaluateColumn(plan, wx, wz, sample);
				if (!sample.hasIce && !sample.isLagoon) {
					continue;
				}

				int topWS = wsHeightmap.getFirstAvailable(lx, lz);
				int groundY = findSolidGroundY(sections, minSectionY, minY, lx, lz, topWS);
				int bz = lz >> 2;

				if (sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
					int topY = Math.min(maxY - 3, sample.iceTopY);
					if (structureBoxes != null && !structureBoxes.isEmpty()) {
						float localThick = Math.max(1.0f, topY - groundY);
						float structMask = SiaGlacierField.computeStructureMask(structureBoxes, wx, wz, groundY, localThick);
						if (structMask < 0.05f) {
							continue;
						}
						if (structMask < 0.999f) {
							topY = groundY + Math.round((topY - groundY) * structMask);
						}
					}
					// Naturalna skała/śnieg zbocza wystająca wyżej niż dach lodowca przebija się z dokładnością co do 1 bloku!
					if (topY <= groundY) {
						continue;
					}

					// Na suchych zboczach kotwiczymy na groundY; nad niecką jeziora ciągniemy lód w głąb wody aż do dna!
					boolean overWaterBasin = plan.lake != null && groundY < waterLevel;
					int bottomY;
					if (overWaterBasin) {
						bottomY = Math.max(minY + 3, Math.min(groundY + 1, Math.min(waterLevel - 2, sample.iceBottomY)));
					} else {
						// Wpuszczamy stopę klifu 1 blok w glebę na suchych bokach, żeby spod ściany nie wystawała trawa
						bottomY = Math.max(minY + 3, sample.isSheerFace ? groundY : groundY + 1);
					}
					if (topY < bottomY) {
						continue;
					}

					int wallSpan = Math.max(1, topY - Math.max(waterLevel, bottomY));
					if (topWS > topY) {
						clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, topY, mutablePos);
					}

					for (int y = bottomY; y <= topY; y++) {
						if (y > waterLevel && y <= groundY && !(sample.isSheerFace && y == groundY)) {
							BlockState existing = getBlockFast(sections, minSectionY, lx, y, lz);
							if (isSolidTerrain(existing)) {
								continue;
							}
						}

						// Subtelne podmycie na linii wody WYŁĄCZNIE we wklęsłych zatokach klifu stojącego nad wodą
						if (overWaterBasin && sample.isSheerFace && sample.isFluteRecess && sample.faceDist < 1.15f
								&& y >= waterLevel && y <= waterLevel + 1) {
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, y == waterLevel ? WATER_STATE : AIR_STATE, 2);
							continue;
						}

						BlockState iceBlock = selectPeritoGlacierBlock(
								wx, y, wz, bottomY, waterLevel, topY, wallSpan, sample, plan.lakeSeed
						);
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, iceBlock, 2);
					}
					// Malujemy biom FROZEN_PEAKS od spodu lodowca aż po górę świata (spójny śnieg, mgła i sprawdzenia biomu)
					setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, bottomY, bz, glacierBiome);

					// Wygładzanie dachu lodowca warstwami śniegu (1..7 warstw) dla płynnej krzywizny powierzchni!
					if (!sample.isSheerFace && !sample.isCrevasse && !sample.isMoraineStreak
							&& sample.snowCapLayers > 0 && sample.snowCapLayers < SNOW_LAYERS.length
							&& topY + 1 < maxY) {
						mutablePos.set(wx, topY, wz);
						BlockState support = chunk.getBlockState(mutablePos);
						if (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE)
								|| support.is(Blocks.POWDER_SNOW) || support.is(BlockTags.DIRT)) {
							chunk.setBlockState(mutablePos, SNOW_BLOCK_STATE, 2);
							support = SNOW_BLOCK_STATE;
						}
						if (canSupportSnowLayer(chunk, mutablePos, support)) {
							mutablePos.set(wx, topY + 1, wz);
							chunk.setBlockState(mutablePos, SNOW_LAYERS[sample.snowCapLayers], 2);
						}
					}
					placedAny = true;
				} else if (sample.isLagoon) {
					if (groundY >= waterLevel && !sample.isIceberg && !sample.isGrowler && !sample.isShoreBoulder) {
						continue;
					}
					if (topWS > waterLevel && !sample.isIceberg && !sample.isGrowler) {
						clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
					}

					int floorY = Math.max(minY + 4, Math.min(waterLevel, groundY + 1));
					float distInFront = -sample.faceDist;
					for (int y = floorY; y <= waterLevel; y++) {
						BlockState state;
						if (y == waterLevel && sample.isBrashApron && !sample.isIceberg) {
							// Biały śryż / gruz lodowy (brash ice) u podnóża klifu
							state = ((wx * 17 + wz * 31) & 3) == 0 ? PACKED_ICE_STATE : ICE_STATE;
						} else if (y == waterLevel && distInFront >= 5.5f && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
							// Kładziemy bazową taflę ICE_STATE na jeziorze, z której IceFloePhase wytnie wielokątne kry i ciemne pęknięcia!
							state = ICE_STATE;
						} else {
							// Otwarta zimna woda przy samym czole klifu oraz pod pływającymi krami
							state = WATER_STATE;
						}
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, state, 2);
					}
					// Malujemy biom jeziora proglacjalnego od dna aż po górę świata
					setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);

					// Organiczne dno z mułu/żwiru/gliny/andezytu + uszczelnienie jaskiń pod dnem (zero szachownicy!)
					int waterDepth = waterLevel - floorY + 1;
					mutablePos.set(wx, floorY - 1, wz);
					chunk.setBlockState(
							mutablePos,
							selectProglacialLagoonBed(wx, wz, floorY, waterDepth, plan.lakeSeed),
							2
					);
					sealSubFloor(chunk, sections, minSectionY, minY, wx, lx, wz, lz, floorY, mutablePos);

					// Rzeźbiona góra lodowa, growler/odłam lodu albo podwodna półka niebieskiego lodu
					if (sample.isIceberg || sample.isGrowler || sample.isSubmergedShelf) {
						int bTop = Math.min(maxY - 3, sample.iceTopY);
						int bBot = Math.max(floorY, sample.iceBottomY);
						for (int y = bBot; y <= bTop; y++) {
							long bh = mix64(plan.lakeSeed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ (y * 83492791L));
							int r4 = (int) (bh & 3L);
							BlockState state;
							if (sample.isGrowler) {
								if (y < waterLevel) {
									state = (bh & 1L) == 0L ? BLUE_ICE_STATE : PACKED_ICE_STATE;
								} else if (y == waterLevel) {
									state = r4 == 0 ? BLUE_ICE_STATE : (r4 == 1 ? ICE_STATE : PACKED_ICE_STATE);
								} else if (sample.isDirtyIceberg && y == bTop && r4 != 0) {
									state = ((bh >>> 2) & 1L) == 0L ? TUFF_STATE : GRAVEL_STATE;
								} else if (y == bTop && sample.snowCapLayers == 0) {
									state = r4 == 0 ? SNOW_BLOCK_STATE : PACKED_ICE_STATE;
								} else {
									state = r4 == 0 ? ICE_STATE : PACKED_ICE_STATE;
								}
							} else {
								if (y < waterLevel) {
									state = BLUE_ICE_STATE;
								} else if (y == waterLevel) {
									state = sample.isSubmergedShelf ? BLUE_ICE_STATE : PACKED_ICE_STATE;
								} else if (sample.isDirtyIceberg && y >= bTop - 1 && r4 != 0) {
									state = ((bh >>> 2) & 1L) == 0L ? TUFF_STATE : GRAVEL_STATE;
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
							if (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE)
									|| support.is(Blocks.POWDER_SNOW)) {
								chunk.setBlockState(mutablePos, SNOW_BLOCK_STATE, 2);
								support = SNOW_BLOCK_STATE;
							}
							if (canSupportSnowLayer(chunk, mutablePos, support)) {
								mutablePos.set(wx, bTop + 1, wz);
								chunk.setBlockState(mutablePos, SNOW_LAYERS[sample.snowCapLayers], 2);
							}
						}
					} else if (sample.isShoreBoulder && groundY <= waterLevel) {
						long sh = mix64(plan.lakeSeed ^ (wx * 73856093L) ^ (wz * 19349663L));
						BlockState stone = (sh & 1L) == 0L ? BLACKSTONE_STATE : BASALT_STATE;
						mutablePos.set(wx, waterLevel, wz);
						chunk.setBlockState(mutablePos, stone, 2);
					}
					placedAny = true;
				}
			}
		}

		return placedAny;
	}

	/**
	 * Wstawia bloki dla trybu B ({@link CryoRegime#ICE_SHOVE_PLAINS}) w chunku PO wygenerowaniu zwykłego
	 * zamarzniętego jeziora równinnego – buduje realistyczne spiętrzenia kier lodu (torosy) wzdłuż brzegu.
	 */
	public static boolean placeIceShoveWallInChunk(
			WorldGenLevel level,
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
			BasinGlacierPlan plan,
			BlockPos.MutableBlockPos mutablePos
	) {
		AlpineTarnFeature.LakeBasinData lake = plan.lake;
		int waterLevel = lake.waterLevel;
		List<BoundingBox> structureBoxes = SiaGlacierField.collectNearbyStructureBoxes(
				level, chunkX, chunkZ, chunkMinX, chunkMinZ
		);
		ColumnSample sample = new ColumnSample();
		boolean placedAny = false;

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			if (wx < lake.minBlockX || wx > lake.maxBlockX) continue;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				if (wz < lake.minBlockZ || wz > lake.maxBlockZ) continue;

				evaluateColumn(plan, wx, wz, sample);
				if (!sample.hasIce) {
					continue;
				}

				int topY = Math.min(maxY - 3, sample.iceTopY);
				if (topY < waterLevel || (topY == waterLevel && sample.snowCapLayers <= 0)) {
					continue;
				}

				int topWS = wsHeightmap.getFirstAvailable(lx, lz);
				int groundY = findSolidGroundY(sections, minSectionY, minY, lx, lz, topWS);

				// Nie wieszaj krawędzi torosu w powietrzu nad nagłą jaskinią lub wąwozem na brzegu
				if (sample.isShoreLip && groundY < waterLevel - 4) {
					continue;
				}

				boolean hasWaterAboveGround = !sample.isShoreLip
						&& groundY + 1 <= waterLevel
						&& !getBlockFast(sections, minSectionY, lx, Math.min(waterLevel, groundY + 1), lz).getFluidState().isEmpty();
				boolean grounded = sample.isShoreLip || !hasWaterAboveGround;

				int baseAnchor = grounded
						? Math.max(minY + 3, groundY + 1)
						: Math.max(minY + 3, Math.max(groundY + 1, sample.iceBottomY));
				if (structureBoxes != null && !structureBoxes.isEmpty()) {
					float localThick = Math.max(1.0f, topY - baseAnchor + 1);
					float structMask = SiaGlacierField.computeStructureMask(structureBoxes, wx, wz, groundY, localThick);
					if (structMask < 0.05f) {
						continue;
					}
					if (structMask < 0.999f) {
						topY = baseAnchor + Math.round((topY - baseAnchor) * structMask);
					}
				}
				if (topY < baseAnchor) {
					continue;
				}

				for (int y = baseAnchor; y <= topY; y++) {
					BlockState iceBlock = selectIceShoveBlock(wx, y, wz, baseAnchor, waterLevel, topY, grounded, sample, plan.lakeSeed);
					mutablePos.set(wx, y, wz);
					chunk.setBlockState(mutablePos, iceBlock, 2);
				}

				placedAny = true;
			}
		}

		return placedAny;
	}

	/**
	 * Dobiera konkretny blok dla woksela lodowca {@code GLACIAL_WALL}:
	 * żwir/tuf/bruk na smugach moreny, niebieski lód w szczelinach, wgłębieniach klifu i głębokim rdzeniu,
	 * a zbity lód i bloki śniegu na wystających filarach i grzbietach powierzchni.
	 */
	private static BlockState selectPeritoGlacierBlock(
			int wx,
			int y,
			int wz,
			int bottomY,
			int waterLevel,
			int topY,
			int wallSpan,
			ColumnSample sample,
			long lakeSeed
	) {
		// Ciemne smugi gruzu moreny bocznej i środkowej na wierzchu lodowca
		if (sample.isMoraineStreak && y >= topY - 1) {
			long h = mix64(lakeSeed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ y);
			int pick = (int) (h & 3L);
			return switch (pick) {
				case 0 -> GRAVEL_STATE;
				case 1 -> TUFF_STATE;
				case 2 -> COBBLESTONE_STATE;
				default -> PACKED_ICE_STATE;
			};
		}

		int refBase = Math.max(waterLevel, bottomY);
		float relY = (float) (y - refBase) / Math.max(1.0f, wallSpan);
		double strata = Math.sin(y * 0.26 + sample.flowProj * 0.14 + Math.sin(wx * 0.08 - wz * 0.07) * 1.6);

		// Głębokie szczeliny lodowcowe i wklęsłe pionowe żłobienia klifu świecą niebieskim lodem (BLUE_ICE)
		if (sample.isCrevasse && y >= topY - 6) {
			return strata > -0.45 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		}
		if (sample.isSheerFace) {
			if (y <= refBase + 2) {
				return BLUE_ICE_STATE;
			}
			if (sample.isFluteRecess) {
				// Wklęsłe pionowe żłobienia są z niebieskiego lodu aż do ~80% wysokości klifu!
				return relY < 0.80f ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			}
			// Wystające pionowe filary seraków to jasny zbity lód + czapa śniegu z żyłami niebieskiego lodu!
			if (y >= topY - 1 && relY > 0.72f) {
				return SNOW_BLOCK_STATE;
			}
			if (relY < 0.26f || strata > 0.70) {
				return BLUE_ICE_STATE;
			}
			return PACKED_ICE_STATE;
		}

		// Wnętrze i powierzchnia lodowca za klifem:
		// jasny śnieg na górnych 1-2 blokach, zbity lód pod spodem, niebieski lód w głębokim rdzeniu i żyłach
		if (y >= topY - 1) {
			if (y == topY && sample.snowCapLayers > 0) {
				return SNOW_BLOCK_STATE;
			}
			return strata < -0.52 ? PACKED_ICE_STATE : SNOW_BLOCK_STATE;
		}
		if (y <= waterLevel || relY < 0.30f || strata > 0.62) {
			return BLUE_ICE_STATE;
		}
		return PACKED_ICE_STATE;
	}

	/**
	 * Organiczny, wielooktawowy selektor bloków dna jeziora proglacjalnego zależny od głębokości wody:
	 * płytko – żwir i andezyt, średnio – glina/muł lodowcowy i andezyt, głęboko – tuf oraz kamień/łupek
	 * (bez efektu szachownicy, spójne z naturalnymi jeziorami {@code AlpineTarnFeature}).
	 */
	private static BlockState selectProglacialLagoonBed(int wx, int wz, int floorY, int waterDepth, long lakeSeed) {
		double phaseA = ((lakeSeed >>> 8) & 0xFFL) * 0.025;
		double phaseB = ((lakeSeed >>> 24) & 0xFFL) * 0.025;
		double warpX = wx + Math.sin(wz * 0.055 + phaseA) * 3.8;
		double warpZ = wz + Math.cos(wx * 0.055 + phaseB) * 3.8;
		double n = 0.50 * Math.sin(warpX * 0.085 + warpZ * 0.042 + phaseA)
				+ 0.35 * Math.cos(warpZ * 0.092 - warpX * 0.051 + phaseB)
				+ 0.15 * Math.sin((warpX - warpZ) * 0.16);
		double nNorm = 0.5 + 0.5 * Math.max(-1.0, Math.min(1.0, n));
		// Minimalny mikro-dither na granicach łat, żeby przejścia były miękkie
		long h = mix64(lakeSeed ^ (wx * 73856093L) ^ (wz * 19349663L));
		double dither = (((h & 0xFFL) / 255.0) - 0.5) * 0.08;
		double v = nNorm + dither;

		BlockState deepRock = floorY < 0 ? DEEPSLATE_STATE : STONE_STATE;
		if (waterDepth <= 2) {
			return v < 0.62 ? GRAVEL_STATE : (v < 0.86 ? ANDESITE_STATE : TUFF_STATE);
		} else if (waterDepth <= 7) {
			return v < 0.42 ? GRAVEL_STATE : (v < 0.72 ? CLAY_STATE : ANDESITE_STATE);
		} else if (waterDepth <= 14) {
			return v < 0.28 ? CLAY_STATE : (v < 0.58 ? ANDESITE_STATE : (v < 0.80 ? TUFF_STATE : deepRock));
		} else {
			return v < 0.35 ? TUFF_STATE : deepRock;
		}
	}

	/**
	 * Paleta bloków dla spiętrzonych kier brzegowych (torosów):
	 * na brzegu lity {@code BLUE_ICE}/{@code PACKED_ICE} aż do gruntu (z blokiem śniegu na płaskich szczytach),
	 * a nad wodą płyty śnieżno-lodowe ze zwężającym się podwodnym kilem z niebieskiego/zwykłego lodu.
	 */
	private static BlockState selectIceShoveBlock(
			int wx,
			int y,
			int wz,
			int baseAnchor,
			int waterLevel,
			int topY,
			boolean grounded,
			ColumnSample sample,
			long lakeSeed
	) {
		long h = mix64(lakeSeed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ (y * 83492791L));
		int r4 = (int) (h & 3L);

		if (grounded) {
			if (y == topY) {
				if (sample.isFluteRecess || sample.isCrevasse) {
					return r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
				}
				return SNOW_BLOCK_STATE;
			}
			if (y <= baseAnchor + 1) {
				return r4 <= 1 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			}
			return r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		}

		if (y <= waterLevel - 1) {
			if (y == baseAnchor && baseAnchor <= waterLevel - 2 && r4 <= 1) {
				return ICE_STATE;
			}
			return BLUE_ICE_STATE;
		}
		if (sample.isFluteRecess) {
			if (y == waterLevel) return ICE_STATE;
			return r4 == 0 ? BLUE_ICE_STATE : (r4 == 1 ? ICE_STATE : PACKED_ICE_STATE);
		}
		if (y == topY) {
			if (sample.isCrevasse) {
				return r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			}
			return SNOW_BLOCK_STATE;
		}
		if (y == waterLevel) {
			return r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		}
		return r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
	}

	/**
	 * Sampler cielonych gór lodowych na jeziorze proglacjalnym (siatka komórek 14×14):
	 * generuje asymetryczne, pochylone góry lodowe, podwodne półki z niebieskiego lodu wokół nich
	 * oraz ~25% „brudnych" gór lodowych z wtopionym materiałem morenowym.
	 */
	private static void sampleCalvedIceberg(
			int wx,
			int wz,
			long lakeSeed,
			float distInFront,
			float wallHeight,
			int waterLevel,
			double interpH,
			ColumnSample out
	) {
		double cellScale = 14.0;
		int cx = Math.floorDiv(wx, (int) cellScale);
		int cz = Math.floorDiv(wz, (int) cellScale);

		float bestHeight = 0.0f;
		boolean bestShelf = false;
		boolean bestDirty = false;

		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int gx = cx + dx;
				int gz = cz + dz;
				long h = mix64(lakeSeed ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
				float spawnChance = distInFront < 28.0f ? 0.34f : 0.18f;
				float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
				if (roll > spawnChance) continue;

				double px = (gx + 0.18 + 0.64 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellScale;
				double pz = (gz + 0.18 + 0.64 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellScale;

				double angle = (h & 0xFFL) * (Math.PI * 2.0 / 256.0);
				double ca = Math.cos(angle);
				double sa = Math.sin(angle);
				double rx = (wx - px) * ca + (wz - pz) * sa;
				double rz = -(wx - px) * sa + (wz - pz) * ca;

				double radA = 2.8 + 3.6 * (((h >>> 16) & 0xFFL) / 255.0);
				double radB = radA * (0.52 + 0.38 * (((h >>> 32) & 0xFFL) / 255.0));
				double normDist = Math.hypot(rx / radA, rz / radB);

				if (normDist < 1.0) {
					double tilt = 0.72 + 0.38 * (rx / radA);
					float peak = Math.min(9.0f, 2.2f + wallHeight * 0.16f) * (float) Math.max(0.35, tilt);
					float bergH = peak * (float) Math.pow(1.0 - normDist, 0.70);
					if (bergH > bestHeight) {
						bestHeight = bergH;
						bestShelf = false;
						bestDirty = ((h >>> 56) & 3L) == 0L;
					}
				} else if (normDist < 1.48 && bestHeight <= 0.0f) {
					bestShelf = true;
				}
			}
		}

		if (bestHeight > 0.65f) {
			out.hasIce = true;
			out.isIceberg = true;
			out.isDirtyIceberg = bestDirty;
			out.iceTopY = waterLevel + Math.round(bestHeight);
			out.iceBottomY = Math.max((int) Math.floor(interpH) - 1, waterLevel - Math.max(2, Math.round(bestHeight * 0.7f)));
			out.wallIntensity = (byte) Math.min(80, Math.round(bestHeight * 10.0f));
		} else if (bestShelf) {
			out.isSubmergedShelf = true;
			out.iceTopY = waterLevel - 1;
			out.iceBottomY = Math.max((int) Math.floor(interpH) - 1, waterLevel - 3);
		}
	}

	/**
	 * Dwupoziomowy sampler mniejszych dryfujących odłamów lodu (growlerów i bergy-bitów) blisko czoła klifu:
	 * warstwa A (siatka 6×6) = większe postrzępione bryły z opcjonalną półką podwodną,
	 * warstwa B (siatka 3×3) = drobne kawałki lodu. Pole gęste przy klifie, wygasa po ~26 blokach.
	 */
	private static void sampleFloatingGrowlers(
			int wx,
			int wz,
			long lakeSeed,
			float distInFront,
			double distFromRim,
			int waterLevel,
			double interpH,
			ColumnSample out
	) {
		double driftWave = 0.5
				+ 0.28 * Math.sin(wx * 0.065 + wz * 0.042 + ((lakeSeed >>> 12) & 255))
				+ 0.22 * Math.cos(wx * 0.048 - wz * 0.075 + ((lakeSeed >>> 20) & 255));
		// Gęste pole przy klifie, wygaszające się płynnie w zwykłe pole kier IceFloePhase za ~26 blokami
		float distMod = (float) (1.15 * (1.0 - smoothstep(14.0, 26.0, distInFront)));
		if (distMod <= 0.05f) {
			return;
		}

		float bestHeight = -1.0f;
		boolean bestDirty = false;
		boolean bestSubShelf = false;

		if (distFromRim >= 1.5) {
			int cellA = 6;
			int cx = Math.floorDiv(wx, cellA);
			int cz = Math.floorDiv(wz, cellA);
			float chanceA = (float) Math.min(0.85, (0.34 + driftWave * 0.34) * distMod);
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					int gx = cx + dx;
					int gz = cz + dz;
					long h = mix64(lakeSeed ^ 0x6A09E667F3BCC909L ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
					float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
					if (roll > chanceA) continue;

					double px = (gx + 0.16 + 0.68 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellA;
					double pz = (gz + 0.16 + 0.68 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellA;

					double angle = (h & 0xFFL) * (Math.PI * 2.0 / 256.0);
					double ca = Math.cos(angle);
					double sa = Math.sin(angle);
					double rx = (wx - px) * ca + (wz - pz) * sa;
					double rz = -(wx - px) * sa + (wz - pz) * ca;

					double radA = 1.25 + 1.45 * (((h >>> 16) & 0xFFL) / 255.0);
					double radB = radA * (0.45 + 0.45 * (((h >>> 32) & 0xFFL) / 255.0));
					double theta = Math.atan2(rz, rx);
					double crag = 1.0 + 0.18 * Math.sin(theta * 3.0 + (h & 15)) + 0.12 * Math.cos(theta * 2.0 - ((h >>> 4) & 15));
					double normDist = Math.hypot(rx / (radA * crag), rz / (radB * crag));

					if (normDist < 1.0) {
						double tilt = 0.72 + 0.42 * (rx / Math.max(0.8, radA));
						float peak = (0.55f + 1.55f * (((h >>> 56) & 0xFFL) / 255.0f)) * (float) Math.max(0.35, tilt);
						float hVal = peak * (float) Math.pow(1.0 - normDist, 0.55);
						if (hVal > bestHeight) {
							bestHeight = hVal;
							bestDirty = ((h >>> 52) & 7L) == 0L;
							bestSubShelf = false;
						}
					} else if (normDist < 1.32 && bestHeight < 0.0f && ((h >>> 48) & 3L) == 0L) {
						bestSubShelf = true;
					}
				}
			}
		}

		int cellB = 3;
		int bx = Math.floorDiv(wx, cellB);
		int bz = Math.floorDiv(wz, cellB);
		float chanceB = (float) Math.min(0.82, (0.28 + driftWave * 0.36) * distMod);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int gx = bx + dx;
				int gz = bz + dz;
				long h = mix64(lakeSeed ^ 0xBB67AE8584CAA73BL ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
				float roll = ((h >>> 40) & 0xFFFFL) / 65536.0f;
				if (roll > chanceB) continue;

				double px = (gx + 0.15 + 0.70 * (((h >>> 24) & 0xFFFFL) / 65536.0)) * cellB;
				double pz = (gz + 0.15 + 0.70 * (((h >>> 8) & 0xFFFFL) / 65536.0)) * cellB;
				double radX = 0.62 + 0.65 * (((h >>> 16) & 0xFFL) / 255.0);
				double radZ = 0.58 + 0.60 * (((h >>> 32) & 0xFFL) / 255.0);
				double normDist = Math.hypot((wx - px) / radX, (wz - pz) / radZ);

				if (normDist < 1.0) {
					float peak = 0.25f + 0.95f * (((h >>> 56) & 0xFFL) / 255.0f);
					float hVal = peak * (float) Math.pow(1.0 - normDist, 0.45);
					if (hVal > bestHeight) {
						bestHeight = hVal;
						bestDirty = ((h >>> 50) & 7L) == 0L;
						bestSubShelf = false;
					}
				}
			}
		}

		if (bestHeight >= 0.18f) {
			out.hasIce = true;
			out.isGrowler = true;
			out.isDirtyIceberg = bestDirty;
			int fullBlocksAbove = (int) Math.floor(bestHeight);
			float frac = bestHeight - fullBlocksAbove;
			int layers = Math.round(frac * 6.0f);
			if (fullBlocksAbove == 0 && layers < 2 && !bestDirty) {
				layers = 2;
			}
			if (layers >= 7) {
				fullBlocksAbove++;
				layers = 0;
			}
			out.iceTopY = waterLevel + fullBlocksAbove;
			out.snowCapLayers = bestDirty && fullBlocksAbove >= 1 ? 0 : layers;
			int keelDepth = fullBlocksAbove >= 1 ? 2 : 1;
			out.iceBottomY = Math.max((int) Math.floor(interpH) - 1, waterLevel - keelDepth);
			out.wallIntensity = (byte) Math.min(40, Math.max(8, Math.round(bestHeight * 14.0f)));
		} else if (bestSubShelf && !out.isSubmergedShelf) {
			out.isSubmergedShelf = true;
			out.iceTopY = waterLevel - 1;
			out.iceBottomY = Math.max((int) Math.floor(interpH) - 1, waterLevel - 2);
		}
	}

	/**
	 * Komórkowe pole grzbietów Woronoja zwracające {@code 0..1} (na bazie {@code sqrt(d2) - sqrt(d1)}):
	 * wysokie wartości wewnątrz komórek, ostre V-kształtne dolinki na granicach między komórkami.
	 */
	private static double sampleVoronoiSeracRidge(double x, double z, long seed) {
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
		double edge = Math.sqrt(d2) - Math.sqrt(d1);
		return Math.min(1.0, edge * 1.45);
	}

	/** Alias dla {@link #sampleVoronoiSeracRidge} używany do organicznych płatów śryżu (brash ice). */
	private static double sampleOrganicFloeCell(double x, double z, long seed) {
		return sampleVoronoiSeracRidge(x, z, seed);
	}

	/**
	 * Schodzi w dół od {@code startY} w poszukiwaniu najwyższego litego bloku naturalnego terenu w kolumnie,
	 * przeskakując całe puste sekcje chunka dla wydajności.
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
	 * Usuwa miękką pokrywę (śnieg, sypki śnieg, rośliny i inne nielite bloki) między {@code topWS} a {@code targetTopY},
	 * pozostawiając pnie i liście drzew nienaruszone.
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
	 * Uszczelnia podłoże 2–4 bloki poniżej dna jeziora kamieniem lub łupkiem, jeśli wykryje tam powietrze,
	 * płyn albo sypki śnieg – zapobiega to wyciekaniu jeziora proglacjalnego do jaskiń pod spodem.
	 */
	private static void sealSubFloor(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int wx,
			int lx,
			int wz,
			int lz,
			int floorY,
			BlockPos.MutableBlockPos mutablePos
	) {
		BlockState rock = floorY < 0 ? DEEPSLATE_STATE : STONE_STATE;
		int solid = 0;
		for (int d = 2; d <= 4; d++) {
			int subY = floorY - d;
			if (subY <= minY) break;
			BlockState state = getBlockFast(sections, minSectionY, lx, subY, lz);
			if (!state.isSolidRender() || !state.getFluidState().isEmpty() || state.is(Blocks.POWDER_SNOW)) {
				mutablePos.set(wx, subY, wz);
				chunk.setBlockState(mutablePos, rock, 2);
				solid = 0;
			} else if (++solid >= 2) {
				break;
			}
		}
	}

	/**
	 * Szybko maluje biom w pionowej kolumnie kwartetów 4×4×4 od wysokości {@code startY} aż po szczyt chunka.
	 * Używa maski bitowej {@code writtenBiomeQuarts}, żeby nie zapisywać wielokrotnie tego samego kwartetu biomu.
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

	/** Zwraca {@code true}, jeśli blok jest prawdziwym litym terenem (wyklucza lód, sypki śnieg, drewno, liście i deski). */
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

	/** Szybki odczyt stanu bloku bezpośrednio z tablicy sekcji chunka (bez narzutu {@code ChunkAccess.getBlockState}). */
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

	/**
	 * Wygładza pole 2D wektorów {@code (vx, vz)} 5-punktowym filtrem (waga 2 w środku + po 1 od 4 sąsiadów)
	 * i normalizuje każdy wektor do długości 1 (dla wektorów bliskich zeru wstawia wektor zapasowy {@code fallback}).
	 */
	private static void smoothAndNormalize(float[] vx, float[] vz, int w, int h, float fallbackX, float fallbackZ) {
		int area = w * h;
		float[] tx = new float[area];
		float[] tz = new float[area];
		for (int z = 0; z < h; z++) {
			int row = z * w;
			for (int x = 0; x < w; x++) {
				int idx = row + x;
				float sx = vx[idx] * 2.0f;
				float sz = vz[idx] * 2.0f;
				if (x > 0) { sx += vx[idx - 1]; sz += vz[idx - 1]; }
				if (x + 1 < w) { sx += vx[idx + 1]; sz += vz[idx + 1]; }
				if (z > 0) { sx += vx[idx - w]; sz += vz[idx - w]; }
				if (z + 1 < h) { sx += vx[idx + w]; sz += vz[idx + w]; }
				tx[idx] = sx;
				tz[idx] = sz;
			}
		}
		for (int i = 0; i < area; i++) {
			float len = (float) Math.hypot(tx[i], tz[i]);
			if (len > 1.0e-4f) {
				vx[i] = tx[i] / len;
				vz[i] = tz[i] / len;
			} else {
				vx[i] = fallbackX;
				vz[i] = fallbackZ;
			}
		}
	}

	/** Klasyczna funkcja Hermite'a smoothstep: płynne przejście 0..1 między {@code edge0} a {@code edge1}. */
	private static double smoothstep(double edge0, double edge1, double x) {
		double t = (x - edge0) / (edge1 - edge0);
		if (t <= 0.0) return 0.0;
		if (t >= 1.0) return 1.0;
		return t * t * (3.0 - 2.0 * t);
	}

	/** Interpoluje dwuliniowo odległość punktu {@code (wx, wz)} od brzegu basenu jeziora (w blokach). */
	private static float samplePlanSignedRimDist(BasinGlacierPlan plan, double wx, double wz) {
		AlpineTarnFeature.LakeBasinData lake = plan.lake;
		double gxF = wx / (1 << lake.cellShift) - lake.cellMinX;
		double gzF = wz / (1 << lake.cellShift) - lake.cellMinZ;
		int gx0 = (int) Math.floor(gxF);
		int gz0 = (int) Math.floor(gzF);
		if (gx0 < 0 || gx0 + 1 >= lake.gridW || gz0 < 0 || gz0 + 1 >= lake.gridH) {
			return 0.0f;
		}
		double fx = gxF - gx0;
		double fz = gzF - gz0;
		int idx00 = gz0 * lake.gridW + gx0;
		int idx01 = idx00 + lake.gridW;
		double d0 = plan.distFromRimBlocks[idx00] + (plan.distFromRimBlocks[idx00 + 1] - plan.distFromRimBlocks[idx00]) * fx;
		double d1 = plan.distFromRimBlocks[idx01] + (plan.distFromRimBlocks[idx01 + 1] - plan.distFromRimBlocks[idx01]) * fx;
		return (float) (d0 + (d1 - d0) * fz);
	}

	/** Interpoluje dwuliniowo i normalizuje wygładzoną normalną brzegową w punkcie {@code (wx, wz)} do tablicy {@code outNorm}. */
	private static void samplePlanEdgeNormal(BasinGlacierPlan plan, double wx, double wz, float[] outNorm) {
		AlpineTarnFeature.LakeBasinData lake = plan.lake;
		double gxF = wx / (1 << lake.cellShift) - lake.cellMinX;
		double gzF = wz / (1 << lake.cellShift) - lake.cellMinZ;
		int gx0 = Math.max(0, Math.min(lake.gridW - 2, (int) Math.floor(gxF)));
		int gz0 = Math.max(0, Math.min(lake.gridH - 2, (int) Math.floor(gzF)));
		double fx = Math.max(0.0, Math.min(1.0, gxF - gx0));
		double fz = Math.max(0.0, Math.min(1.0, gzF - gz0));
		int idx00 = gz0 * lake.gridW + gx0;
		int idx01 = idx00 + lake.gridW;
		double nx0 = plan.edgeNormalX[idx00] + (plan.edgeNormalX[idx00 + 1] - plan.edgeNormalX[idx00]) * fx;
		double nx1 = plan.edgeNormalX[idx01] + (plan.edgeNormalX[idx01 + 1] - plan.edgeNormalX[idx01]) * fx;
		double nz0 = plan.edgeNormalZ[idx00] + (plan.edgeNormalZ[idx00 + 1] - plan.edgeNormalZ[idx00]) * fx;
		double nz1 = plan.edgeNormalZ[idx01] + (plan.edgeNormalZ[idx01 + 1] - plan.edgeNormalZ[idx01]) * fx;
		float nx = (float) (nx0 + (nx1 - nx0) * fz);
		float nz = (float) (nz0 + (nz1 - nz0) * fz);
		float len = (float) Math.hypot(nx, nz);
		if (len > 1.0e-4f) {
			outNorm[0] = nx / len;
			outNorm[1] = nz / len;
		} else {
			outNorm[0] = plan.pushDirX;
			outNorm[1] = plan.pushDirZ;
		}
	}

	/** Deterministyczny 64-bitowy mieszacz bitów (finalizer SplitMix64) do szybkiego hashowania współrzędnych i seedów. */
	private static long mix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}
}
