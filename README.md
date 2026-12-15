# Outflow

[![Minecraft](https://img.shields.io/badge/Minecraft-26.4%20%7C%2026.3%20%7C%2026.1.2%20%7C%201.21.1-blue.svg)](https://neoforged.net/)
[![Loader](https://img.shields.io/badge/Mod_Loader-NeoForge%20%7C%20Fabric-lightgrey.svg)](https://neoforged.net/)
[![Version](https://img.shields.io/badge/Version-0.1.1-brightgreen.svg)](CHANGELOG.md)
[![License](https://img.shields.io/badge/License-All_Rights_Reserved-red.svg)](LICENSE)

**Outflow** is a worldgen hydrology and cryology mod for **NeoForge** and **Fabric** that replaces Minecraft's sea-level-locked pools and floating water springs with watershed-driven lakes, physics-based alpine glaciers, 3D calving cliffs, angular ice floes, global snow-layer smoothing, and exposed rock cliffs.

---

## Key Features

- **Watershed Priority-Flood Lakes (`worldgen.lake`):**
  - 4-connected regional Priority-Flood basin discovery at any altitude with `3×3` cross-grid deduplication and watertight sub-bed cave sealing.
  - **6 Biome Lake Archetypes** (`TAIGA`, `WETLAND_JUNGLE`, `ALPINE`, `TEMPERATE`, `TUNDRA`, `ARID`) and **13 Biome-Adapted Bed Themes** with tailored sediments, aquatic flora, and elevation-aware surface freezing.
- **2D Shallow Ice Approximation (SIA) Alpine Glaciers (`worldgen.glacier.sia`):**
  - Regional glacier physics solver modeling firn cirques, avalanche snow redistribution (MFD), valley ice tongues, moraine debris advection, cross-`MacroRegion` stitched borders (`SiaBoundaryStitcher`), and glacier-dammed lakes (*jökulhlaup* & flotation criteria).
  - **Volumetric 3D Calving Cliffs, Plateaus, Wind-Eroded Stacks & Moulins:** Undercut waterline grottos, overhanging serac ribs, macro bays, 360°-cliff ice plateaus (`SiaCollisionAnalyzer`), wind-scoured blue-ice pillars, steep fractured crevasses & rare Voronoi rifts, and curved sub-glacial moulins (`SiaMoulinCarver`) descending into caves.
  - **Two-Layer Ice & Snow Architecture:** Strictly isolated ice-core and snow-cap smoothing across `16×16` chunk borders (with preserved `POWDER_SNOW` drifts), plus stray glacier tree cleanup.
- **Organic Shoreline Ice-Shove Ridges (`worldgen.glacier.basin`):**
  - Curved shoreline pressure hummocks and `BLUE_ICE` fracture ridges along cold frozen-plains lake edges (`ICE_SHOVE_PLAINS`).
- **Angular Ice Floes & Frozen Water Regimes (`worldgen.feature.icefloe`):**
  - Non-periodic multi-scale Voronoi ice floes split cleanly per block across proglacial lagoons (`COLD_OCEAN` with calved icebergs & growlers), frozen lakes (`FROZEN_OCEAN` with thermal leads & winddrifts), and frozen rivers (`FROZEN_RIVER`).
- **Global Overworld Snow Layer Smoothing:**
  - Smooth `1..7`-layer snow ramps across snowy slopes, windblown plains snowdrifts, and canopy-aware taiga/grove smoothing.
- **Exposed Rock Cliffs & Steep-Slope Fix:**
  - Directional `MC-258859` steep-slope surface rule fix (`SteepSlopeMixin`) plus `CliffFacePhase` topsoil stripping on steep rock faces.
- **Early Structure Protection (`worldgen.structure`):**
  - Mixin-backed `LakeStructureGuard` preventing villages and surface structures from generating flooded inside lakes or buried under glaciers.
- **4-Tier Spatial Region Engine & Scale Auto-Detection (`worldgen.region`):**
  - Hierarchical `Peta → Mega → Macro → Nano` caching with lock-free tile sharing (`SiaTerrainTileCache`, `LakeHeightTileCache`), **C2ME** parallel worldgen compatibility, and automatic 4-tier (`VANILLA`, `MEDIUM`, `LARGE`, `MEGA`) preset detection for **Lithosphere**, **Tectonic**, **Terratonic**, and **JJ Thunder To The Max**.

---

## Supported Branches & Versions

### NeoForge Branches
| Branch | Mod Version | Minecraft | Java | NeoForge | Status |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `26.3-neoforge` | `0.1.1+26.3` | `26.3` | 25 | `26.3.0.119` | Primary NeoForge target |
| `26.4-neoforge` | `0.1.1+26.4` | `26.4` | 25 | `26.4.0.25-beta` | NeoForge 26.4 port |
| `1.21.1-neoforge` | `0.1.1+1.21.1` | `1.21.1` | 21 | `21.1.268` | NeoForge 1.21.1 port |

### Fabric Branches
| Branch | Mod Version | Minecraft | Java | Fabric Loader | Status |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `main` / `26.3` | `0.1.1+26.3` | `26.3` | 25 | `>=0.20.1` | Primary Fabric target |
| `26.4` | `0.1.1+26.4` | `26.4` | 25 | `>=0.20.1` | Fabric 26.4 port |
| `26.1` | `0.1.0+26.1.2` | `26.1.2` | 25 | `>=0.18.4` | Backport |
| `1.21.1` | `0.1.1+1.21.1` | `1.21.1` | 21 | `>=0.18.4` | Fabric 1.21.1 port |

See [VERSION_DIFFERENCES.md](VERSION_DIFFERENCES.md) for API, loader, and mixin differences across branches.

---

## Configuration & Commands

Outflow runs completely standalone with zero external mod dependencies and stores modular JSON configs under `config/outflow/`:
- `outflow.json` — scale preset (`AUTO` / `VANILLA` / `MEDIUM` / `LARGE` / `MEGA`), mega-terrain keyword detection, height heuristics
- `glaciers.json` — SIA glaciers, ice-shoves, glacial hydrology, ice-dammed lakes, calving cliffs, ice/snow smoothing
- `lakes.json` — lake generation & waterworks settings
- `features.json` — rock cliff exposure, ice floes, and worldgen feature toggles
- `rivers.json` — river module settings *(disabled in code by default via `RegionProfile.ENABLE_RIVERS = false`)*

On **NeoForge**, an in-game tabbed configuration screen (`OutflowConfigScreen`) is built into **Mods → Outflow → Config** via `IConfigScreenFactory`. On **Fabric**, the same screen is available when **Mod Menu** is installed.

### Commands
- `/outflow config` — inspect active config & preset
- `/outflow config reload` — reload `config/outflow/*.json` and invalidate caches
- `/outflow config preset <auto|vanilla|medium|large|mega>` — switch scale preset
- `/outflow region [lakes|portals|clear]` — inspect region diagnostics or clear region caches
- `/outflow glacier [scale <0.25..3.0>]` — inspect SIA glacier telemetry or adjust glacier thickness scale

---

## Building from Source

```bash
# Linux / macOS
./gradlew build

# Windows
gradlew.bat build
```

Built `.jar` artifacts are written to `build/libs/`.

---

## Documentation

- [ARCHITECTURE.md](ARCHITECTURE.md) — technical architecture, solvers, caching, and module layout
- [CHANGELOG.md](CHANGELOG.md) — version history
- [VERSION_DIFFERENCES.md](VERSION_DIFFERENCES.md) — technical comparison across `1.21.1`, `26.1`, `26.3`, `26.4`, and their NeoForge ports

---

## License

**All Rights Reserved** — see [LICENSE](LICENSE).

> *Jak chcesz uzyc kodu napisz do mnie.*  
> *(If you want to use this code, please contact me via [Discord](https://discord.gg/CJ783YRr8f).)*
