//! Núcleo del gestor de contraseñas: cifrado, formato del archivo, generador, importación
//! de notas, revisión de contraseñas débiles y sugerencias para el autocompletar.
//! No tiene pantallas: la app de Android lo usa a través del puente de `android/`.

pub mod autocompletar;
pub mod boveda;
pub mod cifrado;
pub mod fuerza;
pub mod generador;
pub mod importar;

pub use boveda::{Boveda, Entrada};
pub use generador::{Opciones, generar};

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("contraseña maestra incorrecta o archivo dañado")]
    ContrasenaIncorrecta,
    #[error("el archivo no es una bóveda válida")]
    FormatoInvalido,
    #[error("versión de bóveda desconocida ({0}); actualiza el programa")]
    VersionDesconocida(u8),
    #[error("no existe la bóveda; créala primero")]
    NoExiste,
    #[error("ya existe una bóveda en esa ruta")]
    YaExiste,
    #[error("la contraseña maestra debe tener al menos 8 caracteres")]
    MaestraCorta,
    #[error("el nombre no puede estar vacío")]
    NombreVacio,
    #[error("ya hay una entrada llamada «{0}»")]
    NombreRepetido(String),
    #[error("no hay ninguna entrada llamada «{0}»")]
    NoEncontrada(String),
    #[error("el largo debe estar entre 4 y 256")]
    LargoInvalido,
    #[error("elige al menos un tipo de carácter")]
    SinCaracteres,
    #[error("no se pudo cifrar")]
    Cifrado,
    #[error("el sistema no entregó números al azar")]
    Azar,
    #[error("error de archivo: {0}")]
    Archivo(#[from] std::io::Error),
}
