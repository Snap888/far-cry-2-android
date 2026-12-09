package ch.plum.fc2recomp;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/** Reads and updates Far Cry 2's GamerProfile.xml without discarding unknown profile data. */
final class GamerProfile {
    // UI names are deliberately simpler than the engine tokens: "ultra" maps to "ultrahigh".
    static final String[] QUALITY = {"low", "medium", "high", "ultra", "custom"};
    // Every entry is exactly 16:9 or 20:9.
    static final String[] RESOLUTIONS = {"1280x720", "1152x648", "1024x576", "960x540",
            "854x480", "800x450", "640x360", "1600x900", "1920x1080", "2560x1440",
            "1600x720", "2000x900", "2400x1080", "2560x1152"};
    static final String[] LEVELS = {"low", "medium", "high", "ultra"};
    static final String[] SHADOW_LEVELS = {"off", "low", "medium", "high", "ultra"};

    static final class Settings {
        String resolution = "2400x1080";
        String quality = "medium";
        String environment = "medium";
        String antiPortal = "medium";
        String depthPass = "medium";
        String geometry = "medium";
        String ambient = "medium";
        String terrain = "medium";
        boolean fullscreen = true;
        boolean vsync = false;
        boolean forceWidescreen = false;
        boolean widescreenFov = true;
        boolean depthOfField = true;
        boolean cloudShadows = true;
        boolean motionBlur = false;
        boolean tripleBuffering = false;
        boolean alphaToCoverage = false;
        int ssaoLevel = 0;
        int godRaysLevel = 0;
        int furLevel = 0;
        int treeTessellationLevel = 0;
        int msaa = 0;
        String texture = "medium";
        String textureResolution = "medium";
        String shadows = "medium";
        String postFx = "medium";
        String water = "medium";
        String vegetation = "medium";
        boolean hdr = false;
        boolean bloom = false;
        String brightness = "1.0";
        String contrast = "1.0";
        boolean showFps = false;
        boolean disableMip0Loading = false;
        boolean asyncShaderLoading = true;
        int maxDriverBufferedFrames = 0;
    }

    private GamerProfile() { }

