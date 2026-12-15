package com.k8bus.outflow.client.gui;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jetbrains.annotations.Nullable;

/**
 * Współdzielone komponenty listy opcji, nagłówków, notatek oraz suwaków liczbowych
 * wykorzystywane przez ekran konfiguracji {@link OutflowConfigScreen}.
 */
final class OutflowConfigWidgets {
	private OutflowConfigWidgets() {
	}

	static final class ConfigList extends ContainerObjectSelectionList<ConfigEntry> {
		private final Screen screen;
		private final Font font;

		ConfigList(Screen screen, Minecraft minecraft, Font font, int width, int height, int y, int itemHeight) {
			super(minecraft, width, height, y, itemHeight);
			this.screen = screen;
			this.font = font;
			this.centerListVertically = false;
		}

		void clearAll() {
			this.clearEntries();
		}

		void addHeader(String title) {
			this.addEntry(new HeaderEntry(this.font, Component.literal(title)));
		}

		void addNote(String text) {
			this.addEntry(new NoteEntry(this.font, Component.literal(text)));
		}

		void addOptionRow(Component label, @Nullable String tooltipText, AbstractWidget control, int controlWidth) {
			this.addEntry(new OptionEntry(this.screen, this.font, label, tooltipText, control, controlWidth));
		}

		@Override
		public int getRowWidth() {
			return Math.min(360, this.width - 36);
		}
	}

	static final class FloatSlider extends AbstractSliderButton {
		private final float min;
		private final float max;
		private final float step;
		private final Function<Float, String> formatter;
		private final Consumer<Float> setter;
		private float currentValue;

		FloatSlider(
				int x,
				int y,
				int width,
				int height,
				float min,
				float max,
				float step,
				float initialValue,
				Function<Float, String> formatter,
				Consumer<Float> setter
		) {
			super(x, y, width, height, CommonComponents.EMPTY, normalize(initialValue, min, max));
			this.min = min;
			this.max = max;
			this.step = step;
			this.formatter = formatter;
			this.setter = setter;
			this.currentValue = snap(initialValue);
			updateMessage();
		}

		private static double normalize(float val, float min, float max) {
			if (max <= min) {
				return 0.0;
			}
			return Math.max(0.0, Math.min(1.0, (val - min) / (max - min)));
		}

		private float snap(float raw) {
			float clamped = Math.max(this.min, Math.min(this.max, raw));
			if (this.step > 0.0f) {
				clamped = this.min + Math.round((clamped - this.min) / this.step) * this.step;
				clamped = Math.max(this.min, Math.min(this.max, clamped));
			}
			float rounded = Math.round(clamped * 1000.0f) / 1000.0f;
			return rounded == 0.0f ? 0.0f : rounded;
		}

		@Override
		protected void updateMessage() {
			this.setMessage(Component.literal(this.formatter.apply(this.currentValue)));
		}

		@Override
		protected void applyValue() {
			float raw = (float) (this.min + this.value * (this.max - this.min));
			this.currentValue = snap(raw);
			this.setter.accept(this.currentValue);
			updateMessage();
		}
	}

	static final class IntSlider extends AbstractSliderButton {
		private final int min;
		private final int max;
		private final int step;
		private final Function<Integer, String> formatter;
		private final Consumer<Integer> setter;
		private int currentValue;

		IntSlider(
				int x,
				int y,
				int width,
				int height,
				int min,
				int max,
				int step,
				int initialValue,
				Function<Integer, String> formatter,
				Consumer<Integer> setter
		) {
			super(x, y, width, height, CommonComponents.EMPTY, normalize(initialValue, min, max));
			this.min = min;
			this.max = max;
			this.step = Math.max(1, step);
			this.formatter = formatter;
			this.setter = setter;
			this.currentValue = snap(initialValue);
			updateMessage();
		}

		private static double normalize(int val, int min, int max) {
			if (max <= min) {
				return 0.0;
			}
			return Math.max(0.0, Math.min(1.0, (double) (val - min) / (double) (max - min)));
		}

