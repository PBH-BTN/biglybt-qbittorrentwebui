package com.ghostchu.biglybtplug.qbtwebui;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;

import java.util.*;
import java.util.concurrent.TimeUnit;

/** Track paints on live controls and their descendants. Only the HTTP worker waits.
 * A paint filter runs before widget listeners. The subsequent capture is dispatched
 * via the SWT queue, after the paint returns, never recursively inside the filter. */
final class SwtPaints {
    private final Display display;
    private final org.eclipse.swt.widgets.Listener filter = this::changed;
    private final Map<Control,Set<Stamp>> roots = new IdentityHashMap<>();
    private int printing;
    private final Object signal = new Object();

    static final class Stamp {
        private Control root;
        private volatile long revision = 1;
        long revision() { return revision; }
    }
    record Watch(String id, Stamp stamp, long since) {}

    SwtPaints(Display display) { this.display = display; }

    void observe(Stamp stamp, Control root) {
        if (stamp.root == root) return;
        forget(stamp);
        if (roots.isEmpty()) display.addFilter(SWT.Paint,filter);
        if (stamp.revision < 0) stamp.revision = 1;
        roots.computeIfAbsent(root, key -> new HashSet<>()).add(stamp);
        stamp.root = root;
    }

    void forget(Stamp stamp) {
        if (stamp.root == null) return;
        Set<Stamp> stamps = roots.get(stamp.root);
        stamps.remove(stamp);
        if (stamps.isEmpty()) roots.remove(stamp.root);
        if (roots.isEmpty() && !display.isDisposed()) display.removeFilter(SWT.Paint,filter);
        stamp.root = null;
        stamp.revision = -1;
        wake();
    }

    private void changed(Event e) {
        if (printing != 0 || !(e.widget instanceof Control control)) return;
        boolean dirty = false;
        for (Control node = control; node != null && !node.isDisposed(); node = node.getParent()) {
            var targets = roots.get(node);
            if (targets != null) {
                for (Stamp stamp : targets) stamp.revision++;
                dirty = true;
            }
            // A dialog has its own surface, even when owned by the main shell.
            if (node instanceof Shell) break;
        }
        if (dirty) wake();
    }

    private void wake() {
        synchronized (signal) { signal.notifyAll(); }
    }

    SwtFrame capture(Control control, boolean opaque, long frame, int permission, Stamp stamp) {
        observe(stamp,control);
        // Control.print can synchronously issue SWT.Paint. Do not subscribe to
        // our own prints or one browser request could start an infinite loop.
        printing++;
        try {
            SwtFrame result = new SwtFrame(control,opaque,frame,permission,stamp.revision);
            // Win32 can also leave descendant windows invalidated after print.
            // Flush just this subtree before re-enabling paint notifications.
            flush(control);
            return result;
        }
        finally { printing--; }
    }

    private void flush(Control control) {
        if (control.isDisposed() || !control.getVisible()) return;
        control.update();
        if (control instanceof Composite c && !c.isDisposed())
            for (Control child : c.getChildren()) flush(child);
    }

    List<String> await(List<Watch> watch) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1200);
        synchronized (signal) {
            while (true) {
                var changes = new ArrayList<String>();
                for (Watch w : watch) {
                    long current = w.stamp.revision;
                    if (current < 0) return List.of();
                    if (current > w.since) changes.add(w.id);
                }
                long remaining = deadline - System.nanoTime();
                if (!changes.isEmpty() || remaining <= 0) return changes;
                try { TimeUnit.NANOSECONDS.timedWait(signal,remaining); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return List.of();
                }
            }
        }
    }
}