    static Settings load(File file) {
        Settings s = new Settings();
        if (!file.isFile()) return s;
        try {
            Document d = parse(file);
            Element render = child(d.getDocumentElement(), "RenderProfile");
            if (render == null) return s;
            int w = integer(render, "ResolutionX", 2400), h = integer(render, "ResolutionY", 1080);
            s.resolution = normalizeResolution(w, h);
            s.quality = normalizePreset(value(render, "Quality", s.quality));
            s.fullscreen = integer(render, "Fullscreen", 1) != 0;
            s.vsync = integer(render, "VSync", 0) != 0;
            s.forceWidescreen = integer(render, "ForceWidescreen", 0) != 0;
            s.widescreenFov = integer(render, "UseWidescreenFOV", 1) != 0;
            s.depthOfField = integer(render, "GameDepthOfField", 1) != 0;
            s.cloudShadows = integer(render, "CloudShadows", 1) != 0;
            s.motionBlur = integer(render, "UseMotionBlur", 0) != 0;
            s.tripleBuffering = integer(render, "UseTrippleBuffering", 0) != 0;
            s.alphaToCoverage = integer(render, "AlphaToCoverage", 0) != 0;
            s.ssaoLevel = clamp(integer(render, "SSAOLevel", 0), 0, 3);
            s.godRaysLevel = clamp(integer(render, "GodRaysLevel", 0), 0, 2);
            s.furLevel = clamp(integer(render, "FurLevel", 0), 0, 2);
            s.treeTessellationLevel = clamp(integer(render, "TreeTessellationLevel", 0), 0, 2);
            s.msaa = Math.max(0, Math.min(8, integer(render, "MultiSampleMode", 0)));
            s.brightness = value(render, "Brightness", s.brightness);
            s.contrast = value(render, "Contrast", s.contrast);
            s.showFps = integer(render, "ShowFPS", 0) != 0;
            s.disableMip0Loading = integer(render, "DisableMip0Loading", 0) != 0;
            s.asyncShaderLoading = integer(render, "AllowAsynchShaderLoading", 1) != 0;
            s.maxDriverBufferedFrames = Math.max(0, Math.min(3, integer(render, "MaxDriverBufferedFrames", 0)));
            Element custom = child(render, "CustomQuality");
            Element q = custom == null ? null : qualityNode(custom, "custom");
            // Some retail profiles label their active custom preset differently. The launcher
            // edits the first available quality entry if no id="custom" exists.
            if (q == null && custom != null) q = firstQualityNode(custom);
            if (q != null) {
                s.environment = normalizeLevel(value(q, "EnvironmentQuality", s.environment));
                s.antiPortal = normalizeLevel(value(q, "AntiPortalQuality", s.antiPortal));
                s.depthPass = normalizeLevel(value(q, "DepthPassQuality", s.depthPass));
                s.geometry = normalizeLevel(value(q, "GeometryQuality", s.geometry));
                s.ambient = normalizeLevel(value(q, "AmbientQuality", s.ambient));
                s.terrain = normalizeLevel(value(q, "TerrainQuality", s.terrain));
                s.texture = normalizeLevel(value(q, "TextureQuality", s.texture));
                s.textureResolution = normalizeLevel(value(q, "TextureResolutionQuality", s.textureResolution));
                s.shadows = normalizeLevel(value(q, "ShadowQuality", s.shadows));
                s.postFx = normalizeLevel(value(q, "PostFxQuality", s.postFx));
                s.water = normalizeLevel(value(q, "WaterQuality", s.water));
                s.vegetation = normalizeLevel(value(q, "VegetationQuality", s.vegetation));
                s.quality = inferPreset(q);
                s.hdr = integer(q, "Hdr", 0) != 0;
                s.bloom = integer(q, "Bloom", 0) != 0;
            }
        } catch (Exception error) {
            android.util.Log.e("FC2Recomp", "GAMERPROFILE_PARSE_FAILED file="
                    + file.getAbsolutePath() + " exists=" + file.isFile()
                    + " bytes=" + (file.isFile() ? file.length() : 0), error);
        }
        return s;
    }

