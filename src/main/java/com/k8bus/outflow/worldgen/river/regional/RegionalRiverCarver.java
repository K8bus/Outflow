package com.k8bus.outflow.worldgen.river.regional;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.glacier.sia.SiaColumnSample;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.river.geometry.RiverChannelNoise;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Organicznie rzeźbi w pojedynczym chunku {@code 16x16} wszystkie przecinające go rzeki algebraiczne i starorzecza:
 * bezszwowe pole gładkiej rzeźby 3D ({@code 7x7} Gauss na siatce {@code 4b}) oraz ujednolicone wielorzeczne
 * kompozytowanie kolumn (priorytet: lodowiec -> aktywna woda -> łacha Exnera -> skarpa).
 */
final class RegionalRiverCarver {
	/** Maksymalna tolerowana wysokość zbocza nad lustrem wody przy otwartym rzeźbieniu koryta (zero sztucznych kanionów!). */
	private static final int MAX_CHANNEL_OVERBURDEN = 12;
	/** Maksymalna wysokość zbocza dla skarpy — identyczna jak dla koryta, więc nigdy nie powstają suche rowy ani kamienne blizny. */
	private static final int MAX_BANK_OVERBURDEN = 12;

	private static final BlockState DIRT_STATE = Blocks.DIRT.defaultBlockState();

	private RegionalRiverCarver() {
	}

	static boolean placeRiversInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkX,
			int chunkZ,
			int seaLevel,
			List<RegionalRiver> chunkRivers,
			List<LakeBasinData> chunkLakes,
			SiaGlacierField siaGlacier,
			FastHeightSampler heightSampler,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		if (chunkRivers == null || chunkRivers.isEmpty()) {
			return false;
		}
		int chunkMinX = chunkX << 4;
		int chunkMinZ = chunkZ << 4;
		int chunkMaxX = chunkMinX + 15;
		int chunkMaxZ = chunkMinZ + 15;
		int oceanWaterY = seaLevel - 1; // 62
		int rCount = chunkRivers.size();

		// 1. Wstępne filtrowanie segmentów każdej rzeki przecinających ten chunk (zero pracy, jeśli brak przecięć!)
		int[][] riverSegs = new int[rCount][];
		int[] riverSegCounts = new int[rCount];
		boolean anyRiverActive = false;
		for (int ri = 0; ri < rCount; ri++) {
			RegionalRiver river = chunkRivers.get(ri);
			int n = river.nodeX.length;
			if (n < 2) continue;
			float warpScale = river.warpScale;
			int[] segs = new int[32];
			int segCount = 0;
			for (int s = 0; s < n - 1; s++) {
				int pad = (int) Math.ceil(Math.max(river.halfWidth[s], river.halfWidth[s + 1]) + RiverChannelNoise.MAX_BANK_PAD + warpScale) + 3;
				int sx0 = (int) Math.floor(Math.min(river.nodeX[s], river.nodeX[s + 1])) - pad;
				int sx1 = (int) Math.ceil(Math.max(river.nodeX[s], river.nodeX[s + 1])) + pad;
				int sz0 = (int) Math.floor(Math.min(river.nodeZ[s], river.nodeZ[s + 1])) - pad;
				int sz1 = (int) Math.ceil(Math.max(river.nodeZ[s], river.nodeZ[s + 1])) + pad;
				if (sx1 >= chunkMinX && sx0 <= chunkMaxX && sz1 >= chunkMinZ && sz0 <= chunkMaxZ) {
					if (segCount == segs.length) {
						segs = Arrays.copyOf(segs, segs.length << 1);
					}
					segs[segCount++] = s;
				}
			}
			if (segCount > 0) {
				riverSegs[ri] = segs;
				riverSegCounts[ri] = segCount;
				anyRiverActive = true;
			}
		}
		if (!anyRiverActive) {
			return false;
		}

		List<BoundingBox> structureBoxes = SiaGlacierField.collectNearbyStructureBoxes(
				level, chunkX, chunkZ, chunkMinX, chunkMinZ
		);

		Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
		Holder.Reference<Biome> riverBiome = biomeRegistry.getHolderOrThrow(Biomes.RIVER);
		Holder.Reference<Biome> frozenRiverBiome = biomeRegistry.getHolderOrThrow(Biomes.FROZEN_RIVER);
		long[] writtenBiomeQuarts = new long[sections.length];

