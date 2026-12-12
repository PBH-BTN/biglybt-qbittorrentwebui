package com.ghostchu.biglybtplug.qbtwebui;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Small lossless VP8L encoder for opaque or alpha-bearing UI frames (RFC 9649 §3).
 * Two back-reference distances cover repeated rows and flat spans. Fixed canonical
 * codes avoid native libraries, temporary files and global ImageIO registrations.
 */
final class WebP {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private int pending, count;

    static byte[] encode(int width, int height, int[] argb, boolean alpha) {
        if (width < 1 || height < 1 || width > 16384 || height > 16384 || width * height != argb.length)
            throw new IllegalArgumentException("Invalid frame dimensions");
        WebP out = new WebP();
        out.put(0x2f,8);
        out.put(width - 1,14);
        out.put(height - 1,14);
        out.put(alpha ? 1 : 0,4);
        out.put(0,3); // No transforms, color cache or meta prefix image.
        out.tree(true);
        out.tree(false);
        out.tree(false);
        if (alpha) out.tree(false);
        else {
            out.put(5,3); // Simple tree with just symbol 255.
            out.put(255,8);
        }
        out.put(3,3); // Two distance symbols: row above (0), previous pixel (1).
        out.put(0,1);
        out.put(1,8);
        for (int i = 0; i < argb.length;) {
            int pixel = argb[i];
            int distance = i >= width && pixel == argb[i-width] ? width
                    : i > 0 && pixel == argb[i-1] ? 1 : 0;
            if (distance != 0) {
                int length = 1, limit = Math.min(argb.length - i,4096);
                while (length < limit && argb[i+length] == argb[i+length-distance]) length++;
                int n = length-1;
                int extra = n < 4 ? 0 : 30 - Integer.numberOfLeadingZeros(n);
                int prefix = extra == 0 ? n : 2 * extra + (n >>> extra);
                out.green(256 + prefix);
                out.put(n & ((1 << extra) - 1),extra);
                out.put(distance == width ? 0 : 1,1);
                i += length;
            } else {
                out.green((pixel >>> 8) & 255);
                out.literal(pixel >>> 16);
                out.literal(pixel);
                if (alpha) out.literal(pixel >>> 24);
                i++;
            }
        }
        if (out.count > 0) out.bytes.write(out.pending);
        int size = out.bytes.size(), padded = (size + 1) & ~1;
        ByteBuffer riff = ByteBuffer.allocate(20+padded).order(ByteOrder.LITTLE_ENDIAN);
        riff.putInt(0x46464952).putInt(12+padded).putInt(0x50424557).putInt(0x4c385056).putInt(size);
        riff.put(out.bytes.toByteArray());
        return riff.array();
    }

    // G has 280 symbols: 232 eight-bit and 48 nine-bit codes. Other channels have 256.
    private void tree(boolean green) {
        put(0,1);
        put(9,4);
        for (int i = 0; i < 13; i++) put(i >= 11 ? 1 : 0,3);
        put(0,1);
        for (int i = 0; i < (green ? 280 : 256); i++) put(green && i >= 232 ? 1 : 0,1);
    }

    private void green(int n) {
        if (n < 232) literal(n);
        else put(Integer.reverse(n+232) >>> 23,9);
    }

    private void literal(int n) { put(Integer.reverse(n) >>> 24,8); }

    private void put(int bits, int length) {
        pending |= bits << count;
        count += length;
        while (count >= 8) {
            bytes.write(pending);
            pending >>>= 8;
            count -= 8;
        }
    }
}
