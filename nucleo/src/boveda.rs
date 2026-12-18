//! La bóveda: un solo archivo cifrado con todas las entradas.
//!
//! Formato del archivo (versión 1):
//!
//! ```text
//! "BOVEDA" (6) | versión (1) | memoria (4) | iteraciones (4) | paralelismo (4) | sal (16) | nonce (12) | contenido cifrado
//! └──────────────────────────── cabecera: no va cifrada, pero AES-GCM la protege ──────────────────────┘
//! ```
//!
//! Todo el contenido (nombres de sitios, usuarios, contraseñas y notas) va cifrado junto.
//! Así, quien tenga el archivo no puede ver ni siquiera qué sitios hay ni cuántos.

use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use crate::Error;
use crate::cifrado::{self, Costo, LARGO_NONCE, LARGO_SAL, Llave};

const MAGIA: &[u8; 6] = b"BOVEDA";
const VERSION: u8 = 1;
const LARGO_CABECERA: usize = 6 + 1 + 4 * 3 + LARGO_SAL + LARGO_NONCE;

/// Una cuenta guardada. Sus textos se borran de la memoria al soltarla.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Zeroize, ZeroizeOnDrop)]
pub struct Entrada {
    pub nombre: String,
    pub usuario: String,
    pub contrasena: String,
    pub notas: String,
    /// Juegos, Banco, Redes... Vacía = sin categoría.
    #[serde(default)]
    pub categoria: String,
    /// Segundos desde 1970 (UTC).
    pub modificada: u64,
    /// Apps y páginas donde se usa (para el autocompletar): «app:com.instagram.android» o
    /// «web:instagram.com». Va cifrado con todo lo demás.
    #[serde(default)]
    pub apps: Vec<String>,
}

impl Entrada {
    pub fn nueva(nombre: &str, usuario: &str, contrasena: &str, notas: &str, categoria: &str) -> Entrada {
        Entrada {
            nombre: nombre.trim().to_string(),
            usuario: usuario.to_string(),
            contrasena: contrasena.to_string(),
            notas: notas.to_string(),
            categoria: categoria.trim().to_string(),
            modificada: ahora(),
            apps: Vec::new(),
        }
    }
}

fn ahora() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

/// Una bóveda abierta: la llave está en memoria hasta que se suelta (y ahí se borra).
pub struct Boveda {
    ruta: PathBuf,
    costo: Costo,
    sal: [u8; LARGO_SAL],
    llave: Llave,
    entradas: Vec<Entrada>,
}

impl Boveda {
    /// Crea una bóveda nueva y vacía. No pisa un archivo que ya exista.
    pub fn crear(ruta: impl AsRef<Path>, maestra: &str) -> Result<Boveda, Error> {
        Self::crear_con_costo(ruta, maestra, Costo::NORMAL)
    }

    pub(crate) fn crear_con_costo(
        ruta: impl AsRef<Path>,
        maestra: &str,
        costo: Costo,
    ) -> Result<Boveda, Error> {
        let ruta = ruta.as_ref().to_path_buf();
        if ruta.exists() {
            return Err(Error::YaExiste);
        }
        if maestra.chars().count() < 8 {
            return Err(Error::MaestraCorta);
        }
        let sal = cifrado::azar::<LARGO_SAL>()?;
        let llave = cifrado::derivar_llave(maestra, &sal, costo)?;
        let b = Boveda { ruta, costo, sal, llave, entradas: Vec::new() };
        b.guardar()?;
        Ok(b)
    }

    /// Abre una bóveda con la contraseña maestra.
    pub fn abrir(ruta: impl AsRef<Path>, maestra: &str) -> Result<Boveda, Error> {
        let ruta = ruta.as_ref().to_path_buf();
        let datos = fs::read(&ruta).map_err(|e| match e.kind() {
            std::io::ErrorKind::NotFound => Error::NoExiste,
            _ => Error::Archivo(e),
        })?;
        if datos.len() < LARGO_CABECERA || &datos[..6] != MAGIA {
            return Err(Error::FormatoInvalido);
        }
        if datos[6] != VERSION {
            return Err(Error::VersionDesconocida(datos[6]));
        }
        let u32_en = |i: usize| u32::from_le_bytes(datos[i..i + 4].try_into().unwrap());
        let costo = Costo { memoria_kib: u32_en(7), iteraciones: u32_en(11), paralelismo: u32_en(15) };
        let sal: [u8; LARGO_SAL] = datos[19..35].try_into().unwrap();
        let nonce: [u8; LARGO_NONCE] = datos[35..47].try_into().unwrap();
        let (cabecera, cifrado) = datos.split_at(LARGO_CABECERA);

        let llave = cifrado::derivar_llave(maestra, &sal, costo)?;
        let texto = cifrado::descifrar(&llave, &nonce, cifrado, cabecera)?;
        let entradas: Vec<Entrada> =
            serde_json::from_slice(&texto).map_err(|_| Error::FormatoInvalido)?;
        Ok(Boveda { ruta, costo, sal, llave, entradas })
    }

