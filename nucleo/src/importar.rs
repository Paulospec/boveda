//! Pasar notas sueltas (como las que uno guarda en el celular) a cuentas.
//!
//! Las notas reales no tienen un formato fijo, así que esto no intenta ser perfecto: arma una
//! **propuesta** que la persona revisa una por una antes de guardar. Entiende:
//!
//! ```text
//! Steam               ← título y, en la línea siguiente, la contraseña
//! clave123
//! Lan                 ← un título con varias cuentas "usuario - contraseña"
//! jugador1 - clave1
//! jugador2 - clave2
//! Banco 1234          ← nombre y PIN en la misma línea
//! usuario: alguien    ← líneas con etiqueta (usuario:, contra:, pass:, clave:, pin:…)
//! ```
//!
//! Las líneas que no encajan se devuelven aparte, para que no se pierda ninguna.

use serde::Serialize;

#[derive(Debug, Default, Clone, PartialEq, Eq, Serialize)]
pub struct Borrador {
    pub nombre: String,
    pub usuario: String,
    pub contrasena: String,
    pub notas: String,
    pub categoria: String,
    /// De qué líneas de la nota salió (índices en `Propuesta::lineas`).
    pub lineas: Vec<usize>,
}

#[derive(Debug, Serialize)]
pub struct Propuesta {
    /// La nota partida en líneas, sin las vacías.
    pub lineas: Vec<String>,
    pub borradores: Vec<Borrador>,
    /// Líneas que no se usaron en ninguna cuenta.
    pub sin_usar: Vec<usize>,
}

enum Campo {
    Usuario,
    Contrasena,
    Notas,
}

pub fn proponer(texto: &str) -> Propuesta {
    let lineas: Vec<String> =
        texto.lines().map(|l| l.trim().to_string()).filter(|l| !l.is_empty()).collect();
    let mut borradores: Vec<Borrador> = Vec::new();
    // De qué título salió cada borrador (para nombrar las multicuentas).
    let mut titulo_de: Vec<Option<String>> = Vec::new();

    // Título que todavía espera su valor en la línea siguiente.
    let mut pendiente: Option<(String, usize)> = None;
    // Último título visto: agrupa las líneas "usuario - contraseña" que vengan debajo.
    let mut grupo: Option<(String, usize)> = None;
    // Borrador al que se le pueden seguir agregando líneas con etiqueta.
    let mut abierto: Option<usize> = None;

    for (i, l) in lineas.iter().enumerate() {
        // 1) "usuario: x", "contra: x"…
        if let Some((campo, valor)) = etiquetada(l) {
            let k = match abierto {
                Some(k) => k,
                None => {
                    let (nombre, idx) = pendiente.take().unwrap_or_default();
                    let mut b = Borrador { nombre: nombre.clone(), ..Default::default() };
                    if !nombre.is_empty() {
                        b.lineas.push(idx);
                    }
                    borradores.push(b);
                    titulo_de.push(None);
                    abierto = Some(borradores.len() - 1);
                    borradores.len() - 1
                }
            };
            let b = &mut borradores[k];
            match campo {
                Campo::Usuario => b.usuario = valor,
                Campo::Contrasena => b.contrasena = valor,
                Campo::Notas => agregar_nota(&mut b.notas, &valor),
            }
            b.lineas.push(i);
            continue;
        }

        // 2) "usuario - contraseña", debajo del último título
        if let Some((usuario, clave)) = par(l) {
            let mut b = Borrador { usuario, contrasena: clave, ..Default::default() };
            match &grupo {
                Some((titulo, idx)) => {
                    b.nombre = titulo.clone();
                    if !borradores.iter().any(|x| x.lineas.contains(idx)) {
                        b.lineas.push(*idx);
                    }
                    titulo_de.push(Some(titulo.to_lowercase()));
                }
                None => {
                    b.nombre = b.usuario.clone();
                    titulo_de.push(None);
                }
            }
            b.lineas.push(i);
            borradores.push(b);
            pendiente = None;
            abierto = None;
            continue;
        }

        // 3) "Titulo:" siempre es un título
        if let Some(t) = l.strip_suffix(':') {
            pendiente = Some((t.trim().to_string(), i));
            grupo = pendiente.clone();
            abierto = None;
            continue;
        }

        // 4) la línea que sigue a un título es su contraseña
        if let Some((titulo, idx)) = pendiente.take() {
            borradores.push(Borrador {
                nombre: titulo,
                contrasena: l.clone(),
                lineas: vec![idx, i],
                ..Default::default()
            });
            titulo_de.push(None);
            abierto = Some(borradores.len() - 1);
            continue;
        }

        // 5) "Banco 1234": nombre y PIN
        if let Some((nombre, pin)) = nombre_y_pin(l) {
            borradores.push(Borrador {
                nombre: format!("{nombre} PIN"),
                contrasena: pin,
                lineas: vec![i],
                ..Default::default()
            });
            titulo_de.push(None);
            abierto = None;
            continue;
        }

        // 6) si no, es un título nuevo
        pendiente = Some((l.clone(), i));
        grupo = pendiente.clone();
        abierto = None;
    }

    // Nombres: servidores de LoL más claros, y "título · usuario" cuando un mismo título
    // tiene varias cuentas.
    for (k, b) in borradores.iter_mut().enumerate() {
        b.nombre = nombre_bonito(&b.nombre);
        if let Some(t) = &titulo_de[k] {
            let cuantas = titulo_de.iter().filter(|x| x.as_ref() == Some(t)).count();
            if cuantas > 1 && !b.usuario.is_empty() {
                b.nombre = format!("{} · {}", b.nombre, b.usuario);
            }
        }
        if b.nombre.is_empty() {
            b.nombre = "Sin nombre".into();
        }
        b.categoria = categoria_probable(&b.nombre).to_string();
    }
    // Si aun así se repite un nombre, se numera: "Gmail (2)".
    for k in 1..borradores.len() {
        let base = borradores[k].nombre.clone();
        let mut n = 2;
        while borradores[..k].iter().any(|x| x.nombre.eq_ignore_ascii_case(&borradores[k].nombre)) {
            borradores[k].nombre = format!("{base} ({n})");
            n += 1;
        }
    }

    let sin_usar = (0..lineas.len()).filter(|i| !borradores.iter().any(|b| b.lineas.contains(i))).collect();
    Propuesta { lineas, borradores, sin_usar }
}

