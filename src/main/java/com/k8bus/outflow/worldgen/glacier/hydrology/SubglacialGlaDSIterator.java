package com.k8bus.outflow.worldgen.glacier.hydrology;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;

import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.A_GLEN;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.BASAL_SLIDE_U_B;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.CAVITY_H_R;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.CAVITY_L_R;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.C_T;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.C_W;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.G;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.GLADS_ITERATIONS;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.K_CONDUIT;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.K_C_CREEP;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.K_SHEET;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.L_F;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.RHO_I;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.RHO_W;

/**
 * Iteracyjny sprzężony solver warstwy podglacjalnej GlaDS:
 * potencjał Shreve'a {@code Φ = ρ_w g z_b + f ρ_i g H} z dynamicznym współczynnikiem flotacji {@code f},
 * warstwa kawern (linked-cavity sheet {@code h}), kanały Röthlisbergera {@code S_c}, przechłodzenie
 * Clausiusa–Clapeyrona ({@code Π > Ξ}) oraz sprzężenie zwrotne ciśnienia ({@code ∂p_w/∂Q < 0}).
 */
final class SubglacialGlaDSIterator {
	private SubglacialGlaDSIterator() {
	}

	static final class SubglacialFieldResult {
		final double[] shrevePhi;
		final int[] subFlowTo;
		final double[] subPhiGrad;
		final int[] subTopo;
		final int subTopoLen;
		final double[] qSubM3s;
		final float[] subFluxUnits;
		final double[] rChannelAreaSc;
		final boolean[] supercooledCell;

		SubglacialFieldResult(
				double[] shrevePhi,
				int[] subFlowTo,
				double[] subPhiGrad,
				int[] subTopo,
				int subTopoLen,
				double[] qSubM3s,
				float[] subFluxUnits,
				double[] rChannelAreaSc,
				boolean[] supercooledCell
		) {
			this.shrevePhi = shrevePhi;
			this.subFlowTo = subFlowTo;
			this.subPhiGrad = subPhiGrad;
			this.subTopo = subTopo;
			this.subTopoLen = subTopoLen;
			this.qSubM3s = qSubM3s;
			this.subFluxUnits = subFluxUnits;
			this.rChannelAreaSc = rChannelAreaSc;
			this.supercooledCell = supercooledCell;
		}
	}

	static SubglacialFieldResult solve(
			int gridW,
			double cellSizeM,
			double cellAreaM2,
			float[] bed,
			float[] ice,
			short[] lakeW,
			float[] zoneFull,
			double[] moulinInjectionM3s,
			float[] moulinInjectionUnits
	) {
		int area = gridW * gridW;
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
				double interior = WorldgenMath.clamp((ice[i] - 0.8) / 6.0, 0.0, 1.0);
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
			subTopoLen = GlacialPotentialDagSolver.buildEpsilonPotentialDAG(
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
					double channelDrop = WorldgenMath.clamp(nEq / Math.max(2.0e4, pIce[i]), 0.08, 0.48);
					double fluxDrop = WorldgenMath.clamp(Math.log1p(subFluxUnits[i] * 0.09) * 0.14, 0.0, 0.28);
					targetF = WorldgenMath.clamp(0.84 - Math.max(channelDrop, fluxDrop), 0.44, 0.82);
				} else {
					// Reżim rozproszonej warstwy kawern (wysokie ciśnienie p_w, f ≈ 0.84..0.93)
					double interior = WorldgenMath.clamp((h - 1.0) / 8.0, 0.0, 1.0);
					targetF = isSupercooled
							? WorldgenMath.clamp(0.86 + 0.08 * interior, 0.72, 0.95)
							: WorldgenMath.clamp(0.55 + 0.34 * interior, 0.45, 0.91);
				}
				// Tłumiona aktualizacja punktu stałego (gwarancja zbieżności bez oscylacji)
				flotationF[i] = 0.55 * flotationF[i] + 0.45 * targetF;
			}
		}

		return new SubglacialFieldResult(
				shrevePhi, subFlowTo, subPhiGrad, subTopo, subTopoLen,
				qSubM3s, subFluxUnits, rChannelAreaSc, supercooledCell
		);
	}
}
