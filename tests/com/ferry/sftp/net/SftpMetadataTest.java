package com.ferry.sftp.net;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;
import com.jcraft.jsch.SftpProgressMonitor;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class SftpMetadataTest {
    @Test public void cancelledPasteReusesChannelForChecksAndThenClosesIt() throws Exception {
        try (Client client = new Client()) {
            RemoteEntry source = new RemoteEntry("source", "/source", false);
            AtomicInteger checkpoints = new AtomicInteger();
            assertThrows(RemoteClient.Cancelled.class, () -> RemoteClient.pasteEntry(
                    client, source, client, "/target", false, null,
                    delta -> checkpoints.incrementAndGet() < 2));
            assertEquals(1, client.channels.size());
            assertFalse(client.channels.get(0).isConnected());
            assertNull(client.stat("/missing"));
            assertEquals(2, client.channels.size());
            assertFalse(client.channels.get(1).isConnected());
        }
    }

    @Test public void openingAStreamReleasesIdleMetadataWithoutReusingTheStreamChannel() throws Exception {
        try (Client client = new Client(); RemoteClient.MetadataScope scope = client.reuseMetadataChannel()) {
            assertNull(client.stat("/missing"));
            try (InputStream input = client.open("/source", 0)) {
                assertFalse(client.channels.get(0).isConnected());
                assertEquals(2, client.channels.size());
                assertNull(client.stat("/missing"));
                assertEquals(3, client.channels.size());
                assertTrue(client.channels.get(1).isConnected());
                assertEquals(42, input.read());
            }
            assertFalse(client.channels.get(1).isConnected());
            assertTrue(client.channels.get(2).isConnected());
        }
    }

    @Test public void metadataErrorClosesChannelWithoutReplayingMutation() throws Exception {
        try (Client client = new Client(); RemoteClient.MetadataScope scope = client.reuseMetadataChannel()) {
            assertNull(client.stat("/missing"));
            IOException error = assertThrows(IOException.class, () -> client.rename("/old", "/new"));
            assertEquals("rename failed", error.getMessage());
            assertEquals(1, client.channels.size());
            assertEquals(1, client.channels.get(0).renames);
            assertFalse(client.channels.get(0).isConnected());
            assertNull(client.stat("/missing"));
            assertEquals(2, client.channels.size());
        }
    }

    private static final class Client extends SftpClient {
        final List<TestChannel> channels = new ArrayList<>();

        Client() throws Exception {
            super(new Server(), null);
            Field session = SftpClient.class.getDeclaredField("session");
            session.setAccessible(true);
            session.set(this, new JSch().getSession("fixture", "localhost"));
        }

        @Override public boolean isConnected() { return true; }

        @Override ChannelSftp openChannel(Session session) {
            TestChannel channel = new TestChannel();
            channels.add(channel);
            return channel;
        }
    }

    private static final class TestChannel extends ChannelSftp {
        boolean connected = true;
        int renames;

        @Override public boolean isConnected() { return connected; }
        @Override public void disconnect() {
            connected = false;
            super.disconnect();
        }

        @Override public SftpATTRS lstat(String path) throws SftpException {
            assertTrue(connected);
            throw new SftpException(SSH_FX_NO_SUCH_FILE, path);
        }

        @Override public void rename(String from, String to) throws SftpException {
            assertTrue(connected);
            renames++;
            throw new SftpException(SSH_FX_FAILURE, "rename failed");
        }

        @Override public InputStream get(String path, SftpProgressMonitor monitor, long offset) {
            assertTrue(connected);
            return new ByteArrayInputStream(new byte[]{42});
        }
    }
}
