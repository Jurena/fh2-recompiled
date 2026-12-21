package com.forzahorizon2.android;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Discovers Forza Horizon 2 (either an extracted folder or an Xbox 360 .iso) in place inside a
 * user-selected folder — which may be the game folder itself, a console folder (e.g. ROMs/xbox360),
 * or a ROMs root organized as &lt;ROMs&gt;/&lt;console&gt;/&lt;title&gt;/.
 *
 * When both an extracted folder and an .iso are found, the extracted folder is always preferred.
 * Shader library (fh2_shaders.nfsp) is resolved right next to the discovered game.
 */
final class GameFolderDiscovery {
    private static final int MAX_DEPTH = 4;

    static final class Match {
        final File path;
        final boolean isIso;
        final boolean supportedHash;

        Match(File path, boolean isIso, boolean supportedHash) {
            this.path = path;
            this.isIso = isIso;
            this.supportedHash = supportedHash;
        }
    }

    private GameFolderDiscovery() {
    }

    static boolean isValidExtractedFolder(File folder) {
        return folder != null && folder.isDirectory()
                && new File(folder, "default.xex").isFile()
                && new File(folder, "media").isDirectory()
                && new File(folder, "XMediaFacade_default.xex").isFile()
                && new File(folder, "SpeechFacade_default.xex").isFile();
    }

    /**
     * Scans {@code root} up to {@link #MAX_DEPTH} levels deep for valid Forza Horizon 2 extracted
     * folders and Xbox 360 .iso images. Extracted folders always take priority over .iso files.
     *
     * Returns null if nothing valid is found.
     */
    static Match discover(Context context, File root) {
        if (root == null || !root.isDirectory()) {
            return null;
        }
        // Fast path: the user picked the exact extracted game folder.
        if (isValidExtractedFolder(root)) {
            GameEdition edition = context != null ? GameEdition.of(context, root) : null;
            return new Match(root, false, edition != null && edition.supported());
        }
        List<Match> folders = new ArrayList<>();
        List<Match> isos = new ArrayList<>();
        walk(context, root, 0, folders, isos);
        if (!folders.isEmpty()) {
            for (Match m : folders) {
                if (m.supportedHash) return m;
            }
            for (Match m : folders) {
                if (looksLikeFh2(m.path.getName())) return m;
            }
            return folders.get(0);
        }
        if (!isos.isEmpty()) {
            for (Match m : isos) {
                if (looksLikeFh2(m.path.getName())) return m;
            }
            return isos.get(0);
        }
        return null;
    }

    private static void walk(Context context, File dir, int depth,
                             List<Match> folders, List<Match> isos) {
        if (depth > MAX_DEPTH || dir == null || !dir.isDirectory()) {
            return;
        }
        File[] children = dir.listFiles();
        if (children == null || children.length == 0) {
            return;
        }
        List<File> sorted = new ArrayList<>(children.length);
        Collections.addAll(sorted, children);
        sorted.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));

        for (File child : sorted) {
            String name = child.getName();
            if (name.startsWith(".")) {
                continue;
            }
            if (child.isDirectory()) {
                if (isValidExtractedFolder(child)) {
                    GameEdition edition = context != null ? GameEdition.of(context, child) : null;
                    folders.add(new Match(child, false, edition != null && edition.supported()));
                    // Do not recurse into a valid game folder's media/ subtree.
                    continue;
                }
                if (depth < MAX_DEPTH && shouldRecurse(name)) {
                    walk(context, child, depth + 1, folders, isos);
                }
            } else if (child.isFile() && name.toLowerCase(Locale.ROOT).endsWith(".iso")) {
                if (looksLikeFh2(name) || looksLikeFh2(dir.getName())) {
                    if (GameIso.check(child) == null) {
                        isos.add(new Match(child, true, false));
                    }
                }
            }
        }
    }

    private static boolean shouldRecurse(String dirName) {
        String lower = dirName.toLowerCase(Locale.ROOT);
        // Skip unrelated giant folders inside a shared SD card root if picked directly.
        return !lower.equals("android") && !lower.equals("dcim") && !lower.equals("music")
                && !lower.equals("movies") && !lower.equals("pictures") && !lower.equals("media")
                && !lower.equals("bios") && !lower.equals("saves") && !lower.equals("cheats")
                && !lower.equals("fh2-logs") && !lower.equals("system volume information");
    }

    static boolean looksLikeFh2(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("fh2")) return true;
        return lower.contains("forza") && lower.contains("horizon")
                && (lower.contains("2") || lower.contains("ii"));
    }

    /** Result of resolving fh2_shaders.nfsp (explicit override or auto-discovery). */
    static final class ShaderResolution {
        final File file;
        final boolean found;
        final boolean custom;

        ShaderResolution(File file, boolean found, boolean custom) {
            this.file = file;
            this.found = found;
            this.custom = custom;
        }
    }

    /** Directory where fh2_shaders.nfsp is expected to live right next to the game. */
    static File shaderDirFor(File gameDataRoot) {
        if (gameDataRoot == null) return null;
        return gameDataRoot.isFile() ? gameDataRoot.getParentFile() : gameDataRoot;
    }

    /**
     * Resolves fh2_shaders.nfsp honoring GameOptions.SHADER_PATH first (accepts either a direct
     * file path or a folder containing fh2_shaders.nfsp), then auto-discovering next to the game.
     */
    static ShaderResolution resolveShaderLibrary(Context context, File gameDataRoot, File fallbackDir) {
        if (context != null) {
            String custom = GameOptions.get(context, GameOptions.SHADER_PATH).trim();
            if (!custom.isEmpty()) {
                File explicit = new File(custom);
                if (explicit.isFile()) {
                    return new ShaderResolution(explicit, true, true);
                }
                if (explicit.isDirectory()) {
                    File inside = new File(explicit, "fh2_shaders.nfsp");
                    if (inside.isFile()) {
                        return new ShaderResolution(inside, true, true);
                    }
                    return new ShaderResolution(inside, false, true);
                }
                return new ShaderResolution(explicit, false, true);
            }
        }
        File auto = shaderLibraryFor(gameDataRoot, fallbackDir);
        return new ShaderResolution(auto, auto != null && auto.isFile(), false);
    }

    static File shaderLibraryFor(Context context, File gameDataRoot, File fallbackDir) {
        return resolveShaderLibrary(context, gameDataRoot, fallbackDir).file;
    }

    /**
     * Returns fh2_shaders.nfsp next to {@code gameDataRoot}, checking up to 2 parent folders
     * (for layouts like &lt;title&gt;/&lt;region&gt;/Forza Horizon 2/), then falling back to {@code fallbackDir}.
     */
    static File shaderLibraryFor(File gameDataRoot, File fallbackDir) {
        File dir = shaderDirFor(gameDataRoot);
        File probe = dir;
        for (int up = 0; up <= 2 && probe != null; up++) {
            File candidate = new File(probe, "fh2_shaders.nfsp");
            if (candidate.isFile()) return candidate;
            // Stop before climbing above /storage/<vol> or filesystem root.
            File parent = probe.getParentFile();
            if (parent == null || parent.equals(probe)
                    || "/storage".equals(parent.getAbsolutePath())
                    || "/".equals(parent.getAbsolutePath())) {
                break;
            }
            probe = parent;
        }
        if (fallbackDir != null) {
            File fallback = new File(fallbackDir, "fh2_shaders.nfsp");
            if (fallback.isFile()) return fallback;
        }
        return dir != null ? new File(dir, "fh2_shaders.nfsp") : new File(fallbackDir, "fh2_shaders.nfsp");
    }
}
