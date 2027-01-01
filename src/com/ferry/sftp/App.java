package com.ferry.sftp;

import android.content.Context;
import android.app.Application;
import android.os.Handler;
import android.os.Looper;

import com.ferry.sftp.net.FtpClient;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;
import com.ferry.sftp.net.SftpClient;
import com.ferry.sftp.net.StreamServer;

import java.security.Security;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Process-wide singletons: executors, live connections, in-app clipboard, stream server. */
final class App {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newCachedThreadPool();
    private static final ExecutorService QUEUE = Executors.newSingleThreadExecutor();
    private static final Map<String, RemoteClient> CLIENTS = new HashMap<>();
    private static boolean initialized;
    private static boolean sshProviderReady;
    static final StreamServer STREAMS = new StreamServer();

    private static synchronized void ensureSshProvider() {
        if (sshProviderReady) return;
        // Android's bundled "BC" lacks Ed25519 and friends; swap in the full one that ships with the app.
        try {
            Security.removeProvider("BC");
            Security.insertProviderAt(new org.bouncycastle.jce.provider.BouncyCastleProvider(), 1);
        } catch (Throwable ignored) {
            // JSch falls back to the platform providers
        }
        sshProviderReady = true;
    }

    private App() {}

    static synchronized void initialize(Context context) {
        if (initialized) return;
        Context application = context.getApplicationContext();
        Diagnostics.initialize(application);
        Store.get(application);
        if (application instanceof Application) Privacy.initialize((Application) application);
        initialized = true;
    }

    static void io(Runnable r) {
        IO.execute(r);
    }

    static void queue(Runnable r) {
        QUEUE.execute(r);
    }

    static void ui(Runnable r) {
        MAIN.post(r);
    }

    static void uiDelayed(Runnable r, long ms) {
        MAIN.postDelayed(r, ms);
    }

    static void cancelUi(Runnable r) {
        MAIN.removeCallbacks(r);
    }

    static RemoteClient newClient(Context c, Server s) {
        initialize(c);
        if (s.isLocal()) return new com.ferry.sftp.net.LocalClient(s.startPath);
        if (Server.DROPBOX.equals(s.protocol)) return new com.ferry.sftp.net.DropboxClient(s.host, s.password);
        if (Server.GDRIVE.equals(s.protocol)) return new com.ferry.sftp.net.DriveClient(s.host, s.passphrase, s.password);
        if (Server.SFTP.equals(s.protocol)) {
            ensureSshProvider();
            return new SftpClient(s, Store.get(c));
        }
        return new FtpClient(s);
    }

    static synchronized RemoteClient client(Context c, Server s) {
        RemoteClient rc = CLIENTS.get(s.id);
        if (rc == null) {
            rc = newClient(c, s);
            CLIENTS.put(s.id, rc);
        }
        return rc;
    }

    /** A connected client for the server, reconnecting when the session dropped. */
    static RemoteClient connected(Context c, Server s) throws java.io.IOException {
        if (s.credentialsError != null) throw new java.io.IOException(s.credentialsError);
        RemoteClient rc = client(c, s);
        if (!rc.isConnected()) rc.connect();
        return rc;
    }

    static void drop(String serverId) {
        RemoteClient rc;
        synchronized (App.class) { rc = CLIENTS.remove(serverId); }
        if (rc != null) rc.close();
    }

    static void dropAll() {
        List<RemoteClient> clients;
        synchronized (App.class) {
            clients = new ArrayList<>(CLIENTS.values());
            CLIENTS.clear();
        }
        for (RemoteClient rc : clients) rc.close();
    }

    /** In-app copy/cut buffer shared across servers. */
    static final class Clip {
        static final List<RemoteEntry> items = new ArrayList<>();
        static Server server;
        static boolean cut;
        static int revision;

        private Clip() {}

        static void set(Server s, List<RemoteEntry> e, boolean cut) {
            revision++;
            items.clear();
            items.addAll(e);
            server = s;
            Clip.cut = cut;
        }

        static void clear() {
            revision++;
            items.clear();
            server = null;
        }

        static boolean has() {
            return !items.isEmpty() && server != null;
        }
    }
}
