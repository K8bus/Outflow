# Changelog

## 0.1.2 (MC 26.4)

### MC 26.4 New Ice Blocks
- Added `Blocks.BRITTLE_ICE` along wet crack edges and sparse thin bare patches on frozen lake ice cover (`IceFloeBlockPlacer.placeFrozenLakePan`, never under `SNOW` layers).
- Added clustered `Blocks.ICICLE` chains (`TIP_DIRECTION = DOWN`, `THICKNESS = BASE/MIDDLE/FRUSTUM/TIP`, length `1..4`) hanging on glacier cliff overhangs and crevasses strictly directly underneath pure ice blocks (`ICE` / `PACKED_ICE` / `BLUE_ICE`) with at least 2 blocks of air clearance (`SiaSnowCornicePlacer.placeIceCliffIciclesInChunk`).

## 0.1.2 (MC 26.3)

### Snow-Capped Trees, Wind Drifts & Slope Smoothing
- Added `SiaWinterCanopyAndDriftPlacer` (Stage 4 pure-physics wind-driven pass running in `TOP_LAYER_MODIFICATION` after `SURFACE_STRUCTURES` and `VEGETAL_DECORATION`, with no `structureBoxes` exclusion):
  - Multi-tier snow caps (`SNOW[1..7]` across all branch tiers, plus `SNOW_BLOCK` deep inside wide dense crowns) shaped by the global wind vector, including a `±4`-block `CANOPY_WRITE_MARGIN` guarded by `WorldGenLevel.ensureCanWrite` so overhanging neighbor-chunk branches are never left bare.
  - Sky-exposed roof, parapet, bridge, and ruin drifts (`SNOW[1..7]`), leaving covered interiors naturally dry and skipping block entities, light sources, `FARMLAND`, `DIRT_PATH`, fluids, ice, and leaves.
  - Local windward/leeward snowdrift banks around tree trunks and any real 3+-block solid walls (up to `1 SNOW_BLOCK + SNOW[5]`), capped near doors, fence gates, lights, paths, water, and drops.
  - Physical exterior wall-trench/eave gap filling (`fillExteriorWallTrenches`) when a solid wall towers above an adjacent open-sky snowbank.
- Upgraded `SiaSnowPostSmoother` to 5 smoothing passes inside the existing `M = 6` margin and replaced biased `SNOW_BLOCK` slope quantization with uniform `1/8`-block `0..7` buckets (allowing bare `SNOW_BLOCK` `layers = 0` to eliminate `Y.7 → (Y+1).1` double contour steps).
- Removed `isInsideProtectedStructure3D` halo blocking from non-glacier `SiaSnowSurfaceGrid` smoothing checks so snow smooths cleanly right up to building walls.
- Updated `SnowAndFreezeFeatureMixin` (`outflow$preserveMultiLayerSnow`) to protect `LAYERS > 1` snow and bare `SNOW_BLOCK` (`layers = 0`) from being reset to `LAYERS = 1` by `minecraft:freeze_top_layer`.

