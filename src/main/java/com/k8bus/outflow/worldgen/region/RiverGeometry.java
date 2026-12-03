package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import java.util.Arrays;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Wspólny silnik geometrii organicznych rzek dla {@link RegionalRiverSystem} i {@code OutflowRiverSystem}:
 * <ul>
 *   <li>relaksacja kanciastych ścieżek kratowych A-star i Dijkstry z ochroną zboczy,</li>
 *   <li>gładkie, tłumione terenem meandry (bez gwałtownych uskoków przy wzgórzach),</li>
 *   <li>gęste próbkowanie krzywą dośrodkową Catmull-Rom (Centripetal Catmull-Rom, {@code α = 0.5}, zero pętli i załamań),</li>
 *   <li>difeomorficzny wieloskalowy domain warping kolumn (eliminuje wygląd kapsuł i prostych odcinków bez przerywania nurtu),</li>
 *   <li>spójny szum 2D (kwintyczny smoothstep C²) dla bystrzy, profili brzegów i naturalnych łach sedymentacyjnych.</li>
 * </ul>
 */
public final class RiverGeometry {
	/** Maksymalna szerokość strefy wygładzania brzegu uwzględniana w obwiedniach AABB (gwarancja braku szwów między chunkami). */
	public static final int MAX_BANK_PAD = 16;

	private static final BlockState SAND_STATE = Blocks.SAND.defaultBlockState();
	private static final BlockState RED_SAND_STATE = Blocks.RED_SAND.defaultBlockState();
	private static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	private static final BlockState CLAY_STATE = Blocks.CLAY.defaultBlockState();
	private static final BlockState DIRT_STATE = Blocks.DIRT.defaultBlockState();
	private static final BlockState COARSE_DIRT_STATE = Blocks.COARSE_DIRT.defaultBlockState();
	private static final BlockState MUD_STATE = Blocks.MUD.defaultBlockState();
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	private static final BlockState ANDESITE_STATE = Blocks.ANDESITE.defaultBlockState();
	private static final BlockState DEEPSLATE_STATE = Blocks.DEEPSLATE.defaultBlockState();
	private static final BlockState SANDSTONE_STATE = Blocks.SANDSTONE.defaultBlockState();
	private static final BlockState TERRACOTTA_STATE = Blocks.TERRACOTTA.defaultBlockState();
	private static final BlockState COBBLESTONE_STATE = Blocks.COBBLESTONE.defaultBlockState();
	private static final BlockState MOSSY_COBBLESTONE_STATE = Blocks.MOSSY_COBBLESTONE.defaultBlockState();

	private RiverGeometry() {
	}

	/** Wynik gęstego próbkowania krzywej Catmull-Rom. */
	public static final class ResampledCurve {
		public final float[] x;
		public final float[] z;
		public final float[] waterY;
		public final float[] halfWidth;
		public final float[] depth;
		public final float[] aux; // np. estuaryFactor lub flaga wodospadu (0..1)
		public final float[] curvature;

		ResampledCurve(
				float[] x,
				float[] z,
				float[] waterY,
				float[] halfWidth,
				float[] depth,
				float[] aux,
				float[] curvature
		) {
			this.x = x;
			this.z = z;
			this.waterY = waterY;
			this.halfWidth = halfWidth;
			this.depth = depth;
			this.aux = aux;
			this.curvature = curvature;
		}
	}

	/**
	 * Zabezpieczona terenowo relaksacja Laplasjanowa surowej łamanej kratowej (np. krok 4 lub 8 bloków z A*).
	 * Wygładza schodkowe zakręty 0°/45°/90°, skalując przesunięcie ułamkowo ({@code 1.0 → 0.5 → 0.25}),
	 * zamiast twardo cofać punkt z powrotem na kanciasty róg kraty.
	 */
	public static void relaxPolylineTerrainSafe(
			float[] x,
			float[] z,
			float[] waterY,
			boolean[] pinned,
			int n,
			int passes,
			int maxAllowedCut,
			FastHeightSampler heightSampler
	) {
		if (n < 3 || passes <= 0) {
			return;
		}
		float[] nextX = new float[n];
		float[] nextZ = new float[n];
		for (int pass = 0; pass < passes; pass++) {
			nextX[0] = x[0];
			nextZ[0] = z[0];
			nextX[n - 1] = x[n - 1];
			nextZ[n - 1] = z[n - 1];

			for (int i = 1; i < n - 1; i++) {
				if (pinned != null && pinned[i]) {
					nextX[i] = x[i];
					nextZ[i] = z[i];
					continue;
				}
				// Zachowaj ostre krawędzie wysokich wodospadów
				if (Math.abs(waterY[i - 1] - waterY[i]) >= 3.5f || Math.abs(waterY[i] - waterY[i + 1]) >= 3.5f) {
					nextX[i] = x[i];
					nextZ[i] = z[i];
					continue;
				}
				float avgX = 0.25f * x[i - 1] + 0.50f * x[i] + 0.25f * x[i + 1];
				float avgZ = 0.25f * z[i - 1] + 0.50f * z[i] + 0.25f * z[i + 1];
				float dx = avgX - x[i];
				float dz = avgZ - z[i];
				if (dx * dx + dz * dz < 1.0e-4f) {
					nextX[i] = x[i];
					nextZ[i] = z[i];
					continue;
				}

				float chosenX = x[i];
				float chosenZ = z[i];
				// Na ostrych załamaniach (np. narożniki 90° z kraty A*) pozwalamy na nieco głębsze ścięcie wewnętrznego zakola,
				// bo rzeźbienie skarp doliny bez problemu i płynnie wygładza zbocza do 18–24 bloków.
				float v0x = x[i] - x[i - 1];
				float v0z = z[i] - z[i - 1];
				float v1x = x[i + 1] - x[i];
				float v1z = z[i + 1] - z[i];
				float l0 = (float) Math.hypot(v0x, v0z);
				float l1 = (float) Math.hypot(v1x, v1z);
				float cosAng = (l0 > 1.0e-3f && l1 > 1.0e-3f) ? (v0x * v1x + v0z * v1z) / (l0 * l1) : 1.0f;
				int cornerBonus = cosAng < 0.45f ? 2 : (cosAng < 0.72f ? 1 : 0);
				int curGy = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
				float maxGround = waterY[i] + maxAllowedCut + cornerBonus;
				// Jeśli węzeł już leży w niskiej dolinie, nie pozwól relaksacji wciągnąć go z powrotem na zbocze wzgórza!
				if (curGy <= waterY[i] + 2.0f) {
					maxGround = Math.min(maxGround, curGy + 1.5f);
				}
				float[] alphas = {1.0f, 0.65f, 0.35f, 0.15f};
				for (float alpha : alphas) {
					float cx = x[i] + dx * alpha;
					float cz = z[i] + dz * alpha;
					int gy = heightSampler.sampleHeightQuantized(Math.round(cx), Math.round(cz)) - 1;
					if (gy <= maxGround || gy < curGy) {
						chosenX = cx;
						chosenZ = cz;
						break;
					}
				}
				nextX[i] = chosenX;
				nextZ[i] = chosenZ;
			}
			System.arraycopy(nextX, 0, x, 0, n);
			System.arraycopy(nextZ, 0, z, 0, n);
		}
	}

