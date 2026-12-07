package com.k8bus.outflow.mixin;

import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.lake.LakeWaterworksCache;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mixin kliencki dla ekranu ładowania świata ({@link LevelLoadingScreen}).
 * Wyświetla graczowi bieżący status obliczeń hydrologicznych (waterworks) oraz lodowcowych (GlacierWorks)
 * wykonywanych w tle przez Outflow.
 */
@Mixin(LevelLoadingScreen.class)
public class LevelLoadingScreenMixin {
	/**
	 * Wstrzyknięcie na końcu metody {@code render}, które podczas trwających obliczeń
	 * hydrologicznych i lodowcowych dopisuje na ekranie ładowania liczbę aktywnych zadań i ich aktualny etap.
	 *
	 * @param graphics    kontekst rysowania GUI
	 * @param mouseX      współrzędna X kursora myszy
	 * @param mouseY      współrzędna Y kursora myszy
	 * @param partialTick ułamkowy postęp bieżącego ticku renderowania
	 * @param ci          kontekst wywołania wstrzyknięcia
	 */
	@Inject(method = "render", at = @At("TAIL"))
	public void onRender(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
		// Sprawdzenie, czy w tle aktywnie trwają obliczenia układów wodnych
		boolean isCalculatingWater = LakeWaterworksCache.calculatingWaterworks != null
				&& LakeWaterworksCache.calculatingWaterworks.get() > 0;
		boolean isCalculatingGlaciers = SiaGlacierField.calculatingGlacierworks != null
				&& SiaGlacierField.calculatingGlacierworks.get() > 0;

		if (isCalculatingWater) {
			Screen screen = (Screen) (Object) this;
			int tasks = LakeWaterworksCache.calculatingWaterworks.get();
			String status = LakeWaterworksCache.currentWaterworksStatus;
			// Złożenie komunikatu postępu i narysowanie go wyśrodkowanego poniżej środka ekranu
			String text = "Calculating waterworks [" + tasks + " tasks]: " + status;
			graphics.drawCenteredString(
					Minecraft.getInstance().font,
					text,
					screen.width / 2,
					screen.height / 2 + 70,
					-11141121
			);
		}
		if (isCalculatingGlaciers) {
			Screen screen = (Screen) (Object) this;
			int tasks = SiaGlacierField.calculatingGlacierworks.get();
			String status = SiaGlacierField.currentGlacierworksStatus;
			String text = "Calculating GlacierWorks [" + tasks + " tasks]: " + status;
			int y = isCalculatingWater ? screen.height / 2 + 82 : screen.height / 2 + 70;
			graphics.drawCenteredString(
					Minecraft.getInstance().font,
					text,
					screen.width / 2,
					y,
					-5570561
			);
		}
	}
}
