package com.infernux.bootstrap;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.Context;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsAnimation;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.window.OnBackInvokedDispatcher;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDLSurface;

public final class InfernuxActivity extends SDLActivity {
    private static final String LOG_TAG = "InfernuxActivity";
    private static final String PYTHON_ASSET_ROOT = "python";
    private static final String PYTHON_RUNTIME_ID = "infernux-runtime.id";
    private static final String PLAYER_ASSET_ROOT = "player";
    private static final String PLAYER_CONTENT_ID = "infernux-content.id";
    private static final String PLAYER_DATA_ROOT = "infernux-data-root.txt";
    private static final String USER_DATA_ROOT = "user-data";
    private FutureTask<Void> preparedAssets;
    private int lastPublishedKeyboardInset = Integer.MIN_VALUE;
    private volatile float preferredSurfaceFrameRate = 120.0f;

    private static native void nativeWaitForPresentationSuspended();

    @Override
    protected SDLSurface createSDLSurface(Context context) {
        return new InfernuxSurface(context, this);
    }

    private static final class InfernuxSurface extends SDLSurface {
        private final InfernuxActivity owner;

        InfernuxSurface(Context context, InfernuxActivity owner) {
            super(context);
            this.owner = owner;
        }

        private void applyFrameRate(SurfaceHolder holder) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || holder == null) {
                return;
            }
            Surface surface = holder.getSurface();
            float targetFps = owner.preferredSurfaceFrameRate;
            if (surface != null && surface.isValid() && targetFps > 0.0f) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    surface.setFrameRate(
                            targetFps,
                            Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                            Surface.CHANGE_FRAME_RATE_ALWAYS);
                } else {
                    surface.setFrameRate(
                            targetFps,
                            Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                }
            }
        }

        @Override
        public void surfaceCreated(SurfaceHolder holder) {
            applyFrameRate(holder);
            super.surfaceCreated(holder);
            applyFrameRate(holder);
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            applyFrameRate(holder);
            super.surfaceChanged(holder, format, width, height);
            applyFrameRate(holder);
        }

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {
            // Queue SDL's pause before waiting: its SDL-thread application
            // event owns the Vulkan drain and destruction of the complete old
            // presentation generation. The ANativeWindow remains alive until
            // that work has published its completion signal.
            SDLActivity.mNextNativeState = SDLActivity.NativeState.PAUSED;
            SDLActivity.handleNativeState();
            nativeWaitForPresentationSuspended();
            super.surfaceDestroyed(holder);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        File playerData;
        try {
            File pythonHome = new File(getFilesDir(), PYTHON_ASSET_ROOT);
            playerData = packagedPlayerDataPath();
            File persistentData = new File(getFilesDir(), USER_DATA_ROOT);
            File looseFiles = new File(persistentData, "loose");
            if (!looseFiles.isDirectory() && !looseFiles.mkdirs()) {
                throw new IOException("Failed to create Android Player loose-file directory");
            }
            Os.setenv("INFERNUX_PYTHON_HOME", pythonHome.getAbsolutePath(), true);
            Os.setenv(
                    "INFERNUX_NATIVE_LIBRARY_DIR",
                    getApplicationInfo().nativeLibraryDir,
                    true);
            Os.setenv(
                    "INFERNUX_PLAYER_ASSET_ROOT",
                    playerData.getAbsolutePath(),
                    true);
            Os.setenv(
                    "INFERNUX_PLAYER_CACHE_ROOT",
                    new File(getCacheDir(), "player").getAbsolutePath(),
                    true);
            Os.setenv(
                    "_INFERNUX_PLAYER_PERSISTENT_DATA_ROOT",
                    persistentData.getAbsolutePath(),
                    true);
            Os.setenv(
                    "_INFERNUX_PLAYER_INSTALL_ROOT",
                    looseFiles.getAbsolutePath(),
                    true);
            String presentMode = "mailbox";
            if (getIntent() != null) {
                String requestedPresentMode = getIntent().getStringExtra("infernux.present_mode");
                if (requestedPresentMode != null && !requestedPresentMode.trim().isEmpty()) {
                    presentMode = requestedPresentMode.trim();
                }
                String requestedShadowRes = getIntent().getStringExtra("infernux.shadow_resolution");
                if (requestedShadowRes != null && !requestedShadowRes.trim().isEmpty()) {
                    Os.setenv("INFERNUX_MOBILE_MAX_SHADOW_RESOLUTION", requestedShadowRes.trim(), true);
                }
                String requestedGiQuality = getIntent().getStringExtra("infernux.gi_quality");
                if (requestedGiQuality != null && !requestedGiQuality.trim().isEmpty()) {
                    Os.setenv("_INFERNUX_BENCH_GI_QUALITY", requestedGiQuality.trim(), true);
                }
                String requestedGpuTiming = getIntent().getStringExtra("infernux.gpu_timing");
                if (requestedGpuTiming != null && !requestedGpuTiming.trim().isEmpty()) {
                    Os.setenv("_INFERNUX_BENCH_GPU_TIMING", requestedGpuTiming.trim(), true);
                }
            }
            Os.setenv("INFERNUX_RENDER_PROFILE", "mobile", true);
            Os.setenv("INFERNUX_PRESENT_MODE", presentMode, true);
            Os.setenv("INFERNUX_MAX_FRAMES_IN_FLIGHT", "2", true);
            if (getIntent() != null
                    && getIntent().getBooleanExtra("infernux.profile_frames", false)) {
                Os.setenv("_INFERNUX_PLAYER_PROFILE_FRAMES", "1", true);
                Log.i(LOG_TAG, "INFERNUX_ANDROID_FRAME_PROFILE enabled by launch intent");
            }
            configurePlayerDisplay();
            if (getIntent() != null) {
                String requestedScale = getIntent().getStringExtra("infernux.render_scale");
                if (requestedScale != null && !requestedScale.trim().isEmpty()) {
                    Os.setenv("INFERNUX_PLAYER_RENDER_SCALE", requestedScale.trim(), true);
                }
            }
            Os.setenv("TMPDIR", getCacheDir().getAbsolutePath(), true);
        } catch (IOException | ErrnoException | PackageManager.NameNotFoundException exception) {
            throw new IllegalStateException("Failed to configure Android Player startup", exception);
        }
        preparedAssets = new FutureTask<>(() -> {
            installPlayerAssets(playerData);
            return null;
        });
        new Thread(preparedAssets, "InfernuxAssetInstall").start();
        super.onCreate(savedInstanceState);
        applyPreferredDisplayRefreshRate();
        applyImmersiveGameMode();
        installWindowInsetsBridge();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // The Player owns IME dismissal and gameplay Back as one policy.
            // Run before the IME callback, which can outlive its hidden window.
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                    this::dispatchInfernuxBack);
        }
    }

    private void installPlayerAssets(File playerData) throws IOException {
        // An Activity recreated in the same process shares these installation paths.
        synchronized (InfernuxActivity.class) {
            prepareVersionedAssets(PYTHON_ASSET_ROOT, PYTHON_RUNTIME_ID);
            prepareVersionedAssets(PLAYER_ASSET_ROOT, PLAYER_CONTENT_ID);
            if (!playerData.isDirectory()
                    || !new File(playerData, "Player.inxmanifest").isFile()) {
                throw new IOException("Android Player cooked Data directory is incomplete");
            }
        }
    }

    @Override
    protected void main() {
        // SDL owns this thread. Wait for publication here while Android creates the surface.
        try {
            preparedAssets.get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return;
        } catch (ExecutionException exception) {
            throw new IllegalStateException(
                    "Failed to install Android Player assets", exception.getCause());
        }
        super.main();
    }

    private File packagedPlayerDataPath() throws IOException {
        String directoryName = readUtf8(getAssets().open(PLAYER_ASSET_ROOT + "/" + PLAYER_DATA_ROOT));
        if (!directoryName.endsWith("_Data")
                || directoryName.contains("/")
                || directoryName.contains("\\")) {
            throw new IOException("Android Player data-root descriptor is invalid");
        }
        return new File(new File(getFilesDir(), PLAYER_ASSET_ROOT), directoryName);
    }

    private void configurePlayerDisplay()
            throws ErrnoException, PackageManager.NameNotFoundException {
        ApplicationInfo applicationInfo = getPackageManager().getApplicationInfo(
                getPackageName(),
                PackageManager.GET_META_DATA);
        Bundle metadata = applicationInfo.metaData;
        String orientations = metadata != null
                ? metadata.getString("infernux.orientations") : null;
        if (orientations == null || orientations.isEmpty()) {
            throw new IllegalStateException("Android Player orientation policy is missing");
        }
        Os.setenv("INFERNUX_ANDROID_ORIENTATIONS", orientations, true);
        String mode = metadata != null
                ? metadata.getString("infernux.resolution_scaling", "fixed_dpi")
                : "fixed_dpi";
        int targetDpi = metadata != null
                ? metadata.getInt("infernux.target_dpi", 320)
                : 320;
        int deviceDpi = Math.max(1, getResources().getDisplayMetrics().densityDpi);
        float renderScale = "fixed_dpi".equals(mode)
                ? Math.min((float) targetDpi / (float) deviceDpi, 1.0f)
                : 1.0f;
        String scaleText = String.format(Locale.ROOT, "%.6f", renderScale);
        Os.setenv("INFERNUX_PLAYER_RENDER_SCALE", scaleText, true);
        Log.i(
                LOG_TAG,
                "INFERNUX_ANDROID_RESOLUTION_SCALING mode=" + mode
                        + " target_dpi=" + targetDpi
                        + " device_dpi=" + deviceDpi
                        + " scale=" + scaleText);
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyPreferredDisplayRefreshRate();
        applyImmersiveGameMode();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyPreferredDisplayRefreshRate();
            applyImmersiveGameMode();
        }
    }

    @SuppressWarnings("deprecation")
    private void applyPreferredDisplayRefreshRate() {
        Display display = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? getDisplay()
                : getWindowManager().getDefaultDisplay();
        if (display == null) {
            return;
        }
        Display.Mode currentMode = display.getMode();
        Display.Mode[] supportedModes = display.getSupportedModes();
        Display.Mode bestMode = currentMode;
        if (currentMode != null && supportedModes != null) {
            int width = currentMode.getPhysicalWidth();
            int height = currentMode.getPhysicalHeight();
            for (Display.Mode candidate : supportedModes) {
                if (candidate.getPhysicalWidth() == width
                        && candidate.getPhysicalHeight() == height
                        && candidate.getRefreshRate() > bestMode.getRefreshRate()) {
                    bestMode = candidate;
                }
            }
        }
        if (bestMode != null) {
            preferredSurfaceFrameRate = Math.max(60.0f, bestMode.getRefreshRate());
            WindowManager.LayoutParams attributes = getWindow().getAttributes();
            if (attributes.preferredDisplayModeId != bestMode.getModeId()
                    || Math.abs(attributes.preferredRefreshRate - bestMode.getRefreshRate()) > 0.01f) {
                attributes.preferredDisplayModeId = bestMode.getModeId();
                attributes.preferredRefreshRate = bestMode.getRefreshRate();
                getWindow().setAttributes(attributes);
                Log.i(
                        LOG_TAG,
                        "INFERNUX_ANDROID_DISPLAY_MODE id=" + bestMode.getModeId()
                                + " size=" + bestMode.getPhysicalWidth() + "x" + bestMode.getPhysicalHeight()
                                + " fps=" + String.format(Locale.ROOT, "%.2f", bestMode.getRefreshRate()));
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void applyImmersiveGameMode() {
        View decorView = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(
                        WindowInsets.Type.statusBars()
                                | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
            return;
        }
        decorView.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private void installWindowInsetsBridge() {
        View decorView = getWindow().getDecorView();
        decorView.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            publishKeyboardInset(windowInsets);
            return windowInsets;
        });
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            decorView.setWindowInsetsAnimationCallback(
                    new WindowInsetsAnimation.Callback(
                            WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                        @Override
                        public WindowInsets onProgress(
                                WindowInsets windowInsets,
                                List<WindowInsetsAnimation> runningAnimations) {
                            publishKeyboardInset(windowInsets);
                            return windowInsets;
                        }
                    });
        }
        decorView.requestApplyInsets();
    }

    private void publishKeyboardInset(WindowInsets windowInsets) {
        int keyboardInset = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Insets ime = windowInsets.getInsets(WindowInsets.Type.ime());
            Insets systemBars = windowInsets.getInsets(WindowInsets.Type.systemBars());
            if (windowInsets.isVisible(WindowInsets.Type.ime())) {
                keyboardInset = Math.max(0, ime.bottom - systemBars.bottom);
            }
        } else {
            keyboardInset = Math.max(
                    0,
                    windowInsets.getSystemWindowInsetBottom()
                            - windowInsets.getStableInsetBottom());
        }
        if (keyboardInset == lastPublishedKeyboardInset) {
            return;
        }
        try {
            Os.setenv("INFERNUX_ANDROID_KEYBOARD_INSET", Integer.toString(keyboardInset), true);
            Os.setenv("INFERNUX_ANDROID_KEYBOARD_INSET_KNOWN", "1", true);
            lastPublishedKeyboardInset = keyboardInset;
        } catch (ErrnoException exception) {
            Log.e(LOG_TAG, "Failed to publish Android keyboard insets", exception);
        }
    }

    @Override
    public void onBackPressed() {
        dispatchInfernuxBack();
    }

    private void dispatchInfernuxBack() {
        if (isKeyboardVisible()) {
            sendCommand(COMMAND_TEXTEDIT_HIDE, null);
            onNativeKeyboardFocusLost();
            return;
        }

        // Match Unity's default: Back is Escape input for gameplay/UI, not an
        // unconditional Activity exit. The game decides whether to leave.
        onNativeKeyDown(KeyEvent.KEYCODE_ESCAPE);
        onNativeKeyUp(KeyEvent.KEYCODE_ESCAPE);
    }

    private boolean isKeyboardVisible() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsets windowInsets = getWindow().getDecorView().getRootWindowInsets();
            return windowInsets != null
                    && windowInsets.isVisible(WindowInsets.Type.ime());
        }
        return lastPublishedKeyboardInset > 0;
    }

    private File prepareVersionedAssets(String assetRoot, String identityName)
            throws IOException {
        File installedRoot = new File(getFilesDir(), assetRoot);
        File installedIdentity = new File(installedRoot, identityName);
        File completionMarker = new File(installedRoot, identityName + ".complete");
        String packagedIdentity = readUtf8(getAssets().open(
                assetRoot + "/" + identityName));
        String currentIdentity = installedIdentity.isFile()
                ? readUtf8(new FileInputStream(installedIdentity))
                : "";
        String completedIdentity = completionMarker.isFile()
                ? readUtf8(new FileInputStream(completionMarker))
                : "";
        if (!packagedIdentity.equals(currentIdentity)
                || !packagedIdentity.equals(completedIdentity)) {
            // Never extract directly into the published runtime. Android may
            // terminate the process while an APK is being upgraded or while
            // a large Python tree is copied. A completion marker written only
            // after the staged tree is renamed makes the next launch repair an
            // interrupted install instead of trusting an identity file that
            // happened to be copied before the missing payload.
            File stagingBase = new File(getFilesDir(), assetRoot + ".installing");
            deleteRecursively(stagingBase);
            Log.i(LOG_TAG, "INFERNUX_ANDROID_ASSET_INSTALL_BEGIN root=" + assetRoot);
            // Reuse one buffer for the complete tree. A private Python runtime
            // contains thousands of small files; allocating a 64 KiB Android
            // large object for every file stalls first launch in GC on emulators
            // and memory-constrained devices.
            byte[] copyBuffer = new byte[64 * 1024];
            extractAsset(assetRoot, stagingBase, copyBuffer);
            File stagedRoot = new File(stagingBase, assetRoot);
            File stagedIdentity = new File(stagedRoot, identityName);
            if (!stagedIdentity.isFile()
                    || !packagedIdentity.equals(readUtf8(new FileInputStream(stagedIdentity)))) {
                deleteRecursively(stagingBase);
                throw new IOException("Staged asset identity mismatch for " + assetRoot);
            }
            deleteRecursively(installedRoot);
            if (!stagedRoot.renameTo(installedRoot)) {
                deleteRecursively(stagingBase);
                throw new IOException("Failed to publish staged assets for " + assetRoot);
            }
            writeUtf8(completionMarker, packagedIdentity);
            deleteRecursively(stagingBase);
            Log.i(LOG_TAG, "INFERNUX_ANDROID_ASSET_INSTALL_COMPLETE root=" + assetRoot);
        }
        return installedRoot;
    }

    private static String readUtf8(InputStream input) throws IOException {
        try (InputStream source = input;
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = source.read(buffer)) >= 0) {
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8).trim();
        }
    }

    private static void writeUtf8(File output, String value) throws IOException {
        try (FileOutputStream stream = new FileOutputStream(output)) {
            stream.write((value + "\n").getBytes(StandardCharsets.UTF_8));
            stream.getFD().sync();
        }
    }

    private void extractAsset(String path, File destinationRoot, byte[] copyBuffer)
            throws IOException {
        try (InputStream input = getAssets().open(path)) {
            File output = new File(destinationRoot, path);
            File parent = output.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("Failed to create " + parent);
            }
            try (FileOutputStream stream = new FileOutputStream(output)) {
                int count;
                while ((count = input.read(copyBuffer)) >= 0) {
                    stream.write(copyBuffer, 0, count);
                }
            }
            return;
        } catch (FileNotFoundException ignored) {
            // Android's AssetManager exposes directories by rejecting open().
        }

        File directory = new File(destinationRoot, path);
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Failed to create " + directory);
        }
        String[] children = getAssets().list(path);
        if (children == null) {
            throw new IOException("Failed to list asset directory " + path);
        }
        for (String child : children) {
            extractAsset(path + "/" + child, destinationRoot, copyBuffer);
        }
    }

    private static void deleteRecursively(File path) throws IOException {
        if (!path.exists()) {
            return;
        }
        File[] children = path.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        if (!path.delete()) {
            throw new IOException("Failed to delete stale runtime path " + path);
        }
    }
}
