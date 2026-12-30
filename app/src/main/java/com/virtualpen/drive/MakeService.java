package com.virtualpen.drive;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.PowerManager;

/** Keeps the process and CPU alive while a bootable drive is being written. */
public class MakeService extends Service {
    static volatile boolean running;
    static volatile String status = "";
    static volatile Root.Result result;
    static volatile String output = "";
    /** Kernel name of the pen drive being written, or null when building an image. */
    static volatile String disk;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("make", "Bootable drive", NotificationManager.IMPORTANCE_LOW));
        startForeground(2, new Notification.Builder(this, "make").setSmallIcon(R.drawable.ic_fg)
                .setContentTitle("Making bootable drive").setContentText("Keep the app open until it finishes").build());
        if (intent == null || running) { if (!running) stopSelf(); return START_NOT_STICKY; }
        running = true;
        result = null;
        status = "Starting";
        final String iso = intent.getStringExtra("iso");
        output = intent.getStringExtra("img");
        disk = intent.getStringExtra("disk");
        final String target = disk;
        final PowerManager.WakeLock wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vpd:make");
        wake.acquire();
        new Thread(new Runnable() {
            public void run() {
                Root.Result r;
                try {
                    Root.Result s = Root.run("stat -c %s " + Root.quote(iso));
                    if (!s.ok()) throw new Exception("ISO file not found");
                    long bytes;
                    if (target == null) bytes = Maker.gigabytesFor(Long.parseLong(s.out)) * 1024L * 1024 * 1024;
                    else {
                        Root.Result size = Root.run("cat /sys/block/" + target + "/size");
                        if (!size.ok()) throw new Exception("Pen drive not found. Plug it in again.");
                        bytes = Long.parseLong(size.out.trim()) * 512;
                    }
                    String mbr = Maker.writeMbr(getFilesDir(), bytes).getPath();
                    r = Root.run(Maker.script(iso, output, bytes, mbr, getApplicationInfo().nativeLibraryDir, target), new Root.Lines() {
                        public void line(String l) { if (l.startsWith(Maker.MARK)) status = l.substring(2); }
                    });
                } catch (Exception e) {
                    r = new Root.Result(-1, String.valueOf(e.getMessage()));
                }
                result = r;
                running = false;
                wake.release();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        }).start();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
