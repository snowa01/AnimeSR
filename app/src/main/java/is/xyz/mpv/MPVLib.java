package is.xyz.mpv;

import android.content.Context;
import android.graphics.Bitmap;
import android.view.Surface;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * JNI bridge matching the prebuilt libplayer.so + libmpv.so (arm64-v8a).
 * Do not rename package, class, or native method signatures.
 */
public final class MPVLib {

    static {
        System.loadLibrary("mpv");
        System.loadLibrary("player");
    }

    private static final List<EventObserver> OBSERVERS = new CopyOnWriteArrayList<>();
    private static final List<LogObserver> LOG_OBSERVERS = new CopyOnWriteArrayList<>();

    private MPVLib() {}

    public static native void create(Context appctx);
    public static native void init();
    public static native void destroy();

    public static native void attachSurface(Surface surface);
    public static native void detachSurface();

    public static native void command(String[] cmd);

    public static native int setOptionString(String name, String value);

    public static native Integer getPropertyInt(String property);
    public static native void setPropertyInt(String property, int value);
    public static native Double getPropertyDouble(String property);
    public static native void setPropertyDouble(String property, double value);
    public static native Boolean getPropertyBoolean(String property);
    public static native void setPropertyBoolean(String property, boolean value);
    public static native String getPropertyString(String property);
    public static native void setPropertyString(String property, String value);

    public static native void observeProperty(String property, int format);
    public static native Bitmap grabThumbnail(int dimension);

    public static void addObserver(EventObserver observer) {
        if (observer != null && !OBSERVERS.contains(observer)) {
            OBSERVERS.add(observer);
        }
    }

    public static void removeObserver(EventObserver observer) {
        OBSERVERS.remove(observer);
    }

    public static void addLogObserver(LogObserver observer) {
        if (observer != null && !LOG_OBSERVERS.contains(observer)) {
            LOG_OBSERVERS.add(observer);
        }
    }

    public static void removeLogObserver(LogObserver observer) {
        LOG_OBSERVERS.remove(observer);
    }

    // Callbacks invoked by native event_thread in libplayer.so
    public static void eventProperty(String property) {
        for (EventObserver o : OBSERVERS) {
            o.eventProperty(property);
        }
    }

    public static void eventProperty(String property, boolean value) {
        for (EventObserver o : OBSERVERS) {
            o.eventProperty(property, value);
        }
    }

    public static void eventProperty(String property, long value) {
        for (EventObserver o : OBSERVERS) {
            o.eventProperty(property, value);
        }
    }

    public static void eventProperty(String property, double value) {
        for (EventObserver o : OBSERVERS) {
            o.eventProperty(property, value);
        }
    }

    public static void eventProperty(String property, String value) {
        for (EventObserver o : OBSERVERS) {
            o.eventProperty(property, value);
        }
    }

    public static void event(int eventId) {
        for (EventObserver o : OBSERVERS) {
            o.event(eventId);
        }
    }

    public static void logMessage(String prefix, int level, String text) {
        for (LogObserver o : LOG_OBSERVERS) {
            o.logMessage(prefix, level, text);
        }
    }

    public interface EventObserver {
        void eventProperty(String property);
        void eventProperty(String property, long value);
        void eventProperty(String property, double value);
        void eventProperty(String property, boolean value);
        void eventProperty(String property, String value);
        void event(int eventId);
    }

    public interface LogObserver {
        void logMessage(String prefix, int level, String text);
    }

    public static final class Format {
        public static final int NONE = 0;
        public static final int STRING = 1;
        public static final int OSD_STRING = 2;
        public static final int FLAG = 3;
        public static final int INT64 = 4;
        public static final int DOUBLE = 5;
        public static final int NODE = 6;
    }

    public static final class Event {
        public static final int NONE = 0;
        public static final int SHUTDOWN = 1;
        public static final int LOG_MESSAGE = 2;
        public static final int START_FILE = 6;
        public static final int END_FILE = 7;
        public static final int FILE_LOADED = 8;
        public static final int IDLE = 11;
        public static final int TICK = 14;
        public static final int CLIENT_MESSAGE = 16;
        public static final int VIDEO_RECONFIG = 17;
        public static final int AUDIO_RECONFIG = 18;
        public static final int SEEK = 20;
        public static final int PLAYBACK_RESTART = 21;
        public static final int PROPERTY_CHANGE = 22;
    }
}
