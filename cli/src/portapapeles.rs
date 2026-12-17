//! Copiar al portapapeles y borrarlo después.
//!
//! En Windows, macOS y Linux se usa `arboard`. Dentro de WSL se usa `clip.exe`, que pone
//! el texto en el portapapeles de Windows (el que de verdad usas para pegar).

use std::io::Write;
use std::process::{Command, Stdio};

pub enum Portapapeles {
    Sistema(arboard::Clipboard),
    Wsl,
}

impl Portapapeles {
    pub fn nuevo() -> Result<Portapapeles, String> {
        if es_wsl() {
            return Ok(Portapapeles::Wsl);
        }
        arboard::Clipboard::new()
            .map(Portapapeles::Sistema)
            .map_err(|e| format!("no se pudo abrir el portapapeles: {e}"))
    }

    pub fn poner(&mut self, texto: &str) -> Result<(), String> {
        match self {
            Portapapeles::Sistema(p) => {
                let p = p.set();
                // En Windows, que no quede en el historial del portapapeles (Win+V).
                #[cfg(windows)]
                let p = {
                    use arboard::SetExtWindows;
                    p.exclude_from_history().exclude_from_cloud()
                };
                p.text(texto).map_err(|e| format!("no se pudo copiar: {e}"))
            }
            Portapapeles::Wsl => clip_exe(texto),
        }
    }

    pub fn limpiar(&mut self) {
        let _ = match self {
            Portapapeles::Sistema(p) => p.clear().map_err(|e| e.to_string()),
            Portapapeles::Wsl => clip_exe(""),
        };
    }
}

fn es_wsl() -> bool {
    std::env::var_os("WSL_DISTRO_NAME").is_some()
}

/// Se le pasa UTF-16 para que no se rompan las tildes ni la ñ. Sin BOM: clip.exe lo
/// reconoce igual, y con BOM lo dejaría pegado como un carácter invisible al inicio.
fn clip_exe(texto: &str) -> Result<(), String> {
    let mut hijo = Command::new("clip.exe")
        .stdin(Stdio::piped())
        .spawn()
        .map_err(|e| format!("no se pudo ejecutar clip.exe: {e}"))?;
    let mut bytes = zeroize::Zeroizing::new(Vec::with_capacity(texto.len() * 2));
    for u in texto.encode_utf16() {
        bytes.extend_from_slice(&u.to_le_bytes());
    }
    let mut entrada = hijo.stdin.take().expect("stdin pedido arriba");
    entrada.write_all(&bytes).map_err(|e| e.to_string())?;
    drop(entrada);
    match hijo.wait() {
        Ok(s) if s.success() => Ok(()),
        _ => Err("clip.exe falló".into()),
    }
}
