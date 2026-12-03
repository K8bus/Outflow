# Outflow — Technical Architecture & Internals

> **Mod Version:** `0.0.1-Beta.9.1` (`mod_id = outflow`)  
> **Target Platform:** Minecraft `26.3` · Fabric Loader `>=0.20.1` · Fabric API `0.166.2+26.3` · Java `25`  
> **Scaling & Concurrency:** Automatic **Vanilla** vs **Lithosphere** detection · Full **C2ME** parallel worldgen support (lock-free cross-region solving, single-flight `CompletableFuture` deduplication, shared tile caching)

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
   - [`SiaTerrainTileCache` — Shared Terrain Tiles & Worker Pool](#42-siaterraintilecache--shared-terrain-tiles--worker-pool)
   - [Complete Cache Inventory](#43-complete-cache-inventory)
5. [Hydrological Systems](#5-hydrological-systems)
   - [Priority-Flood Lakes (`AlpineTarnFeature`)](#51-priority-flood-lakes-alpinetarnfeature)
   - [Ecological Archetypes (`BiomeLakeArchetype`) & 13 Bed Themes (`LakeBedTheme`)](#52-ecological-archetypes-biomelakearchetype--13-bed-themes-lakebedtheme)
   - [Lake Outflow Rivers (`OutflowRiverSystem`)](#53-lake-outflow-rivers-outflowriversystem)
   - [Regional Rivers & Coastal Meanders (`RegionalRiverSystem`)](#54-regional-rivers--coastal-meanders-regionalriversystem)
6. [Cryological Systems & Glaciers](#6-cryological-systems--glaciers)
   - [2D Shallow Ice Approximation Solver (`SiaGlacierField`)](#61-2d-shallow-ice-approximation-solver-siaglacierfield)
   - [Ice-Dammed Lakes, Calving Cliffs, Underwater Keels & Proglacial Zones](#62-ice-dammed-lakes-calving-cliffs-underwater-keels--proglacial-zones)
   - [Two-Layer Glacier Architecture (Ice vs Snow) & Isolated Smoothing](#63-two-layer-glacier-architecture-ice-vs-snow--isolated-smoothing)
   - [3D Glacial Hydrology (`GlacialHydrologySystem`)](#64-3d-glacial-hydrology-glacialhydrologysystem)
   - [Shoreline Ice-Shoves & Basin Walls (`BasinGlacierSystem`)](#65-shoreline-ice-shoves--basin-walls-basinglaciersystem)
7. [Global Overworld Snow Layer Smoothing](#7-global-overworld-snow-layer-smoothing)
   - [Borderless `16×16` Chunk Continuity (`22×22` Window & Analytic Halo)](#71-borderless-16×16-chunk-continuity-22×22-window--analytic-halo)
   - [Stage 1: Pure Ice Layer Smoothing (`smoothGlacierIceLayerInChunk`)](#72-stage-1-pure-ice-layer-smoothing-smoothglaciericelayerinchunk)
   - [Stage 2: Snow Smoothing Across Glaciers, Slopes, Plains & Taiga](#73-stage-2-snow-smoothing-across-glaciers-slopes-plains--taiga)
   - [Minecraft 26.3 Compatibility (`isSoilOrGrass` & `BlockStateProperties.SNOWY`)](#74-minecraft-263-compatibility-issoilorgrass--blockstatepropertiessnowy)
8. [Ice Floes, Rock Cliffs, Structure Guard & Loading HUD](#8-ice-floes-rock-cliffs-structure-guard--loading-hud)
   - [Multi-Scale Voronoi Ice Floes (`IceFloePhase`)](#81-multi-scale-voronoi-ice-floes-icefloephase)
   - [Exposed Rock Cliffs (`CliffFacePhase` & `SteepSlopeMixin`)](#82-exposed-rock-cliffs-clifffacephase--steepslopemixin)
   - [Structure Protection & Relocation (`LakeStructureGuard` + 3 Mixins)](#83-structure-protection--relocation-lakestructureguard--3-mixins)
   - [World Loading Screen Overlay (`LevelLoadingScreenMixin`)](#84-world-loading-screen-overlay-levelloadingscreenmixin)
9. [Diagnostic & Tuning Commands (`/outflow`)](#9-diagnostic--tuning-commands-outflow)
10. [Complete Source & Resource Map](#10-complete-source--resource-map)

---

## 1. Design Principles & Core Pillars

Outflow solves a fundamental limitation of Minecraft's chunk-based world generator: an isolated `16×16` chunk cannot see surrounding valleys, mountain ranges, or continental drainage divides. The mod introduces a **100% deterministic, multi-scale physical simulation** computed purely from noise density functions (`NoiseRouter`), biome resolvers (`BiomeResolver`), and the world seed — without loading neighboring chunk blocks.

This architecture enables four core properties:
1. **Early availability during `STRUCTURE_STARTS` and `/locate`:** structures can query the exact same cached `MacroRegion` lakes, rivers, and SIA glaciers before any chunk blocks are placed.
2. **Deadlock-free parallelism under C2ME:** parent tiers (`PetaRegion`, `MegaRegion`) pre-compute deterministic edge portals so sibling `MacroRegion` instances solve completely independently with zero cyclic dependencies.
3. **Physical coupling across subsystems:** SIA glaciers naturally dam valleys and raise lake water levels, regional rivers yield to glaciers (handing drainage over to 3D `GlacialHydrologySystem`), and multi-scale Voronoi floe plates (`IceFloePhase.sampleFloePlate`) are shared seamlessly between frozen lakes and shoreline ice-shoves.
4. **Two-layer geometric purity:** glacier ice cores (`BLUE_ICE` / `PACKED_ICE` / `ICE`) and snow caps (`SNOW_BLOCK` / `POWDER_SNOW` / `SNOW`) are smoothed in strictly isolated stages, and blocky vanilla snow across the entire Overworld is upgraded into smooth slope ramps, wind-blown drifts on plains/clearings, and realistic under-canopy snow in taigas and groves.

---

## 2. Mod Initialization & Chunk Generation Pipeline

`Outflow.onInitialize()` registers:
1. **Block `outflow:tarn_marker`** — a replaceable, non-colliding, non-occluding marker block (`replaceable().noCollision().noOcclusion()`) placed inside lake basins and bound to **POI `outflow:alpine_tarn`** (`maxTickets = 0`, `validRange = 1`), tagged under `#minecraft:islake`.
2. **3 feature type codecs (`BuiltInRegistries.FEATURE_TYPE`)**:
   - `outflow:alpine_tarn_lake` → `AlpineTarnFeature.CODEC`
   - `outflow:cliff_face` → `CliffFaceFeature.CODEC`
   - `outflow:ice_floe` → `IceFloeFeature.CODEC`
3. **Overworld biome modifications (`Fabric BiomeModifications`)**:
   - `GenerationStep.Decoration.LOCAL_MODIFICATIONS`: attaches `ALPINE_TARN_PLACED`, followed immediately by `CLIFF_FACE_PLACED` (`BiomeSelectors.foundInOverworld()`).
   - `GenerationStep.Decoration.TOP_LAYER_MODIFICATION`: attaches `ICE_FLOE_PLACED` (executes **after** vanilla `freeze_top_layer`).
   - `ModificationPhase.REPLACEMENTS`: removes vanilla `minecraft:spring_water` from `FLUID_SPRINGS` in `#minecraft:is_mountain` biomes so random wall springs do not disrupt alpine hydrology.
4. **Command tree `/outflow`** via `OutflowRegionCommand.register()`.

### Chunk Generation Execution Order

```mermaid
flowchart TD
    P0["Stage 0: STRUCTURE_STARTS / StructureCheck / /locate"] --> M_STR["StructureMixin + StructureCheckMixin + JigsawPlacerMixin"]
    M_STR --> GUARD["LakeStructureGuard\n• rejects starts flooded by lakes/rivers\n• spirally relocates starts off glaciers (radius <= 5 ch., margin <= 7 ch.)\n• blocks Jigsaw child pieces entering water or ice >= 1.5 b\n• validates final StructureStart (ice >= 2.5 b or water)"]
    GUARD --> P1["Stage 1: SURFACE (material rules)"]
    P1 --> M_STEEP["SteepSlopeMixin + LazyXZConditionAccessor\nOverwrites SteepCondition$1.compute():\n|surfaceGradientX| >= 4 || |surfaceGradientZ| >= 4"]
    M_STEEP --> P2["Stage 2: LOCAL_MODIFICATIONS"]
    P2 --> F_TARN["Feature 1: AlpineTarnFeature (5-stage chunk orchestrator)"]
    F_TARN --> T1["2.1 Priority-Flood lakes + associated GLACIAL_WALL / ICE_SHOVE_PLAINS"]
    T1 --> T2["2.2 Standalone valley glaciers (BasinGlacierSystem)"]
    T2 --> T3["2.3 Unified SIA glacier field + 3D glacial hydrology"]
    T3 --> T4["2.4 Dijkstra lake outflow rivers (when ENABLE_OUTFLOW_RIVERS && ENABLE_RIVERS)"]
    T4 --> T5["2.5 Regional rivers & coastal meanders (when ENABLE_RIVERS = true)"]
    T5 --> F_CLIFF["Feature 2: CliffFaceFeature -> CliffFacePhase\nStrips up to 8 b of soft topsoil on slopes dx2^2 + dz2^2 >= 16\n(excludes badlands & glacier ice)"]
    F_CLIFF --> P3["Stage 3: FLUID_SPRINGS & VEGETAL_DECORATION\n(spring_water removed in mountains; trees & flora generate)"]
    P3 --> P4["Stage 4: TOP_LAYER_MODIFICATION (after vanilla freeze_top_layer)"]
    P4 --> F_FLOE["Feature 3: IceFloeFeature"]
    F_FLOE --> FL1["4.1 IceFloePhase.apply(): multi-scale Voronoi floes (16.5 / 9.0 / 5.4 b)"]
    FL1 --> FL2["4.2 SiaGlacierField.smoothGlacierSnowInChunk():\n• strips stray trees on glacier ice\n• Stage 1: pure ice smoothing + cliff crown rounding\n• Stage 2: snow smoothing (glaciers + slopes + plains + taiga)"]
```

---

## 3. 4-Tier Spatial Region Hierarchy & Boundary Portals

All region queries flow through the `OutflowRegions` façade and `RegionPos.RegionContext` (which caches the resolved scale profile per world seed). Because every tier dimension is a power of two, all coordinate conversions compile down to bit shifts and bitmasks.

```mermaid
flowchart LR
    P["Level 0: PetaRegion\n32,768 b / 65,536 b\n8x8 Mega · 88x88 grid\n2x2 min-pooling"] -->|"BoundaryPortal\n(Mega <-> Mega)"| M["Level 1: MegaRegion\n4,096 b / 8,192 b\n8x8 Macro · 88x88 grid\nPriority-Flood + D8 + CryoRegime"]
    M -->|"BoundaryPortal\n(Macro <-> Macro)"| MA["Level 2: MacroRegion\n512 b / 1,024 b\nLakes + SIA + 3D Hydro + Rivers\nSpatial Bucketing"]
    MA -->|"NanoBucket"| N["Level 3: NanoRegion\n64 x 64 b (4x4 chunks)\n4,096 columns · bitflags\nshared EMPTY singleton"]
```

### 3.1. Scale Profiles (`RegionProfile`: Vanilla vs Lithosphere)

Profile selection is fully automatic:
- First checks `FabricLoader` for loaded mod IDs `mr_lithosphere` or `lithosphere`.
- Otherwise checks `Registries.DENSITY_FUNCTION` for the Lithosphere datapack key `lithosphere:density/final_density`. The resolved profile is cached per `worldSeed`.

| Parameter | `RegionProfile.VANILLA` | `RegionProfile.LITHOSPHERE` | Purpose |
| --- | --- | --- | --- |
| `petaSize` (`petaShift`) | `32,768` b (`15`) | `65,536` b (`16`) | Continental Peta region side length |
| `petaCellSize` (`petaCellShift`) | `512` b (`9`) | `1,024` b (`10`) | Peta grid stride (`64×64` core) |
| `petaHaloCells` | `12` (±6,144 b) | `12` (±12,288 b) | Halo margin on each side (`88×88` total) |
| `megaSize` (`megaShift`) | `4,096` b (`12`) | `8,192` b (`13`) | Watershed Mega region side length (`8×8` per Peta) |
| `megaCellSize` (`megaCellShift`) | `64` b (`6`) | `128` b (`7`) | Mega grid stride (`64×64` core) |
| `megaHaloCells` | `12` (±768 b) | `12` (±1,536 b) | Halo margin on each side (`88×88` total) |
| `macroSize` (`macroShift`) | `512` b (`9`) | `1,024` b (`10`) | Valley Macro region side length (`8×8` per Mega) |
| `macroCellSize` (`macroCellShift`) | `4` b (`2`) | `8` b (`3`) | 3D lake basin grid stride (`128×128`) |
| `nanoSize` (`nanoShift`) | `64` b (`6`) | `64` b (`6`) | Fixed Nano tile side length (`4×4` chunks) |
| `nanosPerMacroCount` | `64` (`8×8`) | `256` (`16×16`) | Nano buckets per Macro region |
| `minPetaRiverPortalFlux` / `Glacier` | `5.0` / `5.0` | `5.0` / `5.0` | Flux threshold for `Mega↔Mega` portals (1 Peta cell = 64 Mega cells) |
| `minRiverPortalFlux` / `Glacier` | `10.0` / `8.0` | `10.0` / `8.0` | Flux threshold for `Macro↔Macro` portals (Mega cell units) |
| `baseMaxIceWallHeight` | `22.0` b | `32.0` b | Base alpine calving cliff height scale |
| `glacierExtentPad` | `160` b | `256` b | Padding for seamless glacier tongues crossing Macro borders |
| `ENABLE_RIVERS` (global volatile flag) | `false` (default) | `false` (default) | Master switch for `OutflowRiverSystem`, `RegionalRiverSystem`, and 3D `GlacialHydrologySystem` |

### 3.2. Level 0: `PetaRegion` (Continental 2D Router)

- Runs purely in 2D on an `88×88` grid (`64×64` core + `12`-cell halo).
- Applies **`2×2` min-pooling** (4 sub-samples of `FastHeightSampler.samplePrelimHeight`) per cell so narrow mountain passes and ocean straits are never missed despite the `512`/`1024`-block cell stride.
- **Priority-Flood sink seeding:** seeded strictly at true oceans (`CryoRegime.OCEAN_SINK` or `minY <= seaLevel - 3`) and the outer halo rim. Flat coastal lowlands (`Y=63/64`) never prematurely terminate rivers.
- Stores `minPrelimY`, `filledY`, `regime`, `flowTo` (D8 spanning forest), `waterFlux`, and `iceFlux`, emitting immutable `Mega↔Mega` `BoundaryPortal` lists for each of its 64 child `MegaRegion`s. Binary-heap keys are biased by `HEAP_HEIGHT_BIAS = 4096` to stay non-negative.

### 3.3. Level 1: `MegaRegion` (Watersheds, D8 Flow, CryoRegime)

- Inherits continental incoming `BoundaryPortal` flux budgets from its parent `PetaRegion`.
- Samples strictly fast 2D elevation (`samplePrelimHeight`) and biomes (`BiomeResolver`) on an `88×88` grid.
- Executes Barnes's acyclic **Priority-Flood**, computes D8 drainage (`flowTo`), accumulates `waterFlux` and `iceFlux`, computes smoothed unit ice-push vectors (`pushDirX`, `pushDirZ`), and classifies each cell's `CryoRegime`.
- Extracts deterministic `Macro↔Macro` portals indexed by local Macro slot (`0..63`), verifying each crossing's `surfaceY` in 3D.

### 3.4. Level 2: `MacroRegion` (Valleys, 3D Features, `NanoBucket`)

- Uses a lock-free Guava cache (`maximumSize = 512`, `concurrencyLevel = 32`) aligned with `AlpineTarnFeature.RESOLVED_GRID_CACHE` so concurrent C2ME chunk threads can warm the 9 neighboring raw lake grids in parallel using rotated chunk hints.
- Integrates and spatially buckets all 3D features:
  1. Resolved lakes from `AlpineTarnFeature.getResolvedGridWaterworks(...)` (aligned 1:1 with `512×512` / `1024×1024` Macro bounds).
  2. Per-lake `CryoRegime` classification (`lakeRegimes`) and optional `BasinGlacierPlan` (`lakeGlaciers`).
  3. Unified 2D SIA glacier field (`SiaGlacierField`) and its 3D `GlacialHydrologySystem`.
  4. D8 `RiverCorridor` skeletons and 3D-routed `RegionalRiverSystem.RegionalRiver` instances (when `ENABLE_RIVERS = true`).
  5. `GlacierZone` descriptors in 4 morphological styles (`GlacierStyle`: `VALLEY_WALL`, `BASIN_ICE_CAP`, `HANGING_ICEFALL`, `PLAINS_ICE_SHOVE`).
- Buckets overlapping features by AABB into per-tile **`NanoBucket`** records; empty tiles reference the shared `MacroRegion.EMPTY_BUCKET` singleton.

### 3.5. Level 3: `NanoRegion` (`64×64` Tiles & Bitflags)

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

#### `BoundaryPortal`
Stores `PortalKind` (`RIVER` or `GLACIER_FLOW`), `EdgeSide` (`WEST`, `EAST`, `NORTH`, `SOUTH` with `opposite()`), `outgoing`, exact crossing `(blockX, blockZ, surfaceY)`, `waterFlux`, `iceFlux`, unit direction `(flowDirX, flowDirZ)`, and `corridorId`, plus deterministic cross-border geometry estimates:
- Estimated river half-width:
  $$w_{1/2} = \min\!\left(22.0,\; 2.0 + 0.72 \cdot \sqrt{\max(1.0,\; \text{waterFlux})}\right)$$
- Estimated glacier cliff height:
  $$H_{\text{wall}} = 12.0 + \min\!\left(1.0,\; \sqrt{\frac{\max(1.0,\; \text{iceFlux})}{64.0}}\right) \cdot \left(H_{\text{baseMax}} - 12.0\right)$$

#### `CryoRegime.classify(biome, surfaceY, localRelief, seaLevel)`
Exact priority-ordered rules:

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

Vanilla `ChunkGenerator.getBaseHeight(x, z, ...)` allocates an entire `DensityVolume` and full-height `NoiseChunk` for every single probe. `FastHeightSampler` bypasses that overhead completely:
1. Maintains a `ThreadLocal<CachedSampler>` keyed by a **`WeakReference<RandomState>`** (preventing memory leaks across world reloads and holding no strong references to `ChunkGenerator` or `LevelHeightAccessor`).
2. Builds a cached `SamplerContext` (`SamplerContext.builder().enableCaches().build()`) and binds compiled `DensitySampler.Bound` instances directly from `RandomState`:
   - `prelimSampler`: `Aquifer.Config::surfaceLevel` (falling back to `NoiseRouter::chunkSurfaceLevel`) for fast 2D ocean culling and peak ceiling estimates.
   - `finalDensitySampler`: `NoiseRouter::finalDensity` (horizontal cell width `4`, vertical step `8`) for downward probing + binary search with **zero per-query heap allocations**.
3. Automatically falls back to `ChunkGenerator.getBaseHeight` on non-noise generators (e.g., flat worlds).

### 4.2. `SiaTerrainTileCache` — Shared Terrain Tiles & Worker Pool

Because neighboring `MacroRegion` SIA solves require wide halos (`224` b in Vanilla, `288` b in Lithosphere), adjacent regions overlap by 60–75% of their 3D terrain samples. `SiaTerrainTileCache` eliminates this redundant work:
- Partitions the world into fixed **`32×32` SIA-cell tiles (`256×256` blocks at 8-block stride, `1,024` samples/tile)**.
- Each immutable `TerrainTile` packs `short[] height`, `float[] baseTemp`, and `byte[] biomeFlags` with 5 bitflags:
  - `FLAG_COLD_ALPINE = 1` (cold alpine biome capable of snow/glacier accumulation),
  - `FLAG_HAS_PRECIP = 2` (biome receives precipitation),
  - `FLAG_IS_OCEAN = 4` (ocean or beach),
  - `FLAG_ALPINE_MEADOW = 8` (meadow),
  - `FLAG_WARM_HARD = 16` (warm or flat biome hard-blocking accumulation).
- **Cross-system reuse:** `tryGetCachedTileHeights(...)` lets `AlpineTarnFeature` read 3D heights already computed by neighboring SIA fields at zero cost.
- **Deadlock-free worker pool:**
  - `Outflow-Terrain-*` daemon pool sized to `Math.max(2, Math.min(12, availableProcessors - 1))` at `NORM_PRIORITY - 1` priority.
  - `IN_FLIGHT` (`ConcurrentHashMap<TileKey, CompletableFuture<TerrainTile>>`) deduplicates concurrent C2ME requests (eliminating thundering herds).
  - `runParallelRows(rowCount, rowTask)` executes with **caller-runs work-stealing** (the calling thread actively consumes row indices from an atomic cursor), making pool starvation deadlocks impossible even under full C2ME load.

### 4.3. Complete Cache Inventory

All 10 caches below are invalidated atomically by `OutflowRegions.clearAllCaches()` (or `/outflow region clear`):

| Class | Cache Field | Max Entries | Concurrency Strategy | Cached Payload |
| --- | --- | --- | --- | --- |
| `PetaRegion` | `CACHE` | `16` | Guava + `CompletableFuture` single-flight | Continental 2D routers (`32k`/`65k`) |
| `MegaRegion` | `CACHE` | `64` | Guava + `CompletableFuture` single-flight | 2D watersheds, D8 flow, `Macro↔Macro` portals (`4k`/`8k`) |
| `MacroRegion` | `CACHE` | `512` | Guava lock-free (`concurrencyLevel=32`) | Resolved valley regions + `NanoBucket`s |
| `NanoRegion` | `CACHE` | `2,048` | Guava + `CompletableFuture` single-flight | `64×64` column tiles (4,096 columns) |
| `SiaTerrainTileCache` | `CACHE` | `2,048` (~14.5 MB) | Guava + `IN_FLIGHT` `ConcurrentHashMap` | `256×256` b terrain & climate tiles (>130M blocks²) |
| `SiaGlacierField` | `CACHE` | `512` | Guava + `IN_FLIGHT` `ConcurrentHashMap` | Solved 2D SIA fields + 3D glacial hydrology |
| `AlpineTarnFeature` | `RAW_GRID_CACHE` | `1,024` | Guava + `CompletableFuture` single-flight | Raw per-grid basins prior to `3×3` deduplication |
| `AlpineTarnFeature` | `RESOLVED_GRID_CACHE` | `512` | Guava lock-free | Deduplicated lakes & outflow rivers per grid |
| `OutflowRiverSystem` | `RIVER_CACHE` | `4,096` | Guava + `CompletableFuture` single-flight | Optimal Dijkstra outflow river per lake |
| `BasinGlacierSystem` | `PLAN_CACHE` / `RAW_STANDALONE_CACHE` | `1,024` / `1,024` | Guava (`concurrencyLevel=32`) | Ice-shove & standalone valley glacier plans |

---

## 5. Hydrological Systems

### 5.1. Priority-Flood Lakes (`AlpineTarnFeature`)

Lake detection operates on grids aligned 1:1 with `MacroRegion` (`512×512` in Vanilla, `1024×1024` in Lithosphere), deduplicated across `3×3` neighboring grids and governed by a regional budget (`GRID_LAKE_BUDGET = 100`, hard safety cap `maxLakesPerGrid = 8`).

#### Basin Detection Pipeline
1. **Coarse scan & steepest descent:** scans every `scanStepCells` (`8` b Vanilla / `16` b Lithosphere — an identical `66×66` scan grid, parallelized via `SiaTerrainTileCache.runParallelRows`) and descends orthogonally (4-connected, matching Minecraft fluid physics to prevent false diagonal leaks across narrow ridges) up to `maxDescentSteps` (`16` = 64 b Vanilla, `48` = 384 b Lithosphere) to locate local valley floors.
2. **Local-window Priority-Flood:** floods 4-connected cells from the basin floor using a binary min-heap (`HEAP_HEIGHT_BIAS = 1024`) until discovering the natural spillover threshold or hitting `maxBasinCells` / `maxExploreCells` / `flatAbortCells`.
3. **Freeboard & ecological filtering:** lowers the water level by 1 block (`rimHeight <= singleBlockFreeboardMaxRim`) or 2 blocks, clamps depth to `maxLakeDepth`, checks biome thresholds (min/max cells, span, rim height, dry-land spacing `spacingPadCells`, hollow-rim cave allowance `largeBasinMaxHollowRimCells`), and evaluates a deterministic SplitMix64 roll `deterministicBasinRoll(worldSeed, deepestCx, deepestCz)` against `keepChance`.
4. **Chunk placement:**
   - Fills basins with `WATER` (or `ICE` on frozen surfaces) and paints the biome column upward (`setBiomeColumnUpwardsFast`: `FROZEN_OCEAN` / `OCEAN` / `LUKEWARM_OCEAN`, preserving swamp water tint in swamps).
   - Converts lake beds according to `LakeBedTheme` and populates `SEAGRASS` and shallow warm `LILY_PAD`s.
   - **Cave floor sealing:** places a thin 3-block sub-bed seal (`STONE`, `DEEPSLATE` below `Y=0`, `SANDSTONE` in deserts, `TERRACOTTA` in badlands) so underground caves never drain lakes.
   - Places `outflow:tarn_marker` (`outflow:alpine_tarn` POI).

#### `BasinProfile` Comparison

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

### 5.3. Lake Outflow Rivers (`OutflowRiverSystem`)

- Active only when `ENABLE_OUTFLOW_RIVERS && RegionProfile.ENABLE_RIVERS` (`ENABLE_RIVERS` defaults to `false`).
- Runs a bounded 8-connected **Dijkstra** least-cost path search (step costs `1.0` orthogonal, `1.4142` diagonal) from the entire lake rim toward a lower lake or sea level (`SEA_LEVEL_SURFACE = 63`, ocean water block `OCEAN_WATER_Y = 62`).
- Paths requiring deep ridge trenching are rejected (leaving true endorheic alpine bowls enclosed).
- Stores smoothed polylines, water elevation profiles, variable half-widths, waterfall flags, and **`PlungePool`** basins carved at the base of tall waterfalls (lined with cobblestone and mossy cobblestone).

### 5.4. Regional Rivers & Coastal Meanders (`RegionalRiverSystem`)

- Active only when `RegionProfile.ENABLE_RIVERS = true` (capped at `MAX_RIVERS_PER_MACRO = 28`).
- **True 3D valley routing (no mountain tunnels):** refines each coarse `MegaRegion` D8 hop (64/128 b) on an 8-block 3D grid (`FINE_STEP = 8`) with a strict ridge-cut guard (`MAX_VALLEY_CUT = 1`); if no natural pass exists, the corridor cleanly splits instead of tunneling through rock.
- **Open-Sky Carving:** always clears air up to `topWS` and never carves channels under overburden exceeding `MAX_CHANNEL_OVERBURDEN = 6` b above water (smooth bank grading up to `MAX_BANK_OVERBURDEN = 9` b; taller slopes remain intact cliffs).
- **Leopold–Wolman coastal meanders & estuaries:** on flat coastal plains (`Y=63/64 → ocean Y=62`), superimposes multi-harmonic meanders ($\lambda \approx 10 w$) with signed curvature (`curvature > 0` creates inner point bars and outer cutbanks) widening into funnel estuaries meeting `seaLevel - 1 = 62`.
- **Glacier & lake precedence:** yields to `SiaGlacierField` (where 3D `GlacialHydrologySystem` takes over) and higher lakes.

---

## 6. Cryological Systems & Glaciers

### 6.1. 2D Shallow Ice Approximation Solver (`SiaGlacierField`)

Solved per `MacroRegion` on primitive `float[]` grids at **8-block resolution** (`CELL_SHIFT = 3`, `CELL_SIZE = 8`) with a wide halo (`VANILLA_HALO_CELLS = 28` = 224 b; `LITHOSPHERE_HALO_CELLS = 36` = 288 b), adapted from Argudo et al. (2020), van der Veen (2013), and Glen (1955). Uses a deterministic 4,096-entry linear-interpolated `SIN_LUT` (max error `< 3e-7`) for fast trig.

#### Step-by-Step SIA Simulation
1. **Terrain & climate ingestion:** pulls `bed`, `baseTemp`, and biome flags from `SiaTerrainTileCache` and overlays `MacroRegion` lake water surfaces (`lakeW`).
2. **Multi-scale topography & climate analysis:**
   - Small TPI (`TPI_SMALL_RADIUS = 3` = 24 b) detects tight cirques and couloirs.
   - Mid cross-concavity (`TROUGH_MID_RADIUS = 6` = 48 b) detects saddles and side valleys.
   - Large TPI (`7` = 56 b Vanilla / `10` = 80 b Litho) and wide trough (`9` = 72 b / `11` = 88 b) detect firn bowls and main valley confluences.
   - Cold-peak climate blur (`CLIMATE_BLUR`: `56` b Vanilla / `72` b Litho).
3. **Mass balance $M_i$ & viscous creep loop (`28` years Vanilla / `38` years Lithosphere, `SIA_SUBSTEPS = 2` substeps/year):**
   - Above the Equilibrium Line Altitude $Y_{\text{ELA}}$ (modulated by biome temperature and noise, hard-blocked on warm flat plains), snow accumulates — amplified in concave cirques (negative TPI) and via avalanche shedding off steep rock walls.
   - Below $Y_{\text{ELA}}$, exponential ablation melts tongues rapidly before they can invade temperate forests.
   - **Isotropic 8-neighbor SIA diffusion** (diagonal weight `DIAG_WEIGHT = 0.5`) driven by the upper ice surface gradient $S = B + H$:
     $$q_{i \to j} = k \cdot H_i^2 \cdot \max(0,\; S_i - S_j), \qquad k = 0.0062$$
     mass-conserving with strict **CFL stability clamping** (`CFL_MAX_OUT_FRAC = 0.30` max outflow per step) and sparse active-row bounds.
4. **Confluence bridging, relaxation & moraine advection:**
   - `CONFLUENCE_BRIDGE_PASSES = 2` seals thin gaps where tributary glaciers meet.
   - `RELAXATION_ITERATIONS = 10` pure viscous relaxation steps ($M_i = 0$) + 8 isotropic 9-point Laplacian passes (`smoothGlacierSurface`) eliminate pits and sharp cones.
   - `DEBRIS_ADVECTION_STEPS = 18` advects rock debris down the surface velocity field to build lateral, medial, and terminal moraines (`moraineLoad`, `snoutMoraine`: gravel, tuff, cobblestone, andesite, coarse dirt).
5. **Connected-component glacier filtering:**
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

*(Note: glacier-on-glacier collision thrust cliffs `ENABLE_GLACIER_COLLISIONS` are implemented but currently set to `false` so converging glacier lobes merge smoothly.)*

6. **Seamless storage:** stores a `coreCells + 1` vertex grid (`storeSide`) plus a 1-cell halo ring (`smoothSurfPad`) for **C¹ Catmull-Rom bicubic interpolation** across `MacroRegion` boundaries.

### 6.2. Ice-Dammed Lakes, Calving Cliffs, Underwater Keels & Proglacial Zones

- **Glacier-dammed lakes (`solveGlacialImpoundedBasins`):** glacier tongues `>= GLACIER_DAM_MIN_THICKNESS = 4.5` b thick with `>= 3.0` b edge clearance above water act as watertight dams, raising existing lakes or impounding new valley lakes (`MIN_NEW_IMPOUND_CELLS = 6`) by up to `22` b (Vanilla) / `32` b (Lithosphere), verified via dual Barnes Priority-Flood passes and 4-block sub-cell rim/cave checks.
- **Calving cliffs & broad crown rounding (`isSheerCliff`, `computeCliffCrownBroadDrop`):** lake-terminating fronts (after pruning thin floating slivers `< POST_CALVING_MIN_CELLS = 10`) form fluted sheer cliffs (`BLUE_ICE` / `PACKED_ICE` / `ICE` diagonal shear strata) with undulating waterlines and **height-proportional broad downward crown rounding**:
  $$\text{broadDrop} = \min(7.0,\; 0.15 \cdot \max(0,\; H_{\text{wall}} - 3.5)) \cdot \text{scaleIn} \cdot \text{alongMod}$$
  extending over an arch width of `5.5..18.5` blocks back from the cliff face with profile $\text{broadDrop} \cdot (1 - d / w)^{2.20}$.
- **~45° underwater blue-ice keel (`computeUnderwaterKeelBottomY`):** within `distBack <= 44` b behind the calving front, replaces 90° underwater curtains with an organically ribbed buoyant keel descending into the lake:
  $$\text{keelDepth} = 2.8 + 1.18 \cdot d + 0.018 \cdot d^2 + \text{bellyWave} + \text{keelRib}$$
- **Proglacial lake zone (`proglacialDist`, up to `22` cells = `176` b + `3`-cell pad):** spawns sculpted **icebergs**, smaller **growlers**, and brash slush ahead of calving fronts.
- **Structure tapering & stray tree cleanup:** smoothly tapers glacier thickness within `STRUCTURE_MARGIN_BLOCKS = 16` of surface structures, and strips stray trees (e.g., `GROVE` spruces leaking across chunk/Voronoi borders in `VEGETAL_DECORATION`) via `removeTreesOnGlacierInChunk` (preserving trees rooted on closer adjacent land via `hasCloserLandTrunk`).

### 6.3. Two-Layer Glacier Architecture (Ice vs Snow) & Isolated Smoothing

Every glacier column explicitly separates two structural layers:
- **Ice Core (`iceCoreTopY`):** strictly `BLUE_ICE`, `PACKED_ICE`, `ICE`.
- **Snow Cap (`hasSnowLayer`):** placed above the ice core wherever `snowCover >= SNOW_LAYER_MIN_COVER = 0.18` (reaching full `2–3` blocks of `SNOW_BLOCK` + `1..7` layers by `SNOW_LAYER_FULL_COVER = 0.45`), suppressed on crevasses (`isCrevasse`), moraine streaks (`isMoraineStreak`), melt channels (`isMeltChannel`), icefalls (`isIcefall`), and sheer thrust cliffs (`isThrustCliff`).
- Multi-scale surface swells and transverse ogive waves (`hRender >= 2.4`) are computed identically for both ice and snow so they flex together seamlessly.
- During `TOP_LAYER_MODIFICATION`, the two layers are smoothed in **strictly isolated stages** (detailed in [Section 7](#7-global-overworld-snow-layer-smoothing)).

### 6.4. 3D Glacial Hydrology (`GlacialHydrologySystem`)

Solved directly on the 8-block `SiaGlacierField` grid (`solveOnSiaGrid`), emitting immutable 3D `GlacialConduit` polylines (`nodeX/Y/Z`, `radius`, `archHeight`, `isMoulin`, outlet portal `outletX/Y/Z`). Gated by `RegionProfile.ENABLE_RIVERS`.

| Domain (`ConduitKind`) | Physical Law / Condition | Carved Geometry & Blocks |
| --- | --- | --- |
| `SUPRAGLACIAL` | Surface ablation runoff along $S = B + H$ | Shallow blue-ice surface streams draining into vertical **moulin** shafts (`isMoulin = true`) or over cliff faces. |
| `ENGLACIAL` | True 3D internal ice tunnel: $B + 2.5 < y < B + H - 2.5$ | Enclosed water-and-air tubes with solid ice both above the arch and below the floor, linking moulins to basal conduits or cliff outlets. |
| `SUBGLACIAL` | **Shreve hydraulic potential:** $$\Phi = B + \frac{\rho_i}{\rho_w} \cdot f \cdot H = B + 0.917 \cdot 0.72 \cdot H$$ | Arched basal R-channels along the ice–bedrock interface (gravel, cobble, clay floor) capable of flowing slightly upslope under overburden pressure, exiting through a vaulted **ice gate** (`FLAG_ICE_PORTAL`). |
| `PROGLACIAL_OUTWASH` | Outwash continuation past the terminus | Meltwater channels crossing the proglacial outwash plain into proglacial lakes or regional rivers. |

### 6.5. Shoreline Ice-Shoves & Basin Walls (`BasinGlacierSystem`)

Supports two basin-coupled regimes (`BasinGlacierPlan`) scaled by the runtime multiplier `wallHeightScale` (`0.25..3.0`, controlled via `/outflow glacier scale`):
- **`ICE_SHOVE_PLAINS`:** preserves frozen plains lakes (snowy plains, flat snowy taiga, ice spikes) and piles polygonal ice plates (`IceFloePhase.sampleFloePlate` — zero seam offset against lake floes) **2–6 blocks high** along windward shores, grounded solidly down to shore terrain with `canSupportSnowLayer` protection.
- **`GLACIAL_WALL`:** valley-filling alpine wall glaciers and standalone valley glacier plans.

---

## 7. Global Overworld Snow Layer Smoothing

Invoked by `IceFloeFeature.place(...)` during `TOP_LAYER_MODIFICATION` (immediately after vanilla `freeze_top_layer`) via `SiaGlacierField.smoothGlacierSnowInChunk(...)`. Processes **every** snowy chunk in the Overworld — glaciers, mountain slopes, plains/clearings, and snowy forests — while early-exiting in `O(sections)` via `LevelChunkSection.maybeHas(...)` on snowless chunks.

### 7.1. Borderless `16×16` Chunk Continuity (`22×22` Window & Analytic Halo)

To guarantee zero grid seams across `16×16` chunk borders regardless of C2ME chunk completion order:
1. Both smoothing stages operate on a **`W = 16 + 2·M = 22×22`** grid (`M = 3` border margin matching the 3 smoothing passes).
2. Each pass shrinks its active window `[1..W-2]` → `[2..W-3]` → `[3..W-4]`, so the final `16×16` core depends purely on initial inputs and evaluates identically from both sides of any chunk boundary.
3. For glacier columns in the 3-block neighbor margin (`!inCenter`), heights are sampled directly from the **generation-order-invariant analytic SIA field** (`sample.iceCoreTopY` in Stage 1; `sample.topYFloat` in Stage 2) instead of mutating neighbor blocks.

### 7.2. Stage 1: Pure Ice Layer Smoothing (`smoothGlacierIceLayerInChunk`)

- Runs whenever the chunk contains a glacier body (`anyGlacier = true`).
- Scans down up to 9 blocks through snow (`SNOW` / `SNOW_BLOCK` / `POWDER_SNOW`) to locate the **true pure-ice roof** (`isPureIce`: `BLUE_ICE` / `PACKED_ICE` / `ICE`). Never reads snow elevations or modifies snow tops.
- Builds a forced cliff-rounding mask **`iceCliffEdge`** (`1.0` on `isSheerCliff`, `0.65` on immediate shoulders) and runs 3 passes of pure ice-with-ice smoothing (`centerW = 3.5 - 2.5·ce`, `maxDiff = 2.25` on cliffs or `1.5 + 0.75·ce`), shaped by an exponential curve to avoid secondary staircases on flat shelves.
- Returns `int[256] finalIceTopY`, providing a hard floor invariant for Stage 2.

### 7.3. Stage 2: Snow Smoothing Across Glaciers, Slopes, Plains & Taiga

#### A. SIA Glaciers (`isGlacierCol = true`)
- **Hard layer isolation:** `targetSolidY` is clamped to `>= finalIceTopY + 1`, and pure ice blocks (`isPureIce`) on glaciers are **never** replaced with `SNOW_BLOCK` or shaved down.
- **Seamless snow-to-bare-ice edge alignment (`iceBorderEdge = 1.0`):** glacier snow columns adjacent to bare ice read the bare ice height as a fixed reference with boosted weights (`3.0` orthogonal / `1.4` diagonal) and reduced center weight (`max(1.0, 3.5 - 2.5·ce - 1.7·be)`).
- **Exponential shaping (`glacierExpRef = 0.34`, `glacierExpK = 5.0`):**
  $$g(t) = \frac{e^{5t} - 1}{e^5 - 1}, \qquad t = \min\!\left(1,\; \frac{|\Delta h|}{0.34}\right)$$
  Bypassed completely on sheer cliffs (`ce >= 0.99`) and by `95%` at bare-ice borders (`edgeBypass = max(ce, 0.95·be)`). Adjustment clamp: `lim = 0.625 + max(0.375·ce, 0.25·be)`, quantized to `1/8`-block `SNOW[1..7]` + optional `SNOW_BLOCK`.

#### B. Non-Glacier Overworld (Slopes, Plains, Clearings, Taiga & Groves)
1. **Forest & taiga canopy descent (`underCanopy`):**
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

### 7.4. Minecraft 26.3 Compatibility (`isSoilOrGrass` & `BlockStateProperties.SNOWY`)

- In Minecraft `26.3`, `#minecraft:dirt` was narrowed to `dirt`, `coarse_dirt`, and `rooted_dirt` (excluding `grass_block`, `podzol`, `mycelium`, `moss_block`, `pale_moss_block`, and `mud`).
- `SiaGlacierField.isSoilOrGrass(BlockState)` reunites `BlockTags.DIRT` with all six grass/soil blocks and feeds `isNaturalSnowSlopeBase` (alongside `#base_stone_overworld`, `SNOW_BLOCK`, `POWDER_SNOW`, `CALCITE`, `DRIPSTONE_BLOCK`, `#terracotta`, `GRAVEL`, `SAND`, `RED_SAND`, `SANDSTONE`, `RED_SANDSTONE`, `CLAY`, and `PACKED_MUD`), glacier tree removal, and nunatak sealing.
- Every placed snow layer is verified with `canSupportSnowLayer` (matching `SnowLayerBlock.canSurvive` so layers never pop off on neighbor updates), and underlying `GRASS_BLOCK` / `PODZOL` / `MYCELIUM` blocks automatically receive `BlockStateProperties.SNOWY = true`.

---

## 8. Ice Floes, Rock Cliffs, Structure Guard & Loading HUD

### 8.1. Multi-Scale Voronoi Ice Floes (`IceFloePhase`)

Runs in `TOP_LAYER_MODIFICATION` on chunks containing `Blocks.ICE` (`section.maybeHas(IS_ICE)`).

1. **Two-octave organic domain warping:**
   $$\Delta x = 2.4 \sin(0.044 x + 0.029 z) + 0.9 \cos(0.088 z - 0.039 x)$$
   $$\Delta z = 2.4 \cos(0.042 z - 0.033 x) + 0.9 \sin(0.084 x + 0.045 z)$$
2. **Hierarchical rotated 3-scale Voronoi** (sites jittered in `[0.10..0.90]`, corners rounded via polynomial `smin` across all 8 neighbor bisectors in `3×3`):
   - **Macro (`16.5` b, rotated `37°`):** ~34% remain single large unbroken floes (`13–22` b wide, `sizeClass = 2`).
   - **Medium (`9.0` b, rotated `53°`):** ~34% split into 2–4 medium plates (`7–11` b wide, `sizeClass = 1`) smoothly inset inside the macro boundary (`smin(..., k=2.5)`).
   - **Small (`5.4` b, rotated `23°`):** ~32% shatter into clusters of 5–9 small floes (`3–6` b wide, `sizeClass = 0`).
   - Proportions are biased by a low-frequency `clusterBias` wave (`72%` cell roll + `28%` regional bias).
3. **3D floe construction & snow-layer stability:** flat-topped snow plates (`SNOW_BLOCK` or `SNOW[1..5]`) resting on `BLUE_ICE` (for snow-capped styles `2..5` so `SnowLayerBlock.canSurvive` always holds) or `PACKED_ICE` / `ICE`, separated by 1-block dark `WATER` leads, anchored to shorelines (`SHORE_ANCHOR_RADIUS = 1`) with underwater keels.
4. Exposes zero-allocation `sampleFloePlate(wx, wz, seed, FloePlateSample)` for `BasinGlacierSystem` ice-shoves.

### 8.2. Exposed Rock Cliffs (`CliffFacePhase` & `SteepSlopeMixin`)

- **`SteepSlopeMixin` (`@Mixin` on `SteepCondition$1`, `@Overwrite compute()`):** reads `MaterialRuleContext` via `LazyXZConditionAccessor` and returns `true` whenever `|surfaceGradientX| >= 4 || |surfaceGradientZ| >= 4`.
- **`CliffFacePhase.apply(ChunkAccess)`:**
  - Early-exits if no section contains soft topsoil (`SNOW`, `SNOW_BLOCK`, `DIRT`, `GRASS_BLOCK`, `COARSE_DIRT`, `PODZOL`).
  - Builds a `16×16` solid height grid from `Heightmap.Types.OCEAN_FLOOR` (skipping water, ice, and snow layers).
  - Evaluates the exact integer equivalent of $\sqrt{(\Delta x / s_x)^2 + (\Delta z / s_z)^2} \ge 2.0$: `dx2 * dx2 + dz2 * dz2 >= 16`.
  - Lazily caches 16 biome quarts (`4×4`) to skip `#minecraft:is_badlands`, probes down `STRIP_DEPTH + 2 = 10` b to skip glacier ice (`BLUE_ICE` / `PACKED_ICE` / `ICE`), and otherwise replaces up to `STRIP_DEPTH = 8` b of soft topsoil with `STONE` (`y >= 0`) or `DEEPSLATE` (`y < 0`).

### 8.3. Structure Protection & Relocation (`LakeStructureGuard` + 3 Mixins)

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

- Naturally underwater, subterranean, and non-Overworld structures (`OceanMonumentStructure`, `OceanRuinStructure`, `ShipwreckStructure`, `BuriedTreasureStructure`, `MineshaftStructure`, `StrongholdStructure`, Nether/End structures) are exempted in `shouldProtectStructure`.
- Starts inside lakes/rivers are rejected immediately; starts on glaciers are spirally relocated to the nearest dry, ice-free, flat chunk with a valid biome, or cleanly rejected if none exists within range.

### 8.4. World Loading Screen Overlay (`LevelLoadingScreenMixin`)

Client-side `@Inject(method = "extractRenderState", at = @At("TAIL"))` on `LevelLoadingScreen`: while `AlpineTarnFeature.calculatingWaterworks.get() > 0`, renders a centered status line (`70` px below screen center, color `-11141121`):

```text
Calculating waterworks [<N> tasks]: <currentWaterworksStatus>
```

Status messages update dynamically across stages (e.g., `"Routing continental basins..."` in `PetaRegion`, `"Analyzing continental watersheds..."` in `MegaRegion`).

---

## 9. Diagnostic & Tuning Commands (`/outflow`)

Registered in `OutflowRegionCommand` (Fabric Command API v2):

| Command | Arguments | Behavior |
| --- | --- | --- |
| `/outflow region` | — | Prints `Peta` / `Mega` / `Macro` / `Nano` summary at the caller's position, active profile (`VANILLA` / `LITHOSPHERE`), cache metrics, and solve timings (`OutflowRegions.formatDebugSummary`). |
| `/outflow region lakes` | — | Lists all lakes in the current `MacroRegion` with `(startX, waterLevel, startZ)`, archetype, `CryoRegime`, depth, approximate area, and ice-shove height (`shove~Nb`). |
| `/outflow region portals` | — | Lists all deterministic `BoundaryPortal` crossings on the edges of the current `MacroRegion` (kind, side, in/out, `surfaceY`, water/ice flux). |
| `/outflow region clear` | — | Calls `OutflowRegions.clearAllCaches()`, invalidating all 10 mod caches. |
| `/outflow glacier` | — | Inspects the current `SiaGlacierField` (ice/firn/tongue/calving/moraine/impounded cell counts, max thickness, peak coordinates, per-stage timings, `SiaTerrainTileCache` hit rate, 3D glacial hydrology, and ice-shoves). |
| `/outflow glacier scale <multiplier>` | `float` in `[0.25 .. 3.0]` | Updates `BasinGlacierSystem.wallHeightScale` (glacier thickness & ice-shove height multiplier) at runtime and clears caches. |
| `/outflow river` | — | Inspects regional rivers, coastal meanders (`Y=63/64 → ocean Y=62`), estuaries, and glacial conduits in the current `MacroRegion`. |
| `/outflow river on\|off\|toggle` | — | Toggles `RegionProfile.ENABLE_RIVERS` (default `false`) and clears all caches. |

---

## 10. Complete Source & Resource Map

### `src/main/java/com/k8bus/outflow/`

| File | Lines | Responsibility |
| --- | ---: | --- |
| `Outflow.java` | 117 | Main `ModInitializer`: registers `TARN_MARKER`, `alpine_tarn` POI, feature codecs, `BiomeModifications`, mountain `spring_water` removal, and `/outflow` commands. |
| `worldgen/region/RegionProfile.java` | 355 | `VANILLA` / `LITHOSPHERE` presets, Lithosphere auto-detection, global `ENABLE_RIVERS` toggle. |
| `worldgen/region/RegionPos.java` | 163 | 4-tier coordinate helpers and `RegionContext`. |
| `worldgen/region/OutflowRegions.java` | 155 | Unified region query façade, debug formatter, and `clearAllCaches()`. |
| `worldgen/region/PetaRegion.java` | 746 | Level 0 continental 2D router (`32k`/`65k`), `2×2` min-pooling, `Mega↔Mega` portals. |
| `worldgen/region/MegaRegion.java` | 915 | Level 1 watershed router (`4k`/`8k`), Barnes Priority-Flood, D8 accumulation, ice-push vectors, `Macro↔Macro` portals. |
| `worldgen/region/MacroRegion.java` | 755 | Level 2 valley solver (`512`/`1024`), `RiverCorridor`, `GlacierZone`, spatial bucketing into `NanoBucket`. |
| `worldgen/region/NanoRegion.java` | 593 | Level 3 `64×64` column tiles (4,096 columns), 9 `FLAG_*` bitmasks, `EMPTY` singleton. |
| `worldgen/region/BoundaryPortal.java` | 90 | Deterministic `RIVER` / `GLACIER_FLOW` edge portals with width/cliff-height estimators. |
| `worldgen/region/CryoRegime.java` | 112 | 5 hydrological-cryological regimes (`OCEAN_SINK`, `LIQUID`, `ALPINE_MIXED`, `GLACIAL_WALL`, `ICE_SHOVE_PLAINS`). |
| `worldgen/region/SiaTerrainTileCache.java` | 432 | Shared `32×32`-cell (`256×256` b) terrain & climate tile cache, `Outflow-Terrain-*` pool, C2ME deduplication, `runParallelRows`. |
| `worldgen/region/SiaGlacierField.java` | 7,641 | 2D SIA solver (Glen's law), ice-dammed lakes, calving cliffs + broad crown rounding + 45° keel, proglacial zone, two-layer ice/snow split & isolated smoothing, global Overworld snow smoothing (slopes, plain drifts, taiga canopies, `isSoilOrGrass`). |
| `worldgen/region/GlacialHydrologySystem.java` | 2,393 | 3D glacial hydrology: `SUPRAGLACIAL` (+ moulins), `ENGLACIAL`, `SUBGLACIAL` (Shreve potential + ice gate), `PROGLACIAL_OUTWASH`. |
| `worldgen/region/BasinGlacierSystem.java` | 4,297 | Plains shoreline ice-shoves (`ICE_SHOVE_PLAINS`, 2–6 b) and valley walls (`GLACIAL_WALL`), runtime `wallHeightScale`. |
| `worldgen/region/RegionalRiverSystem.java` | 2,266 | 3D valley-routed regional rivers (`FINE_STEP = 8`, Open-Sky Carving) and Leopold–Wolman coastal meanders/estuaries. |
| `worldgen/region/OutflowRegionCommand.java` | 441 | In-game `/outflow region`, `/outflow glacier`, and `/outflow river` commands. |
| `worldgen/feature/FastHeightSampler.java` | 308 | Zero-allocation `ThreadLocal` 2D/3D `DensitySampler.Bound` height prober with `WeakReference<RandomState>`. |
| `worldgen/feature/AlpineTarnFeature.java` | 2,934 | Priority-Flood lakes, `BasinProfile`, 6 archetypes, 13 bed themes, cave floor sealing, 5-stage chunk orchestrator. |
| `worldgen/feature/OutflowRiverSystem.java` | 1,921 | Bounded Dijkstra lake outflow rivers, waterfalls, and `PlungePool` basins. |
| `worldgen/feature/CliffFaceFeature.java` & `CliffFacePhase.java` | 37 / 223 | Strips up to 8 b of soft topsoil on steep slopes (`dx2^2 + dz2^2 >= 16`), excluding badlands & glacier ice. |
| `worldgen/feature/IceFloeFeature.java` & `IceFloePhase.java` | 39 / 751 | Multi-scale rotated organic Voronoi floes (`16.5`/`9.0`/`5.4` b) + triggers `SiaGlacierField.smoothGlacierSnowInChunk`. |
| `worldgen/feature/LakeStructureGuard.java` | 1,055 | Structure flood rejection, spiral glacier relocation (radius 5 ch., margin 7 ch.), Jigsaw piece filtering. |
| `mixin/SteepSlopeMixin.java` & `LazyXZConditionAccessor.java` | 29 / 20 | Gradient-based steep-slope condition (`>= 4`) during `SURFACE`. |
| `mixin/StructureMixin.java`, `StructureCheckMixin.java`, `JigsawPlacerMixin.java` | 114 / 48 / 55 | Injection hooks into `Structure`, `StructureCheck`, and `JigsawPlacement$Placer` for `LakeStructureGuard`. |
| `mixin/ExampleMixin.java` | — | Template Fabric mixin stub. |

### `src/client/` & Resources (`src/main/resources/`)

| Path | Role |
| --- | --- |
| `src/client/java/.../client/OutflowClient.java` & `OutflowDataGenerator.java` | Client initializer and Fabric datagen entrypoint. |
| `src/client/java/.../mixin/LevelLoadingScreenMixin.java` | `Calculating waterworks [N tasks]: ...` progress overlay on `LevelLoadingScreen`. |
| `src/client/java/.../client/mixin/ExampleClientMixin.java` | Template client mixin stub (`outflow.client.mixins.json`). |
| `data/outflow/worldgen/feature/{alpine_tarn_lake,cliff_face,ice_floe}.json` | Configured feature definitions. |
| `data/outflow/worldgen/placed_feature/{alpine_tarn_lake,cliff_face,ice_floe}.json` | Placed feature definitions. |
| `data/outflow/worldgen/biome/alpine_tarn.json` | `outflow:alpine_tarn` biome definition. |
| `data/outflow/point_of_interest_type/alpine_tarn.json` & `data/minecraft/tags/point_of_interest_type/islake.json` | `outflow:alpine_tarn` POI definition and `#minecraft:islake` tag binding. |
| `fabric.mod.json`, `outflow.mixins.json`, `outflow.accesswidener` | Fabric mod metadata, mixin registry (Java 25), and access widener. |
