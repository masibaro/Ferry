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
        final String[] subtitleNames, subtitleUrls;
        final boolean subtitleError;
        private final StreamServer.Registration registration;

        Source(List<RemoteEntry> entries, StreamServer.Registration registration, boolean subtitleError) {
            this.registration = registration;
            this.subtitleError = subtitleError;
            title = entries.get(0).name;
            url = registration.url(0);
            subtitleNames = new String[entries.size() - 1];
            subtitleUrls = new String[subtitleNames.length];
            for (int i = 0; i < subtitleNames.length; i++) {
                subtitleNames[i] = entries.get(i + 1).name;
                subtitleUrls[i] = registration.url(i + 1);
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
        List<RemoteEntry> entries = new ArrayList<>();
        entries.add(media);
        boolean subtitleError = false;
        try {
            findSubtitles(client, media, entries);
        } catch (IOException e) {
            subtitleError = true;
            android.util.Log.w("Ferry", "Unable to prepare streaming subtitles", e);
        }
        if (cancelled.getAsBoolean()) return null;
        return new Source(entries, App.STREAMS.registerGroup(client, entries), subtitleError);
    }

    private static void findSubtitles(RemoteClient client, RemoteEntry media, List<RemoteEntry> entries) throws IOException {
        int dot = media.name.lastIndexOf('.');
        String base = (dot > 0 ? media.name.substring(0, dot) : media.name).toLowerCase(Locale.ROOT);
        for (RemoteEntry file : client.list(Paths.parent(media.path))) {
            if (file.dir || !Subs.isSubtitle(file.name)
                    || !file.name.toLowerCase(Locale.ROOT).startsWith(base + ".")) continue;
            entries.add(file);
            if (entries.size() == 33) break;
        }
    }
}
