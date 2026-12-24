package com.echovr.installer.core;

import java.io.IOException;

/** One per task, so that a new tap can never un-cancel the task before it. */
public class CancelToken {

    public static class CancelledException extends IOException {
        public CancelledException() {
            super("Cancelled.");
        }
    }

    private boolean cancelled;
    private Runnable onCancel;
    private final java.util.List<CancelToken> children = new java.util.ArrayList<>();

    /** For a second download beside the first: cancelled with this one, or alone. */
    public synchronized CancelToken child() {
        CancelToken child = new CancelToken();
        child.cancelled = cancelled;
        children.add(child);
        return child;
    }

    public synchronized boolean isCancelled() {
        return cancelled;
    }

    public void check() throws CancelledException {
        if (isCancelled()) throw new CancelledException();
    }

    /** What to do to unblock the running step (close its connection), or null for nothing. */
    public synchronized void setOnCancel(Runnable action) throws CancelledException {
        onCancel = action;
        if (cancelled && action != null) throw new CancelledException();
    }

    public void cancel() {
        Runnable action;
        java.util.List<CancelToken> all;
        synchronized (this) {
            all = new java.util.ArrayList<>(children);
            cancelled = true;
            action = onCancel;
            onCancel = null;
        }
        if (action != null) action.run();
        for (CancelToken child : all) child.cancel();
    }
}