	/**
	 * Ściąga oś rzeki ze zbocza poprzecznego do lokalnego dna doliny (thalwegu).
	 * Zapobiega „wiszeniu” rzeki na pochyłym zboczu i wylewaniu się wody bokiem po trawie.
	 */
	public static void centerPolylineInValley(
			float[] x,
			float[] z,
			float[] waterY,
			float[] halfWidth,
			boolean[] pinned,
			int n,
			int passes,
			int minBoundX,
			int maxBoundX,
			int minBoundZ,
			int maxBoundZ,
			FastHeightSampler heightSampler
	) {
		if (n < 4 || passes <= 0) {
			return;
		}
		float[] shift = new float[n];
		float[] tmp = new float[n];
		float[] normX = new float[n];
		float[] normZ = new float[n];

		for (int pass = 0; pass < passes; pass++) {
			Arrays.fill(shift, 0.0f);
			for (int i = 0; i < n; i++) {
				int p0 = Math.max(0, i - 2);
				int p1 = Math.min(n - 1, i + 2);
				float tx = x[p1] - x[p0];
				float tz = z[p1] - z[p0];
				float len = (float) Math.hypot(tx, tz);
				if (len > 1.0e-4f) {
					normX[i] = -tz / len;
					normZ[i] = tx / len;
				} else {
					normX[i] = 0.0f;
					normZ[i] = 1.0f;
				}
			}

			for (int i = 1; i < n - 1; i++) {
				if (pinned != null && pinned[i]) {
					continue;
				}
				float hw = halfWidth != null ? halfWidth[i] : 3.0f;
				float probe = clamp(hw + 2.0f, 4.0f, 9.0f);
				int gCenter = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
				int gPos = heightSampler.sampleHeightQuantized(Math.round(x[i] + normX[i] * probe), Math.round(z[i] + normZ[i] * probe)) - 1;
				int gNeg = heightSampler.sampleHeightQuantized(Math.round(x[i] - normX[i] * probe), Math.round(z[i] - normZ[i] * probe)) - 1;

				if (gPos < gCenter && gPos < gNeg) {
					float diff = Math.min(6.0f, gCenter - gPos);
					shift[i] = Math.min(probe * 0.55f, 0.75f + diff * 0.50f);
				} else if (gNeg < gCenter && gNeg < gPos) {
					float diff = Math.min(6.0f, gCenter - gNeg);
					shift[i] = -Math.min(probe * 0.55f, 0.75f + diff * 0.50f);
				}
			}

			// Wygładź wektor przesunięcia wzdłuż rzeki, aby nigdy nie wprowadzać załamań
			for (int sPass = 0; sPass < 2; sPass++) {
				tmp[0] = 0.0f;
				tmp[n - 1] = 0.0f;
				for (int i = 1; i < n - 1; i++) {
					if (pinned != null && pinned[i]) {
						tmp[i] = 0.0f;
					} else {
						tmp[i] = 0.25f * shift[i - 1] + 0.50f * shift[i] + 0.25f * shift[i + 1];
					}
				}
				System.arraycopy(tmp, 0, shift, 0, n);
			}

			for (int i = 1; i < n - 1; i++) {
				float s = shift[i];
				if (Math.abs(s) < 0.15f) {
					continue;
				}
				float nx = x[i] + normX[i] * s;
				float nz = z[i] + normZ[i] * s;
				int ix = Math.round(nx);
				int iz = Math.round(nz);
				if (ix < minBoundX || ix > maxBoundX || iz < minBoundZ || iz > maxBoundZ) {
					continue;
				}
				int gCur = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
				int gNew = heightSampler.sampleHeightQuantized(ix, iz) - 1;
				// ZAWSZE pozwól zsunąć oś ze wzgórza w dół do niższej doliny (gNew < gCur)!
				if (gNew < gCur || gNew <= waterY[i] + 2.0f) {
					x[i] = nx;
					z[i] = nz;
				}
			}
		}
	}

	/**
	 * Globalnie optymalne dopasowanie osi rzeki do rzeczywistego 3D dna doliny (thalwegu) metodą programowania
	 * dynamicznego (Viterbi DP) w pasie poprzecznym o półszerokości {@code maxLateralOffset}.
	 *
	 * <p>Zamiast ciąć w linii prostej przez wzgórza ukryte między rzadkimi komórkami siatki Mega (32/64 b),
	 * rzeka płynnie omija wzniesienia i wpasowuje się w naturalne zagłębienia terenu, zachowując 100% zakotwiczenia
	 * w punktach {@code pinned} (punkty przelewowe jezior, zlewiska, portale kontynentalne).
	 */
	public static void snapPolylineToValleyCorridor(
			float[] x,
			float[] z,
			float[] waterY,
			boolean[] pinned,
			int n,
			float maxLateralOffset,
			int halfSteps,
			FastHeightSampler heightSampler
	) {
		if (n < 5 || halfSteps < 1 || maxLateralOffset < 2.0f) {
			return;
		}
		int states = (halfSteps << 1) + 1;
		int center = halfSteps;

		// 1. Gładkie lokalne wektory normalne (szeroka cięciwa ±3 + 2 przebiegi wygładzania -> brak przecinania profili)
		float[] normX = new float[n];
		float[] normZ = new float[n];
		for (int i = 0; i < n; i++) {
			int p0 = Math.max(0, i - 3);
			int p1 = Math.min(n - 1, i + 3);
			float tx = x[p1] - x[p0];
			float tz = z[p1] - z[p0];
			float len = (float) Math.hypot(tx, tz);
			if (len > 1.0e-4f) {
				normX[i] = -tz / len;
				normZ[i] = tx / len;
			} else {
				normX[i] = 0.0f;
				normZ[i] = 1.0f;
			}
		}
		float[] tmpX = new float[n];
		float[] tmpZ = new float[n];
		for (int pass = 0; pass < 2; pass++) {
			tmpX[0] = normX[0];
			tmpZ[0] = normZ[0];
			tmpX[n - 1] = normX[n - 1];
			tmpZ[n - 1] = normZ[n - 1];
			for (int i = 1; i < n - 1; i++) {
				float sx = 0.25f * normX[i - 1] + 0.50f * normX[i] + 0.25f * normX[i + 1];
				float sz = 0.25f * normZ[i - 1] + 0.50f * normZ[i] + 0.25f * normZ[i + 1];
				float len = (float) Math.hypot(sx, sz);
				if (len > 1.0e-4f) {
					tmpX[i] = sx / len;
					tmpZ[i] = sz / len;
				} else {
					tmpX[i] = normX[i];
					tmpZ[i] = normZ[i];
				}
			}
			System.arraycopy(tmpX, 0, normX, 0, n);
			System.arraycopy(tmpZ, 0, normZ, 0, n);
		}

		// 2. Odległość w węzłach od najbliższego punktu zakotwiczonego (płynne zwężanie korytarza przy zlewiskach/jeziorach)
		int[] distToPinNodes = new int[n];
		Arrays.fill(distToPinNodes, n);
		int lastPin = -n;
		for (int i = 0; i < n; i++) {
			boolean isPin = (i == 0 || i == n - 1) || (pinned != null && pinned[i])
					|| (i > 0 && Math.abs(waterY[i - 1] - waterY[i]) >= 3.5f)
					|| (i + 1 < n && Math.abs(waterY[i] - waterY[i + 1]) >= 3.5f);
			if (isPin) lastPin = i;
			distToPinNodes[i] = Math.min(distToPinNodes[i], i - lastPin);
		}
		int nextPin = n * 2;
		for (int i = n - 1; i >= 0; i--) {
			boolean isPin = (i == 0 || i == n - 1) || (pinned != null && pinned[i])
					|| (i > 0 && Math.abs(waterY[i - 1] - waterY[i]) >= 3.5f)
					|| (i + 1 < n && Math.abs(waterY[i] - waterY[i + 1]) >= 3.5f);
			if (isPin) nextPin = i;
			distToPinNodes[i] = Math.min(distToPinNodes[i], nextPin - i);
		}

		float[] localStep = new float[n];
		for (int i = 0; i < n; i++) {
			if (distToPinNodes[i] <= 0) {
				localStep[i] = 0.0f;
			} else {
				float taper = smootherstep(0.0f, 4.0f, (float) distToPinNodes[i]);
				localStep[i] = (maxLateralOffset / halfSteps) * taper;
			}
		}

		// 3. Programowanie dynamiczne Viterbiego wzdłuż korytarza terenowego
		float[] prevDp = new float[states];
		float[] curDp = new float[states];
		byte[] back = new byte[n * states];
		Arrays.fill(prevDp, Float.POSITIVE_INFINITY);
		prevDp[center] = 0.0f;

		for (int i = 1; i < n; i++) {
			Arrays.fill(curDp, Float.POSITIVE_INFINITY);
			float stepCur = localStep[i];
			float stepPrev = localStep[i - 1];
			boolean curLocked = (stepCur < 0.25f);
			boolean prevLocked = (stepPrev < 0.25f);

			int kStart = curLocked ? center : 0;
			int kEnd = curLocked ? center : (states - 1);
			int row = i * states;

			for (int k = kStart; k <= kEnd; k++) {
				float offCur = (k - center) * stepCur;
				float cx = x[i] + normX[i] * offCur;
				float cz = z[i] + normZ[i] * offCur;
				int gY = heightSampler.sampleHeightQuantized(Math.round(cx), Math.round(cz)) - 1;
				float over = gY - waterY[i];
				float terrainCost;
				if (over > 0.0f) {
					// Silna wypukła kara za cięcie wzgórz -> rzeka naturalnie opływa wzniesienia dnem doliny!
					terrainCost = over * 6.8f + over * over * 1.25f;
				} else {
					// Delikatna premia za najniższy punkt naturalnego zagłębienia
					terrainCost = Math.max(-4.5f, over * 0.55f);
				}
				// Bardzo słabe centrowanie działa wyłącznie na idealnie płaskich równinach
				float centerCost = offCur * offCur * 0.007f;
				float nodeCost = terrainCost + centerCost;

				int pStart = prevLocked ? center : (curLocked ? 0 : Math.max(0, k - 2));
				int pEnd = prevLocked ? center : (curLocked ? (states - 1) : Math.min(states - 1, k + 2));
				float bestVal = Float.POSITIVE_INFINITY;
				int bestPrev = center;
				for (int p = pStart; p <= pEnd; p++) {
					float pv = prevDp[p];
					if (pv == Float.POSITIVE_INFINITY) continue;
					float offPrev = (p - center) * stepPrev;
					float dOff = offCur - offPrev;
					// Kara za gwałtowną zmianę boczną gwarantuje płynne łuki wokół wzgórz (bez zygzaków)
					float transCost = dOff * dOff * 0.14f;
					float total = pv + transCost + nodeCost;
					if (total < bestVal) {
						bestVal = total;
						bestPrev = p;
					}
				}
				curDp[k] = bestVal;
				back[row + k] = (byte) bestPrev;
			}
			float[] swap = prevDp;
			prevDp = curDp;
			curDp = swap;
		}

		// 4. Odtworzenie optymalnej ścieżki dolinowej i aplikacja gładkich przesunięć
		float[] chosenOff = new float[n];
		int curState = center;
		if (prevDp[center] == Float.POSITIVE_INFINITY) {
			float bestEnd = Float.POSITIVE_INFINITY;
			for (int k = 0; k < states; k++) {
				if (prevDp[k] < bestEnd) {
					bestEnd = prevDp[k];
					curState = k;
				}
			}
		}
		for (int i = n - 1; i >= 1; i--) {
			chosenOff[i] = (curState - center) * localStep[i];
			curState = back[i * states + curState] & 0xFF;
		}
		chosenOff[0] = 0.0f;

		// 1-przebiegowe lekkie wygładzenie przesunięć bocznych (z pełnym zachowaniem 0 w punktach pinned)
		float[] smoothOff = new float[n];
		for (int i = 1; i < n - 1; i++) {
			if (localStep[i] < 0.25f) {
				smoothOff[i] = 0.0f;
			} else {
				smoothOff[i] = 0.22f * chosenOff[i - 1] + 0.56f * chosenOff[i] + 0.22f * chosenOff[i + 1];
			}
		}
		for (int i = 1; i < n - 1; i++) {
			if (localStep[i] >= 0.25f) {
				x[i] += normX[i] * smoothOff[i];
				z[i] += normZ[i] * smoothOff[i];
			}
		}
	}

