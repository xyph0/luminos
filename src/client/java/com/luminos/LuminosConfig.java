package com.luminos;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/** config/luminos.json: {"pack": "Name", "shadowDistance": 64} */
public class LuminosConfig {
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("luminos.json");
	public static final float MIN_SHADOW_DISTANCE = 16f, MAX_SHADOW_DISTANCE = 1024f, DEFAULT_SHADOW_DISTANCE = 64f;

	/** Old name of this mod: carry its config over once. */
	private static final Path LEGACY = FabricLoader.getInstance().getConfigDir().resolve("lumen.json");

	private static JsonObject read() {
		try {
			if (!Files.exists(FILE) && Files.exists(LEGACY)) Files.copy(LEGACY, FILE);
			JsonObject o = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
			migrate(o);
			return o;
		} catch (java.nio.file.NoSuchFileException e) {
			JsonObject o = new JsonObject();
			o.addProperty("pack", BundledPack.NAME);   // first run: the bundled shaderpack is on
			return o;
		} catch (Exception e) {
			return new JsonObject(); // corrupt config = defaults
		}
	}

	/** The shaderpack "Reimagined" of the early builds is now the bundled "Luminosity": carry the selection and its options over. */
	private static void migrate(JsonObject o) {
		try {
			if (o.has("pack") && o.get("pack").isJsonPrimitive() && o.get("pack").getAsString().equals("Reimagined")) o.addProperty("pack", BundledPack.NAME);
			if (o.has("options") && o.get("options").isJsonObject()) {
				JsonObject opts = o.getAsJsonObject("options");
				if (opts.has("Reimagined") && !opts.has(BundledPack.NAME)) opts.add(BundledPack.NAME, opts.remove("Reimagined"));
			}
		} catch (RuntimeException e) {
			// malformed entries are left as they are
		}
	}

	private static void write(JsonObject o) {
		try {
			Files.writeString(FILE, o.toString());
		} catch (IOException e) {
			throw new RuntimeException(e);
		}
	}

	public static String pack() {
		try {
			JsonObject o = read();
			return o.has("pack") && o.get("pack").isJsonPrimitive() ? o.get("pack").getAsString() : null;
		} catch (RuntimeException e) {
			return null; // wrong type in the file: behave as if no pack was chosen
		}
	}

	public static void setPack(String name) {
		JsonObject o = read();
		o.remove("pack");
		if (name != null) o.addProperty("pack", name);
		write(o);
	}

	/** Per-pack option override from config ("options": {"<pack>": {"<name>": value}}), or null. */
	public static Float option(String pack, String name) {
		try {
			JsonObject o = read();
			return o.getAsJsonObject("options").getAsJsonObject(pack).get(name).getAsFloat();
		} catch (Exception e) {
			return null;
		}
	}

	public static void setOption(String pack, String name, float value) {
		JsonObject o = read();
		JsonObject all = o.has("options") && o.get("options").isJsonObject() ? o.getAsJsonObject("options") : new JsonObject();
		JsonObject mine = all.has(pack) && all.get(pack).isJsonObject() ? all.getAsJsonObject(pack) : new JsonObject();
		mine.addProperty(name, value);
		all.add(pack, mine);
		o.add("options", all);
		write(o);
	}

	/** Blocks around the camera covered by the shadow map; the map size is fixed, so detail drops as this grows. */
	public static float shadowDistance() {
		float d = DEFAULT_SHADOW_DISTANCE;
		try {
			JsonObject o = read();
			if (o.has("shadowDistance") && o.get("shadowDistance").isJsonPrimitive()) d = o.get("shadowDistance").getAsFloat();
		} catch (RuntimeException e) {
			// wrong type or text in the file: keep the default
		}
		return Math.max(MIN_SHADOW_DISTANCE, Math.min(MAX_SHADOW_DISTANCE, d));
	}

	/** Sun angle quantum (radians) for the shadow map orientation; small = shadows follow the sun smoothly but edges crawl more. */
	public static float sunStep() {
		try {
			JsonObject o = read();
			if (o.has("sunStep") && o.get("sunStep").isJsonPrimitive()) return Math.max(0f, Math.min(0.01f, o.get("sunStep").getAsFloat()));
		} catch (RuntimeException e) {
			// wrong type: default
		}
		return 0.01f;
	}

	public static void setSunStep(float v) {
		JsonObject o = read();
		o.addProperty("sunStep", Math.max(0f, Math.min(0.01f, v)));
		write(o);
	}

	public static void setShadowDistance(float blocks) {
		JsonObject o = read();
		o.addProperty("shadowDistance", Math.max(MIN_SHADOW_DISTANCE, Math.min(MAX_SHADOW_DISTANCE, blocks)));
		write(o);
	}
}
