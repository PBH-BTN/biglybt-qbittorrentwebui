package com.ghostchu.biglybtplug.qbtwebui;

public final class ApiError extends RuntimeException {
    public final int status;

    public ApiError(int status, String message) {
        super(message);
        this.status = status;
    }
}
