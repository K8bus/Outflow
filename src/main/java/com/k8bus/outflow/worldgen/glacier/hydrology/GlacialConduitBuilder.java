package com.k8bus.outflow.worldgen.glacier.hydrology;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.List;

import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.G;
import static com.k8bus.outflow.worldgen.glacier.hydrology.GlacialPhysicsConstants.RHO_W;

/**
 * Konstruktory wszystkich 4 typów kanałów 3D systemu hydrologii glacjalnej:
 * supraglacjalnych, podglacjalnych R-channels, englacjalnych ({@code -∇_3D Φ}) oraz sandrów proglacjalnych.
 */
final class GlacialConduitBuilder {
	private GlacialConduitBuilder() {
	}

	/** Zdarzenie transferowe między warstwą supraglacjalną a englacjalną/podglacjalną. */
	static final class VerticalCouplingNode {
		final int cell;
		final float injectedDischargeM3s;
		final float surfaceFluxUnits;
		final boolean isMoulin;        // true = hydroszczelinowanie LEFM (K_I > K_Ic), false = cut-and-closure Glena
		final float entryDepthBlocks;  // głębokość inicjacji pod powierzchnią lodu

		VerticalCouplingNode(
				int cell,
				float injectedDischargeM3s,
				float surfaceFluxUnits,
				boolean isMoulin,
				float entryDepthBlocks
		) {
			this.cell = cell;
			this.injectedDischargeM3s = injectedDischargeM3s;
			this.surfaceFluxUnits = surfaceFluxUnits;
			this.isMoulin = isMoulin;
			this.entryDepthBlocks = entryDepthBlocks;
		}
	}

	/**
	 * Buduje organiczny ciek supraglacjalny z głębokością kanionu wyznaczoną przez erozję termiczną
	 * {@code m_inc = (ρ_w g R_h S v) / (ρ_i L_f)} oraz opcjonalnym pionowym lejkiem studni moulin LEFM.
	 */
	static GlacialConduit buildSupraglacialConduit(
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
			float rad = WorldgenMath.clamp(1.15f + (float) Math.sqrt(f) * 0.19f, 1.25f, 3.6f);
			float inc = incisionDepth[c] > 0.5f
					? incisionDepth[c]
					: WorldgenMath.clamp(1.3f + (float) Math.sqrt(f) * 0.12f, 1.3f, 2.8f);
			rRad[i] = rad;
			rArch[i] = inc + 1.0f;
			rInc[i] = Math.min(inc, Math.max(1.1f, ice[c] * 0.45f));
		}
		if (endsInMoulin) {
			rMoulin[rawN - 1] = true;
			rRad[rawN - 1] = Math.max(rRad[rawN - 1], 2.2f);
			rInc[rawN - 1] = Math.max(rInc[rawN - 1], 4.8f);
		}