	/**
	 * Wymusza na finalnej gęstej krzywej (już po relaksacji, meandrach i splajnie Catmull-Rom),
	 * aby lustro wody {@code waterY[i]} było ZAWSZE zagłębione co najmniej 1 blok poniżej obu otaczających brzegów
	 * (oraz monotonicznie nierosnące z biegiem rzeki). Całkowicie eliminuje wiszącą wodę i wylewanie się rzeki na trawiaste stoki.
	 */
	public static void recessWaterProfileToBanks(
			float[] x,
			float[] z,
			float[] halfWidth,
			float[] waterY,
			int n,
			int startIdx,
			float minWaterY,
			FastHeightSampler heightSampler
	) {
		recessWaterProfileToBanks(x, z, halfWidth, waterY, n, startIdx, n - 1, minWaterY, heightSampler);
	}

	/**
	 * Wariant z zakotwiczonym końcem {@code endIdx} (np. przy ujściu rzeki prosto w taflę jeziora lub zlewiska)
	 * oraz z oddolną ochroną progu hydrologicznego ({@code minRequiredSill}): lokalne zagłębienie lub dno niecki
	 * NIGDY nie ściąga dalszego biegu rzeki pod ziemię i nie powoduje wycinania głębokich rowów!
	 */
	public static void recessWaterProfileToBanks(
			float[] x,
			float[] z,
			float[] halfWidth,
			float[] waterY,
			int n,
			int startIdx,
			int endIdx,
			float minWaterY,
			FastHeightSampler heightSampler
	) {
		if (n < 2) {
			return;
		}
		float[] supported = new float[n];
		int[] gCenterArr = new int[n];
		for (int i = 0; i < n; i++) {
			supported[i] = waterY[i];
			gCenterArr[i] = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
		}

		int from = Math.max(0, startIdx);
		int upto = Math.min(n - 1, Math.max(from - 1, endIdx));

		// Oddolny próg hydrologiczny (od ujścia w górę rzeki): chroni profil przed wpadnięciem na dno niecki/kotła
		// i wycięciem głębokiego rowu przez próg wylotowy poniżej niecki!
		float[] minRequiredSill = new float[n];
		for (int i = n - 1; i >= 0; i--) {
			float passFloor;
			if (i > upto) {
				passFloor = Math.max(minWaterY, waterY[i]);
			} else if (gCenterArr[i] <= minWaterY + 1) {
				passFloor = minWaterY;
			} else {
				passFloor = Math.max(minWaterY, (float) (gCenterArr[i] - 3));
			}
			minRequiredSill[i] = (i == n - 1) ? passFloor : Math.max(minRequiredSill[i + 1], passFloor);
		}

		for (int i = from; i <= upto; i++) {
			int p0 = Math.max(0, i - 2);
			int p1 = Math.min(n - 1, i + 2);
			float tx = x[p1] - x[p0];
			float tz = z[p1] - z[p0];
			float len = (float) Math.hypot(tx, tz);
			float nx = len > 1.0e-4f ? -tz / len : 0.0f;
			float nz = len > 1.0e-4f ? tx / len : 1.0f;

			float hw = halfWidth[i];
			float probeIn = hw + 1.0f;
			float probeOut = hw + 2.5f;

			int gCenter = gCenterArr[i];
			if (gCenter <= minWaterY + 1) {
				supported[i] = minWaterY;
				continue;
			}

			if (gCenter < minRequiredSill[i]) {
				// Węzeł nad zatopionym zagłębieniem / niecką powyżej progu: trzymaj poziom tafli progu zamiast dna dziury!
				supported[i] = Math.max(minWaterY, Math.min(waterY[i], minRequiredSill[i] + 2.5f));
				continue;
			}

			int gL1 = heightSampler.sampleHeightQuantized(Math.round(x[i] + nx * probeIn), Math.round(z[i] + nz * probeIn)) - 1;
			int gL2 = heightSampler.sampleHeightQuantized(Math.round(x[i] + nx * probeOut), Math.round(z[i] + nz * probeOut)) - 1;
			int gR1 = heightSampler.sampleHeightQuantized(Math.round(x[i] - nx * probeIn), Math.round(z[i] - nz * probeIn)) - 1;
			int gR2 = heightSampler.sampleHeightQuantized(Math.round(x[i] - nx * probeOut), Math.round(z[i] - nz * probeOut)) - 1;

			// Ochrona przed 1-blokową lokalną dziurą/jaskinią: jeśli zewnętrzny brzeg jest wyższy, nie zapadamy całej rzeki w 1 dziurę,
			// jednocześnie trzymamy lustro płytko na powierzchni terenu (maks. 2 bloki pod osią doliny — zero rycia rowów!).
			int effL = gL2 > gL1 ? Math.min(gL1 + 2, gL2) : gL1;
			int effR = gR2 > gR1 ? Math.min(gR1 + 2, gR2) : gR1;
			int enclosingBank = Math.min(effL, effR);
			int safeTop = Math.max(gCenter - 2, Math.min(gCenter - 1, enclosingBank - 1));
			supported[i] = Math.max(minWaterY, Math.max(minRequiredSill[i], Math.min(waterY[i], (float) safeTop)));
		}

		// Monotoniczny przebieg w dół biegu rzeki (woda nigdy nie płynie pod górę ani nie wisi ponad brzegami)
		for (int i = 0; i < n; i++) {
			float w = Math.max(minWaterY, supported[i]);
			if (i > 0 && w > waterY[i - 1]) {
				w = waterY[i - 1];
			}
			waterY[i] = w;
		}

		// Subtelne 1-przebiegowe wygładzenie łagodnych spadków bez przekraczania obwiedni supported[] ani monotoniczności
		float[] smoothed = Arrays.copyOf(waterY, n);
		for (int i = Math.max(1, from); i < Math.min(n - 1, upto + 1); i++) {
			if (waterY[i - 1] - waterY[i + 1] <= 3.0f) {
				float avg = 0.25f * waterY[i - 1] + 0.50f * waterY[i] + 0.25f * waterY[i + 1];
				smoothed[i] = Math.max(minWaterY, Math.min(avg, Math.min(supported[i], smoothed[i - 1])));
			} else {
				smoothed[i] = Math.min(waterY[i], smoothed[i - 1]);
			}
		}
		if (n > 1) {
			smoothed[n - 1] = Math.min(smoothed[n - 1], smoothed[n - 2]);
		}
		System.arraycopy(smoothed, 0, waterY, 0, n);
	}

