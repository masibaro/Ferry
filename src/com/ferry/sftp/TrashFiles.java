package com.ferry.sftp;

import android.content.Context;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

/** Same-parent trash avoids cross-filesystem moves; a durable local index is written before the rename. */
final class TrashFiles {
    static final String DIRECTORY = ".Ferry-trash";
    private TrashFiles() {}

    static final class Item {
        final String id, serverId, original, stored, name;
        final long time;
        final File index;

        Item(File index, Properties p) throws IOException {
            this.index = index;
            id = require(p, "id");
            serverId = require(p, "server");
            original = require(p, "original");
            stored = require(p, "stored");
            name = require(p, "name");
            try {
                time = Long.parseLong(require(p, "time"));
                if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException();
            } catch (IllegalArgumentException bad) {
                throw new IOException("휴지통 복구 정보가 올바르지 않아요", bad);
            }
            String root = Paths.parent(original);
            if (!Paths.isFileName(name) || !original.equals(Paths.join(root, name))
                    || !stored.equals(Paths.join(Paths.join(Paths.join(root, DIRECTORY), id), name))) {
                throw new IOException("휴지통 경로가 올바르지 않아요");
            }
        }
    }

    static boolean eligible(Server server, RemoteEntry entry) {
        if (server.isCloud() || entry.path.equals("/") || !Paths.isFileName(entry.name)) return false;
        return !entry.path.equals(server.startPath) && !insideTrash(entry.path);
    }

    private static boolean insideTrash(String path) {
        for (String part : path.split("/")) if (part.equals(DIRECTORY)) return true;
        return false;
    }

    private static File base(Context context) throws IOException {
        File base = new File(context.getFilesDir(), "trash-index");
        if (!base.isDirectory() && !base.mkdirs()) throw new IOException("휴지통 복구 기록을 저장할 수 없어요");
        return base;
    }

    static List<Item> list(Context context, String serverId) throws IOException {
        File[] files = base(context).listFiles((dir, name) -> name.endsWith(".properties"));
        if (files == null) throw new IOException("휴지통 복구 기록을 읽을 수 없어요");
        List<Item> items = new ArrayList<>();
        for (File file : files) {
            Properties p = new Properties();
            try (FileInputStream input = new FileInputStream(file)) { p.load(input); }
            Item item = new Item(file, p);
            if (item.serverId.equals(serverId)) items.add(item);
        }
        items.sort((a, b) -> Long.compare(b.time, a.time));
        return items;
    }

    static Item move(Context context, Server server, RemoteClient client, RemoteEntry entry,
                     FileOperations.Check check) throws IOException {
        if (!eligible(server, entry)) throw new IOException("이 항목은 안전한 휴지통 이동을 지원하지 않아요");
        check.run();
        if (!FileOperations.same(client.stat(entry.path), entry)) throw new IOException("원본 항목이 변경됐어요");
        String root = Paths.parent(entry.path);
        String trash = Paths.child(root, DIRECTORY);
        RemoteEntry directory = client.stat(trash);
        if (directory == null) client.mkdir(trash);
        else if (!directory.dir || directory.link) throw new IOException("휴지통 경로가 일반 폴더가 아니에요");
        String id = UUID.randomUUID().toString();
        String slot = Paths.child(trash, id);
        client.mkdir(slot);
        String target = Paths.child(slot, entry.name);
        Properties p = new Properties();
        p.setProperty("id", id);
        p.setProperty("server", server.id);
        p.setProperty("original", entry.path);
        p.setProperty("stored", target);
        p.setProperty("name", entry.name);
        p.setProperty("time", Long.toString(System.currentTimeMillis()));
        File index = new File(base(context), id + ".properties");
        Item item = new Item(index, p);
        try {
            write(index, p);
            check.run();
            if (client.exists(target) || !FileOperations.same(client.stat(entry.path), entry)) {
                throw new IOException("원본 또는 휴지통 경로가 변경됐어요");
            }
            client.rename(entry.path, target);
            return item;
        } catch (IOException | RuntimeException error) {
            // A connection failure can hide a committed rename. Keep the index whenever its outcome is uncertain.
            try {
                if (client.stat(target) == null && client.stat(entry.path) != null) {
                    java.nio.file.Files.deleteIfExists(index.toPath());
                    client.deleteEmptyDir(slot);
                }
            } catch (IOException | RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw new IOException("휴지통으로 옮길 수 없어요. 영구 삭제는 별도로 선택하세요. 복구 경로: " + target, error);
        }
    }

    static String restore(RemoteClient client, Item item, boolean keepBoth, FileOperations.Check check) throws IOException {
        check.run();
        RemoteEntry saved = client.stat(item.stored);
        if (saved == null) throw new IOException("휴지통 항목이 없어요. 원래 경로와 서버 휴지통을 확인하세요: " + item.original);
        RemoteEntry parent = client.stat(Paths.parent(item.original));
        if (parent == null || !parent.dir || parent.link) throw new IOException("원래 폴더를 사용할 수 없어요: " + Paths.parent(item.original));
        String target = item.original;
        if (client.exists(target)) {
            if (!keepBoth) throw new IOException("원래 경로가 사용 중이에요. 다른 이름으로 복원을 선택하세요");
            target = FileOperations.unique(client, Paths.parent(target), item.name);
        }
        check.run();
        if (client.exists(target)) throw new IOException("복원할 경로에 새 항목이 생겼어요");
        client.rename(item.stored, target);
        cleanup(client, item);
        return target;
    }

    static void remove(RemoteClient client, Item item, FileOperations.Check check) throws IOException {
        check.run();
        RemoteEntry saved = client.stat(item.stored);
        if (saved == null) throw new IOException("휴지통에서 항목을 찾을 수 없어요");
        FileOperations.delete(client, saved, check, path -> {});
        cleanup(client, item);
    }

    private static void cleanup(RemoteClient client, Item item) throws IOException {
        try {
            client.deleteEmptyDir(Paths.parent(item.stored));
            java.nio.file.Files.deleteIfExists(item.index.toPath());
        } catch (IOException error) {
            throw new IOException("작업은 완료됐지만 휴지통 기록을 정리하지 못했어요: " + item.stored, error);
        }
    }

    private static void write(File index, Properties p) throws IOException {
        File staged = new File(index.getParentFile(), index.getName() + ".new");
        try (FileOutputStream out = new FileOutputStream(staged)) {
            p.store(out, "Ferry trash restore index");
            out.getFD().sync();
        }
        java.nio.file.Files.move(staged.toPath(), index.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    private static String require(Properties p, String key) throws IOException {
        String value = p.getProperty(key);
        if (value == null || value.isEmpty()) throw new IOException("휴지통 복구 기록이 누락됐어요");
        return value;
    }
}
