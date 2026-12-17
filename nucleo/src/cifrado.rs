//! Cifrado de la bóveda.
//!
//! 1. La contraseña maestra se convierte en una llave de 256 bits con **Argon2id**.
//!    Argon2id es lento y gasta mucha memoria a propósito: probar millones de contraseñas
//!    (fuerza bruta) cuesta muchísimo, incluso con tarjetas gráficas.
//! 2. Con esa llave se cifra el contenido con **AES-256-GCM**, que además de ocultarlo
//!    detecta si alguien cambió un solo bit del archivo (autenticación).

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Key, Nonce};
use argon2::{Algorithm, Argon2, Params, Version};
use zeroize::Zeroizing;

use crate::Error;

pub const LARGO_SAL: usize = 16;
pub const LARGO_NONCE: usize = 12;

/// Cuánto le cuesta a Argon2id cada intento. Se guardan en el archivo para poder subirlos
/// en el futuro sin romper las bóvedas viejas.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Costo {
    /// Memoria en KiB.
    pub memoria_kib: u32,
    /// Pasadas sobre esa memoria.
    pub iteraciones: u32,
    /// Hilos en paralelo.
    pub paralelismo: u32,
}

impl Costo {
    /// 64 MiB, 3 pasadas, 4 hilos: lo mismo que usa Bitwarden por defecto para Argon2id.
    /// Tarda menos de un segundo al abrir la bóveda, pero hace muy cara la fuerza bruta.
    pub const NORMAL: Costo = Costo { memoria_kib: 64 * 1024, iteraciones: 3, paralelismo: 4 };

    /// Solo para las pruebas automáticas: rápido e inseguro.
    #[cfg(test)]
    pub const PRUEBAS: Costo = Costo { memoria_kib: 8, iteraciones: 1, paralelismo: 1 };
}

/// Llave de 32 bytes que se borra de la memoria (se llena de ceros) al dejar de usarse.
pub type Llave = Zeroizing<[u8; 32]>;

/// Convierte la contraseña maestra en la llave, con la sal de la bóveda.
pub fn derivar_llave(maestra: &str, sal: &[u8; LARGO_SAL], costo: Costo) -> Result<Llave, Error> {
    let params = Params::new(costo.memoria_kib, costo.iteraciones, costo.paralelismo, Some(32))
        .map_err(|_| Error::FormatoInvalido)?;
    let mut llave = Zeroizing::new([0u8; 32]);
    Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
        .hash_password_into(maestra.as_bytes(), sal, llave.as_mut())
        .map_err(|_| Error::FormatoInvalido)?;
    Ok(llave)
}

/// Cifra `texto`. `datos_extra` (la cabecera del archivo) no se cifra pero queda protegida:
/// si alguien la cambia, `descifrar` falla.
pub fn cifrar(
    llave: &Llave,
    nonce: &[u8; LARGO_NONCE],
    texto: &[u8],
    datos_extra: &[u8],
) -> Result<Vec<u8>, Error> {
    let cifrador = Aes256Gcm::new(&Key::<Aes256Gcm>::from(**llave));
    cifrador
        .encrypt(&Nonce::from(*nonce), Payload { msg: texto, aad: datos_extra })
        .map_err(|_| Error::Cifrado)
}

/// Descifra. Falla igual si la contraseña es incorrecta o si el archivo fue modificado:
/// AES-GCM no puede (ni debe) distinguir los dos casos.
pub fn descifrar(
    llave: &Llave,
    nonce: &[u8; LARGO_NONCE],
    cifrado: &[u8],
    datos_extra: &[u8],
) -> Result<Zeroizing<Vec<u8>>, Error> {
    let cifrador = Aes256Gcm::new(&Key::<Aes256Gcm>::from(**llave));
    cifrador
        .decrypt(&Nonce::from(*nonce), Payload { msg: cifrado, aad: datos_extra })
        .map(Zeroizing::new)
        .map_err(|_| Error::ContrasenaIncorrecta)
}

/// Bytes al azar del sistema operativo (la fuente segura para criptografía).
pub fn azar<const N: usize>() -> Result<[u8; N], Error> {
    let mut b = [0u8; N];
    getrandom::fill(&mut b).map_err(|_| Error::Azar)?;
    Ok(b)
}

#[cfg(test)]
mod pruebas {
    use super::*;

    #[test]
    fn cifra_y_descifra() {
        let sal = [1u8; LARGO_SAL];
        let llave = derivar_llave("maestra", &sal, Costo::PRUEBAS).unwrap();
        let nonce = [2u8; LARGO_NONCE];
        let c = cifrar(&llave, &nonce, b"hola", b"cabecera").unwrap();
        assert_ne!(&c[..4], b"hola");
        assert_eq!(&*descifrar(&llave, &nonce, &c, b"cabecera").unwrap(), b"hola");
    }

    #[test]
    fn otra_contrasena_no_descifra() {
        let sal = [1u8; LARGO_SAL];
        let buena = derivar_llave("maestra", &sal, Costo::PRUEBAS).unwrap();
        let mala = derivar_llave("maestrA", &sal, Costo::PRUEBAS).unwrap();
        let nonce = [2u8; LARGO_NONCE];
        let c = cifrar(&buena, &nonce, b"hola", b"").unwrap();
        assert!(matches!(descifrar(&mala, &nonce, &c, b""), Err(Error::ContrasenaIncorrecta)));
    }

    #[test]
    fn detecta_cambios_en_cabecera_y_contenido() {
        let llave = derivar_llave("m", &[0u8; LARGO_SAL], Costo::PRUEBAS).unwrap();
        let nonce = [0u8; LARGO_NONCE];
        let mut c = cifrar(&llave, &nonce, b"hola", b"cab").unwrap();
        assert!(descifrar(&llave, &nonce, &c, b"caB").is_err());
        c[0] ^= 1;
        assert!(descifrar(&llave, &nonce, &c, b"cab").is_err());
    }
}
