package com.sureshkumar.PrintDemo.services;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import com.sureshkumar.PrintDemo.R;
import com.sureshkumar.PrintDemo.ui.activities.MyActivity;

import java.util.List;

/**
 * Foreground Service keeping the background print spooler alive while the user
 * continues using PrinterOne or switches to other apps.
 */
public class PrintSpoolerService extends Service implements PrintJobManager.QueueListener {

    private static final String CHANNEL_ID = "printerone_spooler_channel";
    private static final int NOTIFICATION_ID_PROGRESS = 1001;
    private static final int NOTIFICATION_ID_RESULT = 1002;

    private NotificationManager notificationManager;
    private boolean isForeground = false;

    @Override
    public void onCreate() {
        super.onCreate();
        notificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        createNotificationChannel();
        PrintJobManager.getInstance().addListener(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        PrintJob active = PrintJobManager.getInstance().getActiveJob();
        int pending = PrintJobManager.getInstance().getPendingCount();
        if (pending <= 0) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification notif = buildProgressNotification(active, pending);
        startForegroundSafe(notif);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        PrintJobManager.getInstance().removeListener(this);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onQueueUpdated(List<PrintJob> jobs, PrintJob activeJob, int pendingCount) {
        if (pendingCount <= 0) {
            if (isForeground) {
                stopForeground(true);
                isForeground = false;
            }
            stopSelf();
            return;
        }
        Notification notif = buildProgressNotification(activeJob, pendingCount);
        if (!isForeground) {
            startForegroundSafe(notif);
        } else if (notificationManager != null) {
            try {
                notificationManager.notify(NOTIFICATION_ID_PROGRESS, notif);
            } catch (Exception ignored) {}
        }
    }

    @Override
    public void onJobFinished(PrintJob job) {
        if (notificationManager == null || job == null) return;
        if (job.status == PrintJob.STATUS_COMPLETED || job.status == PrintJob.STATUS_FAILED) {
            try {
                String title = (job.status == PrintJob.STATUS_COMPLETED)
                        ? "In hoàn tất: " + job.title
                        : "In thất bại: " + job.title;
                String body = job.statusMessage;
                Notification.Builder builder = createBuilder()
                        .setSmallIcon(R.drawable.ic_launcher)
                        .setContentTitle(title)
                        .setContentText(body)
                        .setAutoCancel(true)
                        .setContentIntent(createOpenAppIntent());
                notificationManager.notify(NOTIFICATION_ID_RESULT, builder.build());
            } catch (Exception ignored) {}
        }
    }

    private void startForegroundSafe(Notification notif) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID_PROGRESS, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID_PROGRESS, notif);
            }
            isForeground = true;
        } catch (Exception ignored) {
            isForeground = false;
        }
    }

    private Notification buildProgressNotification(PrintJob activeJob, int pendingCount) {
        String title = (activeJob != null)
                ? ("Đang in: " + activeJob.title)
                : "Đang xử lý hàng đợi in...";
        if (pendingCount > 1) {
            title += " (+" + (pendingCount - 1) + " chờ)";
        }
        String text = (activeJob != null && activeJob.statusMessage != null)
                ? activeJob.statusMessage
                : "Đang đẩy dữ liệu trong nền...";
        int progress = (activeJob != null) ? activeJob.progress : 0;

        Notification.Builder builder = createBuilder()
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, progress, progress <= 0)
                .setContentIntent(createOpenAppIntent());

        return builder.build();
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder createBuilder() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return new Notification.Builder(this, CHANNEL_ID);
        }
        return new Notification.Builder(this);
    }

    private PendingIntent createOpenAppIntent() {
        Intent openIntent = new Intent(this, MyActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(this, 0, openIntent, flags);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && notificationManager != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Hàng đợi in nền PrinterOne",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Hiển thị tiến độ xử lý và gửi lệnh in trong nền");
            notificationManager.createNotificationChannel(channel);
        }
    }
}
