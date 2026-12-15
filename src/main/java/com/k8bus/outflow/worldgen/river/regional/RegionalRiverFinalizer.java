package com.k8bus.outflow.worldgen.river.regional;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.river.algebra.AlgebraicReach;
import com.k8bus.outflow.worldgen.river.algebra.FastScapeProfileEvolver;
import com.k8bus.outflow.worldgen.river.geometry.ResampledCurve;
import com.k8bus.outflow.worldgen.river.geometry.RiverChannelNoise;
import com.k8bus.outflow.worldgen.river.geometry.SplineResampler;
import com.k8bus.outflow.worldgen.river.geometry.WaterProfileRecessor;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;
import java.util.List;

/**
 * Finalizuje pojedynczy odcinek algebraiczny ({@link AlgebraicReach}) po ewolucji IPS:
 * zlicowuje poziom lustra wody w zlewisku z rzeką główną, przedłuża estuarium w otwarty ocean,
 * próbkuje krzywą dośrodkową Catmull-Rom (~2,5 b), wykonuje korektę brzegową oraz weryfikuje jakość profilu.
 */
final class RegionalRiverFinalizer {
	private RegionalRiverFinalizer() {
	}

	static RegionalRiver finalizeAlgebraicReach(
			AlgebraicReach reach,
			List<RegionalRiver> existingBuilt,
			FastHeightSampler heightSampler,
			int megaMinX,
			int megaMinZ,
			int megaMaxX,
			int megaMaxZ,
			int seaLevel,
			int oceanWaterY,
			boolean isLitho
	) {
		int n = reach.x.length;
		if (n < 3) {
			return null;
		}

		float[] cX = Arrays.copyOf(reach.x, n);
		float[] cZ = Arrays.copyOf(reach.z, n);
		float[] cW = Arrays.copyOf(reach.waterY, n);
		float[] cHw = Arrays.copyOf(reach.halfWidth, n);
		float[] cDepth = Arrays.copyOf(reach.depth, n);
		float[] cShields = Arrays.copyOf(reach.shieldsGrainD, n);
		boolean[] cOcean = Arrays.copyOf(reach.isOcean, n);

		// 1. Dokładne zlicowanie lustra wody w węźle zlewiska z już wyemitowaną rzeką główną!
		float endTargetFloorY = oceanWaterY;
		if (reach.endsAtConfluence && !reach.isOxbow && !existingBuilt.isEmpty()) {
			float parentY = lookupExactParentWaterY(existingBuilt, cX[n - 1], cZ[n - 1]);
			if (!Float.isNaN(parentY)) {
				endTargetFloorY = Math.max((float) oceanWaterY, parentY);
				cW[n - 1] = endTargetFloorY;
				// Łagodne domknięcie ostatnich 3 węzłów przed zlewiskiem (ściśle nierosnące do poziomu rzeki głównej!)
				for (int i = n - 2; i >= Math.max(0, n - 4); i--) {
					if (cW[i] < endTargetFloorY) {
						cW[i] = endTargetFloorY;
					}
				}
			}
		}

		// 2. Jeśli rzeka uchodzi do oceanu, upewniamy się, że estuarium wchodzi płynnie 16–20 bloków w głęboką otwartą wodę
		if (reach.endsInOcean && !reach.isOxbow && n >= 2) {
			int ref0 = Math.max(0, n - 3);
			float dirX = cX[n - 1] - cX[ref0];
			float dirZ = cZ[n - 1] - cZ[ref0];
			float dirLen = (float) Math.hypot(dirX, dirZ);
			if (dirLen > 1.0e-3f) {
				dirX /= dirLen;
				dirZ /= dirLen;
				int extraNodes = 2;
				cX = Arrays.copyOf(cX, n + extraNodes);
				cZ = Arrays.copyOf(cZ, n + extraNodes);
				cW = Arrays.copyOf(cW, n + extraNodes);
				cHw = Arrays.copyOf(cHw, n + extraNodes);
				cDepth = Arrays.copyOf(cDepth, n + extraNodes);
				cShields = Arrays.copyOf(cShields, n + extraNodes);
				cOcean = Arrays.copyOf(cOcean, n + extraNodes);
				float baseX = cX[n - 1];
				float baseZ = cZ[n - 1];
				float baseHw = cHw[n - 1];
				float baseD = cDepth[n - 1];
				for (int e = 1; e <= extraNodes; e++) {
					float ex = baseX + dirX * (e * 9.0f);
					float ez = baseZ + dirZ * (e * 9.0f);
					int eg = heightSampler.sampleHeightQuantized(Math.round(ex), Math.round(ez)) - 1;
					if (eg > seaLevel + 1) {
						break;
					}
					cX[n] = ex;
					cZ[n] = ez;
					cW[n] = oceanWaterY;
					cHw[n] = baseHw * (1.0f + e * 0.14f);
					cDepth[n] = baseD + e * 0.35f;
					cShields[n] = 0.002f;
					cOcean[n] = true;
					n++;
				}
			}
		}

		// 3. Maska estuarium (przekazywana w polu aux krzywej Catmull-Rom) + długość całkowita
		float[] arc = new float[n];
		float totalArc = 0.0f;
		int firstOceanIdx = -1;
		for (int i = 0; i < n; i++) {
			if (i > 0) {
				totalArc += (float) Math.hypot(cX[i] - cX[i - 1], cZ[i] - cZ[i - 1]);
			}
			arc[i] = totalArc;
			if (cOcean[i] && firstOceanIdx < 0) {
				firstOceanIdx = i;
			}
		}
		float minArc = reach.startsAtLake ? 12.0f : (reach.isOxbow ? 24.0f : 36.0f);
		if (totalArc < minArc && !reach.endsInOcean) {
			return null;
		}

		float[] estuaryMask = new float[n];
		if (reach.endsInOcean) {
			float mouthArc = firstOceanIdx >= 0 ? arc[firstOceanIdx] : totalArc;
			for (int i = 0; i < n; i++) {
				float distToMouth = mouthArc - arc[i];
				if (distToMouth <= 64.0f) {
					estuaryMask[i] = 1.0f - WorldgenMath.smootherstep(-8.0f, 64.0f, distToMouth);
				}
			}
		}

		// 4. Gęste próbkowanie krzywą dośrodkową Catmull-Rom (α = 0.5, krok ~2,5 b)
		ResampledCurve curve = SplineResampler.resampleCatmullRom(
				cX, cZ, cW, cHw, cDepth, estuaryMask, n, 2.5f, (float) oceanWaterY
		);
		int denseLen = curve.x.length;
		if (denseLen < 3) {
			return null;
		}

		// Interpolacja krytycznej średnicy ziarna Shieldsa D_crit wzdłuż gęstej krzywej
		float[] denseArc = new float[denseLen];
		float denseTotalArc = 0.0f;
		for (int i = 1; i < denseLen; i++) {
			denseTotalArc += (float) Math.hypot(curve.x[i] - curve.x[i - 1], curve.z[i] - curve.z[i - 1]);
			denseArc[i] = denseTotalArc;
		}
		float[] denseShieldsD = new float[denseLen];
		int srcIdx = 0;
		for (int i = 0; i < denseLen; i++) {
			float targetA = denseTotalArc > 1.0e-3f ? (denseArc[i] / denseTotalArc) * totalArc : 0.0f;
			while (srcIdx + 1 < n - 1 && arc[srcIdx + 1] < targetA) {
				srcIdx++;
			}
			float span = Math.max(1.0e-3f, arc[srcIdx + 1] - arc[srcIdx]);
			float frac = WorldgenMath.clamp((targetA - arc[srcIdx]) / span, 0.0f, 1.0f);
			denseShieldsD[i] = cShields[srcIdx] + (cShields[srcIdx + 1] - cShields[srcIdx]) * frac;
		}

		// 5. Korekta brzegowa lustra wody (zagłębienie pod oba brzegi — zero wiszącej wody na zboczach!)
		if (!reach.isOxbow) {
			float tailFloorY = Math.max((float) oceanWaterY, Math.min(cW[n - 1], endTargetFloorY));
			int recessStart = reach.startsAtLake ? Math.min(4, denseLen - 1) : 0;
			WaterProfileRecessor.recessWaterProfileToBanks(
					curve.x, curve.z, curve.halfWidth, curve.waterY, denseLen, recessStart, tailFloorY, heightSampler
			);
		} else {
			// Starorzecze ma stały, płaski poziom lustra wody, dopasowany do najniższego brzegu
			float minOxY = curve.waterY[0];
			for (int i = 0; i < denseLen; i++) {
				int gY = heightSampler.sampleHeightQuantized(Math.round(curve.x[i]), Math.round(curve.z[i])) - 1;
				if (gY - 1 < minOxY) {
					minOxY = Math.max((float) oceanWaterY, gY - 1.0f);
				}
			}
			Arrays.fill(curve.waterY, Math.max((float) oceanWaterY, minOxY));
		}

		int[] denseWaterY = new int[denseLen];
		boolean[] denseEstuary = new boolean[denseLen];
		int highCurvNodes = 0;
		for (int i = 0; i < denseLen; i++) {
			int wy = Math.max(oceanWaterY, Math.round(curve.waterY[i]));
			if (i > 0 && wy > denseWaterY[i - 1]) {
				wy = denseWaterY[i - 1];
			}
			denseWaterY[i] = wy;
			denseEstuary[i] = curve.aux[i] > 0.18f;
			if (Math.abs(curve.curvature[i]) >= 0.25f) {
				highCurvNodes++;
			}
		}

		// 5b. Twarda weryfikacja jakości: ZERO wodospadów (>=3 b spadku na 2,5 b kroku) i ZERO głębokiego cięcia wzgórz (>11 b)!
		float maxAllowedCut = (float) FastScapeProfileEvolver.computeErosiveCapacity(reach.peakFlux, isLitho) + 6.0f;
		float maxObservedCut = 0.0f;
		if (!reach.isOxbow) {
			for (int i = 0; i < denseLen; i++) {
				if (i > 0 && (denseWaterY[i - 1] - denseWaterY[i]) >= 6) {
					return null;
				}
				if (!denseEstuary[i] && denseWaterY[i] > oceanWaterY) {
					int gCenter = heightSampler.sampleHeightQuantized(Math.round(curve.x[i]), Math.round(curve.z[i])) - 1;
					float cut = gCenter - denseWaterY[i];
					if (cut > maxAllowedCut) {
						return null;
					}
					if (cut > maxObservedCut) {
						maxObservedCut = cut;
					}
				} else if (denseWaterY[i] == oceanWaterY && i < denseLen - 4) {
					int gCenter = heightSampler.sampleHeightQuantized(Math.round(curve.x[i]), Math.round(curve.z[i])) - 1;
					float cut = gCenter - oceanWaterY;
					if (cut > maxAllowedCut) {
						return null;
					}
					if (cut > maxObservedCut) {
						maxObservedCut = cut;
					}
				}
			}
		}

		// 6. Obwiednia 2D z dynamicznym zasięgiem zboczy doliny erozyjnej i difeomorficznym warpem
		float sumHw = 0.0f;
		for (int i = 0; i < denseLen; i++) {
			sumHw += curve.halfWidth[i];
		}
		float warpScale = RiverChannelNoise.warpScaleForWidth(sumHw / denseLen) * (reach.isOxbow ? 0.65f : 1.0f);
		int bankPad = Math.min(
				RiverChannelNoise.MAX_VALLEY_PAD,
				Math.max(RiverChannelNoise.MAX_BANK_PAD, (int) Math.ceil(12.0f + maxObservedCut * 1.25f))
		);
		float riverMaxIncision = Math.max(14.0f, maxAllowedCut);

		int minX = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxZ = Integer.MIN_VALUE;
		boolean intersectsCore = false;

		for (int i = 0; i < denseLen; i++) {
			int pad = (int) Math.ceil(curve.halfWidth[i] + bankPad + warpScale) + 4;
			int x0 = (int) Math.floor(curve.x[i]) - pad;
			int x1 = (int) Math.ceil(curve.x[i]) + pad;
			int z0 = (int) Math.floor(curve.z[i]) - pad;
			int z1 = (int) Math.ceil(curve.z[i]) + pad;
			if (x0 < minX) minX = x0;
			if (x1 > maxX) maxX = x1;
			if (z0 < minZ) minZ = z0;
			if (z1 > maxZ) maxZ = z1;
			if (x1 >= megaMinX && x0 <= megaMaxX && z1 >= megaMinZ && z0 <= megaMaxZ) {
				intersectsCore = true;
			}
		}
		if (!intersectsCore) {
			return null;
		}

		return new RegionalRiver(
				reach.reachId,
				reach.strahlerOrder,
				reach.shreveMagnitude,
				reach.isOxbow,
				reach.startsAtLake,
				reach.sourceLakeStartX,
				reach.sourceLakeStartZ,
				curve.x,
				curve.z,
				curve.waterY,
				denseWaterY,
				curve.halfWidth,
				curve.depth,
				curve.curvature,
				denseShieldsD,
				denseEstuary,
				reach.peakFlux,
				highCurvNodes >= 6,
				reach.endsInOcean,
				minX,
				maxX,
				minZ,
				maxZ,
				bankPad,
				riverMaxIncision
		);
	}

	/**
	 * Odczytuje dokładną wysokość lustra wody już sfinalizowanej rzeki głównej w punkcie zlewiska {@code (jx, jz)}.
	 */
	static float lookupExactParentWaterY(List<RegionalRiver> built, float jx, float jz) {
		float bestDist = 12.0f;
		float bestY = Float.NaN;
		for (int r = 0, sz = built.size(); r < sz; r++) {
			RegionalRiver other = built.get(r);
			if (other.isOxbow) continue;
			if (jx < other.minBlockX - 12 || jx > other.maxBlockX + 12
					|| jz < other.minBlockZ - 12 || jz > other.maxBlockZ + 12) {
				continue;
			}
			int on = other.nodeX.length;
			for (int i = 0; i < on; i++) {
				float d = (float) Math.hypot(jx - other.nodeX[i], jz - other.nodeZ[i]);
				if (d < bestDist) {
					bestDist = d;
					bestY = other.waterYFloat[i];
				}
			}
		}
		return bestY;
	}
}
