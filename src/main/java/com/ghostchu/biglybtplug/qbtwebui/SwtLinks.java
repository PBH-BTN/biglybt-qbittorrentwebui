package com.ghostchu.biglybtplug.qbtwebui;

import com.biglybt.ui.swt.mainwindow.SystemWarningWindow; //TODO: Internal usage
import com.biglybt.ui.swt.shells.GCStringPrinter; //TODO: Internal usage
import com.biglybt.ui.swt.shells.MessageBoxShell; //TODO: Internal usage
import com.biglybt.ui.swt.skin.SWTSkinObjectText2; //TODO: Internal usage
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.MouseListener;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.graphics.TextLayout;
import org.eclipse.swt.widgets.*;

import java.util.ArrayList;
import java.util.regex.Pattern;

/** Hit testing on the SWT thread. No URI or control identity comes from the request. */
final class SwtLinks {
    private SwtLinks() {}

    // null passes the original event to SWT. BLOCK suppresses a launch listener
    // (e.g. a click in the empty space to the right of a clickable label).
    record Hit(String url, int start) {}
    private static final Hit BLOCK = new Hit(null,-1);
    private static final Pattern SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:");
    private static final Pattern ANCHOR = Pattern.compile(
            "(?i)<a(?:\\s+href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'<>]+)))?\\s*>([^<>]*)</a\\s*>");

    private static Hit destination(String url, int start) {
        return url != null && url.length() <= 8192 && HostMarkup.safeLink(url) ? new Hit(url,start) : BLOCK;
    }

    static Hit hit(Control widget, Point p) {
        if (widget.isDisposed()) return BLOCK;
        if (widget instanceof Link link) return link(link,p);
        if (!widget.isListening(SWT.MouseUp)) return null;
        if (widget instanceof Label || widget instanceof CLabel) return label(widget,p);
        if (widget instanceof StyledText text && text.getData("Utils.setTextWithURLs") != null) { //TODO: Internal usage
            int at = text.getOffsetAtPoint(p);
            if (at < 0 || at >= text.getCharCount()) return null;
            var range = text.getStyleRangeAtOffset(at);
            return range != null && range.data instanceof String url ? destination(url,range.start) : null;
        }
        if (widget instanceof Shell shell) {
            for (var listener : shell.getTypedListeners(SWT.MouseUp,MouseListener.class).toList()) {
                if (listener.getClass().getEnclosingClass() != SystemWarningWindow.class) continue; //TODO: Internal usage
                Object warning = read(listener,"this$0"); //TODO: Internal usage
                if (!(warning instanceof SystemWarningWindow) || read(warning,"shell") != shell) return BLOCK; //TODO: Internal usage
                if (read(warning,"rectX") instanceof Rectangle close && close.contains(p)) return null; //TODO: Internal usage
                return printed(read(warning,"spText"),p,true); //TODO: Internal usage
            }
        } else if (widget instanceof Canvas) {
            if (widget.getData("SkinObject") instanceof SWTSkinObjectText2 skin) //TODO: Internal usage
                return printed(read(skin,"lastStringPrinter"),p,false); //TODO: Internal usage
            for (var listener : widget.getListeners(SWT.MouseUp)) {
                if (listener.getClass().getEnclosingClass() == MessageBoxShell.class) //TODO: Internal usage
                    return printed(read(listener,"sp"),p,false); //TODO: Internal usage
            }
        }
        return null;
    }

