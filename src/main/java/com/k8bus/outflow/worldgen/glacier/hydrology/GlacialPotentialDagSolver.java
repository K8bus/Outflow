package com.k8bus.outflow.worldgen.glacier.hydrology;

import com.k8bus.outflow.worldgen.util.MinDoubleHeap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.DIST8;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.DX8;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.DZ8;

/**
 * Dokładny Priority-Flood {@code ε}-gradientowy w przestrzeni potencjału hydraulicznego {@code Φ} [Pa],
 * budowa acyklicznego grafu najstromszych spadków {@code M(Φ)}, sortowanie topologiczne Kahna,
 * klasyfikacja rzędów Strahlera oraz ekstrakcja źródeł, bram i ciężkich ścieżek drzewa kanałów.
 */
final class GlacialPotentialDagSolver {
	private GlacialPotentialDagSolver() {
	}

	/**
	 * Rozwiązuje bezkwantyzacyjny (double-precision) Priority-Flood Barnesa z nieskończenie małym
	 * gradientem {@code ε} na dowolnym polu potencjału {@code phiField} [Pa], a następnie buduje
	 * acykliczny graf skierowany najstromszych spadków {@code M(Φ)} i zwraca kolejność topologiczną
	 * Kahna (od źródeł w dół ku ujściom).
	 */
	static int buildEpsilonPotentialDAG(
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
		MinDoubleHeap heap = new MinDoubleHeap(area + 1);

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
		while (!heap.isEmpty()) {
			double curPhi = heap.peekKey();
			int u = heap.popValue();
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
	static int[] computeStrahlerOrders(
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

	static List<Integer> collectFlowHeads(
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

	static List<Integer> traceDownstreamChain(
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

	static List<Integer> collectSubglacialPortals(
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
	static List<Integer> traceUpstreamHeavyPath(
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
}
