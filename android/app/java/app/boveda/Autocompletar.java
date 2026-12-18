package app.boveda;

import android.app.PendingIntent;
import android.app.assist.AssistStructure;
import android.app.assist.AssistStructure.ViewNode;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.service.autofill.AutofillService;
import android.service.autofill.Dataset;
import android.service.autofill.FillCallback;
import android.service.autofill.FillContext;
import android.service.autofill.FillRequest;
import android.service.autofill.FillResponse;
import android.service.autofill.SaveCallback;
import android.service.autofill.SaveRequest;
import android.text.InputType;
import android.view.View;
import android.view.autofill.AutofillId;
import android.widget.RemoteViews;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * Servicio de autocompletar de Android: cuando tocas el campo de usuario o contraseña en otra
 * app (o en una página del navegador), Android le pregunta a Bóveda si puede rellenarlo.
 *
 * Aquí la bóveda está cerrada y así se queda: este servicio solo busca los campos y ofrece
 * una sugerencia bloqueada, «Bóveda: rellenar con huella». Al tocarla se abre Bóveda
 * (MainActivity en modo autocompletar), pides la huella o la maestra, eliges la cuenta y recién
 * ahí se entregan el usuario y la contraseña a Android, que los escribe en los campos.
 * Nada pasa por el portapapeles.
 */
public class Autocompletar extends AutofillService {
    static final String ACCION = "app.boveda.AUTOCOMPLETAR";
    static final String EXTRA_PAQUETE = "paquete", EXTRA_DOMINIO = "dominio", EXTRA_NOMBRE_APP = "nombreApp",
            EXTRA_USUARIO = "idUsuario", EXTRA_CLAVE = "idClave";
    private static int pedido = 0;

    @Override
    public void onFillRequest(FillRequest req, CancellationSignal cancelar, FillCallback respuesta) {
        try {
            respuesta.onSuccess(armar(req));
        } catch (Exception e) {
            respuesta.onSuccess(null);   // si algo sale mal, simplemente no se ofrece nada
        }
    }

    private FillResponse armar(FillRequest req) {
        List<FillContext> contextos = req.getFillContexts();
        AssistStructure estructura = contextos.get(contextos.size() - 1).getStructure();
        String paquete = estructura.getActivityComponent().getPackageName();
        // Ni dentro de Bóveda ni si todavía no creaste tu bóveda.
        if (paquete.startsWith("app.boveda")) return null;
        if (!new File(getFilesDir(), "principal.boveda").exists()) return null;

        Campos c = new Campos();
        for (int i = 0; i < estructura.getWindowNodeCount(); i++) {
            recorrer(estructura.getWindowNodeAt(i).getRootViewNode(), c);
        }
        if (c.clave == null && c.usuarioSeguro == null) return null;   // no parece un inicio de sesión
        AutofillId usuario = c.usuarioSeguro != null ? c.usuarioSeguro : c.antesDeLaClave;

        Intent i = new Intent(this, MainActivity.class)
                .setAction(ACCION)
                .putExtra(EXTRA_PAQUETE, paquete)
                .putExtra(EXTRA_DOMINIO, c.dominio == null ? "" : c.dominio)
                .putExtra(EXTRA_NOMBRE_APP, c.dominio != null ? c.dominio : nombreDeApp(paquete))
                .putExtra(EXTRA_USUARIO, usuario)
                .putExtra(EXTRA_CLAVE, c.clave);
        int banderas = PendingIntent.FLAG_CANCEL_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) banderas |= PendingIntent.FLAG_MUTABLE;   // Android le agrega datos
        PendingIntent pi = PendingIntent.getActivity(this, ++pedido, i, banderas);

        RemoteViews vista = new RemoteViews(getPackageName(), android.R.layout.simple_list_item_1);
        vista.setTextViewText(android.R.id.text1, "Bóveda: rellenar con huella");

