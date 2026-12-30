package com.virtualpen.drive;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Turns a Windows setup ISO into a UEFI-bootable disk image, entirely on the phone. */
final class Maker {
    static final String MARK = "@@";

    /** Refuses anything that is not a USB disk, so internal storage can never be touched. */
    private static String diskChecks(String disk) {
        return "D=" + disk + "\n"
             + "DEV=/dev/block/$D\n"
             + "PART=$DEV\n"
             + "readlink -f /sys/block/$D | grep -q '/usb' || die 'This is not a USB drive'\n"
             + "[ -b $DEV ] || die 'Pen drive not found. Plug it in again.'\n"
             + "awk -v s=\"$(cat /sys/block/$D/size)\" -v i=\"$(stat -c %s \"$ISO\")\" 'BEGIN { exit !(s*512 > i + 500000000) }' || die 'The pen drive is too small. Use 8 GB or larger.'\n";
    }

    private static String erase(long diskBytes, String mbrFile) {
        long mib = diskBytes / 1048576;
        return "step 'Erasing the pen drive'\n"
             + "for p in /sys/block/$D /sys/block/$D/$D*; do\n"
             + "  [ -f $p/dev ] || continue; mm=$(cat $p/dev); v=\"public:${mm%:*},${mm#*:}\"\n"
             + "  sm unmount $v >/dev/null 2>&1\n"
             + "  grep -E \"^/dev/block/(vold/$v|${p##*/}) \" /proc/1/mounts | awk '{print $2}' | while read m; do nsenter -t 1 -m umount \"$m\"; done\n"
             + "  grep -qE \"^/dev/block/(vold/$v|${p##*/}) \" /proc/1/mounts && die 'The pen drive is busy. Close file managers and try again.'\n"
             + "done\n"
             // Clear old MBR/GPT at both ends before writing the new table.
             + "dd if=/dev/zero of=$DEV bs=1048576 count=1 2>/dev/null || die 'Cannot write to the pen drive (write protected?)'\n"
             + "dd if=/dev/zero of=$DEV bs=1048576 seek=" + (mib - 1) + " count=1 2>/dev/null\n"
             + "dd if=" + Root.quote(mbrFile) + " of=$DEV conv=notrunc 2>/dev/null || die 'Could not write the partition table'\n"
             + "sync\n"
             + "LOOP=$(losetup -s -f -o 1048576 -S " + (diskBytes - 1048576) + " $DEV) || die 'Could not set up a loop device'\n";
    }

    /** MBR with one FAT32 (LBA) partition starting at 1 MiB and filling the image. */
    static byte[] mbr(long imageBytes) {
        byte[] m = new byte[512];
        new java.security.SecureRandom().nextBytes(m);
        byte[] sig = {m[0], m[1], m[2], m[3]};
        java.util.Arrays.fill(m, (byte) 0);
        System.arraycopy(sig, 0, m, 440, 4);
        int e = 446;
        m[e] = (byte) 0x80;
        m[e + 1] = (byte) 0xFE; m[e + 2] = (byte) 0xFF; m[e + 3] = (byte) 0xFF;
        m[e + 4] = 0x0C;
        m[e + 5] = (byte) 0xFE; m[e + 6] = (byte) 0xFF; m[e + 7] = (byte) 0xFF;
        le(m, e + 8, 2048);
        le(m, e + 12, imageBytes / 512 - 2048);
        m[510] = 0x55; m[511] = (byte) 0xAA;
        return m;
    }

    private static void le(byte[] b, int at, long v) {
        for (int i = 0; i < 4; i++) b[at + i] = (byte) (v >> (8 * i));
    }

    static int gigabytesFor(long isoBytes) {
        long g = 1024L * 1024 * 1024;
        return (int) Math.max(8, (isoBytes + g + g / 2) / g + 1);
    }

    static File writeMbr(File dir, long imageBytes) throws IOException {
        File f = new File(dir, "mbr.bin");
        FileOutputStream o = new FileOutputStream(f);
        try { o.write(mbr(imageBytes)); } finally { o.close(); }
        return f;
    }

    static String script(String iso, String img, long imageBytes, String mbrFile, String libDir) {
        return script(iso, img, imageBytes, mbrFile, libDir, null);
    }