    /// Guarda en el disco. Cada guardado usa un nonce nuevo al azar (AES-GCM nunca debe
    /// repetir un nonce con la misma llave).
    pub fn guardar(&self) -> Result<(), Error> {
        let nonce = cifrado::azar::<LARGO_NONCE>()?;
        let mut cabecera = Vec::with_capacity(LARGO_CABECERA);
        cabecera.extend_from_slice(MAGIA);
        cabecera.push(VERSION);
        cabecera.extend_from_slice(&self.costo.memoria_kib.to_le_bytes());
        cabecera.extend_from_slice(&self.costo.iteraciones.to_le_bytes());
        cabecera.extend_from_slice(&self.costo.paralelismo.to_le_bytes());
        cabecera.extend_from_slice(&self.sal);
        cabecera.extend_from_slice(&nonce);

        let texto = Zeroizing::new(serde_json::to_vec(&self.entradas).map_err(|_| Error::Cifrado)?);
        let cifrado = cifrado::cifrar(&self.llave, &nonce, &texto, &cabecera)?;
        escribir_seguro(&self.ruta, &[&cabecera, &cifrado])
    }

    pub fn entradas(&self) -> &[Entrada] {
        &self.entradas
    }

    /// Las categorías en uso, sin repetir y en orden alfabético.
    pub fn categorias(&self) -> Vec<String> {
        let mut c: Vec<String> = Vec::new();
        for e in &self.entradas {
            if !e.categoria.is_empty() && !c.iter().any(|x| x.to_lowercase() == e.categoria.to_lowercase()) {
                c.push(e.categoria.clone());
            }
        }
        c.sort_by_key(|x| x.to_lowercase());
        c
    }

    /// Dónde está el archivo. Para un respaldo basta copiarlo tal cual: va cifrado y
    /// la copia se abre con la misma contraseña maestra.
    pub fn ruta(&self) -> &Path {
        &self.ruta
    }

    /// Busca por nombre exacto, sin importar mayúsculas.
    pub fn buscar(&self, nombre: &str) -> Option<&Entrada> {
        let n = nombre.trim().to_lowercase();
        self.entradas.iter().find(|e| e.nombre.to_lowercase() == n)
    }

    /// Agrega una entrada nueva y guarda.
    pub fn agregar(&mut self, entrada: Entrada) -> Result<(), Error> {
        if entrada.nombre.is_empty() {
            return Err(Error::NombreVacio);
        }
        if self.buscar(&entrada.nombre).is_some() {
            return Err(Error::NombreRepetido(entrada.nombre.clone()));
        }
        self.entradas.push(entrada);
        self.entradas.sort_by_key(|e| e.nombre.to_lowercase());
        self.guardar()
    }

    /// Reemplaza la entrada con ese nombre y guarda.
    pub fn actualizar(&mut self, nombre: &str, mut nueva: Entrada) -> Result<(), Error> {
        if nueva.nombre.is_empty() {
            return Err(Error::NombreVacio);
        }
        let n = nombre.trim().to_lowercase();
        let i = self
            .entradas
            .iter()
            .position(|e| e.nombre.to_lowercase() == n)
            .ok_or_else(|| Error::NoEncontrada(nombre.to_string()))?;
        // Si le cambia el nombre, que no choque con otra entrada.
        let nuevo = nueva.nombre.to_lowercase();
        if self.entradas.iter().enumerate().any(|(j, e)| j != i && e.nombre.to_lowercase() == nuevo) {
            return Err(Error::NombreRepetido(nueva.nombre.clone()));
        }
        nueva.modificada = ahora();
        // Editar la cuenta no le quita las apps donde ya se usa.
        if nueva.apps.is_empty() {
            nueva.apps = self.entradas[i].apps.clone();
        }
        self.entradas[i] = nueva;
        self.entradas.sort_by_key(|e| e.nombre.to_lowercase());
        self.guardar()
    }

    /// Recuerda que la cuenta se usa en esa app o página (autocompletar) y guarda.
    pub fn asociar(&mut self, nombre: &str, app: &str) -> Result<(), Error> {
        let n = nombre.trim().to_lowercase();
        let e = self
            .entradas
            .iter_mut()
            .find(|e| e.nombre.to_lowercase() == n)
            .ok_or_else(|| Error::NoEncontrada(nombre.to_string()))?;
        if e.apps.iter().any(|a| a == app) {
            return Ok(());
        }
        e.apps.push(app.to_string());
        self.guardar()
    }

