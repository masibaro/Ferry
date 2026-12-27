package com.ferry.sftp;
import org.junit.Test; import org.junit.runner.RunWith;
import org.robolectric.*; import org.robolectric.annotation.Config;
import android.content.*; import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, manifest="/root/ferry/AndroidManifest.xml", resourceDir="/root/ferry/res")
public class XferTest {
  @Test public void hist() throws Exception {
    Context ctx = RuntimeEnvironment.getApplication();
    Store.get(ctx).clearHistory();
    Transfers.run(ctx, "복사", "srv", t -> { t.count=2; t.idx=1; t.current="a.txt"; t.total=100; t.done=100; }, null);
    Transfers.run(ctx, "삭제", "srv", t -> { throw new java.io.IOException("boom"); }, null);
    org.robolectric.shadows.ShadowLooper.idleMainLooper();
    org.robolectric.android.controller.ServiceController<TransferService> service =
        Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
    for (int i=0;i<50 && Store.get(ctx).history().size()<2;i++) Thread.sleep(100);
    java.util.List<Store.Rec> h = Store.get(ctx).history();
    assertEquals(2, h.size());
    assertEquals("failed", h.get(0).status); assertEquals("boom", h.get(0).error);
    assertEquals("done", h.get(1).status); assertEquals(100, h.get(1).bytes);
    Robolectric.buildActivity(HistoryActivity.class).setup();
    Robolectric.buildActivity(ServerListActivity.class).setup();
    Robolectric.buildActivity(BrowserActivity.class, new Intent().putExtra("id","x")).setup();
    service.destroy();
    System.out.println("OK xfer");
  }
}
