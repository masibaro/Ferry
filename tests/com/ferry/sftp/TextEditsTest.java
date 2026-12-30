package com.ferry.sftp;

import static org.junit.Assert.*;

import java.io.IOException;

import org.junit.Test;

public class TextEditsTest {
    @Test public void deltaHistoryRestoresReplacementAndRejectsStaleText() {
        TextEdits history = new TextEdits();
        assertTrue(history.record(1, "bc", "XYZ", 1, 3));
        TextEdits.Edit undo = history.undo("aXYZd", 4, 4);
        assertEquals("abcd", undo.apply("aXYZd"));
        assertEquals(1, undo.selectionStart);
        assertEquals(3, undo.selectionEnd);
        TextEdits.Edit redo = history.redo("abcd", 1, 3);
        assertEquals("aXYZd", redo.apply("abcd"));
        assertThrows(IllegalStateException.class, () -> history.undo("not the same document", 0, 0));
        assertFalse(history.record(0, "", "x".repeat(1024 * 1024 + 1), 0, 0));
        assertNull(history.undo("", 0, 0));
    }

    @Test public void newEditDiscardsRedoAndHistoryHasSixtyFourSteps() {
        TextEdits history = new TextEdits();
        String text = "";
        for (int i = 0; i < 70; i++) {
            assertTrue(history.record(i, "", "x", i, i));
            text += "x";
        }
        for (int i = 0; i < 64; i++) text = history.undo(text, text.length(), text.length()).apply(text);
        assertEquals("xxxxxx", text);
        assertNull(history.undo(text, 0, 0));
        assertTrue(history.record(6, "", "y", 6, 6));
        assertNull(history.redo(text + "y", 7, 7));
        assertEquals(text, history.undo(text + "y", 7, 7).apply(text + "y"));
    }

    @Test public void literalReplaceAllowsDeletionAndBoundsExpansion() throws Exception {
        assertEquals("one one", TextEdits.replaceAll("one.* one", ".*", "", 100));
        assertEquals("xx", TextEdits.replaceAll("aaaa", "aa", "x", 100));
        assertEquals("Case", TextEdits.replaceAll("Case", "case", "other", 100));
        assertThrows(IOException.class, () -> TextEdits.replaceAll("abc", "", "x", 100));
        assertThrows(IOException.class, () -> TextEdits.replaceAll("aa", "a", "12345", 9));
    }
}