    /// Borra la entrada con ese nombre y guarda.
    pub fn eliminar(&mut self, nombre: &str) -> Result<(), Error> {
        let n = nombre.trim().to_lowercase();
        let antes = self.entradas.len();
        self.entradas.retain(|e| e.nombre.to_lowercase() != n);
        if self.entradas.len() == antes {
            return Err(Error::NoEncontrada(nombre.to_string()));
        }
        self.guardar()
    }

    /// Cambia la contraseña maestra: sal nueva, llave nueva, y se vuelve a cifrar todo.
    pub fn cambiar_maestra(&mut self, nueva: &str) -> Result<(), Error> {
        if nueva.chars().count() < 8 {
            return Err(Error::MaestraCorta);
        }
        let sal = cifrado::azar::<LARGO_SAL>()?;
        self.llave = cifrado::derivar_llave(nueva, &sal, self.costo)?;
        self.sal = sal;
        self.guardar()
    }
}

/// Escribe primero en un archivo temporal y después lo renombra encima del original.
/// Si se corta la luz a la mitad, queda la bóveda vieja entera, nunca una a medias.
fn escribir_seguro(ruta: &Path, partes: &[&[u8]]) -> Result<(), Error> {
    let mut tmp = ruta.as_os_str().to_owned();
    tmp.push(".tmp");
    let tmp = PathBuf::from(tmp);
    {
        let mut opciones = fs::OpenOptions::new();
        opciones.write(true).create(true).truncate(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            opciones.mode(0o600); // solo el dueño puede leerlo
        }
        let mut f = opciones.open(&tmp).map_err(Error::Archivo)?;
        for p in partes {
            f.write_all(p).map_err(Error::Archivo)?;
        }
        f.sync_all().map_err(Error::Archivo)?;
    }
    fs::rename(&tmp, ruta).map_err(Error::Archivo)
}

#[cfg(test)]
mod pruebas {
    use super::*;

