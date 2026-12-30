package com.ferry.sftp;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import com.ferry.sftp.net.Paths;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** SAF writes are staged as a new document; existing SD/USB files are never overwritten. */
final class LocalDestination {
    private static final String PREFS = "ferry-file-destinations", TREE = "tree";
    private LocalDestination() {}

    static String chosen(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TREE, "");
    }

    static void useDownloads(Context context) {
        if (!context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(TREE).commit()) {
            throw new IllegalStateException("저장 위치 설정을 저장하지 못했어요");
        }
    }

    static void choose(Context context, Intent result) throws IOException {
        Uri tree = result.getData();
        if (tree == null || !DocumentsContract.isTreeUri(tree)) throw new IOException("폴더를 선택하세요");
        int flags = result.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if ((flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0) throw new IOException("이 폴더에 쓰기 권한이 없어요");
        try {
            context.getContentResolver().takePersistableUriPermission(tree, flags);
            boolean persisted = false;
            for (UriPermission permission : context.getContentResolver().getPersistedUriPermissions()) {
                if (permission.getUri().equals(tree) && permission.isReadPermission() && permission.isWritePermission()) {
                    persisted = true;
                    break;
                }
            }
            if (!persisted) throw new IOException("이 제공자는 지속적인 읽기·쓰기 권한을 제공하지 않아요. 다른 폴더를 선택하세요");
            if (!context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(TREE, tree.toString()).commit()) {
                throw new IOException("저장 위치 설정을 저장하지 못했어요");
            }
        } catch (SecurityException denied) {
            throw new IOException("이 폴더의 지속적인 접근 권한을 얻지 못했어요", denied);
        }
    }

    static String root(Context context, String serverName) {
        String tree = chosen(context);
        return tree.isEmpty() ? "media:Download/Ferry/" + safe(serverName) : "tree:" + tree;
    }

    static String label(String destination) {
        int marker = destination.indexOf("\npartial:");
        if (marker >= 0) destination = destination.substring(0, marker);
        return destination.startsWith("media:") ? destination.substring(6)
                : destination.startsWith("tree:") ? "선택한 저장 폴더 · " + destination.substring(5) : destination;
    }

    static String child(Context context, String destination, String name) throws IOException {
        if (destination.startsWith("media:")) return destination + "/" + safe(name);
        if (!Paths.isFileName(name) || name.indexOf('\\') >= 0) throw new IOException("안전하지 않은 폴더 이름이에요");
        try {
            return "document:" + directory(context.getContentResolver(), treeDocument(destination), name);
        } catch (SecurityException denied) {
            throw new IOException("저장 폴더 접근 권한이 만료됐어요. 저장 위치를 다시 선택하세요", denied);
        }
    }

    static String publish(Context context, File file, String name, String destination, FileOperations.Check check)
            throws IOException {
        if (!Paths.isFileName(name) || name.indexOf('\\') >= 0) throw new IOException("사용할 수 없는 파일 이름이에요");
        check.run();
        ContentResolver resolver = context.getContentResolver();
        try {
            return destination.startsWith("media:") ? media(resolver, file, name, destination.substring(6), check)
                    : document(resolver, file, name, treeDocument(destination), check);
        } catch (SecurityException denied) {
            throw new IOException("저장 위치에 쓸 수 없어요. SD/USB 연결과 폴더 접근 권한을 확인하세요", denied);
        }
    }

    private static Uri treeDocument(String destination) throws IOException {
        if (destination.startsWith("document:")) return Uri.parse(destination.substring(9));
        if (!destination.startsWith("tree:")) throw new IOException("저장 위치 정보가 올바르지 않아요");
        Uri tree = Uri.parse(destination.substring(5));
        if (!DocumentsContract.isTreeUri(tree)) throw new IOException("저장 폴더 정보가 올바르지 않아요");
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
    }

    private static Uri find(ContentResolver resolver, Uri parent, String name) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent));
        try (Cursor cursor = resolver.query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (cursor == null) throw new IOException("저장 폴더의 파일 목록을 확인할 수 없어요");
            while (cursor.moveToNext()) {
                if (name.equals(cursor.getString(1))) {
                    return DocumentsContract.buildDocumentUriUsingTree(parent, cursor.getString(0));
                }
            }
        }
        return null;
    }

    private static Uri directory(ContentResolver resolver, Uri parent, String name) throws IOException {
        Uri existing = find(resolver, parent, name);
        if (existing != null) {
            try (Cursor cursor = resolver.query(existing, new String[]{DocumentsContract.Document.COLUMN_MIME_TYPE},
                    null, null, null)) {
                if (cursor == null || !cursor.moveToFirst()
                        || !DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(0))) {
                    throw new IOException("저장 위치에 같은 이름의 파일이 있어요: " + name);
                }
            }
            return existing;
        }
        Uri made = DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name);
        if (made == null) throw new IOException("저장 폴더를 만들 수 없어요");
        return made;
    }

    private static String document(ContentResolver resolver, File file, String name, Uri parent, FileOperations.Check check)
            throws IOException {
        String chosen = name;
        int dot = name.lastIndexOf('.');
        for (int i = 0; find(resolver, parent, chosen) != null; i++) {
            if (i >= 999) throw new IOException("사용 가능한 저장 이름을 찾을 수 없어요");
            chosen = (dot > 0 ? name.substring(0, dot) : name) + " (" + (i + 1) + ")"
                    + (dot > 0 ? name.substring(dot) : "");
        }
        Uri staging = DocumentsContract.createDocument(resolver, parent, Paths.mime(name),
                "Ferry-incomplete-" + java.util.UUID.randomUUID());
        if (staging == null) throw new IOException("저장 파일을 만들 수 없어요");
        boolean committed = false;
        try {
            copy(resolver, staging, file, check);
            check.run();
            if (find(resolver, parent, chosen) != null) throw new IOException("저장 이름이 다른 작업에서 사용됐어요");
            check.run();
            Uri complete = DocumentsContract.renameDocument(resolver, staging, chosen);
            if (complete == null) throw new IOException("이 제공자는 안전한 파일 이름 변경을 지원하지 않아요");
            committed = true;
            return complete.toString();
        } finally {
            if (!committed && !DocumentsContract.deleteDocument(resolver, staging)) {
                throw new IOException("미완료 저장 파일을 지우지 못했어요: " + staging);
            }
        }
    }

    private static String media(ContentResolver resolver, File file, String name, String relative, FileOperations.Check check)
            throws IOException {
        if (!relative.startsWith("Download/Ferry/") || relative.contains("/../") || relative.indexOf('\0') >= 0) {
            throw new IOException("안전하지 않은 다운로드 경로예요");
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, Paths.mime(name));
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relative);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri output = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (output == null) throw new IOException("다운로드 저장 위치를 만들 수 없어요");
        boolean committed = false;
        try {
            copy(resolver, output, file, check);
            check.run();
            ContentValues complete = new ContentValues();
            complete.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(output, complete, null, null) != 1) throw new IOException("다운로드 저장을 확정할 수 없어요");
            committed = true;
            return output.toString();
        } finally {
            if (!committed && resolver.delete(output, null, null) != 1) {
                throw new IOException("미완료 다운로드를 지우지 못했어요: " + output);
            }
        }
    }

    private static void copy(ContentResolver resolver, Uri target, File file, FileOperations.Check check) throws IOException {
        try (InputStream in = new FileInputStream(file); OutputStream out = resolver.openOutputStream(target, "w")) {
            if (out == null) throw new IOException("저장 파일에 쓸 수 없어요");
            byte[] bytes = new byte[64 * 1024];
            while (true) {
                check.run();
                int n = in.read(bytes);
                if (n < 0) break;
                out.write(bytes, 0, n);
            }
        }
    }

    private static String safe(String name) {
        String value = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return value.isEmpty() || value.equals(".") || value.equals("..") ? "server" : value;
    }
}
