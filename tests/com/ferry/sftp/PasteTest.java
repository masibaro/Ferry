package com.ferry.sftp;
import org.junit.Test; import org.junit.runner.RunWith;
import org.robolectric.*; import org.robolectric.annotation.Config;
import android.content.*; import java.io.File; import java.util.*; import java.lang.reflect.Method;
import com.ferry.sftp.net.*; import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, manifest="AndroidManifest.xml", resourceDir="res")
public class PasteTest {
  @org.junit.Before public void resetState() {
    RuntimeEnvironment.getApplication().getSharedPreferences("ferry", Context.MODE_PRIVATE).edit().clear().commit();
    org.robolectric.util.ReflectionHelpers.setStaticField(Store.class, "instance", null);
    App.Clip.clear();
    App.dropAll();
  }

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
    RemoteEntry e = new LocalClient(root.getPath()).stat(new File(sub,"a.txt").getPath());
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
    service.startCommand(0, 2);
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
      android.app.Dialog previous = org.robolectric.shadows.ShadowDialog.getLatestDialog();
      paste.invoke(activity);
      await(() -> org.robolectric.shadows.ShadowDialog.getLatestDialog() != previous
          && org.robolectric.shadows.ShadowDialog.getLatestDialog() != null
          && org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing());
      click(org.robolectric.shadows.ShadowDialog.getLatestDialog(), "이름 뒤에 숫자 붙여서 저장");
      service.startCommand(0, 2);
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

  @Test public void contentVerificationSettingControlsBrowserCopies() throws Exception {
    Context context = RuntimeEnvironment.getApplication();
    Store store = Store.get(context);
    Server server = store.server("local");
    File root = new File(server.startPath);
    assertTrue(root.isDirectory() || root.mkdirs());
    for (boolean verify : new boolean[]{false, true}) {
      String stem = verify ? "verified" : "basic";
      File sourceFolder = new File(root, stem + "-source");
      assertTrue(sourceFolder.mkdirs());
      File source = new File(sourceFolder, stem + ".bin");
      File original = new File(root, stem + ".bin");
      java.nio.file.Files.write(source.toPath(), new byte[]{1, 2, 3});
      java.nio.file.Files.write(original.toPath(), new byte[]{9});
      LocalClient corrupting = new LocalClient(root.getPath()) {
        @Override public void upload(java.io.InputStream input, String path, Progress progress) throws java.io.IOException {
          java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
          byte[] buffer = new byte[64];
          for (int count; (count = input.read(buffer)) != -1;) data.write(buffer, 0, count);
          byte[] bytes = data.toByteArray();
          bytes[0] ^= 1;
          super.upload(new java.io.ByteArrayInputStream(bytes), path, progress);
        }
      };
      Map<String, RemoteClient> clients = org.robolectric.util.ReflectionHelpers.getStaticField(App.class, "CLIENTS");
      clients.put(server.id, corrupting);
      store.setPref("verify_transfer", verify ? 1 : 0);
      org.robolectric.android.controller.ActivityController<BrowserActivity> controller =
          Robolectric.buildActivity(BrowserActivity.class, new Intent().putExtra("id", "local")).setup();
      org.robolectric.android.controller.ServiceController<TransferService> service =
          Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
      try {
        BrowserActivity activity = controller.get();
        java.lang.reflect.Field cwd = BrowserActivity.class.getDeclaredField("cwd");
        cwd.setAccessible(true);
        await(() -> root.getPath().equals(cwd.get(activity)));
        App.Clip.set(server, Collections.singletonList(corrupting.stat(source.getPath())), false);
        android.app.Dialog previous = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        Method paste = BrowserActivity.class.getDeclaredMethod("paste");
        paste.setAccessible(true);
        paste.invoke(activity);
        await(() -> org.robolectric.shadows.ShadowDialog.getLatestDialog() != previous);
        click(org.robolectric.shadows.ShadowDialog.getLatestDialog(), "이름 뒤에 숫자 붙여서 저장");
        service.startCommand(0, 2);
        await(() -> !store.history().isEmpty() && store.history().get(0).name.equals(source.getName()));
        assertEquals(verify ? Store.Rec.FAILED : Store.Rec.DONE, store.history().get(0).status);
        assertEquals(!verify, new File(root, stem + " (1).bin").exists());
        assertArrayEquals(new byte[]{9}, java.nio.file.Files.readAllBytes(original.toPath()));
        assertArrayEquals(new byte[]{1, 2, 3}, java.nio.file.Files.readAllBytes(source.toPath()));
      } finally {
        service.destroy();
        controller.pause().stop().destroy();
        App.drop(server.id);
      }
    }
    store.setPref("verify_transfer", 0);
  }

  @Test public void aliasProfileClipboardCutDoesNotRemoveTheReplacement() throws Exception {
    Context context = RuntimeEnvironment.getApplication();
    Store store = Store.get(context);
    File root = new File(store.server(Server.LOCAL_ID).startPath);
    assertTrue(root.isDirectory() || root.mkdirs());
    File file = new File(root, "aliased.txt");
    java.nio.file.Files.write(file.toPath(), new byte[]{1, 2});
    Server alias = Server.local(root.getPath());
    alias.id = "local-alias-fixture";
    var browser = Robolectric.buildActivity(BrowserActivity.class, new Intent().putExtra("id", "local")).setup();
    var service = Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
    try {
      BrowserActivity activity = browser.get();
      java.lang.reflect.Field cwd = BrowserActivity.class.getDeclaredField("cwd");
      cwd.setAccessible(true);
      await(() -> root.getPath().equals(cwd.get(activity)));
      App.Clip.set(alias, Collections.singletonList(new LocalClient(root.getPath()).stat(file.getPath())), true);
      android.app.Dialog previous = org.robolectric.shadows.ShadowDialog.getLatestDialog();
      Method paste = BrowserActivity.class.getDeclaredMethod("paste");
      paste.setAccessible(true);
      paste.invoke(activity);
      await(() -> org.robolectric.shadows.ShadowDialog.getLatestDialog() != previous);
      click(org.robolectric.shadows.ShadowDialog.getLatestDialog(), "덮어쓰기");
      service.startCommand(0, 2);
      await(() -> !store.history().isEmpty());
      assertEquals(Store.Rec.FAILED, store.history().get(0).status);
      assertArrayEquals(new byte[]{1, 2}, java.nio.file.Files.readAllBytes(file.toPath()));
    } finally {
      service.destroy();
      browser.pause().stop().destroy();
      App.drop(alias.id);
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
