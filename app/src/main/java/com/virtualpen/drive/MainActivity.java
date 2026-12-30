package com.virtualpen.drive;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.List;

public class MainActivity extends Activity {
    private static final int INK = 0xFF111827, MUTED = 0xFF6B7280, CARD = 0xFFFFFFFF, LINE = 0xFFE5E7EB,
            BLUE = 0xFF2563EB, SOFT = 0xFFEAF1FF, GREEN = 0xFF15803D, RED = 0xFFDC2626, REDSOFT = 0xFFFEECEC;
    private SharedPreferences prefs;
    private LinearLayout bootPage, penPage, netPage, statusBox;
    private Button bootTab, penTab, netTab, netButton;
    private TextView usbStatus, bootIso, penIso, driveText, penDisk, bootStatus, penStatus, netStatus, netInfo;
    private ProgressBar bootBar, penBar;
    private String disk, diskLabel;
    private boolean busy, watching;

    interface Job { Root.Result run(); }
    interface Done { void done(Root.Result r); }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("app", MODE_PRIVATE);
        if (!prefs.contains("password")) prefs.edit().putString("password", String.valueOf(100000 + new SecureRandom().nextInt(900000))).apply();

        ScrollView scroll = new ScrollView(this);
        final LinearLayout root = column();
        scroll.addView(root);
        // Android 15+ draws apps edge to edge, so pad around the system bars.
        scroll.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return insets;
            }
        });
        root.setPadding(dp(16), dp(16), dp(16), dp(24));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        header.addView(icon, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout titles = column();
        titles.setPadding(dp(14), 0, 0, 0);
        titles.addView(text("Virtual Pen Drive", 22, INK, true));
        titles.addView(text("Windows setup from your phone", 13, MUTED, false));
        header.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(header);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setBackground(round(LINE));
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        bootTab = button("Phone Boot", CARD, BLUE, new View.OnClickListener() { public void onClick(View v) { show(0); } });
        penTab = button("Pen Drive", LINE, MUTED, new View.OnClickListener() { public void onClick(View v) { show(1); } });
        netTab = button("Network", LINE, MUTED, new View.OnClickListener() { public void onClick(View v) { show(2); } });
        for (Button b : new Button[]{bootTab, penTab, netTab}) {
            b.setTextSize(14);
            b.setPadding(0, 0, 0, 0);
            tabs.addView(b, new LinearLayout.LayoutParams(0, dp(42), 1));
        }
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2);
        tp.topMargin = dp(18);
        root.addView(tabs, tp);

        statusBox = column();
        LinearLayout status = card(statusBox, null);
        usbStatus = text("Checking root…", 15, MUTED, true);
        usbStatus.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { refreshUsb(); } });
        status.addView(usbStatus);
        root.addView(statusBox);

        buildBoot();
        buildPen();
        buildNet();
        updateSelected();
        root.addView(bootPage);
        root.addView(penPage);
        root.addView(netPage);
        setContentView(scroll);
        show(0);

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUsb();
        refreshNet();
        watchMake();
    }

    private TextView isoCard(LinearLayout page) {
        LinearLayout c = card(page, "1. Windows ISO");
        TextView name = text("", 14, MUTED, false);
        c.addView(name);
        add(c, button("Select Windows ISO", BLUE, Color.WHITE, new View.OnClickListener() { public void onClick(View v) { browse(); } }));
        add(c, button("Check ISO (SHA-256)", SOFT, BLUE, new View.OnClickListener() { public void onClick(View v) { checkIso(); } }));
        return name;
    }

    private ProgressBar bar(LinearLayout c) {
        ProgressBar b = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        b.setIndeterminate(true);
        b.setVisibility(View.GONE);
        add(c, b);
        return b;
    }

    private void buildBoot() {
        bootPage = column();
        bootIso = isoCard(bootPage);

        LinearLayout c = card(bootPage, "2. Make bootable drive");
        c.addView(text("Builds a UEFI-bootable Windows drive inside your phone.", 14, MUTED, false));
        add(c, button("Make bootable drive", BLUE, Color.WHITE, new View.OnClickListener() { public void onClick(View v) { makeBootable(); } }));
        bootBar = bar(c);
        bootStatus = text("", 14, INK, false);
        c.addView(bootStatus);

        c = card(bootPage, "3. Connect and boot");
        driveText = text("", 14, INK, false);
        c.addView(driveText);
        add(c, row(button("Connect", BLUE, Color.WHITE, new View.OnClickListener() { public void onClick(View v) { connect(); } }),
                button("Eject", REDSOFT, RED, new View.OnClickListener() { public void onClick(View v) { eject(); } }), 2));
        add(c, button("My drives (view / delete)", SOFT, BLUE, new View.OnClickListener() { public void onClick(View v) { myDrives(); } }));
    }

    private void buildPen() {
        penPage = column();
        penIso = isoCard(penPage);

        LinearLayout c = card(penPage, "2. Pen drive");
        c.addView(text("Plug a pen drive or card reader (8 GB or larger) into the phone with an OTG adapter.", 14, MUTED, false));
        penDisk = text("No pen drive selected", 15, INK, true);
        add(c, penDisk);
        add(c, button("Select pen drive", SOFT, BLUE, new View.OnClickListener() { public void onClick(View v) { choosePen(); } }));

        c = card(penPage, "3. Make it bootable");
        c.addView(text("Erases the pen drive and writes a UEFI-bootable Windows setup.", 14, MUTED, false));
        add(c, button("Make pen drive bootable", BLUE, Color.WHITE, new View.OnClickListener() { public void onClick(View v) { makePen(); } }));
        penBar = bar(c);
        penStatus = text("", 14, INK, false);
        c.addView(penStatus);
    }

    private void choosePen() {
        if (MakeService.running) { toast("Already working…"); return; }
        final Object[] found = new Object[1];
        work(new Job() {
            public Root.Result run() { found[0] = Usb.penDrives(); return new Root.Result(0, ""); }
        }, new Done() {
            public void done(Root.Result r) {
                @SuppressWarnings("unchecked") final List<String> list = (List<String>) found[0];
                if (list.isEmpty()) {
                    alert("No pen drive found", "Plug it in with an OTG adapter, turn on OTG in phone settings if there is such a switch, then try again.");
                    return;
                }
                final String[] names = new String[list.size()];
                for (int i = 0; i < names.length; i++) {
                    String[] p = list.get(i).split("\\|", 3);
                    names[i] = p[2].trim().replaceAll("\\s+", " ") + "  (" + size(Long.parseLong(p[1]) * 512) + ")";
                }
                new AlertDialog.Builder(MainActivity.this).setTitle("Select pen drive").setItems(names, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int i) {
                        disk = list.get(i).split("\\|", 2)[0];
                        diskLabel = names[i];
                        penDisk.setText(diskLabel);
                    }
                }).show();
            }
        });
    }

    private void makePen() {
        final String iso = prefs.getString("file", "");
        if (MakeService.running) { toast("Already working…"); return; }
        if (!iso.toLowerCase().endsWith(".iso")) { alert("Choose an ISO", "Select a Windows ISO first."); return; }
        if (disk == null) { alert("Choose a pen drive", "Tap “Select pen drive” first."); return; }
        new AlertDialog.Builder(this).setTitle("Erase this pen drive?")
                .setMessage(diskLabel + "\n\nALL data on it will be permanently deleted. Do not unplug it until you see Done.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Erase and make bootable", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { startMake(iso, "", disk); }
                }).show();
    }

    private void startMake(String iso, String img, String target) {
        startForegroundService(new Intent(this, MakeService.class).putExtra("iso", iso).putExtra("img", img).putExtra("disk", target));
        MakeService.result = null;
        progress("Starting…", true);
        bootStatus.postDelayed(new Runnable() { public void run() { watchMake(); } }, 1000);
    }

    private void progress(String s, boolean busy) {
        for (TextView t : new TextView[]{bootStatus, penStatus}) t.setText(s);
        for (ProgressBar b : new ProgressBar[]{bootBar, penBar}) b.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private LinearLayout row(Button first, Button second, int firstWeight) {
        LinearLayout row = new LinearLayout(this);
        row.addView(first, new LinearLayout.LayoutParams(0, dp(50), firstWeight));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(50), 1);
        p.leftMargin = dp(10);
        row.addView(second, p);
        return row;
    }

    /** The selected Windows ISO, or empty. */
    private String iso() {
        String f = prefs.getString("file", "");
        return f.toLowerCase().endsWith(".iso") ? f : "";
    }

    private void updateSelected() {
        String f = iso();
        for (TextView t : new TextView[]{bootIso, penIso}) {
            t.setText(f.length() == 0 ? "Nothing selected" : pretty(f));
            t.setTextColor(f.length() == 0 ? MUTED : INK);
        }
        String d = prefs.getString("drive", "");
        driveText.setText(d.length() == 0 ? "No drive made yet" : "Drive: " + d.substring(d.lastIndexOf('/') + 1));
    }

    private static String pretty(String path) {
        return path.replace(Usb.STORAGE, "Internal storage");
    }

    private void refreshUsb() {
        if (busy) return;
        final String[] current = {""};
        work(new Job() {
            public Root.Result run() {
                Root.Result r = Root.run("id -u");
                if (r.ok() && r.out.equals("0")) current[0] = Usb.current();
                return r;
            }
        }, new Done() {
            public void done(Root.Result r) {
                if (!r.ok() || !r.out.equals("0")) {
                    usbStatus.setText("Root access not granted. Allow this app in Magisk / KernelSU. The Network tab works without root.");
                    usbStatus.setTextColor(RED);
                } else if (current[0].length() > 0) {
                    usbStatus.setText("● Sharing over USB\n" + pretty(current[0]) + "\n" + (current[0].length() > 0 && Usb.pcConnected ? "PC detected" : "No PC detected yet: check the cable"));
                    usbStatus.setTextColor(GREEN);
                } else {
                    usbStatus.setText("Ready. No drive connected.");
                    usbStatus.setTextColor(MUTED);
                }
            }
        });
    }

    private void eject() {
        work(new Job() { public Root.Result run() { return Usb.eject(); } }, new Done() {
            public void done(Root.Result r) {
                if (!r.ok()) alert("Eject failed", r.out);
                refreshUsb();
            }
        });
    }

    private void connect() {
        if (MakeService.running) { toast("Wait until the bootable drive is finished."); return; }
        final String file = prefs.getString("drive", "");
        if (file.length() == 0) { alert("No drive yet", "Make a bootable drive first, or pick one in “My drives”."); return; }
        work(new Job() { public Root.Result run() { return Usb.connect(file, false, false); } }, new Done() {
            public void done(Root.Result r) {
                if (!r.ok()) alert("Connect failed", r.out);
                else toast("Connected. Plug the USB cable into the computer.");
                refreshUsb();
            }
        });
    }

    private void browse() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 2);
        } catch (Exception e) {
            alert("No file picker", "Enable the system Files app and try again.");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != 2 || result != RESULT_OK || data == null || data.getData() == null) return;
        String path = null;
        // The open descriptor links to the real file, which root needs as a path.
        try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(data.getData(), "r")) {
            path = Os.readlink("/proc/self/fd/" + fd.getFd());
        } catch (Exception ignored) { }
        if (path != null) path = path.replaceFirst("^(/storage/emulated|/mnt/user/\\d+/emulated|/mnt/pass_through/\\d+/emulated)/0/", Usb.STORAGE + "/")
                .replaceFirst("^/storage/(?=[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}/)", "/mnt/media_rw/");
        if (path == null || !path.startsWith("/")) {
            alert("Cannot use this file", "Pick a file saved on the phone, not one from a cloud app.");
        } else if (!path.toLowerCase().endsWith(".iso")) {
            alert("Wrong file type", "Pick a Windows .iso file.");
        } else {
            prefs.edit().putString("file", path).apply();
            updateSelected();
        }
    }

    private void checkIso() {
        final String iso = iso();
        if (!iso.toLowerCase().endsWith(".iso")) { alert("Choose an ISO", "Pick an ISO file first."); return; }
        if (MakeService.running) { toast("Wait until the bootable drive is finished."); return; }
        progress("Checking ISO, this takes a few minutes…", true);
        work(new Job() {
            public Root.Result run() {
                return Root.run("set -o pipefail\nstat -c %s " + Root.quote(iso) + " && sha256sum " + Root.quote(iso) + " | cut -c1-64");
            }
        }, new Done() {
            public void done(Root.Result r) {
                progress("", false);
                String[] out = r.out.split("\n");
                if (!r.ok() || out.length < 2) { alert("Check failed", r.out); return; }
                alert("ISO check", "Size: " + out[0] + " bytes\n\nSHA-256:\n" + out[1].toUpperCase()
                        + "\n\nCompare with “Verify your download” on Microsoft’s download page. If even one character differs, download the ISO again.");
            }
        });
    }

    private void makeBootable() {
        final String iso = iso();
        if (MakeService.running) { toast("Already working…"); return; }
        if (!iso.toLowerCase().endsWith(".iso")) { alert("Choose an ISO", "First tap “Select Windows ISO” and pick a Windows ISO."); return; }
        String base = iso.substring(iso.lastIndexOf('/') + 1, iso.length() - 4).replaceAll("[^A-Za-z0-9 _.-]", "_");
        final String img = Usb.DIR + "/" + base + "-bootable.img";
        new AlertDialog.Builder(this).setTitle("Make bootable drive?")
                .setMessage("This takes several minutes. Keep about twice the ISO size free and leave the phone charged.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Start", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        startMake(iso, img, null);
                    }
                }).show();
    }

    private void watchMake() {
        if (watching || isDestroyed()) return;
        if (MakeService.running) {
            progress(MakeService.status + "…", true);
            watching = true;
            bootStatus.postDelayed(new Runnable() { public void run() { watching = false; watchMake(); } }, 1000);
            return;
        }
        Root.Result r = MakeService.result;
        if (r == null) return;
        MakeService.result = null;
        progress(r.ok() ? "Done" : "Failed", false);
        if (r.ok() && MakeService.disk != null) {
            disk = null;
            penDisk.setText("No pen drive selected");
            alert("Pen drive ready", "Unplug it, connect it to the laptop, restart and pick it in the boot menu.");
        } else if (r.ok()) {
            prefs.edit().putString("drive", MakeService.output).apply();
            updateSelected();
            alert("Bootable drive ready", "It is already selected. Press Connect, plug the cable into the laptop, restart it and pick the USB drive in the boot menu.");
        } else {
            String o = r.out.replaceAll("(?m)^@@.*\\n?", "").trim();
            alert(MakeService.disk != null ? "Could not make the pen drive" : "Could not make the drive", o.length() == 0 ? "Stopped unexpectedly" : o);
        }
    }

    private void myDrives() {
        if (MakeService.running) { toast("Wait until the bootable drive is finished."); return; }
        final Object[] found = new Object[1];
        work(new Job() {
            public Root.Result run() { found[0] = Usb.drives(); return new Root.Result(0, ""); }
        }, new Done() {
            public void done(Root.Result r) {
                @SuppressWarnings("unchecked") final List<String> list = (List<String>) found[0];
                if (list.isEmpty()) { alert("My drives", "No drives yet."); return; }
                String[] names = new String[list.size()];
                for (int i = 0; i < names.length; i++) {
                    String[] p = list.get(i).split("\\|", 3);
                    names[i] = p[2].substring(p[2].lastIndexOf('/') + 1) + (p[2].endsWith(".part") ? " (unfinished)" : "")
                            + "\n" + size(Long.parseLong(p[0])) + " drive, " + size(Long.parseLong(p[1]) * 1024) + " used on phone";
                }
                new AlertDialog.Builder(MainActivity.this).setTitle("My drives").setNegativeButton("Close", null)
                        .setItems(names, new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int i) { driveActions(list.get(i).split("\\|", 3)[2]); }
                        }).show();
            }
        });
    }

    private void refreshUsbLater() {
        usbStatus.postDelayed(new Runnable() { public void run() { refreshUsb(); } }, 1500);
    }

    private void driveActions(final String path) {
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(path.substring(path.lastIndexOf('/') + 1))
                .setMessage("Delete ejects the drive from USB, then removes it and every file inside it.")
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Delete", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        work(new Job() { public Root.Result run() { return Usb.delete(path); } }, new Done() {
                            public void done(Root.Result r) {
                                if (!r.ok()) { alert("Not deleted", r.out); return; }
                                if (path.equals(prefs.getString("drive", ""))) prefs.edit().remove("drive").apply();
                                updateSelected();
                                toast("Deleted");
                                refreshUsbLater();
                                myDrives();
                            }
                        });
                    }
                });
        if (path.endsWith(".img")) b.setPositiveButton("Use this drive", new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                prefs.edit().putString("drive", path).apply();
                updateSelected();
            }
        });
        b.show();
    }

    private static String size(long b) {
        return b >= 1L << 30 ? String.format("%.1f GB", b / 1073741824.0) : (b >> 20) + " MB";
    }

    private void buildNet() {
        netPage = column();
        LinearLayout c = card(netPage, "Wi-Fi or USB tethering");
        netStatus = text("", 15, MUTED, false);
        c.addView(netStatus);
        netInfo = text("", 15, INK, false);
        netInfo.setTextIsSelectable(true);
        add(c, netInfo);
        netButton = button("Start", BLUE, Color.WHITE, new View.OnClickListener() { public void onClick(View v) { toggleNet(); } });
        add(c, netButton);

        c = card(netPage, "How to connect from Windows");
        c.addView(text("1. Put the PC on the same Wi-Fi, or turn on USB tethering.\n"
                + "2. Right-click This PC → Map network drive.\n"
                + "3. Enter the address shown above.\n"
                + "4. Tick “Connect using different credentials” and enter the user and password.\n\n"
                + "Windows stops downloads above 50 MB by default. To raise it, set FileSizeLimitInBytes to 4294967295 under "
                + "HKLM\\SYSTEM\\CurrentControlSet\\Services\\WebClient\\Parameters, then restart the PC.\n\n"
                + "Traffic is not encrypted. Use only on networks you trust.", 14, MUTED, false));
    }

    private void show(int page) {
        LinearLayout[] pages = {bootPage, penPage, netPage};
        Button[] tabs = {bootTab, penTab, netTab};
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == page ? View.VISIBLE : View.GONE);
            tabs[i].setBackground(round(i == page ? CARD : LINE));
            tabs[i].setTextColor(i == page ? BLUE : MUTED);
        }
        statusBox.setVisibility(page == 0 ? View.VISIBLE : View.GONE);
    }

    private void toggleNet() {
        if (DavService.running) {
            stopService(new Intent(this, DavService.class));
            DavService.running = false;
        } else {
            if (!Environment.isExternalStorageManager()) {
                toast("Allow “All files access”, then press Start again.");
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
                return;
            }
            startForegroundService(new Intent(this, DavService.class).putExtra("password", prefs.getString("password", "")));
        }
        netButton.postDelayed(new Runnable() { public void run() { refreshNet(); } }, 600);
    }

    private void refreshNet() {
        boolean on = DavService.running;
        netButton.setText(on ? "Stop" : "Start");
        netButton.setBackground(round(on ? RED : BLUE));
        netStatus.setText(on ? "● Running" : "Stopped");
        netStatus.setTextColor(on ? GREEN : MUTED);
        if (!on) { netInfo.setText(""); return; }
        StringBuilder sb = new StringBuilder("Address:\n");
        try {
            boolean any = false;
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        sb.append("http://").append(a.getHostAddress()).append(':').append(DavService.PORT).append("/\n");
                        any = true;
                    }
            }
            if (!any) sb.append("No local network. Turn on Wi-Fi, hotspot or USB tethering.\n");
        } catch (Exception e) {
            sb.append("Could not read network address\n");
        }
        sb.append("\nUser: ").append(DavService.USER).append("\nPassword: ").append(prefs.getString("password", ""));
        netInfo.setText(sb);
    }

    private void work(final Job job, final Done done) {
        if (busy) { toast("Please wait…"); return; }
        busy = true;
        new Thread(new Runnable() {
            public void run() {
                Root.Result result;
                try { result = job.run(); } catch (Exception e) { result = new Root.Result(-1, String.valueOf(e.getMessage())); }
                final Root.Result r = result;
                runOnUiThread(new Runnable() {
                    public void run() {
                        busy = false;
                        if (!isFinishing() && !isDestroyed()) done.done(r);
                    }
                });
            }
        }).start();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private void alert(String title, String message) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show();
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable round(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(12));
        return d;
    }

    private Button button(String s, int color, int textColor, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTextSize(15);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setBackground(round(color));
        b.setStateListAnimator(null);
        b.setOnClickListener(click);
        return b;
    }

    private void add(LinearLayout parent, View child) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(10);
        parent.addView(child, p);
    }

    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout c = column();
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable bg = round(CARD);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), LINE);
        c.setBackground(bg);
        if (title != null) {
            TextView t = text(title, 16, INK, true);
            t.setPadding(0, 0, 0, dp(6));
            c.addView(t);
        }
        add(parent, c);
        return c;
    }
}
