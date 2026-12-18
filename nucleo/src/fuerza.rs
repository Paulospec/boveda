//! Revisa si una contraseña es débil y dice por qué, en palabras simples.
//!
//! Se hace aquí, en Rust, para que las contraseñas no tengan que pasar a la app de Android:
//! la app solo recibe los motivos («Es muy corta», «Solo tiene números»…).

use crate::Entrada;

/// Contraseñas que aparecen primero en cualquier lista de filtraciones.
const COMUNES: &[&str] = &[
    "123456", "1234567", "12345678", "123456789", "1234567890", "12345", "1234", "111111",
    "000000", "123123", "654321", "112233", "121212", "password", "password1", "contraseña",
    "contrasena", "qwerty", "qwerty123", "asdfgh", "abc123", "abcdef", "iloveyou", "teamo",
    "admin", "admin123", "welcome", "letmein", "dragon", "monkey", "football", "futbol",
    "bolivia", "hola123", "qwertyuiop", "1q2w3e4r", "zaq12wsx",
];

/// Los motivos por los que la contraseña de la cuenta es débil. Vacío: está bien.
///
/// Los PIN (cuentas cuyo nombre dice «PIN») se dejan pasar: un PIN de banco es solo números
/// y corto a propósito, y lo protege el banco (pocos intentos).
pub fn motivos(e: &Entrada) -> Vec<&'static str> {
    let clave = e.contrasena.as_str();
    let mut m = Vec::new();
    if clave.is_empty() {
        m.push("Está vacía");
        return m;
    }
    if e.nombre.to_lowercase().contains("pin") {
        return m;
    }
    let largo = clave.chars().count();
    let minuscula = clave.to_lowercase();
    if COMUNES.contains(&minuscula.as_str()) {
        m.push("Es de las más usadas: es lo primero que prueba un atacante");
    }
    if largo < 8 {
        m.push("Es muy corta (menos de 8 caracteres)");
    }
    if clave.chars().all(|c| c.is_ascii_digit()) {
        m.push("Solo tiene números");
    } else if clave.chars().all(char::is_alphabetic) && largo < 12 {
        m.push("Solo tiene letras");
    }
    if clave.chars().all(|c| Some(c) == clave.chars().next()) && largo > 1 {
        m.push("Repite el mismo carácter");
    }
    if contiene_dato(&minuscula, &e.usuario) || contiene_dato(&minuscula, &e.nombre) {
        m.push("Lleva tu usuario o el nombre de la cuenta");
    }
    m
}

/// ¿La contraseña (ya en minúsculas) contiene el usuario o el nombre? Del correo solo cuenta
/// lo de antes de la @, y se ignoran los datos de menos de 4 letras (darían falsas alarmas).
fn contiene_dato(clave: &str, dato: &str) -> bool {
    let dato = dato.split('@').next().unwrap_or("").trim().to_lowercase();
    dato.chars().count() >= 4 && clave.contains(&dato)
}

#[cfg(test)]
mod pruebas {
    use super::*;

    fn cuenta(nombre: &str, usuario: &str, clave: &str) -> Entrada {
        Entrada::nueva(nombre, usuario, clave, "", "")
    }

    #[test]
    fn una_buena_no_tiene_motivos() {
        assert!(motivos(&cuenta("Gmail", "paulo@gmail.com", "Xk9#mP2qLw")).is_empty());
        assert!(motivos(&cuenta("Steam", "jugador", "caballo-azul-lento")).is_empty());
    }

    #[test]
    fn corta_comun_y_solo_numeros() {
        let m = motivos(&cuenta("Facebook", "yo", "123456"));
        assert!(m.iter().any(|x| x.contains("más usadas")));
        assert!(m.iter().any(|x| x.contains("muy corta")));
        assert!(m.iter().any(|x| x.contains("números")));
    }

    #[test]
    fn solo_letras_corta_si_larga_no() {
        assert!(motivos(&cuenta("X", "", "gatitoazul")).contains(&"Solo tiene letras"));
        assert!(motivos(&cuenta("X", "", "elgatitoazulcorre")).is_empty());
    }

    #[test]
    fn usuario_o_nombre_dentro() {
        let m = motivos(&cuenta("Netflix", "familia.demo@gmail.com", "Familia.Demo2024!"));
        assert!(m.contains(&"Lleva tu usuario o el nombre de la cuenta"));
        assert!(motivos(&cuenta("Netflix", "", "netflix#2024A")).contains(&"Lleva tu usuario o el nombre de la cuenta"));
        // datos de menos de 4 letras no cuentan
        assert!(motivos(&cuenta("LoL", "yo", "lol#Seguro2024")).is_empty());
    }

    #[test]
    fn repetida_y_vacia() {
        assert!(motivos(&cuenta("X", "", "aaaaaaaaaaaa")).contains(&"Repite el mismo carácter"));
        assert_eq!(motivos(&cuenta("X", "", "")), vec!["Está vacía"]);
    }

    #[test]
    fn los_pin_se_dejan_pasar() {
        assert!(motivos(&cuenta("BCP PIN", "", "4821")).is_empty());
        assert!(!motivos(&cuenta("BCP", "", "4821")).is_empty());
    }
}
