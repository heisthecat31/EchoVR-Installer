package com.echovr.installer.core;

import java.io.IOException;

/** A failure whose message is written for the player and can be shown as it is. */
public class InstallException extends IOException {
    public InstallException(String message) {
        super(message);
    }

    public InstallException(String message, Throwable cause) {
        super(message, cause);
    }
}
