package com.k8bus.outflow.mixin;

import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Akcesor udostępniający prywatne pole {@code context} z klasy {@link MaterialRuleContext.LazyXZCondition}.
 * Umożliwia innym mixinom (m.in. {@link SteepSlopeMixin}) odczyt kontekstu reguł powierzchniowych.
 */
@Mixin(MaterialRuleContext.LazyXZCondition.class)
public interface LazyXZConditionAccessor {
	/**
	 * Zwraca kontekst reguł materiałów powierzchniowych powiązany z tym warunkiem.
	 *
	 * @return obiekt {@link MaterialRuleContext}
	 */
	@Accessor("context")
	MaterialRuleContext Outflow$getContext();
}
