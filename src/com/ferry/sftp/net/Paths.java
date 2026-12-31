package com.ferry.sftp.net;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class Paths {
    private Paths() {}

    public static boolean isFileName(String name) {
        return name != null && !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\0') < 0
                && name.indexOf('\r') < 0 && name.indexOf('\n') < 0;
    }

    public static String child(String dir, String name) throws IOException {
        if (!isFileName(name)) throw new IOException("사용할 수 없는 파일 이름이에요");
        return join(dir, name);
    }

    public static String join(String dir, String name) {
        if (dir.isEmpty() || dir.equals("/")) return "/" + name;
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }

    public static String parent(String path) {
        if (path.length() <= 1) return "/";
        String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int i = p.lastIndexOf('/');
        return i <= 0 ? "/" : p.substring(0, i);
    }

    public static String name(String path) {
        String p = path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path;
        int i = p.lastIndexOf('/');
        return i < 0 ? p : p.substring(i + 1);
    }

    /** Cumulative segments: "/a/b" -> ["/", "/a", "/a/b"]. */
    public static List<String> chain(String path) {
        List<String> out = new ArrayList<>();
        out.add("/");
        String cur = "";
        for (String seg : path.split("/")) {
            if (seg.isEmpty()) continue;
            cur = cur + "/" + seg;
            out.add(cur);
        }
        return out;
    }

    public static String mime(String name) {
        String n = name.toLowerCase();
        int i = n.lastIndexOf('.');
        String e = i < 0 ? "" : n.substring(i + 1);
        switch (e) {
            case "mp4": case "m4v": return "video/mp4";
            case "mkv": return "video/x-matroska";
            case "webm": return "video/webm";
            case "mov": return "video/quicktime";
            case "avi": return "video/x-msvideo";
            case "3gp": return "video/3gpp";
            case "ts": return "video/mp2t";
            case "mp3": return "audio/mpeg";
            case "m4a": case "aac": return "audio/mp4";
            case "flac": return "audio/flac";
            case "wav": return "audio/wav";
            case "ogg": case "opus": return "audio/ogg";
            case "jpg": case "jpeg": return "image/jpeg";
            case "png": return "image/png";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "heic": return "image/heic";
            case "heif": return "image/heif";
            case "bmp": return "image/bmp";
            case "pdf": return "application/pdf";
            case "apk": return "application/vnd.android.package-archive";
            case "txt": case "log": case "md": case "conf": case "ini": case "sh": case "json": case "xml": case "yml": case "yaml":
                return "text/plain";
            case "html": case "htm": return "text/html";
            case "zip": return "application/zip";
            default: return "application/octet-stream";
        }
    }

    public static boolean isMedia(String name) {
        String m = mime(name);
        return m.startsWith("video/") || m.startsWith("audio/");
    }
}
