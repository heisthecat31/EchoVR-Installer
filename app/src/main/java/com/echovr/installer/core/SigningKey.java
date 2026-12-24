package com.echovr.installer.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * The key this headset signs its own Echo VR with. It is made here, once, and kept as a PEM file on shared storage:
 * Android only installs a game over the old one when both have the same signer, so the key has to outlive this app.
 * Nothing in here may ever be logged.
 */
public final class SigningKey {
    private static final String KEY = "PRIVATE KEY", CERTIFICATE = "CERTIFICATE";

    public final PrivateKey privateKey;
    public final X509Certificate certificate;

    private SigningKey(PrivateKey privateKey, X509Certificate certificate) {
        this.privateKey = privateKey;
        this.certificate = certificate;
    }

    /** Not the key itself: the certificate's sha256, as Android reports it for an installed app. */
    public String certificateSha256() {
        try {
            return Hashes.sha256(certificate.getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("certificate");
        }
    }

    @Override
    public String toString() {
        return "SigningKey";
    }

    /** The key in the file, or null if there is none or it is damaged. An unreadable file is an error, not "none". */
    public static SigningKey load(File file) throws IOException {
        if (!file.exists() || file.length() > 65536) return null;
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) text.write(buffer, 0, n);
        } catch (IOException e) {
            throw new InstallException("This headset's Echo VR key couldn't be read from storage. Check the installer's storage permission.");
        }
        try {
            String pem = new String(text.toByteArray(), StandardCharsets.US_ASCII);
            PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(block(pem, KEY)));
            X509Certificate certificate = parseCertificate(block(pem, CERTIFICATE));
            // Both halves have to belong together
            byte[] probe = {1, 2, 3};
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(key);
            s.update(probe);
            byte[] signed = s.sign();
            s.initVerify(certificate.getPublicKey());
            s.update(probe);
            return s.verify(signed) ? new SigningKey(key, certificate) : null;
        } catch (GeneralSecurityException | RuntimeException e) {
            return null; // damaged; the exception could quote the key, so it goes no further
        }
    }

    /** The key in the file, or a new one written there. A damaged file is kept next to it under another name. */
    public static SigningKey loadOrCreate(File file) throws IOException {
        SigningKey existing = load(file);
        if (existing != null) return existing;
        File dir = file.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw cannotSave();
        if (file.exists()) {
            File aside = new File(dir, file.getName() + ".damaged-" + System.currentTimeMillis());
            if (!file.renameTo(aside)) throw cannotSave();
        }

        SigningKey created;
        try {
            created = generate();
        } catch (GeneralSecurityException | IOException e) {
            throw new InstallException("This headset couldn't make its Echo VR key.");
        }
        File temp = new File(dir, file.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(created.toPem().getBytes(StandardCharsets.US_ASCII));
            out.getFD().sync();
        } catch (IOException e) {
            temp.delete();
            throw cannotSave();
        }
        if (!temp.renameTo(file)) {
            temp.delete();
            throw cannotSave();
        }
        // Signing with a key that isn't safely stored would leave a game nobody can install over
        SigningKey stored = load(file);
        if (stored == null || !stored.certificate.equals(created.certificate)) throw cannotSave();
        return stored;
    }

    private static InstallException cannotSave() {
        return new InstallException("This headset's Echo VR key couldn't be saved. Check the installer's storage permission and free space.");
    }

    private String toPem() throws IOException {
        try {
            return "Echo VR Installer: the key this headset signs its own Echo VR with.\n"
                    + "Keep this file, or Echo VR has to be uninstalled before it can be installed again. Don't share it.\n"
                    + pem(KEY, privateKey.getEncoded()) + pem(CERTIFICATE, certificate.getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IOException("certificate");
        }
    }

    private static String pem(String type, byte[] der) {
        String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
        return "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n";
    }

    private static byte[] block(String pem, String type) throws GeneralSecurityException {
        String begin = "-----BEGIN " + type + "-----";
        int from = pem.indexOf(begin), to = pem.indexOf("-----END " + type + "-----");
        if (from < 0 || to < from) throw new GeneralSecurityException("no " + type);
        return Base64.getMimeDecoder().decode(pem.substring(from + begin.length(), to));
    }

    // --- Making a key: Android has no public API for a self-signed certificate around an exportable key ---

    private static SigningKey generate() throws GeneralSecurityException, IOException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();

        byte[] sha256WithRsa = der(0x30, der(0x06, new byte[] {0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 1, 1, 11}), der(0x05));
        byte[] commonName = der(0x30, der(0x06, new byte[] {0x55, 4, 3}), der(0x0c, "Echo VR on this headset".getBytes(StandardCharsets.UTF_8)));
        byte[] name = der(0x30, der(0x31, commonName));
        byte[] validity = der(0x30, der(0x17, ascii("200101000000Z")), der(0x18, ascii("20991231235959Z")));
        BigInteger serial = new BigInteger(63, new SecureRandom()).add(BigInteger.ONE);
        byte[] body = der(0x30, der(0xa0, der(0x02, new byte[] {2})), der(0x02, serial.toByteArray()), sha256WithRsa,
                name, validity, name, pair.getPublic().getEncoded());

        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(pair.getPrivate());
        s.update(body);
        byte[] certificate = der(0x30, body, sha256WithRsa, der(0x03, new byte[] {0}, s.sign()));
        return new SigningKey(pair.getPrivate(), parseCertificate(certificate));
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] der(int tag, byte[]... parts) {
        int length = 0;
        for (byte[] p : parts) length += p.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (length < 128) {
            out.write(length);
        } else if (length < 256) {
            out.write(0x81);
            out.write(length);
        } else {
            out.write(0x82);
            out.write(length >> 8);
            out.write(length);
        }
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    private static X509Certificate parseCertificate(byte[] der) throws GeneralSecurityException {
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
    }
}
