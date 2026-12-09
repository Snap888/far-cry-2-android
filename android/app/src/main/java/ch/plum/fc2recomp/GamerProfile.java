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
    static final String[] QUALITY = {"low", "medium", "high", "custom"};
    static final String[] RESOLUTIONS = {"640x480", "800x600", "960x540", "1024x768", "1152x648", "1280x720", "1280x800", "1280x960", "1366x768", "1440x900", "1600x900", "1600x1200", "1920x1080", "2240x1080", "2266x1080", "2400x1080", "2560x1440"};
    static final String[] LEVELS = {"low", "medium", "high"};

    static final class Settings {
        String resolution = "2266x1080";
        String quality = "medium";
        boolean fullscreen = true;
        boolean vsync = false;
        boolean forceWidescreen = false;
        int msaa = 0;
        String texture = "medium";
        String shadows = "medium";
        String postFx = "medium";
        String water = "medium";
        String vegetation = "medium";
        boolean hdr = false;
        boolean bloom = true;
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
            int w = integer(render, "ResolutionX", 2266), h = integer(render, "ResolutionY", 1080);
            s.resolution = w + "x" + h;
            s.quality = value(render, "Quality", s.quality).toLowerCase();
            s.fullscreen = integer(render, "Fullscreen", 1) != 0;
            s.vsync = integer(render, "VSync", 0) != 0;
            s.forceWidescreen = integer(render, "ForceWidescreen", 0) != 0;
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
                s.texture = value(q, "TextureQuality", s.texture).toLowerCase();
                s.shadows = value(q, "ShadowQuality", s.shadows).toLowerCase();
                s.postFx = value(q, "PostFxQuality", s.postFx).toLowerCase();
                s.water = value(q, "WaterQuality", s.water).toLowerCase();
                s.vegetation = value(q, "VegetationQuality", s.vegetation).toLowerCase();
                s.hdr = integer(q, "Hdr", 0) != 0;
                s.bloom = integer(q, "Bloom", 1) != 0;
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
        String[] wh = s.resolution.split("x", 2);
        attr(render, "ResolutionX", wh[0]);
        attr(render, "ResolutionY", wh.length > 1 ? wh[1] : "1080");
        attr(render, "Quality", s.quality);
        attr(render, "Fullscreen", s.fullscreen ? "1" : "0");
        attr(render, "Maximized", "0");
        attr(render, "VSync", s.vsync ? "1" : "0");
        attr(render, "ForceWidescreen", s.forceWidescreen ? "1" : "0");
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
        if (!q.hasAttribute("id")) attr(q, "id", "custom");
        attr(q, "ResolutionX", wh[0]);
        attr(q, "ResolutionY", wh.length > 1 ? wh[1] : "1080");
        for (String key : new String[]{"EnvironmentQuality", "AntiPortalQuality", "DepthPassQuality",
                "GeometryQuality", "AmbientQuality", "TerrainQuality"}) attr(q, key, s.quality);
        attr(q, "TextureQuality", s.texture);
        attr(q, "TextureResolutionQuality", s.texture);
        attr(q, "ShadowQuality", s.shadows);
        attr(q, "PostFxQuality", s.postFx);
        attr(q, "WaterQuality", s.water);
        attr(q, "VegetationQuality", s.vegetation);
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
                 | org.xml.sax.SAXNotRecognizedException
                 | org.xml.sax.SAXNotSupportedException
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
                "MultiSampleMode", "0", "AlphaToCoverage", "0", "ResolutionX", "2266", "ResolutionY", "1080",
                "Quality", "medium", "Fullscreen", "1", "Maximized", "0", "ForceWidescreen", "0",
                "WidescreenFOV", "0", "AspectRatio", "0", "VSync", "0", "RefreshRate", "60",
                "DisableMip0Loading", "0", "MaxDriverBufferedFrames", "0", "Platform", "d3d9",
                "ShowFPS", "0", "ClustersZPassMaxLOD", "1", "Brightness", "1", "Contrast", "1",
                "GammaRamp", "1", "GammaRampR", "1", "GammaRampG", "1", "GammaRampB", "1",
                "AllowAsynchShaderLoading", "1");
        Element custom = append(d, render, "CustomQuality");
        append(d, custom, "quality", "ResolutionX", "2266", "ResolutionY", "1080",
                "EnvironmentQuality", "medium", "AntiPortalQuality", "medium", "PostFxQuality", "medium",
                "TextureQuality", "medium", "TextureResolutionQuality", "medium", "WaterQuality", "medium",
                "DepthPassQuality", "medium", "VegetationQuality", "medium", "TerrainQuality", "medium",
                "GeometryQuality", "medium", "AmbientQuality", "medium", "ShadowQuality", "medium",
                "Hdr", "0", "HdrFP32", "0", "Bloom", "1", "id", "custom");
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
