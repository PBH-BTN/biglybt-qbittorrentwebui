package com.ghostchu.biglybtplug.qbtwebui;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.*;
import org.eclipse.swt.widgets.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** SWT resources stay on the UI thread. Raster conversion and encoding run on the HTTP worker. */
final class SwtFrame {
    private static final int MAX_PIXELS = 8_388_608;
    private final ImageData data;
    private final int background;
    private final boolean opaque;
    private final List<Rectangle> protectedAreas = new ArrayList<>(), masks = new ArrayList<>();
    final int width, height;
    final long number, paint;
    final int permission;

    static Point size(Control control) {
        if (control instanceof Shell shell) {
            Rectangle client = shell.getClientArea();
            return new Point(client.width,client.height);
        }
        return control.getSize();
    }

    SwtFrame(Control root, boolean opaque, long number, int permission, long paint) {
        this.paint = paint;
        this.opaque = opaque;
        this.number = number;
        this.permission = permission;
        Point size = size(root);
        width = size.x;
        height = size.y;
        if (width <= 0 || height <= 0) throw new ApiError(409,"View is not laid out");
        if (width > 8192 || height > 8192 || (long)width * height > MAX_PIXELS)
            throw new ApiError(413,"View exceeds the frame size limit");
        background = rgb(root.getBackground().getRGB());
        Display display = root.getDisplay();
        Image image = new Image(display,width,height);
        try {
            GC gc = new GC(image);
            try {
                gc.setBackground(root.getBackground());
                gc.fillRectangle(0,0,width,height);
                // Shell.print can include the OS decorations. Some shells draw their
                // actual content directly in Paint (including the notification text).
                // Use a separate GC so listener clipping and alpha cannot affect children.
                if (root instanceof Shell shell && shell.isListening(SWT.Paint)) {
                    gc.setForeground(shell.getForeground());
                    gc.setFont(shell.getFont());
                    Event event = new Event();
                    event.gc = gc;
                    event.width = width;
                    event.height = height;
                    shell.notifyListeners(SWT.Paint,event);
                    if (shell.isDisposed()) throw new ApiError(410,"Window closed while painting");
                }
            } finally { gc.dispose(); }
            inspect(root,root);
            gc = new GC(image);
            try {
                if (root instanceof Shell shell) {
                    var children = shell.getChildren();
                    for (int i=children.length-1; i>=0; i--) {
                        Control child = children[i];
                        if (child.isDisposed() || !child.getVisible()) continue;
                        Rectangle bounds = child.getBounds();
                        if (bounds.width <= 0 || bounds.height <= 0 || !bounds.intersects(0,0,width,height)) continue;
                        if ((long)bounds.width*bounds.height > MAX_PIXELS) throw new ApiError(413,"Child too large");
                        Image part = new Image(display,bounds.width,bounds.height);
                        try {
                            GC brush = new GC(part);
                            try {
                                brush.setBackground(child.getBackground());
                                brush.fillRectangle(0,0,bounds.width,bounds.height);
                                if (!child.print(brush)) throw new ApiError(409,"Window child cannot be printed");
                            } finally { brush.dispose(); }
                            gc.drawImage(part,bounds.x,bounds.y);
                        } finally { part.dispose(); }
                    }
                } else if (!root.print(gc)) throw new ApiError(409,"View cannot be printed");
            } finally { gc.dispose(); }
            data = image.getImageData(100);
        } finally { image.dispose(); }
    }

