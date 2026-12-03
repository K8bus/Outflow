package com.k8bus.outflow.worldgen.region;

import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Trójwymiarowy system hydrologii glacjalnej rozwiązujący bezpośrednio na siatce {@link SiaGlacierField}
 * (krok 8 bloków z marginesem halo) sprzężoną algebrę 3-warstwową GlaDS ({@link GlacialRiverAlgebra}):
 * <ul>
 *   <li><b>Rzeki supraglacjalne ({@link ConduitKind#SUPRAGLACIAL})</b> — cieki wycinające termiczne kaniony
 *       w niebieskim lodzie ({@code m_inc > m_surf}) na powierzchni strefy ablacji ({@code Φ_sup = ρ_w g z_s}),
 *       uchodzące do studni lodowcowych LEFM (moulin), zamykające się wg prawa Glena (cut-and-closure)
 *       lub spływające z czoła lodowca na sandr.</li>
 *   <li><b>Rzeki englacjalne / innerglacjalne ({@link ConduitKind#ENGLACIAL})</b> — prawdziwe 3D tunele
 *       wewnątrz masy lodu podążające ortogonalnie do izopowierzchni potencjału ({@code -∇_3D Φ}),
 *       zasilane przez hydroszczelinowanie LEFM (moulins) lub cut-and-closure i wpadające w drzewo R-channels.</li>
 *   <li><b>Rzeki podglacjalne ({@link ConduitKind#SUBGLACIAL})</b> — dendrytyczne drzewa kanałów
 *       Röthlisbergera (R-channels, {@code S_c}) sprzężone z warstwą kawern {@code h(x,y)}, sterowane
 *       dynamicznym potencjałem Shreve'a {@code Φ = ρ_w g z_b + f ρ_i g H} (ze zdolnością płynięcia pod górę
 *       przez progi skalne oraz wykrywaniem przechłodzenia Clausiusa–Clapeyrona {@code Π > Ξ}).</li>
 *   <li><b>Rzeki proglacjalne ({@link ConduitKind#PROGLACIAL_OUTWASH})</b> — przedłużenia strumieni
 *       wypływających z bram lodowcowych w dół doliny sandrowej aż do jeziora polodowcowego lub oceanu,
 *       z geometrią Leopolda–Maddocka i sortowaniem osadów wg kryterium Shieldsa.</li>
 * </ul>
 */
public final class GlacialHydrologySystem {
	private static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	private static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	private static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();
	private static final BlockState PACKED_ICE_STATE = Blocks.PACKED_ICE.defaultBlockState();
	private static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();

	/** Pusta tablica kanałów glacjalnych. */
	public static final GlacialConduit[] EMPTY_CONDUITS = new GlacialConduit[0];

	/** Rodzaj cieku w systemie hydrologii lodowca. */
	public enum ConduitKind {
		/** Rzeka na powierzchni lodowca (strefa ablacji, erozja termiczna m_inc > m_surf). */
		SUPRAGLACIAL,
		/** Rzeka wewnątrz bryły lodu (3D tunel -∇_3D Φ ze studnią moulin LEFM lub cut-and-closure). */
		ENGLACIAL,
		/** Rzeka pod lodowcem (dendrytyczny R-channel wg sprzężonego modelu GlaDS i potencjału Shreve'a). */
		SUBGLACIAL,
		/** Rzeka roztopowa wypływająca z bramy lodowcowej po przedpolu sandrowym (Shields + Leopold–Maddock). */
		PROGLACIAL_OUTWASH
	}

	/**
	 * Niemutowalny opis trójwymiarowego kanału/rzeki glacjalnej wraz z obwiednią 2D i parametrami fizycznymi GlaDS.
	 */
	public static final class GlacialConduit {
		public final ConduitKind kind;
		public final float[] nodeX;
		public final float[] nodeY;
		public final float[] nodeZ;
		public final float[] radius;
		public final float[] archHeight;
		public final boolean[] isMoulin;
		/**
		 * Dla {@link ConduitKind#SUPRAGLACIAL}: głębokość termicznego wcięcia kanionu [bloki];
		 * dla {@link ConduitKind#SUBGLACIAL} i {@link ConduitKind#PROGLACIAL_OUTWASH}: krytyczna średnica ziarna
		 * Shieldsa {@code D_crit} [m] sterująca sortowaniem osadów dna.
		 */
		public final float[] incisionOrGrain;
		/** Flaga przechłodzenia glacjohydraulicznego Clausiusa–Clapeyrona ({@code Π > Ξ}) na stromym podjeździe podłoża. */
		public final boolean[] isSupercooled;
		/** {@code true}, gdy tunel englacjalny powstał w mechanizmie cut-and-closure z prawa płynięcia Glena. */
		public final boolean isCutAndClosure;
		/** Rząd Strahlera {@code ω} w dendrytycznym drzewie kanałów podglacjalnych. */
		public final int strahlerOrder;
		public final float peakFlux;
		public final int minBlockX;
		public final int maxBlockX;
		public final int minBlockZ;
		public final int maxBlockZ;
		/** Współrzędna bramy lodowcowej lub wylotu (do diagnostyki i komend). */
		public final int outletX;
		public final int outletY;
		public final int outletZ;

		public GlacialConduit(
				ConduitKind kind,
				float[] nodeX,
				float[] nodeY,
				float[] nodeZ,
				float[] radius,
				float[] archHeight,
				boolean[] isMoulin,
				float peakFlux,
				int minBlockX,
				int maxBlockX,
				int minBlockZ,
				int maxBlockZ,
				int outletX,
				int outletY,
				int outletZ
		) {
			this(
					kind, nodeX, nodeY, nodeZ, radius, archHeight, isMoulin,
					new float[nodeX.length], new boolean[nodeX.length], false, 1,
					peakFlux, minBlockX, maxBlockX, minBlockZ, maxBlockZ, outletX, outletY, outletZ
			);
		}

		public GlacialConduit(
				ConduitKind kind,
				float[] nodeX,
				float[] nodeY,
				float[] nodeZ,
				float[] radius,
				float[] archHeight,
				boolean[] isMoulin,
				float[] incisionOrGrain,
				boolean[] isSupercooled,
				boolean isCutAndClosure,
				int strahlerOrder,
				float peakFlux,
				int minBlockX,
				int maxBlockX,
				int minBlockZ,
				int maxBlockZ,
				int outletX,
				int outletY,
				int outletZ
		) {
			this.kind = kind;
			this.nodeX = nodeX;
			this.nodeY = nodeY;
			this.nodeZ = nodeZ;
			this.radius = radius;
			this.archHeight = archHeight;
			this.isMoulin = isMoulin;
			this.incisionOrGrain = incisionOrGrain;
			this.isSupercooled = isSupercooled;
			this.isCutAndClosure = isCutAndClosure;
			this.strahlerOrder = strahlerOrder;
			this.peakFlux = peakFlux;
			this.minBlockX = minBlockX;
			this.maxBlockX = maxBlockX;
			this.minBlockZ = minBlockZ;
			this.maxBlockZ = maxBlockZ;
			this.outletX = outletX;
			this.outletY = outletY;
			this.outletZ = outletZ;
		}

		public boolean intersectsBox(int x0, int x1, int z0, int z1) {
			return maxBlockX >= x0 && minBlockX <= x1 && maxBlockZ >= z0 && minBlockZ <= z1;
		}

		public boolean intersectsChunk(int chunkMinX, int chunkMinZ) {
			return intersectsBox(chunkMinX, chunkMinX + 15, chunkMinZ, chunkMinZ + 15);
		}
	}

	/** Zestaw rozwiązanych kanałów glacjalnych oraz statystyk GlaDS dla jednego {@link SiaGlacierField}. */
	public static final class GlacialHydrologyData {
		public static final GlacialHydrologyData EMPTY = new GlacialHydrologyData(EMPTY_CONDUITS, 0, 0, 0, 0, 0, 0, 0);

		public final GlacialConduit[] conduits;
		public final int supraglacialCount;
		public final int englacialCount;
		public final int subglacialCount;
		public final int proglacialCount;
		public final int moulinCount;
		public final int cutAndClosureCount;
		public final int supercooledSegmentCount;

		public GlacialHydrologyData(
				GlacialConduit[] conduits,
				int supraglacialCount,
				int englacialCount,
				int subglacialCount,
				int proglacialCount
		) {
			this(conduits, supraglacialCount, englacialCount, subglacialCount, proglacialCount, 0, 0, 0);
		}

		public GlacialHydrologyData(
				GlacialConduit[] conduits,
				int supraglacialCount,
				int englacialCount,
				int subglacialCount,
				int proglacialCount,
				int moulinCount,
				int cutAndClosureCount,
				int supercooledSegmentCount
		) {
			this.conduits = conduits;
			this.supraglacialCount = supraglacialCount;
			this.englacialCount = englacialCount;
			this.subglacialCount = subglacialCount;
			this.proglacialCount = proglacialCount;
			this.moulinCount = moulinCount;
			this.cutAndClosureCount = cutAndClosureCount;
			this.supercooledSegmentCount = supercooledSegmentCount;
		}

		public boolean isEmpty() {
			return conduits.length == 0;
		}
	}

	private GlacialHydrologySystem() {
	}

	/**
	 * Rozwiązuje kompletną 3-warstwową sieć wód glacjalnych (sprzężony model GlaDS: potencjał Shreve'a,
	 * kanały Röthlisbergera + warstwa kawern, przechłodzenie Clausiusa–Clapeyrona, studnie moulin LEFM,
	 * cut-and-closure Glena, tunele 3D englacjalne oraz sandr proglacjalny) na siatce {@link SiaGlacierField}.
	 */
	static GlacialHydrologyData solveOnSiaGrid(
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
		return GlacialRiverAlgebra.solveCoupledGlaDS(
				macroMinX, macroMinZ, macroMaxX, macroMaxZ,
				gridW, halo, seaLevel, isLitho,
				bed, hydBed, ice, lakeW, zoneFull, strainFull
		);
	}

	/**
	 * Oznacza w masce {@code activeNanos} kafelki Nano zawierające rzeki glacjalne lub proglacjalne.
	 */
	static void markActiveNanos(
			GlacialHydrologyData data,
			int macroMinX,
			int macroMinZ,
			RegionProfile profile,
			boolean[] activeNanos
	) {
		if (data == null || data.isEmpty()) {
			return;
		}
		int nanoAxis = profile.nanosPerMacroAxis;
		int nanoShift = profile.nanoShift;
		for (int i = 0; i < data.conduits.length; i++) {
			GlacialConduit c = data.conduits[i];
			int nx0 = Math.max(0, (c.minBlockX - macroMinX) >> nanoShift);
			int nx1 = Math.min(nanoAxis - 1, (c.maxBlockX - macroMinX) >> nanoShift);
			int nz0 = Math.max(0, (c.minBlockZ - macroMinZ) >> nanoShift);
			int nz1 = Math.min(nanoAxis - 1, (c.maxBlockZ - macroMinZ) >> nanoShift);
			for (int nz = nz0; nz <= nz1; nz++) {
				int row = nz << profile.nanosPerMacroShift;
				for (int nx = nx0; nx <= nx1; nx++) {
					activeNanos[row | nx] = true;
				}
			}
		}
	}

	/**
	 * Wolumetrycznie (3D) rzeźbi wszystkie aktywne kanały glacjalne w bieżącym chunku z organicznym
	 * domain warpingiem koryt powierzchniowych/sandrowych, naturalnym rzeźbieniem ścian jaskiń lodowych,
	 * strefami przechłodzenia Clausiusa–Clapeyrona oraz sortowaniem osadów dna wg kryterium Shieldsa.
	 */
	static boolean placeInChunk(
			GlacialHydrologyData data,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			List<BoundingBox> structureBoxes,
			BlockPos.MutableBlockPos mutablePos
	) {
		if (data == null || data.isEmpty()) {
			return false;
		}
		int chunkMaxX = chunkMinX + 15;
		int chunkMaxZ = chunkMinZ + 15;
		boolean placedAny = false;

		for (int ci = 0; ci < data.conduits.length; ci++) {
			GlacialConduit conduit = data.conduits[ci];
			if (!conduit.intersectsBox(chunkMinX, chunkMaxX, chunkMinZ, chunkMaxZ)) {
				continue;
			}
			int n = conduit.nodeX.length;
			if (n < 2) {
				continue;
			}

			boolean allowWarp = conduit.kind == ConduitKind.SUPRAGLACIAL
					|| conduit.kind == ConduitKind.PROGLACIAL_OUTWASH;
			float warpPad = allowWarp ? 2.5f : 1.0f;

			// Odfiltruj segmenty przecinające bieżący chunk z bezpiecznym marginesem warpu i brzegów
			int[] segs = new int[32];
			int segCount = 0;
			for (int s = 0; s < n - 1; s++) {
				float maxR = Math.max(conduit.radius[s], conduit.radius[s + 1]) + 2.5f + warpPad;
				int pad = (int) Math.ceil(maxR);
				int sx0 = (int) Math.floor(Math.min(conduit.nodeX[s], conduit.nodeX[s + 1])) - pad;
				int sx1 = (int) Math.ceil(Math.max(conduit.nodeX[s], conduit.nodeX[s + 1])) + pad;
				int sz0 = (int) Math.floor(Math.min(conduit.nodeZ[s], conduit.nodeZ[s + 1])) - pad;
				int sz1 = (int) Math.ceil(Math.max(conduit.nodeZ[s], conduit.nodeZ[s + 1])) + pad;
				if (sx1 >= chunkMinX && sx0 <= chunkMaxX && sz1 >= chunkMinZ && sz0 <= chunkMaxZ) {
					if (segCount == segs.length) {
						segs = Arrays.copyOf(segs, segs.length << 1);
					}
					segs[segCount++] = s;
				}
			}
			if (segCount == 0) {
				continue;
			}

			for (int lx = 0; lx < 16; lx++) {
				int wx = chunkMinX + lx;
				for (int lz = 0; lz < 16; lz++) {
					int wz = chunkMinZ + lz;
					if (isInsideProtectedStructure(structureBoxes, wx, wz)) {
						continue;
					}

					// Difeomorficzny domain warping współrzędnych zapytania dla organicznej linii brzegowej
					float qx = wx;
					float qz = wz;
					if (allowWarp) {
						float warpScale = conduit.kind == ConduitKind.PROGLACIAL_OUTWASH ? 1.45f : 1.15f;
						qx += RiverGeometry.warpOffsetX(wx, wz, warpScale);
						qz += RiverGeometry.warpOffsetZ(wx, wz, warpScale);
					}

					// Najbliższy odcinek kanału w płaszczyźnie XZ
					float bestDist = Float.POSITIVE_INFINITY;
					float bestRad = 0.0f;
					float bestArch = 0.0f;
					float bestY = 0.0f;
					float bestAux = 0.0f;
					boolean bestMoulin = false;
					boolean bestSupercooled = false;

					for (int si = 0; si < segCount; si++) {
						int s = segs[si];
						float ax = conduit.nodeX[s];
						float az = conduit.nodeZ[s];
						float dx = conduit.nodeX[s + 1] - ax;
						float dz = conduit.nodeZ[s + 1] - az;
						float lenSq = dx * dx + dz * dz;
						float t = lenSq > 1.0e-5f ? ((qx - ax) * dx + (qz - az) * dz) / lenSq : 0.0f;
						if (t < 0.0f) t = 0.0f;
						else if (t > 1.0f) t = 1.0f;
						float px = ax + dx * t;
						float pz = az + dz * t;
						float dist = (float) Math.hypot(qx - px, qz - pz);
						if (dist < bestDist) {
							bestDist = dist;
							bestRad = conduit.radius[s] + (conduit.radius[s + 1] - conduit.radius[s]) * t;
							bestArch = conduit.archHeight[s] + (conduit.archHeight[s + 1] - conduit.archHeight[s]) * t;
							bestY = conduit.nodeY[s] + (conduit.nodeY[s + 1] - conduit.nodeY[s]) * t;
							bestAux = conduit.incisionOrGrain[s] + (conduit.incisionOrGrain[s + 1] - conduit.incisionOrGrain[s]) * t;
							bestMoulin = conduit.isMoulin[s] || conduit.isMoulin[s + 1];
							bestSupercooled = conduit.isSupercooled[s] || conduit.isSupercooled[s + 1];
						}
					}

					if (bestDist > bestRad + 2.2f) {
						continue;
					}

					switch (conduit.kind) {
						case SUPRAGLACIAL -> {
							if (carveSupraglacialColumn(
									chunk, sections, minY, maxY, minSectionY,
									wx, wz, lx, lz, bestDist, bestRad, bestY, bestAux, bestMoulin, mutablePos
							)) {
								placedAny = true;
							}
						}
						case ENGLACIAL -> {
							if (carveEnglacialColumn3D(
									chunk, sections, minY, maxY, minSectionY,
									wx, wz, lx, lz, bestDist, bestRad, bestArch, bestY, bestMoulin, mutablePos
							)) {
								placedAny = true;
							}
						}
						case SUBGLACIAL -> {
							if (carveSubglacialColumn3D(
									chunk, sections, minY, maxY, minSectionY,
									wx, wz, lx, lz, bestDist, bestRad, bestArch, bestY,
									bestAux, bestSupercooled, mutablePos
							)) {
								placedAny = true;
							}
						}
						case PROGLACIAL_OUTWASH -> {
							if (carveProglacialColumn(
									chunk, sections, wsHeightmap, minY, maxY, minSectionY,
									wx, wz, lx, lz, bestDist, bestRad, bestY, bestAux, mutablePos
							)) {
								placedAny = true;
							}
						}
					}
				}
			}
		}
		return placedAny;
	}

	/**
	 * Rzeźbi organiczny kanion termiczny supraglacjalny ({@code m_inc > m_surf}) w niebieskim lodzie
	 * na powierzchni lodowca — albo głęboki lej wlotowy studni moulin LEFM.
	 */
	private static boolean carveSupraglacialColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int maxY,
			int minSectionY,
			int wx,
			int wz,
			int lx,
			int lz,
			float dist,
			float rad,
			float centerY,
			float incisionDepth,
			boolean isMoulin,
			BlockPos.MutableBlockPos pos
	) {
		int topIceY = findTopIceY(sections, minSectionY, minY, maxY, lx, lz, Math.round(centerY) + 8);
		if (topIceY == Integer.MIN_VALUE) {
			return false;
		}
		float edgeNoise = (RiverGeometry.valueNoise2D(wx * 0.24, wz * 0.24, 0x9E3779B97F4A7C15L) - 0.5f) * 0.45f;
		float effRad = Math.max(0.85f, rad + edgeNoise);

		if (dist > effRad) {
			if (dist <= effRad + 1.15f) {
				// Obramowanie wypłukanym niebieskim lodem na brzegu kanionu termicznego
				pos.set(wx, topIceY, wz);
				chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
				return true;
			}
			return false;
		}

		float u = dist / Math.max(0.5f, effRad);
		float targetDepth = isMoulin ? Math.max(5.0f, incisionDepth + 2.2f) : Math.max(1.4f, incisionDepth);
		int troughDepth = Math.max(1, Math.round((1.0f - u * u) * targetDepth));
		// Głębsze kaniony termiczne (m_inc >> m_surf) mają poziom wody niżej pod krawędzią lodu!
		int airCanyonCut = isMoulin ? 1 : (targetDepth >= 2.8f ? 2 : 1);
		int waterY = Math.max(minY + 4, topIceY - airCanyonCut);
		int floorY = Math.max(minY + 3, topIceY - troughDepth);
		if (floorY >= waterY) {
			floorY = waterY - 1;
		}

		for (int y = topIceY + 1; y > waterY; y--) {
			BlockState st = getBlockFast(sections, minSectionY, lx, y, lz);
			if (!st.isAir()) {
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
		}
		for (int y = waterY; y > floorY; y--) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, WATER_STATE, 2);
		}
		pos.set(wx, floorY, wz);
		chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
		return true;
	}

	/**
	 * Rzeźbi prawdziwy 3D tunel englacjalny ({@code -∇_3D Φ}) wewnątrz masy lodu z naturalnie
	 * rzeźbionym sklepieniem i pełnym zachowaniem lodu nad i pod tunelem (a dla studni moulin LEFM
	 * pionowo przebitym szybem od powierzchni lodowca).
	 */
	private static boolean carveEnglacialColumn3D(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int maxY,
			int minSectionY,
			int wx,
			int wz,
			int lx,
			int lz,
			float dist,
			float rad,
			float archH,
			float floorYFloat,
			boolean isMoulin,
			BlockPos.MutableBlockPos pos
	) {
		float scallop = (RiverGeometry.valueNoise2D(wx * 0.28 + 4.1, wz * 0.28 - 7.3, 0x517CC1B727220A95L) - 0.5f) * 0.55f;
		float effRad = Math.max(1.0f, rad + scallop);
		if (dist > effRad + 1.0f) {
			return false;
		}
		int floorY = Math.max(minY + 3, Math.round(floorYFloat));
		float u = Math.min(1.0f, dist / Math.max(0.5f, effRad));
		float archProfile = (float) Math.sqrt(Math.max(0.0f, 1.0f - u * u));
		float effArch = Math.max(2.0f, archH + scallop * 0.7f);
		int ceilY = Math.min(maxY - 2, floorY + Math.max(2, Math.round(effArch * archProfile)));

		// Sprawdź, czy w tej kolumnie rzeczywiście jest lód lodowcowy obejmujący poziom tunelu
		int checkY = Math.min(maxY - 1, floorY + 1);
		BlockState midState = getBlockFast(sections, minSectionY, lx, checkY, lz);
		BlockState ceilState = getBlockFast(sections, minSectionY, lx, Math.min(maxY - 1, ceilY + 1), lz);
		if (!isGlacierIce(midState) && !isGlacierIce(ceilState)) {
			return false;
		}

		if (isMoulin && dist <= effRad) {
			// Szyb moulin LEFM: przebij pionowo w górę do powierzchni lodowca (K_I > K_Ic)
			int topIceY = findTopIceY(sections, minSectionY, minY, maxY, lx, lz, Math.min(maxY - 2, ceilY + 28));
			if (topIceY > ceilY) {
				ceilY = topIceY + 1;
			}
		}

		if (dist <= effRad) {
			int waterTopY = floorY + (u < 0.65f ? 1 : 0);
			for (int y = floorY; y <= ceilY; y++) {
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, y <= waterTopY ? WATER_STATE : AIR_STATE, 2);
			}
			// Wypolerowana wyściółka z niebieskiego lodu na dnie i sklepieniu tunelu (lód powyżej pozostaje nienaruszony)
			if (floorY - 1 > minY) {
				BlockState below = getBlockFast(sections, minSectionY, lx, floorY - 1, lz);
				if (isGlacierIce(below) || below.isAir()) {
					pos.set(wx, floorY - 1, wz);
					chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
				}
			}
			if (!isMoulin && ceilY + 1 < maxY) {
				BlockState above = getBlockFast(sections, minSectionY, lx, ceilY + 1, lz);
				if (isGlacierIce(above)) {
					pos.set(wx, ceilY + 1, wz);
					chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
				}
			}
			return true;
		} else {
			// Boczny pierścień ściany tunelu z niebieskiego lodu
			boolean touched = false;
			for (int y = floorY; y <= ceilY; y++) {
				BlockState st = getBlockFast(sections, minSectionY, lx, y, lz);
				if (isGlacierIce(st)) {
					pos.set(wx, y, wz);
					chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
					touched = true;
				}
			}
			return touched;
		}
	}

	/**
	 * Rzeźbi półkolistą jaskinię podglacjalną Röthlisbergera (R-channel, {@code r = sqrt(2 S_c / π)})
	 * na podłożu skalnym pod lodowcem z osadami dna sortowanymi wg Shieldsa, organicznym sklepieniem
	 * z niebieskiego lodu oraz narostem lodu dennego (anchor/frazil ice) na odcinkach przechłodzonych
	 * wg kryterium Clausiusa–Clapeyrona ({@code Π > Ξ}).
	 */
	private static boolean carveSubglacialColumn3D(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int maxY,
			int minSectionY,
			int wx,
			int wz,
			int lx,
			int lz,
			float dist,
			float rad,
			float archH,
			float bedYFloat,
			float shieldsGrainD,
			boolean isSupercooled,
			BlockPos.MutableBlockPos pos
	) {
		float scallop = (RiverGeometry.valueNoise2D(wx * 0.22 - 9.2, wz * 0.22 + 3.7, 0xBF58476D1CE4E5B9L) - 0.5f) * 0.65f;
		float effRad = Math.max(1.1f, rad + scallop);
		if (dist > effRad + 1.15f) {
			return false;
		}

		int bedY = Math.max(minY + 3, Math.round(bedYFloat));
		// Sprawdź, czy ponad dnem zalega lód lodowcowy (w samym ujściu bramy może być już krawędź lodu)
		boolean hasOverlyingIce = false;
		for (int dy = 1; dy <= Math.min(20, Math.round(archH) + 6); dy++) {
			int y = bedY + dy;
			if (y >= maxY) break;
			if (isGlacierIce(getBlockFast(sections, minSectionY, lx, y, lz))) {
				hasOverlyingIce = true;
				break;
			}
		}
		if (!hasOverlyingIce) {
			return false;
		}

		float u = Math.min(1.0f, dist / Math.max(0.5f, effRad));
		float archProfile = (float) Math.sqrt(Math.max(0.0f, 1.0f - u * u));
		float effArch = Math.max(2.2f, archH + scallop * 0.75f);
		int ceilY = Math.min(maxY - 2, bedY + Math.max(2, Math.round(effArch * archProfile)));

		if (dist <= effRad) {
			int waterTopY = bedY + (u < 0.72f ? 1 : 0);

			// Szczelne dno sortowane fizycznie wg kryterium Shieldsa (otoczaki/andezyt/żwir)
			pos.set(wx, bedY - 1, wz);
			BlockState bedMat = isSupercooled && u > 0.62f
					? PACKED_ICE_STATE // przymarznięty lód denny (anchor ice) przy ścianach w strefie przechłodzenia!
					: RiverGeometry.pickShieldsRiverbedState(
							wx, wz, Math.max(0.04f, shieldsGrainD),
							false, false, false, false, true, u > 0.72f, false, STONE_STATE
					);
			chunk.setBlockState(pos, bedMat, 2);
			if (bedY - 2 > minY && getBlockFast(sections, minSectionY, lx, bedY - 2, lz).isAir()) {
				pos.set(wx, bedY - 2, wz);
				chunk.setBlockState(pos, STONE_STATE, 2);
			}

			for (int y = bedY; y <= ceilY; y++) {
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, y <= waterTopY ? WATER_STATE : AIR_STATE, 2);
			}

			// Sklepienie jaskini: niebieski lód lub krystaliczny lód przechłodzony (frazil accretion)
			if (ceilY + 1 < maxY && isGlacierIce(getBlockFast(sections, minSectionY, lx, ceilY + 1, lz))) {
				pos.set(wx, ceilY + 1, wz);
				chunk.setBlockState(pos, isSupercooled ? ICE_STATE : BLUE_ICE_STATE, 2);
			}
			return true;
		} else {
			boolean touched = false;
			BlockState wallIce = isSupercooled ? PACKED_ICE_STATE : BLUE_ICE_STATE;
			for (int y = bedY; y <= ceilY; y++) {
				BlockState st = getBlockFast(sections, minSectionY, lx, y, lz);
				if (isGlacierIce(st)) {
					pos.set(wx, y, wz);
					chunk.setBlockState(pos, wallIce, 2);
					touched = true;
				}
			}
			return touched;
		}
	}

	/**
	 * Rzeźbi organiczną rzekę roztopową na przedpolu sandrowym bramy lodowcowej z sortowaniem osadów
	 * dna wg kryterium Shieldsa (otoczaki u wylotu bramy -> żwir -> gliniasty muł lodowcowy w dolinie)
	 * i naturalnie wtopionymi brzegami alpejskimi.
	 */
	private static boolean carveProglacialColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int wx,
			int wz,
			int lx,
			int lz,
			float dist,
			float rad,
			float waterYFloat,
			float shieldsGrainD,
			BlockPos.MutableBlockPos pos
	) {
		int topWS = wsHeightmap.getFirstAvailable(lx, lz);
		int groundY = topWS;
		BlockState origTop = STONE_STATE;
		while (groundY > minY) {
			BlockState st = getBlockFast(sections, minSectionY, lx, groundY, lz);
			if (isGlacierIce(st)) {
				// Nie tnij otwartym korytem w już postawiony lodowiec
				return false;
			}
			if (st.isSolidRender() && !st.is(BlockTags.LOGS) && !st.is(BlockTags.LEAVES)) {
				origTop = st;
				break;
			}
			groundY--;
		}

		int waterY = Math.max(minY + 3, Math.round(waterYFloat));
		if (groundY > waterY + 9) {
			return false;
		}

		float jitter = RiverGeometry.shorelineWidthJitter(wx, wz, rad) * 0.65f;
		float effRad = Math.max(1.1f, rad + jitter);

		if (dist <= effRad) {
			float u = dist / Math.max(0.5f, effRad);
			int depth = Math.max(1, Math.round((1.0f - u * u) * Math.min(3.0f, 1.5f + effRad * 0.25f)));
			int bedY = Math.max(minY + 2, waterY - depth);
			int clearTop = Math.min(maxY - 1, topWS);
			for (int y = clearTop; y > waterY; y--) {
				BlockState cur = getBlockFast(sections, minSectionY, lx, y, lz);
				if (!cur.isAir() && !cur.is(Blocks.WATER)) {
					pos.set(wx, y, wz);
					chunk.setBlockState(pos, AIR_STATE, 2);
				}
			}
			for (int y = waterY; y > bedY; y--) {
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, WATER_STATE, 2);
			}
			// Sortowanie osadów sandrowych wg kryterium Shieldsa D_crit
			BlockState bedMat = RiverGeometry.pickShieldsRiverbedState(
					wx, wz, Math.max(0.008f, shieldsGrainD),
					false, false, false, false, true, u > 0.70f, false, STONE_STATE
			);
			pos.set(wx, bedY, wz);
			chunk.setBlockState(pos, bedMat, 2);
			if (bedY - 1 > minY && !getBlockFast(sections, minSectionY, lx, bedY - 1, lz).isSolidRender()) {
				pos.set(wx, bedY - 1, wz);
				chunk.setBlockState(pos, STONE_STATE, 2);
			}
			return true;
		} else if (dist <= effRad + 2.2f && groundY <= waterY + 3) {
			// Naturalny, wielomateriałowy brzeg sandrowy (żwir, muł, darń alpejska — zero równego krawężnika)
			float bankT = RiverGeometry.smootherstep(effRad, effRad + 2.2f, dist);
			int targetBankY = Math.round(waterY + bankT * Math.max(0, groundY - waterY));
			if (targetBankY < groundY) {
				for (int y = Math.min(maxY - 1, topWS); y > targetBankY; y--) {
					BlockState cur = getBlockFast(sections, minSectionY, lx, y, lz);
					if (!cur.isAir() && !cur.is(Blocks.WATER)) {
						pos.set(wx, y, wz);
						chunk.setBlockState(pos, AIR_STATE, 2);
					}
				}
				groundY = targetBankY;
			}
			BlockState bankMat = RiverGeometry.pickBankEdgeState(
					wx, wz, origTop, false, false, false, true, false
			);
			pos.set(wx, groundY, wz);
			chunk.setBlockState(pos, bankMat, 2);
			return true;
		}
		return false;
	}

	private static boolean isInsideProtectedStructure(List<BoundingBox> boxes, int wx, int wz) {
		if (boxes == null || boxes.isEmpty()) {
			return false;
		}
		for (int i = 0, n = boxes.size(); i < n; i++) {
			BoundingBox b = boxes.get(i);
			if (wx >= b.minX() - 3 && wx <= b.maxX() + 3 && wz >= b.minZ() - 3 && wz <= b.maxZ() + 3) {
				return true;
			}
		}
		return false;
	}

	private static int findTopIceY(
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int maxY,
			int lx,
			int lz,
			int startY
	) {
		int top = Math.min(maxY - 1, startY);
		int bot = Math.max(minY + 1, startY - 36);
		for (int y = top; y >= bot; y--) {
			if (isGlacierIce(getBlockFast(sections, minSectionY, lx, y, lz))) {
				return y;
			}
		}
		return Integer.MIN_VALUE;
	}

	private static boolean isGlacierIce(BlockState st) {
		return st.is(Blocks.BLUE_ICE) || st.is(Blocks.PACKED_ICE) || st.is(Blocks.ICE)
				|| st.is(Blocks.SNOW_BLOCK) || st.is(Blocks.POWDER_SNOW);
	}

	private static BlockState getBlockFast(
			LevelChunkSection[] sections,
			int minSectionY,
			int lx,
			int y,
			int lz
	) {
		int sectionIdx = (y >> 4) - minSectionY;
		if (sectionIdx < 0 || sectionIdx >= sections.length) {
			return AIR_STATE;
		}
		LevelChunkSection section = sections[sectionIdx];
		if (section.hasOnlyAir()) {
			return AIR_STATE;
		}
		return section.getBlockState(lx, y & 15, lz);
	}
}
