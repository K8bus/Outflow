package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;

/**
 * Tracer kręgosłupa (osi centralnej) doliny lodowcowej: bada poprzeczny przekrój ścian doliny,
 * dociąga oś do najniższego dna wklęsłego koryta oraz trasuje kręgosłup zarówno w dół
 * (samodzielne lodowce dolinne), jak i pod górę od basenu jeziora (lodowce zasilające jeziora).
 */
final class ValleySpineTracer {
	private ValleySpineTracer() {
	}

	/**
	 * Krok po kroku skanuje teren w OBU kierunkach prostopadłych do osi spływu, aby potwierdzić
	 * obecność prawdziwych, ciągłych ścian doliny. Jeśli teren spada poniżej {@code centerH - 7}
	 * zanim wzbije się w zbocze, natychmiast oznacza spadek ({@code dropped}) – dzięki temu wypukłe
	 * grzbiety i otwarte stoki nigdy nie zostaną pomylone z zamkniętą doliną!
	 */
	static void sampleValleyCrossSection(
			FastHeightSampler heightSampler,
			float cx,
			float cz,
			int centerH,
			float perpX,
			float perpZ,
			float maxScanDist,
			float stepSize,
			ValleySpine.CrossSectionSample out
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
	static void recenterIntoValleyBottom(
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
	static ValleySpine traceDownhillSpine(
			RegionProfile profile,
			FastHeightSampler heightSampler,
			int seaLevel,
			float startX,
			float startZ
	) {
		boolean litho = profile == RegionProfile.MEGA;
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
		ValleySpine.CrossSectionSample cs = new ValleySpine.CrossSectionSample();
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
		ValleySpine.smoothCoords(xs, zs, count);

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
			float headFade = (float) WorldgenMath.smoothstep(0.0, 0.18, t);
			float snoutFade = 1.0f;
			if (t > 0.84f) {
				float u = Math.min(1.0f, (t - 0.84f) / 0.16f);
				snoutFade = (float) Math.sqrt(Math.max(0.0, 1.0 - u * u));
			}
			// Lód musi zostać poniżej OBU grani bocznych (zostawia min. 6 bloków skały wystającej ponad lód po obu stronach!)
			float safeRidgeCap = Math.max(3.0f, flanks[i] - 6.0f);
			float valleyThick = Math.min(baseMaxThick, Math.max(10.0f, flanks[i] * 0.62f)) * BasinGlacierSystem.wallHeightScale;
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
	static ValleySpine traceLakeFeedingSpine(
			RegionProfile profile,
			FastHeightSampler heightSampler,
			LakeBasinData lake,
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
		boolean litho = profile == RegionProfile.MEGA;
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
		ValleySpine.CrossSectionSample cs = new ValleySpine.CrossSectionSample();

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

		ValleySpine.smoothCoords(xs, zs, count);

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
			float headFade = i == 0 && upCount >= 3 ? 0.45f : (float) (0.55 + 0.45 * WorldgenMath.smoothstep(0.0, 0.25, t));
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
}
