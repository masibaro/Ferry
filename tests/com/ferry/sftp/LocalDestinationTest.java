package com.ferry.sftp;

import android.content.ContentResolver;
import android.content.ContextWrapper;
import android.content.Intent;
import android.net.Uri;
import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public class LocalDestinationTest {
    private static final Uri TREE = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADownload");

    @Test public void readOnlyFolderGrantIsRejectedBeforePersistingOrSaving() {
        IOException error = assertThrows(IOException.class, () -> LocalDestination.choose(new ContextWrapper(null) {
            @Override public ContentResolver getContentResolver() { throw new AssertionError("Must reject a read-only grant first"); }
        }, new Intent().setData(TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)));
        assertTrue(error.getMessage().contains("쓰기 권한"));
    }

    @Test public void revokedFolderRightsAreReportedInsteadOfFallingBackToDownloads() {
        IOException error = assertThrows(IOException.class, () -> LocalDestination.choose(new ContextWrapper(null) {
            @Override public ContentResolver getContentResolver() { throw new SecurityException("grant revoked"); }
        }, new Intent().setData(TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION)));
        assertTrue(error.getMessage().contains("권한"));
        assertTrue(error.getCause() instanceof SecurityException);
    }
}
