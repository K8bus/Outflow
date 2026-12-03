package com.k8bus.outflow.mixin;

import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

/**
 * Mixin zastępujący waniliowy warunek wykrywania stromych zboczy ({@code SteepCondition})
 * w regułach materiałów powierzchniowych. Zamiast oryginalnego sprawdzenia wykorzystuje
 * gradient powierzchni terenu z {@link MaterialRuleContext}.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.material.condition.SteepCondition$1")
public class SteepSlopeMixin {
	/** Minimalna wartość bezwzględna gradientu powierzchni (w osi X lub Z), powyżej której zbocze uznawane jest za strome. */
	private static final int STEEP_THRESHOLD = 4;

	/**
	 * Oblicza, czy bieżąca kolumna terenu leży na stromym zboczu,
	 * porównując bezwzględny gradient powierzchni w osiach X i Z z progiem {@link #STEEP_THRESHOLD}.
	 *
	 * @return {@code true}, jeśli nachylenie osiąga co najmniej próg stromości
	 */
	@Overwrite
	protected boolean compute() {
		MaterialRuleContext context = ((LazyXZConditionAccessor) this).Outflow$getContext();
		return Math.abs(context.surfaceGradientX()) >= STEEP_THRESHOLD
				|| Math.abs(context.surfaceGradientZ()) >= STEEP_THRESHOLD;
	}
}
