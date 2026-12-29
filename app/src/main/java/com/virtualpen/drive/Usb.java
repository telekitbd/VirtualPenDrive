package com.virtualpen.drive;

import java.util.ArrayList;
import java.util.List;

/** USB mass storage through the kernel's configfs gadget, plus image helpers. */
final class Usb {
    static final String STORAGE = "/data/media/0";
    static final String DIR = STORAGE + "/VirtualPen";
    static final long CDROM_LIMIT = 2200L * 1000 * 1000;

    private static final String PREPARE =
        "G=/config/usb_gadget/g1\n"
      + "[ -d $G ] || G=$(ls -d /config/usb_gadget/*/ 2>/dev/null | head -n1)\n"
      + "[ -d \"$G\" ] || { echo 'USB configfs not found on this kernel'; exit 2; }\n"
      + "C=$(ls -d $G/configs/*/ | head -n1); C=${C%/}\n"
      + "F=$G/functions/mass_storage.vpd\n"
      + "UDC=$(cat $G/UDC)\n"
      + "[ -n \"$UDC\" ] || UDC=$(getprop sys.usb.controller)\n"
      + "[ -n \"$UDC\" ] || UDC=$(ls /sys/class/udc | head -n1)\n"
      // Android's USB HAL may rebind on its own, so make sure the gadget ends up bound.
      + "bind() { for i in 1 2 3 4 5; do [ -n \"$(cat $G/UDC)\" ] && return 0; echo \"$UDC\" > $G/UDC 2>/dev/null; sleep 1; done; return 1; }\n"
      + "unbind() { echo '' > $G/UDC 2>/dev/null; sleep 1; }\n";

    private static final String REMOVE =
        "rm -f $C/vpd_ms\n"
      + "[ -d $F ] && echo '' > $F/lun.0/file 2>/dev/null\n";

    static Root.Result connect(String file, boolean readOnly, boolean cdrom) {
        String s = PREPARE
          + "IMG=" + Root.quote(file) + "\n"
          + "[ -f \"$IMG\" ] || { echo 'Image file not found'; exit 3; }\n"
          + "mkdir -p $F 2>/dev/null\n"
          + "[ -d $F/lun.0 ] || { echo 'This kernel has no USB mass storage support'; exit 4; }\n"
          + "unbind\n"
          + REMOVE
          + "fail() { echo \"$1\"; rm -f $C/vpd_ms; bind; exit 5; }\n"
          + "L=$F/lun.0\n"
          + "echo 1 > $L/removable\n"
          + "echo " + (cdrom ? 1 : 0) + " > $L/cdrom || fail 'CD-ROM mode not supported'\n"
          + "echo " + (readOnly || cdrom ? 1 : 0) + " > $L/ro\n"
          + "echo \"$IMG\" > $L/file || fail 'Kernel refused this image'\n"
          + "ln -s $F $C/vpd_ms || fail 'Could not add the USB function'\n"
          + "bind || fail 'Could not restart USB'\n"
          + "[ -L $C/vpd_ms ] || { echo 'Android reset the USB setup, please try again'; exit 6; }\n"
          + "echo OK\n";
        return Root.run(s);
    }

    static Root.Result eject() {
        return Root.run(PREPARE + "unbind\n" + REMOVE + "rmdir $F 2>/dev/null\nbind || { echo 'Replug the USB cable'; exit 5; }\necho OK\n");
    }

    /** Path of the image currently shared, or empty. */
    static String current() {
        Root.Result r = Root.run("for d in /config/usb_gadget/*/; do [ -L \"$(ls -d ${d}configs/*/ | head -n1)vpd_ms\" ] && cat ${d}functions/mass_storage.vpd/lun.0/file; done; true");
        return r.ok() ? r.out : "";
    }

    static Root.Result create(String name, int gigabytes) {
        long bytes = gigabytes * 1024L * 1024 * 1024;
        String f = DIR + "/" + name + ".img";
        return Root.run(
            "mkdir -p " + DIR + "\n"
          + "F=" + Root.quote(f) + "\n"
          + "[ -e \"$F\" ] && { echo 'A drive with this name already exists'; exit 2; }\n"
          + "truncate -s " + bytes + " \"$F\" || { echo 'Could not create file'; exit 3; }\n"
          + "if newfs_msdos -F 32 -L PENDRIVE \"$F\" >/dev/null 2>&1; then echo FORMATTED; else echo BLANK; fi\n"
          + "chown -R media_rw:media_rw " + DIR + "\n"
          + "exit 0\n");
    }

    /** Entries are "size|path". */
    static List<String> images() {
        Root.Result r = Root.run("find " + STORAGE + " -maxdepth 4 -type f \\( -iname '*.iso' -o -iname '*.img' \\) ! -path '*/Android/*' -exec stat -c '%s|%n' {} \\; 2>/dev/null; true");
        List<String> list = new ArrayList<String>();
        for (String line : r.out.split("\n")) if (line.matches("\\d+\\|/.*")) list.add(line);
        return list;
    }

    /** True if the file starts with a boot sector, so it can be shown as a disk. */
    static boolean hasBootSector(String file) {
        return Root.run("dd if=" + Root.quote(file) + " bs=1 skip=510 count=2 2>/dev/null | od -An -tx1").out.replace(" ", "").equals("55aa");
    }
}
