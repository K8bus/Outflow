package com.k8bus.outflow.worldgen.glacier.hydrology;

/**
 * Stałe fizyczne (SI) oraz kierunki sąsiedztwa 8-kierunkowego wykorzystywane przez 3-warstwowy solver
 * drenażu lodowcowego GlaDS.
 */
final class GlacialPhysicsConstants {
	/** Gęstość wody ciekłej ρ_w [kg/m³]. */
	static final double RHO_W = 1000.0;
	/** Gęstość lodu lodowcowego ρ_i [kg/m³]. */
	static final double RHO_I = 917.0;
	/** Przyspieszenie ziemskie g [m/s²]. */
	static final double G = 9.81;
	/** Ciepło utajone topnienia lodu L_f [J/kg]. */
	static final double L_F = 3.34e5;
	/** Współczynnik Clausiusa–Clapeyrona c_t [K/Pa]. */
	static final double C_T = 7.5e-8;
	/** Ciepło właściwe wody c_w [J/(kg·K)]. */
	static final double C_W = 4180.0;
	/** Wykładnik prawa płynięcia Glena n = 3. */
	static final double GLEN_N = 3.0;
	/** Parametr pełzania lodu umiarkowanego (0°C) A_Glen [Pa^-3 s^-1]. */
	static final double A_GLEN = 2.4e-24;
	/** Współczynnik zamykania kanału R-channel wg Nye'a: K_c = 2 A_Glen n^-n. */
	static final double K_C_CREEP = 2.0 * A_GLEN / 27.0;
	/** Krytyczna odporność lodu na kruche pękanie K_Ic [Pa·m^(1/2)] (0.1–0.4 MPa·m^(1/2)). */
	static final double K_IC_ICE = 2.2e5;
	/** Przewodność hydrauliczna burzliwego kanału Röthlisbergera k_c [m^(3/2) kg^(-1/2)]. */
	static final double K_CONDUIT = 0.085;
	/** Przewodność rozproszonej warstwy kawern (linked-cavity sheet) k_s. */
	static final double K_SHEET = 0.0045;
	/** Charakterystyczna wysokość nierówności podłoża h_r [m] dla kawern. */
	static final double CAVITY_H_R = 0.12;
	/** Charakterystyczna długość fali nierówności podłoża l_r [m] dla kawern. */
	static final double CAVITY_L_R = 2.0;
	/** Typowa prędkość poślizgu bazalnego u_b [m/s] (~60 m/rok). */
	static final double BASAL_SLIDE_U_B = 2.0e-6;
	/** Liczba iteracji sprzężonego solvera GlaDS (wystarcza do wyraźnego piractwa R-channels). */
	static final int GLADS_ITERATIONS = 5;

	static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
	static final double[] DIST8 = {
			1.0, 1.0, 1.0, 1.0,
			1.4142135623730951, 1.4142135623730951, 1.4142135623730951, 1.4142135623730951
	};

	private GlacialPhysicsConstants() {
	}
}