	/**
	 * Upraszczanie / decymacja zbyt gęstych węzłów kratowych A* (4 lub 8 b) do gładkich punktów kontrolnych
	 * oddalonych o min. {@code minSpacing} bloków (z pełnym zachowaniem punktów zakotwiczonych i progów wodospadów).
	 * Dzięki temu splajn Catmull-Rom tworzy szerokie, naturalne łuki zamiast odwzorowywać schodki kraty.
	 */
	public static int decimateControlPoints(
			float[] x,
			float[] z,
			float[] waterY,
			float[] halfW,
			float[] depth,
			float[] aux,
			boolean[] pinned,
			int n,
			float minSpacing
	) {
		if (n <= 4 || minSpacing <= 1.0f) {
			return n;
		}
		int out = 0;
		float lastX = x[0];
		float lastZ = z[0];
		out++;
		for (int i = 1; i < n - 1; i++) {
			boolean mustKeep = (pinned != null && pinned[i]);
			float dist = (float) Math.hypot(x[i] - lastX, z[i] - lastZ);
			if (mustKeep || dist >= minSpacing) {
				x[out] = x[i];
				z[out] = z[i];
				waterY[out] = waterY[i];
				if (halfW != null) halfW[out] = halfW[i];
				if (depth != null) depth[out] = depth[i];
				if (aux != null) aux[out] = aux[i];
				if (pinned != null) pinned[out] = pinned[i];
				lastX = x[i];
				lastZ = z[i];
				out++;
			}
		}
		x[out] = x[n - 1];
		z[out] = z[n - 1];
		waterY[out] = waterY[n - 1];
		if (halfW != null) halfW[out] = halfW[n - 1];
		if (depth != null) depth[out] = depth[n - 1];
		if (aux != null) aux[out] = aux[n - 1];
		if (pinned != null) pinned[out] = pinned[n - 1];
		return out + 1;
	}

	/**
	 * Terenowo bezpieczne upraszczanie (terrain-aware Ramer-Douglas-Peucker) gęstej ścieżki z A* (4b / 8b):
	 * usuwa drobne schodki kraty, ale NIGDY nie ścina zakrętów przez wzgórza ani nie rusza punktów {@code pinned}
	 * ani progów wodospadów. Jeśli cięciwa {@code A -> B} wchodziłaby na wyższy teren niż dolina, dzieli odcinek!
	 */
	public static int simplifyTerrainSafe(
			float[] x,
			float[] z,
			float[] waterY,
			boolean[] pinned,
			int n,
			float maxDeviation,
			float minKeepDist,
			FastHeightSampler heightSampler
	) {
		if (n <= 3) {
			return n;
		}
		boolean[] keep = new boolean[n];
		keep[0] = true;
		keep[n - 1] = true;
		int[] gCache = new int[n];
		for (int i = 0; i < n; i++) {
			gCache[i] = heightSampler.sampleHeightQuantized(Math.round(x[i]), Math.round(z[i])) - 1;
			if (i > 0 && i < n - 1) {
				boolean mustKeep = (pinned != null && pinned[i]);
				if (mustKeep) {
					keep[i] = true;
				}
			}
		}

		// Dzielimy łańcuch między kolejnymi punktami obowiązkowymi (pinned / wodospady)
		int segStart = 0;
		for (int i = 1; i < n; i++) {
			if (keep[i]) {
				rdpTerrainRecursive(x, z, waterY, gCache, keep, segStart, i, maxDeviation, minKeepDist, heightSampler);
				segStart = i;
			}
		}

		int out = 0;
		for (int i = 0; i < n; i++) {
			if (!keep[i]) continue;
			x[out] = x[i];
			z[out] = z[i];
			waterY[out] = waterY[i];
			if (pinned != null) pinned[out] = pinned[i];
			out++;
		}
		return out;
	}

	private static void rdpTerrainRecursive(
			float[] x,
			float[] z,
			float[] waterY,
			int[] gCache,
			boolean[] keep,
			int a,
			int b,
			float maxDeviation,
			float minKeepDist,
			FastHeightSampler heightSampler
	) {
		if (b <= a + 1) {
			return;
		}
		float ax = x[a];
		float az = z[a];
		float dx = x[b] - ax;
		float dz = z[b] - az;
		float segLen = (float) Math.hypot(dx, dz);
		if (segLen < minKeepDist) {
			return;
		}
		float invLen = 1.0f / segLen;
		float maxDist = -1.0f;
		int splitIdx = -1;
		for (int i = a + 1; i < b; i++) {
			float d = Math.abs((x[i] - ax) * dz - (z[i] - az) * dx) * invLen;
			if (d > maxDist) {
				maxDist = d;
				splitIdx = i;
			}
		}
		boolean needSplit = maxDist > maxDeviation;
		if (!needSplit && segLen > minKeepDist * 1.6f) {
			// Weryfikacja, czy prosta cięciwa A -> B nie ścina wzgórza bokiem doliny
			int refG = Math.max(gCache[a], gCache[b]);
			float refW = Math.max(waterY[a], waterY[b]);
			int midG = heightSampler.sampleHeightQuantized(Math.round(ax + dx * 0.5f), Math.round(az + dz * 0.5f)) - 1;
			if (midG > refG + 1 && midG > refW + 2.0f) {
				needSplit = true;
			} else if (segLen > 24.0f) {
				int q1G = heightSampler.sampleHeightQuantized(Math.round(ax + dx * 0.25f), Math.round(az + dz * 0.25f)) - 1;
				int q3G = heightSampler.sampleHeightQuantized(Math.round(ax + dx * 0.75f), Math.round(az + dz * 0.75f)) - 1;
				if ((q1G > refG + 2 && q1G > refW + 2.0f) || (q3G > refG + 2 && q3G > refW + 2.0f)) {
					needSplit = true;
				}
			}
		}
		if (needSplit) {
			if (splitIdx <= a || splitIdx >= b) {
				splitIdx = (a + b) >>> 1;
			}
			keep[splitIdx] = true;
			rdpTerrainRecursive(x, z, waterY, gCache, keep, a, splitIdx, maxDeviation, minKeepDist, heightSampler);
			rdpTerrainRecursive(x, z, waterY, gCache, keep, splitIdx, b, maxDeviation, minKeepDist, heightSampler);
		}
	}

