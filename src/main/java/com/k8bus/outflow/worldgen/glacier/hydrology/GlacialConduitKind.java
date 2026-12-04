package com.k8bus.outflow.worldgen.glacier.hydrology;

/**
 * Rodzaj cieku w trójwymiarowym systemie hydrologii lodowca.
 */
public enum GlacialConduitKind {
	/** Rzeka na powierzchni lodowca (strefa ablacji, erozja termiczna {@code m_inc > m_surf}). */
	SUPRAGLACIAL,
	/** Rzeka wewnątrz bryły lodu (3D tunel {@code -∇_3D Φ} ze studnią moulin LEFM lub cut-and-closure). */
	ENGLACIAL,
	/** Rzeka pod lodowcem (dendrytyczny R-channel wg sprzężonego modelu GlaDS i potencjału Shreve'a). */
	SUBGLACIAL,
	/** Rzeka roztopowa wypływająca z bramy lodowcowej po przedpolu sandrowym (Shields + Leopold–Maddock). */
	PROGLACIAL_OUTWASH
}
