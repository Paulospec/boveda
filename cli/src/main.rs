//! `boveda`: gestor de contraseñas en la terminal. Toda la seguridad vive en `nucleo`;
//! aquí solo se piden datos, se muestran resultados y se maneja el portapapeles.

mod portapapeles;

use std::io::{self, BufRead, Write};
use std::path::{Path, PathBuf};
use std::process::ExitCode;
use std::time::Duration;

use clap::{Args, Parser, Subcommand};
use nucleo::{Boveda, Entrada, Error, Opciones};
use zeroize::Zeroizing;

use portapapeles::Portapapeles;

#[derive(Parser)]
#[command(name = "boveda", version, about = "Gestor de contraseñas cifrado (Argon2id + AES-256-GCM)")]
struct Cli {
    /// Archivo de la bóveda [por defecto: ~/.boveda/principal.boveda]
    #[arg(short, long, global = true, env = "BOVEDA_ARCHIVO")]
    archivo: Option<PathBuf>,

    #[command(subcommand)]
    orden: Orden,
}

#[derive(Subcommand)]
enum Orden {
    /// Crea una bóveda nueva
    Crear,
    /// Guarda una cuenta nueva (si no escribes contraseña, se genera una)
    Agregar {
        nombre: String,
        #[arg(short, long)]
        usuario: Option<String>,
        #[command(flatten)]
        generador: Generador,
    },
    /// Lista las cuentas; con un texto, solo las que lo contengan
    Listar { filtro: Option<String> },
    /// Muestra una cuenta (la contraseña va oculta, salvo con --mostrar)
    Ver {
        nombre: String,
        #[arg(long)]
        mostrar: bool,
    },
    /// Copia la contraseña al portapapeles y la borra a los pocos segundos
    Copiar {
        nombre: String,
        /// Segundos antes de borrarla del portapapeles
        #[arg(short, long, default_value_t = 20)]
        segundos: u64,
    },
    /// Cambia los datos de una cuenta (Enter deja el valor actual)
    Editar { nombre: String },
    /// Borra una cuenta
    Borrar {
        nombre: String,
        /// No preguntar antes de borrar
        #[arg(short, long)]
        si: bool,
    },
    /// Genera una contraseña al azar (no necesita la bóveda)
    Generar {
        #[command(flatten)]
        generador: Generador,
        /// Copiarla al portapapeles en vez de mostrarla
        #[arg(short, long)]
        copiar: bool,
    },
    /// Cambia la contraseña maestra
    CambiarMaestra,
}

#[derive(Args)]
struct Generador {
    /// Largo de la contraseña generada
    #[arg(short, long, default_value_t = 20)]
    largo: usize,
    #[arg(long)]
    sin_mayusculas: bool,
    #[arg(long)]
    sin_numeros: bool,
    #[arg(long)]
    sin_simbolos: bool,
}

impl Generador {
    fn generar(&self) -> Result<Zeroizing<String>, Error> {
        nucleo::generar(Opciones {
            largo: self.largo,
            mayusculas: !self.sin_mayusculas,
            numeros: !self.sin_numeros,
            simbolos: !self.sin_simbolos,
        })
        .map(Zeroizing::new)
    }
}

type Resultado<T = ()> = Result<T, Box<dyn std::error::Error>>;

fn main() -> ExitCode {
    let cli = Cli::parse();
    match ejecutar(cli) {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("error: {e}");
            ExitCode::FAILURE
        }
    }
}

fn ejecutar(cli: Cli) -> Resultado {
    let ruta = match cli.archivo {
        Some(r) => r,
        None => ruta_por_defecto()?,
    };
    match cli.orden {
        Orden::Crear => crear(&ruta),
        Orden::Agregar { nombre, usuario, generador } => agregar(&ruta, &nombre, usuario, &generador),
        Orden::Listar { filtro } => listar(&ruta, filtro.as_deref()),
        Orden::Ver { nombre, mostrar } => ver(&ruta, &nombre, mostrar),
        Orden::Copiar { nombre, segundos } => {
            let b = abrir(&ruta)?;
            let clave = Zeroizing::new(buscar(&b, &nombre)?.contrasena.clone());
            drop(b); // la llave se borra de la memoria ya, no después de la espera
            copiar_y_esperar(&clave, segundos, &format!("La contraseña de «{}»", nombre.trim()))
        }
        Orden::Editar { nombre } => editar(&ruta, &nombre),
        Orden::Borrar { nombre, si } => borrar(&ruta, &nombre, si),
        Orden::Generar { generador, copiar } => {
            let clave = generador.generar()?;
            if copiar {
                copiar_y_esperar(&clave, 20, "La contraseña generada")
            } else {
                println!("{}", *clave);
                Ok(())
            }
        }
        Orden::CambiarMaestra => {
            let mut b = abrir(&ruta)?;
            let nueva = pedir_nueva_maestra()?;
            b.cambiar_maestra(&nueva)?;
            println!("Contraseña maestra cambiada.");
            Ok(())
        }
    }
}

