package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.ClipboardManager;
import android.content.Intent;
import android.view.View;
import android.widget.EditText;

import com.ferry.sftp.net.LocalClient;
import com.ferry.sftp.net.Server;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "/root/ferry/AndroidManifest.xml", resourceDir = "/root/ferry/res")
public class TextEditorTest {
    @Test public void copiesPastesAndSavesInViewer() throws Exception {
        Server local = Store.get(RuntimeEnvironment.getApplication()).server(Server.LOCAL_ID);
        App.drop(local.id);
        File root = new File(local.startPath);
        assertTrue(root.isDirectory() || root.mkdirs());
        File file = new File(root, "text-editor.txt");
        Files.write(file.toPath(), "hello\r\nworld".getBytes(StandardCharsets.UTF_8));
        var controller = Robolectric.buildActivity(TextActivity.class, new Intent()
                .putExtra("id", local.id).putExtra("path", file.getPath()).putExtra("name", file.getName())).setup();
        try {
            TextActivity activity = controller.get();
            var loaded = TextActivity.class.getDeclaredField("full");
            loaded.setAccessible(true);
            await(() -> loaded.get(activity) != null);
            assertTrue(button(activity, "텍스트 편집").performClick());
            var field = TextActivity.class.getDeclaredField("editor");
            field.setAccessible(true);
            EditText editor = (EditText) field.get(activity);
            assertTrue(editor.requestFocus());
            editor.setSelection(0, 5);
            assertTrue(editor.onTextContextMenuItem(android.R.id.cut));
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            assertEquals("hello", clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            editor.setSelection(editor.length());
            assertTrue(editor.onTextContextMenuItem(android.R.id.paste));
            assertEquals("\nworldhello", editor.getText().toString());
            assertTrue(button(activity, "텍스트 파일 저장").performClick());
            await(() -> "\nworldhello".equals(loaded.get(activity)));
            assertEquals("\r\nworldhello", Files.readString(file.toPath()));
            activity.onBackPressed();
            assertNull(field.get(activity));
        } finally {
            controller.destroy();
        }
    }

    @Test public void preservesUtf16BomAndRejectsAnExternallyChangedOriginal() throws Exception {
        File root = Files.createTempDirectory(RuntimeEnvironment.getApplication().getCacheDir().toPath(), "edit").toFile();
        LocalClient client = new LocalClient(root.getPath());
        File file = new File(root, "original.txt");
        byte[] original = "\ufeff처음\r\n줄".getBytes(StandardCharsets.UTF_16LE);
        Files.write(file.toPath(), original);
        TextDocument document = TextDocument.decode(original).editable;
        assertNotNull(document);
        TextDocument saved = document.save(client, file.getPath(), "다음\n줄");
        assertArrayEquals("\ufeff다음\r\n줄".getBytes(StandardCharsets.UTF_16LE), Files.readAllBytes(file.toPath()));
        byte[] external = "\ufeff외부\r\n줄".getBytes(StandardCharsets.UTF_16LE);
        Files.write(file.toPath(), external);
        assertThrows(IOException.class, () -> saved.save(client, file.getPath(), "덮어쓰지 않음"));
        assertArrayEquals(external, Files.readAllBytes(file.toPath()));
        assertArrayEquals(new String[]{"original.txt"}, root.list());
        assertNull(TextDocument.decode(new byte[]{'a', 0, 'b'}).editable);
    }

    private static View button(TextActivity activity, String description) {
        ArrayList<View> matches = new ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(matches, description, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        assertEquals(1, matches.size());
        return matches.get(0);
    }

    private interface Condition { boolean ready() throws Exception; }

    private static void await(Condition condition) throws Exception {
        for (int i = 0; i < 100; i++) {
            ShadowLooper.idleMainLooper();
            if (condition.ready()) return;
            Thread.sleep(50);
        }
        fail("Timed out waiting for editor");
    }
}
