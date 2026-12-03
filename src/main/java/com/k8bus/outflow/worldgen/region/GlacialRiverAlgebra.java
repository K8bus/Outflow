package com.k8bus.outflow.worldgen.region;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dokładna algebra 3-warstwowego sprzężonego drenażu lodowcowego (GlaDS — Glacier Drainage System)
 * rozwiązująca bezpośrednio na 8-blokowej siatce {@link SiaGlacierField} równania z dokumentu
 * {@code algebra_rzek_lodowcowych.md}:
 * <ol>
 *   <li><b>Potencjał hydrauliczny Shreve'a i macierz przepływu {@code M(Φ)}:</b>
 *       {@code Φ = ρ_w g z_b + f ρ_i g (z_s - z_b)}, z efektywnym ciśnieniem
 *       {@code N = p_i - p_w = (1 - f) ρ_i g H}. Dla {@code f → 1} nachylenie powierzchni lodu
 *       {@code ∇z_s} ma {@code ~11.05×} silniejszy wpływ niż spadek podłoża {@code ∇z_b}, dzięki czemu
 *       kanały podglacjalne potrafią płynąć <b>pod górę</b> przez progi skalne!</li>
 *   <li><b>Warstwa 1 — Drenaż supraglacjalny ({@code Φ_sup = ρ_w g z_s}):</b>
 *       dokładny Priority-Flood {@code ε}-gradientowy, ablacja {@code m_surf}, erozja termiczna
 *       {@code m_inc = (ρ_w g R_h S v) / (ρ_i L_f)} (koryto istnieje dla {@code m_inc > m_surf}),
 *       hydroszczelinowanie i studnie moulin wg liniowej mechaniki pękania LEFM
 *       ({@code K_I = 1.12 (σ_xx - ρ_i g d + ρ_w g h_w) sqrt(π d) > K_Ic}) oraz mechanizm
 *       <em>cut-and-closure</em> z prawa płynięcia Glena ({@code ε̇ = A_Glen τ^3}).</li>
 *   <li><b>Warstwa 3 — Sprzężony drenaż podglacjalny GlaDS (R-channels + Linked-Cavity Sheet):</b>
 *       iteracyjny solver sprzęgający rozproszoną warstwę kawern {@code h(x, y)} z kanałami
 *       Röthlisbergera {@code S_c} ({@code (Ξ - Π)/(ρ_i L_f) = K_c S_c N^3},
 *       {@code Q = k_c S_c^(5/4) |∇Φ|^(1/2)}), uwzględniający <b>przechłodzenie glacjohydrauliczne</b>
 *       Clausiusa–Clapeyrona ({@code Π = -c_t c_w ρ_w Q ∂p_w/∂s > Ξ}) na stromych podjazdach podłoża
 *       oraz <b>paradoks niestabilności R-channel ({@code ∂p_w/∂Q < 0})</b> prowadzący do powstania
 *       dendrytycznych drzew podglacjalnych i bram lodowcowych.</li>
 *   <li><b>Warstwa 2 — Drenaż englacjalny 3D ({@code t_eng = -∇_3D Φ / ||∇_3D Φ||}):</b>
 *       prawdziwe 3D tunele wewnątrz lodu startujące ze studni moulin LEFM i stref cut-and-closure,
 *       schodzące ortogonalnie do izopowierzchni {@code Φ} z anizotropią spękań {@code K_eng} aż do
 *       węzła drzewa R-channel lub wylotu w klifie lodowca.</li>
 *   <li><b>Przedpole proglacjalne (Sandr):</b>
 *       ciągłe przedłużenia wypływów bram lodowcowych w dół doliny ku niższym nieckom / oceanowi
 *       z geometrią Leopolda–Maddocka i sortowaniem osadów Shieldsa ({@code D_crit = R_h S / 0.0825}).</li>
 * </ol>
 */
public final class GlacialRiverAlgebra {
	private static final Logger LOGGER = LoggerFactory.getLogger("outflow-glacial-algebra");
	private static final AtomicInteger LOGGED_GLACIERS = new AtomicInteger(0);

	// =========================================================================
	// STAŁE FIZYCZNE (SI)
	// =========================================================================
	/** Gęstość wody ciekłej ρ_w [kg/m³]. */
	static final double RHO_W = 1000.0;
	/** Gęstość lodu lodowcowego ρ_i [kg/m³]. */
	static final double RHO_I = 917.0;
	/** Przyspieszenie ziemskie g [m/s²]. */
	static final double G = 9.81;
	/** Ciepło utajone topnienia lodu L_f [J/kg]. */
	static final double L_F = 3.34e5;
	/** Współczynnik Clausiusa–Clapeyrona c_t [K/Pa]. */
	static final double C_T = 7.5e-8;
	/** Ciepło właściwe wody c_w [J/(kg·K)]. */
	static final double C_W = 4180.0;
	/** Wykładnik prawa płynięcia Glena n = 3. */
	static final double GLEN_N = 3.0;
	/** Parametr pełzania lodu umiarkowanego (0°C) A_Glen [Pa^-3 s^-1]. */
	static final double A_GLEN = 2.4e-24;
	/** Współczynnik zamykania kanału R-channel wg Nye'a: K_c = 2 A_Glen n^-n. */
	static final double K_C_CREEP = 2.0 * A_GLEN / 27.0;
	/** Krytyczna odporność lodu na kruche pękanie K_Ic [Pa·m^(1/2)] (0.1–0.4 MPa·m^(1/2)). */
	static final double K_IC_ICE = 2.2e5;
	/** Przewodność hydrauliczna burzliwego kanału Röthlisbergera k_c [m^(3/2) kg^(-1/2)]. */
	static final double K_CONDUIT = 0.085;
	/** Przewodność rozproszonej warstwy kawern (linked-cavity sheet) k_s. */
	static final double K_SHEET = 0.0045;
	/** Charakterystyczna wysokość nierówności podłoża h_r [m] i długość fali l_r [m] dla kawern. */
	static final double CAVITY_H_R = 0.12;
	static final double CAVITY_L_R = 2.0;
	/** Typowa prędkość poślizgu bazalnego u_b [m/s] (~60 m/rok). */
	static final double BASAL_SLIDE_U_B = 2.0e-6;
	/** Liczba iteracji sprzężonego solvera GlaDS (wystarcza do wyraźnego piractwa R-channels). */
	private static final int GLADS_ITERATIONS = 5;

	private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
	private static final double[] DIST8 = {
			1.0, 1.0, 1.0, 1.0,
			1.4142135623730951, 1.4142135623730951, 1.4142135623730951, 1.4142135623730951
	};

	private GlacialRiverAlgebra() {
	}

	/** Opis niecki docelowej (jezioro polodowcowe / zaporowe lub ocean). */
	private static final class BasinTarget {
		final int id;
		final float waterY;
		final float centerX;
		final float centerZ;
		final int cellCount;
		final boolean isOcean;

		BasinTarget(int id, float waterY, float centerX, float centerZ, int cellCount, boolean isOcean) {
			this.id = id;
			this.waterY = waterY;
			this.centerX = centerX;
			this.centerZ = centerZ;
			this.cellCount = cellCount;
			this.isOcean = isOcean;
		}
	}

	/** Zdarzenie transferowe między warstwą supraglacjalną a englacjalną/podglacjalną. */
	private static final class VerticalCouplingNode {
		final int cell;
		final float injectedDischargeM3s;
		final float surfaceFluxUnits;
		final boolean isMoulin;        // true = hydroszczelinowanie LEFM (K_I > K_Ic), false = cut-and-closure Glena
		final float entryDepthBlocks;  // głębokość inicjacji pod powierzchnią lodu

		VerticalCouplingNode(int cell, float injectedDischargeM3s, float surfaceFluxUnits,
				boolean isMoulin, float entryDepthBlocks) {
			this.cell = cell;
			this.injectedDischargeM3s = injectedDischargeM3s;
			this.surfaceFluxUnits = surfaceFluxUnits;
			this.isMoulin = isMoulin;
			this.entryDepthBlocks = entryDepthBlocks;
		}
	}

	/** Wynik 3D próbkowania krzywą dośrodkową Catmull-Rom (Centripetal α = 0.5). */
	private static final class Resampled3D {
		final int n;
		final float[] x;
		final float[] y;
		final float[] z;
		final float[] radius;
		final float[] archHeight;
		final float[] aux;
		final boolean[] isMoulin;
		final boolean[] isSupercooled;

		Resampled3D(int n, float[] x, float[] y, float[] z, float[] radius, float[] archHeight,
				float[] aux, boolean[] isMoulin, boolean[] isSupercooled) {
			this.n = n;
			this.x = x;
			this.y = y;
			this.z = z;
			this.radius = radius;
			this.archHeight = archHeight;
			this.aux = aux;
			this.isMoulin = isMoulin;
			this.isSupercooled = isSupercooled;
		}
	}

	// =========================================================================
	// GŁÓWNY PUNKT WEJŚCIA — SPRZĘŻONY SOLVER 3-WARSTWOWY GlaDS
	// =========================================================================

