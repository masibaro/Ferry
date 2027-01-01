package com.ferry.sftp;

import static org.junit.Assert.*;

import android.widget.EditText;
import android.widget.TextView;

import com.ferry.sftp.net.OAuth;
import com.ferry.sftp.net.Server;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, manifest="AndroidManifest.xml", resourceDir="res")
public class ServerEditActivityTest {
    @Test public void cloudCredentialsAreNotTransportCredentialsAfterSwitchingProtocols() throws Exception {
        var controller = Robolectric.buildActivity(ServerEditActivity.class).create();
        try {
            ServerEditActivity editor = controller.get();
            Server drive = new Server();
            drive.protocol = Server.GDRIVE;
            drive.host = "fixture-client";
            drive.password = "fixture-token";
            drive.passphrase = "fixture-secret";
            drive.port = 0;
            field("server").set(editor, drive);
            field("protocol").set(editor, drive.protocol);
            field("refreshToken").set(editor, drive.password);
            method("build").invoke(editor);
            assertEquals(drive.password, collect(editor).password);

            TextView[] tabs = (TextView[]) field("protoTabs").get(editor);
            tabs[1].performClick();
            Server ftp = collect(editor);
            assertEquals(Server.FTP, ftp.protocol);
            assertEquals(21, ftp.port);
            assertEquals("", ftp.host);
            assertEquals("", ftp.password);
            assertEquals("", ftp.passphrase);

            tabs[4].performClick();
            assertEquals("", collect(editor).password);
        } finally {
            controller.destroy();
        }
    }

    @Test public void changingClientIdInvalidatesPendingAuthorizationAndRejectsLateToken() throws Exception {
        var controller = Robolectric.buildActivity(ServerEditActivity.class).create();
        try {
            ServerEditActivity editor = controller.get();
            ((TextView[]) field("protoTabs").get(editor))[4].performClick();
            EditText id = (EditText) field("clientId").get(editor);
            id.setText("fixture-first-id");
            OAuth.Session old = OAuth.begin(Server.GDRIVE, "fixture-first-id", "fixture-secret", "personal");
            field("pending").set(editor, old);
            id.setText("fixture-second-id");
            assertTrue(old.isCancelled());

            OAuth.Session current = OAuth.begin(Server.GDRIVE, "fixture-second-id", "fixture-secret", "personal");
            field("pending").set(editor, current);
            Method accept = method("acceptAccountConnection", OAuth.Session.class, String.class);
            accept.invoke(editor, old, "obsolete-token");
            assertEquals("", collect(editor).password);
            accept.invoke(editor, current, "current-token");
            assertEquals("current-token", collect(editor).password);
            ((EditText) field("clientSecret").get(editor)).setText("fixture-changed-secret");
            assertEquals("", collect(editor).password);
        } finally {
            controller.destroy();
        }
    }

    private static Server collect(ServerEditActivity editor) throws Exception {
        return (Server) method("collect").invoke(editor);
    }

    private static Field field(String name) throws Exception {
        Field field = ServerEditActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Method method(String name, Class<?>... types) throws Exception {
        Method method = ServerEditActivity.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }
}
