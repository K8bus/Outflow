package com.k8bus.outflow.worldgen.river.algebra;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.BoundaryPortal;
import com.k8bus.outflow.worldgen.region.BoundaryPortalMatcher;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.util.ParallelRowExecutor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Dekompozycja ciężkich ścieżek drzewa zlewni na niezależne ciągi rzeczne (reaches)
 * oraz równoległa orkiestracja ich trasowania 3D A*, wyliczania hydrauliki i ewolucji meandrowej IPS.
 */
public final class ReachDecompositionEngine {
	private ReachDecompositionEngine() {
	}

	private record CoarseReachSpec(
			int[] chain, int chainLen, boolean isTrueSource, boolean endsInOcean, boolean endsAtConfluence,
			int maxStrahler, int maxShreve, float peakQ
	) {
	}

	private record EvolvedSlot(AlgebraicReach mainReach, List<AlgebraicReach> oxbows) {
	}

	public static List<AlgebraicReach> decomposeAndEvolveReaches(
			RegionPos.RegionContext ctx,
			SolvedDrainageNetwork net,
			MegaRegion mega,
			long worldSeed,
			int maxReaches
	) {
		int area = net.side * net.side;
		boolean isLitho = mega.profile == RegionProfile.MEGA;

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

		List<Integer> leaves = new ArrayList<>(64);
		for (int i = 0; i < area; i++) {
			if (net.active[i] && activeChildCount[i] == 0 && net.sinkType[i] == DrainageSinkType.SINK_NONE) {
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

		List<CoarseReachSpec> specs = new ArrayList<>(Math.min(leaves.size(), maxReaches));
		for (int oi = 0; oi < order.length && specs.size() < maxReaches; oi++) {
			int startNode = leaves.get(order[oi]);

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

				if (net.sinkType[cur] == DrainageSinkType.SINK_OCEAN) {
					endsInOcean = true;
					break;
				}
				int nxt = net.flowTo[cur];
				if (nxt < 0 || !net.active[nxt]) {
					break;
				}
				if (!isHeavyChild[cur]) {
					if (chainLen == chain.length) {
						chain = Arrays.copyOf(chain, chain.length << 1);
					}
					chain[chainLen++] = nxt;
					if (net.isInCore(nxt)) touchesCore = true;
					if (net.sinkType[nxt] == DrainageSinkType.SINK_OCEAN) {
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

		EvolvedSlot[] slots = new EvolvedSlot[specs.size()];
		ParallelRowExecutor.runParallelRows(specs.size(), ri -> {
			CoarseReachSpec spec = specs.get(ri);
			FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			int[] chain = spec.chain();
			int chainLen = spec.chainLen();
			boolean isTrueSource = spec.isTrueSource();
			boolean endsInOcean = spec.endsInOcean();
			boolean endsAtConfluence = spec.endsAtConfluence();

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
				boolean oceanNode = net.sinkType[node] == DrainageSinkType.SINK_OCEAN;
				boolean isConfluence = activeChildCount[node] >= 2;

				if (!oceanNode && !net.incomingPortal[node] && (isConfluence || (i == 0 && isTrueSource))) {
					long snapped = ValleyPathRouter.snapCellToLocalThalweg(net, node, heightSampler);
					wx = (int) (snapped >> 32);
					wz = (int) snapped;
					int snappedGY = heightSampler.sampleHeightQuantized(Math.round(wx), Math.round(wz)) - 1;
					wy = Math.min(wy, Math.max((float) net.oceanWaterY, snappedGY - 0.5f));
				}

				if (i > 0) {
					BoundaryPortal snapped = BoundaryPortalMatcher.findCrossedRiverPortal(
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
				cQ[cn] = (endsAtConfluence && i == chainLen - 1 && i > 0) ? cQ[cn - 1] : q;
				cS[cn] = s;
				cPin[cn] = (i == 0) || (i == chainLen - 1) || isConfluence || net.incomingPortal[node];
				cOcean[cn] = oceanNode;
				cn++;
			}

			SubdividedCurve sub = ValleyPathRouter.routeReachAlongReal3DValley(
					cx, cz, cW, cQ, cS, cPin, cOcean, cn,
					net.oceanWaterY, isLitho, heightSampler
			);
			if (sub.len() < 4) {
				return;
			}

			HydraulicGeometry.Hydraulics hyd = HydraulicGeometry.evaluateHydraulics(
					sub.x(), sub.z(), sub.waterY(), sub.q(), sub.s(), sub.isOcean(), sub.len(),
					isTrueSource, endsInOcean, isLitho
			);

			int reachId = (Math.round(sub.x()[0]) * 73428767) ^ (Math.round(sub.z()[0]) * 912931);
			MeanderEvolutionEngine.EvolvedResult evolved = MeanderEvolutionEngine.evolveMeandersIPS(
					sub, hyd, net.oceanWaterY, isLitho, worldSeed, reachId, ri < 48, heightSampler
			);

			AlgebraicReach mainReach = new AlgebraicReach(
					reachId, spec.maxStrahler(), spec.maxShreve(),
					isTrueSource, endsInOcean, endsAtConfluence, false,
					spec.peakQ(),
					evolved.x(), evolved.z(), evolved.waterY(), evolved.q(), evolved.s(),
					evolved.halfWidth(), evolved.depth(), evolved.shieldsGrainD(),
					evolved.pinned(), evolved.isOcean()
			);
			slots[ri] = new EvolvedSlot(mainReach, evolved.oxbows());
		});

		List<AlgebraicReach> result = new ArrayList<>(specs.size());
		int oxbowBudget = 14;
		for (int ri = 0; ri < slots.length && result.size() < maxReaches; ri++) {
			EvolvedSlot slot = slots[ri];
			if (slot == null) continue;
			result.add(slot.mainReach());
			if (oxbowBudget > 0 && slot.oxbows() != null && !slot.oxbows().isEmpty()) {
				for (AlgebraicReach oxbow : slot.oxbows()) {
					if (oxbowBudget <= 0 || result.size() >= maxReaches) break;
					result.add(oxbow);
					oxbowBudget--;
				}
			}
		}

		return result;
	}
}
