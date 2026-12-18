//! Puente entre el núcleo (Rust) y la app de Android (Java), por JNI.
//!
//! Cada función de aquí es un método `native` de la clase Java `app.boveda.Nucleo`.
//! La bóveda abierta vive en Rust; Java solo guarda un número (`long`) que la señala.
//! Los errores llegan a Java como `IllegalStateException` con el mensaje en español.

use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{JNI_TRUE, jboolean, jint, jlong, jstring};
use nucleo::{Boveda, Entrada, Opciones};
use serde::Serialize;
use zeroize::Zeroizing;

type R<T> = Result<T, String>;

// ---------- conversiones ----------

fn texto(env: &mut JNIEnv, s: &JString) -> R<String> {
    if s.is_null() {
        return Ok(String::new());
    }
    env.get_string(s).map(Into::into).map_err(|e| e.to_string())
}

/// La contraseña maestra llega como bytes (UTF-8) y no como `String` de Java: así Java
/// puede llenar su arreglo con ceros apenas termina. Aquí la copia también se borra.
fn maestra(env: &mut JNIEnv, b: &JByteArray) -> R<Zeroizing<String>> {
    let v = Zeroizing::new(env.convert_byte_array(b).map_err(|e| e.to_string())?);
    let s = std::str::from_utf8(&v).map_err(|_| "contraseña con caracteres inválidos".to_string())?;
    Ok(Zeroizing::new(s.to_string()))
}

fn a_java(env: &mut JNIEnv, s: &str) -> R<jstring> {
    env.new_string(s).map(|j| j.into_raw()).map_err(|e| e.to_string())
}

/// Si hubo error, lo lanza como excepción en Java y devuelve `vacio`.
fn entregar<T>(env: &mut JNIEnv, r: R<T>, vacio: T) -> T {
    r.unwrap_or_else(|m| {
        let _ = env.throw_new("java/lang/IllegalStateException", m);
        vacio
    })
}

// ---------- la bóveda abierta ----------

fn a_numero(b: Boveda) -> jlong {
    Box::into_raw(Box::new(b)) as jlong
}

/// Java llama a todo desde un solo hilo y pone el número en 0 al cerrar,
/// así que nunca hay dos usos a la vez ni un uso después de cerrar.
fn boveda<'a>(h: jlong) -> R<&'a mut Boveda> {
    if h == 0 {
        return Err("la bóveda está cerrada".into());
    }
    Ok(unsafe { &mut *(h as *mut Boveda) })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_crear<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    ruta: JString<'l>,
    clave: JByteArray<'l>,
) -> jlong {
    let r = (|| {
        let ruta = texto(&mut env, &ruta)?;
        let m = maestra(&mut env, &clave)?;
        Boveda::crear(ruta, &m).map(a_numero).map_err(|e| e.to_string())
    })();
    entregar(&mut env, r, 0)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_abrir<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    ruta: JString<'l>,
    clave: JByteArray<'l>,
) -> jlong {
    let r = (|| {
        let ruta = texto(&mut env, &ruta)?;
        let m = maestra(&mut env, &clave)?;
        Boveda::abrir(ruta, &m).map(a_numero).map_err(|e| e.to_string())
    })();
    entregar(&mut env, r, 0)
}

/// Suelta la bóveda: la llave y las contraseñas se borran de la memoria.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_cerrar<'l>(_: JNIEnv<'l>, _: JClass<'l>, h: jlong) {
    if h != 0 {
        drop(unsafe { Box::from_raw(h as *mut Boveda) });
    }
}

