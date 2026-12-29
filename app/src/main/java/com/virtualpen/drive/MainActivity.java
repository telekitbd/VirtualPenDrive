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
    private static final int CARD = 0xFF1A1F33, ACCENT = 0xFF7B61FF, TEAL = 0xFF00A892, RED = 0xFFD9486B, MUTED = 0xFF9AA3C0, FIELD = 0xFF2A3150;
    private static final String[] MODES = {"Auto (recommended)", "USB disk", "CD / DVD drive"};

    private SharedPreferences prefs;
    private LinearLayout usbPage, netPage;
    private Button usbTab, netTab, netButton;
    private TextView usbStatus, selected, netStatus, netInfo;
    private CheckBox readOnly;
    private Spinner mode;
    private boolean busy;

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
        header.setPadding(dp(18), dp(20), dp(18), dp(20));
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{ACCENT, TEAL});
        g.setCornerRadius(dp(22));
        header.setBackground(g);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_fg);
        header.addView(icon, new LinearLayout.LayoutParams(dp(68), dp(68)));
        LinearLayout titles = column();
        titles.setPadding(dp(10), 0, 0, 0);
        titles.addView(text("Virtual Pen Drive", 22, Color.WHITE, true));
        titles.addView(text("Your phone as a USB or network drive", 13, 0xDDFFFFFF, false));
        header.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(header);

        LinearLayout tabs = new LinearLayout(this);
        usbTab = button("USB Drive", ACCENT, new View.OnClickListener() { public void onClick(View v) { show(true); } });
        netTab = button("Network Drive", FIELD, new View.OnClickListener() { public void onClick(View v) { show(false); } });
        tabs.addView(usbTab, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1);
        lp.leftMargin = dp(10);
        tabs.addView(netTab, lp);
        add(root, tabs);

        buildUsb();
        buildNet();
        root.addView(usbPage);
        root.addView(netPage);
        setContentView(scroll);
        show(true);

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUsb();
        refreshNet();
    }

    private void buildUsb() {
        usbPage = column();
        LinearLayout c = card(usbPage, "Status");
        usbStatus = text("Checking root…", 15, MUTED, false);
        c.addView(usbStatus);

        c = card(usbPage, "1. Pick a drive");
        selected = text("", 14, MUTED, false);
        c.addView(selected);
        add(c, button("Choose image / ISO", ACCENT, new View.OnClickListener() { public void onClick(View v) { chooseImage(); } }));
        add(c, button("Create new empty drive", FIELD, new View.OnClickListener() { public void onClick(View v) { createDrive(); } }));
        updateSelected();

        c = card(usbPage, "2. Connect to PC");
        c.addView(text("Mode", 13, MUTED, false));
        mode = new Spinner(this);
        mode.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, MODES));
        c.addView(mode);
        readOnly = new CheckBox(this);
        readOnly.setText("Read only (PC cannot change files)");
        c.addView(readOnly);
        add(c, button("Connect", TEAL, new View.OnClickListener() { public void onClick(View v) { connect(); } }));
        add(c, button("Eject", RED, new View.OnClickListener() {
            public void onClick(View v) {
                work(new Job() { public Root.Result run() { return Usb.eject(); } }, new Done() {
                    public void done(Root.Result r) {
                        if (!r.ok()) alert("Eject failed", r.out);
                        refreshUsb();
                    }
                });
            }
        }));
        add(c, text("Use “Safely remove” on the PC before you press Eject.", 12, MUTED, false));

        c = card(usbPage, "Bootable pen drive");
        c.addView(text("Linux and most rescue ISOs: choose the ISO, keep Auto, press Connect, then boot the PC from USB.", 14, MUTED, false));
        add(c, button("Windows installer guide", FIELD, new View.OnClickListener() {
            public void onClick(View v) {
                alert("Windows installer USB",
                        "A Windows ISO cannot boot by just connecting it. Do this once:\n\n"
                      + "1. Tap “Create new empty drive” (8 GB or bigger).\n"
                      + "2. Set mode to USB disk, turn Read only off, press Connect.\n"
                      + "3. On a working Windows PC, open Rufus, pick the new drive and your Windows ISO, then press Start.\n"
                      + "4. When Rufus finishes, restart the target PC with the phone connected and boot from USB.\n\n"
                      + "The image stays on your phone, so next time just Connect.");
            }
        }));
    }

    private void buildNet() {
        netPage = column();
        LinearLayout c = card(netPage, "Network drive (Wi-Fi or USB tethering)");
        netStatus = text("", 15, MUTED, false);
        c.addView(netStatus);
        netInfo = text("", 15, Color.WHITE, false);
        netInfo.setTextIsSelectable(true);
        add(c, netInfo);
        netButton = button("Start", TEAL, new View.OnClickListener() { public void onClick(View v) { toggleNet(); } });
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

    private void show(boolean usb) {
        usbPage.setVisibility(usb ? View.VISIBLE : View.GONE);
        netPage.setVisibility(usb ? View.GONE : View.VISIBLE);
        usbTab.setBackground(round(usb ? ACCENT : FIELD));
        netTab.setBackground(round(usb ? FIELD : ACCENT));
    }

    private void updateSelected() {
        String f = prefs.getString("file", "");
        selected.setText(f.length() == 0 ? "Nothing selected" : "Selected: " + pretty(f));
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
                    usbStatus.setText("Root access not granted. Allow this app in Magisk / KernelSU. Network Drive still works without root.");
                    usbStatus.setTextColor(RED);
                } else if (current[0].length() > 0) {
                    usbStatus.setText("● Sharing over USB\n" + pretty(current[0]));
                    usbStatus.setTextColor(0xFF39D98A);
                } else {
                    usbStatus.setText("Root ready. No drive connected.");
                    usbStatus.setTextColor(MUTED);
                }
            }
        });
    }

    private void chooseImage() {
        final Object[] found = new Object[1];
        work(new Job() {
            public Root.Result run() { found[0] = Usb.images(); return new Root.Result(0, ""); }
        }, new Done() {
            public void done(Root.Result r) {
                @SuppressWarnings("unchecked") final List<String> list = (List<String>) found[0];
                if (list.isEmpty()) {
                    alert("No images found", "Copy an .iso or .img file to Internal storage (for example the Download folder), or create a new drive.");
                    return;
                }
                String[] names = new String[list.size()];
                for (int i = 0; i < names.length; i++) {
                    String[] p = list.get(i).split("\\|", 2);
                    names[i] = p[1].substring(p[1].lastIndexOf('/') + 1) + "  (" + size(Long.parseLong(p[0])) + ")";
                }
                new AlertDialog.Builder(MainActivity.this).setTitle("Choose image").setItems(names, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int i) {
                        String path = list.get(i).split("\\|", 2)[1];
                        prefs.edit().putString("file", path).apply();
                        readOnly.setChecked(path.toLowerCase().endsWith(".iso"));
                        updateSelected();
                    }
                }).show();
            }
        });
    }

    private static String size(long b) {
        return b >= 1L << 30 ? String.format("%.1f GB", b / 1073741824.0) : (b >> 20) + " MB";
    }

    private void createDrive() {
        LinearLayout box = column();
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText name = new EditText(this);
        name.setText("pendrive");
        name.setSingleLine();
        box.addView(name);
        final Spinner sizes = new Spinner(this);
        final int[] gb = {1, 4, 8, 16, 32};
        sizes.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"1 GB", "4 GB", "8 GB", "16 GB", "32 GB"}));
        sizes.setSelection(2);
        box.addView(sizes);
        box.addView(text("Space is used as you add files. Keep enough free storage.", 12, MUTED, false));
        new AlertDialog.Builder(this).setTitle("New drive").setView(box).setNegativeButton("Cancel", null)
                .setPositiveButton("Create", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        final String n = name.getText().toString().trim().replaceAll("[^A-Za-z0-9 _.-]", "_");
                        if (n.length() == 0) return;
                        final int g = gb[sizes.getSelectedItemPosition()];
                        work(new Job() { public Root.Result run() { return Usb.create(n, g); } }, new Done() {
                            public void done(Root.Result r) {
                                if (!r.ok()) { alert("Could not create drive", r.out); return; }
                                prefs.edit().putString("file", Usb.DIR + "/" + n + ".img").apply();
                                readOnly.setChecked(false);
                                updateSelected();
                                alert("Drive created", r.out.contains("BLANK") ? "Windows will ask you to format it the first time." : "Formatted as FAT32 and ready to connect.");
                            }
                        });
                    }
                }).show();
    }

    private void connect() {
        final String file = prefs.getString("file", "");
        if (file.length() == 0) { alert("No drive selected", "Choose or create a drive first."); return; }
        final int choice = mode.getSelectedItemPosition();
        final boolean ro = readOnly.isChecked();
        final boolean iso = file.toLowerCase().endsWith(".iso");
        final long[] info = new long[2];
        work(new Job() {
            public Root.Result run() {
                Root.Result r = Root.run("stat -c %s " + Root.quote(file));
                if (!r.ok()) return new Root.Result(1, "Image file not found");
                info[0] = Long.parseLong(r.out.trim());
                info[1] = iso && choice == 0 && Usb.hasBootSector(file) ? 1 : 0;
                return r;
            }
        }, new Done() {
            public void done(Root.Result r) {
                if (!r.ok()) { alert("Connect failed", r.out); return; }
                final boolean cdrom = choice == 2 || (choice == 0 && iso && info[1] == 0);
                if (cdrom && info[0] > Usb.CDROM_LIMIT) {
                    new AlertDialog.Builder(MainActivity.this).setTitle("Large ISO")
                            .setMessage("This ISO is too big for CD mode on most phones. If it is a Windows ISO, follow the Windows installer guide.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Try anyway", new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) { share(file, ro, true); }
                            }).show();
                } else share(file, ro || iso, cdrom);
            }
        });
    }

    private void share(final String file, final boolean ro, final boolean cdrom) {
        work(new Job() { public Root.Result run() { return Usb.connect(file, ro, cdrom); } }, new Done() {
            public void done(Root.Result r) {
                if (!r.ok()) alert("Connect failed", r.out);
                else toast("Connected. Plug the USB cable into the PC.");
                refreshUsb();
            }
        });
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
        netButton.setBackground(round(on ? RED : TEAL));
        netStatus.setText(on ? "● Running" : "Stopped");
        netStatus.setTextColor(on ? 0xFF39D98A : MUTED);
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
        d.setCornerRadius(dp(14));
        return d;
    }

    private Button button(String s, int color, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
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
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        c.setBackground(round(CARD));
        TextView t = text(title, 16, Color.WHITE, true);
        t.setPadding(0, 0, 0, dp(8));
        c.addView(t);
        add(parent, c);
        return c;
    }
}
