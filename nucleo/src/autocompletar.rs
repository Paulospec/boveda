//! Qué cuentas sugerir cuando otra app (o una página en el navegador) pide rellenar el
//! usuario y la contraseña.
//!
//! La app se identifica con una «clave»: `app:com.instagram.android` para apps, o
//! `web:instagram.com` para páginas. Primero van las cuentas que ya usaste ahí (asociadas),
//! después las que se parecen por el nombre («Instagram» ↔ `com.instagram.android`) y al
//! final todas las demás, por si la cuenta tiene otro nombre.

use serde::Serialize;

use crate::Entrada;

#[derive(Debug, Serialize, PartialEq, Eq)]
pub struct Sugerencia {
    pub nombre: String,
    pub usuario: String,
    /// Ya se usó en esta app o página.
    pub asociada: bool,
    /// El nombre de la cuenta aparece en la clave de la app.
    pub parecida: bool,
}

/// Arma la clave de una app o página. Para páginas se quitan `www.` y `m.`.
pub fn clave(paquete: &str, dominio: Option<&str>) -> String {
    match dominio.map(str::trim).filter(|d| !d.is_empty()) {
        Some(d) => {
            let d = d.to_lowercase();
            let d = d.strip_prefix("www.").or_else(|| d.strip_prefix("m.")).unwrap_or(&d).to_string();
            format!("web:{d}")
        }
        None => format!("app:{}", paquete.trim().to_lowercase()),
    }
}

/// Todas las cuentas, ordenadas para la app con esa clave.
pub fn sugerencias(entradas: &[Entrada], clave: &str) -> Vec<Sugerencia> {
    let clave_min = clave.to_lowercase();
    let mut v: Vec<Sugerencia> = entradas
        .iter()
        .map(|e| Sugerencia {
            nombre: e.nombre.clone(),
            usuario: e.usuario.clone(),
            asociada: e.apps.iter().any(|a| a.eq_ignore_ascii_case(clave)),
            parecida: se_parece(&e.nombre, &clave_min),
        })
        .collect();
    // Orden: asociadas, parecidas, resto; dentro de cada grupo, por nombre.
    v.sort_by_key(|s| (!s.asociada, !s.parecida, s.nombre.to_lowercase()));
    v
}

/// ¿Alguna palabra del nombre (de 3 letras o más) está en la clave? «Banco Unión» no se
/// parece a todo lo que diga «banco», pero «Instagram» sí a `com.instagram.android`.
fn se_parece(nombre: &str, clave_min: &str) -> bool {
    let palabras: Vec<String> = sin_tildes(&nombre.to_lowercase())
        .split(|c: char| !c.is_alphanumeric())
        .filter(|p| p.chars().count() >= 3)
        .map(String::from)
        .collect();
    let comunes = ["app", "com", "web", "pin", "cuenta", "banco", "correo"];
    palabras.iter().any(|p| !comunes.contains(&p.as_str()) && clave_min.contains(p.as_str()))
}

/// «Unión» → «union», para comparar con nombres de paquetes, que no llevan tildes.
fn sin_tildes(s: &str) -> String {
    s.chars()
        .map(|c| match c {
            'á' | 'à' | 'ä' => 'a',
            'é' | 'è' | 'ë' => 'e',
            'í' | 'ì' | 'ï' => 'i',
            'ó' | 'ò' | 'ö' => 'o',
            'ú' | 'ù' | 'ü' => 'u',
            'ñ' => 'n',
            otro => otro,
        })
        .collect()
}

#[cfg(test)]
mod pruebas {
    use super::*;

    fn cuenta(nombre: &str, apps: &[&str]) -> Entrada {
        let mut e = Entrada::nueva(nombre, "yo", "clave", "", "");
        e.apps = apps.iter().map(|a| a.to_string()).collect();
        e
    }

    #[test]
    fn claves_de_apps_y_paginas() {
        assert_eq!(clave("com.instagram.android", None), "app:com.instagram.android");
        assert_eq!(clave("com.android.chrome", Some("www.Steampowered.com")), "web:steampowered.com");
        assert_eq!(clave("com.android.chrome", Some("m.facebook.com")), "web:facebook.com");
        assert_eq!(clave("com.android.chrome", Some("  ")), "app:com.android.chrome");
    }

    #[test]
    fn primero_asociadas_luego_parecidas_luego_el_resto() {
        let cuentas = [
            cuenta("Banco Unión", &[]),
            cuenta("Mi correo", &["app:com.instagram.android"]),
            cuenta("Instagram", &[]),
            cuenta("Steam", &[]),
        ];
        let s = sugerencias(&cuentas, "app:com.instagram.android");
        let nombres: Vec<&str> = s.iter().map(|x| x.nombre.as_str()).collect();
        assert_eq!(nombres, ["Mi correo", "Instagram", "Banco Unión", "Steam"]);
        assert!(s[0].asociada && !s[0].parecida);
        assert!(s[1].parecida && !s[1].asociada);
    }

    #[test]
    fn palabras_comunes_no_cuentan_como_parecido() {
        let cuentas = [cuenta("Banco Unión", &[])];
        assert!(!sugerencias(&cuentas, "app:com.banco.otro")[0].parecida);
        assert!(sugerencias(&cuentas, "app:bo.com.union.movil")[0].parecida);
    }
}
