package com.ferry.sftp;

import android.view.ViewGroup;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "AndroidManifest.xml", resourceDir = "res")
public class StartupTest {
    @Test public void launcherSurvivesRecreation() {
        try (ActivityController<ServerListActivity> controller =
                Robolectric.buildActivity(ServerListActivity.class).setup()) {
            assertContent(controller.get());
            controller.recreate();
            assertContent(controller.get());
        }
    }

    @Test @Config(sdk = 29)
    public void launcherStartsOnMinimumAndroidVersion() {
        try (ActivityController<ServerListActivity> controller =
                Robolectric.buildActivity(ServerListActivity.class).setup()) {
            assertContent(controller.get());
        }
    }

    private static void assertContent(ServerListActivity activity) {
        assertFalse(activity.isFinishing());
        ViewGroup content = activity.findViewById(android.R.id.content);
        assertNotNull(content);
        assertTrue(content.getChildCount() > 0);
    }
}
