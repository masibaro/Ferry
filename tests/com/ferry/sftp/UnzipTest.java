package com.ferry.sftp;
import org.junit.Test; import org.junit.runner.RunWith;
import org.robolectric.*; import org.robolectric.annotation.Config;
import android.content.*; import java.io.*; import java.util.zip.*; import java.lang.reflect.Method;
import com.ferry.sftp.net.*; import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.XZOutputStream;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, manifest="/root/ferry/AndroidManifest.xml", resourceDir="/root/ferry/res")
public class UnzipTest {
  private void wait(int n) throws Exception { for (int i=0;i<n;i++){ Thread.sleep(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); } }
  private void zip(File f, String... pairs) throws Exception {
    try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f))) {
      for (int i = 0; i < pairs.length; i += 2) { z.putNextEntry(new ZipEntry(pairs[i])); if (!pairs[i].endsWith("/")) z.write(pairs[i+1].getBytes()); z.closeEntry(); }
    }
  }
  @Test public void unzip() throws Exception {
    Context ctx = RuntimeEnvironment.getApplication();
    App.drop(Server.LOCAL_ID);
    Server s = Store.get(ctx).server("local");
    File root = new File(s.startPath); root.mkdirs();
    zip(new File(root, "pack.zip"), "dir/", "", "dir/a.txt", "hello", "b.txt", "world");
    zip(new File(root, "evil.zip"), "first.txt", "valid", "../escape.txt", "x");
    BrowserActivity a = Robolectric.buildActivity(BrowserActivity.class, new Intent().putExtra("id","local")).setup().get();
    wait(30);
    Method m = BrowserActivity.class.getDeclaredMethod("unzip", RemoteEntry.class); m.setAccessible(true);
    m.invoke(a, new RemoteEntry("pack.zip", new File(root, "pack.zip").getPath(), false));
    org.robolectric.shadows.ShadowLooper.idleMainLooper();
    org.robolectric.android.controller.ServiceController<TransferService> service =
        Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
    wait(50);
    assertEquals("hello", new String(java.nio.file.Files.readAllBytes(new File(root, "pack/dir/a.txt").toPath())));
    assertEquals("world", new String(java.nio.file.Files.readAllBytes(new File(root, "pack/b.txt").toPath())));
    m.invoke(a, new RemoteEntry("pack.zip", new File(root, "pack.zip").getPath(), false));
    wait(50);
    assertTrue(new File(root, "pack (1)/b.txt").exists());
    m.invoke(a, new RemoteEntry("evil.zip", new File(root, "evil.zip").getPath(), false));
    wait(50);
    assertFalse(new File(root.getParentFile(), "escape.txt").exists());
    assertFalse(new File(root, "evil").exists());
    assertEquals(0, root.list((dir, name) -> name.startsWith("Ferry-transfer-")).length);
    service.destroy();
  }

  @Test public void selectionMenuCreatesZipWithoutOverwritingExistingArchive() throws Exception {
    Context context = RuntimeEnvironment.getApplication();
    App.drop(Server.LOCAL_ID);
    File root = new File(Store.get(context).server(Server.LOCAL_ID).startPath);
    File folder = new File(root, "자료");
    assertTrue(new File(folder, "empty").mkdirs());
    Files.write(new File(folder, "한글.txt").toPath(), new byte[]{1, 2});
    Files.write(new File(root, "note.txt").toPath(), new byte[]{3});
    File existing = new File(root, "backup.zip");
    Files.write(existing.toPath(), new byte[]{4});

    var browser = Robolectric.buildActivity(BrowserActivity.class, new Intent().putExtra("id", "local")).setup();
    var service = Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
    try {
      BrowserActivity activity = browser.get();
      var entries = BrowserActivity.class.getDeclaredField("entries");
      entries.setAccessible(true);
      for (int i = 0; i < 50 && ((java.util.List<?>) entries.get(activity)).size() < 3; i++) wait(1);
      var select = BrowserActivity.class.getDeclaredField("selected");
      select.setAccessible(true);
      @SuppressWarnings("unchecked") java.util.Set<String> selected = (java.util.Set<String>) select.get(activity);
      selected.add(folder.getPath());
      selected.add(new File(root, "note.txt").getPath());
      Method menu = BrowserActivity.class.getDeclaredMethod("selectionMore");
      menu.setAccessible(true);
      menu.invoke(activity);
      android.view.View sheet = org.robolectric.shadows.ShadowDialog.getLatestDialog().getWindow().getDecorView();
      ArrayList<android.view.View> matches = new ArrayList<>();
      sheet.findViewsWithText(matches, "ZIP으로 압축하기", android.view.View.FIND_VIEWS_WITH_TEXT);
      assertEquals(1, matches.size());
      assertTrue(((android.view.View) matches.get(0).getParent()).performClick());
      android.view.View dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog().getWindow().getDecorView();
      matches.clear();
      dialog.findViewsWithText(matches, "압축 파일.zip", android.view.View.FIND_VIEWS_WITH_TEXT);
      assertEquals(1, matches.size());
      ((android.widget.EditText) matches.get(0)).setText("backup");
      matches.clear();
      dialog.findViewsWithText(matches, "압축하기", android.view.View.FIND_VIEWS_WITH_TEXT);
      assertEquals(1, matches.size());
      assertTrue(matches.get(0).performClick());

      File created = new File(root, "backup (1).zip");
      for (int i = 0; i < 50 && !created.isFile(); i++) wait(1);
      try (ZipFile zip = new ZipFile(created)) {
        assertTrue(zip.getEntry("자료/empty/").isDirectory());
        assertArrayEquals(new byte[]{1, 2}, zip.getInputStream(zip.getEntry("자료/한글.txt")).readAllBytes());
        assertArrayEquals(new byte[]{3}, zip.getInputStream(zip.getEntry("note.txt")).readAllBytes());
      }
      assertArrayEquals(new byte[]{4}, Files.readAllBytes(existing.toPath()));
      assertArrayEquals(new byte[]{3}, Files.readAllBytes(new File(root, "note.txt").toPath()));
    } finally {
      service.destroy();
      browser.destroy();
    }
  }

  @Test public void extractsSevenZAndCompressedTarWithNestedPaths() throws Exception {
    File folder = Files.createTempDirectory(RuntimeEnvironment.getApplication().getCacheDir().toPath(), "formats").toFile();
    File seven = new File(folder, "book.7z");
    byte[] content = "안녕하세요".getBytes(StandardCharsets.UTF_8);
    try (SevenZOutputFile output = new SevenZOutputFile(seven)) {
      for (String name : new String[]{"nested/chapter.txt", "empty.txt"}) {
        SevenZArchiveEntry entry = new SevenZArchiveEntry();
        entry.setName(name);
        output.putArchiveEntry(entry);
        if (name.contains("/")) output.write(content);
        output.closeArchiveEntry();
      }
    }
    Map<String, byte[]> sevenFiles = contents(seven);
    assertEquals(2, sevenFiles.size());
    assertArrayEquals(content, sevenFiles.get("nested/chapter.txt"));
    assertArrayEquals(new byte[0], sevenFiles.get("empty.txt"));

    for (String suffix : new String[]{".tar", ".tar.gz", ".tar.bz2", ".tar.xz", ".tgz", ".tbz2", ".txz"}) {
      File tar = new File(folder, "book" + suffix);
      try (OutputStream raw = new FileOutputStream(tar);
           OutputStream decoded = compress(raw, suffix);
           TarArchiveOutputStream output = new TarArchiveOutputStream(decoded)) {
        TarArchiveEntry entry = new TarArchiveEntry("nested/chapter.txt");
        entry.setSize(content.length);
        output.putArchiveEntry(entry);
        output.write(content);
        output.closeArchiveEntry();
      }
      assertArrayEquals(suffix, content, contents(tar).get("nested/chapter.txt"));
    }
    for (String suffix : new String[]{".gz", ".bz2", ".xz"}) {
      File compressed = new File(folder, "chapter.txt" + suffix);
      try (OutputStream raw = new FileOutputStream(compressed); OutputStream stream = compress(raw, suffix)) {
        stream.write(content);
      }
      assertArrayEquals(suffix, content, contents(compressed).get("chapter.txt"));
    }
  }

  @Test public void rejectsTarLinksAndStopsWhenCancelled() throws Exception {
    File tar = File.createTempFile("ferry-link-", ".tar", RuntimeEnvironment.getApplication().getCacheDir());
    try (TarArchiveOutputStream output = new TarArchiveOutputStream(new FileOutputStream(tar))) {
      TarArchiveEntry link = new TarArchiveEntry("link", TarConstants.LF_SYMLINK);
      link.setLinkName("../outside");
      output.putArchiveEntry(link);
      output.closeArchiveEntry();
    }
    assertThrows(IOException.class, () -> contents(tar));
    assertThrows(RemoteClient.Cancelled.class, () -> ArchiveFiles.read(tar, tar.getName(), bytes -> false,
            (path, directory, data) -> fail("Cancelled extraction must not emit an entry")));
  }

  private static OutputStream compress(OutputStream raw, String suffix) throws IOException {
    if (suffix.endsWith(".gz") || suffix.equals(".tgz")) return new GZIPOutputStream(raw);
    if (suffix.endsWith(".bz2") || suffix.equals(".tbz2")) return new BZip2CompressorOutputStream(raw);
    if (suffix.endsWith(".xz") || suffix.equals(".txz")) return new XZOutputStream(raw, new LZMA2Options());
    return raw;
  }

  private static Map<String, byte[]> contents(File archive) throws IOException {
    Map<String, byte[]> files = new LinkedHashMap<>();
    ArchiveFiles.read(archive, archive.getName(), bytes -> true, (path, directory, data) -> {
      if (!directory) files.put(String.join("/", path), data.readAllBytes());
    });
    return files;
  }
}
