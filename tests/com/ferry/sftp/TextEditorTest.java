package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Parcel;
import android.text.Selection;
import android.text.Spannable;
import android.view.View;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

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
import org.robolectric.android.controller.ServiceController;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "AndroidManifest.xml", resourceDir = "res")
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
        ServiceController<TransferService> service = null;
        try {
            TextActivity activity = controller.get();
            var loaded = TextActivity.class.getDeclaredField("full");
            loaded.setAccessible(true);
            await(() -> loaded.get(activity) != null);
            var listField = TextActivity.class.getDeclaredField("list");
            listField.setAccessible(true);
            ListView list = (ListView) listField.get(activity);
            TextView row = (TextView) list.getAdapter().getView(0, null, list);
            assertTrue(row.isTextSelectable());
            assertTrue(row.isLongClickable());
            TextView page = (TextView) field(activity, "pageView");
            assertTrue(page.isTextSelectable());
            assertTrue(page.isLongClickable());
            row.requestFocus();
            Selection.setSelection((Spannable) row.getText(), 0, 5);
            assertTrue(row.onTextContextMenuItem(android.R.id.copy));
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            assertEquals("hello", clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            assertTrue(button(activity, "텍스트 편집").performClick());
            var field = TextActivity.class.getDeclaredField("editor");
            field.setAccessible(true);
            EditText editor = (EditText) field.get(activity);
            assertTrue(editor.requestFocus());
            editor.setSelection(0, 5);
            assertTrue(editor.onTextContextMenuItem(android.R.id.cut));
            assertEquals("hello", clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            editor.setSelection(editor.length());
            assertTrue(editor.onTextContextMenuItem(android.R.id.paste));
            assertEquals("\nworldhello", editor.getText().toString());
            assertTrue(button(activity, "텍스트 파일 저장").performClick());
            ShadowLooper.idleMainLooper();
            service = Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
            await(() -> "\nworldhello".equals(loaded.get(activity)));
            assertEquals("\r\nworldhello", Files.readString(file.toPath()));
            activity.onBackPressed();
            assertNull(field.get(activity));
        } finally {
            if (service != null) service.destroy();
            controller.destroy();
        }
    }

    @Test public void editsLargeFileAndRestoresDraftWithoutPuttingContentsInBundle() throws Exception {
        Server local = Store.get(RuntimeEnvironment.getApplication()).server(Server.LOCAL_ID);
        App.drop(local.id);
        File root = new File(local.startPath);
        assertTrue(root.isDirectory() || root.mkdirs());
        File file = new File(root, "large-editor.txt");
        String original = "A longer line of plain text.\n".repeat(40_000);
        assertTrue(original.length() > 1024 * 1024);
        Files.writeString(file.toPath(), original);
        Intent intent = new Intent().putExtra("id", local.id).putExtra("path", file.getPath());
        var before = Robolectric.buildActivity(TextActivity.class, intent).setup();
        await(() -> field(before.get(), "full") != null);
        assertTrue(button(before.get(), "텍스트 편집").performClick());
        EditText editor = (EditText) field(before.get(), "editor");
        editor.append("END");
        editor.setSelection(editor.length());
        Bundle state = new Bundle();
        before.saveInstanceState(state).pause().stop().destroy();
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(state);
            assertTrue(parcel.dataSize() < 64 * 1024);
        } finally {
            parcel.recycle();
        }
        var after = Robolectric.buildActivity(TextActivity.class, intent).setup(state);
        ServiceController<TransferService> service = null;
        try {
            await(() -> field(after.get(), "editor") != null);
            EditText restored = (EditText) field(after.get(), "editor");
            assertEquals(original + "END", restored.getText().toString());
            assertEquals(restored.length(), restored.getSelectionStart());
            assertTrue(button(after.get(), "텍스트 파일 저장").performClick());
            ShadowLooper.idleMainLooper();
            service = Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
            await(() -> (original + "END").equals(field(after.get(), "full")));
            assertEquals(original + "END", Files.readString(file.toPath()));
        } finally {
            if (service != null) service.destroy();
            after.get().finish();
            after.destroy();
        }
    }

    private static Object field(TextActivity activity, String name) throws Exception {
        var member = TextActivity.class.getDeclaredField(name);
        member.setAccessible(true);
        return member.get(activity);
    }

    @Test public void backwardPageAtDistantAnchorUsesBoundedLayoutAndKeepsTheBoundary() throws Exception {
        var controller = Robolectric.buildActivity(TextActivity.class, new Intent()
                .putExtra("id", "local").putExtra("path", "/long-fixture.txt").putExtra("size", 31L << 20)).setup();
        try {
            TextActivity activity = controller.get();
            TextView page = (TextView) field(activity, "pageView");
            page.layout(0, 0, 320, 220);
            String phrase = "abc\uD83D\uDE42";
            String text = phrase.repeat(45_000);
            var full = TextActivity.class.getDeclaredField("full");
            full.setAccessible(true);
            full.set(activity, text);
            var paged = TextActivity.class.getDeclaredField("paged");
            paged.setAccessible(true);
            paged.setBoolean(activity, true);
            var probe = TextActivity.class.getDeclaredField("probe");
            probe.setAccessible(true);
            MeasuringText measuring = new MeasuringText(activity);
            probe.set(activity, measuring);

            var showPage = TextActivity.class.getDeclaredMethod("showPage", int.class);
            showPage.setAccessible(true);
            var turn = TextActivity.class.getDeclaredMethod("turn", int.class);
            turn.setAccessible(true);
            int anchor = text.length() / 2 + 3;
            showPage.invoke(activity, anchor);
            turn.invoke(activity, -1);
            int previous = (int) field(activity, "pageStart");
            assertTrue(previous < anchor);
            assertFalse(Character.isLowSurrogate(text.charAt(previous)));
            assertEquals(anchor, field(activity, "pageEnd"));
            assertTrue(measuring.longest < 20_000);

            turn.invoke(activity, 1);
            assertEquals(anchor, field(activity, "pageStart"));
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private static final class MeasuringText extends TextView {
        int longest;

        MeasuringText(Context context) { super(context); }

        @Override public void setText(CharSequence text, BufferType type) {
            if (text != null) longest = Math.max(longest, text.length());
            super.setText(text, type);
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
