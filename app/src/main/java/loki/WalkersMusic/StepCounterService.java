package loki.WalkersMusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.RemoteViews;

import java.text.NumberFormat;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Foreground service that listens to the hardware pedometer, keeps the
 * daily/weekly/monthly statistics up to date and shows them in a persistent
 * notification. Also computes the live walking speed in steps per second.
 */
public class StepCounterService extends Service implements SensorEventListener {
    // Shared with FolderPlayerService so steps and player appear in one notification.
    static final String SHARED_CHANNEL_ID = "music_player";
    static final int SHARED_NOTIFICATION_ID = 42;
    private static final long MIN_NOTIF_REFRESH_INTERVAL_MS = 2000;
    private static final long WALK_IDLE_TIMEOUT_MS = 10000;
    /** A walk starts counting (and feeding speed stats) at this step of the session. */
    private static final int WALK_START_STEPS = 10;
    /** Speed display and history are sampled at most this often while walking. */
    private static final long SPEED_SAMPLE_INTERVAL_MS = 60_000L;
    /** Refresh the minutes-only walking time even when steps briefly pause. */
    private static final long WALK_MINUTES_TICK_MS = 30_000L;
    /** Window used to average recent steps into a steps-per-second rate. */
    private static final long SPEED_WINDOW_MS = 8000;
    /** Window for the "last minute" speed shown in the notification. */
    private static final long LAST_MINUTE_WINDOW_MS = 60 * 1000L;
    /** After this much silence the last-minute speed shows as no data. */
    private static final long LAST_MINUTE_MAX_AGE_MS = 90 * 1000L;
    /** After this much silence the live speed shows as 0 instead of a stale value. */
    private static final long LIVE_RATE_MAX_AGE_MS = 15000;
    /** The speed must stay above/below the limit this long before the warning sounds. */
    private static final long SPEED_WARN_SUSTAIN_MS = 5 * 60 * 1000L;
    /** While the breach continues the warning repeats with this period. */
    private static final long SPEED_WARN_REPEAT_MS = 5 * 60 * 1000L;
    /** How often the breach conditions are re-evaluated. */
    private static final long SPEED_WARN_CHECK_INTERVAL_MS = 5000L;
    /** Initial warning trigger time (shorter for immediate feedback). */
    private static final long SPEED_WARN_INITIAL_MS = 30 * 1000L;

    private static final Object SPEED_LOCK = new Object();
    private static float sLiveStepsPerSecond = 0f;
    private static long sLastStepElapsed = 0L;

    private static final Object MINUTE_LOCK = new Object();
    private static final Deque<Long> sMinuteStepTimes = new ArrayDeque<>();
    private static long sLastMinuteStepElapsed = 0L;

    /** Latest step state, read by the player service when building the merged notification. */
    static volatile StepSnapshot STEP_SNAPSHOT = StepSnapshot.EMPTY;

    static final class StepSnapshot {
        static final StepSnapshot EMPTY = new StepSnapshot(0L, false, 0L, 0L, "\u2014");
        final long stepsToday;
        final boolean walking;
        final long currentWalkMs;
        final long walkTodayMs;
        final String speedText;
        StepSnapshot(long stepsToday, boolean walking, long currentWalkMs, long walkTodayMs, String speedText) {
            this.stepsToday = stepsToday;
            this.walking = walking;
            this.currentWalkMs = currentWalkMs;
            this.walkTodayMs = walkTodayMs;
            this.speedText = speedText;
        }
    }

    private SensorManager sensorManager;
    private StepStatsStore store;
    private SettingsRepository settingsRepository;
    private Runnable walkTimeoutRunnable;
    private Runnable walkMinutesTickRunnable;
    private Runnable speedWarnRunnable;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Deque<Long> stepTimes = new ArrayDeque<>();
    private boolean listenersRegistered = false;
    private boolean stepDetectorAvailable = false;
    private long lastCounterSeen = Long.MIN_VALUE;
    private long walkSessionStartElapsed = 0;
    private long sessionFirstStepElapsed = 0;
    private int sessionSteps = 0;
    private long lastStepElapsed = 0;
    private long lastSpeedSampleElapsed = 0;
    private String cachedSpeedText = "\u2014";
    private long lastNotifRefreshElapsed = 0;
    private long highBreachStartElapsed = 0;
    private long lowBreachStartElapsed = 0;
    private long highNextWarnElapsed = 0;
    private long lowNextWarnElapsed = 0;
    private ToneGenerator toneGenerator;

