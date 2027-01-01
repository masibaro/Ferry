package com.ferry.sftp.net;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Loopback HTTP server that proxies remote files with Range support so any player can stream them. */
public class StreamServer {
    private static final int MAX_CONNECTIONS = 12;
    private static final int MAX_HEADERS = 16 * 1024;
    private static class Item {
        RemoteClient client;
        String path, mime;
        long size;
        final Set<Socket> readers = new HashSet<>();
    }

    public final class Registration implements AutoCloseable {
        private final List<String> urls;

        private Registration(List<String> urls) { this.urls = urls; }

        public String url(int index) { return urls.get(index); }

        @Override public void close() {
            synchronized (StreamServer.this) {
                for (String url : urls) unregister(url);
            }
        }
    }

    private final Map<String, Item> items = new ConcurrentHashMap<>();
    private final Set<Socket> connections = ConcurrentHashMap.newKeySet();
    private final Semaphore slots = new Semaphore(MAX_CONNECTIONS);
    private final SecureRandom rnd = new SecureRandom();
    private volatile long lastActivity = System.currentTimeMillis();
    private ServerSocket socket;

    public synchronized void start() throws IOException {
        if (socket != null && !socket.isClosed()) return;
        socket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        final ServerSocket ss = socket;
        Thread t = new Thread(() -> {
            while (!ss.isClosed()) {
                try {
                    final Socket c = ss.accept();
                    synchronized (StreamServer.this) {
                        if (ss.isClosed() || !slots.tryAcquire()) {
                            c.close();
                            continue;
                        }
                        connections.add(c);
                    }
                    Thread h = new Thread(() -> handle(c), "stream-conn");
                    h.setDaemon(true);
                    h.start();
                } catch (IOException e) {
                    break;
                }
            }
        }, "stream-accept");
        t.setDaemon(true);
        t.start();
    }

