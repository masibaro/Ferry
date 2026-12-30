package com.ferry.sftp.net;

import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;

final class CloudDates {
    private CloudDates() {}

    static long millis(String value) throws IOException {
        if (value == null || value.isEmpty()) return 0;
        try {
            return Instant.parse(value).toEpochMilli();
        } catch (DateTimeParseException | ArithmeticException error) {
            throw new IOException("클라우드 파일의 수정 시간을 읽을 수 없어요", error);
        }
    }
}
