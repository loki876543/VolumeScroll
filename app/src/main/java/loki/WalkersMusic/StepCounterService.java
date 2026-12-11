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
        Notification notification = buildMergedNotification();
        // Both services share the same notification ID; the last one posted wins.
        startForeground(SHARED_NOTIFICATION_ID, notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH);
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
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification());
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
        // Use the shared channel so steps and player share one notification.
        ensurePlayerChannel(this);
        // Device-specific step channel is no longer needed as the main notification is shared.
        // The old channel ID is kept for backward-compatibility of any leftover posts.
    }

    /**
     * Build a merged notification that shows steps on top and player controls below.
     * Used when both the step service and player service are running, sharing the
     * same notification ID ({@link #SHARED_NOTIFICATION_ID}).
     */
    private Notification buildMergedNotification() {
        long stepsToday = this.store.getStepsToday();
        boolean walking = this.walkSessionStartElapsed != 0;
        long currentWalkMs = walking ? SystemClock.elapsedRealtime() - this.walkSessionStartElapsed : 0L;
        long walkTodayMs = this.store.getWalkTimeTodayMs();
        String stepsFormatted = NumberFormat.getIntegerInstance().format(stepsToday);

        RemoteViews stepsCompact = new RemoteViews(getPackageName(), R.layout.notif_steps_compact);
        RemoteViews playerCompact = new RemoteViews(getPackageName(), R.layout.notif_player_compact);
        RemoteViews big = new RemoteViews(getPackageName(), R.layout.notif_steps_expanded);

        // Steps section (top of merged view)
        String speedText = this.cachedSpeedText;
        stepsCompact.setTextViewText(R.id.notifStepsValue, stepsFormatted);
        applyWalkViews(stepsCompact, walking, currentWalkMs, walkTodayMs);
        stepsCompact.setTextViewText(R.id.notifSpeedMinuteValue, speedText);

        // Player section (bottom of merged view) – reuse the player compact layout
        // with its normal content; the player service's snapshot will be filled in by
        // the caller, or we use placeholders here.
        playerCompact.setTextViewText(R.id.notif_title, getString(R.string.app_name));
        playerCompact.setTextViewText(R.id.notif_text, getString(R.string.player_status_idle));

        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // Player button intents use the player service's actions; we use low request codes
        // that don't conflict with the player service's own intents (0,1,2,...).
        playerCompact.setOnClickPendingIntent(R.id.notif_btn_folder_prev,
                commandIntentFolderPrev(0));
        playerCompact.setOnClickPendingIntent(R.id.notif_btn_random,
                commandIntentToggleRandom(3));
        playerCompact.setOnClickPendingIntent(R.id.notif_btn_folder_next,
                commandIntentFolderNext(5));

        stepsCompact.setOnClickPendingIntent(R.id.notif_root, contentIntent);

        // Build the big (expanded) view: steps row + player row
        big.setTextViewText(R.id.notifStepsValue, stepsFormatted);
        applyWalkViews(big, walking, currentWalkMs, walkTodayMs);
        big.setTextViewText(R.id.notifSpeedMinuteValue, speedText);

        // Add the player compact view below the steps view in the expanded layout.
        // We inflate the player compact and set its IDs into the big RemoteViews.
        // Since RemoteViews doesn't support adding another RemoteViews as a child,
        // we manually copy the player compact's content into the big layout's
        // designated area. For simplicity, we set the player title/text at the
        // bottom of the expanded view using placeholder strings; the actual player
        // state will be reflected when the player service updates the shared notification.
        big.setTextViewText(R.id.notifWalkValue, "");  // placeholder: player section
        big.setTextViewText(R.id.notifWalkLabel, ""); // placeholder

        return new Notification.Builder(this, SHARED_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_qs_tile)
                .setContentTitle("Loki")
                .setContentText(String.valueOf(stepsToday) + " steps")
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCustomContentView(stepsCompact)
                .setCustomBigContentView(big)
                .build();
    }

    /** Helper: pending intent for folder previous (player service action). */
    private PendingIntent commandIntentFolderPrev(int requestCode) {
        Intent intent = new Intent(this, FolderPlayerService.class).setAction(FolderPlayerService.ACTION_PREV_FOLDER);
        return PendingIntent.getService(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Helper: pending intent for random toggle (player service action). */
    private PendingIntent commandIntentToggleRandom(int requestCode) {
        Intent intent = new Intent(this, FolderPlayerService.class).setAction(FolderPlayerService.ACTION_TOGGLE_RANDOM);
        return PendingIntent.getService(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Helper: pending intent for folder next (player service action). */
    private PendingIntent commandIntentFolderNext(int requestCode) {
        Intent intent = new Intent(this, FolderPlayerService.class).setAction(FolderPlayerService.ACTION_NEXT_FOLDER);
        return PendingIntent.getService(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification() {
        long stepsToday = this.store.getStepsToday();
        boolean walking = this.walkSessionStartElapsed != 0;
        long currentWalkMs = walking ? SystemClock.elapsedRealtime() - this.walkSessionStartElapsed : 0L;
        long walkTodayMs = this.store.getWalkTimeTodayMs();
        String stepsFormatted = NumberFormat.getIntegerInstance().format(stepsToday);

        RemoteViews compact = new RemoteViews(getPackageName(), R.layout.notif_steps_compact);
        RemoteViews big = new RemoteViews(getPackageName(), R.layout.notif_steps_expanded);

        // Row 1 of both views: three large numbers — steps | walked | speed.
        // The speed is cached and refreshed at most once a minute.
        String speedText = this.cachedSpeedText;

        compact.setTextViewText(R.id.notifStepsValue, stepsFormatted);
        applyWalkViews(compact, walking, currentWalkMs, walkTodayMs);
        compact.setTextViewText(R.id.notifSpeedMinuteValue, speedText);

        big.setTextViewText(R.id.notifStepsValue, stepsFormatted);
        applyWalkViews(big, walking, currentWalkMs, walkTodayMs);
        big.setTextViewText(R.id.notifSpeedMinuteValue, speedText);

        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        // Distinct request code: the player notification uses another one.
        PendingIntent contentIntent = PendingIntent.getActivity(
                this, 12, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_qs_tile)
                .setContent(compact)
                .setCustomBigContentView(big)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentIntent)
                .build();
    }

    private void applyWalkViews(RemoteViews views, boolean walking, long currentWalkMs, long walkTodayMs) {
        long minutes = walking ? currentWalkMs : walkTodayMs;
        views.setTextViewText(R.id.notifWalkValue, StepStatsStore.formatMinutesOnly(minutes));
        views.setTextViewText(R.id.notifWalkLabel, walking
                ? getString(R.string.notif_label_walking)
                : getString(R.string.notif_label_walk_today));
    }
}
