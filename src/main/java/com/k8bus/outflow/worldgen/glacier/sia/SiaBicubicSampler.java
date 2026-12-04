package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;

/**
 * Funkcje próbkowania dwusześciennego Catmull-Rom, odległości proglacjalnej i od klifu,
 * profilu korony klifu, podwodnego kila oraz delikatnych nawiewów śnieżnych na równinach.
 */
final class SiaBicubicSampler {
	private SiaBicubicSampler() {
	}

	/**
	 * Dwusześcienna interpolacja Catmull-Rom na poszerzonej siatce {@code smoothSurfPad} z bezpiecznym
	 * ograniczeniem przeregulowania do zakresu {@code [minCenter - 0.35 .. maxCenter + 0.35]}.
	 */
	static float sampleBicubicSurf(
			SiaGlacierField field,
			int gx, int gz, float fx, float fz,
			float s00, float s10, float s01, float s11
	) {
		float[] pad = field.smoothSurfPad;
		int stride = field.surfPadSide;
		int r0 = gz * stride + gx;
		int r1 = r0 + stride;
		int r2 = r1 + stride;
		int r3 = r2 + stride;

		float c0 = catmullRom(pad[r0], pad[r0 + 1], pad[r0 + 2], pad[r0 + 3], fx);
		float c1 = catmullRom(pad[r1], pad[r1 + 1], pad[r1 + 2], pad[r1 + 3], fx);
		float c2 = catmullRom(pad[r2], pad[r2 + 1], pad[r2 + 2], pad[r2 + 3], fx);
		float c3 = catmullRom(pad[r3], pad[r3 + 1], pad[r3 + 2], pad[r3 + 3], fx);
		float val = catmullRom(c0, c1, c2, c3, fz);

		float minS = Math.min(Math.min(s00, s10), Math.min(s01, s11));
		float maxS = Math.max(Math.max(s00, s10), Math.max(s01, s11));
		return WorldgenMath.clamp(val, minS - 0.35f, maxS + 0.35f);
	}

	static float catmullRom(float p0, float p1, float p2, float p3, float t) {
		float t2 = t * t;
		float t3 = t2 * t;
		return 0.5f * ((2.0f * p1)
				+ (-p0 + p2) * t
				+ (2.0f * p0 - 5.0f * p1 + 4.0f * p2 - p3) * t2
				+ (-p0 + 3.0f * p1 - 3.0f * p2 + p3) * t3);
	}

	static float sampleBicubicGradX(SiaGlacierField field, int gx, int gz, float fx, float fz) {
		float[] pad = field.smoothSurfPad;
		int stride = field.surfPadSide;
		int r0 = gz * stride + gx;
		int r1 = r0 + stride;
		int r2 = r1 + stride;
		int r3 = r2 + stride;

		float dc0 = catmullRomDeriv(pad[r0], pad[r0 + 1], pad[r0 + 2], pad[r0 + 3], fx);
		float dc1 = catmullRomDeriv(pad[r1], pad[r1 + 1], pad[r1 + 2], pad[r1 + 3], fx);
		float dc2 = catmullRomDeriv(pad[r2], pad[r2 + 1], pad[r2 + 2], pad[r2 + 3], fx);
		float dc3 = catmullRomDeriv(pad[r3], pad[r3 + 1], pad[r3 + 2], pad[r3 + 3], fx);
		return catmullRom(dc0, dc1, dc2, dc3, fz) * SiaGlacierConfig.INV_CELL_SIZE;
	}

	static float sampleBicubicGradZ(SiaGlacierField field, int gx, int gz, float fx, float fz) {
		float[] pad = field.smoothSurfPad;
		int stride = field.surfPadSide;
		int r0 = gz * stride + gx;
		int r1 = r0 + stride;
		int r2 = r1 + stride;
		int r3 = r2 + stride;

		float c0 = catmullRom(pad[r0], pad[r0 + 1], pad[r0 + 2], pad[r0 + 3], fx);
		float c1 = catmullRom(pad[r1], pad[r1 + 1], pad[r1 + 2], pad[r1 + 3], fx);
		float c2 = catmullRom(pad[r2], pad[r2 + 1], pad[r2 + 2], pad[r2 + 3], fx);
		float c3 = catmullRom(pad[r3], pad[r3 + 1], pad[r3 + 2], pad[r3 + 3], fx);
		return catmullRomDeriv(c0, c1, c2, c3, fz) * SiaGlacierConfig.INV_CELL_SIZE;
	}

