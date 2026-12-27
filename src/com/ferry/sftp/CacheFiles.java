package com.ferry.sftp;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;

final class CacheFiles {
    private static final Set<File> ACTIVE = new HashSet<>();

    private CacheFiles() {}

    static synchronized File temp(Context context, String prefix, String suffix) throws IOException {
        File file = File.createTempFile(prefix, suffix, context.getCacheDir());
        ACTIVE.add(file);
        return file;
    }

    static synchronized File directory(File directory) throws IOException {
        Files.createDirectory(directory.toPath());
        ACTIVE.add(directory);
        return directory;
    }

    static synchronized void release(File file) {
        ACTIVE.remove(file);
    }

    static synchronized void remove(File file) {
        if (file == null) return;
        ACTIVE.remove(file);
        erase(file);
    }

    static synchronized long clear(File root) {
        long removed = 0;
        File[] children = root.listFiles();
        if (children != null) for (File child : children) {
            removed += child.getName().equals("share") ? clearExpiredShares(child) : erase(child);
        }
        return removed;
    }

    static synchronized long clearExpiredShares(File root) {
        long removed = 0;
        File[] children = root.listFiles();
        long expiry = System.currentTimeMillis() - 24 * 60 * 60 * 1000L;
        if (children != null) for (File child : children) {
            if (child.lastModified() < expiry) removed += erase(child);
        }
        return removed;
    }

    private static long erase(File file) {
        if (ACTIVE.contains(file)) return 0;
        long removed = 0;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) removed += erase(child);
        long size = file.isFile() ? file.length() : 0;
        if (file.delete()) removed += size;
        else if (file.exists() && (children == null || children.length == 0)) Log.w("Ferry", "Unable to clear cache entry");
        return removed;
    }
}
