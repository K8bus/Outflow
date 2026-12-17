package com.k8bus.outflow.mixin;

import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Wtyczka konfiguracyjna Mixinów Outflow warunkowo aktywująca integrację z opcjonalnymi modami
 * (m.in. Distant Horizons), aby Outflow uruchamiał się bezbłędnie także bez nich.
 */
public final class OutflowMixinPlugin implements IMixinConfigPlugin {
	private static final String DH_MIXIN_PREFIX = "com.k8bus.outflow.mixin.compat.dh.";
	private boolean distantHorizonsLoaded;

	@Override
	public void onLoad(String mixinPackage) {
		FabricLoader loader = FabricLoader.getInstance();
		this.distantHorizonsLoaded = loader.isModLoaded("distanthorizons");
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		if (mixinClassName.startsWith(DH_MIXIN_PREFIX)) {
			return this.distantHorizonsLoaded;
		}
		return true;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}
}