	static float catmullRomDeriv(float p0, float p1, float p2, float p3, float t) {
		float t2 = t * t;
		return 0.5f * ((-p0 + p2)
				+ (4.0f * p0 - 10.0f * p1 + 8.0f * p2 - 2.0f * p3) * t
				+ (-3.0f * p0 + 9.0f * p1 - 9.0f * p2 + 3.0f * p3) * t2);
	}

	/**
	 * Próbkuje dwuliniowo odległość proglacjalną (w blokach) z rozszerzonej siatki {@code proglacialPad},
	 * zwracając {@code fallbackDist} dla współrzędnych poza zakresem bufora.
	 */
	static float sampleProglacialDistPadded(SiaGlacierField field, double worldX, double worldZ, float fallbackDist) {
		double relCellX = (worldX - field.minBlockX) * SiaGlacierConfig.INV_CELL_SIZE + SiaGlacierConfig.PROGLACIAL_PAD_CELLS;
		double relCellZ = (worldZ - field.minBlockZ) * SiaGlacierConfig.INV_CELL_SIZE + SiaGlacierConfig.PROGLACIAL_PAD_CELLS;
		int gx = (int) Math.floor(relCellX);
		int gz = (int) Math.floor(relCellZ);
		if (gx < 0 || gx >= field.proglacialPadSide - 1 || gz < 0 || gz >= field.proglacialPadSide - 1) {
			return fallbackDist;
		}
		float fx = (float) (relCellX - gx);
		float fz = (float) (relCellZ - gz);
		int idx00 = gz * field.proglacialPadSide + gx;
		int idx01 = idx00 + field.proglacialPadSide;
		int cap = SiaGlacierConfig.PROGLACIAL_MAX_BLOCKS + 12;
		int p00 = Math.min(cap, field.proglacialPad[idx00]);
		int p10 = Math.min(cap, field.proglacialPad[idx00 + 1]);
		int p01 = Math.min(cap, field.proglacialPad[idx01]);
		int p11 = Math.min(cap, field.proglacialPad[idx01 + 1]);
		float d0 = p00 + (p10 - p00) * fx;
		float d1 = p01 + (p11 - p01) * fx;
		return d0 + (d1 - d0) * fz;
	}

	/**
	 * Próbkuje ważoną odległość w głąb lodowca od ściany cielenia na podstawie czterech narożników komórki,
	 * pomijając komórki nieobjęte strefą klifu ({@code >= 120}).
	 */
	static float sampleCliffBackDist(
			SiaGlacierField field,
			int idx00, int idx10, int idx01, int idx11,
			float w00, float w10, float w01, float w11,
			float edgeThreshold
	) {
		int cb00 = field.cliffBackDist[idx00];
		int cb10 = field.cliffBackDist[idx10];
		int cb01 = field.cliffBackDist[idx01];
		int cb11 = field.cliffBackDist[idx11];
		float sum = 0.0f;
		float wSum = 0.0f;
		if (cb00 < 120) { sum += cb00 * w00; wSum += w00; }
		if (cb10 < 120) { sum += cb10 * w10; wSum += w10; }
		if (cb01 < 120) { sum += cb01 * w01; wSum += w01; }
		if (cb11 < 120) { sum += cb11 * w11; wSum += w11; }
		if (wSum <= 0.01f) {
			return 999.0f;
		}
		return Math.max(0.0f, (sum / wSum) - edgeThreshold * SiaGlacierConfig.CELL_SIZE);
	}

