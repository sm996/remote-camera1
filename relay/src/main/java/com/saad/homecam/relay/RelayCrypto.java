package com.saad.homecam.relay;

import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class RelayCrypto {
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private RelayCrypto() {}

    public static String createPairingCode() {
        byte[] key = new byte[KEY_BYTES];
        RANDOM.nextBytes(key);
        return Base64.encodeToString(key, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    public static boolean isValidPairingCode(String pairingCode) {
        try {
            return decodePairingCode(pairingCode).length == KEY_BYTES;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static String roomId(String pairingCode) throws GeneralSecurityException {
        byte[] derived = derive(decodePairingCode(pairingCode), "room");
        StringBuilder id = new StringBuilder(32);
        for (int i = 0; i < 16; i++) id.append(String.format("%02x", derived[i] & 0xff));
        return id.toString();
    }

    public static String authToken(String pairingCode) throws GeneralSecurityException {
        byte[] derived = derive(decodePairingCode(pairingCode), "auth");
        return Base64.encodeToString(derived, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    public static byte[] encryptFrame(String pairingCode, byte[] jpeg) throws GeneralSecurityException {
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(derive(decodePairingCode(pairingCode), "media"), "AES"),
            new GCMParameterSpec(TAG_BITS, nonce));
        byte[] encrypted = cipher.doFinal(jpeg);
        byte[] envelope = Arrays.copyOf(nonce, nonce.length + encrypted.length);
        System.arraycopy(encrypted, 0, envelope, nonce.length, encrypted.length);
        return envelope;
    }

    public static byte[] decryptFrame(String pairingCode, byte[] envelope) throws GeneralSecurityException {
        if (envelope.length <= NONCE_BYTES + TAG_BITS / 8) {
            throw new GeneralSecurityException("Invalid encrypted frame");
        }
        byte[] nonce = Arrays.copyOfRange(envelope, 0, NONCE_BYTES);
        byte[] encrypted = Arrays.copyOfRange(envelope, NONCE_BYTES, envelope.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(derive(decodePairingCode(pairingCode), "media"), "AES"),
            new GCMParameterSpec(TAG_BITS, nonce));
        return cipher.doFinal(encrypted);
    }

    private static byte[] decodePairingCode(String pairingCode) {
        if (pairingCode == null || pairingCode.length() != 43) {
            throw new IllegalArgumentException("Invalid pairing code");
        }
        byte[] decoded = Base64.decode(pairingCode, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        if (decoded.length != KEY_BYTES) {
            throw new IllegalArgumentException("Invalid pairing code");
        }
        return decoded;
    }

    private static byte[] derive(byte[] key, String purpose) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(("HomeCam relay v1/" + purpose).getBytes(StandardCharsets.UTF_8));
    }
}