    /** Latest walking speed in steps per second; 0 when not actively walking. */
    public static float getLiveStepsPerSecond() {
        synchronized (SPEED_LOCK) {
            if (sLastStepElapsed == 0L
                    || SystemClock.elapsedRealtime() - sLastStepElapsed > LIVE_RATE_MAX_AGE_MS) {
                return 0f;
            }
            return sLiveStepsPerSecond;
        }
    }

    /**
     * Steps in the last 60 seconds — the speed in steps per minute shown in
     * the notification. Returns -1 when no steps were seen recently enough.
     */
    public static int getLastMinuteSteps() {
        synchronized (MINUTE_LOCK) {
            long now = SystemClock.elapsedRealtime();
            while (!sMinuteStepTimes.isEmpty()
                    && now - sMinuteStepTimes.peekFirst() > LAST_MINUTE_WINDOW_MS) {
                sMinuteStepTimes.removeFirst();
            }
            if (sLastMinuteStepElapsed == 0L
                    || now - sLastMinuteStepElapsed > LAST_MINUTE_MAX_AGE_MS) {
                return -1;
            }
            return sMinuteStepTimes.size();
        }
    }

    public static boolean hasPedometer(Context context) {
        return StepStatsStore.hasPedometer(context);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        this.store = new StepStatsStore(this);
        this.store.importDailyLogIfEmpty();
        this.settingsRepository = new SettingsRepository(this);
        this.sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        registerListeners();
        scheduleWalkTimeoutCheck();
        scheduleSpeedWarnCheck();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (this.sensorManager != null && this.listenersRegistered) {
            this.sensorManager.unregisterListener(this);
        }
        this.listenersRegistered = false;
        this.handler.removeCallbacks(this.walkTimeoutRunnable);
        if (this.walkMinutesTickRunnable != null) {
            this.handler.removeCallbacks(this.walkMinutesTickRunnable);
        }
        if (this.speedWarnRunnable != null) {
            this.handler.removeCallbacks(this.speedWarnRunnable);
        }
        if (this.toneGenerator != null) {
            this.toneGenerator.release();
            this.toneGenerator = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startAsForeground() {
        STEP_SNAPSHOT = currentStepSnapshot();
        Notification notification = buildSharedNotification(this, STEP_SNAPSHOT, FolderPlayerService.CURRENT);
        // Both services share the same notification ID; the last one posted wins.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(SHARED_NOTIFICATION_ID, notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH);
        } else {
            startForeground(SHARED_NOTIFICATION_ID, notification);
        }
    }

    private void registerListeners() {
        if (this.listenersRegistered || this.sensorManager == null) {
            return;
        }
        Sensor counter = this.sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        Sensor detector = this.sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR);
        if (counter != null) {
            this.sensorManager.registerListener(this, counter, SensorManager.SENSOR_DELAY_UI);
        }
        if (detector != null) {
            this.sensorManager.registerListener(this, detector, SensorManager.SENSOR_DELAY_UI);
        }
        this.stepDetectorAvailable = detector != null;
        this.listenersRegistered = counter != null;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event == null || event.values == null || event.values.length == 0) {
            return;
        }
        // Pedometer event time (elapsedRealtimeNanos base on API 28+). Batched
        // delivery (screen off / doze) must not dump minutes-old steps into
        // "now", so fall back to arrival time only on implausible stamps.
        long nowMs = SystemClock.elapsedRealtime();
        long eventMs = event.timestamp / 1_000_000L;
        long tsMs = (eventMs > 0L && eventMs <= nowMs + 60_000L) ? eventMs : nowMs;
        if (event.sensor.getType() == Sensor.TYPE_STEP_COUNTER) {
            // Bucket the steps into the wall-clock minute they happened in.
            // With a step detector present, the detector feeds the graph
            // per step; counter deltas can span a whole batched walk and would
            // pile up in one minute (the spike at the start of a stint).
            this.store.applyCounterValue((long) event.values[0],
                    System.currentTimeMillis() + (tsMs - nowMs),
                    !this.stepDetectorAvailable);
            if (!this.stepDetectorAvailable) {
                // No step detector on this device: feed the minute window from
                // the counter deltas instead.
                long current = (long) event.values[0];
                if (this.lastCounterSeen != Long.MIN_VALUE) {
                    long delta = current - this.lastCounterSeen;
                    if (delta > 0 && delta <= 50) {
                        synchronized (MINUTE_LOCK) {
                            for (int i = 0; i < delta; i++) {
                                sMinuteStepTimes.addLast(tsMs);
                            }
                            sLastMinuteStepElapsed = tsMs;
                        }
                    }
                }
                this.lastCounterSeen = current;
            }
            refreshNotificationThrottled();
        } else if (event.sensor.getType() == Sensor.TYPE_STEP_DETECTOR) {
            onStepDetected(tsMs, nowMs);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    private void onStepDetected(long stepMs, long nowMs) {
        // Per-step minute bucket: detector timestamps stay accurate even for
        // batched delivery, unlike counter deltas. Sensor timestamps are
        // elapsedRealtime (ms since boot), so translate them to wall-clock
        // epoch before bucketing by minute of day (1970 + uptime would show
        // up as a bogus 03:18 stint).
        long wallMs = System.currentTimeMillis() + (stepMs - nowMs);
        this.store.addDetectedStep(wallMs);
        if (this.sessionFirstStepElapsed == 0L) {
            this.sessionFirstStepElapsed = nowMs;
            this.sessionSteps = 0;
        }
        this.sessionSteps++;
        this.lastStepElapsed = nowMs;

        // The first steps of a session are ignored: no walk timer, no speed
        // samples, no speed display until the threshold is reached.
        if (this.sessionSteps >= WALK_START_STEPS) {
            if (this.walkSessionStartElapsed == 0L) {
                this.walkSessionStartElapsed = nowMs;
                this.cachedSpeedText = "\u2014";
                scheduleWalkMinutesTick();
            }
            recordStepTime(stepMs);
        }
        scheduleWalkTimeoutCheck();
        refreshNotificationThrottled();
    }

    private void recordStepTime(long stepMs) {
        synchronized (MINUTE_LOCK) {
            sMinuteStepTimes.addLast(stepMs);
            sLastMinuteStepElapsed = stepMs;
            while (!sMinuteStepTimes.isEmpty()
                    && stepMs - sMinuteStepTimes.peekFirst() > LAST_MINUTE_WINDOW_MS) {
                sMinuteStepTimes.removeFirst();
            }
        }
        while (!this.stepTimes.isEmpty() && stepMs - this.stepTimes.peekFirst() > SPEED_WINDOW_MS) {
            this.stepTimes.removeFirst();
        }
        this.stepTimes.addLast(stepMs);
        if (this.stepTimes.size() < 2) {
            return;
        }
        long spanMs = stepMs - this.stepTimes.peekFirst();
        if (spanMs < 400) {
            // Too short to give a meaningful average; wait for more samples.
            return;
        }
        float rate = (this.stepTimes.size() - 1) / (spanMs / 1000f);
        synchronized (SPEED_LOCK) {
            sLiveStepsPerSecond = rate;
            sLastStepElapsed = stepMs;
        }
        sampleSpeed(stepMs, rate);
    }

    /** Speed history and the displayed value refresh at most once a minute. */
    private void sampleSpeed(long stepMs, float rate) {
        if (this.lastSpeedSampleElapsed != 0L
                && stepMs - this.lastSpeedSampleElapsed < SPEED_SAMPLE_INTERVAL_MS) {
            return;
        }
        this.lastSpeedSampleElapsed = stepMs;
        this.store.recordSpeed(rate);
        int lastMinute = getLastMinuteSteps();
        this.cachedSpeedText = lastMinute > 0 ? String.valueOf(lastMinute) : "\u2014";
    }

    private void scheduleWalkTimeoutCheck() {
        if (this.walkTimeoutRunnable == null) {
            this.walkTimeoutRunnable = this::checkWalkTimeout;
        }
        this.handler.removeCallbacks(this.walkTimeoutRunnable);
        this.handler.postDelayed(this.walkTimeoutRunnable, WALK_IDLE_TIMEOUT_MS + 250L);
    }

    private void scheduleWalkMinutesTick() {
        if (this.walkMinutesTickRunnable == null) {
            this.walkMinutesTickRunnable = this::walkMinutesTick;
        }
        this.handler.removeCallbacks(this.walkMinutesTickRunnable);
        this.handler.postDelayed(this.walkMinutesTickRunnable, WALK_MINUTES_TICK_MS);
    }

    /** Keep the minutes-only walking time current while a session is active. */
    private void walkMinutesTick() {
        if (this.walkSessionStartElapsed == 0L) {
            return;
        }
        updateNotification();
        scheduleWalkMinutesTick();
    }

    private void checkWalkTimeout() {
        if (this.sessionFirstStepElapsed == 0L) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - this.lastStepElapsed >= WALK_IDLE_TIMEOUT_MS) {
            if (this.walkSessionStartElapsed != 0L) {
                this.store.addWalkTime(now - this.walkSessionStartElapsed);
            }
            this.walkSessionStartElapsed = 0L;
            this.sessionFirstStepElapsed = 0L;
            this.sessionSteps = 0;
            this.lastSpeedSampleElapsed = 0L;
            this.stepTimes.clear();
            if (this.walkMinutesTickRunnable != null) {
                this.handler.removeCallbacks(this.walkMinutesTickRunnable);
            }
            updateNotification();
            return;
        }
        scheduleWalkTimeoutCheck();
    }