	/**
	 * Oblicza płynne, proporcjonalne do wysokości ściany wyoblenie korony lodowca w dół ({@code ~15%} wysokości
	 * z łagodną modulacją wzdłuż klifu), rozciągające się od czoła ściany ({@code distBack = 0}) w głąb lodowca
	 * na szerokość rosnącą proporcjonalnie do spadku ({@code 5.5..18.5} bloku).
	 * <p>
	 * Wywoływane z identycznymi parametrami w Przypadku A i C, dzięki czemu przejście między strefą klifu
	 * a trzonem lodowca jest w 100% ciągłe bez żadnych schodków.
	 */
	static float computeCliffCrownBroadDrop(
			float distBack,
			float wallRefH,
			int wx,
			int wz,
			long worldSeed
	) {
		if (distBack >= 20.0f || wallRefH <= 2.5f) {
			return 0.0f;
		}
		float avail = Math.max(0.0f, wallRefH - 3.5f);
		float scaleIn = (float) WorldgenMath.smoothstep(2.5, 5.5, wallRefH);
		double alongMod = 1.0
				+ WorldgenMath.fastSin(wx * 0.036 + wz * 0.029 + ((worldSeed >>> 11) & 255)) * 0.10
				+ WorldgenMath.fastCos(wx * 0.021 - wz * 0.034 + ((worldSeed >>> 19) & 255)) * 0.06;
		float broadDrop = Math.min(7.0f, avail * 0.15f) * scaleIn * (float) alongMod;
		if (broadDrop <= 0.01f) {
			return 0.0f;
		}
		float archWidth = Math.max(5.5f, Math.min(18.5f, 4.2f + broadDrop * 1.85f));
		if (distBack >= archWidth) {
			return 0.0f;
		}
		float u = 1.0f - distBack / archWidth;
		return broadDrop * (float) Math.pow(u, 2.20);
	}

	/**
	 * Wyznacza deterministyczną, bezszwową w skali świata wysokość delikatnych nawiewów śnieżnych ({@code 0.08..0.46} bloku,
	 * tj. {@code 1..4} warstwy) dla zaśnieżonych polan, równin, tajg i łagodnych łąk poza lodowcami.
	 */
	static float computePlainSnowDrift(int wx, int wz, long worldSeed) {
		double s1 = (worldSeed >>> 7) & 255L;
		double s2 = (worldSeed >>> 15) & 255L;
		double s3 = (worldSeed >>> 23) & 255L;
		double warpX = WorldgenMath.fastSin(wx * 0.031 + wz * 0.024 + s1) * 5.0;
		double warpZ = WorldgenMath.fastCos(wx * 0.027 - wz * 0.033 + s2) * 5.0;
		double ux = wx + warpX;
		double uz = wz + warpZ;
		double broad = 0.5 + 0.5 * (WorldgenMath.fastSin(ux * 0.095 + uz * 0.072 + s1) * 0.62
				+ WorldgenMath.fastCos(ux * 0.064 - uz * 0.108 + s2) * 0.38);
		double ripple = 0.5 + 0.5 * WorldgenMath.fastSin(ux * 0.21 - uz * 0.17 + s3);
		double val = broad * 0.78 + ripple * 0.22;
		return (float) (0.08 + 0.38 * Math.pow(val, 1.35));
	}

	/**
	 * Oblicza głęboki, organicznie nachylony (~45°) podwodny spód Y jęzora lodowca cielącego się do jeziora
	 * jako gładką funkcję odległości w głąb od czoła klifu ({@code distBack}), zastępując pionowe 90°
	 * podwodne „kurtyny” rzeźbionym, wypornym kilem z niebieskiego lodu schodzącym ku dnu jeziora.
	 */
	static int computeUnderwaterKeelBottomY(int wx, int wz, int waterLevel, float distBack, long seed) {
		if (distBack > 44.0f) {
			return Integer.MIN_VALUE;
		}
		double bellyWave = Math.sin(wx * 0.082 + wz * 0.064 + ((seed >>> 7) & 255)) * 2.0
				+ Math.cos(wx * 0.155 - wz * 0.125 + ((seed >>> 15) & 255)) * 1.1;
		double keelRib = Math.sin(wx * 0.34 - wz * 0.29 + ((seed >>> 21) & 255)) * 0.85;
		float keelDepth = 2.8f + distBack * 1.18f + distBack * distBack * 0.018f + (float) (bellyWave + keelRib);
		return waterLevel - Math.max(2, Math.round(keelDepth));
	}
}