    /** disk is a kernel name such as "sdg" for a real pen drive, or null to build an image file. */
    static String script(String iso, String img, long imageBytes, String mbrFile, String libDir, String disk) {
        boolean usb = disk != null;
        if (usb && !disk.matches("sd[a-z]+")) throw new IllegalArgumentException("Bad disk name");
        return "ISO=" + Root.quote(iso) + "\n"
             + "IMG=" + Root.quote(img) + "\n"
             + "Z=" + Root.quote(libDir + "/lib7zz.so") + "\n"
             + "W=" + Root.quote(libDir + "/libwimlib.so") + "\n"
             + "DIR=" + Usb.DIR + "\n"
             + "TMP=$DIR/.tmp\n"
             // losetup on Android rejects long paths, so build under a short name.
             + "PART=$DIR/w.img.part\n"
             + "MNT=/data/local/tmp/vpd_mnt\n"
             + "LOOP=''\nDONE=0\n"
             + "cleanup() { sync; umount $MNT 2>/dev/null; [ -n \"$LOOP\" ] && losetup -d $LOOP 2>/dev/null; rm -rf $TMP; rmdir $MNT 2>/dev/null; " + (usb ? "" : "[ $DONE = 1 ] || rm -f \"$PART\"; ") + "}\n"
             + "trap cleanup EXIT\n"
             + "die() { echo \"$1\"; exit 1; }\n"
             + "step() { echo \"" + MARK + "$1\"; }\n"
             + "step 'Checking ISO'\n"
             + "mkdir -p $DIR $MNT $TMP\n"
             + (usb ? diskChecks(disk) : "rm -f $PART\n")
             + (usb ? "" : "[ -e \"$IMG\" ] && die 'A drive with this name already exists. Delete or rename it first.'\n")
             + "LIST=$($Z l -slt \"$ISO\") || die 'Cannot read this ISO. Download it again.'\n"
             + "echo \"$LIST\" | grep -qix 'Path = sources/boot.wim' || die 'This is not a Windows setup ISO. For Linux ISOs just press Connect.'\n"
             + "WIM=$(echo \"$LIST\" | grep -ix -m1 'Path = sources/install.wim' | cut -c8-)\n"
             + "ESD=$(echo \"$LIST\" | grep -ix -m1 'Path = sources/install.esd' | cut -c8-)\n"
             + "size_of() { echo \"$LIST\" | grep -A4 -x \"Path = $1\" | grep -m1 '^Size = ' | cut -c8-; }\n"
             + "WS=0; [ -n \"$WIM\" ] && WS=$(size_of \"$WIM\")\n"
             + "ES=0; [ -n \"$ESD\" ] && ES=$(size_of \"$ESD\")\n"
             + "big() { awk -v n=\"${1:-0}\" 'BEGIN { exit !(n+0 >= 4294967295) }'; }\n"
             + "big \"$ES\" && die 'install.esd is over 4 GB, which is not supported. Use an official Microsoft ISO.'\n"
             + "BIG=0; big \"$WS\" && BIG=1\n"
             + (usb ? "NEED=$(awk -v w=\"${WS:-0}\" -v b=$BIG 'BEGIN { printf \"%d\", b*w/1024 + 100000 }')\n" : "NEED=$(awk -v i=\"$(stat -c %s \"$ISO\")\" -v w=\"${WS:-0}\" -v b=$BIG 'BEGIN { printf \"%d\", (i + b*w)/1024 + 600000 }')\n")
             + "FREE=$(df -k $DIR | tail -n1 | awk '{print $(NF-2)}')\n"
             + "[ \"$FREE\" -gt \"$NEED\" ] || die \"Not enough free storage. Need about $((NEED / 1048576 + 1)) GB.\"\n"
             + (usb ? erase(imageBytes, mbrFile) : "step 'Creating the drive'\n"
             + "truncate -s " + imageBytes + " \"$PART\" || die 'Could not create the image'\n"
             + "dd if=" + Root.quote(mbrFile) + " of=\"$PART\" conv=notrunc 2>/dev/null || die 'Could not write the partition table'\n"
             + "LOOP=$(losetup -s -f -o 1048576 \"$PART\") || die 'Could not set up a loop device'\n")
             + "newfs_msdos -F 32 -L WINSETUP $LOOP >/dev/null 2>&1 || die 'FAT32 format failed'\n"
             + "mount -t vfat $LOOP $MNT || die 'Could not mount the new drive'\n"
             + "step 'Copying Windows files (several minutes)'\n"
             + "if [ $BIG = 1 ]; then\n"
             + "  $Z x \"$ISO\" -o$MNT \"-x!$WIM\" -y >/dev/null || die 'Copy failed'\n"
             + "  step 'Extracting install.wim'\n"
             + "  $Z e \"$ISO\" -o$TMP \"$WIM\" -y >/dev/null || die 'Could not extract install.wim'\n"
             + "  step 'Splitting install.wim for FAT32'\n"
             + "  $W split $TMP/${WIM##*/} $MNT/${WIM%/*}/install.swm 3800 >/dev/null || die 'install.wim is damaged. The ISO is probably corrupted: tap Check ISO, or download it again.'\n"
             + "else\n"
             + "  $Z x \"$ISO\" -o$MNT -y >/dev/null || die 'Copy failed'\n"
             + "fi\n"
             + "step 'Finishing'\n"
             + "ls $MNT/[Ee][Ff][Ii]/[Bb][Oo][Oo][Tt]/*.[Ee][Ff][Ii] >/dev/null 2>&1 || die 'This ISO has no UEFI boot file'\n"
             + "sync\n"
             + "umount $MNT || die 'Could not unmount the drive'\n"
             + (usb ? "losetup -d $LOOP; LOOP=''; sync; blockdev --flushbufs $DEV 2>/dev/null\n" : "mv \"$PART\" \"$IMG\" || die 'Could not save the drive'\n")
             + "DONE=1\n"
             + (usb ? "" : "chown -R media_rw:media_rw $DIR\n")
             + "exit 0\n";
    }
}