/// Lo que ve la lista: todo menos la contraseña, que se pide aparte solo al usarla.
#[derive(Serialize)]
struct Vista<'a> {
    nombre: &'a str,
    usuario: &'a str,
    notas: &'a str,
    categoria: &'a str,
    modificada: u64,
    /// Por qué la contraseña es débil (vacío si está bien). La contraseña no sale de Rust.
    debil: Vec<&'static str>,
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_lista<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
) -> jstring {
    let r = (|| {
        let b = boveda(h)?;
        let vistas: Vec<Vista> = b
            .entradas()
            .iter()
            .map(|e| Vista {
                nombre: &e.nombre,
                usuario: &e.usuario,
                notas: &e.notas,
                categoria: &e.categoria,
                modificada: e.modificada,
                debil: nucleo::fuerza::motivos(e),
            })
            .collect();
        let json = serde_json::to_string(&vistas).map_err(|e| e.to_string())?;
        a_java(&mut env, &json)
    })();
    entregar(&mut env, r, std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_contrasena<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    nombre: JString<'l>,
) -> jstring {
    let r = (|| {
        let nombre = texto(&mut env, &nombre)?;
        let b = boveda(h)?;
        let e = b.buscar(&nombre).ok_or_else(|| format!("no hay ninguna entrada llamada «{nombre}»"))?;
        a_java(&mut env, &e.contrasena)
    })();
    entregar(&mut env, r, std::ptr::null_mut())
}

/// Guarda una cuenta. Con `anterior` vacío la agrega; si no, reemplaza a la que se llamaba así.
#[unsafe(no_mangle)]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_app_boveda_Nucleo_guardar<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    anterior: JString<'l>,
    nombre: JString<'l>,
    usuario: JString<'l>,
    contrasena: JString<'l>,
    notas: JString<'l>,
    categoria: JString<'l>,
) {
    let r = (|| {
        let anterior = texto(&mut env, &anterior)?;
        let e = Entrada::nueva(
            &texto(&mut env, &nombre)?,
            &texto(&mut env, &usuario)?,
            &Zeroizing::new(texto(&mut env, &contrasena)?),
            &texto(&mut env, &notas)?,
            &texto(&mut env, &categoria)?,
        );
        let b = boveda(h)?;
        let hecho = if anterior.is_empty() { b.agregar(e) } else { b.actualizar(&anterior, e) };
        hecho.map_err(|e| e.to_string())
    })();
    entregar(&mut env, r, ())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_eliminar<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    nombre: JString<'l>,
) {
    let r = (|| {
        let nombre = texto(&mut env, &nombre)?;
        boveda(h)?.eliminar(&nombre).map_err(|e| e.to_string())
    })();
    entregar(&mut env, r, ())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_cambiarMaestra<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    nueva: JByteArray<'l>,
) {
    let r = (|| {
        let m = maestra(&mut env, &nueva)?;
        boveda(h)?.cambiar_maestra(&m).map_err(|e| e.to_string())
    })();
    entregar(&mut env, r, ())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_generar<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    largo: jint,
    minusculas: jboolean,
    mayusculas: jboolean,
    numeros: jboolean,
    simbolos: jboolean,
) -> jstring {
    let r = (|| {
        let op = Opciones {
            largo: usize::try_from(largo).map_err(|_| "largo inválido".to_string())?,
            minusculas: minusculas == JNI_TRUE,
            mayusculas: mayusculas == JNI_TRUE,
            numeros: numeros == JNI_TRUE,
            simbolos: simbolos == JNI_TRUE,
        };
        let clave = Zeroizing::new(nucleo::generar(op).map_err(|e| e.to_string())?);
        a_java(&mut env, &clave)
    })();
    entregar(&mut env, r, std::ptr::null_mut())
}

/// Propuesta de cuentas a partir de una nota pegada (JSON con lineas, borradores y sin_usar).
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_importar<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    nota: JString<'l>,
) -> jstring {
    let r = (|| {
        let nota = Zeroizing::new(texto(&mut env, &nota)?);
        let p = nucleo::importar::proponer(&nota);
        let json = Zeroizing::new(serde_json::to_string(&p).map_err(|e| e.to_string())?);
        a_java(&mut env, &json)
    })();
    entregar(&mut env, r, std::ptr::null_mut())
}

// ---------- autocompletar ----------

#[derive(Serialize)]
struct Sugerencias {
    clave: String,
    cuentas: Vec<nucleo::autocompletar::Sugerencia>,
}

/// Cuentas para rellenar en otra app o página: JSON con la clave de la app y las cuentas
/// ordenadas (asociadas, parecidas, resto). Sin contraseñas.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_sugerencias<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    paquete: JString<'l>,
    dominio: JString<'l>,
) -> jstring {
    let r = (|| {
        let paquete = texto(&mut env, &paquete)?;
        let dominio = texto(&mut env, &dominio)?;
        let clave = nucleo::autocompletar::clave(&paquete, Some(&dominio));
        let b = boveda(h)?;
        let s = Sugerencias { cuentas: nucleo::autocompletar::sugerencias(b.entradas(), &clave), clave };
        let json = serde_json::to_string(&s).map_err(|e| e.to_string())?;
        a_java(&mut env, &json)
    })();
    entregar(&mut env, r, std::ptr::null_mut())
}

/// Recuerda que la cuenta se usa en la app o página con esa clave.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_boveda_Nucleo_asociar<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    h: jlong,
    nombre: JString<'l>,
    clave: JString<'l>,
) {
    let r = (|| {
        let nombre = texto(&mut env, &nombre)?;
        let clave = texto(&mut env, &clave)?;
        boveda(h)?.asociar(&nombre, &clave).map_err(|e| e.to_string())
    })();
    entregar(&mut env, r, ())
}
