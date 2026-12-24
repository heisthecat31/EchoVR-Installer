package com.echovr.installer.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class ChannelFileTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void saysTheLastPick() throws Exception {
        File files = new File(folder.getRoot(), "files"), file = new File(files, "EVR/evr-channel.json");
        for (boolean beta : new boolean[] {true, true, false}) {
            assertTrue(ChannelFile.write(files, beta));
            assertEquals(beta ? "{\"channel\":\"beta\"}" : "{\"channel\":\"stable\"}",
                    new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        }
        assertArrayEquals(new String[] {"evr-channel.json"}, new File(files, "EVR").list());
    }

    @Test
    public void aFolderThatCannotBeMadeIsNoCrash() throws Exception {
        assertFalse(ChannelFile.write(folder.newFile("files"), true));
    }
}
