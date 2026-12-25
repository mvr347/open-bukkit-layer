// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The layer's {@code voicechat} plugin (compat/voicechat): Simple Voice Chat's plugin API on the
 * server's own voice chat, for Paper plugins that add audio to it (custom music discs, audio
 * players) when the Simple Voice Chat plugin is not installed. The API's classes are not the
 * layer's to ship: its jar is downloaded once from the mod's Maven repository into the
 * libraries folder, checked by its SHA-256, and put on the plugin's class path. Without it (no
 * network, another file) there is no {@code voicechat} plugin, as on Paper without Simple Voice Chat.
 */
final class VoicechatApiJar {
    private VoicechatApiJar() {}

    static final String PLUGIN = "voicechat";
    private static final String PATH = "de/maxhenkel/voicechat/voicechat-api/2.6.27/voicechat-api-2.6.27.jar";
    private static final String URL = "https://maven.maxhenkel.de/repository/public/" + PATH;
    private static final String SHA256 = "d827114efa4913c2727e8ec92ef4b1473a93a47452f5b05a72e6a3cbacda22ed";

    /** The jar once {@link #wanted} found it, else null. */
    private static Path jar;

    /**
     * Whether the layer loads its {@code voicechat} plugin: no real one is installed, a plugin
     * depends on it, a native plugin provides audio and the API's jar is there.
     */
    static boolean wanted(Map<String, Layer.Candidate> found) {
        if (found.containsKey(PLUGIN)
                || found.values().stream()
                        .noneMatch(c -> c.description().getDepend().contains(PLUGIN)
                                || c.description().getSoftDepend().contains(PLUGIN))
                || !NativeAudio.provided()) {
            return false;
        }
        Path file =
                Path.of(System.getProperty("openbukkit.jvm.dir"), "libraries").resolve(PATH);
        try {
            if (!Files.isRegularFile(file) || !sha256(file).equals(SHA256)) {
                download(file);
            }
            jar = file;
            return true;
        } catch (Exception e) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "Simple Voice Chat's plugin API for the server's voice chat is off: cannot download " + URL + " ("
                            + e.getMessage() + "); plugins that need the voicechat plugin do not load");
            return false;
        }
    }

    /** The API's jar for the class path of the layer's {@code voicechat} plugin; null when it is not loaded. */
    static java.net.URL url() throws java.net.MalformedURLException {
        return jar != null ? jar.toUri().toURL() : null;
    }

    private static void download(Path file) throws Exception {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".part");
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(java.time.Duration.ofSeconds(10))
                .build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(URL))
                .timeout(java.time.Duration.ofMinutes(1))
                .build();
        try {
            HttpResponse<Path> response = http.send(request, HttpResponse.BodyHandlers.ofFile(tmp));
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode());
            }
            if (!sha256(tmp).equals(SHA256)) {
                throw new IOException("another file than the checked one");
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            Native.log(SoulCore.LOG_LEVEL_INFO, "Downloaded Simple Voice Chat's plugin API into " + file + " (once)");
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) {
                digest.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
