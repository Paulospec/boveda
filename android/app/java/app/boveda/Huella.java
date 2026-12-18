package app.boveda;

import android.app.Activity;
import android.content.Context;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Abrir con la huella.
 *
 * La contraseña maestra se guarda cifrada (AES-256-GCM) con una llave que vive en el chip
 * de seguridad del celular (Android Keystore) y que:
 *  - no se puede sacar del chip, ni siquiera con root;
 *  - solo se puede usar justo después de poner una huella válida;
 *  - se invalida sola si alguien agrega o quita una huella en el celular.
 *
 * Archivo huella.bin = largo del IV (1 byte) | IV | contraseña maestra cifrada.
 */
final class Huella {
    private static final String ALIAS = "boveda-huella";
    private final File archivo;

    interface Resultado {
        void ok(Cipher autenticado);

        /** mensaje == null: la persona canceló, no hay nada que mostrar. */
        void error(String mensaje);
    }

    Huella(Context c) {
        archivo = new File(c.getFilesDir(), "huella.bin");
    }

    boolean activada() {
        return archivo.exists();
    }

    /** null si se puede usar; si no, el motivo. */
    static String problema(Context c) {
        if (Build.VERSION.SDK_INT >= 30) {
            BiometricManager bm = c.getSystemService(BiometricManager.class);
            int r = bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG);
            if (r == BiometricManager.BIOMETRIC_SUCCESS) return null;
            if (r == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED)
                return "Primero registra una huella en los Ajustes del celular.";
            return "Este celular no tiene un lector de huella seguro disponible.";
        }
        if (Build.VERSION.SDK_INT == 29) {
            BiometricManager bm = c.getSystemService(BiometricManager.class);
            int r = bm.canAuthenticate();
            if (r == BiometricManager.BIOMETRIC_SUCCESS) return null;
            if (r == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED)
                return "Primero registra una huella en los Ajustes del celular.";
            return "Este celular no tiene lector de huella disponible.";
        }
        return null; // Android 9: el propio diálogo avisa si no hay huella
    }

    /** Borra la contraseña cifrada y la llave del chip. */
    void desactivar() {
        //noinspection ResultOfMethodCallIgnored
        archivo.delete();
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            ks.deleteEntry(ALIAS);
        } catch (Exception ignorada) {
            // si no estaba, no hay nada que borrar
        }
    }

    /** Llave nueva en el chip y un cifrador listo para usar después de la huella. */
    Cipher cifradorNuevo() throws Exception {
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true);
        if (Build.VERSION.SDK_INT >= 30) {
            // 0 segundos = hace falta la huella en cada uso, no "durante un rato".
            b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(b.build());
        SecretKey k = kg.generateKey();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, k);
        return c;
    }

    /** Después de la huella: cifra la maestra y la guarda. */
    void guardar(Cipher autenticado, byte[] maestra) throws Exception {
        byte[] cifrada = autenticado.doFinal(maestra);
        byte[] iv = autenticado.getIV();
        File tmp = new File(archivo.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(iv.length);
            out.write(iv);
            out.write(cifrada);
            out.getFD().sync();
        }
        if (!tmp.renameTo(archivo)) throw new IllegalStateException("no se pudo guardar");
    }

    /**
     * Cifrador para leer la maestra. Lanza KeyPermanentlyInvalidatedException si cambiaron
     * las huellas del celular.
     */
    Cipher descifrador() throws Exception {
        byte[] d = Files.readAllBytes(archivo.toPath());
        byte[] iv = Arrays.copyOfRange(d, 1, 1 + (d[0] & 0xFF));
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
        if (k == null) throw new IllegalStateException("falta la llave de la huella");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(128, iv));
        return c;
    }

    /** Después de la huella: devuelve la maestra (quien llama la llena de ceros). */
    byte[] leer(Cipher autenticado) throws Exception {
        byte[] d = Files.readAllBytes(archivo.toPath());
        int inicio = 1 + (d[0] & 0xFF);
        return autenticado.doFinal(d, inicio, d.length - inicio);
    }

    /** Muestra el diálogo de huella del sistema. */
    static CancellationSignal pedir(Activity a, String titulo, Cipher c, final Resultado r) {
        BiometricPrompt.Builder b = new BiometricPrompt.Builder(a).setTitle(titulo);
        if (Build.VERSION.SDK_INT >= 30) {
            b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        }
        b.setNegativeButton("Usar contraseña", a.getMainExecutor(), (d, w) -> r.error(null));
        CancellationSignal cancelar = new CancellationSignal();
        b.build().authenticate(new BiometricPrompt.CryptoObject(c), cancelar, a.getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult res) {
                        r.ok(res.getCryptoObject().getCipher());
                    }

                    @Override
                    public void onAuthenticationError(int codigo, CharSequence mensaje) {
                        boolean cancelado = codigo == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                                || codigo == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                                || codigo == 13; // BIOMETRIC_ERROR_NEGATIVE_BUTTON (oculta en el SDK)
                        r.error(cancelado ? null : String.valueOf(mensaje));
                    }
                });
        return cancelar;
    }
}
