package com.k8bus.outflow.worldgen.glacier.hydrology;

import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.A_GLEN;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.DX8;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.DZ8;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.G;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.K_IC_ICE;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.L_F;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.RHO_I;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.RHO_W;

/**
 * Główny orkiestrator 3-warstwowego sprzężonego drenażu lodowcowego GlaDS:
 * <ol>
 *   <li>Ekstrakcja niecek docelowych (jeziora + ocean) na siatce SIA.</li>
 *   <li>Warstwa 1: Drenaż supraglacjalny ({@code Φ_sup = ρ_w g z_s}), erozja termiczna {@code m_inc},
 *       hydroszczelinowanie LEFM (moulins) oraz mechanizm cut-and-closure Glena.</li>
 *   <li>Warstwa 3: Sprzężony solver podglacjalny ({@link SubglacialGlaDSIterator}) + ekstrakcja
 *       dendrytycznego drzewa kanałów R-channels (pnie i dopływy) i bram lodowcowych z sandrami.</li>
 *   <li>Warstwa 2: 3D tunele englacjalne ({@code -∇_3D Φ}) łączące moulins / cut-and-closure z R-channels.</li>
 *   <li>Połączenia między nieckami przez lodowiec (górne jezioro zaporowe -> niższa niecka / ocean).</li>
 * </ol>
 */
final class GlacialGlaDSSolver {
	private static final Logger LOGGER = LoggerFactory.getLogger("outflow-glacial-algebra");
	private static final AtomicInteger LOGGED_GLACIERS = new AtomicInteger(0);

	private GlacialGlaDSSolver() {
	}

	static GlacialHydrologyData solveCoupledGlaDS(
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
			return GlacialHydrologyData.EMPTY;
		}

		List<GlacialConduit> conduits = new ArrayList<>(16);
		int supraCount = 0;
		int englacialCount = 0;
		int subglacialCount = 0;
		int proglacialCount = 0;
		int moulinCount = 0;
		int cutClosureCount = 0;
		int supercooledSegCount = 0;

		// 0. Ekstrakcja niecek docelowych (jeziora na siatce SIA + ocean)
		int[] basinIdGrid = new int[area];
		Arrays.fill(basinIdGrid, -1);
		List<GlacialBasinRouter.BasinTarget> basinTargets = GlacialBasinRouter.extractBasinTargets(
				gridW, seaLevel, bed, ice, lakeW, basinIdGrid
		);

		// 1. Warstwa 1: Drenaż supraglacjalny (Φ_sup = ρ_w g z_s)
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
		int surfTopoLen = GlacialPotentialDagSolver.buildEpsilonPotentialDAG(
				surfPhi, ice, lakeW, gridW, 1.4f, cellSizeM, surfFlowTo, surfSlope, surfTopo
		);

