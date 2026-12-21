package loki.WalkersMusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.net.Uri;
import android.widget.RemoteViews;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Folder-based music player.
 *
 * Plays audio files from a folder tree. By default the Music folders of
 * internal storage and SD cards are scanned; the user can also pick any file
 * with the system file selector — its folder becomes the playlist and
 * playback starts at the picked file — or pick a whole folder with the
 * system folder selector (SAF tree URI, persisted).
 * Shows plain folder/file names (no ID3 tags).
 *
 * The library is NOT scanned on start: the player starts instantly and only
 * scans when playback is first requested, then resumes the last folder,
 * track and position (persisted in SharedPreferences).
 *
 * Provides a media notification with folder/rewind/random/forward buttons,
 * pauses when headphones are unplugged and resumes when they come back, and
 * ducks on transient audio-focus loss. The service keeps running while
 * paused — the notification is always ongoing and the service is sticky, so
 * even if the system kills the process after a long pause it comes back
 * (paused, never auto-playing) and screen-off volume gestures stay available.
 *
 * Random mode plays random files of the current folder. Switching folders
 * (Folder+/\u2212, double/triple volume presses) always walks the folders in
 * order — folders are never shuffled — but starts at a random file of the
 * target folder when random is on.
 */
public class FolderPlayerService extends Service {

    public static final String ACTION_START = "loki.WalkersMusic.player.START";
    public static final String ACTION_TOGGLE = "loki.WalkersMusic.player.TOGGLE_PLAY_PAUSE";
    public static final String ACTION_NEXT = "loki.WalkersMusic.player.NEXT_TRACK";
    public static final String ACTION_PREV = "loki.WalkersMusic.player.PREV_TRACK";
    public static final String ACTION_NEXT_FOLDER = "loki.WalkersMusic.player.NEXT_FOLDER";
    public static final String ACTION_PREV_FOLDER = "loki.WalkersMusic.player.PREV_FOLDER";
    public static final String ACTION_REWIND_5S = "loki.WalkersMusic.player.REWIND_5S";
    public static final String ACTION_FORWARD = "loki.WalkersMusic.player.FORWARD";
    public static final String ACTION_TOGGLE_LOOP_5S = "loki.WalkersMusic.player.TOGGLE_LOOP_5S";
    public static final String ACTION_SEEK = "loki.WalkersMusic.player.SEEK";
    public static final String ACTION_SEEK_TO = "loki.WalkersMusic.player.SEEK_TO";
    public static final String EXTRA_SEEK_MS = "seek_ms";
    public static final String ACTION_SET_LOOP_SECONDS = "loki.WalkersMusic.player.SET_LOOP_SECONDS";
    public static final String EXTRA_LOOP_SECONDS = "loop_seconds";
    public static final String ACTION_TOGGLE_RANDOM = "loki.WalkersMusic.player.TOGGLE_RANDOM";
    /** Notification Random button: toggles random and starts playback when paused. */
    public static final String EXTRA_PLAY_IF_PAUSED = "play_if_paused";
    /** After boot / process restart: restore library and saved track, paused. */
    public static final String ACTION_RESTORE_PAUSED = "loki.WalkersMusic.player.RESTORE_PAUSED";
    public static final String ACTION_ADD_BOOKMARK = "loki.WalkersMusic.player.ADD_BOOKMARK";
    public static final String ACTION_PLAY_BOOKMARK = "loki.WalkersMusic.player.PLAY_BOOKMARK";
    public static final String EXTRA_TRACK_KEY = "track_key";
    public static final String ACTION_RELOAD = "loki.WalkersMusic.player.RELOAD_LIBRARY";
    public static final String ACTION_STOP = "loki.WalkersMusic.player.STOP";
    /** Content-intent extra: the notification was tapped — open the player UI. */
    public static final String EXTRA_OPEN_PLAYER = "open_player";

    private static final int NOTIFICATION_ID = 42;
    private static final String CHANNEL_ID = "music_player";

    /** Loop seconds reported before the service has loaded its settings. */
    private static final int DEFAULT_LOOP_SECONDS_FALLBACK =
            SettingsRepository.DEFAULT_LOOP_SECONDS;

    private static volatile FolderPlayerService sInstance;

    public static boolean isRunning() {
        return sInstance != null;
    }

    /** Sends a command to the player; only meaningful while isRunning() is true. */
    public static void startCommand(Context context, String action) {
        try {
            context.startService(new Intent(context, FolderPlayerService.class).setAction(action));
        } catch (RuntimeException ignored) {
            // Service may be shutting down.
        }
    }

    /** Folder names of the current library, for the in-app folder picker. */
    public static List<String> getFolderNames() {
        FolderPlayerService service = sInstance;
        if (service == null || service.folders == null) {
            return Collections.emptyList();
        }
        List<String> names = new ArrayList<>();
        for (MusicLibrary.Folder folder : service.folders) {
            names.add(folder.name);
        }
        return names;
    }

    /** Immutable snapshot of the playback state, polled by the UI once per second. */
    public static final class Snapshot {
        public static final Snapshot IDLE = new Snapshot(false, false, false, false, false, false, null,
                null, null, null, null, 0, 0, 0, 0, 0, 0, DEFAULT_LOOP_SECONDS_FALLBACK);

        public final boolean ready;       // library scanned and at least one track found
        public final boolean playing;
        public final boolean random;
        public final boolean scanning;
        public final boolean loopActive;  // \u22125 s loop is engaged
        public final boolean customFolder; // library comes from picked files or folder tree
        public final String error;        // non-null when playback is impossible
        public final String fileName;     // e.g. "track 07.mp3"
        public final String folderName;   // e.g. "Music/2023"
        public final String folderUri;    // SAF document URI of the folder, if known
        public final String trackKey;     // stable identity: absolute path or document URI
        public final int folderIndex;
        public final int folderCount;
        public final int trackIndex;
        public final int trackCount;
        public final int positionMs;
        public final int durationMs;
        public final int loopSeconds;     // current loop window of the \u2212N s button