### Glaciers, Cornices, Glacier World & Stony Peaks
- Added `SiaSnowCornicePlacer` (Stage 3, integrated directly with `SiaSnowPostSmoother`'s smoothed `h[]` heightfield) building cantilevered `SNOW_BLOCK` + `SNOW[1..7]` cornices that taper continuously downward from the cliff rim strictly on full calving cliffs over lakes and ice plateaus/buttes (blocked around crevasses `5×5`, inside enclosed pits/moulins, and without diagonally detached corner blocks).
- Added **`Glacier World (Ice Age)`** config toggle (`glaciers.glacierWorldEnabled`, exposed in Mod Menu Basic & Advanced → Glaciers tabs and `/outflow config`), lifting thermal/biome restrictions via `BiomeMixin`, `SnowAndFreezeFeatureMixin`, `SiaGlacierSolver`, `SiaTerrainTileCache`, `CryoRegime`, `CryoRegimeClassifier`, `LakeChunkPlacer`, `LakeCaveShellSealer`, and `OutflowLodHelper`.
- Added small perpetual-snow cirque/pocket glaciers on high `Biomes.STONY_PEAKS` (`FLAG_STONY_PEAK` in `SiaTerrainTileCache`, concave-pocket mass balance in `SiaMassBalanceModel`).

### Rivers, Lakes & Cleanup
- Restored macro Voronoi ("turtle shell") river ice floes in `IceFloePhase` with smooth `frostField` snow patches in `IceFloeBlockPlacer`, cross-chunk `isNearShore`, and a `3×3` quart `isNearFrozenRiverBiome` guard fixing shoreline `snowy_plains` regime bleed and jagged riverbank snow teeth.
- Fixed `isCrackEdge` in `applyFrozenLakeColumn` for `thawField < 0.28`, `bayDrop`, and `pocketDrop` open-water edges.
- Updated `LakeChunkPlacer` to paint lake-bed materials multiple blocks downward (`minPaintY = min(floorY - 3, lowest adjacent floorY)`) with gravity-block support guards so 2+-block bed drops no longer expose pre-conversion blocks.
- Made cave-seal floor elevation continuous in `LakeChunkPlacer.computeColumnFloorY` and `LakeCaveShellSealer.estimateNeighborBedTopY` (`safeSurfaceY - maxNormalDrop` instead of snapping straight to `safeSurfaceY`), eliminating abrupt `+10..15`-block vertical stone walls and pillars inside lakes.
- Removed the obsolete `outflow:tarn_marker` block and `outflow:alpine_tarn` POI registration from `Outflow` and `LakeChunkPlacer`.
- Updated `CliffFacePhase` to preserve the top 2 grass/dirt blocks on cliff rims (`maxNeighbor <= h + 1`, skipping tiny `< 3`-block drops), skip flat ground at the base of overhangs/walls (`h - minNeighbor < 2`), and keep stripping exposed rock faces underneath.

## 0.1.1-neoforge (MC 1.21.1, 26.3 & 26.4)

### NeoForge Ports (`1.21.1-neoforge`, `26.3-neoforge`, `26.4-neoforge`)
- Ported Outflow `0.1.1` (with `RegionProfile.ENABLE_RIVERS = false`) to **NeoForge** via ModDevGradle `2.0.150` across three dedicated branches:
  - `26.3-neoforge` — Minecraft `26.3`, NeoForge `26.3.0.119` (Java 25, dev run dir `run/neoforge`).
  - `26.4-neoforge` — Minecraft `26.4`, NeoForge `26.4.0.25-beta` (Java 25, dev run dir `run/neoforge-26.4`).
  - `1.21.1-neoforge` — Minecraft `1.21.1`, NeoForge `21.1.268` (Java 21, dev run dir `run/neoforge-1.21.1`).
- Replaced Fabric API integrations with native NeoForge equivalents:
  - `@Mod(Outflow.MOD_ID)` with `DeferredRegister` for `tarn_marker` (`BLOCKS`), `alpine_tarn` (`POINT_OF_INTEREST_TYPE`), worldgen features / feature types, and `BIOME_MODIFIER_SERIALIZERS`.
  - Added `OutflowBiomeModifier` (`data/outflow/neoforge/biome_modifier/outflow_worldgen.json`) targeting `#minecraft:is_overworld` / `#c:is_overworld` biomes for `alpine_tarn_lake`, `cliff_face`, and `ice_floe`, and removing `minecraft:spring_water` in `#minecraft:is_mountain` / `#c:is_mountain` when `removeMountainWaterSprings` is enabled.
  - Replaced Fabric lifecycle/command callbacks with `ServerStartingEvent`, `OnDatapackSyncEvent`, and `RegisterCommandsEvent`.
  - Replaced `FabricLoader` config-dir & mod-list queries with `FMLPaths.CONFIGDIR` and `ModList.get()`.
  - Merged `src/client` into `src/main` with `@Mod(value = Outflow.MOD_ID, dist = Dist.CLIENT)` registering `OutflowConfigScreen` via `IConfigScreenFactory`, moved `LevelLoadingScreenMixin` into `"client"` in `outflow.mixins.json`, and generated `META-INF/neoforge.mods.toml`.
  - Added `META-INF/accesstransformer.cfg` on `1.21.1-neoforge` replacing `outflow.accesswidener` (`SurfaceRules$Context` fields, `LazyCondition`/`LazyXZCondition`, and `DensityFunctions$Marker` record + constructor).

## 0.1.1 (MC 26.3)

### Distant Horizons LOD Integration
- Added optional **Distant Horizons** (`3.4.1-26.3`, compile-only dependency) LOD surface integration via `DhOutflowSurfaceBridge`, `OutflowLodHelper`, and `OutflowOverworldTracker`, with conditional mixin activation in `OutflowMixinPlugin` so Outflow still runs standalone without Distant Horizons installed.
- Integrated Outflow lakes, glaciers, rivers, ice floes, and exposed rock cliffs into Distant Horizons rough surface generation (`DhRoughSurfaceGeneratorMixin`) and chunked `SURFACE`/`TERRAIN` generation before early return (`DhChunkGeneratorMixin`).
- Added hooks for external `IDhApiWorldGenerator` results (`WorldGenerationQueueMixin`) and client-side retrieval tasks (`RemoteWorldRetrievalQueueMixin` / `AbstractFullDataNetworkRequestQueueAccessor`), e.g. Distant Horizons SeedGen.

### Config UI & Scale Presets
- Redesigned the Mod Menu config screen with **Basic | Advanced** tabs: **Basic** provides simple **World Scale**, **Lakes**, and **Glaciers** presets plus main ON/OFF toggles, while **Advanced** keeps full sliders and auto-detection settings.
- Expanded world scale presets from 2 tiers to **4 tiers** (**Vanilla**, **Medium**, **Large**, **Mega**) across config, terrain auto-detection, and `/outflow config preset`.
- Removed the redundant **Lake Size Scale** setting (lake size is now driven naturally by valley terrain and the active world preset).

### Glaciers, Ice Plateaus, Crevasses & Moulins
- Replaced vanilla surface dirt, grass, snow, powder snow, sand, and clay beneath glaciers with glacier ice down to solid rock or gravel without changing glacier surface height.
- Added rare, well-spaced **glacial moulins** (toggleable in config): spiraling, gently tilted or curved ice-lined funnels carved from the glacier surface down into the nearest large underground cave, with cave walls naturally matching local stone.
- Added rare flat-topped **ice plateaus** with steep cliffs on all sides, vertical wall cracks, and clustered wind-eroded blue-ice pillars aligned with glacier wind.
- Overhauled **crevasses** into steeper fractured cracks in coherent swarms plus rare large Voronoi rifts (replacing glacial canyons), toned down cracks behind calving cliffs, and kept crevasses off steep slopes and lake cliffs.
- Made glacier height and snow blend seamlessly across large worldgen region borders.
- Added wind-drifted powder snow patches on glacier surfaces and fixed 1×1 pits around powder snow blocks.

### Proglacial Lagoons, Ice Floes & Watertight Lakes
- Removed grid-like patterns in ice floes and proglacial lagoons, extended lagoon ocean biomes cleanly up to lake borders, and fixed phantom ice strips freezing along chunk edges.
- Added watertight cave sealing under lakes with 1-block biome-matched rims, smoother lake beds across cave corners, and cleaner lake clearance under glaciers.

## 0.1.0

### Angular Ice Floes, Icebergs & Frozen Water Regimes
- Refined `IceFloeVoronoiSampler`, `IceFloePhase`, and `IceFloeBlockPlacer` to widen open-water channels (`edgeDist >= 0.098` in proglacial lagoons, winding `leadBand` thermal leads on frozen lakes, and clean mid-channel flow on frozen rivers), eliminating `1×1` slivers and concentric stepped "pyramid" slabs in favor of flat and single-step tilted `PACKED_ICE`/`BLUE_ICE` floes with compact `1–2` block underwater hulls and sparser windblown snow (~62% bare ice).
- Refined `SiaIcebergSampler`, `SiaProglacialEvaluator`, and `SiaChunkPlacer` for asymmetric, weathered calved icebergs and growlers with wind-drifted snow caps.

### Organic Shoreline Ice-Shove Ridges (`ICE_SHOVE_PLAINS`)
- Overhauled `BasinGlacierColumnEvaluator`, `BasinGlacierPlacer`, and `BasinGlacierBlockPalette` to replace faceted Voronoi polygon blocks with continuous, curved shoreline pressure ridges and hummocks (`6.5–15` block shore band, `BLUE_ICE` veins and fracture seams, `1/8`-block `SNOW` layer caps, and `1–3` block underwater keels).

### Modded Overworld Biome Support & Lake Discovery Fixes
- Expanded Overworld feature injection (`ALPINE_TARN_PLACED`, `CLIFF_FACE_PLACED`, `ICE_FLOE_PLACED`) in `Outflow` from `BiomeSelectors.foundInOverworld()` to also include `BiomeTags.IS_OVERWORLD` and `ConventionalBiomeTags.IS_OVERWORLD`, paired with explicit `Level.OVERWORLD` dimension guards in `AlpineTarnFeature`, `CliffFaceFeature`, and `IceFloeFeature` — fixing chunk-cut lakes and missing features in late-injected modded biomes (e.g. **Nature's Spirit** / **Lithostitched** / **TerraBlender**).
- Fixed flat valley-floor minimum scanning and shallow flat-bottom basin abort checks in `LakeCandidateScanner` and `LakeBasinDiscovery`.

### Multi-Version Branches (`26.3`, `26.1.2`, `1.21.1`, `26.4-rc-1`)
- Ported `0.1.0` to **Minecraft `26.1.2`**, **Minecraft `1.21.1`**, and **Minecraft `26.4-rc-1`** alongside `26.3` (`main`), including thread-local `FastHeightSampler` optimizations, `CachingBiomeResolver`, and **C2ME DFC** uncompiled `NoiseRouter` AST wiring via `RandomStateMixin` on `26.1.2`.

## 0.0.1-Beta.11

### Volumetric 3D Sculpted Calving Glacier Cliffs & Serac Geometry
- Added `SiaCliffProfile3D` and upgraded `SiaCliffColumnEvaluator` + `SiaChunkPlacer` to replace flat 90° lake-terminating glacier fronts with sculpted, translation-invariant 3D calving walls while preserving grounded underwater keels (`waterLevel - 2` and below) and impounded-basin dam safety (`cliffDamSafety = 0.35f`):
  - **Waterline thermal undercut grottos (`cliffUndercutDepth`, `cliffUndercutArchH`):** arches carved into the calving face at `waterLevel` (deeper inside concave bays, braced beneath forward buttresses).
  - **Forward overhanging serac ribs & suspended cornices (`findForwardOverhangBottomY`, `isCliffOverhang`, `cliffOverhangReach`):** ≥3-block ice overhangs projecting out ahead of the 2D calving threshold above open water, cleanly paired with dark meltwater/brash collars below.
  - **Macro bays, vertical columnar fissures & calving scars:** jagged asymmetric calving silhouettes (`computeCliffThreshold`, `ribFactor`), mid-wall calving benches (`isCliffBench`), serrated crown serac teeth (`rimSeracEnv`), vertical wall fissures (`vertFissure`), diagonal concave calving scars (`diagScar`), and inclined strata ledges (`strataLedge`).

### Realistic Two-Mode Angular Ice Floes
- Redesigned `IceFloeVoronoiSampler` (`evalAngularVoronoi`) from rounded oval plates into sharp, angular fractured polygons (`MACRO_CELL_SIZE = 18.5`, `MEDIUM_CELL_SIZE = 9.5`, `SMALL_CELL_SIZE = 4.6`, tight corner radii `0.042–0.050 * cellSize`), `1.16×` anisotropic drift elongation, `edgeChipBlocks` serrated seams, and separated `macroEdgeDist` in `FloePlateSample`.
- Split `IceFloePhase` and `IceFloeBlockPlacer` into three distinct surface water regimes:
  - **Glacier Proglacial Lagoons (`Biomes.COLD_OCEAN`):** coherent `plumeField` drift plumes and dark open meltwater lanes (`applyGlacierLagoonColumn` paired with plume-weighted `SiaProglacialEvaluator` seeding), wet translucent `ICE`/`PACKED_ICE` brash collars, tilted/stepped `PACKED_ICE` + `BLUE_ICE` calving slabs (`+0..+2` blocks), sparse patchy windblown snow/firn (`44%+` bare sculpted glacial ice), compact `1–3`-block submerged hulls (`placeCompactSubmergedHull`), and submerged `BLUE_ICE`/`ICE` shelf collars (`placeSubmergedGlacialShelf`).
  - **Non-Glacier Frozen Lakes (`FROZEN_OCEAN` & alpine/taiga lakes):** continuous flat fractured `ICE` sheet (`applyFrozenLakeColumn`, `placeFrozenLakePan`) cut by jagged open-water thermal leads and thaw polynyas, frosted `PACKED_ICE`/`BLUE_ICE` pressure seams, subtle frozen air-bubble frost streaks, sweeping directional `SNOW[1..4]` winddrifts on `BLUE_ICE` (satisfying `SnowLayerBlock.canSurvive`), and zero hanging underwater icicle needles.
  - **Frozen Rivers (`Biomes.FROZEN_RIVER`):** clean angular river ice pans (`applyFrozenRiverColumn`, `placeRiverIcePan`) preserving open mid-channel flow alongside `subtleLakeShore` shoreline blending (`placeShallowShoreBlend`).

### Lake Height Tile Caching & Multi-Core Worldgen Acceleration
- Added `LakeHeightTileCache` (`CACHE` up to `4,096` `32×32`-cell tiles, single-flight `IN_FLIGHT` deduplication, multi-core `ParallelRowExecutor` batch pre-warming via `ensureTiles` and `ensureTilesForGrids`) with zero-cost bidirectional `8×8`-cell tile sharing between `LakeHeightTileCache` and `SiaTerrainTileCache`.
- Parallelized `LakeWaterworksCache` uncached `3×3` neighbor grid warm-ups & Priority-Flood basin discovery, `LakeCandidateScanner` tile pre-warming, and `PetaRegionSolver` / `MegaRegionSolver` row-striped 2D prelim height and `CryoRegime` classification via `ParallelRowExecutor`, eliminating chunk-worker stalls during lake generation and initial world loading.

## 0.0.1-Beta.10.1

### Seamless Glacier Snow-to-Ice Transitions & Calving Rim Alignment
- Extended Stage 2 snow smoothing in `SiaSnowSurfaceGrid` / `SiaSnowPostSmoother` to a `28×28` (`M = 6`) grid so `16×16` chunk borders remain 100% seamless while projecting a `2–3`-block tapered `SNOW[1..7]` apron (`dSq <= 10`) onto bare glacier ice (clamped strictly to `[iceH, iceH + 0.875 * distFade]`, upgrading underlying `Blocks.ICE` to `PACKED_ICE` so snow layers survive, and excluding sheer/thrust cliffs, crevasses, melt channels, icefalls, and moraine streaks).
- Raised glacier snow-cap baselines so snow surfaces remain `>= Math.floor(topYFloat)` along bare-ice edges (`minAdjacentBareIceFloor`), preventing border snow blocks from dipping below adjacent exposed ice while preserving clean `1..7`-layer runoff ramps.
- Fixed `1×1` border holes in `SiaIceLayerPostSmoother` by populating `hasSnowAbove` inside the `!inCenter` analytic halo and preventing exposed bare-ice smoothing passes from pulling down toward lower snow-buried ice cores (`!hasSnowAbove[idx] && hasSnowAbove[nIdx]`).
- Unified Case A (`SiaCliffColumnEvaluator`) and Case C (`SiaColumnEvaluator`) snow-cover, relief, ogive, and bare-ice hummock formulas (sharing `computeGlacialRelief`, `computeSwellCrestSignal`, `computeSnowPatch`, `computeBareIceHummock`, and `computeSnoutSnowFade`), fixed `cliffReliefRamp` zeroing at the Case A/Case C seam, and switched `SiaMorphologyBuilder` `surfSlope` to one-sided differences along open calving drops so 8-block cell seams no longer appear behind calving cliffs.

### GlacierWorks World Loading Progress Overlay
- Added live SIA glacier generation progress tracking (`SiaGlacierField.calculatingGlacierworks` and `SiaGlacierField.currentGlacierworksStatus`) updated across solver stages in `SiaGlacierSolver` (*Screening alpine peaks...*, *Sampling alpine terrain...*, *Computing glacier mass balance...*, *Solving SIA ice flow...*, *Sculpting calving cliffs & ice-dammed lakes...*, *Building glacier morphology & 3D hydrology...*).
- Updated `LevelLoadingScreenMixin` to display `Calculating GlacierWorks [<N> tasks]: <status>` in icy blue (`-5570561`) directly beneath `Calculating waterworks` during world generation/loading.

## 0.0.1-Beta.10

### Modular Configuration System & Scale Preset Auto-Detection
- Added a full JSON configuration system under `config/outflow/` (`outflow.json`, `glaciers.json`, `lakes.json`, `rivers.json`, `features.json`) managed by `OutflowConfig` with automatic validation/sanitization and live cache invalidation.
- Added `AUTO`, `VANILLA`, and `MEGA` scale presets (`ScalePreset`, `MegaPresetDetector`) automatically detecting large-scale terrain generators (**Tectonic**, **Lithosphere**, **Terratonic**, **JJ Thunder To The Max**) via mod IDs, registry namespaces, active datapack names, and Overworld height heuristics.
- Added `/outflow config`, `/outflow config reload`, and `/outflow config preset <auto|vanilla|mega>` commands.

### Optional Mod Menu In-Game Config GUI
- Added optional **Mod Menu** (`21.0.2` for Minecraft 26.3) integration (`OutflowModMenuIntegration` + `OutflowConfigScreen`) using native vanilla Minecraft widgets with tabbed categories (**Main**, **Glaciers**, **Lakes**, **Features**), sliders, toggles, list editors, tooltips, and **Reset Tab / Reload / Save & Close** actions.
- Zero extra required dependencies: without Mod Menu installed, Outflow runs completely standalone using `config/outflow/*.json`.

### River Systems Disabled in Code
- Hard-disabled all custom river systems in code (`RegionProfile.ENABLE_RIVERS = false`, covering `RegionalRiverSystem`, `OutflowRiverSystem`, and `GlacialHydrologySystem`) while keeping lakes, ice-dammed basins, SIA glaciers, exposed rock cliffs, drifting ice floes, and the 4-tier region hierarchy active.

### Codebase Modularization
- Refactored the worldgen codebase into modular packages (`config`, `worldgen/lake`, `worldgen/glacier`, `worldgen/region`, `worldgen/river`, `worldgen/structure`, `worldgen/feature/icefloe`, `worldgen/util`).

## 0.0.1-Beta.9.1

### Two-Layer Glacier Architecture & Isolated Smoothing
- Split SIA glaciers (`SiaGlacierField`) into two independent structural layers — an **ice core layer** (`BLUE_ICE` / `PACKED_ICE` / `ICE`, `iceCoreTopY`) and a separate **snow cap layer** (`SNOW_BLOCK` / `POWDER_SNOW` / `SNOW`, starting above `SNOW_LAYER_MIN_COVER = 0.18` up to full depth at `0.45`) — while keeping shared multi-scale surface undulation and ogive waves synchronized across both layers.
- Upgraded `TOP_LAYER_MODIFICATION` glacier smoothing into **two strictly isolated 2D stages** over a seamless `22×22` (`M = 3`) shrinking-window grid with analytic SIA neighbor halos (100% invariant across `16×16` chunk borders):
  - **Stage 1 (`smoothGlacierIceLayerInChunk`):** smooths pure ice strictly against pure ice with forced calving-cliff edge rounding (`iceCliffEdge = 1.0 / 0.65`) and an exponential curve protecting flat ice shelves from secondary steps; outputs hard `finalIceTopY` bounds.
  - **Stage 2 (`smoothGlacierSnowInChunk`):** smooths snow strictly against snow above `targetSolidY >= finalIceTopY + 1`, never cutting into or overwriting glacier ice blocks.
- Added **seamless snow-to-bare-ice border alignment** (`iceBorderEdge`): snow columns bordering exposed glacier ice reference the finalized ice height with boosted edge weights (`3.0` orthogonal / `1.4` diagonal) and `95%` exponential-curve bypass so snow caps taper cleanly into bare ice walls without hard ledges.
- Disabled glacier-on-glacier collision thrust cliffs (`ENABLE_GLACIER_COLLISIONS = false`) so converging valley glacier lobes merge smoothly without artificial seams.

### Height-Proportional Calving Cliff Crown Rounding
- Added broad, height-proportional downward crown rounding (`computeCliffCrownBroadDrop`) along calving cliffs and tall sheer walls: drops ~`15%` of effective wall height (up to `7.0` blocks with organic along-cliff wave modulation) over an arch width scaling proportionally from `5.5` to `18.5` blocks (`u^2.20` curve), applied identically across cliff and core zones for seamless transitions.

### Global Overworld Snow Layer Smoothing (Slopes, Plains & Taiga)
- Extended `SiaGlacierField.smoothGlacierSnowInChunk` (invoked via `IceFloeFeature` after vanilla `freeze_top_layer`) from glaciers to **all snowy biomes across the Overworld**:
  - **Hillsides & mountain slopes:** smooth `1..7`-layer snow ramps (`slope` mask with 2-pass blur and `±0.55`-block bidirectional clamping) over natural terrain (`isNaturalSnowSlopeBase`), eliminating blocky staircases on 1:1, 1:2, and 1:3 slopes while respecting structure bounding boxes (`isInsideStructureBoxes`).
  - **Snowy plains, meadows & clearings:** added seamless multi-octave wind-blown snowdrifts (`computePlainSnowDrift`, `0.08..0.46` blocks = `1..4` layers) masked by `openSnow`, smoothly tapering down to 1 layer at water, ice, structure, and warm-biome borders.
  - **Snowy taiga & wooded groves:** added tree-canopy descent (`LOGS` / `LEAVES` / `VINE` down to `groundY`), non-destructive stepping beneath ferns/grass/berry bushes, 2-pass blurred canopy thinning (`canopyOpen` from `0.60` under canopy to `1.0` in open sky), and automatic `BlockStateProperties.SNOWY = true` on `GRASS_BLOCK`, `PODZOL`, and `MYCELIUM`.
- Fixed **Minecraft 26.3 `#minecraft:dirt` tag split** (`isSoilOrGrass`): explicitly matched `GRASS_BLOCK`, `PODZOL`, `MYCELIUM`, `MOSS_BLOCK`, `PALE_MOSS_BLOCK`, and `MUD` alongside `BlockTags.DIRT` (plus `SANDSTONE` / `RED_SANDSTONE` for slopes) so snowy plains, taigas, and hillsides smooth reliably instead of being skipped.

### Glacier Tree Cleanup, Snow-Layer Survival & Documentation
- Added `removeTreesOnGlacierInChunk` (with `hasCloserLandTrunk` / `clearGlacierTreeColumn`) to remove stray trees (such as `GROVE` spruces leaking across chunk/Voronoi borders during `VEGETAL_DECORATION`) rooted on glacier ice while preserving trees rooted on adjacent land.
- Added `canSupportSnowLayer` validation (matching `SnowLayerBlock.canSurvive`) in `SiaGlacierField` and `BasinGlacierSystem`, and upgraded snow-capped `IceFloePhase` floes (`style 2..5`) to use `BLUE_ICE` (clearing stray snow layers on plain `ICE`) so snow layers never pop off on block updates.
- Added full technical architecture documentation in `ARCHITECTURE.md` and cleaned up `gradle.properties`.

## 0.0.1-Beta.9

### Hierarchical Multi-Tier Region Engine (`Peta` → `Mega` → `Macro` → `Nano`)
- Replaced flat per-grid lake scanning from Alpha 7/8 with a unified 4-tier cached region hierarchy (`OutflowRegions`, `RegionProfile`, `RegionPos`) auto-scaling between **Vanilla** and **Lithosphere** profiles:
  - `PetaRegion`: top-level continental hydrological planning tier.
  - `MegaRegion`: macro-scale topography, climate, and watershed caching tier.
  - `MacroRegion`: basin flood-fill, `SiaGlacierField`, `CryoRegime`, and `BoundaryPortal` cross-border stitching (`512×512` Vanilla / `1024×1024` Lithosphere).
  - `NanoRegion`: fine-grained per-chunk tile (`64×64` Vanilla / `128×128` Lithosphere) pre-baking lake/glacier flags and water elevations for fast chunk decoration and structure guarding.
- Added `/outflow` diagnostic & control commands: `/outflow region [lakes|portals|clear]`, `/outflow glacier [scale <mult>]` (reporting SIA peaks, calving cliffs, glacier collision thrust cliffs, and ice-dammed lakes), and `/outflow river [on|off|toggle]`.
- Disabled all custom river systems by default (`RegionProfile.ENABLE_RIVERS = false` covering `OutflowRiverSystem`, `RegionalRiverSystem`, and `GlacialHydrologySystem`) while keeping lakes, ice-dammed basins, SIA glaciers, and the full 4-tier region hierarchy active.

### Shallow Ice Approximation (SIA) Alpine Glaciers
- Added a regional **Shallow Ice Approximation (SIA)** glacier physics solver (`SiaGlacierField`) operating on primitive `float[]` grids per `MacroRegion` (`64×64` Vanilla / `128×128` Lithosphere + halo).
- Modeled realistic **firn fields, cirques, avalanche snow routing, and connected valley glacier networks** using ELA equilibrium lines, multi-scale terrain concavity (TPI), steep-wall snow shedding, and altitude/biome-driven exponential ablation — glaciers form in high mountain bowls and flow down shaded valleys without spawning on flat plains or warm forests.
- Added `CryoRegime` classification separating alpine mountain glaciers from frozen-plains shoreline ice-shove walls (`CryoRegime.ICE_SHOVE_PLAINS` via `BasinGlacierSystem`).
- Added post-SIA surface smoothing (`smoothGlacierSurface`) and monotonic snout feathering for clean nunatak rock spires and zero lone trees poking through thin ice.
- Added `StructureStart` bounding-box masking (smooth 6–16 block taper) and expanded `LakeStructureGuard` (`StructureMixin`, `StructureCheckMixin`, `JigsawPlacerMixin`) so villages and surface structures stay protected from glaciers and ice-dammed lakes.

### Physically Driven Ice-Dammed Glacial Lakes
- Added glacial basin impoundment (`SiaGlacierField.solveGlacialImpoundedBasins`): thick SIA glaciers sitting in or blocking mountain valleys can now **raise water levels above the normal bare-rock spillover** (both raising existing glacier-bearing lakes and creating new ice-dammed valley lakes).
- Guaranteed watertight placement via dual Priority-Flood passes (bare-rock vs. glacier-dammed) with iterative 4-block sub-cell rim verification, 3D cave checks, and a strict minimum **3-block clearance** below bordering glacier edges.
- Coupled impounded water height to glaciological physics: **ice-dam flotation / *jökulhlaup* sealing** (dam thickness and 5×5 plug width), **meltwater supply vs. basin area** (ablation, below-ELA thermal melt, and effective temperature), **ice volume displacement**, and a seam-free deterministic cycle phase (`±12%`).
- Integrated ice-dammed lakes with calving cliffs, proglacial icebergs/floes, `NanoRegion`, `LakeStructureGuard`, and `/outflow glacier` diagnostics.

### Smooth Glacier Snow & Post-Freeze Pass
- Upgraded interior glacier surfaces to **seamless Catmull-Rom C¹ bicubic interpolation** (`smoothSurfPad`), eliminating 8-block bilinear grid creases across MacroRegion borders.
- Replaced hard binary snowline cutoffs with a wide wind-drifted `snowCover` feathering band (`SNOW_BLOCK` → `PACKED_ICE`), centered `1/8`-block snow-layer quantization (`Math.round(topYFloat * 8)`), organic bare-ice ablation relief, and dithered `PACKED_ICE`/`BLUE_ICE` marbling (eliminating flat 2-tone bare-ice staircases and straight 8-block cell seams behind calving cliffs).
- Added **wind-sculpted glacier snowdrifts & sastrugi**: clustered asymmetric windward/leeward snowdrifts (`~1.2–2.3` blocks tall, amplified near valley walls and behind ice collision ridges) plus fine sastrugi ripples (`2–3` snow layers), smoothly quantized to `1/8`-block `SNOW` layers and preserved by the post-freeze snow pass.
- Added a `TOP_LAYER_MODIFICATION` post-freeze smoothing pass (`SiaGlacierField.smoothGlacierSnowInChunk`, invoked via `IceFloeFeature`) targeting the true sky-exposed glacier surface (`WORLD_SURFACE` + SIA height), stripping stray vanilla `SnowAndFreezeFeature` 1-layer pancakes from bare ice tongues, crevasses, cliffs, and exact-integer snow steps, followed by 2 passes of edge-preserving 2D sub-block snow smoothing.

### Sculpted Calving Cliffs, Rounded Walls, Crevasses & Organic Ice Floes
- Added hydrostatic lake support and lakeside glacier advance so lake-terminating glaciers push past grassy shores directly into deep mountain lakes, forming fluted calving cliffs (`12–25` blocks above water) with **deep, organically sloped (~45°–55°) underwater blue-ice keels**.
- Added **rounded calving cliff crowns** (~3-block beveled shoulders with draped snow), organic arc-curved cliff silhouettes, and softly convex land-glacier flank profiles.
- Added **glacier-on-glacier collision sheer cliffs**: when a higher glacier lobe converges onto a lower valley glacier (`SiaGlacierField.computeGlacierCollisions`), the higher glacier overrides the lower one as a broad elevated plateau dropping in a **true 90° vertical `7.5–15.5`-block sheer wall of frosted white ice** (`SNOW_BLOCK`, `PACKED_ICE`, and `ICE` shear strata with curved silhouette, vertical serac flutes, inward Voronoi wall cracks, rounded snow cornice crown, and a subtle foot apron embedded into the lower glacier) — computed strictly from border-invariant topography within the `MacroRegion` halo for 100% seamless cross-region continuity.
- Added **inward-cutting glacier cracks & crevasses**: translation-invariant Voronoi vertical wall fissures notching `2–5` blocks into cliff faces, parallel calving-tension fractures (`~10.5` & `~22.5` blocks behind cliff fronts), and SDF-width-normalized (`≥2` blocks continuous at all angles, no 1×1 voxel aliasing) staggered transverse crevasses on strained glacier breaks with rounded snow lips, snow-bridged tips, and exposed `BLUE_ICE` walls (clamped safely above lake dams and bedrock).
- Extended isotropic proglacial lake zones up to `176` blocks ahead of calving fronts with waterline brash slush, sculpted blue-ice icebergs and growlers, and upgraded multi-scale rotated organic Voronoi `IceFloePhase` floes (flat snow plates with rounded borders and underwater icicle keels).

### Full-Column Lake & Glacier Biome Painting
- Updated `AlpineTarnFeature`, `SiaGlacierField`, and `BasinGlacierSystem` to paint lake (`FROZEN_OCEAN` / `OCEAN` / `LUKEWARM_OCEAN` / `COLD_OCEAN`) and glacier (`FROZEN_PEAKS`) biomes from the floor all the way up to the top of the world (`setBiomeColumnUpwardsFast`), ensuring consistent sky tint, fog, weather, and above-water biome checks while leaving underground cave biomes untouched.

### Performance & Multi-Threading (Zero Visual Change)
- Added a shared, deduplicated, multi-threaded `32×32`-cell (`256×256`-block) terrain & climate tile cache (`SiaTerrainTileCache`) with lock-free work-stealing + caller-runs execution (`Outflow-Terrain-*` daemon pool), eliminating `60–75%` of redundant 3D `FastHeightSampler` / `BiomeResolver` probes across overlapping `MacroRegion` halos and reusing cached 8-block heights inside `AlpineTarnFeature` lake basin scans.
- Parallelized `AlpineTarnFeature.computeGridLakes` Stage 1 (`66×66` terrain scan) across CPU cores via `SiaTerrainTileCache.runParallelRows` while preserving 100% deterministic lake selection.
- Added per-key `CompletableFuture` single-flight deduplication to `SiaGlacierField.getOrCompute`, eliminating C2ME thundering-herd recomputation when multiple chunk threads enter the same `MacroRegion`.
- Accelerated `SiaGlacierField` physics & rasterization without altering output: sparse active-row bounds in the 66–86-step SIA diffusion loop, single-pass min/max cross-concavity (halving `bed[]` reads), Barnes (2014) O(1) pit-queue Priority-Flood for ice-dammed lakes, 4096-entry linear-interpolated `fastSin`/`fastCos` LUT + hardware `fastHypot`, and precomputed wind vectors.
- Added live per-stage SIA timing breakdown (`tiles`, `setup`, `sia`, `impound`, `post`) and `SiaTerrainTileCache` hit-rate reporting to `/outflow glacier`.

## 0.0.1-Alpha.8

### Minecraft 26.3 Port
- Ported Outflow to **Minecraft 26.3** (Fabric Loader `0.20.1`, Fabric API `0.166.2+26.3`, Java 25).
- Migrated features (`AlpineTarnFeature`, `CliffFaceFeature`, `IceFloeFeature`) and worldgen datapack definitions to the new 26.3 `Feature` / `FEATURE_TYPE` system (`data/outflow/worldgen/feature/`).
- Rewrote `FastHeightSampler` on top of 26.3 `DensitySampler` / `DensitySamplerSet` and `SamplerContext` caching, and updated biome sampling to `BiomeResolver`.
- Ported the steep-slope surface fix (`MC-258859`) to `MaterialRuleContext` / `SteepCondition$1` and updated `StructureMixin` to the 26.3 `Structure.generate` signature.
- Updated `alpine_tarn` biome JSON to the 26.3 biome attribute format and switched POI registration to `PoiTypes.register`.

### Biome-Adapted Lake Beds
- Added 13 biome-specific lake bed themes (`BADLANDS`, `DESERT`, `SAVANNA`, `SWAMP`, `JUNGLE`, `PALE_GARDEN`, `DARK_FOREST`, `TAIGA`, `FROZEN`, `ALPINE`, `MEADOW_CHERRY`, `MUSHROOM`, `TEMPERATE`) with depth-layered sediments and organic multi-frequency noise.
- Expanded lake bed surface conversion to handle `podzol`, `coarse_dirt`, `rooted_dirt`, `mycelium`, `moss_block`, `pale_moss_block`, `mud`, `sand`, `red_sand`, `gravel`, and `clay` while keeping natural rock formations and badlands terracotta bands intact.
- Preserved swamp biome water tint inside swamp/mangrove swamp lakes and matched sub-bed floor seals (`sandstone` in deserts, `terracotta` in badlands, `deepslate` below `Y=0`).
- Tailored aquatic flora density (lily pads and seagrass) per biome theme.

## 0.0.1-Alpha.7

### New Watershed Priority-Flood Lake Engine
- Replaced the chunk-local SDF lake prototypes from Alpha 6 with a **100% deterministic, regional 4-connected Watershed Priority-Flood lake engine** (`AlpineTarnFeature`): discovers natural valley basins directly from terrain density topography, merges sub-basins up to the lowest topographic spillover saddle (`spillY`), and eliminates circular/chunk-clipped silhouettes.
- Built a multi-stage basin pipeline: coarse `66×66` regional terrain sampling, steepest-descent convergence to valley minima, `4`-connected Priority-Flood expansion (preventing diagonal leaks across narrow ridges), spillover saddle extraction, bilinear water-contour interpolation, and **`3×3` cross-grid deduplication** (`RAW_GRID_CACHE` / `RESOLVED_GRID_CACHE` with deterministic priority ranking) so massive cross-region valley lakes place seamlessly across grid boundaries.
- Added watertight lake sculpting & surface adaptation: gentle interior deepening of shallow alpine/meadow basins without breaking natural shores, `1–2`-block shoreline interpolation patching, sub-bed cave floor sealing (`2–4` blocks beneath lakebeds), overhanging snow/powder-snow clearing above waterlines, `tarn_marker` (`alpine_tarn` POI) registration, water-biome assignment (`FROZEN_OCEAN` / `OCEAN` / `LUKEWARM_OCEAN`), and elevation-aware surface freezing with organic shoreline ice shelves.
- Added deterministic early structure protection (`LakeStructureGuard` via `StructureMixin`, `StructureCheckMixin`, and `JigsawPlacerMixin`) querying cached lake grids during `STRUCTURE_STARTS` and `/locate` so villages and surface structures do not spawn flooded inside lakes.

### Biome Ecology, Lithosphere Scale & 3D Solid-Rim Validation
- **Biome-Aware Lake Ecology:** Lakes now adapt their density, size range, depth, and spacing to the biome (e.g. dotted smaller lakes in Taigas, deep glacial lakes in Alpine peaks without shallow snow puddles, classic spaced lakes in Forests/Plains, and rare deep canyon reservoirs in Badlands/Deserts) using a regional lake budget (`TAIGA`, `WETLAND_JUNGLE`, `ALPINE`, `TEMPERATE`, `TUNDRA`, `ARID`).
- **Auto-Detected Lithosphere Preset:** Automatically switches to a mega-valley flood-fill scale (`1024×1024` regions, `8×8` cells, up to `~307k` blocks² per lake and `160`-block depth) when Lithosphere (mod or datapack) is present, while keeping a dedicated Vanilla preset (`512×512` regions, `4×4` cells, up to `~41.6k` blocks²).
- **3D Solid-Rim Validation Improvements:** Probes enclosing basin rims in 3D down to basin depths to reject hollow sinkholes and cave overhangs, with better proportional cave tolerance for massive valley basins (`>= 80` cells) while still filtering leaky formations.

### C2ME DFC Compatibility, Performance & Loading Progress
- **C2ME DFC Compatibility & Massive Performance Fix:** Fixed density-function cache incompatibility with `c2me-opts-dfc` by attaching Minecraft's `NoiseChunk$Cache2D` directly to compiled density graphs — eliminating world-load hangs and computing full `1024×1024` Lithosphere regions in `~0.5–1.0s` alongside lock-free `FastHeightSampler` caching and single-flight `CompletableFuture` grid deduplication.
- Added live `Calculating waterworks [<N> tasks]` progress reporting on the world loading screen (`LevelLoadingScreenMixin`).

### Platform
- Updated Fabric Loader requirement to `>=0.20.1` (Minecraft `26.2` / Java `25`).

## 0.0.1-Alpha.6

### Modular Hydrology, Cascades & Multi-Lobe Tarns
- Refactored the monolithic Alpha 5 `AlpineTarnFeature` into dedicated modules (`OutflowWorldGen`, `AlpineTarnLocator`, `AlpineTarnBuilder`, `LakeCacheKey`, `LakeCenterData`) backed by `HydrologySim`, `SDFUtils` (`smoothstep`, `sdfCircle`, `smin`, `sdfMeanderingRiver`), and `NoiseCache` (`Outflow-LakeGrid-Worker` thread pool, neighbor grid prefetching via `AlpineTarnLocator.prefetchNeighbors`, and a `65,536`-entry `HEIGHT_CACHE`).
- Added 3-phase gravitational drop descent (`16 → 8 → 4` blocks), proportional harmonic domain warping, `SDFUtils.smin` paternoster/multi-lobe lake merging, moraine rim sealing, 4-zone bathymetry (`SAND` → `GRAVEL`/`CLAY` → `CLAY`/`STONE` → `STONE`/`DEEPSLATE`), `6`-block cave floor sealing, aquatic flora, and cold shoreline freezing.
- Added `WaterfallFeature` cascades (`SINGLE_COLUMN`, `DOUBLE_CASCADE`, `WIDE_CURTAIN`) with mossy cobblestone plunge pools anchored to `LakeCenterData.spillwayPos`.
- Added volcanic caldera (`CalderaFeature`, `CalderaLocator`, `CalderaBuilder`) and mountain glacier lake (`GlacierLakeFeature`) prototypes to the codebase.

### 3D Cliff Overhangs, Ice Floe Tuning & Cubic Sub-Chunk Foundation
- Upgraded `CliffFacePhase` to an `18×18` 1-block neighbor-margin Euclidean height gradient with stratified cliff rock (`stone`, `andesite`, `tuff`, `deepslate` below `Y=0`) and 3D vertical wall overhang stripping (`isExposedOnVerticalWall`).
- Tuned `IceFloePhase` fracture spacing (`CRACK_WIDTH = 0.18`, `SHORE_MARGIN = 2`) and broadened `OutflowWorldGen` feature placement across the Overworld (`BiomeSelectors.foundInOverworld()`).
- Added the `cubic` 3D sub-chunk foundation (`CubePos`, `CubeAccess`, `ChunkSectionCubeAdapter`, `ProtoCube`, `Cube`, `SurfaceSection`) with `NoiseBasedChunkGeneratorMixin`, `LevelChunkSectionMixin`, and `CarvingContextMixin` to flag surface chunk sections for deeper basins.
- Upgraded `LevelLoadingScreenMixin` to an animated RGB `Alpine Tarns Waterworks [<N> tasks]` + status line overlay.

### Platform
- Built for **Minecraft 26.2**, **Fabric Loader `>=0.19.3`**, **Fabric API `0.154.2+26.2`**, and **Java 25** (with updated `data/outflow/worldgen/` feature definitions).

## 0.0.1-Alpha.5

### Altitude-Unlocked Alpine Tarns
- Introduced the first regional `512×512` grid alpine lake generator (`AlpineTarnFeature`, `LakeCenterData`, `LakeCacheKey`, Guava `LAKE_CACHE`), unlocking lake generation at any mountain altitude (breaking Minecraft's hardcoded `Y=63` limit).
- Used radial raycasting (`radiusProfile`), smooth bathymetry depth shaping, and `OCEAN` / `FROZEN_OCEAN` biome injection paired with custom `outflow:alpine_tarn` biome, `TARN_MARKER` block, and `#minecraft:islake` POI (`outflow:alpine_tarn`) registrations.

### Steep Rock Cliffs, Worley Ice Floes & Spring Cleanup
- Implemented the built-in steep surface rule fix (`MC-258859`) via `SteepSlopeMixin` (`STEEP_THRESHOLD = 4`, `LazyXZConditionAccessor`) alongside `CliffFaceFeature` / `CliffFacePhase` (`STRIP_DEPTH = 8`) to strip soft topsoil on steep terrain and expose bare stone cliffs instead of dirt stairs.
- Added `IceFloeFeature` / `IceFloePhase` generating polygonal Worley cellular ice floes (`CELL_SIZE = 6`, `CRACK_WIDTH = 0.16`, `SHORE_MARGIN = 3`) over frozen water surfaces.
- Removed vanilla `minecraft:spring_water` springs (`FLUID_SPRINGS`) in mountain biomes via Fabric `BiomeModifications` in `Outflow`.

### Client Loading Progress & Platform
- Added `calculatingWaterworks` / `currentWaterworksStatus` tracking (*Scanning regional topography...*, *Simulating fluid raycasts...*, *Validating basin constraints...*) rendered on `LevelLoadingScreen` via `LevelLoadingScreenMixin`.
- Built for **Minecraft 26.2**, **Fabric Loader `>=0.19.3`**, **Fabric API**, and **Java 25**.