fn agregar_nota(notas: &mut String, valor: &str) {
    if !notas.is_empty() {
        notas.push('\n');
    }
    notas.push_str(valor);
}

/// "usuario: x" → (Usuario, "x"). La etiqueta no distingue mayúsculas ni tildes comunes.
fn etiquetada(l: &str) -> Option<(Campo, String)> {
    let (etiqueta, valor) = l.split_once(':')?;
    let valor = valor.trim();
    if valor.is_empty() {
        return None;
    }
    let e = etiqueta.trim().to_lowercase();
    let campo = match e.as_str() {
        "usuario" | "user" | "username" | "correo" | "email" | "mail" | "cuenta" | "id" => Campo::Usuario,
        "contra" | "contraseña" | "contrasena" | "pass" | "password" | "clave" | "pin" | "pw" => Campo::Contrasena,
        "nota" | "notas" | "obs" => Campo::Notas,
        _ => return None,
    };
    Some((campo, valor.to_string()))
}

/// "jugador1 - clave1" (con espacios alrededor del guion, para no partir "mi-correo").
fn par(l: &str) -> Option<(String, String)> {
    let (a, b) = l.split_once(" - ")?;
    let (a, b) = (a.trim(), b.trim());
    if a.is_empty() || b.is_empty() {
        return None;
    }
    Some((a.to_string(), b.to_string()))
}

/// "Banco 1234" → ("Banco", "1234"): termina en 4 a 8 dígitos y antes hay letras.
fn nombre_y_pin(l: &str) -> Option<(String, String)> {
    let (nombre, pin) = l.rsplit_once(' ')?;
    let nombre = nombre.trim();
    let es_pin = (4..=8).contains(&pin.len()) && pin.bytes().all(|b| b.is_ascii_digit());
    if es_pin && nombre.chars().any(char::is_alphabetic) {
        Some((nombre.to_string(), pin.to_string()))
    } else {
        None
    }
}

fn nombre_bonito(n: &str) -> String {
    let n = n.trim().trim_end_matches(':').trim();
    match n.to_lowercase().as_str() {
        "lan" => "LoL LAN".into(),
        "las" => "LoL LAS".into(),
        "lol" => "LoL".into(),
        _ => n.to_string(),
    }
}

/// Adivina la categoría por el nombre; si no sabe, la deja vacía.
fn categoria_probable(nombre: &str) -> &'static str {
    let n = nombre.to_lowercase();
    let palabra = n.split([' ', '·', '(']).next().unwrap_or("").trim();
    const JUEGOS: &[&str] = &[
        "lol", "pubg", "steam", "roblox", "exitlag", "epic", "riot", "valorant", "minecraft",
        "fortnite", "free fire", "freefire", "playstation", "xbox", "nintendo", "battle.net", "ea",
    ];
    const FINANZAS: &[&str] = &[
        "paypal", "bcp", "bnb", "binance", "libertex", "yotepresto", "banco", "bank", "union",
        "mercantil", "bisa", "tigo money", "wise", "payoneer", "skrill", "bybit", "okx",
    ];
    const REDES: &[&str] = &[
        "ig", "instagram", "fb", "facebook", "x", "twitter", "tiktok", "twitch", "discord",
        "telegram", "whatsapp", "snapchat", "reddit", "linkedin", "youtube",
    ];
    const COMPRAS: &[&str] = &["aliexpress", "amazon", "mercadolibre", "temu", "shein", "ebay"];
    const PROGRAMACION: &[&str] = &["git", "github", "gitlab", "oracle", "aws", "azure", "google cloud", "vercel"];
    const CORREO: &[&str] = &["gmail", "outlook", "hotmail", "yahoo", "proton", "correo"];
    let es = |lista: &[&str]| lista.iter().any(|x| palabra == *x || (x.len() > 3 && n.contains(x)));
    if es(JUEGOS) {
        "Juegos"
    } else if es(FINANZAS) {
        "Finanzas"
    } else if es(REDES) {
        "Redes"
    } else if es(COMPRAS) {
        "Compras"
    } else if es(PROGRAMACION) {
        "Programación"
    } else if es(CORREO) {
        "Correo"
    } else {
        ""
    }
}