    // ------------------------------------------------------------------
    // High / low speed warnings: after the live speed stays over the high
    // limit or under the low limit for 5 minutes, a sound warning plays
    // (and repeats every 5 minutes while the breach continues).
    // ------------------------------------------------------------------

    private void scheduleSpeedWarnCheck() {
        if (this.speedWarnRunnable == null) {
            this.speedWarnRunnable = this::checkSpeedWarning;
        }
        this.handler.removeCallbacks(this.speedWarnRunnable);
        this.handler.postDelayed(this.speedWarnRunnable, SPEED_WARN_CHECK_INTERVAL_MS);
    }

    private void checkSpeedWarning() {
        try {
            int highLimit = this.settingsRepository.getSpeedWarnHigh();
            int lowLimit = this.settingsRepository.getSpeedWarnLow();
            long now = SystemClock.elapsedRealtime();
            // Live speed converted to steps per minute.
            float speedSpm = getLiveStepsPerSecond() * 60f;
            boolean walking = this.walkSessionStartElapsed != 0;

            android.util.Log.d("StepCounterService", "Speed check: speedSpm=" + speedSpm + ", highLimit=" + highLimit + ", lowLimit=" + lowLimit + ", walking=" + walking);

            boolean highBreach = highLimit > 0 && speedSpm > highLimit;
            boolean lowBreach = lowLimit > 0 && walking && speedSpm > 0f && speedSpm < lowLimit;

            if (highBreach) {
                if (this.highBreachStartElapsed == 0) {
                    this.highBreachStartElapsed = now;
                    this.highNextWarnElapsed = now + SPEED_WARN_INITIAL_MS;
                    android.util.Log.d("StepCounterService", "High speed breach started, will warn in " + SPEED_WARN_INITIAL_MS/1000 + "s");
                } else if (now >= this.highNextWarnElapsed) {
                    playWarnTone(true);
                    this.highNextWarnElapsed = now + SPEED_WARN_REPEAT_MS;
                    android.util.Log.d("StepCounterService", "High speed warning triggered, next in " + SPEED_WARN_REPEAT_MS/1000 + "s");
                }
            } else {
                this.highBreachStartElapsed = 0;
                this.highNextWarnElapsed = 0;
            }

            if (lowBreach) {
                if (this.lowBreachStartElapsed == 0) {
                    this.lowBreachStartElapsed = now;
                    this.lowNextWarnElapsed = now + SPEED_WARN_INITIAL_MS;
                    android.util.Log.d("StepCounterService", "Low speed breach started, will warn in " + SPEED_WARN_INITIAL_MS/1000 + "s");
                } else if (now >= this.lowNextWarnElapsed) {
                    playWarnTone(false);
                    this.lowNextWarnElapsed = now + SPEED_WARN_REPEAT_MS;
                    android.util.Log.d("StepCounterService", "Low speed warning triggered, next in " + SPEED_WARN_REPEAT_MS/1000 + "s");
                }
            } else {
                this.lowBreachStartElapsed = 0;
                this.lowNextWarnElapsed = 0;
            }
        } finally {
            scheduleSpeedWarnCheck();
        }
    }

