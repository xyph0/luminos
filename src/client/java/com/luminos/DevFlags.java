package com.luminos;

/** Developer switches (JVM properties, read once). None of them is needed in normal play. */
public final class DevFlags {
	/** -Dluminos.nopom: no parallax pipeline in the main pass. */
	public static final boolean NO_POM = System.getProperty("luminos.nopom") != null;
	/** -Dluminos.nosecond: shadow casters from the camera's own section list only. */
	public static final boolean NO_SECOND_LIST = System.getProperty("luminos.nosecond") != null;
	/** -Dluminos.dev.noshadow / nogbuf / nolight: skip a pass (performance measurements). */
	public static final boolean NO_SHADOW = System.getProperty("luminos.dev.noshadow") != null;
	public static final boolean NO_GBUFFER = System.getProperty("luminos.dev.nogbuf") != null;
	public static final boolean NO_LIGHT = System.getProperty("luminos.dev.nolight") != null;
	/** -Dluminos.nobobfix: use the projection without view bobbing for the shadow pass. */
	public static final boolean NO_BOB_FIX = System.getProperty("luminos.nobobfix") != null;

	private DevFlags() {}
}
