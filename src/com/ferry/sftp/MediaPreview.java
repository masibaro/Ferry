package com.ferry.sftp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.media.MediaMetadataRetriever;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class MediaPreview {
    private static final long IMAGE_LIMIT = 40L * 1024 * 1024;
    private static final ThreadPoolExecutor THUMBNAILS = new ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), new ThreadPoolExecutor.DiscardOldestPolicy());
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
    };

    static {
        THUMBNAILS.allowCoreThreadTimeOut(true);
    }

    private MediaPreview() {}

    static boolean image(RemoteEntry entry) {
        return !entry.dir && Paths.mime(entry.name).startsWith("image/");
    }

    static boolean video(RemoteEntry entry) {
        return !entry.dir && Paths.mime(entry.name).startsWith("video/");
    }

    static boolean supports(RemoteEntry entry) {
        return image(entry) || video(entry);
    }

    static void thumbnail(ImageView view, Server server, RemoteEntry entry) {
        view.setImageDrawable(null);
        view.setVisibility(ImageView.GONE);
        view.setTag(null);
        if (!supports(entry)) return;
        String key = key(server, entry);
        view.setTag(key);
        Bitmap cached = CACHE.get(key);
        if (cached != null) {
            show(view, cached);
            return;
        }

        Context context = view.getContext().getApplicationContext();
        THUMBNAILS.execute(() -> {
            try {
                Bitmap bitmap = CACHE.get(key);
                if (bitmap == null) {
                    bitmap = load(context, server, entry, 320, () -> false);
                    CACHE.put(key, bitmap);
                }
                Bitmap result = bitmap;
                App.ui(() -> {
                    if (key.equals(view.getTag())) show(view, result);
                });
            } catch (IOException | RuntimeException e) {
                Log.d("Ferry", "Thumbnail unavailable", e);
            }
        });
    }

    static Bitmap cachedThumbnail(Server server, RemoteEntry entry) {
        return CACHE.get(key(server, entry));
    }

    private static String key(Server server, RemoteEntry entry) {
        return server.id + '\0' + entry.path + '\0' + entry.size + '\0' + entry.mtime;
    }

    private static void show(ImageView view, Bitmap bitmap) {
        view.setImageBitmap(bitmap);
        view.setVisibility(ImageView.VISIBLE);
    }

    static Bitmap load(Context context, Server server, RemoteEntry entry, int edge, BooleanSupplier obsolete)
            throws IOException {
        if (obsolete.getAsBoolean()) throw new RemoteClient.Cancelled();
        RemoteClient client = App.connected(context, server);
        if (video(entry)) return displayable(videoFrame(client, entry, edge), edge);
        if (!image(entry) || entry.size > IMAGE_LIMIT) throw new IOException("미리보기 용량 한도를 넘었거나 지원하지 않는 형식이에요");
        File temp = CacheFiles.temp(context, "preview-", ".image");
        try {
            try (InputStream input = client.open(entry.path, 0); FileOutputStream output = new FileOutputStream(temp)) {
                byte[] buffer = new byte[32 * 1024];
                long total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (obsolete.getAsBoolean()) throw new RemoteClient.Cancelled();
                    total += count;
                    if (total > IMAGE_LIMIT) throw new IOException("이미지가 너무 커서 미리볼 수 없어요");
                    output.write(buffer, 0, count);
                }
            }
            if (obsolete.getAsBoolean()) throw new RemoteClient.Cancelled();
            return displayable(decodeImage(temp, edge), edge);
        } finally {
            CacheFiles.remove(temp);
        }
    }

    /** Plain 8-bit software bitmap within the edge limit, so any GPU or color-space quirk cannot blank the view. */
    static Bitmap displayable(Bitmap source, int edge) {
        int longest = Math.max(source.getWidth(), source.getHeight());
        boolean plain = source.getConfig() == Bitmap.Config.ARGB_8888 && !source.isRecycled();
        if (plain && longest <= edge) return source;
        double scale = Math.min(1.0, edge / (double) longest);
        Bitmap copy = Bitmap.createBitmap(Math.max(1, (int) Math.round(source.getWidth() * scale)),
                Math.max(1, (int) Math.round(source.getHeight() * scale)), Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(copy);
        canvas.drawBitmap(source, null, new android.graphics.Rect(0, 0, copy.getWidth(), copy.getHeight()),
                new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        Log.d("Ferry", "Normalized preview " + source.getWidth() + "x" + source.getHeight() + " " + source.getConfig()
                + " -> " + copy.getWidth() + "x" + copy.getHeight());
        return copy;
    }

    private static Bitmap decodeImage(File file, int edge) throws IOException {
        try {
            Bitmap bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, source) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                double scale = Math.min(1.0, edge / (double) Math.max(width, height));
                decoder.setTargetSize(Math.max(1, (int) Math.round(width * scale)),
                        Math.max(1, (int) Math.round(height * scale)));
            });
            if (bitmap != null) return bitmap;
            throw new IOException("이미지 디코더가 미리보기를 반환하지 않았어요");
        } catch (IOException | RuntimeException error) {
            Log.d("Ferry", "Using fallback image decoder", error);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), options);
            if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("이미지를 읽을 수 없어요", error);
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            int longest = Math.max(options.outWidth, options.outHeight);
            while (longest / options.inSampleSize > edge) options.inSampleSize *= 2;
            Bitmap bitmap = BitmapFactory.decodeFile(file.getPath(), options);
            if (bitmap == null) throw new IOException("이미지를 읽을 수 없어요", error);
            return bitmap;
        }
    }

    private static Bitmap videoFrame(RemoteClient client, RemoteEntry entry, int edge) throws IOException {
        String url = App.STREAMS.register(client, entry);
        try (MediaMetadataRetriever media = new MediaMetadataRetriever()) {
            media.setDataSource(url, Collections.emptyMap());
            Bitmap frame = media.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, edge, edge);
            if (frame == null) throw new IOException("동영상 썸네일을 만들 수 없어요");
            return frame;
        } finally {
            App.STREAMS.unregister(url);
        }
    }
}
