# Outflow — Technical Architecture & Internals

> **Mod Version:** `0.1.2+26.3` (`mod_id = outflow`)  
> **Primary Target Platform (`main`):** Minecraft `26.3` · Fabric Loader `>=0.20.1` · Fabric API `0.166.2+26.3` · Java `25` *(see [VERSION_DIFFERENCES.md](VERSION_DIFFERENCES.md) for `26.1.2`, `1.21.1`, and `26.4-rc-1` ports)*  
> **Scaling & Concurrency:** Automatic **Vanilla** vs **Lithosphere** detection (`ScalePreset` / `MegaPresetDetector`) · Full **C2ME** parallel worldgen support (lock-free cross-region solving, single-flight `CompletableFuture` deduplication, shared tile caching)  
> **Codebase Organization:** Modular Single-Responsibility architecture — `187` focused Java files (`42,299` lines, `~226` avg lines/file) across `config`, `compat`, `mixin`, `client`, and `13` `worldgen.*` domain packages under `com.k8bus.outflow`

---

## Table of Contents

1. [Design Principles & Core Pillars](#1-design-principles--core-pillars)
2. [Mod Initialization & Chunk Generation Pipeline](#2-mod-initialization--chunk-generation-pipeline)
3. [4-Tier Spatial Region Hierarchy & Boundary Portals](#3-4-tier-spatial-region-hierarchy--boundary-portals)
   - [Scale Profiles (`RegionProfile`: Vanilla vs Lithosphere)](#31-scale-profiles-regionprofile-vanilla-vs-lithosphere)
   - [Level 0: `PetaRegion` (Continental 2D Router)](#32-level-0-petaregion-continental-2d-router)
   - [Level 1: `MegaRegion` (Watersheds, D8 Flow, CryoRegime)](#33-level-1-megaregion-watersheds-d8-flow-cryoregime)
   - [Level 2: `MacroRegion` (Valleys, 3D Features, `NanoBucket`)](#34-level-2-macroregion-valleys-3d-features-nanobucket)
   - [Level 3: `NanoRegion` (`64×64` Tiles & Bitflags)](#35-level-3-nanoregion-64×64-tiles--bitflags)
   - [Boundary Portals (`BoundaryPortal`) & `CryoRegime` Classification](#36-boundary-portals-boundaryportal--cryoregime-classification)
4. [Performance, Terrain Sampling & Cache Architecture](#4-performance-terrain-sampling--cache-architecture)
   - [`FastHeightSampler` — Zero-Allocation `DensitySampler` Probing](#41-fastheightsampler--zero-allocation-densitysampler-probing)
   - [`SiaTerrainTileCache`, `LakeHeightTileCache` & `ParallelRowExecutor` — Shared Tiles & Worker Pool](#42-siaterraintilecache-lakeheighttilecache--parallelrowexecutor--shared-tiles--worker-pool)
   - [Complete Cache Inventory](#43-complete-cache-inventory)
5. [Hydrological Systems](#5-hydrological-systems)
   - [Priority-Flood Lakes (`worldgen.lake`)](#51-priority-flood-lakes-worldgenlake)
   - [Ecological Archetypes (`BiomeLakeArchetype`) & 13 Bed Themes (`LakeBedTheme`)](#52-ecological-archetypes-biomelakearchetype--13-bed-themes-lakebedtheme)
   - [Lake Outflow Rivers (`worldgen.river.outflow`)](#53-lake-outflow-rivers-worldgenriveroutflow)
   - [Regional Rivers, River Algebra & Channel Geometry (`worldgen.river.{regional,algebra,geometry}`)](#54-regional-rivers-river-algebra--channel-geometry-worldgenriverregionalalgebrageometry)
6. [Cryological Systems & Glaciers](#6-cryological-systems--glaciers)
   - [2D Shallow Ice Approximation Solver (`worldgen.glacier.sia`)](#61-2d-shallow-ice-approximation-solver-worldgenglaciersia)
   - [Ice-Dammed Lakes, Sculpted 3D Calving Cliffs, Underwater Keels & Proglacial Zones](#62-ice-dammed-lakes-sculpted-3d-calving-cliffs-underwater-keels--proglacial-zones)
   - [Two-Layer Glacier Architecture (Ice vs Snow) & Isolated Smoothing](#63-two-layer-glacier-architecture-ice-vs-snow--isolated-smoothing)
   - [3D Glacial Hydrology (`worldgen.glacier.hydrology`)](#64-3d-glacial-hydrology-worldgenglacierhydrology)
   - [Shoreline Ice-Shoves & Basin Walls (`worldgen.glacier.basin`)](#65-shoreline-ice-shoves--basin-walls-worldgenglacierbasin)
7. [Global Overworld Snow Layer Smoothing](#7-global-overworld-snow-layer-smoothing)
   - [Borderless `16×16` Chunk Continuity (`22×22` / `28×28` Windows & Analytic Halo)](#71-borderless-16×16-chunk-continuity-22×22--28×28-windows--analytic-halo)
   - [Stage 1: Pure Ice Layer Smoothing (`SiaIceLayerPostSmoother`)](#72-stage-1-pure-ice-layer-smoothing-siaicelayerpostsmoother)
   - [Stage 2: Snow Smoothing Across Glaciers, Slopes, Plains & Taiga (`SiaSnowPostSmoother` & `SiaSnowSurfaceGrid`)](#73-stage-2-snow-smoothing-across-glaciers-slopes-plains--taiga-siasnowpostsmoother--siasnowsurfacegrid)
   - [Minecraft 26.3 Compatibility (`SiaBlockPalette.isSoilOrGrass` & `BlockStateProperties.SNOWY`)](#74-minecraft-263-compatibility-siablockpaletteissoilorgrass--blockstatepropertiessnowy)
8. [Ice Floes, Rock Cliffs, Structure Guard & Loading HUD](#8-ice-floes-rock-cliffs-structure-guard--loading-hud)
   - [Angular Multi-Scale Voronoi Ice Floes (`worldgen.feature.icefloe`)](#81-angular-multi-scale-voronoi-ice-floes-worldgenfeatureicefloe)
   - [Exposed Rock Cliffs (`CliffFacePhase` & `SteepSlopeMixin`)](#82-exposed-rock-cliffs-clifffacephase--steepslopemixin)
   - [Structure Protection & Relocation (`worldgen.structure` + 3 Mixins)](#83-structure-protection--relocation-worldgenstructure--3-mixins)
   - [World Loading Screen Overlay (`LevelLoadingScreenMixin`)](#84-world-loading-screen-overlay-levelloadingscreenmixin)
9. [Diagnostic & Tuning Commands (`/outflow`)](#9-diagnostic--tuning-commands-outflow)
10. [Complete Source & Resource Map](#10-complete-source--resource-map)

---

## 1. Design Principles & Core Pillars

Outflow solves a fundamental limitation of Minecraft's chunk-based world generator: an isolated `16×16` chunk cannot see surrounding valleys, mountain ranges, or continental drainage divides. The mod introduces a **100% deterministic, multi-scale physical simulation** computed purely from noise density functions (`NoiseRouter`), biome resolvers (`BiomeResolver`), and the world seed — without loading neighboring chunk blocks.

This architecture enables five core properties:
1. **Early availability during `STRUCTURE_STARTS` and `/locate`:** structures can query the exact same cached `MacroRegion` lakes, rivers, and SIA glaciers before any chunk blocks are placed.
2. **Deadlock-free parallelism under C2ME:** parent tiers (`PetaRegion`, `MegaRegion`) pre-compute deterministic edge portals so sibling `MacroRegion` instances solve completely independently with zero cyclic dependencies.
3. **Physical coupling across subsystems:** SIA glaciers naturally dam valleys and raise lake water levels, regional rivers yield to glaciers (handing drainage over to 3D `GlacialHydrologySystem`), and angular multi-scale Voronoi floe plates (`IceFloeVoronoiSampler.sampleFloePlate`) are shared seamlessly between glacier lagoons, frozen lakes, proglacial icebergs, and shoreline ice-shoves.
4. **Two-layer geometric purity:** glacier ice cores (`BLUE_ICE` / `PACKED_ICE` / `ICE`) and snow caps (`SNOW_BLOCK` / `POWDER_SNOW` / `SNOW`) are smoothed in strictly isolated stages (`SiaIceLayerPostSmoother` → `SiaSnowPostSmoother`), and blocky vanilla snow across the entire Overworld is upgraded into smooth slope ramps, wind-blown drifts on plains/clearings, and realistic under-canopy snow in taigas and groves.
5. **Single-responsibility modularization:** every subsystem is decomposed into cohesive domain packages (data containers, solvers, evaluators, block palettes, chunk placers, and thin public façades), backed by shared zero-boxing primitives in `worldgen.util` (`MinDoubleHeap`, `MinFloatHeap`, `MinLongHeap`, `LongIntMap`, `WorldgenMath`, `ChunkColumnUtil`, `ParallelRowExecutor`).

---

## 2. Mod Initialization & Chunk Generation Pipeline

`Outflow.onInitialize()` registers:
1. **3 feature type codecs (`BuiltInRegistries.FEATURE_TYPE`)**:
   - `outflow:alpine_tarn_lake` → `worldgen.lake.AlpineTarnFeature.CODEC`
   - `outflow:cliff_face` → `worldgen.feature.CliffFaceFeature.CODEC`
   - `outflow:ice_floe` → `worldgen.feature.IceFloeFeature.CODEC`
2. **Overworld biome modifications (`Fabric BiomeModifications`)**:
   - `GenerationStep.Decoration.LOCAL_MODIFICATIONS`: attaches `ALPINE_TARN_PLACED`, followed immediately by `CLIFF_FACE_PLACED` (`BiomeSelectors.foundInOverworld()`).
   - `GenerationStep.Decoration.TOP_LAYER_MODIFICATION`: attaches `ICE_FLOE_PLACED` (executes **after** vanilla `freeze_top_layer`).
   - `ModificationPhase.REPLACEMENTS`: removes vanilla `minecraft:spring_water` from `FLUID_SPRINGS` in `#minecraft:is_mountain` biomes so random wall springs do not disrupt alpine hydrology.
3. **Command tree `/outflow`** via `OutflowRegionCommand.register()`.

### Chunk Generation Execution Order

```mermaid
flowchart TD
    P0["Stage 0: STRUCTURE_STARTS / StructureCheck / /locate"] --> M_STR["StructureMixin + StructureCheckMixin + JigsawPlacerMixin"]
    M_STR --> GUARD["LakeStructureGuard (worldgen.structure)\n• StructureFloodChecker: rejects starts flooded by lakes/rivers\n• StructureGlacierChecker + Relocator: spirally relocates off glaciers (r <= 5 ch., margin <= 7 ch.)\n• blocks Jigsaw child pieces entering water or ice >= 1.5 b\n• validates final StructureStart (ice >= 2.5 b or water)"]
    GUARD --> P1["Stage 1: SURFACE (material rules)"]
    P1 --> M_STEEP["SteepSlopeMixin + LazyXZConditionAccessor\nOverwrites SteepCondition$1.compute():\n|surfaceGradientX| >= 4 || |surfaceGradientZ| >= 4"]
    M_STEEP --> P2["Stage 2: LOCAL_MODIFICATIONS"]
    P2 --> F_TARN["Feature 1: AlpineTarnFeature (5-stage chunk orchestrator)"]
    F_TARN --> T1["2.1 LakeChunkPlacer + BasinGlacierPlacer: Priority-Flood lakes & ICE_SHOVE_PLAINS"]
    T1 --> T2["2.2 BasinGlacierSystem: standalone valley glaciers"]
    T2 --> T3["2.3 SiaChunkPlacer + GlacialConduitCarver + SiaMoulinCarver: SIA glacier field + 3D calving cliffs + 3D hydrology + moulins"]
    T3 --> T4["2.4 OutflowRiverCarver: Dijkstra lake outflow rivers (ENABLE_OUTFLOW_RIVERS && ENABLE_RIVERS)"]
    T4 --> T5["2.5 RegionalRiverCarver: regional rivers & coastal meanders (ENABLE_RIVERS)"]
    T5 --> F_CLIFF["Feature 2: CliffFaceFeature -> CliffFacePhase\nStrips up to 8 b of soft topsoil on slopes dx2^2 + dz2^2 >= 16\n(excludes badlands & glacier ice)"]
    F_CLIFF --> P3["Stage 3: FLUID_SPRINGS & VEGETAL_DECORATION\n(spring_water removed in mountains; trees & flora generate)"]
    P3 --> P4["Stage 4: TOP_LAYER_MODIFICATION (SnowAndFreezeFeatureMixin + IceFloeFeature)"]
    P4 --> F_FLOE["Feature 3: IceFloeFeature"]
    F_FLOE --> FL1["4.1 IceFloePhase.apply(): non-periodic Voronoi floes (18.0 / 10.5 / 6.4 b), river turtle-shell floes + 3x3 quart shoreline regime guard"]
    FL1 --> FL2["4.2 SiaGlacierField.smoothGlacierSnowInChunk():\n• SiaTreeRemover: strips stray trees on glacier ice\n• SiaIceLayerPostSmoother: pure ice smoothing + cliff crown rounding\n• SiaSnowPostSmoother + SiaSnowSurfaceGrid: 5-pass snow smoothing\n• SiaSnowCornicePlacer: calving-cliff/plateau cornices\n• SiaWinterCanopyAndDriftPlacer: heavy canopy caps & trunk/structure drifts"]
```

---

## 3. 4-Tier Spatial Region Hierarchy & Boundary Portals

All region queries flow through the `OutflowRegions` façade and `RegionPos.RegionContext` (which caches the resolved scale profile per world seed). Because every tier dimension is a power of two, all coordinate conversions compile down to bit shifts and bitmasks. Each tier cleanly separates its immutable data container & cache from its solver/builder/extractor.

```mermaid
flowchart LR
    P["Level 0: PetaRegion\n(PetaRegionSolver + PetaPortalExtractor)\n32,768 b / 65,536 b\n8x8 Mega · 88x88 grid · 2x2 min-pooling"] -->|"BoundaryPortal\n(Mega <-> Mega)"| M["Level 1: MegaRegion\n(MegaRegionSolver + MegaPortalExtractor)\n4,096 b / 8,192 b\n8x8 Macro · 88x88 grid · Priority-Flood + D8"]
    M -->|"BoundaryPortal\n(Macro <-> Macro)"| MA["Level 2: MacroRegion\n(MacroRegionBuilder)\n512 b / 1,024 b\nLakes + SIA + 3D Hydro + Rivers"]
    MA -->|"NanoBucket"| N["Level 3: NanoRegion\n(NanoRegionRasterizer)\n64 x 64 b (4x4 chunks)\n4,096 columns · bitflags · EMPTY singleton"]
```

### 3.1. Scale Profiles (`RegionProfile`: 4 Presets)

Profile selection is fully automatic (`RegionProfile.detectProfile` / `BasinProfileResolver` via `MegaPresetDetector` & `ScalePreset`):
- Supports **`AUTO`** plus **4 explicit scale presets**: **`VANILLA`**, **`MEDIUM`**, **`LARGE`**, and **`MEGA`** — configurable via `config/outflow/outflow.json`, `/outflow config preset`, or Mod Menu.
- In `AUTO` mode, inspects loaded mod IDs (**Tectonic**, **Lithosphere**, **Terratonic**, **JJ Thunder To The Max**), datapack namespaces, and Overworld height heuristics. The resolved profile is cached per `worldSeed`.

| Parameter | `VANILLA` | `MEDIUM` | `LARGE` | `MEGA` | Purpose |
| --- | --- | --- | --- | --- | --- |
| `petaSize` (`petaShift`) | `32,768` b (`15`) | `32,768` b (`15`) | `65,536` b (`16`) | `65,536` b (`16`) | Continental Peta region side length |
| `petaCellSize` (`petaCellShift`) | `512` b (`9`) | `512` b (`9`) | `1,024` b (`10`) | `1,024` b (`10`) | Peta grid stride (`64×64` core) |
| `petaHaloCells` | `12` (±6,144 b) | `12` (±6,144 b) | `12` (±12,288 b) | `12` (±12,288 b) | Halo margin on each side (`88×88` total) |
| `megaSize` (`megaShift`) | `4,096` b (`12`) | `4,096` b (`12`) | `8,192` b (`13`) | `8,192` b (`13`) | Watershed Mega region side length (`8×8` per Peta) |
| `megaCellSize` (`megaCellShift`) | `64` b (`6`) | `64` b (`6`) | `128` b (`7`) | `128` b (`7`) | Mega grid stride (`64×64` core) |
| `megaHaloCells` | `12` (±768 b) | `12` (±768 b) | `12` (±1,536 b) | `12` (±1,536 b) | Halo margin on each side (`88×88` total) |
| `macroSize` (`macroShift`) | `512` b (`9`) | `512` b (`9`) | `1,024` b (`10`) | `1,024` b (`10`) | Valley Macro region side length (`8×8` per Mega) |
| `macroCellSize` (`macroCellShift`) | `4` b (`2`) | `4` b (`2`) | `8` b (`3`) | `8` b (`3`) | 3D lake basin grid stride (`128×128`) |
| `nanoSize` (`nanoShift`) | `64` b (`6`) | `64` b (`6`) | `64` b (`6`) | `64` b (`6`) | Fixed Nano tile side length (`4×4` chunks) |
| `nanosPerMacroCount` | `64` (`8×8`) | `64` (`8×8`) | `256` (`16×16`) | `256` (`16×16`) | Nano buckets per Macro region |
| `baseMaxIceWallHeight` | `22.0` b | `25.5` b | `28.5` b | `32.0` b | Base alpine calving cliff height scale |
| `glacierExtentPad` | `160` b | `192` b | `224` b | `256` b | Padding for seamless glacier tongues crossing Macro borders |
| `scaleBlend` / `megaGrid` | `0.00` / `false` | `0.35` / `false` | `0.70` / `true` | `1.00` / `true` | Continuous scaling & grid family selector |
| `ENABLE_RIVERS` (global volatile flag) | `false` (default) | `false` (default) | `false` (default) | `false` (default) | Master switch for `OutflowRiverSystem`, `RegionalRiverSystem`, and 3D `GlacialHydrologySystem` |

### 3.2. Level 0: `PetaRegion` (Continental 2D Router)

Split across `PetaRegion` (immutable container + single-flight cache + queries), `PetaRegionSolver` (5-stage solver, parallelized across rows via `ParallelRowExecutor.runParallelRows`), and `PetaPortalExtractor` (valley-snapped portal extraction):
- Runs purely in 2D on an `88×88` grid (`64×64` core + `12`-cell halo).
- Applies **`2×2` min-pooling** (4 sub-samples of `FastHeightSampler.samplePrelimHeight`) per cell in parallel row stripes so narrow mountain passes and ocean straits are never missed despite the `512`/`1024`-block cell stride.
- **Priority-Flood sink seeding:** seeded strictly at true oceans (`CryoRegime.OCEAN_SINK` or `minY <= seaLevel - 3`) and the outer halo rim using shared `worldgen.util.MinLongHeap` (`HEAP_HEIGHT_BIAS = 4096`). Flat coastal lowlands (`Y=63/64`) never prematurely terminate rivers.
- Emits immutable `Mega↔Mega` `BoundaryPortal` lists snapped to the lowest valley on each shared edge (`snapToLowestValleyOnEdge`), with `corridorId` hashed via `WorldgenMath.mix64`.

### 3.3. Level 1: `MegaRegion` (Watersheds, D8 Flow, CryoRegime)

Split across `MegaRegion` (immutable container + single-flight cache + queries), `MegaRegionSolver` (6-stage watershed solver, parallelized across rows via `ParallelRowExecutor.runParallelRows`), and `MegaPortalExtractor`:
- Inherits continental outgoing/incoming `BoundaryPortal` flux budgets from its parent `PetaRegion`.
- Samples strictly fast 2D elevation (`samplePrelimHeight`) and biomes (`BiomeResolver`) in parallel row stripes on an `88×88` grid.
- Executes Barnes's acyclic **Priority-Flood** (`MinLongHeap`), computes D8 drainage (`flowTo`), accumulates `waterFlux` and `iceFlux` (injecting continental incoming fluxes without double-counting halo area), computes twice-smoothed normalized ice-push vectors (`pushDirX`, `pushDirZ`), and classifies each cell's `CryoRegime`.
- Extracts deterministic `Macro↔Macro` portals indexed by local Macro slot (`0..63`), verifying each crossing's `surfaceY` in 3D.

### 3.4. Level 2: `MacroRegion` (Valleys, 3D Features, `NanoBucket`)

Split across `MacroRegion` (immutable container + lock-free cache), `MacroRegionBuilder` (assembly + winter-enclosure sampling + spatial bucketing), and standalone domain types (`MacroGlacierStyle`, `MacroRiverCorridor`, `MacroGlacierZone`, `NanoBucket`):
- Uses a lock-free Guava cache (`maximumSize = 512`, `concurrencyLevel = 32`) aligned with `LakeWaterworksCache.RESOLVED_GRID_CACHE` so concurrent C2ME chunk threads can warm missing neighbors in parallel.
- Integrates and spatially buckets all 3D features:
  1. Resolved lakes from `LakeWaterworksCache.getResolvedGridWaterworks(...)` (aligned 1:1 with `512×512` / `1024×1024` Macro bounds) + 8-point `computeWinterEnclosureTempCap`.
  2. Per-lake `CryoRegime` classification (`lakeRegimes`) and optional `BasinGlacierPlan` (`lakeGlaciers`).
  3. Unified 2D SIA glacier field (`SiaGlacierField`) and its 3D `GlacialHydrologyData`.
  4. D8 `MacroRiverCorridor` skeletons and 3D-routed `RegionalRiver` instances (when `ENABLE_RIVERS = true`).
  5. `MacroGlacierZone` descriptors in 4 morphological styles (`MacroGlacierStyle`: `VALLEY_WALL`, `BASIN_ICE_CAP`, `HANGING_ICEFALL`, `PLAINS_ICE_SHOVE`).
- Buckets overlapping features by AABB into per-tile **`NanoBucket`** records; empty tiles reference the shared `NanoBucket.EMPTY` singleton.

### 3.5. Level 3: `NanoRegion` (`64×64` Tiles & Bitflags)

Split across `NanoRegion` (data container + single-flight cache + column queries) and `NanoRegionRasterizer` (4-pass rasterization):
- Fixed `64×64` blocks (`4×4` chunks = `4,096` columns) in both Vanilla and Lithosphere to keep 1-block column buffers L2-cache-friendly.
- When `NanoBucket.isEmpty()` is true, immediately returns the shared `NanoRegion.EMPTY` singleton (`O(1)` skip, zero heap allocation).
- Active tiles hold flat 4,096-element arrays: `flags` (`short[]`), `lakeWaterY`, `riverWaterY`, `riverBedY`, `iceBottomY`, `iceTopY` (`short[]`), and `wallIntensity` (`byte[]`, `0..100`).
- **9 per-column bitflags (`FLAG_*`)**:
  - `FLAG_RIVER` (`1 << 0`) — river channel
  - `FLAG_WATERFALL` (`1 << 1`) — waterfall drop zone
  - `FLAG_GLACIER` (`1 << 2`) — glacier or ice-shove ice cover
  - `FLAG_ICE_WALL` (`1 << 3`) — sheer glacier calving cliff
  - `FLAG_ICE_SHOVE` (`1 << 4`) — plains shoreline ice-shove ridge
  - `FLAG_ICE_PORTAL` (`1 << 5`) — glacier portal / subglacial ice gate
  - `FLAG_CREVASSE` (`1 << 6`) — glacier crevasse
  - `FLAG_LAKE` (`1 << 7`) — lake basin interior
  - `FLAG_LAKE_EDGE` (`1 << 8`) — lake shoreline band

### 3.6. Boundary Portals (`BoundaryPortal`) & `CryoRegime` Classification

#### `BoundaryPortal` & `BoundaryPortalMatcher` (`worldgen.region`)
`BoundaryPortal` stores `PortalKind` (`RIVER` or `GLACIER_FLOW`), `EdgeSide` (`WEST`, `EAST`, `NORTH`, `SOUTH` with `opposite()`), `outgoing`, exact crossing `(blockX, blockZ, surfaceY)`, `waterFlux`, `iceFlux`, unit direction `(flowDirX, flowDirZ)`, and `corridorId`, plus deterministic cross-border geometry estimates (`BoundaryPortalMatcher` snaps algebraic reaches cleanly to macro-edge portals):
- Estimated river half-width:
  $$w_{1/2} = \min\!\left(22.0,\; 2.0 + 0.72 \cdot \sqrt{\max(1.0,\; \text{waterFlux})}\right)$$
- Estimated glacier cliff height:
  $$H_{\text{wall}} = 12.0 + \min\!\left(1.0,\; \sqrt{\frac{\max(1.0,\; \text{iceFlux})}{64.0}}\right) \cdot \left(H_{\text{baseMax}} - 12.0\right)$$

#### `CryoRegime.classify(biome, surfaceY, localRelief, seaLevel)` (`worldgen.glacier.basin`)
Exact priority-ordered rules (with lake-scale overrides in `CryoRegimeClassifier`):

| Priority | Regime (`id`) | Exact Condition in Code | Behavior |
| --- | --- | --- | --- |
| 1 | `OCEAN_SINK` (`0`) | `#is_ocean` or `#is_deep_ocean` or `surfaceY <= seaLevel - 2` | River outlet & tidewater glacier terminus. |
| 2 | `GLACIAL_WALL` (`3`) | `frozen_peaks` (`surfaceY >= seaLevel + 28` or `relief >= 14`) **or** `snowy_slopes` (`surfaceY >= seaLevel + 32` and `relief >= 16`) **or** `jagged_peaks` (`surfaceY >= seaLevel + 36` and `relief >= 18`) | Alpine valley glacier source & calving cliffs (never `snowy_plains`, `snowy_taiga`, or flat `grove`). |
| 3 | `ICE_SHOVE_PLAINS` (`4`) | `ice_spikes` **or** `snowy_plains` **or** (`snowy_taiga` and `relief < 24` and `surfaceY < seaLevel + 56`) **or** (`temp <= 0.0` and `!isMountain` and `relief < 22` and `surfaceY < seaLevel + 48`) | Frozen plains lakes left intact with jagged shoreline ice-shove walls. |
| 4 | `ALPINE_MIXED` (`2`) | `#is_mountain` or `grove` or `snowy_taiga` or (`temp <= 0.25` and `surfaceY >= seaLevel + 44`) | High-altitude cirques, alpine tarns, and meltwater outflows. |
| 5 | `LIQUID` (`1`) | All other biomes | Liquid lakes and rivers. |

---

## 4. Performance, Terrain Sampling & Cache Architecture

### 4.1. `FastHeightSampler` — Zero-Allocation `DensitySampler` Probing

Vanilla `ChunkGenerator.getBaseHeight(x, z, ...)` allocates an entire `DensityVolume` and full-height `NoiseChunk` for every single probe. `FastHeightSampler` (`worldgen.feature`) bypasses that overhead completely:
1. Maintains a `ThreadLocal<CachedSampler>` keyed by a **`WeakReference<RandomState>`** (preventing memory leaks across world reloads and holding no strong references to `ChunkGenerator` or `LevelHeightAccessor`).
2. Builds a cached `SamplerContext` (`SamplerContext.builder().enableCaches().build()`) and binds compiled `DensitySampler.Bound` instances directly from `RandomState`:
   - `prelimSampler`: `Aquifer.Config::surfaceLevel` (falling back to `NoiseRouter::chunkSurfaceLevel`) for fast 2D ocean culling and peak ceiling estimates.
   - `finalDensitySampler`: `NoiseRouter::finalDensity` (horizontal cell width `4`, vertical step `8`) for downward probing + binary search with **zero per-query heap allocations**.
3. Automatically falls back to `ChunkGenerator.getBaseHeight` on non-noise generators (e.g., flat worlds).

### 4.2. `SiaTerrainTileCache`, `LakeHeightTileCache` & `ParallelRowExecutor` — Shared Tiles & Worker Pool

Because neighboring `MacroRegion` SIA solves and `3×3` lake grid discovery halos overlap heavily across `128×128` grids and `224`/`288`-block margins, two synchronized `32×32`-cell tile caches eliminate redundant 3D noise evaluation:
- **`SiaTerrainTileCache` (`worldgen.glacier.sia`):** partitions the world into fixed **`32×32` SIA-cell tiles (`256×256` blocks at 8-block stride, `1,024` samples/tile)** packing `short[] height`, `float[] baseTemp`, and `byte[] biomeFlags` (`FLAG_COLD_ALPINE`, `FLAG_HAS_PRECIP`, `FLAG_IS_OCEAN`, `FLAG_ALPINE_MEADOW`, `FLAG_WARM_HARD`).
- **`LakeHeightTileCache` (`worldgen.lake`):** caches pure `short[]` `32×32`-cell height tiles (`maximumSize = 4,096`, `~8.5` MB RAM, covering `>260M` blocks² in `MEGA`), pre-warmed in parallel across CPU cores via `ensureTiles(...)` and `ensureTilesForGrids(...)` for all missing `3×3` neighbor lake grids before Priority-Flood starts.
- **Bidirectional zero-cost reuse:** `LakeHeightTileCache` and `SiaTerrainTileCache` query each other (`tryGetOwnCachedTileHeights` / `tryGetCachedTileHeights`) for `8×8`-cell tiles (`cellShift == 3`), ensuring terrain heights computed by lakes are reused directly by SIA glaciers and vice versa.
- **Deadlock-free worker pool (`worldgen.util.ParallelRowExecutor`):**
  - `Outflow-Terrain-*` daemon pool sized to `Math.max(2, Math.min(12, availableProcessors - 1))` at `NORM_PRIORITY - 1` priority.
  - `IN_FLIGHT` (`ConcurrentHashMap<TileKey, CompletableFuture<...>>`) deduplicates concurrent C2ME requests (eliminating thundering herds).
  - `ParallelRowExecutor.runParallelRows(rowCount, rowTask)` executes with **caller-runs work-stealing** (the calling thread actively consumes row indices from an atomic cursor), making pool starvation deadlocks impossible even under full C2ME load.

### 4.3. Complete Cache Inventory

All caches below are invalidated atomically by `OutflowRegions.clearAllCaches()` (or `/outflow region clear`):

| Class (Package) | Cache Field | Max Entries | Concurrency Strategy | Cached Payload |
| --- | --- | --- | --- | --- |
| `PetaRegion` (`region`) | `CACHE` | `16` | Guava + `CompletableFuture` single-flight | Continental 2D routers (`32k`/`65k`) |
| `MegaRegion` (`region`) | `CACHE` | `64` | Guava + `CompletableFuture` single-flight | 2D watersheds, D8 flow, `Macro↔Macro` portals (`4k`/`8k`) |
| `MacroRegion` (`region`) | `CACHE` | `512` | Guava lock-free (`concurrencyLevel=32`) | Resolved valley regions + `NanoBucket`s |
| `NanoRegion` (`region`) | `CACHE` | `2,048` | Guava + `CompletableFuture` single-flight | `64×64` column tiles (4,096 columns) |
| `SiaTerrainTileCache` (`glacier.sia`) | `CACHE` | `2,048` (~14.5 MB) | Guava + `IN_FLIGHT` `ConcurrentHashMap` | `256×256` b terrain & climate tiles (>130M blocks²) |
| `SiaGlacierField` (`glacier.sia`) | `RAW_CACHE` / `CACHE` | `512` | Guava + `IN_FLIGHT` `ConcurrentHashMap` | Raw solved 2D SIA fields + cross-Macro `SiaBoundaryStitcher` fields |
| `LakeHeightTileCache` (`lake`) | `CACHE` | `4,096` (~8.5 MB) | Guava + `IN_FLIGHT` `ConcurrentHashMap` | `32×32`-cell height tiles shared with `SiaTerrainTileCache` |
| `LakeWaterworksCache` (`lake`) | `RAW_GRID_CACHE` | `1,024` | Guava + `CompletableFuture` single-flight | Raw per-grid basins prior to `3×3` deduplication |
| `LakeWaterworksCache` (`lake`) | `RESOLVED_GRID_CACHE` | `512` | Guava lock-free | Deduplicated lakes & outflow rivers per grid |
| `OutflowRiverSystem` (`river.outflow`) | `RIVER_CACHE` | `4,096` | Guava + `CompletableFuture` single-flight | Optimal Dijkstra outflow river per lake |
| `BasinGlacierSystem` (`glacier.basin`) | `PLAN_CACHE` / `RAW_STANDALONE_CACHE` | `1,024` / `1,024` | Guava (`concurrencyLevel=32`) | Ice-shove & standalone valley glacier plans |

---

## 5. Hydrological Systems

### 5.1. Priority-Flood Lakes (`worldgen.lake`)

Lake detection operates on grids aligned 1:1 with `MacroRegion` (`512×512` in Vanilla, `1024×1024` in Lithosphere), deduplicated across `3×3` neighboring grids in parallel in `LakeWaterworksCache` (with `LakeHeightTileCache.ensureTilesForGrids` batch tile warming before `ParallelRowExecutor` grid discovery) and governed by a regional budget (`GRID_LAKE_BUDGET = 100`, hard safety cap `maxLakesPerGrid = 8`).

#### Modular Lake Pipeline (`17` classes)
1. **Tile pre-warming, coarse scan & steepest descent (`LakeHeightTileCache`, `LakeCandidateScanner`, `LakeHeightCache`):** pre-warms `32×32`-cell height tiles in parallel, scans every `scanStepCells` (`8` b Vanilla / `16` b Lithosphere — a `66×66` scan grid, parallelized via `ParallelRowExecutor.runParallelRows`), backed by an open-addressing `long → int` height cache (`LakeHeightCache` backed by `LakeHeightTileCache` + `SiaTerrainTileCache`), and descends orthogonally (4-connected, matching Minecraft fluid physics to prevent false diagonal leaks across narrow ridges) up to `maxDescentSteps` (`16` = 64 b Vanilla, `48` = 384 b Lithosphere).
2. **Local-window Priority-Flood (`LakeBasinDiscovery`, `LakeFloodWorkspace`, `LakeRimValidator`, `LakeSpillPointFinder`):** floods 4-connected cells from the basin floor using a reusable min-heap (`HEAP_HEIGHT_BIAS = 1024`) until discovering the natural spillover threshold or hitting `maxBasinCells` / `maxExploreCells` / `flatAbortCells`, validating solid 3D cave-free rims (`hasSolid3DRim`) and extracting spillover anchors (`SpillPoint`).
3. **Freeboard & ecological filtering (`LakeBasinDiscovery`, `BiomeLakeArchetype`):** lowers the water level by 1 block (`rimHeight <= singleBlockFreeboardMaxRim`) or 2 blocks, clamps depth to `maxLakeDepth`, checks biome thresholds (min/max cells, span, rim height, dry-land spacing `spacingPadCells`, hollow-rim cave allowance `largeBasinMaxHollowRimCells`), and evaluates a deterministic SplitMix64 roll against `keepChance`.
4. **Chunk placement (`AlpineTarnFeature`, `LakeChunkPlacer`, `LakeBedPalette`):**
   - `AlpineTarnFeature` is a thin 5-stage Minecraft `Feature` orchestrator for `LOCAL_MODIFICATIONS`.
   - `LakeChunkPlacer` fills basins with `WATER` (or `ICE` on frozen surfaces) and paints the biome column upward via `ChunkColumnUtil.setBiomeColumnUpwardsFast` (`FROZEN_OCEAN` / `OCEAN` / `LUKEWARM_OCEAN`, preserving swamp water tint in swamps).
   - `LakeBedPalette` converts lake beds according to `LakeBedTheme`, populates `SEAGRASS` and shallow warm `LILY_PAD`s, and places a thin 3-block sub-bed cave seal (`STONE`, `DEEPSLATE` below `Y=0`, `SANDSTONE` in deserts, `TERRACOTTA` in badlands).

#### `BasinProfile` Comparison (`BasinProfile` & `BasinProfileResolver`)

| Parameter | `BasinProfile.VANILLA` | `BasinProfile.LITHOSPHERE` |
| --- | --- | --- |
| `gridSize` | `512` b | `1,024` b |
| `cellSize` (`cellShift`) | `4×4` b (`2`) | `8×8` b (`3`) |
| `scanStepCells` | `2` (every 8 b) | `2` (every 16 b) |
| `maxDescentSteps` | `16` (64 b) | `48` (384 b) |
| `floodRadiusCells` | `44` (±176 b, max `352×352`) | `64` (±512 b, max `1024×1024`) |
| `maxBasinCells` / `maxExploreCells` | `2,600` (~41.6k b²) / `3,400` | `4,800` (~307.2k b²) / `7,600` |
| `flatAbortCells` | `600` | `900` |
| `maxLakeDepth` | `64` b | `160` b |
| `singleBlockFreeboardMaxRim` | `14` b | `24` b |
| `largeBasinMaxHollowRimCells` | `0` | `2` (single cave pocket won't reject mega-valley lakes) |

### 5.2. Ecological Archetypes (`BiomeLakeArchetype`) & 13 Bed Themes (`LakeBedTheme`)

| Archetype | Biomes | Vanilla: cells (min–max) / span / rim / spacing / keep | Litho: cells (min–max) / span / rim / spacing / keep | Budget Cost (`100`) |
| --- | --- | --- | --- | --- |
| `TAIGA` | `#is_taiga`, `grove` | `10–480` / `3` / `2` / `6` / `85%` | `12–750` / `3` / `3` / `6` / `85%` | `16` (~6/grid) |
| `WETLAND_JUNGLE` | `#is_jungle`, `swamp`, `mangrove_swamp` | `12–700` / `3` / `2` / `7` / `80%` | `16–1200` / `4` / `3` / `8` / `80%` | `18` (~5/grid) |
| `ALPINE` | `#is_mountain`, `meadow`, `cherry_grove`, `snowy_slopes`, `*_peaks`, high rivers (`Y>=110`) | `12–2600` / `3` / `2` / `7` / `86%` | `18–4800` / `4` / `4` / `9` / `86%` | `20` (~4–5/grid) |
| `TEMPERATE` | Forests, hills, temperate plains | `18–2600` / `4` / `3` / `12` / `58%` | `30–4800` / `5` / `5` / `15` / `58%` | `34` (~2–3/grid) |
| `TUNDRA` | `snowy_plains`, `ice_spikes`, `temp <= 0.05` | `20–2600` / `4` / `3` / `13` / `45%` | `36–4800` / `5` / `6` / `17` / `45%` | `40` (~2/grid) |
| `ARID` | `#is_badlands`, `#is_savanna`, `desert`, no precipitation | `24–2600` / `4` / `4` / `16` / `30%` | `48–4800` / `6` / `7` / `20` / `32%` | `55` (0–1/grid) |

**13 Bed Themes (`LakeBedTheme`):** `BADLANDS` (red sand, terracotta, red sandstone), `DESERT` (sand, sandstone, clay), `SAVANNA` (sand, coarse dirt, clay, terracotta), `SWAMP` (mud, rooted dirt, clay, tuff), `JUNGLE` (sand, mud, clay, mossy cobblestone), `PALE_GARDEN` (gravel, mud, clay, tuff, andesite), `DARK_FOREST` (mud, coarse dirt, gravel, clay, tuff), `TAIGA` (gravel, coarse dirt, clay, andesite), `FROZEN` (gravel, andesite, clay, packed ice), `ALPINE` (gravel, andesite, cobblestone, calcite), `MEADOW_CHERRY` (sand, gravel, clay, calcite), `MUSHROOM` (mud, clay, gravel), `TEMPERATE` (sand, gravel, clay, stone).

### 5.3. Lake Outflow Rivers (`worldgen.river.outflow`)

Decomposed into `7` classes (`OutflowRiverSystem`, `OutflowRiverPathfinder`, `OutflowRiverBuilder`, `OutflowRiverCarver`, `OutflowRiverColumnWriter`, `OutflowRiverData`, `PlungePool`):
- Active only when `ENABLE_OUTFLOW_RIVERS && RegionProfile.ENABLE_RIVERS` (`ENABLE_RIVERS` defaults to `false`).
- `OutflowRiverPathfinder` runs a bounded 8-connected **Dijkstra** least-cost path search (`MinDoubleHeap`, step costs `1.0` orthogonal, `1.4142` diagonal) from the entire lake rim toward a lower lake or sea level (`SEA_LEVEL_SURFACE = 63`, ocean water block `OCEAN_WATER_Y = 62`).
- Paths requiring deep ridge trenching are rejected (leaving true endorheic alpine bowls enclosed).
- `OutflowRiverBuilder` smooths polylines, computes water profiles, variable half-widths, waterfall flags, and **`PlungePool`** basins carved at the base of tall waterfalls (lined with cobblestone and mossy cobblestone) by `OutflowRiverCarver` & `OutflowRiverColumnWriter`.

### 5.4. Regional Rivers, River Algebra & Channel Geometry (`worldgen.river.{regional,algebra,geometry}`)

Active only when `RegionProfile.ENABLE_RIVERS = true` (capped at `MAX_RIVERS_PER_MACRO = 28`). Split cleanly across three sub-packages (`26` classes total):
- **`worldgen.river.algebra` (`12` classes — former `RiverAlgebra`):**
  - `DrainageGridSampler` + `DrainageNetworkSolver` + `SolvedDrainageNetwork` + `DrainageSinkType`: Priority-Flood & D8 drainage network solving on fine macro grids.
  - `FastScapeProfileEvolver`: stream-power longitudinal profile evolution.
  - `HydraulicGeometry`: Leopold–Maddock width/depth/discharge scaling.
  - `ReachDecompositionEngine` + `AlgebraicReach` + `SubdividedCurve`: decomposes drainage graphs into individual river reaches snapped to `BoundaryPortalMatcher`.
  - `ValleyPathRouter`: true 3D valley routing (`FINE_STEP = 8`, strict ridge-cut guard `MAX_VALLEY_CUT = 1`) — never tunnels through mountain walls.
  - `MeanderEvolutionEngine`: Leopold–Wolman coastal meanders ($\lambda \approx 10 w$), oxbows, signed curvature (inner point bars vs outer cutbanks), and funnel estuaries meeting `seaLevel - 1 = 62`.
  - `LakeSpilloverRouter`: algebraic river routing starting strictly from lake spillover points in the `3×3` neighborhood.
- **`worldgen.river.geometry` (`8` classes):**
  - `PolylineSimplifier`, `SplineResampler` (`ResampledCurve`), `MeanderDisplacement`, `PolylineTerrainFitter`, `WaterProfileRecessor`, `RiverChannelNoise`, `RiverbedMaterialPalette`.
- **`worldgen.river.regional` (`6` classes):**
  - `RegionalRiverSystem` (façade), `RegionalRiver` (immutable geometry/profile data), `RegionalRiverBuilder`, `RegionalRiverFinalizer`, `RegionalRiverCarver` (Open-Sky Carving: clears air up to `topWS`, caps overburden at `MAX_CHANNEL_OVERBURDEN = 6` b / `MAX_BANK_OVERBURDEN = 9` b, yields to `SiaGlacierField` and higher lakes), `RegionalRiverColumnWriter`.

---

## 6. Cryological Systems & Glaciers

### 6.1. 2D Shallow Ice Approximation Solver (`worldgen.glacier.sia`)

Decomposed into **`27` focused classes** behind the `SiaGlacierField` public façade & cache (`RAW_CACHE` -> `SiaBoundaryStitcher` -> `CACHE`). Solved per `MacroRegion` on primitive `float[]` grids at **8-block resolution** (`CELL_SHIFT = 3`, `CELL_SIZE = 8`, configured in `SiaGlacierConfig`) with a wide halo (`VANILLA_HALO_CELLS = 64` = 512 b; `LITHOSPHERE_HALO_CELLS = 72` = 576 b), adapted from Argudo et al. (2020), van der Veen (2013), and Glen (1955). Uses a deterministic 4,096-entry linear-interpolated `SIN_LUT` (`SiaGridHelpers`, max error `< 3e-7`) for fast trig and non-periodic domain-warped `WorldgenMath.fbm2D` for drift/fracture patterns.

#### Step-by-Step SIA Simulation (`SiaGlacierSolver`)
1. **Terrain & climate ingestion (`SiaTerrainTileCache`):** pulls `bed`, `baseTemp`, and biome flags from shared `256×256` tiles (reusing heights from `LakeHeightTileCache` when available) and overlays `MacroRegion` lake water surfaces (`lakeW`).
2. **Multi-scale topography & mass balance (`SiaMassBalanceModel`):**
   - Small TPI (`TPI_SMALL_RADIUS = 3` = 24 b) detects tight cirques and couloirs.
   - Mid cross-concavity (`TROUGH_MID_RADIUS = 6` = 48 b) detects saddles and side valleys.
   - Large TPI (`7` = 56 b Vanilla / `10` = 80 b Litho) and wide trough (`9` = 72 b / `11` = 88 b) detect firn bowls and main valley confluences.
   - Cold-peak climate blur (`CLIMATE_BLUR`: `56` b Vanilla / `72` b Litho).
3. **Viscous creep loop (`SiaDiffusionSolver`, `28` years Vanilla / `38` years Lithosphere, `SIA_SUBSTEPS = 2`):**
   - Above the Equilibrium Line Altitude $Y_{\text{ELA}}$ (modulated by biome temperature and noise, hard-blocked on warm flat plains), snow accumulates — amplified in concave cirques (negative TPI) and via avalanche shedding off steep rock walls.
   - Below $Y_{\text{ELA}}$, exponential ablation melts tongues rapidly before they can invade temperate forests.
   - **Isotropic 8-neighbor SIA diffusion** (diagonal weight `DIAG_WEIGHT = 0.5`) driven by the upper ice surface gradient $S = B + H$:
     $$q_{i \to j} = k \cdot H_i^2 \cdot \max(0,\; S_i - S_j), \qquad k = 0.0062$$
     mass-conserving with strict **CFL stability clamping** (`CFL_MAX_OUT_FRAC = 0.30` max outflow per step) and sparse active-row bounds.
4. **Confluence bridging, relaxation & moraine advection (`SiaDiffusionSolver`, `SiaSurfaceSmoother`, `SiaMorphologyBuilder`):**
   - `CONFLUENCE_BRIDGE_PASSES = 2` seals thin gaps where tributary glaciers meet.
   - `RELAXATION_ITERATIONS = 10` pure viscous relaxation steps ($M_i = 0$) + 8 isotropic 9-point Laplacian passes (`SiaSurfaceSmoother`) eliminate pits and sharp cones.
   - `DEBRIS_ADVECTION_STEPS = 18` advects rock debris down the surface velocity field to build lateral, medial, and terminal moraines (`moraineLoad`, `snoutMoraine`: gravel, tuff, cobblestone, andesite, coarse dirt).
5. **Connected-component glacier filtering (`SiaMorphologyBuilder`):**
   - Residual ice below `MIN_CELL_ICE = 0.85` b is zeroed.
   - Every connected glacier component must pass **all** criteria:

| Criterion | Vanilla | Lithosphere |
| --- | --- | --- |
| Min. cells (`8×8` b) | `30` | `46` |
| Min. horizontal span | `48` b | `64` b |
| Min. peak ice thickness | `5.5` b | `7.0` b |
| Min. ice volume (sum of $H$) | `95` | `175` |
| Min. surface relief | `14` b | `18` b |
| Min. bedrock elevation drop | `8` b | `12` b |
| Min. source cells above ELA | `4` | `6` |

*(With `ENABLE_GLACIER_COLLISIONS = true`, `SiaCollisionAnalyzer` scatters sparse clusters of twisted 360°-cliff flat-topped ice plateaus featuring wall notches/cracks, paired in `SiaColumnEvaluator` with wind-eroded blue-ice ostańce (`sampleWindErodedPillarField`) complete with windward scour moats and leeward snow-drift tails.)*

6. **Seamless storage (`SiaBoundaryStitcher` & `SiaBicubicSampler`):** stitches `MacroRegion` borders (`BLEND_CELLS = 4`) across neighboring raw fields and stores a `coreCells + 1` vertex grid (`storeSide`) plus a 1-cell halo ring (`smoothSurfPad`) for **C¹ Catmull-Rom bicubic interpolation**.

### 6.2. Ice-Dammed Lakes, Sculpted 3D Calving Cliffs, Underwater Keels & Proglacial Zones

- **Glacier-dammed lakes (`SiaGlacialImpoundSolver`):** glacier tongues `>= GLACIER_DAM_MIN_THICKNESS = 4.5` b thick with `>= 3.0` b edge clearance above water act as watertight dams, raising existing lakes or impounding new valley lakes (`MIN_NEW_IMPOUND_CELLS = 6`) by up to `22` b (Vanilla) / `32` b (Lithosphere), verified via dual Barnes Priority-Flood passes and 4-block sub-cell rim/cave checks.
- **Volumetric 3D calving cliffs & serac sculpture (`SiaCalvingEngine`, `SiaCliffColumnEvaluator`, `SiaCliffProfile3D`, `SiaChunkPlacer`):** lake-terminating fronts (after pruning thin floating slivers `< POST_CALVING_MIN_CELLS = 10`) replace flat 90° vertical faces with continuous, translation-invariant 3D calving architecture while preserving grounded underwater keels and impounded dam safety (`cliffDamSafety = 0.35f`):
  - **Asymmetric bays, buttress ribs & crown sculpting (`SiaCliffColumnEvaluator`):** macro calving bays and protruding serac ribs (`ribFactor`), mid-wall calving benches (`isCliffBench`), serrated crown serac teeth (`rimSeracEnv`), vertical wall cracks, and **height-proportional broad downward crown rounding** (`computeCliffCrownBroadDrop`, up to `7.0` b over `5.5..18.5` b width).
  - **3D wall carving & forward overhangs (`SiaCliffProfile3D`, `SiaChunkPlacer`):** `evalWallShift` carves continuous water-level thermal undercut arches (`cliffUndercutDepth`, `cliffUndercutArchH`), vertical columnar fissures (`vertFissure`), diagonal/concave calving scars (`diagScar`), and inclined strata ledges (`strataLedge`), while `findForwardOverhangBottomY` projects ≥3-block forward overhanging serac ribs & suspended ice cornices (`isCliffOverhang`, `cliffOverhangReach`) above open water.
- **~45° underwater blue-ice keel (`SiaBicubicSampler.computeUnderwaterKeelBottomY`):** within `distBack <= 44` b behind the calving front, replaces 90° underwater curtains with an organically ribbed buoyant keel descending into the lake:
  $$\text{keelDepth} = 2.8 + 1.18 \cdot d + 0.018 \cdot d^2 + \text{bellyWave} + \text{keelRib}$$
- **Proglacial lake zone (`SiaProglacialEvaluator`, `SiaIcebergSampler`, up to `22` cells = `176` b + `3`-cell pad):** spawns sculpted **icebergs**, smaller **growlers**, and brash slush ahead of calving fronts, seeding plume-weighted proglacial ice (`plumeField` + `IceFloeVoronoiSampler.sampleFloePlate`) seamlessly into `IceFloePhase`.
- **Structure tapering & stray tree cleanup (`SiaStructureProtection`, `SiaTreeRemover`):** smoothly tapers glacier thickness within `STRUCTURE_MARGIN_BLOCKS = 16` of surface structures, and strips stray trees (e.g., `GROVE` spruces leaking across chunk/Voronoi borders in `VEGETAL_DECORATION`) while preserving trees rooted on closer adjacent land (`hasCloserLandTrunk`).

### 6.3. Two-Layer Glacier Architecture (Ice vs Snow) & Isolated Smoothing

Evaluated per column in `SiaColumnEvaluator` (into reusable `SiaColumnSample`) and placed by `SiaChunkPlacer` + `SiaBlockPalette`:
- **Ice Core (`iceCoreTopY`):** strictly `BLUE_ICE`, `PACKED_ICE`, `ICE`.
- **Snow Cap & Powder Snow (`hasSnowLayer`):** placed above the ice core wherever `snowCover >= SNOW_LAYER_MIN_COVER = 0.18` (reaching full `2–3` blocks of `SNOW_BLOCK` + `1..7` layers by `SNOW_LAYER_FULL_COVER = 0.45`, plus organic 1–2-block `POWDER_SNOW` drifts via `SiaChunkPlacer.evalGlacierPowderSnowDepth`), suppressed on crevasses (`isCrevasse`), moraine streaks (`isMoraineStreak`), melt channels (`isMeltChannel`), icefalls (`isIcefall`), calving benches (`isCliffBench`), and sheer thrust cliffs (`isThrustCliff`).
- **Steep Fractured Crevasses & Glacial Canyons (`SiaColumnEvaluator`):** strain crevasses, selective Voronoi field rifts, cliff-back tension cracks, and meandering flat-field canyons use `steepFracturedProfile` with varied width, depth, and floor heights (excluded from steep mountain slopes `surfSlopeMag >= 0.42f` and front lake-calving cliffs).
- Multi-scale surface swells and transverse ogive waves (`hRender >= 2.4`) are computed identically for both ice and snow so they flex together seamlessly.
- During `TOP_LAYER_MODIFICATION`, the two layers are smoothed in **strictly isolated stages** (detailed in [Section 7](#7-global-overworld-snow-layer-smoothing)).

### 6.4. 3D Glacial Hydrology (`worldgen.glacier.hydrology`)

Decomposed into **`12` classes** (`GlacialHydrologySystem`, `GlacialGlaDSSolver`, `SubglacialGlaDSIterator`, `GlacialPotentialDagSolver`, `GlacialBasinRouter`, `GlacialConduitSpline3D`, `GlacialConduitBuilder`, `GlacialConduitCarver`, `GlacialConduit`, `GlacialConduitKind`, `GlacialHydrologyData`, `GlacialPhysicsConstants`). Solved directly on the 8-block `SiaGlacierField` grid and gated by `RegionProfile.ENABLE_RIVERS`.

| Domain (`GlacialConduitKind`) | Physical Law / Condition | Carved Geometry & Blocks |
| --- | --- | --- |
| `SUPRAGLACIAL` | Surface ablation runoff along $S = B + H$ | Shallow blue-ice surface streams draining into vertical **moulin** shafts (`isMoulin = true`) or over cliff faces. |
| `ENGLACIAL` | True 3D internal ice tunnel: $B + 2.5 < y < B + H - 2.5$ | Enclosed water-and-air tubes with solid ice both above the arch and below the floor, linking moulins to basal conduits or cliff outlets. |
| `SUBGLACIAL` | **Shreve hydraulic potential** + GlaDS channel–sheet coupling (`SubglacialGlaDSIterator`): $$\Phi = B + \frac{\rho_i}{\rho_w} \cdot f \cdot H = B + 0.917 \cdot 0.72 \cdot H$$ | Arched basal R-channels along the ice–bedrock interface (gravel, cobble, clay floor) capable of flowing slightly upslope under overburden pressure, exiting through a vaulted **ice gate** (`FLAG_ICE_PORTAL`). |
| `PROGLACIAL_OUTWASH` | Outwash continuation past the terminus | Meltwater channels crossing the proglacial outwash plain into proglacial lakes or regional rivers. |

### 6.5. Shoreline Ice-Shoves & Basin Walls (`worldgen.glacier.basin`)

Decomposed into **`14` classes** (`BasinGlacierSystem`, `CryoRegime`, `CryoRegimeClassifier`, `BasinGlacierPlan`, `BasinGlacierPlanBuilder`, `StandaloneGlacierDiscovery`, `ValleySpine`, `ValleySpineTracer`, `ValleyGlacierFieldBuilder`, `GlacialIcebergSampler`, `BasinGlacierColumnSample`, `BasinGlacierColumnEvaluator`, `BasinGlacierBlockPalette`, `BasinGlacierPlacer`), scaled by the runtime multiplier `BasinGlacierSystem.wallHeightScale` (`0.25..3.0`, controlled via `/outflow glacier scale`):
- **`ICE_SHOVE_PLAINS`:** preserves frozen plains lakes (snowy plains, flat snowy taiga, ice spikes) and piles polygonal ice plates (`IceFloeVoronoiSampler.sampleFloePlate` — zero seam offset against lake floes) **2–6 blocks high** along windward shores, grounded solidly down to shore terrain with `canSupportSnowLayer` protection.
- **`GLACIAL_WALL`:** valley-filling alpine wall glaciers and standalone valley glacier plans (`ValleySpineTracer` + `ValleyGlacierFieldBuilder`).

---

## 7. Global Overworld Snow Layer Smoothing

Invoked by `IceFloeFeature.place(...)` during `TOP_LAYER_MODIFICATION` (immediately after vanilla `freeze_top_layer`) via `SiaGlacierField.smoothGlacierSnowInChunk(...)`, which orchestrates `SiaTreeRemover`, `SiaIceLayerPostSmoother`, `SiaSnowSurfaceGrid`, and `SiaSnowPostSmoother`. Processes **every** snowy chunk in the Overworld — glaciers, mountain slopes, plains/clearings, and snowy forests — while early-exiting in `O(sections)` via `LevelChunkSection.maybeHas(...)` on snowless chunks.

### 7.1. Borderless `16×16` Chunk Continuity (`22×22` / `28×28` Windows & Analytic Halo)

To guarantee zero grid seams across `16×16` chunk borders regardless of C2ME chunk completion order:
1. Stage 1 operates on a **`W = 16 + 2·M = 22×22`** grid (`M = 3` border margin matching the 3 smoothing passes), while Stage 2 uses **`W = 16 + 2·M = 28×28`** (`M = 6`: `3` blocks for the bare-ice snow apron scan + `3` smoothing passes).
2. Each smoothing pass shrinks its active window inward by 1 block, so the final `16×16` core depends purely on initial inputs and evaluates identically from both sides of any chunk boundary.
3. For glacier columns in the neighbor margin (`!inCenter`), heights are sampled directly from the **generation-order-invariant analytic SIA field** (`sample.iceCoreTopY` and `hasSnowAbove` in Stage 1; `sample.topYFloat` and `canIceApron` in Stage 2) instead of mutating neighbor blocks.

### 7.2. Stage 1: Pure Ice Layer Smoothing (`SiaIceLayerPostSmoother`)

- Runs whenever the chunk contains a glacier body (`anyGlacier = true`).
- Scans down up to 9 blocks through snow (`SNOW` / `SNOW_BLOCK` / `POWDER_SNOW`) to locate the **true pure-ice roof** (`SiaBlockPalette.isPureIce`: `BLUE_ICE` / `PACKED_ICE` / `ICE`). Never reads snow elevations or modifies snow tops.
- Builds a forced cliff-rounding mask **`iceCliffEdge`** (`1.0` on `isSheerCliff`, `0.65` on immediate shoulders) and runs 3 passes of pure ice-with-ice smoothing (`centerW = 3.5 - 2.5·ce`, `maxDiff = 2.25` on cliffs or `1.5 + 0.75·ce`), shaped by an exponential curve to avoid secondary staircases on flat shelves; skips lower snow-covered neighbors when smoothing exposed bare ice (`!hasSnowAbove[idx] && hasSnowAbove[nIdx]`) to prevent `1×1` border holes.
- Returns `int[256] finalIceTopY`, providing a hard floor invariant for Stage 2.

### 7.3. Stage 2: Snow Smoothing Across Glaciers, Slopes, Plains & Taiga (`SiaSnowPostSmoother` & `SiaSnowSurfaceGrid`)

#### A. SIA Glaciers (`isGlacierCol = true`)
- **Hard layer isolation:** `targetSolidY` is clamped to `>= finalIceTopY + 1`, and pure ice blocks (`isPureIce`) on glaciers are **never** replaced with `SNOW_BLOCK` or shaved down.
- **Seamless snow-to-bare-ice edge alignment & tapered snow apron (`iceBorderEdge = 1.0`, `iceApron`):** glacier snow columns adjacent to bare ice reference the bare-ice height with boosted weights (`3.0` orthogonal / `1.4` diagonal), reduced center weight (`max(1.0, 3.5 - 2.5·ce - 1.7·be)`), and a `minAdjacentBareIceFloor` clamp preventing border snow from dipping below adjacent ice; meanwhile `2–3` blocks of eligible bare ice (`dSq <= 10`) receive a tapered `SNOW[1..7]` apron (`[iceH, iceH + 0.875·distFade]`, upgrading underlying `ICE` to `PACKED_ICE`).
- **Exponential shaping (`glacierExpRef = 0.34`, `glacierExpK = 5.0`):**
  $$g(t) = \frac{e^{5t} - 1}{e^5 - 1}, \qquad t = \min\!\left(1,\; \frac{|\Delta h|}{0.34}\right)$$
  Bypassed completely on sheer cliffs (`ce >= 0.99`) and by `95%` at bare-ice borders (`edgeBypass = max(ce, 0.95·be)`). Adjustment clamp: `lim = 0.625 + max(0.375·ce, 0.25·be)`, quantized to `1/8`-block `SNOW[1..7]` + optional `SNOW_BLOCK`.

#### B. Non-Glacier Overworld (Slopes, Plains, Clearings, Taiga & Groves)
1. **Forest & taiga canopy descent (`SiaSnowSurfaceGrid`, `underCanopy`):**
   - When the highest block is foliage/timber (`LOGS`, `LEAVES`, `VINE`), descends to true `groundY` and steps 1–2 blocks below non-solid ground flora (ferns, grass, sweet berry bushes) without overwriting plants.
   - Computes a 2-pass blurred **`canopyOpen`** factor (`0.60` under tree canopy → `1.0` under open sky).
2. **Open-snow clearing mask (`openSnow`):**
   - Seeded from `snowZone` and softly tapered to `0` near water, ice, structures, and warm biome transitions so snow cleanly feathers to 1 layer at edges.
3. **Slope mask (`slope`):**
   - Flags columns bordering height steps `0.5 < |Δh| <= 2.05` b, blurred twice (bidirectional smoothing clamped to `±0.55` b).
4. **Seamless wind-blown plain snowdrifts (`computePlainSnowDrift`):**
   - Two-octave domain-warped wave field (`warp ±5.0` b, `78%` broad swell + `22%` fine ripple):
     $$\text{drift}(x, z) = 0.08 + 0.38 \cdot v^{1.35} \in [0.08,\; 0.46]\text{ blocks (1–4 layers)}$$
5. **Combined `1..7` layer height:**
   $$\text{driftH} = h_{\text{smooth}} + 0.48 \cdot \text{slope} + \left(\text{drift} \cdot \text{openSnow} \cdot \text{canopyOpen}\right) \cdot (1 - 0.70 \cdot \text{slope})$$
   Produces gentle `1..4`-layer drifts across snowy plains and clearings (thinned under taiga canopies), transitioning smoothly into `1..7`-layer ramps on hills and mountains.

### 7.4. Minecraft 26.3 Compatibility (`SiaBlockPalette.isSoilOrGrass` & `BlockStateProperties.SNOWY`)

- In Minecraft `26.3`, `#minecraft:dirt` was narrowed to `dirt`, `coarse_dirt`, and `rooted_dirt` (excluding `grass_block`, `podzol`, `mycelium`, `moss_block`, `pale_moss_block`, and `mud`).
- `SiaBlockPalette.isSoilOrGrass(BlockState)` reunites `BlockTags.DIRT` with all six grass/soil blocks and feeds `isNaturalSnowSlopeBase` (alongside `#base_stone_overworld`, `SNOW_BLOCK`, `POWDER_SNOW`, `CALCITE`, `DRIPSTONE_BLOCK`, `#terracotta`, `GRAVEL`, `SAND`, `RED_SAND`, `SANDSTONE`, `RED_SANDSTONE`, `CLAY`, and `PACKED_MUD`), `SiaTreeRemover`, and nunatak sealing. `Blocks.POWDER_SNOW` is treated as solid snow substrate/terrain across `ChunkColumnUtil.isSolidGlacierSubstrate`, `SiaSnowSurfaceGrid`, and `SiaSnowPostSmoother` so smoothed snow hills never carve `1×1` pits underneath powder snow and bare powder snow drifts remain exposed.
- Every placed snow layer is verified with `SiaBlockPalette.canSupportSnowLayer` (matching `SnowLayerBlock.canSurvive` so layers never pop off on neighbor updates), and underlying `GRASS_BLOCK` / `PODZOL` / `MYCELIUM` blocks automatically receive `BlockStateProperties.SNOWY = true`.

---

## 8. Ice Floes, Rock Cliffs, Structure Guard & Loading HUD

### 8.1. Angular Multi-Scale Voronoi Ice Floes (`worldgen.feature.icefloe`)

Split into `4` classes (`FloePlateSample`, `IceFloeVoronoiSampler`, `IceFloeBlockPlacer`, `IceFloePhase`), invoked by `worldgen.feature.IceFloeFeature` in `TOP_LAYER_MODIFICATION` on chunks containing `Blocks.ICE` (`section.maybeHas(IS_ICE)`).

1. **Non-periodic warp, anisotropic drift & wavy seams (`IceFloeVoronoiSampler`):**
   - Multi-scale non-periodic `fbm2D` domain warping (`broad` `16.0`, `med` `7.6`, `fine` `2.6` b) and `shoreWaveBlocks` (`±0.78` b) eliminate square tiles and periodic bands without introducing `1×1` noise pixels.
2. **Hierarchical diagonal 3-scale Voronoi** (`evalOrganicVoronoi`, sites jittered in `[0.06..0.94]`, rounded `smin` corner radii `0.20–0.22 × cellSize`):
   - **Macro (`18.0 × iceFloeScale` b, rotated `19°`):** `38%` remain single large plates (`sizeClass = 2`), also exported independently via `FloePlateSample.macroEdgeDist`.
   - **Medium (`10.5 × iceFloeScale` b, rotated `47°`):** split into 2–4 medium slabs (`sizeClass = 1`) inset cleanly inside the macro boundary (`smin(..., k=2.2)`).
   - **Small (`6.4 × iceFloeScale` b, rotated `-38°`):** shatter into clusters of smaller floes (`sizeClass = 0`).
3. **Seamless per-block lagoon blending & hydrological regimes (`IceFloePhase` + `IceFloeBlockPlacer`):**
   - **Glacier Proglacial Lagoons (`REGIME_GLACIER_LAGOON`, `Biomes.COLD_OCEAN`):** `IceFloePhase.apply(level, chunkGenerator, ...)` queries `SiaGlacierField` per block (`lagoonMix` over warped `76..142` b distance) and smoothly pinches open-water gaps down to zero before transitioning into `REGIME_FROZEN_LAKE` — preventing `4×4` biome quart staircases along lake borders. `SnowAndFreezeFeatureMixin` (cancelling `Biome.shouldFreeze` on chunk-local `COLD_OCEAN`/`OCEAN`/`LUKEWARM_OCEAN` columns above `seaLevel + 2` or flagged `FLAG_LAKE`) plus `IceFloePhase` open-water cleanup keyed off `SiaGlacierField.computeProglacialClearEdge` prevent `BiomeManager` Voronoi jitter at `lx, lz ∈ {0, 1}` from bleeding cold un-decorated neighbor biomes across chunk boundaries to freeze `1–2`-block perimeter strips.
   - **Non-Glacier Frozen Lakes (`REGIME_FROZEN_LAKE`, `FROZEN_OCEAN` & alpine/taiga lakes):** continuous flat fractured `ICE` sheet (`placeFrozenLakePan`) cut by jagged non-periodic thermal leads (`leadBand`) and thaw polynyas, frosted `PACKED_ICE`/`BLUE_ICE` pressure seams, frost streaks, and `SNOW[1..4]` winddrifts on `BLUE_ICE`.
   - **Frozen Rivers (`REGIME_FROZEN_RIVER`, `Biomes.FROZEN_RIVER`):** thin flat angular river ice pans (`placeRiverIcePan`) preserving open mid-channel flow alongside `placeShallowShoreBlend`.
4. Exposes zero-allocation `IceFloeVoronoiSampler.sampleFloePlate(wx, wz, seed, FloePlateSample)` for `BasinGlacierColumnEvaluator` ice-shoves and `SiaProglacialEvaluator` proglacial floes.

### 8.2. Exposed Rock Cliffs (`CliffFacePhase` & `SteepSlopeMixin`)

- **`SteepSlopeMixin` (`@Mixin` on `SteepCondition$1`, `@Overwrite compute()`):** reads `MaterialRuleContext` via `LazyXZConditionAccessor` and returns `true` whenever `|surfaceGradientX| >= 4 || |surfaceGradientZ| >= 4`.
- **`CliffFacePhase.apply(ChunkAccess)`:**
  - Early-exits if no section contains soft topsoil (`SNOW`, `SNOW_BLOCK`, `DIRT`, `GRASS_BLOCK`, `COARSE_DIRT`, `PODZOL`).
  - Builds a `16×16` solid height grid from `Heightmap.Types.OCEAN_FLOOR` (skipping water, ice, and snow layers).
  - Evaluates the exact integer equivalent of $\sqrt{(\Delta x / s_x)^2 + (\Delta z / s_z)^2} \ge 2.0$: `dx2 * dx2 + dz2 * dz2 >= 16`.
  - Lazily caches 16 biome quarts (`4×4`) to skip `#minecraft:is_badlands`, probes down `STRIP_DEPTH + 2 = 10` b to skip glacier ice (`BLUE_ICE` / `PACKED_ICE` / `ICE`), and otherwise replaces up to `STRIP_DEPTH = 8` b of soft topsoil with `STONE` (`y >= 0`) or `DEEPSLATE` (`y < 0`).

### 8.3. Structure Protection & Relocation (`worldgen.structure` + 3 Mixins)

Decomposed into `5` classes: `LakeStructureGuard` (public façade), `StructureGuardContext` (thread-local context stacks, protection filter, radii, diagnostic logging), `StructureFloodChecker` (lake & river flood queries), `StructureGlacierChecker` (SIA glacier thickness queries), and `StructureGlacierRelocator` (spiral search & terrain flatness validation).

Four hook points into Minecraft's structure pipeline:
- **`StructureCheckMixin`** (`@WrapMethod` on `StructureCheck.canCreateStructure`): binds `CHECK_DIMENSION` (covers `/locate`).
- **`StructureMixin`** (`@WrapMethod` on `Structure.generate`): pushes a thread-local `ActiveContext` (with a 1-entry `MacroRegion` cache) and rejects flooded/glacier-buried final starts (`StructureStart.INVALID_START`).
- **`StructureMixin`** (`@Inject(RETURN)` on `Structure.findValidGenerationPoint`): calls `validateOrRelocateGenerationStub` (guarded against recursion by `IN_RELOCATION`).
- **`JigsawPlacerMixin`** (`@WrapOperation` on `Shapes.joinIsNotEmpty` inside `JigsawPlacement$Placer.tryPlacingChildren`): checks `isActiveJigsawPieceFlooded(candidateShape.bounds())` and rejects child pieces entering water or thick ice.

#### Exact Guard Thresholds & Spiral Relocation

| Constant | Value | Role |
| --- | --- | --- |
| `MIN_OUTFLOW_WATER_Y` | `62` | Minimum elevation where Outflow water can exist |
| `GLACIER_START_MIN_THICKNESS` | `1.0` b | SIA ice thickness at a start point triggering relocation off the glacier |
| `GLACIER_TARGET_CLEAR_THICKNESS` | `0.5` b | Max SIA ice allowed at a relocated target point (clean ground) |
| `GLACIER_JIGSAW_MIN_THICKNESS` | `1.5` b | SIA ice thickness blocking individual Jigsaw child pieces |
| `GLACIER_PIECE_MIN_THICKNESS` | `2.5` b | SIA ice thickness rejecting a completed `StructureStart` |
| `MAX_RELOCATION_RADIUS_CHUNKS` | `5` ch. | Deterministic spiral search radius (`SPIRAL_OFFSETS` sorted by $dx^2 + dz^2$) |
| `SAFE_STRUCTURE_REF_MARGIN_CHUNKS` | `7` ch. | Max piece distance from owner chunk (Minecraft scans `STRUCTURE_REFERENCES` within ±8 chunks; `7` preserves a 1-chunk margin for `Beardifier`) |

- Naturally underwater, subterranean, and non-Overworld structures (`OceanMonumentStructure`, `OceanRuinStructure`, `ShipwreckStructure`, `BuriedTreasureStructure`, `MineshaftStructure`, `StrongholdStructure`, Nether/End structures) are exempted in `StructureGuardContext.shouldProtectStructure`.
- Starts inside lakes/rivers are rejected immediately; starts on glaciers are spirally relocated to the nearest dry, ice-free, flat chunk with a valid biome, or cleanly rejected if none exists within range.

### 8.4. World Loading Screen Overlay (`LevelLoadingScreenMixin`)

Client-side `@Inject(method = "extractRenderState", at = @At("TAIL"))` on `LevelLoadingScreen`:
- While `LakeWaterworksCache.calculatingWaterworks.get() > 0`, renders a centered status line (`70` px below screen center, color `-11141121`): `Calculating waterworks [<N> tasks]: <currentWaterworksStatus>`.
- While `SiaGlacierField.calculatingGlacierworks.get() > 0`, renders a centered icy-blue (`-5570561`) status line directly below (`82` px below center when waterworks is visible, or `70` px otherwise):

```text
Calculating waterworks [<N> tasks]: <currentWaterworksStatus>
Calculating GlacierWorks [<N> tasks]: <currentGlacierworksStatus>
```

Status messages update dynamically across stages (e.g., `"Routing continental basins..."` in `PetaRegion`, `"Analyzing continental watersheds..."` in `MegaRegion`, and SIA stages in `SiaGlacierSolver`).

---

## 9. Diagnostic & Tuning Commands (`/outflow`)

Registered in `OutflowRegionCommand` (Fabric Command API v2) and delegated to four dedicated handler classes (`RegionDiagnosticCommand`, `GlacierDiagnosticCommand`, `RiverDiagnosticCommand`, `ConfigDiagnosticCommand`):

| Command | Handler Class | Arguments | Behavior |
| --- | --- | --- | --- |
| `/outflow region` | `RegionDiagnosticCommand` | — | Prints `Peta` / `Mega` / `Macro` / `Nano` summary at the caller's position, active profile (`VANILLA` / `LITHOSPHERE`), cache metrics, and solve timings (`OutflowRegions.formatDebugSummary`). |
| `/outflow region lakes` | `RegionDiagnosticCommand` | — | Lists all lakes in the current `MacroRegion` with `(startX, waterLevel, startZ)`, archetype, `CryoRegime`, depth, approximate area, and ice-shove height (`shove~Nb`). |
| `/outflow region portals` | `RegionDiagnosticCommand` | — | Lists all deterministic `BoundaryPortal` crossings on the edges of the current `MacroRegion` (kind, side, in/out, `surfaceY`, water/ice flux). |
| `/outflow region clear` | `RegionDiagnosticCommand` | — | Calls `OutflowRegions.clearAllCaches()`, invalidating all mod caches. |
| `/outflow glacier` | `GlacierDiagnosticCommand` | — | Inspects the current `SiaGlacierField` (ice/firn/tongue/calving/moraine/impounded cell counts, max thickness, peak coordinates, per-stage timings, `SiaTerrainTileCache` hit rate, 3D glacial hydrology, and ice-shoves). |
| `/outflow glacier scale <multiplier>` | `GlacierDiagnosticCommand` | `float` in `[0.25 .. 3.0]` | Updates `BasinGlacierSystem.wallHeightScale` (glacier thickness & ice-shove height multiplier) at runtime and clears caches. |
| `/outflow river` | `RiverDiagnosticCommand` | — | Inspects regional rivers, outflow rivers, coastal meanders (`Y=63/64 → ocean Y=62`), estuaries, and glacial conduits in the current `MacroRegion`. |
| `/outflow river on\|off\|toggle` | `RiverDiagnosticCommand` | — | Toggles `RegionProfile.ENABLE_RIVERS` (default `false`) and clears all caches. |
| `/outflow config [reload\|preset <mode>]` | `ConfigDiagnosticCommand` | optional subcommand | Inspects active config preset/paths (incl. `glacierWorld`), reloads `config/outflow/*.json` from disk, or switches scale preset (`auto` \| `vanilla` \| `medium` \| `large` \| `mega`). |

---

## 10. Complete Source & Resource Map

### Package Summary (`169` Java files · `40,912` total lines)

| Package | Files | Total Lines | Max Lines | Role |
| --- | ---: | ---: | ---: | --- |
| `com.k8bus.outflow` (root) | 1 | 142 | 142 | Mod entrypoint & Fabric registrations (`Outflow`) |
| `com.k8bus.outflow.config` | 8 | 854 | 266 | JSON config files, validation & `AUTO`/`VANILLA`/`MEGA` preset auto-detection |
| `com.k8bus.outflow.mixin` | 6 | 289 | 115 | Server/common Mixins (`SteepSlope`, `Structure`, `StructureCheck`, `JigsawPlacer`, accessors) |
| `com.k8bus.outflow.worldgen.util` | 7 | 902 | 295 | Shared primitive heaps, hash map, math/hashes/fBm, fast chunk-column helpers, parallel row executor |
| `com.k8bus.outflow.worldgen.region` | 24 | 4,758 | 445 | 4-tier region hierarchy (`Peta`/`Mega`/`Macro`/`Nano`), portals, solvers, rasterizer & `/outflow` commands |
| `com.k8bus.outflow.worldgen.lake` | 18 | 4,263 | 561 | Priority-Flood lake discovery, cave sealing, height tile cache, archetypes, themes & `AlpineTarnFeature` |
| `com.k8bus.outflow.worldgen.structure` | 5 | 1,161 | 328 | `LakeStructureGuard` flood/glacier checks & spiral relocation |
| `com.k8bus.outflow.worldgen.feature` | 4 | 685 | 367 | `FastHeightSampler`, `CliffFaceFeature`/`CliffFacePhase`, `IceFloeFeature` |
| `com.k8bus.outflow.worldgen.feature.icefloe` | 4 | 1,210 | 529 | Non-periodic multi-scale Voronoi ice floes (`FloePlateSample`, sampler, block placer, chunk phase) |
| `com.k8bus.outflow.worldgen.river.geometry` | 8 | 1,290 | 367 | Polylines, splines, meanders, terrain fitting, profile recession, noise & bed palette |
| `com.k8bus.outflow.worldgen.river.algebra` | 12 | 2,875 | 633 | Drainage network solver, FastScape, hydraulic geometry, 3D valley routing, meanders & lake spillover |
| `com.k8bus.outflow.worldgen.river.regional` | 6 | 1,846 | 613 | Regional rivers & coastal meanders (builder, finalizer, Open-Sky carver, column writer, façade) |
| `com.k8bus.outflow.worldgen.river.outflow` | 7 | 1,932 | 555 | Bounded Dijkstra lake outflow rivers, waterfalls & plunge pools |
| `com.k8bus.outflow.worldgen.glacier.sia` | 27 | 10,301 | 1,058 | 2D SIA solver, cross-Macro stitcher, plateaus, 3D calving cliffs, crevasses/canyons, ice/snow smoothers |
| `com.k8bus.outflow.worldgen.glacier.hydrology` | 12 | 2,997 | 537 | 3D glacial hydrology (Shreve potential, GlaDS subglacial iterator, 3D splines, conduit carver) |
| `com.k8bus.outflow.worldgen.glacier.basin` | 14 | 4,393 | 604 | `CryoRegime`, basin glacier plans, shoreline ice-shoves, valley spines & standalone valley glaciers |
| `src/client/java/...` | 6 | 1,014 | 873 | `OutflowClient`, `OutflowDataGenerator`, `OutflowConfigScreen`, Mod Menu integration, HUD loading overlay |

---

### Detailed Class Inventory (`src/main/java/com/k8bus/outflow/`)

#### Root, Config & Mixins
- `Outflow.java` — `ModInitializer`: loads `OutflowConfig`, registers feature codecs, `BiomeModifications`, mountain `spring_water` removal, and `/outflow` commands (`tarn_marker` / `alpine_tarn` POI removed in `0.1.2`).
- `config/` (`8` files) — `OutflowConfig.java`, `MegaPresetDetector.java`, `MainConfig.java`, `GlacierConfig.java` (incl. `glacierWorldEnabled`, `moulinsEnabled`), `RiverConfig.java`, `LakeConfig.java`, `FeatureConfig.java`, `ScalePreset.java` (`AUTO`, `VANILLA`, `MEDIUM`, `LARGE`, `MEGA`).
- `compat/` & `compat/dh/` (`3` files) — `OutflowLodHelper.java` (shared LOD glacier/lake material & temperature helpers, incl. `glacierWorldEnabled`), `OutflowOverworldTracker.java`, and `dh/DhOutflowSurfaceBridge.java` (Distant Horizons `3.4.1-26.3` surface integration).
- `mixin/BiomeMixin.java` — When `glacierWorldEnabled` is active, forces `warmEnoughToRain → false` and `getPrecipitationAt → SNOW` across all Overworld biomes.
- `mixin/SteepSlopeMixin.java` & `mixin/LazyXZConditionAccessor.java` — Gradient-based steep-slope condition (`>= 4`) during `SURFACE`.
- `mixin/StructureMixin.java`, `mixin/StructureCheckMixin.java`, `mixin/JigsawPlacerMixin.java` — Injection hooks into `Structure`, `StructureCheck`, and `JigsawPlacement$Placer` for `LakeStructureGuard`.
- `mixin/SnowAndFreezeFeatureMixin.java` — Guards vanilla `SnowAndFreezeFeature` against cross-chunk Voronoi biome bleeding on lake/lagoon water (bypassed for freezes in `glacierWorldEnabled`), preserves multi-layer snow (`LAYERS > 1`), and keeps bare `SNOW_BLOCK` (`layers = 0`) steps uncovered.
- `mixin/ExampleMixin.java` — Template Fabric mixin stub.

#### `worldgen/util/` (`7` files)
- `MinDoubleHeap.java` (`78`), `MinFloatHeap.java` (`74`), `MinLongHeap.java` (`65`) — Primitive zero-boxing binary min-heaps shared across Dijkstra, Priority-Flood, and glacial hydrology solvers.
- `LongIntMap.java` (`91`) — Open-addressing primitive `long → int` hash map.
- `WorldgenMath.java` (`179`) — SplitMix64 `mix64`, deterministic coordinate hashes, clamp/lerp/smoothstep helpers, and non-periodic `fbm2D` / `valueNoise2D`.
- `ChunkColumnUtil.java` (`295`) — Direct `LevelChunkSection` fast block reads/writes, `POWDER_SNOW`-aware substrate checks, and upward biome column painting (`setBiomeColumnUpwardsFast`).
- `ParallelRowExecutor.java` (`120`) — Shared `Outflow-Terrain-*` daemon thread pool with caller-runs work-stealing (`runParallelRows`).

#### `worldgen/region/` (`24` files)
- `RegionProfile.java` (`312`) — `VANILLA` / `LITHOSPHERE` scale presets, auto-detection, global `ENABLE_RIVERS` flag.
- `RegionPos.java` (`163`) — 4-tier coordinate helpers and `RegionContext`.
- `OutflowRegions.java` (`162`) — Unified region query façade, debug formatter, and `clearAllCaches()`.
- `BoundaryPortal.java` (`90`) & `BoundaryPortalMatcher.java` (`82`) — Deterministic edge portals & algebraic reach matching.
- `PetaRegion.java` (`186`), `PetaRegionSolver.java` (`362`), `PetaPortalExtractor.java` (`250`) — Level 0 continental 2D router (`32k`/`65k`), parallel `2×2` min-pooling, `Mega↔Mega` portals.
- `MegaRegion.java` (`271`), `MegaRegionSolver.java` (`445`), `MegaPortalExtractor.java` (`223`) — Level 1 watershed router (`4k`/`8k`), parallel prelim/biome pass, Barnes Priority-Flood, D8 accumulation, ice-push vectors, `Macro↔Macro` portals.
- `MacroRegion.java` (`194`), `MacroRegionBuilder.java` (`438`), `MacroGlacierStyle.java` (`15`), `MacroRiverCorridor.java` (`61`), `MacroGlacierZone.java` (`69`), `NanoBucket.java` (`59`) — Level 2 valley solver (`512`/`1024`) and spatial bucketing.
- `NanoRegion.java` (`295`), `NanoRegionRasterizer.java` (`417`) — Level 3 `64×64` column tiles (4,096 columns), 9 `FLAG_*` bitmasks, `EMPTY` singleton.
- `OutflowRegionCommand.java` (`71`), `RegionDiagnosticCommand.java` (`117`), `GlacierDiagnosticCommand.java` (`194`), `RiverDiagnosticCommand.java` (`165`), `ConfigDiagnosticCommand.java` (`105`) — Modular `/outflow` command tree.

#### `worldgen/lake/` (`18` files)
- `AlpineTarnFeature.java` (`315`) — Thin 5-stage `LOCAL_MODIFICATIONS` chunk orchestrator.
- `BasinProfile.java` (`137`) & `BasinProfileResolver.java` (`24`) — Vanilla/Lithosphere basin profiles & seed-cached detection.
- `BiomeLakeArchetype.java` (`193`) & `LakeBedTheme.java` (`89`) — 6 ecological archetypes and 13 bed material themes.
- `LakeBasinData.java` (`494`) & `ResolvedGridWaterworks.java` (`21`) — Lake basin data model, AABB/flood queries, priority comparison.
- `LakeHeightTileCache.java` (`268`), `LakeHeightCache.java` (`154`) & `LakeFloodWorkspace.java` (`84`) — Parallel `32×32`-cell height tile cache, open-addressing cell height cache (reusing `SiaTerrainTileCache`), and reusable Priority-Flood workspace.
- `LakeCandidateScanner.java` (`114`), `LakeBasinDiscovery.java` (`528`), `LakeRimValidator.java` (`91`), `LakeSpillPointFinder.java` (`138`), `LakeCaveShellSealer.java` (`449`) — Parallel `66×66` scan, Priority-Flood basin discovery, 3D cave-free rim check, cave shell sealing, spillover anchor extraction.
- `LakeBedPalette.java` & `LakeChunkPlacer.java` — Lake-bed theming (multi-block downward bed painting on steep drops), cave floor sealing, aquatic flora, biome painting, and `glacierWorldEnabled` freeze override.
- `LakeWaterworksCache.java` (`290`) — `RAW_GRID_CACHE`, `RESOLVED_GRID_CACHE`, parallel `3×3` neighbor grid solve & deduplication, loading-screen progress counters.

#### `worldgen/structure/` (`5` files)
- `LakeStructureGuard.java` (`279`) — Thin public façade invoked by structure mixins.
- `StructureGuardContext.java` (`328`) — Thread-local context stacks, protection whitelist/blacklist, constants & diagnostics.
- `StructureFloodChecker.java` (`217`) — Lake and river flood intersection checks.
- `StructureGlacierChecker.java` (`85`) — SIA glacier thickness checks for starts and pieces.
- `StructureGlacierRelocator.java` (`252`) — Deterministic spiral glacier relocation (`r <= 5` ch., `SAFE_STRUCTURE_REF_MARGIN_CHUNKS = 7`) and terrain flatness test.

#### `worldgen/feature/` & `worldgen/feature/icefloe/` (`8` files)
- `FastHeightSampler.java` (`367`) — Zero-allocation `ThreadLocal` 2D/3D `DensitySampler.Bound` height prober with `WeakReference<RandomState>`.
- `CliffFaceFeature.java` (`43`) & `CliffFacePhase.java` (`226`) — Strips up to 8 b of soft topsoil on steep slopes (`dx2^2 + dz2^2 >= 16`), excluding badlands & glacier ice.
- `IceFloeFeature.java` (`49`) — `TOP_LAYER_MODIFICATION` feature triggering `IceFloePhase.apply` and `SiaGlacierField.smoothGlacierSnowInChunk`.
- `icefloe/FloePlateSample.java` (`27`), `icefloe/IceFloeVoronoiSampler.java` (`192`), `icefloe/IceFloeBlockPlacer.java` (`529`), `icefloe/IceFloePhase.java` (`462`) — Non-periodic 3-scale Voronoi ice floes (`18.0`/`10.5`/`6.4` b), per-block SIA glacier lagoon blending vs. frozen lake sheets & winddrifts, river ice pans, and shore blending.

#### `worldgen/river/geometry/` (`8` files)
- `ResampledCurve.java` (`33`), `PolylineSimplifier.java` (`168`), `SplineResampler.java` (`213`), `MeanderDisplacement.java` (`126`), `PolylineTerrainFitter.java` (`367`), `WaterProfileRecessor.java` (`122`), `RiverChannelNoise.java` (`61`), `RiverbedMaterialPalette.java` (`200`).

#### `worldgen/river/algebra/` (`12` files)
- `DrainageSinkType.java` (`36`), `SolvedDrainageNetwork.java` (`89`), `AlgebraicReach.java` (`80`), `SubdividedCurve.java` (`17`), `DrainageGridSampler.java` (`160`), `DrainageNetworkSolver.java` (`364`), `FastScapeProfileEvolver.java` (`210`), `HydraulicGeometry.java` (`98`), `ReachDecompositionEngine.java` (`300`), `ValleyPathRouter.java` (`633`), `MeanderEvolutionEngine.java` (`369`), `LakeSpilloverRouter.java` (`513`).

#### `worldgen/river/regional/` (`6` files)
- `RegionalRiverSystem.java` (`210`), `RegionalRiver.java` (`196`), `RegionalRiverBuilder.java` (`258`), `RegionalRiverFinalizer.java` (`295`), `RegionalRiverCarver.java` (`613`), `RegionalRiverColumnWriter.java` (`274`).

#### `worldgen/river/outflow/` (`7` files)
- `OutflowRiverSystem.java` (`139`), `OutflowRiverData.java` (`163`), `PlungePool.java` (`26`), `OutflowRiverPathfinder.java` (`555`), `OutflowRiverBuilder.java` (`287`), `OutflowRiverCarver.java` (`425`), `OutflowRiverColumnWriter.java` (`337`).

#### `worldgen/glacier/sia/`
- `SiaGlacierField.java` — Public façade, `RAW_CACHE`/`CACHE`, column/box queries, chunk placement & post-smoothing entry points.
- `SiaBoundaryStitcher.java` — Border-invariant cross-`MacroRegion` stitching (`BLEND_CELLS = 4`).
- `SiaGlacierConfig.java`, `SiaTerrainTileCache.java` (incl. `FLAG_STONY_PEAK` & `glacierWorldEnabled`), `SiaGridHelpers.java`, `SiaColumnSample.java`, `SiaBlockPalette.java`, `SiaStructureProtection.java`.
- `SiaGlacierSolver.java`, `SiaMassBalanceModel.java` (incl. `STONY_PEAKS` pocket glaciers), `SiaDiffusionSolver.java`, `SiaSurfaceSmoother.java`, `SiaGlacialImpoundSolver.java`, `SiaCalvingEngine.java`, `SiaCollisionAnalyzer.java`, `SiaMorphologyBuilder.java`.
- `SiaBicubicSampler.java`, `SiaColumnEvaluator.java`, `SiaCliffColumnEvaluator.java`, `SiaCliffProfile3D.java`, `SiaProglacialEvaluator.java`, `SiaIcebergSampler.java`, `SiaChunkPlacer.java`.
- `SiaMoulinCarver.java` & `SiaMoulinChuteCarver.java` — Deterministic `6×6`-chunk sector moulins probing open subglacial caves and carving spiral ice shafts without crossing chunk borders.
- `SiaTreeRemover.java`, `SiaIceLayerPostSmoother.java`, `SiaSnowSurfaceGrid.java`, `SiaSnowPostSmoother.java` (5-pass smoothing, uniform `0..7` 1/8-block slope buckets on `SNOW_BLOCK`).
- `SiaSnowCornicePlacer.java` — Stage 3 wind-blown `SNOW_BLOCK` cornices integrated with `SiaSnowPostSmoother`'s smoothed `h[]` heightfield on full calving cliffs over lakes & plateaus (excluded in a `5×5` neighborhood around crevasses, enclosed pits/moulins, and isolated diagonal corners).
- `SiaWinterCanopyAndDriftPlacer.java` — Stage 4 pure-physics wind-driven snow pass (no `structureBoxes` filter; runs after `SURFACE_STRUCTURES` and `VEGETAL_DECORATION`): multi-tier alpine canopy caps (`SNOW[1..7]`, `SNOW_BLOCK` deep inside wide dense crowns, `±4` cross-chunk `ensureCanWrite` margin for overhanging branches), sky-exposed roof/ruin drifts (`SNOW[1..7]`), leeward snowdrift banks around trunks and any real 3+-block walls (up to `1 SNOW_BLOCK + SNOW[5]`), and exterior wall-trench/eave filling.

#### `worldgen/glacier/hydrology/` (`12` files)
- `GlacialHydrologySystem.java` (`99`), `GlacialHydrologyData.java` (`54`), `GlacialConduit.java` (`109`), `GlacialConduitKind.java` (`15`), `GlacialPhysicsConstants.java` (`50`), `GlacialPotentialDagSolver.java` (`310`), `GlacialBasinRouter.java` (`397`), `SubglacialGlaDSIterator.java` (`224`), `GlacialGlaDSSolver.java` (`537`), `GlacialConduitSpline3D.java` (`222`), `GlacialConduitBuilder.java` (`449`), `GlacialConduitCarver.java` (`531`).

#### `worldgen/glacier/basin/` (`14` files)
- `BasinGlacierSystem.java` (`256`), `CryoRegime.java` (`112`), `CryoRegimeClassifier.java` (`191`), `BasinGlacierPlan.java` (`276`), `BasinGlacierColumnSample.java` (`77`), `ValleySpine.java` (`146`), `ValleySpineTracer.java` (`564`), `ValleyGlacierFieldBuilder.java` (`604`), `StandaloneGlacierDiscovery.java` (`366`), `BasinGlacierPlanBuilder.java` (`522`), `GlacialIcebergSampler.java` (`214`), `BasinGlacierColumnEvaluator.java` (`514`), `BasinGlacierBlockPalette.java` (`242`), `BasinGlacierPlacer.java` (`362`).

### `src/client/` & Resources (`src/main/resources/`)

| Path | Role |
| --- | --- |
| `src/client/java/.../client/OutflowClient.java` (`15`) & `OutflowDataGenerator.java` (`19`) | Client initializer and Fabric datagen entrypoint. |
| `src/client/java/.../client/gui/OutflowConfigScreen.java` (`873`) & `compat/OutflowModMenuIntegration.java` (`17`) | Optional Mod Menu tabbed configuration screen using vanilla widgets. |
| `src/client/java/.../mixin/LevelLoadingScreenMixin.java` (`68`) | `Calculating waterworks` & icy-blue `Calculating GlacierWorks` progress overlay on `LevelLoadingScreen`. |
| `src/client/java/.../client/mixin/ExampleClientMixin.java` (`22`) | Template client mixin stub (`outflow.client.mixins.json`). |
| `data/outflow/worldgen/feature/{alpine_tarn_lake,cliff_face,ice_floe}.json` | Configured feature definitions. |
| `data/outflow/worldgen/placed_feature/{alpine_tarn_lake,cliff_face,ice_floe}.json` | Placed feature definitions. |
| `data/outflow/worldgen/biome/alpine_tarn.json` | `outflow:alpine_tarn` biome definition. |
| `fabric.mod.json`, `outflow.mixins.json`, `outflow.accesswidener` | Fabric mod metadata, mixin registry (Java 25), and access widener. |