	/**
	 * Nakłada gładkie meandry boczne z ciągłą obwiednią bezpieczeństwa terenowego:
	 * dla każdego węzła wyznacza bezpieczny ułamek {@code safeScale[i] ∈ [0..1]}, a następnie
	 * wielokrotnie rozmywa tę obwiednię wzdłuż osi rzeki, dzięki czemu rzeka płynnie wraca w oś doliny
	 * przed każdym wzgórzem (zero gwałtownych „zębów piły” i uskoków 90°).
	 *
	 * @param rawOffset pożądane przesunięcie boczne (ze znakiem) dla każdego węzła
	 * @param pinned    opcjonalna maska węzłów zakotwiczonych (portale, końce, wodospady)
	 * @param minBoundX / maxBoundX / minBoundZ / maxBoundZ granice dozwolonego okna (lub {@code Integer.MIN_VALUE/MAX_VALUE})
	 * @return liczba węzłów z istotnym przesunięciem meandrowym ({@code |off| >= 3.0})
	 */
	public static int applySmoothMeanders(
			float[] x,
			float[] z,
			int[] valleyGroundY,
			float[] rawOffset,
			boolean[] pinned,
			int n,
			int maxSlopeRise,
			int minBoundX,
			int maxBoundX,
			int minBoundZ,
			int maxBoundZ,
			FastHeightSampler heightSampler
	) {
		if (n < 5) {
			return 0;
		}
		float[] normX = new float[n];
		float[] normZ = new float[n];
		float[] safeScale = new float[n];

		// 1. Gładka normalna liczona z szerokiej cięciwy [i-2..i+2] (zero drgań kąta od kraty)
		for (int i = 0; i < n; i++) {
			int p0 = Math.max(0, i - 2);
			int p1 = Math.min(n - 1, i + 2);
			float tx = x[p1] - x[p0];
			float tz = z[p1] - z[p0];
			float len = (float) Math.hypot(tx, tz);
			if (len > 1.0e-4f) {
				normX[i] = -tz / len;
				normZ[i] = tx / len;
			} else {
				normX[i] = 0.0f;
				normZ[i] = 1.0f;
			}
		}

		// 2. Próbkowanie bezpiecznej amplitudy dla każdego węzła w 3 krokach (0.35, 0.70, 1.0)
		for (int i = 1; i < n - 1; i++) {
			if (pinned != null && pinned[i]) {
				safeScale[i] = 0.0f;
				continue;
			}
			float off = rawOffset[i];
			if (Math.abs(off) < 0.75f) {
				safeScale[i] = 1.0f;
				continue;
			}
			int limitY = valleyGroundY[i] + maxSlopeRise;
			float bestFrac = 0.0f;
			float[] fracs = {0.35f, 0.70f, 1.0f};
			for (float frac : fracs) {
				float cx = x[i] + normX[i] * (off * frac);
				float cz = z[i] + normZ[i] * (off * frac);
				int ix = Math.round(cx);
				int iz = Math.round(cz);
				if (ix < minBoundX || ix > maxBoundX || iz < minBoundZ || iz > maxBoundZ) {
					break;
				}
				int gy = heightSampler.sampleHeightQuantized(ix, iz) - 1;
				if (gy <= limitY) {
					bestFrac = frac;
				} else {
					break;
				}
			}
			safeScale[i] = bestFrac;
		}
		safeScale[0] = 0.0f;
		safeScale[n - 1] = 0.0f;

		// 3. Konserwatywne rozmycie skali (erodujące zbliżenia do zboczy, żeby krzywa płynnie wracała w dolinę)
		float[] tmp = new float[n];
		for (int pass = 0; pass < 4; pass++) {
			tmp[0] = 0.0f;
			tmp[n - 1] = 0.0f;
			for (int i = 1; i < n - 1; i++) {
				if (pinned != null && pinned[i]) {
					tmp[i] = 0.0f;
					continue;
				}
				float blurred = 0.25f * safeScale[i - 1] + 0.50f * safeScale[i] + 0.25f * safeScale[i + 1];
				// Pierwsze 2 przebiegi nie podnoszą skali ponad bezpieczny limit (ochrona zboczy),
				// a kolejne 2 wygładzają profil do klasy C2
				tmp[i] = pass < 2 ? Math.min(safeScale[i], blurred) : blurred;
			}
			System.arraycopy(tmp, 0, safeScale, 0, n);
		}

		// 4. Oblicz końcowe przesunięcie i wygładź jeszcze raz sam wektor przesunięcia
		float[] finalOff = new float[n];
		for (int i = 0; i < n; i++) {
			finalOff[i] = rawOffset[i] * safeScale[i];
		}
		for (int pass = 0; pass < 2; pass++) {
			tmp[0] = 0.0f;
			tmp[n - 1] = 0.0f;
			for (int i = 1; i < n - 1; i++) {
				if (pinned != null && pinned[i]) {
					tmp[i] = 0.0f;
				} else {
					tmp[i] = 0.25f * finalOff[i - 1] + 0.50f * finalOff[i] + 0.25f * finalOff[i + 1];
				}
			}
			System.arraycopy(tmp, 0, finalOff, 0, n);
		}

		int meanderNodes = 0;
		for (int i = 1; i < n - 1; i++) {
			float off = finalOff[i];
			if (Math.abs(off) >= 0.1f) {
				x[i] += normX[i] * off;
				z[i] += normZ[i] * off;
				if (Math.abs(off) >= 3.0f) {
					meanderNodes++;
				}
			}
		}
		return meanderNodes;
	}

