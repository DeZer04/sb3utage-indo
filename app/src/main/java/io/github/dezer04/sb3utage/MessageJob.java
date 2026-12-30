package io.github.dezer04.sb3utage;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Looks for new messages (AppMessages) while the app is closed, a few times a day when Android has a moment for it, and says so in
 * a notification. Android's own scheduler, no push service: on some phones it comes late, or not before the app is opened. Nothing
 * runs without a notification to give, and never during the game: a look that was due then is made up for once it is left.
 */
public final class MessageJob extends JobService {
    private static final String TAG = "Basara", CHANNEL = "messages";
    private static final int JOB = 4101, JOB_AFTER_GAME = 4102, NOTIFICATION = 4101;
    /** Between two looks: each phone has its own time in between, so they don't all come at once. */
    private static final long HOUR = 60 * 60 * 1000L, LEAST = 5 * HOUR, SPREAD = 2 * HOUR;
    private static final long AFTER_GAME_MS = 20_000;

    // --- when --------------------------------------------------------------------------------------------

    /** The switch is on, and Android lets the notifications through. */
    static boolean wanted(Context context) {
        if (!AppMessages.prefs(context).getBoolean("notify", true)) return false;
        final NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null || !nm.areNotificationsEnabled()) return false;
        final NotificationChannel channel = nm.getNotificationChannel(CHANNEL);
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    /** Has the looks run while they are wanted, and only then. A schedule that is there keeps its time. */
    static void schedule(Context context) {
        final JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs == null) return;
        try {
            if (!wanted(context)) {
                jobs.cancel(JOB);
                jobs.cancel(JOB_AFTER_GAME);
            } else if (jobs.getPendingJob(JOB) == null) {
                jobs.schedule(job(context, JOB).setPeriodic(LEAST + (long) (new Random().nextDouble() * SPREAD))
                        .setRequiresBatteryNotLow(true).setPersisted(true).build());
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "messages: no schedule", e);  // a phone's own scheduler refuses: they come when the app is opened
        }
    }

    private static JobInfo.Builder job(Context context, int id) {
        return new JobInfo.Builder(id, new ComponentName(context, MessageJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setEstimatedNetworkBytes(8 << 10, 2 << 10);
    }

    /** A look that came during the game waits in this file: the game is another process. */
    private static File due(Context context) { return new File(context.getFilesDir(), "messages/due"); }

    /** The game isn't on the screen any more (GameActivity.onStop, in its process). */
    static void gameLeft(Context context) {
        if (!due(context).isFile()) return;
        final JobScheduler jobs = context.getSystemService(JobScheduler.class);
        try {
            if (jobs != null) jobs.schedule(job(context, JOB_AFTER_GAME).setMinimumLatency(AFTER_GAME_MS).build());
        } catch (RuntimeException e) {
            Log.w(TAG, "messages: no schedule", e);
        }
    }

    /** The game is on the screen; paused behind another app it isn't. */
    private static boolean gameInFront(Context context) {
        final ActivityManager am = context.getSystemService(ActivityManager.class);
        final List<ActivityManager.RunningAppProcessInfo> all = am == null ? null : am.getRunningAppProcesses();
        if (all == null) return false;
        for (ActivityManager.RunningAppProcessInfo p : all) {
            if ((context.getPackageName() + ":game").equals(p.processName)
                    && p.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return true;
        }
        return false;
    }

    // --- a look ------------------------------------------------------------------------------------------

    @Override
    public boolean onStartJob(JobParameters params) {
        if (!wanted(this)) {
            schedule(this);  // ends them
            return false;
        }
        if (gameInFront(this)) {
            later(this);
            return false;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                AppMessages.fetch(this);
            } catch (RuntimeException e) {
                Log.w(TAG, "messages", e);
            }
            main.post(() -> {
                try {
                    if (gameInFront(this)) {
                        later(this);
                    } else {
                        //noinspection ResultOfMethodCallIgnored
                        due(this).delete();
                        if (!MessageCenter.open()) tell(this);  // the app is on the screen: its bell says it
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "messages", e);
                }
                jobFinished(params, false);
            });
        }, "messages").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;  // the next look does it
    }

    /** The game is on the screen: once it is left (gameLeft). */
    private static void later(Context context) {
        try {
            final File due = due(context);
            //noinspection ResultOfMethodCallIgnored
            due.getParentFile().mkdirs();
            //noinspection ResultOfMethodCallIgnored
            due.createNewFile();
        } catch (IOException e) {
            Log.w(TAG, "messages", e);
        }
    }

    // --- the notification --------------------------------------------------------------------------------

    /** One notification for what the player doesn't know of yet; one that shows a message that was taken back goes. */
    private static void tell(Context context) {
        Tr.init(context);
        final NotificationManager nm = context.getSystemService(NotificationManager.class);
        final List<MessageList.Message> list = AppMessages.list(context);
        final Set<String> told = AppMessages.ids(context, "told");
        MessageList.Message first = null;
        int more = -1;
        for (MessageList.Message m : list) {
            if (told.contains(m.id) || AppMessages.isRead(context, m.id)) continue;
            ++more;
            if (first == null || m.important && !first.important) first = m;
        }
        if (first == null) {
            clearOld(nm, list);
            return;
        }
        if (nm.getNotificationChannel(CHANNEL) == null) {
            final NotificationChannel channel = new NotificationChannel(CHANNEL, Tr.t("Messages from the admins"), NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription(Tr.t("News about SB3Utage: updates, the server, new characters."));
            nm.createNotificationChannel(channel);
        }
        final Intent open = new Intent(context, MessageActivity.class).putExtra(MessageActivity.EXTRA_ID, first.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        nm.notify(first.id, NOTIFICATION, new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_message)
                .setColor(0xFF9E1B22)
                .setContentTitle(first.title)
                .setContentText(first.text.replaceAll("\\s+", " "))
                .setStyle(new Notification.BigTextStyle().bigText(first.text))
                .setSubText(more == 0 ? null : more == 1 ? Tr.t("and 1 more message") : String.format(Tr.t("and %d more messages"), more))
                .setWhen(first.time)
                .setShowWhen(true)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setContentIntent(PendingIntent.getActivity(context, NOTIFICATION, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .build());
        known(context, list);
        for (StatusBarNotification old : nm.getActiveNotifications()) {  // the new one is the only one
            if (old.getId() == NOTIFICATION && !first.id.equals(old.getTag())) nm.cancel(old.getTag(), NOTIFICATION);
        }
    }

    private static void clearOld(NotificationManager nm, List<MessageList.Message> list) {
        for (StatusBarNotification old : nm.getActiveNotifications()) {
            boolean there = old.getId() != NOTIFICATION;
            for (MessageList.Message m : list) there |= m.id.equals(old.getTag());
            if (!there) nm.cancel(old.getTag(), NOTIFICATION);
        }
    }

    /** The player knows of all of these now: no notification for them any more. */
    static void known(Context context, List<MessageList.Message> list) {
        final String[] ids = new String[list.size()];
        for (int i = 0; i < ids.length; ++i) ids[i] = list.get(i).id;
        AppMessages.add(context, "told", ids);
    }

    /** The app is open: its bell has them, so the notification goes. */
    static void seenInApp(Context context, List<MessageList.Message> list) {
        known(context, list);
        final NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        try {
            for (StatusBarNotification old : nm.getActiveNotifications()) if (old.getId() == NOTIFICATION) nm.cancel(old.getTag(), NOTIFICATION);
        } catch (RuntimeException e) {
            Log.w(TAG, "messages", e);
        }
    }
}
