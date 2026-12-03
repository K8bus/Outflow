package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.worldgen.feature.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;

/**
 * Kompletny silnik algebry tworzenia rzek (formalizm topologiczny, macierzowy, hydrauliczny i planimetryczny):
 * <ol>
 *   <li><b>Graf spływu DAG + Priority-Flood (ε-gradient) + macierz spływu M</b> — rozwiązanie równania
 *       {@code Q = (I - M^T)^(-1) (P ⊙ a0)} (D8 ścisłe zachowanie masy + MFD-p dla mocy strumienia).</li>
 *   <li><b>Domknięte topologicznie drzewo zlewni + rzędowość Strahlera (ω) i wielkość Shreve'a (μ)</b> —
 *       każda gałąź drzewa uchodzi matematycznie do prawdziwego oceanu, kontynentalnego portalu Peta
 *       albo krawędzi zewnętrznej halo (zero ślepych końców w łąkach!).</li>
 *   <li><b>Niejawna ewolucja profilu podłużnego FastScape (Braun &amp; Willett 2013, O(N))</b> —
 *       wklęsły profil równowagi zgodny z prawem Flinta ({@code S = k_s * A^(-θ)}), ściśle nierosnący
 *       i idealnie zlicowany w każdym węźle zlewiska.</li>
 *   <li><b>Hydraulika Leopolda-Maddocka, Manninga i kryterium Shieldsa</b> — szerokość {@code W = a Q^b},
 *       głębokość {@code H = c Q^f}, prędkość {@code v = k Q^m} ({@code b+f+m=1, a·c·k=1}) oraz krytyczna
 *       średnica ziarna {@code D_crit = R_h S / 0.0825} sterująca sortowaniem osadów na dnie.</li>
 *   <li><b>Meandrowanie Ikedy-Parkera-Sawaia (IPS / Howard-Knutson) + odcinanie starorzeczy (Neck Cutoff)</b> —
 *       frenetowska krzywizna {@code κ(s)}, splot w górę rzeki {@code R1(s) = Ω κ + Γ ∫ κ G dξ} tłumiony
 *       ścianami doliny 3D oraz fizyczne powstawanie starorzeczy przy zbliżeniu pętli {@code ||r1 - r2|| <= W}.</li>
 * </ol>
 */
public final class RiverAlgebra {
	// 8-spójne sąsiedztwo D8/MFD
	private static final int[] DX8 = {-1, 0, 1, -1, 1, -1, 0, 1};
	private static final int[] DZ8 = {-1, -1, -1, 0, 0, 1, 1, 1};
	private static final double[] STEP_DIST8 = {
			Math.sqrt(2.0), 1.0, Math.sqrt(2.0),
			1.0,                 1.0,
			Math.sqrt(2.0), 1.0, Math.sqrt(2.0)
	};

	/** Brak ujścia (węzeł wewnętrzny). */
	public static final byte SINK_NONE = 0;
	/** Prawdziwe ujście do otwartego oceanu (korzeń drzewa). */
	public static final byte SINK_OCEAN = 1;
	/** Kontynentalny portal wyjściowy PetaRegion (korzeń drzewa). */
	public static final byte SINK_PORTAL = 2;
	/** Wyjście poza zewnętrzny margines halo MegaRegionu (korzeń drzewa). */
	public static final byte SINK_HALO = 3;

	// Stałe algebry hydraulicznej Leopolda-Maddocka (b + f + m = 1.0, a * c * k = 1.0)
	private static final double LM_B = 0.50;
	private static final double LM_F = 0.40;
	private static final double LM_M = 0.10;
	private static final double MANNING_N = 0.035;
	// (rho_s - rho) / rho * tau_c* = 1.65 * 0.05 = 0.0825
	private static final double SHIELDS_DENOM = 0.0825;

	// Stałe FastScape (Braun & Willett 2013): n = 1, m = 0.45 -> wskaźnik wklęsłości Flinta θ = 0.45
	private static final double FASTSCAPE_M = 0.45;
	private static final int FASTSCAPE_ITERS = 8;

	// Stałe modelu migracji meandrów Ikedy-Parkera-Sawaia (Howard-Knutson)
	private static final double IPS_OMEGA = -1.0;
	private static final double IPS_GAMMA = 2.5;
	private static final int IPS_STEPS = 12;

	private RiverAlgebra() {
	}

	/**
	 * Rozwiązana sieć hydrograficzna na siatce algebraicznej całego {@link MegaRegion}.
	 */
	public static final class SolvedDrainageNetwork {
		public final int side;
		public final int coreCells;
		public final int haloCells;
		public final int cellShift;
		public final int cellSize;
		public final int minBlockX;
		public final int minBlockZ;
		public final int seaLevel;
		public final int oceanWaterY;

		public final short[] prelimY;
		public final double[] filledZ;
		public final byte[] sinkType;
		public final int[] flowTo;
		public final int[] topoOrder;
		public final float[] dischargeQ;
		public final float[] areaMfd;
		public final float[] slopeS;
		public final boolean[] active;
		public final boolean[] incomingPortal;
		public final int[] strahler;
		public final int[] shreve;
		public final float[] fastScapeZ;
		public final int[] groundY3D;

		public final int maxStrahler;
		public final int activeNodeCount;
		public final float hortonRb;

		SolvedDrainageNetwork(
				int side, int coreCells, int haloCells, int cellShift, int cellSize,
				int minBlockX, int minBlockZ, int seaLevel, int oceanWaterY,
				short[] prelimY, double[] filledZ, byte[] sinkType, int[] flowTo, int[] topoOrder,
				float[] dischargeQ, float[] areaMfd, float[] slopeS,
				boolean[] active, boolean[] incomingPortal,
				int[] strahler, int[] shreve, float[] fastScapeZ, int[] groundY3D,
				int maxStrahler, int activeNodeCount, float hortonRb
		) {
			this.side = side;
			this.coreCells = coreCells;
			this.haloCells = haloCells;
			this.cellShift = cellShift;
			this.cellSize = cellSize;
			this.minBlockX = minBlockX;
			this.minBlockZ = minBlockZ;
			this.seaLevel = seaLevel;
			this.oceanWaterY = oceanWaterY;
			this.prelimY = prelimY;
			this.filledZ = filledZ;
			this.sinkType = sinkType;
			this.flowTo = flowTo;
			this.topoOrder = topoOrder;
			this.dischargeQ = dischargeQ;
			this.areaMfd = areaMfd;
			this.slopeS = slopeS;
			this.active = active;
			this.incomingPortal = incomingPortal;
			this.strahler = strahler;
			this.shreve = shreve;
			this.fastScapeZ = fastScapeZ;
			this.groundY3D = groundY3D;
			this.maxStrahler = maxStrahler;
			this.activeNodeCount = activeNodeCount;
			this.hortonRb = hortonRb;
		}

		public float cellCenterX(int idx) {
			int px = idx % side;
			return minBlockX + ((px - haloCells) << cellShift) + (cellSize * 0.5f);
		}

		public float cellCenterZ(int idx) {
			int pz = idx / side;
			return minBlockZ + ((pz - haloCells) << cellShift) + (cellSize * 0.5f);
		}

		public boolean isInCore(int idx) {
			int px = idx % side;
			int pz = idx / side;
			return px >= haloCells && px < haloCells + coreCells
					&& pz >= haloCells && pz < haloCells + coreCells;
		}
	}

	/**
	 * Pojedynczy ciągły odcinek rzeki wyodrębniony z drzewa zlewni (dekompozycja ciężkich ścieżek)
	 * przed lub po ewolucji meandrowej IPS.
	 */
	public static final class AlgebraicReach {
		public final int reachId;
		public final int strahlerOrder;
		public final int shreveMagnitude;
		public final boolean isTrueSource;
		public final boolean endsInOcean;
		public final boolean endsAtConfluence;
		public final boolean isOxbow;
		public final boolean startsAtLake;
		public final int sourceLakeStartX;
		public final int sourceLakeStartZ;
		public final float peakFlux;
		public final float[] x;
		public final float[] z;
		public final float[] waterY;
		public final float[] dischargeQ;
		public final float[] slopeS;
		public final float[] halfWidth;
		public final float[] depth;
		public final float[] shieldsGrainD;
		public final boolean[] pinned;
		public final boolean[] isOcean;

		public AlgebraicReach(
				int reachId, int strahlerOrder, int shreveMagnitude,
				boolean isTrueSource, boolean endsInOcean, boolean endsAtConfluence, boolean isOxbow,
				float peakFlux,
				float[] x, float[] z, float[] waterY, float[] dischargeQ, float[] slopeS,
				float[] halfWidth, float[] depth, float[] shieldsGrainD,
				boolean[] pinned, boolean[] isOcean
		) {
			this(
					reachId, strahlerOrder, shreveMagnitude,
					isTrueSource, endsInOcean, endsAtConfluence, isOxbow,
					false, 0, 0,
					peakFlux,
					x, z, waterY, dischargeQ, slopeS,
					halfWidth, depth, shieldsGrainD,
					pinned, isOcean
			);
		}

		public AlgebraicReach(
				int reachId, int strahlerOrder, int shreveMagnitude,
				boolean isTrueSource, boolean endsInOcean, boolean endsAtConfluence, boolean isOxbow,
				boolean startsAtLake, int sourceLakeStartX, int sourceLakeStartZ,
				float peakFlux,
				float[] x, float[] z, float[] waterY, float[] dischargeQ, float[] slopeS,
				float[] halfWidth, float[] depth, float[] shieldsGrainD,
				boolean[] pinned, boolean[] isOcean
		) {
			this.reachId = reachId;
			this.strahlerOrder = strahlerOrder;
			this.shreveMagnitude = shreveMagnitude;
			this.isTrueSource = isTrueSource;
			this.endsInOcean = endsInOcean;
			this.endsAtConfluence = endsAtConfluence;
			this.isOxbow = isOxbow;
			this.startsAtLake = startsAtLake;
			this.sourceLakeStartX = sourceLakeStartX;
			this.sourceLakeStartZ = sourceLakeStartZ;
			this.peakFlux = peakFlux;
			this.x = x;
			this.z = z;
			this.waterY = waterY;
			this.dischargeQ = dischargeQ;
			this.slopeS = slopeS;
			this.halfWidth = halfWidth;
			this.depth = depth;
			this.shieldsGrainD = shieldsGrainD;
			this.pinned = pinned;
			this.isOcean = isOcean;
		}
	}

