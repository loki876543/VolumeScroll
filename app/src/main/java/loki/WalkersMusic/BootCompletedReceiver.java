package loki.WalkersMusic;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.List;

/** Restarts the step counter and the paused folder player after a reboot. */
public class BootCompletedReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        if (StepStatsStore.hasPedometer(context)) {
            startForegroundService(context, new Intent(context, StepCounterService.class));
        }
        if (hasSavedPlayer(context)) {
            // Come back paused with the saved folder/track and notification;
            // playback only starts when the user presses Play.
            Intent player = new Intent(context, FolderPlayerService.class)
                    .setAction(FolderPlayerService.ACTION_RESTORE_PAUSED);
            startForegroundService(context, player);
        }
    }

    private static void startForegroundService(Context context, Intent intent) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    /** True when the folder player has been configured/used before the reboot. */
    private static boolean hasSavedPlayer(Context context) {
        SettingsRepository settings = new SettingsRepository(context);
        String folder = settings.getPlayerLastFolder();
        String track = settings.getPlayerLastTrack();
        if ((folder != null && !folder.isEmpty()) || (track != null && !track.isEmpty())) {
            return true;
        }
        String tree = settings.getPlayerTreeUri();
        if (tree != null && !tree.isEmpty()) {
            return true;
        }
        String dir = settings.getPlayerFolderDir();
        if (dir != null && !dir.isEmpty()) {
            return true;
        }
        List<String> files = settings.getPlayerFileUris();
        return files != null && !files.isEmpty();
    }
}
