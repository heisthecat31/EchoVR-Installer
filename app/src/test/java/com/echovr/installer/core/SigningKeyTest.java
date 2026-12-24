package com.echovr.installer.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.android.apksig.ApkVerifier;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

public class SigningKeyTest {
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File file() {
        return new File(folder.getRoot(), "EchoVRInstaller/key.pem");
    }

    private static String text(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.US_ASCII);
    }

    @Test
    public void makesOneKeyAndUsesItAgain() throws Exception {
        assertNull(SigningKey.load(file()));
        SigningKey first = SigningKey.loadOrCreate(file());
        String saved = text(file());
        assertEquals(first.certificateSha256(), SigningKey.loadOrCreate(file()).certificateSha256());
        assertEquals(saved, text(file()));
        first.certificate.verify(first.certificate.getPublicKey());
        first.certificate.checkValidity();
        assertEquals("only the key is there", 1, file().getParentFile().list().length);
    }

    @Test
    public void anotherHeadsetGetsAnotherKey() throws Exception {
        File other = new File(folder.getRoot(), "other.pem");
        assertNotEquals(SigningKey.loadOrCreate(file()).certificateSha256(), SigningKey.loadOrCreate(other).certificateSha256());
    }

    @Test
    public void aDamagedKeyIsReplacedButKept() throws Exception {
        String old = SigningKey.loadOrCreate(file()).certificateSha256();
        byte[] saved = Files.readAllBytes(file().toPath()), cut = Arrays.copyOf(saved, saved.length / 2);
        Files.write(file().toPath(), cut);
        assertNull(SigningKey.load(file()));
        assertNotEquals(old, SigningKey.loadOrCreate(file()).certificateSha256());
        File[] aside = file().getParentFile().listFiles((dir, name) -> name.contains(".damaged-"));
        assertEquals(1, aside.length);
        assertArrayEquals(cut, Files.readAllBytes(aside[0].toPath()));
    }

    @Test
    public void aKeyWithAnotherCertificateIsNoKey() throws Exception {
        File other = new File(folder.getRoot(), "other.pem");
        SigningKey.loadOrCreate(file());
        SigningKey.loadOrCreate(other);
        String border = "-----BEGIN CERTIFICATE", a = text(file()), b = text(other);
        Files.write(file().toPath(), (a.substring(0, a.indexOf(border)) + b.substring(b.indexOf(border))).getBytes(StandardCharsets.US_ASCII));
        assertNull(SigningKey.load(file()));
    }

    @Test
    public void signsWithV2AndV3AndNeverShowsTheKey() throws Exception {
        SigningKey key = SigningKey.loadOrCreate(file());
        assertEquals("SigningKey", key.toString());
        File apk = TestFiles.zip(folder.newFile("in.apk"), TestFiles.originalFiles(), Collections.singletonList("resources.arsc"));
        File unsigned = folder.newFile("unsigned.apk"), signed = new File(folder.getRoot(), "signed.apk");
        try (PatchKit kit = PatchKit.open(new TestFiles.Kit().write(folder.newFile("kit.zip")))) {
            ApkPatcher.patch(apk, kit, unsigned, new CancelToken(), percent -> { });
        }
        ApkSigning.sign(unsigned, signed, key);
        ApkVerifier.Result old = new ApkVerifier.Builder(signed).setMinCheckedPlatformVersion(24).setMaxCheckedPlatformVersion(24).build().verify();
        assertTrue(old.isVerifiedUsingV2Scheme());
        ApkVerifier.Result now = new ApkVerifier.Builder(signed).build().verify();
        assertTrue(now.isVerifiedUsingV3Scheme());
        assertEquals(key.certificateSha256(), Hashes.sha256(now.getSignerCertificates().get(0).getEncoded()));
    }

    @Test
    public void aFailedSigningLeavesNoApk() throws Exception {
        File junk = folder.newFile("junk.apk"), signed = folder.newFile("signed.apk");
        Files.write(junk.toPath(), new byte[1000]);
        SigningKey key = SigningKey.loadOrCreate(file());
        assertThrows(IOException.class, () -> ApkSigning.sign(junk, signed, key));
        assertFalse(signed.exists());
    }
}
