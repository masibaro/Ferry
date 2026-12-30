package com.ferry.sftp;

import java.io.IOException;
import java.util.ArrayDeque;

/** Bounded delta history: large pastes never keep full copies of the document. */
final class TextEdits {
    private static final int LIMIT = 1024 * 1024, STEPS = 64;
    private final ArrayDeque<Edit> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private int chars;

    static final class Edit {
        final int start, selectionStart, selectionEnd;
        final String removed, inserted;
        Edit(int start, String removed, String inserted, int selectionStart, int selectionEnd) {
            this.start = start; this.removed = removed; this.inserted = inserted;
            this.selectionStart = selectionStart; this.selectionEnd = selectionEnd;
        }
        int cost() { return removed.length() + inserted.length(); }
        String apply(String text) {
            if (start < 0 || start + removed.length() > text.length()
                    || !text.regionMatches(start, removed, 0, removed.length())) {
                throw new IllegalStateException("실행취소 기록과 편집 내용이 달라요");
            }
            return text.substring(0, start) + inserted + text.substring(start + removed.length());
        }
    }

    boolean record(int start, String removed, String inserted, int selectionStart, int selectionEnd) {
        if (removed.equals(inserted)) return true;
        for (Edit edit : redo) chars -= edit.cost();
        redo.clear();
        Edit inverse = new Edit(start, inserted, removed, selectionStart, selectionEnd);
        if (inverse.cost() > LIMIT) { clear(); return false; }
        while (!undo.isEmpty() && (chars + inverse.cost() > LIMIT || undo.size() >= STEPS)) chars -= undo.removeLast().cost();
        undo.push(inverse);
        chars += inverse.cost();
        return true;
    }

    Edit undo(String text, int selectionStart, int selectionEnd) {
        return move(undo, redo, text, selectionStart, selectionEnd);
    }

    Edit redo(String text, int selectionStart, int selectionEnd) {
        return move(redo, undo, text, selectionStart, selectionEnd);
    }

    private Edit move(ArrayDeque<Edit> from, ArrayDeque<Edit> to, String text, int start, int end) {
        if (from.isEmpty()) return null;
        Edit edit = from.peek();
        edit.apply(text);
        from.pop();
        to.push(new Edit(edit.start, edit.inserted, edit.removed, start, end));
        return edit;
    }

    void clear() { undo.clear(); redo.clear(); chars = 0; }

    static String replaceAll(String text, String find, String replacement, int limit) throws IOException {
        if (find.isEmpty()) throw new IOException("찾을 내용을 입력해 주세요");
        long length = text.length();
        int count = 0;
        for (int at = 0; (at = text.indexOf(find, at)) >= 0; at += find.length()) {
            count++;
            length += replacement.length() - (long) find.length();
            if (length > limit) throw new IOException("바꾼 내용이 편집 용량 한도를 넘어요");
        }
        if (count == 0) return text;
        StringBuilder result = new StringBuilder((int) length);
        int from = 0, at;
        while ((at = text.indexOf(find, from)) >= 0) {
            result.append(text, from, at).append(replacement);
            from = at + find.length();
        }
        return result.append(text, from, text.length()).toString();
    }
}
