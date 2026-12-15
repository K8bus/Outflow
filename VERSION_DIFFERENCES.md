# Różnice między wersjami Outflow (0.1.0 / 0.1.1)

Zestawienie zmian technicznych i różnic API pomiędzy branchami **Fabric** (`1.21.1`, `26.1`, `26.3`, `26.4`) oraz **NeoForge** (`1.21.1-neoforge`, `26.3-neoforge`, `26.4-neoforge`).

## 1. Zestawienie branchy i środowiska budowania

### Branche Fabric
| Branch | Wersja moda | Minecraft | Java | Fabric Loom / Mappingi | Fabric Loader | Fabric API | ModMenu | Commit bazowy |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `1.21.1` | `0.1.1+1.21.1` | `1.21.1` (`~1.21.1`) | 21 | `fabric-loom-remap` `1.14.10` (Mojmap) | `>=0.18.4` | `0.116.19+1.21.1` | `11.0.4` | `7b3506a` |
| `26.1` | `0.1.0+26.1.2` | `26.1.2` (`~26.1`) | 25 | `fabric-loom` `1.19-SNAPSHOT` (unobfuscated) | `>=0.18.4` | `0.155.4+26.1.2` | `18.0.0` | `8ed9352` |
| `26.3` (`main`) | `0.1.1+26.3` | `26.3` (`~26.3`) | 25 | `fabric-loom` `1.19-SNAPSHOT` (unobfuscated) | `>=0.20.1` | `0.166.2+26.3` | `21.0.2` | `b16013f` |
| `26.4` | `0.1.1+26.4` | `26.4` (`~26.4`) | 25 | `fabric-loom` `1.19-SNAPSHOT` (unobfuscated) | `>=0.20.1` | `0.169.2+26.4` | `22.0.0-beta.2` | `08b3679` |

### Branche NeoForge (ModDevGradle `2.0.150`)
| Branch | Wersja moda | Minecraft | Java | NeoForge | Metadane / AT | Katalog `run` | Commit bazowy |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `1.21.1-neoforge` | `0.1.1+1.21.1` | `1.21.1` | 21 | `21.1.268` | `neoforge.mods.toml` (`modLoader="javafml"`, `loaderVersion="[1,)"`, `logoFile`) + `META-INF/accesstransformer.cfg` | `run/neoforge-1.21.1` | `c112768` |
| `26.3-neoforge` | `0.1.1+26.3` | `26.3` | 25 | `26.3.0.119` | `neoforge.mods.toml` (`iconFile`, bez wymaganego AT) | `run/neoforge` | `494712b` |
| `26.4-neoforge` | `0.1.1+26.4` | `26.4` | 25 | `26.4.0.25-beta` | `neoforge.mods.toml` (`iconFile`, bez wymaganego AT) | `run/neoforge-26.4` | `acf07b0` |

> **Uwaga dot. zależności w `build.gradle`:** `1.21.1` wymaga pluginu `net.fabricmc.fabric-loom-remap`, jawnych `mappings loom.officialMojangMappings()` oraz konfiguracji `modImplementation` / `modCompileOnly`. Linie `26.x` używają `net.fabricmc.fabric-loom` bez remappingu (`implementation` / `clientCompileOnly`).

---

## 2. Rejestracja cech worldgenu (`Feature` i JSON)

| Obszar | `1.21.1` i `26.1` | `main` (`26.3`) i `26.4` |
| :--- | :--- | :--- |
| Klasa bazowa cech (`AlpineTarnFeature`, `CliffFaceFeature`, `IceFloeFeature`) | `Feature<NoneFeatureConfiguration>` | Bezgeneryczny `Feature` z kodekiem `CODEC` |
| Klucz rejestru w `Outflow` | `ResourceKey<ConfiguredFeature<?, ?>>` (`Registries.CONFIGURED_FEATURE`) | `ResourceKey<Feature>` (`Registries.FEATURE`) |
| Rejestracja w `onInitialize()` | `BuiltInRegistries.FEATURE` | `BuiltInRegistries.FEATURE_TYPE` (`*.CODEC`) |
| Pliki datapacka | `data/outflow/worldgen/configured_feature/*.json` z `"config": {}` | `data/outflow/worldgen/feature/*.json` |

