package com.ferry.sftp.net;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Subtitle parsing for SRT, WebVTT, SAMI (.smi) and ASS/SSA. */
public final class Subs {
    public static final class Cue {
        public final long start, end;
        public final String text;

        Cue(long start, long end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }
    }

    private static final Pattern TIME = Pattern.compile(
            "(?:(\\d+):)?(\\d{1,2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(?:(\\d+):)?(\\d{1,2}):(\\d{2})[,.](\\d{1,3})");
    private static final Pattern TAGS = Pattern.compile("<[^>]*>|\\{\\\\[^}]*\\}");

    private Subs() {}

    public static boolean isSubtitle(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".srt") || n.endsWith(".vtt") || n.endsWith(".smi") || n.endsWith(".sami")
                || n.endsWith(".ass") || n.endsWith(".ssa");
    }

    /** UTF-8 when valid (BOM tolerated), otherwise the Korean legacy code page. */
    public static String decode(byte[] data) {
        int off = 0;
        if (data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) off = 3;
        if (data.length >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
            return new String(data, 2, data.length - 2, Charset.forName("UTF-16LE"));
        }
        if (data.length >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
            return new String(data, 2, data.length - 2, Charset.forName("UTF-16BE"));
        }
        try {
            return Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, off, data.length - off)).toString();
        } catch (CharacterCodingException e) {
            Charset cp949;
            try {
                cp949 = Charset.forName("x-windows-949");
            } catch (RuntimeException x) {
                cp949 = Charset.forName("EUC-KR");
            }
            return new String(data, cp949);
        }
    }

    public static List<Cue> parse(String name, byte[] data) {
        String text = decode(data).replace("\r\n", "\n").replace('\r', '\n');
        String n = name.toLowerCase(Locale.ROOT);
        List<Cue> cues;
        if (n.endsWith(".smi") || n.endsWith(".sami")) cues = parseSmi(text);
        else if (n.endsWith(".ass") || n.endsWith(".ssa")) cues = parseAss(text);
        else cues = parseSrt(text);
        Collections.sort(cues, (a, b) -> Long.compare(a.start, b.start));
        return cues;
    }

    private static long ms(String h, String m, String s, String frac) {
        long f = Long.parseLong((frac + "00").substring(0, 3));
        return (h == null ? 0 : Long.parseLong(h)) * 3600000L + Long.parseLong(m) * 60000L + Long.parseLong(s) * 1000L + f;
    }

    static String clean(String s) {
        String t = TAGS.matcher(s).replaceAll("");
        t = t.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace("&quot;", "\"");
        StringBuilder out = new StringBuilder();
        for (String line : t.split("\n")) {
            String l = line.trim();
            if (!l.isEmpty()) {
                if (out.length() > 0) out.append('\n');
                out.append(l);
            }
        }
        return out.toString();
    }

    static List<Cue> parseSrt(String text) {
        List<Cue> out = new ArrayList<>();
        String[] lines = text.split("\n");
        int i = 0;
        while (i < lines.length) {
            Matcher m = TIME.matcher(lines[i]);
            if (!m.find()) {
                i++;
                continue;
            }
            long start = ms(m.group(1), m.group(2), m.group(3), m.group(4));
            long end = ms(m.group(5), m.group(6), m.group(7), m.group(8));
            StringBuilder body = new StringBuilder();
            i++;
            while (i < lines.length && !lines[i].trim().isEmpty() && !TIME.matcher(lines[i]).find()) {
                body.append(lines[i]).append('\n');
                i++;
            }
            String t = clean(body.toString());
            if (!t.isEmpty()) out.add(new Cue(start, end, t));
        }
        return out;
    }

    private static final Pattern SYNC = Pattern.compile("(?is)<sync\\s+start\\s*=\\s*[\"']?(\\d+)[\"']?[^>]*>(.*?)(?=<sync|</body|\\z)");
    private static final Pattern P = Pattern.compile("(?is)<p(?:\\s[^>]*?class\\s*=\\s*[\"']?([\\w-]+)[\"']?)?[^>]*>(.*?)(?=<p[\\s>]|\\z)");

    static List<Cue> parseSmi(String text) {
        Map<String, List<Cue>> byClass = new HashMap<>();
        Map<String, long[]> open = new HashMap<>();
        Map<String, String> openText = new HashMap<>();
        Matcher sm = SYNC.matcher(text);
        while (sm.find()) {
            long t = Long.parseLong(sm.group(1));
            Matcher pm = P.matcher(sm.group(2));
            boolean any = false;
            while (pm.find()) {
                any = true;
                String cls = pm.group(1) == null ? "_" : pm.group(1).toLowerCase(Locale.ROOT);
                String body = clean(pm.group(2).replaceAll("(?i)<br\\s*/?>", "\n"));
                closeCue(byClass, open, openText, cls, t);
                if (!body.isEmpty()) {
                    open.put(cls, new long[]{t});
                    openText.put(cls, body);
                }
            }
            if (!any) {
                for (String cls : new ArrayList<>(open.keySet())) closeCue(byClass, open, openText, cls, t);
            }
        }
        List<Cue> best = new ArrayList<>();
        for (List<Cue> l : byClass.values()) if (l.size() > best.size()) best = l;
        return best;
    }

    private static void closeCue(Map<String, List<Cue>> by, Map<String, long[]> open, Map<String, String> txt, String cls, long end) {
        long[] st = open.remove(cls);
        String body = txt.remove(cls);
        if (st == null || body == null) return;
        List<Cue> l = by.get(cls);
        if (l == null) {
            l = new ArrayList<>();
            by.put(cls, l);
        }
        l.add(new Cue(st[0], end, body));
    }

    static List<Cue> parseAss(String text) {
        List<Cue> out = new ArrayList<>();
        int startIdx = 1, endIdx = 2, textIdx = 9;
        for (String line : text.split("\n")) {
            String l = line.trim();
            if (l.regionMatches(true, 0, "Format:", 0, 7) && l.toLowerCase(Locale.ROOT).contains("text")) {
                String[] f = l.substring(7).split(",");
                for (int k = 0; k < f.length; k++) {
                    String c = f[k].trim().toLowerCase(Locale.ROOT);
                    if (c.equals("start")) startIdx = k;
                    else if (c.equals("end")) endIdx = k;
                    else if (c.equals("text")) textIdx = k;
                }
            } else if (l.regionMatches(true, 0, "Dialogue:", 0, 9)) {
                String[] f = l.substring(9).trim().split(",", textIdx + 1);
                if (f.length <= textIdx) continue;
                long s = assTime(f[startIdx]), e = assTime(f[endIdx]);
                if (s < 0 || e < 0) continue;
                String t = clean(f[textIdx].replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " "));
                if (!t.isEmpty()) out.add(new Cue(s, e, t));
            }
        }
        return out;
    }

    private static long assTime(String s) {
        Matcher m = Pattern.compile("(\\d+):(\\d{2}):(\\d{2})[.](\\d{1,3})").matcher(s.trim());
        if (!m.matches()) return -1;
        String frac = m.group(4);
        long f = frac.length() == 2 ? Long.parseLong(frac) * 10 : Long.parseLong((frac + "00").substring(0, 3));
        return Long.parseLong(m.group(1)) * 3600000L + Long.parseLong(m.group(2)) * 60000L + Long.parseLong(m.group(3)) * 1000L + f;
    }

    /** The cue showing at {@code posMs}, or null. */
    public static Cue at(List<Cue> cues, long posMs) {
        int lo = 0, hi = cues.size() - 1, idx = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (cues.get(mid).start <= posMs) {
                idx = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        for (int i = idx; i >= 0 && i > idx - 8; i--) {
            Cue c = cues.get(i);
            if (posMs < c.end) return c;
        }
        return null;
    }
}