	/**
	 * Rozwiązuje kompletną algebrę spływu dla całego {@link MegaRegion} na poszerzonej siatce {@code 304x304}:
	 * Priority-Flood z ε-gradientem, ścisły DAG D8, akumulację macierzową {@code (I - M^T)^(-1) (P ⊙ a0)},
	 * domknięte drzewo zlewni, rzędowość Strahlera/Shreve'a oraz niejawny profil równowagi FastScape.
	 * Próbkowanie wstępne (współdzielone narożniki 5-punktowego min-poolingu) oraz 3D na drzewie rzek
	 * wykonywane jest wielowątkowo na wszystkich rdzeniach CPU bez utraty determinizmu.
	 */
	public static SolvedDrainageNetwork solveMegaDrainage(
			RegionPos.RegionContext ctx,
			MegaRegion mega
	) {
		RegionProfile profile = mega.profile;
		boolean isLitho = profile == RegionProfile.LITHOSPHERE;
		int cellShift = profile.megaCellShift - 2; // 16 b (Vanilla) lub 32 b (Lithosphere) — 2x gęstsza siatka dolinowa!
		int cellSize = 1 << cellShift;
		int coreCells = profile.megaCoreCells << 2; // 256
		int haloCells = 24; // 384 b (Vanilla) lub 768 b (Lithosphere)
		int side = coreCells + (haloCells << 1); // 304
		int area = side * side; // 92 416 węzłów

		int minBlockX = mega.minBlockX;
		int minBlockZ = mega.minBlockZ;
		int seaLevel = mega.seaLevel;
		int oceanWaterY = seaLevel - 1;

		short[] prelimY = new short[area];
		byte[] sinkType = new byte[area];
		float[] localRunoff = new float[area];
		boolean[] incomingPortal = new boolean[area];

		// 1a. Równoległe próbkowanie współdzielonych narożników siatki (305x305) — 2,5x mniej próbek przy pełnym 5-pkt min-poolingu!
		int cornerSide = side + 1;
		short[] cornerY = new short[cornerSide * cornerSide];
		int cornerStripes = 16;
		SiaTerrainTileCache.runParallelRows(cornerStripes, stripe -> {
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

		// 1b. Równoległe próbkowanie środków komórek + 5-punktowy min-pooling {środek, NW, NE, SW, SE}, ocean i opady P_i
		int cellStripes = 16;
		SiaTerrainTileCache.runParallelRows(cellStripes, stripe -> {
			FastHeightSampler s = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			BiomeResolver br = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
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
						sinkType[idx] = SINK_OCEAN;
						localRunoff[idx] = 0.0f;
					} else {
						// 5-punktowy min-pooling (środek + 4 współdzielone narożniki) ujawnia wąskie doliny i jary 16b/32b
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
							sinkType[idx] = SINK_HALO;
						}
						boolean dry = !biome.value().hasPrecipitation();
						float precip = dry ? 0.24f : 1.0f;
						// Wzmocnienie orograficzne opadów w górach oraz woda roztopowa ze strefy ablacji lodowców
						if (h > seaLevel + 28) {
							precip += Math.min(0.85f, (h - seaLevel - 28) * 0.011f);
						}
						CryoRegime regime = mega.sampleCryoRegime(wx, wz);
						if (regime == CryoRegime.ALPINE_MIXED) {
							precip += 0.35f + Math.min(1.5f, mega.sampleIceFlux(wx, wz) * 0.06f);
						} else if (regime == CryoRegime.GLACIAL_WALL) {
							precip *= 0.45f;
						}
						// Jednostka powierzchni = 0.25 komórki (32b/64b) -> ścisłe zachowanie kalibracji Q i A_MFD!
						localRunoff[idx] = precip * 0.25f;
					}
				}
			}
		});

		// Zakotwiczenie kontynentalnych portali PetaRegion (wchodzących i wychodzących) na wspólnych krawędziach Mega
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
				int cx = clampInt(((outWx - minBlockX) >> cellShift) + haloCells, 0, side - 1);
				int cz = clampInt(((outWz - minBlockZ) >> cellShift) + haloCells, 0, side - 1);
				int outIdx = cz * side + cx;
				if (sinkType[outIdx] != SINK_OCEAN) {
					sinkType[outIdx] = SINK_PORTAL;
				}
			} else {
				int inWx = p.blockX() + Math.round(p.flowDirX() * (cellSize * 0.5f));
				int inWz = p.blockZ() + Math.round(p.flowDirZ() * (cellSize * 0.5f));
				int cx = clampInt(((inWx - minBlockX) >> cellShift) + haloCells, 1, side - 2);
				int cz = clampInt(((inWz - minBlockZ) >> cellShift) + haloCells, 1, side - 2);
				int inIdx = cz * side + cx;
				// 1 komórka Mega = 4 komórki naszej 2x gęstszej siatki algebraicznej
				portalInflow[inIdx] = Math.max(portalInflow[inIdx], p.waterFlux() * 4.0f);
				incomingPortal[inIdx] = true;
			}
		}

		// 2. Priority-Flood Barnesa z ścisłym ε-gradientem (gwarantuje z_i > z_j wzdłuż każdej krawędzi i brak cykli!)
		double[] filledZ = new double[area];
		boolean[] visited = new boolean[area];
		int[] pfParent = new int[area];
		Arrays.fill(pfParent, -1);

		MinDoubleHeap heap = new MinDoubleHeap(area + 1);
		for (int idx = 0; idx < area; idx++) {
			byte st = sinkType[idx];
			if (st != SINK_NONE) {
				visited[idx] = true;
				double seedZ = (st == SINK_OCEAN || st == SINK_PORTAL)
						? (seaLevel - 2.0)
						: Math.max((double) seaLevel, (double) prelimY[idx]);
				filledZ[idx] = seedZ;
				heap.push(seedZ, idx);
			}
		}

		while (heap.size > 0) {
			double uZ = heap.peekKey();
			int u = heap.popValue();
			if (uZ > filledZ[u] + 1.0e-9) {
				continue;
			}
			int ux = u % side;
			int uz = u / side;
			for (int d = 0; d < 8; d++) {
				int vx = ux + DX8[d];
				int vz = uz + DZ8[d];
				if (vx < 0 || vx >= side || vz < 0 || vz >= side) {
					continue;
				}
				int v = vz * side + vx;
				if (visited[v]) {
					continue;
				}
				visited[v] = true;
				// Ścisły ε-gradient proporcjonalny do odległości euklidesowej d_ij (eliminuje artefakty kraty na płaszczyznach!)
				double minZ = uZ + 1.0e-3 * STEP_DIST8[d];
				double vBase = Math.max(seaLevel - 1.0, (double) prelimY[v]);
				double vFilled = Math.max(vBase, minZ);
				filledZ[v] = vFilled;
				pfParent[v] = u;
				heap.push(vFilled, v);
			}
		}

		// 3. Wyznaczenie ściśle najstromszego grafu spływu D8 (j* = argmax S_ij) z gwarancją acykliczności (filledZ[j*] < filledZ[i])
		int[] flowTo = new int[area];
		Arrays.fill(flowTo, -1);
		float[] slopeS = new float[area];
		int[] inDegree = new int[area];

		for (int idx = 0; idx < area; idx++) {
			if (sinkType[idx] != SINK_NONE) {
				continue;
			}
			int ux = idx % side;
			int uz = idx / side;
			double zI = filledZ[idx];
			int bestJ = pfParent[idx];
			double bestSlope = (bestJ >= 0) ? (zI - filledZ[bestJ]) / (cellSize * distCells(ux, uz, bestJ % side, bestJ / side)) : -1.0;

			for (int d = 0; d < 8; d++) {
				int vx = ux + DX8[d];
				int vz = uz + DZ8[d];
				if (vx < 0 || vx >= side || vz < 0 || vz >= side) {
					continue;
				}
				int j = vz * side + vx;
				double dz = zI - filledZ[j];
				if (dz > 1.0e-7) {
					double s = dz / (cellSize * STEP_DIST8[d]);
					if (s > bestSlope + 1.0e-11) {
						bestSlope = s;
						bestJ = j;
					}
				}
			}
			flowTo[idx] = bestJ;
			if (bestJ >= 0) {
				inDegree[bestJ]++;
				slopeS[idx] = (float) Math.max(1.0e-4, bestSlope);
			}
		}

		// 4. Sortowanie topologiczne DAG (algorytm Kahna, O(N)) — permutacja czyniąca macierz M ściśle górnotrójkątną!
		int[] topoOrder = new int[area];
		int qHead = 0;
		int qTail = 0;
		for (int i = 0; i < area; i++) {
			if (inDegree[i] == 0) {
				topoOrder[qTail++] = i;
			}
		}
		while (qHead < qTail) {
			int u = topoOrder[qHead++];
			int j = flowTo[u];
			if (j >= 0 && --inDegree[j] == 0) {
				topoOrder[qTail++] = j;
			}
		}
		int topoCount = qTail;

		// 5. Rozwiązanie fundamentalnego równania algebry zlewni:
		//    Q = (I - M_D8^T)^(-1) (P ⊙ a0)  oraz  A_MFD = (I - M_MFD^T)^(-1) a0 (p = 2.0)
		float[] dischargeQ = new float[area];
		float[] areaMfd = new float[area];
		for (int i = 0; i < area; i++) {
			dischargeQ[i] = localRunoff[i];
			areaMfd[i] = sinkType[i] == SINK_OCEAN ? 0.0f : 0.25f;
		}

		double[] mfdWeights = new double[8];
		int[] mfdNeighbors = new int[8];

		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (portalInflow[i] > dischargeQ[i]) {
				dischargeQ[i] = portalInflow[i];
			}
			// Propagacja D8 (ścisła zasada zachowania masy w drzewie)
			int j = flowTo[i];
			if (j >= 0) {
				dischargeQ[j] += dischargeQ[i];
			}
			// Propagacja MFD (p = 2.0) dla gładkiej mocy strumienia A_i * S_i^2 na stokach
			if (sinkType[i] == SINK_NONE && areaMfd[i] > 0.0f) {
				int ux = i % side;
				int uz = i / side;
				double zI = filledZ[i];
				double sumW = 0.0;
				int cnt = 0;
				for (int d = 0; d < 8; d++) {
					int vx = ux + DX8[d];
					int vz = uz + DZ8[d];
					if (vx < 0 || vx >= side || vz < 0 || vz >= side) continue;
					int nb = vz * side + vx;
					double dz = zI - filledZ[nb];
					if (dz > 1.0e-7) {
						double s = dz / (cellSize * STEP_DIST8[d]);
						double w = s * s; // p = 2.0
						mfdWeights[cnt] = w;
						mfdNeighbors[cnt] = nb;
						sumW += w;
						cnt++;
					}
				}
				if (sumW > 0.0) {
					double inv = areaMfd[i] / sumW;
					for (int k = 0; k < cnt; k++) {
						areaMfd[mfdNeighbors[k]] += (float) (mfdWeights[k] * inv);
					}
				} else if (j >= 0) {
					areaMfd[j] += areaMfd[i];
				}
			}
		}

		// 6. Ekstrakcja DOMKNIĘTEGO TOPOLOGICZNIE drzewa rzecznego (próg mocy strumienia A S^2 > C_crit oraz Q > Q_crit)
		float qHeadCrit = isLitho ? 18.0f : 20.0f;
		float qTrunkCrit = isLitho ? 44.0f : 52.0f;
		float streamPowerCrit = isLitho ? 0.0045f : 0.0065f;
		float maxAllowedBarrier = isLitho ? 28.0f : 20.0f;

		// Propagacja ważności ujścia i głębokości bariery w odwrotnej kolejności topologicznej (od ujść w górę!)
		boolean[] reachesValidRoot = new boolean[area];
		byte[] rootTypeOf = new byte[area];
		for (int t = topoCount - 1; t >= 0; t--) {
			int i = topoOrder[t];
			byte st = sinkType[i];
			if (st != SINK_NONE) {
				reachesValidRoot[i] = true;
				rootTypeOf[i] = st;
			} else {
				int j = flowTo[i];
				if (j >= 0 && reachesValidRoot[j]) {
					double localSpill = filledZ[i] - prelimY[i];
					if (localSpill <= maxAllowedBarrier) {
						reachesValidRoot[i] = true;
						rootTypeOf[i] = rootTypeOf[j];
					}
				}
			}
		}

		boolean[] active = new boolean[area];
		for (int i = 0; i < area; i++) {
			if (sinkType[i] == SINK_OCEAN || !reachesValidRoot[i]) {
				continue;
			}
			float q = dischargeQ[i];
			float s = slopeS[i];
			float streamPower = areaMfd[i] * s * s;
			boolean highlandStreamHead = prelimY[i] >= seaLevel + 16 && q >= qHeadCrit && streamPower >= streamPowerCrit;
			boolean lowlandTrunk = q >= qTrunkCrit && (rootTypeOf[i] == SINK_OCEAN || rootTypeOf[i] == SINK_PORTAL || q >= qTrunkCrit * 1.45f);
			if (incomingPortal[i] || highlandStreamHead || lowlandTrunk) {
				active[i] = true;
			}
		}

		// DOMKNIĘCIE W DÓŁ RZEKI (źródła -> ujścia): każdy aktywny węzeł wymusza aktywność swojego odbiorcy aż do korzenia!
		// GWARANCJA TOPOLOGICZNA: żadna rzeka NIGDY nie może się urwać po drodze!
		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (!active[i]) continue;
			int j = flowTo[i];
			if (j >= 0) {
				active[j] = true;
			}
		}

		// Przycięcie karłowatych 1-2 komórkowych bocznych odnóg (liści bez portalu)
		int[] maxUpLen = new int[area];
		int[] activeChildrenCount = new int[area];
		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (!active[i]) continue;
			int curLen = maxUpLen[i] + 1;
			int j = flowTo[i];
			if (j >= 0 && active[j]) {
				activeChildrenCount[j]++;
				if (curLen > maxUpLen[j]) {
					maxUpLen[j] = curLen;
				}
			}
		}
		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (!active[i] || incomingPortal[i] || sinkType[i] != SINK_NONE) continue;
			if (activeChildrenCount[i] == 0 && maxUpLen[i] <= 1) {
				int j = flowTo[i];
				if (j >= 0 && activeChildrenCount[j] >= 2 && sinkType[j] == SINK_NONE) {
					// Pojedynczy krótki boczny ząbek wchodzący prosto w większą rzekę — usuwamy
					active[i] = false;
					activeChildrenCount[j]--;
				}
			}
		}

		// 7. Algebra rzędowości Strahlera (ω) i wielkości Shreve'a (μ) — 1 przebieg O(N) od źródeł do ujść!
		int[] strahler = new int[area];
		int[] shreve = new int[area];
		int[] childMaxOrder = new int[area];
		int[] childMaxCount = new int[area];
		int maxStrahler = 0;
		int activeNodeCount = 0;

		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (!active[i]) continue;
			activeNodeCount++;

			int w;
			int mu;
			if (shreve[i] == 0) {
				// Liść (źródło lub portal wejściowy)
				w = incomingPortal[i] ? Math.max(2, (int) Math.min(4, Math.round(Math.log(Math.max(4.0, dischargeQ[i])) / Math.log(4.0)))) : 1;
				mu = incomingPortal[i] ? Math.max(2, (int) Math.round(dischargeQ[i] / 25.0f)) : 1;
			} else {
				w = (childMaxCount[i] >= 2) ? (childMaxOrder[i] + 1) : childMaxOrder[i];
				mu = shreve[i];
			}
			strahler[i] = w;
			shreve[i] = mu;
			if (w > maxStrahler) maxStrahler = w;

			int j = flowTo[i];
			if (j >= 0 && active[j]) {
				shreve[j] += mu;
				if (w > childMaxOrder[j]) {
					childMaxOrder[j] = w;
					childMaxCount[j] = 1;
				} else if (w == childMaxOrder[j]) {
					childMaxCount[j]++;
				}
			}
		}

		if (activeNodeCount == 0) {
			return new SolvedDrainageNetwork(
					side, coreCells, haloCells, cellShift, cellSize,
					minBlockX, minBlockZ, seaLevel, oceanWaterY,
					prelimY, filledZ, sinkType, flowTo, topoOrder,
					dischargeQ, areaMfd, slopeS, active, incomingPortal,
					strahler, shreve, new float[area], new int[area],
					0, 0, 0.0f
			);
		}

		// Diagnostyka prawa Hortona (współczynnik bifurkacji R_B = N_ω / N_{ω+1})
		float hortonRb = computeHortonRb(active, flowTo, strahler, maxStrahler);

		// 8. Próbkowanie dokładnej wysokości 3D wyłącznie na rzadkim drzewie rzek + NIEJAWNY ALGORYTM FASTSCAPE (Braun & Willett 2013)
		int[] groundY3D = new int[area];
		double[] zProfile = new double[area];
		boolean[] lockedOcean = new boolean[area];

		int[] activeIndices = new int[activeNodeCount];
		int actPos = 0;
		for (int i = 0; i < area; i++) {
			if (active[i]) {
				activeIndices[actPos++] = i;
			}
		}
		int actTotal = actPos;
		int actChunks = Math.max(1, (actTotal + 63) >>> 6);
		SiaTerrainTileCache.runParallelRows(actChunks, chunkIdx -> {
			FastHeightSampler s = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			int start = chunkIdx << 6;
			int end = Math.min(actTotal, start + 64);
			for (int k = start; k < end; k++) {
				int i = activeIndices[k];
				int px = i % side;
				int pz = i / side;
				int wx = minBlockX + ((px - haloCells) << cellShift) + (cellSize >> 1);
				int wz = minBlockZ + ((pz - haloCells) << cellShift) + (cellSize >> 1);
				int surfY = s.sampleHeightQuantized(wx, wz);
				int gY = surfY - 1;
				groundY3D[i] = gY;

				boolean openSea3D = surfY <= seaLevel
						&& !s.isSolid(wx, oceanWaterY, wz)
						&& !s.isSolid(wx, oceanWaterY - 1, wz);
				if (sinkType[i] == SINK_OCEAN || openSea3D) {
					lockedOcean[i] = true;
					zProfile[i] = oceanWaterY;
				} else {
					zProfile[i] = Math.max((double) oceanWaterY, gY - 1.0);
				}
			}
		});

		// 8a. Wstępne hydrologiczne wyrównanie w dół rzeki (gwarantuje z_i >= z_j na starcie FastScape bez wiszącej wody!)
		for (int t = 0; t < topoCount; t++) {
			int i = topoOrder[t];
			if (!active[i]) continue;
			int j = flowTo[i];
			if (j >= 0 && active[j] && !lockedOcean[j]) {
				if (zProfile[j] > zProfile[i]) {
					zProfile[j] = Math.max((double) oceanWaterY, zProfile[i]);
				}
			}
		}

		// 8b. Niejawna ewolucja FastScape (n = 1, m = 0.45 -> profil równowagi Flinta S = k_s A^(-0.45)) w odwrotnej kolejności topologicznej!
		//     z_i^{t+dt} = (z_i^t + dt * (K A_i^m / d_ij) * z_j^{t+dt}) / (1 + dt * K A_i^m / d_ij)
		//     Koryto trzyma się naturalnej rzeźby terenu (maks. naturalne wcięcie <= 4.5 b), zamiast ryć głębokie kaniony!
		double kDt = isLitho ? 4.0 : 3.0;
		for (int iter = 0; iter < FASTSCAPE_ITERS; iter++) {
			for (int t = topoCount - 1; t >= 0; t--) {
				int i = topoOrder[t];
				if (!active[i] || lockedOcean[i]) continue;
				int j = flowTo[i];
				if (j < 0 || !active[j]) continue;

				double dIJ = cellSize * distCells(i % side, i / side, j % side, j / side);
				double aPowM = Math.pow(Math.max(1.0, dischargeQ[i]), FASTSCAPE_M);
				double factor = kDt * aPowM / dIJ;
				double zNew = (zProfile[i] + factor * zProfile[j]) / (1.0 + factor);
				double terrainFloor = Math.max((double) oceanWaterY, groundY3D[i] - 4.5);

				// Zachowujemy płaskie estuarium u samego oceanu oraz ścisły spadek powyżej
				if (lockedOcean[j] && groundY3D[i] <= seaLevel + 1) {
					zNew = oceanWaterY;
				} else {
					zNew = Math.max(zProfile[j], Math.max(terrainFloor, zNew));
				}
				// Woda NIGDY nie unosi się ponad powierzchnią 3D terenu
				zNew = Math.min(zNew, Math.max((double) oceanWaterY, groundY3D[i] - 0.5));
				zProfile[i] = Math.max((double) oceanWaterY, zNew);
			}
		}

		// Przeliczenie finalnych fizycznych spadków S_i wzdłuż ewoluowanego profilu FastScape
		float[] fastScapeZ = new float[area];
		for (int i = 0; i < area; i++) {
			if (!active[i]) continue;
			fastScapeZ[i] = (float) zProfile[i];
			int j = flowTo[i];
			if (j >= 0 && active[j]) {
				double dIJ = cellSize * distCells(i % side, i / side, j % side, j / side);
				slopeS[i] = (float) Math.max(2.0e-4, (zProfile[i] - zProfile[j]) / dIJ);
			} else {
				slopeS[i] = 2.0e-4f;
			}
		}

		// Ścisłe przycięcie gałęzi, które cięłyby wzgórze jak głęboki kanion (>9-11 b) albo spadały pionowym wodospadem z klifu!
		float max3DGorge = isLitho ? 11.0f : 9.0f;
		boolean[] blockedBy3DWall = new boolean[area];
		FastHeightSampler localSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		for (int t = topoCount - 1; t >= 0; t--) {
			int i = topoOrder[t];
			if (!active[i]) continue;
			int j = flowTo[i];
			if (j >= 0 && active[j] && blockedBy3DWall[j]) {
				blockedBy3DWall[i] = true;
				active[i] = false;
				continue;
			}
			if (!lockedOcean[i] && j >= 0 && active[j]) {
				double dIJ = cellSize * distCells(i % side, i / side, j % side, j / side);
				if ((fastScapeZ[i] - fastScapeZ[j]) / dIJ > 0.50) {
					blockedBy3DWall[i] = true;
					active[i] = false;
					continue;
				}
			}
			if (!lockedOcean[i] && (groundY3D[i] - fastScapeZ[i]) > max3DGorge) {
				// Sprawdzamy jeszcze 4 sąsiednie punkty w promieniu pół komórki (prawdziwe dno wąwozu może być obok środka!)
				int wx = Math.round(minBlockX + (((i % side) - haloCells) << cellShift) + (cellSize * 0.5f));
				int wz = Math.round(minBlockZ + (((i / side) - haloCells) << cellShift) + (cellSize * 0.5f));
				int minLocalG = groundY3D[i];
				int probe = cellSize >> 1;
				minLocalG = Math.min(minLocalG, localSampler.sampleHeightQuantized(wx + probe, wz) - 1);
				minLocalG = Math.min(minLocalG, localSampler.sampleHeightQuantized(wx - probe, wz) - 1);
				minLocalG = Math.min(minLocalG, localSampler.sampleHeightQuantized(wx, wz + probe) - 1);
				minLocalG = Math.min(minLocalG, localSampler.sampleHeightQuantized(wx, wz - probe) - 1);
				if ((minLocalG - fastScapeZ[i]) > max3DGorge) {
					blockedBy3DWall[i] = true;
					active[i] = false;
				}
			}
		}

		return new SolvedDrainageNetwork(
				side, coreCells, haloCells, cellShift, cellSize,
				minBlockX, minBlockZ, seaLevel, oceanWaterY,
				prelimY, filledZ, sinkType, flowTo, topoOrder,
				dischargeQ, areaMfd, slopeS, active, incomingPortal,
				strahler, shreve, fastScapeZ, groundY3D,
				maxStrahler, activeNodeCount, hortonRb
		);
	}

	/**
	 * Wyodrębnia z rozwiązanego drzewa wszystkie ciągi rzeczne (dekompozycja ciężkich ścieżek),
	 * wylicza ich dokładną hydraulikę Leopolda-Maddocka / Manninga / Shieldsa, ewoluuje organiczne
	 * meandry równaniem Ikedy-Parkera-Sawaia (IPS / Howard-Knutson) z poszanowaniem ścian dolin 3D
	 * oraz wyodrębnia fizyczne starorzecza (neck cutoffs).
	 */
	public static List<AlgebraicReach> decomposeAndEvolveReaches(
			RegionPos.RegionContext ctx,
			SolvedDrainageNetwork net,
			MegaRegion mega,
			long worldSeed,
			int maxReaches
	) {
		int area = net.side * net.side;
		boolean isLitho = mega.profile == RegionProfile.LITHOSPHERE;

		// 1. Wyznaczenie ciężkiego dziecka (heavyChild) w każdym aktywnym węźle drzewa
		int[] heavyChild = new int[area];
		Arrays.fill(heavyChild, -1);
		int[] activeChildCount = new int[area];
		for (int i = 0; i < area; i++) {
			if (!net.active[i]) continue;
			int j = net.flowTo[i];
			if (j < 0 || !net.active[j]) continue;
			activeChildCount[j]++;
			int curBest = heavyChild[j];
			if (curBest < 0
					|| net.dischargeQ[i] > net.dischargeQ[curBest]
					|| (net.dischargeQ[i] == net.dischargeQ[curBest] && net.shreve[i] > net.shreve[curBest])) {
				heavyChild[j] = i;
			}
		}

		boolean[] isHeavyChild = new boolean[area];
		for (int j = 0; j < area; j++) {
			if (heavyChild[j] >= 0) {
				isHeavyChild[heavyChild[j]] = true;
			}
		}

		// Zbierz wszystkie liście (źródła) i posortuj malejąco po maksymalnym Q na końcu ich ciężkiej ścieżki
		List<Integer> leaves = new ArrayList<>(64);
		for (int i = 0; i < area; i++) {
			if (net.active[i] && activeChildCount[i] == 0 && net.sinkType[i] == SINK_NONE) {
				leaves.add(i);
			}
		}
		if (leaves.isEmpty()) {
			return List.of();
		}

		float[] leafTerminalQ = new float[leaves.size()];
		Integer[] order = new Integer[leaves.size()];
		for (int k = 0; k < leaves.size(); k++) {
			order[k] = k;
			int cur = leaves.get(k);
			float maxQ = net.dischargeQ[cur];
			int guard = 0;
			while (cur >= 0 && guard++ < 1400) {
				if (net.dischargeQ[cur] > maxQ) maxQ = net.dischargeQ[cur];
				int nxt = net.flowTo[cur];
				if (nxt < 0 || !net.active[nxt]) break;
				if (!isHeavyChild[cur]) {
					if (net.dischargeQ[nxt] > maxQ) maxQ = net.dischargeQ[nxt];
					break;
				}
				cur = nxt;
			}
			leafTerminalQ[k] = maxQ;
		}
		Arrays.sort(order, (a, b) -> Float.compare(leafTerminalQ[b], leafTerminalQ[a]));

		int megaMinX = mega.minBlockX;
		int megaMinZ = mega.minBlockZ;
		int megaMaxX = megaMinX + mega.profile.megaSize - 1;
		int megaMaxZ = megaMinZ + mega.profile.megaSize - 1;
		List<BoundaryPortal> petaPortals = mega.petaPortals;

		// Faza A (sekwencyjna, <1 ms): wyodrębnienie niezależnych zadań odcinków w ścisłej kolejności priorytetu Q
		record CoarseReachSpec(
				int[] chain, int chainLen, boolean isTrueSource, boolean endsInOcean, boolean endsAtConfluence,
				int maxStrahler, int maxShreve, float peakQ
		) {
		}
		List<CoarseReachSpec> specs = new ArrayList<>(Math.min(leaves.size(), maxReaches));
		for (int oi = 0; oi < order.length && specs.size() < maxReaches; oi++) {
			int startNode = leaves.get(order[oi]);

			// Zbierz ciąg węzłów ciężkiej ścieżki aż do ujścia albo DOKŁADNEGO węzła zlewiska na głównej rzece!
			int[] chain = new int[64];
			int chainLen = 0;
			int cur = startNode;
			boolean touchesCore = false;
			boolean endsInOcean = false;
			boolean endsAtConfluence = false;
			int maxStrahlerOnReach = 1;
			int maxShreveOnReach = 1;
			float peakQ = 0.0f;
			int guard = 0;

			while (cur >= 0 && guard++ < 1400) {
				if (chainLen == chain.length) {
					chain = Arrays.copyOf(chain, chain.length << 1);
				}
				chain[chainLen++] = cur;
				if (net.isInCore(cur)) touchesCore = true;
				if (net.strahler[cur] > maxStrahlerOnReach) maxStrahlerOnReach = net.strahler[cur];
				if (net.shreve[cur] > maxShreveOnReach) maxShreveOnReach = net.shreve[cur];
				if (net.dischargeQ[cur] > peakQ) peakQ = net.dischargeQ[cur];

				if (net.sinkType[cur] == SINK_OCEAN) {
					endsInOcean = true;
					break;
				}
				int nxt = net.flowTo[cur];
				if (nxt < 0 || !net.active[nxt]) {
					break;
				}
				if (!isHeavyChild[cur]) {
					// Dopływ wchodzi DOKŁADNIE w węzeł zlewiska nxt na rzece głównej!
					if (chainLen == chain.length) {
						chain = Arrays.copyOf(chain, chain.length << 1);
					}
					chain[chainLen++] = nxt;
					if (net.isInCore(nxt)) touchesCore = true;
					if (net.sinkType[nxt] == SINK_OCEAN) {
						endsInOcean = true;
					} else {
						endsAtConfluence = true;
					}
					break;
				}
				cur = nxt;
			}

			if (!touchesCore || chainLen < 4) {
				continue;
			}

			boolean startsAtHalo = (startNode % net.side) <= 1 || (startNode % net.side) >= net.side - 2
					|| (startNode / net.side) <= 1 || (startNode / net.side) >= net.side - 2;
			boolean isTrueSource = !startsAtHalo && !net.incomingPortal[startNode];
			specs.add(new CoarseReachSpec(
					Arrays.copyOf(chain, chainLen), chainLen, isTrueSource, endsInOcean, endsAtConfluence,
					maxStrahlerOnReach, maxShreveOnReach, peakQ
			));
		}
		if (specs.isEmpty()) {
			return List.of();
		}

		// Faza B (100% równoległa na wszystkich rdzeniach CPU): trasowanie 3D A*, FastScape 1D, hydraulika i IPS
		record EvolvedSlot(AlgebraicReach mainReach, List<AlgebraicReach> oxbows) {
		}
		EvolvedSlot[] slots = new EvolvedSlot[specs.size()];
		SiaTerrainTileCache.runParallelRows(specs.size(), ri -> {
			CoarseReachSpec spec = specs.get(ri);
			FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			int[] chain = spec.chain;
			int chainLen = spec.chainLen;
			boolean isTrueSource = spec.isTrueSource;
			boolean endsInOcean = spec.endsInOcean;
			boolean endsAtConfluence = spec.endsAtConfluence;

			// 2. Konwersja łańcucha na punkty ze snappowaniem kontynentalnych portali Peta i zakotwiczeniem zlewisk!
			int cap = chainLen * 2 + 2;
			float[] cx = new float[cap];
			float[] cz = new float[cap];
			float[] cW = new float[cap];
			float[] cQ = new float[cap];
			float[] cS = new float[cap];
			boolean[] cPin = new boolean[cap];
			boolean[] cOcean = new boolean[cap];
			int cn = 0;

			for (int i = 0; i < chainLen; i++) {
				int node = chain[i];
				float wx = net.cellCenterX(node);
				float wz = net.cellCenterZ(node);
				float wy = net.fastScapeZ[node];
				float q = net.dischargeQ[node];
				float s = net.slopeS[node];
				boolean oceanNode = net.sinkType[node] == SINK_OCEAN;
				boolean isConfluence = activeChildCount[node] >= 2;

				// Deterministycznie zakotwicz zlewiska i źródła w najniższym realnym punkcie 3D doliny w obrębie komórki siatki
				// (zarówno rzeka główna, jak i każdy dopływ dostają IDENTYCZNE (wx, wz, wy) dla tego samego węzła!)
				if (!oceanNode && !net.incomingPortal[node] && (isConfluence || (i == 0 && isTrueSource))) {
					long snapped = snapCellToLocalThalweg(net, node, heightSampler);
					wx = (int) (snapped >> 32);
					wz = (int) snapped;
					int snappedGY = heightSampler.sampleHeightQuantized(Math.round(wx), Math.round(wz)) - 1;
					wy = Math.min(wy, Math.max((float) net.oceanWaterY, snappedGY - 0.5f));
				}

				// Snap kontynentalnych portali Peta na krawędzi MegaRegionu
				if (i > 0) {
					BoundaryPortal snapped = RegionalRiverSystem.findCrossedPortal(
							cx[cn - 1], cz[cn - 1], wx, wz, megaMinX, megaMaxX, megaMinZ, megaMaxZ, petaPortals
					);
					if (snapped != null) {
						float dPrev = (float) Math.hypot(snapped.blockX() - cx[cn - 1], snapped.blockZ() - cz[cn - 1]);
						float dCur = (float) Math.hypot(snapped.blockX() - wx, snapped.blockZ() - wz);
						if (dPrev > 4.0f && dCur > 4.0f) {
							if (cn == cx.length) {
								cx = Arrays.copyOf(cx, cx.length << 1);
								cz = Arrays.copyOf(cz, cz.length << 1);
								cW = Arrays.copyOf(cW, cW.length << 1);
								cQ = Arrays.copyOf(cQ, cQ.length << 1);
								cS = Arrays.copyOf(cS, cS.length << 1);
								cPin = Arrays.copyOf(cPin, cPin.length << 1);
								cOcean = Arrays.copyOf(cOcean, cOcean.length << 1);
							}
							cx[cn] = snapped.blockX();
							cz[cn] = snapped.blockZ();
							cW[cn] = 0.5f * (cW[cn - 1] + wy);
							cQ[cn] = Math.max(q, snapped.waterFlux() * 4.0f);
							cS[cn] = s;
							cPin[cn] = true;
							cOcean[cn] = false;
							cn++;
						}
					}
				}

				if (cn == cx.length) {
					cx = Arrays.copyOf(cx, cx.length << 1);
					cz = Arrays.copyOf(cz, cz.length << 1);
					cW = Arrays.copyOf(cW, cW.length << 1);
					cQ = Arrays.copyOf(cQ, cQ.length << 1);
					cS = Arrays.copyOf(cS, cS.length << 1);
					cPin = Arrays.copyOf(cPin, cPin.length << 1);
					cOcean = Arrays.copyOf(cOcean, cOcean.length << 1);
				}
				cx[cn] = wx;
				cz[cn] = wz;
				cW[cn] = wy;
				// Jeśli to ostatni węzeł dopływu (zlewisko), zachowaj przepływ dopływu (nie skacz nagle do szerokości głównej rzeki!)
				cQ[cn] = (endsAtConfluence && i == chainLen - 1 && i > 0) ? cQ[cn - 1] : q;
				cS[cn] = s;
				// KLUCZOWE: kotwiczymy końce, portale ORAZ każdy węzeł zlewiska (activeChildCount >= 2),
				// dzięki czemu główna rzeka i dopływy spotykają się CO DO PIKSELA po ewolucji IPS!
				cPin[cn] = (i == 0) || (i == chainLen - 1) || isConfluence || net.incomingPortal[node];
				cOcean[cn] = oceanNode;
				cn++;
			}

			// 3. Prawdziwe trasowanie 2D A* na gęstej siatce 3D (4b Vanilla / 8b Lithosphere) między kotwicami + FastScape 1D na dnie doliny!
			SubdividedCurve sub = routeReachAlongReal3DValley(
					cx, cz, cW, cQ, cS, cPin, cOcean, cn,
					net.oceanWaterY, isLitho, heightSampler
			);
			if (sub.len < 4) {
				return;
			}

			// 4. Obliczenie dokładnej hydrauliki Leopolda-Maddocka, Manninga i kryterium Shieldsa
			Hydraulics hyd = evaluateHydraulics(
					sub.x, sub.z, sub.waterY, sub.q, sub.s, sub.isOcean, sub.len,
					isTrueSource, endsInOcean, isLitho
			);

			// 5. Ewolucja planimetryczna Ikedy-Parkera-Sawaia (IPS / Howard-Knutson) + wykrywanie starorzeczy (Neck Cutoffs)!
			int reachId = (Math.round(sub.x[0]) * 73428767) ^ (Math.round(sub.z[0]) * 912931);
			EvolvedResult evolved = evolveMeandersIPS(
					sub, hyd, net.oceanWaterY, isLitho, worldSeed, reachId, ri < 48, heightSampler
			);

			AlgebraicReach mainReach = new AlgebraicReach(
					reachId, spec.maxStrahler, spec.maxShreve,
					isTrueSource, endsInOcean, endsAtConfluence, false,
					spec.peakQ,
					evolved.x, evolved.z, evolved.waterY, evolved.q, evolved.s,
					evolved.halfWidth, evolved.depth, evolved.shieldsGrainD,
					evolved.pinned, evolved.isOcean
			);
			slots[ri] = new EvolvedSlot(mainReach, evolved.oxbows);
		});

		// Faza C (deterministyczne złożenie w pierwotnej kolejności 0..N-1)
		List<AlgebraicReach> result = new ArrayList<>(specs.size());
		int oxbowBudget = 14;
		for (int ri = 0; ri < slots.length && result.size() < maxReaches; ri++) {
			EvolvedSlot slot = slots[ri];
			if (slot == null) continue;
			result.add(slot.mainReach);
			if (oxbowBudget > 0 && slot.oxbows != null && !slot.oxbows.isEmpty()) {
				for (AlgebraicReach oxbow : slot.oxbows) {
					if (oxbowBudget <= 0 || result.size() >= maxReaches) break;
					result.add(oxbow);
					oxbowBudget--;
				}
			}
		}

		return result;
	}

	private record SubdividedCurve(
			float[] x, float[] z, float[] waterY, float[] q, float[] s,
			boolean[] pinned, boolean[] isOcean, int len
	) {
	}

	/**
	 * Deterministycznie wyszukuje najniższy rzeczywisty punkt terenu 3D w obrębie komórki siatki Mega,
	 * z minimalną preferencją środka komórki na płaskim terenie. Zwraca spakowane {@code (wx << 32) | (wz & 0xFFFFFFFFL)}.
	 */
	private static long snapCellToLocalThalweg(
			SolvedDrainageNetwork net,
			int node,
			FastHeightSampler heightSampler
	) {
		int baseX = Math.round(net.cellCenterX(node));
		int baseZ = Math.round(net.cellCenterZ(node));
		int step = Math.max(4, net.cellSize / 4);
		int bestX = baseX;
		int bestZ = baseZ;
		float bestScore = (heightSampler.sampleHeightQuantized(baseX, baseZ) - 1);
		for (int dz = -2; dz <= 2; dz++) {
			for (int dx = -2; dx <= 2; dx++) {
				if (dx == 0 && dz == 0) continue;
				int sx = baseX + dx * step;
				int sz = baseZ + dz * step;
				int g = heightSampler.sampleHeightQuantized(sx, sz) - 1;
				float dist = (float) Math.hypot(dx * step, dz * step);
				float score = g + dist * 0.025f;
				if (score < bestScore) {
					bestScore = score;
					bestX = sx;
					bestZ = sz;
				}
			}
		}
		return (((long) bestX) << 32) | (bestZ & 0xFFFFFFFFL);
	}

	/**
	 * Prawdziwe 2-etapowe trasowanie hydrologiczne (bez półśrodków):
	 * między każdą kolejną parą węzłów zakotwiczonych (źródła, zlewiska, portale, ujścia) prowadzi
	 * pełny 8-spójny algorytm A* po RZECZYWISTYM terenie 3D (krok {@code 4 b} Vanilla / {@code 8 b} Lithosphere)
	 * w korytarzu wokół osi zgrubnej, upraszcza schodki kraty bez ścinania zakrętów przez wzgórza
	 * ({@link RiverGeometry#simplifyTerrainSafe}), a następnie przelicza wklęsły profil równowagi FastScape 1D
	 * bezpośrednio na rzeczywistej rzeźbie 3D dna doliny.
	 */
	private static SubdividedCurve routeReachAlongReal3DValley(
			float[] cx, float[] cz, float[] cW, float[] cQ, float[] cS,
			boolean[] cPin, boolean[] cOcean, int cn,
			int oceanWaterY, boolean isLitho, FastHeightSampler heightSampler
	) {
		if (cn < 2) {
			return subdivideAndSnapToValley(cx, cz, cW, cQ, cS, cPin, cOcean, cn, oceanWaterY, isLitho ? 44.0f : 32.0f, 8, heightSampler);
		}
		int fineShift = isLitho ? 3 : 2; // 8 b (Lithosphere) / 4 b (Vanilla)
		int fineStep = 1 << fineShift;
		float corridorR = isLitho ? 52.0f : 36.0f;

		int cap = cn * 8 + 16;
		float[] rx = new float[cap];
		float[] rz = new float[cap];
		float[] rw = new float[cap];
		float[] rq = new float[cap];
		float[] rs = new float[cap];
		boolean[] rPin = new boolean[cap];
		boolean[] rOcean = new boolean[cap];
		int rLen = 0;

		int spanStart = 0;
		for (int i = 1; i < cn; i++) {
			if (!cPin[i] && i < cn - 1) {
				continue;
			}
			int spanEnd = i;
			SpanTrace traced = routeSpanAStar3D(
					cx, cz, cW, cQ, cS, cOcean, spanStart, spanEnd,
					oceanWaterY, fineShift, fineStep, corridorR, isLitho, heightSampler
			);
			int startK = (rLen == 0) ? 0 : 1;
			for (int k = startK; k < traced.len; k++) {
				if (rLen == rx.length) {
					int nCap = rx.length << 1;
					rx = Arrays.copyOf(rx, nCap);
					rz = Arrays.copyOf(rz, nCap);
					rw = Arrays.copyOf(rw, nCap);
					rq = Arrays.copyOf(rq, nCap);
					rs = Arrays.copyOf(rs, nCap);
					rPin = Arrays.copyOf(rPin, nCap);
					rOcean = Arrays.copyOf(rOcean, nCap);
				}
				rx[rLen] = traced.x[k];
				rz[rLen] = traced.z[k];
				rw[rLen] = traced.w[k];
				rq[rLen] = traced.q[k];
				rs[rLen] = traced.s[k];
				rPin[rLen] = (k == 0 && cPin[spanStart]) || (k == traced.len - 1 && cPin[spanEnd]);
				rOcean[rLen] = traced.ocean[k];
				rLen++;
			}
			spanStart = spanEnd;
		}

		if (rLen < 3) {
			return subdivideAndSnapToValley(cx, cz, cW, cQ, cS, cPin, cOcean, cn, oceanWaterY, isLitho ? 44.0f : 32.0f, 8, heightSampler);
		}

		// Zagęszczenie do równego kroku ~8 b pod symulację IPS + delikatne wygładzenie bez schodzenia z dna doliny
		float targetStep = 8.0f;
		int est = rLen * 2 + 16;
		float[] x = new float[est];
		float[] z = new float[est];
		float[] wy = new float[est];
		float[] q = new float[est];
		float[] s = new float[est];
		boolean[] pin = new boolean[est];
		boolean[] ocean = new boolean[est];
		int len = 0;
		for (int i = 0; i < rLen - 1; i++) {
			float segLen = (float) Math.hypot(rx[i + 1] - rx[i], rz[i + 1] - rz[i]);
			int subs = Math.max(1, Math.round(segLen / targetStep));
			int kEnd = (i == rLen - 2) ? subs : (subs - 1);
			for (int k = 0; k <= kEnd; k++) {
				if (len == x.length) {
					int nCap = x.length << 1;
					x = Arrays.copyOf(x, nCap);
					z = Arrays.copyOf(z, nCap);
					wy = Arrays.copyOf(wy, nCap);
					q = Arrays.copyOf(q, nCap);
					s = Arrays.copyOf(s, nCap);
					pin = Arrays.copyOf(pin, nCap);
					ocean = Arrays.copyOf(ocean, nCap);
				}
				float t = (float) k / (float) subs;
				x[len] = rx[i] + (rx[i + 1] - rx[i]) * t;
				z[len] = rz[i] + (rz[i + 1] - rz[i]) * t;
				wy[len] = rw[i] + (rw[i + 1] - rw[i]) * t;
				q[len] = rq[i] + (rq[i + 1] - rq[i]) * t;
				s[len] = rs[i] + (rs[i + 1] - rs[i]) * t;
				pin[len] = (k == 0 && rPin[i]) || (k == subs && rPin[i + 1]);
				ocean[len] = (t < 0.5f) ? rOcean[i] : rOcean[i + 1];
				len++;
			}
		}

		// Delikatna relaksacja terenowo-bezpieczna + centrowanie w rzeczywistym thalwegu 3D
		RiverGeometry.relaxPolylineTerrainSafe(x, z, wy, pin, len, 2, 1, heightSampler);
		RiverGeometry.centerPolylineInValley(
				x, z, wy, null, pin, len, 2,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				heightSampler
		);

		// Ponowna 1D ewolucja FastScape bezpośrednio na RZECZYWISTYCH wysokościach 3D dna nowo wytyczonej doliny!
		double[] zProf = new double[len];
		int[] gYReal = new int[len];
		for (int i = 0; i < len; i++) {
			int gY = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
			gYReal[i] = gY;
			if (ocean[i]) {
				zProf[i] = oceanWaterY;
			} else if (pin[i]) {
				zProf[i] = Math.max((double) oceanWaterY, wy[i]);
			} else {
				zProf[i] = Math.max((double) oceanWaterY, Math.min(wy[i], gY - 1.0));
			}
			if (i > 0 && zProf[i] > zProf[i - 1]) {
				zProf[i] = zProf[i - 1];
			}
		}
		double kDt = isLitho ? 4.0 : 3.0;
		for (int iter = 0; iter < FASTSCAPE_ITERS; iter++) {
			for (int i = len - 2; i >= 1; i--) {
				if (pin[i] || ocean[i]) continue;
				double dIJ = Math.max(4.0, Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i]));
				double aPowM = Math.pow(Math.max(1.0, q[i]), FASTSCAPE_M);
				double factor = kDt * aPowM / dIJ;
				double zNew = (zProf[i] + factor * zProf[i + 1]) / (1.0 + factor);
				double terrainFloor = Math.max((double) oceanWaterY, gYReal[i] - 4.5);
				zNew = Math.max(zProf[i + 1], Math.max(terrainFloor, zNew));
				zNew = Math.min(zNew, Math.max((double) oceanWaterY, gYReal[i] - 0.5));
				zNew = Math.min(zNew, zProf[i - 1]);
				zProf[i] = Math.max((double) oceanWaterY, zNew);
			}
		}
		// Twarda weryfikacja po trasowaniu 3D: odrzuć odcinek, jeśli nadal przecina grzbiet wzgórza lub spada wodospadem z klifu!
		double maxRouteCut = isLitho ? 11.5 : 9.5;
		for (int i = 0; i < len; i++) {
			if (!ocean[i] && (gYReal[i] - zProf[i]) > maxRouteCut) {
				return new SubdividedCurve(new float[0], new float[0], new float[0], new float[0], new float[0], new boolean[0], new boolean[0], 0);
			}
			if (i > 0 && !ocean[i]) {
				double dSeg = Math.max(4.0, Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]));
				double drop = zProf[i - 1] - zProf[i];
				if (drop > Math.max(3.0, dSeg * 0.48)) {
					return new SubdividedCurve(new float[0], new float[0], new float[0], new float[0], new float[0], new boolean[0], new boolean[0], 0);
				}
			}
		}
		for (int i = 0; i < len; i++) {
			wy[i] = (float) zProf[i];
			if (i < len - 1) {
				double dIJ = Math.max(4.0, Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i]));
				s[i] = (float) Math.max(2.0e-4, (zProf[i] - zProf[i + 1]) / dIJ);
			} else {
				s[i] = i > 0 ? s[i - 1] : 2.0e-4f;
			}
		}

		return new SubdividedCurve(
				Arrays.copyOf(x, len), Arrays.copyOf(z, len),
				Arrays.copyOf(wy, len), Arrays.copyOf(q, len), Arrays.copyOf(s, len),
				Arrays.copyOf(pin, len), Arrays.copyOf(ocean, len), len
		);
	}

	private record SpanTrace(float[] x, float[] z, float[] w, float[] q, float[] s, boolean[] ocean, int len) {
	}

	/**
	 * 8-spójny algorytm A* po rzeczywistym terenie 3D ({@code 4b} Vanilla / {@code 8b} Lithosphere)
	 * w korytarzu wokół zgrubnego łańcucha między dwiema kotwicami {@code [spanStart..spanEnd]}.
	 */
	private static SpanTrace routeSpanAStar3D(
			float[] cx, float[] cz, float[] cW, float[] cQ, float[] cS, boolean[] cOcean,
			int spanStart, int spanEnd,
			int oceanWaterY, int fineShift, int fineStep, float corridorR,
			boolean isLitho, FastHeightSampler heightSampler
	) {
		int m = spanEnd - spanStart + 1;
		float spanArcLen = 0.0f;
		for (int i = spanStart; i < spanEnd; i++) {
			spanArcLen += (float) Math.hypot(cx[i + 1] - cx[i], cz[i + 1] - cz[i]);
		}
		boolean allOcean = true;
		for (int i = spanStart; i <= spanEnd; i++) {
			if (!cOcean[i]) {
				allOcean = false;
				break;
			}
		}
		if (allOcean || spanArcLen < fineStep * 2.5f) {
			return fallbackSpanTrace(cx, cz, cW, cQ, cS, cOcean, spanStart, spanEnd);
		}

		int startGx = Math.round(cx[spanStart] / fineStep);
		int startGz = Math.round(cz[spanStart] / fineStep);
		int goalGx = Math.round(cx[spanEnd] / fineStep);
		int goalGz = Math.round(cz[spanEnd] / fineStep);
		if (startGx == goalGx && startGz == goalGz) {
			return fallbackSpanTrace(cx, cz, cW, cQ, cS, cOcean, spanStart, spanEnd);
		}

		float startX = cx[spanStart];
		float startZ = cz[spanStart];
		float goalX = cx[spanEnd];
		float goalZ = cz[spanEnd];
		float corridorRSq = corridorR * corridorR;
		float endPinRadSq = (fineStep * 3.0f) * (fineStep * 3.0f);

		int maxNodes = Math.min(12000, Math.max(1600, (int) (spanArcLen * (isLitho ? 2.8f : 6.0f))));
		int initCap = Math.min(maxNodes, 2048);
		LongIntMap cellMap = new LongIntMap(initCap << 1);
		int[] nGx = new int[initCap];
		int[] nGz = new int[initCap];
		short[] nH3d = new short[initCap];
		float[] nRefW = new float[initCap];
		float[] nRefQ = new float[initCap];
		float[] nRefS = new float[initCap];
		boolean[] nRefOcean = new boolean[initCap];
		int[] nSegIdx = new int[initCap];
		float[] nG = new float[initCap];
		int[] nParent = new int[initCap];
		byte[] nInDir = new byte[initCap];
		boolean[] nClosed = new boolean[initCap];
		int nodeCount = 0;

		MinDoubleHeap heap = new MinDoubleHeap(1024);

		int sWx = startGx << fineShift;
		int sWz = startGz << fineShift;
		long startKey = (((long) startGx) << 32) | (startGz & 0xFFFFFFFFL);
		cellMap.put(startKey, 0);
		nGx[0] = startGx;
		nGz[0] = startGz;
		nH3d[0] = (short) (heightSampler.sampleHeight(sWx, sWz) - 1);
		nRefW[0] = cW[spanStart];
		nRefQ[0] = cQ[spanStart];
		nRefS[0] = cS[spanStart];
		nRefOcean[0] = cOcean[spanStart];
		nSegIdx[0] = spanStart;
		nG[0] = 0.0f;
		nParent[0] = -1;
		nInDir[0] = -1;
		nClosed[0] = false;
		nodeCount = 1;
		// Ściśle dopuszczalna heurystyka 0.88 * dist (terrainMult >= 0.88) -> gwarancja globalnego optimum przy 6-10x mniejszej liczbie węzłów!
		heap.push(0.88 * Math.hypot((goalGx - startGx) * (double) fineStep, (goalGz - startGz) * (double) fineStep), 0);

		int goalNode = -1;
		while (heap.size > 0) {
			int u = heap.popValue();
			if (nClosed[u]) continue;
			nClosed[u] = true;

			int uGx = nGx[u];
			int uGz = nGz[u];
			if (uGx == goalGx && uGz == goalGz) {
				goalNode = u;
				break;
			}
			int uH = nH3d[u];
			float uG = nG[u];
			byte prevDir = nInDir[u];
			int uSeg = nSegIdx[u];

			for (int d = 0; d < 8; d++) {
				int vGx = uGx + DX8[d];
				int vGz = uGz + DZ8[d];
				long vKey = (((long) vGx) << 32) | (vGz & 0xFFFFFFFFL);
				int v = cellMap.get(vKey);
				if (v >= 0 && nClosed[v]) continue;

				int vWx = vGx << fineShift;
				int vWz = vGz << fineShift;
				float distSqToPoly = Float.POSITIVE_INFINITY;
				float refW = cW[spanStart];
				float refQ = cQ[spanStart];
				float refS = cS[spanStart];
				boolean refOc = false;

				if (v < 0) {
					// Rzutowanie O(1) w lokalnym oknie segmentów wokół uSeg (z zapasowym pełnym skanem tylko dla ostrych pętli)
					int bestSi = uSeg;
					int winLo = Math.max(spanStart, uSeg - 3);
					int winHi = Math.min(spanEnd - 1, uSeg + 5);
					for (int si = winLo; si <= winHi; si++) {
						float ax = cx[si];
						float az = cz[si];
						float dx = cx[si + 1] - ax;
						float dz = cz[si + 1] - az;
						float lenSq = dx * dx + dz * dz;
						float t = lenSq > 1.0e-5f ? ((vWx - ax) * dx + (vWz - az) * dz) / lenSq : 0.0f;
						if (t < 0.0f) t = 0.0f;
						else if (t > 1.0f) t = 1.0f;
						float px = ax + dx * t;
						float pz = az + dz * t;
						float dSq = (vWx - px) * (vWx - px) + (vWz - pz) * (vWz - pz);
						if (dSq < distSqToPoly) {
							distSqToPoly = dSq;
							bestSi = si;
							refW = cW[si] + (cW[si + 1] - cW[si]) * t;
							refQ = cQ[si] + (cQ[si + 1] - cQ[si]) * t;
							refS = cS[si] + (cS[si + 1] - cS[si]) * t;
							refOc = (t < 0.5f) ? cOcean[si] : cOcean[si + 1];
						}
					}
					if (distSqToPoly > corridorRSq && (winLo > spanStart || winHi < spanEnd - 1)) {
						for (int si = spanStart; si < spanEnd; si++) {
							if (si >= winLo && si <= winHi) continue;
							float ax = cx[si];
							float az = cz[si];
							float dx = cx[si + 1] - ax;
							float dz = cz[si + 1] - az;
							float lenSq = dx * dx + dz * dz;
							float t = lenSq > 1.0e-5f ? ((vWx - ax) * dx + (vWz - az) * dz) / lenSq : 0.0f;
							if (t < 0.0f) t = 0.0f;
							else if (t > 1.0f) t = 1.0f;
							float px = ax + dx * t;
							float pz = az + dz * t;
							float dSq = (vWx - px) * (vWx - px) + (vWz - pz) * (vWz - pz);
							if (dSq < distSqToPoly) {
								distSqToPoly = dSq;
								bestSi = si;
								refW = cW[si] + (cW[si + 1] - cW[si]) * t;
								refQ = cQ[si] + (cQ[si + 1] - cQ[si]) * t;
								refS = cS[si] + (cS[si + 1] - cS[si]) * t;
								refOc = (t < 0.5f) ? cOcean[si] : cOcean[si + 1];
							}
						}
					}
					if (distSqToPoly > corridorRSq) {
						float dStartSq = (vWx - startX) * (vWx - startX) + (vWz - startZ) * (vWz - startZ);
						float dGoalSq = (vWx - goalX) * (vWx - goalX) + (vWz - goalZ) * (vWz - goalZ);
						if (dStartSq > endPinRadSq && dGoalSq > endPinRadSq) {
							continue;
						}
					}
					if (nodeCount >= maxNodes) {
						continue;
					}
					if (nodeCount == nGx.length) {
						int nCap = nGx.length << 1;
						nGx = Arrays.copyOf(nGx, nCap);
						nGz = Arrays.copyOf(nGz, nCap);
						nH3d = Arrays.copyOf(nH3d, nCap);
						nRefW = Arrays.copyOf(nRefW, nCap);
						nRefQ = Arrays.copyOf(nRefQ, nCap);
						nRefS = Arrays.copyOf(nRefS, nCap);
						nRefOcean = Arrays.copyOf(nRefOcean, nCap);
						nSegIdx = Arrays.copyOf(nSegIdx, nCap);
						nG = Arrays.copyOf(nG, nCap);
						nParent = Arrays.copyOf(nParent, nCap);
						nInDir = Arrays.copyOf(nInDir, nCap);
						nClosed = Arrays.copyOf(nClosed, nCap);
					}
					v = nodeCount++;
					cellMap.put(vKey, v);
					nGx[v] = vGx;
					nGz[v] = vGz;
					nH3d[v] = (short) (heightSampler.sampleHeight(vWx, vWz) - 1);
					nRefW[v] = refW;
					nRefQ[v] = refQ;
					nRefS[v] = refS;
					nRefOcean[v] = refOc;
					nSegIdx[v] = bestSi;
					nG[v] = Float.POSITIVE_INFINITY;
					nParent[v] = -1;
					nInDir[v] = -1;
					nClosed[v] = false;
				} else {
					refW = nRefW[v];
					refOc = nRefOcean[v];
					distSqToPoly = 0.0f;
				}

				double stepDist = fineStep * STEP_DIST8[d];
				int vH = nH3d[v];
				float over = vH - refW;
				// Twardy zakaz przebijania wysokich grzbietów (>11 b nad profilem doliny) — A* musi obejść wzgórze doliną!
				if (!refOc && over > 11.0f) {
					float dStartSq = (vWx - startX) * (vWx - startX) + (vWz - startZ) * (vWz - startZ);
					float dGoalSq = (vWx - goalX) * (vWx - goalX) + (vWz - goalZ) * (vWz - goalZ);
					if (dStartSq > endPinRadSq && dGoalSq > endPinRadSq) {
						continue;
					}
				}
				double terrainMult;
				if (refOc && vH <= oceanWaterY) {
					terrainMult = 0.88;
				} else if (over > 0.0f) {
					// Wypukła kara za cięcie wzgórz: rzeka ZAWSZE naturalnie opływa wzniesienia dnem doliny 3D!
					terrainMult = 1.0 + 1.40 * over + 0.36 * over * over;
				} else {
					// Premia za trzymanie najniższego 3D thalwegu (>= 0.88 dla ścisłej dopuszczalności A*)
					terrainMult = Math.max(0.88, 1.0 + 0.025 * over);
				}
				double uphillPen = (vH > uH && vH > refW + 1.0f) ? (vH - uH) * 0.45 : 0.0;
				// Kara za strome uskoki klifowe (unikamy wodospadów, prowadzimy łagodnym dnem doliny)
				double cliffDropPen = (uH - vH >= 4) ? (uH - vH - 3) * 2.5 : 0.0;
				double turnPen = 0.0;
				if (prevDir >= 0 && prevDir != d) {
					double dot = (DX8[prevDir] * DX8[d] + DZ8[prevDir] * DZ8[d]) / (STEP_DIST8[prevDir] * STEP_DIST8[d]);
					if (dot < 0.1) {
						turnPen = stepDist * 1.1;
					} else if (dot < 0.72) {
						turnPen = stepDist * 0.25;
					} else {
						turnPen = stepDist * 0.06;
					}
				}
				double centerPen = distSqToPoly > 0.0f ? (distSqToPoly / corridorRSq) * stepDist * 0.08 : 0.0;
				float newG = (float) (uG + stepDist * terrainMult + uphillPen + cliffDropPen + turnPen + centerPen);
				if (newG + 1.0e-4f < nG[v]) {
					nG[v] = newG;
					nParent[v] = u;
					nInDir[v] = (byte) d;
					double h = 0.88 * Math.hypot((goalGx - vGx) * (double) fineStep, (goalGz - vGz) * (double) fineStep);
					heap.push(newG + h, v);
				}
			}
		}

		if (goalNode < 0) {
			return fallbackSpanTrace(cx, cz, cW, cQ, cS, cOcean, spanStart, spanEnd);
		}

		// Odtworzenie ścieżki od goalNode do startNode
		int[] rev = new int[128];
		int revLen = 0;
		int cur = goalNode;
		while (cur >= 0) {
			if (revLen == rev.length) {
				rev = Arrays.copyOf(rev, rev.length << 1);
			}
			rev[revLen++] = cur;
			cur = nParent[cur];
		}
		if (revLen < 2) {
			return fallbackSpanTrace(cx, cz, cW, cQ, cS, cOcean, spanStart, spanEnd);
		}

		float[] tx = new float[revLen];
		float[] tz = new float[revLen];
		float[] tw = new float[revLen];
		float[] tq = new float[revLen];
		float[] ts = new float[revLen];
		boolean[] tPin = new boolean[revLen];
		boolean[] tOc = new boolean[revLen];
		for (int i = 0; i < revLen; i++) {
			int id = rev[revLen - 1 - i];
			tx[i] = nGx[id] << fineShift;
			tz[i] = nGz[id] << fineShift;
			tw[i] = nRefW[id];
			tq[i] = nRefQ[id];
			ts[i] = nRefS[id];
			tOc[i] = nRefOcean[id];
		}
		// Dokładne zakotwiczenie obu końców (co do ułamka bloku!)
		tx[0] = startX;
		tz[0] = startZ;
		tw[0] = cW[spanStart];
		tq[0] = cQ[spanStart];
		ts[0] = cS[spanStart];
		tOc[0] = cOcean[spanStart];
		tPin[0] = true;

		tx[revLen - 1] = goalX;
		tz[revLen - 1] = goalZ;
		tw[revLen - 1] = cW[spanEnd];
		tq[revLen - 1] = cQ[spanEnd];
		ts[revLen - 1] = cS[spanEnd];
		tOc[revLen - 1] = cOcean[spanEnd];
		tPin[revLen - 1] = true;

		// Zapamiętaj gęsty łuk przed uproszczeniem, by bezstratnie zinterpolować q/s/ocean po uproszczeniu
		float[] origX = Arrays.copyOf(tx, revLen);
		float[] origZ = Arrays.copyOf(tz, revLen);
		int simpLen = RiverGeometry.simplifyTerrainSafe(
				tx, tz, tw, tPin, revLen,
				isLitho ? 3.5f : 2.5f,
				isLitho ? 9.0f : 6.5f,
				heightSampler
		);
		float[] outQ = new float[simpLen];
		float[] outS = new float[simpLen];
		boolean[] outOc = new boolean[simpLen];
		int scan = 0;
		for (int i = 0; i < simpLen; i++) {
			while (scan + 1 < revLen && (Math.abs(origX[scan] - tx[i]) > 0.01f || Math.abs(origZ[scan] - tz[i]) > 0.01f)) {
				scan++;
			}
			outQ[i] = tq[scan];
			outS[i] = ts[scan];
			outOc[i] = tOc[scan];
		}
		return new SpanTrace(
				Arrays.copyOf(tx, simpLen), Arrays.copyOf(tz, simpLen),
				Arrays.copyOf(tw, simpLen), outQ, outS, outOc, simpLen
		);
	}

	private static SpanTrace fallbackSpanTrace(
			float[] cx, float[] cz, float[] cW, float[] cQ, float[] cS, boolean[] cOcean,
			int spanStart, int spanEnd
	) {
		int len = spanEnd - spanStart + 1;
		float[] tx = new float[len];
		float[] tz = new float[len];
		float[] tw = new float[len];
		float[] tq = new float[len];
		float[] ts = new float[len];
		boolean[] toc = new boolean[len];
		for (int i = 0; i < len; i++) {
			int idx = spanStart + i;
			tx[i] = cx[idx];
			tz[i] = cz[idx];
			tw[i] = cW[idx];
			tq[i] = cQ[idx];
			ts[i] = cS[idx];
			toc[i] = cOcean[idx];
		}
		return new SpanTrace(tx, tz, tw, tq, ts, toc, len);
	}

	/**
	 * Zagęszcza ścieżkę z siatki algebraicznej do kroku ~8 bloków i układa jej punkty wewnętrzne
	 * w rzeczywistym 3D dnie doliny (thalwegu), pozostawiając źródła, portale i węzły zlewisk zakotwiczone.
	 */
	private static SubdividedCurve subdivideAndSnapToValley(
			float[] cx, float[] cz, float[] cW, float[] cQ, float[] cS,
			boolean[] cPin, boolean[] cOcean, int cn,
			int oceanWaterY, float corridorHalfWidth, int corridorHalfSteps, FastHeightSampler heightSampler
	) {
		float targetStep = 8.0f;
		int est = cn * 6 + 8;
		float[] x = new float[est];
		float[] z = new float[est];
		float[] wy = new float[est];
		float[] q = new float[est];
		float[] s = new float[est];
		boolean[] pin = new boolean[est];
		boolean[] ocean = new boolean[est];
		int len = 0;

		for (int i = 0; i < cn - 1; i++) {
			float segLen = (float) Math.hypot(cx[i + 1] - cx[i], cz[i + 1] - cz[i]);
			int subs = Math.max(1, Math.round(segLen / targetStep));
			int kEnd = (i == cn - 2) ? subs : (subs - 1);
			for (int k = 0; k <= kEnd; k++) {
				if (len == x.length) {
					int nCap = x.length << 1;
					x = Arrays.copyOf(x, nCap);
					z = Arrays.copyOf(z, nCap);
					wy = Arrays.copyOf(wy, nCap);
					q = Arrays.copyOf(q, nCap);
					s = Arrays.copyOf(s, nCap);
					pin = Arrays.copyOf(pin, nCap);
					ocean = Arrays.copyOf(ocean, nCap);
				}
				float t = (float) k / (float) subs;
				x[len] = cx[i] + (cx[i + 1] - cx[i]) * t;
				z[len] = cz[i] + (cz[i + 1] - cz[i]) * t;
				wy[len] = cW[i] + (cW[i + 1] - cW[i]) * t;
				q[len] = cQ[i] + (cQ[i + 1] - cQ[i]) * t;
				s[len] = cS[i] + (cS[i + 1] - cS[i]) * t;
				pin[len] = (k == 0 && cPin[i]) || (k == subs && cPin[i + 1]);
				ocean[len] = (t < 0.5f) ? cOcean[i] : cOcean[i + 1];
				len++;
			}
		}

		// Globalne wpasowanie osi w rzeczywisty korytarz doliny 3D (Viterbi DP) + delikatne wygładzenie i dociągnięcie do thalwegu!
		RiverGeometry.snapPolylineToValleyCorridor(
				x, z, wy, pin, len, corridorHalfWidth, corridorHalfSteps, heightSampler
		);
		RiverGeometry.relaxPolylineTerrainSafe(x, z, wy, pin, len, 2, 1, heightSampler);
		RiverGeometry.centerPolylineInValley(
				x, z, wy, null, pin, len, 3,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				heightSampler
		);

		// Wyrównanie profilu lustra wody po dociągnięciu w dno doliny (ściśle nierosnące i bez wiszącej wody!)
		for (int i = 0; i < len; i++) {
			if (ocean[i]) {
				wy[i] = oceanWaterY;
				continue;
			}
			int gY = heightSampler.sampleHeight(Math.round(x[i]), Math.round(z[i])) - 1;
			if (!pin[i] && gY - 1 < wy[i]) {
				wy[i] = Math.max((float) oceanWaterY, gY - 1.0f);
			}
			if (i > 0 && wy[i] > wy[i - 1]) {
				wy[i] = wy[i - 1];
			}
			if (wy[i] < oceanWaterY) {
				wy[i] = oceanWaterY;
			}
		}

		return new SubdividedCurve(
				Arrays.copyOf(x, len), Arrays.copyOf(z, len),
				Arrays.copyOf(wy, len), Arrays.copyOf(q, len), Arrays.copyOf(s, len),
				Arrays.copyOf(pin, len), Arrays.copyOf(ocean, len), len
		);
	}

	private record Hydraulics(float[] halfWidth, float[] depth, float[] shieldsGrainD) {
	}

	/**
	 * Oblicza geometrię hydrauliczną Leopolda-Maddocka ({@code W = a Q^b, H = c Q^f, v = k Q^m}),
	 * korektę spadku równaniem Manninga oraz krytyczną średnicę ziarna Shieldsa {@code D_crit = R_h S / 0.0825}.
	 */
	private static Hydraulics evaluateHydraulics(
			float[] x, float[] z, float[] waterY, float[] qCells, float[] slopeS, boolean[] isOcean, int len,
			boolean isTrueSource, boolean endsInOcean, boolean isLitho
	) {
		float[] arc = new float[len];
		float totalArc = 0.0f;
		int firstOceanIdx = -1;
		for (int i = 0; i < len; i++) {
			if (i > 0) {
				totalArc += (float) Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
			}
			arc[i] = totalArc;
			if (isOcean[i] && firstOceanIdx < 0) {
				firstOceanIdx = i;
			}
		}

		float[] halfW = new float[len];
		float[] depth = new float[len];
		float[] shieldsD = new float[len];

		// Stałe Leopolda-Maddocka zachowujące ścisłą tożsamość a * c * k = 1 oraz b + f + m = 1
		double aCoef = isLitho ? 1.62 : 1.44;
		double cCoef = 0.72;
		double kCoef = 1.0 / (aCoef * cCoef);
		double qScale = isLitho ? 0.34 : 0.22;
		float maxHalfW = isLitho ? 14.5f : 11.5f;
		float maxDepth = isLitho ? 6.8f : 5.5f;

		for (int i = 0; i < len; i++) {
			double Q = Math.max(2.0, qCells[i] * qScale);
			double W = aCoef * Math.pow(Q, LM_B);
			double H = cCoef * Math.pow(Q, LM_F);
			double vLM = kCoef * Math.pow(Q, LM_M);

			// Lokalny spadek S wzdłuż profilu (z okna +-3 węzłów dla gładkości)
			int i0 = Math.max(0, i - 3);
			int i1 = Math.min(len - 1, i + 3);
			double ds = Math.max(6.0, arc[i1] - arc[i0]);
			double localS = Math.max(slopeS[i] * 0.5, Math.max(3.0e-4, (waterY[i0] - waterY[i1]) / ds));

			// Równanie Manninga: v_M = (1 / n_M) * R_h^(2/3) * S^(1/2)
			double rh = (W * H) / Math.max(0.5, W + 2.0 * H);
			double vManning = (1.0 / MANNING_N) * Math.pow(rh, 2.0 / 3.0) * Math.sqrt(localS);
			double velRatio = clampDouble(vManning / Math.max(0.35, vLM), 0.72, 1.48);

			// Szybszy nurt na stromym spadku zwęża koryto, wolniejszy na płaskiej nizinie poszerza
			double wEff = W / Math.pow(velRatio, 0.35);
			double hEff = H / Math.pow(velRatio, 0.15);

			float hw = (float) clampDouble(wEff * 0.5, 1.35, maxHalfW);
			float d = (float) clampDouble(hEff, 1.35, maxDepth);

			// Naturalne zwężenie źródliskowe WYŁĄCZNIE u prawdziwego źródła (nie na portalu kontynentalnym!)
			if (isTrueSource && arc[i] < 38.0f) {
				float headTaper = 0.30f + 0.70f * RiverGeometry.smootherstep(0.0f, 38.0f, arc[i]);
				hw = Math.max(1.1f, hw * headTaper);
				d = Math.max(1.1f, d * (0.50f + 0.50f * RiverGeometry.smootherstep(0.0f, 30.0f, arc[i])));
			}

			// Rozszerzanie estuarium przy ujściu do oceanu
			if (endsInOcean) {
				float mouthArc = firstOceanIdx >= 0 ? arc[firstOceanIdx] : totalArc;
				float distToMouth = mouthArc - arc[i];
				if (distToMouth <= 68.0f) {
					float est = 1.0f - RiverGeometry.smootherstep(-10.0f, 68.0f, distToMouth);
					hw *= (1.0f + est * 0.80f);
					d += est * 1.35f;
				}
			}

			// Kryterium Shieldsa: D_crit = R_h * S / 0.0825 [m]
			double rhEff = (2.0 * hw * d) / Math.max(0.5, 2.0 * hw + 2.0 * d);
			double dCrit = (rhEff * localS) / SHIELDS_DENOM;

			halfW[i] = hw;
			depth[i] = d;
			shieldsD[i] = (float) clampDouble(dCrit, 0.0005, 2.5);
		}

		return new Hydraulics(halfW, depth, shieldsD);
	}

	private record EvolvedResult(
			float[] x, float[] z, float[] waterY, float[] q, float[] s,
			float[] halfWidth, float[] depth, float[] shieldsGrainD,
			boolean[] pinned, boolean[] isOcean,
			List<AlgebraicReach> oxbows
	) {
	}

	/**
	 * Model migracji meandrów Ikedy-Parkera-Sawaia (Howard-Knutson):
	 * <pre>
	 *   R1(s) = Ω * κ(s) + Γ * ∫_0^∞ κ(s - ξ) e^(-α ξ) dξ / ∫_0^∞ e^(-α ξ) dξ
	 *   ∂r/∂t = E0(s) * R1(s) * N(s)
	 * </pre>
	 * z tłumieniem na ścianach doliny 3D, zakotwiczeniem zlewisk/portali oraz fizycznym odcinaniem starorzeczy
	 * przy zbliżeniu szyi meandra ({@code ||r(s1) - r(s2)|| <= W}).
	 */
	private static EvolvedResult evolveMeandersIPS(
			SubdividedCurve sub,
			Hydraulics hyd,
			int oceanWaterY,
			boolean isLitho,
			long worldSeed,
			int reachId,
			boolean allowOxbowCutoff,
			FastHeightSampler heightSampler
	) {
		int n = sub.len;
		float[] x = Arrays.copyOf(sub.x, n);
		float[] z = Arrays.copyOf(sub.z, n);
		float[] wy = Arrays.copyOf(sub.waterY, n);
		float[] q = Arrays.copyOf(sub.q, n);
		float[] s = Arrays.copyOf(sub.s, n);
		float[] hw = Arrays.copyOf(hyd.halfWidth, n);
		float[] depth = Arrays.copyOf(hyd.depth, n);
		float[] shieldsD = Arrays.copyOf(hyd.shieldsGrainD, n);
		boolean[] pin = Arrays.copyOf(sub.pinned, n);
		boolean[] ocean = Arrays.copyOf(sub.isOcean, n);

		if (n < 7) {
			return new EvolvedResult(x, z, wy, q, s, hw, depth, shieldsD, pin, ocean, List.of());
		}

		// Odległość wzdłuż łuku do najbliższego zakotwiczonego punktu (źródła, zlewiska, portalu lub oceanu)
		float[] arc = new float[n];
		for (int i = 1; i < n; i++) {
			arc[i] = arc[i - 1] + (float) Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
		}
		float[] distToPin = new float[n];
		Arrays.fill(distToPin, Float.POSITIVE_INFINITY);
		float lastPinArc = Float.NEGATIVE_INFINITY;
		for (int i = 0; i < n; i++) {
			if (pin[i] || ocean[i]) lastPinArc = arc[i];
			if (lastPinArc > Float.NEGATIVE_INFINITY) {
				distToPin[i] = Math.min(distToPin[i], arc[i] - lastPinArc);
			}
		}
		float nextPinArc = Float.POSITIVE_INFINITY;
		for (int i = n - 1; i >= 0; i--) {
			if (pin[i] || ocean[i]) nextPinArc = arc[i];
			if (nextPinArc < Float.POSITIVE_INFINITY) {
				distToPin[i] = Math.min(distToPin[i], nextPinArc - arc[i]);
			}
		}

		// Subtelne deterministyczne przełamanie symetrii na prostych odcinkach (inicjuje niestabilność hydrodynamiczną IPS!)
		for (int i = 1; i < n - 1; i++) {
			if (pin[i] || ocean[i] || distToPin[i] < 12.0f) continue;
			float tx = x[i + 1] - x[i - 1];
			float tz = z[i + 1] - z[i - 1];
			float tLen = (float) Math.hypot(tx, tz);
			if (tLen < 1.0e-3f) continue;
			float nx = -tz / tLen;
			float nz = tx / tLen;
			int curG = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
			float flatMask = 1.0f - RiverGeometry.smootherstep(1.5f, 5.0f, curG - wy[i]);
			if (flatMask <= 0.05f) continue;
			float wavelength = Math.max(48.0f, hw[i] * 18.0f);
			float seedWave = RiverGeometry.worldSpaceMeanderWave(x[i], z[i], wavelength, worldSeed);
			float pinFade = RiverGeometry.smootherstep(10.0f, 34.0f, distToPin[i]);
			float amp = Math.min(2.6f, 0.75f + hw[i] * 0.22f) * pinFade * flatMask;
			float cx = x[i] + nx * seedWave * amp;
			float cz = z[i] + nz * seedWave * amp;
			int candG = heightSampler.sampleHeightQuantized(Math.round(cx), Math.round(cz)) - 1;
			if (candG <= wy[i] + 2.5f) {
				x[i] = cx;
				z[i] = cz;
			}
		}

		// Iteracyjna ewolucja Ikedy-Parkera-Sawaia (IPS / Howard-Knutson)
		double[] kappa = new double[n];
		float[] normX = new float[n];
		float[] normZ = new float[n];
		float[] dispX = new float[n];
		float[] dispZ = new float[n];
		float[] cachedValleyOpenness = new float[n];
		int[] stepCurG = new int[n];

		for (int step = 0; step < IPS_STEPS; step++) {
			boolean refreshOpenness = (step % 3 == 0);
			// 1. Wektor styczny T, normalny N oraz krzywizna Freneta-Serreta κ(s) = (x'y'' - y'x'') / (x'^2 + y'^2)^(3/2)
			kappa[0] = 0.0;
			kappa[n - 1] = 0.0;
			for (int i = 1; i < n - 1; i++) {
				double ds1 = Math.max(1.0, Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]));
				double ds2 = Math.max(1.0, Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i]));
				double dsMean = 0.5 * (ds1 + ds2);
				double xp = (x[i + 1] - x[i - 1]) / (ds1 + ds2);
				double zp = (z[i + 1] - z[i - 1]) / (ds1 + ds2);
				double xpp = ((x[i + 1] - x[i]) / ds2 - (x[i] - x[i - 1]) / ds1) / dsMean;
				double zpp = ((z[i + 1] - z[i]) / ds2 - (z[i] - z[i - 1]) / ds1) / dsMean;
				double denom = Math.pow(xp * xp + zp * zp, 1.5);
				double k = denom > 1.0e-6 ? (xp * zpp - zp * xpp) / denom : 0.0;
				kappa[i] = clampDouble(k, -0.09, 0.09);

				double tLen = Math.hypot(xp, zp);
				if (tLen > 1.0e-5) {
					normX[i] = (float) (-zp / tLen);
					normZ[i] = (float) (xp / tLen);
				} else {
					normX[i] = 0.0f;
					normZ[i] = 0.0f;
				}
			}

			// 2. Splot wykładniczy w górę rzeki G(ξ) = e^(-α ξ) w czasie O(n) + prędkość migracji R1(s) = Ω κ + Γ I(s)
			double conv = 0.0;
			double weightSum = 0.0;
			for (int i = 1; i < n - 1; i++) {
				double ds = Math.max(1.0, Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]));
				// Stała zaniku α ~ 2 C_f / H: szersze i głębsze rzeki mają dłuższą bezwładność nurtu (dłuższe fale meandrów!)
				double alpha = 0.14 / Math.max(1.2, depth[i] * 0.85 + hw[i] * 0.18);
				double decay = Math.exp(-alpha * ds);
				conv = conv * decay + kappa[i] * (1.0 - decay);
				weightSum = weightSum * decay + (1.0 - decay);
				double avgUpstreamK = weightSum > 1.0e-6 ? (conv / weightSum) : kappa[i];

				if (pin[i] || ocean[i] || distToPin[i] < 10.0f) {
					dispX[i] = 0.0f;
					dispZ[i] = 0.0f;
					continue;
				}

				double r1 = IPS_OMEGA * kappa[i] + IPS_GAMMA * avgUpstreamK;

				// Otwartość doliny 3D (odświeżana co 3 kroki — węzeł przesuwa się o <=1.6 b/krok przy sondzie >=12 b)
				if (refreshOpenness) {
					float flankProbe = hw[i] + 9.0f;
					int gLeft = heightSampler.sampleHeightQuantized(
							Math.round(x[i] + normX[i] * flankProbe), Math.round(z[i] + normZ[i] * flankProbe)
					) - 1;
					int gRight = heightSampler.sampleHeightQuantized(
							Math.round(x[i] - normX[i] * flankProbe), Math.round(z[i] - normZ[i] * flankProbe)
					) - 1;
					float minFlankOver = Math.max(0.0f, Math.min(gLeft, gRight) - wy[i]);
					float maxFlankOver = Math.max(0.0f, Math.max(gLeft, gRight) - wy[i]);
					cachedValleyOpenness[i] = 1.0f - RiverGeometry.smootherstep(2.0f, 8.0f, 0.45f * minFlankOver + 0.55f * maxFlankOver);
				}
				float valleyOpenness = cachedValleyOpenness[i];

				// Modulacja podatności brzegów E0(s): płaskie szerokie doliny migrują swobodnie, strome/pagórkowate trzymają teren
				float slopeMask = 1.0f - RiverGeometry.smootherstep(0.004f, 0.045f, s[i]);
				float alluvialE0 = (0.12f + 0.88f * slopeMask) * (0.18f + 0.82f * valleyOpenness);
				float pinMask = RiverGeometry.smootherstep(10.0f, 36.0f, distToPin[i]);
				double stepScale = (isLitho ? 28.0 : 22.0) * alluvialE0 * pinMask;
				double shift = clampDouble(r1 * stepScale, -1.6, 1.6);

				// Zabezpieczenie ścianą doliny 3D: meandry odbijają się od stromych zboczy zamiast wspinać na wzgórza!
				float candX = x[i] + normX[i] * (float) shift;
				float candZ = z[i] + normZ[i] * (float) shift;
				int curG = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
				stepCurG[i] = curG;
				int candG = heightSampler.sampleHeightQuantized(Math.round(candX), Math.round(candZ)) - 1;
				if (candG > curG) {
					float wallExcess = candG - (wy[i] + 1.0f);
					if (wallExcess > 0.0f) {
						float wallDamp = 1.0f - RiverGeometry.smootherstep(0.0f, 2.5f, wallExcess);
						shift *= wallDamp;
					}
				}
				dispX[i] = normX[i] * (float) shift;
				dispZ[i] = normZ[i] * (float) shift;
			}

			// 3. Zastosowanie kroku ewolucji + bezpieczna terenowo stabilizacja tangencjalna (nie wyciąga nurtu na zbocza!)
			for (int i = 1; i < n - 1; i++) {
				if (pin[i] || ocean[i]) continue;
				float nx = x[i] + dispX[i];
				float nz = z[i] + dispZ[i];
				// Łagodna dyfuzja pozycyjna 0.14 utrzymuje gładkość C^2 między sąsiednimi węzłami
				float midX = 0.5f * (x[i - 1] + x[i + 1]);
				float midZ = 0.5f * (z[i - 1] + z[i + 1]);
				float bx = nx * 0.86f + midX * 0.14f;
				float bz = nz * 0.86f + midZ * 0.14f;
				int curG = (distToPin[i] < 10.0f)
						? (heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1)
						: stepCurG[i];
				int blendG = heightSampler.sampleHeightQuantized(Math.round(bx), Math.round(bz)) - 1;
				if (blendG <= curG + 1 || blendG <= wy[i] + 2.5f) {
					x[i] = bx;
					z[i] = bz;
				} else {
					int rawG = heightSampler.sampleHeightQuantized(Math.round(nx), Math.round(nz)) - 1;
					if (rawG <= curG + 1 || rawG <= wy[i] + 2.5f) {
						x[i] = nx;
						z[i] = nz;
					}
				}
			}
		}

		// 4. Wykrywanie i fizyczne odcinanie szyi meandrów (Neck Cutoff -> Starorzecze / Oxbow Lake, wzór 5.3!)
		List<AlgebraicReach> oxbows = null;
		if (allowOxbowCutoff && n >= 20) {
			float[] curArc = new float[n];
			for (int i = 1; i < n; i++) {
				curArc[i] = curArc[i - 1] + (float) Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
			}

			boolean[] removed = new boolean[n];
			int i = 2;
			while (i < n - 12) {
				if (removed[i] || pin[i] || ocean[i]) {
					i++;
					continue;
				}
				float wChan = Math.max(4.0f, hw[i] * 2.0f);
				float minLoopArc = Math.max(52.0f, wChan * 5.0f);
				float cutoffDist = Math.max(8.5f, wChan * 1.20f);
				int cutJ = -1;

				for (int j = i + 8; j < n - 2; j++) {
					if (pin[j] || ocean[j]) {
						// Nie odcinamy pętli zawierającej zlewisko lub portal graniczny!
						break;
					}
					if (curArc[j] - curArc[i] < minLoopArc) continue;
					if (curArc[j] - curArc[i] > 260.0f) break;
					float d = (float) Math.hypot(x[j] - x[i], z[j] - z[i]);
					if (d <= cutoffDist) {
						cutJ = j;
						break;
					}
				}

				if (cutJ > 0) {
					// Wyodrębnij odłączoną pętlę jako naturalne starorzecze (z lekkim cofnięciem 2 węzłów od szyi)
					int oxStart = i + 2;
					int oxEnd = cutJ - 2;
					int oxLen = oxEnd - oxStart + 1;
					if (oxLen >= 5) {
						float oxWaterY = Math.max((float) oceanWaterY, Math.min(wy[i], wy[cutJ]));
						float[] oxX = new float[oxLen];
						float[] oxZ = new float[oxLen];
						float[] oxW = new float[oxLen];
						float[] oxQ = new float[oxLen];
						float[] oxS = new float[oxLen];
						float[] oxHw = new float[oxLen];
						float[] oxD = new float[oxLen];
						float[] oxSh = new float[oxLen];
						boolean[] oxPin = new boolean[oxLen];
						boolean[] oxOc = new boolean[oxLen];
						for (int k = 0; k < oxLen; k++) {
							int src = oxStart + k;
							float endFade = RiverGeometry.smootherstep(0.0f, 2.0f, k)
									* RiverGeometry.smootherstep(0.0f, 2.0f, (oxLen - 1) - k);
							oxX[k] = x[src];
							oxZ[k] = z[src];
							oxW[k] = oxWaterY;
							oxQ[k] = q[src] * 0.35f;
							oxS[k] = 0.0002f;
							oxHw[k] = Math.max(1.4f, hw[src] * (0.45f + 0.45f * endFade));
							oxD[k] = Math.max(1.2f, Math.min(2.8f, depth[src] * (0.45f + 0.35f * endFade)));
							oxSh[k] = 0.0008f; // drobny muł/glina w stojącym starorzeczu
							oxPin[k] = (k == 0 || k == oxLen - 1);
							oxOc[k] = false;
						}
						if (oxbows == null) oxbows = new ArrayList<>(2);
						oxbows.add(new AlgebraicReach(
								reachId ^ (i * 0x9E3779B9), 1, 1,
								true, false, false, true,
								q[i] * 0.35f,
								oxX, oxZ, oxW, oxQ, oxS, oxHw, oxD, oxSh, oxPin, oxOc
						));
					}
					for (int k = i + 1; k < cutJ; k++) {
						removed[k] = true;
					}
					i = cutJ + 1;
				} else {
					i++;
				}
			}

			// Kompresja aktywnej osi po ewentualnym odcięciu szyi meandra
			int kept = 0;
			for (int k = 0; k < n; k++) {
				if (!removed[k]) kept++;
			}
			if (kept < n && kept >= 4) {
				float[] nx = new float[kept];
				float[] nz = new float[kept];
				float[] nwy = new float[kept];
				float[] nq = new float[kept];
				float[] ns = new float[kept];
				float[] nhw = new float[kept];
				float[] nd = new float[kept];
				float[] nsh = new float[kept];
				boolean[] npin = new boolean[kept];
				boolean[] noc = new boolean[kept];
				int wIdx = 0;
				for (int k = 0; k < n; k++) {
					if (removed[k]) continue;
					nx[wIdx] = x[k];
					nz[wIdx] = z[k];
					nwy[wIdx] = wy[k];
					nq[wIdx] = q[k];
					ns[wIdx] = s[k];
					nhw[wIdx] = hw[k];
					nd[wIdx] = depth[k];
					nsh[wIdx] = shieldsD[k];
					npin[wIdx] = pin[k];
					noc[wIdx] = ocean[k];
					wIdx++;
				}
				x = nx;
				z = nz;
				wy = nwy;
				q = nq;
				s = ns;
				hw = nhw;
				depth = nd;
				shieldsD = nsh;
				pin = npin;
				ocean = noc;
				n = kept;
			}
		}

		// Delikatne finalne osadzenie zmeandrowanej osi w najniższej rzeźbie dna doliny 3D
		RiverGeometry.centerPolylineInValley(
				x, z, wy, hw, pin, n, 2,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				Integer.MIN_VALUE, Integer.MAX_VALUE,
				heightSampler
		);

		// Finalna korekta profilu wody po ewolucji IPS (ściśle nierosnąca i nigdy powyżej terenu na meandrze!)
		for (int i = 0; i < n; i++) {
			if (ocean[i]) {
				wy[i] = oceanWaterY;
				continue;
			}
			int gY = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
			if (!pin[i] && gY - 1 < wy[i]) {
				wy[i] = Math.max((float) oceanWaterY, gY - 1.0f);
			}
			if (i > 0 && wy[i] > wy[i - 1]) {
				wy[i] = wy[i - 1];
			}
			if (wy[i] < oceanWaterY) {
				wy[i] = oceanWaterY;
			}
		}

		return new EvolvedResult(
				x, z, wy, q, s, hw, depth, shieldsD, pin, ocean,
				oxbows == null ? List.of() : oxbows
		);
	}

	/**
	 * Buduje pojedynczą algebraiczną rzekę wypływającą ŚCIŚLE z topologicznego punktu przelewu (spillover point)
	 * wskazanego jeziora {@code lake}.
	 *
	 * <p>Oś startuje kotwicą wewnątrz tafli jeziora na poziomie {@code lake.waterLevel}, przechodzi dokładnie przez
	 * siodło {@code (lake.spillX, lake.spillZ)} w kierunku {@code (lake.spillOutDx, lake.spillOutDz)}, spływa
	 * naturalną doliną aż do zlewiska z istniejącą rzeką regionalną, niższym jeziorem albo otwartym oceanem,
	 * a następnie przechodzi przez pełny silnik algebry rzek (FastScape, Leopold-Maddock, Manning, Shields, IPS).
	 */
	public static AlgebraicReach buildLakeSpilloverReach(
			AlpineTarnFeature.LakeBasinData lake,
			List<AlpineTarnFeature.LakeBasinData> targetLakes,
			RegionalRiverSystem.RegionalRiver[] megaRivers,
			SolvedDrainageNetwork net,
			FastHeightSampler heightSampler,
			BiomeResolver biomeResolver,
			long worldSeed,
			boolean isLitho,
			int seaLevel,
			int oceanWaterY
	) {
		if (lake == null || !lake.hasSpillPoint || lake.waterLevel < oceanWaterY + 2) {
			return null;
		}

		int cellShift = lake.cellShift;
		int cellSize = 1 << cellShift;
		int searchRadiusCells = isLitho ? 104 : 100;
		int side = searchRadiusCells * 2 + 1;
		int area = side * side;
		int spillCx = lake.spillX >> cellShift;
		int spillCz = lake.spillZ >> cellShift;
		int originCx = spillCx - searchRadiusCells;
		int originCz = spillCz - searchRadiusCells;

		int searchMinX = originCx << cellShift;
		int searchMaxX = ((originCx + side) << cellShift) - 1;
		int searchMinZ = originCz << cellShift;
		int searchMaxZ = ((originCz + side) << cellShift) - 1;

		// 1. Zbierz pobliskie rzeki algebraiczne Mega (cele zlewisk) oraz punkty heurystyczne A*
		List<RegionalRiverSystem.RegionalRiver> nearbyRivers = new ArrayList<>(8);
		if (megaRivers != null) {
			for (RegionalRiverSystem.RegionalRiver r : megaRivers) {
				if (r.isOxbow || r.nodeX.length < 2) continue;
				if (r.intersectsBox(searchMinX, searchMaxX, searchMinZ, searchMaxZ)) {
					nearbyRivers.add(r);
				}
			}
		}

		int maxGoals = 64;
		int[] goalCx = new int[maxGoals];
		int[] goalCz = new int[maxGoals];
		float[] goalWeight = new float[maxGoals];
		int goalCount = 0;

		for (int i = 0, n = nearbyRivers.size(); i < n && goalCount < 28; i++) {
			RegionalRiverSystem.RegionalRiver r = nearbyRivers.get(i);
			int rn = r.nodeX.length;
			int stride = Math.max(8, rn / 8);
			for (int k = 0; k < rn && goalCount < 28; k += stride) {
				if (r.waterY[k] > lake.waterLevel) continue;
				int rx = Math.round(r.nodeX[k]);
				int rz = Math.round(r.nodeZ[k]);
				if (rx < searchMinX || rx > searchMaxX || rz < searchMinZ || rz > searchMaxZ) continue;
				if (lake.containsBlock(rx, rz)) continue;
				goalCx[goalCount] = rx >> cellShift;
				goalCz[goalCount] = rz >> cellShift;
				goalWeight[goalCount] = 0.88f;
				goalCount++;
			}
		}

		if (targetLakes != null) {
			for (int i = 0, n = targetLakes.size(); i < n && goalCount < 48; i++) {
				AlpineTarnFeature.LakeBasinData other = targetLakes.get(i);
				if (other.waterLevel >= lake.waterLevel - 1) continue;
				if (other.startX == lake.startX && other.startZ == lake.startZ) continue;
				if (other.maxBlockX < searchMinX || other.minBlockX > searchMaxX
						|| other.maxBlockZ < searchMinZ || other.minBlockZ > searchMaxZ) {
					continue;
				}
				goalCx[goalCount] = ((other.minBlockX + other.maxBlockX) >> 1) >> cellShift;
				goalCz[goalCount] = ((other.minBlockZ + other.maxBlockZ) >> 1) >> cellShift;
				goalWeight[goalCount] = 0.92f;
				goalCount++;
			}
		}

		// Darmowe punkty oceanu bezpośrednio z rozwiązanej siatki Mega (zero dodatkowego próbkowania biomów!)
		if (net != null && goalCount < maxGoals) {
			int nSide = net.side;
			int netStride = Math.max(2, nSide / 24);
			for (int pz = 0; pz < nSide && goalCount < maxGoals; pz += netStride) {
				int row = pz * nSide;
				for (int px = 0; px < nSide && goalCount < maxGoals; px += netStride) {
					int idx = row + px;
					if (net.sinkType[idx] != SINK_OCEAN) continue;
					int ox = Math.round(net.cellCenterX(idx));
					int oz = Math.round(net.cellCenterZ(idx));
					if (ox < searchMinX || ox > searchMaxX || oz < searchMinZ || oz > searchMaxZ) continue;
					goalCx[goalCount] = ox >> cellShift;
					goalCz[goalCount] = oz >> cellShift;
					goalWeight[goalCount] = 1.02f;
					goalCount++;
				}
			}
		}

		// 2. Ścisłe celowane A* startujące WYŁĄCZNIE z punktu przelewu (lake.spillX, lake.spillZ)
		float[] bestCost = new float[area];
		Arrays.fill(bestCost, Float.POSITIVE_INFINITY);
		boolean[] closed = new boolean[area];
		short[] cellHeight = new short[area];
		Arrays.fill(cellHeight, Short.MIN_VALUE);
		short[] nodeWaterY = new short[area];
		short[] cutCellsUsed = new short[area];
		short[] stepsFromRim = new short[area];
		byte[] inDir = new byte[area];
		Arrays.fill(inDir, (byte) -1);
		int[] parent = new int[area];
		Arrays.fill(parent, -1);

		MinDoubleHeap heap = new MinDoubleHeap(1024);
		int spillLx = searchRadiusCells;
		int spillLz = searchRadiusCells;
		int spillIdx = spillLz * side + spillLx;
		int spillH = heightSampler.sampleHeight(lake.spillX, lake.spillZ);
		cellHeight[spillIdx] = (short) spillH;
		bestCost[spillIdx] = 0.0f;
		nodeWaterY[spillIdx] = (short) lake.waterLevel;
		cutCellsUsed[spillIdx] = 0;
		stepsFromRim[spillIdx] = 0;
		inDir[spillIdx] = -1;
		parent[spillIdx] = -1;

		float heuristicWeight = goalCount > 0 ? 0.52f : 0.0f;
		double initH = heuristicWeight > 0.0f
				? computeSpillHeuristic(spillCx, spillCz, goalCx, goalCz, goalWeight, goalCount) * heuristicWeight
				: 0.0;
		heap.push(initH, spillIdx);

		int maxExpandedNodes = isLitho ? 11000 : 9000;
		int maxPostLipCuts = 6;
		int expanded = 0;

		int targetIdx = -1;
		int targetWaterLevel = oceanWaterY;
		boolean endsInOcean = false;
		boolean endsAtConfluence = false;
		float confluenceX = 0.0f;
		float confluenceZ = 0.0f;
		AlpineTarnFeature.LakeBasinData reachedLake = null;

		while (heap.size > 0 && expanded < maxExpandedNodes) {
			int uIdx = heap.popValue();
			if (closed[uIdx]) continue;
			closed[uIdx] = true;
			float curCost = bestCost[uIdx];
			expanded++;

			int ulx = uIdx % side;
			int ulz = uIdx / side;
			int uCx = originCx + ulx;
			int uCz = originCz + ulz;
			int uBlockX = uCx << cellShift;
			int uBlockZ = uCz << cellShift;
			int uWaterY = nodeWaterY[uIdx];
			int uCuts = cutCellsUsed[uIdx];
			int uStep = stepsFromRim[uIdx];
			int uGroundY = cellHeight[uIdx] - 1;
			byte prevDir = inDir[uIdx];

			if (uStep >= 1) {
				// A. Sprawdź połączenie (zlewisko) z istniejącą rzeką algebraiczną Mega
				if (!nearbyRivers.isEmpty()) {
					float bestRivDist = Float.POSITIVE_INFINITY;
					float hitX = 0.0f;
					float hitZ = 0.0f;
					float hitY = oceanWaterY;
					for (int ri = 0, rn = nearbyRivers.size(); ri < rn; ri++) {
						RegionalRiverSystem.RegionalRiver r = nearbyRivers.get(ri);
						if (uBlockX < r.minBlockX - cellSize || uBlockX > r.maxBlockX + cellSize
								|| uBlockZ < r.minBlockZ - cellSize || uBlockZ > r.maxBlockZ + cellSize) {
							continue;
						}
						int nNodes = r.nodeX.length;
						for (int k = 0; k < nNodes; k++) {
							if (r.waterY[k] > uWaterY + 1) continue;
							float dist = (float) Math.hypot(uBlockX - r.nodeX[k], uBlockZ - r.nodeZ[k]);
							float hitTol = Math.max(cellSize * 1.20f, r.halfWidth[k] + 2.5f);
							if (dist <= hitTol && dist < bestRivDist) {
								bestRivDist = dist;
								hitX = r.nodeX[k];
								hitZ = r.nodeZ[k];
								hitY = r.waterYFloat[k];
							}
						}
					}
					if (bestRivDist < Float.POSITIVE_INFINITY) {
						targetIdx = uIdx;
						endsAtConfluence = true;
						confluenceX = hitX;
						confluenceZ = hitZ;
						targetWaterLevel = Math.max(oceanWaterY, Math.min(uWaterY, Math.round(hitY)));
						break;
					}
				}

				// B. Sprawdź wpłynięcie do niższego jeziora (kaskada jezior paternoster)
				if (targetLakes != null) {
					for (int li = 0, ln = targetLakes.size(); li < ln; li++) {
						AlpineTarnFeature.LakeBasinData other = targetLakes.get(li);
						if (other.waterLevel >= lake.waterLevel - 1 || other.waterLevel > uWaterY) continue;
						if (other.startX == lake.startX && other.startZ == lake.startZ) continue;
						if (other.containsBlock(uBlockX, uBlockZ) && uGroundY < other.waterLevel) {
							targetIdx = uIdx;
							reachedLake = other;
							targetWaterLevel = other.waterLevel;
							break;
						}
					}
					if (reachedLake != null) {
						break;
					}
				}

				// C. Sprawdź ujście do otwartego oceanu / wody poziomu morza
				int uh = cellHeight[uIdx];
				boolean openSeaWater = uh <= seaLevel
						&& !heightSampler.isSolid(uBlockX, oceanWaterY, uBlockZ)
						&& !heightSampler.isSolid(uBlockX, oceanWaterY - 1, uBlockZ);
				if (openSeaWater) {
					Holder<Biome> uBiome = biomeResolver.getNoiseBiome(uBlockX >> 2, seaLevel >> 2, uBlockZ >> 2);
					boolean isOcean = uBiome.is(BiomeTags.IS_OCEAN) || uBiome.is(BiomeTags.IS_DEEP_OCEAN);
					boolean isVanillaRiver = uBiome.is(Biomes.RIVER) || uBiome.is(Biomes.FROZEN_RIVER);
					if (isOcean || isVanillaRiver || !heightSampler.isSolid(uBlockX, oceanWaterY - 2, uBlockZ)) {
						targetIdx = uIdx;
						endsInOcean = true;
						targetWaterLevel = oceanWaterY;
						break;
					}
				}
			}

			for (int d = 0; d < 8; d++) {
				int nlx = ulx + DX8[d];
				int nlz = ulz + DZ8[d];
				if (nlx < 1 || nlx >= side - 1 || nlz < 1 || nlz >= side - 1) continue;

				// W kroku 0 (wyjście z punktu przelewu) wymuszamy kierunek NA ZEWNĄTRZ od niecki jeziora!
				int outDot = DX8[d] * lake.spillOutDx + DZ8[d] * lake.spillOutDz;
				if (uStep == 0 && (lake.spillOutDx != 0 || lake.spillOutDz != 0) && outDot < 0) {
					continue;
				}

				int nIdx = nlz * side + nlx;
				int nCx = originCx + nlx;
				int nCz = originCz + nlz;
				int nBlockX = nCx << cellShift;
				int nBlockZ = nCz << cellShift;

				if (lake.containsBlock(nBlockX, nBlockZ)) {
					continue;
				}

				int nh = cellHeight[nIdx];
				if (nh == Short.MIN_VALUE) {
					nh = heightSampler.sampleHeight(nBlockX, nBlockZ);
					cellHeight[nIdx] = (short) nh;
				}

				int groundSurfaceY = nh - 1;
				int cut = Math.max(0, groundSurfaceY - uWaterY);
				int nextStep = uStep + 1;
				int nextCuts = uCuts;
				if (nextStep <= 2) {
					if (cut > 4) continue;
				} else {
					if (cut > 2) continue;
					if (cut > 0) {
						if (uGroundY > uWaterY || uCuts + cut > maxPostLipCuts) continue;
						nextCuts = uCuts + cut;
					}
				}

				int nextWaterY = Math.max(oceanWaterY, Math.min(uWaterY, groundSurfaceY));
				int drop = uWaterY - nextWaterY;
				// Brak wodospadów klifowych: odrzucamy strome zrzuty > 3 b na pojedynczy krok kraty
				if (drop > 3) {
					continue;
				}
				float stepCost = (float) STEP_DIST8[d];
				float turnPenalty = (prevDir >= 0 && prevDir != d) ? 0.12f : 0.0f;
				float spillAlign = (uStep == 0 && outDot > 0) ? -0.35f : 0.0f;
				float cutPenalty = 0.0f;
				if (cut > 0) {
					cutPenalty = nextStep <= 2 ? (cut * 6.0f) : (cut == 1 ? 18.0f : 52.0f);
				}
				float flatPenalty = (cut == 0 && groundSurfaceY >= uGroundY) ? 0.16f : 0.0f;
				float dropDiscount = drop > 0 ? Math.min(0.66f, drop * 0.12f) : 0.0f;
				float organicBias = (RiverGeometry.valueNoise2D(nBlockX * 0.024, nBlockZ * 0.024, worldSeed ^ 0x94D049BB133111EBL) - 0.5f) * 0.28f;
				float newCost = curCost + Math.max(0.32f, stepCost + turnPenalty + spillAlign + flatPenalty + organicBias - dropDiscount) + cutPenalty;

				if (newCost < bestCost[nIdx]) {
					bestCost[nIdx] = newCost;
					nodeWaterY[nIdx] = (short) nextWaterY;
					cutCellsUsed[nIdx] = (short) nextCuts;
					stepsFromRim[nIdx] = (short) nextStep;
					inDir[nIdx] = (byte) d;
					parent[nIdx] = uIdx;
					double h = heuristicWeight > 0.0f
							? computeSpillHeuristic(nCx, nCz, goalCx, goalCz, goalWeight, goalCount) * heuristicWeight
							: 0.0;
					heap.push(newCost + h, nIdx);
				}
			}
		}

		if (targetIdx < 0) {
			return null;
		}

		// 3. Odtworzenie ścieżki od celu do punktu przelewu + kotwica wewnętrzna w tafli jeziora
		int[] revIdx = new int[256];
		int revLen = 0;
		int cur = targetIdx;
		while (cur >= 0) {
			if (revLen == revIdx.length) {
				revIdx = Arrays.copyOf(revIdx, revIdx.length << 1);
			}
			revIdx[revLen++] = cur;
			cur = parent[cur];
		}
		if (revLen < 2) {
			return null;
		}

		boolean hasExtraEnd = endsAtConfluence || reachedLake != null;
		int rawCount = 1 + revLen + (hasExtraEnd ? 1 : 0);
		float[] cx = new float[rawCount];
		float[] cz = new float[rawCount];
		float[] cW = new float[rawCount];
		boolean[] cPin = new boolean[rawCount];
		boolean[] cOcean = new boolean[rawCount];

		// Węzeł 0: kotwica WEWNĄTRZ tafli jeziora tuż za punktem przelewu (100% ciągłości lustra wody!)
		cx[0] = lake.spillAnchorX();
		cz[0] = lake.spillAnchorZ();
		cW[0] = lake.waterLevel;
		cPin[0] = true;
		cOcean[0] = false;

		int out = 1;
		for (int i = revLen - 1; i >= 0; i--) {
			int idx = revIdx[i];
			cx[out] = (originCx + (idx % side)) << cellShift;
			cz[out] = (originCz + (idx / side)) << cellShift;
			cW[out] = (i == revLen - 1)
					? lake.waterLevel
					: ((i == 0) ? Math.min(nodeWaterY[idx], targetWaterLevel) : nodeWaterY[idx]);
			// Węzeł 1 to DOKŁADNY punkt przelewu (spillX, spillZ) — na stałe zakotwiczony!
			cPin[out] = (i == revLen - 1) || (i == 0);
			cOcean[out] = endsInOcean && (i == 0);
			out++;
		}

		if (endsAtConfluence) {
			// Węzeł końcowy: DOKŁADNY węzeł na osi rzeki głównej w miejscu zlewiska
			cx[out] = confluenceX;
			cz[out] = confluenceZ;
			cW[out] = targetWaterLevel;
			cPin[out] = true;
			cOcean[out] = false;
			out++;
		} else if (reachedLake != null) {
			// Przedłużenie 1-2 komórki w głąb niższego jeziora na jego poziomie lustra
			float prevX = cx[out - 1];
			float prevZ = cz[out - 1];
			float toX = reachedLake.startX - prevX;
			float toZ = reachedLake.startZ - prevZ;
			float toLen = (float) Math.hypot(toX, toZ);
			float extX = prevX;
			float extZ = prevZ;
			if (toLen > 1.0e-3f) {
				float[] tryDists = {Math.max(10.0f, cellSize * 1.5f), 7.0f, 4.0f};
				for (float td : tryDists) {
					float tx = prevX + (toX / toLen) * Math.min(td, toLen);
					float tz = prevZ + (toZ / toLen) * Math.min(td, toLen);
					if (reachedLake.containsBlock(Math.round(tx), Math.round(tz))) {
						extX = tx;
						extZ = tz;
						break;
					}
				}
			}
			cx[out] = extX;
			cz[out] = extZ;
			cW[out] = reachedLake.waterLevel;
			cPin[out] = true;
			cOcean[out] = false;
			out++;
		}

		// Monotoniczność profilu (bez wodospadów klifowych)
		for (int i = 1; i < out; i++) {
			if (cW[i] > cW[i - 1]) cW[i] = cW[i - 1];
			if (cW[i] < oceanWaterY) cW[i] = oceanWaterY;
		}

		// 4. Terenowo-bezpieczne upraszczanie (RDP) ścieżki A* bez ścinania zakrętów przez zbocza!
		int ctrlCount = RiverGeometry.simplifyTerrainSafe(
				cx, cz, cW, cPin, out, isLitho ? 3.5f : 2.5f, isLitho ? 9.0f : 6.5f, heightSampler
		);
		if (ctrlCount < 3) {
			return null;
		}
		cx = Arrays.copyOf(cx, ctrlCount);
		cz = Arrays.copyOf(cz, ctrlCount);
		cW = Arrays.copyOf(cW, ctrlCount);
		cPin = Arrays.copyOf(cPin, ctrlCount);
		cOcean = new boolean[ctrlCount];
		if (endsInOcean) {
			cOcean[ctrlCount - 1] = true;
		}

		// 5. Fizyczny przepływ Q z powierzchni zlewni jeziora + niejawny profil równowagi FastScape 1D
		double lakeAreaBlocks = (double) lake.basinCellCount * (cellSize * cellSize);
		float baseQ = (float) clampDouble(
				Math.sqrt(Math.max(256.0, lakeAreaBlocks)) * (isLitho ? 0.42 : 0.55),
				16.0,
				isLitho ? 180.0 : 130.0
		);
		float[] cQ = new float[ctrlCount];
		float[] cS = new float[ctrlCount];
		double[] zProf = new double[ctrlCount];
		int[] gYCtrl = new int[ctrlCount];
		float arcAcc = 0.0f;
		for (int i = 0; i < ctrlCount; i++) {
			if (i > 0) {
				arcAcc += (float) Math.hypot(cx[i] - cx[i - 1], cz[i] - cz[i - 1]);
			}
			float qLocal = baseQ + arcAcc * (isLitho ? 0.14f : 0.12f);
			cQ[i] = qLocal;
			zProf[i] = cW[i];
			gYCtrl[i] = heightSampler.sampleHeight(Math.round(cx[i]), Math.round(cz[i])) - 1;
		}

		// FastScape (Braun & Willett 2013) z zachowaniem punktu przelewu i ograniczeniem wcięcia <= 4 b poniżej terenu
		double kDt = isLitho ? 4.0 : 3.0;
		for (int iter = 0; iter < FASTSCAPE_ITERS; iter++) {
			for (int i = ctrlCount - 2; i >= 2; i--) {
				if (cPin[i] || cOcean[i]) continue;
				double dIJ = Math.max(4.0, Math.hypot(cx[i + 1] - cx[i], cz[i + 1] - cz[i]));
				double aPowM = Math.pow(Math.max(1.0, cQ[i]), FASTSCAPE_M);
				double factor = kDt * aPowM / dIJ;
				double zNew = (zProf[i] + factor * zProf[i + 1]) / (1.0 + factor);
				double terrainFloor = Math.max((double) oceanWaterY, gYCtrl[i] - 4.0);
				zNew = Math.max(zProf[i + 1], Math.max(terrainFloor, zNew));
				zNew = Math.min(zNew, Math.max((double) oceanWaterY, gYCtrl[i] - 0.5));
				zNew = Math.min(zNew, zProf[i - 1]);
				zProf[i] = Math.max((double) oceanWaterY, zNew);
			}
		}
		for (int i = 0; i < ctrlCount; i++) {
			cW[i] = (float) zProf[i];
			if (i < ctrlCount - 1) {
				double dIJ = Math.max(4.0, Math.hypot(cx[i + 1] - cx[i], cz[i + 1] - cz[i]));
				cS[i] = (float) Math.max(2.0e-4, (zProf[i] - zProf[i + 1]) / dIJ);
			} else {
				cS[i] = i > 0 ? cS[i - 1] : 2.0e-4f;
			}
		}

		// 6. Zagęszczenie do ~8 b + dociągnięcie w dno doliny 3D (kotwica jeziora i spillover point są 100% nieruchome!)
		SubdividedCurve sub = subdivideAndSnapToValley(
				cx, cz, cW, cQ, cS, cPin, cOcean, ctrlCount, oceanWaterY, isLitho ? 20.0f : 14.0f, 5, heightSampler
		);
		if (sub.len < 3) {
			return null;
		}
		// Gwarancja, że odcinek od kotwicy w jeziorze po dokładny punkt przelewu ma idealnie płaskie lustro = lake.waterLevel
		sub.waterY[0] = lake.waterLevel;
		sub.pinned[0] = true;
		if (sub.len > 1) {
			sub.waterY[1] = lake.waterLevel;
			sub.pinned[1] = true;
		}

		// 7. Hydraulika Leopolda-Maddocka, Manninga i Shieldsa (bez zwężania u źródła — rzeka wypływa pełnym nurtem z jeziora!)
		Hydraulics hyd = evaluateHydraulics(
				sub.x, sub.z, sub.waterY, sub.q, sub.s, sub.isOcean, sub.len,
				false, endsInOcean, isLitho
		);
		// Delikatne lejkowate otwarcie ujścia na samym styku z taflą jeziora (węzeł 0)
		hyd.halfWidth[0] = Math.min(isLitho ? 14.5f : 11.5f, hyd.halfWidth[0] + 0.45f);

		// 8. Ewolucja meandrów IPS (wygaszana przy zakotwiczonym punkcie przelewu, wodospadach i zlewisku)
		int reachId = (lake.startX * 73428767) ^ (lake.startZ * 912931) ^ 0x4C414B45;
		EvolvedResult evolved = evolveMeandersIPS(
				sub, hyd, oceanWaterY, isLitho, worldSeed, reachId, false, heightSampler
		);

		float peakQ = evolved.q[evolved.q.length - 1];
		int strahlerOrd = baseQ >= 70.0f ? 2 : 1;
		int shreveMag = Math.max(1, Math.round(baseQ / 20.0f));
		return new AlgebraicReach(
				reachId, strahlerOrd, shreveMag,
				false, endsInOcean, endsAtConfluence, false,
				true, lake.startX, lake.startZ,
				peakQ,
				evolved.x, evolved.z, evolved.waterY, evolved.q, evolved.s,
				evolved.halfWidth, evolved.depth, evolved.shieldsGrainD,
				evolved.pinned, evolved.isOcean
		);
	}

	private static float computeSpillHeuristic(
			int cx, int cz,
			int[] goalCx, int[] goalCz, float[] goalWeight, int goalCount
	) {
		float best = Float.POSITIVE_INFINITY;
		for (int i = 0; i < goalCount; i++) {
			float d = (float) Math.hypot(cx - goalCx[i], cz - goalCz[i]) * goalWeight[i];
			if (d < best) {
				best = d;
			}
		}
		return best < Float.POSITIVE_INFINITY ? best : 0.0f;
	}

	/**
	 * Wylicza empiryczny współczynnik bifurkacji Hortona {@code R_B = N_ω / N_{ω+1}} dla diagnostyki sieci.
	 */
	private static float computeHortonRb(boolean[] active, int[] flowTo, int[] strahler, int maxOrder) {
		if (maxOrder < 2) {
			return 0.0f;
		}
		int[] streamCounts = new int[maxOrder + 1];
		for (int i = 0; i < active.length; i++) {
			if (!active[i]) continue;
			int w = strahler[i];
			if (w <= 0 || w > maxOrder) continue;
			int j = flowTo[i];
			// Koniec segmentu danego rzędu Strahlera następuje, gdy odbiorca ma wyższy rząd lub jest korzeniem
			if (j < 0 || !active[j] || strahler[j] != w) {
				streamCounts[w]++;
			}
		}
		double sumRatio = 0.0;
		int pairs = 0;
		for (int w = 1; w < maxOrder; w++) {
			if (streamCounts[w + 1] > 0 && streamCounts[w] > 0) {
				sumRatio += (double) streamCounts[w] / (double) streamCounts[w + 1];
				pairs++;
			}
		}
		return pairs > 0 ? (float) (sumRatio / pairs) : 0.0f;
	}

	private static double distCells(int x0, int z0, int x1, int z1) {
		int dx = Math.abs(x1 - x0);
		int dz = Math.abs(z1 - z0);
		return (dx != 0 && dz != 0) ? Math.sqrt(2.0) : 1.0;
	}

	private static int clampInt(int v, int lo, int hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}

	private static double clampDouble(double v, double lo, double hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}

	/** Lekki kopiec binarny typu min-heap dla podwójnej precyzji Priority-Flood (bez alokacji). */
	private static final class MinDoubleHeap {
		double[] keys;
		int[] vals;
		int size;

		MinDoubleHeap(int capacity) {
			this.keys = new double[capacity];
			this.vals = new int[capacity];
		}

		void push(double key, int val) {
			int i = size++;
			if (i == keys.length) {
				keys = Arrays.copyOf(keys, keys.length << 1);
				vals = Arrays.copyOf(vals, vals.length << 1);
			}
			while (i > 0) {
				int p = (i - 1) >>> 1;
				if (keys[p] <= key) break;
				keys[i] = keys[p];
				vals[i] = vals[p];
				i = p;
			}
			keys[i] = key;
			vals[i] = val;
		}

		double peekKey() {
			return keys[0];
		}

		int popValue() {
			int res = vals[0];
			int n = --size;
			if (n > 0) {
				double k = keys[n];
				int v = vals[n];
				int i = 0;
				int half = n >>> 1;
				while (i < half) {
					int c = (i << 1) + 1;
					int r = c + 1;
					if (r < n && keys[r] < keys[c]) {
						c = r;
					}
					if (k <= keys[c]) break;
					keys[i] = keys[c];
					vals[i] = vals[c];
					i = c;
				}
				keys[i] = k;
				vals[i] = v;
			}
			return res;
		}
	}

	/** Lekka prymitywna tablica haszująca long -> int (open addressing, zero boxingu) dla 3D dolinowego A*. */
	private static final class LongIntMap {
		private static final long EMPTY = Long.MIN_VALUE;
		private long[] keys;
		private int[] vals;
		private int mask;
		private int size;
		private int resizeAt;

		LongIntMap(int minCapacity) {
			int cap = 16;
			while (cap < minCapacity) cap <<= 1;
			this.keys = new long[cap];
			this.vals = new int[cap];
			Arrays.fill(this.keys, EMPTY);
			this.mask = cap - 1;
			this.resizeAt = (int) (cap * 0.65f);
		}

		int get(long key) {
			int slot = mix(key) & mask;
			while (true) {
				long k = keys[slot];
				if (k == key) return vals[slot];
				if (k == EMPTY) return -1;
				slot = (slot + 1) & mask;
			}
		}

		void put(long key, int val) {
			if (size >= resizeAt) {
				rehash(keys.length << 1);
			}
			int slot = mix(key) & mask;
			while (true) {
				long k = keys[slot];
				if (k == EMPTY) {
					keys[slot] = key;
					vals[slot] = val;
					size++;
					return;
				}
				if (k == key) {
					vals[slot] = val;
					return;
				}
				slot = (slot + 1) & mask;
			}
		}

		private void rehash(int newCap) {
			long[] oldKeys = keys;
			int[] oldVals = vals;
			keys = new long[newCap];
			vals = new int[newCap];
			Arrays.fill(keys, EMPTY);
			mask = newCap - 1;
			resizeAt = (int) (newCap * 0.65f);
			for (int i = 0; i < oldKeys.length; i++) {
				long k = oldKeys[i];
				if (k != EMPTY) {
					int slot = mix(k) & mask;
					while (keys[slot] != EMPTY) {
						slot = (slot + 1) & mask;
					}
					keys[slot] = k;
					vals[slot] = oldVals[i];
				}
			}
		}

		private static int mix(long z) {
			z ^= (z >>> 33);
			z *= 0xff51afd7ed558ccdL;
			z ^= (z >>> 33);
			return (int) z;
		}
	}
}