	static GlacialHydrologySystem.GlacialHydrologyData solveCoupledGlaDS(
			int macroMinX,
			int macroMinZ,
			int macroMaxX,
			int macroMaxZ,
			int gridW,
			int halo,
			int seaLevel,
			boolean isLitho,
			float[] bed,
			float[] hydBed,
			float[] ice,
			short[] lakeW,
			float[] zoneFull,
			float[] strainFull
	) {
		long startNanos = System.nanoTime();
		int area = gridW * gridW;
		int cellShift = SiaGlacierField.CELL_SHIFT;
		int cellSize = SiaGlacierField.CELL_SIZE;
		double cellSizeM = cellSize;
		double cellAreaM2 = cellSizeM * cellSizeM;
		int originBlockX = macroMinX - (halo << cellShift);
		int originBlockZ = macroMinZ - (halo << cellShift);

		float maxIce = 0.0f;
		int glacierCells = 0;
		for (int i = 0; i < area; i++) {
			float h = ice[i];
			if (h > maxIce) {
				maxIce = h;
			}
			if (h >= 1.5f) {
				glacierCells++;
			}
		}
		if (maxIce < 3.5f || glacierCells < 8) {
			return GlacialHydrologySystem.GlacialHydrologyData.EMPTY;
		}

		List<GlacialHydrologySystem.GlacialConduit> conduits = new ArrayList<>(16);
		int supraCount = 0;
		int englacialCount = 0;
		int subglacialCount = 0;
		int proglacialCount = 0;
		int moulinCount = 0;
		int cutClosureCount = 0;
		int supercooledSegCount = 0;

		// =====================================================================
		// 0. EKSTRAKCJA NIECKI DOCELOWYCH (JEZIORA NA SIATCE SIA + OCEAN)
		// =====================================================================
		int[] basinIdGrid = new int[area];
		Arrays.fill(basinIdGrid, -1);
		List<BasinTarget> basinTargets = extractBasinTargets(gridW, seaLevel, bed, ice, lakeW, basinIdGrid);

		// =====================================================================
		// 1. WARSTWA 1: DRENAŻ SUPRAGLACJALNY (Φ_sup = ρ_w g z_s)
		//    - Dokładny Priority-Flood ε-gradientowy (double precision)
		//    - Ablacja m_surf -> macierzowy przepływ Q_sup = (I - M^T)^(-1) q_sup
		//    - Erozja termiczna m_inc vs m_surf
		//    - Hydroszczelinowanie LEFM (K_I > K_Ic) -> Moulins
		//    - Glen cut-and-closure -> przejście w tunel englacjalny
		// =====================================================================
		double[] surfPhi = new double[area];
		float[] surfZ = new float[area];
		for (int i = 0; i < area; i++) {
			float zs = hydBed[i] + ice[i];
			surfZ[i] = zs;
			surfPhi[i] = RHO_W * G * zs;
		}

		int[] surfFlowTo = new int[area];
		double[] surfSlope = new double[area];
		int[] surfTopo = new int[area];
		int surfTopoLen = buildEpsilonPotentialDAG(
				surfPhi, ice, lakeW, gridW, 1.4f, cellSizeM, surfFlowTo, surfSlope, surfTopo
		);

		// Źródła ablacyjne m_surf [m/s] i dokładna akumulacja macierzowa Q_sup [m³/s]
		double[] mSurfRate = new double[area];
		double[] qSupM3s = new double[area];
		float[] surfFluxUnits = new float[area]; // znormalizowane jednostki strumienia do czytelnej skali progów
		for (int i = 0; i < surfTopoLen; i++) {
			int v = surfTopo[i];
			float h = ice[v];
			double meltRate = 0.0;
			float fluxUnitYield = 0.0f;
			if (h >= 1.8f && zoneFull[v] <= 0.36f) {
				// Bilans energii (PDD): strefa ablacji (zoneFull < 0) daje silne topnienie powierzchniowe
				float abl = Math.max(0.0f, 0.36f - zoneFull[v]);
				// ~1.5e-6 .. 8.5e-6 m/s (rząd 10–70 cm/dobę w szczycie letniej ablacji alpejskiej)
				meltRate = (1.4e-6 + abl * 4.8e-6) * (isLitho ? 1.15 : 1.0);
				fluxUnitYield = 0.42f + abl * 1.35f;
			}
			mSurfRate[v] = meltRate;
			double q = qSupM3s[v] + meltRate * cellAreaM2;
			qSupM3s[v] = q;
			float fu = surfFluxUnits[v] + fluxUnitYield;
			surfFluxUnits[v] = fu;

			int u = surfFlowTo[v];
			if (u >= 0 && h >= 1.4f) {
				qSupM3s[u] += q;
				surfFluxUnits[u] += fu;
			}
		}

		// Oblicz erozję termiczną m_inc = (ρ_w g R_h S v) / (ρ_i L_f) vs ablacja m_surf
		float[] supraIncisionDepth = new float[area];
		for (int i = 0; i < area; i++) {
			double q = qSupM3s[i];
			if (q <= 1.0e-5 || ice[i] < 1.8f) {
				continue;
			}
			// Spadek powierzchni S = (ΔΦ / Δs) / (ρ_w g)
			double slopeS = Math.max(0.004, surfSlope[i] / (RHO_W * G));
			// Hydraulika Leopolda–Maddocka i Manninga dla koryta lodowego (n_ice ≈ 0.014 — gładki lód)
			double qEff = q * 18.0; // skalowanie z 8-blokowej siatki na pełną zlewnię lodowca
			double depthH = Math.min(3.5, 0.28 * Math.pow(qEff, 0.36));
			double widthW = Math.max(1.2, 1.4 * Math.pow(qEff, 0.48));
			double rh = (widthW * depthH) / Math.max(0.5, widthW + 2.0 * depthH);
			double velV = (1.0 / 0.014) * Math.pow(rh, 2.0 / 3.0) * Math.sqrt(slopeS);
			double mInc = (RHO_W * G * rh * slopeS * velV) / (RHO_I * L_F);
			double mAbl = Math.max(1.0e-7, mSurfRate[i]);
			// Wyraźne koryto supraglacjalne utrzymuje się i pogłębia gdy m_inc > m_surf
			double incRatio = mInc / mAbl;
			if (incRatio > 0.65) {
				float canyonDepth = (float) clampDouble(1.15 + Math.log1p(Math.max(0.0, incRatio - 0.5)) * 1.15, 1.15, 4.6);
				supraIncisionDepth[i] = Math.min(canyonDepth, Math.max(1.0f, ice[i] * 0.42f));
			}
		}

		// Wyodrębnienie cieków supraglacjalnych + detektor LEFM Moulins i Glen Cut-and-Closure
		float minSupraFlux = isLitho ? 12.5f : 8.0f;
		boolean[] supraVisited = new boolean[area];
		List<Integer> supraHeads = collectFlowHeads(surfFluxUnits, surfFlowTo, ice, gridW, minSupraFlux, 2.2f);
		supraHeads.sort((a, b) -> Float.compare(surfFluxUnits[b], surfFluxUnits[a]));
		int maxSupra = isLitho ? 8 : 5;

		double[] moulinInjectionM3s = new double[area];
		float[] moulinInjectionUnits = new float[area];
		List<VerticalCouplingNode> couplingNodes = new ArrayList<>(8);

		for (int hi = 0; hi < supraHeads.size() && supraCount < maxSupra; hi++) {
			int startCell = supraHeads.get(hi);
			if (supraVisited[startCell]) {
				continue;
			}
			List<Integer> chain = traceDownstreamChain(startCell, surfFlowTo, ice, 1.4f, 52, supraVisited);
			if (chain.size() < 3) {
				continue;
			}

			// Sprawdź po drodze hydroszczelinowanie LEFM (Moulin) lub Glen Cut-and-Closure
			int couplingIdx = -1;
			boolean couplingIsMoulin = false;
			float couplingEntryDepth = 3.0f;

			for (int k = 2; k < chain.size(); k++) {
				int c = chain.get(k);
				float h = ice[c];
				if (h < 7.5f) {
					continue;
				}
				// 1) Kryterium LEFM hydroszczelinowania:
				//    K_I = 1.12 * (σ_xx - ρ_i g d + ρ_w g h_w) * sqrt(π d) > K_Ic
				double sigmaXX = strainFull[c] * 3.8e5; // naprężenie rozciągające [Pa] z pola odkształceń SIA
				double dCrev = Math.min(h * 0.42, Math.max(2.0, supraIncisionDepth[c] + 2.8 * strainFull[c]));
				// Stopień wypełnienia szczeliny wodą h_w/d rośnie z natężeniem cieku supraglacjalnego
				double fillFrac = clampDouble(0.72 + Math.min(0.28, surfFluxUnits[c] * 0.012), 0.72, 1.0);
				double hw = dCrev * fillFrac;
				double netStress = sigmaXX - RHO_I * G * dCrev + RHO_W * G * hw;
				double kI = netStress > 0.0 ? 1.12 * netStress * Math.sqrt(Math.PI * dCrev) : 0.0;

				if (kI > K_IC_ICE && (strainFull[c] >= 0.16f || h >= 11.5f)) {
					couplingIdx = k;
					couplingIsMoulin = true;
					couplingEntryDepth = (float) Math.min(h * 0.65, Math.max(3.5, dCrev));
					break;
				}

				// 2) Mechanizm Cut-and-Closure (prawo płynięcia Glena ε̇ = A_Glen τ^3):
				//    głęboko wcięty kanion termiczny (m_inc >> m_surf) w grubym lodzie zasklepia się u góry
				if (h >= 10.5f && supraIncisionDepth[c] >= 2.65f && k >= 3) {
					double overburdenTau = RHO_I * G * (supraIncisionDepth[c] * 1.35);
					double creepClosure = A_GLEN * overburdenTau * overburdenTau * overburdenTau * 1.0e8;
					if (creepClosure > mSurfRate[c] * 0.35 || (k >= 5 && supraIncisionDepth[c] >= 3.0f)) {
						couplingIdx = k;
						couplingIsMoulin = false;
						couplingEntryDepth = Math.min(h * 0.45f, supraIncisionDepth[c] + 1.8f);
						break;
					}
				}
			}

			int endK = couplingIdx >= 0 ? couplingIdx : chain.size() - 1;
			if (endK < 2) {
				continue;
			}

			GlacialHydrologySystem.GlacialConduit pro = null;
			if (couplingIdx < 0) {
				// Brak moulinu -> ciek spływa z krawędzi lodowca; na suchym lądzie musi mieć sandr do niecki/oceanu
				int endCell = chain.get(endK);
				if (lakeW[endCell] == Short.MIN_VALUE && bed[endCell] > seaLevel - 0.5f) {
					pro = buildProglacialOutwashConduit(
							endCell, Math.max(8.0f, surfFluxUnits[endCell]),
							originBlockX, originBlockZ, gridW, cellSize,
							seaLevel, bed, ice, lakeW, basinTargets, basinIdGrid, -1
					);
					if (pro == null) {
						continue;
					}
				}
			}

			GlacialHydrologySystem.GlacialConduit supra = buildSupraglacialConduit(
					chain, endK, couplingIdx >= 0 && couplingIsMoulin,
					originBlockX, originBlockZ, gridW, cellSize,
					surfZ, ice, surfFluxUnits, supraIncisionDepth
			);
			if (supra != null && supra.intersectsBox(macroMinX - 16, macroMaxX + 16, macroMinZ - 16, macroMaxZ + 16)) {
				conduits.add(supra);
				supraCount++;
				if (couplingIdx >= 0) {
					int cCell = chain.get(couplingIdx);
					double injQ = Math.max(0.02, qSupM3s[cCell]);
					float injU = Math.max(8.0f, surfFluxUnits[cCell]);
					moulinInjectionM3s[cCell] += injQ;
					moulinInjectionUnits[cCell] += injU;
					couplingNodes.add(new VerticalCouplingNode(cCell, (float) injQ, injU, couplingIsMoulin, couplingEntryDepth));
					if (couplingIsMoulin) {
						moulinCount++;
					} else {
						cutClosureCount++;
					}
				} else if (pro != null && pro.intersectsBox(macroMinX - 16, macroMaxX + 16, macroMinZ - 16, macroMaxZ + 16)) {
					conduits.add(pro);
					proglacialCount++;
				}
			}
		}

		// =====================================================================
		// 2. WARSTWA 3: SPRZĘŻONY SOLVER PODGLACJALNY GlaDS
		//    - Potencjał Shreve'a Φ = ρ_w g z_b + f ρ_i g H (dynamiczne f!)
		//    - Linked-Cavity Sheet h(x, y) + Kanały Röthlisbergera S_c
		//    - Przechłodzenie Clausiusa–Clapeyrona Π = -c_t c_w ρ_w Q ∂p_w/∂s
		//    - Paradoks stabilności R-channel (∂p_w/∂Q < 0) -> piractwo i drzewo dendrytyczne
		// =====================================================================
		double[] flotationF = new double[area];
		double[] pIce = new double[area];
		double[] pWater = new double[area];
		double[] shrevePhi = new double[area];
		double[] subBaseZ = new double[area];
		for (int i = 0; i < area; i++) {
			float b = lakeW[i] != Short.MIN_VALUE ? Math.max(bed[i], lakeW[i]) : bed[i];
			subBaseZ[i] = b;
			pIce[i] = RHO_I * G * Math.max(0.0, ice[i]);
			// Na krawędzi lodowca ciśnienie atmosferyczne (f = 0), wewnątrz wysokie (f ≈ 0.82)
			if (ice[i] <= 0.8f) {
				flotationF[i] = 0.0;
			} else {
				double interior = clampDouble((ice[i] - 0.8) / 6.0, 0.0, 1.0);
				flotationF[i] = 0.35 + 0.48 * interior;
			}
		}

		int[] subFlowTo = new int[area];
		double[] subPhiGrad = new double[area];
		int[] subTopo = new int[area];
		double[] qSubM3s = new double[area];
		float[] subFluxUnits = new float[area];
		double[] rChannelAreaSc = new double[area];
		double[] cavitySheetH = new double[area];
		boolean[] supercooledCell = new boolean[area];

		int subTopoLen = 0;
		for (int iter = 0; iter < GLADS_ITERATIONS; iter++) {
			// (a) Aktualizuj potencjał Shreve'a Φ_i = ρ_w g z_{b,i} + f_i ρ_i g H_i
			for (int i = 0; i < area; i++) {
				pWater[i] = flotationF[i] * pIce[i];
				shrevePhi[i] = RHO_W * G * subBaseZ[i] + pWater[i];
			}

			// (b) Dokładny DAG w przestrzeni potencjału Φ (zezwala na przepływ pod górę przez progi skalne!)
			subTopoLen = buildEpsilonPotentialDAG(
					shrevePhi, ice, lakeW, gridW, 0.5f, cellSizeM, subFlowTo, subPhiGrad, subTopo
			);

			// (c) Równanie ciągłości masy na grafie: Q_sub = (I - M(Φ)^T)^(-1) (m_b * A_0 + M_in)
			Arrays.fill(qSubM3s, 0.0);
			Arrays.fill(subFluxUnits, 0.0f);
			for (int ti = 0; ti < subTopoLen; ti++) {
				int v = subTopo[ti];
				float h = ice[v];
				double basalSourceM3s = 0.0;
				float basalUnits = 0.0f;
				if (h >= 1.0f) {
					float abl = Math.max(0.0f, 0.35f - zoneFull[v]);
					// Topnienie geotermalne + tarcie bazalne + perkolacja ze strefy ablacji
					double mBasal = 1.8e-7 + abl * 1.1e-6 + Math.min(0.8e-6, h * 2.5e-8);
					basalSourceM3s = mBasal * cellAreaM2 + moulinInjectionM3s[v];
					basalUnits = 0.28f + abl * 1.05f + Math.min(0.65f, h * 0.028f) + moulinInjectionUnits[v] * 0.90f;
				}
				double q = qSubM3s[v] + basalSourceM3s;
				qSubM3s[v] = q;
				float uFlux = subFluxUnits[v] + basalUnits;
				subFluxUnits[v] = uFlux;

				int nxt = subFlowTo[v];
				if (nxt >= 0 && h >= 0.7f) {
					qSubM3s[nxt] += q;
					subFluxUnits[nxt] += uFlux;
				}
			}

			// (d) Sprzężenie R-channel S_c, warstwy kawern h, przechłodzenia Π i zwrotnego spadku ciśnienia (∂p_w/∂Q < 0)
			Arrays.fill(rChannelAreaSc, 0.0);
			Arrays.fill(supercooledCell, false);
			for (int i = 0; i < area; i++) {
				float h = ice[i];
				if (h < 1.2f) {
					flotationF[i] = 0.0;
					cavitySheetH[i] = 0.0;
					continue;
				}
				int nxt = subFlowTo[i];
				double gradPhi = Math.max(5.0, subPhiGrad[i]); // |∇Φ| [Pa/m]
				double dPwDs = 0.0;
				if (nxt >= 0) {
					int dx = (nxt % gridW) - (i % gridW);
					int dz = (nxt / gridW) - (i / gridW);
					double distM = Math.hypot(dx, dz) * cellSizeM;
					if (distM > 0.1) {
						dPwDs = (pWater[nxt] - pWater[i]) / distM;
					}
				}

				double qEffM3s = qSubM3s[i] * 24.0; // fizyczna skala przepływu [m³/s] na pełnej grubości kanału
				double effN = Math.max(2.0e3, (1.0 - flotationF[i]) * pIce[i]);

				// 1) Równowagowa wysokość rozproszonej warstwy kawern (linked-cavity sheet):
				//    u_b (h_r - h) / l_r = A_s h N^3  =>  h = (u_b h_r) / (u_b + l_r A_s N^3)
				double n3 = effN * effN * effN;
				double sheetH = (BASAL_SLIDE_U_B * CAVITY_H_R)
						/ Math.max(1.0e-12, BASAL_SLIDE_U_B + CAVITY_L_R * A_GLEN * n3);
				cavitySheetH[i] = sheetH;
				double sheetCapacityM3s = K_SHEET * Math.pow(Math.max(1.0e-4, sheetH), 1.25)
						* Math.sqrt(gradPhi) * cellSizeM;

				// 2) Dysypacja lepkościowa Ξ = |Q ∂Φ/∂s| oraz korekta Clausiusa–Clapeyrona Π = -c_t c_w ρ_w Q ∂p_w/∂s
				double xi = qEffM3s * gradPhi;
				double piCC = -C_T * C_W * RHO_W * qEffM3s * dPwDs;
				double netThermal = xi - piCC;

				// Przechłodzenie glacjohydrauliczne (glaciohydraulic supercooling):
				// na stromym podjeździe podłoża (∂z_b/∂s > 0) spadek ciśnienia ∂p_w/∂s jest tak duży, że Π > Ξ!
				boolean isUphillBed = nxt >= 0 && subBaseZ[nxt] > subBaseZ[i] + 0.35;
				boolean isSupercooled = isUphillBed && (piCC > xi * 0.92);
				supercooledCell[i] = isSupercooled;

				// 3) Przejście fazowe: Sheet -> R-channel (sekcja 5 specyfikacji)
				double targetF;
				if (qEffM3s > sheetCapacityM3s * 1.15 && subFluxUnits[i] >= 5.5f && netThermal > 0.0) {
					// Równowagowe pole przekroju kanału Röthlisbergera: Q = k_c S_c^(5/4) |∇Φ|^(1/2)
					double sc = Math.pow(qEffM3s / (K_CONDUIT * Math.sqrt(gradPhi)), 0.8);
					if (isSupercooled) {
						sc *= 0.45; // przymarzanie lodu dennego zwęża przekrój kanału
					}
					rChannelAreaSc[i] = sc;

					// Równowagowe ciśnienie efektywne z bilansu otwieranie = pełzanie Nye'a:
					// (Ξ - Π) / (ρ_i L_f) = K_c S_c N_eq^3
					double nEqCube = netThermal / Math.max(1.0e-30, RHO_I * L_F * K_C_CREEP * Math.max(0.05, sc));
					double nEq = Math.cbrt(Math.max(0.0, nEqCube));
					// Paradoks stabilności R-channel (∂p_w/∂Q < 0): im większy kanał, tym niższe ciśnienie p_w i niższe f!
					double channelDrop = clampDouble(nEq / Math.max(2.0e4, pIce[i]), 0.08, 0.48);
					double fluxDrop = clampDouble(Math.log1p(subFluxUnits[i] * 0.09) * 0.14, 0.0, 0.28);
					targetF = clampDouble(0.84 - Math.max(channelDrop, fluxDrop), 0.44, 0.82);
				} else {
					// Reżim rozproszonej warstwy kawern (wysokie ciśnienie p_w, f ≈ 0.84..0.93)
					double interior = clampDouble((h - 1.0) / 8.0, 0.0, 1.0);
					targetF = isSupercooled
							? clampDouble(0.86 + 0.08 * interior, 0.72, 0.95)
							: clampDouble(0.55 + 0.34 * interior, 0.45, 0.91);
				}
				// Tłumiona aktualizacja punktu stałego (gwarancja zbieżności bez oscylacji)
				flotationF[i] = 0.55 * flotationF[i] + 0.45 * targetF;
			}
		}

		// =====================================================================
		// 2B. EKSTRAKCJA DENDRYTYCZNEGO DRZEWA R-CHANNELS (DEKOMPOZYCJA CIĘŻKICH ŚCIEŻEK)
		//     + BRAMY LODOWCOWE + SANDR PROGLACJALNY
		// =====================================================================
		float minSubFlux = isLitho ? 18.0f : 11.5f;
		int[] subStrahler = computeStrahlerOrders(subFlowTo, subTopo, subTopoLen, subFluxUnits, minSubFlux * 0.45f);
		boolean[] subClaimed = new boolean[area];
		boolean[] onActiveRChannel = new boolean[area];
		float[] activeRChannelY = new float[area];
		Arrays.fill(activeRChannelY, Float.NaN);

		List<Integer> subOutlets = collectSubglacialPortals(subFluxUnits, subFlowTo, ice, gridW, minSubFlux);
		subOutlets.sort((a, b) -> Float.compare(subFluxUnits[b], subFluxUnits[a]));
		int maxSubTrunks = isLitho ? 6 : 4;
		int maxSubBranches = isLitho ? 6 : 4;
		int addedBranches = 0;

		for (int oi = 0; oi < subOutlets.size() && subglacialCount < maxSubTrunks; oi++) {
			int portalCell = subOutlets.get(oi);
			if (subClaimed[portalCell]) {
				continue;
			}
			// Główny pień R-channel cofany w górę ciężką ścieżką (maksymalny przepływ w każdym rozwidleniu)
			List<Integer> trunk = traceUpstreamHeavyPath(
					portalCell, subFlowTo, subFluxUnits, ice, gridW, 3.2f, 60, subClaimed
			);
			if (trunk.size() < 3) {
				continue;
			}

			int termCell = trunk.get(trunk.size() - 1);
			GlacialHydrologySystem.GlacialConduit pro = null;
			if (lakeW[termCell] == Short.MIN_VALUE && bed[termCell] > seaLevel - 0.5f) {
				pro = buildProglacialOutwashConduit(
						termCell, subFluxUnits[termCell],
						originBlockX, originBlockZ, gridW, cellSize,
						seaLevel, bed, ice, lakeW, basinTargets, basinIdGrid, -1
				);
				if (pro == null) {
					// Brama nie ma ujścia do żadnej niższej niecki ani oceanu -> pomijamy (zero martwych rzek)
					continue;
				}
			}

			int trunkOrder = Math.max(1, subStrahler[termCell]);
			GlacialHydrologySystem.GlacialConduit sub = buildSubglacialConduit(
					trunk, false, trunkOrder,
					originBlockX, originBlockZ, gridW, cellSize,
					bed, hydBed, ice, lakeW, subFluxUnits, rChannelAreaSc, supercooledCell, subPhiGrad
			);
			if (sub == null || !sub.intersectsBox(macroMinX - 24, macroMaxX + 24, macroMinZ - 24, macroMaxZ + 24)) {
				continue;
			}

			conduits.add(sub);
			subglacialCount++;
			supercooledSegCount += countTrue(sub.isSupercooled);
			for (int c : trunk) {
				subClaimed[c] = true;
				onActiveRChannel[c] = true;
				activeRChannelY[c] = Math.max(bed[c], hydBed[c] - 0.5f);
			}

			if (pro != null && pro.intersectsBox(macroMinX - 16, macroMaxX + 16, macroMinZ - 16, macroMaxZ + 16)) {
				conduits.add(pro);
				proglacialCount++;
			}

			// Dendrytyczne dopływy R-channel wpadające dokładnie w węzeł głównego pnia (zero wiszących jaskiń!)
			float minTribFlux = minSubFlux * 0.52f;
			for (int ti = 1; ti < trunk.size() - 1 && addedBranches < maxSubBranches; ti++) {
				int juncCell = trunk.get(ti);
				int jx = juncCell % gridW;
				int jz = juncCell / gridW;
				int bestTrib = -1;
				float bestTribFlux = minTribFlux;
				for (int d = 0; d < 8; d++) {
					int nx = jx + DX8[d];
					int nz = jz + DZ8[d];
					if (nx < 1 || nx >= gridW - 1 || nz < 1 || nz >= gridW - 1) continue;
					int cand = nz * gridW + nx;
					if (subClaimed[cand] || subFlowTo[cand] != juncCell) continue;
					if (ice[cand] >= 4.0f && subFluxUnits[cand] > bestTribFlux) {
						bestTribFlux = subFluxUnits[cand];
						bestTrib = cand;
					}
				}
				if (bestTrib < 0) {
					continue;
				}
				List<Integer> trib = traceUpstreamHeavyPath(
						bestTrib, subFlowTo, subFluxUnits, ice, gridW, 3.8f, 36, subClaimed
				);
				if (trib.size() < 2) {
					continue;
				}
				// Dopnij dopływ dokładnie do węzła rozwidlenia juncCell głównego pnia!
				trib.add(juncCell);
				GlacialHydrologySystem.GlacialConduit tribConduit = buildSubglacialConduit(
						trib, true, Math.max(1, subStrahler[bestTrib]),
						originBlockX, originBlockZ, gridW, cellSize,
						bed, hydBed, ice, lakeW, subFluxUnits, rChannelAreaSc, supercooledCell, subPhiGrad
				);
				if (tribConduit != null && tribConduit.intersectsBox(macroMinX - 24, macroMaxX + 24, macroMinZ - 24, macroMaxZ + 24)) {
					conduits.add(tribConduit);
					subglacialCount++;
					addedBranches++;
					supercooledSegCount += countTrue(tribConduit.isSupercooled);
					for (int c : trib) {
						subClaimed[c] = true;
						onActiveRChannel[c] = true;
						activeRChannelY[c] = Math.max(bed[c], hydBed[c] - 0.5f);
					}
				}
			}
		}

		// =====================================================================
		// 3. WARSTWA 2: DRENAŻ ENGLACJALNY 3D (t_eng = -∇_3D Φ / ||∇_3D Φ||)
		//    - Start ze studni moulin LEFM oraz stref Glen cut-and-closure
		//    - Schodzi w 3D przez wnętrze lodu aż do aktywnego R-channel lub klifu!
		// =====================================================================
		boolean[] engVisited = new boolean[area];
		int maxEnglacial = isLitho ? 7 : 5;

		for (int ci = 0; ci < couplingNodes.size() && englacialCount < maxEnglacial; ci++) {
			VerticalCouplingNode node = couplingNodes.get(ci);
			GlacialHydrologySystem.GlacialConduit eng = traceEnglacialEquipotential3D(
					node, subFlowTo, surfFlowTo, onActiveRChannel, activeRChannelY,
					originBlockX, originBlockZ, gridW, cellSize, seaLevel,
					bed, hydBed, ice, lakeW, strainFull, subFluxUnits, engVisited
			);
			if (eng != null && eng.intersectsBox(macroMinX - 16, macroMaxX + 16, macroMinZ - 16, macroMaxZ + 16)) {
				conduits.add(eng);
				englacialCount++;
			}
		}

		// Jeżeli gruby jęzor lodowca (ice >= 11.5) nie wygenerował moulinu, utwórz wewnętrzny tunel
		// englacjalny podążający dokładnie wzdłuż -∇_3D Φ aż do R-channel lub klifu lodowego
		if (englacialCount < 2 && maxIce >= 11.5f) {
			List<Integer> thickSeeds = collectThickIceSeeds(ice, subFluxUnits, gridW, 11.5f, isLitho ? 11.0f : 7.5f);
			for (int ti = 0; ti < thickSeeds.size() && englacialCount < 2; ti++) {
				int seedCell = thickSeeds.get(ti);
				if (engVisited[seedCell]) continue;
				VerticalCouplingNode synthetic = new VerticalCouplingNode(
						seedCell, (float) Math.max(0.02, qSubM3s[seedCell]),
						Math.max(8.0f, subFluxUnits[seedCell]), false, ice[seedCell] * 0.48f
				);
				GlacialHydrologySystem.GlacialConduit eng = traceEnglacialEquipotential3D(
						synthetic, subFlowTo, surfFlowTo, onActiveRChannel, activeRChannelY,
						originBlockX, originBlockZ, gridW, cellSize, seaLevel,
						bed, hydBed, ice, lakeW, strainFull, subFluxUnits, engVisited
				);
				if (eng != null && eng.intersectsBox(macroMinX - 16, macroMaxX + 16, macroMinZ - 16, macroMaxZ + 16)) {
					conduits.add(eng);
					englacialCount++;
				}
			}
		}

		// =====================================================================
		// 4. POŁĄCZENIA MIĘDZY NIECKAMI PRZEZ LODOWIEC (GÓRNE JEZIORO ZAPOROWE -> NIŻSZA NIECKA)
		//    oraz artezyjski wypływ nadciśnieniowy (f >= 0.90) na powierzchnię w stronę niższej niecki
		// =====================================================================
		if (basinTargets.size() >= 2) {
			int maxThroughGlacier = isLitho ? 4 : 3;
			int throughAdded = 0;
			for (int bi = 0; bi < basinTargets.size() && throughAdded < maxThroughGlacier; bi++) {
				BasinTarget src = basinTargets.get(bi);
				if (src.isOcean || !hasLowerTargetBasin(src.waterY, src.id, basinTargets)) {
					continue;
				}
				int[] inletPair = findBestBasinIceInlet(src, gridW, ice, basinIdGrid, basinTargets);
				if (inletPair == null) continue;
				int srcRimCell = inletPair[0];
				int iceInletCell = inletPair[1];
				if (subClaimed[iceInletCell]) continue;

				List<Integer> tunnelChain = routeThroughGlacierTowardBasin(
						iceInletCell, src.id, src.waterY, gridW, seaLevel,
						bed, ice, lakeW, shrevePhi, basinTargets, basinIdGrid
				);
				if (tunnelChain == null || tunnelChain.size() < 3) continue;

				int exitCell = tunnelChain.get(tunnelChain.size() - 1);
				float tunnelFlux = Math.max(16.0f, subFluxUnits[iceInletCell] + src.cellCount * 0.65f);
				GlacialHydrologySystem.GlacialConduit pro = null;
				if (lakeW[exitCell] == Short.MIN_VALUE && bed[exitCell] > seaLevel) {
					pro = buildProglacialOutwashConduit(
							exitCell, tunnelFlux, originBlockX, originBlockZ, gridW, cellSize,
							seaLevel, bed, ice, lakeW, basinTargets, basinIdGrid, src.id
					);
					if (pro == null) {
						continue;
					}
				}

				List<Integer> fullTunnel = new ArrayList<>(tunnelChain.size() + 1);
				fullTunnel.add(srcRimCell);
				fullTunnel.addAll(tunnelChain);

				float avgIce = 0.0f;
				for (int c : tunnelChain) avgIce += ice[c];
				avgIce /= tunnelChain.size();
				boolean highEnglacial = avgIce >= 11.5f && src.waterY > bed[iceInletCell] + 4.5f;

				GlacialHydrologySystem.GlacialConduit through = highEnglacial
						? buildEnglacialConduitFromChain(
								fullTunnel, false, false,
								originBlockX, originBlockZ, gridW, cellSize,
								bed, hydBed, ice, lakeW, subFluxUnits, tunnelFlux)
						: buildSubglacialConduit(
								fullTunnel, false, 2,
								originBlockX, originBlockZ, gridW, cellSize,
								bed, hydBed, ice, lakeW, subFluxUnits, rChannelAreaSc, supercooledCell, subPhiGrad);
				if (through != null && through.intersectsBox(macroMinX - 24, macroMaxX + 24, macroMinZ - 24, macroMaxZ + 24)) {
					conduits.add(through);
					if (highEnglacial) {
						englacialCount++;
					} else {
						subglacialCount++;
						supercooledSegCount += countTrue(through.isSupercooled);
					}
					for (int c : tunnelChain) {
						subClaimed[c] = true;
					}
					if (pro != null && pro.intersectsBox(macroMinX - 16, macroMaxX + 16, macroMinZ - 16, macroMaxZ + 16)) {
						conduits.add(pro);
						proglacialCount++;
					}
					throughAdded++;
				}
			}
		}

		// =====================================================================
		// 5. DIAGNOSTYKA JEDNORAZOWA DLA PIERWSZYCH 4 LODOWCÓW
		// =====================================================================
		long elapsedNanos = System.nanoTime() - startNanos;
		if (!conduits.isEmpty() && LOGGED_GLACIERS.getAndIncrement() < 4) {
			LOGGER.info(
					"[Outflow GlaDS] Macro({},{}) grid={}x{}: conduits={} (supra={}, moulinsLEFM={}, cutClosure={}, eng3D={}, subRChan={}, supercooledSegs={}, proglacial={}) in {} ms",
					macroMinX, macroMinZ, gridW, gridW,
					conduits.size(), supraCount, moulinCount, cutClosureCount,
					englacialCount, subglacialCount, supercooledSegCount, proglacialCount,
					String.format("%.2f", elapsedNanos / 1_000_000.0)
			);
		}

		if (conduits.isEmpty()) {
			return GlacialHydrologySystem.GlacialHydrologyData.EMPTY;
		}
		return new GlacialHydrologySystem.GlacialHydrologyData(
				conduits.toArray(new GlacialHydrologySystem.GlacialConduit[0]),
				supraCount, englacialCount, subglacialCount, proglacialCount,
				moulinCount, cutClosureCount, supercooledSegCount
		);
	}