	/**
	 * Gęsto próbkuje łamaną krzywą dośrodkową Catmull-Rom ({@code α = 0.5}) z docelowym krokiem
	 * {@code targetSpacing} bloków (np. {@code 2.5} b). Gwarantuje brak ostrych kątów, brak pętli
	 * samoprzecinających oraz ściśle nierosnący profil wysokości lustra wody {@code waterY}.
	 */
	public static ResampledCurve resampleCatmullRom(
			float[] inX,
			float[] inZ,
			float[] inWaterY,
			float[] inHalfW,
			float[] inDepth,
			float[] inAux,
			int n,
			float targetSpacing,
			float minWaterY
	) {
		if (n < 2) {
			return new ResampledCurve(
					Arrays.copyOf(inX, n),
					Arrays.copyOf(inZ, n),
					Arrays.copyOf(inWaterY, n),
					Arrays.copyOf(inHalfW, n),
					Arrays.copyOf(inDepth, n),
					inAux != null ? Arrays.copyOf(inAux, n) : new float[n],
					new float[n]
			);
		}

		// Usuń ewentualne zdegenerowane (niemal pokrywające się) punkty kontrolne
		float[] cx = new float[n];
		float[] cz = new float[n];
		float[] cy = new float[n];
		float[] chw = new float[n];
		float[] cd = new float[n];
		float[] ca = new float[n];
		int m = 0;
		for (int i = 0; i < n; i++) {
			if (m > 0 && i < n - 1) {
				float dx = inX[i] - cx[m - 1];
				float dz = inZ[i] - cz[m - 1];
				if (dx * dx + dz * dz < 0.25f) {
					continue;
				}
			}
			cx[m] = inX[i];
			cz[m] = inZ[i];
			cy[m] = inWaterY[i];
			chw[m] = inHalfW[i];
			cd[m] = inDepth[i];
			ca[m] = inAux != null ? inAux[i] : 0.0f;
			m++;
		}
		if (m < 2) {
			cx[0] = inX[0];
			cz[0] = inZ[0];
			cy[0] = inWaterY[0];
			chw[0] = inHalfW[0];
			cd[0] = inDepth[0];
			ca[0] = inAux != null ? inAux[0] : 0.0f;
			cx[1] = inX[n - 1];
			cz[1] = inZ[n - 1];
			cy[1] = inWaterY[n - 1];
			chw[1] = inHalfW[n - 1];
			cd[1] = inDepth[n - 1];
			ca[1] = inAux != null ? inAux[n - 1] : 0.0f;
			m = 2;
		}

		int estCap = Math.max(16, m * 4);
		float[] outX = new float[estCap];
		float[] outZ = new float[estCap];
		float[] outY = new float[estCap];
		float[] outHw = new float[estCap];
		float[] outD = new float[estCap];
		float[] outAux = new float[estCap];
		int outLen = 0;

		for (int i = 0; i < m - 1; i++) {
			float x1 = cx[i];
			float z1 = cz[i];
			float x2 = cx[i + 1];
			float z2 = cz[i + 1];

			// Ekstrapolacja punktów końcowych dla naturalnej stycznej na starcie i mecie
			float x0 = (i > 0) ? cx[i - 1] : (2.0f * x1 - x2);
			float z0 = (i > 0) ? cz[i - 1] : (2.0f * z1 - z2);
			float x3 = (i + 2 < m) ? cx[i + 2] : (2.0f * x2 - x1);
			float z3 = (i + 2 < m) ? cz[i + 2] : (2.0f * z2 - z1);

			float segLen = (float) Math.hypot(x2 - x1, z2 - z1);
			boolean steepDrop = Math.abs(cy[i] - cy[i + 1]) >= 3.5f;
			int steps = Math.max(1, Math.min(12, Math.round(segLen / Math.max(1.0f, targetSpacing))));

			// Parametryzacja dośrodkowa (Centripetal α = 0.5 -> d^(0.5) = sqrt(d))
			float dt0 = (float) Math.sqrt(Math.max(0.04, Math.hypot(x1 - x0, z1 - z0)));
			float dt1 = (float) Math.sqrt(Math.max(0.04, segLen));
			float dt2 = (float) Math.sqrt(Math.max(0.04, Math.hypot(x3 - x2, z3 - z2)));
			float t0 = 0.0f;
			float t1 = dt0;
			float t2 = t1 + dt1;
			float t3 = t2 + dt2;

			int startStep = (i == 0) ? 0 : 1;
			for (int s = startStep; s <= steps; s++) {
				float u = (float) s / (float) steps;
				float px;
				float pz;
				if (steepDrop || m == 2) {
					// Na pionowym progu wodospadu unikamy nadmiernego odginania splajnu w bok
					px = x1 + (x2 - x1) * u;
					pz = z1 + (z2 - z1) * u;
				} else {
					float t = t1 + (t2 - t1) * u;
					px = evalCentripetalCatmullRom(x0, x1, x2, x3, t0, t1, t2, t3, t);
					pz = evalCentripetalCatmullRom(z0, z1, z2, z3, t0, t1, t2, t3, t);
				}

				// Wysokość wody, szerokość i głębokość interpolujemy gładko bez przerzutów splajnu
				float uSmooth = u * u * (3.0f - 2.0f * u);
				float py = cy[i] + (cy[i + 1] - cy[i]) * (steepDrop ? u : uSmooth);
				float phw = chw[i] + (chw[i + 1] - chw[i]) * uSmooth;
				float pd = cd[i] + (cd[i + 1] - cd[i]) * uSmooth;
				float paux = ca[i] + (ca[i + 1] - ca[i]) * u;

				if (outLen == outX.length) {
					int newCap = outX.length << 1;
					outX = Arrays.copyOf(outX, newCap);
					outZ = Arrays.copyOf(outZ, newCap);
					outY = Arrays.copyOf(outY, newCap);
					outHw = Arrays.copyOf(outHw, newCap);
					outD = Arrays.copyOf(outD, newCap);
					outAux = Arrays.copyOf(outAux, newCap);
				}
				if (outLen > 0 && py > outY[outLen - 1]) {
					py = outY[outLen - 1];
				}
				if (py < minWaterY) {
					py = minWaterY;
				}
				outX[outLen] = px;
				outZ[outLen] = pz;
				outY[outLen] = py;
				outHw[outLen] = phw;
				outD[outLen] = pd;
				outAux[outLen] = paux;
				outLen++;
			}
		}

		outX = Arrays.copyOf(outX, outLen);
		outZ = Arrays.copyOf(outZ, outLen);
		outY = Arrays.copyOf(outY, outLen);
		outHw = Arrays.copyOf(outHw, outLen);
		outD = Arrays.copyOf(outD, outLen);
		outAux = Arrays.copyOf(outAux, outLen);

		float[] curvature = computeSmoothCurvature(outX, outZ, outLen, 6);
		return new ResampledCurve(outX, outZ, outY, outHw, outD, outAux, curvature);
	}

