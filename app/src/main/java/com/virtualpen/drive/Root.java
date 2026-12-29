package com.virtualpen.drive;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;

/** Runs a shell script as root and collects its output. */
final class Root {
    static final class Result {
        final int code;
        final String out;
        Result(int code, String out) { this.code = code; this.out = out; }
        boolean ok() { return code == 0; }
    }

    static Result run(String script) {
        try {
            Process p = new ProcessBuilder("su").redirectErrorStream(true).start();
            OutputStream in = p.getOutputStream();
            in.write((script + "\nexit $?\n").getBytes("UTF-8"));
            in.close();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            return new Result(p.waitFor(), sb.toString().trim());
        } catch (Exception e) {
            return new Result(-1, "Root access not available: " + e.getMessage());
        }
    }

    static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