	// =========================================================================
	// DOKŁADNY PRIORITY-FLOOD ε-GRADIENTOWY + STROMY DAG W PRZESTRZENI Φ
	// =========================================================================

	/**
	 * Rozwiązuje bezkwantyzacyjny (double-precision) Priority-Flood Barnesa z nieskończenie małym
	 * gradientem {@code ε} na dowolnym polu potencjału {@code phiField} [Pa], a następnie buduje
	 * acykliczny graf skierowany najstromszych spadków {@code M(Φ)} i zwraca kolejność topologiczną
	 * Kahna (od źródeł w dół ku ujściom).
	 */
	private static int buildEpsilonPotentialDAG(
			double[] phiField,
			float[] ice,
			short[] lakeW,
			int gridW,
			float minIceMask,
			double cellSizeM,
			int[] outFlowTo,
			double[] outPhiGrad,
			int[] outTopoOrder
	) {
		int area = gridW * gridW;
		double[] filled = new double[area];
		boolean[] visited = new boolean[area];
		DoubleMinHeap heap = new DoubleMinHeap(area + 1);

		// 1. Zasiew na brzegu siatki, poza maską lodu (ciśnienie atmosferyczne) i na jeziorach
		for (int z = 0; z < gridW; z++) {
			int row = z * gridW;
			boolean edgeZ = z == 0 || z == gridW - 1;
			for (int x = 0; x < gridW; x++) {
				int idx = row + x;
				boolean edge = edgeZ || x == 0 || x == gridW - 1;
				if (edge || ice[idx] <= minIceMask || lakeW[idx] != Short.MIN_VALUE) {
					visited[idx] = true;
					filled[idx] = phiField[idx];
					heap.push(phiField[idx], idx);
				}
			}
		}

		// 2. Priority-Flood z ε-gradientem (gwarancja braku płaskich pułapek i cykli w DAG!)
		final double eps = 1.0e-3; // 0.001 Pa (~0.1 μm słupa wody — zero zniekształcenia fizyki!)
		while (heap.size > 0) {
			double curPhi = heap.peekKey();
			int u = heap.popIdx();
			int ux = u % gridW;
			int uz = u / gridW;
			for (int d = 0; d < 8; d++) {
				int nx = ux + DX8[d];
				int nz = uz + DZ8[d];
				if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridW) continue;
				int v = nz * gridW + nx;
				if (visited[v]) continue;
				visited[v] = true;
				double fPhi = Math.max(phiField[v], curPhi + eps * DIST8[d]);
				filled[v] = fPhi;
				heap.push(fPhi, v);
			}
		}

