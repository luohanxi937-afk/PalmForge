package app.pforge.app.codex.security;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Stores the API key encrypted by an app-private Android Keystore key. */
public final class ApiKeyStore {
    private static final String API_PREFS = "palmforge_api";
    private static final String LEGACY_SECRET_PREFS = "palmforge_secrets";
    private static final String KEY_ALIAS = "palmforge_api_key_v1";
    private static final String CIPHERTEXT = "api_key_ciphertext";
    private static final String IV = "api_key_iv";

    public static final class CredentialUnavailableException extends Exception {
        CredentialUnavailableException(Throwable cause) {
            super("已保存的 API 密钥无法解密，请重新输入", cause);
        }
    }

    private ApiKeyStore() {
    }

    public static synchronized String load(Context context) {
        try {
            return loadOrThrow(context);
        } catch (Exception ignored) {
            return "";
        }
    }

    public static synchronized String loadOrThrow(Context context) throws Exception {
        SharedPreferences preferences = context.getSharedPreferences(API_PREFS, Context.MODE_PRIVATE);
        String encrypted = encryptedValue(preferences);
        if (encrypted != null) return encrypted;

        SharedPreferences legacySecrets = context.getSharedPreferences(LEGACY_SECRET_PREFS, Context.MODE_PRIVATE);
        encrypted = encryptedValue(legacySecrets);
        if (encrypted != null) {
            save(context, encrypted);
            return encrypted;
        }

        String legacyKey = preferences.getString("api_key", "");
        legacyKey = legacyKey == null ? "" : legacyKey;
        if (!legacyKey.isEmpty()) save(context, legacyKey);
        else preferences.edit().remove("api_key").apply();
        return legacyKey;
    }

    public static synchronized boolean hasUsableCredential(Context context) {
        try {
            return !loadOrThrow(context).isEmpty();
        } catch (Exception ignored) {
            return false;
        }
    }

    public static synchronized void putEncrypted(SharedPreferences.Editor editor, String apiKey) throws Exception {
        String value = apiKey == null ? "" : apiKey;
        editor.remove("api_key");
        if (value.isEmpty()) {
            editor.remove(CIPHERTEXT).remove(IV);
            return;
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        editor.putString(CIPHERTEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP));
        editor.putString(IV, Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP));
    }

    public static synchronized void save(Context context, String apiKey) throws Exception {
        SharedPreferences.Editor editor = context
            .getSharedPreferences(API_PREFS, Context.MODE_PRIVATE).edit();
        putEncrypted(editor, apiKey);
        if (!editor.commit()) throw new IllegalStateException("无法保存加密 API 密钥");
        if (!clearLegacyStorage(context)) {
            throw new IllegalStateException("无法清理旧版 API 密钥存储");
        }
    }

    public static synchronized boolean clearLegacyStorage(Context context) {
        boolean legacySecretsCleared = context
            .getSharedPreferences(LEGACY_SECRET_PREFS, Context.MODE_PRIVATE)
            .edit().clear().commit();
        boolean plaintextCleared = context
            .getSharedPreferences(API_PREFS, Context.MODE_PRIVATE)
            .edit().remove("api_key").commit();
        return legacySecretsCleared && plaintextCleared;
    }

    private static String encryptedValue(SharedPreferences preferences) throws CredentialUnavailableException {
        String ciphertext = preferences.getString(CIPHERTEXT, "");
        String iv = preferences.getString(IV, "");
        boolean hasCiphertext = ciphertext != null && !ciphertext.isEmpty();
        boolean hasIv = iv != null && !iv.isEmpty();
        if (!hasCiphertext && !hasIv) return null;
        if (!hasCiphertext || !hasIv) return decryptFailure(null);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(),
                new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            return new String(cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception error) {
            return decryptFailure(error);
        }
    }

    private static String decryptFailure(Throwable cause) throws CredentialUnavailableException {
        throw new CredentialUnavailableException(cause);
    }

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        SecretKey existing = (SecretKey) keyStore.getKey(KEY_ALIAS, null);
        if (existing != null) return existing;

        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build());
        return generator.generateKey();
    }
}
