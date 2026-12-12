package com.ghostchu.biglybtplug.qbtwebui;

import org.eclipse.swt.widgets.Display;
import java.util.concurrent.*;

final class SwtThread {
    private SwtThread() {}

    static <T> T call(Display display, Callable<T> work) {
        if (display == null || display.isDisposed()) throw new ApiError(503,"SWT is unavailable");
        FutureTask<T> operation = new FutureTask<>(work);
        if (Display.getCurrent() == display) operation.run();
        else display.asyncExec(operation);
        try {
            return operation.get(5, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ApiError error) throw error;
            throw new ApiError(409,"SWT operation failed (" + cause.getClass().getSimpleName() + ")");
        } catch (TimeoutException | InterruptedException e) {
            operation.cancel(false);
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new ApiError(503,"SWT did not respond in time");
        }
    }
}
