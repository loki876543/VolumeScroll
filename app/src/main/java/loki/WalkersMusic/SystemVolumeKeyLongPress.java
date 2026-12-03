package loki.WalkersMusic;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.util.Log;
import android.view.KeyEvent;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Receives hardware volume-key long presses from the system media session
 * service.
 *
 * <p>Android's accessibility key filter does not see volume keys while the
 * screen is off and the secure keyguard is showing; {@code PhoneWindowManager}
 * sends those keys directly to {@code MediaSessionService} instead. An app
 * holding the development permission
 * {@code SET_VOLUME_KEY_LONG_PRESS_LISTENER} can ask that service for the
 * long-press part of the gesture. Short presses keep their normal volume
 * behavior because the framework handles those itself.</p>
 *
 * <p>The API is a hidden {@code @SystemApi} and exists from Android 10 (API
 * 29). It is called reflectively so the app still builds and runs on Android
 * 9. The permission is granted once with {@code adb shell pm grant
 * loki.WalkersMusic android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER}.</p>
 */
final class SystemVolumeKeyLongPress {

    interface Callback {
        /** {@code keyCode} is {@link KeyEvent#KEYCODE_VOLUME_UP} or {@link KeyEvent#KEYCODE_VOLUME_DOWN}. */
        void onLongPress(int keyCode);
    }

    private static final String TAG = "LokiVolumeKeys";
    private static final String PERMISSION =
            "android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER";
    private static final String MANAGER_CLASS =
            "android.media.session.MediaSessionManager";
    private static final String LISTENER_CLASS =
            "android.media.session.MediaSessionManager$OnVolumeKeyLongPressListener";
    private static final String SETTER = "setOnVolumeKeyLongPressListener";

    private final Context context;
    private final Handler handler;
    private final Callback callback;

    private Object manager;
    private Method setter;
    private Object listener;
    private volatile boolean enabled;
    private boolean released;
    private boolean reflectionFailed;
    private boolean permissionWarned;
    private boolean registerWarned;

    // State of the current long-press gesture. The callback handler is the
    // main looper, so these fields need no synchronization.
    private int gestureKeyCode = KeyEvent.KEYCODE_UNKNOWN;
    private long gestureDownTime = 0L;
    private boolean gestureTriggered;

    SystemVolumeKeyLongPress(Context context, Handler handler, Callback callback) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.callback = callback;
    }

    /** True when the running Android version has the system hook. */
    static boolean isSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
    }

    /** True when the one-time ADB permission has been granted. */
    static boolean hasPermission(Context context) {
        return context.checkSelfPermission(PERMISSION)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Registers or removes the system listener. Safe to call from any thread;
     * callbacks are delivered on the handler passed to the constructor.
     */
    synchronized void setEnabled(boolean enable) {
        if (released || enable == enabled) {
            return;
        }
        if (enable) {
            register();
        } else {
            unregister();
        }
    }

    /** Permanently drops the listener; call from {@code Service.onDestroy()}. */
    synchronized void release() {
        setEnabled(false);
        released = true;
        listener = null;
        setter = null;
        manager = null;
    }

    private void register() {
        if (!isSupported() || !ensureReflection()) {
            return;
        }
        if (!hasPermission(context)) {
            if (!permissionWarned) {
                permissionWarned = true;
                Log.i(TAG, "system long-press listener unavailable: grant "
                        + PERMISSION + " with adb");
            }
            return;
        }
        try {
            setter.invoke(manager, listener, handler);
            enabled = true;
            resetGesture();
            Log.i(TAG, "system long-press listener ON");
        } catch (Throwable t) {
            if (!registerWarned) {
                registerWarned = true;
                Log.w(TAG, "system long-press listener rejected", t);
            }
        }
    }

    private void unregister() {
        if (!enabled) {
            return;
        }
        enabled = false;
        resetGesture();
        try {
            // A null listener clears the system-wide hook. This is a no-op if
            // another app owns it (the framework checks the caller UID).
            setter.invoke(manager, null, null);
            Log.i(TAG, "system long-press listener OFF");
        } catch (Throwable t) {
            Log.w(TAG, "system long-press listener clear failed", t);
        }
    }

    private boolean ensureReflection() {
        if (setter != null) {
            return manager != null;
        }
        if (reflectionFailed) {
            return false;
        }
        try {
            Class<?> managerClass = Class.forName(MANAGER_CLASS);
            Class<?> listenerClass = Class.forName(LISTENER_CLASS);
            manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            setter = managerClass.getMethod(SETTER, listenerClass, Handler.class);
            listener = Proxy.newProxyInstance(
                    listenerClass.getClassLoader(),
                    new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        if ("onVolumeKeyLongPress".equals(method.getName())
                                && args != null && args.length == 1
                                && args[0] instanceof KeyEvent) {
                            handle((KeyEvent) args[0]);
                            return null;
                        }
                        if (method.getDeclaringClass() == Object.class) {
                            if ("toString".equals(method.getName())) {
                                return "LokiSystemVolumeKeyLongPress";
                            }
                            if ("hashCode".equals(method.getName())) {
                                return System.identityHashCode(proxy);
                            }
                            if ("equals".equals(method.getName())) {
                                return proxy == (args != null && args.length == 1
                                        ? args[0] : null);
                            }
                        }
                        return null;
                    });
            return manager != null;
        } catch (Throwable t) {
            Log.w(TAG, "system long-press API unavailable", t);
            reflectionFailed = true;
            setter = null;
            manager = null;
            listener = null;
            return false;
        }
    }

    private void handle(KeyEvent event) {
        if (!enabled) {
            return;
        }
        int keyCode = event.getKeyCode();
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP
                && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return;
        }
        long downTime = event.getDownTime();
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (keyCode == gestureKeyCode && downTime == gestureDownTime) {
                resetGesture();
            }
            return;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return;
        }
        if (keyCode == gestureKeyCode && downTime == gestureDownTime
                && gestureTriggered) {
            // The framework sends the original down event, the long-press
            // event, and then every repeat; act only once per gesture.
            return;
        }
        gestureKeyCode = keyCode;
        gestureDownTime = downTime;
        gestureTriggered = true;
        Log.i(TAG, "system long-press key=" + keyCode
                + " repeat=" + event.getRepeatCount()
                + " flags=" + Integer.toHexString(event.getFlags()));
        callback.onLongPress(keyCode);
    }

    private void resetGesture() {
        gestureKeyCode = KeyEvent.KEYCODE_UNKNOWN;
        gestureDownTime = 0L;
        gestureTriggered = false;
    }
}
