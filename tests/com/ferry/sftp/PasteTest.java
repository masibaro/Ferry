package com.ferry.sftp;
import org.junit.Test; import org.junit.runner.RunWith;
import org.robolectric.*; import org.robolectric.annotation.Config;
import android.content.*; import java.io.File; import java.util.*; import java.lang.reflect.Method;
import com.ferry.sftp.net.*; import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, manifest="/root/ferry/AndroidManifest.xml", resourceDir="/root/ferry/res")
public class PasteTest {
  @Test public void interruptedUploadDoesNotRemoveOriginal() throws Exception {
    File root = java.nio.file.Files.createTempDirectory(RuntimeEnvironment.getApplication().getCacheDir().toPath(), "upload").toFile();
    LocalClient client = new LocalClient(root.getAbsolutePath());
    File target = new File(root, "same.txt");
    java.nio.file.Files.write(target.toPath(), new byte[]{1, 2, 3});
    RemoteEntry original = client.stat(target.getAbsolutePath());
    try {
      RemoteClient.uploadEntry(new java.io.ByteArrayInputStream(new byte[]{4}), client, target.getAbsolutePath(),
        original, bytes -> bytes == 0);
      fail("Expected transfer cancellation");
    } catch (RemoteClient.Cancelled expected) {
      assertArrayEquals(new byte[]{1, 2, 3}, java.nio.file.Files.readAllBytes(target.toPath()));
      assertArrayEquals(new String[]{"same.txt"}, root.list());
    }
    RemoteClient.uploadEntry(new java.io.ByteArrayInputStream(new byte[]{4}), client, target.getAbsolutePath(),
      original, bytes -> true);
    assertArrayEquals(new byte[]{4}, java.nio.file.Files.readAllBytes(target.toPath()));
    assertArrayEquals(new String[]{"same.txt"}, root.list());
  }

  @Test public void uploadRestoresBackupIfPublishingFails() throws Exception {
    File root = java.nio.file.Files.createTempDirectory(RuntimeEnvironment.getApplication().getCacheDir().toPath(), "publish").toFile();
    File target = new File(root, "same.txt");
    java.nio.file.Files.write(target.toPath(), new byte[]{1, 2, 3});
    LocalClient client = new LocalClient(root.getAbsolutePath()) {
      private int renames;
      @Override public void rename(String from, String to) throws java.io.IOException {
        if (++renames == 2) throw new java.io.IOException("publish failed");
        super.rename(from, to);
      }
    };
    RemoteEntry original = client.stat(target.getAbsolutePath());
    java.io.IOException failure = assertThrows(java.io.IOException.class,
      () -> RemoteClient.uploadEntry(new java.io.ByteArrayInputStream(new byte[]{4}), client, target.getAbsolutePath(),
        original, bytes -> true));
    assertEquals("publish failed", failure.getMessage());
    assertArrayEquals(new byte[]{1, 2, 3}, java.nio.file.Files.readAllBytes(target.toPath()));
    assertArrayEquals(new String[]{"same.txt"}, root.list());
  }

  @Test public void paste() throws Exception {
    Context ctx = RuntimeEnvironment.getApplication();
    App.drop(Server.LOCAL_ID);
    Server s = Store.get(ctx).server("local");
    File root = new File(s.startPath); root.mkdirs();
    File sub = new File(root, "sub"); sub.mkdirs();
    java.nio.file.Files.write(new File(root,"a.txt").toPath(), "old".getBytes());
    java.nio.file.Files.write(new File(sub,"a.txt").toPath(), "new".getBytes());
    BrowserActivity a = Robolectric.buildActivity(BrowserActivity.class, new Intent().putExtra("id","local")).setup().get();
    for (int i=0;i<30;i++){ Thread.sleep(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); }
    java.lang.reflect.Field cwd = BrowserActivity.class.getDeclaredField("cwd");
    cwd.setAccessible(true);
    java.lang.reflect.Field state = BrowserActivity.class.getDeclaredField("stateText");
    state.setAccessible(true);
    assertEquals(((android.widget.TextView) state.get(a)).getText().toString(), root.getPath(), cwd.get(a));
    RemoteEntry e = new RemoteEntry("a.txt", new File(sub,"a.txt").getPath(), false);
    App.Clip.set(s, Arrays.asList(e), false);
    Method update = BrowserActivity.class.getDeclaredMethod("updatePending");
    update.setAccessible(true);
    update.invoke(a);
    Method p = BrowserActivity.class.getDeclaredMethod("paste"); p.setAccessible(true); p.invoke(a);
    for (int i=0;i<30 && org.robolectric.shadows.ShadowDialog.getLatestDialog()==null;i++){ Thread.sleep(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); }
    android.app.Dialog dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog();
    assertNotNull(org.robolectric.shadows.ShadowToast.getTextOfLatestToast(), dialog);
    assertTrue(App.Clip.has());
    assertEquals(android.view.View.VISIBLE, visibility(a, "pendingBar"));
    click(dialog, "이름 뒤에 숫자 붙여서 저장");
    assertFalse(App.Clip.has());
    assertEquals(android.view.View.GONE, visibility(a, "pendingBar"));
    assertEquals(android.view.View.VISIBLE, visibility(a, "taskBar"));
    org.robolectric.shadows.ShadowLooper.idleMainLooper();
    org.robolectric.android.controller.ServiceController<TransferService> service =
        Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
    for (int i=0;i<40;i++){ Thread.sleep(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); }
    assertEquals("old", new String(java.nio.file.Files.readAllBytes(new File(root,"a.txt").toPath())));
    assertTrue(new File(root,"a (1).txt").exists());
    App.Clip.set(s, Arrays.asList(e), false);
    p.invoke(a);
    for (int i=0;i<30 && org.robolectric.shadows.ShadowDialog.getLatestDialog()==dialog;i++){ Thread.sleep(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); }
    assertNotSame(dialog, org.robolectric.shadows.ShadowDialog.getLatestDialog());
    click(org.robolectric.shadows.ShadowDialog.getLatestDialog(), "덮어쓰기");
    for (int i=0;i<40;i++){ Thread.sleep(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); }
    assertEquals("new", new String(java.nio.file.Files.readAllBytes(new File(root,"a.txt").toPath())));
    Method m = BrowserActivity.class.getDeclaredMethod("showDrawer"); m.setAccessible(true); m.invoke(a);
    service.destroy();
    System.out.println("OK paste");
  }

