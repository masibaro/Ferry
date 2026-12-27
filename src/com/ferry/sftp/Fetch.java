package com.ferry.sftp;

import android.content.Context;

import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.Server;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.FileOutputStream;
import java.util.function.BooleanSupplier;

/** Downloads one remote file into the app cache for the in-app viewers. */
final class Fetch {
    private Fetch() {}

    static File toCache(Context c, Server server, String path, long limit, String suffix, BooleanSupplier abort)
            throws IOException {
        return toCache(c, server, path, limit, suffix, abort, null);
    }

    static File toCache(Context c, Server server, String path, long limit, String suffix, BooleanSupplier abort,
            java.util.function.LongConsumer progress) throws IOException {
        RemoteClient client = App.connected(c, server);
        File temp = CacheFiles.temp(c, "view-", suffix);
        boolean finished = false;
        try {
            try (InputStream in = client.open(path, 0); OutputStream out = new FileOutputStream(temp)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (abort.getAsBoolean()) throw new IOException("취소됨");
                    total += n;
                    if (total > limit) throw new IOException("파일이 너무 커서 열 수 없어요");
                    out.write(buffer, 0, n);
                    if (progress != null) progress.accept(total);
                }
            }
            if (abort.getAsBoolean()) throw new IOException("취소됨");
            finished = true;
            return temp;
        } finally {
            if (!finished) CacheFiles.remove(temp);
        }
    }
}