        Snapshot(boolean ready, boolean playing, boolean random, boolean scanning,
                 boolean loopActive, boolean customFolder, String error,
                 String fileName, String folderName, String folderUri, String trackKey,
                 int folderIndex, int folderCount, int trackIndex, int trackCount,
                 int positionMs, int durationMs, int loopSeconds) {
            this.ready = ready;
            this.playing = playing;
            this.random = random;
            this.scanning = scanning;
            this.loopActive = loopActive;
            this.customFolder = customFolder;
            this.error = error;
            this.fileName = fileName;
            this.folderName = folderName;
            this.folderUri = folderUri;
            this.trackKey = trackKey;
            this.folderIndex = folderIndex;
            this.folderCount = folderCount;
            this.trackIndex = trackIndex;
            this.trackCount = trackCount;
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.loopSeconds = loopSeconds;
        }
    }

    public static volatile Snapshot CURRENT = Snapshot.IDLE;

    private MediaPlayer player;
    private MediaSession session;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private SettingsRepository settingsRepository;

    private volatile List<MusicLibrary.Folder> folders = Collections.emptyList();
    private int folderIdx = 0;
    private int trackIdx = 0;
    private boolean playing = false;
    private boolean random = false;
    private boolean scanning = false;
    private boolean scanned = false;
    private boolean dataSourceSet = false;
    private boolean focusHeld = false;
    private boolean resumeOnFocusGain = false;
    private boolean ducked = false;
    private boolean pausedByHeadset = false;
    private boolean customFolder = false;
    private boolean loopActive = false;
    private int loopStartMs = 0;
    /** Loop window of the \u2212N s button (seconds), swipe on the button changes it. */
    private int loopSeconds = SettingsRepository.DEFAULT_LOOP_SECONDS;
    private String error = null;
    private final Random rng = new Random();

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable ticker;