    fn ruta_prueba(nombre: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("boveda-pruebas-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let r = dir.join(nombre);
        let _ = fs::remove_file(&r);
        r
    }

    #[test]
    fn asociar_se_guarda_y_editar_no_lo_borra() {
        let r = ruta_prueba("apps.boveda");
        let mut b = Boveda::crear_con_costo(&r, "maestra123", Costo::PRUEBAS).unwrap();
        b.agregar(Entrada::nueva("Instagram", "yo", "clave1", "", "")).unwrap();
        b.asociar("instagram", "app:com.instagram.android").unwrap();
        b.asociar("Instagram", "app:com.instagram.android").unwrap(); // no se repite
        b.actualizar("Instagram", Entrada::nueva("Instagram", "yo", "clave2", "", "Redes")).unwrap();
        drop(b);
        let b = Boveda::abrir(&r, "maestra123").unwrap();
        let e = b.buscar("Instagram").unwrap();
        assert_eq!(e.apps, ["app:com.instagram.android"]);
        assert_eq!(e.contrasena, "clave2");
    }

    #[test]
    fn crear_agregar_y_volver_a_abrir() {
        let r = ruta_prueba("a.boveda");
        let mut b = Boveda::crear_con_costo(&r, "maestra123", Costo::PRUEBAS).unwrap();
        b.agregar(Entrada::nueva("Gmail", "yo@correo.com", "secreta", "", "")).unwrap();
        drop(b);
        let b = Boveda::abrir(&r, "maestra123").unwrap();
        assert_eq!(b.buscar("gmail").unwrap().contrasena, "secreta");
    }

    #[test]
    fn el_archivo_no_muestra_nada() {
        let r = ruta_prueba("b.boveda");
        let mut b = Boveda::crear_con_costo(&r, "maestra123", Costo::PRUEBAS).unwrap();
        b.agregar(Entrada::nueva("Gmail", "yo@correo.com", "secreta", "", "")).unwrap();
        let datos = fs::read(&r).unwrap();
        let texto = String::from_utf8_lossy(&datos);
        assert!(!texto.contains("Gmail") && !texto.contains("secreta") && !texto.contains("correo"));
    }

    #[test]
    fn maestra_incorrecta() {
        let r = ruta_prueba("c.boveda");
        Boveda::crear_con_costo(&r, "maestra123", Costo::PRUEBAS).unwrap();
        assert!(matches!(Boveda::abrir(&r, "maestra124"), Err(Error::ContrasenaIncorrecta)));
    }

    #[test]
    fn archivo_alterado() {
        let r = ruta_prueba("d.boveda");
        Boveda::crear_con_costo(&r, "maestra123", Costo::PRUEBAS).unwrap();
        let mut datos = fs::read(&r).unwrap();
        let ultimo = datos.len() - 1;
        datos[ultimo] ^= 1;
        fs::write(&r, &datos).unwrap();
        assert!(Boveda::abrir(&r, "maestra123").is_err());
    }

    #[test]
    fn no_pisa_una_boveda_existente() {
        let r = ruta_prueba("e.boveda");
        Boveda::crear_con_costo(&r, "maestra123", Costo::PRUEBAS).unwrap();
        assert!(matches!(Boveda::crear_con_costo(&r, "otra12345", Costo::PRUEBAS), Err(Error::YaExiste)));
    }

    #[test]
    fn nombres_repetidos_actualizar_y_eliminar() {
        let r = ruta_prueba("f.boveda");
        let mut b = Boveda::crear_con_costo(&r, "maestra123", Costo::PRUEBAS).unwrap();
        b.agregar(Entrada::nueva("Banco", "u", "1", "", "")).unwrap();
        assert!(b.agregar(Entrada::nueva("banco", "u", "2", "", "")).is_err());
        b.actualizar("BANCO", Entrada::nueva("Banco", "u", "nueva", "", "")).unwrap();
        assert_eq!(b.buscar("banco").unwrap().contrasena, "nueva");
        b.eliminar("banco").unwrap();
        assert!(b.buscar("banco").is_none());
        assert!(b.eliminar("banco").is_err());
    }

    #[test]
    fn renombrar_sin_chocar() {
        let r = ruta_prueba("i.boveda");
        let mut b = Boveda::crear_con_costo(&r, "maestra123", Costo::PRUEBAS).unwrap();
        b.agregar(Entrada::nueva("Banco", "u", "1", "", "")).unwrap();
        b.agregar(Entrada::nueva("Correo", "u", "2", "", "")).unwrap();
        assert!(matches!(
            b.actualizar("correo", Entrada::nueva("BANCO", "u", "2", "", "")),
            Err(Error::NombreRepetido(_))
        ));
        assert!(matches!(b.actualizar("correo", Entrada::nueva(" ", "u", "2", "", "")), Err(Error::NombreVacio)));
        // Cambiar solo mayúsculas de su propio nombre sí se puede.
        b.actualizar("correo", Entrada::nueva("CORREO", "u", "2", "", "")).unwrap();
        assert_eq!(b.entradas().len(), 2);
    }

    #[test]
    fn cambiar_maestra() {
        let r = ruta_prueba("g.boveda");
        let mut b = Boveda::crear_con_costo(&r, "maestra123", Costo::PRUEBAS).unwrap();
        b.agregar(Entrada::nueva("X", "u", "p", "", "")).unwrap();
        b.cambiar_maestra("nueva-maestra").unwrap();
        assert!(Boveda::abrir(&r, "maestra123").is_err());
        assert_eq!(Boveda::abrir(&r, "nueva-maestra").unwrap().entradas().len(), 1);
    }

    #[test]
    fn categorias() {
        let r = ruta_prueba("j.boveda");
        let mut b = Boveda::crear_con_costo(&r, "maestra123", Costo::PRUEBAS).unwrap();
        b.agregar(Entrada::nueva("LoL", "u", "1", "", "Juegos")).unwrap();
        b.agregar(Entrada::nueva("Banco", "u", "1234", "", " Banco ")).unwrap();
        b.agregar(Entrada::nueva("Steam", "u", "1", "", "juegos")).unwrap();
        b.agregar(Entrada::nueva("Otra", "u", "1", "", "")).unwrap();
        assert_eq!(b.categorias(), vec!["Banco", "Juegos"]);
        drop(b);
        let b = Boveda::abrir(&r, "maestra123").unwrap();
        assert_eq!(b.buscar("lol").unwrap().categoria, "Juegos");
    }

    #[test]
    fn abre_bovedas_sin_categoria() {
        // Las entradas guardadas antes de existir la categoría siguen abriendo.
        let e: Entrada = serde_json::from_str(
            r#"{"nombre":"X","usuario":"u","contrasena":"p","notas":"","modificada":0}"#,
        )
        .unwrap();
        assert_eq!(e.categoria, "");
    }

    #[test]
    fn maestra_corta() {
        let r = ruta_prueba("h.boveda");
        assert!(matches!(Boveda::crear_con_costo(&r, "corta", Costo::PRUEBAS), Err(Error::MaestraCorta)));
    }
}