// ---------- órdenes ----------

fn crear(ruta: &Path) -> Resultado {
    if ruta.exists() {
        return Err(Error::YaExiste.into());
    }
    if let Some(carpeta) = ruta.parent().filter(|c| !c.as_os_str().is_empty()) {
        crear_carpeta_privada(carpeta)?;
    }
    println!("Elige tu contraseña maestra (mínimo 8 caracteres).");
    println!("Si la olvidas, NADIE puede recuperar la bóveda: ni tú ni este programa.");
    let maestra = pedir_nueva_maestra()?;
    Boveda::crear(ruta, &maestra)?;
    println!("Bóveda creada en {}", ruta.display());
    Ok(())
}

fn agregar(ruta: &Path, nombre: &str, usuario: Option<String>, generador: &Generador) -> Resultado {
    let mut b = abrir(ruta)?;
    if b.buscar(nombre).is_some() {
        return Err(Error::NombreRepetido(nombre.trim().to_string()).into());
    }
    let usuario = match usuario {
        Some(u) => u,
        None => leer_linea("Usuario: ")?,
    };
    let clave = pedir_oculta("Contraseña (Enter = generar una): ")?;
    let clave = if clave.is_empty() {
        let g = generador.generar()?;
        println!("Se generó una de {} caracteres.", g.chars().count());
        g
    } else {
        confirmar_oculta(clave)?
    };
    let notas = leer_linea("Notas (opcional): ")?;
    b.agregar(Entrada::nueva(nombre, &usuario, &clave, &notas))?;
    println!("Guardada «{}».", nombre.trim());
    Ok(())
}

fn listar(ruta: &Path, filtro: Option<&str>) -> Resultado {
    let b = abrir(ruta)?;
    let filtro = filtro.map(str::to_lowercase);
    let elegidas: Vec<&Entrada> = b
        .entradas()
        .iter()
        .filter(|e| filtro.as_ref().is_none_or(|f| e.nombre.to_lowercase().contains(f)))
        .collect();
    if elegidas.is_empty() {
        println!("{}", if b.entradas().is_empty() { "La bóveda está vacía." } else { "Ninguna coincide." });
        return Ok(());
    }
    let ancho = elegidas.iter().map(|e| e.nombre.chars().count()).max().unwrap_or(0);
    for e in &elegidas {
        println!("{:ancho$}  {}", e.nombre, e.usuario);
    }
    println!("({} de {})", elegidas.len(), b.entradas().len());
    Ok(())
}

fn ver(ruta: &Path, nombre: &str, mostrar: bool) -> Resultado {
    let b = abrir(ruta)?;
    let e = buscar(&b, nombre)?;
    println!("Nombre:     {}", e.nombre);
    println!("Usuario:    {}", e.usuario);
    if mostrar {
        println!("Contraseña: {}", e.contrasena);
    } else {
        println!("Contraseña: ••••••••  (boveda copiar \"{}\", o --mostrar)", e.nombre);
    }
    if !e.notas.is_empty() {
        println!("Notas:      {}", e.notas);
    }
    println!("Modificada: {} (UTC)", fecha(e.modificada));
    Ok(())
}

fn editar(ruta: &Path, nombre: &str) -> Resultado {
    let mut b = abrir(ruta)?;
    let actual = buscar(&b, nombre)?.clone();
    println!("Enter deja el valor actual.");
    let nuevo_nombre = leer_con_defecto("Nombre", &actual.nombre)?;
    let usuario = leer_con_defecto("Usuario", &actual.usuario)?;
    let clave = pedir_oculta("Contraseña nueva (Enter = no cambiar, g = generar): ")?;
    let clave = match clave.as_str() {
        "" => Zeroizing::new(actual.contrasena.clone()),
        "g" => {
            let g = Generador { largo: 20, sin_mayusculas: false, sin_numeros: false, sin_simbolos: false }
                .generar()?;
            println!("Se generó una de 20 caracteres.");
            g
        }
        _ => confirmar_oculta(clave)?,
    };
    let notas = leer_con_defecto("Notas", &actual.notas)?;
    b.actualizar(&actual.nombre, Entrada::nueva(&nuevo_nombre, &usuario, &clave, &notas))?;
    println!("Actualizada «{}».", nuevo_nombre.trim());
    Ok(())
}

