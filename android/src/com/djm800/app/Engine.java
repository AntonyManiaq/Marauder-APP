package com.djm800.app;

import java.nio.charset.StandardCharsets;

/**
 * The sound engine (the Rust program of the desktop version, built as libdjm800_engine.so) inside this process.
 * Plain Java on purpose: the same class is used by the automated check on a desktop JVM (tests/jni1.sh).
 */
public final class Engine {
    private Engine() {}

    private static boolean loaded;
    private static String loadError = "";

    /** Loads the library; false when this device's processor is not among the ones the app was built for. */
    public static synchronized boolean load() {
        if (loaded) return true;
        try {
            System.loadLibrary("djm800_engine");
            loaded = true;
        } catch (Throwable e) {
            loadError = String.valueOf(e.getMessage());
        }
        return loaded;
    }

    public static String loadError() { return loadError; }

    /** Starts the engine; returns the port of its control surface on 127.0.0.1, or a negative number (see info()). */
    public static int start(String... args) {
        if (!load()) return -3;
        return start(String.join("\n", args).getBytes(StandardCharsets.UTF_8));
    }

    /** Device list for the engine: "N|rate|frames per burst" and one line "D|id|o or i|channels|name" per device. */
    public static void devices(String text) {
        if (load()) devices(text.getBytes(StandardCharsets.UTF_8));
    }

    /** JSON text: version, port, exclusive, lowLatency, reopened — or error. */
    public static String infoText() {
        if (!load()) return "{\"error\":\"" + loadError.replace("\\", "/").replace("\"", "'") + "\"}";
        byte[] b = info();
        return b == null ? "{}" : new String(b, StandardCharsets.UTF_8);
    }

    public static void shutdown() {
        if (loaded) stop();
    }

    private static native int start(byte[] args);
    private static native void devices(byte[] list);
    private static native byte[] info();
    private static native void stop();
}
