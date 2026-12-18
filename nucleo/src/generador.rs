//! Generador de contraseñas al azar.

use crate::Error;
use crate::cifrado::azar;

const MINUSCULAS: &[u8] = b"abcdefghijklmnopqrstuvwxyz";
const MAYUSCULAS: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ";
const NUMEROS: &[u8] = b"0123456789";
const SIMBOLOS: &[u8] = b"!@#$%^&*()-_=+[]{};:,.?/";

#[derive(Debug, Clone, Copy)]
pub struct Opciones {
    pub largo: usize,
    pub minusculas: bool,
    pub mayusculas: bool,
    pub numeros: bool,
    pub simbolos: bool,
}

impl Opciones {
    /// Solo números, como el PIN de una tarjeta.
    pub fn pin(largo: usize) -> Opciones {
        Opciones { largo, minusculas: false, mayusculas: false, numeros: true, simbolos: false }
    }
}

impl Default for Opciones {
    fn default() -> Self {
        Opciones { largo: 20, minusculas: true, mayusculas: true, numeros: true, simbolos: true }
    }
}

/// Número al azar entre 0 y `n - 1`, sin sesgo.
///
/// Con `byte % n` algunos caracteres saldrían más seguido que otros (256 no se divide
/// exacto entre, por ejemplo, 26). Por eso se descartan los bytes del "sobrante" y se
/// vuelve a sacar otro (muestreo por rechazo).
fn indice(n: usize) -> Result<usize, Error> {
    debug_assert!(n > 0 && n <= 256);
    let limite = 256 - (256 % n);
    loop {
        let [b] = azar::<1>()?;
        if (b as usize) < limite {
            return Ok(b as usize % n);
        }
    }
}

/// Genera una contraseña con al menos un carácter de cada grupo elegido.
pub fn generar(op: Opciones) -> Result<String, Error> {
    let mut grupos: Vec<&[u8]> = Vec::new();
    if op.minusculas {
        grupos.push(MINUSCULAS);
    }
    if op.mayusculas {
        grupos.push(MAYUSCULAS);
    }
    if op.numeros {
        grupos.push(NUMEROS);
    }
    if op.simbolos {
        grupos.push(SIMBOLOS);
    }
    if grupos.is_empty() {
        return Err(Error::SinCaracteres);
    }
    if op.largo < grupos.len().max(4) || op.largo > 256 {
        return Err(Error::LargoInvalido);
    }
    let todos: Vec<u8> = grupos.concat();

    // Uno de cada grupo, y el resto de cualquiera.
    let mut c: Vec<u8> = Vec::with_capacity(op.largo);
    for g in &grupos {
        c.push(g[indice(g.len())?]);
    }
    while c.len() < op.largo {
        c.push(todos[indice(todos.len())?]);
    }
    // Mezcla (Fisher-Yates) para que los obligatorios no queden siempre al principio.
    for i in (1..c.len()).rev() {
        let j = indice(i + 1)?;
        c.swap(i, j);
    }
    Ok(String::from_utf8(c).expect("solo caracteres ASCII"))
}

#[cfg(test)]
mod pruebas {
    use super::*;

    #[test]
    fn largo_y_grupos() {
        for _ in 0..200 {
            let p = generar(Opciones::default()).unwrap();
            assert_eq!(p.len(), 20);
            assert!(p.bytes().any(|b| MINUSCULAS.contains(&b)));
            assert!(p.bytes().any(|b| MAYUSCULAS.contains(&b)));
            assert!(p.bytes().any(|b| NUMEROS.contains(&b)));
            assert!(p.bytes().any(|b| SIMBOLOS.contains(&b)));
        }
    }

    #[test]
    fn sin_simbolos() {
        let op = Opciones { simbolos: false, ..Default::default() };
        let p = generar(op).unwrap();
        assert!(p.bytes().all(|b| b.is_ascii_alphanumeric()));
    }

    #[test]
    fn no_se_repiten() {
        assert_ne!(generar(Opciones::default()).unwrap(), generar(Opciones::default()).unwrap());
    }

    #[test]
    fn largo_imposible() {
        assert!(generar(Opciones { largo: 3, ..Default::default() }).is_err());
        assert!(generar(Opciones { largo: 257, ..Default::default() }).is_err());
    }

    #[test]
    fn pin() {
        for _ in 0..100 {
            let p = generar(Opciones::pin(4)).unwrap();
            assert_eq!(p.len(), 4);
            assert!(p.bytes().all(|b| b.is_ascii_digit()));
        }
    }

    #[test]
    fn sin_ningun_grupo() {
        let op = Opciones { minusculas: false, mayusculas: false, numeros: false, simbolos: false, largo: 10 };
        assert!(matches!(generar(op), Err(Error::SinCaracteres)));
    }
}
