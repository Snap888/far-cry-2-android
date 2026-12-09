package ch.plum.fc2recomp;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Host activity for the statically recompiled AssassinsCreed_Dx9.exe.
 *
 * The game renders into a full-screen SurfaceView (Direct3D 9 -> DXVK -> Vulkan);
 * a status/log overlay covers it until the first frame is presented and comes
 * back when the game stops. The device gamepad is reported to the game as
 * XInput controller 0, a hardware keyboard as Windows key input.
 *
 * Game files live in the app's external files dir (AssassinsCreed/); they are never
 * bundled. The start screen (Launcher) imports them from the player's own installation,
 * picked as a folder or a ZIP (GameImporter). A development import can pull them from a
 * LAN URL given as the "import_url" intent extra (manifest.txt lists relative paths).
 */
public class MainActivity extends Activity implements SurfaceHolder.Callback {
    static final String TAG = "FC2Recomp";
    static { System.loadLibrary("fc2recomp"); }

    static native void nativeStart(String exePath, String gameDir, String userDir, String tempDir);
    static native String nativeStatus();
    static native String nativeLogTail();
    static native void nativeSetSurface(Surface surface);
    static native int nativePresentCount();
    static native String nativeDriverInfo();
    static native void nativePad(int index, boolean connected, int buttons, int lt, int rt, int lx, int ly, int rx, int ry);
    static native void nativeKey(int vk, boolean down);
    static native void nativeMouse(float nx, float ny, int buttons, int wheel);
    static native void nativeMouseRelative(int dx, int dy);
    static native void nativeSetMaxFps(int fps);
    static native void nativeSetEnv(String key, String value);
    static native void nativePause(boolean paused);
    static native boolean nativeIsLazyJit();
    static native long[] nativeJitStats();
    static native int nativeClearJitCache(String dir);

    private TextView status, log, hudView;
    private SurfaceView gameView;
    Surface surfaceHolderSurface() { return gameView != null ? gameView.getHolder().getSurface() : null; }
    private View overlay;
    private Launcher launcher;
    private SharedPreferences prefs;
    private volatile GameImporter importer;
    static final int REQ_TREE = 11, REQ_ZIP = 12; static final int REQ_DRIVER_ZIP = 13;
    static final int REQ_SAVE_IMPORT = 14, REQ_SAVE_EXPORT = 15;
    private File pendingSaveExport;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static boolean started;      // the game runs once per process, whatever happens to the activity
    private boolean surfaceReady, startPending, overlayPinned, resumed;

    // Touchscreen input is camera-look only. Physical mouse buttons remain supported.
    private int surfaceLookPointer = -1;
    private float surfaceLookX, surfaceLookY;

