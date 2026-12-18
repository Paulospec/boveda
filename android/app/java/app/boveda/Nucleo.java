package app.boveda;

/**
 * El núcleo en Rust (libboveda.so). Aquí no hay nada de cifrado: todo eso vive en Rust.
 *
 * Los métodos son "synchronized" para que nunca dos hilos toquen la bóveda a la vez.
 * Si algo falla lanzan IllegalStateException con el mensaje listo para mostrar.
 */
final class Nucleo {
    static {
        System.loadLibrary("boveda");
    }

    private Nucleo() {}

    /** Crea la bóveda. La maestra va en UTF-8; quien llama la llena de ceros después. */
    static synchronized native long crear(String ruta, byte[] maestra);

    static synchronized native long abrir(String ruta, byte[] maestra);

    /** Borra la llave y las contraseñas de la memoria. */
    static synchronized native void cerrar(long h);

    /**
     * JSON con nombre, usuario, notas, categoria, modificada y debil (por qué su contraseña es
     * débil; vacío si está bien) de cada cuenta. Las contraseñas no vienen.
     */
    static synchronized native String lista(long h);

    static synchronized native String contrasena(long h, String nombre);

    /** anterior vacío = cuenta nueva; si no, reemplaza a la que se llamaba así. */
    static synchronized native void guardar(long h, String anterior, String nombre, String usuario,
            String contrasena, String notas, String categoria);

    static synchronized native void eliminar(long h, String nombre);

    static synchronized native void cambiarMaestra(long h, byte[] nueva);

    /**
     * Autocompletar: JSON {clave, cuentas:[{nombre, usuario, asociada, parecida}]} para la app
     * (paquete) o la página (dominio; vacío si es una app). Sin contraseñas.
     */
    static synchronized native String sugerencias(long h, String paquete, String dominio);

    /** Recuerda que la cuenta se usa en esa app o página (la clave que dio sugerencias). */
    static synchronized native void asociar(long h, String nombre, String clave);

    /** Arma cuentas a partir de una nota pegada: JSON con lineas, borradores y sin_usar. */
    static native String importar(String nota);

    /** No toca la bóveda, así que no espera a los demás. */
    static native String generar(int largo, boolean minusculas, boolean mayusculas,
            boolean numeros, boolean simbolos);
}
