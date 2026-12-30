package com.ferry.sftp;

import android.content.res.AssetManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Reads only bundled notices extracted by the build; never reads user files or uses the network. */
final class ThirdPartyNotices {
    private ThirdPartyNotices() {}

    static List<String> files(AssetManager assets) throws IOException {
        List<String> files = new ArrayList<>();
        collect(assets, "third-party", 0, files);
        Collections.sort(files);
        return files;
    }

    private static void collect(AssetManager assets, String root, int depth, List<String> files) throws IOException {
        if (depth > 4 || files.size() > 200) throw new IOException("라이선스 목록이 너무 커요.");
        String[] children = assets.list(root);
        if (children == null) return;
        for (String child : children) {
            String path = root + "/" + child;
            String[] nested = assets.list(path);
            if (nested != null && nested.length > 0) collect(assets, path, depth + 1, files);
            else files.add(path);
        }
    }

    static String read(AssetManager assets, String path) throws IOException {
        if (!path.startsWith("third-party/") || path.contains("..")) throw new IOException("올바르지 않은 라이선스 경로예요.");
        try (InputStream input = assets.open(path); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int n; (n = input.read(buffer)) != -1;) {
                if (output.size() + n > 512 * 1024) throw new IOException("라이선스 문서가 너무 커요.");
                output.write(buffer, 0, n);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