fn borrar(ruta: &Path, nombre: &str, si: bool) -> Resultado {
    let mut b = abrir(ruta)?;
    let nombre = buscar(&b, nombre)?.nombre.clone();
    if !si {
        let r = leer_linea(&format!("¿Borrar «{nombre}»? No se puede deshacer. (s/N): "))?;
        if !matches!(r.trim().to_lowercase().as_str(), "s" | "si" | "sí") {
            println!("No se borró nada.");
            return Ok(());
        }
    }
    b.eliminar(&nombre)?;
    println!("Borrada «{nombre}».");
    Ok(())
}

// ---------- ayudantes ----------

fn ruta_por_defecto() -> Resultado<PathBuf> {
    let casa = std::env::var_os("HOME")
        .or_else(|| std::env::var_os("USERPROFILE"))
        .ok_or("no encontré tu carpeta personal; usa --archivo")?;
    Ok(PathBuf::from(casa).join(".boveda").join("principal.boveda"))
}

/// La carpeta de la bóveda solo la puede abrir su dueño (en Linux y macOS).
fn crear_carpeta_privada(carpeta: &Path) -> io::Result<()> {
    let mut c = std::fs::DirBuilder::new();
    c.recursive(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::DirBuilderExt;
        c.mode(0o700);
    }
    c.create(carpeta)
}

fn abrir(ruta: &Path) -> Resultado<Boveda> {
    if !ruta.exists() {
        return Err(format!("no hay bóveda en {}; créala con «boveda crear»", ruta.display()).into());
    }
    let maestra = pedir_oculta("Contraseña maestra: ")?;
    Ok(Boveda::abrir(ruta, &maestra)?)
}

fn buscar<'a>(b: &'a Boveda, nombre: &str) -> Resultado<&'a Entrada> {
    b.buscar(nombre).ok_or_else(|| Error::NoEncontrada(nombre.trim().to_string()).into())
}

fn pedir_nueva_maestra() -> Resultado<Zeroizing<String>> {
    let m = pedir_oculta("Contraseña maestra nueva: ")?;
    if m.chars().count() < 8 {
        return Err(Error::MaestraCorta.into());
    }
    confirmar_oculta(m)
}

fn confirmar_oculta(primera: Zeroizing<String>) -> Resultado<Zeroizing<String>> {
    let otra = pedir_oculta("Repítela: ")?;
    if *otra != *primera {
        return Err("las dos contraseñas no coinciden".into());
    }
    Ok(primera)
}

/// Pide un texto sin mostrarlo en pantalla.
fn pedir_oculta(mensaje: &str) -> io::Result<Zeroizing<String>> {
    rpassword::prompt_password(mensaje).map(Zeroizing::new)
}

fn leer_linea(mensaje: &str) -> io::Result<String> {
    print!("{mensaje}");
    io::stdout().flush()?;
    let mut linea = String::new();
    if io::stdin().lock().read_line(&mut linea)? == 0 {
        return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "se cortó la entrada"));
    }
    Ok(linea.trim_end_matches(['\r', '\n']).to_string())
}

fn leer_con_defecto(campo: &str, actual: &str) -> io::Result<String> {
    let r = leer_linea(&format!("{campo} [{actual}]: "))?;
    Ok(if r.is_empty() { actual.to_string() } else { r })
}

fn copiar_y_esperar(texto: &str, segundos: u64, que: &str) -> Resultado {
    let mut p = Portapapeles::nuevo()?;
    p.poner(texto)?;
    println!("{que} está en el portapapeles. Se borrará en {segundos} s…");
    std::thread::sleep(Duration::from_secs(segundos));
    p.limpiar();
    println!("Portapapeles borrado.");
    Ok(())
}

/// Segundos desde 1970 → "AAAA-MM-DD" (UTC), sin dependencias extra.
/// Algoritmo `civil_from_days` de Howard Hinnant.
fn fecha(segundos: u64) -> String {
    let z = (segundos / 86_400) as i64 + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!("{y:04}-{m:02}-{d:02}")
}

#[cfg(test)]
mod pruebas {
    use super::fecha;

    #[test]
    fn fechas() {
        assert_eq!(fecha(0), "1970-01-01");
        assert_eq!(fecha(951_782_400), "2000-02-29");
        assert_eq!(fecha(951_868_800), "2000-03-01");
        assert_eq!(fecha(1_797_465_600), "2026-12-17");
    }
}
