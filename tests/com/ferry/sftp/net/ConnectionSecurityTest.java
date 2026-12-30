package com.ferry.sftp.net;

import static org.junit.Assert.*;

import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.UIKeyboardInteractive;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

/** Headless SSH trust/authentication tests never start sockets or wait for Android UI. */
public class ConnectionSecurityTest {
    private static class Keys implements Server.HostKeys {
        final Map<String, String> pins = new HashMap<>();
        boolean approved;
        int confirmations;
        String[] answers;
        Runnable duringConfirmation;
        @Override public String get(String endpoint) { return pins.get(endpoint); }
        @Override public void put(String endpoint, String fingerprint) { pins.put(endpoint, fingerprint); }
        @Override public boolean confirm(String endpoint, String fingerprint) {
            confirmations++;
            if (duringConfirmation != null) duringConfirmation.run();
            return approved;
        }
        @Override public String[] challenge(String endpoint, String name, String instruction, String[] prompts, boolean[] echo) {
            return answers;
        }
    }

    private HostKeyRepository repository(SftpClient client) throws Exception {
        Field jsch = SftpClient.class.getDeclaredField("jsch");
        jsch.setAccessible(true);
        jsch.set(client, new JSch());
        Class<?> type = Class.forName("com.ferry.sftp.net.SftpClient$PinnedKeys");
        Constructor<?> constructor = type.getDeclaredConstructor(SftpClient.class);
        constructor.setAccessible(true);
        return (HostKeyRepository) constructor.newInstance(client);
    }

    private byte[] key(int seed) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        byte[] type = "ssh-ed25519".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.writeInt(type.length);
        out.write(type);
        out.writeInt(32);
        for (int i = 0; i < 32; i++) out.writeByte(i + seed);
        return bytes.toByteArray();
    }

    @Test public void firstHostRequiresExplicitTrustAndChangeNeverOverwritesPin() throws Exception {
        Server server = new Server();
        server.host = "host.test";
        Keys keys = new Keys();
        HostKeyRepository repository = repository(new SftpClient(server, keys));
        assertEquals(HostKeyRepository.CHANGED, repository.check(server.host, key(1)));
        assertTrue(keys.pins.isEmpty());
        keys.approved = true;
        assertEquals(HostKeyRepository.OK, repository.check(server.host, key(1)));
        String saved = keys.get("host.test:22");
        assertNotNull(saved);
        assertEquals(HostKeyRepository.OK, repository.check(server.host, key(1)));
        assertEquals(2, keys.confirmations);
        assertEquals(HostKeyRepository.CHANGED, repository.check(server.host, key(2)));
        assertEquals(saved, keys.get("host.test:22"));
        assertEquals(2, keys.confirmations);
        assertEquals(HostKeyRepository.CHANGED, repository(new SftpClient(server, null)).check(server.host, key(1)));
    }

    @Test public void concurrentPinChangeOrCloseWhileConfirmingMustFailClosed() throws Exception {
        Server server = new Server();
        server.host = "host.test";
        Keys keys = new Keys();
        keys.approved = true;
        keys.duringConfirmation = () -> keys.put("host.test:22", "other key");
        assertEquals(HostKeyRepository.CHANGED, repository(new SftpClient(server, keys)).check(server.host, key(1)));
        keys.pins.clear();
        SftpClient client = new SftpClient(server, keys);
        keys.duringConfirmation = client::close;
        assertEquals(HostKeyRepository.CHANGED, repository(client).check(server.host, key(1)));
        assertTrue(keys.pins.isEmpty());
    }

    @Test public void legacyKnownFingerprintMigratesWithoutAnotherTrustPrompt() throws Exception {
        Server server = new Server();
        server.host = "host.test";
        Keys keys = new Keys();
        HostKey key = new HostKey(server.host, key(1));
        keys.put("host.test:22", key.getType() + " " + key.getFingerPrint(new JSch()));
        assertEquals(HostKeyRepository.OK, repository(new SftpClient(server, keys)).check(server.host, key(1)));
        assertEquals(0, keys.confirmations);
        assertTrue(keys.get("host.test:22").contains(" SHA256:"));
    }

    @Test public void otpUsesEnteredResponseNeverStoredPasswordAndCancellationIsNull() throws Exception {
        Keys keys = new Keys();
        Class<?> type = Class.forName("com.ferry.sftp.net.SftpClient$KbdUserInfo");
        Constructor<?> constructor = type.getDeclaredConstructor(String.class, String.class, Server.HostKeys.class);
        constructor.setAccessible(true);
        UIKeyboardInteractive user = (UIKeyboardInteractive) constructor.newInstance("saved-password", "host.test:22", keys);
        assertNull(user.promptKeyboardInteractive("destination", "OTP", "", new String[]{"One-time code"}, new boolean[]{false}));
        keys.answers = new String[]{"123456"};
        assertArrayEquals(keys.answers, user.promptKeyboardInteractive("destination", "OTP", "",
                new String[]{"One-time code"}, new boolean[]{false}));
        assertNull(user.promptKeyboardInteractive("destination", "OTP", "", new String[]{"One-time code"}, new boolean[0]));
    }

    @Test public void invalidTimestampFailsBeforeOpeningConnection() {
        SftpClient client = new SftpClient(new Server(), new Keys());
        assertThrows(java.io.IOException.class, () -> client.setModificationTime("/file", -1));
        assertThrows(java.io.IOException.class, () -> client.setModificationTime("/file", 0x100000000L * 1000));
    }
}