        // La sugerencia va «bloqueada»: sin valores, solo con la autenticación.
        Dataset.Builder d = new Dataset.Builder(vista);
        if (usuario != null) d.setValue(usuario, null, vista);
        if (c.clave != null) d.setValue(c.clave, null, vista);
        d.setAuthentication(pi.getIntentSender());
        return new FillResponse.Builder().addDataset(d.build()).build();
    }

    /** Lo que se encontró en la pantalla de la otra app. */
    private static class Campos {
        AutofillId clave;            // el campo de contraseña
        AutofillId usuarioSeguro;    // un campo que claramente es de usuario o correo
        AutofillId antesDeLaClave;   // el último campo de texto antes de la contraseña
        AutofillId ultimoTexto;
        String dominio;              // la página, si es un navegador
    }

    private void recorrer(ViewNode n, Campos c) {
        if (n.getWebDomain() != null && !n.getWebDomain().isEmpty() && c.dominio == null) {
            c.dominio = n.getWebDomain().toLowerCase(Locale.ROOT);
        }
        AutofillId id = n.getAutofillId();
        if (id != null && n.getAutofillType() == View.AUTOFILL_TYPE_TEXT && n.isEnabled()) {
            if (esClave(n)) {
                if (c.clave == null) {
                    c.clave = id;
                    c.antesDeLaClave = c.ultimoTexto;
                }
            } else {
                if (c.usuarioSeguro == null && esUsuario(n)) c.usuarioSeguro = id;
                if (c.clave == null) c.ultimoTexto = id;
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) recorrer(n.getChildAt(i), c);
    }

    private static boolean esClave(ViewNode n) {
        int t = n.getInputType();
        int variante = t & InputType.TYPE_MASK_VARIATION;
        if ((t & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
                && (variante == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variante == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                || variante == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) return true;
        if ((t & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER
                && variante == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true;
        if (tienePista(n, "password")) return true;
        if (n.getHtmlInfo() != null && n.getHtmlInfo().getAttributes() != null) {
            for (android.util.Pair<String, String> a : n.getHtmlInfo().getAttributes()) {
                if ("type".equals(a.first) && "password".equalsIgnoreCase(a.second)) return true;
            }
        }
        return contiene(n, "password", "contraseña", "contrasena", "passwd", "clave");
    }

    private static boolean esUsuario(ViewNode n) {
        int variante = n.getInputType() & InputType.TYPE_MASK_VARIATION;
        if ((n.getInputType() & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
                && (variante == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                || variante == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)) return true;
        if (tienePista(n, "username") || tienePista(n, "emailAddress") || tienePista(n, "email")) return true;
        return contiene(n, "user", "usuario", "email", "correo", "login", "cuenta", "account");
    }

    private static boolean tienePista(ViewNode n, String pista) {
        String[] p = n.getAutofillHints();
        if (p == null) return false;
        for (String x : p) if (x != null && x.equalsIgnoreCase(pista)) return true;
        return false;
    }

    /** ¿El id o el texto de ayuda del campo menciona alguna de esas palabras? */
    private static boolean contiene(ViewNode n, String... palabras) {
        String texto = ((n.getIdEntry() == null ? "" : n.getIdEntry()) + " "
                + (n.getHint() == null ? "" : n.getHint())).toLowerCase(Locale.ROOT);
        for (String p : palabras) if (texto.contains(p)) return true;
        return false;
    }

    /**
     * El nombre que ve la persona («Instagram»). Android solo deja leer el nombre de algunas apps
     * sin un permiso extra (que Bóveda no pide), así que si no se puede, se saca del paquete:
     * com.instagram.android → «Instagram».
     */
    private String nombreDeApp(String paquete) {
        try {
            PackageManager pm = getPackageManager();
            String n = pm.getApplicationLabel(pm.getApplicationInfo(paquete, 0)).toString();
            if (!n.isEmpty() && !n.equals(paquete)) return n;
        } catch (Exception ignorada) {
            // sin permiso para ver esa app: se usa el paquete
        }
        String mejor = paquete;
        int largo = 0;
        for (String parte : paquete.split("\\.")) {
            String p = parte.toLowerCase(Locale.ROOT);
            if (p.equals("com") || p.equals("org") || p.equals("net") || p.equals("android") || p.equals("app")
                    || p.equals("mobile") || p.equals("movil") || p.equals("bo") || p.equals("www")) continue;
            if (p.length() > largo) {
                largo = p.length();
                mejor = parte;
            }
        }
        return mejor.substring(0, 1).toUpperCase(Locale.ROOT) + mejor.substring(1);
    }

    @Override
    public void onSaveRequest(SaveRequest req, SaveCallback respuesta) {
        respuesta.onSuccess();   // no pedimos guardar (no hay SaveInfo); está porque Android lo exige
    }
}