    // Unified single-player XInput state: Far Cry 2 only ever reads XInput slot 0.
    // All physical/BT gamepads AND the virtual TouchPad are merged into slot 0 so no
    // phantom Android sensor/device can steal slot 0 and BT + touch work seamlessly.
    private final int[] touchState = new int[8];       // buttons, 0, lt, rt, lx, ly, rx, ry
    private final android.util.SparseArray<int[]> physPads = new android.util.SparseArray<>();       // devId -> [btns, hat, lt, rt, lx, ly, rx, ry]
    private final android.util.SparseArray<int[]> physDigTrig = new android.util.SparseArray<>();    // devId -> [digLt, digRt]
    private int prevMergedButtons;
    private boolean touchOverlayOverride;              // user toggled quick pad icon
    private boolean touchOverlayUserState;
    private TouchPad touchPad;
    private TextSink textSink;
    private TextView kbdButton, padToggleButton, editControlsButton, editorSettingsButton, editorDeleteButton, editorAddButton, editorDoneButton;
    private boolean editorPadWasVisible;
    private int lastPresentCount; private long lastFpsSampleMs; private float measuredFps;
    private long lastCpuTotal, lastCpuIdle; private float cpuLoadPercent = -1f;
    private static MainActivity current;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        S.apply(this, Launcher.get(prefs, "lang"));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout frame = new FrameLayout(this);
        SurfaceView sv = new SurfaceView(this);
        gameView = sv;
        sv.getHolder().addCallback(this);
        // Physical mouse events retain normal cursor/button behavior. Touchscreen gestures
        // never call nativeMouse: they only generate relative camera-look deltas.
        sv.setOnTouchListener((v, e) -> {
            if (!started || v.getWidth() <= 0 || v.getHeight() <= 0) return false;
            boolean mouse = (e.getSource() & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE;
            int act = e.getActionMasked();
            if (mouse) {
                float nx = e.getX() / v.getWidth(), ny = e.getY() / v.getHeight();
                int bs = e.getButtonState();
                int buttons = ((bs & MotionEvent.BUTTON_PRIMARY) != 0 ? 1 : 0)
                        | ((bs & MotionEvent.BUTTON_SECONDARY) != 0 ? 2 : 0)
                        | ((bs & MotionEvent.BUTTON_TERTIARY) != 0 ? 4 : 0);
                nativeMouse(nx, ny, buttons, 0);
                return true;
            }

            // This path is used when the virtual pad is hidden. A finger drag is look-only;
            // ACTION_DOWN/UP/CANCEL never synthesize a mouse button transition.
            if (act == MotionEvent.ACTION_DOWN) {
                surfaceLookPointer = e.getPointerId(0);
                surfaceLookX = e.getX(0);
                surfaceLookY = e.getY(0);
            } else if (act == MotionEvent.ACTION_MOVE && surfaceLookPointer >= 0) {
                int pointerIndex = e.findPointerIndex(surfaceLookPointer);
                if (pointerIndex >= 0) {
                    float x = e.getX(pointerIndex), y = e.getY(pointerIndex);
                    float sensitivity = touchPad != null ? touchPad.cameraSensitivity() : 1.0f;
                    float invert = touchPad != null && touchPad.cameraInvertY() ? -1.0f : 1.0f;
                    nativeMouseRelative(Math.round((x - surfaceLookX) * sensitivity),
                            Math.round((y - surfaceLookY) * sensitivity * invert));
                    surfaceLookX = x;
                    surfaceLookY = y;
                }
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL
                    || (act == MotionEvent.ACTION_POINTER_UP && e.getPointerId(e.getActionIndex()) == surfaceLookPointer)) {
                surfaceLookPointer = -1;
            }
            return true;
        });
        sv.setOnGenericMotionListener((v, e) -> {
            if (!started || (e.getSource() & InputDevice.SOURCE_MOUSE) != InputDevice.SOURCE_MOUSE || v.getWidth() <= 0) return false;
            float nx = e.getX() / v.getWidth(), ny = e.getY() / v.getHeight();
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_HOVER_MOVE || act == MotionEvent.ACTION_HOVER_ENTER) { nativeMouse(nx, ny, 0, 0); return true; }
            if (act == MotionEvent.ACTION_SCROLL) {
                int w = Math.round(e.getAxisValue(MotionEvent.AXIS_VSCROLL));
                if (w != 0) nativeMouse(nx, ny, 0, w);
                return true;
            }
            return false;
        });
        frame.addView(sv, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        // On-screen FPS gamepad (setting "Touch controls"; automatic = when no controller is there)
        touchPad = new TouchPad(this, new TouchPad.Listener() {
            @Override public void onPad(int buttons, int lt, int rt, int lx, int ly, int rx, int ry) {
                touchState[0] = buttons; touchState[1] = 0; touchState[2] = lt; touchState[3] = rt;
                touchState[4] = lx; touchState[5] = ly; touchState[6] = rx; touchState[7] = ry;
                sendMergedPad();
            }
            @Override public void onKey(int vk, boolean down) { nativeKey(vk, down); }
            @Override public void onCameraMouse(float dx, float dy) {
                if (!started) return;
                nativeMouseRelative(Math.round(dx), Math.round(dy));
            }
        });
        touchPad.setVisibility(View.GONE);
        frame.addView(touchPad, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        // Soft keyboard + quick TouchPad toggle top-right.
        textSink = new TextSink(this, (vk, down) -> nativeKey(vk, down));
        frame.addView(textSink, new FrameLayout.LayoutParams(1, 1));
        LinearLayout topTools = new LinearLayout(this);
        topTools.setOrientation(LinearLayout.HORIZONTAL);
        padToggleButton = new TextView(this);
        padToggleButton.setText("\uD83C\uDFAE");
        padToggleButton.setTextSize(20);
        padToggleButton.setTextColor(Color.argb(175, 255, 255, 255));
        padToggleButton.setPadding(22, 12, 16, 12);
        padToggleButton.setOnClickListener(v -> {
            touchOverlayOverride = true;
            touchOverlayUserState = touchPad.getVisibility() != View.VISIBLE;
            updateTouchPad();
        });
        padToggleButton.setVisibility(View.GONE);
        topTools.addView(padToggleButton);
        editControlsButton = new TextView(this);
        editControlsButton.setText("⚙️");
        editControlsButton.setTextSize(22);
        editControlsButton.setTextColor(Color.argb(190, 255, 255, 255));
        editControlsButton.setPadding(14, 12, 16, 12);
        editControlsButton.setVisibility(View.GONE);
        editControlsButton.setOnClickListener(v -> showOverlaySettings());
        topTools.addView(editControlsButton);
        editorSettingsButton = editorTool("⚙️", topTools, v -> showSelectedElementSettings());
        editorDeleteButton = editorTool("🗑️", topTools, v -> {
            if (!touchPad.removeSelected()) android.widget.Toast.makeText(this, R.string.touch_editor_select_delete, android.widget.Toast.LENGTH_SHORT).show();
        });
        editorAddButton = editorTool("＋", topTools, v -> showAddElementMenu());
        editorDoneButton = editorTool("✓", topTools, v -> finishTouchEditor());
        kbdButton = new TextView(this);
        kbdButton.setText("\u2328");
        kbdButton.setTextSize(22);
        kbdButton.setTextColor(Color.argb(170, 255, 255, 255));
        kbdButton.setPadding(16, 12, 26, 12);
        kbdButton.setOnClickListener(v -> textSink.toggle());
        kbdButton.setVisibility(View.GONE);
        topTools.addView(kbdButton);
        frame.addView(topTools, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END));
        hudView = new TextView(this);
        hudView.setTextColor(Color.WHITE);
        hudView.setTextSize(11);
        hudView.setTypeface(Typeface.MONOSPACE);
        hudView.setPadding(10, 7, 10, 7);
        hudView.setBackgroundColor(Color.argb(150, 0, 0, 0));
        hudView.setVisibility(View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        hudLp.leftMargin = 12; hudLp.topMargin = 12;
        frame.addView(hudView, hudLp);
        final boolean[] hudPositionRestored = { false };
        frame.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (!hudPositionRestored[0] && right > left && bottom > top) {
                hudPositionRestored[0] = true;
                restoreHudPosition(frame);
            }
        });
        hudView.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                v.setTag(new float[] { event.getRawX(), event.getRawY(),
                        ((FrameLayout.LayoutParams) v.getLayoutParams()).leftMargin,
                        ((FrameLayout.LayoutParams) v.getLayoutParams()).topMargin });
                return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                Object tag = v.getTag();
                if (!(tag instanceof float[])) return true;
                float[] start = (float[]) tag;
                FrameLayout parent = (FrameLayout) v.getParent();
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
                int maxX = Math.max(0, parent.getWidth() - v.getWidth());
                int maxY = Math.max(0, parent.getHeight() - v.getHeight());
                lp.leftMargin = Math.max(0, Math.min(maxX, Math.round(start[2] + event.getRawX() - start[0])));
                lp.topMargin = Math.max(0, Math.min(maxY, Math.round(start[3] + event.getRawY() - start[1])));
                v.setLayoutParams(lp);
                return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                persistHudPosition((FrameLayout) v.getParent(), v);
                v.setTag(null);
                return true;
            }
            return true;
        });
        current = this;
        ((android.hardware.input.InputManager) getSystemService(INPUT_SERVICE)).registerInputDeviceListener(
                new android.hardware.input.InputManager.InputDeviceListener() {
                    @Override public void onInputDeviceAdded(int id) {
                        if (isGamepad(InputDevice.getDevice(id))) {
                            Log.i(TAG, "gamepad added: " + InputDevice.getDevice(id));
                            updateTouchPad();
                            if (started) sendMergedPad();
                        }
                    }
                    @Override public void onInputDeviceRemoved(int id) {
                        physPads.remove(id);
                        physDigTrig.remove(id);
                        updateTouchPad();
                        if (started) sendMergedPad();
                    }
                    @Override public void onInputDeviceChanged(int id) { }
                }, ui);

        // While the game starts (and if it stops): a black screen with the status line, and
        // the log when asked for (setting "Protokoll beim Start" or "--ez show_log true").
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(4, 6, 10));
        root.setPadding(48, 36, 48, 24);
        TextView title = new TextView(this);
        title.setText("FAR CRY 2 · RECOMP");
        title.setTypeface(Typeface.create(Typeface.DEFAULT_BOLD, Typeface.BOLD_ITALIC));
        title.setTextColor(Launcher.ACCENT);
        title.setTextSize(22);
        root.addView(title);
        status = new TextView(this);
        status.setTextColor(Color.rgb(200, 206, 216));
        status.setTextSize(15);
        status.setPadding(0, 12, 0, 12);
        root.addView(status);
        ScrollView scroll = new ScrollView(this);
        log = new TextView(this);
        log.setTextColor(Color.rgb(170, 220, 170));
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(11);
        scroll.addView(log);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        overlay = root;
        overlay.setVisibility(started ? View.VISIBLE : View.GONE);
        frame.addView(root, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            pm.addThermalStatusListener(getMainExecutor(), this::onThermal);
            onThermal(pm.getCurrentThermalStatus());
        }
        launcher = new Launcher(this, prefs, new Launcher.Actions() {
            @Override public void play() { startGame(); }
            @Override public void importFolder() { pickFolder(); }
            @Override public void importZip() { pickZip(); }
            @Override public void cancelImport() { GameImporter im = importer; if (im != null) im.cancel(); }
            @Override public void onLanguageChanged(String lang) {
                S.apply(MainActivity.this, lang);
                touchPad.refreshLabels();
                launcher.refreshTexts();
                refreshLauncher();
            }
            @Override public void clearJitCache() {
                File dir = new File(userDir(), "jit-cache");
                int n = nativeClearJitCache(dir.getAbsolutePath());
                launcher.setStatusNotice(S.f(R.string.jit_cleared, n));
            }
            @Override public String jitCacheInfo() {
                File dir = new File(userDir(), "jit-cache");
                long bytes = dir.isDirectory() ? dirSize(dir) : 0;
                return bytes > 0 ? String.format(java.util.Locale.US, "%.1f MB", bytes / 1e6) : "";
            }
            @Override public void copyLog() {
                String tail = readLogTail100(new File(userDir(), "fc2recomp.log"));
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("FC2Recomp log", tail));
                launcher.setStatusNotice(S.t(R.string.log_copied));
            }
            @Override public void manageDrivers() { showDriverManager(); }
            @Override public void importSaves() { pickSaveFiles(); }
            @Override public void exportSaves() { chooseSaveToExport(); }
            @Override public GamerProfile.Settings loadGraphicsSettings() { return loadLauncherGraphicsSettings(); }
            @Override public void saveGraphicsSettings(GamerProfile.Settings settings) throws Exception { saveLauncherGraphicsSettings(settings); }
            @Override public void quit() { quitApplication(); }
        });
        frame.addView(launcher.root, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        launcher.root.setVisibility(started ? View.GONE : View.VISIBLE);
        setContentView(frame);
        immersive();
        refreshLauncher();

        // Development: "--ez unlock true" shows the game over an insecure lock screen and
        // dismisses it, so scripted tests can start on a sleeping device.
        if (getIntent().getBooleanExtra("unlock", false)) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
            android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km != null) km.requestDismissKeyguard(this, null);
        }
        String envs = getIntent().getStringExtra("env");          // development switches: "K=V;K2=V2"
        if (envs != null) for (String kv : envs.split(";")) {
            int eq = kv.indexOf('=');
            if (eq > 0) nativeSetEnv(kv.substring(0, eq).trim(), kv.substring(eq + 1).trim());
        }
        String dxvkConf = getIntent().getStringExtra("dxvk_conf");   // development: DXVK options, "a = b;c = d"
        if (dxvkConf != null) {
            try {
                File user = userDir();
                user.mkdirs();
                File conf = new File(user, "dxvk.conf");
                try (FileOutputStream fo = new FileOutputStream(conf)) { fo.write(dxvkConf.replace(';', '\n').getBytes("UTF-8")); }
                nativeSetEnv("DXVK_CONFIG_FILE", conf.getAbsolutePath());
            } catch (Exception e) { Log.e(TAG, "dxvk_conf", e); }
        }
        String url = getIntent().getStringExtra("import_url");
        boolean autostart = getIntent().getBooleanExtra("autostart", false);  // "--ez autostart true" skips the start screen
        // Only the explicit development flag pins the log over gameplay. The launcher's
        // "log on startup" preference must not keep the full-screen startup overlay visible.
        overlayPinned = getIntent().getBooleanExtra("show_log", false);
        String zipPath = getIntent().getStringExtra("import_zip");     // development: the ZIP import of the start screen, from a file
        if (zipPath != null) {
            File zf = new File(zipPath);
            launcher.importStarted();
            GameImporter im = new GameImporter(getContentResolver(), gameDir(),
                    (file, done, total, bps) -> ui.post(() -> launcher.importProgress(file, done, total, bps)));
            importer = im;
            new Thread(() -> {
                long t0 = SystemClock.elapsedRealtime();
                GameImporter.Result r = im.importZip(Uri.fromFile(zf), zf.length());
                importer = null;
                Log.i(TAG, "import_zip " + zipPath + ": " + (r.ok ? "ok" : "failed") + " in " + (SystemClock.elapsedRealtime() - t0) / 1000 + " s: " + r.message);
                ui.post(() -> { launcher.importFinished(r.ok, r.message); if (r.ok) refreshLauncher(); });
            }, "import").start();
        } else if (url != null) {
            status.setText("Importing game files from " + url + " ...");
            new Thread(() -> {
                String r = importFrom(url);
                ui.post(() -> { status.setText(r); refreshLauncher(); if (autostart) startGame(); });
            }).start();
        } else if (autostart && gameReady()) startGame();
        poll();
    }

    void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }
    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) immersive(); }

    // ---- surface -------------------------------------------------------------
    @Override public void surfaceCreated(SurfaceHolder h) { }
    /** The frame rate the game is capped to (setting "Bildrate", or TM_MAX_FPS in the "env" extra). */
    int targetFps() {
        String envs = getIntent().getStringExtra("env");
        if (envs != null) for (String kv : envs.split(";")) if (kv.trim().startsWith("TM_MAX_FPS=")) {
            try { return Integer.parseInt(kv.trim().substring(11).trim()); } catch (Exception ignored) { }
        }
        try { return Integer.parseInt(Launcher.get(prefs, "fps")); } catch (Exception e) { return 30; }
    }

    /** Ask for the display mode that fits the frame rate: the panel runs at 60 Hz unless an
     *  app wants more (and the system's "peak refresh rate" lets it). */
    // When the device gets hot Android caps the display at 60 Hz (on the Odin3 from thermal
    // status MODERATE, a "skin" sensor at ~49 C). A game that keeps asking for 120 then gets
    // every third refresh = 40 fps; asking for 60 while hot gives a clean 60.
    private int thermalCapFps;
    void onThermal(int status) {
        int cap = status >= android.os.PowerManager.THERMAL_STATUS_MODERATE && targetFps() > 60 ? 60 : 0;
        if (cap == thermalCapFps) return;
        thermalCapFps = cap;
        Log.i(TAG, "thermal status " + status + ": frame cap " + (cap > 0 ? cap + " fps" : "off"));
        if (started) { nativeSetMaxFps(cap); requestRefreshRate(surfaceHolderSurface()); }
    }

    void requestRefreshRate(Surface surface) {
        int fps = targetFps();
        if (fps <= 0) fps = 120;
        if (thermalCapFps > 0) fps = Math.min(fps, thermalCapFps);
        try {
            android.view.Display d = getWindowManager().getDefaultDisplay();
            android.view.Display.Mode cur = d.getMode(), best = null;
            for (android.view.Display.Mode m : d.getSupportedModes()) {
                if (m.getPhysicalWidth() != cur.getPhysicalWidth() || m.getPhysicalHeight() != cur.getPhysicalHeight()) continue;
                float r = m.getRefreshRate();
                if (r + 1f < fps) continue;                       // too slow for the target
                if (best == null || r < best.getRefreshRate()) best = m;   // the slowest that is fast enough
            }
            if (best != null) {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                if (lp.preferredDisplayModeId != best.getModeId()) {
                    lp.preferredDisplayModeId = best.getModeId();
                    getWindow().setAttributes(lp);
                }
                Log.i(TAG, "display mode " + best.getModeId() + " (" + best.getRefreshRate() + " Hz) for " + fps + " fps");
            }
            if (surface != null && android.os.Build.VERSION.SDK_INT >= 30)
                surface.setFrameRate((float) fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
        } catch (Exception e) { Log.w(TAG, "refresh rate", e); }
    }

    @Override public void surfaceChanged(SurfaceHolder h, int fmt, int w, int ht) {
        if (started) requestRefreshRate(h.getSurface());
        Log.i(TAG, "surfaceChanged " + w + "x" + ht);
        nativeSetSurface(h.getSurface());
        surfaceReady = true;
        if (startPending) { startPending = false; startGame(); }
        if (started && resumed) nativePause(false);
    }
    @Override public void surfaceDestroyed(SurfaceHolder h) {
        surfaceReady = false;
        // The game waits at its next frame (see onPause) until a new surface arrives;
        // the swap chain is rebuilt on it. "--ez exit_on_background true" restores the
        // old behaviour of ending the process here.
        if (started && getIntent().getBooleanExtra("exit_on_background", false)) {
            Log.i(TAG, "surface destroyed while running: exiting");
            android.os.Process.killProcess(android.os.Process.myPid());
        }
        if (started) nativePause(true);
        nativeSetSurface(null);
    }
    @Override protected void onPause() {
        resumed = false;
        if (started) {
            // Release latched and momentary virtual controls before the game loses focus.
            if (touchPad != null) touchPad.reset();
            java.util.Arrays.fill(touchState, 0);
            // Drop physical controller state too: Android may not deliver matching key-up
            // or axis events while this activity is in the background.
            for (int i = 0; i < physPads.size(); i++) java.util.Arrays.fill(physPads.valueAt(i), 0);
            for (int i = 0; i < physDigTrig.size(); i++) java.util.Arrays.fill(physDigTrig.valueAt(i), 0);
            sendMergedPad();
            surfaceLookPointer = -1;
            nativePause(true);
        }
        super.onPause();
    }
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        immersive();
        if (started && surfaceReady) nativePause(false);
    }

    // ---- game files ------------------------------------------------------------
    File gameDir() {
        String name = getIntent().getStringExtra("game_dir");      // development: another game data folder
        return new File(getExternalFilesDir(null), name != null && name.matches("[A-Za-z0-9_-]+") ? name : "FarCry2");
    }
    /**
     * App-private profile/config/log directory. The guest's C:\\Users tree is rooted here,
     * so this must match getFilesDir()/user rather than the app's external-files directory.
     */
    File userDir() {
        // Keep one authoritative profile root. The same directory is passed to the
        // native Win32 filesystem mapper and used by the launcher editor.
        return new File(getFilesDir(), "user");
    }

    /** Exact host path exposed to the guest as C:\\Users\\Player\\Documents\\My Games\\Far Cry 2. */
    File gamerProfileFile() {
        return new File(userDir(), "Users/Player/Documents/My Games/Far Cry 2/GamerProfile.xml");
    }

    /**
     * One-time migration from the old external-files location. Copy the original XML bytes
     * only when the new app-private profile does not exist; never overwrite the live profile.
     */
    private void migrateLegacyGamerProfile() {
        File target = gamerProfileFile();
        if (target.isFile()) return;
        File externalRoot = getExternalFilesDir(null);
        if (externalRoot == null) return;
        File legacy = new File(new File(externalRoot, "user"),
                "Users/Player/Documents/My Games/Far Cry 2/GamerProfile.xml");
        if (!legacy.isFile()) return;
        File parent = target.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
            Log.e(TAG, "Cannot create app-private GamerProfile directory: " + parent);
            return;
        }
        try (InputStream in = new java.io.FileInputStream(legacy);
             FileOutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            out.getFD().sync();
            Log.i(TAG, "Migrated GamerProfile.xml to app-private path: "
                    + target.getAbsolutePath() + " bytes=" + target.length());
        } catch (Exception e) {
            Log.e(TAG, "Failed to migrate legacy GamerProfile.xml", e);
        }
    }

    private GamerProfile.Settings loadLauncherGraphicsSettings() {
        migrateLegacyGamerProfile();
        File profile = gamerProfileFile();
        try {
            File canonical = profile.getCanonicalFile();
            Log.i(TAG, "GAMERPROFILE_LOAD path=" + canonical.getAbsolutePath()
                    + " exists=" + canonical.isFile() + " readable=" + canonical.canRead()
                    + " bytes=" + (canonical.isFile() ? canonical.length() : 0)
                    + " modified=" + (canonical.isFile() ? canonical.lastModified() : 0));
            GamerProfile.Settings loaded = GamerProfile.load(canonical);
            Log.i(TAG, "GAMERPROFILE_VALUES resolution=" + loaded.resolution
                    + " quality=" + loaded.quality + " texture=" + loaded.texture
                    + " shadows=" + loaded.shadows + " postFx=" + loaded.postFx
                    + " water=" + loaded.water + " vegetation=" + loaded.vegetation
                    + " vsync=" + loaded.vsync + " fullscreen=" + loaded.fullscreen);
            return loaded;
        } catch (Exception e) {
            Log.e(TAG, "GAMERPROFILE_LOAD_FAILED path=" + profile.getAbsolutePath(), e);
            return new GamerProfile.Settings();
        }
    }

    private static boolean sameGraphicsSettings(GamerProfile.Settings a, GamerProfile.Settings b) {
        return a != null && b != null
                && eq(a.resolution, b.resolution) && eq(a.quality, b.quality)
                && a.fullscreen == b.fullscreen && a.vsync == b.vsync
                && a.forceWidescreen == b.forceWidescreen && a.msaa == b.msaa
                && eq(a.texture, b.texture) && eq(a.shadows, b.shadows)
                && eq(a.postFx, b.postFx) && eq(a.water, b.water)
                && eq(a.vegetation, b.vegetation) && a.hdr == b.hdr
                && a.bloom == b.bloom && eq(a.brightness, b.brightness)
                && eq(a.contrast, b.contrast) && a.showFps == b.showFps
                && a.disableMip0Loading == b.disableMip0Loading
                && a.asyncShaderLoading == b.asyncShaderLoading
                && a.maxDriverBufferedFrames == b.maxDriverBufferedFrames;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equalsIgnoreCase(b);
    }

    private void saveLauncherGraphicsSettings(GamerProfile.Settings settings) throws Exception {
        if (settings == null) throw new java.io.IOException("Graphics settings are null");
        File profile = gamerProfileFile().getCanonicalFile();
        File expected = new File(userDir(), "Users/Player/Documents/My Games/Far Cry 2/GamerProfile.xml").getCanonicalFile();
        if (!profile.equals(expected)) {
            throw new java.io.IOException("Unexpected GamerProfile path: " + profile);
        }
        File parent = profile.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory())) {
            throw new java.io.IOException("Cannot create GamerProfile directory: " + parent);
        }
        Log.i(TAG, "GAMERPROFILE_SAVE_BEGIN path=" + profile.getAbsolutePath()
                + " parentWritable=" + parent.canWrite() + " oldBytes="
                + (profile.isFile() ? profile.length() : 0));
        GamerProfile.save(profile, settings);
        GamerProfile.Settings verified = GamerProfile.load(profile);
        if (!profile.isFile() || profile.length() <= 0 || !profile.canRead()
                || !sameGraphicsSettings(settings, verified)) {
            throw new java.io.IOException("GamerProfile write verification failed: path="
                    + profile.getAbsolutePath() + " exists=" + profile.isFile()
                    + " bytes=" + (profile.isFile() ? profile.length() : 0)
                    + " requestedResolution=" + settings.resolution
                    + " storedResolution=" + verified.resolution
                    + " requestedQuality=" + settings.quality
                    + " storedQuality=" + verified.quality);
        }
        Log.i(TAG, "GAMERPROFILE_SAVE_OK path=" + profile.getAbsolutePath()
                + " bytes=" + profile.length() + " modified=" + profile.lastModified()
                + " resolution=" + verified.resolution + " quality=" + verified.quality
                + " texture=" + verified.texture + " shadows=" + verified.shadows
                + " postFx=" + verified.postFx + " water=" + verified.water
                + " vegetation=" + verified.vegetation + " vsync=" + verified.vsync);
    }

    private void restoreLauncherGraphicsProfile() {
        migrateLegacyGamerProfile();
        File actual = gamerProfileFile();
        File parent = actual.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            Log.e(TAG, "Cannot create GamerProfile directory before launch: " + parent);
        }
        try {
            File canonical = actual.getCanonicalFile();
            Log.i(TAG, "GAMERPROFILE_LAUNCH path=" + canonical.getAbsolutePath()
                    + " exists=" + canonical.isFile() + " readable=" + canonical.canRead()
                    + " bytes=" + (canonical.isFile() ? canonical.length() : 0)
                    + " modified=" + (canonical.isFile() ? canonical.lastModified() : 0));
        } catch (Exception e) {
            Log.e(TAG, "GAMERPROFILE_LAUNCH_PATH_FAILED", e);
        }
    }

    boolean gameReady() { return GameImporter.installed(gameDir()); }

    void refreshLauncher() {
        File g = gameDir();
        if (!gameReady()) {
            launcher.setReady(false, S.t(R.string.need_game));
            return;
        }
        launcher.setReady(true, S.t(R.string.checking));
        new Thread(() -> {
            try {
                String fd = S.f(R.string.ready_detail, dirSize(g) / 1e9);
                ui.post(() -> launcher.setReady(true, fd));
            } catch (Exception e) {
                ui.post(() -> launcher.setReady(true, S.t(R.string.data_present)));
            }
        }).start();
    }

    static long dirSize(File f) {
        if (f.isFile()) return f.length();
        long n = 0; File[] l = f.listFiles();
        if (l != null) for (File c : l) n += dirSize(c);
        return n;
    }


    // ---- import (Storage Access Framework) ----------------------------------------
    void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(i, REQ_TREE); } catch (Exception e) { launcher.importFinished(false, S.f(R.string.no_picker, e.getMessage())); }
    }
    void pickZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/zip", "application/x-zip-compressed", "application/octet-stream" });
        try { startActivityForResult(i, REQ_ZIP); } catch (Exception e) { launcher.importFinished(false, S.f(R.string.no_picker, e.getMessage())); }
    }

    private void pickDriverZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/zip", "application/x-zip-compressed", "application/octet-stream" });
        try { startActivityForResult(i, REQ_DRIVER_ZIP); }
        catch (Exception e) { android.widget.Toast.makeText(this, e.getMessage(), android.widget.Toast.LENGTH_LONG).show(); }
    }

    private void importDriverPackage(Uri uri) {
        new Thread(() -> {
            try {
                DriverPackages.Driver driver = DriverPackages.importZip(getContentResolver(), uri, getFilesDir());
                ui.post(() -> {
                    prefs.edit().putString("custom_driver_id", driver.id).putString("driver", "turnip").apply();
                    android.widget.Toast.makeText(this, S.f(R.string.driver_installed, driver.label()), android.widget.Toast.LENGTH_LONG).show();
                    showDriverManager();
                });
            } catch (Exception e) {
                Log.e(TAG, "driver import failed", e);
                ui.post(() -> android.widget.Toast.makeText(this, "Driver import failed: " + e.getMessage(), android.widget.Toast.LENGTH_LONG).show());
            }
        }, "driver-import").start();
    }

    private void showDriverManager() {
        java.util.List<DriverPackages.Driver> drivers = DriverPackages.list(getFilesDir());
        String selected = prefs.getString("custom_driver_id", "");
        java.util.ArrayList<String> labels = new java.util.ArrayList<>();
        labels.add("System Vulkan");
        labels.add("Bundled Turnip");
        int checked = "system".equals(Launcher.get(prefs, "driver")) ? 0 : 1;
        for (DriverPackages.Driver driver : drivers) {
            labels.add(driver.label());
            if (driver.id.equals(selected)) checked = labels.size() - 1;
        }
        String[] items = labels.toArray(new String[0]);
        new android.app.AlertDialog.Builder(this).setTitle(R.string.driver_manager_title)
            .setSingleChoiceItems(items, checked, (dialog, which) -> {
                if (which == 0) {
                    prefs.edit().putString("driver", "system").remove("custom_driver_id").apply();
                } else if (which == 1) {
                    prefs.edit().putString("driver", "turnip").remove("custom_driver_id").apply();
                } else {
                    prefs.edit().putString("driver", "turnip").putString("custom_driver_id", drivers.get(which - 2).id).apply();
                }
                dialog.dismiss();
                android.widget.Toast.makeText(this, S.t(R.string.driver_next_launch), android.widget.Toast.LENGTH_SHORT).show();
            })
            .setNeutralButton(R.string.driver_import, (dialog, which) -> pickDriverZip())
            .setNegativeButton(R.string.driver_remove, (dialog, which) -> {
                String id = prefs.getString("custom_driver_id", "");
                if (!id.isEmpty() && DriverPackages.delete(getFilesDir(), id)) {
                    prefs.edit().remove("custom_driver_id").putString("driver", "auto").apply();
                }
                showDriverManager();
            })
            .setPositiveButton(R.string.btn_back, null).show();
    }


    // ---- Far Cry 2 save files (.sav) --------------------------------------------
    /** Save data is rooted in the same user directory passed to the native game runtime. */
    private File saveDirectory() {
        return new File(userDir(), "Users/Player/Documents/My Games/Far Cry 2");
    }

    private void pickSaveFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/octet-stream", "application/x-saved-game" });
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(i, REQ_SAVE_IMPORT); }
        catch (Exception e) { android.widget.Toast.makeText(this, S.f(R.string.no_picker, e.getMessage()), android.widget.Toast.LENGTH_LONG).show(); }
    }

    private String documentName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) { }
        String last = uri.getLastPathSegment();
        return last == null ? "save.sav" : last;
    }

    private boolean isSavName(String name) {
        return name != null && name.toLowerCase(java.util.Locale.ROOT).endsWith(".sav")
                && !name.contains("/") && !name.contains("\\") && !name.equals(".sav");
    }

    private void importSaveUris(java.util.ArrayList<Uri> uris) {
        java.util.ArrayList<Uri> valid = new java.util.ArrayList<>();
        java.util.ArrayList<String> names = new java.util.ArrayList<>();
        for (Uri uri : uris) {
            String name = documentName(uri);
            if (isSavName(name)) { valid.add(uri); names.add(name); }
        }
        if (valid.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.saves_no_valid_files, android.widget.Toast.LENGTH_LONG).show();
            launcher.showSaves();
            return;
        }
        File dir = saveDirectory();
        boolean overwrite = false;
        for (String name : names) if (new File(dir, name).exists()) { overwrite = true; break; }
        if (overwrite) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle(R.string.saves_overwrite_title)
                    .setMessage(R.string.saves_overwrite_message)
                    .setNegativeButton(R.string.btn_cancel, (d, w) -> launcher.showSaves())
                    .setPositiveButton(R.string.saves_overwrite, (d, w) -> copySaveImports(valid, names))
                    .show();
        } else copySaveImports(valid, names);
    }

    private void copySaveImports(java.util.ArrayList<Uri> uris, java.util.ArrayList<String> names) {
        new Thread(() -> {
            File dir = saveDirectory();
            boolean ok = true;
            int copied = 0;
            String error = "";
            try {
                if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("Cannot create save directory");
                byte[] buffer = new byte[64 * 1024];
                for (int n = 0; n < uris.size(); n++) {
                    File target = new File(dir, names.get(n));
                    File temp = new File(dir, names.get(n) + ".importing");
                    try (InputStream in = getContentResolver().openInputStream(uris.get(n));
                         FileOutputStream out = new FileOutputStream(temp)) {
                        if (in == null) throw new java.io.IOException("Cannot open " + names.get(n));
                        int count;
                        while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                        out.getFD().sync();
                    }
                    if (target.exists() && !target.delete()) throw new java.io.IOException("Cannot replace " + names.get(n));
                    if (!temp.renameTo(target)) throw new java.io.IOException("Cannot install " + names.get(n));
                    copied++;
                }
            } catch (Exception e) { ok = false; error = e.getMessage() == null ? e.toString() : e.getMessage(); }
            final boolean success = ok;
            final int count = copied;
            final String detail = error;
            ui.post(() -> {
                android.widget.Toast.makeText(this,
                        success ? S.f(R.string.saves_import_done, count) : S.f(R.string.saves_operation_failed, detail),
                        android.widget.Toast.LENGTH_LONG).show();
                launcher.showSaves();
            });
        }, "save-import").start();
    }

    private void chooseSaveToExport() {
        File dir = saveDirectory();
        File[] files = dir.listFiles((d, name) -> name.toLowerCase(java.util.Locale.ROOT).endsWith(".sav"));
        if (files == null || files.length == 0) {
            android.widget.Toast.makeText(this, R.string.saves_none_to_export, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        java.util.Arrays.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        String[] labels = new String[files.length];
        for (int n = 0; n < files.length; n++) labels[n] = files[n].getName();
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.saves_choose_export)
                .setItems(labels, (dialog, which) -> createSaveExport(files[which]))
                .setNegativeButton(R.string.btn_back, null)
                .show();
    }

    private void createSaveExport(File save) {
        pendingSaveExport = save;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, save.getName());
        try { startActivityForResult(i, REQ_SAVE_EXPORT); }
        catch (Exception e) { pendingSaveExport = null; android.widget.Toast.makeText(this, S.f(R.string.no_picker, e.getMessage()), android.widget.Toast.LENGTH_LONG).show(); }
    }

    private void exportSaveTo(Uri destination) {
        File source = pendingSaveExport;
        pendingSaveExport = null;
        if (source == null || !source.isFile()) return;
        new Thread(() -> {
            boolean ok = true;
            String error = "";
            try (InputStream in = new java.io.FileInputStream(source);
                 java.io.OutputStream out = getContentResolver().openOutputStream(destination, "wt")) {
                if (out == null) throw new java.io.IOException("Cannot create destination");
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                out.flush();
            } catch (Exception e) { ok = false; error = e.getMessage() == null ? e.toString() : e.getMessage(); }
            final boolean success = ok;
            final String detail = error;
            ui.post(() -> android.widget.Toast.makeText(this,
                    success ? S.f(R.string.saves_export_done, source.getName()) : S.f(R.string.saves_operation_failed, detail),
                    android.widget.Toast.LENGTH_LONG).show());
        }, "save-export").start();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SAVE_IMPORT) {
            if (res == RESULT_OK && data != null) {
                java.util.ArrayList<Uri> selected = new java.util.ArrayList<>();
                if (data.getClipData() != null) {
                    for (int n = 0; n < data.getClipData().getItemCount(); n++) selected.add(data.getClipData().getItemAt(n).getUri());
                } else if (data.getData() != null) selected.add(data.getData());
                importSaveUris(selected);
            } else launcher.showSaves();
            return;
        }
        if (req == REQ_SAVE_EXPORT) {
            if (res == RESULT_OK && data != null && data.getData() != null) exportSaveTo(data.getData());
            else pendingSaveExport = null;
            return;
        }
        if (req == REQ_DRIVER_ZIP) {
            if (res == RESULT_OK && data != null && data.getData() != null) importDriverPackage(data.getData());
            return;
        }
        if (res != RESULT_OK || data == null || data.getData() == null) { launcher.showImport(); return; }
        Uri uri = data.getData();
        long zipSize = -1;
        if (req == REQ_ZIP) {
            try (Cursor c = getContentResolver().query(uri, new String[] { OpenableColumns.SIZE }, null, null, null)) {
                if (c != null && c.moveToFirst() && !c.isNull(0)) zipSize = c.getLong(0);
            } catch (Exception ignored) { }
        }
        final long zs = zipSize;
        launcher.importStarted();
        GameImporter im = new GameImporter(getContentResolver(), gameDir(),
                (file, done, total, bps) -> ui.post(() -> launcher.importProgress(file, done, total, bps)));
        importer = im;
        new Thread(() -> {
            GameImporter.Result r = req == REQ_TREE ? im.importTree(uri) : im.importZip(uri, zs);
            importer = null;
            ui.post(() -> { launcher.importFinished(r.ok, r.message); if (r.ok) refreshLauncher(); });
        }, "import").start();
    }

    String importFrom(String base) {
        try {
            if (!base.endsWith("/")) base += "/";
            File dst = gameDir();
            dst.mkdirs();
            BufferedReader rd = new BufferedReader(new InputStreamReader(new URL(base + "manifest.txt").openStream()));
            String line; int n = 0; long bytes = 0;
            while ((line = rd.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                String[] parts = line.split("\t");
                String rel = parts[0];
                long size = parts.length > 1 ? Long.parseLong(parts[1]) : -1;
                File out = new File(dst, rel);
                if (out.isFile() && out.length() == size) continue;
                out.getParentFile().mkdirs();
                HttpURLConnection c = (HttpURLConnection) new URL(base + rel.replace(" ", "%20")).openConnection();
                try (InputStream in = c.getInputStream(); FileOutputStream fo = new FileOutputStream(out)) {
                    byte[] buf = new byte[1 << 20]; int k;
                    while ((k = in.read(buf)) > 0) { fo.write(buf, 0, k); bytes += k; }
                }
                n++;
                final String msg = "Imported " + rel + " (" + (bytes >> 20) + " MB so far)";
                ui.post(() -> status.setText(msg));
            }
            return "Import done: " + n + " files, " + (bytes >> 20) + " MB";
        } catch (Exception e) {
            Log.e(TAG, "import failed", e);
            return "Import failed: " + e;
        }
    }

    void startGame() {
        if (started || !gameReady() || importer != null) return;
        if (!surfaceReady) { startPending = true; return; }
        restoreLauncherGraphicsProfile();
        started = true;
        launcher.root.setVisibility(View.GONE);
        kbdButton.setVisibility(View.VISIBLE);
        padToggleButton.setVisibility(View.VISIBLE);
        editControlsButton.setVisibility(View.VISIBLE);
        lastPresentCount = nativePresentCount(); lastFpsSampleMs = SystemClock.elapsedRealtime();
        overlay.setVisibility(View.VISIBLE);
        // settings of the start screen; an "env" extra given at launch takes precedence
        String envs = getIntent().getStringExtra("env");
        envs = envs == null ? "" : ";" + envs + ";";
        if (!envs.contains(";TM_MAX_FPS=")) nativeSetEnv("TM_MAX_FPS", Launcher.get(prefs, "fps"));
        // AC_VSYNC defaults per Vulkan driver in vk_driver.cpp: MAILBOX (0) on Mesa Turnip
        // (avoids FIFO half-rate quantization to 20/30 fps), FIFO (1) on stock Qualcomm driver.
        requestRefreshRate(surfaceHolderSurface());
        if (thermalCapFps > 0) nativeSetMaxFps(thermalCapFps);
        if (!envs.contains(";AC_LANGUAGE=")) nativeSetEnv("AC_LANGUAGE", Launcher.get(prefs, "lang"));
        String customDriverId = prefs.getString("custom_driver_id", "");
        DriverPackages.Driver customDriver = DriverPackages.selected(getFilesDir(), customDriverId);
        if (customDriver != null) {
            File customDir = new File(DriverPackages.root(getFilesDir()), customDriver.id);
            nativeSetEnv("AC_VK_DRIVER_DIR", customDir.getAbsolutePath());
            nativeSetEnv("AC_VK_DRIVER_LIB", customDriver.library);
            nativeSetEnv("AC_VK_DRIVER_NAME", customDriver.label());
        } else {
            nativeSetEnv("AC_VK_DRIVER_DIR", "");
            nativeSetEnv("AC_VK_DRIVER_LIB", "");
            nativeSetEnv("AC_VK_DRIVER_NAME", "");
            if (!envs.contains(";AC_VK_DRIVER=")) nativeSetEnv("AC_VK_DRIVER", Launcher.get(prefs, "driver"));
        }
        File user = userDir();
        File temp = new File(getCacheDir(), "temp");
        user.mkdirs(); temp.mkdirs();
        status.setText("Starting FarCry2.exe ...");
        // Report the controllers as connected from the start (handhelds have one built in):
        // the engine only looks for newly connected XInput pads now and then, so a
        // first button press on a "not yet connected" pad would be missed.
        assignPads();
        nativeStart(new File(gameDir(), "bin/FarCry2.exe").getAbsolutePath(), gameDir().getAbsolutePath(),
                user.getAbsolutePath(), temp.getAbsolutePath());
    }

    void poll() {
        ui.postDelayed(() -> {
            if (started) {
                String s = nativeStatus();
                if (nativeIsLazyJit() && nativePresentCount() == 0) {
                    long[] st = nativeJitStats();
                    if (st != null && st.length == 2 && (st[0] > 0 || st[1] > 0)) {
                        String jitLine = String.format(java.util.Locale.US, "Lazy JIT: %,d compiled · %,d cached", st[0], st[1]);
                        s = (s != null && !s.isEmpty()) ? (s + "\n" + jitLine) : jitLine;
                    }
                }
                if (s != null && !s.isEmpty()) status.setText(s);
                boolean stopped = s != null && (s.startsWith("Stopped") || s.startsWith("signal") || s.startsWith("Guest entry returned"));
                boolean show = overlayPinned || stopped || nativePresentCount() == 0;
                overlay.setVisibility(show ? View.VISIBLE : View.GONE);
                updateHudMetrics();
                if (show) { String t = nativeLogTail(); if (t != null) log.setText(t); }
            }
            poll();
        }, 300);
    }

    private static final String[] HUD_KEYS = {
            "hud_fps", "hud_driver", "hud_renderer", "hud_gpu_temp", "hud_cpu_temp",
            "hud_battery_temp", "hud_cpu_load", "hud_gpu_load", "hud_battery_level", "hud_battery_load"
    };
    private static final int[] HUD_LABELS = {
            R.string.hud_fps, R.string.hud_driver, R.string.hud_renderer, R.string.hud_gpu_temp,
            R.string.hud_cpu_temp, R.string.hud_battery_temp, R.string.hud_cpu_load,
            R.string.hud_gpu_load, R.string.hud_battery_level, R.string.hud_battery_load
    };
    private boolean hudEnabled(int i) { return prefs.getBoolean(HUD_KEYS[i], i == 0); }

    private void showOverlaySettings() {
        new android.app.AlertDialog.Builder(this).setTitle(R.string.overlay_settings)
                .setItems(new String[] {
                        S.t(R.string.overlay_editor),
                        S.t(R.string.overlay_hud),
                        S.t(R.string.overlay_analog),
                        S.t(R.string.btn_quit)
                }, (d, which) -> {
                    if (which == 0) showTouchEditor();
                    else if (which == 1) showHudSettings();
                    else if (which == 2) showAnalogSettings();
                    else if (which == 3) quitApplication();
                }).show();
    }

    private void quitApplication() {
        if (started) {
            if (touchPad != null) touchPad.reset();
            java.util.Arrays.fill(touchState, 0);
            for (int i = 0; i < physPads.size(); i++) java.util.Arrays.fill(physPads.valueAt(i), 0);
            for (int i = 0; i < physDigTrig.size(); i++) java.util.Arrays.fill(physDigTrig.valueAt(i), 0);
            sendMergedPad();
            nativePause(true);
        }
        finishAndRemoveTask();
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    private void showHudSettings() {
        boolean[] checked = new boolean[HUD_KEYS.length];
        String[] labels = new String[HUD_KEYS.length];
        for (int i = 0; i < HUD_KEYS.length; i++) { checked[i] = hudEnabled(i); labels[i] = S.t(HUD_LABELS[i]); }
        new android.app.AlertDialog.Builder(this).setTitle(R.string.hud_settings)
                .setMultiChoiceItems(labels, checked, (d, which, value) -> {
                    prefs.edit().putBoolean(HUD_KEYS[which], value).apply();
                    updateHudMetrics();
                }).setPositiveButton(R.string.btn_back, null).show();
    }

    private void showAnalogSettings() {
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = Math.round(16 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, 0);
        android.widget.SeekBar stickSens = addSettingSlider(box, R.string.analog_stick_sensitivity, 25, 300,
                Math.round(touchPad.stickSensitivity() * 100));
        android.widget.SeekBar stickDz = addSettingSlider(box, R.string.analog_stick_deadzone, 0, 35,
                Math.round(touchPad.stickDeadzone() * 100));
        android.widget.SeekBar cameraSens = addSettingSlider(box, R.string.analog_camera_sensitivity, 25, 300,
                Math.round(touchPad.cameraSensitivity() * 100));
        android.widget.SeekBar cameraDz = addSettingSlider(box, R.string.analog_camera_deadzone, 0, 20,
                Math.round(touchPad.cameraDeadzone() * 100));
        android.widget.TextView movementLabel = new android.widget.TextView(this);
        movementLabel.setText(R.string.analog_movement_mode); box.addView(movementLabel);
        android.widget.Spinner movement = new android.widget.Spinner(this);
        movement.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[] { S.t(R.string.analog_mode_stick), S.t(R.string.analog_mode_wasd) }));
        movement.setSelection(touchPad.movementMode().equals("wasd") ? 1 : 0); box.addView(movement);
        android.widget.CheckBox aimAssistInput = new android.widget.CheckBox(this);
        aimAssistInput.setText(R.string.analog_aim_assist_input);
        aimAssistInput.setChecked(touchPad.aimAssistInputEnabled());
        box.addView(aimAssistInput);
        android.widget.TextView aimAssistNote = new android.widget.TextView(this);
        aimAssistNote.setText(R.string.analog_aim_assist_note);
        box.addView(aimAssistNote);
        android.widget.TextView cameraLabel = new android.widget.TextView(this);
        cameraLabel.setText(R.string.analog_camera_mode); box.addView(cameraLabel);
        android.widget.Spinner camera = new android.widget.Spinner(this);
        camera.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[] { S.t(R.string.analog_mode_right_stick), S.t(R.string.analog_mode_mouse) }));
        camera.setSelection(touchPad.cameraMode().equals("mouse") ? 1 : 0);
        camera.setEnabled(!aimAssistInput.isChecked());
        aimAssistInput.setOnCheckedChangeListener((button, checked) -> { camera.setEnabled(!checked); if (checked) camera.setSelection(0); });
        box.addView(camera);
        android.widget.CheckBox invertY = new android.widget.CheckBox(this);
        invertY.setText(R.string.analog_invert_camera_y);
        invertY.setChecked(touchPad.cameraInvertY()); box.addView(invertY);
        new android.app.AlertDialog.Builder(this).setTitle(R.string.analog_settings).setView(box)
                .setPositiveButton(R.string.btn_back, (d, w) -> {
                    touchPad.setAnalogSettings(
                        (stickSens.getProgress() + (Integer) stickSens.getTag()) / 100f, (stickDz.getProgress() + (Integer) stickDz.getTag()) / 100f,
                        (cameraSens.getProgress() + (Integer) cameraSens.getTag()) / 100f, (cameraDz.getProgress() + (Integer) cameraDz.getTag()) / 100f);
                    touchPad.setAimAssistInput(aimAssistInput.isChecked());
                    touchPad.setControlModes(movement.getSelectedItemPosition() == 1 ? "wasd" : "stick",
                            camera.getSelectedItemPosition() == 1 ? "mouse" : "stick");
                    touchPad.setCameraInvertY(invertY.isChecked());
                })
                .setNegativeButton(R.string.btn_cancel, null).show();
    }

    private android.widget.SeekBar addSettingSlider(LinearLayout parent, int labelRes, int min, int max, int value) {
        TextView label = new TextView(this); label.setText(S.t(labelRes)); parent.addView(label);
        android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(max - min); bar.setProgress(Math.max(0, Math.min(max - min, value - min)));
        bar.setTag(min); parent.addView(bar); return bar;
    }

    private void restoreHudPosition(FrameLayout parent) {
        if (hudView == null) return;
        float x = prefs.getFloat("hud_position_x", 0.01f);
        float y = prefs.getFloat("hud_position_y", 0.01f);
        hudView.post(() -> {
            int maxX = Math.max(0, parent.getWidth() - hudView.getWidth());
            int maxY = Math.max(0, parent.getHeight() - hudView.getHeight());
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) hudView.getLayoutParams();
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = Math.round(Math.max(0f, Math.min(1f, x)) * maxX);
            lp.topMargin = Math.round(Math.max(0f, Math.min(1f, y)) * maxY);
            hudView.setLayoutParams(lp);
        });
    }

    private void persistHudPosition(FrameLayout parent, View view) {
        int maxX = Math.max(0, parent.getWidth() - view.getWidth());
        int maxY = Math.max(0, parent.getHeight() - view.getHeight());
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
        prefs.edit()
                .putFloat("hud_position_x", maxX == 0 ? 0f : lp.leftMargin / (float) maxX)
                .putFloat("hud_position_y", maxY == 0 ? 0f : lp.topMargin / (float) maxY)
                .apply();
    }

    private void updateHudMetrics() {
        if (hudView == null || !started) return;
        StringBuilder out = new StringBuilder();
        int count = nativePresentCount();
        long now = SystemClock.elapsedRealtime();
        if (lastFpsSampleMs == 0) { lastFpsSampleMs = now; lastPresentCount = count; }
        long elapsed = now - lastFpsSampleMs;
        if (elapsed >= 500) {
            int frames = count - lastPresentCount;
            measuredFps = frames >= 0 ? frames * 1000f / elapsed : 0f;
            lastPresentCount = count; lastFpsSampleMs = now;
        }
        if (hudEnabled(0)) appendHud(out, S.f(R.string.hud_fps_value, measuredFps));
        if (hudEnabled(1)) appendHud(out, S.f(R.string.hud_driver_value, driverDescription()));
        if (hudEnabled(2)) appendHud(out, S.t(R.string.hud_renderer_value));
        if (hudEnabled(3)) appendHud(out, S.f(R.string.hud_temp_value, "GPU", thermalTemp("gpu")));
        if (hudEnabled(4)) appendHud(out, S.f(R.string.hud_temp_value, "CPU", thermalTemp("cpu")));
        if (hudEnabled(5)) appendHud(out, S.f(R.string.hud_temp_value, "BAT", batteryTemp()));
        if (hudEnabled(6)) appendHud(out, S.f(R.string.hud_load_value, "CPU", cpuLoad()));
        if (hudEnabled(7)) appendHud(out, S.f(R.string.hud_load_value, "GPU", gpuLoad()));
        if (hudEnabled(8)) appendHud(out, S.f(R.string.hud_battery_value, batteryLevel()));
        if (hudEnabled(9)) appendHud(out, S.f(R.string.hud_current_value, batteryCurrent()));
        hudView.setText(out.toString());
        hudView.setVisibility(out.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private void appendHud(StringBuilder out, String line) { if (out.length() > 0) out.append('\n'); out.append(line); }
    private String driverDescription() {
        try {
            String active = nativeDriverInfo();
            if (active != null && !active.isEmpty()) return active;
        } catch (UnsatisfiedLinkError ignored) { }
        String d = Launcher.get(prefs, "driver");
        if ("turnip".equals(d)) return "Turnip (selected)";
        if ("system".equals(d)) return "System Vulkan (selected)";
        return getString(R.string.hud_driver_auto);
    }
    private String thermalTemp(String wanted) {
        try {
            File root = new File("/sys/class/thermal");
            File[] zones = root.listFiles((dir, name) -> name.startsWith("thermal_zone"));
            if (zones == null) return "N/A";
            for (File z : zones) {
                String type = readSmall(new File(z, "type")).toLowerCase(java.util.Locale.ROOT);
                if (!type.contains(wanted)) continue;
                String raw = readSmall(new File(z, "temp")).trim();
                if (raw.isEmpty()) continue;
                float value = Float.parseFloat(raw);
                if (Math.abs(value) > 1000f) value /= 1000f;
                if (value > 0 && value < 150) return String.format(java.util.Locale.US, "%.1f°C", value);
            }
        } catch (Exception ignored) { }
        return "N/A";
    }
    private String batteryTemp() {
        try {
            Intent i = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) return "N/A";
            int t = i.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1);
            return t > 0 ? String.format(java.util.Locale.US, "%.1f°C", t / 10f) : "N/A";
        } catch (Exception e) { return "N/A"; }
    }
    private String batteryCurrent() {
        try {
            Intent i = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) return "N/A";
            int ua = i.getIntExtra("current_now", Integer.MIN_VALUE);
            return ua == Integer.MIN_VALUE ? "N/A" : String.format(java.util.Locale.US, "%+.0f mA", ua / 1000f);
        } catch (Exception e) { return "N/A"; }
    }
    private String batteryLevel() {
        try {
            Intent i = registerReceiver(null, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) return "N/A";
            int level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
            int scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
            return level >= 0 && scale > 0 ? (level * 100 / scale) + "%" : "N/A";
        } catch (Exception e) { return "N/A"; }
    }
    private String cpuLoad() {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new java.io.FileInputStream("/proc/stat")))) {
            String[] v = br.readLine().trim().split("\\s+");
            long total = 0; for (int i = 1; i < v.length; i++) total += Long.parseLong(v[i]);
            long idle = Long.parseLong(v[4]) + (v.length > 5 ? Long.parseLong(v[5]) : 0);
            long dt = total - lastCpuTotal, di = idle - lastCpuIdle;
            lastCpuTotal = total; lastCpuIdle = idle;
            if (dt > 0) cpuLoadPercent = 100f * (dt - di) / dt;
            return cpuLoadPercent >= 0 ? String.format(java.util.Locale.US, "%.0f%%", cpuLoadPercent) : "N/A";
        } catch (Exception e) { return "N/A"; }
    }
    private String gpuLoad() {
        String[] paths = { "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage", "/sys/class/kgsl/kgsl-3d0/busy_percent",
                "/sys/devices/platform/kgsl-3d0.0/gpu_busy_percentage" };
        for (String path : paths) {
            String v = readSmall(new File(path)).trim();
            if (!v.isEmpty()) return v.endsWith("%") ? v : v + "%";
        }
        File devfreq = new File("/sys/class/devfreq");
        File[] nodes = devfreq.listFiles();
        if (nodes != null) for (File node : nodes) {
            String name = node.getName().toLowerCase(java.util.Locale.ROOT);
            String v = readSmall(new File(node, "load")).trim();
            if (v.isEmpty()) v = readSmall(new File(node, "gpu_busy_percentage")).trim();
            if (!v.isEmpty() && (name.contains("gpu") || name.contains("kgsl"))) return v.endsWith("%") ? v : v + "%";
        }
        return "N/A";
    }
    private static String readSmall(File f) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(f)))) {
            String line = br.readLine(); return line == null ? "" : line;
        } catch (Exception e) { return ""; }
    }

    /** OOM-safe reader for the last 100 lines of fc2recomp.log (at most 32 KiB). */
    static String readLogTail100(File f) {
        if (!f.isFile()) return "(no log yet)";
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            long len = raf.length();
            int cap = (int) Math.min(len, 32768L);
            raf.seek(len - cap);
            byte[] buf = new byte[cap];
            raf.readFully(buf);
            String text = new String(buf, java.nio.charset.StandardCharsets.UTF_8);
            String[] lines = text.split("\n");
            int start = Math.max(0, lines.length - 100);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < lines.length; i++) sb.append(lines[i]).append('\n');
            return sb.toString();
        } catch (Exception e) {
            return "Log read error: " + e.getMessage();
        }
    }

    // ---- input: gamepad -> XInput controller 0, keyboard -> Windows keys ----------
    static int xinputBit(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return 0x0001;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0x0002;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0x0004;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0x0008;
            case KeyEvent.KEYCODE_BUTTON_START: return 0x0010;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return 0x0020;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return 0x0040;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return 0x0080;
            case KeyEvent.KEYCODE_BUTTON_L1: return 0x0100;
            case KeyEvent.KEYCODE_BUTTON_R1: return 0x0200;
            case KeyEvent.KEYCODE_BUTTON_A: return 0x1000;
            case KeyEvent.KEYCODE_BUTTON_B: return 0x2000;
            case KeyEvent.KEYCODE_BUTTON_X: return 0x4000;
            case KeyEvent.KEYCODE_BUTTON_Y: return 0x8000;
        }
        return 0;
    }
    static int windowsKey(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) return 'A' + (keyCode - KeyEvent.KEYCODE_A);
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) return '0' + (keyCode - KeyEvent.KEYCODE_0);
        if (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12) return 0x70 + (keyCode - KeyEvent.KEYCODE_F1);
        switch (keyCode) {
            case KeyEvent.KEYCODE_ENTER: return 0x0D;
            case KeyEvent.KEYCODE_ESCAPE: return 0x1B;
            case KeyEvent.KEYCODE_SPACE: return 0x20;
            case KeyEvent.KEYCODE_DEL: return 0x08;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 0x2E;
            case KeyEvent.KEYCODE_TAB: return 0x09;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0x25;
            case KeyEvent.KEYCODE_DPAD_UP: return 0x26;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0x27;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0x28;
        }
        return 0;
    }
    private int[] physPadFor(int devId) {
        int[] st = physPads.get(devId);
        if (st == null) { st = new int[8]; physPads.put(devId, st); }
        return st;
    }
    private int[] physTrigFor(int devId) {
        int[] t = physDigTrig.get(devId);
        if (t == null) { t = new int[2]; physDigTrig.put(devId, t); }
        return t;
    }
    /** Merge virtual TouchPad + all physical/BT gamepads into XInput slot 0 and mirror safe menu keys. */
    void sendMergedPad() {
        int buttons = touchState[0] | touchState[1];
        int lt = touchState[2], rt = touchState[3];
        int lx = touchState[4], ly = touchState[5], rx = touchState[6], ry = touchState[7];
        long lMag = (long) lx * lx + (long) ly * ly;
        long rMag = (long) rx * rx + (long) ry * ry;
        for (int i = 0; i < physPads.size(); i++) {
            int[] st = physPads.valueAt(i);
            buttons |= st[0] | st[1];
            if (st[2] > lt) lt = st[2];
            if (st[3] > rt) rt = st[3];
            long lm = (long) st[4] * st[4] + (long) st[5] * st[5];
            if (lm > lMag) { lMag = lm; lx = st[4]; ly = st[5]; }
            long rm = (long) st[6] * st[6] + (long) st[7] * st[7];
            if (rm > rMag) { rMag = rm; rx = st[6]; ry = st[7]; }
        }
        // Always keep XInput slot 0 connected so Far Cry 2 accepts BT/touch input immediately.
        nativePad(0, true, buttons, lt, rt, lx, ly, rx, ry);

        // Far Cry 2 PC ignores XInput in intro & all menus (menus only listen to keyboard/mouse).
        // Mirror conflict-free navigation keys on button edges so both BT gamepads and TouchPad
        // navigate menus, confirm (A -> Enter), pause/go back (START -> Esc), and skip intro!
        int changed = buttons ^ prevMergedButtons;
        if (changed != 0) {
            prevMergedButtons = buttons;
            if ((changed & 0x0001) != 0) nativeKey(0x26, (buttons & 0x0001) != 0); // DPAD_UP -> VK_UP
            if ((changed & 0x0002) != 0) nativeKey(0x28, (buttons & 0x0002) != 0); // DPAD_DOWN -> VK_DOWN
            if ((changed & 0x0004) != 0) nativeKey(0x25, (buttons & 0x0004) != 0); // DPAD_LEFT -> VK_LEFT
            if ((changed & 0x0008) != 0) nativeKey(0x27, (buttons & 0x0008) != 0); // DPAD_RIGHT -> VK_RIGHT
            if ((changed & 0x1000) != 0) nativeKey(0x0D, (buttons & 0x1000) != 0); // A -> VK_RETURN (menu OK / intro skip; unused in 3D)
            if ((changed & 0x0010) != 0) nativeKey(0x1B, (buttons & 0x0010) != 0); // START -> VK_ESCAPE (pause / menu back)
        }
    }
    static boolean isGamepad(InputDevice d) {
        if (d == null || d.isVirtual()) return false;
        int src = d.getSources();
        if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) return true;
        if ((src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
            // Avoid mistaking phone accelerometers, styluses, or fingerprint sensors for gamepads
            boolean[] has = d.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
                    KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_1);
            for (boolean b : has) if (b) return true;
        }
        return false;
    }
    boolean anyGamepad() {
        for (int id : InputDevice.getDeviceIds()) if (isGamepad(InputDevice.getDevice(id))) return true;
        return false;
    }
    /** Initializes XInput slot 0 and TouchPad visibility at game start. */
    void assignPads() {
        touchOverlayOverride = false;
        updateTouchPad();
        sendMergedPad();
    }
    private TextView editorTool(String glyph, LinearLayout parent, View.OnClickListener click) {
        TextView b = new TextView(this);
        b.setText(glyph); b.setTextSize(22); b.setTextColor(Color.WHITE);
        b.setPadding(12, 12, 12, 12); b.setVisibility(View.GONE); b.setOnClickListener(click);
        parent.addView(b); return b;
    }

    private void setEditorToolsVisible(boolean visible) {
        int v = visible ? View.VISIBLE : View.GONE;
        if (editorSettingsButton != null) editorSettingsButton.setVisibility(v);
        if (editorDeleteButton != null) editorDeleteButton.setVisibility(v);
        if (editorAddButton != null) editorAddButton.setVisibility(v);
        if (editorDoneButton != null) editorDoneButton.setVisibility(v);
    }

    private void showTouchEditor() {
        if (touchPad == null) return;
        if (!touchPad.isEditMode()) {
            editorPadWasVisible = touchPad.getVisibility() == View.VISIBLE;
            touchPad.setVisibility(View.VISIBLE);
            touchPad.setEditMode(true);
            setEditorToolsVisible(true);
            if (editControlsButton != null) editControlsButton.setVisibility(View.GONE);
            return;
        }
        showTouchEditorMenu();
    }

    private void finishTouchEditor() {
        if (touchPad == null) return;
        touchPad.saveLayout();
        touchPad.setEditMode(false);
        setEditorToolsVisible(false);
        if (editControlsButton != null) editControlsButton.setVisibility(View.VISIBLE);
        if (!editorPadWasVisible) touchPad.setVisibility(View.GONE);
    }

    private void showTouchEditorMenu() {
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.touch_editor_title)
                .setItems(new String[] { S.t(R.string.touch_editor_save), S.t(R.string.touch_editor_done) }, (d, which) -> {
                    if (which == 0) {
                        touchPad.saveLayout();
                        android.widget.Toast.makeText(this, R.string.touch_editor_saved, android.widget.Toast.LENGTH_SHORT).show();
                        showTouchEditorMenu();
                    } else {
                        finishTouchEditor();
                    }
                }).setOnCancelListener(d -> { /* Keep editor active; controls remain freely movable. */ }).show();
    }

    private static final String[] EDITOR_ACTION_NAMES = {
            "A", "B", "X", "Y", "LB", "RB", "LT", "RT", "L3", "R3",
            "D-pad Up", "D-pad Down", "D-pad Left", "D-pad Right", "START", "BACK", "Left Stick", "Right Stick"
    };
    private static final int[] EDITOR_ACTION_BITS = {
            TouchPad.A, TouchPad.B, TouchPad.X, TouchPad.Y, TouchPad.LB, TouchPad.RB,
            TouchPad.LT, TouchPad.RT, TouchPad.L3, TouchPad.R3, TouchPad.DUP, TouchPad.DDOWN,
            TouchPad.DLEFT, TouchPad.DRIGHT, TouchPad.START, TouchPad.BACK, TouchPad.STICK_L, TouchPad.STICK_R
    };

    private void showAddElementMenu() {
        if (!touchPad.isEditMode()) showTouchEditor();
        new android.app.AlertDialog.Builder(this).setTitle(R.string.touch_editor_add)
                .setItems(EDITOR_ACTION_NAMES, (d, index) -> {
                    String label = EDITOR_ACTION_NAMES[index];
                    if (EDITOR_ACTION_BITS[index] == TouchPad.LT) label = S.t(R.string.touch_lock);
                    if (EDITOR_ACTION_BITS[index] == TouchPad.RT) label = S.t(R.string.touch_high);
                    if (!touchPad.addButton(label, EDITOR_ACTION_BITS[index]))
                        android.widget.Toast.makeText(this, R.string.touch_editor_limit, android.widget.Toast.LENGTH_SHORT).show();
                }).show();
    }

    private void showSelectedElementSettings() {
        String current = touchPad.selectedLabel();
        if (current == null) {
            android.widget.Toast.makeText(this, R.string.touch_editor_select_size, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        android.widget.LinearLayout panel = new android.widget.LinearLayout(this);
        panel.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = Math.round(18 * getResources().getDisplayMetrics().density);
        panel.setPadding(pad, pad, pad, 0);
        android.widget.Spinner action = new android.widget.Spinner(this);
        android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_item, EDITOR_ACTION_NAMES);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        action.setAdapter(adapter);
        int selected = 0;
        for (int i = 0; i < EDITOR_ACTION_BITS.length; i++) if (EDITOR_ACTION_BITS[i] == touchPad.selectedBit()) { selected = i; break; }
        action.setSelection(selected);
        panel.addView(action);
        android.widget.TextView behaviorLabel = new android.widget.TextView(this);
        behaviorLabel.setText(R.string.touch_editor_behavior); panel.addView(behaviorLabel);
        android.widget.Spinner behavior = new android.widget.Spinner(this);
        behavior.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[] { S.t(R.string.touch_editor_hold), S.t(R.string.touch_editor_toggle) }));
        behavior.setSelection(touchPad.selectedToggleMode() ? 1 : 0);
        behavior.setEnabled(touchPad.selectedBit() != TouchPad.STICK_L && touchPad.selectedBit() != TouchPad.STICK_R);
        panel.addView(behavior);
        android.widget.TextView sizeLabel = new android.widget.TextView(this);
        sizeLabel.setText(R.string.touch_editor_size);
        panel.addView(sizeLabel);
        android.widget.SeekBar size = new android.widget.SeekBar(this);
        size.setMax(100);
        size.setProgress(Math.max(0, Math.min(100, Math.round((touchPad.selectedSize() - 0.025f) / 0.135f * 100f))));
        panel.addView(size);
        android.widget.TextView opacityLabel = new android.widget.TextView(this);
        opacityLabel.setText(R.string.touch_editor_opacity);
        panel.addView(opacityLabel);
        android.widget.SeekBar opacity = new android.widget.SeekBar(this);
        opacity.setMax(100); opacity.setProgress(Math.round(touchPad.selectedOpacity() * 100f));
        panel.addView(opacity);
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.touch_editor_settings).setView(panel)
                .setPositiveButton(R.string.btn_back, (d, w) -> {
                    int i = action.getSelectedItemPosition();
                    touchPad.setSelectedAction(EDITOR_ACTION_NAMES[i], EDITOR_ACTION_BITS[i]);
                    touchPad.setSelectedToggleMode(behavior.isEnabled() && behavior.getSelectedItemPosition() == 1);
                    touchPad.setSelectedSize(0.025f + size.getProgress() / 100f * 0.135f);
                    touchPad.setSelectedOpacity(Math.max(8, opacity.getProgress()) / 100f);
                    touchPad.saveLayout();
                }).setNegativeButton(R.string.btn_cancel, null).create();
        dlg.show();
    }

    /** Shows the touch pad per user toggle or setting ("auto": only without a physical controller). */
    void updateTouchPad() {
        String mode = Launcher.get(prefs, "touch");
        boolean show = started && (touchOverlayOverride
                ? touchOverlayUserState
                : (mode.equals("on") || (mode.equals("auto") && !anyGamepad())));
        if (show && touchPad.getVisibility() != View.VISIBLE) {
            touchPad.setVisibility(View.VISIBLE);
        } else if (!show && touchPad.getVisibility() == View.VISIBLE) {
            touchPad.reset();
            touchPad.setVisibility(View.GONE);
            java.util.Arrays.fill(touchState, 0);
            if (started) sendMergedPad();
        }
        if (padToggleButton != null) {
            padToggleButton.setAlpha(show ? 1.0f : 0.45f);
        }
    }

    /** Vibration from the game (XInputSetState, called on a game thread via JNI). */
    @SuppressWarnings("deprecation")
    static void onRumble(int slot, int low, int high) {
        MainActivity a = current;
        if (a == null || slot != 0) return;
        int amp = Math.min(255, Math.max(low, high) * 255 / 65535);
        android.os.Vibrator v = null;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (isGamepad(d) && d.getVibrator().hasVibrator()) { v = d.getVibrator(); break; }
        }
        if (v == null) v = (android.os.Vibrator) a.getSystemService(VIBRATOR_SERVICE);
        if (v == null || !v.hasVibrator()) return;
        if (amp <= 0) { v.cancel(); return; }
        try { v.vibrate(android.os.VibrationEffect.createOneShot(1500, Math.max(1, amp))); }
        catch (Exception e) { Log.w(TAG, "vibrate", e); }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) return super.dispatchKeyEvent(e);
        if (!started) {
            // start screen: D-pad / stick move the focus (framework), A selects, B goes back
            boolean down0 = e.getAction() == KeyEvent.ACTION_DOWN;
            if (code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_BUTTON_START) {
                if (down0 && e.getRepeatCount() == 0) { View f = getCurrentFocus(); if (f != null) f.performClick(); }
                return true;
            }
            if (code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                if (down0 && e.getRepeatCount() == 0 && !launcher.back() && code == KeyEvent.KEYCODE_BACK) moveTaskToBack(true);
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        // Android Back button always sends Escape (pause / menu back) so players are never trapped in menus
        if (code == KeyEvent.KEYCODE_BACK) {
            if (e.getRepeatCount() == 0 || !down) nativeKey(0x1B, down);
            return true;
        }
        InputDevice dev = e.getDevice();
        int devSrc = (dev != null ? dev.getSources() : 0) | e.getSource();
        boolean fromPad = KeyEvent.isGamepadButton(code)
                || (devSrc & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (devSrc & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || (devSrc & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD;
        if (fromPad) {
            int devId = e.getDeviceId();
            int[] st = physPadFor(devId);
            int[] dt = physTrigFor(devId);
            if (code == KeyEvent.KEYCODE_BUTTON_L2) {
                dt[0] = down ? 255 : 0; st[2] = dt[0]; sendMergedPad(); return true;
            }
            if (code == KeyEvent.KEYCODE_BUTTON_R2) {
                dt[1] = down ? 255 : 0; st[3] = dt[1]; sendMergedPad(); return true;
            }
            int bit = xinputBit(code);
            if (code == KeyEvent.KEYCODE_DPAD_CENTER) bit = 0x1000;
            if (bit != 0) {
                if (down) st[0] |= bit; else st[0] &= ~bit;
                sendMergedPad();
                return true;
            }
        }
        int vk = windowsKey(code);
        if (vk != 0) {
            if (e.getRepeatCount() == 0 || !down) nativeKey(vk, down);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    static int axis(float v) {
        if (Math.abs(v) < 0.12f) return 0;
        return Math.max(-32767, Math.min(32767, Math.round(v * 32767f)));
    }
    static float normTrigger(InputDevice d, MotionEvent e, int axisId) {
        InputDevice.MotionRange r = d != null ? d.getMotionRange(axisId) : null;
        if (r == null) return 0f;
        float v = e.getAxisValue(axisId);
        if (r.getMin() < -0.5f) return Math.max(0f, Math.min(1f, (v + 1f) * 0.5f));
        return Math.max(0f, Math.min(1f, v));
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (!started) return super.dispatchGenericMotionEvent(e);   // start screen: the stick moves the focus
        int src = e.getSource();
        boolean isJoy = (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (src & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD;
        if (isJoy && e.getAction() == MotionEvent.ACTION_MOVE) {
            InputDevice dev = e.getDevice();
            int devId = e.getDeviceId();
            int[] st = physPadFor(devId);
            int[] dt = physTrigFor(devId);
            st[4] = axis(e.getAxisValue(MotionEvent.AXIS_X));
            st[5] = axis(-e.getAxisValue(MotionEvent.AXIS_Y));

            // Right stick + triggers: support both standard Android (Z/RZ + LTRIGGER/RTRIGGER)
            // and BT controllers (Xbox/DualSense/8BitDo/HID) that map right stick to RX/RY.
            boolean hasZ = dev != null && dev.getMotionRange(MotionEvent.AXIS_Z) != null;
            boolean hasRZ = dev != null && dev.getMotionRange(MotionEvent.AXIS_RZ) != null;
            boolean hasRX = dev != null && dev.getMotionRange(MotionEvent.AXIS_RX) != null;
            boolean hasRY = dev != null && dev.getMotionRange(MotionEvent.AXIS_RY) != null;
            boolean hasStdTrig = dev != null && (dev.getMotionRange(MotionEvent.AXIS_LTRIGGER) != null
                    || dev.getMotionRange(MotionEvent.AXIS_RTRIGGER) != null
                    || dev.getMotionRange(MotionEvent.AXIS_BRAKE) != null
                    || dev.getMotionRange(MotionEvent.AXIS_GAS) != null);

            float rxVal, ryVal, ltVal, rtVal;
            if ((hasRX || hasRY) && (!(hasZ && hasRZ) || !hasStdTrig)) {
                rxVal = e.getAxisValue(MotionEvent.AXIS_RX);
                ryVal = e.getAxisValue(MotionEvent.AXIS_RY);
                ltVal = hasStdTrig ? Math.max(normTrigger(dev, e, MotionEvent.AXIS_LTRIGGER), normTrigger(dev, e, MotionEvent.AXIS_BRAKE))
                        : normTrigger(dev, e, MotionEvent.AXIS_Z);
                rtVal = hasStdTrig ? Math.max(normTrigger(dev, e, MotionEvent.AXIS_RTRIGGER), normTrigger(dev, e, MotionEvent.AXIS_GAS))
                        : normTrigger(dev, e, MotionEvent.AXIS_RZ);
            } else {
                rxVal = e.getAxisValue(MotionEvent.AXIS_Z);
                ryVal = e.getAxisValue(MotionEvent.AXIS_RZ);
                ltVal = Math.max(normTrigger(dev, e, MotionEvent.AXIS_LTRIGGER), normTrigger(dev, e, MotionEvent.AXIS_BRAKE));
                rtVal = Math.max(normTrigger(dev, e, MotionEvent.AXIS_RTRIGGER), normTrigger(dev, e, MotionEvent.AXIS_GAS));
            }
            st[6] = axis(rxVal);
            st[7] = axis(-ryVal);
            st[2] = Math.max(dt[0], Math.round(ltVal * 255f));
            st[3] = Math.max(dt[1], Math.round(rtVal * 255f));

            float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
            st[1] = (hy < -0.5f ? 0x0001 : 0) | (hy > 0.5f ? 0x0002 : 0) | (hx < -0.5f ? 0x0004 : 0) | (hx > 0.5f ? 0x0008 : 0);
            sendMergedPad();
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }
}
