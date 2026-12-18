package app.boveda;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.widget.ImageView;
import android.service.autofill.Dataset;
import android.view.autofill.AutofillId;
import android.view.autofill.AutofillManager;
import android.view.autofill.AutofillValue;
import android.widget.RemoteViews;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.PersistableBundle;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;

/**
 * Toda la app en una pantalla que va cambiando de contenido:
 * crear / desbloquear → lista → detalle → editar.
 *
 * Seguridad del lado de Android:
 *  - FLAG_SECURE: sin capturas y en blanco en la lista de apps recientes.
 *  - Al salir de la app se cierra la bóveda (la llave se borra en Rust).
 *  - Lo copiado se marca como sensible y se borra del portapapeles a los 30 s.
 *  - El teclado no aprende lo que escribes (IME_FLAG_NO_PERSONALIZED_LEARNING).
 */
public class MainActivity extends Activity {
    private static final int RESPALDAR = 1, RESTAURAR = 2;
    private static final int SEGUNDOS_PORTAPAPELES = 30;
    /** Cuánto espera la bóveda abierta después de que sales de la app antes de cerrarse. */
    private static final int SEGUNDOS_GRACIA = 30;
    /** Cuándo recordar el respaldo: hay cambios sin respaldar y pasaron estos días (o hay muchos cambios). */
    private static final int DIAS_RESPALDO = 3, CAMBIOS_RESPALDO = 5;
    /** Cada INTENTOS_MAX contraseñas maestras mal escritas, hay que esperar: la 1.ª vez 1 min, después 5. */
    private static final int INTENTOS_MAX = 5;
    private static final long ESPERA_PRIMERA = 60_000, ESPERA_SIGUIENTES = 5 * 60_000;
    private static final String[] CATEGORIAS_BASE = {"Banco", "Compras", "Correo", "Finanzas", "Juegos", "Programación", "Redes", "Universidad", "Trabajo"};

    // Colores
    private static final int FONDO = 0xFF0B1018, TARJETA = 0xFF151C28, BORDE = 0xFF263043,
            TEXTO = 0xFFEDF1F7, TENUE = 0xFF8B95A8, ACENTO = 0xFF5B8CFF, PELIGRO = 0xFFF0575D, BIEN = 0xFF2FB277,
            AVISO = 0xFFE8A33D;
    private static final Typeface MEDIA = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    /** Colores para el círculo con la inicial de cada cuenta (se elige por el nombre). */
    private static final int[] AVATARES = {0xFF5B8CFF, 0xFF2FB277, 0xFFE58A3C, 0xFFB46CF0,
            0xFFE0567A, 0xFF2BB5C4, 0xFFD4B13A, 0xFF7C8BA5};

    /** Todo lo que toca el núcleo corre aquí, en orden, fuera de la pantalla. */
    private final ExecutorService hilo = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable limpiarPortapapeles = this::limpiarPortapapeles;
    private Runnable cuentaAtras;      // actualiza «Espera 0:42» en la pantalla de entrada
    private final Runnable bloqueoDiferido = () -> {
        if (!this.visible) bloquear();   // «this.»: la variable se declara más abajo
    };

    private File archivo;
    private float dp;
    private long h = 0;                 // bóveda abierta (0 = cerrada)
    private boolean visible;
    private boolean eligiendoArchivo;   // el selector de archivos no debe bloquear la bóveda
    private List<JSONObject> cuentas = new ArrayList<>();
    private String busqueda = "", categoria = null;
    private Runnable atras;             // qué hace el botón Atrás en la pantalla actual
    private Huella huella;
    private boolean enDesbloqueo;       // se está mostrando la pantalla de la contraseña maestra
    private boolean huellaPedida;       // ya se mostró la huella desde que volviste a la app
    private TextView avisoDesbloqueo;
    private CancellationSignal cancelarHuella;
    // Importar notas: la propuesta que se está revisando (se borra al bloquear).
    private JSONArray importLineas, importBorradores, importSinUsar;
    private int importGuardadas;
    private List<String> importOmitidas = new ArrayList<>();
    // Autocompletar: Bóveda se abrió desde otra app para rellenar su inicio de sesión.
    private boolean modoAuto;
    private String autoPaquete, autoDominio, autoNombre;
    private AutofillId autoUsuario, autoClave;