	/** Jednowymiarowy schemat Barry'ego-Goldmana dla krzywej dośrodkowej Catmull-Rom. */
	private static float evalCentripetalCatmullRom(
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

	/**
	 * Wyznacza gładką, znakowaną krzywiznę zakrętu rzeki na szerokiej cięciwie ({@code ±chordSpan} węzłów),
	 * rozmytą dwukrotnie — eliminuje kanciaste, skokowe łachy na małych nierównościach ścieżki.
	 */
	public static float[] computeSmoothCurvature(float[] x, float[] z, int n, int chordSpan) {
		float[] curv = new float[n];
		if (n < 3) {
			return curv;
		}
		int span = Math.max(1, Math.min(chordSpan, (n - 1) / 2));
		for (int i = 1; i < n - 1; i++) {
			int i0 = Math.max(0, i - span);
			int i1 = Math.min(n - 1, i + span);
			float ax = x[i] - x[i0];
			float az = z[i] - z[i0];
			float bx = x[i1] - x[i];
			float bz = z[i1] - z[i];
			float la = (float) Math.hypot(ax, az);
			float lb = (float) Math.hypot(bx, bz);
			if (la > 1.0e-3f && lb > 1.0e-3f) {
				ax /= la;
				az /= la;
				bx /= lb;
				bz /= lb;
				float cross = ax * bz - az * bx;
				curv[i] = clamp(cross * 1.9f, -1.0f, 1.0f);
			}
		}
		float[] tmp = new float[n];
		for (int pass = 0; pass < 3; pass++) {
			tmp[0] = curv[0] * 0.5f;
			tmp[n - 1] = curv[n - 1] * 0.5f;
			for (int i = 1; i < n - 1; i++) {
				tmp[i] = 0.25f * curv[i - 1] + 0.50f * curv[i] + 0.25f * curv[i + 1];
			}
			System.arraycopy(tmp, 0, curv, 0, n);
		}
		return curv;
	}

	/**
	 * Zwraca składową X difeomorficznego 3-oktawowego domain warpingu współrzędnej zapytania rzeki.
	 * Stała Lipschitza ({@code < 0.30}) matematycznie gwarantuje brak zwężeń, samoprzecięć i przerw w korycie.
	 */
	public static float warpOffsetX(double wx, double wz, float scale) {
		float w1 = (valueNoise2D(wx * 0.018, wz * 0.018, 0x517CC1B727220A95L) - 0.5f) * 2.0f;
		float w2 = (valueNoise2D(wx * 0.048 + 13.7, wz * 0.048 - 7.3, 0x9E3779B97F4A7C15L) - 0.5f) * 2.0f;
		float w3 = (valueNoise2D(wx * 0.11 - 5.1, wz * 0.11 + 19.4, 0xBF58476D1CE4E5B9L) - 0.5f) * 2.0f;
		return (w1 * 0.76f + w2 * 0.19f + w3 * 0.05f) * scale;
	}

	/** Zwraca składową Z difeomorficznego 3-oktawowego domain warpingu współrzędnej zapytania rzeki. */
	public static float warpOffsetZ(double wx, double wz, float scale) {
		float w1 = (valueNoise2D(wx * 0.018 + 41.3, wz * 0.018 - 29.1, 0x94D049BB133111EBL) - 0.5f) * 2.0f;
		float w2 = (valueNoise2D(wx * 0.048 - 17.9, wz * 0.048 + 31.2, 0x2545F4914F6CDD1DL) - 0.5f) * 2.0f;
		float w3 = (valueNoise2D(wx * 0.11 + 8.6, wz * 0.11 - 11.8, 0xD1B54A32D192ED03L) - 0.5f) * 2.0f;
		return (w1 * 0.76f + w2 * 0.19f + w3 * 0.05f) * scale;
	}

	/**
	 * Wyznacza bezpieczną skalę domain warpingu dla rzeki o danej półszerokości {@code halfWidth}
	 * (drobne strumienie dostają delikatny warp, szerokie rzeki — wyraźne organiczne zatoczki).
	 */
	public static float warpScaleForWidth(float halfWidth) {
		// Subtelny warp — główny organiczny kształt linii brzegowej pochodzi z rzeczywistych poziomic terenu!
		return clamp(0.38f + halfWidth * 0.15f, 0.48f, 1.35f);
	}

	/**
	 * Subtelna modulacja szerokości linii brzegowej (drobne zatoczki, przewężenia i rozszerzenia).
	 */
	public static float shorelineWidthJitter(double wx, double wz, float halfWidth) {
		float broad = (valueNoise2D(wx * 0.032 + 7.2, wz * 0.032 - 11.4, 0x6A09E667F3BCC909L) - 0.5f) * 2.0f;
		float fine = (valueNoise2D(wx * 0.095 - 3.8, wz * 0.095 + 14.1, 0xBB67AE8584CAA73BL) - 0.5f) * 2.0f;
		float amp = clamp(halfWidth * 0.09f, 0.20f, 0.65f);
		return (broad * 0.78f + fine * 0.22f) * amp;
	}

	/**
	 * Organiczne zaokrąglenie ułamkowej wysokości lustra wody na odcinkach ze spadkiem (bystrza/progi),
	 * dzięki czemu 1-blokowe stopnie wody tworzą naturalne zakrzywione progi zamiast prostej kreski w poprzek nurtu.
	 */
	public static int organicWaterY(float waterYFloat, boolean hasSlope, int minWaterY, int wx, int wz) {
		if (!hasSlope || waterYFloat <= minWaterY + 0.05f) {
			return Math.max(minWaterY, Math.round(waterYFloat));
		}
		float riffle = (valueNoise2D(wx * 0.11, wz * 0.11, 0x3C6EF372FE94F82BL) - 0.5f) * 0.32f;
		return Math.max(minWaterY, Math.round(waterYFloat + riffle));
	}

	/**
	 * Wyznacza naturalną szerokość strefy płynnego przejścia brzegowego (erozji doliny),
	 * poszerzającą się łagodnie wraz ze wzrostem wysokości przyległego zbocza nad lustrem wody.
	 */
	public static float computeNaturalBankWidth(float halfWidth, int overburden) {
		float base = clamp(halfWidth * 1.15f, 4.0f, 8.5f);
		float extra = overburden > 1 ? clamp((overburden - 1) * 0.75f, 0.0f, 7.5f) : 0.0f;
		return Math.min((float) MAX_BANK_PAD, base + extra);
	}

	/**
	 * Ciągły światowo-przestrzenny generator fali meandrów (niezależny od lokalnego indeksu w oknie MacroRegion!).
	 * Zapewnia 100% bezszwową fazę meandrów po obu stronach granic {@link MacroRegion}.
	 */
	public static float worldSpaceMeanderWave(double wx, double wz, float wavelength, long worldSeed) {
		double invL = 1.0 / Math.max(24.0, wavelength);
		// Dwie oktawy płynnego szumu w przestrzeni świata dają naturalne, nieregularne meandry bez powtarzalnej sinusoidy
		float primary = (valueNoise2D(wx * invL * 1.65, wz * invL * 1.65, worldSeed ^ 0x517CC1B727220A95L) - 0.5f) * 2.0f;
		float secondary = (valueNoise2D(wx * invL * 3.4 + 19.1, wz * invL * 3.4 - 23.7, worldSeed ^ 0x94D049BB133111EBL) - 0.5f) * 2.0f;
		return clamp(primary * 1.15f + secondary * 0.35f, -1.25f, 1.25f);
	}

	/**
	 * Fizyczny dobór materiału dna rzeki sterowany kryterium Shieldsa ({@code D_crit = R_h * S / 0.0825} [m])
	 * oraz wtórnymi prądami śrubowymi na zakolach (zewnętrzny nurt = wyższe naprężenie ścinające i grubszy materiał,
	 * wewnętrzna łacha / starorzecze = niskie naprężenie i depozycja mułu/gliny/piasku zgodnie z równaniem Exnera).
	 */
	public static BlockState pickShieldsRiverbedState(
			int wx,
			int wz,
			float effectiveShieldsGrainD,
			boolean isOxbow,
			boolean isBadlands,
			boolean isSwampOrJungle,
			boolean isDesert,
			boolean isColdAlpine,
			boolean isShallowEdge,
			boolean allowSand,
			BlockState rockState
	) {
		float patch = valueNoise2D(wx * 0.11, wz * 0.11, 0xA54FF53A5F1D36F1L);
		float detail = valueNoise2D(wx * 0.29 + 11.3, wz * 0.29 - 5.7, 0x510E527FADE682D1L);
		float n = patch * 0.72f + detail * 0.28f;

		if (isBadlands) {
			if (effectiveShieldsGrainD > 0.14f) return n < 0.55f ? TERRACOTTA_STATE : rockState;
			return (isShallowEdge || n < 0.45f) ? RED_SAND_STATE : TERRACOTTA_STATE;
		}
		if (isDesert) {
			if (effectiveShieldsGrainD > 0.16f) return n < 0.40f ? SAND_STATE : SANDSTONE_STATE;
			return n < 0.74f ? SAND_STATE : SANDSTONE_STATE;
		}
		if (isOxbow || isSwampOrJungle) {
			if (n < 0.48f) return MUD_STATE;
			if (n < 0.78f) return CLAY_STATE;
			return n < 0.92f ? DIRT_STATE : COARSE_DIRT_STATE;
		}
		// 1. Wysokie naprężenie Shieldsa (D_crit > 0.14 m — górskie bystrza / zewnętrzny nurt wąwozu): skała i otoczaki
		if (effectiveShieldsGrainD > 0.14f) {
			if (n < 0.28f) return isColdAlpine ? ANDESITE_STATE : MOSSY_COBBLESTONE_STATE;
			if (n < 0.56f) return COBBLESTONE_STATE;
			if (n < 0.80f) return GRAVEL_STATE;
			return rockState;
		}
		// 2. Średnio-wysokie naprężenie (0.035..0.14 m — podgórskie rzeki żwirowe)
		if (effectiveShieldsGrainD > 0.035f) {
			if (isColdAlpine) {
				if (n < 0.52f) return GRAVEL_STATE;
				if (n < 0.78f) return ANDESITE_STATE;
				return COBBLESTONE_STATE;
			}
			if (n < 0.54f) return GRAVEL_STATE;
			if (n < 0.78f) return COARSE_DIRT_STATE;
			if (n < 0.90f) return COBBLESTONE_STATE;
			return MOSSY_COBBLESTONE_STATE;
		}
		// 3. Średnio-niskie naprężenie (0.008..0.035 m — dojrzałe rzeki nizinne)
		if (effectiveShieldsGrainD > 0.008f) {
			if (allowSand && n < (isShallowEdge ? 0.34f : 0.42f)) return SAND_STATE;
			if (n < 0.50f) return GRAVEL_STATE;
			if (n < 0.74f) return COARSE_DIRT_STATE;
			if (n < 0.88f) return CLAY_STATE;
			return DIRT_STATE;
		}
		// 4. Niskie naprężenie (D_crit <= 0.008 m — głębokie zakola, estuaria, strefy depozycji Exnera)
		if (allowSand && n < 0.36f) return SAND_STATE;
		if (n < 0.42f) return CLAY_STATE;
		if (n < 0.68f) return MUD_STATE;
		if (n < 0.86f) return DIRT_STATE;
		return COARSE_DIRT_STATE;
	}

	/**
	 * Spójny 2D dobór materiału dna rzeki (naturalne łachy żwirowe, piaszczyste mielizny, kieszenie gliny
	 * i zamszone kamienie na bystrzach zamiast losowego szumu blok-po-bloku).
	 */
	public static BlockState pickCoherentRiverbedState(
			int wx,
			int wz,
			boolean isBadlands,
			boolean isSwampOrJungle,
			boolean isDesert,
			boolean isColdAlpine,
			boolean isTurbulent,
			boolean isShallowEdge,
			boolean allowSand,
			BlockState rockState
	) {
		float patch = valueNoise2D(wx * 0.11, wz * 0.11, 0xA54FF53A5F1D36F1L);
		float detail = valueNoise2D(wx * 0.29 + 11.3, wz * 0.29 - 5.7, 0x510E527FADE682D1L);
		float n = patch * 0.72f + detail * 0.28f;

		if (isBadlands) {
			if (isShallowEdge && n < 0.52f) return RED_SAND_STATE;
			return n < 0.30f ? RED_SAND_STATE : (n < 0.55f ? TERRACOTTA_STATE : rockState);
		}
		if (isDesert) {
			if (isShallowEdge) return n < 0.78f ? SAND_STATE : SANDSTONE_STATE;
			return n < 0.62f ? SAND_STATE : SANDSTONE_STATE;
		}
		if (isSwampOrJungle) {
			if (n < 0.44f) return MUD_STATE;
			if (n < 0.74f) return CLAY_STATE;
			return n < 0.90f ? DIRT_STATE : GRAVEL_STATE;
		}
		if (isTurbulent) {
			if (n < 0.28f) return isColdAlpine ? ANDESITE_STATE : MOSSY_COBBLESTONE_STATE;
			if (n < 0.56f) return COBBLESTONE_STATE;
			if (n < 0.82f) return GRAVEL_STATE;
			return rockState;
		}
		if (isColdAlpine) {
			if (n < 0.48f) return GRAVEL_STATE;
			if (n < 0.74f) return ANDESITE_STATE;
			if (n < 0.90f) return CLAY_STATE;
			return COBBLESTONE_STATE;
		}
		if (isShallowEdge) {
			if (allowSand && n < 0.36f) return SAND_STATE;
			if (n < 0.44f) return GRAVEL_STATE;
			if (n < 0.70f) return COARSE_DIRT_STATE;
			if (n < 0.86f) return DIRT_STATE;
			return CLAY_STATE;
		}
		if (n < 0.44f) return GRAVEL_STATE;
		if (allowSand && n < 0.64f) return SAND_STATE;
		if (n < 0.72f) return CLAY_STATE;
		if (n < 0.86f) return COARSE_DIRT_STATE;
		return detail > 0.55f ? MOSSY_COBBLESTONE_STATE : COBBLESTONE_STATE;
	}

	/**
	 * Naturalny materiał linii brzegowej (tuż nad taflą wody): w lasach, tajdze i górach zachowuje naturalną darń
	 * ({@code origTop}) z organicznymi płatami ziemi, błota i żwiru — zero jaskrawego, 1-blokowego „krawężnika” z piasku!
	 */
	public static BlockState pickBankEdgeState(
			int wx,
			int wz,
			BlockState origTop,
			boolean isBadlands,
			boolean isSwampOrJungle,
			boolean isDesert,
			boolean isColdAlpine,
			boolean allowSand
	) {
		float patch = valueNoise2D(wx * 0.13 + 3.1, wz * 0.13 - 8.4, 0x3C6EF372FE94F82BL);
		float detail = valueNoise2D(wx * 0.31 - 4.7, wz * 0.31 + 6.2, 0xBB67AE8584CAA73BL);
		float n = patch * 0.74f + detail * 0.26f;

		if (isDesert) {
			return n < 0.78f ? SAND_STATE : SANDSTONE_STATE;
		}
		if (isBadlands) {
			return n < 0.55f ? RED_SAND_STATE : TERRACOTTA_STATE;
		}
		if (isSwampOrJungle) {
			if (n < 0.38f) return origTop;
			if (n < 0.72f) return MUD_STATE;
			return COARSE_DIRT_STATE;
		}
		if (isColdAlpine) {
			if (n < 0.40f) return origTop;
			if (n < 0.74f) return GRAVEL_STATE;
			return n < 0.90f ? COARSE_DIRT_STATE : ANDESITE_STATE;
		}
		// Las, równiny, tajga: naturalna trawa schodząca do wody, przerywana organicznymi łatami ziemi, żwiru i błota
		if (n < 0.68f) return origTop;
		if (n < 0.82f) return COARSE_DIRT_STATE;
		if (n < 0.91f) return GRAVEL_STATE;
		if (allowSand && n > 0.94f) return SAND_STATE;
		return n < 0.96f ? DIRT_STATE : MUD_STATE;
	}

	/** Dobiera zróżnicowaną skałę na naprawdę stromych, podciętych urwiskach doliny (bez jednolitej szarej ściany). */
	public static BlockState pickCliffRockState(int wx, int wz, int y, boolean isBadlands, boolean isDesert, BlockState origTop) {
		if (y < 0) return DEEPSLATE_STATE;
		if (isBadlands && y >= 48) return TERRACOTTA_STATE;
		if ((isDesert || origTop.is(Blocks.SAND) || origTop.is(Blocks.SANDSTONE)) && y >= 48) return SANDSTONE_STATE;
		float n = valueNoise2D(wx * 0.19, wz * 0.19, 0x6A09E667F3BCC909L);
		if (n < 0.44f) return STONE_STATE;
		if (n < 0.72f) return ANDESITE_STATE;
		if (n < 0.88f) return GRAVEL_STATE;
		return COARSE_DIRT_STATE;
	}

	/** Dobiera naturalną skałę odsłanianą na głębszych podciętych skarpach doliny. */
	public static BlockState pickRockState(int y, boolean isBadlands, boolean isDesert, BlockState origTop) {
		if (y < 0) return DEEPSLATE_STATE;
		if (isBadlands && y >= 48) return TERRACOTTA_STATE;
		if ((isDesert || origTop.is(Blocks.SAND) || origTop.is(Blocks.SANDSTONE)) && y >= 48) return SANDSTONE_STATE;
		return STONE_STATE;
	}

	/** Kwintyczny smoothstep klasy C²: {@code 6t^5 - 15t^4 + 10t^3} (zero krawędzi siatkowych w pochodnych). */
	public static float smootherstep(float edge0, float edge1, float x) {
		float t = clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
		return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f);
	}

	/** Kwintyczny smoothstep w przedziale {@code [0, 1]}. */
	public static float smootherstep01(float t) {
		t = clamp(t, 0.0f, 1.0f);
		return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f);
	}

	public static float clamp(float v, float lo, float hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}

	/** Ciągły szum wartościowy 2D z kwintyczną interpolacją C² (brak artefaktów osiowych). */
	public static float valueNoise2D(double x, double z, long seed) {
		int ix = (int) Math.floor(x);
		int iz = (int) Math.floor(z);
		double fx = x - ix;
		double fz = z - iz;
		double ux = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
		double uz = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);
		double n00 = hash01(ix, iz, seed);
		double n10 = hash01(ix + 1, iz, seed);
		double n01 = hash01(ix, iz + 1, seed);
		double n11 = hash01(ix + 1, iz + 1, seed);
		double a = n00 + (n10 - n00) * ux;
		double b = n01 + (n11 - n01) * ux;
		return (float) (a + (b - a) * uz);
	}

	private static double hash01(int x, int z, long seed) {
		long h = mix64(seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xBF58476D1CE4E5B9L));
		return ((h >>> 40) & 0xFFFFFFL) / (double) 0x1000000L;
	}

	public static long mix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}
}