#[cfg(test)]
mod pruebas {
    use super::*;

    // Datos inventados, con la misma forma que una nota real desordenada.
    const NOTA: &str = "Cuentas:

Juego1:
claveA1
Steam
claveB2
Lan
jugadorUno - claveC3
Lan
jugadorDos - claveD4
jugadorTres - claveE5
Twitch
streamer_ - claveF6
Aliexpress
corr... - claveG7
Exitlag
cortado... claveH8
BCP 12345
Bnb 9876
Github
usuario: dev@correo.com
contra: claveI9
huérfana
";

    fn buscar<'a>(p: &'a Propuesta, nombre: &str) -> &'a Borrador {
        p.borradores.iter().find(|b| b.nombre == nombre).unwrap_or_else(|| panic!("falta «{nombre}»"))
    }

    #[test]
    fn titulo_y_contrasena() {
        let p = proponer(NOTA);
        assert_eq!(buscar(&p, "Juego1").contrasena, "claveA1");
        assert_eq!(buscar(&p, "Steam").contrasena, "claveB2");
        assert_eq!(buscar(&p, "Steam").categoria, "Juegos");
        assert_eq!(buscar(&p, "Exitlag").contrasena, "cortado... claveH8");
    }

    #[test]
    fn multicuentas_de_lol() {
        let p = proponer(NOTA);
        let lol: Vec<&Borrador> = p.borradores.iter().filter(|b| b.nombre.starts_with("LoL LAN")).collect();
        assert_eq!(lol.len(), 3);
        let b = buscar(&p, "LoL LAN · jugadorDos");
        assert_eq!((b.usuario.as_str(), b.contrasena.as_str()), ("jugadorDos", "claveD4"));
        assert_eq!(b.categoria, "Juegos");
    }

    #[test]
    fn un_solo_par_no_cambia_el_nombre() {
        let p = proponer(NOTA);
        let b = buscar(&p, "Twitch");
        assert_eq!((b.usuario.as_str(), b.contrasena.as_str()), ("streamer_", "claveF6"));
        assert_eq!(b.categoria, "Redes");
        assert_eq!(buscar(&p, "Aliexpress").usuario, "corr...");
    }

    #[test]
    fn pines() {
        let p = proponer(NOTA);
        assert_eq!(buscar(&p, "BCP PIN").contrasena, "12345");
        assert_eq!(buscar(&p, "BCP PIN").categoria, "Finanzas");
        assert_eq!(buscar(&p, "Bnb PIN").contrasena, "9876");
    }

    #[test]
    fn etiquetas() {
        let p = proponer(NOTA);
        let b = buscar(&p, "Github");
        assert_eq!((b.usuario.as_str(), b.contrasena.as_str()), ("dev@correo.com", "claveI9"));
        assert_eq!(b.categoria, "Programación");
    }

    #[test]
    fn no_se_pierde_ninguna_linea() {
        let p = proponer(NOTA);
        let sobran: Vec<&str> = p.sin_usar.iter().map(|&i| p.lineas[i].as_str()).collect();
        assert_eq!(sobran, vec!["Cuentas:", "huérfana"]);
        // Toda línea está en una cuenta o en las sobrantes.
        for i in 0..p.lineas.len() {
            assert!(p.sin_usar.contains(&i) || p.borradores.iter().any(|b| b.lineas.contains(&i)));
        }
    }

    #[test]
    fn nombres_repetidos_se_numeran() {
        let p = proponer("Gmail\nclave1\nGmail\nclave2\n");
        assert_eq!(p.borradores[0].nombre, "Gmail");
        assert_eq!(p.borradores[1].nombre, "Gmail (2)");
    }

    #[test]
    fn guion_sin_espacios_no_es_par() {
        let p = proponer("Correo\nmi-clave-larga\n");
        assert_eq!(p.borradores[0].contrasena, "mi-clave-larga");
    }
}