    /** While the loop is engaged, keeps playback inside [loopStartMs, loopStartMs+N seconds). */
    private final Runnable loopRunnable = new Runnable() {
        @Override
        public void run() {
            if (!loopActive) {
                return;
            }
            executor.execute(() -> {
                if (loopActive && playing && dataSourceSet && player != null) {
                    try {
                        int pos = player.getCurrentPosition();
                        int windowMs = loopSeconds * 1000;
                        if (pos >= loopStartMs + windowMs || pos < loopStartMs - 500) {
                            player.seekTo(loopStartMs);
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            });
            mainHandler.postDelayed(this, 250L);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        settingsRepository = new SettingsRepository(this);
        random = settingsRepository.getPlayerRandom();
        loopSeconds = settingsRepository.getPlayerLoopSeconds();

        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        player = new MediaPlayer();
        player.setWakeMode(this, android.os.PowerManager.PARTIAL_WAKE_LOCK);
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        player.setOnCompletionListener(mp ->
                executor.execute(() -> {
                    if (playing) {
                        // The track finished on its own: forget its position so
                        // replaying it later starts from the beginning.
                        settingsRepository.setPlayerLastPositionMs(0);
                        advanceTrack(1, 0);
                    }
                }));

        session = new MediaSession(this, "VolumeScrollFolderPlayer");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
                return super.onMediaButtonEvent(mediaButtonIntent);
            }

            @Override
            public void onPlay() {
                executor.execute(() -> playOrResume());
            }

            @Override
            public void onPause() {
                executor.execute(() -> pause(false));
            }

            @Override
            public void onSkipToNext() {
                executor.execute(() -> advanceTrack(1, 0));
            }

            @Override
            public void onSkipToPrevious() {
                executor.execute(() -> advanceTrack(-1, 0));
            }

            @Override
            public void onRewind() {
                executor.execute(() -> rewind5s());
            }
        });
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setActive(true);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            AudioFocusRequest.Builder focusBuilder = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setOnAudioFocusChangeListener(this::onAudioFocusChanged)
                    .setWillPauseWhenDucked(true);
            focusRequest = focusBuilder.build();
        } else {
            focusRequest = null;
        }

        // Headphones plugged in / out. The callback fires for wired headsets,
        // USB and Bluetooth; the BECOMING_NOISY broadcast is the reliable
        // signal that the output switched back to the speaker (unplug).
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler);
        try {
            registerReceiver(becomingNoisyReceiver,
                    new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        } catch (RuntimeException ignored) {
        }

        // Saves the position every second while playing so the last track
        // (and where it was left off) survives process death.
        ticker = new Runnable() {
            @Override
            public void run() {
                if (playing && dataSourceSet) {
                    savePosition();
                    // Update every second so the notification progress bar
                    // (scrollbar) tracks playback.
                    syncState(true);
                }
                mainHandler.postDelayed(this, 1000L);
            }
        };
        mainHandler.postDelayed(ticker, 1000L);

        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        if (intent == null) {
            // Sticky restart after the system killed the process (e.g. during
            // a long pause): come back as a paused player with its
            // notification and saved track restored. Never auto-play; the
            // next Play resumes from the saved position.
            executor.execute(() -> {
                ensureLibrary();
                syncState(true);
            });
            return START_STICKY;
        }
        final String action = intent.getAction() == null
                ? ACTION_START : intent.getAction();
        executor.execute(() -> handleAction(action, intent));
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        // Persist the current selection one last time (best effort).
        try {
            if (dataSourceSet && player != null) {
                settingsRepository.setPlayerLastPositionMs(Math.max(0, player.getCurrentPosition()));
            }
        } catch (RuntimeException ignored) {
        }
        mainHandler.removeCallbacks(ticker);
        mainHandler.removeCallbacks(loopRunnable);
        loopActive = false;
        executor.shutdownNow();
        try {
            unregisterReceiver(becomingNoisyReceiver);
        } catch (RuntimeException ignored) {
        }
        if (audioManager != null) {
            if (focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            }
            audioManager.unregisterAudioDeviceCallback(deviceCallback);
        }
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        sInstance = null;
        CURRENT = Snapshot.IDLE;
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // Command handling (executed on the single worker thread)
    // ------------------------------------------------------------------

    private void handleAction(String action, Intent intent) {
        switch (action) {
            case ACTION_TOGGLE:
                if (playing) {
                    pause(false);
                } else {
                    playOrResume();
                }
                break;
            case ACTION_NEXT:
                advanceTrack(1, 0);
                break;
            case ACTION_PREV:
                advanceTrack(-1, 0);
                break;
            case ACTION_NEXT_FOLDER:
                switchFolder(1);
                break;
            case ACTION_PREV_FOLDER:
                switchFolder(-1);
                break;
            case ACTION_REWIND_5S:
                // Notification rewind: jump back by the current loop length.
                rewind5s();
                break;
            case ACTION_TOGGLE_LOOP_5S:
                toggleLoop5s();
                break;
            case ACTION_FORWARD:
                seekRelative(loopSeconds * 1000);
                break;
            case ACTION_SEEK:
                int ms = intent != null ? intent.getIntExtra(EXTRA_SEEK_MS, 0) : 0;
                seekRelative(ms);
                break;
            case ACTION_SEEK_TO:
                int target = intent != null ? intent.getIntExtra(EXTRA_SEEK_MS, 0) : 0;
                seekToAbsolute(target);
                break;
            case ACTION_TOGGLE_RANDOM:
                random = !random;
                settingsRepository.setPlayerRandom(random);
                if (intent != null
                        && intent.getBooleanExtra(EXTRA_PLAY_IF_PAUSED, false)
                        && !playing) {
                    // Notification Random pressed while paused: start playback.
                    playOrResume();
                }
                syncState(true);
                break;
            case ACTION_ADD_BOOKMARK:
                addBookmarkAtCurrentPosition();
                break;
            case ACTION_PLAY_BOOKMARK:
                playBookmark(intent);
                break;
            case ACTION_SET_LOOP_SECONDS:
                int requested = intent != null ? intent.getIntExtra(EXTRA_LOOP_SECONDS, 0) : 0;
                if (requested > 0) {
                    loopSeconds = SettingsRepository.clampLoopSeconds(requested);
                    settingsRepository.setPlayerLoopSeconds(loopSeconds);
                }
                syncState(true);
                break;
            case ACTION_STOP:
                savePosition();
                mainHandler.post(this::stopSelf);
                break;
            case ACTION_RELOAD:
                // The music source changed (system folder picker): drop the
                // cached library and playback state, then start again.
                scanned = false;
                error = null;
                if (dataSourceSet && player != null) {
                    player.reset();
                    dataSourceSet = false;
                    playing = false;
                }
                playOrResume();
                break;
            case ACTION_RESTORE_PAUSED:
                // Restores the library and the saved folder/track after boot
                // or a process restart, but never starts playback.
                ensureLibrary();
                syncState(true);
                break;
            case ACTION_START:
            default:
                playOrResume();
                break;
        }
    }

    /**
     * Scans the library — but only when playback is actually requested, never
     * just because the service started. The source is, in priority order:
     * the local folder of the file picked with the system file selector (the
     * picked file itself starts playback), the individually picked files
     * (fallback for non-local documents), the folder tree picked with the
     * system folder selector (persisted), or the default Music folders when
     * nothing was picked. After the scan the remembered folder/track is
     * restored — unless the picked file marker overrides it.
     */
    private void ensureLibrary() {
        if (scanned) {
            return;
        }
        scanning = true;
        syncState(true);
        List<Uri> pickedFiles = new ArrayList<>();
        for (String s : settingsRepository.getPlayerFileUris()) {
            try {
                pickedFiles.add(Uri.parse(s));
            } catch (RuntimeException ignored) {
            }
        }
        Uri treeUri = parseTreeUri(settingsRepository.getPlayerTreeUri());
        String folderDir = settingsRepository.getPlayerFolderDir();
        File pickedDir = folderDir == null || folderDir.isEmpty()
                ? null : new File(folderDir);
        boolean custom;
        if (pickedDir != null && pickedDir.isDirectory()) {
            try {
                folders = MusicLibrary.scanDirectory(pickedDir);
            } catch (RuntimeException e) {
                folders = Collections.emptyList();
            }
            custom = true;
            if (folders.isEmpty()) {
                error = getString(R.string.player_status_no_music_in_folder);
                scanning = false;
                scanned = true;
                customFolder = custom;
                return;
            }
            if (!applyStartFile()) {
                restoreSavedSelection();
            }
        } else if (!pickedFiles.isEmpty()) {
            try {
                folders = MusicLibrary.buildFromFiles(this, pickedFiles);
            } catch (RuntimeException e) {
                folders = Collections.emptyList();
            }
            custom = true;
            restoreSavedSelection();
        } else if (treeUri != null) {
            try {
                folders = MusicLibrary.scanTree(this, treeUri);
            } catch (RuntimeException e) {
                folders = Collections.emptyList();
            }
            custom = true;
            restoreSavedSelection();
        } else {
            folders = MusicLibrary.scan();
            custom = false;
            restoreSavedSelection();
        }
        scanning = false;
        scanned = true;
        customFolder = custom;
        if (folders.isEmpty()) {
            error = getString(custom
                    ? R.string.player_status_no_music_in_folder
                    : R.string.player_status_no_music);
        }
    }

    /**
     * Locates the file the user picked in the freshly scanned library and
     * makes it the current track (playback starts there). One-shot: the
     * marker is consumed even when the file cannot be found.
     */
    private boolean applyStartFile() {
        String start = settingsRepository.getPlayerStartFile();
        if (start == null || start.isEmpty()) {
            return false;
        }
        settingsRepository.setPlayerStartFile(null);
        File wanted = new File(start);
        for (int f = 0; f < folders.size(); f++) {
            List<MusicLibrary.Track> tracks = folders.get(f).tracks;
            for (int t = 0; t < tracks.size(); t++) {
                MusicLibrary.Track track = tracks.get(t);
                if (track.file != null
                        && track.file.getAbsolutePath().equals(wanted.getAbsolutePath())) {
                    folderIdx = f;
                    trackIdx = t;
                    // Explicitly picked: play from the beginning, not from a
                    // position remembered for this file.
                    settingsRepository.setPlayerLastPositionMs(0);
                    return true;
                }
            }
        }
        // Path-based match failed (different mount naming?): fall back to the
        // file name.
        String wantedName = wanted.getName();
        for (int f = 0; f < folders.size(); f++) {
            List<MusicLibrary.Track> tracks = folders.get(f).tracks;
            for (int t = 0; t < tracks.size(); t++) {
                if (tracks.get(t).name.equalsIgnoreCase(wantedName)) {
                    folderIdx = f;
                    trackIdx = t;
                    settingsRepository.setPlayerLastPositionMs(0);
                    return true;
                }
            }
        }
        return false;
    }

    private Uri parseTreeUri(String saved) {
        if (saved == null || saved.isEmpty()) {
            return null;
        }
        try {
            return Uri.parse(saved);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Finds the remembered folder/track in the freshly scanned library. */
    private void restoreSavedSelection() {
        String savedFolder = settingsRepository.getPlayerLastFolder();
        String savedTrack = settingsRepository.getPlayerLastTrack();
        if (savedFolder == null || savedTrack == null) {
            return;
        }
        for (int f = 0; f < folders.size(); f++) {
            if (!folders.get(f).name.equalsIgnoreCase(savedFolder)) {
                continue;
            }
            List<MusicLibrary.Track> tracks = folders.get(f).tracks;
            for (int t = 0; t < tracks.size(); t++) {
                if (tracks.get(t).name.equalsIgnoreCase(savedTrack)) {
                    folderIdx = f;
                    trackIdx = t;
                    return;
                }
            }
        }
    }

    private void playOrResume() {
        ensureLibrary();
        if (folders.isEmpty()) {
            syncState(true);
            return;
        }
        if (dataSourceSet) {
            if (!requestFocus()) {
                return;
            }
            player.start();
            playing = true;
            pausedByHeadset = false;
            resumeOnFocusGain = false;
            syncState(true);
        } else {
            doPlay(folderIdx, trackIdx, 0);
        }
    }

    /** Plays folder f / track t, skipping broken files by walking forward. */
    private void doPlay(int f, int t, int attempts) {
        ensureLibrary();
        if (folders.isEmpty()) {
            syncState(true);
            return;
        }
        int totalTracks = totalTrackCount();
        if (attempts > totalTracks) {
            error = getString(R.string.player_file_error);
            playing = false;
            syncState(true);
            return;
        }

        f = clampFolder(f);
        t = clampTrack(f, t);
        MusicLibrary.Track track = folders.get(f).tracks.get(t);
        try {
            player.reset();
            dataSourceSet = false;
            setDataSource(track);
            player.prepare();
        } catch (Exception e) {
            // Broken or unreadable file: skip to the next one.
            int[] next = nextSequential(f, t, 1);
            doPlay(next[0], next[1], attempts + 1);
            return;
        }
        dataSourceSet = true;
        folderIdx = f;
        trackIdx = t;
        error = null;
        // A new track ends any running -5s loop.
        stopLoop();
        if (!requestFocus()) {
            playing = false;
            syncState(true);
            return;
        }
        player.start();
        playing = true;
        pausedByHeadset = false;
        resumeOnFocusGain = false;
        ducked = false;

        // Remember this selection and resume where it was left off when the
        // same track is replayed (e.g. after process death or re-selection).
        boolean sameAsSaved =
                track.name.equalsIgnoreCase(settingsRepository.getPlayerLastTrack())
                && folders.get(f).name.equalsIgnoreCase(settingsRepository.getPlayerLastFolder());
        int resumeMs = sameAsSaved ? settingsRepository.getPlayerLastPositionMs() : 0;
        if (resumeMs > 0) {
            int duration = player.getDuration();
            if (duration <= 0 || resumeMs < duration - 1000) {
                player.seekTo(resumeMs);
            }
        }
        settingsRepository.setPlayerLastSelection(folders.get(f).name, track.name);
        savePosition();
        syncState(true);
    }

    /** Sets the MediaPlayer source: a plain file path or a SAF document. */
    private void setDataSource(MusicLibrary.Track track) throws Exception {
        if (track.file != null) {
            player.setDataSource(track.file.getAbsolutePath());
            return;
        }
        AssetFileDescriptor afd = getContentResolver()
                .openAssetFileDescriptor(track.uri, "r");
        if (afd == null) {
            throw new java.io.IOException("Cannot open " + track.uri);
        }
        try {
            long length = afd.getLength();
            if (length > 0) {
                player.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), length);
            } else {
                player.setDataSource(afd.getFileDescriptor());
            }
        } finally {
            afd.close();
        }
    }

    /** Persists the current playback position (used for resuming). */
    private void savePosition() {
        if (!dataSourceSet) {
            return;
        }
        try {
            settingsRepository.setPlayerLastPositionMs(Math.max(0, player.getCurrentPosition()));
        } catch (RuntimeException ignored) {
        }
    }

    /** Notification action: bookmark the current position of the current track. */
    private void addBookmarkAtCurrentPosition() {
        Snapshot snapshot = buildSnapshot();
        if (!snapshot.ready || snapshot.trackKey == null || snapshot.durationMs <= 0) {
            return;
        }
        settingsRepository.addPlayerBookmark(snapshot.trackKey, snapshot.positionMs);
        // Rewriting the notification is not strictly needed, but it keeps the
        // bookmark button in sync when the track ends right after the tap.
        syncState(true);
    }

    /**
     * Jumps to a saved bookmark: switches to the bookmarked track when needed,
     * then seeks to the saved position. A bookmark of the current track keeps
     * the current play/pause state.
     */
    private void playBookmark(Intent intent) {
        if (intent == null) {
            return;
        }
        String trackKey = intent.getStringExtra(EXTRA_TRACK_KEY);
        int positionMs = Math.max(0, intent.getIntExtra(EXTRA_SEEK_MS, 0));
        if (trackKey == null) {
            return;
        }
        ensureLibrary();
        if (folders.isEmpty()) {
            syncState(true);
            return;
        }
        for (int f = 0; f < folders.size(); f++) {
            List<MusicLibrary.Track> tracks = folders.get(f).tracks;
            for (int t = 0; t < tracks.size(); t++) {
                MusicLibrary.Track track = tracks.get(t);
                String candidate = track.file != null
                        ? track.file.getAbsolutePath() : track.uri.toString();
                if (!trackKey.equals(candidate)) {
                    continue;
                }
                if (f == folderIdx && t == trackIdx && dataSourceSet) {
                    seekToAbsolute(positionMs);
                } else {
                    doPlay(f, t, 0);
                    seekToAbsolute(positionMs);
                }
                return;
            }
        }
        // Track disappeared (library changed): drop the stale bookmark.
        settingsRepository.removePlayerBookmark(trackKey, positionMs);
        syncState(true);
    }

    /** Duration after which a track is considered "long" (ms). */
    private static final long LONG_TRACK_MS = 10 * 60 * 1000L; // 10 minutes

    /**
     * Advance to the next or previous track, respecting long-file mode when the
     * current track is longer than 10 minutes.
     *
     * In long-file mode:
     * • Next/Prev seek 10 minutes forward/backward inside the current file.
     * • At the last block + Next → play the next track.
     • At the first block + Prev → play the previous track.
     * • Folder−/Folder+ always switch real folders unchanged.
     * • Random stays a mode toggle: does not seek to a random time.
     */
    private void advanceTrack(int direction, int attempts) {
        ensureLibrary();
        if (folders.isEmpty()) {
            syncState(true);
            return;
        }
        boolean longMode = settingsRepository.getPlayerLongMode();

        if (random && direction > 0) {
            // Random mode: a random file of the current folder (folders only
            // change when the user switches them explicitly).
            jumpToRandomTrackInFolder(attempts);
            return;
        }

        if (longMode && dataSourceSet && player != null) {
            int duration = player.getDuration();
            if (duration >= LONG_TRACK_MS) {
                int pos = player.getCurrentPosition();
                int tenMinutesMs = 10 * 60 * 1000;

                if (direction > 0) {
                    // Next: seek forward 10 minutes, or advance to next track at end.
                    long seekTarget = (long) pos + tenMinutesMs;
                    if (seekTarget < duration) {
                        seekRelative(tenMinutesMs);
                    } else {
                        // Past the end: play the next track.
                        int[] next = nextSequential(folderIdx, trackIdx, direction);
                        doPlay(next[0], next[1], attempts);
                    }
                } else {
                    // Prev: seek backward 10 minutes, but not below 0.
                    // If we are in the first 10-minute block, go to previous track.
                    int seekTarget = pos - tenMinutesMs;
                    if (seekTarget > 0) {
                        seekRelative(-tenMinutesMs);
                    } else {
                        // In the first 10-minute block or at start: go to previous track.
                        int[] next = nextSequential(folderIdx, trackIdx, direction);
                        doPlay(next[0], next[1], attempts);
                    }
                }
                return;
            }
        }

        int[] next = nextSequential(folderIdx, trackIdx, direction);
        doPlay(next[0], next[1], attempts);
    }

    private void jumpToRandomTrackInFolder(int attempts) {
        List<MusicLibrary.Track> tracks = folders.get(clampFolder(folderIdx)).tracks;
        if (tracks.size() <= 1) {
            doPlay(folderIdx, trackIdx, attempts);
            return;
        }
        int target = trackIdx;
        while (target == trackIdx) {
            target = rng.nextInt(tracks.size());
        }
        doPlay(folderIdx, target, attempts);
    }

    /**
     * Folder switching works on every level and is never a dead button. From
     * a folder like "Rock/live" Folder+ goes to the next sibling subfolder of
     * "Rock"; after the last sibling it does not wrap around but climbs one
     * level: each ancestor level is searched for the next folder after the
     * branch we are coming from (e.g. "Rock/live" (last under "Rock") ->
     * the next folder beside "Rock"). Folder- is symmetric: at the first
     * folder it climbs to the previous folder at the parent level. Only at
     * the very end/start of the whole tree does it wrap to the next/previous
     * folder in the flat sorted library list. Folders are walked in order
     * (never randomized); in random mode the target folder starts at a random
     * file instead of the first.
     */
    private void switchFolder(int direction) {
        ensureLibrary();
        if (folders.isEmpty()) {
            syncState(true);
            return;
        }
        folderIdx = clampFolder(folderIdx);
        trackIdx = clampTrack(folderIdx, trackIdx);
        String currentName = folders.get(folderIdx).name;
        String parent = parentPrefix(currentName);

        // 1) Adjacent sibling at the current level: the usual Folder+/Folder-
        // step, without wrapping at the edges.
        List<Integer> level = folderIndicesAtLevel(parent);
        int pos = level.indexOf(folderIdx);
        if (pos >= 0) {
            int nextPos = pos + direction;
            if (nextPos >= 0 && nextPos < level.size()) {
                playFolder(level.get(nextPos));
                return;
            }
        }

        // 2) At the last/first folder of a level: climb the tree. At each
        // ancestor level the position of the branch we are coming from decides
        // the next folder; climbing stops as soon as no ancestor has one in
        // this direction. Name comparison also works when an intermediate
        // folder holds no audio files and therefore has no entry of its own.
        String branch = currentName;
        while (!parent.isEmpty()) {
            branch = parent;
            parent = parentPrefix(parent);
            level = folderIndicesAtLevel(parent);
            if (level.isEmpty()) {
                continue;
            }
            int next = nextBranchAtLevel(level, branch, direction);
            if (next >= 0) {
                playFolder(next);
                return;
            }
        }

        // 3) End/start of the whole tree: wrap to the next/previous folder in
        // the flat sorted list so the button never dies.
        if (folders.size() <= 1) {
            // Single-folder library: nowhere to switch.
            syncState(true);
            return;
        }
        playFolder((folderIdx + direction + folders.size()) % folders.size());
    }

    /** Plays folder f from its first track (a random one in random mode). */
    private void playFolder(int f) {
        int startTrack = random ? randomTrackIndex(f) : 0;
        doPlay(f, startTrack, 0);
    }

    /**
     * The folder of {@code level} that comes next ({@code direction > 0}) or
     * previous after {@code branch}, or -1 when the level has no folder in
     * that direction (no wrapping here; switchFolder handles the final wrap).
     * The branch itself needs no entry: names are compared, so "Rock" is
     * found even when only "Rock/live" exists in the library.
     */
    private int nextBranchAtLevel(List<Integer> level, String branch, int direction) {
        if (level.isEmpty()) {
            return -1;
        }
        int previous = -1;
        for (int i = 0; i < level.size(); i++) {
            String name = folders.get(level.get(i)).name;
            int cmp = name.compareToIgnoreCase(branch);
            if (direction > 0) {
                if (cmp > 0) {
                    return level.get(i);
                }
            } else if (cmp < 0) {
                previous = level.get(i);
            }
        }
        return direction > 0 ? -1 : previous;
    }

    /** A random track index of the given folder. */
    private int randomTrackIndex(int folder) {
        int size = folders.get(clampFolder(folder)).tracks.size();
        if (size <= 0) {
            return 0;
        }
        return rng.nextInt(size);
    }

    /** Indices of folders whose display name sits directly under "parent" ("" = top level). */
    private List<Integer> folderIndicesAtLevel(String parent) {
        List<Integer> result = new ArrayList<>();
        for (int i = 0; i < folders.size(); i++) {
            if (parentPrefix(folders.get(i).name).equals(parent)) {
                result.add(i);
            }
        }
        return result;
    }

    /** Parent prefix of a folder display name: "Rock/live" -> "Rock", "Rock" -> "". */
    private static String parentPrefix(String folderName) {
        if (folderName == null) {
            return "";
        }
        int slash = folderName.lastIndexOf('/');
        return slash < 0 ? "" : folderName.substring(0, slash);
    }

    private void rewind5s() {
        if (!dataSourceSet) {
            return;
        }
        int position = player.getCurrentPosition();
        player.seekTo(Math.max(0, position - loopSeconds * 1000));
        savePosition();
        syncState(false);
    }

    /** Relative seek (positive = forward), used by the swipe-to-seek gesture. */
    private void seekRelative(int ms) {
        if (!dataSourceSet || ms == 0) {
            return;
        }
        try {
            int position = player.getCurrentPosition();
            int target = Math.max(0, Math.min(position + ms,
                    Math.max(0, player.getDuration() - 250)));
            player.seekTo(target);
            savePosition();
            syncState(false);
        } catch (RuntimeException ignored) {
        }
    }

    /** Absolute seek in ms, used by the seekbar (works while paused too). */
    private void seekToAbsolute(int ms) {
        if (!dataSourceSet) {
            return;
        }
        try {
            int duration = player.getDuration();
            int target = Math.max(0, Math.min(ms,
                    Math.max(0, duration - 250)));
            player.seekTo(target);
            savePosition();
            syncState(true);
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * The \u2212N s button behavior: press once to loop the previous N seconds
     * (the segment keeps repeating), press again to release the loop.
     */
    private void toggleLoop5s() {
        if (!dataSourceSet) {
            return;
        }
        if (loopActive) {
            stopLoop();
        } else {
            try {
                loopStartMs = Math.max(0, player.getCurrentPosition() - loopSeconds * 1000);
            } catch (RuntimeException e) {
                loopStartMs = 0;
            }
            loopActive = true;
            mainHandler.postDelayed(loopRunnable, 250L);
        }
        savePosition();
        syncState(true);
    }

    private void stopLoop() {
        loopActive = false;
        mainHandler.removeCallbacks(loopRunnable);
    }

    private void pause(boolean byHeadset) {
        if (dataSourceSet && playing) {
            savePosition();
            player.pause();
            playing = false;
        }
        if (byHeadset) {
            pausedByHeadset = true;
        }
        syncState(true);
    }

    // ------------------------------------------------------------------
    // Audio focus
    // ------------------------------------------------------------------

    private boolean requestFocus() {
        if (focusHeld) {
            return true;
        }
        int result = audioManager.requestAudioFocus(focusRequest);
        focusHeld = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        return focusHeld;
    }

    private void onAudioFocusChanged(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                executor.execute(() -> {
                    pause(false);
                    resumeOnFocusGain = false;
                });
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                executor.execute(() -> {
                    boolean wasPlaying = playing;
                    pause(false);
                    resumeOnFocusGain = wasPlaying;
                });
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                executor.execute(() -> {
                    if (dataSourceSet) {
                        player.setVolume(0.2f, 0.2f);
                        ducked = true;
                    }
                });
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                executor.execute(() -> {
                    if (ducked) {
                        player.setVolume(1f, 1f);
                        ducked = false;
                    } else if (resumeOnFocusGain && !playing) {
                        resumeOnFocusGain = false;
                        playOrResume();
                    }
                });
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------
    // Headphones plug / unplug
    // ------------------------------------------------------------------

    private final AudioDeviceCallbackAdapter deviceCallback = new AudioDeviceCallbackAdapter() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
            if (containsHeadset(addedDevices)) {
                executor.execute(() -> {
                    if (pausedByHeadset) {
                        pausedByHeadset = false;
                        playOrResume();
                    }
                });
            }
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
            if (containsHeadset(removedDevices)) {
                executor.execute(() -> {
                    if (playing) {
                        pause(true);
                    }
                });
            }
        }
    };

    /** Pauses when the output falls back to the speaker (wired unplug, BT off). */
    private final BroadcastReceiver becomingNoisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                executor.execute(() -> {
                    if (playing) {
                        pause(true);
                    }
                });
            }
        }
    };

    private static boolean containsHeadset(AudioDeviceInfo[] devices) {
        if (devices == null) {
            return false;
        }
        for (AudioDeviceInfo device : devices) {
            if (device == null) {
                continue;
            }
            int type = device.getType();
            if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    || type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    || type == AudioDeviceInfo.TYPE_USB_HEADSET) {
                return true;
            }
        }
        return false;
    }

    private static class AudioDeviceCallbackAdapter extends android.media.AudioDeviceCallback {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
        }
    }

    // ------------------------------------------------------------------
    // State / notification / media session
    // ------------------------------------------------------------------

    /** Publishes the current state to the UI snapshot, media session and (optionally) notification. */
    private void syncState(boolean updateNotification) {
        Snapshot snapshot = buildSnapshot();
        CURRENT = snapshot;
        updateSession(snapshot);
        if (updateNotification) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification(snapshot));
            }
        }
    }

    private Snapshot buildSnapshot() {
        boolean ready = scanned && !folders.isEmpty();
        String fileName = null;
        String folderName = null;
        String folderUri = null;
        String trackKey = null;
        int folderCount = folders.size();
        int trackCount = 0;
        int positionMs = 0;
        int durationMs = 0;

        if (ready) {
            folderIdx = clampFolder(folderIdx);
            trackIdx = clampTrack(folderIdx, trackIdx);
            MusicLibrary.Track current = folders.get(folderIdx).tracks.get(trackIdx);
            fileName = current.name;
            folderName = folders.get(folderIdx).name;
            folderUri = folders.get(folderIdx).documentUri;
            trackKey = current.file != null
                    ? current.file.getAbsolutePath() : current.uri.toString();
            trackCount = folders.get(folderIdx).tracks.size();
        }
        if (dataSourceSet && player != null) {
            try {
                positionMs = Math.max(0, player.getCurrentPosition());
                durationMs = Math.max(0, player.getDuration());
            } catch (RuntimeException ignored) {
            }
        }
        return new Snapshot(ready, playing, random, scanning, loopActive, customFolder, error,
                fileName, folderName, folderUri, trackKey,
                folderIdx, folderCount, trackIdx, trackCount,
                positionMs, durationMs, loopSeconds);
    }

    private void updateSession(Snapshot snapshot) {
        if (session == null) {
            return;
        }
        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_REWIND;
        PlaybackState playbackState = new PlaybackState.Builder()
                .setActions(actions)
                .setState(snapshot.playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        snapshot.positionMs, snapshot.playing ? 1f : 0f)
                .build();
        session.setPlaybackState(playbackState);

        android.media.MediaMetadata.Builder metadata = new android.media.MediaMetadata.Builder();
        if (snapshot.fileName != null) {
            metadata.putString(android.media.MediaMetadata.METADATA_KEY_TITLE, snapshot.fileName);
        }
        if (snapshot.folderName != null) {
            metadata.putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, snapshot.folderName);
            metadata.putString(android.media.MediaMetadata.METADATA_KEY_ALBUM,
                    (snapshot.trackIndex + 1) + "/" + snapshot.trackCount);
        }
        metadata.putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, snapshot.durationMs);
        session.setMetadata(metadata.build());
    }

    private Notification buildNotification(Snapshot snapshot) {
        String title = snapshot.ready && snapshot.fileName != null
                ? snapshot.fileName : getString(R.string.app_name);
        String text;
        if (snapshot.scanning) {
            text = getString(R.string.player_status_scanning);
        } else if (snapshot.error != null) {
            text = snapshot.error;
        } else if (snapshot.ready) {
            text = snapshot.folderName + " \u00B7 " + (snapshot.trackIndex + 1) + "/" + snapshot.trackCount;
        } else {
            text = getString(R.string.player_status_idle);
        }

        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(EXTRA_OPEN_PLAYER, true);
        // Distinct request code: the steps notification uses another one.
        PendingIntent contentIntent = PendingIntent.getActivity(
                this, 11, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // Both notification states are custom: Android does not allow a
        // different set of standard action buttons in the collapsed and
        // expanded views.
        RemoteViews compact = new RemoteViews(getPackageName(),
                R.layout.notif_player_compact);
        compact.setTextViewText(R.id.notif_title, title);
        compact.setTextViewText(R.id.notif_text, text);
        compact.setOnClickPendingIntent(R.id.notif_root, contentIntent);
        compact.setOnClickPendingIntent(R.id.notif_btn_folder_prev,
                commandIntent(ACTION_PREV_FOLDER, 0));
        PendingIntent randomIntent = randomCommandIntent();
        compact.setOnClickPendingIntent(R.id.notif_btn_random, randomIntent);
        compact.setOnClickPendingIntent(R.id.notif_btn_random_active, randomIntent);
        compact.setViewVisibility(R.id.notif_btn_random,
                snapshot.random ? android.view.View.GONE : android.view.View.VISIBLE);
        compact.setViewVisibility(R.id.notif_btn_random_active,
                snapshot.random ? android.view.View.VISIBLE : android.view.View.GONE);
        compact.setOnClickPendingIntent(R.id.notif_btn_folder_next,
                commandIntent(ACTION_NEXT_FOLDER, 5));

        // Expanded view: custom layout with a progress bar (scrollbar) and
        // the five transport buttons.
        RemoteViews views = new RemoteViews(getPackageName(), R.layout.notif_player);
        views.setTextViewText(R.id.notif_title, title);
        views.setTextViewText(R.id.notif_text, text);
        views.setOnClickPendingIntent(R.id.notif_root, contentIntent);
        boolean showProgress = snapshot.ready && snapshot.durationMs > 0;
        views.setViewVisibility(R.id.notif_progress,
                showProgress ? android.view.View.VISIBLE : android.view.View.GONE);
        if (showProgress) {
            views.setProgressBar(R.id.notif_progress, snapshot.durationMs,
                    Math.min(snapshot.positionMs, snapshot.durationMs), false);
        }
        views.setOnClickPendingIntent(R.id.notif_btn_folder_prev,
                commandIntent(ACTION_PREV_FOLDER, 0));
        views.setOnClickPendingIntent(R.id.notif_btn_prev,
                commandIntent(ACTION_PREV, 2));
        views.setOnClickPendingIntent(R.id.notif_btn_play_pause,
                commandIntent(ACTION_TOGGLE, 3));
        views.setOnClickPendingIntent(R.id.notif_btn_next,
                commandIntent(ACTION_NEXT, 4));
        views.setOnClickPendingIntent(R.id.notif_btn_folder_next,
                commandIntent(ACTION_NEXT_FOLDER, 5));
        views.setImageViewResource(R.id.notif_btn_play_pause,
                snapshot.playing ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play);
        views.setContentDescription(R.id.notif_btn_play_pause,
                getString(snapshot.playing ? R.string.player_btn_pause
                        : R.string.player_btn_play));

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_qs_tile)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(contentIntent)
                // Always ongoing: swiping the paused notification away used to
                // demote (and eventually stop) the service after a long pause.
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCustomContentView(compact)
                .setCustomBigContentView(views)
                // Keep the player below the step notification: the ranking
                // comparator checks notification priority before update time.
                .setPriority(Notification.PRIORITY_LOW)
                .build();
    }

    private PendingIntent commandIntent(String action, int requestCode) {
        Intent intent = new Intent(this, FolderPlayerService.class).setAction(action);
        return PendingIntent.getService(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Notification Random: toggles random and starts playback when paused. */
    private PendingIntent randomCommandIntent() {
        Intent intent = new Intent(this, FolderPlayerService.class)
                .setAction(ACTION_TOGGLE_RANDOM)
                .putExtra(EXTRA_PLAY_IF_PAUSED, true);
        return PendingIntent.getService(this, 6, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void startAsForeground() {
        Notification notification = buildNotification(buildSnapshot());
        startForeground(NOTIFICATION_ID, notification);
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, getString(R.string.notif_channel_player), NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }

    // ------------------------------------------------------------------
    // Index helpers
    // ------------------------------------------------------------------

    private int totalTrackCount() {
        int total = 0;
        for (MusicLibrary.Folder folder : folders) {
            total += folder.tracks.size();
        }
        return total;
    }

    private int clampFolder(int f) {
        if (folders.isEmpty()) {
            return 0;
        }
        return Math.max(0, Math.min(f, folders.size() - 1));
    }

    private int clampTrack(int f, int t) {
        if (folders.isEmpty()) {
            return 0;
        }
        int size = folders.get(clampFolder(f)).tracks.size();
        if (size == 0) {
            return 0;
        }
        return Math.max(0, Math.min(t, size - 1));
    }

    /** Sequential next/prev across folder borders, wrapping around the library. */
    private int[] nextSequential(int f, int t, int direction) {
        if (folders.isEmpty()) {
            return new int[]{0, 0};
        }
        int folder = f;
        int track = t + direction;
        if (direction > 0) {
            while (folder < folders.size() && track >= folders.get(folder).tracks.size()) {
                folder++;
                track = 0;
            }
            if (folder >= folders.size()) {
                folder = 0;
                track = 0;
            }
        } else {
            while (folder >= 0 && track < 0) {
                folder--;
                track = folder >= 0 ? folders.get(folder).tracks.size() - 1 : -1;
            }
            if (folder < 0) {
                folder = folders.size() - 1;
                track = folders.get(folder).tracks.size() - 1;
            }
        }
        return new int[]{folder, Math.max(0, track)};
    }
}
