package com.ferry.sftp;

import java.nio.charset.StandardCharsets;
import java.util.List;

final class HistoryExport {
    private HistoryExport() {}

    static byte[] csv(List<String[]> rows) {
        StringBuilder out = new StringBuilder("\ufeff");
        for (String[] row : rows) {
            for (int i = 0; i < row.length; i++) {
                if (i > 0) out.append(',');
                String cell = row[i] == null ? "" : row[i];
                String trimmed = cell.trim();
                if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0) cell = "'" + cell;
                out.append('"').append(cell.replace("\"", "\"\"")).append('"');
            }
            out.append("\r\n");
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }
}