    static void save(File file, Settings s) throws Exception {
        Document d = file.isFile() ? parse(file) : newDocument();
        Element root = d.getDocumentElement();
        Element render = child(root, "RenderProfile");
        if (render == null) { render = d.createElement("RenderProfile"); root.appendChild(render); }
        if (!isSupportedResolution(s.resolution)) {
            throw new java.io.IOException("Unsupported resolution (only 16:9 and 20:9 are allowed): " + s.resolution);
        }
        String[] wh = s.resolution.split("x", 2);
        attr(render, "ResolutionX", wh[0]);
        attr(render, "ResolutionY", wh.length > 1 ? wh[1] : "1080");
        // All launcher-edited values are stored in the explicit custom profile node.
        attr(render, "Quality", "custom");
        attr(render, "Fullscreen", s.fullscreen ? "1" : "0");
        attr(render, "Maximized", "0");
        attr(render, "VSync", s.vsync ? "1" : "0");
        attr(render, "ForceWidescreen", s.forceWidescreen ? "1" : "0");
        attr(render, "UseWidescreenFOV", s.widescreenFov ? "1" : "0");
        attr(render, "GameDepthOfField", s.depthOfField ? "1" : "0");
        attr(render, "CloudShadows", s.cloudShadows ? "1" : "0");
        attr(render, "UseMotionBlur", s.motionBlur ? "1" : "0");
        attr(render, "UseTrippleBuffering", s.tripleBuffering ? "1" : "0");
        attr(render, "AlphaToCoverage", s.alphaToCoverage ? "1" : "0");
        attr(render, "SSAOLevel", Integer.toString(clamp(s.ssaoLevel, 0, 3)));
        attr(render, "GodRaysLevel", Integer.toString(clamp(s.godRaysLevel, 0, 2)));
        attr(render, "FurLevel", Integer.toString(clamp(s.furLevel, 0, 2)));
        attr(render, "TreeTessellationLevel", Integer.toString(clamp(s.treeTessellationLevel, 0, 2)));
        attr(render, "VSyncMode", s.vsync ? "1" : "0");
        attr(render, "DisableLoadingMip0", s.disableMip0Loading ? "1" : "0");
        attr(render, "GPUMaxBufferedFrames", Integer.toString(s.maxDriverBufferedFrames));
        attr(render, "MultiSampleMode", Integer.toString(s.msaa));
        attr(render, "Platform", "d3d9");
        attr(render, "Brightness", s.brightness);
        attr(render, "Contrast", s.contrast);
        attr(render, "ShowFPS", s.showFps ? "1" : "0");
        attr(render, "DisableMip0Loading", s.disableMip0Loading ? "1" : "0");
        attr(render, "AllowAsynchShaderLoading", s.asyncShaderLoading ? "1" : "0");
        attr(render, "MaxDriverBufferedFrames", Integer.toString(s.maxDriverBufferedFrames));

        Element custom = child(render, "CustomQuality");
        if (custom == null) { custom = d.createElement("CustomQuality"); render.appendChild(custom); }
        Element q = qualityNode(custom, "custom");
        if (q == null) { q = firstQualityNode(custom); }
        if (q == null) { q = d.createElement("quality"); attr(q, "id", "custom"); custom.appendChild(q); }
        // This node is selected by RenderProfile Quality="custom".
        attr(q, "id", "custom");
        attr(q, "ResolutionX", wh[0]);
        attr(q, "ResolutionY", wh.length > 1 ? wh[1] : "1080");
        attr(q, "EnvironmentQuality", engineLevel(s.environment));
        attr(q, "AntiPortalQuality", engineLevel(s.antiPortal));
        attr(q, "DepthPassQuality", engineLevel(s.depthPass));
        attr(q, "GeometryQuality", engineLevel(s.geometry));
        attr(q, "AmbientQuality", engineLevel(s.ambient));
        attr(q, "TerrainQuality", engineLevel(s.terrain));
        attr(q, "TextureQuality", engineLevel(s.texture));
        attr(q, "TextureResolutionQuality", engineLevel(s.textureResolution));
        attr(q, "ShadowQuality", engineLevel(s.shadows));
        attr(q, "PostFxQuality", engineLevel(s.postFx));
        attr(q, "WaterQuality", engineLevel(s.water));
        attr(q, "VegetationQuality", engineLevel(s.vegetation));
        attr(q, "Hdr", s.hdr ? "1" : "0");
        attr(q, "HdrFP32", s.hdr ? "1" : "0");
        attr(q, "Bloom", s.bloom ? "1" : "0");

        File parent = file.getAbsoluteFile().getParentFile();
        if (parent == null) throw new java.io.IOException("Profile parent directory is null: " + file);
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new java.io.IOException("Cannot create profile directory: " + parent.getAbsolutePath());
        }
        if (!parent.canWrite()) {
            throw new java.io.IOException("Profile directory is not writable: " + parent.getAbsolutePath());
        }

        File tmp = new File(parent, file.getName() + ".tmp");
        if (tmp.exists() && !tmp.delete()) {
            throw new java.io.IOException("Cannot remove stale temporary profile: " + tmp.getAbsolutePath());
        }
        try (FileOutputStream out = new FileOutputStream(tmp, false)) {
            var transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            transformer.transform(new DOMSource(d), new StreamResult(out));
            out.flush();
            out.getFD().sync();
        }

