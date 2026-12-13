package dev.pvpblur;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.util.Locale;

public final class BlurConfig {
    public static boolean enabled = true;
    public static int intensity = 70;   // 0..100  overall blur strength
    public static int fade = 20;        // 0..100  how long the blur lingers after you stop turning (20..180 ms)
    public static int threshold = 12;   // 0..100  turns slower than this don't blur (0..~115 deg/s)
    public static int clarity = 0;      // 0..100  keeps the crosshair area sharper (0 = whole screen blurs)
    public static boolean alwaysOn = true;    // frame blending even when the camera is still
    public static boolean performance = false;
    public static boolean autoPerf = true;
    public static String colorFix = "auto";   // auto | on | off  (red/blue swap seen on some Android GL layers)

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("pvpblur.json");

    private static final class Data {
        boolean enabled = true;
        int ver = 0;
        int intensity = 70, fade = 20, threshold = 12, clarity = 0;
        boolean performance = false, autoPerf = true, alwaysOn = true;
        String colorFix = "auto";
    }

    public static void resetDefaults() {
        enabled = true;
        intensity = 70;
        fade = 20;
        threshold = 12;
        clarity = 0;
        alwaysOn = true;
        performance = false;
        autoPerf = true;
        colorFix = "auto";
    }

    private static String normalizeFix(String v) {
        if (v == null) return "auto";
        v = v.trim().toLowerCase(Locale.ROOT);
        if (v.equals("true")) return "on";
        if (v.equals("false")) return "off";
        return (v.equals("on") || v.equals("off")) ? v : "auto";
    }

    private static int c(int v) { return Math.max(0, Math.min(100, v)); }

    public static void load() {
        boolean migrated = false;
        try {
            if (Files.exists(FILE)) {
                Data d = GSON.fromJson(Files.readString(FILE), Data.class);
                if (d != null) {
                    if (d.ver < 2) {                 // older config: move to the new default look once
                        d.intensity = 70; d.fade = 20; d.threshold = 12; d.clarity = 0;
                        migrated = true;
                    }
                    enabled = d.enabled;
                    intensity = c(d.intensity);
                    fade = c(d.fade);
                    threshold = c(d.threshold);
                    clarity = c(d.clarity);
                    performance = d.performance;
                    autoPerf = d.autoPerf;
                    alwaysOn = d.alwaysOn;
                    colorFix = normalizeFix(d.colorFix);
                }
            } else {
                save();
            }
        } catch (Exception e) {
            PvpBlurClient.LOG.warn("Could not read config, using defaults", e);
        }
        if (migrated) save();
    }

    public static void save() {
        Data d = new Data();
        d.ver = 2;
        d.enabled = enabled;
        d.intensity = intensity;
        d.fade = fade;
        d.threshold = threshold;
        d.clarity = clarity;
        d.performance = performance;
        d.autoPerf = autoPerf;
        d.alwaysOn = alwaysOn;
        d.colorFix = colorFix;
        try {
            Path tmp = FILE.resolveSibling("pvpblur.json.tmp");   // write-then-move: a crash can't leave a half-written config
            Files.writeString(tmp, GSON.toJson(d));
            try {
                Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            PvpBlurClient.LOG.warn("Could not save config", e);
        }
    }

    private BlurConfig() {}
}