  @Test public void folderHistoryKeepsPublishedPathsForCopyAndMove() throws Exception {
    Context ctx = RuntimeEnvironment.getApplication();
    App.drop(Server.LOCAL_ID);
    Store store = Store.get(ctx);
    Server s = store.server("local");
    File root = new File(s.startPath);
    assertTrue(root.isDirectory() || root.mkdirs());
    File from = new File(root, "from");
    File folder = new File(from, "folder");
    File nested = new File(folder, "nested");
    assertTrue(nested.mkdirs());
    java.nio.file.Files.write(new File(folder, "same.txt").toPath(), new byte[]{1});
    java.nio.file.Files.write(new File(nested, "same.txt").toPath(), new byte[]{2});
    RemoteEntry entry = new LocalClient(root.getPath()).stat(folder.getPath());
    RemoteEntry missing = new RemoteEntry("missing.txt", new File(from, "missing.txt").getPath(), false);
    BrowserActivity activity = Robolectric.buildActivity(BrowserActivity.class, new Intent().putExtra("id", "local")).setup().get();
    org.robolectric.android.controller.ServiceController<TransferService> service =
        Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
    try {
      java.lang.reflect.Field cwd = BrowserActivity.class.getDeclaredField("cwd");
      cwd.setAccessible(true);
      await(() -> root.getPath().equals(cwd.get(activity)));
      Method paste = BrowserActivity.class.getDeclaredMethod("paste");
      paste.setAccessible(true);

      App.Clip.set(s, Arrays.asList(entry, missing), false);
      paste.invoke(activity);
      await(() -> !store.history().isEmpty() && Store.Rec.FAILED.equals(store.history().get(0).status));
      Store.Rec copy = store.history().get(0);
      assertEquals("folder", copy.name);
      assertEquals(2, copy.fileCount);
      assertEquals(new HashSet<>(Arrays.asList("folder/same.txt", "folder/nested/same.txt")), new HashSet<>(copy.files));
      assertTrue(new File(root, "folder/nested/same.txt").isFile());
      assertFalse(new File(root, "missing.txt").exists());

      App.Clip.set(s, Collections.singletonList(entry), true);
      paste.invoke(activity);
      await(() -> org.robolectric.shadows.ShadowDialog.getLatestDialog() != null);
      click(org.robolectric.shadows.ShadowDialog.getLatestDialog(), "이름 뒤에 숫자 붙여서 저장");
      await(() -> Store.Rec.DONE.equals(store.history().get(0).status));
      Store.Rec move = store.history().get(0);
      assertEquals("folder", move.name);
      assertEquals(2, move.fileCount);
      assertEquals(new HashSet<>(Arrays.asList("folder (1)/same.txt", "folder (1)/nested/same.txt")), new HashSet<>(move.files));
      assertTrue(new File(root, "folder (1)/nested/same.txt").isFile());
      assertFalse(folder.exists());
    } finally {
      service.destroy();
    }
  }

  private int visibility(BrowserActivity activity, String name) throws Exception {
    java.lang.reflect.Field field = BrowserActivity.class.getDeclaredField(name);
    field.setAccessible(true);
    return ((android.view.View) field.get(activity)).getVisibility();
  }

  private interface Condition { boolean ready() throws Exception; }

  private void await(Condition condition) throws Exception {
    for (int i = 0; i < 100; i++) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper();
      if (condition.ready()) return;
      Thread.sleep(50);
    }
    fail("Timed out waiting for transfer state");
  }

  private void click(android.app.Dialog dialog, String label) {
    ArrayList<android.view.View> matches = new ArrayList<>();
    dialog.getWindow().getDecorView().findViewsWithText(matches, label, android.view.View.FIND_VIEWS_WITH_TEXT);
    assertEquals(1, matches.size());
    assertTrue(matches.get(0).performClick());
  }
}