    private static Object read(Object owner, String field) {
        try {
            var f = owner.getClass().getDeclaredField(field); //TODO: Internal usage
            return f.trySetAccessible() ? f.get(owner) : null; //TODO: Internal usage
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static Hit printed(Object object, Point p, boolean warning) {
        if (!(object instanceof GCStringPrinter printer)) return BLOCK; //TODO: Internal usage
        var hit = printer.getHitUrl(p.x,p.y); //TODO: Internal usage
        if (hit == null) return null;
        String url = hit.url; //TODO: Internal usage
        if (warning && "details".equals(url)) return null; // BiglyBT opens its own details dialog.
        if (!warning && url != null && url.startsWith(":")) return null;
        return destination(url,0);
    }

    // AboutWindow's CLabels and LinkLabel/LinkSwtParameter store the actual
    // target in the widget's unkeyed data. Other hand-cursor buttons may
    // contain a Runnable, or unrelated metadata, and keep their own callbacks.
    private static Hit label(Control widget, Point p) {
        if (!(widget.getData() instanceof String url) || !SCHEME.matcher(url).find() //TODO: Internal usage
                || !widget.getDisplay().getSystemCursor(SWT.CURSOR_HAND).equals(widget.getCursor())) return null;
        int margin = widget.getBorderWidth();
        String text;
        int align;
        Point size = widget.getSize();
        Rectangle area = new Rectangle(margin,margin,size.x-2*margin,size.y-2*margin);
        if (widget instanceof CLabel c) {
            if (c.getImage() != null) return BLOCK;
            text = c.getText();
            align = c.getAlignment();
            area = c.getClientArea();
            area.x += c.getLeftMargin();
            area.y += c.getTopMargin();
            area.width -= c.getLeftMargin()+c.getRightMargin();
            area.height -= c.getTopMargin()+c.getBottomMargin();
        } else {
            Label label = (Label)widget;
            if (label.getImage() != null) return BLOCK;
            text = label.getText();
            align = label.getAlignment();
        }
        if (text == null || text.isBlank()) return BLOCK;
        text = caption(text);
        int at = offset(widget,text,area,align,p);
        return at < 0 ? BLOCK : destination(url,0);
    }

    private record Span(int start, int end, String url) {}

    private static Hit link(Link link, Point p) {
        String raw = link.getText();
        if (raw.isEmpty() || raw.length() > 32768) return null;
        var matcher = ANCHOR.matcher(raw);
        var spans = new ArrayList<Span>();
        var text = new StringBuilder();
        int pos = 0;
        while (matcher.find()) {
            text.append(caption(raw.substring(pos,matcher.start())));
            int start = text.length();
            text.append(caption(matcher.group(4)));
            String href = matcher.group(1) != null ? matcher.group(1) : matcher.group(2) != null
                    ? matcher.group(2) : matcher.group(3) != null ? matcher.group(3) : matcher.group(4);
            spans.add(new Span(start,text.length(),href.replace("&amp;","&")));
            pos = matcher.end();
        }
        if (spans.isEmpty()) return null;
        text.append(caption(raw.substring(pos)));
        Point size = link.getSize();
        int inset = link.getBorderWidth();
        Rectangle area = new Rectangle(inset,inset,size.x-2*inset,size.y-2*inset);
        int at = offset(link,text.toString(),area,SWT.LEFT,p);
        for (Span span : spans) if (at >= span.start && at < span.end) return destination(span.url,span.start);
        return null;
    }

    private static String caption(String text) {
        return text.replace("&&","\0").replace("&","").replace('\0','&');
    }

    // Link exposes markup but no portable hit-test API. Use the SWT font,
    // orientation and wrapping, then verify the returned glyph's rectangle:
    // getOffset alone snaps even clicks in blank space to the nearest glyph.
    private static int offset(Control widget, String text, Rectangle area, int align, Point point) {
        if (!area.contains(point) || text.isEmpty()) return -1;
        TextLayout layout = new TextLayout(widget.getDisplay());
        try {
            layout.setFont(widget.getFont());
            layout.setOrientation(widget.getOrientation());
            layout.setText(text);
            boolean wrap = (widget.getStyle() & SWT.WRAP) != 0;
            if (wrap) {
                layout.setWidth(area.width);
                layout.setAlignment(align);
            }
            Rectangle bounds = layout.getBounds();
            int x = point.x-area.x, y = point.y-area.y;
            if (widget instanceof CLabel) y -= Math.max(0,(area.height-bounds.height)/2);
            if (!wrap && align != SWT.LEFT) x -= Math.max(0,area.width-bounds.width)/(align == SWT.CENTER ? 2 : 1);
            if (!bounds.contains(x,y)) return -1;
            int at = layout.getOffset(x,y,new int[1]);
            return at >= 0 && at < text.length() && layout.getBounds(at,at).contains(x,y) ? at : -1;
        } finally {
            layout.dispose();
        }
    }
}