		private int snap(int raw) {
			int clamped = Math.max(this.min, Math.min(this.max, raw));
			int snapped = this.min + Math.round((float) (clamped - this.min) / this.step) * this.step;
			return Math.max(this.min, Math.min(this.max, snapped));
		}

		@Override
		protected void updateMessage() {
			this.setMessage(Component.literal(this.formatter.apply(this.currentValue)));
		}

		@Override
		protected void applyValue() {
			int raw = (int) Math.round(this.min + this.value * (this.max - this.min));
			this.currentValue = snap(raw);
			this.setter.accept(this.currentValue);
			updateMessage();
		}
	}

	abstract static class ConfigEntry extends ContainerObjectSelectionList.Entry<ConfigEntry> {
	}

	private static final class HeaderEntry extends ConfigEntry {
		private final Font font;
		private final Component title;

		HeaderEntry(Font font, Component title) {
			this.font = font;
			this.title = title;
		}

		@Override
		public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
			graphics.drawString(this.font, this.title, left + 2, top + height - 12, 0xFFFFDD66);
			graphics.fill(left, top + height - 2, left + width, top + height - 1, 0x55FFFFFF);
		}

		@Override
		public List<? extends GuiEventListener> children() {
			return List.of();
		}

		@Override
		public List<? extends NarratableEntry> narratables() {
			return List.of();
		}
	}

	private static final class NoteEntry extends ConfigEntry {
		private final Font font;
		private final Component note;

		NoteEntry(Font font, Component note) {
			this.font = font;
			this.note = note;
		}

		@Override
		public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
			List<FormattedCharSequence> lines = this.font.split(this.note, Math.max(80, width - 8));
			int totalHeight = lines.size() * 10;
			int startY = top + Math.max(2, (height - totalHeight) / 2);
			for (int i = 0; i < lines.size(); i++) {
				graphics.drawCenteredString(this.font, lines.get(i), left + width / 2, startY + i * 10, 0xFFAAAAAA);
			}
		}

		@Override
		public List<? extends GuiEventListener> children() {
			return List.of();
		}

		@Override
		public List<? extends NarratableEntry> narratables() {
			return List.of();
		}
	}

	private static final class OptionEntry extends ConfigEntry {
		private final Screen screen;
		private final Font font;
		private final Component label;
		@Nullable
		private final Component tooltip;
		private final AbstractWidget control;
		private final int controlWidth;

		OptionEntry(Screen screen, Font font, Component label, @Nullable String tooltipText, AbstractWidget control, int controlWidth) {
			this.screen = screen;
			this.font = font;
			this.label = label;
			this.tooltip = (tooltipText != null && !tooltipText.isEmpty()) ? Component.literal(tooltipText) : null;
			this.control = control;
			this.controlWidth = controlWidth;
		}

		@Override
		public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
			int actualControlWidth = Math.min(this.controlWidth, Math.max(96, width / 2));
			int controlX = left + width - actualControlWidth;
			int controlY = top + (height - this.control.getHeight()) / 2;

			this.control.setX(controlX);
			this.control.setY(controlY);
			this.control.setWidth(actualControlWidth);

			if (hovered) {
				graphics.fill(left - 2, top, left + width + 2, top + height, 0x22FFFFFF);
			}

			int textY = top + (height - 8) / 2;
			graphics.drawString(this.font, this.label, left + 2, textY, 0xFFEAEAEA);
			this.control.render(graphics, mouseX, mouseY, partialTick);

			// Pokaż podpowiedź również po najechaniu na etykietę po lewej stronie
			if (this.tooltip != null
					&& hovered
					&& mouseX >= left
					&& mouseX < controlX - 4
					&& mouseY >= top
					&& mouseY <= top + height) {
				this.screen.setTooltipForNextRenderPass(
						this.font.split(this.tooltip, 240)
				);
			}
		}

		@Override
		public List<? extends GuiEventListener> children() {
			return List.of(this.control);
		}

		@Override
		public List<? extends NarratableEntry> narratables() {
			return List.of(this.control);
		}
	}
}