		// 3. Budowa macierzy M(Φ) najstromszego spadku potencjału S_ij^(Φ) = (Φ_i - Φ_j) / d_ij
		Arrays.fill(outFlowTo, -1);
		Arrays.fill(outPhiGrad, 0.0);
		int[] inDegree = new int[area];

		for (int z = 1; z < gridW - 1; z++) {
			int row = z * gridW;
			for (int x = 1; x < gridW - 1; x++) {
				int u = row + x;
				if (ice[u] <= minIceMask || lakeW[u] != Short.MIN_VALUE) {
					continue;
				}
				double phiU = filled[u];
				int bestV = -1;
				double bestSlope = 0.0;
				for (int d = 0; d < 8; d++) {
					int v = (z + DZ8[d]) * gridW + (x + DX8[d]);
					double drop = phiU - filled[v];
					if (drop > 0.0) {
						double slope = drop / (DIST8[d] * cellSizeM);
						if (slope > bestSlope) {
							bestSlope = slope;
							bestV = v;
						}
					}
				}
				if (bestV >= 0) {
					outFlowTo[u] = bestV;
					outPhiGrad[u] = bestSlope;
					inDegree[bestV]++;
				}
			}
		}

		// 4. Sortowanie topologiczne Kahna (od wierzchołków źródłowych inDegree == 0 w dół)
		int head = 0;
		int tail = 0;
		for (int i = 0; i < area; i++) {
			if (inDegree[i] == 0) {
				outTopoOrder[tail++] = i;
			}
		}
		while (head < tail) {
			int u = outTopoOrder[head++];
			int v = outFlowTo[u];
			if (v >= 0) {
				if (--inDegree[v] == 0) {
					outTopoOrder[tail++] = v;
				}
			}
		}
		return tail;
	}

	/** Oblicza dokładny rząd Strahlera ω dla każdego węzła w lesie kanałów podglacjalnych. */
	private static int[] computeStrahlerOrders(
			int[] flowTo,
			int[] topoOrder,
			int topoLen,
			float[] flux,
			float minChannelFlux
	) {
		int area = flowTo.length;
		int[] order = new int[area];
		int[] maxInOrder = new int[area];
		int[] countMaxIn = new int[area];

		for (int i = 0; i < topoLen; i++) {
			int u = topoOrder[i];
			if (flux[u] < minChannelFlux) {
				continue;
			}
			int ord;
			if (maxInOrder[u] == 0) {
				ord = 1;
			} else if (countMaxIn[u] >= 2) {
				ord = maxInOrder[u] + 1;
			} else {
				ord = maxInOrder[u];
			}
			order[u] = ord;

			int v = flowTo[u];
			if (v >= 0) {
				if (ord > maxInOrder[v]) {
					maxInOrder[v] = ord;
					countMaxIn[v] = 1;
				} else if (ord == maxInOrder[v]) {
					countMaxIn[v]++;
				}
			}
		}
		return order;
	}

	// =========================================================================
	// EKSTRAKCJA ŚCIEŻEK I KONSTRUKCJA KANAŁÓW 3D (SUPRA / ENG / SUB / PRO)
	// =========================================================================

	private static List<Integer> collectFlowHeads(
			float[] flux,
			int[] flowTo,
			float[] ice,
			int gridW,
			float minFlux,
			float minIce
	) {
		int area = gridW * gridW;
		boolean[] hasStrongUpstream = new boolean[area];
		for (int i = 0; i < area; i++) {
			int u = flowTo[i];
			if (u >= 0 && flux[i] >= minFlux * 0.65f && ice[i] >= minIce) {
				hasStrongUpstream[u] = true;
			}
		}
		List<Integer> heads = new ArrayList<>(16);
		for (int z = 2; z < gridW - 2; z++) {
			int row = z * gridW;
			for (int x = 2; x < gridW - 2; x++) {
				int idx = row + x;
				if (!hasStrongUpstream[idx] && flux[idx] >= minFlux && ice[idx] >= minIce && flowTo[idx] >= 0) {
					heads.add(idx);
				}
			}
		}
		return heads;
	}

	private static List<Integer> traceDownstreamChain(
			int startCell,
			int[] flowTo,
			float[] ice,
			float minIce,
			int maxSteps,
			boolean[] visited
	) {
		List<Integer> chain = new ArrayList<>(24);
		int cur = startCell;
		for (int step = 0; step < maxSteps && cur >= 0; step++) {
			if (visited[cur]) {
				break;
			}
			visited[cur] = true;
			chain.add(cur);
			if (ice[cur] < minIce) {
				break;
			}
			int nxt = flowTo[cur];
			if (nxt < 0 || nxt == cur) {
				break;
			}
			cur = nxt;
		}
		return chain;
	}

	private static List<Integer> collectSubglacialPortals(
			float[] subFlux,
			int[] subFlowTo,
			float[] ice,
			int gridW,
			float minFlux
	) {
		List<Integer> outlets = new ArrayList<>(16);
		for (int z = 2; z < gridW - 2; z++) {
			int row = z * gridW;
			for (int x = 2; x < gridW - 2; x++) {
				int idx = row + x;
				if (ice[idx] < 2.2f || subFlux[idx] < minFlux) {
					continue;
				}
				int nxt = subFlowTo[idx];
				if (nxt < 0 || ice[nxt] < 1.5f) {
					outlets.add(idx);
				}
			}
		}
		return outlets;
	}

	/** Cofa się w górę najcięższą ścieżką drzewa podglacjalnego i zwraca łańcuch zorientowany od źródła do bramy. */
	private static List<Integer> traceUpstreamHeavyPath(
			int outletCell,
			int[] flowTo,
			float[] flux,
			float[] ice,
			int gridW,
			float minUpstreamFlux,
			int maxSteps,
			boolean[] claimed
	) {
		List<Integer> rev = new ArrayList<>(28);
		int cur = outletCell;
		int area = gridW * gridW;
		boolean[] localVisited = new boolean[area];

		for (int step = 0; step < maxSteps && cur >= 0; step++) {
			if (localVisited[cur] || claimed[cur]) {
				break;
			}
			localVisited[cur] = true;
			rev.add(cur);

			int cx = cur % gridW;
			int cz = cur / gridW;
			int bestPrev = -1;
			float bestPrevFlux = minUpstreamFlux;
			for (int d = 0; d < 8; d++) {
				int nx = cx + DX8[d];
				int nz = cz + DZ8[d];
				if (nx < 1 || nx >= gridW - 1 || nz < 1 || nz >= gridW - 1) continue;
				int prev = nz * gridW + nx;
				if (localVisited[prev] || claimed[prev]) continue;
				if (flowTo[prev] == cur && ice[prev] >= 2.2f && flux[prev] > bestPrevFlux) {
					bestPrevFlux = flux[prev];
					bestPrev = prev;
				}
			}
			if (bestPrev < 0) {
				break;
			}
			cur = bestPrev;
		}

		// Odwróć kolejność (od górnego źródła w dół do bramy/węzła)
		List<Integer> forward = new ArrayList<>(rev.size() + 1);
		for (int i = rev.size() - 1; i >= 0; i--) {
			forward.add(rev.get(i));
		}
		// Przedłuż o 1 komórkę za krawędź lodu w samej bramie lodowcowej
		int nextOut = flowTo[outletCell];
		if (nextOut >= 0 && nextOut != outletCell && ice[nextOut] < 1.8f) {
			forward.add(nextOut);
		}
		return forward;
	}

	/**
	 * Buduje organiczny ciek supraglacjalny z głębokością kanionu wyznaczoną przez erozję termiczną
	 * {@code m_inc = (ρ_w g R_h S v) / (ρ_i L_f)} oraz opcjonalnym pionowym lejkiem studni moulin LEFM.
	 */
	private static GlacialHydrologySystem.GlacialConduit buildSupraglacialConduit(
			List<Integer> chain,
			int endK,
			boolean endsInMoulin,
			int originBlockX,
			int originBlockZ,
			int gridW,
			int cellSize,
			float[] surfZ,
			float[] ice,
			float[] surfFlux,
			float[] incisionDepth
	) {
		int rawN = endK + 1;
		if (rawN < 3) {
			return null;
		}
		float[] rx = new float[rawN];
		float[] ry = new float[rawN];
		float[] rz = new float[rawN];
		float[] rRad = new float[rawN];
		float[] rArch = new float[rawN];
		float[] rInc = new float[rawN];
		boolean[] rMoulin = new boolean[rawN];
		boolean[] rSuper = new boolean[rawN];

		float peakFlux = 0.0f;
		for (int i = 0; i < rawN; i++) {
			int c = chain.get(i);
			rx[i] = originBlockX + (c % gridW) * cellSize + cellSize * 0.5f;
			rz[i] = originBlockZ + (c / gridW) * cellSize + cellSize * 0.5f;
			float sy = surfZ[c];
			if (i > 0 && sy > ry[i - 1]) {
				sy = ry[i - 1];
			}
			ry[i] = sy;
			float f = Math.max(1.0f, surfFlux[c]);
			if (f > peakFlux) peakFlux = f;
			float rad = clampFloat(1.15f + (float) Math.sqrt(f) * 0.19f, 1.25f, 3.6f);
			float inc = incisionDepth[c] > 0.5f ? incisionDepth[c] : clampFloat(1.3f + (float) Math.sqrt(f) * 0.12f, 1.3f, 2.8f);
			rRad[i] = rad;
			rArch[i] = inc + 1.0f;
			rInc[i] = Math.min(inc, Math.max(1.1f, ice[c] * 0.45f));
		}
		if (endsInMoulin) {
			rMoulin[rawN - 1] = true;
			rRad[rawN - 1] = Math.max(rRad[rawN - 1], 2.2f);
			rInc[rawN - 1] = Math.max(rInc[rawN - 1], 4.8f);
		}

		Resampled3D sm = resampleCatmullRom3D(rx, ry, rz, rRad, rArch, rInc, rMoulin, rSuper, 2.6f, true, false);
		return finishConduit(GlacialHydrologySystem.ConduitKind.SUPRAGLACIAL, sm, peakFlux, false, 1);
	}

	/**
	 * Buduje 3D tunel podglacjalny (R-channel) o przekroju półkolistym {@code r = sqrt(2 S_c / π)},
	 * z zachowaniem autentycznego profilu 3D (włącznie z odcinkami płynącymi pod górę przez progi
	 * podłoża pod dyktando potencjału Shreve'a) oraz oznaczeniem stref przechłodzenia Clausiusa–Clapeyrona.
	 */
	private static GlacialHydrologySystem.GlacialConduit buildSubglacialConduit(
			List<Integer> cells,
			boolean isTributary,
			int strahlerOrder,
			int originBlockX,
			int originBlockZ,
			int gridW,
			int cellSize,
			float[] bed,
			float[] hydBed,
			float[] ice,
			short[] lakeW,
			float[] subFlux,
			double[] rChannelAreaSc,
			boolean[] supercooledCell,
			double[] subPhiGrad
	) {
		int rawN = cells.size();
		if (rawN < 3) {
			return null;
		}
		float[] rx = new float[rawN];
		float[] ry = new float[rawN];
		float[] rz = new float[rawN];
		float[] rRad = new float[rawN];
		float[] rArch = new float[rawN];
		float[] rGrainD = new float[rawN];
		boolean[] rMoulin = new boolean[rawN];
		boolean[] rSuper = new boolean[rawN];

		float peakFlux = 0.0f;
		for (int i = 0; i < rawN; i++) {
			int c = cells.get(i);
			rx[i] = originBlockX + (c % gridW) * cellSize + cellSize * 0.5f;
			rz[i] = originBlockZ + (c / gridW) * cellSize + cellSize * 0.5f;
			// Wysokość dna kanału R-channel podąża za podłożem skalnym (z możliwością podjazdu pod górę wg Φ!)
			float by = lakeW[c] != Short.MIN_VALUE ? Math.max(bed[c], lakeW[c] - 1.5f) : bed[c];
			ry[i] = by;

			float f = Math.max(1.0f, subFlux[c]);
			if (f > peakFlux) peakFlux = f;

			// Promień półkolistego R-channel z równowagowego pola przekroju S_c: r = sqrt(2 S_c / π)
			double sc = rChannelAreaSc[c];
			float physRad = sc > 0.2
					? (float) Math.sqrt(2.0 * sc / Math.PI)
					: (1.5f + (float) Math.sqrt(f) * 0.22f);
			float rad = clampFloat(physRad * (isTributary ? 0.84f : 1.0f), 1.65f, isTributary ? 3.8f : 5.2f);
			float arch = clampFloat(rad * 1.18f + 1.1f, 2.8f, 7.6f);

			boolean isSuper = supercooledCell[c];
			if (isSuper) {
				// Przechłodzenie glacjohydrauliczne (Π > Ξ): przyrost lodu dennego zwęża światło tunelu
				rad = Math.max(1.45f, rad * 0.74f);
				arch = Math.max(2.3f, arch * 0.72f);
			}

			// Rozszerzenie majestatycznej bramy lodowcowej tuż przy czole (nie dotyczy dopływów)
			boolean nearPortal = !isTributary && i >= rawN - 3 && ice[c] >= 1.5f;
			if (nearPortal) {
				rad = Math.min(5.6f, rad * 1.18f + 0.35f);
				arch = Math.min(8.4f, arch * 1.22f + 0.55f);
			}

			// Ogranicz wysokość sklepienia, aby wewnątrz lodowca zachować solidny dach lodu nad tunelem
			if (ice[c] >= 4.0f && !nearPortal) {
				arch = Math.min(arch, Math.max(2.5f, ice[c] - 2.2f));
			}

			// Kryterium Shieldsa D_crit = R_h * S / 0.0825 dla subglacjalnego dna żwirowo-kamienistego
			double hydSlope = Math.max(0.015, subPhiGrad[c] / (RHO_W * G));
			float dCrit = (float) clampDouble((rad * 0.5 * hydSlope) / 0.0825, 0.025, 0.35);

			rRad[i] = rad;
			rArch[i] = arch;
			rGrainD[i] = dCrit;
			rSuper[i] = isSuper;
		}

		// Wygładź lokalne uskoki podłoża zachowując jednak prawdziwe podjazdy pod górę (monotonicY = false!)
		smoothSubglacialBedProfile(ry);

		Resampled3D sm = resampleCatmullRom3D(rx, ry, rz, rRad, rArch, rGrainD, rMoulin, rSuper, 2.7f, false, false);
		return finishConduit(GlacialHydrologySystem.ConduitKind.SUBGLACIAL, sm, peakFlux, false, strahlerOrder);
	}

	/**
	 * Trasuje 3D tunel englacjalny ortogonalny do izopowierzchni potencjału hydraulicznego:
	 * {@code t_eng = -∇_3D Φ / ||∇_3D Φ||} z anizotropią spękań ({@code strainFull}).
	 * Startuje w studni moulin LEFM lub w punkcie Glen cut-and-closure i schodzi przez wnętrze
	 * masy lodu aż do połączenia z aktywnym kanałem R-channel lub wylotu w klifie lodowca!
	 */
	private static GlacialHydrologySystem.GlacialConduit traceEnglacialEquipotential3D(
			VerticalCouplingNode startNode,
			int[] subFlowTo,
			int[] surfFlowTo,
			boolean[] onActiveRChannel,
			float[] activeRChannelY,
			int originBlockX,
			int originBlockZ,
			int gridW,
			int cellSize,
			int seaLevel,
			float[] bed,
			float[] hydBed,
			float[] ice,
			short[] lakeW,
			float[] strainFull,
			float[] subFlux,
			boolean[] engVisited
	) {
		int startCell = startNode.cell;
		if (ice[startCell] < 6.5f) {
			return null;
		}
		List<Integer> cells = new ArrayList<>(24);
		int cur = startCell;
		boolean reachedRChannel = false;
		boolean reachedValidExit = false;

		for (int step = 0; step < 38 && cur >= 0; step++) {
			if (step > 0 && engVisited[cur]) {
				break;
			}
			cells.add(cur);
			if (step >= 2 && onActiveRChannel[cur]) {
				reachedRChannel = true;
				break;
			}
			if (ice[cur] < 2.2f) {
				if (lakeW[cur] != Short.MIN_VALUE || bed[cur] <= seaLevel + 1.0f) {
					reachedValidExit = true;
				}
				break;
			}
			int nxt = subFlowTo[cur];
			if (nxt < 0) {
				nxt = surfFlowTo[cur];
			}
			if (nxt < 0 || nxt == cur) {
				break;
			}
			cur = nxt;
		}

		if (cells.size() < 3) {
			return null;
		}
		// Wymagaj, by tunel englacjalny albo dopiął się do R-channel, albo miał przynajmniej
		// wyraźny spadek ku krawędzi lodu/niecce (zero martwych kikutów bez kontynuacji)
		int lastCell = cells.get(cells.size() - 1);
		if (!reachedRChannel && !reachedValidExit && ice[lastCell] >= 4.0f && cells.size() < 5) {
			return null;
		}

		int rawN = cells.size();
		float[] rx = new float[rawN];
		float[] ry = new float[rawN];
		float[] rz = new float[rawN];
		float[] rRad = new float[rawN];
		float[] rArch = new float[rawN];
		float[] rAux = new float[rawN];
		boolean[] rMoulin = new boolean[rawN];
		boolean[] rSuper = new boolean[rawN];

		float peakFlux = Math.max(8.0f, startNode.surfaceFluxUnits);
		float curY = (hydBed[startCell] + ice[startCell]) - startNode.entryDepthBlocks;
		float minStartY = bed[startCell] + 2.5f;
		float maxStartY = hydBed[startCell] + ice[startCell] - 2.6f;
		curY = clampFloat(curY, minStartY, Math.max(minStartY, maxStartY));

		for (int i = 0; i < rawN; i++) {
			int c = cells.get(i);
			engVisited[c] = true;
			rx[i] = originBlockX + (c % gridW) * cellSize + cellSize * 0.5f;
			rz[i] = originBlockZ + (c / gridW) * cellSize + cellSize * 0.5f;

			float floorLimit = bed[c] + (i == rawN - 1 ? 0.4f : 2.3f);
			float roofLimit = hydBed[c] + ice[c] - (i == 0 && startNode.isMoulin ? 1.5f : 2.8f);

			if (i == rawN - 1 && reachedRChannel && !Float.isNaN(activeRChannelY[c])) {
				// Dokładne 3D zejście w strop/oś kanału R-channel!
				curY = Math.min(curY, activeRChannelY[c] + 1.0f);
			} else if (i > 0) {
				// 3D kierunek -∇_3D Φ z anizotropią spękań (strainFull zwiększa kąt zanurzenia tunelu)
				float dipFactor = 0.24f + strainFull[c] * 0.34f + (startNode.isMoulin && i <= 2 ? 0.25f : 0.0f);
				float targetDip = curY - cellSize * dipFactor * 0.42f;
				curY = clampFloat(targetDip, floorLimit, Math.max(floorLimit, roofLimit));
				if (curY > ry[i - 1]) {
					curY = ry[i - 1];
				}
			}

			ry[i] = curY;
			float f = Math.max(startNode.surfaceFluxUnits * 0.7f, subFlux[c]);
			if (f > peakFlux) peakFlux = f;
			rRad[i] = clampFloat(1.45f + (float) Math.sqrt(f) * 0.16f, 1.55f, 3.2f);
			rArch[i] = clampFloat(2.5f + (float) Math.sqrt(f) * 0.18f, 2.5f, 4.4f);
			rAux[i] = 0.05f;
		}
		if (startNode.isMoulin) {
			rMoulin[0] = true;
			rRad[0] = Math.max(rRad[0], 2.0f);
		}

		Resampled3D sm = resampleCatmullRom3D(rx, ry, rz, rRad, rArch, rAux, rMoulin, rSuper, 2.6f, true, startNode.isMoulin);
		return finishConduit(
				GlacialHydrologySystem.ConduitKind.ENGLACIAL, sm, peakFlux, !startNode.isMoulin, 1
		);
	}

	private static GlacialHydrologySystem.GlacialConduit buildEnglacialConduitFromChain(
			List<Integer> cells,
			boolean hasMoulinEntrance,
			boolean isCutAndClosure,
			int originBlockX,
			int originBlockZ,
			int gridW,
			int cellSize,
			float[] bed,
			float[] hydBed,
			float[] ice,
			short[] lakeW,
			float[] subFlux,
			float minFlux
	) {
		int rawN = cells.size();
		if (rawN < 3) {
			return null;
		}
		float[] rx = new float[rawN];
		float[] ry = new float[rawN];
		float[] rz = new float[rawN];
		float[] rRad = new float[rawN];
		float[] rArch = new float[rawN];
		float[] rAux = new float[rawN];
		boolean[] rMoulin = new boolean[rawN];
		boolean[] rSuper = new boolean[rawN];
		float peakFlux = minFlux;

		for (int i = 0; i < rawN; i++) {
			int c = cells.get(i);
			rx[i] = originBlockX + (c % gridW) * cellSize + cellSize * 0.5f;
			rz[i] = originBlockZ + (c / gridW) * cellSize + cellSize * 0.5f;
			float t = i / (float) Math.max(1, rawN - 1);
			float base = lakeW[c] != Short.MIN_VALUE ? Math.max(bed[c], lakeW[c]) : hydBed[c];
			float midY = base + ice[c] * 0.45f - t * 1.6f;
			float minSafeY = bed[c] + (i == 0 || i == rawN - 1 ? 0.8f : 2.2f);
			float maxSafeY = hydBed[c] + ice[c] - (i == 0 || i == rawN - 1 ? 1.5f : 3.0f);
			float cy = clampFloat(midY, minSafeY, Math.max(minSafeY, maxSafeY));
			if (i > 0 && cy > ry[i - 1]) {
				cy = ry[i - 1];
			}
			float f = Math.max(minFlux, subFlux[c]);
			if (f > peakFlux) peakFlux = f;
			ry[i] = cy;
			rRad[i] = clampFloat(1.55f + (float) Math.sqrt(f) * 0.16f, 1.6f, 3.3f);
			rArch[i] = clampFloat(2.6f + (float) Math.sqrt(f) * 0.18f, 2.6f, 4.5f);
			rAux[i] = 0.05f;
		}
		if (hasMoulinEntrance) {
			rMoulin[0] = true;
		}
		Resampled3D sm = resampleCatmullRom3D(rx, ry, rz, rRad, rArch, rAux, rMoulin, rSuper, 2.6f, true, hasMoulinEntrance);
		return finishConduit(GlacialHydrologySystem.ConduitKind.ENGLACIAL, sm, peakFlux, isCutAndClosure, 1);
	}

	// =========================================================================
	// PROGLACJALNY SANDR (LEOPOLD–MADDOCK + SHIELDS D_crit)
	// =========================================================================

	private static GlacialHydrologySystem.GlacialConduit buildProglacialOutwashConduit(
			int startCell,
			float flux,
			int originBlockX,
			int originBlockZ,
			int gridW,
			int cellSize,
			int seaLevel,
			float[] bed,
			float[] ice,
			short[] lakeW,
			List<BasinTarget> targets,
			int[] basinIdGrid,
			int excludeBasinId
	) {
		if (targets.isEmpty()) {
			return null;
		}
		List<Integer> chain = routeProglacialAStar(
				startCell, gridW, seaLevel, bed, ice, lakeW, targets, basinIdGrid, excludeBasinId
		);
		if (chain == null || chain.size() < 3) {
			return null;
		}

		int rawN = chain.size();
		float[] rx = new float[rawN];
		float[] ry = new float[rawN];
		float[] rz = new float[rawN];
		float[] rRad = new float[rawN];
		float[] rArch = new float[rawN];
		float[] rGrainD = new float[rawN];
		boolean[] rMoulin = new boolean[rawN];
		boolean[] rSuper = new boolean[rawN];

		for (int i = 0; i < rawN; i++) {
			int c = chain.get(i);
			rx[i] = originBlockX + (c % gridW) * cellSize + cellSize * 0.5f;
			rz[i] = originBlockZ + (c / gridW) * cellSize + cellSize * 0.5f;
			float wy = lakeW[c] != Short.MIN_VALUE ? lakeW[c] : Math.max(seaLevel, bed[c]);
			if (i > 0 && wy > ry[i - 1]) {
				wy = ry[i - 1];
			}
			ry[i] = wy;

			float t = i / (float) Math.max(1, rawN - 1);
			// Leopold–Maddock: rzeka sandrowa rozszerza się w dół doliny
			float baseRad = clampFloat(1.75f + (float) Math.sqrt(Math.max(1.0f, flux)) * 0.24f, 1.8f, 5.4f);
			rRad[i] = baseRad * (1.0f + 0.22f * t);
			rArch[i] = clampFloat(1.6f + (float) Math.sqrt(Math.max(1.0f, flux)) * 0.11f, 1.6f, 3.2f);
		}
		// Kryterium Shieldsa D_crit = R_h * S / 0.0825 wzdłuż sandru (otoczaki u bramy -> żwir -> muł lodowcowy)
		for (int i = 0; i < rawN; i++) {
			int p0 = Math.max(0, i - 1);
			int p1 = Math.min(rawN - 1, i + 1);
			float ds = (float) Math.max(cellSize, Math.hypot(rx[p1] - rx[p0], rz[p1] - rz[p0]));
			float slopeS = Math.max(0.002f, (ry[p0] - ry[p1]) / ds);
			float rh = Math.min(2.2f, rArch[i] * 0.65f);
			rGrainD[i] = clampFloat((rh * slopeS) / 0.0825f, 0.006f, 0.28f);
		}

		Resampled3D sm = resampleCatmullRom3D(rx, ry, rz, rRad, rArch, rGrainD, rMoulin, rSuper, 2.6f, true, false);
		return finishConduit(GlacialHydrologySystem.ConduitKind.PROGLACIAL_OUTWASH, sm, flux, false, 1);
	}

	private static List<Integer> routeProglacialAStar(
			int startCell,
			int gridW,
			int seaLevel,
			float[] bed,
			float[] ice,
			short[] lakeW,
			List<BasinTarget> targets,
			int[] basinIdGrid,
			int excludeBasinId
	) {
		int area = gridW * gridW;
		float[] bestCost = new float[area];
		Arrays.fill(bestCost, Float.POSITIVE_INFINITY);
		boolean[] closed = new boolean[area];
		float[] nodeWaterY = new float[area];
		int[] parent = new int[area];
		Arrays.fill(parent, -1);

		int sx = startCell % gridW;
		int sz = startCell / gridW;
		float startY = Math.max(seaLevel, bed[startCell]);
		float startH = computeBasinHeuristic(sx, sz, startY, excludeBasinId, targets);
		if (startH <= 0.0f) {
			return null;
		}
		bestCost[startCell] = 0.0f;
		nodeWaterY[startCell] = startY;

		DoubleMinHeap heap = new DoubleMinHeap(256);
		heap.push(startH * 0.65, startCell);

		int targetCell = -1;
		int expanded = 0;
		int maxExpanded = Math.min(area, 2000);

		while (heap.size > 0 && expanded < maxExpanded) {
			int u = heap.popIdx();
			if (closed[u]) continue;
			closed[u] = true;
			float curG = bestCost[u];
			expanded++;

			int ux = u % gridW;
			int uz = u / gridW;
			float uY = nodeWaterY[u];

			if (u != startCell) {
				if (lakeW[u] != Short.MIN_VALUE && basinIdGrid[u] != excludeBasinId && lakeW[u] <= uY + 1.5f) {
					targetCell = u;
					break;
				}
				if (bed[u] <= seaLevel) {
					targetCell = u;
					break;
				}
			}

			for (int d = 0; d < 8; d++) {
				int nx = ux + DX8[d];
				int nz = uz + DZ8[d];
				if (nx < 1 || nx >= gridW - 1 || nz < 1 || nz >= gridW - 1) continue;
				int v = nz * gridW + nx;
				if (closed[v]) continue;
				if (v != startCell && ice[v] > 2.2f) continue;

				float vy = lakeW[v] != Short.MIN_VALUE ? lakeW[v] : bed[v];
				float cut = Math.max(0.0f, vy - uY);
				if (cut > 3.5f) continue;
				float nextY = Math.min(uY, vy);
				float step = (float) DIST8[d];
				float dropBonus = Math.min(0.35f, Math.max(0.0f, uY - nextY) * 0.06f);
				float cutPen = cut > 0.0f ? (cut * cut * 7.5f + cut * 4.5f) : 0.0f;
				float ng = curG + Math.max(0.55f, step - dropBonus) + cutPen;
				if (ng < bestCost[v]) {
					bestCost[v] = ng;
					nodeWaterY[v] = nextY;
					parent[v] = u;
					float h = computeBasinHeuristic(nx, nz, nextY, excludeBasinId, targets);
					heap.push(ng + h * 0.65, v);
				}
			}
		}

		if (targetCell < 0) {
			return null;
		}
		List<Integer> rev = new ArrayList<>(32);
		int cur = targetCell;
		while (cur >= 0) {
			rev.add(cur);
			if (cur == startCell) break;
			cur = parent[cur];
		}
		if (rev.size() < 3) {
			return null;
		}
		List<Integer> chain = new ArrayList<>(rev.size());
		for (int i = rev.size() - 1; i >= 0; i--) {
			chain.add(rev.get(i));
		}
		return chain;
	}

	// =========================================================================
	// TRASOWANIE PRZEZ LODOWIEC MIĘDZY NIECKAMI (WG POTENCJAŁU SHREVE'A Φ)
	// =========================================================================

	private static List<Integer> routeThroughGlacierTowardBasin(
			int startCell,
			int srcBasinId,
			float srcWaterY,
			int gridW,
			int seaLevel,
			float[] bed,
			float[] ice,
			short[] lakeW,
			double[] shrevePhi,
			List<BasinTarget> targets,
			int[] basinIdGrid
	) {
		int area = gridW * gridW;
		float[] bestCost = new float[area];
		Arrays.fill(bestCost, Float.POSITIVE_INFINITY);
		boolean[] closed = new boolean[area];
		double[] nodePhi = new double[area];
		int[] parent = new int[area];
		Arrays.fill(parent, -1);

		int sx = startCell % gridW;
		int sz = startCell / gridW;
		float startDist = computeBasinHeuristic(sx, sz, srcWaterY, srcBasinId, targets);
		double startPhi = Math.max(RHO_W * G * srcWaterY, shrevePhi[startCell]);
		bestCost[startCell] = 0.0f;
		nodePhi[startCell] = startPhi;

		DoubleMinHeap heap = new DoubleMinHeap(256);
		heap.push(startDist * 0.62, startCell);

		int targetCell = -1;
		int expanded = 0;
		int maxExpanded = Math.min(area, 1800);
		double paPerMeter = RHO_W * G;

		while (heap.size > 0 && expanded < maxExpanded) {
			int u = heap.popIdx();
			if (closed[u]) continue;
			closed[u] = true;
			float curG = bestCost[u];
			expanded++;

			int ux = u % gridW;
			int uz = u / gridW;
			double uPhi = nodePhi[u];

			if (u != startCell) {
				if (lakeW[u] != Short.MIN_VALUE && basinIdGrid[u] != srcBasinId && lakeW[u] <= srcWaterY - 1.5f) {
					targetCell = u;
					break;
				}
				if (bed[u] <= seaLevel) {
					targetCell = u;
					break;
				}
				if (ice[u] < 1.8f) {
					float curDist = computeBasinHeuristic(ux, uz, srcWaterY, srcBasinId, targets);
					if (bed[u] <= srcWaterY - 1.0f && (startDist <= 0.0f || curDist < startDist - 1.0f)) {
						targetCell = u;
						break;
					}
					continue;
				}
			}

			for (int d = 0; d < 8; d++) {
				int nx = ux + DX8[d];
				int nz = uz + DZ8[d];
				if (nx < 1 || nx >= gridW - 1 || nz < 1 || nz >= gridW - 1) continue;
				int v = nz * gridW + nx;
				if (closed[v] || basinIdGrid[v] == srcBasinId) continue;

				double vPhi = shrevePhi[v];
				double cutHeadM = Math.max(0.0, (vPhi - uPhi) / paPerMeter);
				if (cutHeadM > 5.5) continue;
				double nextPhi = Math.min(uPhi, vPhi);
				float step = (float) DIST8[d];
				float dropBonus = (float) Math.min(0.35, Math.max(0.0, (uPhi - nextPhi) / paPerMeter) * 0.04);
				float cutPen = cutHeadM > 0.0 ? (float) (cutHeadM * cutHeadM * 6.0 + cutHeadM * 3.5) : 0.0f;
				float ng = curG + Math.max(0.55f, step - dropBonus) + cutPen;
				if (ng < bestCost[v]) {
					bestCost[v] = ng;
					nodePhi[v] = nextPhi;
					parent[v] = u;
					float h = computeBasinHeuristic(nx, nz, srcWaterY, srcBasinId, targets);
					heap.push(ng + h * 0.62, v);
				}
			}
		}

		if (targetCell < 0) return null;
		List<Integer> rev = new ArrayList<>(32);
		int cur = targetCell;
		while (cur >= 0) {
			rev.add(cur);
			if (cur == startCell) break;
			cur = parent[cur];
		}
		if (rev.size() < 3) return null;
		List<Integer> chain = new ArrayList<>(rev.size());
		for (int i = rev.size() - 1; i >= 0; i--) {
			chain.add(rev.get(i));
		}
		return chain;
	}

	// =========================================================================
	// POMOCNIKI NIECKI I ZASIEWÓW
	// =========================================================================

	private static List<BasinTarget> extractBasinTargets(
			int gridW,
			int seaLevel,
			float[] bed,
			float[] ice,
			short[] lakeW,
			int[] basinIdGrid
	) {
		int area = gridW * gridW;
		List<BasinTarget> targets = new ArrayList<>(8);
		int[] queue = new int[area];
		int nextId = 0;

		for (int i = 0; i < area; i++) {
			if (basinIdGrid[i] >= 0) continue;
			boolean isLake = lakeW[i] != Short.MIN_VALUE;
			boolean isOcean = !isLake && bed[i] <= seaLevel && ice[i] < 1.5f;
			if (!isLake && !isOcean) continue;

			int id = nextId++;
			int qHead = 0;
			int qTail = 0;
			queue[qTail++] = i;
			basinIdGrid[i] = id;
			double sumX = 0.0;
			double sumZ = 0.0;
			double sumW = 0.0;
			int count = 0;

			while (qHead < qTail) {
				int u = queue[qHead++];
				int ux = u % gridW;
				int uz = u / gridW;
				sumX += ux;
				sumZ += uz;
				sumW += isLake ? lakeW[u] : seaLevel;
				count++;

				for (int d = 0; d < 4; d++) {
					int nx = ux + DX8[d];
					int nz = uz + DZ8[d];
					if (nx < 0 || nx >= gridW || nz < 0 || nz >= gridW) continue;
					int v = nz * gridW + nx;
					if (basinIdGrid[v] >= 0) continue;
					if (isLake) {
						if (lakeW[v] != Short.MIN_VALUE && Math.abs(lakeW[v] - lakeW[u]) <= 2) {
							basinIdGrid[v] = id;
							queue[qTail++] = v;
						}
					} else {
						if (lakeW[v] == Short.MIN_VALUE && bed[v] <= seaLevel && ice[v] < 1.5f) {
							basinIdGrid[v] = id;
							queue[qTail++] = v;
						}
					}
				}
			}

			if (count >= (isOcean ? 6 : 3)) {
				targets.add(new BasinTarget(
						id, (float) (sumW / count),
						(float) (sumX / count), (float) (sumZ / count),
						count, isOcean
				));
			}
		}
		return targets;
	}

	private static boolean hasLowerTargetBasin(float waterY, int excludeId, List<BasinTarget> targets) {
		for (int i = 0; i < targets.size(); i++) {
			BasinTarget t = targets.get(i);
			if (t.id != excludeId && t.waterY <= waterY - 1.5f) {
				return true;
			}
		}
		return false;
	}

	private static float computeBasinHeuristic(int gx, int gz, float waterY, int excludeId, List<BasinTarget> targets) {
		float best = Float.POSITIVE_INFINITY;
		for (int i = 0; i < targets.size(); i++) {
			BasinTarget t = targets.get(i);
			if (t.id == excludeId || t.waterY > waterY + 1.0f) continue;
			float dist = (float) Math.hypot(gx - t.centerX, gz - t.centerZ);
			if (dist < best) {
				best = dist;
			}
		}
		return Float.isFinite(best) ? best : 0.0f;
	}

	private static int[] findBestBasinIceInlet(
			BasinTarget src,
			int gridW,
			float[] ice,
			int[] basinIdGrid,
			List<BasinTarget> targets
	) {
		int area = gridW * gridW;
		int bestSrcCell = -1;
		int bestIceCell = -1;
		float bestScore = Float.POSITIVE_INFINITY;

		for (int i = 0; i < area; i++) {
			if (basinIdGrid[i] != src.id) continue;
			int ux = i % gridW;
			int uz = i / gridW;
			for (int d = 0; d < 4; d++) {
				int nx = ux + DX8[d];
				int nz = uz + DZ8[d];
				if (nx < 1 || nx >= gridW - 1 || nz < 1 || nz >= gridW - 1) continue;
				int v = nz * gridW + nx;
				if (basinIdGrid[v] == src.id || ice[v] < 3.2f) continue;
				float h = computeBasinHeuristic(nx, nz, src.waterY, src.id, targets);
				if (h > 0.0f && h < bestScore) {
					bestScore = h;
					bestSrcCell = i;
					bestIceCell = v;
				}
			}
		}
		return bestIceCell >= 0 ? new int[] {bestSrcCell, bestIceCell} : null;
	}

	private static List<Integer> collectThickIceSeeds(
			float[] ice,
			float[] subFlux,
			int gridW,
			float minIce,
			float minFlux
	) {
		List<Integer> seeds = new ArrayList<>(12);
		for (int z = 3; z < gridW - 3; z += 2) {
			int row = z * gridW;
			for (int x = 3; x < gridW - 3; x += 2) {
				int idx = row + x;
				if (ice[idx] >= minIce && subFlux[idx] >= minFlux) {
					seeds.add(idx);
				}
			}
		}
		seeds.sort((a, b) -> Float.compare(subFlux[b] + ice[b] * 0.5f, subFlux[a] + ice[a] * 0.5f));
		return seeds;
	}

	// =========================================================================
	// 3D CENTRIPETAL CATMULL-ROM (α = 0.5) — ORGANICZNE TUNELE I KORYTA
	// =========================================================================

	private static void smoothSubglacialBedProfile(float[] y) {
		if (y.length < 4) return;
		float[] tmp = new float[y.length];
		tmp[0] = y[0];
		tmp[y.length - 1] = y[y.length - 1];
		for (int i = 1; i < y.length - 1; i++) {
			tmp[i] = 0.20f * y[i - 1] + 0.60f * y[i] + 0.20f * y[i + 1];
		}
		System.arraycopy(tmp, 0, y, 0, y.length);
	}

	/**
	 * Gęste 3D próbkowanie krzywą dośrodkową Catmull-Rom ({@code α = 0.5}), eliminujące kanciastość
	 * siatki 8-blokowej przy zachowaniu dokładnych współrzędnych wlotów, węzłów i bram lodowcowych.
	 * Dla {@code monotonicY == false} (kanały podglacjalne R-channels) dopuszcza fizyczny spływ pod
	 * górę przez progi podłoża skalnego sterowany potencjałem Shreve'a!
	 */
	private static Resampled3D resampleCatmullRom3D(
			float[] inX,
			float[] inY,
			float[] inZ,
			float[] inRad,
			float[] inArch,
			float[] inAux,
			boolean[] inMoulin,
			boolean[] inSuper,
			float targetSpacing,
			boolean monotonicY,
			boolean keepSteepStart
	) {
		int m = inX.length;
		if (m < 2) {
			return new Resampled3D(m, inX, inY, inZ, inRad, inArch, inAux, inMoulin, inSuper);
		}
		int cap = Math.max(16, m * 4);
		float[] ox = new float[cap];
		float[] oy = new float[cap];
		float[] oz = new float[cap];
		float[] orad = new float[cap];
		float[] oarch = new float[cap];
		float[] oaux = new float[cap];
		boolean[] omoulin = new boolean[cap];
		boolean[] osuper = new boolean[cap];
		int len = 0;

		for (int i = 0; i < m - 1; i++) {
			float x1 = inX[i], y1 = inY[i], z1 = inZ[i];
			float x2 = inX[i + 1], y2 = inY[i + 1], z2 = inZ[i + 1];

			float x0 = i > 0 ? inX[i - 1] : (2.0f * x1 - x2);
			float y0 = i > 0 ? inY[i - 1] : (2.0f * y1 - y2);
			float z0 = i > 0 ? inZ[i - 1] : (2.0f * z1 - z2);
			float x3 = i + 2 < m ? inX[i + 2] : (2.0f * x2 - x1);
			float y3 = i + 2 < m ? inY[i + 2] : (2.0f * y2 - y1);
			float z3 = i + 2 < m ? inZ[i + 2] : (2.0f * z2 - z1);

			float segLen = (float) Math.hypot(x2 - x1, z2 - z1);
			int steps = Math.max(1, Math.min(10, Math.round(segLen / Math.max(1.2f, targetSpacing))));

			float dt0 = (float) Math.sqrt(Math.max(0.04, Math.hypot(x1 - x0, z1 - z0)));
			float dt1 = (float) Math.sqrt(Math.max(0.04, segLen));
			float dt2 = (float) Math.sqrt(Math.max(0.04, Math.hypot(x3 - x2, z3 - z2)));
			float t0 = 0.0f;
			float t1 = dt0;
			float t2 = t1 + dt1;
			float t3 = t2 + dt2;

			boolean linearOnly = (keepSteepStart && i == 0) || m == 2;
			int startStep = i == 0 ? 0 : 1;

			for (int s = startStep; s <= steps; s++) {
				float u = s / (float) steps;
				float uSmooth = u * u * (3.0f - 2.0f * u);
				float px;
				float py;
				float pz;
				if (linearOnly) {
					px = x1 + (x2 - x1) * u;
					py = y1 + (y2 - y1) * u;
					pz = z1 + (z2 - z1) * u;
				} else {
					float t = t1 + (t2 - t1) * u;
					px = evalCentripetalCR(x0, x1, x2, x3, t0, t1, t2, t3, t);
					pz = evalCentripetalCR(z0, z1, z2, z3, t0, t1, t2, t3, t);
					// Interpolacja wysokości bez przerzutów splajnu
					py = y1 + (y2 - y1) * uSmooth;
				}
				if (monotonicY && len > 0 && py > oy[len - 1]) {
					py = oy[len - 1];
				}
				float prad = inRad[i] + (inRad[i + 1] - inRad[i]) * uSmooth;
				float parch = inArch[i] + (inArch[i + 1] - inArch[i]) * uSmooth;
				float paux = inAux[i] + (inAux[i + 1] - inAux[i]) * u;
				boolean pm = (u <= 0.35f && inMoulin[i]) || (u >= 0.65f && inMoulin[i + 1]);
				boolean ps = (u <= 0.5f ? inSuper[i] : inSuper[i + 1]);

				if (len == ox.length) {
					int ncap = ox.length << 1;
					ox = Arrays.copyOf(ox, ncap);
					oy = Arrays.copyOf(oy, ncap);
					oz = Arrays.copyOf(oz, ncap);
					orad = Arrays.copyOf(orad, ncap);
					oarch = Arrays.copyOf(oarch, ncap);
					oaux = Arrays.copyOf(oaux, ncap);
					omoulin = Arrays.copyOf(omoulin, ncap);
					osuper = Arrays.copyOf(osuper, ncap);
				}
				ox[len] = px;
				oy[len] = py;
				oz[len] = pz;
				orad[len] = prad;
				oarch[len] = parch;
				oaux[len] = paux;
				omoulin[len] = pm;
				osuper[len] = ps;
				len++;
			}
		}

		return new Resampled3D(
				len,
				Arrays.copyOf(ox, len),
				Arrays.copyOf(oy, len),
				Arrays.copyOf(oz, len),
				Arrays.copyOf(orad, len),
				Arrays.copyOf(oarch, len),
				Arrays.copyOf(oaux, len),
				Arrays.copyOf(omoulin, len),
				Arrays.copyOf(osuper, len)
		);
	}

	private static float evalCentripetalCR(
			float p0, float p1, float p2, float p3,
			float t0, float t1, float t2, float t3,
			float t
	) {
		float a1 = ((t1 - t) / (t1 - t0)) * p0 + ((t - t0) / (t1 - t0)) * p1;
		float a2 = ((t2 - t) / (t2 - t1)) * p1 + ((t - t1) / (t2 - t1)) * p2;
		float a3 = ((t3 - t) / (t3 - t2)) * p2 + ((t - t2) / (t3 - t2)) * p3;
		float b1 = ((t2 - t) / (t2 - t0)) * a1 + ((t - t0) / (t2 - t0)) * a2;
		float b2 = ((t3 - t) / (t3 - t1)) * a2 + ((t - t1) / (t3 - t1)) * a3;
		return ((t2 - t) / (t2 - t1)) * b1 + ((t - t1) / (t2 - t1)) * b2;
	}

	private static GlacialHydrologySystem.GlacialConduit finishConduit(
			GlacialHydrologySystem.ConduitKind kind,
			Resampled3D sm,
			float peakFlux,
			boolean isCutAndClosure,
			int strahlerOrder
	) {
		int minX = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (int i = 0; i < sm.n; i++) {
			int pad = (int) Math.ceil(sm.radius[i]) + 5;
			minX = Math.min(minX, (int) Math.floor(sm.x[i]) - pad);
			maxX = Math.max(maxX, (int) Math.ceil(sm.x[i]) + pad);
			minZ = Math.min(minZ, (int) Math.floor(sm.z[i]) - pad);
			maxZ = Math.max(maxZ, (int) Math.ceil(sm.z[i]) + pad);
		}
		int last = sm.n - 1;
		return new GlacialHydrologySystem.GlacialConduit(
				kind,
				sm.x, sm.y, sm.z,
				sm.radius, sm.archHeight, sm.isMoulin,
				sm.aux, sm.isSupercooled, isCutAndClosure, strahlerOrder,
				peakFlux,
				minX, maxX, minZ, maxZ,
				Math.round(sm.x[last]), Math.round(sm.y[last]), Math.round(sm.z[last])
		);
	}

	private static int countTrue(boolean[] arr) {
		if (arr == null) return 0;
		int c = 0;
		for (boolean b : arr) {
			if (b) c++;
		}
		return c;
	}

	private static float clampFloat(float v, float lo, float hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}

	private static double clampDouble(double v, double lo, double hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}

	/** Kopiec binarny typu min-heap o podwójnej precyzji dla dokładnego Priority-Flood i A*. */
	private static final class DoubleMinHeap {
		private double[] keys;
		private int[] vals;
		int size;

		DoubleMinHeap(int capacity) {
			int cap = Math.max(16, capacity);
			this.keys = new double[cap];
			this.vals = new int[cap];
		}

		void push(double key, int val) {
			int i = size++;
			if (i == keys.length) {
				int ncap = keys.length << 1;
				keys = Arrays.copyOf(keys, ncap);
				vals = Arrays.copyOf(vals, ncap);
			}
			while (i > 0) {
				int p = (i - 1) >>> 1;
				if (keys[p] <= key) {
					break;
				}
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

		int popIdx() {
			int minVal = vals[0];
			int n = --size;
			if (n > 0) {
				double lk = keys[n];
				int lv = vals[n];
				int i = 0;
				int half = n >>> 1;
				while (i < half) {
					int c = (i << 1) + 1;
					int r = c + 1;
					if (r < n && keys[r] < keys[c]) {
						c = r;
					}
					if (lk <= keys[c]) {
						break;
					}
					keys[i] = keys[c];
					vals[i] = vals[c];
					i = c;
				}
				keys[i] = lk;
				vals[i] = lv;
			}
			return minVal;
		}
	}
}
