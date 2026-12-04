package com.k8bus.outflow.worldgen.glacier.basin;

/**
 * Kręgosłup (oś centralna) krętej doliny lodowcowej, poprowadzony z góry (indeks 0 = kocioł)
 * w dół (indeks {@code count - 1} = czoło jęzora / klif cielenia).
 * Przechowuje współrzędne węzłów, narastającą długość łuku {@code s}, profil dna, wierzchu lodu,
 * grubości, dopuszczalnej połowy szerokości oraz wysokości ścian bocznych.
 */
record ValleySpine(
		int count,
		float[] x,
		float[] z,
		float[] s,
		float[] floorY,
		float[] iceTopY,
		float[] thickness,
		float[] maxHalfW,
		float[] flankWall,
		float totalLength,
		float endFlowX,
		float endFlowZ,
		float avgFlankWall,
		float maxFlankWall,
		float totalDrop
) {
	/** Reużywalny wynik rzutu punktu świata {@code (wx, wz)} na łamaną {@link ValleySpine}. */
	static final class SpineProjection {
		/** Dystans wzdłuż kręgosłupa od początku (kotła). */
		float s;
		/** Odległość boczna ze znakiem (lewo/prawo od osi doliny). */
		float perp;
		/** Wartość bezwzględna odległości bocznej. */
		float absPerp;
		/** Zinterpolowana wysokość górnej powierzchni lodu na osi w tym miejscu. */
		float iceTopY;
		/** Zinterpolowana wysokość dna doliny na osi. */
		float floorY;
		/** Zinterpolowana grubość lodu na osi. */
		float thickness;
		/** Zinterpolowany maksymalny zasięg boczny (połowa szerokości doliny). */
		float maxHalfW;
		/** Czy punkt wychodzi poza początek (za tylną ścianę kotła) z uwzględnieniem marginesu. */
		boolean beyondHead;
		/** Czy punkt wychodzi poza koniec (przed czoło jęzora) z uwzględnieniem marginesu. */
		boolean beyondTip;
	}

	/**
	 * Reużywalny wynik badania poprzecznego przekroju doliny po lewej i prawej stronie osi spływu.
	 */
	static final class CrossSectionSample {
		/** Maksymalne przewyższenie lewej i prawej ściany doliny ponad wysokość środka. */
		float leftWallRise;
		float rightWallRise;
		/** Odległość (w blokach) od środka do szczytu lewej i prawej ściany. */
		float leftWallDist;
		float rightWallDist;
		/** Niższa z obu ścian bocznych – wyznacza bezpieczny limit wysokości wypełnienia doliny. */
		float minWallRise;
		/** Flagi informujące, że teren po lewej/prawej stronie opada zamiast się wznosić (brak ściany / grzbiet). */
		boolean droppedLeft;
		boolean droppedRight;
	}

	/** 3-punktowe wygładzenie (0.22 / 0.56 / 0.22) wewnętrznych współrzędnych łamanej kręgosłupa (końce bez zmian). */
	static void smoothCoords(float[] xs, float[] zs, int count) {
		if (count < 4) {
			return;
		}
		float[] tx = new float[count];
		float[] tz = new float[count];
		tx[0] = xs[0];
		tz[0] = zs[0];
		tx[count - 1] = xs[count - 1];
		tz[count - 1] = zs[count - 1];
		for (int i = 1; i < count - 1; i++) {
			tx[i] = xs[i - 1] * 0.22f + xs[i] * 0.56f + xs[i + 1] * 0.22f;
			tz[i] = zs[i - 1] * 0.22f + zs[i] * 0.56f + zs[i + 1] * 0.22f;
		}
		System.arraycopy(tx, 0, xs, 0, count);
		System.arraycopy(tz, 0, zs, 0, count);
	}

	/**
	 * Rzutuje punkt świata {@code (wx, wz)} na najbliższy segment łamanej {@link ValleySpine}
	 * i wpisuje do {@code out} zinterpolowane parametry: dystans wzdłuż osi {@code s},
	 * przesunięcie boczne {@code perp}, docelową wysokość lodu, dno, grubość, zasięg boczny
	 * oraz flagi wyjścia poza początek/koniec doliny.
	 */
	void projectPoint(float wx, float wz, float headPad, float tipPad, SpineProjection out) {
		float bestDistSq = Float.POSITIVE_INFINITY;
		int bestSeg = 0;
		float bestU = 0.0f;
		float bestRawDot = 0.0f;
		float bestSegLen = 1.0f;
		float bestTx = this.endFlowX;
		float bestTz = this.endFlowZ;
		float bestPx = this.x[0];
		float bestPz = this.z[0];

		int lastSeg = this.count - 2;
		for (int i = 0; i <= lastSeg; i++) {
			float x0 = this.x[i];
			float z0 = this.z[i];
			float dx = this.x[i + 1] - x0;
			float dz = this.z[i + 1] - z0;
			float segLenSq = dx * dx + dz * dz;
			if (segLenSq < 1.0e-4f) continue;
			float segLen = (float) Math.sqrt(segLenSq);
			float invLen = 1.0f / segLen;
			float tx = dx * invLen;
			float tz = dz * invLen;
			float rawDot = (wx - x0) * tx + (wz - z0) * tz;
			float u = Math.max(0.0f, Math.min(1.0f, rawDot * invLen));
			float px = x0 + dx * u;
			float pz = z0 + dz * u;
			float ex = wx - px;
			float ez = wz - pz;
			float distSq = ex * ex + ez * ez;
			if (distSq < bestDistSq) {
				bestDistSq = distSq;
				bestSeg = i;
				bestU = u;
				bestRawDot = rawDot;
				bestSegLen = segLen;
				bestTx = tx;
				bestTz = tz;
				bestPx = px;
				bestPz = pz;
			}
		}

		float s0 = this.s[bestSeg];
		float s1 = this.s[bestSeg + 1];
		out.s = s0 + (s1 - s0) * bestU;
		float perp = (wx - bestPx) * (-bestTz) + (wz - bestPz) * bestTx;
		out.perp = perp;
		out.absPerp = Math.abs(perp);
		out.iceTopY = this.iceTopY[bestSeg] + (this.iceTopY[bestSeg + 1] - this.iceTopY[bestSeg]) * bestU;
		out.floorY = this.floorY[bestSeg] + (this.floorY[bestSeg + 1] - this.floorY[bestSeg]) * bestU;
		out.thickness = this.thickness[bestSeg] + (this.thickness[bestSeg + 1] - this.thickness[bestSeg]) * bestU;
		out.maxHalfW = this.maxHalfW[bestSeg] + (this.maxHalfW[bestSeg + 1] - this.maxHalfW[bestSeg]) * bestU;
		out.beyondHead = (bestSeg == 0 && bestRawDot < -headPad);
		out.beyondTip = (bestSeg == lastSeg && bestRawDot > bestSegLen + tipPad);
	}
}
