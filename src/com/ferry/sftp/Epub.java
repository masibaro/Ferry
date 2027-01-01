package com.ferry.sftp;

import android.net.Uri;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Minimal EPUB reader: extracts the book and resolves the spine and table of contents. */
final class Epub {
    static final class Toc {
        final String title;
        final int chapter;
        final String fragment;

        Toc(String title, int chapter, String fragment) {
            this.title = title;
            this.chapter = chapter;
            this.fragment = fragment;
        }
    }

    private static final long MAX_BYTES = 1L << 30;
    private static final int MAX_ENTRIES = 20000;

    final File root;
    String title = "";
    final List<File> spine = new ArrayList<>();
    final List<Toc> toc = new ArrayList<>();

    private Epub(File root) {
        this.root = root;
    }

    static Epub open(File zip, File out) throws IOException {
        if (!out.isDirectory() && !out.mkdirs()) throw new IOException("임시 폴더를 만들 수 없어요");
        Epub book = new Epub(out.getCanonicalFile());
        book.extract(zip);
        try {
            book.parse();
        } catch (XmlPullParserException e) {
            throw new IOException("EPUB 구조를 읽을 수 없어요", e);
        }
        if (book.spine.isEmpty()) throw new IOException("읽을 수 있는 본문이 없어요");
        return book;
    }

