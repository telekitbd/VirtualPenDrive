package com.virtualpen.drive;

import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Small WebDAV server (class 1,2) with Digest auth, enough for Windows Explorer. */
final class DavServer {
    private static final String REALM = "VirtualPenDrive";
    private final File root;
    private final String user, password, nonce;
    private ServerSocket server;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Set<Socket> clients = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());

    DavServer(File root, String user, String password) throws IOException {
        this.root = root.getCanonicalFile();
        this.user = user;
        this.password = password;
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        this.nonce = hex(b);
    }

    void start(int port) throws IOException {
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(port));
        pool.execute(new Runnable() {
            public void run() {
                while (!server.isClosed()) {
                    try {
                        final Socket s = server.accept();
                        clients.add(s);
                        pool.execute(new Runnable() { public void run() { serve(s); } });
                    } catch (IOException e) {
                        return;
                    }
                }
            }
        });
    }

    void stop() {
        try { server.close(); } catch (Exception ignored) { }
        for (Socket s : clients) try { s.close(); } catch (IOException ignored) { }
        pool.shutdownNow();
    }

    private static final class Request {
        String method, target;
        final Map<String, String> headers = new HashMap<String, String>();
        InputStream body;
        String header(String k) { String v = headers.get(k); return v == null ? "" : v; }
    }

    private void serve(Socket s) {
        try {
            s.setSoTimeout(120000);
            InputStream in = new BufferedInputStream(s.getInputStream(), 65536);
            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 65536);
            while (true) {
                String first = readLine(in);
                if (first == null) break;
                String[] p = first.split(" ");
                if (p.length < 3) break;
                Request q = new Request();
                q.method = p[0];
                q.target = p[1];
                String line;
                while ((line = readLine(in)) != null && line.length() > 0) {
                    int i = line.indexOf(':');
                    if (i > 0) q.headers.put(line.substring(0, i).trim().toLowerCase(Locale.US), line.substring(i + 1).trim());
                }
                boolean chunked = q.header("transfer-encoding").toLowerCase(Locale.US).contains("chunked");
                long length = chunked ? -1 : parse(q.header("content-length"), 0);
                q.body = chunked ? new Chunked(in) : new Limited(in, length);

                if (!q.method.equals("OPTIONS") && !authorized(q)) {
                    send(out, 401, "Unauthorized", "WWW-Authenticate: Digest realm=\"" + REALM + "\", nonce=\"" + nonce
                            + "\", qop=\"auth\"\r\n" + (length != 0 ? "Connection: close\r\n" : ""), null);
                    if (length != 0) break;
                    continue;
                }
                if (q.header("expect").equalsIgnoreCase("100-continue")) {
                    out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes("US-ASCII"));
                    out.flush();
                }
                try {
                    handle(q, out);
                } catch (SecurityException e) {
                    send(out, 403, "Forbidden", "", null);
                } catch (FileNotFoundException e) {
                    send(out, 409, "Conflict", "", null);
                }
                drain(q.body);
                if (q.header("connection").equalsIgnoreCase("close")) break;
            }
        } catch (IOException ignored) {
        } finally {
            clients.remove(s);
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    private void handle(Request q, OutputStream out) throws IOException {
        File f = resolve(q.target);
        String m = q.method;
        if (m.equals("OPTIONS")) {
            send(out, 200, "OK", "DAV: 1,2\r\nMS-Author-Via: DAV\r\nAllow: OPTIONS, GET, HEAD, PUT, DELETE, MKCOL, COPY, MOVE, PROPFIND, PROPPATCH, LOCK, UNLOCK\r\n", null);
        } else if (m.equals("PROPFIND")) {
            drain(q.body);
            if (!f.exists()) { send(out, 404, "Not Found", "", null); return; }
            StringBuilder x = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?><D:multistatus xmlns:D=\"DAV:\">");
            entry(x, f);
            if (f.isDirectory() && !q.header("depth").equals("0")) {
                File[] list = f.listFiles();
                if (list != null) for (File c : list) entry(x, c);
            }
            xml(out, 207, "Multi-Status", "", x.append("</D:multistatus>").toString());
        } else if (m.equals("GET") || m.equals("HEAD")) {
            get(q, out, f, m.equals("HEAD"));
        } else if (m.equals("PUT")) {
            if (f.isDirectory() || f.equals(root)) { send(out, 405, "Method Not Allowed", "", null); return; }
            boolean existed = f.exists();
            File tmp = File.createTempFile(".vpd", ".part", f.getParentFile());
            boolean done = false;
            try {
                OutputStream o = new FileOutputStream(tmp);
                try { copy(q.body, o); } finally { o.close(); }
                if (!complete(q.body)) throw new IOException("Upload interrupted");
                if (!tmp.renameTo(f)) throw new IOException("Rename failed");
                done = true;
            } finally {
                if (!done) tmp.delete();
            }
            send(out, existed ? 204 : 201, existed ? "No Content" : "Created", "", null);
        } else if (m.equals("MKCOL")) {
            if (f.exists()) send(out, 405, "Method Not Allowed", "", null);
            else if (f.mkdir()) send(out, 201, "Created", "", null);
            else send(out, 409, "Conflict", "", null);
        } else if (m.equals("DELETE")) {
            if (f.equals(root)) throw new SecurityException();
            if (!f.exists()) send(out, 404, "Not Found", "", null);
            else if (delete(f)) send(out, 204, "No Content", "", null);
            else send(out, 403, "Forbidden", "", null);
        } else if (m.equals("MOVE") || m.equals("COPY")) {
            transfer(q, out, f, m.equals("MOVE"));
        } else if (m.equals("PROPPATCH")) {
            drain(q.body);
            xml(out, 207, "Multi-Status", "", "<?xml version=\"1.0\" encoding=\"utf-8\"?><D:multistatus xmlns:D=\"DAV:\"><D:response><D:href>"
                    + href(f) + "</D:href><D:propstat><D:prop/><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response></D:multistatus>");
        } else if (m.equals("LOCK")) {
            drain(q.body);
            boolean created = !f.exists() && f.createNewFile();
            String token = "opaquelocktoken:" + UUID.randomUUID();
            xml(out, created ? 201 : 200, created ? "Created" : "OK", "Lock-Token: <" + token + ">\r\n",
                    "<?xml version=\"1.0\" encoding=\"utf-8\"?><D:prop xmlns:D=\"DAV:\"><D:lockdiscovery><D:activelock>"
                  + "<D:locktype><D:write/></D:locktype><D:lockscope><D:exclusive/></D:lockscope><D:depth>infinity</D:depth>"
                  + "<D:timeout>Second-3600</D:timeout><D:locktoken><D:href>" + token + "</D:href></D:locktoken>"
                  + "</D:activelock></D:lockdiscovery></D:prop>");
        } else if (m.equals("UNLOCK")) {
            send(out, 204, "No Content", "", null);
        } else {
            send(out, 405, "Method Not Allowed", "", null);
        }
    }

    private void get(Request q, OutputStream out, File f, boolean head) throws IOException {
        if (!f.exists()) { send(out, 404, "Not Found", "", null); return; }
        if (f.isDirectory()) {
            send(out, 200, "OK", "Content-Type: text/plain\r\n", "Map this address as a network drive.".getBytes("UTF-8"), head);
            return;
        }
        long size = f.length(), from = 0, to = size - 1;
        boolean partial = false;
        Matcher r = Pattern.compile("bytes=(\\d*)-(\\d*)").matcher(q.header("range"));
        if (r.matches() && (r.group(1).length() > 0 || r.group(2).length() > 0)) {
            partial = true;
            if (r.group(1).length() == 0) from = Math.max(0, size - parse(r.group(2), 0));
            else {
                from = parse(r.group(1), 0);
                if (r.group(2).length() > 0) to = Math.min(to, parse(r.group(2), to));
            }
            if (from > to) { send(out, 416, "Range Not Satisfiable", "Content-Range: bytes */" + size + "\r\n", null); return; }
        }
        long n = to - from + 1;
        RandomAccessFile file = new RandomAccessFile(f, "r");
        try {
            String h = "HTTP/1.1 " + (partial ? "206 Partial Content" : "200 OK") + "\r\nContent-Type: application/octet-stream\r\n"
                    + "Accept-Ranges: bytes\r\nContent-Length: " + n + "\r\nLast-Modified: " + httpDate(f.lastModified()) + "\r\n"
                    + (partial ? "Content-Range: bytes " + from + "-" + to + "/" + size + "\r\n" : "") + "\r\n";
            out.write(h.getBytes("US-ASCII"));
            if (!head) {
                file.seek(from);
                byte[] buf = new byte[65536];
                while (n > 0) {
                    int k = file.read(buf, 0, (int) Math.min(buf.length, n));
                    if (k < 0) throw new EOFException();
                    out.write(buf, 0, k);
                    n -= k;
                }
            }
            out.flush();
        } finally {
            file.close();
        }
    }

    private void transfer(Request q, OutputStream out, File from, boolean move) throws IOException {
        String d = q.header("destination");
        if (d.length() == 0 || !from.exists()) { send(out, 404, "Not Found", "", null); return; }
        if (d.contains("://")) {
            int slash = d.indexOf('/', d.indexOf("://") + 3);
            d = slash < 0 ? "/" : d.substring(slash);
        }
        File to = resolve(d);
        if (from.equals(root) || to.equals(root) || to.getPath().startsWith(from.getPath() + File.separator)) throw new SecurityException();
        if (from.equals(to)) { send(out, 403, "Forbidden", "", null); return; }
        boolean existed = to.exists();
        // A change of letter case only must not delete the target first.
        boolean caseOnly = from.getPath().equalsIgnoreCase(to.getPath());
        if (existed && !caseOnly) {
            if (q.header("overwrite").equalsIgnoreCase("F")) { send(out, 412, "Precondition Failed", "", null); return; }
            delete(to);
        }
        if (move) {
            if (!from.renameTo(to)) { send(out, 409, "Conflict", "", null); return; }
        } else copyTree(from, to);
        send(out, existed ? 204 : 201, existed ? "No Content" : "Created", "", null);
    }

    private File resolve(String target) throws IOException {
        int cut = target.indexOf('?');
        if (cut >= 0) target = target.substring(0, cut);
        String path = URLDecoder.decode(target.replace("+", "%2B"), "UTF-8");
        File f = new File(root, path).getCanonicalFile();
        if (!f.equals(root) && !f.getPath().startsWith(root.getPath() + File.separator)) throw new SecurityException();
        return f;
    }

    private String href(File f) throws IOException {
        if (f.equals(root)) return "/";
        StringBuilder sb = new StringBuilder();
        for (String part : f.getPath().substring(root.getPath().length() + 1).split("/"))
            sb.append('/').append(URLEncoder.encode(part, "UTF-8").replace("+", "%20"));
        if (f.isDirectory()) sb.append('/');
        return sb.toString();
    }

    private void entry(StringBuilder x, File f) throws IOException {
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        String name = f.equals(root) ? "" : f.getName();
        x.append("<D:response><D:href>").append(href(f)).append("</D:href><D:propstat><D:prop><D:displayname>")
         .append(escape(name)).append("</D:displayname><D:getlastmodified>").append(httpDate(f.lastModified()))
         .append("</D:getlastmodified><D:creationdate>").append(iso.format(new Date(f.lastModified()))).append("</D:creationdate>");
        if (f.isDirectory()) {
            x.append("<D:resourcetype><D:collection/></D:resourcetype><D:quota-available-bytes>").append(root.getUsableSpace())
             .append("</D:quota-available-bytes><D:quota-used-bytes>").append(root.getTotalSpace() - root.getUsableSpace()).append("</D:quota-used-bytes>");
        } else {
            x.append("<D:resourcetype/><D:getcontentlength>").append(f.length()).append("</D:getcontentlength>");
        }
        x.append("<D:supportedlock><D:lockentry><D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype></D:lockentry></D:supportedlock>")
         .append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>");
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c == '&') sb.append("&amp;");
            else if (c == '<') sb.append("&lt;");
            else if (c == '>') sb.append("&gt;");
            else if (c >= 32) sb.append(c);
        }
        return sb.toString();
    }

    private boolean authorized(Request q) throws IOException {
        String a = q.header("authorization");
        if (!a.startsWith("Digest ")) return false;
        Map<String, String> m = new HashMap<String, String>();
        Matcher p = Pattern.compile("(\\w+)=(?:\"((?:[^\"\\\\]|\\\\.)*)\"|([^,\\s]+))").matcher(a.substring(7));
        while (p.find()) m.put(p.group(1), p.group(2) != null ? p.group(2) : p.group(3));
        String name = m.get("username"), uri = m.get("uri");
        if (name == null || uri == null || !nonce.equals(m.get("nonce"))) return false;
        // Windows may prefix the user name with a domain or computer name.
        if (!name.substring(name.lastIndexOf('\\') + 1).equals(user)) return false;
        if (!uri.equals(q.target) && !(uri.contains("://") && uri.endsWith(q.target))) return false;
        String ha1 = md5(name + ":" + REALM + ":" + password);
        String ha2 = md5(q.method + ":" + uri);
        String want = m.get("qop") == null ? md5(ha1 + ":" + nonce + ":" + ha2)
                : md5(ha1 + ":" + nonce + ":" + m.get("nc") + ":" + m.get("cnonce") + ":" + m.get("qop") + ":" + ha2);
        return want.equals(m.get("response"));
    }

    static String md5(String s) {
        try {
            return hex(MessageDigest.getInstance("MD5").digest(s.getBytes("UTF-8")));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte v : b) sb.append(String.format(Locale.US, "%02x", v & 255));
        return sb.toString();
    }

    private static String httpDate(long t) {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new Date(t));
    }

    private static void send(OutputStream out, int code, String text, String headers, byte[] body) throws IOException {
        send(out, code, text, headers, body, false);
    }

    private static void send(OutputStream out, int code, String text, String headers, byte[] body, boolean head) throws IOException {
        out.write(("HTTP/1.1 " + code + " " + text + "\r\n" + headers + "Content-Length: " + (body == null ? 0 : body.length) + "\r\n\r\n").getBytes("US-ASCII"));
        if (body != null && !head) out.write(body);
        out.flush();
    }

    private static void xml(OutputStream out, int code, String text, String headers, String body) throws IOException {
        send(out, code, text, headers + "Content-Type: application/xml; charset=utf-8\r\n", body.getBytes("UTF-8"));
    }

    private static boolean delete(File f) throws IOException {
        // Do not follow symbolic links while deleting.
        File[] list = f.isDirectory() && !java.nio.file.Files.isSymbolicLink(f.toPath()) ? f.listFiles() : null;
        if (list != null) for (File c : list) delete(c);
        return f.delete();
    }

    private static void copyTree(File from, File to) throws IOException {
        if (from.isDirectory()) {
            to.mkdir();
            File[] list = from.listFiles();
            if (list != null) for (File c : list) copyTree(c, new File(to, c.getName()));
        } else {
            InputStream in = new FileInputStream(from);
            try {
                OutputStream o = new FileOutputStream(to);
                try { copy(in, o); } finally { o.close(); }
            } finally {
                in.close();
            }
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
    }

    private static void drain(InputStream in) throws IOException {
        byte[] buf = new byte[8192];
        while (in.read(buf) >= 0) { }
    }

    private static boolean complete(InputStream in) {
        return in instanceof Chunked ? ((Chunked) in).done : ((Limited) in).left == 0;
    }

    private static long parse(String s, long fallback) {
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return fallback; }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') {
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("Line too long");
        }
        return c < 0 && b.size() == 0 ? null : b.toString("UTF-8");
    }

    private static class Limited extends InputStream {
        private final InputStream in;
        long left;
        Limited(InputStream in, long n) { this.in = in; this.left = Math.max(0, n); }
        public int read() throws IOException {
            byte[] b = new byte[1];
            return read(b, 0, 1) < 0 ? -1 : b[0] & 255;
        }
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n > 0) left -= n;
            return n;
        }
    }

    private static final class Chunked extends InputStream {
        private final InputStream in;
        private long left;
        boolean done;
        Chunked(InputStream in) { this.in = in; }
        public int read() throws IOException {
            byte[] b = new byte[1];
            return read(b, 0, 1) < 0 ? -1 : b[0] & 255;
        }
        public int read(byte[] b, int off, int len) throws IOException {
            if (done) return -1;
            if (left == 0) {
                String line = readLine(in);
                if (line != null && line.length() == 0) line = readLine(in);
                if (line == null) throw new EOFException();
                left = Long.parseLong(line.split(";")[0].trim(), 16);
                if (left == 0) {
                    while ((line = readLine(in)) != null && line.length() > 0) { }
                    done = true;
                    return -1;
                }
            }
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n < 0) throw new EOFException();
            left -= n;
            return n;
        }
    }
}
