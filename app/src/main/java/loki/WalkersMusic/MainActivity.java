package loki.WalkersMusic;

import android.Manifest;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.view.ViewConfiguration;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.slider.LabelFormatter;
import com.google.android.material.slider.RangeSlider;
import com.google.android.material.slider.Slider;

import java.io.File;
import java.text.DateFormatSymbols;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends AppCompatActivity {

    private static final int CALENDAR_MIN_MONTH_OFFSET = -24;
    private static final int CALENDAR_MAX_MONTH_OFFSET = 12;
    private static final int REQUEST_PERMISSIONS_PLAYER = 1001;
    private static final int REQUEST_PERMISSIONS_STEPS = 1002;
    private static final int REQUEST_PICK_MUSIC_FILES = 1004;
    private static final int REQUEST_PICK_MUSIC_FOLDER = 1005;
    private static final String STATE_PLAYER_PERMISSION_REQUESTED =
            "player_media_permission_requested";

    private MaterialSwitch appFilterSwitch;
    private com.google.android.material.card.MaterialCardView cardSteps;
    private LinearLayout calendarContainer;
    private LinearLayout calendarGrid;
    private TextView calendarMonthText;
    private LinearLayout calendarWeekHeader;
    private MaterialSwitch dualKeyToggleSwitch;
    private MaterialButton monthNextButton;
    private MaterialButton monthPrevButton;
    private MaterialButton accessibilityStatusButton;
    private SharedPreferences.OnSharedPreferenceChangeListener settingsChangeListener;
    private SettingsRepository settingsRepository;
    private TextView stepStatsText;
    private MaterialButtonToggleGroup stepTabs;
    private TextView pressesLabelText;
    private Slider pressesSlider;
    private TextView pressesValueText;
    private RangeSlider sliderSpeedWarnRange;
    private TextView textSpeedWarnRangeValue;
    private LinearLayout graphTabContainer;
    private MinuteGraphView minuteGraph;
    private TextView textMinuteGraphNow;

    private TextView playerFolderText;
    private TextView playerTrackText;
    private SeekBar playerSeekBar;
    private MaterialButton playerPlayPauseButton;
    private MaterialButton playerPrevButton;
    private MaterialButton playerNextButton;
    private MaterialButton playerFolderPrevButton;
    private MaterialButton playerFolderNextButton;
    private MaterialButton playerRewindButton;
    private MaterialButton playerRandomButton;
    private MaterialButton playerLongButton;
    private MaterialButton playerFilesButton;
    private MaterialButton playerBookmarkButton;
    private TextView playerBookmarksTitle;
    private LinearLayout playerBookmarksContainer;

    private int calendarMonthOffset = 0;
    private long lastCalendarMonthKey = Long.MIN_VALUE;
    private long lastCalendarTodaySteps = -1;
    private long lastStatsMinuteKey = Long.MIN_VALUE;
    private boolean seekingByUser = false;
    private boolean playerMediaPermissionRequested = false;
    private String pendingPlayerCommand = null;
    private boolean randomStyleApplied = false;
    private boolean randomStyledOn = false;
    private final Handler statusRefreshHandler = new Handler(Looper.getMainLooper());
    private final Runnable refreshStatusRunnable = this::updateServiceStatus;
    private final Runnable uiTickerRunnable = new Runnable() {
        @Override
        public void run() {
            updateStepStats();
            updatePlayerUi();
            statusRefreshHandler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        if (savedInstanceState != null) {
            playerMediaPermissionRequested = savedInstanceState.getBoolean(
                    STATE_PLAYER_PERMISSION_REQUESTED, false);
        }
        this.settingsRepository = new SettingsRepository(this);
        this.settingsChangeListener = new SharedPreferences.OnSharedPreferenceChangeListener() {
            @Override
            public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
                runOnUiThread(() -> {
                    bindCurrentSettings();
                    if (SettingsRepository.isPlayerBookmarksKey(key)) {
                        refreshPlayerBookmarks();
                    }
                });
            }
        };

        this.appFilterSwitch = findViewById(R.id.switchAppFilter);
        this.dualKeyToggleSwitch = findViewById(R.id.switchDualKeyToggle);
        this.cardSteps = findViewById(R.id.cardSteps);
        this.stepStatsText = findViewById(R.id.textStepStats);
        this.stepTabs = findViewById(R.id.stepTabs);
        this.calendarContainer = findViewById(R.id.calendarContainer);
        this.calendarMonthText = findViewById(R.id.textCalendarMonth);
        this.calendarWeekHeader = findViewById(R.id.calendarWeekHeader);
        this.calendarGrid = findViewById(R.id.calendarGrid);
        this.monthPrevButton = findViewById(R.id.buttonMonthPrev);
        this.monthNextButton = findViewById(R.id.buttonMonthNext);
        this.pressesSlider = findViewById(R.id.sliderPresses);
        this.pressesLabelText = findViewById(R.id.textPressesLabel);
        this.pressesValueText = findViewById(R.id.textPressesValue);
        this.sliderSpeedWarnRange = findViewById(R.id.sliderSpeedWarnRange);
        this.textSpeedWarnRangeValue = findViewById(R.id.textSpeedWarnRangeValue);
        this.sliderSpeedWarnRange.setMinSeparationValue(SettingsRepository.MIN_SPEED_WARN_GAP);
        this.graphTabContainer = findViewById(R.id.graphTabContainer);
        this.minuteGraph = findViewById(R.id.minuteGraph);
        this.textMinuteGraphNow = findViewById(R.id.textMinuteGraphNow);
        this.accessibilityStatusButton = findViewById(R.id.buttonAccessibilityStatus);
        this.playerFolderText = findViewById(R.id.textPlayerFolder);
        this.playerTrackText = findViewById(R.id.textPlayerTrack);
        this.playerSeekBar = findViewById(R.id.sliderPlayer);
        this.playerPlayPauseButton = findViewById(R.id.buttonPlayerPlayPause);
        this.playerPrevButton = findViewById(R.id.buttonPlayerPrev);
        this.playerNextButton = findViewById(R.id.buttonPlayerNext);
        this.playerFolderPrevButton = findViewById(R.id.buttonPlayerFolderPrev);
        this.playerFolderNextButton = findViewById(R.id.buttonPlayerFolderNext);
        this.playerRewindButton = findViewById(R.id.buttonPlayerRewind);
        this.playerRandomButton = findViewById(R.id.buttonPlayerRandom);
        this.playerLongButton = findViewById(R.id.buttonPlayerLong);
        this.playerFilesButton = findViewById(R.id.buttonPlayerFiles);
        this.playerBookmarkButton = findViewById(R.id.buttonPlayerBookmark);
        this.playerBookmarksTitle = findViewById(R.id.textPlayerBookmarksTitle);
        this.playerBookmarksContainer = findViewById(R.id.playerBookmarksContainer);
        MaterialButton selectAppsButton = findViewById(R.id.buttonSelectApps);

        this.pressesSlider.setLabelFormatter(new LabelFormatter() {
            @Override
            public String getFormattedValue(float value) {
                return String.valueOf(Math.round(value));
            }
        });

        bindCurrentSettings();

        this.appFilterSwitch.setOnCheckedChangeListener(this::onAppFilterChecked);
        this.dualKeyToggleSwitch.setOnCheckedChangeListener(this::onDualKeyChecked);

        this.stepTabs.addOnButtonCheckedListener(
                (MaterialButtonToggleGroup group, int checkedId, boolean isChecked) -> {
                    if (!isChecked) {
                        return;
                    }
                    int tab = checkedId == R.id.buttonTabCalendar ? SettingsRepository.TAB_CALENDAR
                            : SettingsRepository.TAB_ROLLING;
                    if (tab != settingsRepository.getStepStatsTab()) {
                        settingsRepository.setStepStatsTab(tab);
                    }
                    updateStepStats(true);
                });
        int initialTab = settingsRepository.getStepStatsTab();
        this.stepTabs.check(initialTab == SettingsRepository.TAB_ROLLING ? R.id.buttonTabRolling
                : R.id.buttonTabCalendar);

        this.monthPrevButton.setOnClickListener(v -> {
            calendarMonthOffset--;
            updateStepStats();
        });
        this.monthNextButton.setOnClickListener(v -> {
            if (calendarMonthOffset < CALENDAR_MAX_MONTH_OFFSET) {
                calendarMonthOffset++;
                updateStepStats();
            }
        });

        attachCalendarSwipe();

        this.pressesSlider.addOnChangeListener((Slider slider, float value, boolean fromUser) -> {
            if (!fromUser) {
                return;
            }
            int presses = Math.round(value);
            pressesSlider.setValue(presses);
            settingsRepository.setPressesPerPage(presses);
            pressesValueText.setText(String.valueOf(presses));
        });

        LabelFormatter speedWarnFormatter = value -> String.valueOf(Math.round(value));
        this.sliderSpeedWarnRange.setLabelFormatter(speedWarnFormatter);
        this.sliderSpeedWarnRange.addOnChangeListener(
                (RangeSlider slider, float value, boolean fromUser) -> {
                    if (!fromUser) {
                        return;
                    }
                    int low = Math.round(slider.getValues().get(0));
                    int high = Math.round(slider.getValues().get(1));
                    settingsRepository.setSpeedWarnRange(low, high);
                    textSpeedWarnRangeValue.setText(
                            getString(R.string.speed_warn_range_fmt, low, high));
                });

        this.playerPlayPauseButton.setOnClickListener(v -> sendPlayerCommand(FolderPlayerService.ACTION_TOGGLE));
        this.playerPrevButton.setOnClickListener(v -> sendPlayerCommand(FolderPlayerService.ACTION_PREV));
        this.playerNextButton.setOnClickListener(v -> sendPlayerCommand(FolderPlayerService.ACTION_NEXT));
        this.playerFolderPrevButton.setOnClickListener(v -> sendPlayerCommand(FolderPlayerService.ACTION_PREV_FOLDER));
        this.playerFolderNextButton.setOnClickListener(v -> sendPlayerCommand(FolderPlayerService.ACTION_NEXT_FOLDER));
        this.playerRandomButton.setOnClickListener(v -> sendPlayerCommand(FolderPlayerService.ACTION_TOGGLE_RANDOM));
        this.playerLongButton.setOnClickListener(v -> {
            settingsRepository.setPlayerLongMode(!settingsRepository.getPlayerLongMode());
            bindCurrentSettings();
        });
        this.playerFilesButton.setOnClickListener(v -> openSystemFilePicker());
        this.playerFilesButton.setOnLongClickListener(v -> {
            openSystemFolderPicker();
            return true;
        });
        this.playerBookmarkButton.setOnClickListener(v -> onPlayerBookmarkClicked());
        attachTrackSwipeSeek();
        attachLoopSecondsSwipe();

        this.playerSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                seekingByUser = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                seekingByUser = false;
                sendSeekTo(bar.getProgress());
            }
        });

        selectAppsButton.setOnClickListener(v -> showAppSelectionDialog());
        accessibilityStatusButton.setOnClickListener(v -> startActivity(
                new Intent("android.settings.ACCESSIBILITY_SETTINGS")));
    }

    @Override
    protected void onResume() {
        super.onResume();
        bindCurrentSettings();
        scheduleStatusRefreshes();
        // Android 13+ needs a separate audio permission for the folder player.
        boolean requestingPlayerPermission = ensurePlayerMediaPermission();
        // Step counting is always on when the device has a pedometer.
        if (StepCounterService.hasPedometer(this)) {
            if (!requestingPlayerPermission) {
                ensureActivityRecognitionPermission();
            }
            startStepCounting();
        }
        updateStepStats(true);
        updatePlayerUi();
        statusRefreshHandler.removeCallbacks(uiTickerRunnable);
        statusRefreshHandler.postDelayed(uiTickerRunnable, 1000L);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_PLAYER_PERMISSION_REQUESTED,
                playerMediaPermissionRequested);
    }

    @Override
    protected void onStart() {
        super.onStart();
        settingsRepository.registerChangeListener(settingsChangeListener);
        bindCurrentSettings();
        refreshPlayerBookmarks();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Opening from a notification must not move the UI to the player.
    }

    @Override
    protected void onStop() {
        super.onStop();
        settingsRepository.unregisterChangeListener(settingsChangeListener);
        statusRefreshHandler.removeCallbacks(refreshStatusRunnable);
        statusRefreshHandler.removeCallbacks(uiTickerRunnable);
    }

    private void scheduleStatusRefreshes() {
        statusRefreshHandler.removeCallbacks(refreshStatusRunnable);
        statusRefreshHandler.postDelayed(refreshStatusRunnable, 150L);
        statusRefreshHandler.postDelayed(refreshStatusRunnable, 400L);
        statusRefreshHandler.postDelayed(refreshStatusRunnable, 900L);
    }

    private void startStepCounting() {
        startService(new Intent(this, StepCounterService.class));
    }

    // ------------------------------------------------------------------
    // Settings binding
    // ------------------------------------------------------------------

    public void bindCurrentSettings() {
        boolean appFilterEnabled = settingsRepository.isAppFilterEnabled();
        int selectedAppsCount = settingsRepository.getAllowedAppPackages().size();
        int presses = settingsRepository.getPressesPerPage();

        appFilterSwitch.setChecked(appFilterEnabled);
        dualKeyToggleSwitch.setChecked(settingsRepository.isShortcutToggleEnabled());
        pressesSlider.setValue(presses);
        pressesValueText.setText(String.valueOf(presses));

        int storedHigh = settingsRepository.getSpeedWarnHigh();
        int storedLow = settingsRepository.getSpeedWarnLow();
        int warnHigh = Math.round(storedHigh / 5f) * 5;
        int warnLow = Math.round(storedLow / 5f) * 5;
        // Normalize an old inverted / too-close / off-tick pair once, so the
        // service and the range slider always agree on the same limits.
        if (warnLow != storedLow || warnHigh != storedHigh
                || warnLow > warnHigh
                || warnHigh - warnLow < SettingsRepository.MIN_SPEED_WARN_GAP) {
            settingsRepository.setSpeedWarnRange(warnLow, warnHigh);
            warnLow = settingsRepository.getSpeedWarnLow();
            warnHigh = settingsRepository.getSpeedWarnHigh();
        }
        // Keep the thumbs aligned with the stored (step-5) values. Setting the
        // same values again is a no-op, so the preference listener cannot loop.
        List<Float> range = sliderSpeedWarnRange.getValues();
        if (Math.round(range.get(0)) != warnLow || Math.round(range.get(1)) != warnHigh) {
            sliderSpeedWarnRange.setValues((float) warnLow, (float) warnHigh);
        }
        textSpeedWarnRangeValue.setText(getString(R.string.speed_warn_range_fmt, warnLow, warnHigh));

        boolean serviceEnabled = updateServiceStatus();
        updateSettingsEnabledState(serviceEnabled, appFilterEnabled);
        applyLongButtonStyle(settingsRepository.getPlayerLongMode());
    }

    private void updateSettingsEnabledState(boolean serviceEnabled, boolean appFilterEnabled) {
        boolean appFilterToggleEnabled = serviceEnabled;
        boolean appPickerEnabled = appFilterToggleEnabled && appFilterEnabled;
        MaterialButton selectAppsButton = findViewById(R.id.buttonSelectApps);

        dualKeyToggleSwitch.setEnabled(serviceEnabled);
        appFilterSwitch.setEnabled(appFilterToggleEnabled);
        selectAppsButton.setEnabled(appPickerEnabled);
        pressesSlider.setEnabled(serviceEnabled);
        pressesLabelText.setEnabled(serviceEnabled);
        pressesValueText.setEnabled(serviceEnabled);

        float dim = serviceEnabled ? 1.0f : 0.45f;
        float appFilterAlpha = appFilterToggleEnabled ? 1.0f : 0.45f;
        float appPickerAlpha = appPickerEnabled ? 1.0f : 0.45f;

        dualKeyToggleSwitch.setAlpha(dim);
        appFilterSwitch.setAlpha(appFilterAlpha);
        selectAppsButton.setAlpha(appPickerAlpha);
        pressesSlider.setAlpha(dim);
        pressesLabelText.setAlpha(dim);
        pressesValueText.setAlpha(dim);
    }

    // ------------------------------------------------------------------
    // Switch handlers
    // ------------------------------------------------------------------

    private void onAppFilterChecked(CompoundButton buttonView, boolean isChecked) {
        settingsRepository.setAppFilterEnabled(isChecked);
        updateSettingsEnabledState(updateServiceStatus(), isChecked);
    }

    private void onDualKeyChecked(CompoundButton buttonView, boolean isChecked) {
        settingsRepository.setShortcutToggleEnabled(isChecked);
    }

    // ------------------------------------------------------------------
    // Step statistics (with live speed)
    // ------------------------------------------------------------------

    public void updateStepStats() {
        updateStepStats(false);
    }

    private void updateStepStats(boolean force) {
        boolean sensorAvailable = StepCounterService.hasPedometer(this);
        if (!sensorAvailable) {
            // No pedometer on this device: hide the whole step section.
            cardSteps.setVisibility(View.GONE);
            return;
        }
        cardSteps.setVisibility(View.VISIBLE);

        int tab = settingsRepository.getStepStatsTab();
        boolean calendarTab = tab == SettingsRepository.TAB_CALENDAR;
        boolean rollingTab = tab == SettingsRepository.TAB_ROLLING;

        calendarContainer.setVisibility(calendarTab ? View.VISIBLE : View.GONE);
        // Stats tab: rolling stats above the minute graph (and speed warning slider).
        stepStatsText.setVisibility(rollingTab ? View.VISIBLE : View.GONE);
        graphTabContainer.setVisibility(rollingTab ? View.VISIBLE : View.GONE);

        if (calendarTab) {
            StepStatsStore store = new StepStatsStore(this);
            rebuildCalendar(store, store.getStepsToday(), false);
        } else if (rollingTab) {
            // Rolling averages and the minute graph only change once a minute;
            // rebuilding them on every one-second tick made tab switches lag.
            long minuteKey = System.currentTimeMillis() / 60000L;
            if (force || minuteKey != lastStatsMinuteKey) {
                lastStatsMinuteKey = minuteKey;
                StepStatsStore store = new StepStatsStore(this);
                stepStatsText.setText(buildRollingStats(store));
                updateMinuteGraph(store);
            }
        }
    }

    /**
     * Rolling tab: for every period (week, month, 4 months, year, all) —
     * the average steps per day, counting only days with steps.
     */
    private String buildRollingStats(StepStatsStore store) {
        NumberFormat numberFormat = NumberFormat.getIntegerInstance();
        String unit = getString(R.string.stat_speed_unit);
        StringBuilder b = new StringBuilder();
        appendPeriodRow(b, getString(R.string.stat_last_7_days), store.getRollingPeriod(7), unit, numberFormat);
        appendPeriodRow(b, getString(R.string.stat_last_30_days), store.getRollingPeriod(30), unit, numberFormat);
        appendPeriodRow(b, getString(R.string.stat_last_4_months), store.getRollingPeriod(120), unit, numberFormat);
        appendPeriodRow(b, getString(R.string.stat_last_year), store.getRollingPeriod(365), unit, numberFormat);
        appendPeriodRow(b, getString(R.string.stat_all_time), store.getAllTimePeriod(), unit, numberFormat);
        return b.toString();
    }

    private static void appendPeriodRow(StringBuilder b, String label,
                                        StepStatsStore.PeriodStats stats, String unit,
                                        NumberFormat numberFormat) {
        long stepsPerDay = stats.days > 0 ? stats.steps / stats.days : 0L;
        b.append(label).append(": ").append(numberFormat.format(stepsPerDay)).append('\n');
    }

    /**
     * Minute graph: one vertical line per minute of the day, the height of
     * the line is that minute's speed (steps per minute).
     */
    private void updateMinuteGraph(StepStatsStore store) {
        int[] minutes = store.getMinuteStepsToday();
        Calendar now = Calendar.getInstance();
        int nowMinute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        this.minuteGraph.setData(minutes, nowMinute,
                this.settingsRepository.getSpeedWarnLow(),
                this.settingsRepository.getSpeedWarnHigh());
        int lastMinuteSteps = minutes[Math.max(0, Math.min(nowMinute - 1, minutes.length - 1))];
        this.textMinuteGraphNow.setText(getString(R.string.minute_graph_now_prefix) + " "
                + (lastMinuteSteps > 0
                        ? lastMinuteSteps + " " + getString(R.string.stat_speed_unit)
                        : "\u2014"));
    }

    private void rebuildCalendar(StepStatsStore store, long todaySteps, boolean force) {
        monthPrevButton.setEnabled(calendarMonthOffset > CALENDAR_MIN_MONTH_OFFSET);
        monthNextButton.setEnabled(calendarMonthOffset < CALENDAR_MAX_MONTH_OFFSET);

        Calendar shown = Calendar.getInstance();
        zeroCalendar(shown);
        shown.set(Calendar.DAY_OF_MONTH, 1);
        shown.add(Calendar.MONTH, calendarMonthOffset);
        long monthKey = (shown.get(Calendar.YEAR) * 12) + shown.get(Calendar.MONTH);
        if (!force && monthKey == lastCalendarMonthKey && todaySteps == lastCalendarTodaySteps) {
            return;
        }
        lastCalendarMonthKey = monthKey;
        lastCalendarTodaySteps = todaySteps;

        calendarMonthText.setText(new SimpleDateFormat("MMMM yyyy", Locale.getDefault())
                .format(shown.getTime()));
        ensureWeekdayHeader();
        calendarGrid.removeAllViews();

        SimpleDateFormat keyFormat = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        Calendar dayCursor = (Calendar) shown.clone();
        Calendar now = Calendar.getInstance();
        int todayDayOfMonth = now.get(Calendar.DAY_OF_MONTH);
        boolean showingCurrentMonth = calendarMonthOffset == 0;

        int colorNormal = MaterialColors.getColor(calendarGrid, com.google.android.material.R.attr.colorOnSurface);
        int colorDim = MaterialColors.getColor(calendarGrid, com.google.android.material.R.attr.colorOnSurfaceVariant);
        int colorAccent = MaterialColors.getColor(calendarGrid, com.google.android.material.R.attr.colorPrimary);
        int colorGreen = 0xFF2E7D32;
        int colorGreenBg = 0x332E7D32;

        int leadingEmptyCells = (shown.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        int daysInMonth = shown.getActualMaximum(Calendar.DAY_OF_MONTH);
        LinearLayout row = null;
        int cellIndex = 0;

        for (int slot = 0; slot < leadingEmptyCells + daysInMonth; slot++) {
            if (cellIndex % 7 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                calendarGrid.addView(row, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            int dayOfMonth = slot - leadingEmptyCells;
            TextView cell = new TextView(this);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(0, dp(2), 0, dp(2));
            cell.setMinHeight(dp(26));
            cell.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10f);
            row.addView(cell, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            if (dayOfMonth >= 0) {
                dayCursor.set(Calendar.DAY_OF_MONTH, dayOfMonth + 1);
                long steps = store.getStepsForDay(keyFormat.format(dayCursor.getTime()));
                boolean isToday = showingCurrentMonth && dayOfMonth + 1 == todayDayOfMonth;
                boolean isMarked = isGreenMarkDay(dayCursor);
                String dayLabel = String.valueOf(dayOfMonth + 1);
                String stepsLabel = steps > 0 ? formatStepsCompact(steps) : "";
                if (stepsLabel.isEmpty()) {
                    cell.setText(dayLabel + "\n");
                } else {
                    SpannableString rich = new SpannableString(dayLabel + "\n" + stepsLabel);
                    rich.setSpan(new RelativeSizeSpan(0.78f), dayLabel.length() + 1, rich.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    cell.setText(rich);
                }
                if (isToday) {
                    // Square outline around the current date; a marked day
                    // keeps its green fill behind the square.
                    cell.setBackground(new SquareOutlineDrawable(colorAccent,
                            isMarked ? colorGreenBg : Color.TRANSPARENT, dp(2)));
                } else if (isMarked) {
                    cell.setBackgroundColor(colorGreenBg);
                }
                if (isMarked) {
                    // Every 4th day from 26.11.2026: highlighted green.
                    cell.setTypeface(Typeface.DEFAULT_BOLD);
                    cell.setTextColor(colorGreen);
                } else if (isToday) {
                    cell.setTypeface(Typeface.DEFAULT_BOLD);
                    cell.setTextColor(colorAccent);
                } else if (steps > 0) {
                    cell.setTextColor(colorNormal);
                } else {
                    cell.setTextColor(colorDim);
                }
            }
            cellIndex++;
        }
        while (row != null && cellIndex % 7 != 0) {
            row.addView(new TextView(this), new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            cellIndex++;
        }
    }

    private void ensureWeekdayHeader() {
        if (calendarWeekHeader.getChildCount() > 0) {
            return;
        }
        String[] shortWeekdays = DateFormatSymbols.getInstance(Locale.getDefault()).getShortWeekdays();
        int[] mondayFirstOrder = {2, 3, 4, 5, 6, 7, 1};
        int colorDim = MaterialColors.getColor(calendarWeekHeader,
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        for (int dayOfWeek : mondayFirstOrder) {
            TextView label = new TextView(this);
            label.setText(shortWeekdays[dayOfWeek]);
            label.setGravity(Gravity.CENTER);
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10f);
            label.setTextColor(colorDim);
            calendarWeekHeader.addView(label, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
    }

    private static String formatStepsCompact(long steps) {
        if (steps >= 1000000) {
            return (steps / 1000000) + "M";
        }
        if (steps >= 100000) {
            return (steps / 1000) + "k";
        }
        if (steps >= 1000) {
            long tenths = steps / 100;
            return (tenths / 10) + "." + (tenths % 10) + "k";
        }
        return String.valueOf(steps);
    }

    private static void zeroCalendar(Calendar cal) {
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
    }

    /**
     * Green highlight: every 4th day counting from 26.11.2026 (inclusive),
     * i.e. 26.11, 30.11, 04.12, 08.12, ... Compared as calendar dates (not
     * timestamps) so timezone/DST shifts cannot offset the sequence.
     */
    private static boolean isGreenMarkDay(Calendar day) {
        long dayNumber = julianDayNumber(day.get(Calendar.YEAR),
                day.get(Calendar.MONTH) + 1, day.get(Calendar.DAY_OF_MONTH));
        long startNumber = julianDayNumber(2026, 11, 26);
        long diff = dayNumber - startNumber;
        return diff >= 0 && diff % 4 == 0;
    }

    /** Gregorian Julian day number — date-only, no timezone involvement. */
    private static long julianDayNumber(int year, int month, int dayOfMonth) {
        int a = (14 - month) / 12;
        int y = year + 4800 - a;
        int m = month + 12 * a - 3;
        return dayOfMonth + (153 * m + 2) / 5 + 365L * y + y / 4 - y / 100 + y / 400 - 32045;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /**
     * Horizontal swipe on the calendar switches months: swipe left = next
     * month, swipe right = previous month (same bounds as the arrow buttons).
     * The ScrollView parent would normally steal a slightly diagonal drag, so
     * the parent's touch interception is blocked as soon as the gesture is
     * identified as horizontal.
     */
    private void attachCalendarSwipe() {
        final float[] downX = {0f};
        final float[] downY = {0f};
        final boolean[] decided = {false};
        final boolean[] horizontal = {false};
        final float touchSlopPx = ViewConfiguration.get(this).getScaledTouchSlop();
        calendarContainer.setClickable(true);
        calendarContainer.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX[0] = event.getX();
                    downY[0] = event.getY();
                    decided[0] = false;
                    horizontal[0] = false;
                    return true;
                case android.view.MotionEvent.ACTION_MOVE: {
                    if (!decided[0]) {
                        float dx = event.getX() - downX[0];
                        float dy = event.getY() - downY[0];
                        if (Math.abs(dx) > touchSlopPx && Math.abs(dx) > Math.abs(dy)) {
                            decided[0] = true;
                            horizontal[0] = true;
                            // Keep the outer ScrollView out of this gesture.
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        } else if (Math.abs(dy) > touchSlopPx && Math.abs(dy) > Math.abs(dx)) {
                            decided[0] = true;
                            horizontal[0] = false;
                        }
                    }
                    return true;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL: {
                    boolean wasHorizontal = decided[0] && horizontal[0];
                    decided[0] = false;
                    if (wasHorizontal) {
                        float dx = event.getX() - downX[0];
                        if (Math.abs(dx) > dp(56)) {
                            if (dx < 0 && calendarMonthOffset < CALENDAR_MAX_MONTH_OFFSET) {
                                calendarMonthOffset++;
                            } else if (dx > 0 && calendarMonthOffset > CALENDAR_MIN_MONTH_OFFSET) {
                                calendarMonthOffset--;
                            } else {
                                return true;
                            }
                            updateStepStats();
                        }
                    }
                    return true;
                }
                default:
                    return false;
            }
        });
    }

    // ------------------------------------------------------------------
    // Folder player UI
    // ------------------------------------------------------------------

    private void updatePlayerUi() {
        FolderPlayerService.Snapshot snapshot = FolderPlayerService.CURRENT;
        boolean running = FolderPlayerService.isRunning();

        if (!running) {
            // No playback yet: show the remembered track so it is obvious
            // what Play will resume. No library scan happens until Play.
            String savedFolder = settingsRepository.getPlayerLastFolder();
            String savedTrack = settingsRepository.getPlayerLastTrack();
            if (savedFolder != null && savedTrack != null) {
                playerFolderText.setText(savedFolder);
                playerTrackText.setText(savedTrack + " \u00B7 "
                        + getString(R.string.player_status_saved_position));
            } else {
                playerFolderText.setText(R.string.player_status_idle);
                playerTrackText.setText("");
            }
            playerPlayPauseButton.setText(R.string.player_btn_play);
            applyRandomButtonStyle(settingsRepository.getPlayerRandom());
            playerRewindButton.setText(getString(R.string.player_btn_rewind_fmt,
                    settingsRepository.getPlayerLoopSeconds()));
            playerRewindButton.setEnabled(false);
            playerFilesButton.setEnabled(true);
            playerBookmarkButton.setEnabled(false);
            playerSeekBar.setEnabled(false);
            playerSeekBar.setProgress(0);
            return;
        }

        playerRewindButton.setEnabled(true);
        playerFilesButton.setEnabled(true);
        playerRewindButton.setText(getString(snapshot.loopActive
                ? R.string.player_btn_loop_on_fmt : R.string.player_btn_rewind_fmt,
                snapshot.loopSeconds));

        // Seekbar follows playback unless the user is dragging it right now.
        if (!seekingByUser) {
            if (snapshot.ready && snapshot.durationMs > 0) {
                playerSeekBar.setEnabled(true);
                playerSeekBar.setMax(snapshot.durationMs);
                playerSeekBar.setProgress(Math.min(snapshot.positionMs, snapshot.durationMs));
            } else {
                playerSeekBar.setEnabled(false);
                playerSeekBar.setProgress(0);
            }
        }

        if (snapshot.scanning) {
            playerFolderText.setText(R.string.player_status_scanning);
            playerTrackText.setText("");
        } else if (snapshot.error != null) {
            playerFolderText.setText(snapshot.error);
            playerTrackText.setText("");
        } else if (snapshot.ready) {
            playerFolderText.setText(snapshot.folderName + " \u2014 "
                    + (snapshot.trackIndex + 1) + "/" + snapshot.trackCount);
            playerTrackText.setText(snapshot.fileName + " \u00B7 "
                    + formatPlaybackTime(snapshot.positionMs) + " / "
                    + formatPlaybackTime(snapshot.durationMs));
        } else {
            playerFolderText.setText(R.string.player_status_permission);
            playerTrackText.setText("");
        }

        playerPlayPauseButton.setText(snapshot.playing
                ? R.string.player_btn_pause : R.string.player_btn_play);
        applyRandomButtonStyle(snapshot.random);

        playerBookmarkButton.setEnabled(snapshot.ready && snapshot.durationMs > 0);
    }

    // ------------------------------------------------------------------
    // Player bookmarks (saved positions under the player card)
    // ------------------------------------------------------------------

    private void onPlayerBookmarkClicked() {
        FolderPlayerService.Snapshot snapshot = FolderPlayerService.CURRENT;
        if (!FolderPlayerService.isRunning() || !snapshot.ready || snapshot.trackKey == null) {
            Toast.makeText(this, R.string.player_bookmark_need_track, Toast.LENGTH_SHORT).show();
            return;
        }
        boolean added = settingsRepository.addPlayerBookmark(
                snapshot.trackKey, snapshot.positionMs);
        Toast.makeText(this, added
                        ? R.string.player_bookmark_added : R.string.player_bookmark_exists,
                Toast.LENGTH_SHORT).show();
        refreshPlayerBookmarks();
    }

    /** Re-renders the bookmark list under the player (all tracks). */
    private void refreshPlayerBookmarks() {
        this.playerBookmarksContainer.removeAllViews();
        List<SettingsRepository.PlayerBookmark> bookmarks =
                this.settingsRepository.getAllPlayerBookmarks();
        boolean visible = !bookmarks.isEmpty();
        this.playerBookmarksTitle.setVisibility(visible ? View.VISIBLE : View.GONE);
        this.playerBookmarksContainer.setVisibility(visible ? View.VISIBLE : View.GONE);
        for (SettingsRepository.PlayerBookmark bookmark : bookmarks) {
            this.playerBookmarksContainer.addView(buildBookmarkRow(bookmark));
        }
    }

    /** One row: track name, saved time (tap to jump) and a delete button. */
    private View buildBookmarkRow(SettingsRepository.PlayerBookmark bookmark) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(1), 0, dp(1));

        int ripple = selectableItemBackground();

        TextView label = new TextView(this);
        label.setText(bookmark.trackName + "  \u00B7  "
                + formatPlaybackTime((int) Math.min(bookmark.positionMs, Integer.MAX_VALUE)));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        label.setTextColor(MaterialColors.getColor(label,
                com.google.android.material.R.attr.colorPrimary));
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setPadding(dp(6), dp(8), dp(6), dp(8));
        if (ripple != 0) {
            label.setBackgroundResource(ripple);
        }
        label.setOnClickListener(v -> jumpToBookmark(bookmark));
        row.addView(label, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView delete = new TextView(this);
        delete.setText("\u2715");
        delete.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        delete.setTextColor(MaterialColors.getColor(delete,
                com.google.android.material.R.attr.colorOnSurfaceVariant));
        delete.setGravity(Gravity.CENTER);
        delete.setContentDescription(getString(R.string.player_bookmark_delete));
        if (ripple != 0) {
            delete.setBackgroundResource(ripple);
        }
        delete.setOnClickListener(v -> {
            settingsRepository.removePlayerBookmark(bookmark.trackKey, bookmark.positionMs);
            refreshPlayerBookmarks();
        });
        row.addView(delete, new LinearLayout.LayoutParams(dp(40), dp(40)));
        return row;
    }

    /** Jumps to a bookmark, switching to its track when necessary. */
    private void jumpToBookmark(SettingsRepository.PlayerBookmark bookmark) {
        int positionMs = (int) Math.min(bookmark.positionMs, Integer.MAX_VALUE);
        FolderPlayerService.Snapshot snapshot = FolderPlayerService.CURRENT;
        if (FolderPlayerService.isRunning() && snapshot.ready && snapshot.durationMs > 0
                && bookmark.trackKey.equals(snapshot.trackKey)) {
            sendSeekTo(positionMs);
            return;
        }
        if (!hasStoragePermission()) {
            requestPlayerPermissions();
            return;
        }
        Intent intent = new Intent(this, FolderPlayerService.class)
                .setAction(FolderPlayerService.ACTION_PLAY_BOOKMARK)
                .putExtra(FolderPlayerService.EXTRA_TRACK_KEY, bookmark.trackKey)
                .putExtra(FolderPlayerService.EXTRA_SEEK_MS, positionMs);
        if (FolderPlayerService.isRunning()) {
            startService(intent);
        } else {
            startService(intent);
        }
    }

    private int selectableItemBackground() {
        android.util.TypedValue value = new android.util.TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true)) {
            return value.resourceId;
        }
        return 0;
    }

    /**
     * Random is always labeled just "Random"; white = off, blue = on.
     */
    private void applyRandomButtonStyle(boolean on) {
        if (randomStyleApplied && randomStyledOn == on) {
            return;
        }
        randomStyleApplied = true;
        randomStyledOn = on;
        playerRandomButton.setText(R.string.player_random);
        if (on) {
            playerRandomButton.setBackgroundTintList(ColorStateList.valueOf(0xFF1976D2));
            playerRandomButton.setTextColor(Color.WHITE);
        } else {
            playerRandomButton.setBackgroundTintList(ColorStateList.valueOf(Color.WHITE));
            playerRandomButton.setTextColor(0xFF202020);
        }
    }

    /**
     * "10m" long-file mode button: white = off, blue = on (like Random).
     */
    private void applyLongButtonStyle(boolean on) {
        playerLongButton.setText(R.string.player_btn_long);
        if (on) {
            playerLongButton.setBackgroundTintList(ColorStateList.valueOf(0xFF1976D2));
            playerLongButton.setTextColor(Color.WHITE);
        } else {
            playerLongButton.setBackgroundTintList(ColorStateList.valueOf(Color.WHITE));
            playerLongButton.setTextColor(0xFF202020);
        }
    }

    private static String formatPlaybackTime(int ms) {
        int totalSeconds = Math.max(0, ms) / 1000;
        int minutes = totalSeconds / 60;
        int seconds = totalSeconds % 60;
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }

    private void sendPlayerCommand(String action) {
        if (!hasStoragePermission()) {
            pendingPlayerCommand = action;
            requestPlayerPermissions();
            return;
        }
        deliverPlayerCommand(action);
    }

    private void deliverPlayerCommand(String action) {
        Intent intent = new Intent(this, FolderPlayerService.class).setAction(action);
        if (FolderPlayerService.isRunning()) {
            startService(intent);
        } else {
            startService(intent);
        }
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestPlayerPermissions() {
        List<String> permissions = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.READ_MEDIA_AUDIO);
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        } else {
            permissions.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        requestPermissions(permissions.toArray(new String[0]), REQUEST_PERMISSIONS_PLAYER);
    }

    /**
     * Android 13+ asks once for audio access as soon as the player screen
     * opens. If the user declines, pressing any player button asks again.
     */
    private boolean ensurePlayerMediaPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || playerMediaPermissionRequested
                || hasStoragePermission()) {
            return false;
        }
        playerMediaPermissionRequested = true;
        requestPermissions(new String[]{Manifest.permission.READ_MEDIA_AUDIO},
                REQUEST_PERMISSIONS_PLAYER);
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_PERMISSIONS_PLAYER) {
            boolean granted = false;
            for (int i = 0; i < permissions.length; i++) {
                if ((Manifest.permission.READ_EXTERNAL_STORAGE.equals(permissions[i])
                        || Manifest.permission.READ_MEDIA_AUDIO.equals(permissions[i]))
                        && grantResults[i] == PackageManager.PERMISSION_GRANTED) {
                    granted = true;
                }
            }
            if (granted && pendingPlayerCommand != null) {
                String command = pendingPlayerCommand;
                pendingPlayerCommand = null;
                deliverPlayerCommand(command);
            } else if (!granted) {
                Toast.makeText(this, R.string.player_status_permission, Toast.LENGTH_SHORT).show();
                pendingPlayerCommand = null;
            }
        }
        // REQUEST_PERMISSIONS_STEPS needs no follow-up: the sensor simply
        // starts delivering events once the permission is granted (API 29+).
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK_MUSIC_FOLDER && resultCode == RESULT_OK && data != null) {
            Uri treeUri = data.getData();
            if (treeUri == null) {
                return;
            }
            try {
                final int takeFlags = data.getFlags()
                        & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                getContentResolver().takePersistableUriPermission(treeUri, takeFlags);
            } catch (RuntimeException ignored) {
                // Grant may already be held; the player will tell if not.
            }
            // A picked folder replaces every other source: the tree is scanned
            // recursively and the remembered folder/track is restored when found.
            settingsRepository.setPlayerTreeUri(treeUri.toString());
            settingsRepository.setPlayerFileUris(null);
            settingsRepository.setPlayerFolderDir(null);
            settingsRepository.setPlayerStartFile(null);
            deliverPlayerCommand(FolderPlayerService.ACTION_RELOAD);
            return;
        }
        if (requestCode == REQUEST_PICK_MUSIC_FILES && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                android.content.ClipData clip = data.getClipData();
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri item = clip.getItemAt(i).getUri();
                    if (item != null) {
                        uris.add(item);
                    }
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (uris.isEmpty()) {
                Toast.makeText(this, R.string.player_status_no_music, Toast.LENGTH_SHORT).show();
                return;
            }
            for (Uri uri : uris) {
                try {
                    final int takeFlags = data.getFlags()
                            & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    getContentResolver().takePersistableUriPermission(uri, takeFlags);
                } catch (RuntimeException ignored) {
                    // Grant may already be held; the player will tell if not.
                }
            }
            // Preferred behavior: the folder of the picked file becomes the
            // playlist and playback starts at the picked file. Only local
            // documents resolve to a real path; cloud files fall back to the
            // picked-files-only library below.
            File picked = MusicLibrary.resolveLocalFile(this, uris.get(0));
            if (picked != null && picked.isFile()) {
                File dir = picked.getParentFile();
                if (dir != null && dir.isDirectory()) {
                    settingsRepository.setPlayerFolderDir(dir.getAbsolutePath());
                    settingsRepository.setPlayerStartFile(picked.getAbsolutePath());
                    settingsRepository.setPlayerFileUris(null);
                    settingsRepository.setPlayerTreeUri(null);
                    deliverPlayerCommand(FolderPlayerService.ACTION_RELOAD);
                    return;
                }
            }
            // Fallback: remember just the picked files.
            List<String> stored = new ArrayList<>();
            for (Uri uri : uris) {
                stored.add(uri.toString());
            }
            settingsRepository.setPlayerFileUris(stored);
            settingsRepository.setPlayerFolderDir(null);
            settingsRepository.setPlayerStartFile(null);
            settingsRepository.setPlayerTreeUri(null);
            deliverPlayerCommand(FolderPlayerService.ACTION_RELOAD);
        }
    }

    /**
     * Opens the system file selector: one or many audio/video files (video is
     * played audio-only). The folder of the first picked file becomes the
     * playlist and playback starts at that file.
     */
    private void openSystemFilePicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/*"});
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            Uri initial = initialPickerUri();
            if (initial != null) {
                intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial);
            }
            startActivityForResult(intent, REQUEST_PICK_MUSIC_FILES);
        } catch (RuntimeException e) {
            Toast.makeText(this, R.string.player_status_no_music, Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Opens the system folder selector (long-press on Select). The chosen tree
     * is scanned recursively: its subfolders with audio files become the
     * player folders and the selection is persisted across restarts.
     */
    private void openSystemFolderPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            Uri initial = initialPickerUri();
            if (initial != null) {
                intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial);
            }
            startActivityForResult(intent, REQUEST_PICK_MUSIC_FOLDER);
        } catch (RuntimeException e) {
            Toast.makeText(this, R.string.player_status_no_music, Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Where the system picker should start: the currently playing folder
     * (document URI from the service snapshot), falling back to the last
     * picked tree / folder.
     */
    private Uri initialPickerUri() {
        FolderPlayerService.Snapshot snapshot = FolderPlayerService.CURRENT;
        if (snapshot != null && snapshot.folderUri != null && !snapshot.folderUri.isEmpty()) {
            try {
                return Uri.parse(snapshot.folderUri);
            } catch (RuntimeException ignored) {
            }
        }
        String tree = settingsRepository.getPlayerTreeUri();
        if (tree != null && !tree.isEmpty()) {
            try {
                return Uri.parse(tree);
            } catch (RuntimeException ignored) {
            }
        }
        String dir = settingsRepository.getPlayerFolderDir();
        if (dir != null && !dir.isEmpty()) {
            String uri = MusicLibrary.externalStorageDocumentUri(new File(dir));
            if (uri != null && !uri.isEmpty()) {
                return Uri.parse(uri);
            }
        }
        return null;
    }

    /**
     * Swipe the track name left/right to rewind / fast-forward: roughly one
     * second of playback per 40dp of horizontal drag, applied live. Like the
     * calendar swipe, the outer ScrollView is blocked once the gesture turns
     * out to be horizontal (otherwise a slightly diagonal start cancels it).
     */
    private void attachTrackSwipeSeek() {
        final int[] accumulatedPx = {0};
        final float[] startX = {0f};
        final float[] startY = {0f};
        final boolean[] dragging = {false};
        final float touchSlopPx = ViewConfiguration.get(this).getScaledTouchSlop();
        playerTrackText.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    startX[0] = event.getX();
                    startY[0] = event.getY();
                    accumulatedPx[0] = 0;
                    dragging[0] = false;
                    return true;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dx = event.getX() - startX[0];
                    if (!dragging[0]) {
                        float dy = event.getY() - startY[0];
                        if (Math.abs(dx) > touchSlopPx && Math.abs(dx) > Math.abs(dy)) {
                            dragging[0] = true;
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        } else {
                            return true;
                        }
                    }
                    accumulatedPx[0] = Math.round(dx);
                    int pxPerSecond = Math.max(20, dp(40));
                    int seconds = accumulatedPx[0] / pxPerSecond;
                    if (seconds != 0) {
                        // Consume the whole seconds and re-anchor the gesture.
                        startX[0] += seconds * pxPerSecond;
                        accumulatedPx[0] -= seconds * pxPerSecond;
                        seekIntent(seconds * 1000);
                    }
                    return true;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    dragging[0] = false;
                    return false;
                default:
                    return false;
            }
        });
    }

    /**
     * The \u2212N s button: tap toggles the loop, horizontal swipe changes the
     * number of seconds to loop (right = more, left = less, 1 s per 24 dp,
     * within the 1..30 seconds range). The outer ScrollView is blocked once
     * the gesture is identified as horizontal.
     */
    private void attachLoopSecondsSwipe() {
        final float[] downX = {0f};
        final float[] downY = {0f};
        final float[] anchorX = {0f};
        final boolean[] decided = {false};
        final boolean[] horizontal = {false};
        final boolean[] stepped = {false};
        final float touchSlopPx = ViewConfiguration.get(this).getScaledTouchSlop();
        final int stepPx = Math.max(18, dp(24));
        playerRewindButton.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX[0] = event.getX();
                    downY[0] = event.getY();
                    anchorX[0] = event.getX();
                    decided[0] = false;
                    horizontal[0] = false;
                    stepped[0] = false;
                    v.setPressed(true);
                    return true;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dx = event.getX() - downX[0];
                    float dy = event.getY() - downY[0];
                    if (!decided[0]) {
                        if (Math.abs(dx) > touchSlopPx && Math.abs(dx) > Math.abs(dy)) {
                            decided[0] = true;
                            horizontal[0] = true;
                            // Keep the outer ScrollView out of this gesture.
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        } else if (Math.abs(dy) > touchSlopPx) {
                            decided[0] = true;
                            horizontal[0] = false;
                        }
                    }
                    if (decided[0] && horizontal[0]) {
                        int steps = Math.round((event.getX() - anchorX[0]) / stepPx);
                        if (steps != 0) {
                            anchorX[0] += steps * stepPx;
                            stepped[0] = true;
                            changeLoopSeconds(steps);
                        }
                    }
                    return true;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    boolean gesture = decided[0];
                    decided[0] = false;
                    v.setPressed(false);
                    if (gesture) {
                        v.getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    if (stepped[0] || gesture
                            || event.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL) {
                        stepped[0] = false;
                        return true; // swipe or drag consumed; no click
                    }
                    // Plain tap: toggle the loop on/off.
                    sendPlayerCommand(FolderPlayerService.ACTION_REWIND_5S);
                    return true;
                default:
                    return false;
            }
        });
    }

    /** Adds delta seconds to the loop window (clamped 1..30) and tells the player. */
    private void changeLoopSeconds(int deltaSeconds) {
        int seconds = SettingsRepository.clampLoopSeconds(
                settingsRepository.getPlayerLoopSeconds() + deltaSeconds);
        settingsRepository.setPlayerLoopSeconds(seconds);
        playerRewindButton.setText(getString(R.string.player_btn_rewind_fmt, seconds));
        if (!FolderPlayerService.isRunning()) {
            return; // the service picks the value up from prefs when it starts
        }
        if (!hasStoragePermission()) {
            return;
        }
        Intent intent = new Intent(this, FolderPlayerService.class)
                .setAction(FolderPlayerService.ACTION_SET_LOOP_SECONDS)
                .putExtra(FolderPlayerService.EXTRA_LOOP_SECONDS, seconds);
        startService(intent);
    }

    /** Sends a relative-seek command (ms, positive = forward) to the player. */
    private void seekIntent(int ms) {
        if (!hasStoragePermission()) {
            return;
        }
        Intent intent = new Intent(this, FolderPlayerService.class)
                .setAction(FolderPlayerService.ACTION_SEEK)
                .putExtra(FolderPlayerService.EXTRA_SEEK_MS, ms);
        if (FolderPlayerService.isRunning()) {
            startService(intent);
        } else {
            startService(intent);
        }
    }

    /** Sends an absolute-seek command (ms from track start) to the player. */
    private void sendSeekTo(int ms) {
        if (!hasStoragePermission()) {
            return;
        }
        Intent intent = new Intent(this, FolderPlayerService.class)
                .setAction(FolderPlayerService.ACTION_SEEK_TO)
                .putExtra(FolderPlayerService.EXTRA_SEEK_MS, Math.max(0, ms));
        if (FolderPlayerService.isRunning()) {
            startService(intent);
        } else {
            startService(intent);
        }
    }

    // ------------------------------------------------------------------
    // App selection dialog
    // ------------------------------------------------------------------

    private boolean updateServiceStatus() {
        boolean enabled = AccessibilityStatusChecker.isServiceEnabled(this, VolumeScrollAccessibilityService.class);
        accessibilityStatusButton.setText(enabled
                ? R.string.status_accessibility_on : R.string.status_accessibility_off);
        int colorAttr = enabled
                ? com.google.android.material.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorError;
        accessibilityStatusButton.setTextColor(MaterialColors.getColor(accessibilityStatusButton, colorAttr));
        return enabled;
    }

    /** Asks for the activity-recognition permission once (API 29+ pedometer). */
    private void ensureActivityRecognitionPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                && ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACTIVITY_RECOGNITION},
                    REQUEST_PERMISSIONS_STEPS);
        }
    }

    private void showAppSelectionDialog() {
        final List<AppEntry> launchableApps = getLaunchableApps();
        Set<String> currentSelectedPackages = settingsRepository.getAllowedAppPackages();
        CharSequence[] labels = new CharSequence[launchableApps.size()];
        final boolean[] checked = new boolean[launchableApps.size()];
        for (int i = 0; i < launchableApps.size(); i++) {
            AppEntry app = launchableApps.get(i);
            labels[i] = app.label;
            checked[i] = currentSelectedPackages.contains(app.packageName);
        }
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_select_apps_title)
                .setMultiChoiceItems(labels, checked, (DialogInterface dialogInterface, int which, boolean isChecked) ->
                        checked[which] = isChecked)
                .setPositiveButton(R.string.action_save, (DialogInterface dialogInterface, int which) -> {
                    Set<String> selectedPackages = new HashSet<>();
                    for (int i = 0; i < launchableApps.size(); i++) {
                        if (checked[i]) {
                            selectedPackages.add(launchableApps.get(i).packageName);
                        }
                    }
                    settingsRepository.setAllowedAppPackages(selectedPackages);
                })
                .setNeutralButton(R.string.action_actions, null)
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        dialog.setOnShowListener(dialogInterface ->
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                    PopupMenu menu = new PopupMenu(MainActivity.this, v);
                    Menu popupMenu = menu.getMenu();
                    popupMenu.add(0, 1, 0, R.string.action_select_all);
                    popupMenu.add(0, 2, 1, R.string.action_invert_selection);
                    popupMenu.add(0, 3, 2, R.string.action_clear);
                    menu.setOnMenuItemClickListener(item -> {
                        int itemId = item.getItemId();
                        if (itemId == 1) {
                            setCheckedStates(dialog, checked, true);
                            return true;
                        }
                        if (itemId == 2) {
                            invertCheckedStates(dialog, checked);
                            return true;
                        }
                        if (itemId == 3) {
                            setCheckedStates(dialog, checked, false);
                            return true;
                        }
                        return false;
                    });
                    menu.show();
                }));
        dialog.show();
    }

    private void setCheckedStates(AlertDialog dialog, boolean[] checked, boolean checkedState) {
        ListView listView = dialog.getListView();
        for (int i = 0; i < checked.length; i++) {
            checked[i] = checkedState;
            if (listView != null) {
                listView.setItemChecked(i, checkedState);
            }
        }
    }

    private void invertCheckedStates(AlertDialog dialog, boolean[] checked) {
        ListView listView = dialog.getListView();
        for (int i = 0; i < checked.length; i++) {
            checked[i] = !checked[i];
            if (listView != null) {
                listView.setItemChecked(i, checked[i]);
            }
        }
    }

    private List<AppEntry> getLaunchableApps() {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolveInfos = getPackageManager().queryIntentActivities(intent, 0);
        List<AppEntry> apps = new ArrayList<>();
        Set<String> seenPackages = new HashSet<>();
        for (ResolveInfo resolveInfo : resolveInfos) {
            String packageName = resolveInfo.activityInfo.packageName;
            if (packageName != null && !seenPackages.contains(packageName)) {
                seenPackages.add(packageName);
                CharSequence label = resolveInfo.loadLabel(getPackageManager());
                String labelText = label == null ? packageName : label.toString();
                apps.add(new AppEntry(labelText, packageName));
            }
        }
        apps.sort(Comparator.comparing(app -> app.label.toLowerCase(Locale.getDefault())));
        return apps;
    }

    private static final class AppEntry {
        final String label;
        final String packageName;

        AppEntry(String label, String packageName) {
            this.label = label;
            this.packageName = packageName;
        }
    }
}
