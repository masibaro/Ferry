package com.ferry.sftp;

import android.app.Activity;
import android.content.Intent;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;
import com.ferry.sftp.net.StreamServer;
import com.ferry.sftp.net.Subs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

final class InAppStream {
    static final String SERVER = "playbackServer", PATH = "playbackPath";

    private InAppStream() {}

    static void open(Activity activity, Server server, String path) {
        open(activity, server, path, -1, false, false);
    }

    static void open(Activity activity, Server server, String path, int request, boolean previous, boolean next) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        Intent player = new Intent(activity, PlayerActivity.class)
                .putExtra(SERVER, server.id).putExtra(PATH, path)
                .putExtra("galleryPrevious", previous).putExtra("galleryNext", next);
        if (request < 0) activity.startActivity(player);
        else activity.startActivityForResult(player, request);
    }

    static final class Source implements AutoCloseable {
        final String title, url;
        private final RemoteClient client;
        private final RemoteEntry media;
        private final StreamServer.Registration registration;
        private volatile boolean closed;
        private Subtitles subtitles;

        Source(RemoteClient client, RemoteEntry media, StreamServer.Registration registration) {
            this.client = client;
            this.media = media;
            this.registration = registration;
            title = media.name;
            url = registration.url(0);
        }

        Subtitles loadSubtitles() throws IOException {
            if (closed) return null;
            List<RemoteEntry> entries = findSubtitles(client, media);
            synchronized (this) {
                if (closed || entries.isEmpty()) return null;
                if (subtitles == null) subtitles = new Subtitles(entries, App.STREAMS.registerGroup(client, entries));
                return subtitles;
            }
        }

        @Override public synchronized void close() {
            closed = true;
            if (subtitles != null) subtitles.close();
            registration.close();
        }
    }

    static final class Subtitles implements AutoCloseable {
        final String[] names, urls;
        private final StreamServer.Registration registration;

        Subtitles(List<RemoteEntry> entries, StreamServer.Registration registration) {
            this.registration = registration;
            names = new String[entries.size()];
            urls = new String[names.length];
            for (int i = 0; i < names.length; i++) {
                names[i] = entries.get(i).name;
                urls[i] = registration.url(i);
            }
        }

        @Override public void close() { registration.close(); }
    }

    static Source prepare(Activity activity, Server server, String path, BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) return null;
        RemoteClient client = App.connected(activity, server);
        if (cancelled.getAsBoolean()) return null;
        RemoteEntry media = client.stat(path);
        if (media == null || media.dir) throw new IOException("파일이 이동되었거나 삭제됐어요");
        if (cancelled.getAsBoolean()) return null;
        if (media.link) {
            for (RemoteEntry entry : client.list(Paths.parent(media.path))) {
                if (entry.name.equals(media.name)) {
                    media = entry;
                    break;
                }
            }
            if (media.dir) throw new IOException("폴더는 재생할 수 없어요");
        }
        if (cancelled.getAsBoolean()) return null;
        return new Source(client, media, App.STREAMS.registerGroup(client, Collections.singletonList(media)));
    }

    static String subtitlePrefix(String videoName) {
        int dot = videoName.lastIndexOf('.');
        return (dot > 0 ? videoName.substring(0, dot) : videoName).toLowerCase(Locale.ROOT) + ".";
    }

    private static List<RemoteEntry> findSubtitles(RemoteClient client, RemoteEntry media) throws IOException {
        List<RemoteEntry> matching = new ArrayList<>();
        List<RemoteEntry> other = new ArrayList<>();
        String prefix = subtitlePrefix(media.name);
        for (RemoteEntry file : client.list(Paths.parent(media.path))) {
            if (file.dir || !Subs.isSubtitle(file.name)) continue;
            (file.name.toLowerCase(Locale.ROOT).startsWith(prefix) ? matching : other).add(file);
        }
        matching.addAll(other);
        return matching;
    }
}
