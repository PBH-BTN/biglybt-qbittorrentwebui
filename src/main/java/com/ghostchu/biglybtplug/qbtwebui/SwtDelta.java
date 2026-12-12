package com.ghostchu.biglybtplug.qbtwebui;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Lossless rectangular updates against the last frame sent for this target. */
final class SwtDelta {
    record Result(byte[] data, int x, int y, int width, int height, long base) {}

    private record Reference(long number, int width, int height, int[] pixels) {
        long bytes() { return (long) pixels.length * Integer.BYTES; }
    }

    // A new ticket supersedes earlier writers. Identity also invalidates workers
    // still encoding when a target is closed, or when the whole cache is cleared.
    private record Ticket(long number) {}
    private final Map<String, Ticket> pending = new HashMap<>();
    private final LinkedHashMap<String, Reference> frames = new LinkedHashMap<>(16, .75f, true);
    private final int budget;
    private long used;

    SwtDelta(int budgetBytes) {
        if (budgetBytes < 0) throw new IllegalArgumentException("Negative frame cache budget");
        budget = budgetBytes;
    }

    synchronized void forget(String id) {
        pending.remove(id);
        Reference removed = frames.remove(id);
        if (removed != null) used -= removed.bytes();
    }

    synchronized void clear() {
        pending.clear();
        frames.clear();
        used = 0;
    }

    Result encode(String id, SwtFrame frame, long base) {
        if (base < 0 || budget == 0)
            return new Result(frame.encode(), 0, 0, frame.width, frame.height, 0);

        Ticket ticket = new Ticket(frame.number);
        Reference previous;
        synchronized (this) {
            previous = frames.get(id);
            Ticket writer = pending.get(id);
            if ((previous == null || frame.number > previous.number)
                    && (writer == null || frame.number > writer.number)) pending.put(id, ticket);
        }

        // SWT conversion, pixel comparison and WebP encoding can all run
        // concurrently across targets. Cached arrays are immutable after publish.
        Reference next = null;
        try {
            int[] pixels = frame.pixels();
            Result result;
            if (base > 0 && previous != null && previous.number == base && frame.number > base
                    && previous.width == frame.width && previous.height == frame.height) {
                result = difference(frame, pixels, previous);
            } else {
                result = full(frame, pixels);
            }
            next = new Reference(frame.number, frame.width, frame.height, pixels);
            return result;
        } finally {
            publish(id, ticket, next);
        }
    }

    private synchronized void publish(String id, Ticket ticket, Reference next) {
        if (pending.get(id) != ticket) return;
        pending.remove(id);
        if (next == null) return;

        Reference old = frames.remove(id);
        if (old != null) used -= old.bytes();
        if (next.bytes() > budget) return;
        var oldest = frames.values().iterator();
        while (used + next.bytes() > budget) {
            used -= oldest.next().bytes();
            oldest.remove();
        }
        frames.put(id, next);
        used += next.bytes();
    }

    private static Result full(SwtFrame frame, int[] pixels) {
        return new Result(frame.encode(frame.width, frame.height, pixels), 0, 0, frame.width, frame.height, 0);
    }

    private static Result difference(SwtFrame frame, int[] pixels, Reference previous) {
        int[] old = previous.pixels;
        int stride = frame.width;
        int left = stride, right = 0, top = frame.height, bottom = 0;
        for (int y = 0, row = 0; y < frame.height; y++, row += stride) {
            int first = Arrays.mismatch(old, row, row + stride, pixels, row, row + stride);
            if (first < 0) continue;
            left = Math.min(left, first);
            top = Math.min(top, y);
            bottom = y + 1;
            for (int x = stride - 1; x >= right && x >= first; x--) {
                if (old[row + x] != pixels[row + x]) {
                    right = x + 1;
                    break;
                }
            }
        }
        if (bottom == 0) return new Result(new byte[0], 0, 0, 0, 0, previous.number);
        int width = right - left, height = bottom - top;
        // Avoid a second large raster allocation for a nearly full repaint.
        if (4L * width * height >= 3L * pixels.length) return full(frame, pixels);
        int[] patch = new int[width * height];
        for (int y = 0; y < height; y++)
            System.arraycopy(pixels, (top + y) * stride + left, patch, y * width, width);
        return new Result(frame.encode(width, height, patch), left, top, width, height, previous.number);
    }
}
