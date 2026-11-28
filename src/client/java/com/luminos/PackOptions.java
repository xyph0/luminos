package com.luminos;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Per-pack numeric settings (up to 16), declared by the pack in assets/luminos/options.json:
 * {"options":[{"name":"saturation","default":1.1,"min":0.5,"max":2}, ...]}. Slot = position in the list; shaders read them as
 * LuminosFrame.Options.xyzw, then OptionsB, OptionsC, OptionsD (slots 4-15). The user overrides values with /luminos option (stored in config/luminos.json under "options.<pack>").
 */
public class PackOptions {
	public record Option(String name, float def, float min, float max) {}

	public static final List<Option> declared = new ArrayList<>();
	public static final int MAX = 16;
	public static final float[] values = new float[MAX];
	private static String pack;

	/** Called from ShaderpackSource when a pack is selected; a pack without options.json (or with a broken one) has none. */
	public static void load(Path root, String packName) {
		declared.clear();
		java.util.Arrays.fill(values, 0f);
		pack = packName;
		try {
			Path f = root.resolve("assets/luminos/options.json");
			if (!Files.exists(f)) return;
			JsonArray arr = JsonParser.parseString(Files.readString(f)).getAsJsonObject().getAsJsonArray("options");
			for (JsonElement e : arr) {
				if (declared.size() == MAX) break;
				JsonObject o = e.getAsJsonObject();
				float min = o.has("min") ? o.get("min").getAsFloat() : 0f, max = o.has("max") ? o.get("max").getAsFloat() : 1f;
				declared.add(new Option(o.get("name").getAsString(), o.get("default").getAsFloat(), min, max));
			}
		} catch (Exception ex) {
			declared.clear(); // broken file: no options rather than a failed pack
			com.mojang.logging.LogUtils.getLogger().warn("Luminos: ignoring options.json of {}: {}", packName, ex.toString());
		}
		for (int i = 0; i < declared.size(); i++) {
			Option o = declared.get(i);
			Float user = LuminosConfig.option(packName, o.name());
			values[i] = clamp(o, user != null ? user : o.def());
		}
		ParallaxPass.syncDepth();
	}

	/** Value of a declared option by name, or def when the pack has none. */
	public static float get(String name, float def) {
		for (int i = 0; i < declared.size(); i++) if (declared.get(i).name().equalsIgnoreCase(name)) return values[i];
		return def;
	}

	private static float clamp(Option o, float v) { return Math.max(o.min(), Math.min(o.max(), v)); }

	/** Sets an option by name; returns false if the active pack has no such option. */
	public static boolean set(String name, float value) {
		for (int i = 0; i < declared.size(); i++) {
			if (declared.get(i).name().equalsIgnoreCase(name)) {
				values[i] = clamp(declared.get(i), value);
				LuminosConfig.setOption(pack, declared.get(i).name(), values[i]);
				ParallaxPass.syncDepth();
				return true;
			}
		}
		return false;
	}

	public static List<String> describe() {
		List<String> out = new ArrayList<>();
		for (int i = 0; i < declared.size(); i++) {
			Option o = declared.get(i);
			out.add(o.name() + " = " + values[i] + " (" + o.min() + " to " + o.max() + ", default " + o.def() + ")");
		}
		return out;
	}
}