    public synchronized void stop() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
            // already closed
        }
        socket = null;
        for (Socket connection : connections) {
            try { connection.close(); } catch (IOException ignored) { /* Already closed. */ }
        }
        items.clear();
    }

    public int activeConnections() {
        return MAX_CONNECTIONS - slots.availablePermits();
    }

    public long lastActivity() {
        return lastActivity;
    }

    public synchronized boolean stopIfIdle(long idleMs) {
        if (activeConnections() != 0
                || (hasItems() && System.currentTimeMillis() - lastActivity() <= idleMs)) return false;
        stop();
        return true;
    }

    public boolean hasItems() {
        return !items.isEmpty();
    }

    public synchronized String register(RemoteClient client, RemoteEntry e) throws IOException {
        start();
        byte[] b = new byte[12];
        rnd.nextBytes(b);
        StringBuilder tok = new StringBuilder();
        for (byte x : b) tok.append(String.format("%02x", x));
        Item it = new Item();
        it.client = client;
        it.path = e.path;
        it.size = e.size;
        it.mime = Paths.mime(e.name);
        items.put(tok.toString(), it);
        lastActivity = System.currentTimeMillis();
        return "http://127.0.0.1:" + socket.getLocalPort() + "/s/" + tok + "/"
                + URLEncoder.encode(e.name, "UTF-8").replace("+", "%20");
    }

    public synchronized Registration registerGroup(RemoteClient client, List<RemoteEntry> entries) throws IOException {
        List<String> urls = new ArrayList<>(entries.size());
        Registration registration = new Registration(urls);
        try {
            for (RemoteEntry entry : entries) urls.add(register(client, entry));
            return registration;
        } catch (IOException | RuntimeException e) {
            registration.close();
            throw e;
        }
    }

    public synchronized void unregister(String url) {
        int start = url.indexOf("/s/");
        int end = start < 0 ? -1 : url.indexOf('/', start + 3);
        Item item = end > 0 ? items.remove(url.substring(start + 3, end)) : null;
        if (item == null) return;
        for (Socket connection : item.readers) {
            try { connection.close(); } catch (IOException ignored) { /* Already closed. */ }
        }
    }

    private synchronized Item attach(String token, Socket connection) {
        Item item = items.get(token);
        if (item != null) item.readers.add(connection);
        return item;
    }

    private void handle(Socket c) {
        InputStream remote = null;
        Item it = null;
        boolean replied = false;
        try {
            c.setSoTimeout(10000);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.ISO_8859_1));
            int budget = MAX_HEADERS;
            String line = readLine(r, budget, deadline);
            if (line == null) return;
            budget -= line.length() + 2;
            String[] p = line.split(" ");
            if (p.length != 3 || (!"GET".equals(p[0]) && !"HEAD".equals(p[0]))) return;
            long from = -1, to = -1;
            String h;
            while ((h = readLine(r, budget, deadline)) != null && !h.isEmpty()) {
                budget -= h.length() + 2;
                if (h.regionMatches(true, 0, "range:", 0, 6)) {
                    String v = h.substring(6).trim();
                    if (v.regionMatches(true, 0, "bytes=", 0, 6)) {
                        int comma = v.indexOf(',', 6);
                        String[] se = v.substring(6, comma < 0 ? v.length() : comma).split("-", -1);
                        try {
                            if (!se[0].isEmpty()) from = Long.parseLong(se[0]);
                            if (se.length > 1 && !se[1].isEmpty()) to = Long.parseLong(se[1]);
                            if (se[0].isEmpty() && to >= 0) { // suffix range
                                from = -2;
                            }

                        } catch (NumberFormatException ignored) {
                            from = -1; to = -1;
                        }
                    }
                }
            }
            OutputStream out = c.getOutputStream();
            String[] parts = p.length > 1 ? p[1].split("/") : new String[0];
            it = parts.length >= 3 && parts[1].equals("s") ? attach(parts[2], c) : null;
            if (it == null) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes());
                return;
            }
            lastActivity = System.currentTimeMillis();
            long size = it.size;
            if (from == -2) { // bytes=-N
                from = Math.max(0, size - to);
                to = size - 1;
            }
            boolean ranged = from >= 0;
            if (!ranged) from = 0;
            if (to < 0 || to >= size) to = size - 1;
            if (ranged && (from >= size || to < from)) {
                out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + size
                        + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes());
                return;
            }
            long len = Math.max(0, to - from + 1);
            if (!"HEAD".equals(p[0]) && len > 0) remote = it.client.open(it.path, from);
            StringBuilder hdr = new StringBuilder(ranged ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            hdr.append("Content-Type: ").append(it.mime).append("\r\n");
            hdr.append("Accept-Ranges: bytes\r\n");
            hdr.append("Content-Length: ").append(len).append("\r\n");
            if (ranged) hdr.append("Content-Range: bytes ").append(from).append('-').append(to).append('/').append(size).append("\r\n");
            hdr.append("Connection: close\r\n\r\n");
            out.write(hdr.toString().getBytes(StandardCharsets.ISO_8859_1));
            replied = true;
            if ("HEAD".equals(p[0]) || len == 0) {
                out.flush();
                return;
            }
            byte[] buf = new byte[64 * 1024];
            long left = len;
            while (left > 0) {
                int n = remote.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) throw new java.io.EOFException("Remote file ended before the requested range");
                out.write(buf, 0, n);
                left -= n;
                lastActivity = System.currentTimeMillis();
            }
            out.flush();
        } catch (IOException error) {
            if (!replied && !c.isClosed()) {
                try {
                    c.getOutputStream().write(("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n"
                            + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                } catch (IOException closed) { /* The player may have cancelled the request. */ }
            }
        } finally {
            if (remote != null) {
                try { remote.close(); } catch (IOException ignored) { /* nothing */ }
            }
            try { c.close(); } catch (IOException ignored) { /* nothing */ }
            synchronized (this) {
                if (it != null) it.readers.remove(c);
                connections.remove(c);
                lastActivity = System.currentTimeMillis();
                slots.release();
            }
        }
    }

    private static String readLine(BufferedReader in, int budget, long deadline) throws IOException {
        StringBuilder line = new StringBuilder();
        while (budget-- > 0 && System.nanoTime() < deadline) {
            int ch = in.read();
            if (ch == -1) return null;
            if (ch == '\n') return line.toString();
            if (ch == '\r') {
                if (in.read() != '\n') throw new IOException("Invalid HTTP header line");
                return line.toString();
            }
            line.append((char) ch);
        }
        throw new IOException("HTTP request headers too large or too slow");
    }
}