> **Dobór biomów Overworldu (wszystkie 4 branche: `1.21.1` `2b843d3`, `26.1` `c76bdc6`, `main` `934777b`, `26.4` `542a15d`):** W `Outflow.onInitialize()` selektor `ALPINE_TARN_PLACED`, `CLIFF_FACE_PLACED` i `ICE_FLOE_PLACED` łączy `BiomeSelectors.foundInOverworld()`, `BiomeTags.IS_OVERWORLD` oraz `ConventionalBiomeTags.IS_OVERWORLD` (z zabezpieczeniem `Level.OVERWORLD` w `place(...)` każdej z trzech cech), dzięki czemu cechy Outflow generują się spójnie również w biomach dodawanych po inicjalizacji `LevelStem` przez Lithostitched/TerraBlender (np. Nature's Spirit).

---

## 3. Próbkowanie wysokości terenu (`FastHeightSampler`)

| Wersja | Źródło funkcji gęstości | Estymacja 2D (`prelim`) | Fallback dla innych generatorów |
| :--- | :--- | :--- | :--- |
| `1.21.1` | `randomState.router().initialDensityWithoutJaggedness()` + `finalDensity()` (owinięte `ColumnCache2D`/`PointCache3D`) + `MutableFunctionContext` | Brak `preliminarySurfaceLevel()` w `NoiseRouter` — `computePreliminarySurfaceLevel()` z wyszukiwaniem binarnym (dla >16 kroków, próg `> 0.390625`, krok `noiseSettings.getCellHeight()`) i per-wątkowym cache `prelimCacheKeys/Vals` | `fallbackGenerator.getBaseHeight(...)` |
| `26.1` | `randomState.router().preliminarySurfaceLevel()` + `finalDensity()` (owinięte `ColumnCache2D`/`PointCache3D`) + `RandomStateMixin` (`OutflowRandomStateAccess`) + `MutableFunctionContext` | Wyszukiwanie binarne `FindTopSurface` (`PRELIM_MODE_FTS_BINARY`) lub fallback `router.depth()` (`PRELIM_MODE_DEPTH_BINARY` przy kompilacji C2ME DFC) dla dużych zakresów >16 kroków (np. Lithosphere `640..-64`), w innym razie bezpośrednie `prelimDensity.compute(...)`; buforowane w `prelimCacheKeys/Vals` | `fallbackGenerator.getBaseHeight(...)` |
| `main` (`26.3`) | `generatorSettings.noiseRouter()` + `SamplerContext` + `DensitySamplerSet` / `DensitySampler.Bound` | `aquifers().map(Aquifer.Config::surfaceLevel).orElse(router.chunkSurfaceLevel())` | `fallbackGenerator.getBaseHeight(...)` |
| `26.4` | Jak w `26.3` (`DensitySamplerSet` / `DensitySampler.Bound`) | Jak w `26.3` | `fallbackGenerator.getFirstFreeHeight(...)` |

---

## 4. Biomy, chunki, bloki i rejestry

### Cache i interfejsy biomów
- **`1.21.1` i `26.1`:** Brak `BiomeSource.createCachingResolver(randomState)` — dodano własny bezblokadowy cache `CachingBiomeResolver` (4096 wpisów) używany w 16 klasach worldgenu.
- **`main` (`26.3`):** Natywny `BiomeResolver` zwracany przez `chunkGenerator.getBiomeSource().createCachingResolver(randomState)`.
- **`26.4`:** Interfejs zmieniony na `NoiseBiomeResolver`; w `CliffFacePhase` zastąpiono `chunk.getNoiseBiome(...)` przez `chunk.getBiome(lx, topY, lz)`, a w `ChunkColumnUtil.setBiomeColumnUpwardsFast` zastosowano `biomes.acquire()` / `biomes.fillUnchecked(...)` / `biomes.release()`.

### Różnice specyficzne dla `1.21.1`
- **Identyfikatory i rejestry (`Outflow`, `MegaPresetDetector`, placery/carvery):**
  - `ResourceLocation` zamiast `Identifier` (`ResourceLocation.fromNamespaceAndPath(...)`).
  - `registry(...)` / `registryOrThrow(...)` / `getHolder(...)` / `getHolderOrThrow(...)` zamiast `lookup(...)` / `lookupOrThrow(...)` / `get(...)` / `getOrThrow(...)`, oraz `key.location()` zamiast `key.identifier()`.
- **Wysokość i sekcje (`ChunkAccess` / `LevelHeightAccessor`):**
  - `getMinBuildHeight()`, `getMaxBuildHeight()`, `getMinSection()` zamiast `getMinY()`, `getMaxY()`, `getMinSectionY()`.
- **Manipulacja blokami:**
  - `ChunkAccess.setBlockState(pos, state, false)` zamiast flagi numerycznej `2`.
  - Dodano `ChunkColumnUtil.isSolidRender(BlockState)` delegujące do `state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)`.
  - `BlockBehaviour.Properties`: `noCollission()` (podwójne `s`) i brak `.setId(markerKey)`.
  - Usunięto odwołania do zawartości z 1.21.4+: `Blocks.PALE_MOSS_BLOCK` (`SiaBlockPalette`, `LakeBedPalette`) oraz `Biomes.PALE_GARDEN` (`LakeBedTheme`).
  - `SiaSnowSurfaceGrid`: 1-argumentowe `biome.coldEnoughToSnow(pos)` zamiast `(pos, seaLevel)`.
  - `ChunkColumnUtil.canSupportSnowLayer`: tagi `BlockTags.SNOW_LAYER_CANNOT_SURVIVE_ON` oraz `BlockTags.SNOW_LAYER_CAN_SURVIVE_ON` zamiast `CANNOT_SUPPORT_SNOW_LAYER` / `SUPPORT_OVERRIDE_SNOW_LAYER`.

### Różnica rejestracji POI i komend w `26.4`
- W `Outflow.onInitialize()` wywołanie `PoiTypes.register(...)` w `26.4` nie przyjmuje już jako pierwszego argumentu `BuiltInRegistries.POINT_OF_INTEREST_TYPE`.
- W `OutflowRegionCommand` i `GlacierDiagnosticCommand` na `26.4` wymagany jest `net.minecraft.commands.arguments.FloatArgument` (implementujący `SerializableArgument`) zamiast surowego `FloatArgumentType` z Brigadiera.

---

## 5. Ochrona struktur (`StructureMixin`, `StructureCheckMixin`, `LakeStructureGuard`, `StructureGlacierRelocator`)

| Wersja | Sygnatura `Structure.generate(...)` | `StructureCheckMixin` (`dimension`) | Współrzędne `ChunkPos` | Odrzucenie / walidacja `StructureStart` |
| :--- | :--- | :--- | :--- | :--- |
| `1.21.1` | **10 arg.** — brak `Holder<Structure>`, `ResourceKey<Level>` i `Climate.Sampler` (wymiar z `LakeStructureGuard.currentCheckDimension()`) | `@Shadow @Final private ResourceKey<Level> dimension` | Pola `chunkPos.x`, `chunkPos.z` | `start != null && start.isValid()` -> `StructureStart.INVALID_START` |
| `26.1` | **12 arg.** — dochodzą `Holder<Structure>` i `ResourceKey<Level>`, brak `Climate.Sampler` | `@Shadow @Final private ResourceKey<Level> dimension` | Metody `chunkPos.x()`, `chunkPos.z()` | `start != null && start.isValid()` -> `StructureStart.INVALID_START` |
| `main` (`26.3`) | **13 arg.** — dochodzi `Climate.Sampler` | `@Shadow @Final private ResourceKey<Level> dimension` | Metody `chunkPos.x()`, `chunkPos.z()` | `start != null && start.isValid()` -> `StructureStart.INVALID_START` |
| `26.4` | **12 arg.** — `HolderGetter.Provider` zamiast `RegistryAccess`, usunięty `int references` | Pole `dimension` usunięte z `StructureCheck` — przechwytywane w `@Inject("<init>")` do `@Unique outflow$dimension` | Metody `chunkPos.x()`, `chunkPos.z()` | `start != null && !start.getPieces().isEmpty()` -> `null` |

---

## 6. Mixiny reguł powierzchniowych i `outflow.accesswidener`

| Wersja | `outflow.accesswidener` | Targety `LazyXZConditionAccessor` / `SteepSlopeMixin` | Implementacja `SteepSlopeMixin.compute()` |
| :--- | :--- | :--- | :--- |
| `1.21.1` | `v2 named`: `PoiTypes.register`, `SurfaceRules$Context` (+ `blockX`, `blockZ`, `chunk`), `SurfaceRules$LazyCondition`, `SurfaceRules$LazyXZCondition`, `DensityFunctions$Marker` (+ `Type`) | `SurfaceRules$LazyCondition` (deklaruje pole `context`) / `SurfaceRules$Context$SteepMaterialCondition` | Symetryczne porównanie `WORLD_SURFACE_WG` dla N/S i W/E względem `STEEP_THRESHOLD = 4` (naprawa MC-258859) |
| `26.1` | `v2 official`: `PoiTypes.register`, `SurfaceRules$Context` (+ `blockX`, `blockZ`, `chunk`), `SurfaceRules$LazyCondition`, `SurfaceRules$LazyXZCondition`, `DensityFunctions$FindTopSurface`, `DensityFunctions$Marker` (+ `Type`), `DensityFunctions$Constant`, `DensityFunctions$EndIslandDensityFunction` | `SurfaceRules$LazyCondition` (deklaruje pole `context`) / `SurfaceRules$Context$SteepMaterialCondition` | Jak wyżej (bezpośrednio na `SurfaceRules.Context`) |
| `main` (`26.3`) i `26.4` | Pusty (`accessWidener v2 official`) | `MaterialRuleContext.LazyXZCondition` / `SteepCondition$1` | Bezpośredni odczyt `context.surfaceGradientX()` i `context.surfaceGradientZ()` |

> Dodatkowo w `1.21.1` (`outflow.mixins.json` i `outflow.client.mixins.json`) `compatibilityLevel` ustawiono na `JAVA_21` (na `26.x` jest `JAVA_25`), w `1.21.1`, `26.1` i `26.4` `LevelLoadingScreenMixin` przeniesiono w `outflow.mixins.json` do sekcji `"client"`, a w `26.1` dodano [`RandomStateMixin`](file:///S:/mody/outflow-0.0.1-Alpha.6/src/main/java/com/k8bus/outflow/mixin/RandomStateMixin.java) (`priority = 500`) wiążący czyste AST `preliminarySurfaceLevel` i `finalDensity` z `NoiseGeneratorSettings` w razie kompilacji `NoiseRouter` przez C2ME DFC.

---

## 7. GUI klienta (`OutflowConfigScreen` i `LevelLoadingScreenMixin`)

| Element | `1.21.1` | `26.1` | `main` (`26.3`) | `26.4` |
| :--- | :--- | :--- | :--- | :--- |
| Kontekst rysowania | `GuiGraphics` | `GuiGraphicsExtractor` | `GuiGraphicsExtractor` | `GuiGraphicsExtractor` |
| Renderowanie ekranu i wpisów listy | `render(graphics, mouseX, mouseY, partialTick)` i `Entry.render(graphics, index, top, left, width, height, ...)` | `extractRenderState(extractor, mouseX, mouseY, partialTick)` i `extractContent(extractor, mouseX, mouseY, hovered, partialTick)` | Jak w `26.1` | `extractRenderState(extractor)` i `extractContent(extractor, hovered)` (pozycja kursora przez `extractor.mouseX()` / `mouseY()`) |
| `LevelLoadingScreenMixin` | `@Inject(method = "render", ...)` + `drawCenteredString` | `@Inject(method = "extractRenderState", ...)` (`4` parametry + `CallbackInfo`) + `centeredText` | Jak w `26.1` | `@Inject(method = "extractRenderState", ...)` (`GuiGraphicsExtractor extractor, CallbackInfo ci`) + `centeredText` |
| Tooltipy etykiet | `setTooltipForNextRenderPass(...)` | `extractor.setTooltipForNextFrame(...)` | `extractor.setTooltipForNextFrame(...)` | `extractor.setTooltipForNextFrame(...)` |
| `CycleButton.builder` | `builder(fn).withValues(...).withInitialValue(...)` | `builder(fn, initialValue).withValues(...)` | `builder(fn, initialValue).withValues(...)` | `builder(fn, initialValue).withValues(...)` |
| Zamykanie ekranu (`onClose`) | `this.minecraft.setScreen(this.parent)` | `this.minecraft.setScreen(this.parent)` | `this.minecraft.gui.setScreen(this.parent)` | `this.minecraft.gui.setScreen(this.parent)` |

---

## 8. Porty NeoForge (`1.21.1-neoforge`, `26.3-neoforge`, `26.4-neoforge`)

| Obszar | `1.21.1-neoforge` | `26.3-neoforge` i `26.4-neoforge` |
| :--- | :--- | :--- |
| Punkt wejścia i rejestry (`Outflow`) | `@Mod(Outflow.MOD_ID)` + `DeferredRegister`: `BLOCKS`, `POI_TYPES`, `Registries.FEATURE` (`Feature<NoneFeatureConfiguration>`), `BIOME_MODIFIER_SERIALIZERS` | `@Mod(Outflow.MOD_ID)` + `DeferredRegister`: `BLOCKS`, `POI_TYPES`, `Registries.FEATURE_TYPE` (`MapCodec<? extends Feature>`), `BIOME_MODIFIER_SERIALIZERS` |
| Modyfikator biomów (`OutflowBiomeModifier`) | `modify(Holder<Biome>, Phase, Builder)` z `ResourceLocation`; dodaje `alpine_tarn_lake`, `cliff_face`, `ice_floe` dla `#minecraft:is_overworld` / `#c:is_overworld` i usuwa `spring_water` z gór | `modify(RegistryAccess, Holder<Biome>, Phase, Builder)` z `Identifier`; identyczna logika na `Tags.Biomes` + `BiomeTags` |
| Dane datapacka | `data/outflow/worldgen/configured_feature/*.json` + `data/outflow/neoforge/biome_modifier/outflow_worldgen.json` | `data/outflow/worldgen/feature/*.json` + `data/outflow/neoforge/biome_modifier/outflow_worldgen.json` |
| Access Transformer | `src/main/resources/META-INF/accesstransformer.cfg` (otwiera `SurfaceRules$Context` i pola `blockX`/`blockZ`/`chunk`, `LazyCondition`/`LazyXZCondition`, `DensityFunctions$Marker` + konstruktor i `Marker$Type`) | Brak (niepotrzebny na `26.3` / `26.4`) |
| Klient i konfiguracja | Scalony `src/main/java` z `@Mod(value = Outflow.MOD_ID, dist = Dist.CLIENT)` w `OutflowClient` (`IConfigScreenFactory`), `LevelLoadingScreenMixin` w `"client"` w `outflow.mixins.json`, `FMLPaths.CONFIGDIR`, `ModList.get()` | Jak w `1.21.1-neoforge` (`compatibilityLevel = JAVA_25` w `outflow.mixins.json`; komendy `26.4` używają `FloatArgument`) |
| Zdarzenia serwera i komend | `NeoForge.EVENT_BUS`: `ServerStartingEvent`, `OnDatapackSyncEvent` (`getPlayer() == null`), `RegisterCommandsEvent` | Jak w `1.21.1-neoforge` |