    private void playWarnTone(boolean overHigh) {
        try {
            if (this.toneGenerator == null) {
                this.toneGenerator = new ToneGenerator(AudioManager.STREAM_ALARM, 100);
                android.util.Log.d("StepCounterService", "Created ToneGenerator for alarm stream");
            }
            // Double beep when too fast, a single low beep when too slow.
            int toneType = overHigh ? ToneGenerator.TONE_PROP_BEEP2 : ToneGenerator.TONE_PROP_BEEP;
            this.toneGenerator.startTone(toneType, 1500);
            android.util.Log.d("StepCounterService", "Played warning tone: " + (overHigh ? "high speed" : "low speed") + " (type=" + toneType + ")");
        } catch (RuntimeException e) {
            // No audio focus or stream problem: skip this warning.
            android.util.Log.e("StepCounterService", "Failed to play warning tone: " + e.getMessage());
            // Try to recreate tone generator on next attempt
            this.toneGenerator = null;
        }
    }

    private void refreshNotificationThrottled() {
        long now = SystemClock.elapsedRealtime();
        if (now - this.lastNotifRefreshElapsed < MIN_NOTIF_REFRESH_INTERVAL_MS) {
            return;
        }
        this.lastNotifRefreshElapsed = now;
        updateNotification();
    }

