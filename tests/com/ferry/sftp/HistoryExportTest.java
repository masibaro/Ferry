package com.ferry.sftp;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.junit.Assert.*;

public class HistoryExportTest {
    @Test public void exportsMultilinePathsAndNeutralizesSpreadsheetFormulas() {
        String csv = new String(HistoryExport.csv(Arrays.asList(new String[]{"source", "destination"},
                new String[]{"=HYPERLINK(\"http://example.test\")", "/folder/a,b\nsecond\"file"})), StandardCharsets.UTF_8);
        assertTrue(csv.contains("\"'=HYPERLINK(\"\"http://example.test\"\")\""));
        assertTrue(csv.contains("\"/folder/a,b\nsecond\"\"file\""));
        assertTrue(csv.endsWith("\r\n"));
    }
}
