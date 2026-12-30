package com.ferry.sftp;

import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

final class TextDocument {
    static final int EDIT_LIMIT = 2 * 1024 * 1024;
    private final Charset charset;
    private final byte[] bom;
    private final byte[] fingerprint;
    private final String newline;
    private final boolean mixed;

    private TextDocument(Charset charset, byte[] data, int prefix, String text) {
        this.charset = charset;
        bom = Arrays.copyOf(data, prefix);
        fingerprint = digest().digest(data);
        String withoutCrLf = text.replace("\r\n", "");
        boolean crlf = withoutCrLf.length() != text.length();
        boolean lf = withoutCrLf.indexOf('\n') >= 0;
        boolean cr = withoutCrLf.indexOf('\r') >= 0;
        newline = crlf ? "\r\n" : cr ? "\r" : "\n";
        mixed = (crlf ? 1 : 0) + (lf ? 1 : 0) + (cr ? 1 : 0) > 1;
    }

    static final class Decoded {
        final String text;
        final TextDocument editable;

        Decoded(String text, TextDocument editable) {
            this.text = text;
            this.editable = editable;
        }
    }

    static Decoded decode(byte[] data) {
        if (data.length >= 3 && data[0] == (byte) 0xef && data[1] == (byte) 0xbb && data[2] == (byte) 0xbf) {
            return decodeBom(data, StandardCharsets.UTF_8, 3);
        }
        if (data.length >= 2 && data[0] == (byte) 0xff && data[1] == (byte) 0xfe) {
            return decodeBom(data, StandardCharsets.UTF_16LE, 2);
        }
        if (data.length >= 2 && data[0] == (byte) 0xfe && data[1] == (byte) 0xff) {
            return decodeBom(data, StandardCharsets.UTF_16BE, 2);
        }
        for (String name : new String[]{"UTF-8", "x-windows-949", "EUC-KR"}) {
            if (!Charset.isSupported(name)) continue;
            try {
                return decodeStrict(data, Charset.forName(name), 0);
            } catch (CharacterCodingException ignored) {
                // Try the next reader encoding.
            }
        }
        return new Decoded(new String(data, StandardCharsets.ISO_8859_1), null);
    }

    private static Decoded decodeBom(byte[] data, Charset charset, int prefix) {
        try {
            return decodeStrict(data, charset, prefix);
        } catch (CharacterCodingException ignored) {
            return new Decoded(new String(data, prefix, data.length - prefix, charset), null);
        }
    }

    private static Decoded decodeStrict(byte[] data, Charset charset, int prefix) throws CharacterCodingException {
        String text = charset.newDecoder().decode(ByteBuffer.wrap(data, prefix, data.length - prefix)).toString();
        boolean plain = data.length <= EDIT_LIMIT
                && text.chars().noneMatch(c -> Character.isISOControl(c) && c != '\r' && c != '\n' && c != '\t');
        TextDocument document = plain ? new TextDocument(charset, data, prefix, text) : null;
        return new Decoded(text, document == null || document.mixed ? null : document);
    }

    boolean matches(byte[] other) {
        return other != null && MessageDigest.isEqual(fingerprint, other);
    }

    byte[] fingerprint() {
        return fingerprint.clone();
    }

    TextDocument save(RemoteClient client, String path, String text) throws IOException {
        return save(client, path, text, null, n -> true, () -> false);
    }

    TextDocument save(RemoteClient client, String path, String text, String destination,
            RemoteClient.Progress progress, BooleanSupplier cancelled) throws IOException {
        byte[] data = encode(text);
        RemoteEntry target = client.stat(path);
        if (target == null || target.dir || target.link || target.size > EDIT_LIMIT) throw changed();
        String output = destination == null ? path : destination;
        if (destination != null) {
            verifyOriginal(client, path, cancelled);
            if (client.stat(output) != null) throw new IOException("다른 이름으로 저장할 파일이 이미 있어요");
        }
        RemoteClient.uploadEntry(new ByteArrayInputStream(data), client, output, destination == null ? target : null, progress,
                original -> verifyOriginal(client, path, cancelled));
        return new TextDocument(charset, data, bom.length, "\n".equals(newline) ? text : text.replace("\n", newline));
    }

    byte[] encode(String text) throws IOException {
        if (text.length() > EDIT_LIMIT) throw new IOException("편집한 내용이 너무 커요 (2MiB 이하)");
        String content = "\n".equals(newline) ? text : text.replace("\n", newline);
        ByteBuffer encoded;
        try {
            encoded = charset.newEncoder().encode(CharBuffer.wrap(content));
        } catch (CharacterCodingException e) {
            throw new IOException("원본 문자 인코딩으로 저장할 수 없는 글자가 있어요 (" + charset.name() + ")", e);
        }
        if (encoded.remaining() + bom.length > EDIT_LIMIT) throw new IOException("편집한 내용이 너무 커요 (2MiB 이하)");
        byte[] data = Arrays.copyOf(bom, bom.length + encoded.remaining());
        encoded.get(data, bom.length, encoded.remaining());
        return data;
    }

    private void verifyOriginal(RemoteClient client, String path, BooleanSupplier cancelled) throws IOException {
        MessageDigest current = digest();
        int total = 0;
        try (InputStream input = client.open(path, 0)) {
            byte[] buffer = new byte[8192];
            for (int n; (n = input.read(buffer)) != -1;) {
                if (cancelled.getAsBoolean()) throw new RemoteClient.Cancelled();
                total += n;
                if (total > EDIT_LIMIT) throw changed();
                current.update(buffer, 0, n);
            }
        }
        if (!matches(current.digest())) throw changed();
    }

    private static IOException changed() {
        return new IOException("원본 파일이 변경됐어요. 편집 내용을 복사한 뒤 파일을 다시 열어 주세요.");
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