		@SuppressWarnings("unchecked")
		Holder<Biome>[] quartBiomes = new Holder[16];
		SiaColumnSample glacierSample = (siaGlacier != null && !siaGlacier.empty)
				? new SiaColumnSample()
				: null;

		// 2. Jednorazowy zrzut nietkniętej powierzchni 16x16 chunku (gwarantuje czyste, wielorzeczne kompozytowanie zlewisk!)
		int[] colTopWS = new int[256];
		int[] colGroundY = new int[256];
		int[] colHighestWaterY = new int[256];
		BlockState[] colOrigTop = new BlockState[256];
		BlockState[] colOrigSub = new BlockState[256];
		boolean[] colHadSnow = new boolean[256];
		boolean[] colHitGlacierIce = new boolean[256];
		boolean[] colProtected = new boolean[256];

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				int col = (lx << 4) | lz;
				if (ChunkColumnUtil.isInsideProtectedStructure2D(structureBoxes, wx, wz)) {
					colProtected[col] = true;
					continue;
				}
				int topWS = Math.min(maxY - 1, wsHeightmap.getFirstAvailable(lx, lz));
				colTopWS[col] = topWS;
				int groundY = topWS;
				BlockState origTop = Blocks.GRASS_BLOCK.defaultBlockState();
				BlockState origSub = DIRT_STATE;
				int highestWater = Integer.MIN_VALUE;
				while (groundY > minY) {
					int secIdx = (groundY >> 4) - minSectionY;
					if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
						groundY = (groundY & ~15) - 1;
						continue;
					}
					BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY, lz);
					if (st.is(Blocks.PACKED_ICE) || st.is(Blocks.BLUE_ICE)) {
						colHitGlacierIce[col] = true;
						break;
					}
					if (st.is(Blocks.SNOW) || st.is(Blocks.POWDER_SNOW)) {
						colHadSnow[col] = true;
					}
					if (st.is(Blocks.WATER) && groundY > highestWater) {
						highestWater = groundY;
					}
					if (ChunkColumnUtil.isSolidRiverTerrain(st)) {
						origTop = st;
						BlockState below = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY - 1, lz);
						origSub = ChunkColumnUtil.isSolidRiverTerrain(below) ? below : DIRT_STATE;
						break;
					}
					groundY--;
				}
				colGroundY[col] = groundY;
				colHighestWaterY[col] = highestWater;
				colOrigTop[col] = origTop;
				colOrigSub[col] = origSub;
			}
		}

		// 3. Bezszwowe światowo-przestrzenne pole gładkiej wysokości 3D (7x7 na siatce 4b -> 5x5 Gauss -> dwuliniowa 16x16)
		float[] smoothH = buildSmoothChunkHeightField(chunkMinX, chunkMinZ, colGroundY, heightSampler);

		boolean placedAny = false;

		// 4. Ujednolicone kompozytowanie wszystkich rzek na kolumnę (lx, lz)
		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				int col = (lx << 4) | lz;
				if (colProtected[col]) {
					continue;
				}

				int topWS = colTopWS[col];
				int groundY = colGroundY[col];
				int highestWater = colHighestWaterY[col];
				BlockState origTop = colOrigTop[col];
				BlockState origSub = colOrigSub[col];
				boolean hadSnow = colHadSnow[col];
				boolean hitGlacierIce = colHitGlacierIce[col];
				float smoothGroundY = smoothH[col];

				// Wykrywanie lodu lodowca SIA
				boolean onGlacier = false;
				int glacierIceTopY = Integer.MIN_VALUE;
				int glacierBedY = Integer.MIN_VALUE;
				if (glacierSample != null) {
					siaGlacier.evaluateColumn(wx, wz, glacierSample);
					if (glacierSample.hasIce && glacierSample.renderThickness >= 1.2f) {
						onGlacier = true;
						glacierIceTopY = glacierSample.iceTopY;
						glacierBedY = glacierSample.iceBottomY;
					}
				}

				int bz = lz >> 2;
				int quartSlot = (bx << 2) | bz;
				Holder<Biome> biome = quartBiomes[quartSlot];
				boolean biomeLoaded = (biome != null);
				boolean isCold = false;
				boolean isBadlands = false;
				boolean isSwampOrJungle = false;
				boolean isDesert = false;

				// Akumulator kanału aktywnego (woda)
				int chanHits = 0;
				int chanWaterY = Integer.MAX_VALUE;
				int chanBedY = Integer.MAX_VALUE;
				float chanShieldsD = 0.0f;
				float chanMinRadial = 1.0f;
				boolean chanAllOxbow = true;
				boolean chanAllowSand = false;
				int chanLakeFloorClamp = Integer.MIN_VALUE;

				// Akumulator wyeksponowanej łachy odkładczej Exnera (ustępuje aktywnej wodzie innego cieku!)
				boolean hasPointBar = false;
				int pbTopY = Integer.MAX_VALUE;

				// Akumulator skarpy dolinowej (ustępuje aktywnej wodzie i łasze!)
				boolean hasBank = false;
				int bankMinTargetY = groundY;
				int bankWaterYRef = oceanWaterY;
				float bankMinS = 1.0f;
				float bankMinInnerSign = 1.0f;
				boolean bankAllowSand = false;
				boolean bankWantsWetEdge = false;
				boolean bankWantsRim = false;
				int bankRimY = groundY;
				boolean bankSetBiome = false;

				// Akumulator przejścia pod/na lodowcu SIA
				boolean hasGlacierChannel = false;
				int glacWaterY = Integer.MAX_VALUE;
				int glacDepthInt = 1;
				float glacRadFrac = 1.0f;

				for (int ri = 0; ri < rCount; ri++) {
					int segCount = riverSegCounts[ri];
					if (segCount == 0) continue;
					RegionalRiver river = chunkRivers.get(ri);
					int[] segs = riverSegs[ri];
					float warpScale = river.warpScale;

					float qwx = wx + RiverChannelNoise.warpOffsetX(wx, wz, warpScale);
					float qwz = wz + RiverChannelNoise.warpOffsetZ(wx, wz, warpScale);

					float bestDist = Float.POSITIVE_INFINITY;
					float bestHw = 0.0f;
					float bestDepth = 0.0f;
					float bestCurv = 0.0f;
					float bestShieldsD = 0.02f;
					float bestSignedSide = 0.0f;
					float bestWaterYFloat = oceanWaterY;
					boolean bestHasSlope = false;
					boolean bestEstuary = false;
					int bestSeg = -1;

					for (int si = 0; si < segCount; si++) {
						int s = segs[si];
						float ax = river.nodeX[s];
						float az = river.nodeZ[s];
						float dx = river.nodeX[s + 1] - ax;
						float dz = river.nodeZ[s + 1] - az;
						float lenSq = dx * dx + dz * dz;
						float t = lenSq > 1.0e-5f ? ((qwx - ax) * dx + (qwz - az) * dz) / lenSq : 0.0f;
						if (t < 0.0f) t = 0.0f;
						else if (t > 1.0f) t = 1.0f;
						float px = ax + dx * t;
						float pz = az + dz * t;
						float vx = qwx - px;
						float vz = qwz - pz;
						float dist = (float) Math.hypot(vx, vz);
						if (dist < bestDist) {
							bestDist = dist;
							bestHw = river.halfWidth[s] + (river.halfWidth[s + 1] - river.halfWidth[s]) * t;
							bestDepth = river.depth[s] + (river.depth[s + 1] - river.depth[s]) * t;
							bestCurv = river.curvature[s] + (river.curvature[s + 1] - river.curvature[s]) * t;
							bestShieldsD = river.shieldsGrainD[s] + (river.shieldsGrainD[s + 1] - river.shieldsGrainD[s]) * t;
							float len = (float) Math.sqrt(Math.max(1.0e-5f, lenSq));
							bestSignedSide = (dx * vz - dz * vx) / len;
							bestWaterYFloat = river.waterYFloat[s] + (river.waterYFloat[s + 1] - river.waterYFloat[s]) * t;
							bestHasSlope = !river.isOxbow && (river.waterYFloat[s] - river.waterYFloat[s + 1]) > 0.12f;
							bestEstuary = river.isEstuary[s] || river.isEstuary[s + 1];
							bestSeg = s;
						}
					}

					if (bestSeg < 0 || bestDist > bestHw + RiverChannelNoise.MAX_BANK_PAD + 2.0f) {
						continue;
					}

					float widthJitter = RiverChannelNoise.shorelineWidthJitter(wx, wz, bestHw);
					float effHw = Math.max(0.95f, bestHw + widthJitter);
					int bestWaterY = RiverChannelNoise.organicWaterY(bestWaterYFloat, bestHasSlope, oceanWaterY, wx, wz);
					boolean hasExistingWaterAtLevel = highestWater >= bestWaterY - 1;

					// Bezszwowa modulacja linii brzegowej gładką rzeźbą 3D terenu (zero schodków i zero szwów między chunkami!)
					float smoothOver = Math.max(0.0f, smoothGroundY - bestWaterYFloat);
					if (!river.isOxbow) {
						if (smoothOver >= 1.2f) {
							float hillPush = WorldgenMath.smootherstep(1.2f, 9.5f, smoothOver)
									* Math.min(2.8f, bestHw * 0.38f);
							effHw = Math.max(Math.max(1.20f, bestHw * 0.58f), effHw - hillPush);
						} else if (smoothGroundY <= bestWaterYFloat + 1.2f) {
							float flatSpread = WorldgenMath.smootherstep(1.2f, -0.6f, smoothGroundY - bestWaterYFloat)
									* Math.min(1.35f, bestHw * 0.24f);
							effHw += flatSpread;
						}
					}

					int overburden = Math.max(0, Math.round(smoothOver));
					float bankWidth = RiverChannelNoise.computeNaturalBankWidth(effHw, Math.max(overburden, Math.max(0, groundY - bestWaterY)));
					if (effHw < 2.0f) {
						bankWidth *= (0.45f + 0.55f * (effHw / 2.0f));
					}
					if (river.isOxbow) {
						bankWidth *= 0.72f;
					}
					float effOuter = effHw + bankWidth;
					if (bestDist > effOuter) {
						continue;
					}

					// Współpraca z jeziorami: ustąp wyższym jeziorom oraz chroń głęboką taflę otwartej wody
					boolean blockedByHigherLake = false;
					boolean inDeepOpenLakeWater = false;
					int lakeFloorClamp = Integer.MIN_VALUE;
					if (chunkLakes != null) {
						for (int l = 0, ls = chunkLakes.size(); l < ls; l++) {
							LakeBasinData lake = chunkLakes.get(l);
							if (wx >= lake.minBlockX && wx <= lake.maxBlockX
									&& wz >= lake.minBlockZ && wz <= lake.maxBlockZ
									&& lake.containsBlock(wx, wz)) {
								boolean isSourceLake = river.isLakeOutflow
										&& lake.startX == river.sourceLakeStartX
										&& lake.startZ == river.sourceLakeStartZ;
								boolean hasWaterAtLakeTop = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, lake.waterLevel, lz).is(Blocks.WATER);
								if (!isSourceLake && (lake.waterLevel > bestWaterY + 1
										|| (lake.waterLevel > bestWaterY && hasWaterAtLakeTop))) {
									blockedByHigherLake = true;
									break;
								}
								if (hasWaterAtLakeTop && lake.waterLevel >= bestWaterY - 1 && groundY < bestWaterY - 1) {
									inDeepOpenLakeWater = true;
								} else if (bestWaterY > lake.waterLevel + 1 && (lake.waterLevel - 1) > lakeFloorClamp) {
									lakeFloorClamp = lake.waterLevel - 1;
								}
							}
						}
					}
					if (blockedByHigherLake || inDeepOpenLakeWater) {
						continue;
					}

					// Przejście rzeki przez jęzor lodowca SIA
					if (onGlacier) {
						if (river.isOxbow || bestDist > effHw) {
							continue;
						}
						float radFrac = Math.min(1.0f, bestDist / Math.max(1.0f, effHw));
						int colDepthInt = Math.max(1, Math.min(3, Math.round(bestDepth * (1.0f - radFrac * radFrac * 0.65f))));
						if (!hasGlacierChannel || radFrac < glacRadFrac) {
							hasGlacierChannel = true;
							glacWaterY = bestWaterY;
							glacDepthInt = colDepthInt;
							glacRadFrac = radFrac;
						}
						continue;
					}

					if (hitGlacierIce && bestDist > effHw) {
						continue;
					}

					if (bestWaterY <= oceanWaterY && hasExistingWaterAtLevel && groundY < bestWaterY) {
						continue;
					}

					boolean inChannel = bestDist <= effHw;
					int maxAllowedGround = inChannel ? (bestWaterY + MAX_CHANNEL_OVERBURDEN) : (bestWaterY + MAX_BANK_OVERBURDEN);
					if (groundY > maxAllowedGround) {
						continue;
					}

					if (!biomeLoaded) {
						biome = chunk.getNoiseBiome(bx, bestWaterY >> 2, bz);
						quartBiomes[quartSlot] = biome;
						biomeLoaded = true;
					}
					isCold = biome.value().getBaseTemperature() < 0.15f;
					boolean isColdAlpine = isCold && bestWaterY >= 92;
					isBadlands = biome.is(BiomeTags.IS_BADLANDS);
					isSwampOrJungle = biome.is(BiomeTags.IS_JUNGLE) || biome.is(BiomeTags.HAS_SWAMP_HUT);
					isDesert = biome.is(BiomeTags.HAS_DESERT_PYRAMID) || !biome.value().hasPrecipitation();

					float radialRatio = WorldgenMath.clamp(bestDist / Math.max(1.0f, effHw), 0.0f, 1.0f);
					boolean allowSand = isDesert || isBadlands || bestEstuary
							|| (bestWaterY <= seaLevel + 10 && effHw >= 4.5f && !isColdAlpine && !river.isOxbow);

					// Znakowana strona zakola: > 0 po stronie wewnętrznej (łacha depozycyjna), < 0 po zewnętrznej (nurt podcinający)
					float innerSign = river.isOxbow ? 0.0f : (bestCurv * (bestSignedSide >= 0.0f ? 1.0f : -1.0f));
					float helicalShearFactor = WorldgenMath.clamp(1.0f - innerSign * 0.65f, 0.28f, 1.85f);
					float effShieldsD = bestShieldsD * helicalShearFactor;

					if (inChannel) {
						int localWaterY = bestWaterY;
						if (!hasExistingWaterAtLevel && groundY < localWaterY - 2) {
							localWaterY = Math.max(oceanWaterY, groundY);
						}
						float normSigned = WorldgenMath.clamp(bestSignedSide / Math.max(1.0f, effHw), -1.0f, 1.0f);
						float thalwegShift = river.isOxbow ? 0.0f : WorldgenMath.clamp(-bestCurv * 0.48f, -0.48f, 0.48f);
						float shiftedDist = Math.abs(normSigned - thalwegShift) / Math.max(0.52f, 1.0f - Math.abs(thalwegShift) * 0.40f);
						float prof = Math.max(0.0f, 1.0f - shiftedDist * shiftedDist);

						// Depozycyjna łacha wewnętrzna (równanie Exnera przy niskim naprężeniu ścinającym na wewnętrznym łuku)
						float barFactor = river.isOxbow ? 0.0f : (WorldgenMath.smootherstep(0.18f, 0.72f, innerSign)
								* WorldgenMath.smootherstep(0.46f, 0.90f, radialRatio));
						float barNoise = (WorldgenMath.valueNoise2D(wx * 0.14, wz * 0.14, 0x243F6A8885A308D3L) - 0.5f) * 0.14f;
						boolean isExposedPointBar = !river.isOxbow && !bestEstuary && !isCold
								&& effHw >= 4.5f && localWaterY <= seaLevel + 16
								&& (barFactor + barNoise) > 0.70f
								&& groundY >= localWaterY - 1;

						if (isExposedPointBar) {
							if (!hasPointBar || localWaterY < pbTopY) {
								hasPointBar = true;
								pbTopY = localWaterY;
							}
							continue;
						}

						float bedUndulation = (WorldgenMath.valueNoise2D(wx * 0.13, wz * 0.13, 0x7F4A7C15L) - 0.5f) * 0.55f;
						float shoalScale = 1.0f - barFactor * 0.62f;
						float edgeShallow = (innerSign >= -0.15f)
								? WorldgenMath.smootherstep(0.66f, 1.0f, radialRatio)
								: 0.0f;
						float rawDepth = bestDepth * (0.22f + 0.78f * prof) * shoalScale + bedUndulation;
						float colDepth = Math.max(1.0f, rawDepth * (1.0f - edgeShallow * 0.60f) + edgeShallow * 1.0f);
						int bedY = Math.max(minY + 2, localWaterY - Math.round(colDepth));
						if (lakeFloorClamp > Integer.MIN_VALUE && bedY < lakeFloorClamp) {
							bedY = lakeFloorClamp;
						}
						if (bedY >= localWaterY) {
							bedY = Math.max(minY + 2, localWaterY - 1);
						}

						chanHits++;
						if (localWaterY < chanWaterY) chanWaterY = localWaterY;
						if (bedY < chanBedY) chanBedY = bedY;
						if (effShieldsD > chanShieldsD) chanShieldsD = effShieldsD;
						if (radialRatio < chanMinRadial) chanMinRadial = radialRatio;
						chanAllOxbow &= river.isOxbow;
						chanAllowSand |= allowSand;
						if (lakeFloorClamp > chanLakeFloorClamp) chanLakeFloorClamp = lakeFloorClamp;
					} else {
						// Dyfuzyjna skarpa doliny rzecznej (równowaga dyfuzji stokowej klasy C^2 bez ostrego uskoku krawędzi)
						float rawS = WorldgenMath.clamp((bestDist - effHw) / Math.max(1.0f, effOuter - effHw), 0.0f, 1.0f);
						float contourWobble = (WorldgenMath.valueNoise2D(wx * 0.13, wz * 0.13, 0x9E3779B97F4A7C15L) - 0.5f) * 0.08f;
						float s = WorldgenMath.clamp(rawS + contourWobble, 0.0f, 1.0f);
						float blend = WorldgenMath.smootherstep01(s);
						float bankCurve = innerSign < -0.18f ? (blend + (1.0f - blend) * blend * 0.48f) : blend;
						if (groundY > bestWaterY + 5) {
							float highFade = WorldgenMath.smootherstep(5.0f, (float) MAX_BANK_OVERBURDEN, groundY - bestWaterY);
							bankCurve = bankCurve + (1.0f - bankCurve) * highFade;
						}
						int minBankY = bestWaterY + 1;
						if (groundY > minBankY) {
							int targetY = Math.round(minBankY + (groundY - minBankY) * bankCurve);
							if (targetY < bankMinTargetY) {
								bankMinTargetY = targetY;
								bankWaterYRef = bestWaterY;
								hasBank = true;
							} else if (targetY == groundY && s < 0.12f && groundY <= bestWaterY + 1) {
								bankWantsWetEdge = true;
								bankWaterYRef = bestWaterY;
								hasBank = true;
							}
						} else if (groundY < bestWaterY && groundY >= bestWaterY - 2 && !hasExistingWaterAtLevel && s < 0.24f) {
							float rimFade = WorldgenMath.smootherstep01(s / 0.24f);
							int rimY = Math.round(bestWaterY - (bestWaterY - groundY) * rimFade);
							if (rimY > groundY && (!bankWantsRim || rimY > bankRimY)) {
								bankWantsRim = true;
								bankRimY = rimY;
								bankWaterYRef = bestWaterY;
								hasBank = true;
							}
						}
						if (s < bankMinS) bankMinS = s;
						if (innerSign < bankMinInnerSign) bankMinInnerSign = innerSign;
						bankAllowSand |= allowSand;
						if (s < 0.42f) {
							bankSetBiome = true;
							if (!hasBank) bankWaterYRef = bestWaterY;
						}
					}
				}

				// 5. Zapis JEDNEGO, bezszwowo skompozytowanego wyniku kolumny (priorytet: lodowiec -> woda -> łacha -> skarpa)!
				if (hasGlacierChannel) {
					RegionalRiverColumnWriter.writeGlacierChannelColumn(
							chunk, sections, minY, maxY, minSectionY, writtenBiomeQuarts,
							wx, lx, bx, wz, lz, bz, topWS,
							glacierIceTopY, glacierBedY, glacWaterY, glacDepthInt, glacRadFrac,
							frozenRiverBiome, mutablePos
					);
					placedAny = true;
				} else if (chanHits > 0) {
					RegionalRiverColumnWriter.writeActiveChannelColumn(
							chunk, sections, minY, minSectionY, writtenBiomeQuarts,
							wx, lx, bx, wz, lz, bz, topWS,
							chanHits, chanWaterY, chanBedY, chanShieldsD, chanMinRadial,
							chanAllOxbow, chanAllowSand, chanLakeFloorClamp,
							origTop, isCold, isBadlands, isSwampOrJungle, isDesert,
							riverBiome, frozenRiverBiome, mutablePos
					);
					placedAny = true;
				} else if (hasPointBar) {
					RegionalRiverColumnWriter.writePointBarColumn(
							chunk, sections, minY, minSectionY, writtenBiomeQuarts,
							wx, lx, bx, wz, lz, bz, topWS, pbTopY, oceanWaterY,
							isCold, isSwampOrJungle, isDesert,
							riverBiome, frozenRiverBiome, mutablePos
					);
					placedAny = true;
				} else if (hasBank || bankSetBiome) {
					if (RegionalRiverColumnWriter.writeBankColumn(
							chunk, sections, minY, maxY, minSectionY, writtenBiomeQuarts,
							wx, lx, bx, wz, lz, bz, topWS, groundY,
							bankMinTargetY, bankWaterYRef, bankMinS, bankMinInnerSign,
							bankAllowSand, bankWantsWetEdge, bankWantsRim, bankRimY, bankSetBiome,
							origTop, origSub, hadSnow, isCold, isBadlands, isSwampOrJungle, isDesert,
							riverBiome, frozenRiverBiome, mutablePos
					)) {
						placedAny = true;
					}
				}
			}
		}

		return placedAny;
	}

	private static float[] buildSmoothChunkHeightField(
			int chunkMinX,
			int chunkMinZ,
			int[] colGroundY,
			FastHeightSampler heightSampler
	) {
		float[] smoothH = new float[256];
		if (heightSampler != null) {
			float[][] raw7 = new float[7][7];
			for (int gx = 0; gx < 7; gx++) {
				int sx = chunkMinX - 4 + (gx << 2);
				for (int gz = 0; gz < 7; gz++) {
					int sz = chunkMinZ - 4 + (gz << 2);
					raw7[gx][gz] = heightSampler.sampleHeight(sx, sz) - 1;
				}
			}
			float[][] g5 = new float[5][5];
			for (int gx = 0; gx < 5; gx++) {
				for (int gz = 0; gz < 5; gz++) {
					int rx = gx + 1;
					int rz = gz + 1;
					g5[gx][gz] = (raw7[rx - 1][rz - 1] + 2.0f * raw7[rx][rz - 1] + raw7[rx + 1][rz - 1]
							+ 2.0f * raw7[rx - 1][rz] + 4.0f * raw7[rx][rz] + 2.0f * raw7[rx + 1][rz]
							+ raw7[rx - 1][rz + 1] + 2.0f * raw7[rx][rz + 1] + raw7[rx + 1][rz + 1]) * 0.0625f;
				}
			}
			for (int lx = 0; lx < 16; lx++) {
				int ix = lx >> 2;
				float fx = (lx & 3) * 0.25f;
				for (int lz = 0; lz < 16; lz++) {
					int iz = lz >> 2;
					float fz = (lz & 3) * 0.25f;
					float a = g5[ix][iz] + (g5[ix + 1][iz] - g5[ix][iz]) * fx;
					float b = g5[ix][iz + 1] + (g5[ix + 1][iz + 1] - g5[ix][iz + 1]) * fx;
					smoothH[(lx << 4) | lz] = a + (b - a) * fz;
				}
			}
		} else {
			for (int lx = 0; lx < 16; lx++) {
				for (int lz = 0; lz < 16; lz++) {
					int lx0 = Math.max(0, lx - 1), lx1 = Math.min(15, lx + 1);
					int lz0 = Math.max(0, lz - 1), lz1 = Math.min(15, lz + 1);
					smoothH[(lx << 4) | lz] = (colGroundY[(lx0 << 4) | lz0] + 2.0f * colGroundY[(lx << 4) | lz0] + colGroundY[(lx1 << 4) | lz0]
							+ 2.0f * colGroundY[(lx0 << 4) | lz] + 4.0f * colGroundY[(lx << 4) | lz] + 2.0f * colGroundY[(lx1 << 4) | lz]
							+ colGroundY[(lx0 << 4) | lz1] + 2.0f * colGroundY[(lx << 4) | lz1] + colGroundY[(lx1 << 4) | lz1]) * 0.0625f;
				}
			}
		}
		return smoothH;
	}
}