        // Verify the fully written XML before replacing the user's live profile.
        parse(tmp);
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            replaceWithRenameOrCopy(tmp, file);
        } catch (java.io.IOException moveError) {
            // Some Android filesystems reject ATOMIC_MOVE despite both files being
            // in the same directory. Fall back without losing the completed temp file.
            try {
                replaceWithRenameOrCopy(tmp, file);
            } catch (java.io.IOException fallbackError) {
                fallbackError.addSuppressed(moveError);
                throw fallbackError;
            }
        }
        if (!file.isFile() || file.length() == 0) {
            throw new java.io.IOException("Profile replacement produced an empty file: " + file.getAbsolutePath());
        }
        parse(file);
    }

    private static void replaceWithRenameOrCopy(File tmp, File target) throws java.io.IOException {
        if (tmp.renameTo(target)) return;

        File staging = new File(target.getParentFile(), target.getName() + ".replace");
        if (staging.exists() && !staging.delete()) {
            throw new java.io.IOException("Cannot remove stale staging file: " + staging.getAbsolutePath());
        }
        try (java.io.FileInputStream in = new java.io.FileInputStream(tmp);
             FileOutputStream out = new FileOutputStream(staging, false)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            out.flush();
            out.getFD().sync();
        }
        if (!staging.renameTo(target)) {
            throw new java.io.IOException("Cannot replace GamerProfile.xml. temp="
                    + tmp.getAbsolutePath() + " target=" + target.getAbsolutePath()
                    + " targetExists=" + target.exists() + " targetWritable=" + target.canWrite()
                    + " parentWritable=" + target.getParentFile().canWrite());
        }
        if (tmp.exists() && !tmp.delete()) {
            // The target is already safely committed; stale temp cleanup is non-fatal.
        }
    }

    private static Document parse(File f) throws Exception {
        DocumentBuilderFactory fct = DocumentBuilderFactory.newInstance();

        // Android's built-in XML provider does not implement every Xerces feature.
        // Treat unsupported hardening flags as optional instead of making every save fail.
        setFeatureIfSupported(fct, javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true);
        setFeatureIfSupported(fct, "http://apache.org/xml/features/disallow-doctype-decl", true);
        setFeatureIfSupported(fct, "http://xml.org/sax/features/external-general-entities", false);
        setFeatureIfSupported(fct, "http://xml.org/sax/features/external-parameter-entities", false);
        setFeatureIfSupported(fct, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        try {
            fct.setXIncludeAware(false);
        } catch (UnsupportedOperationException ignored) {
            // XInclude is not supported by some Android parser implementations.
        }
        fct.setExpandEntityReferences(false);

        javax.xml.parsers.DocumentBuilder builder = fct.newDocumentBuilder();
        // Defense in depth for providers that ignore the SAX external-entity flags.
        // GamerProfile.xml has no legitimate external entities; never fetch a URI while
        // reading a local game profile.
        builder.setEntityResolver((publicId, systemId) -> {
            if (systemId != null || publicId != null) {
                throw new org.xml.sax.SAXException("External XML entities are not allowed in GamerProfile.xml");
            }
            return new org.xml.sax.InputSource(new java.io.StringReader(""));
        });
        return builder.parse(f);
    }

    private static void setFeatureIfSupported(DocumentBuilderFactory factory,
                                               String feature, boolean enabled) {
        try {
            factory.setFeature(feature, enabled);
        } catch (javax.xml.parsers.ParserConfigurationException
                 | AbstractMethodError | UnsupportedOperationException ignored) {
            android.util.Log.w("FC2Recomp", "XML parser does not support feature "
                    + feature + "; using entity resolver protections");
        }
    }

    private static Document newDocument() throws Exception {
        Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        Element root = d.createElement("GamerProfile");
        d.appendChild(root);
        append(d, root, "SoundProfile", "MusicEnabled", "1", "MasterVolume", "100");

        Element render = append(d, root, "RenderProfile",
                "MultiSampleMode", "0", "AlphaToCoverage", "0", "ResolutionX", "2400", "ResolutionY", "1080",
                "Quality", "custom", "Fullscreen", "1", "Maximized", "0", "ForceWidescreen", "0",
                "WidescreenFOV", "0", "AspectRatio", "0", "VSync", "0", "RefreshRate", "60",
                "DisableMip0Loading", "0", "MaxDriverBufferedFrames", "0", "Platform", "d3d9",
                "ShowFPS", "0", "ClustersZPassMaxLOD", "1", "Brightness", "1", "Contrast", "1",
                "GammaRamp", "1", "GammaRampR", "1", "GammaRampG", "1", "GammaRampB", "1",
                "AllowAsynchShaderLoading", "1");
        Element custom = append(d, render, "CustomQuality");
        append(d, custom, "quality", "ResolutionX", "2400", "ResolutionY", "1080",
                "EnvironmentQuality", "medium", "AntiPortalQuality", "medium", "PostFxQuality", "medium",
                "TextureQuality", "medium", "TextureResolutionQuality", "medium", "WaterQuality", "medium",
                "DepthPassQuality", "medium", "VegetationQuality", "medium", "TerrainQuality", "medium",
                "GeometryQuality", "medium", "AmbientQuality", "medium", "ShadowQuality", "medium",
                "Hdr", "0", "HdrFP32", "0", "Bloom", "0", "id", "custom");
        append(d, custom, "quality", "ResolutionX", "800", "ResolutionY", "600",
                "EnvironmentQuality", "high", "AntiPortalQuality", "high", "PostFxQuality", "high",
                "TextureQuality", "high", "TextureResolutionQuality", "high", "WaterQuality", "high",
                "DepthPassQuality", "high", "VegetationQuality", "high", "TerrainQuality", "high",
                "GeometryQuality", "high", "AmbientQuality", "high", "ShadowQuality", "high",
                "Hdr", "1", "HdrFP32", "1", "Bloom", "1", "id", "customd3d10");

        Element network = append(d, root, "NetworkProfile", "CustomMapMaxUploadRateOnline", "10240",
                "OnlineEnginePort", "9000", "OnlineServicePort", "9001", "FileTransferHostPort", "9002",
                "FileTransferClientPort", "9003", "LanBroadcastPort", "9004", "ScanFreePorts", "1",
                "ScanPortRange", "1000", "ScanPortStart", "9000", "SessionProvider", "",
                "DetectPublicAddress", "1", "MaxUploadOnline", "768");
        append(d, network, "Accounts");
        Element game = append(d, root, "GameProfile", "Sensitivity", "1.1", "Invert_y", "0",
                "UseMouseSmooth", "1", "Smoothness", "1", "Smoothness_Ironsight", "1",
                "HelpCrosshair", "1", "UseCompassMiniMap", "1", "UseRoadSignHilight", "1",
                "UseSubtitles", "1", "UseAmbx", "0", "Autosave", "1", "Machete", "0",
                "DifficultyLevel", "1", "ClanTag", "");
        append(d, game, "FireConfig", "QualitySetting", "Low");
        Element tree = append(d, root, "RealTreeProfile", "Quality", "Low");
        append(d, tree, "CustomQuality");
        Element engine = append(d, root, "EngineProfile");
        append(d, engine, "PhysicConfig", "QualitySetting", "Low");
        append(d, engine, "QcConfig", "GatherFPS", "1", "GatherAICnt", "1", "IsQcTester", "0");
        append(d, engine, "InputConfig");
        return d;
    }

    /** Apply a retail-compatible preset to every quality field represented by GamerProfile.xml. */
    static void applyPreset(Settings s, String preset) {
        String level = normalizePreset(preset);
        if ("custom".equals(level)) { s.quality = "custom"; return; }
        s.quality = level;
        s.environment = level;
        s.antiPortal = level;
        s.depthPass = level;
        s.geometry = level;
        s.ambient = level;
        s.terrain = level;
        s.texture = level;
        s.textureResolution = level;
        s.shadows = "low".equals(level) ? "off" : level;
        s.postFx = level;
        s.water = level;
        s.vegetation = level;
        boolean advanced = "high".equals(level) || "ultra".equals(level);
        s.hdr = advanced;
        s.bloom = advanced;
    }

    private static String normalizePreset(String value) {
        if (value == null) return "custom";
        String v = value.toLowerCase(java.util.Locale.ROOT);
        if ("ultrahigh".equals(v) || "veryhigh".equals(v) || "ultra".equals(v)) return "ultra";
        if ("low".equals(v) || "medium".equals(v) || "high".equals(v)) return v;
        return "custom";
    }

    private static String normalizeLevel(String value) {
        if (value == null || value.isEmpty()) return "medium";
        String v = value.toLowerCase(java.util.Locale.ROOT);
        return "ultrahigh".equals(v) || "veryhigh".equals(v) ? "ultra" : v;
    }

    /** Convert launcher-facing "ultra" to the exact Dunia engine token. */
    private static String engineLevel(String value) {
        String v = normalizeLevel(value);
        return "ultra".equals(v) ? "ultrahigh" : v;
    }

    private static String inferPreset(Element q) {
        String[] keys = {"EnvironmentQuality", "AntiPortalQuality", "DepthPassQuality",
                "GeometryQuality", "AmbientQuality", "TerrainQuality", "TextureQuality",
                "TextureResolutionQuality", "ShadowQuality", "PostFxQuality", "WaterQuality",
                "VegetationQuality"};
        String candidate = null;
        for (String key : keys) {
            String raw = q.getAttribute(key);
            if (raw == null || raw.isEmpty()) continue;
            String normalized = "ShadowQuality".equals(key) && "off".equalsIgnoreCase(raw)
                    ? "low" : normalizePreset(raw);
            if ("custom".equals(normalized)) return "custom";
            if (candidate == null) candidate = normalized;
            else if (!candidate.equals(normalized)) return "custom";
        }
        return candidate == null ? "custom" : candidate;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean isSupportedResolution(String resolution) {
        if (resolution == null) return false;
        for (String supported : RESOLUTIONS) if (supported.equals(resolution)) return true;
        return false;
    }

    private static String normalizeResolution(int width, int height) {
        if (width > 0 && height > 0) {
            // Preserve every explicitly supported mode, including conventional 854x480
            // widescreen, whose integer dimensions are a tiny fraction off exact 16:9.
            String exact = width + "x" + height;
            if (isSupportedResolution(exact)) return exact;
            if (width * 9L == height * 16L) return "1920x1080";
            if (width * 9L == height * 20L) return "2400x1080";
        }
        return "2400x1080";
    }

    private static Element append(Document d, Element parent, String name, String... attributes) {
        Element e = d.createElement(name);
        for (int i = 0; i + 1 < attributes.length; i += 2) e.setAttribute(attributes[i], attributes[i + 1]);
        parent.appendChild(e);
        return e;
    }

    private static Element child(Element parent, String name) {
        if (parent == null) return null;
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling())
            if (n instanceof Element && name.equals(n.getNodeName())) return (Element)n;
        return null;
    }

    private static Element firstQualityNode(Element parent) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling())
            if (n instanceof Element && "quality".equals(n.getNodeName())) return (Element)n;
        return null;
    }

    private static Element qualityNode(Element parent, String id) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && "quality".equals(n.getNodeName())
                    && id.equals(((Element)n).getAttribute("id"))) return (Element)n;
        }
        return null;
    }

    private static String value(Element e, String key, String fallback) {
        String v = e.getAttribute(key);
        return v == null || v.isEmpty() ? fallback : v;
    }

    private static int integer(Element e, String key, int fallback) {
        try { return Integer.parseInt(e.getAttribute(key)); } catch (Exception ignored) { return fallback; }
    }

    private static void attr(Element e, String key, String value) { e.setAttribute(key, value); }
}