    private void inspect(Control root,Control control) {
        Rectangle bounds = control == root ? new Rectangle(0,0,width,height)
                : root.getDisplay().map(control.getParent(),root,control.getBounds());
        if (!bounds.intersects(0,0,width,height)) return;
        if (sensitive(control)) masks.add(bounds);
        if (!(control instanceof Composite) || control instanceof Text || control instanceof Table
                || control instanceof Tree || control instanceof Combo || control instanceof Spinner
                || control instanceof org.eclipse.swt.custom.StyledText) {
            if (!(control instanceof Label label) || label.getImage() != null) protectedAreas.add(bounds);
        }
        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren())
                if (!child.isDisposed() && child.getVisible()) inspect(root,child);
        }
    }

    static boolean sensitive(Control control) {
        if (control instanceof Text text) return text.getEchoChar() != 0 || (text.getStyle() & SWT.PASSWORD) != 0;
        if (control instanceof Label label) {
            String value = label.getText();
            return value.startsWith("qbt_") || value.matches("[a-zA-Z0-9_-]{16}");
        }
        return false;
    }

    private static int rgb(RGB color) {
        return 0xff000000 | color.red << 16 | color.green << 8 | color.blue;
    }

    private static int channel(int pixel,int mask,int shift) {
        int v = pixel & mask;
        return (shift < 0 ? v >>> -shift : v << shift) & 255;
    }

    byte[] encode() {
        return encode(width, height, pixels());
    }

    byte[] encode(int w, int h, int[] argb) {
        return WebP.encode(w, h, argb, !opaque);
    }

    /** A fresh, masked ARGB raster. Only these pixels may enter the reference cache. */
    int[] pixels() {
        int[] pixels = new int[width*height];
        PaletteData palette = data.palette;
        if (data.width != width || data.height != height) throw new ApiError(409,"SWT scale changed");
        for (int y=0;y<height;y++) data.getPixels(0,y,width,pixels,y*width);
        for (int i=0; i<pixels.length; i++) {
            int p = pixels[i];
            pixels[i] = palette.isDirect ? 0xff000000
                    | channel(p,palette.redMask,palette.redShift)<<16
                    | channel(p,palette.greenMask,palette.greenShift)<<8
                    | channel(p,palette.blueMask,palette.blueShift) : rgb(palette.getRGB(p));
        }
        if (!opaque) clearBackground(pixels);
        for (Rectangle mask : masks) fill(mask,(i,end) -> Arrays.fill(pixels,i,end,0xff777777));
        return pixels;
    }

    private void fill(Rectangle r,java.util.function.BiConsumer<Integer,Integer> span) {
        int x = Math.max(0,r.x), stop = Math.min(width,r.x+r.width);
        if (stop <= x) return;
        for (int y=Math.max(0,r.y); y<Math.min(height,r.y+r.height); y++)
            span.accept(y*width+x,y*width+stop);
    }

    // Only edge-connected background is removed. Never color-key white throughout a
    // frame: text editors, images, tables and the insides of icons must remain opaque.
    private void clearBackground(int[] pixels) {
        boolean[] keep = new boolean[pixels.length];
        for (Rectangle r : protectedAreas) fill(r,(i,end) -> Arrays.fill(keep,i,end,true));
        int[] queue = new int[pixels.length];
        int tail = 0;
        for (int x=0; x<width; x++) {
            tail = enqueue(pixels,keep,queue,tail,x);
            tail = enqueue(pixels,keep,queue,tail,pixels.length-width+x);
        }
        for (int i=0; i<pixels.length; i+=width) {
            tail = enqueue(pixels,keep,queue,tail,i);
            tail = enqueue(pixels,keep,queue,tail,i+width-1);
        }
        for (int h=0; h<tail; h++) {
            int i = queue[h];
            if (i%width != 0) tail = enqueue(pixels,keep,queue,tail,i-1);
            if (i%width != width-1) tail = enqueue(pixels,keep,queue,tail,i+1);
            if (i>=width) tail = enqueue(pixels,keep,queue,tail,i-width);
            if (i+width<pixels.length) tail = enqueue(pixels,keep,queue,tail,i+width);
        }
    }

    private int enqueue(int[] pixels,boolean[] keep,int[] queue,int tail,int i) {
        if (!keep[i] && pixels[i] == background) {
            pixels[i] = 0;
            queue[tail++] = i;
        }
        return tail;
    }
}