    private void updateNotification() {
        STEP_SNAPSHOT = currentStepSnapshot();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(SHARED_NOTIFICATION_ID, buildSharedNotification(this, STEP_SNAPSHOT, FolderPlayerService.CURRENT));
        }
    }

    /** Create the shared music player channel if it doesn't exist yet. */
    static void ensurePlayerChannel(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        if (nm.getNotificationChannel(SHARED_CHANNEL_ID) != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                SHARED_CHANNEL_ID, context.getString(R.string.notif_channel_player), NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }

    private void createNotificationChannel() {
        ensurePlayerChannel(this);
    }

    private StepSnapshot currentStepSnapshot() {
        long stepsToday = this.store.getStepsToday();
        boolean walking = this.walkSessionStartElapsed != 0;
        long currentWalkMs = walking ? SystemClock.elapsedRealtime() - this.walkSessionStartElapsed : 0L;
        long walkTodayMs = this.store.getWalkTimeTodayMs();
        return new StepSnapshot(stepsToday, walking, currentWalkMs, walkTodayMs, this.cachedSpeedText);
    }

    /**
     * Builds the single merged notification (steps on top, player below) used by
     * both foreground services. Either side may be "idle" when its service is not
     * running, but the layout always shows both sections.
     */
    static Notification buildSharedNotification(Context ctx, StepSnapshot stepSnap, FolderPlayerService.Snapshot playerSnap) {
        if (stepSnap == null) stepSnap = StepSnapshot.EMPTY;
        if (playerSnap == null) playerSnap = FolderPlayerService.Snapshot.IDLE;

        String stepsFormatted = NumberFormat.getIntegerInstance().format(stepSnap.stepsToday);

        RemoteViews compact = new RemoteViews(ctx.getPackageName(), R.layout.notif_merged_compact);
        RemoteViews big = new RemoteViews(ctx.getPackageName(), R.layout.notif_merged);

        // ---- Steps section (both layouts share the same IDs) ----
        bindSteps(compact, ctx, stepsFormatted, stepSnap);
        bindSteps(big, ctx, stepsFormatted, stepSnap);

        // ---- Player section ----
        bindPlayer(ctx, compact, big, playerSnap);

        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                ctx, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        compact.setOnClickPendingIntent(R.id.notif_root, contentIntent);
        big.setOnClickPendingIntent(R.id.notif_root, contentIntent);

        String contentTitle = playerSnap.ready && playerSnap.fileName != null
                ? playerSnap.fileName : ctx.getString(R.string.app_name);
        String contentText = stepsFormatted + " " + ctx.getString(R.string.notif_label_steps);

        return new Notification.Builder(ctx, SHARED_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_qs_tile)
                .setContentTitle(contentTitle)
                .setContentText(contentText)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCustomContentView(compact)
                .setCustomBigContentView(big)
                .build();
    }

    private static void bindSteps(RemoteViews views, Context ctx, String stepsFormatted, StepSnapshot stepSnap) {
        views.setTextViewText(R.id.notifStepsValue, stepsFormatted);
        long minutes = stepSnap.walking ? stepSnap.currentWalkMs : stepSnap.walkTodayMs;
        views.setTextViewText(R.id.notifWalkValue, StepStatsStore.formatMinutesOnly(minutes));
        views.setTextViewText(R.id.notifWalkLabel, stepSnap.walking
                ? ctx.getString(R.string.notif_label_walking)
                : ctx.getString(R.string.notif_label_walk_today));
        views.setTextViewText(R.id.notifSpeedMinuteValue, stepSnap.speedText != null ? stepSnap.speedText : "\u2014");
    }

    private static void bindPlayer(Context ctx, RemoteViews compact, RemoteViews big, FolderPlayerService.Snapshot snapshot) {
        String title = snapshot.ready && snapshot.fileName != null
                ? snapshot.fileName : ctx.getString(R.string.app_name);
        String text;
        if (snapshot.scanning) {
            text = ctx.getString(R.string.player_status_scanning);
        } else if (snapshot.error != null) {
            text = snapshot.error;
        } else if (snapshot.ready) {
            text = snapshot.folderName + " \u00B7 " + (snapshot.trackIndex + 1) + "/" + snapshot.trackCount;
        } else {
            text = ctx.getString(R.string.player_status_idle);
        }

        compact.setTextViewText(R.id.notif_title, title);
        compact.setTextViewText(R.id.notif_text, text);
        compact.setOnClickPendingIntent(R.id.notif_btn_folder_prev, playerCommandIntent(ctx, FolderPlayerService.ACTION_PREV_FOLDER, 0));
        compact.setOnClickPendingIntent(R.id.notif_btn_random, playerCommandIntent(ctx, FolderPlayerService.ACTION_TOGGLE_RANDOM, 3));
        compact.setOnClickPendingIntent(R.id.notif_btn_folder_next, playerCommandIntent(ctx, FolderPlayerService.ACTION_NEXT_FOLDER, 5));

        big.setTextViewText(R.id.notif_title, title);
        big.setTextViewText(R.id.notif_text, text);
        boolean showProgress = snapshot.ready && snapshot.durationMs > 0;
        big.setViewVisibility(R.id.notif_progress, showProgress ? android.view.View.VISIBLE : android.view.View.GONE);
        if (showProgress) {
            big.setProgressBar(R.id.notif_progress, snapshot.durationMs, Math.min(snapshot.positionMs, snapshot.durationMs), false);
        }
        big.setOnClickPendingIntent(R.id.notif_btn_folder_prev, playerCommandIntent(ctx, FolderPlayerService.ACTION_PREV_FOLDER, 0));
        big.setOnClickPendingIntent(R.id.notif_btn_prev, playerCommandIntent(ctx, FolderPlayerService.ACTION_PREV, 2));
        big.setOnClickPendingIntent(R.id.notif_btn_play_pause, playerCommandIntent(ctx, FolderPlayerService.ACTION_TOGGLE, 3));
        big.setOnClickPendingIntent(R.id.notif_btn_next, playerCommandIntent(ctx, FolderPlayerService.ACTION_NEXT, 4));
        big.setOnClickPendingIntent(R.id.notif_btn_folder_next, playerCommandIntent(ctx, FolderPlayerService.ACTION_NEXT_FOLDER, 5));
        big.setImageViewResource(R.id.notif_btn_play_pause,
                snapshot.playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play);
        big.setContentDescription(R.id.notif_btn_play_pause,
                ctx.getString(snapshot.playing ? R.string.player_btn_pause : R.string.player_btn_play));
    }

    private static PendingIntent playerCommandIntent(Context ctx, String action, int requestCode) {
        Intent intent = new Intent(ctx, FolderPlayerService.class).setAction(action);
        return PendingIntent.getService(ctx, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
