package com.ferry.sftp;
import org.junit.Test; import org.junit.runner.RunWith;
import org.robolectric.*; import org.robolectric.annotation.Config;
import android.content.*; import java.io.*; import java.util.zip.*; import java.lang.reflect.Method;
import com.ferry.sftp.net.*; import static org.junit.Assert.*;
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
    zip(new File(root, "evil.zip"), "../escape.txt", "x");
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
    assertFalse(new File(root, "evil/escape.txt").exists());
    service.destroy();
  }
}
