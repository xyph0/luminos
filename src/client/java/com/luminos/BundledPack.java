package com.luminos;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;

/**
 * The Luminosity shaderpack ships inside the mod jar (under luminos_bundled/, deliberately not under assets/: the pack overrides vanilla terrain shaders,
 * which must only apply while the pack is selected) and is unpacked to shaderpacks/Luminosity on startup. The copy is refreshed when the mod version
 * changes; a user who wants to edit it should copy the folder under another name.
 */
final class BundledPack {
	static final String NAME = "Luminosity";
	private static final String ROOT = "/luminos_bundled/" + NAME;
	private static final String MARKER = ".luminos-version";

	static void install() {
		try {
			String version = FabricLoader.getInstance().getModContainer("luminos").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("dev");
			Path target = ShaderpackSource.DIR.resolve(NAME);
			Path marker = target.resolve(MARKER);
			URI uri = BundledPack.class.getResource(ROOT).toURI();
			FileSystem fs = uri.getScheme().equals("jar") ? FileSystems.newFileSystem(uri, Collections.emptyMap()) : null;
			try {
				Path src = fs != null ? fs.getPath(ROOT) : Path.of(uri);   // development run: resources are plain directories
				String stamp = version + " " + checksum(src);             // the content, not only the version: a rebuilt jar refreshes the copy
				if (Files.exists(marker) && Files.readString(marker).trim().equals(stamp)) return;
				if (Files.exists(target)) deleteTree(target);
				copyTree(src, target);
				Files.writeString(marker, stamp);
			} finally {
				if (fs != null) fs.close();
			}
			com.mojang.logging.LogUtils.getLogger().info("Luminos: installed the bundled {} shaderpack ({})", NAME, version);
		} catch (Exception e) {
			com.mojang.logging.LogUtils.getLogger().error("Luminos: could not install the bundled shaderpack", e);
		}
	}

	private static String checksum(Path root) throws IOException {
		java.util.zip.CRC32 crc = new java.util.zip.CRC32();
		try (Stream<Path> s = Files.walk(root)) {
			for (Path p : (Iterable<Path>) s.filter(Files::isRegularFile).sorted()::iterator) {
				crc.update(root.relativize(p).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
				crc.update(Files.readAllBytes(p));
			}
		}
		return Long.toHexString(crc.getValue());
	}

	private static void copyTree(Path from, Path to) throws IOException {
		try (Stream<Path> s = Files.walk(from)) {
			for (Path p : (Iterable<Path>) s::iterator) {
				Path dst = to.resolve(from.relativize(p).toString());
				if (Files.isDirectory(p)) Files.createDirectories(dst);
				else {
					Files.createDirectories(dst.getParent());
					try (InputStream in = Files.newInputStream(p)) { Files.copy(in, dst, StandardCopyOption.REPLACE_EXISTING); }
				}
			}
		}
	}

	private static void deleteTree(Path dir) throws IOException {
		try (Stream<Path> s = Files.walk(dir)) {
			for (Path p : (Iterable<Path>) s.sorted(java.util.Comparator.reverseOrder())::iterator) Files.delete(p);
		}
	}
}
