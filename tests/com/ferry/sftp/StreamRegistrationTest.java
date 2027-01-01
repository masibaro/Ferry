package com.ferry.sftp;

import static org.junit.Assert.*;

import com.ferry.sftp.net.LocalClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.StreamServer;

import org.junit.Test;

import java.util.List;

public class StreamRegistrationTest {
    @Test public void releasingPlaybackDoesNotInvalidateAnUnrelatedStream() throws Exception {
        StreamServer streams = new StreamServer();
        LocalClient client = new LocalClient(".");
        try {
            String external = streams.register(client, new RemoteEntry("other.mp4", "/other.mp4", false));
            StreamServer.Registration player = streams.registerGroup(client, List.of(
                    new RemoteEntry("movie.mp4", "/movie.mp4", false), new RemoteEntry("movie.srt", "/movie.srt", false)));
            player.close();
            assertTrue(streams.hasItems());
            assertFalse(streams.stopIfIdle(5 * 60 * 1000));
            streams.unregister(external);
            assertFalse(streams.hasItems());
            assertTrue(streams.stopIfIdle(5 * 60 * 1000));
        } finally {
            streams.stop();
        }
    }
}