    boolean contains(File f) {
        try {
            String p = f.getCanonicalPath();
            return p.equals(root.getPath()) || p.startsWith(root.getPath() + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    int chapterOf(File f) {
        try {
            File c = f.getCanonicalFile();
            for (int i = 0; i < spine.size(); i++) if (spine.get(i).equals(c)) return i;
        } catch (IOException ignored) {
            // not a chapter
        }
        return -1;
    }

    private void extract(File zip) throws IOException {
        long total = 0;
        int count = 0;
        try (ZipFile z = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                if (++count > MAX_ENTRIES) throw new IOException("EPUB 항목이 너무 많아요");
                File target = new File(root, e.getName()).getCanonicalFile();
                if (!contains(target) || target.equals(root)) continue;
                File parent = target.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("폴더를 만들 수 없어요");
                try (InputStream in = z.getInputStream(e); OutputStream out = new FileOutputStream(target)) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_BYTES) throw new IOException("EPUB 압축 해제 크기가 너무 커요");
                        out.write(buf, 0, n);
                    }
                }
            }
        }
    }

    private static String local(String name) {
        int i = name.indexOf(':');
        return i < 0 ? name : name.substring(i + 1);
    }

    private static String attr(XmlPullParser p, String name) {
        for (int i = 0; i < p.getAttributeCount(); i++) if (local(p.getAttributeName(i)).equals(name)) return p.getAttributeValue(i);
        return null;
    }

    private File resolve(File dir, String href) throws IOException {
        String h = href;
        int hash = h.indexOf('#');
        if (hash >= 0) h = h.substring(0, hash);
        File f = new File(dir, Uri.decode(h)).getCanonicalFile();
        return contains(f) ? f : null;
    }

    private void parse() throws IOException, XmlPullParserException {
        File container = new File(root, "META-INF/container.xml");
        String opfPath = null;
        try (InputStream in = new FileInputStream(container)) {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(in, null);
            for (int t = p.getEventType(); t != XmlPullParser.END_DOCUMENT && opfPath == null; t = p.next()) {
                if (t == XmlPullParser.START_TAG && local(p.getName()).equals("rootfile")) opfPath = attr(p, "full-path");
            }
        }
        if (opfPath == null) throw new IOException("EPUB 목차 파일을 찾을 수 없어요");
        File opf = resolve(root, opfPath);
        if (opf == null || !opf.isFile()) throw new IOException("EPUB 목차 파일을 찾을 수 없어요");
        File dir = opf.getParentFile();

        Map<String, String[]> manifest = new HashMap<>();
        List<String> order = new ArrayList<>();
        String tocId = null;
        try (InputStream in = new FileInputStream(opf)) {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(in, null);
            boolean inTitle = false;
            for (int t = p.getEventType(); t != XmlPullParser.END_DOCUMENT; t = p.next()) {
                if (t == XmlPullParser.START_TAG) {
                    String n = local(p.getName());
                    if (n.equals("title") && title.isEmpty()) inTitle = true;
                    else if (n.equals("item")) {
                        String id = attr(p, "id"), href = attr(p, "href");
                        if (id != null && href != null) {
                            String type = attr(p, "media-type"), props = attr(p, "properties");
                            manifest.put(id, new String[]{href, type == null ? "" : type, props == null ? "" : props});
                        }
                    } else if (n.equals("spine")) tocId = attr(p, "toc");
                    else if (n.equals("itemref")) {
                        String idref = attr(p, "idref");
                        if (idref != null) order.add(idref);
                    }
                } else if (t == XmlPullParser.TEXT && inTitle) {
                    title = p.getText().trim();
                    inTitle = false;
                } else if (t == XmlPullParser.END_TAG) inTitle = false;
            }
        }
        for (String id : order) {
            String[] m = manifest.get(id);
            if (m == null || !(m[1].contains("html") || m[1].contains("xml") && !m[1].contains("ncx"))) continue;
            File f = resolve(dir, m[0]);
            if (f != null && f.isFile()) spine.add(f);
        }
        try {
            for (String[] m : manifest.values()) {
                if (m[2].contains("nav")) {
                    File nav = resolve(dir, m[0]);
                    if (nav != null && nav.isFile()) parseNav(nav);
                    break;
                }
            }
            if (toc.isEmpty()) {
                String[] ncx = tocId == null ? null : manifest.get(tocId);
                if (ncx == null) for (String[] m : manifest.values()) if (m[1].contains("ncx")) ncx = m;
                File f = ncx == null ? null : resolve(dir, ncx[0]);
                if (f != null && f.isFile()) parseNcx(f);
            }
        } catch (XmlPullParserException | IOException ignored) {
            toc.clear();
        }
        if (toc.isEmpty()) for (int i = 0; i < spine.size(); i++) toc.add(new Toc((i + 1) + "장", i, null));
    }

    private void addToc(File base, String label, String href) throws IOException {
        int hash = href.indexOf('#');
        File f = hash == 0 ? base : resolve(base.getParentFile(), href);
        int chapter = f == null ? -1 : chapterOf(f);
        if (chapter >= 0 && !label.trim().isEmpty()) {
            String fragment = hash < 0 || hash == href.length() - 1 ? null : Uri.decode(href.substring(hash + 1));
            toc.add(new Toc(label.trim().replaceAll("\\s+", " "), chapter, fragment));
        }
    }

    private void parseNav(File nav) throws IOException, XmlPullParserException {
        try (InputStream in = new FileInputStream(nav)) {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(in, null);
            int navDepth = 0;
            String href = null;
            StringBuilder label = null;
            for (int t = p.getEventType(); t != XmlPullParser.END_DOCUMENT; t = p.next()) {
                if (t == XmlPullParser.START_TAG) {
                    String n = local(p.getName());
                    if (navDepth == 0 && n.equals("nav")) {
                        String type = attr(p, "type");
                        if (type != null && type.contains("toc")) navDepth = 1;
                    } else if (navDepth > 0) {
                        navDepth++;
                        if (n.equals("a")) {
                            href = attr(p, "href");
                            label = new StringBuilder();
                        }
                    }
                } else if (t == XmlPullParser.TEXT && label != null) {
                    label.append(p.getText());
                } else if (t == XmlPullParser.END_TAG && navDepth > 0) {
                    if (local(p.getName()).equals("a") && label != null) {
                        if (href != null) addToc(nav, label.toString(), href);
                        label = null;
                        href = null;
                    }
                    navDepth--;
                }
            }
        }
    }

    private void parseNcx(File ncx) throws IOException, XmlPullParserException {
        try (InputStream in = new FileInputStream(ncx)) {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(in, null);
            boolean inLabel = false, inText = false;
            String last = "";
            for (int t = p.getEventType(); t != XmlPullParser.END_DOCUMENT; t = p.next()) {
                if (t == XmlPullParser.START_TAG) {
                    String n = local(p.getName());
                    if (n.equals("navLabel")) {
                        inLabel = true;
                        last = "";
                    } else if (n.equals("text") && inLabel) inText = true;
                    else if (n.equals("content")) {
                        String src = attr(p, "src");
                        if (src != null) addToc(ncx, last, src);
                    }
                } else if (t == XmlPullParser.TEXT && inText) {
                    last += p.getText();
                } else if (t == XmlPullParser.END_TAG) {
                    String n = local(p.getName());
                    if (n.equals("text")) inText = false;
                    else if (n.equals("navLabel")) inLabel = false;
                }
            }
        }
    }
}
