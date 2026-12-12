package com.ghostchu.biglybtplug.qbtwebui;

import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.UUID;
import static java.nio.file.StandardOpenOption.*;

final class EventLog {
    private EventLog() {}

    static synchronized void append(Context c,String message) {
        try {
            Settings s = c.settings;
            Path root = Files.createDirectories(Path.of(s.string("file_log_path")));
            Path log = root.resolve("qbtwebui.log");
            if (Files.isSymbolicLink(log)) return;
            long max = 1024L * Math.max(1,s.integer("file_log_max_size"));
            if (s.flag("file_log_backup_enabled") && Files.exists(log) && Files.size(log) >= max) {
                Files.move(log,root.resolve("qbtwebui-" + UUID.randomUUID() + ".log"));
                if (s.flag("file_log_delete_old")) {
                    long age = Math.max(1,s.integer("file_log_age"));
                    ZonedDateTime now = ZonedDateTime.now();
                    Instant cutoff = switch (s.integer("file_log_age_type")) {
                        case 1 -> now.minusMonths(age).toInstant();
                        case 2 -> now.minusYears(age).toInstant();
                        default -> now.minusDays(age).toInstant();
                    };
                    try (DirectoryStream<Path> files = Files.newDirectoryStream(root,"qbtwebui-*.log")) {
                        for (Path file : files) if (file.getFileName().toString().matches("qbtwebui-[0-9a-f-]{36}\\.log")
                                && Files.getLastModifiedTime(file,LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff))
                            Files.deleteIfExists(file);
                    }
                }
            }
            Files.writeString(log,Instant.now()+" "+message.replaceAll("[\\r\\n]"," ") + System.lineSeparator(),CREATE,APPEND);
        } catch (IOException | RuntimeException e) { c.logger.log("Cannot write WebUI log: " + e.getClass().getSimpleName()); }
    }
}
