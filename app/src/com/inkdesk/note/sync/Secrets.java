package com.inkdesk.note.sync;

import com.inkdesk.note.T;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Cloud credentials, encrypted with a key that never leaves the Android keystore. */
public final class Secrets {
    private static final String ALIAS = "inknote-cloud";

    /** The key store is slow, and the shelf asks several times whenever it is drawn. Keyed by what is stored, so it can not be out of date. */
    private static final java.util.Map<String, String> read = new java.util.concurrent.ConcurrentHashMap<>();

    private Secrets() {}

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("secrets", Context.MODE_PRIVATE); }

    private static SecretKey key() throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
        if (k != null) return k;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }

    public static void put(Context c, String name, String value) throws IOException {
        if (value == null) {
            prefs(c).edit().remove(name).apply();
            return;
        }
        try {
            Cipher x = Cipher.getInstance("AES/GCM/NoPadding");
            x.init(Cipher.ENCRYPT_MODE, key());
            byte[] d = x.doFinal(value.getBytes(StandardCharsets.UTF_8));
            prefs(c).edit().putString(name, Base64.encodeToString(x.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(d, Base64.NO_WRAP)).apply();
        } catch (GeneralSecurityException e) {
            throw new IOException(T.s("无法安全保存登录信息"), e);
        }
    }

    /** null when missing or unreadable (then the user signs in again). */
    public static String get(Context c, String name) {
        String s = prefs(c).getString(name, null);
        if (s == null) return null;
        String known = read.get(s);
        if (known != null) return known;
        try {
            String[] p = s.split(":");
            Cipher x = Cipher.getInstance("AES/GCM/NoPadding");
            x.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP)));
            known = new String(x.doFinal(Base64.decode(p[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
            read.put(s, known);
            return known;
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            return null;
        }
    }
}