		GlacialConduitSpline3D.Resampled3D sm = GlacialConduitSpline3D.resampleCatmullRom3D(
				rx, ry, rz, rRad, rArch, rInc, rMoulin, rSuper, 2.6f, true, false
		);
		return GlacialConduitSpline3D.finishConduit(GlacialConduitKind.SUPRAGLACIAL, sm, peakFlux, false, 1);
	}

	/**
	 * Buduje 3D tunel podglacjalny (R-channel) o przekroju półkolistym {@code r = sqrt(2 S_c / π)},
	 * z zachowaniem autentycznego profilu 3D (włącznie z odcinkami płynącymi pod górę przez progi
	 * podłoża pod dyktando potencjału Shreve'a) oraz oznaczeniem stref przechłodzenia Clausiusa–Clapeyrona.
	 */
	static GlacialConduit buildSubglacialConduit(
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
			float rad = WorldgenMath.clamp(physRad * (isTributary ? 0.84f : 1.0f), 1.65f, isTributary ? 3.8f : 5.2f);
			float arch = WorldgenMath.clamp(rad * 1.18f + 1.1f, 2.8f, 7.6f);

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
			float dCrit = (float) WorldgenMath.clamp((rad * 0.5 * hydSlope) / 0.0825, 0.025, 0.35);

			rRad[i] = rad;
			rArch[i] = arch;
			rGrainD[i] = dCrit;
			rSuper[i] = isSuper;
		}

		// Wygładź lokalne uskoki podłoża zachowując jednak prawdziwe podjazdy pod górę (monotonicY = false!)
		GlacialConduitSpline3D.smoothSubglacialBedProfile(ry);

		GlacialConduitSpline3D.Resampled3D sm = GlacialConduitSpline3D.resampleCatmullRom3D(
				rx, ry, rz, rRad, rArch, rGrainD, rMoulin, rSuper, 2.7f, false, false
		);
		return GlacialConduitSpline3D.finishConduit(GlacialConduitKind.SUBGLACIAL, sm, peakFlux, false, strahlerOrder);
	}

	/**
	 * Trasuje 3D tunel englacjalny ortogonalny do izopowierzchni potencjału hydraulicznego:
	 * {@code t_eng = -∇_3D Φ / ||∇_3D Φ||} z anizotropią spękań ({@code strainFull}).
	 * Startuje w studni moulin LEFM lub w punkcie Glen cut-and-closure i schodzi przez wnętrze
	 * masy lodu aż do połączenia z aktywnym kanałem R-channel lub wylotu w klifie lodowca!
	 */
	static GlacialConduit traceEnglacialEquipotential3D(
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
		curY = WorldgenMath.clamp(curY, minStartY, Math.max(minStartY, maxStartY));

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
				curY = WorldgenMath.clamp(targetDip, floorLimit, Math.max(floorLimit, roofLimit));
				if (curY > ry[i - 1]) {
					curY = ry[i - 1];
				}
			}

			ry[i] = curY;
			float f = Math.max(startNode.surfaceFluxUnits * 0.7f, subFlux[c]);
			if (f > peakFlux) peakFlux = f;
			rRad[i] = WorldgenMath.clamp(1.45f + (float) Math.sqrt(f) * 0.16f, 1.55f, 3.2f);
			rArch[i] = WorldgenMath.clamp(2.5f + (float) Math.sqrt(f) * 0.18f, 2.5f, 4.4f);
			rAux[i] = 0.05f;
		}
		if (startNode.isMoulin) {
			rMoulin[0] = true;
			rRad[0] = Math.max(rRad[0], 2.0f);
		}

		GlacialConduitSpline3D.Resampled3D sm = GlacialConduitSpline3D.resampleCatmullRom3D(
				rx, ry, rz, rRad, rArch, rAux, rMoulin, rSuper, 2.6f, true, startNode.isMoulin
		);
		return GlacialConduitSpline3D.finishConduit(
				GlacialConduitKind.ENGLACIAL, sm, peakFlux, !startNode.isMoulin, 1
		);
	}

	static GlacialConduit buildEnglacialConduitFromChain(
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
			float cy = WorldgenMath.clamp(midY, minSafeY, Math.max(minSafeY, maxSafeY));
			if (i > 0 && cy > ry[i - 1]) {
				cy = ry[i - 1];
			}
			float f = Math.max(minFlux, subFlux[c]);
			if (f > peakFlux) peakFlux = f;
			ry[i] = cy;
			rRad[i] = WorldgenMath.clamp(1.55f + (float) Math.sqrt(f) * 0.16f, 1.6f, 3.3f);
			rArch[i] = WorldgenMath.clamp(2.6f + (float) Math.sqrt(f) * 0.18f, 2.6f, 4.5f);
			rAux[i] = 0.05f;
		}
		if (hasMoulinEntrance) {
			rMoulin[0] = true;
		}
		GlacialConduitSpline3D.Resampled3D sm = GlacialConduitSpline3D.resampleCatmullRom3D(
				rx, ry, rz, rRad, rArch, rAux, rMoulin, rSuper, 2.6f, true, hasMoulinEntrance
		);
		return GlacialConduitSpline3D.finishConduit(
				GlacialConduitKind.ENGLACIAL, sm, peakFlux, isCutAndClosure, 1
		);
	}

	static GlacialConduit buildProglacialOutwashConduit(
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
			List<GlacialBasinRouter.BasinTarget> targets,
			int[] basinIdGrid,
			int excludeBasinId
	) {
		if (targets.isEmpty()) {
			return null;
		}
		List<Integer> chain = GlacialBasinRouter.routeProglacialAStar(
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
			float baseRad = WorldgenMath.clamp(1.75f + (float) Math.sqrt(Math.max(1.0f, flux)) * 0.24f, 1.8f, 5.4f);
			rRad[i] = baseRad * (1.0f + 0.22f * t);
			rArch[i] = WorldgenMath.clamp(1.6f + (float) Math.sqrt(Math.max(1.0f, flux)) * 0.11f, 1.6f, 3.2f);
		}
		// Kryterium Shieldsa D_crit = R_h * S / 0.0825 wzdłuż sandru (otoczaki u bramy -> żwir -> muł lodowcowy)
		for (int i = 0; i < rawN; i++) {
			int p0 = Math.max(0, i - 1);
			int p1 = Math.min(rawN - 1, i + 1);
			float ds = (float) Math.max(cellSize, Math.hypot(rx[p1] - rx[p0], rz[p1] - rz[p0]));
			float slopeS = Math.max(0.002f, (ry[p0] - ry[p1]) / ds);
			float rh = Math.min(2.2f, rArch[i] * 0.65f);
			rGrainD[i] = WorldgenMath.clamp((rh * slopeS) / 0.0825f, 0.006f, 0.28f);
		}

		GlacialConduitSpline3D.Resampled3D sm = GlacialConduitSpline3D.resampleCatmullRom3D(
				rx, ry, rz, rRad, rArch, rGrainD, rMoulin, rSuper, 2.6f, true, false
		);
		return GlacialConduitSpline3D.finishConduit(GlacialConduitKind.PROGLACIAL_OUTWASH, sm, flux, false, 1);
	}
}
