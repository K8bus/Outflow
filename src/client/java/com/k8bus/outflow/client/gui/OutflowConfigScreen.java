package com.k8bus.outflow.client.gui;

import com.k8bus.outflow.config.FeatureConfig;
import com.k8bus.outflow.config.GlacierConfig;
import com.k8bus.outflow.config.LakeConfig;
import com.k8bus.outflow.config.MainConfig;
import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.config.RiverConfig;
import com.k8bus.outflow.config.ScalePreset;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * Ekran konfiguracji Outflow w grze (otwierany przez Mod Menu, gdy jest zainstalowany).
 * Oferuje uproszczony widok {@code Basic} oparty o presety oraz szczegółowy tryb {@code Advanced}.
 * Edytuje kopie robocze wszystkich plików z {@code config/outflow/*.json} i zapisuje je
 * atomowo po kliknięciu "Save &amp; Close", jednocześnie odświeżając flagi runtime oraz cache regionów.
 */
public final class OutflowConfigScreen extends Screen {
	private enum Category {
		GENERAL("General"),
		GLACIERS("Glaciers"),
		LAKES("Lakes"),
		RIVERS("Rivers"),
		FEATURES("Features");

		final String label;

		Category(String label) {
			this.label = label;
		}
	}

	private enum LakePreset {
		OFF("OFF"),
		RARE("RARE"),
		NORMAL("NORMAL"),
		ABUNDANT("ABUNDANT"),
		CUSTOM("CUSTOM");

		final String label;

		LakePreset(String label) {
			this.label = label;
		}
	}

	private enum GlacierPreset {
		OFF("OFF"),
		LIGHT("LIGHT"),
		NORMAL("NORMAL"),
		HEAVY("HEAVY"),
		CUSTOM("CUSTOM");

		final String label;

		GlacierPreset(String label) {
			this.label = label;
		}
	}

	private static final int BASIC_HEADER_HEIGHT = 50;
	private static final int ADVANCED_HEADER_HEIGHT = 74;
	private static final int FOOTER_HEIGHT = 36;
	private static final int ROW_HEIGHT = 26;

	private final Screen parent;
	private final List<Category> visibleCategories;

	private MainConfig draftMain;
	private GlacierConfig draftGlaciers;
	private LakeConfig draftLakes;
	private RiverConfig draftRivers;
	private FeatureConfig draftFeatures;

	private boolean advancedMode = false;
	private Category activeCategory = Category.GENERAL;
	private OutflowConfigWidgets.ConfigList list;
	private Button basicModeButton;
	private Button advancedModeButton;
	private final List<Button> tabButtons = new ArrayList<>();

	public OutflowConfigScreen(Screen parent) {
		super(Component.literal("Outflow Configuration"));
		this.parent = parent;
		List<Category> cats = new ArrayList<>();
		cats.add(Category.GENERAL);
		cats.add(Category.GLACIERS);
		cats.add(Category.LAKES);
		if (RegionProfile.ENABLE_RIVERS) {
			cats.add(Category.RIVERS);
		}
		cats.add(Category.FEATURES);
		this.visibleCategories = List.copyOf(cats);
		loadDraftsFromCurrentConfig();
	}

	private void loadDraftsFromCurrentConfig() {
		this.draftMain = OutflowConfig.copyOf(OutflowConfig.main(), MainConfig.class);
		this.draftGlaciers = OutflowConfig.copyOf(OutflowConfig.glaciers(), GlacierConfig.class);
		this.draftLakes = OutflowConfig.copyOf(OutflowConfig.lakes(), LakeConfig.class);
		this.draftRivers = OutflowConfig.copyOf(OutflowConfig.rivers(), RiverConfig.class);
		this.draftFeatures = OutflowConfig.copyOf(OutflowConfig.features(), FeatureConfig.class);
	}

	@Override
	protected void init() {
		this.tabButtons.clear();

		int modeGap = 6;
		int modeWidth = Math.min(130, (Math.min(this.width - 20, 420) - modeGap) / 2);
		int modeStartX = (this.width - (modeWidth * 2 + modeGap)) / 2;
		int modeY = 24;

		this.basicModeButton = Button.builder(Component.literal("Basic"), btn -> setAdvancedMode(false))
				.bounds(modeStartX, modeY, modeWidth, 20)
				.tooltip(Tooltip.create(Component.literal("Simple preset-based settings for terrain scale, lakes, glaciers, and core toggles.")))
				.build();
		this.basicModeButton.active = this.advancedMode;
		this.addRenderableWidget(this.basicModeButton);

		this.advancedModeButton = Button.builder(Component.literal("Advanced"), btn -> setAdvancedMode(true))
				.bounds(modeStartX + modeWidth + modeGap, modeY, modeWidth, 20)
				.tooltip(Tooltip.create(Component.literal("Full control over physics multipliers, threads, and AUTO preset detection rules.")))
				.build();
		this.advancedModeButton.active = !this.advancedMode;
		this.addRenderableWidget(this.advancedModeButton);

		int headerHeight = this.advancedMode ? ADVANCED_HEADER_HEIGHT : BASIC_HEADER_HEIGHT;
		if (this.advancedMode) {
			int tabCount = this.visibleCategories.size();
			int tabGap = 4;
			int maxTotalTabWidth = Math.min(this.width - 20, 420);
			int tabWidth = Math.max(54, (maxTotalTabWidth - tabGap * (tabCount - 1)) / tabCount);
			int totalTabWidth = tabWidth * tabCount + tabGap * (tabCount - 1);
			int tabStartX = (this.width - totalTabWidth) / 2;
			int tabY = 48;

			for (int i = 0; i < tabCount; i++) {
				Category category = this.visibleCategories.get(i);
				int x = tabStartX + i * (tabWidth + tabGap);
				Button button = Button.builder(Component.literal(category.label), btn -> selectCategory(category))
						.bounds(x, tabY, tabWidth, 20)
						.build();
				button.active = (category != this.activeCategory);
				this.tabButtons.add(button);
				this.addRenderableWidget(button);
			}
		}

		int listHeight = Math.max(40, this.height - headerHeight - FOOTER_HEIGHT);
		this.list = new OutflowConfigWidgets.ConfigList(this.minecraft, this.font, this.width, listHeight, headerHeight, ROW_HEIGHT);
		this.addRenderableWidget(this.list);
		populateListForActiveView();

		int footerY = this.height - 28;
		int buttonGap = 6;
		int footerMaxWidth = Math.min(this.width - 20, 420);
		int buttonWidth = Math.max(66, (footerMaxWidth - buttonGap * 3) / 4);
		int totalFooterWidth = buttonWidth * 4 + buttonGap * 3;
		int footerStartX = (this.width - totalFooterWidth) / 2;

		String resetLabel = this.advancedMode ? "Reset Tab" : "Reset All";
		String resetTip = this.advancedMode
				? "Reset all options in the current tab to default values."
				: "Reset all presets and toggles to default values.";
		this.addRenderableWidget(Button.builder(Component.literal(resetLabel), btn -> resetActiveView())
				.bounds(footerStartX, footerY, buttonWidth, 20)
				.tooltip(Tooltip.create(Component.literal(resetTip)))
				.build());

		this.addRenderableWidget(Button.builder(Component.literal("Reload"), btn -> reloadFromDisk())
				.bounds(footerStartX + (buttonWidth + buttonGap), footerY, buttonWidth, 20)
				.tooltip(Tooltip.create(Component.literal("Reload all config/outflow/*.json files from disk.")))
				.build());

		this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, btn -> onClose())
				.bounds(footerStartX + (buttonWidth + buttonGap) * 2, footerY, buttonWidth, 20)
				.build());

		this.addRenderableWidget(Button.builder(Component.literal("Save & Close"), btn -> saveAndClose())
				.bounds(footerStartX + (buttonWidth + buttonGap) * 3, footerY, buttonWidth, 20)
				.tooltip(Tooltip.create(Component.literal("Save changes to config/outflow/*.json and clear region caches for newly generated chunks.")))
				.build());
	}

	private void setAdvancedMode(boolean advanced) {
		if (this.advancedMode == advanced) {
			return;
		}
		this.advancedMode = advanced;
		this.rebuildWidgets();
	}

	private void selectCategory(Category category) {
		if (this.activeCategory == category) {
			return;
		}
		this.activeCategory = category;
		for (int i = 0; i < this.tabButtons.size() && i < this.visibleCategories.size(); i++) {
			this.tabButtons.get(i).active = (this.visibleCategories.get(i) != this.activeCategory);
		}
		populateListForActiveView();
		if (this.list != null) {
			this.list.setScrollAmount(0.0);
		}
	}

	private void resetActiveView() {
		if (!this.advancedMode) {
			this.draftMain = new MainConfig();
			this.draftGlaciers = new GlacierConfig();
			this.draftLakes = new LakeConfig();
			this.draftRivers = new RiverConfig();
			this.draftFeatures = new FeatureConfig();
		} else {
			switch (this.activeCategory) {
				case GENERAL -> this.draftMain = new MainConfig();
				case GLACIERS -> this.draftGlaciers = new GlacierConfig();
				case LAKES -> this.draftLakes = new LakeConfig();
				case RIVERS -> this.draftRivers = new RiverConfig();
				case FEATURES -> this.draftFeatures = new FeatureConfig();
			}
		}
		populateListForActiveView();
	}

	private void reloadFromDisk() {
		OutflowConfig.reload();
		loadDraftsFromCurrentConfig();
		populateListForActiveView();
	}

	private void saveAndClose() {
		OutflowConfig.applyAndSave(
				this.draftMain,
				this.draftGlaciers,
				this.draftLakes,
				this.draftRivers,
				this.draftFeatures
		);
		onClose();
	}

	@Override
	public void onClose() {
		if (this.minecraft != null) {
			this.minecraft.gui.setScreen(this.parent);
		}
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor extractor, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(extractor, mouseX, mouseY, partialTick);
		extractor.centeredText(this.font, this.title, this.width / 2, 10, 0xFFFFFFFF);

		// Subtelna linia podkreślająca aktywny tryb oraz aktywną zakładkę
		Button activeModeBtn = this.advancedMode ? this.advancedModeButton : this.basicModeButton;
		if (activeModeBtn != null) {
			extractor.fill(
					activeModeBtn.getX(),
					activeModeBtn.getY() + activeModeBtn.getHeight() + 1,
					activeModeBtn.getX() + activeModeBtn.getWidth(),
					activeModeBtn.getY() + activeModeBtn.getHeight() + 3,
					0xFF55C4FF
			);
		}
		if (this.advancedMode) {
			int activeIndex = this.visibleCategories.indexOf(this.activeCategory);
			if (activeIndex >= 0 && activeIndex < this.tabButtons.size()) {
				Button activeBtn = this.tabButtons.get(activeIndex);
				extractor.fill(
						activeBtn.getX(),
						activeBtn.getY() + activeBtn.getHeight() + 1,
						activeBtn.getX() + activeBtn.getWidth(),
						activeBtn.getY() + activeBtn.getHeight() + 3,
						0xFF55C4FF
				);
			}
		}
	}

	private void populateListForActiveView() {
		if (this.list == null) {
			return;
		}
		this.list.clearAll();
		if (!this.advancedMode) {
			buildBasicEntries();
			return;
		}
		switch (this.activeCategory) {
			case GENERAL -> buildMainEntries();
			case GLACIERS -> buildGlacierEntries();
			case LAKES -> buildLakeEntries();
			case RIVERS -> buildRiverEntries();
			case FEATURES -> buildFeatureEntries();
		}
	}

	private void buildBasicEntries() {
		this.list.addHeader("World & Feature Presets");

		CycleButton<ScalePreset> scaleButton = CycleButton.<ScalePreset>builder(
						p -> Component.literal(p.name()),
						this.draftMain.preset
				)
				.withValues(ScalePreset.values())
				.displayOnlyValue()
				.create(0, 0, 140, 20, Component.literal("World Scale Preset"), (btn, val) -> this.draftMain.preset = val);
		addWidgetRow(
				"World Scale Preset",
				"AUTO detects terrain mods/datapacks automatically. VANILLA (512 / +/-176b), MEDIUM (512 / +/-240b), LARGE (1024 / +/-384b - Tectonic/Terratonic), MEGA (1024 / +/-512b - Lithosphere/JJ Thunder).",
				scaleButton
		);

		Button lakesPresetBtn = Button.builder(Component.literal(detectLakePreset().label), btn -> {
			LakePreset next = nextLakePreset(detectLakePreset());
			applyLakePreset(next);
			btn.setMessage(Component.literal(next.label));
		}).bounds(0, 0, 140, 20).build();
		addWidgetRow(
				"Lakes Preset",
				"Quick lake abundance preset (OFF, RARE, NORMAL, ABUNDANT). Fine-tuning multipliers in Advanced shows CUSTOM.",
				lakesPresetBtn
		);

		Button glaciersPresetBtn = Button.builder(Component.literal(detectGlacierPreset().label), btn -> {
			GlacierPreset next = nextGlacierPreset(detectGlacierPreset());
			applyGlacierPreset(next);
			btn.setMessage(Component.literal(next.label));
		}).bounds(0, 0, 140, 20).build();
		addWidgetRow(
				"Glaciers Preset",
				"Quick alpine glacier coverage preset (OFF, LIGHT, NORMAL, HEAVY). Fine-tuning sliders in Advanced shows CUSTOM.",
				glaciersPresetBtn
		);

		addBooleanRow(
				"Glacier World (Ice Age)",
				"Remove temperature and biome limits so the whole world is covered in snow, frozen lakes, and glaciers (including warm biomes and Stony Peaks).",
				this.draftGlaciers.glacierWorldEnabled,
				v -> this.draftGlaciers.glacierWorldEnabled = v
		);

		this.list.addHeader("Core Features");

		addBooleanRow(
				"Exposed Rock Cliffs",
				"Expose bare bedrock on steep mountain slopes and cliff faces.",
				this.draftFeatures.cliffFaceEnabled,
				v -> this.draftFeatures.cliffFaceEnabled = v
		);

		addBooleanRow(
				"Drifting Ice Floes",
				"Transform flat water ice sheets into polygonal drifting Voronoi ice floes.",
				this.draftFeatures.iceFloesEnabled,
				v -> this.draftFeatures.iceFloesEnabled = v
		);

		addBooleanRow(
				"Ice-Dammed Lakes",
				"Allow SIA glaciers to impound natural ice-dammed lakes inside blocked valleys.",
				this.draftGlaciers.iceDammedLakesEnabled,
				v -> this.draftGlaciers.iceDammedLakesEnabled = v
		);

		addBooleanRow(
				"Calving Cliffs",
				"Form steep Perito Moreno-style calving ice cliffs where glaciers meet deep water.",
				this.draftGlaciers.calvingCliffsEnabled,
				v -> this.draftGlaciers.calvingCliffsEnabled = v
		);

		addBooleanRow(
				"Glacial Moulins",
				"Carve vertical glacial moulin shafts plunging straight through ice and bedrock into underground caves.",
				this.draftGlaciers.moulinsEnabled,
				v -> this.draftGlaciers.moulinsEnabled = v
		);

		addBooleanRow(
				"Structure Guard",
				"Protect villages and surface structures from being flooded or overridden by Outflow lakes and glaciers.",
				this.draftMain.structureGuardEnabled,
				v -> this.draftMain.structureGuardEnabled = v
		);

		this.list.addNote("Open Advanced above for individual multipliers, smoothing, threads, and AUTO detection rules.");
	}

	private LakePreset detectLakePreset() {
		if (!this.draftLakes.enabled) {
			return LakePreset.OFF;
		}
		if (approx(this.draftLakes.densityScale, 0.55f)
				&& approx(this.draftLakes.depthScale, 0.90f)
				&& approx(this.draftLakes.spacingScale, 1.35f)) {
			return LakePreset.RARE;
		}
		if (approx(this.draftLakes.densityScale, 1.00f)
				&& approx(this.draftLakes.depthScale, 1.00f)
				&& approx(this.draftLakes.spacingScale, 1.00f)) {
			return LakePreset.NORMAL;
		}
		if (approx(this.draftLakes.densityScale, 1.65f)
				&& approx(this.draftLakes.depthScale, 1.15f)
				&& approx(this.draftLakes.spacingScale, 0.70f)) {
			return LakePreset.ABUNDANT;
		}
		return LakePreset.CUSTOM;
	}

	private static LakePreset nextLakePreset(LakePreset current) {
		return switch (current) {
			case OFF -> LakePreset.RARE;
			case RARE -> LakePreset.NORMAL;
			case NORMAL -> LakePreset.ABUNDANT;
			case ABUNDANT -> LakePreset.OFF;
			case CUSTOM -> LakePreset.NORMAL;
		};
	}

	private void applyLakePreset(LakePreset preset) {
		switch (preset) {
			case OFF -> this.draftLakes.enabled = false;
			case RARE -> {
				this.draftLakes.enabled = true;
				this.draftLakes.densityScale = 0.55f;
				this.draftLakes.depthScale = 0.90f;
				this.draftLakes.spacingScale = 1.35f;
			}
			case NORMAL -> {
				this.draftLakes.enabled = true;
				this.draftLakes.densityScale = 1.00f;
				this.draftLakes.depthScale = 1.00f;
				this.draftLakes.spacingScale = 1.00f;
			}
			case ABUNDANT -> {
				this.draftLakes.enabled = true;
				this.draftLakes.densityScale = 1.65f;
				this.draftLakes.depthScale = 1.15f;
				this.draftLakes.spacingScale = 0.70f;
			}
			case CUSTOM -> {
			}
		}
	}

	private GlacierPreset detectGlacierPreset() {
		if (!this.draftGlaciers.enabled) {
			return GlacierPreset.OFF;
		}
		if (approx(this.draftGlaciers.wallHeightScale, 0.80f)
				&& approx(this.draftGlaciers.accumulationScale, 0.75f)
				&& approx(this.draftGlaciers.elaOffsetBlocks, 10.0f)) {
			return GlacierPreset.LIGHT;
		}
		if (approx(this.draftGlaciers.wallHeightScale, 1.00f)
				&& approx(this.draftGlaciers.accumulationScale, 1.00f)
				&& approx(this.draftGlaciers.elaOffsetBlocks, 0.0f)) {
			return GlacierPreset.NORMAL;
		}
		if (approx(this.draftGlaciers.wallHeightScale, 1.35f)
				&& approx(this.draftGlaciers.accumulationScale, 1.40f)
				&& approx(this.draftGlaciers.elaOffsetBlocks, -12.0f)) {
			return GlacierPreset.HEAVY;
		}
		return GlacierPreset.CUSTOM;
	}

	private static GlacierPreset nextGlacierPreset(GlacierPreset current) {
		return switch (current) {
			case OFF -> GlacierPreset.LIGHT;
			case LIGHT -> GlacierPreset.NORMAL;
			case NORMAL -> GlacierPreset.HEAVY;
			case HEAVY -> GlacierPreset.OFF;
			case CUSTOM -> GlacierPreset.NORMAL;
		};
	}

	private void applyGlacierPreset(GlacierPreset preset) {
		switch (preset) {
			case OFF -> this.draftGlaciers.enabled = false;
			case LIGHT -> {
				this.draftGlaciers.enabled = true;
				this.draftGlaciers.wallHeightScale = 0.80f;
				this.draftGlaciers.accumulationScale = 0.75f;
				this.draftGlaciers.elaOffsetBlocks = 10.0f;
			}
			case NORMAL -> {
				this.draftGlaciers.enabled = true;
				this.draftGlaciers.wallHeightScale = 1.00f;
				this.draftGlaciers.accumulationScale = 1.00f;
				this.draftGlaciers.elaOffsetBlocks = 0.0f;
			}
			case HEAVY -> {
				this.draftGlaciers.enabled = true;
				this.draftGlaciers.wallHeightScale = 1.35f;
				this.draftGlaciers.accumulationScale = 1.40f;
				this.draftGlaciers.elaOffsetBlocks = -12.0f;
			}
			case CUSTOM -> {
			}
		}
	}

	private static boolean approx(float a, float b) {
		return Math.abs(a - b) < 0.015f;
	}

	private void buildMainEntries() {
		this.list.addHeader("General & Scale Preset (outflow.json)");

		CycleButton<ScalePreset> presetButton = CycleButton.<ScalePreset>builder(
						p -> Component.literal(p.name()),
						this.draftMain.preset
				)
				.withValues(ScalePreset.values())
				.displayOnlyValue()
				.create(0, 0, 140, 20, Component.literal("Scale Preset"), (btn, val) -> this.draftMain.preset = val);
		addWidgetRow(
				"Scale Preset",
				"AUTO selects VANILLA, MEDIUM, LARGE, or MEGA from detected mods, datapacks, and world height.",
				presetButton
		);

		addFloatSliderRow(
				"Portal Flux Scale",
				"Scalar threshold multiplier for Peta/Mega cross-region portals (0.25x - 3.00x). Lower allows smaller glaciers/flows to cross region borders.",
				0.25f, 3.0f, 0.05f,
				this.draftMain.portalFluxScale,
				v -> String.format(Locale.ROOT, "%.2fx", v),
				v -> this.draftMain.portalFluxScale = v
		);

		addBooleanRow(
				"Structure Guard",
				"Protect villages and surface structures from being flooded or overridden by Outflow lakes and glaciers.",
				this.draftMain.structureGuardEnabled,
				v -> this.draftMain.structureGuardEnabled = v
		);

		addBooleanRow(
				"Remove Mountain Springs",
				"Removes vanilla water springs (spring_water) in mountain biomes so they don't disrupt Outflow hydrology. Requires game restart.",
				this.draftMain.removeMountainWaterSprings,
				v -> this.draftMain.removeMountainWaterSprings = v
		);

		addIntSliderRow(
				"Parallel Worker Threads",
				"Worker thread count for parallel terrain sampling (0 = AUTO: clamp(cores - 1, 2, 12); manual 1..32).",
				0, 32, 1,
				this.draftMain.parallelWorkerThreads,
				v -> v == 0 ? "AUTO" : Integer.toString(v),
				v -> this.draftMain.parallelWorkerThreads = v
		);

		this.list.addHeader("AUTO Preset Mega Detection");

		addBooleanRow(
				"Auto-Detect Mega Terrain",
				"Automatically switch AUTO preset to MEGA when a large-scale terrain mod or datapack is detected.",
				this.draftMain.autoDetectMega.enabled,
				v -> this.draftMain.autoDetectMega.enabled = v
		);

		addBooleanRow(
				"Detect by World Height",
				"Detect large-scale datapacks that override minecraft: namespace via raised Overworld height.",
				this.draftMain.autoDetectMega.detectByWorldHeight,
				v -> this.draftMain.autoDetectMega.detectByWorldHeight = v
		);

		addIntSliderRow(
				"Mega Min World Height",
				"Minimum Overworld height (in blocks) to trigger MEGA mode in AUTO preset (Vanilla = 384).",
				448, 4096, 64,
				this.draftMain.autoDetectMega.megaMinWorldHeight,
				v -> v + " blocks",
				v -> this.draftMain.autoDetectMega.megaMinWorldHeight = v
		);

		addListTextRow(
				"Mega Mod IDs",
				"Comma-separated Fabric mod IDs that automatically trigger MEGA preset in AUTO mode.",
				this.draftMain.autoDetectMega.modIds,
				parsed -> this.draftMain.autoDetectMega.modIds = parsed
		);

		addListTextRow(
				"Datapack Keywords",
				"Comma-separated keywords matched against registry namespaces and active server datapack names.",
				this.draftMain.autoDetectMega.datapackKeywords,
				parsed -> this.draftMain.autoDetectMega.datapackKeywords = parsed
		);

		this.list.addNote("Saved to config/outflow/*.json (Mountain Springs requires restart).");
	}

	private void buildGlacierEntries() {
		this.list.addHeader("SIA Alpine Glaciers (glaciers.json)");

		addBooleanRow(
				"Enable Glaciers",
				"Master toggle for 2D Shallow Ice Approximation (SIA) alpine glaciers.",
				this.draftGlaciers.enabled,
				v -> this.draftGlaciers.enabled = v
		);

		addFloatSliderRow(
				"Wall Height Scale",
				"Scalar multiplier for glacier wall height and ice thickness (0.25x - 3.00x).",
				0.25f, 3.0f, 0.05f,
				this.draftGlaciers.wallHeightScale,
				v -> String.format(Locale.ROOT, "%.2fx", v),
				v -> this.draftGlaciers.wallHeightScale = v
		);

		addFloatSliderRow(
				"Accumulation Scale",
				"Scalar multiplier for snow/firn mass-balance accumulation in the SIA solver (0.25x - 2.50x).",
				0.25f, 2.5f, 0.05f,
				this.draftGlaciers.accumulationScale,
				v -> String.format(Locale.ROOT, "%.2fx", v),
				v -> this.draftGlaciers.accumulationScale = v
		);

		addFloatSliderRow(
				"ELA Altitude Offset",
				"Equilibrium Line Altitude shift in blocks (-48 to +64). Negative lowers snowline (more ice); positive restricts glaciers to higher peaks.",
				-48.0f, 64.0f, 1.0f,
				this.draftGlaciers.elaOffsetBlocks,
				v -> String.format(Locale.ROOT, "%+.0f blocks", v),
				v -> this.draftGlaciers.elaOffsetBlocks = v
		);

		this.list.addHeader("Glacial Subsystems & Smoothing");

		addBooleanRow(
				"Glacier World (Ice Age)",
				"Remove temperature and biome limits so the whole world is covered in snow, frozen lakes, and glaciers (including warm biomes and Stony Peaks).",
				this.draftGlaciers.glacierWorldEnabled,
				v -> this.draftGlaciers.glacierWorldEnabled = v
		);

		addBooleanRow(
				"Lake Ice-Shoves",
				"Generate shoreline ice pressure ridges (ice-shoves) along frozen plains lakes.",
				this.draftGlaciers.iceShovesEnabled,
				v -> this.draftGlaciers.iceShovesEnabled = v
		);

		if (RegionProfile.ENABLE_RIVERS) {
			addBooleanRow(
					"3D Glacial Hydrology",
					"Solve and carve 3D supra-, en-, sub-, and proglacial GlaDS meltwater channels.",
					this.draftGlaciers.glacialHydrologyEnabled,
					v -> this.draftGlaciers.glacialHydrologyEnabled = v
			);
		}

		addBooleanRow(
				"Ice-Dammed Lakes",
				"Allow SIA glaciers to impound natural ice-dammed lakes inside blocked valleys.",
				this.draftGlaciers.iceDammedLakesEnabled,
				v -> this.draftGlaciers.iceDammedLakesEnabled = v
		);

		addBooleanRow(
				"Calving Cliffs",
				"Form steep Perito Moreno-style calving ice cliffs where glaciers meet deep water.",
				this.draftGlaciers.calvingCliffsEnabled,
				v -> this.draftGlaciers.calvingCliffsEnabled = v
		);

		addBooleanRow(
				"Glacial Moulins",
				"Carve vertical glacial moulin shafts plunging straight through ice and bedrock into underground caves.",
				this.draftGlaciers.moulinsEnabled,
				v -> this.draftGlaciers.moulinsEnabled = v
		);

		addBooleanRow(
				"Ice Layer Smoothing",
				"Smooth stepped glacial ice surfaces during Stage 1 post-processing.",
				this.draftGlaciers.iceLayerSmoothingEnabled,
				v -> this.draftGlaciers.iceLayerSmoothingEnabled = v
		);

		addBooleanRow(
				"Snow Layer Smoothing",
				"Smooth snow layer transitions (layers 1..7) across the Overworld during Stage 2 post-processing.",
				this.draftGlaciers.snowSmoothingEnabled,
				v -> this.draftGlaciers.snowSmoothingEnabled = v
		);
	}

	private void buildLakeEntries() {
		this.list.addHeader("Priority-Flood Natural Lakes (lakes.json)");

		addBooleanRow(
				"Enable Lakes",
				"Master toggle for Priority-Flood natural lakes at any altitude.",
				this.draftLakes.enabled,
				v -> this.draftLakes.enabled = v
		);

		addFloatSliderRow(
				"Lake Density Scale",
				"Scalar multiplier for lake budget and maximum lakes per grid cell (0.10x - 3.00x).",
				0.10f, 3.0f, 0.05f,
				this.draftLakes.densityScale,
				v -> String.format(Locale.ROOT, "%.2fx", v),
				v -> this.draftLakes.densityScale = v
		);

		addFloatSliderRow(
				"Lake Depth Scale",
				"Scalar multiplier for maximum lake depth relative to the active preset (0.25x - 2.00x).",
				0.25f, 2.0f, 0.05f,
				this.draftLakes.depthScale,
				v -> String.format(Locale.ROOT, "%.2fx", v),
				v -> this.draftLakes.depthScale = v
		);

		addFloatSliderRow(
				"Lake Spacing Scale",
				"Scalar multiplier for minimum dry-land separation between neighboring lakes (0.25x - 2.50x).",
				0.25f, 2.5f, 0.05f,
				this.draftLakes.spacingScale,
				v -> String.format(Locale.ROOT, "%.2fx", v),
				v -> this.draftLakes.spacingScale = v
		);

		this.list.addNote("Basin surface size follows the terrain valleys and active Scale Preset.");
	}

	private void buildRiverEntries() {
		this.list.addHeader("River Systems (rivers.json)");

		addBooleanRow(
				"Enable Rivers",
				"Master toggle for all custom Outflow river systems.",
				this.draftRivers.enabled,
				v -> this.draftRivers.enabled = v
		);

		addBooleanRow(
				"Regional & Coastal Rivers",
				"Generate regional rivers, coastal meanders, and lake spillover channels.",
				this.draftRivers.regionalRiversEnabled,
				v -> this.draftRivers.regionalRiversEnabled = v
		);

		addBooleanRow(
				"Legacy A* Outflow Rivers",
				"Enable the legacy A* lake outflow river system (disabled by default).",
				this.draftRivers.legacyOutflowRiversEnabled,
				v -> this.draftRivers.legacyOutflowRiversEnabled = v
		);

		this.list.addHeader("Channel Geometry");

		addFloatSliderRow(
				"Channel Width Scale",
				"Scalar multiplier for river channel width in hydraulic geometry (0.40x - 2.50x).",
				0.40f, 2.5f, 0.05f,
				this.draftRivers.widthScale,
				v -> String.format(Locale.ROOT, "%.2fx", v),
				v -> this.draftRivers.widthScale = v
		);

		addFloatSliderRow(
				"Channel Depth Scale",
				"Scalar multiplier for river channel depth in hydraulic geometry (0.40x - 2.50x).",
				0.40f, 2.5f, 0.05f,
				this.draftRivers.depthScale,
				v -> String.format(Locale.ROOT, "%.2fx", v),
				v -> this.draftRivers.depthScale = v
		);
	}

	private void buildFeatureEntries() {
		this.list.addHeader("Exposed Rock Cliffs (features.json)");

		addBooleanRow(
				"Enable Cliff Faces",
				"Expose bare bedrock on steep mountain slopes and cliff faces.",
				this.draftFeatures.cliffFaceEnabled,
				v -> this.draftFeatures.cliffFaceEnabled = v
		);

		addIntSliderRow(
				"Cliff Strip Depth",
				"Maximum depth of soft overburden stripped on steep cliffs in blocks (1 - 16).",
				1, 16, 1,
				this.draftFeatures.cliffStripDepth,
				v -> v + (v == 1 ? " block" : " blocks"),
				v -> this.draftFeatures.cliffStripDepth = v
		);

		this.list.addHeader("Drifting Ice Floes");

		addBooleanRow(
				"Enable Ice Floes",
				"Transform flat water ice sheets into polygonal drifting Voronoi ice floes.",
				this.draftFeatures.iceFloesEnabled,
				v -> this.draftFeatures.iceFloesEnabled = v
		);

		addFloatSliderRow(
				"Ice Floe Scale",
				"Scalar multiplier for Voronoi ice floe plate size (0.40x - 2.50x).",
				0.40f, 2.5f, 0.05f,
				this.draftFeatures.iceFloeScale,
				v -> String.format(Locale.ROOT, "%.2fx", v),
				v -> this.draftFeatures.iceFloeScale = v
		);
	}

	private void addBooleanRow(String label, String tooltipText, boolean initialValue, Consumer<Boolean> setter) {
		CycleButton<Boolean> toggle = CycleButton.onOffBuilder(initialValue)
				.displayOnlyValue()
				.create(0, 0, 140, 20, Component.literal(label), (btn, val) -> setter.accept(val));
		addWidgetRow(label, tooltipText, toggle);
	}

	private void addFloatSliderRow(
			String label,
			String tooltipText,
			float min,
			float max,
			float step,
			float initialValue,
			Function<Float, String> formatter,
			Consumer<Float> setter
	) {
		OutflowConfigWidgets.FloatSlider slider = new OutflowConfigWidgets.FloatSlider(
				0, 0, 140, 20, min, max, step, initialValue, formatter, setter
		);
		addWidgetRow(label, tooltipText, slider);
	}

	private void addIntSliderRow(
			String label,
			String tooltipText,
			int min,
			int max,
			int step,
			int initialValue,
			Function<Integer, String> formatter,
			Consumer<Integer> setter
	) {
		OutflowConfigWidgets.IntSlider slider = new OutflowConfigWidgets.IntSlider(
				0, 0, 140, 20, min, max, step, initialValue, formatter, setter
		);
		addWidgetRow(label, tooltipText, slider);
	}

	private void addListTextRow(
			String label,
			String tooltipText,
			List<String> initialValues,
			Consumer<List<String>> setter
	) {
		EditBox editBox = new EditBox(this.font, 0, 0, 165, 20, Component.literal(label));
		editBox.setMaxLength(512);
		editBox.setValue(String.join(", ", initialValues));
		editBox.setResponder(raw -> {
			List<String> parsed = Arrays.stream(raw.split(","))
					.map(s -> s.trim().toLowerCase(Locale.ROOT))
					.filter(s -> !s.isEmpty())
					.distinct()
					.toList();
			setter.accept(new ArrayList<>(parsed));
		});
		if (tooltipText != null && !tooltipText.isEmpty()) {
			editBox.setTooltip(Tooltip.create(Component.literal(tooltipText)));
		}
		this.list.addOptionRow(Component.literal(label), tooltipText, editBox, 165);
	}

	private void addWidgetRow(String label, String tooltipText, AbstractWidget widget) {
		if (tooltipText != null && !tooltipText.isEmpty()) {
			widget.setTooltip(Tooltip.create(Component.literal(tooltipText)));
		}
		this.list.addOptionRow(Component.literal(label), tooltipText, widget, 140);
	}
}
