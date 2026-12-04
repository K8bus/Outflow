# Changelog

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
