package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.config.MegaPresetDetector;
import net.minecraft.core.HolderGetter;

/**
 * Wyznacza profil skali niecek ({@link BasinProfile#MEGA} lub {@link BasinProfile#VANILLA})
 * za pośrednictwem centralnego {@link MegaPresetDetector} (uwzględniającego {@code config/outflow/outflow.json}
 * oraz automatyczną detekcję Tectonic, Lithosphere, Terratonic i JJ Thunder To The Max).
 */
public final class BasinProfileResolver {
	private BasinProfileResolver() {
	}

	/**
	 * Wyznacza i buforuje profil skali niecek ({@link BasinProfile#MEGA} lub {@link BasinProfile#VANILLA})
	 * dla bieżącego świata.
	 */
	public static BasinProfile resolveProfile(HolderGetter.Provider registryAccess, long seed) {
		return MegaPresetDetector.resolve(registryAccess, seed).mega()
				? BasinProfile.MEGA
				: BasinProfile.VANILLA;
	}
}
