package com.ferry.sftp;

import android.app.Activity;
import android.content.Intent;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;
import com.ferry.sftp.net.Subs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class InAppStream {
    static final String SERVER = "playbackServer", PATH = "playbackPath";

    private InAppStream() {}

    static void open(Activity activity, Server server, String path) {
        open(activity, server, path, -1, false, false);
    }

    static void open(Activity activity, Server server, String path, int request, boolean previous, boolean next) {
        Ui.toast(activity, "스트리밍 준비 중…");
        App.io(() -> {
            try {
                RemoteClient client = App.connected(activity, server);
                RemoteEntry media = client.stat(path);
                if (media == null || media.dir) throw new IOException("파일이 이동되었거나 삭제됐어요");
                if (media.link) {
                    for (RemoteEntry entry : client.list(Paths.parent(media.path))) {
                        if (entry.name.equals(media.name)) {
                            media = entry;
                            break;
                        }
                    }
                    if (media.dir) throw new IOException("폴더는 재생할 수 없어요");
                }
                String url = App.STREAMS.register(client, media);
                ArrayList<String> names = new ArrayList<>();
                ArrayList<String> urls = new ArrayList<>();
                boolean subtitleError = false;
                try {
                    registerSubtitles(client, media, names, urls);
                } catch (IOException e) {
                    subtitleError = true;
                    android.util.Log.w("Ferry", "Unable to prepare streaming subtitles", e);
                }
                final boolean warnSubtitles = subtitleError;
                Intent player = new Intent(activity, PlayerActivity.class)
                        .putExtra(SERVER, server.id).putExtra(PATH, path)
                        .putExtra("galleryPrevious", previous).putExtra("galleryNext", next)
                        .putExtra("title", media.name).putExtra("url", url)
                        .putExtra("subNames", names.toArray(new String[0]))
                        .putExtra("subUrls", urls.toArray(new String[0]));
                App.ui(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    if (warnSubtitles) Ui.toast(activity, "같은 폴더의 자막을 모두 확인하지 못했어요");
                    try {
                        activity.startForegroundService(new Intent(activity, KeepAliveService.class));
                    } catch (IllegalStateException | SecurityException e) {
                        android.util.Log.w("Ferry", "Unable to start streaming foreground service", e);
                    }
                    if (request < 0) activity.startActivity(player);
                    else activity.startActivityForResult(player, request);
                });
            } catch (IOException e) {
                App.ui(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        Ui.toast(activity, "재생할 수 없어요: " + e.getMessage());
                    }
                });
            }
        });
    }

    private static void registerSubtitles(RemoteClient client, RemoteEntry media,
                                          List<String> names, List<String> urls) throws IOException {
        int dot = media.name.lastIndexOf('.');
        String base = (dot > 0 ? media.name.substring(0, dot) : media.name).toLowerCase(Locale.ROOT);
        for (RemoteEntry file : client.list(Paths.parent(media.path))) {
            if (file.dir || !Subs.isSubtitle(file.name)
                    || !file.name.toLowerCase(Locale.ROOT).startsWith(base + ".")) continue;
            urls.add(App.STREAMS.register(client, file));
            names.add(file.name);
            if (names.size() == 32) break;
        }
    }
}