		double[] mSurfRate = new double[area];
		double[] qSupM3s = new double[area];
		float[] surfFluxUnits = new float[area];
		for (int i = 0; i < surfTopoLen; i++) {
			int v = surfTopo[i];
			float h = ice[v];
			double meltRate = 0.0;
			float fluxUnitYield = 0.0f;
			if (h >= 1.8f && zoneFull[v] <= 0.36f) {
				float abl = Math.max(0.0f, 0.36f - zoneFull[v]);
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

		// Erozja termiczna m_inc = (ρ_w g R_h S v) / (ρ_i L_f) vs ablacja m_surf
		float[] supraIncisionDepth = new float[area];
		for (int i = 0; i < area; i++) {
			double q = qSupM3s[i];
			if (q <= 1.0e-5 || ice[i] < 1.8f) {
				continue;
			}
			double slopeS = Math.max(0.004, surfSlope[i] / (RHO_W * G));
			double qEff = q * 18.0;
			double depthH = Math.min(3.5, 0.28 * Math.pow(qEff, 0.36));
			double widthW = Math.max(1.2, 1.4 * Math.pow(qEff, 0.48));
			double rh = (widthW * depthH) / Math.max(0.5, widthW + 2.0 * depthH);
			double velV = (1.0 / 0.014) * Math.pow(rh, 2.0 / 3.0) * Math.sqrt(slopeS);
			double mInc = (RHO_W * G * rh * slopeS * velV) / (RHO_I * L_F);
			double mAbl = Math.max(1.0e-7, mSurfRate[i]);
			double incRatio = mInc / mAbl;
			if (incRatio > 0.65) {
				float canyonDepth = (float) WorldgenMath.clamp(1.15 + Math.log1p(Math.max(0.0, incRatio - 0.5)) * 1.15, 1.15, 4.6);
				supraIncisionDepth[i] = Math.min(canyonDepth, Math.max(1.0f, ice[i] * 0.42f));
			}
		}

		float minSupraFlux = isLitho ? 12.5f : 8.0f;
		boolean[] supraVisited = new boolean[area];
		List<Integer> supraHeads = GlacialPotentialDagSolver.collectFlowHeads(
				surfFluxUnits, surfFlowTo, ice, gridW, minSupraFlux, 2.2f
		);
		supraHeads.sort((a, b) -> Float.compare(surfFluxUnits[b], surfFluxUnits[a]));
		int maxSupra = isLitho ? 8 : 5;

		double[] moulinInjectionM3s = new double[area];
		float[] moulinInjectionUnits = new float[area];
		List<GlacialConduitBuilder.VerticalCouplingNode> couplingNodes = new ArrayList<>(8);

		for (int hi = 0; hi < supraHeads.size() && supraCount < maxSupra; hi++) {
			int startCell = supraHeads.get(hi);
			if (supraVisited[startCell]) {
				continue;
			}
			List<Integer> chain = GlacialPotentialDagSolver.traceDownstreamChain(
					startCell, surfFlowTo, ice, 1.4f, 52, supraVisited
			);
			if (chain.size() < 3) {
				continue;
			}

			int couplingIdx = -1;
			boolean couplingIsMoulin = false;
			float couplingEntryDepth = 3.0f;

			for (int k = 2; k < chain.size(); k++) {
				int c = chain.get(k);
				float h = ice[c];
				if (h < 7.5f) {
					continue;
				}
				// 1) Kryterium LEFM hydroszczelinowania
				double sigmaXX = strainFull[c] * 3.8e5;
				double dCrev = Math.min(h * 0.42, Math.max(2.0, supraIncisionDepth[c] + 2.8 * strainFull[c]));
				double fillFrac = WorldgenMath.clamp(0.72 + Math.min(0.28, surfFluxUnits[c] * 0.012), 0.72, 1.0);
				double hw = dCrev * fillFrac;
				double netStress = sigmaXX - RHO_I * G * dCrev + RHO_W * G * hw;
				double kI = netStress > 0.0 ? 1.12 * netStress * Math.sqrt(Math.PI * dCrev) : 0.0;

				if (kI > K_IC_ICE && (strainFull[c] >= 0.16f || h >= 11.5f)) {
					couplingIdx = k;
					couplingIsMoulin = true;
					couplingEntryDepth = (float) Math.min(h * 0.65, Math.max(3.5, dCrev));
					break;
				}

				// 2) Mechanizm Cut-and-Closure (prawo płynięcia Glena ε̇ = A_Glen τ^3)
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

			GlacialConduit pro = null;
			if (couplingIdx < 0) {
				int endCell = chain.get(endK);
				if (lakeW[endCell] == Short.MIN_VALUE && bed[endCell] > seaLevel - 0.5f) {
					pro = GlacialConduitBuilder.buildProglacialOutwashConduit(
							endCell, Math.max(8.0f, surfFluxUnits[endCell]),
							originBlockX, originBlockZ, gridW, cellSize,
							seaLevel, bed, ice, lakeW, basinTargets, basinIdGrid, -1
					);
					if (pro == null) {
						continue;
					}
				}
			}

			GlacialConduit supra = GlacialConduitBuilder.buildSupraglacialConduit(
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
					couplingNodes.add(new GlacialConduitBuilder.VerticalCouplingNode(
							cCell, (float) injQ, injU, couplingIsMoulin, couplingEntryDepth
					));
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

		// 2. Warstwa 3: Sprzężony solver podglacjalny GlaDS
		SubglacialGlaDSIterator.SubglacialFieldResult subField = SubglacialGlaDSIterator.solve(
				gridW, cellSizeM, cellAreaM2, bed, ice, lakeW, zoneFull,
				moulinInjectionM3s, moulinInjectionUnits
		);

		// 2B. Ekstrakcja dendrytycznego drzewa R-channels + bramy lodowcowe + sandr proglacjalny
		float minSubFlux = isLitho ? 18.0f : 11.5f;
		int[] subStrahler = GlacialPotentialDagSolver.computeStrahlerOrders(
				subField.subFlowTo, subField.subTopo, subField.subTopoLen, subField.subFluxUnits, minSubFlux * 0.45f
		);
		boolean[] subClaimed = new boolean[area];
		boolean[] onActiveRChannel = new boolean[area];
		float[] activeRChannelY = new float[area];
		Arrays.fill(activeRChannelY, Float.NaN);

		List<Integer> subOutlets = GlacialPotentialDagSolver.collectSubglacialPortals(
				subField.subFluxUnits, subField.subFlowTo, ice, gridW, minSubFlux
		);
		subOutlets.sort((a, b) -> Float.compare(subField.subFluxUnits[b], subField.subFluxUnits[a]));
		int maxSubTrunks = isLitho ? 6 : 4;
		int maxSubBranches = isLitho ? 6 : 4;
		int addedBranches = 0;

		for (int oi = 0; oi < subOutlets.size() && subglacialCount < maxSubTrunks; oi++) {
			int portalCell = subOutlets.get(oi);
			if (subClaimed[portalCell]) {
				continue;
			}
			List<Integer> trunk = GlacialPotentialDagSolver.traceUpstreamHeavyPath(
					portalCell, subField.subFlowTo, subField.subFluxUnits, ice, gridW, 3.2f, 60, subClaimed
			);
			if (trunk.size() < 3) {
				continue;
			}

			int termCell = trunk.get(trunk.size() - 1);
			GlacialConduit pro = null;
			if (lakeW[termCell] == Short.MIN_VALUE && bed[termCell] > seaLevel - 0.5f) {
				pro = GlacialConduitBuilder.buildProglacialOutwashConduit(
						termCell, subField.subFluxUnits[termCell],
						originBlockX, originBlockZ, gridW, cellSize,
						seaLevel, bed, ice, lakeW, basinTargets, basinIdGrid, -1
				);
				if (pro == null) {
					continue;
				}
			}

			int trunkOrder = Math.max(1, subStrahler[termCell]);
			GlacialConduit sub = GlacialConduitBuilder.buildSubglacialConduit(
					trunk, false, trunkOrder,
					originBlockX, originBlockZ, gridW, cellSize,
					bed, hydBed, ice, lakeW, subField.subFluxUnits,
					subField.rChannelAreaSc, subField.supercooledCell, subField.subPhiGrad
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

			// Dendrytyczne dopływy R-channel wpadające dokładnie w węzeł głównego pnia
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
					if (subClaimed[cand] || subField.subFlowTo[cand] != juncCell) continue;
					if (ice[cand] >= 4.0f && subField.subFluxUnits[cand] > bestTribFlux) {
						bestTribFlux = subField.subFluxUnits[cand];
						bestTrib = cand;
					}
				}
				if (bestTrib < 0) {
					continue;
				}
				List<Integer> trib = GlacialPotentialDagSolver.traceUpstreamHeavyPath(
						bestTrib, subField.subFlowTo, subField.subFluxUnits, ice, gridW, 3.8f, 36, subClaimed
				);
				if (trib.size() < 2) {
					continue;
				}
				trib.add(juncCell);
				GlacialConduit tribConduit = GlacialConduitBuilder.buildSubglacialConduit(
						trib, true, Math.max(1, subStrahler[bestTrib]),
						originBlockX, originBlockZ, gridW, cellSize,
						bed, hydBed, ice, lakeW, subField.subFluxUnits,
						subField.rChannelAreaSc, subField.supercooledCell, subField.subPhiGrad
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

		// 3. Warstwa 2: Drenaż englacjalny 3D (t_eng = -∇_3D Φ / ||∇_3D Φ||)
		boolean[] engVisited = new boolean[area];
		int maxEnglacial = isLitho ? 7 : 5;

		for (int ci = 0; ci < couplingNodes.size() && englacialCount < maxEnglacial; ci++) {
			GlacialConduitBuilder.VerticalCouplingNode node = couplingNodes.get(ci);
			GlacialConduit eng = GlacialConduitBuilder.traceEnglacialEquipotential3D(
					node, subField.subFlowTo, surfFlowTo, onActiveRChannel, activeRChannelY,
					originBlockX, originBlockZ, gridW, cellSize, seaLevel,
					bed, hydBed, ice, lakeW, strainFull, subField.subFluxUnits, engVisited
			);
			if (eng != null && eng.intersectsBox(macroMinX - 16, macroMaxX + 16, macroMinZ - 16, macroMaxZ + 16)) {
				conduits.add(eng);
				englacialCount++;
			}
		}

		if (englacialCount < 2 && maxIce >= 11.5f) {
			List<Integer> thickSeeds = GlacialBasinRouter.collectThickIceSeeds(
					ice, subField.subFluxUnits, gridW, 11.5f, isLitho ? 11.0f : 7.5f
			);
			for (int ti = 0; ti < thickSeeds.size() && englacialCount < 2; ti++) {
				int seedCell = thickSeeds.get(ti);
				if (engVisited[seedCell]) continue;
				GlacialConduitBuilder.VerticalCouplingNode synthetic = new GlacialConduitBuilder.VerticalCouplingNode(
						seedCell, (float) Math.max(0.02, subField.qSubM3s[seedCell]),
						Math.max(8.0f, subField.subFluxUnits[seedCell]), false, ice[seedCell] * 0.48f
				);
				GlacialConduit eng = GlacialConduitBuilder.traceEnglacialEquipotential3D(
						synthetic, subField.subFlowTo, surfFlowTo, onActiveRChannel, activeRChannelY,
						originBlockX, originBlockZ, gridW, cellSize, seaLevel,
						bed, hydBed, ice, lakeW, strainFull, subField.subFluxUnits, engVisited
				);
				if (eng != null && eng.intersectsBox(macroMinX - 16, macroMaxX + 16, macroMinZ - 16, macroMaxZ + 16)) {
					conduits.add(eng);
					englacialCount++;
				}
			}
		}

		// 4. Połączenia między nieckami przez lodowiec (górne jezioro zaporowe -> niższa niecka)
		if (basinTargets.size() >= 2) {
			int maxThroughGlacier = isLitho ? 4 : 3;
			int throughAdded = 0;
			for (int bi = 0; bi < basinTargets.size() && throughAdded < maxThroughGlacier; bi++) {
				GlacialBasinRouter.BasinTarget src = basinTargets.get(bi);
				if (src.isOcean || !GlacialBasinRouter.hasLowerTargetBasin(src.waterY, src.id, basinTargets)) {
					continue;
				}
				int[] inletPair = GlacialBasinRouter.findBestBasinIceInlet(src, gridW, ice, basinIdGrid, basinTargets);
				if (inletPair == null) continue;
				int srcRimCell = inletPair[0];
				int iceInletCell = inletPair[1];
				if (subClaimed[iceInletCell]) continue;

				List<Integer> tunnelChain = GlacialBasinRouter.routeThroughGlacierTowardBasin(
						iceInletCell, src.id, src.waterY, gridW, seaLevel,
						bed, ice, lakeW, subField.shrevePhi, basinTargets, basinIdGrid
				);
				if (tunnelChain == null || tunnelChain.size() < 3) continue;

				int exitCell = tunnelChain.get(tunnelChain.size() - 1);
				float tunnelFlux = Math.max(16.0f, subField.subFluxUnits[iceInletCell] + src.cellCount * 0.65f);
				GlacialConduit pro = null;
				if (lakeW[exitCell] == Short.MIN_VALUE && bed[exitCell] > seaLevel) {
					pro = GlacialConduitBuilder.buildProglacialOutwashConduit(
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

				GlacialConduit through = highEnglacial
						? GlacialConduitBuilder.buildEnglacialConduitFromChain(
								fullTunnel, false, false,
								originBlockX, originBlockZ, gridW, cellSize,
								bed, hydBed, ice, lakeW, subField.subFluxUnits, tunnelFlux)
						: GlacialConduitBuilder.buildSubglacialConduit(
								fullTunnel, false, 2,
								originBlockX, originBlockZ, gridW, cellSize,
								bed, hydBed, ice, lakeW, subField.subFluxUnits,
								subField.rChannelAreaSc, subField.supercooledCell, subField.subPhiGrad);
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

		// 5. Diagnostyka jednorazowa dla pierwszych 4 lodowców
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
			return GlacialHydrologyData.EMPTY;
		}
		return new GlacialHydrologyData(
				conduits.toArray(new GlacialConduit[0]),
				supraCount, englacialCount, subglacialCount, proglacialCount,
				moulinCount, cutClosureCount, supercooledSegCount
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
}