    // ================= ciclo de vida =================

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // La copia de prueba (app.boveda.prueba, con datos inventados) deja tomar capturas
        // para revisar el diseño; la app real nunca.
        if (!getPackageName().endsWith(".prueba")) {
            getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        }
        getWindow().setStatusBarColor(FONDO);
        getWindow().setNavigationBarColor(FONDO);
        dp = getResources().getDisplayMetrics().density;
        archivo = new File(getFilesDir(), "principal.boveda");
        huella = new Huella(this);
        Intent pedido = getIntent();
        if (pedido != null && Autocompletar.ACCION.equals(pedido.getAction())) {
            modoAuto = true;
            autoPaquete = pedido.getStringExtra(Autocompletar.EXTRA_PAQUETE);
            autoDominio = pedido.getStringExtra(Autocompletar.EXTRA_DOMINIO);
            autoNombre = pedido.getStringExtra(Autocompletar.EXTRA_NOMBRE_APP);
            autoUsuario = pedido.getParcelableExtra(Autocompletar.EXTRA_USUARIO);
            autoClave = pedido.getParcelableExtra(Autocompletar.EXTRA_CLAVE);
            setResult(RESULT_CANCELED);
        }
        inicio(null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // La huella se pide sola al entrar, una vez; si la cancelas queda el botón.
        if (enDesbloqueo && h == 0 && !huellaPedida && !eligiendoArchivo && huella.activada()) {
            huellaPedida = true;
            usarHuella();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        ui.removeCallbacks(bloqueoDiferido);   // volviste a tiempo: sigue abierta
    }

    @Override
    protected void onStop() {
        super.onStop();
        visible = false;
        if (modoAuto) {
            // Rellenando otra app: si la dejas, se cierra de inmediato (sin los 30 s).
            if (cancelarHuella != null) cancelarHuella.cancel();
            bloquear();
            finish();
            return;
        }
        if (!eligiendoArchivo) {
            huellaPedida = false;
            if (cancelarHuella != null) cancelarHuella.cancel();
            // Si sales un momento (a copiar algo, a ver un mensaje) y vuelves antes de
            // SEGUNDOS_GRACIA, la bóveda sigue abierta donde la dejaste. Si no, se cierra.
            // Mientras tanto la pantalla no se ve en recientes (FLAG_SECURE).
            ui.removeCallbacks(bloqueoDiferido);
            if (h != 0) ui.postDelayed(bloqueoDiferido, SEGUNDOS_GRACIA * 1000L);
            else bloquear();
        }
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(bloqueoDiferido);
        bloquear();
        hilo.shutdown();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (atras != null) atras.run();
        else super.onBackPressed();
    }

    /** Cierra la bóveda y vuelve a pedir la contraseña maestra. */
    private void bloquear() {
        if (h != 0) {
            final long x = h;
            h = 0;
            hilo.execute(() -> Nucleo.cerrar(x));
        }
        cuentas = new ArrayList<>();
        busqueda = "";
        categoria = null;
        limpiarImportacion();
        inicio(null);
    }

    private void inicio(String aviso) {
        if (archivo.exists()) pantallaDesbloquear(aviso);
        else pantallaCrear(aviso);
    }

    // ================= pantallas =================

    private void pantallaCrear(String aviso) {
        LinearLayout p = columnaCentrada();
        p.addView(logo());
        p.addView(tituloCentrado("Bóveda"));
        TextView explica = texto("Crea tu contraseña maestra (mínimo 8 caracteres). Es la única que vas a tener que recordar.", TENUE, 15);
        explica.setGravity(Gravity.CENTER);
        explica.setPadding(0, 0, 0, px(12));
        p.addView(explica);
        final EditText m1 = campo("Contraseña maestra", true);
        final EditText m2 = campo("Repítela", true);
        p.addView(m1);
        p.addView(m2);
        p.addView(caja("Si la olvidas, nadie puede abrir la bóveda: ni tú, ni esta app. Anótala en un papel guardado en un lugar seguro.", PELIGRO));
        final TextView error = texto(aviso == null ? "" : aviso, PELIGRO, 14);
        p.addView(error);
        final Button crear = boton("Crear bóveda", ACENTO);
        p.addView(crear);
        p.addView(enlace("¿Ya tienes un respaldo? Restaurarlo", v -> elegirRestaurar()));
        crear.setOnClickListener(v -> {
            final byte[] a = bytes(m1), b2 = bytes(m2);
            if (!Arrays.equals(a, b2)) {
                Arrays.fill(a, (byte) 0);
                Arrays.fill(b2, (byte) 0);
                error.setText("Las dos contraseñas no coinciden.");
                return;
            }
            Arrays.fill(b2, (byte) 0);
            crear.setEnabled(false);
            error.setTextColor(TENUE);
            error.setText("Creando…");
            hilo.execute(() -> {
                try {
                    long x = Nucleo.crear(archivo.getPath(), a);
                    abierta(x);
                } catch (Exception e) {
                    ui.post(() -> pantallaCrear(e.getMessage()));
                } finally {
                    Arrays.fill(a, (byte) 0);
                }
            });
        });
        atras = null;
        mostrar(scroll(p));
        teclado(m1);
    }

    private void pantallaDesbloquear(String aviso) {
        LinearLayout p = columnaCentrada();
        p.addView(logo());
        p.addView(tituloCentrado("Bóveda"));
        TextView lema = texto(modoAuto ? "Para rellenar tu cuenta en " + autoNombre + "."
                : "Tus contraseñas, solo en este celular.", TENUE, 15);
        lema.setGravity(Gravity.CENTER);
        lema.setPadding(0, 0, 0, px(20));
        p.addView(lema);
        final EditText m = campo("Contraseña maestra", true);
        m.setImeOptions(m.getImeOptions() | EditorInfo.IME_ACTION_DONE);
        p.addView(m);
        final boolean esError = aviso != null && !aviso.startsWith("✓");
        final TextView error = texto(aviso == null ? "" : aviso, esError ? PELIGRO : BIEN, 14);
        error.setGravity(Gravity.CENTER);
        p.addView(error);
        final Button abrir = boton("Abrir", ACENTO);
        p.addView(abrir);
        if (huella.activada()) {
            Button usar = conIcono(botonBorde("Usar huella", ACENTO), Icono.HUELLA);
            usar.setOnClickListener(v -> usarHuella());
            p.addView(usar);
        }
        if (!modoAuto) p.addView(enlace("Restaurar un respaldo", v -> elegirRestaurar()));
        abrir.setOnClickListener(v -> {
            if (esperaRestante() > 0) return;
            final byte[] clave = bytes(m);
            if (clave.length == 0) return;
            abrirCon(clave, false);
        });
        m.setOnEditorActionListener((v, accion, ev) -> {
            abrir.performClick();
            return true;
        });
        atras = null;
        mostrar(scroll(p));
        avisoDesbloqueo = error;
        enDesbloqueo = true;
        if (esperaRestante() > 0) mostrarEspera(abrir, error, m);
        else if (!huella.activada()) teclado(m);
    }

    /** Milisegundos que faltan para poder probar otra vez la maestra (0 = ya se puede). */
    private long esperaRestante() {
        long hasta = ajustes().getLong("esperaHasta", 0);
        long falta = hasta - System.currentTimeMillis();
        // Si alguien atrasa el reloj del celular para saltarse la espera, no cuenta más de lo debido.
        return Math.max(0, Math.min(falta, ESPERA_SIGUIENTES));
    }

    /** Desactiva «Abrir» y muestra cuánto falta, segundo a segundo. La huella sigue funcionando. */
    private void mostrarEspera(final Button abrir, final TextView error, final EditText m) {
        abrir.setEnabled(false);
        abrir.setAlpha(0.4f);
        cuentaAtras = new Runnable() {
            public void run() {
                long falta = esperaRestante();
                if (falta <= 0) {
                    abrir.setEnabled(true);
                    abrir.setAlpha(1f);
                    error.setText("");
                    if (!huella.activada()) teclado(m);
                    return;
                }
                long seg = (falta + 999) / 1000;
                error.setTextColor(PELIGRO);
                error.setText(String.format(Locale.ROOT, "Demasiados intentos. Espera %d:%02d para volver a probar%s.",
                        seg / 60, seg % 60, huella.activada() ? " (o usa la huella)" : ""));
                ui.postDelayed(this, 1000);
            }
        };
        cuentaAtras.run();
    }

    /** Cuenta un intento fallido con la maestra y, cada INTENTOS_MAX, impone la espera. */
    private String contarFallo(String mensaje) {
        if (!mensaje.isEmpty()) mensaje = mensaje.substring(0, 1).toUpperCase(Locale.ROOT) + mensaje.substring(1);
        int fallos = ajustes().getInt("fallos", 0) + 1;
        SharedPreferences.Editor e = ajustes().edit().putInt("fallos", fallos);
        if (fallos % INTENTOS_MAX == 0) {
            long espera = fallos == INTENTOS_MAX ? ESPERA_PRIMERA : ESPERA_SIGUIENTES;
            e.putLong("esperaHasta", System.currentTimeMillis() + espera);
            e.apply();
            return mensaje;
        }
        e.apply();
        int quedan = INTENTOS_MAX - fallos % INTENTOS_MAX;
        return mensaje + (quedan == 1 ? ". Te queda 1 intento antes de tener que esperar."
                : ". Te quedan " + quedan + " intentos antes de tener que esperar.");
    }

    /** Abre con la maestra (escrita o sacada con la huella) y luego llena el arreglo de ceros. */
    private void abrirCon(final byte[] clave, final boolean deHuella) {
        avisoDesbloqueo.setTextColor(TENUE);
        avisoDesbloqueo.setText("Abriendo…");
        hilo.execute(() -> {
            try {
                abierta(Nucleo.abrir(archivo.getPath(), clave));
            } catch (Exception e) {
                ui.post(() -> {
                    String m = e.getMessage();
                    if (deHuella) {
                        // La maestra guardada ya no sirve (se cambió en otro lado): se olvida.
                        huella.desactivar();
                        m = "La huella quedó desactualizada. Abre con la contraseña maestra y vuelve a activarla.";
                    } else {
                        m = contarFallo(m);
                    }
                    pantallaDesbloquear(m);
                });
            } finally {
                Arrays.fill(clave, (byte) 0);
            }
        });
    }

    private void usarHuella() {
        final Cipher c;
        try {
            c = huella.descifrador();
        } catch (KeyPermanentlyInvalidatedException e) {
            huella.desactivar();
            pantallaDesbloquear("Cambiaron las huellas del celular: por seguridad, abre con la contraseña maestra y vuelve a activar la huella.");
            return;
        } catch (Exception e) {
            huella.desactivar();
            pantallaDesbloquear("La huella dejó de funcionar. Abre con la contraseña maestra y vuelve a activarla.");
            return;
        }
        cancelarHuella = Huella.pedir(this, "Abrir Bóveda", c, new Huella.Resultado() {
            public void ok(Cipher autenticado) {
                cancelarHuella = null;
                try {
                    abrirCon(huella.leer(autenticado), true);
                } catch (Exception e) {
                    huella.desactivar();
                    pantallaDesbloquear("No se pudo leer con la huella. Abre con la contraseña maestra.");
                }
            }

            public void error(String mensaje) {
                cancelarHuella = null;
                if (mensaje != null && enDesbloqueo) {
                    avisoDesbloqueo.setTextColor(PELIGRO);
                    avisoDesbloqueo.setText(mensaje);
                }
            }
        });
    }

    /** Se llama desde el hilo del núcleo cuando la bóveda quedó abierta. */
    private void abierta(long x) {
        final String json = Nucleo.lista(x);
        ui.post(() -> {
            if (!visible && !eligiendoArchivo) {   // saliste de la app mientras abría
                hilo.execute(() -> Nucleo.cerrar(x));
                return;
            }
            h = x;
            ajustes().edit().putInt("fallos", 0).putLong("esperaHasta", 0).apply();
            cargar(json);
            if (modoAuto) pantallaElegir();
            else pantallaLista();
        });
    }

    // ================= autocompletar =================

    /** Elige qué cuenta rellenar en la otra app. Si ya hay una sola usada ahí, la rellena directo. */
    private void pantallaElegir() {
        final long x = h;
        hilo.execute(() -> {
            try {
                final JSONObject o = new JSONObject(Nucleo.sugerencias(x, autoPaquete, autoDominio));
                ui.post(() -> {
                    if (h != x) return;
                    JSONArray cs = o.optJSONArray("cuentas");
                    String claveApp = o.optString("clave");
                    int asociadas = 0;
                    JSONObject unica = null;
                    for (int i = 0; cs != null && i < cs.length(); i++) {
                        if (cs.optJSONObject(i).optBoolean("asociada")) {
                            asociadas++;
                            unica = cs.optJSONObject(i);
                        }
                    }
                    if (asociadas == 1) rellenar(unica.optString("nombre"), unica.optString("usuario"), claveApp);
                    else dibujarElegir(cs, claveApp);
                });
            } catch (Exception e) {
                avisar(e.getMessage());
            }
        });
    }

    private void dibujarElegir(final JSONArray cs, final String claveApp) {
        LinearLayout p = columna();
        p.addView(barraVolver("Elige la cuenta", this::finish));
        p.addView(texto("Para " + autoNombre + ". Bóveda la recordará: la próxima vez se rellena sola.", TENUE, 14));
        final EditText buscar = campo("Buscar", false);
        buscar.setCompoundDrawablesRelative(icono(Icono.BUSCAR, TENUE, 20), null, null, null);
        buscar.setCompoundDrawablePadding(px(10));
        p.addView(buscar);
        final LinearLayout lista = new LinearLayout(this);
        lista.setOrientation(LinearLayout.VERTICAL);
        lista.setPadding(0, px(8), 0, 0);
        p.addView(lista);
        final Runnable dibujar = () -> {
            lista.removeAllViews();
            String q = buscar.getText().toString().trim().toLowerCase(Locale.ROOT);
            for (int i = 0; cs != null && i < cs.length(); i++) {
                final JSONObject c = cs.optJSONObject(i);
                final String nombre = c.optString("nombre"), usuario = c.optString("usuario");
                if (!q.isEmpty() && !nombre.toLowerCase(Locale.ROOT).contains(q)
                        && !usuario.toLowerCase(Locale.ROOT).contains(q)) continue;
                LinearLayout f = fila();
                f.setPadding(px(12), px(10), px(12), px(10));
                f.setBackground(conToque(redondo(TARJETA, 16), false));
                f.addView(avatar(nombre, 42));
                LinearLayout textos = new LinearLayout(this);
                textos.setOrientation(LinearLayout.VERTICAL);
                textos.setPadding(px(14), 0, px(4), 0);
                TextView tn = texto(nombre, TEXTO, 16);
                tn.setTypeface(MEDIA);
                textos.addView(tn);
                if (!usuario.isEmpty()) textos.addView(texto(usuario, TENUE, 13));
                f.addView(textos, new LinearLayout.LayoutParams(0, -2, 1));
                if (c.optBoolean("asociada") || c.optBoolean("parecida")) {
                    TextView et = texto(c.optBoolean("asociada") ? "Usada aquí" : "Sugerida", ACENTO, 12);
                    et.setTypeface(MEDIA);
                    f.addView(et);
                }
                f.setOnClickListener(v -> rellenar(nombre, usuario, claveApp));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.setMargins(0, 0, 0, px(8));
                lista.addView(f, lp);
            }
        };
        buscar.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                dibujar.run();
            }
        });
        dibujar.run();
        atras = this::finish;
        mostrar(scroll(p));
    }

    /** Recuerda la cuenta para esta app y le entrega a Android el usuario y la contraseña. */
    private void rellenar(final String nombre, final String usuario, final String claveApp) {
        final long x = h;
        hilo.execute(() -> {
            try {
                Nucleo.asociar(x, nombre, claveApp);
                final String clave = Nucleo.contrasena(x, nombre);
                ui.post(() -> {
                    if (h != x) return;
                    RemoteViews vista = new RemoteViews(getPackageName(), android.R.layout.simple_list_item_1);
                    vista.setTextViewText(android.R.id.text1, nombre);
                    Dataset.Builder d = new Dataset.Builder(vista);
                    if (autoUsuario != null && !usuario.isEmpty()) d.setValue(autoUsuario, AutofillValue.forText(usuario));
                    if (autoClave != null) d.setValue(autoClave, AutofillValue.forText(clave));
                    Intent r = new Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, d.build());
                    setResult(RESULT_OK, r);
                    bloquear();
                    finish();
                });
            } catch (Exception e) {
                avisar(e.getMessage());
            }
        });
    }

    private void cargar(String json) {
        cuentas = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) cuentas.add(a.getJSONObject(i));
        } catch (Exception ignorada) {
            // el núcleo siempre entrega JSON válido
        }
    }

    private void pantallaLista() {
        FrameLayout raiz = new FrameLayout(this);
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(px(16), px(16), px(16), 0);
        raiz.addView(p, new FrameLayout.LayoutParams(-1, -1));

        // Barra de arriba: título, cuántas cuentas hay, candado y menú
        LinearLayout barra = fila();
        LinearLayout encabezado = new LinearLayout(this);
        encabezado.setOrientation(LinearLayout.VERTICAL);
        TextView t = titulo("Bóveda");
        t.setPadding(px(4), 0, 0, 0);
        encabezado.addView(t);
        TextView cuantas = texto(cuentas.size() == 1 ? "1 cuenta" : cuentas.size() + " cuentas", TENUE, 14);
        cuantas.setPadding(px(4), 0, 0, 0);
        encabezado.addView(cuantas);
        barra.addView(encabezado, new LinearLayout.LayoutParams(0, -2, 1));
        barra.addView(botonIcono(Icono.CANDADO, TEXTO, v -> bloquear()));
        barra.addView(botonIcono(Icono.MENU, TEXTO, v -> menu()));
        barra.setPadding(0, 0, 0, px(10));
        p.addView(barra);

        // Avisos: contraseñas débiles y respaldo pendiente
        int nDebiles = debiles().size();
        if (nDebiles > 0) {
            p.addView(aviso(nDebiles == 1 ? "1 contraseña es débil." : nDebiles + " contraseñas son débiles.",
                    AVISO, "Revisar", this::pantallaDebiles));
        }
        View respaldo = avisoRespaldo();
        if (respaldo != null) p.addView(respaldo);

        // Buscador, con la lupa adentro
        final EditText buscar = campo("Buscar", false);
        buscar.setText(busqueda);
        buscar.setCompoundDrawablesRelative(icono(Icono.BUSCAR, TENUE, 20), null, null, null);
        buscar.setCompoundDrawablePadding(px(10));
        p.addView(buscar);

        // Categorías
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        final LinearLayout chips = fila();
        chips.setPadding(0, px(12), 0, px(6));
        hs.addView(chips);
        p.addView(hs);

        // Cuentas
        ScrollView sv = new ScrollView(this);
        final LinearLayout lista = new LinearLayout(this);
        lista.setOrientation(LinearLayout.VERTICAL);
        lista.setPadding(0, px(8), 0, px(96));
        sv.addView(lista);
        p.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        final Runnable refrescar = () -> {
            dibujarChips(chips, lista);
            dibujarLista(lista);
        };
        buscar.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                busqueda = s.toString();
                dibujarLista(lista);
            }
        });
        refrescar.run();

        // Botón + flotante, abajo a la derecha
        ImageView mas = new ImageView(this);
        mas.setImageDrawable(new Icono(Icono.MAS, Color.WHITE));
        mas.setPadding(px(18), px(18), px(18), px(18));
        GradientDrawable circulo = new GradientDrawable();
        circulo.setShape(GradientDrawable.OVAL);
        circulo.setColor(ACENTO);
        mas.setBackground(conToque(circulo, true));
        mas.setElevation(px(6));
        mas.setClickable(true);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(60), px(60), Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, px(20), px(28));
        mas.setOnClickListener(v -> pantallaEditar(null));
        raiz.addView(mas, lp);

        atras = null;
        mostrar(raiz);
    }

    private void dibujarChips(LinearLayout chips, LinearLayout lista) {
        chips.removeAllViews();
        TreeMap<String, String> cats = new TreeMap<>();
        for (JSONObject c : cuentas) {
            String k = c.optString("categoria");
            if (!k.isEmpty()) cats.put(k.toLowerCase(Locale.ROOT), k);
        }
        if (cats.isEmpty()) return;
        List<String> todas = new ArrayList<>();
        todas.add(null);
        todas.addAll(cats.values());
        for (final String k : todas) {
            boolean elegida = k == null ? categoria == null : k.equalsIgnoreCase(categoria == null ? "" : categoria);
            TextView chip = texto(k == null ? "Todas" : k, elegida ? Color.WHITE : TENUE, 14);
            chip.setTypeface(MEDIA);
            chip.setPadding(px(16), px(7), px(16), px(7));
            GradientDrawable fondo = redondo(elegida ? ACENTO : FONDO, 18);
            if (!elegida) fondo.setStroke(px(1), BORDE);
            chip.setBackground(conToque(fondo, false));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(0, 0, px(8), 0);
            chip.setOnClickListener(v -> {
                categoria = k;
                dibujarChips(chips, lista);
                dibujarLista(lista);
            });
            chips.addView(chip, lp);
        }
    }

    private void dibujarLista(LinearLayout lista) {
        lista.removeAllViews();
        if (cuentas.isEmpty()) {
            lista.addView(vacio("Todavía no hay cuentas", "Toca + para agregar la primera, o importa tus notas desde el menú ⋮."));
            return;
        }
        String q = busqueda.trim().toLowerCase(Locale.ROOT);
        int n = 0;
        for (final JSONObject c : cuentas) {
            String nombre = c.optString("nombre"), cat = c.optString("categoria");
            if (categoria != null && !cat.equalsIgnoreCase(categoria)) continue;
            if (!q.isEmpty() && !nombre.toLowerCase(Locale.ROOT).contains(q)
                    && !c.optString("usuario").toLowerCase(Locale.ROOT).contains(q)) continue;
            n++;
            // Tarjeta: [inicial]  nombre / usuario · categoría  [copiar]
            LinearLayout f = fila();
            f.setPadding(px(12), px(10), px(4), px(10));
            f.setBackground(conToque(redondo(TARJETA, 16), false));
            f.addView(avatar(nombre, 42));
            LinearLayout textos = new LinearLayout(this);
            textos.setOrientation(LinearLayout.VERTICAL);
            textos.setPadding(px(14), 0, px(4), 0);
            TextView tn = texto(nombre, TEXTO, 16);
            tn.setTypeface(MEDIA);
            tn.setSingleLine(true);
            tn.setEllipsize(TextUtils.TruncateAt.END);
            tn.setPadding(0, 0, 0, px(1));
            textos.addView(tn);
            String u = c.optString("usuario");
            String debajo = u.isEmpty() ? cat : (cat.isEmpty() ? u : u + "  ·  " + cat);
            if (!debajo.isEmpty()) {
                TextView tu = texto(debajo, TENUE, 13);
                tu.setSingleLine(true);
                tu.setEllipsize(TextUtils.TruncateAt.END);
                tu.setPadding(0, 0, 0, 0);
                textos.addView(tu);
            }
            f.addView(textos, new LinearLayout.LayoutParams(0, -2, 1));
            f.addView(botonIcono(Icono.COPIAR, TENUE, v -> copiarContrasena(nombre)));
            f.setOnClickListener(v -> pantallaDetalle(nombre));
            f.setOnLongClickListener(v -> {
                copiarContrasena(nombre);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, px(8));
            lista.addView(f, lp);
        }
        if (n == 0) lista.addView(vacio("Ninguna coincide", "Prueba con otra palabra o elige «Todas»."));
    }

    /** Franja de aviso con color suave, un texto y una acción a la derecha (p. ej. «Revisar»). */
    private View aviso(String mensaje, int color, String accion, final Runnable al) {
        LinearLayout f = fila();
        f.setPadding(px(14), px(6), px(4), px(6));
        GradientDrawable g = redondo((color & 0x00FFFFFF) | 0x1C000000, 14);
        g.setStroke(px(1), (color & 0x00FFFFFF) | 0x55000000);
        f.setBackground(g);
        TextView t = texto(mensaje, TEXTO, 14);
        t.setLineSpacing(0, 1.1f);
        f.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        Button b = botonChico(accion, v -> al.run());
        b.setTextColor(color);
        f.addView(b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, px(4), 0, px(6));
        f.setLayoutParams(lp);
        return f;
    }

    /** Las cuentas cuya contraseña es débil (lo decide el núcleo, sin que la contraseña salga de Rust). */
    private List<JSONObject> debiles() {
        List<JSONObject> l = new ArrayList<>();
        for (JSONObject c : cuentas) {
            JSONArray m = c.optJSONArray("debil");
            if (m != null && m.length() > 0) l.add(c);
        }
        return l;
    }

    private void pantallaDebiles() {
        LinearLayout p = columna();
        p.addView(barraVolver("Contraseñas débiles", this::pantallaLista));
        List<JSONObject> l = debiles();
        if (l.isEmpty()) {
            p.addView(vacio("Todas tus contraseñas están bien", "Ninguna es corta, común ni fácil de adivinar."));
        } else {
            p.addView(caja("Para arreglar una: entra a esa cuenta en su app o página y cambia la contraseña allí "
                    + "por una generada (aquí: Editar → Generar). Después guárdala en Bóveda. "
                    + "Si solo la cambias aquí, la cuenta sigue con la vieja.", AVISO));
            for (final JSONObject c : l) {
                final String nombre = c.optString("nombre");
                LinearLayout f = fila();
                f.setGravity(Gravity.TOP);
                f.setPadding(px(12), px(12), px(12), px(12));
                f.setBackground(conToque(redondo(TARJETA, 16), false));
                f.addView(avatar(nombre, 42));
                LinearLayout textos = new LinearLayout(this);
                textos.setOrientation(LinearLayout.VERTICAL);
                textos.setPadding(px(14), 0, 0, 0);
                TextView tn = texto(nombre, TEXTO, 16);
                tn.setTypeface(MEDIA);
                textos.addView(tn);
                JSONArray m = c.optJSONArray("debil");
                for (int i = 0; m != null && i < m.length(); i++) {
                    textos.addView(texto("•  " + m.optString(i), AVISO, 14));
                }
                f.addView(textos, new LinearLayout.LayoutParams(0, -2, 1));
                f.setOnClickListener(v -> pantallaDetalle(nombre));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.setMargins(0, px(4), 0, px(4));
                p.addView(f, lp);
            }
        }
        atras = this::pantallaLista;
        mostrar(scroll(p));
    }

    /** Lo que se ve cuando la lista está vacía: un ícono grande y dos líneas. */
    private View vacio(String titulo, String detalle) {
        LinearLayout v = columna();
        v.setGravity(Gravity.CENTER_HORIZONTAL);
        v.setPadding(px(24), px(56), px(24), px(24));
        ImageView i = new ImageView(this);
        i.setImageDrawable(new Icono(Icono.BOVEDA, BORDE));
        v.addView(i, new LinearLayout.LayoutParams(px(64), px(64)));
        TextView t = texto(titulo, TEXTO, 17);
        t.setTypeface(MEDIA);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, px(14), 0, px(2));
        v.addView(t);
        TextView d = texto(detalle, TENUE, 14);
        d.setGravity(Gravity.CENTER);
        v.addView(d);
        return v;
    }

    private JSONObject cuenta(String nombre) {
        for (JSONObject c : cuentas) if (c.optString("nombre").equalsIgnoreCase(nombre)) return c;
        return null;
    }

    private void pantallaDetalle(final String nombre) {
        final JSONObject c = cuenta(nombre);
        if (c == null) {
            pantallaLista();
            return;
        }
        LinearLayout p = columna();
        p.addView(barraVolver("", this::pantallaLista));

        // Cabecera: inicial grande, nombre y categoría
        LinearLayout cabeza = new LinearLayout(this);
        cabeza.setOrientation(LinearLayout.VERTICAL);
        cabeza.setGravity(Gravity.CENTER_HORIZONTAL);
        cabeza.setPadding(0, 0, 0, px(12));
        cabeza.addView(avatar(c.optString("nombre"), 72));
        TextView tn = tituloCentrado(c.optString("nombre"));
        tn.setTextSize(24);
        cabeza.addView(tn);
        String cat = c.optString("categoria");
        if (!cat.isEmpty()) {
            TextView tc = texto(cat, TENUE, 13);
            tc.setTypeface(MEDIA);
            tc.setPadding(px(12), px(4), px(12), px(4));
            tc.setBackground(redondo(TARJETA, 12));
            cabeza.addView(tc, new LinearLayout.LayoutParams(-2, -2));
        }
        p.addView(cabeza);

        final String usuario = c.optString("usuario");
        if (!usuario.isEmpty()) {
            p.addView(dato("Usuario", usuario, botonIcono(Icono.COPIAR, TENUE, v -> copiar(usuario, false))));
        }

        // Contraseña: oculta; se pide al núcleo solo si la quieres ver.
        LinearLayout fc = fila();
        final TextView valor = texto("••••••••••", TEXTO, 18);
        valor.setTypeface(Typeface.MONOSPACE);
        valor.setTextIsSelectable(false);
        fc.addView(valor, new LinearLayout.LayoutParams(0, -2, 1));
        final ImageView ojo = botonIcono(Icono.OJO, TENUE, null);
        final boolean[] visibleClave = {false};
        ojo.setOnClickListener(v -> {
            if (visibleClave[0]) {
                valor.setText("••••••••••");
                ojo.setImageDrawable(new Icono(Icono.OJO, TENUE));
                visibleClave[0] = false;
                return;
            }
            final long x = h;
            hilo.execute(() -> {
                try {
                    final String clave = Nucleo.contrasena(x, nombre);
                    ui.post(() -> {
                        if (h != x) return;
                        valor.setText(clave);
                        ojo.setImageDrawable(new Icono(Icono.OJO_NO, TENUE));
                        visibleClave[0] = true;
                    });
                } catch (Exception e) {
                    avisar(e.getMessage());
                }
            });
        });
        fc.addView(ojo);
        fc.addView(botonIcono(Icono.COPIAR, ACENTO, v -> copiarContrasena(nombre)));
        p.addView(etiqueta("Contraseña"));
        p.addView(tarjeta(fc));
        JSONArray motivos = c.optJSONArray("debil");
        if (motivos != null && motivos.length() > 0) {
            StringBuilder sb = new StringBuilder("Contraseña débil:");
            for (int i = 0; i < motivos.length(); i++) sb.append("\n•  ").append(motivos.optString(i));
            sb.append("\nCámbiala en su app o página y luego aquí (Editar → Generar).");
            p.addView(caja(sb.toString(), AVISO));
        }

        String notas = c.optString("notas");
        if (!notas.isEmpty()) p.addView(dato("Notas", notas, null));

        TextView fecha = texto("Modificada el " + new SimpleDateFormat("d/M/yyyy 'a las' HH:mm", Locale.getDefault())
                .format(new Date(c.optLong("modificada") * 1000)), TENUE, 13);
        fecha.setGravity(Gravity.CENTER);
        fecha.setPadding(0, px(16), 0, 0);
        p.addView(fecha);

        LinearLayout acciones = fila();
        acciones.setPadding(0, px(8), 0, 0);
        Button editar = conIcono(boton("Editar", ACENTO), Icono.LAPIZ);
        editar.setOnClickListener(v -> pantallaEditar(c));
        Button borrar = conIcono(botonBorde("Borrar", PELIGRO), Icono.BASURA);
        borrar.setOnClickListener(v -> confirmarBorrar(nombre));
        LinearLayout.LayoutParams mitad = new LinearLayout.LayoutParams(0, -2, 1);
        mitad.setMargins(0, 0, px(8), 0);
        acciones.addView(editar, mitad);
        acciones.addView(borrar, new LinearLayout.LayoutParams(0, -2, 1));
        p.addView(acciones);

        atras = this::pantallaLista;
        mostrar(scroll(p));
    }

    private void confirmarBorrar(final String nombre) {
        new AlertDialog.Builder(this)
                .setTitle("¿Borrar «" + nombre + "»?")
                .setMessage("No se puede deshacer.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Borrar", (d, w) -> {
                    final long x = h;
                    hilo.execute(() -> {
                        try {
                            Nucleo.eliminar(x, nombre);
                            final String json = Nucleo.lista(x);
                            ui.post(() -> {
                                if (h != x) return;
                                cargar(json);
                                pantallaLista();
                                avisar("Borrada «" + nombre + "».");
                            });
                        } catch (Exception e) {
                            avisar(e.getMessage());
                        }
                    });
                })
                .show();
    }

    /** c == null: cuenta nueva. */
    private void pantallaEditar(final JSONObject c) {
        final boolean nueva = c == null;
        final String anterior = nueva ? "" : c.optString("nombre");
        LinearLayout p = columna();
        final Runnable volver = nueva ? this::pantallaLista : () -> pantallaDetalle(anterior);
        p.addView(barraVolver(nueva ? "Cuenta nueva" : "Editar", volver));

        p.addView(etiqueta("Nombre (ej.: LoL, Banco Unión)"));
        final EditText nombre = campo("Nombre", false);
        p.addView(nombre);

        p.addView(etiqueta("Categoría"));
        final AutoCompleteTextView cat = campoCategoria();
        p.addView(cat);

        p.addView(etiqueta("Usuario o correo"));
        final EditText usuario = campo("Usuario", false);
        p.addView(usuario);

        p.addView(etiqueta("Contraseña"));
        final EditText clave = campo("Contraseña", false);
        clave.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        clave.setTypeface(Typeface.MONOSPACE);
        p.addView(clave);

        // Generador
        LinearLayout gen = new LinearLayout(this);
        gen.setOrientation(LinearLayout.VERTICAL);
        LinearLayout f1 = fila();
        f1.addView(texto("Largo", TENUE, 14));
        final EditText largo = campo("20", false);
        largo.setInputType(InputType.TYPE_CLASS_NUMBER);
        largo.setText("20");
        LinearLayout.LayoutParams lpl = new LinearLayout.LayoutParams(px(72), -2);
        lpl.setMargins(px(8), 0, px(8), 0);
        f1.addView(largo, lpl);
        final CheckBox min = check("a-z"), may = check("A-Z"), num = check("0-9"), sim = check("#$%");
        LinearLayout f2 = fila();
        f2.addView(min);
        f2.addView(may);
        f2.addView(num);
        f2.addView(sim);
        LinearLayout f3 = fila();
        Button generar = boton("Generar", ACENTO);
        Button pin = boton("PIN de 4", BORDE);
        LinearLayout.LayoutParams mitad = new LinearLayout.LayoutParams(0, -2, 1);
        mitad.setMargins(0, 0, px(8), 0);
        f3.addView(generar, mitad);
        f3.addView(pin, new LinearLayout.LayoutParams(0, -2, 1));
        gen.addView(f1);
        gen.addView(f2);
        gen.addView(f3);
        p.addView(tarjeta(gen));
        generar.setOnClickListener(v -> {
            int n;
            try {
                n = Integer.parseInt(largo.getText().toString().trim());
            } catch (NumberFormatException e) {
                n = 20;
            }
            try {
                clave.setText(Nucleo.generar(n, min.isChecked(), may.isChecked(), num.isChecked(), sim.isChecked()));
            } catch (Exception e) {
                avisar(e.getMessage());
            }
        });
        pin.setOnClickListener(v -> {
            largo.setText("4");
            min.setChecked(false);
            may.setChecked(false);
            num.setChecked(true);
            sim.setChecked(false);
            clave.setText(Nucleo.generar(4, false, false, true, false));
        });

        p.addView(etiqueta("Notas"));
        final EditText notas = campo("Notas (opcional)", false);
        notas.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        notas.setMinLines(2);
        notas.setGravity(Gravity.TOP | Gravity.START);
        p.addView(notas);

        final TextView error = texto("", PELIGRO, 14);
        p.addView(error);
        final Button guardar = boton("Guardar", BIEN);
        p.addView(guardar);

        if (!nueva) {
            nombre.setText(anterior);
            cat.setText(c.optString("categoria"));
            usuario.setText(c.optString("usuario"));
            notas.setText(c.optString("notas"));
            final long x = h;
            hilo.execute(() -> {
                try {
                    final String actual = Nucleo.contrasena(x, anterior);
                    ui.post(() -> {
                        if (h == x) clave.setText(actual);
                    });
                } catch (Exception e) {
                    avisar(e.getMessage());
                }
            });
        }

        guardar.setOnClickListener(v -> {
            final String n = nombre.getText().toString().trim();
            if (n.isEmpty()) {
                error.setText("Ponle un nombre.");
                return;
            }
            final String u = usuario.getText().toString(), k = clave.getText().toString(),
                    no = notas.getText().toString(), ca = cat.getText().toString();
            guardar.setEnabled(false);
            final long x = h;
            hilo.execute(() -> {
                try {
                    Nucleo.guardar(x, anterior, n, u, k, no, ca);
                    final String json = Nucleo.lista(x);
                    ui.post(() -> {
                        if (h != x) return;
                        cargar(json);
                        pantallaDetalle(n);
                        avisar("Guardada.");
                    });
                } catch (Exception e) {
                    ui.post(() -> {
                        error.setText(e.getMessage());
                        guardar.setEnabled(true);
                    });
                }
            });
        });

        atras = volver;
        mostrar(scroll(p));
        if (nueva) teclado(nombre);
    }

    private AutoCompleteTextView campoCategoria() {
        final AutoCompleteTextView cat = new AutoCompleteTextView(this);
        estiloCampo(cat, "Categoría (opcional)");
        cat.setThreshold(0);
        cat.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_dropdown_item_1line, sugerenciasCategoria()));
        cat.setOnFocusChangeListener((v, foco) -> {
            if (foco) cat.showDropDown();
        });
        cat.setOnClickListener(v -> cat.showDropDown());
        return cat;
    }

    private List<String> sugerenciasCategoria() {
        TreeMap<String, String> m = new TreeMap<>();
        for (String s : CATEGORIAS_BASE) m.put(s.toLowerCase(Locale.ROOT), s);
        for (JSONObject c : cuentas) {
            String k = c.optString("categoria");
            if (!k.isEmpty()) m.put(k.toLowerCase(Locale.ROOT), k);
        }
        return new ArrayList<>(m.values());
    }

    private void menu() {
        boolean hayRespaldo = ajustes().getString("uriRespaldo", null) != null;
        String[] opciones = {"Revisar contraseñas débiles", "Importar notas",
                hayRespaldo ? "Actualizar el respaldo" : "Guardar un respaldo",
                "Guardar el respaldo en otro lugar",
                "Cambiar contraseña maestra", huella.activada() ? "Desactivar huella" : "Activar huella"};
        new AlertDialog.Builder(this).setItems(opciones, (d, i) -> {
            if (i == 0) pantallaDebiles();
            else if (i == 1) pantallaImportar();
            else if (i == 2) respaldar();
            else if (i == 3) elegirRespaldo();
            else if (i == 4) pantallaCambiarMaestra();
            else if (huella.activada()) {
                huella.desactivar();
                avisar("Huella desactivada.");
            } else pantallaActivarHuella();
        }).show();
    }

    private void pantallaCambiarMaestra() {
        LinearLayout p = columna();
        p.addView(barraVolver("Contraseña maestra", this::pantallaLista));
        final EditText m1 = campo("Nueva contraseña maestra", true);
        final EditText m2 = campo("Repítela", true);
        p.addView(m1);
        p.addView(m2);
        p.addView(caja("Tus respaldos viejos se siguen abriendo con la contraseña vieja. Después de cambiarla, guarda un respaldo nuevo.", TENUE));
        final TextView error = texto("", PELIGRO, 14);
        p.addView(error);
        final Button cambiar = boton("Cambiar", ACENTO);
        p.addView(cambiar);
        cambiar.setOnClickListener(v -> {
            final byte[] a = bytes(m1), b2 = bytes(m2);
            boolean iguales = Arrays.equals(a, b2);
            Arrays.fill(b2, (byte) 0);
            if (!iguales) {
                Arrays.fill(a, (byte) 0);
                error.setText("Las dos contraseñas no coinciden.");
                return;
            }
            cambiar.setEnabled(false);
            error.setTextColor(TENUE);
            error.setText("Cambiando…");
            final long x = h;
            hilo.execute(() -> {
                try {
                    Nucleo.cambiarMaestra(x, a);
                    ui.post(() -> {
                        boolean teniaHuella = huella.activada();
                        huella.desactivar();   // guardaba la maestra vieja
                        if (h != x) return;
                        pantallaLista();
                        avisar("Contraseña maestra cambiada. Guarda un respaldo nuevo"
                                + (teniaHuella ? " y vuelve a activar la huella." : "."));
                    });
                } catch (Exception e) {
                    ui.post(() -> {
                        error.setTextColor(PELIGRO);
                        error.setText(e.getMessage());
                        cambiar.setEnabled(true);
                    });
                } finally {
                    Arrays.fill(a, (byte) 0);
                }
            });
        });
        atras = this::pantallaLista;
        mostrar(scroll(p));
        teclado(m1);
    }

    private void pantallaActivarHuella() {
        String problema = Huella.problema(this);
        if (problema != null) {
            avisar(problema);
            return;
        }
        LinearLayout p = columna();
        p.addView(barraVolver("Activar huella", this::pantallaLista));
        p.addView(texto("Escribe tu contraseña maestra una vez más. Se guarda cifrada con una llave del chip de seguridad del celular, que solo se abre con tu huella.", TENUE, 15));
        final EditText m = campo("Contraseña maestra", true);
        p.addView(m);
        p.addView(caja("Si alguien agrega una huella nueva al celular, esto se desactiva solo y te pedirá la contraseña maestra.", TENUE));
        final TextView error = texto("", PELIGRO, 14);
        p.addView(error);
        final Button activar = boton("Activar", ACENTO);
        p.addView(activar);
        activar.setOnClickListener(v -> {
            final byte[] clave = bytes(m);
            if (clave.length == 0) return;
            activar.setEnabled(false);
            error.setTextColor(TENUE);
            error.setText("Comprobando…");
            hilo.execute(() -> {
                // Primero se comprueba que sea la maestra correcta.
                try {
                    Nucleo.cerrar(Nucleo.abrir(archivo.getPath(), clave));
                } catch (Exception e) {
                    Arrays.fill(clave, (byte) 0);
                    ui.post(() -> {
                        error.setTextColor(PELIGRO);
                        error.setText(e.getMessage());
                        activar.setEnabled(true);
                    });
                    return;
                }
                ui.post(() -> {
                    final Cipher c;
                    try {
                        c = huella.cifradorNuevo();
                    } catch (Exception e) {
                        Arrays.fill(clave, (byte) 0);
                        huella.desactivar();
                        error.setTextColor(PELIGRO);
                        error.setText("No se pudo preparar la huella: " + e.getMessage());
                        activar.setEnabled(true);
                        return;
                    }
                    error.setText("");
                    Huella.pedir(this, "Confirma con tu huella", c, new Huella.Resultado() {
                        public void ok(Cipher autenticado) {
                            try {
                                huella.guardar(autenticado, clave);
                                pantallaLista();
                                avisar("Huella activada. La próxima vez abre con tu dedo.");
                            } catch (Exception e) {
                                huella.desactivar();
                                avisar("No se pudo activar: " + e.getMessage());
                                activar.setEnabled(true);
                            } finally {
                                Arrays.fill(clave, (byte) 0);
                            }
                        }

                        public void error(String mensaje) {
                            Arrays.fill(clave, (byte) 0);
                            huella.desactivar();
                            error.setTextColor(PELIGRO);
                            error.setText(mensaje == null ? "Cancelado." : mensaje);
                            activar.setEnabled(true);
                        }
                    });
                });
            });
        });
        atras = this::pantallaLista;
        mostrar(scroll(p));
        teclado(m);
    }

    // ================= importar notas =================

    private void pantallaImportar() {
        LinearLayout p = columna();
        p.addView(barraVolver("Importar notas", this::pantallaLista));
        p.addView(texto("Copia tu nota completa y pégala aquí. La app arma las cuentas y tú revisas cada una antes de guardarla.", TENUE, 15));
        final EditText nota = campo("Pega aquí tu nota", false);
        nota.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        nota.setSingleLine(false);
        nota.setMinLines(8);
        nota.setMaxLines(14);
        nota.setGravity(Gravity.TOP | Gravity.START);
        p.addView(nota);
        final TextView error = texto("", PELIGRO, 14);
        // Un toque mete lo que copiaste, sin depender del menú «Pegar» del celular.
        Button pegar = conIcono(botonBorde("Pegar lo que copiaste", ACENTO), Icono.COPIAR);
        pegar.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm.getPrimaryClip();
            CharSequence t = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).coerceToText(this);
            if (t == null || t.toString().trim().isEmpty()) {
                error.setText("No hay nada copiado. Ve a tu nota, toca Seleccionar todo → Copiar, y vuelve.");
                return;
            }
            error.setText("");
            nota.setText(t);
            nota.setSelection(0);
        });
        p.addView(pegar);
        p.addView(error);
        Button revisar = boton("Revisar", ACENTO);
        p.addView(revisar);
        revisar.setOnClickListener(v -> {
            String t = nota.getText().toString();
            if (t.trim().isEmpty()) return;
            nota.getText().clear();
            limpiarPortapapeles();   // la nota entera quedó copiada: se borra
            try {
                JSONObject o = new JSONObject(Nucleo.importar(t));
                importLineas = o.getJSONArray("lineas");
                importBorradores = o.getJSONArray("borradores");
                importSinUsar = o.getJSONArray("sin_usar");
                importGuardadas = 0;
                importOmitidas = new ArrayList<>();
                if (importBorradores.length() == 0) {
                    limpiarImportacion();
                    error.setText("No encontré ninguna cuenta en ese texto.");
                    return;
                }
                pantallaBorrador(0);
            } catch (Exception e) {
                error.setText(String.valueOf(e.getMessage()));
            }
        });
        atras = this::pantallaLista;
        mostrar(scroll(p));
        teclado(nota);
    }

    private void pantallaBorrador(final int k) {
        if (importBorradores == null) {
            pantallaLista();
            return;
        }
        if (k >= importBorradores.length()) {
            pantallaFinImportar();
            return;
        }
        final JSONObject b = importBorradores.optJSONObject(k);
        LinearLayout p = columna();
        p.addView(barraVolver("Cuenta " + (k + 1) + " de " + importBorradores.length(), this::salirImportacion));

        StringBuilder origen = new StringBuilder();
        JSONArray ls = b.optJSONArray("lineas");
        for (int i = 0; ls != null && i < ls.length(); i++) {
            if (origen.length() > 0) origen.append('\n');
            origen.append(importLineas.optString(ls.optInt(i)));
        }
        p.addView(etiqueta("En tu nota decía"));
        TextView o = texto(origen.toString(), TENUE, 14);
        o.setTypeface(Typeface.MONOSPACE);
        p.addView(tarjeta(o));

        p.addView(etiqueta("Nombre"));
        final EditText nombre = campo("Nombre", false);
        nombre.setText(b.optString("nombre"));
        p.addView(nombre);
        p.addView(etiqueta("Categoría"));
        final AutoCompleteTextView cat = campoCategoria();
        cat.setText(b.optString("categoria"));
        p.addView(cat);
        p.addView(etiqueta("Usuario o correo"));
        final EditText usuario = campo("Usuario", false);
        usuario.setText(b.optString("usuario"));
        p.addView(usuario);
        p.addView(etiqueta("Contraseña"));
        final EditText clave = campo("Contraseña", false);
        clave.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        clave.setTypeface(Typeface.MONOSPACE);
        clave.setText(b.optString("contrasena"));
        p.addView(clave);
        p.addView(etiqueta("Notas"));
        final EditText notas = campo("Notas (opcional)", false);
        notas.setText(b.optString("notas"));
        p.addView(notas);
        if (cuenta(b.optString("nombre")) != null) {
            p.addView(caja("Ya tienes una cuenta con este nombre: cámbiale el nombre o sáltala.", PELIGRO));
        }

        final TextView error = texto("", PELIGRO, 14);
        p.addView(error);
        LinearLayout acciones = fila();
        Button saltar = boton("Saltar", BORDE);
        final Button guardar = boton("Guardar", BIEN);
        LinearLayout.LayoutParams mitad = new LinearLayout.LayoutParams(0, px(50), 1);
        mitad.setMargins(0, px(10), px(8), 0);
        acciones.addView(saltar, mitad);
        LinearLayout.LayoutParams mitad2 = new LinearLayout.LayoutParams(0, px(50), 1);
        mitad2.setMargins(0, px(10), 0, 0);
        acciones.addView(guardar, mitad2);
        p.addView(acciones);
        p.addView(enlace("Guardar esta y todas las que faltan sin revisar", v -> {
            String[] actual = {nombre.getText().toString().trim(), usuario.getText().toString(),
                    clave.getText().toString(), notas.getText().toString(), cat.getText().toString()};
            guardarTodas(k, actual);
        }));

        saltar.setOnClickListener(v -> {
            importOmitidas.add(b.optString("nombre") + " (saltada)");
            pantallaBorrador(k + 1);
        });
        guardar.setOnClickListener(v -> {
            final String n = nombre.getText().toString().trim();
            if (n.isEmpty()) {
                error.setText("Ponle un nombre.");
                return;
            }
            final String u = usuario.getText().toString(), c = clave.getText().toString(),
                    no = notas.getText().toString(), ca = cat.getText().toString();
            guardar.setEnabled(false);
            final long x = h;
            hilo.execute(() -> {
                try {
                    Nucleo.guardar(x, "", n, u, c, no, ca);
                    final String json = Nucleo.lista(x);
                    ui.post(() -> {
                        if (h != x) return;
                        cargar(json);
                        importGuardadas++;
                        pantallaBorrador(k + 1);
                    });
                } catch (Exception e) {
                    ui.post(() -> {
                        error.setText(e.getMessage());
                        guardar.setEnabled(true);
                    });
                }
            });
        });
        atras = this::salirImportacion;
        mostrar(scroll(p));
    }

    /** Guarda la actual (con lo que editaste) y las que faltan tal como vinieron. */
    private void guardarTodas(final int desde, final String[] actual) {
        final long x = h;
        final JSONArray bs = importBorradores;
        hilo.execute(() -> {
            int ok = 0;
            final List<String> fallidas = new ArrayList<>();
            for (int i = desde; i < bs.length(); i++) {
                JSONObject b = bs.optJSONObject(i);
                String[] d = i == desde ? actual : new String[]{b.optString("nombre"), b.optString("usuario"),
                        b.optString("contrasena"), b.optString("notas"), b.optString("categoria")};
                try {
                    Nucleo.guardar(x, "", d[0], d[1], d[2], d[3], d[4]);
                    ok++;
                } catch (Exception e) {
                    fallidas.add(d[0] + " (" + e.getMessage() + ")");
                }
            }
            final int guardadas = ok;
            String json;
            try {
                json = Nucleo.lista(x);
            } catch (Exception e) {
                json = null;
            }
            final String j = json;
            ui.post(() -> {
                if (h != x) return;
                if (j != null) cargar(j);
                importGuardadas += guardadas;
                importOmitidas.addAll(fallidas);
                pantallaFinImportar();
            });
        });
    }

    private void pantallaFinImportar() {
        LinearLayout p = columna();
        p.addView(titulo("Listo"));
        p.addView(texto("Guardaste " + importGuardadas + (importGuardadas == 1 ? " cuenta." : " cuentas."), TEXTO, 17));
        if (!importOmitidas.isEmpty()) {
            p.addView(etiqueta("No se guardaron"));
            p.addView(tarjeta(texto(unir(importOmitidas), TENUE, 14)));
        }
        if (importSinUsar != null && importSinUsar.length() > 0) {
            List<String> sobran = new ArrayList<>();
            for (int i = 0; i < importSinUsar.length(); i++) sobran.add(importLineas.optString(importSinUsar.optInt(i)));
            p.addView(etiqueta("Líneas de tu nota que no se usaron (agrégalas a mano si eran importantes)"));
            TextView t = texto(unir(sobran), TENUE, 14);
            t.setTypeface(Typeface.MONOSPACE);
            p.addView(tarjeta(t));
        }
        p.addView(caja("Ahora:\n1. Guarda un respaldo (⋮ → Guardar un respaldo).\n2. Borra la nota original del celular.\n3. Cambia las contraseñas repetidas, empezando por tu correo.", ACENTO));
        Button listo = boton("Listo", ACENTO);
        listo.setOnClickListener(v -> {
            limpiarImportacion();
            pantallaLista();
        });
        p.addView(listo);
        atras = () -> {
            limpiarImportacion();
            pantallaLista();
        };
        mostrar(scroll(p));
    }

    private void salirImportacion() {
        new AlertDialog.Builder(this)
                .setTitle("¿Dejar de importar?")
                .setMessage("Las cuentas que ya guardaste se quedan. Las que faltan se descartan.")
                .setNegativeButton("Seguir revisando", null)
                .setPositiveButton("Salir", (d, w) -> {
                    limpiarImportacion();
                    pantallaLista();
                })
                .show();
    }

    private void limpiarImportacion() {
        importLineas = null;
        importBorradores = null;
        importSinUsar = null;
        importGuardadas = 0;
        importOmitidas = new ArrayList<>();
    }

    private static String unir(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        return sb.toString();
    }

    // ================= portapapeles =================

    private void copiarContrasena(final String nombre) {
        final long x = h;
        hilo.execute(() -> {
            try {
                final String clave = Nucleo.contrasena(x, nombre);
                ui.post(() -> {
                    if (h == x) copiar(clave, true);
                });
            } catch (Exception e) {
                avisar(e.getMessage());
            }
        });
    }

    private void copiar(String texto, boolean secreto) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = ClipData.newPlainText(secreto ? "Contraseña" : "Usuario", texto);
        if (secreto && Build.VERSION.SDK_INT >= 33) {
            // Android 13+: el aviso del sistema muestra •••• en vez de la contraseña.
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        cm.setPrimaryClip(clip);
        if (secreto) {
            ui.removeCallbacks(limpiarPortapapeles);
            ui.postDelayed(limpiarPortapapeles, SEGUNDOS_PORTAPAPELES * 1000L);
            avisar("Contraseña copiada. Se borra en " + SEGUNDOS_PORTAPAPELES + " s.");
        } else {
            avisar("Usuario copiado.");
        }
    }

    private void limpiarPortapapeles() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        try {
            cm.clearPrimaryClip();
        } catch (Exception ignorada) {
            // si el sistema no deja, al menos no quedó nada nuestro a la vista
        }
    }

    // ================= respaldos =================

    /**
     * Guarda el respaldo encima del anterior (el mismo archivo, sin preguntar dónde), así no se
     * juntan cientos de copias. La primera vez, o si el anterior ya no existe, pregunta dónde.
     */
    private void respaldar() {
        String anterior = ajustes().getString("uriRespaldo", null);
        if (anterior == null) elegirRespaldo();
        else guardarRespaldo(Uri.parse(anterior), true);
    }

    /** Pregunta dónde guardar el respaldo (por ejemplo, una carpeta de Drive). */
    private void elegirRespaldo() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, "respaldo-boveda.boveda");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        eligiendoArchivo = true;
        startActivityForResult(i, RESPALDAR);
    }

    private void elegirRestaurar() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        eligiendoArchivo = true;
        startActivityForResult(i, RESTAURAR);
    }

    @Override
    protected void onActivityResult(int pedido, int resultado, Intent datos) {
        super.onActivityResult(pedido, resultado, datos);
        eligiendoArchivo = false;
        if (resultado != RESULT_OK || datos == null || datos.getData() == null) return;
        final Uri uri = datos.getData();
        if (pedido == RESPALDAR) {
            // Se pide permiso duradero sobre ese archivo para poder reemplazarlo la próxima vez.
            try {
                getContentResolver().takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                ajustes().edit().putString("uriRespaldo", uri.toString()).apply();
            } catch (Exception sinPermiso) {
                ajustes().edit().remove("uriRespaldo").apply();   // ese lugar no lo permite: se preguntará cada vez
            }
            guardarRespaldo(uri, false);
        }
        else if (pedido == RESTAURAR) leerRespaldo(uri);
    }

    /**
     * El respaldo es una copia exacta del archivo: va cifrado, igual que en el celular.
     * reemplazo = true: escribe encima del respaldo anterior; si ya no se puede, pregunta dónde.
     */
    private void guardarRespaldo(final Uri uri, final boolean reemplazo) {
        hilo.execute(() -> {
            try {
                escribirRespaldo(uri);
                // Solo la fecha (no es secreta): sirve para recordarte el próximo respaldo.
                ajustes().edit().putLong("ultimoRespaldo", System.currentTimeMillis() / 1000).apply();
                avisar(reemplazo ? "Respaldo actualizado: reemplazó al anterior."
                        : "Respaldo guardado. Las próximas veces se actualiza este mismo archivo.");
                ui.post(() -> {
                    if (h != 0 && visible) pantallaLista();   // para que se quite el aviso
                });
            } catch (Exception e) {
                if (reemplazo) {
                    // Lo borraste, lo moviste o se perdió el permiso: se elige de nuevo.
                    ajustes().edit().remove("uriRespaldo").apply();
                    avisar("No encontré el respaldo anterior. Elige dónde guardarlo.");
                    ui.post(this::elegirRespaldo);
                } else {
                    avisar("No se pudo guardar el respaldo: " + e.getMessage());
                }
            }
        });
    }

    private void escribirRespaldo(Uri uri) throws java.io.IOException {
        OutputStream out;
        try {
            out = getContentResolver().openOutputStream(uri, "wt");   // "t": borra lo que había antes
        } catch (Exception sinTruncar) {
            out = getContentResolver().openOutputStream(uri, "w");    // algunos lugares no aceptan "wt"
        }
        if (out == null) throw new java.io.IOException("no se pudo abrir el archivo");
        try (InputStream in = new FileInputStream(archivo); OutputStream o = out) {
            copiarFlujo(in, o);
        }
    }

    private void leerRespaldo(final Uri uri) {
        final byte[] datos;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            copiarFlujo(in, b);
            datos = b.toByteArray();
        } catch (Exception e) {
            avisar("No se pudo leer el archivo: " + e.getMessage());
            return;
        }
        byte[] magia = "BOVEDA".getBytes(StandardCharsets.US_ASCII);
        if (datos.length < 47 || !Arrays.equals(Arrays.copyOf(datos, 6), magia)) {
            avisar("Ese archivo no es un respaldo de Bóveda.");
            return;
        }
        if (!archivo.exists()) {
            restaurar(datos);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("¿Reemplazar la bóveda?")
                .setMessage("La bóveda de este celular se cambia por la del respaldo. Lo que no esté en el respaldo se pierde.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Reemplazar", (d, w) -> restaurar(datos))
                .show();
    }

    private void restaurar(byte[] datos) {
        bloquear();
        huella.desactivar();   // la maestra del respaldo puede ser otra
        File tmp = new File(archivo.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(datos);
            out.getFD().sync();
        } catch (Exception e) {
            avisar("No se pudo restaurar: " + e.getMessage());
            return;
        }
        if (!tmp.renameTo(archivo)) {
            avisar("No se pudo restaurar.");
            return;
        }
        pantallaDesbloquear("✓ Respaldo restaurado. Ábrelo con la contraseña maestra de ese respaldo.");
    }

    private SharedPreferences ajustes() {
        return getSharedPreferences("ajustes", MODE_PRIVATE);
    }

    /** El aviso de respaldo, o null si no hace falta. */
    private View avisoRespaldo() {
        if (cuentas.isEmpty()) return null;
        long ultimo = ajustes().getLong("ultimoRespaldo", 0);
        Runnable respaldar = this::respaldar;
        if (ultimo == 0) {
            return aviso("Todavía no hay un respaldo registrado. Si pierdes el celular, pierdes tus contraseñas.",
                    AVISO, "Respaldar", respaldar);
        }
        int cambios = 0;
        for (JSONObject c : cuentas) if (c.optLong("modificada") > ultimo) cambios++;
        long dias = (System.currentTimeMillis() / 1000 - ultimo) / 86400;
        if (cambios == 0 || (dias < DIAS_RESPALDO && cambios < CAMBIOS_RESPALDO)) return null;
        String cuando = dias == 0 ? "hoy" : dias == 1 ? "ayer" : "hace " + dias + " días";
        String sin = cambios == 1 ? "1 cuenta nueva o cambiada" : cambios + " cuentas nuevas o cambiadas";
        return aviso("Último respaldo: " + cuando + ". Desde entonces hay " + sin + " sin respaldar.",
                AVISO, "Respaldar", respaldar);
    }

    private static void copiarFlujo(InputStream in, OutputStream out) throws java.io.IOException {
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    // ================= ayudantes =================

    /**
     * Saca el texto del campo como bytes UTF-8 sin crear un String (que Java no deja borrar),
     * y vacía el campo. Quien llama llena el arreglo de ceros al terminar.
     */
    private static byte[] bytes(EditText campo) {
        Editable e = campo.getText();
        char[] c = new char[e.length()];
        e.getChars(0, c.length, c, 0);
        e.clear();
        ByteBuffer bb = StandardCharsets.UTF_8.encode(CharBuffer.wrap(c));
        byte[] r = Arrays.copyOfRange(bb.array(), bb.position(), bb.limit());
        Arrays.fill(c, '\0');
        Arrays.fill(bb.array(), (byte) 0);
        return r;
    }

    private void avisar(final String m) {
        ui.post(() -> Toast.makeText(this, m, Toast.LENGTH_LONG).show());
    }

    private void mostrar(View v) {
        enDesbloqueo = false;
        if (cuentaAtras != null) ui.removeCallbacks(cuentaAtras);
        v.setBackgroundColor(FONDO);
        setContentView(v);
    }

    private void teclado(final EditText e) {
        e.requestFocus();
        e.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.showSoftInput(e, InputMethodManager.SHOW_IMPLICIT);
        }, 200);
    }

    private int px(int v) {
        return Math.round(v * dp);
    }

    private GradientDrawable redondo(int color, int radio) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(px(radio));
        return g;
    }

    /** Fondo que se ilumina un poco al tocarlo (efecto «ripple» de Android). */
    private Drawable conToque(Drawable fondo, boolean redonda) {
        GradientDrawable mascara = new GradientDrawable();
        mascara.setColor(Color.WHITE);
        if (redonda) mascara.setShape(GradientDrawable.OVAL);
        else mascara.setCornerRadius(px(16));
        return new RippleDrawable(ColorStateList.valueOf(0x26FFFFFF), fondo, fondo == null ? mascara : null);
    }

    /** Un ícono listo para ponerlo al lado de un texto. */
    private Icono icono(String nombre, int color, int tamDp) {
        Icono i = new Icono(nombre, color);
        i.setBounds(0, 0, px(tamDp), px(tamDp));
        return i;
    }

    /** Botón redondo con solo un ícono (copiar, ver, menú…). */
    private ImageView botonIcono(String nombre, int color, View.OnClickListener al) {
        ImageView b = new ImageView(this);
        b.setImageDrawable(new Icono(nombre, color));
        b.setPadding(px(11), px(11), px(11), px(11));
        b.setBackground(conToque(null, true));
        b.setLayoutParams(new LinearLayout.LayoutParams(px(44), px(44)));
        b.setClickable(true);
        if (al != null) b.setOnClickListener(al);
        return b;
    }

    /** Círculo de color con la primera letra del nombre. */
    private TextView avatar(String nombre, int tamDp) {
        String n = nombre.trim();
        String inicial = n.isEmpty() ? "?" : n.substring(0, n.offsetByCodePoints(0, 1)).toUpperCase(Locale.getDefault());
        int color = AVATARES[Math.abs(n.toLowerCase(Locale.ROOT).hashCode() % AVATARES.length)];
        TextView a = new TextView(this);
        a.setText(inicial);
        a.setTextColor(color);
        a.setTextSize(tamDp * 0.42f);
        a.setTypeface(Typeface.DEFAULT_BOLD);
        a.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor((color & 0x00FFFFFF) | 0x2E000000);   // el mismo color, transparente
        a.setBackground(g);
        a.setLayoutParams(new LinearLayout.LayoutParams(px(tamDp), px(tamDp)));
        return a;
    }

    /** El logo de las pantallas de entrada: la puerta de una bóveda, blanca sobre un círculo azul marino como el ícono. */
    private View logo() {
        ImageView l = new ImageView(this);
        l.setImageDrawable(new Icono(Icono.BOVEDA, Color.WHITE));
        l.setPadding(px(20), px(20), px(20), px(20));
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColors(new int[]{0xFF2B4C9B, 0xFF0F1F4F});   // azul marino, igual que el ícono
        g.setOrientation(GradientDrawable.Orientation.TL_BR);
        l.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(88), px(88));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.setMargins(0, 0, 0, px(8));
        l.setLayoutParams(lp);
        return l;
    }

    private LinearLayout columna() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(px(20), px(12), px(20), px(32));
        return p;
    }

    private LinearLayout columnaCentrada() {
        LinearLayout p = columna();
        p.setGravity(Gravity.CENTER_HORIZONTAL);
        p.setPadding(px(28), px(72), px(28), px(32));
        return p;
    }

    private LinearLayout fila() {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.HORIZONTAL);
        f.setGravity(Gravity.CENTER_VERTICAL);
        return f;
    }

    private ScrollView scroll(View contenido) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.addView(contenido);
        return s;
    }

    private TextView texto(String s, int color, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(sp);
        t.setPadding(0, px(4), 0, px(4));
        return t;
    }

    private TextView titulo(String s) {
        TextView t = texto(s, TEXTO, 28);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, px(8), 0, px(8));
        return t;
    }

    private TextView tituloCentrado(String s) {
        TextView t = titulo(s);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, px(8), 0, px(4));
        return t;
    }

    private TextView etiqueta(String s) {
        TextView t = texto(s, TENUE, 13);
        t.setTypeface(MEDIA);
        t.setPadding(px(4), px(14), 0, px(4));
        return t;
    }

    private View caja(String s, int color) {
        TextView t = texto(s, TEXTO, 14);
        t.setLineSpacing(0, 1.15f);
        t.setPadding(px(16), px(14), px(16), px(14));
        GradientDrawable g = redondo((color & 0x00FFFFFF) | 0x1A000000, 14);
        g.setStroke(px(1), (color & 0x00FFFFFF) | 0x66000000);
        t.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, px(12), 0, px(4));
        t.setLayoutParams(lp);
        return t;
    }

    private LinearLayout tarjeta(View contenido) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(px(16), px(8), px(8), px(8));
        t.setMinimumHeight(px(56));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setBackground(redondo(TARJETA, 16));
        t.addView(contenido);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, px(4), 0, px(4));
        t.setLayoutParams(lp);
        return t;
    }

    private View dato(String etiqueta, String valor, View accion) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.addView(etiqueta(etiqueta));
        LinearLayout f = fila();
        TextView t = texto(valor, TEXTO, 17);
        t.setTextIsSelectable(false);
        f.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (accion != null) f.addView(accion);
        v.addView(tarjeta(f));
        return v;
    }

    private View barraVolver(String titulo, final Runnable volver) {
        LinearLayout f = fila();
        f.setPadding(0, 0, 0, px(4));
        ImageView b = botonIcono(Icono.ATRAS, TEXTO, v -> volver.run());
        LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(px(44), px(44));
        lb.setMargins(-px(10), 0, 0, 0);
        f.addView(b, lb);
        TextView t = titulo(titulo);
        t.setTextSize(22);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(px(6), px(8), 0, px(8));
        f.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        return f;
    }

    private void estiloCampo(EditText e, String pista) {
        e.setHint(pista);
        e.setHintTextColor(TENUE);
        e.setTextColor(TEXTO);
        e.setTextSize(17);
        e.setSingleLine(true);
        e.setPadding(px(16), px(14), px(16), px(14));
        // Borde gris; azul mientras escribes en él.
        GradientDrawable normal = redondo(TARJETA, 14);
        normal.setStroke(px(1), BORDE);
        GradientDrawable activo = redondo(TARJETA, 14);
        activo.setStroke(px(2), ACENTO);
        StateListDrawable g = new StateListDrawable();
        g.addState(new int[]{android.R.attr.state_focused}, activo);
        g.addState(new int[]{}, normal);
        e.setBackground(g);
        // El teclado no guarda lo que escribes para sugerirlo después.
        e.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, px(4), 0, px(4));
        e.setLayoutParams(lp);
    }

    private EditText campo(String pista, boolean oculto) {
        EditText e = new EditText(this);
        estiloCampo(e, pista);
        e.setInputType(oculto
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (oculto) e.setTypeface(Typeface.DEFAULT);
        return e;
    }

    private Button boton(String s, int color) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(16);
        b.setTypeface(MEDIA);
        b.setStateListAnimator(null);
        b.setBackground(conToque(redondo(color, 14), false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, px(52));
        lp.setMargins(0, px(10), 0, px(4));
        b.setLayoutParams(lp);
        return b;
    }

    /** Botón con borde y fondo casi transparente, para acciones secundarias o peligrosas. */
    private Button botonBorde(String s, int color) {
        Button b = boton(s, color);
        b.setTextColor(color);
        GradientDrawable g = redondo((color & 0x00FFFFFF) | 0x14000000, 14);
        g.setStroke(px(1), (color & 0x00FFFFFF) | 0x80000000);
        b.setBackground(conToque(g, false));
        return b;
    }

    /** Pone un ícono a la izquierda del texto de un botón. */
    private Button conIcono(final Button b, String nombre) {
        final int tam = px(20), separacion = px(10);
        b.setCompoundDrawablesRelative(icono(nombre, b.getCurrentTextColor(), 20), null, null, null);
        b.setCompoundDrawablePadding(separacion);
        // Android pone el ícono pegado al borde: se centra junto con el texto.
        b.addOnLayoutChangeListener((v, l, t, r, ab, ol, ot, or, oab) -> {
            int contenido = tam + separacion + Math.round(b.getPaint().measureText(b.getText().toString()));
            int lado = Math.max(0, (r - l - contenido) / 2);
            if (b.getPaddingLeft() != lado) b.post(() -> b.setPadding(lado, 0, lado, 0));
        });
        return b;
    }

    private Button botonChico(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(ACENTO);
        b.setTextSize(15);
        b.setTypeface(MEDIA);
        b.setStateListAnimator(null);
        b.setBackground(conToque(null, false));
        b.setMinWidth(px(44));
        b.setMinimumWidth(px(44));
        b.setPadding(px(10), 0, px(10), 0);
        return b;
    }

    private Button botonChico(String s, View.OnClickListener al) {
        Button b = botonChico(s);
        b.setOnClickListener(al);
        return b;
    }

    private TextView enlace(String s, View.OnClickListener al) {
        TextView t = texto(s, ACENTO, 15);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, px(18), 0, px(8));
        t.setOnClickListener(al);
        return t;
    }

    private CheckBox check(String s) {
        CheckBox c = new CheckBox(this);
        c.setText(s);
        c.setTextColor(TEXTO);
        c.setChecked(true);
        c.setPadding(0, 0, px(8), 0);
        return c;
    }
}
