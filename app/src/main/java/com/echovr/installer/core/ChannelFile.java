package com.echovr.installer.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

/** EVR/evr-channel.json: the channel the player picked, for the game (EVR-Runtime: evr-updater channel.rs, PICK_FILE). */
public final class ChannelFile {
    static final String NAME = "evr-channel.json";

    private ChannelFile() {}

    /**
     * @param gameFiles Android/media/com.readyatdawn.r15/files
     * @return whether the file says so now
     */
    public static synchronized boolean write(File gameFiles, boolean beta) {
        File evr = new File(gameFiles, "EVR"), file = new File(evr, NAME), part = new File(evr, NAME + ".part");
        byte[] text = ("{\"channel\":\"" + (beta ? "beta" : "stable") + "\"}").getBytes(StandardCharsets.UTF_8);
        try {
            if (file.isFile() && Arrays.equals(Files.readAllBytes(file.toPath()), text)) return true;
            Files.createDirectories(evr.toPath());
            Files.write(part.toPath(), text);
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException | RuntimeException e) {
            part.delete();
            return false;
        }
    }
}
