# Bóveda

Gestor de contraseñas para Android: el cifrado está escrito en **Rust** y las pantallas en **Java**.
Todo queda en el celular: la app no tiene permiso de internet.

> **EN:** An offline password manager for Android. The crypto core is written in Rust (Argon2id +
> AES-256-GCM, memory zeroization, atomic writes) and called from a plain-Java Android app through JNI.
> Fingerprint unlock uses a hardware-backed Android Keystore key. No Gradle, no internet permission.

<p align="center">
  <img src="docs/capturas/entrada.png" width="24%" alt="Pantalla de entrada">
  <img src="docs/capturas/lista.png" width="24%" alt="Lista de cuentas con avisos">
  <img src="docs/capturas/detalle.png" width="24%" alt="Detalle de una cuenta">
  <img src="docs/capturas/debiles.png" width="24%" alt="Contraseñas débiles">
</p>
<p align="center"><sub>Capturas con datos inventados, hechas con la copia de prueba (<code>armar.sh prueba</code>):
la app real no deja tomar capturas.</sub></p>

## Por qué lo hice

Guardaba mis contraseñas en las notas del celular, donde cualquiera que abra el teléfono las ve.
En vez de instalar una app ajena, quise hacer la mía y entender de verdad cómo se protege una contraseña.

## Qué hace

- **Cuentas con categoría** (Juegos, Banco, Redes…), buscador y filtro por categoría.
- **Generador** de contraseñas al azar y de **PIN** numérico.
- **Copiar** la contraseña: se marca como sensible y se borra del portapapeles a los 30 s.
- **Huella** para abrir, con una llave guardada en el chip de seguridad del celular.
- **Autocompletar** en otras apps y páginas: al tocar el campo de usuario aparece «Bóveda: rellenar
  con huella»; pones la huella, eliges la cuenta y se rellenan usuario y contraseña, sin pasar por
  el portapapeles. Bóveda recuerda qué cuenta va en cada app (dentro de la bóveda cifrada), y la
  próxima vez rellena sola. Se activa en *Ajustes → Autocompletar → Bóveda*.
- **Importar notas**: pegas la nota donde tenías tus contraseñas y la app arma las cuentas; las revisas
  una por una antes de guardarlas y al final te dice qué líneas no usó. El texto pegado se borra del
  portapapeles.
- **Contraseñas débiles**: avisa cuáles son cortas, comunes, solo números o letras, o llevan tu
  usuario, y explica por qué. La revisión se hace en Rust: las contraseñas no pasan a Java.
- **Espera tras intentos fallidos**: cada 5 maestras mal escritas hay que esperar (1 min la primera
  vez, después 5 min). La espera sigue aunque cierres la app.
- **Respaldo y restauración** de la bóveda cifrada (por ejemplo, en Drive). Cada respaldo
  **reemplaza al anterior** (el mismo archivo, sin preguntar), y hay un **recordatorio** cuando hay
  cuentas nuevas o cambiadas sin respaldar.
- **Bloqueo automático** a los 30 s de salir de la app (si vuelves antes, sigue donde la dejaste).
  **Sin capturas de pantalla**, y en la lista de apps recientes se ve en blanco.

## Cómo protege los datos

```
contraseña maestra ──Argon2id (64 MiB, 3 pasadas)──▶ llave de 256 bits
                                                       │
            cuentas (JSON) ──AES-256-GCM──────────────┴──▶ archivo .boveda
```

| Parte | Cómo | Por qué |
|---|---|---|
| Derivar la llave | **Argon2id**, 64 MiB de memoria, 3 iteraciones, 4 hilos y sal al azar de 16 bytes. | Es lento y gasta memoria **a propósito**: probar millones de contraseñas cuesta muchísimo, también con GPU. |
| Cifrar | **AES-256-GCM**, con un nonce nuevo al azar en cada guardado. | Oculta el contenido y detecta si alguien cambia un solo bit. |
| Cabecera | La versión, los parámetros de Argon2, la sal y el nonce van sin cifrar, pero protegidos como *datos asociados* (AAD). | Si alguien cambia los parámetros para debilitarlos, el archivo ya no abre. |
| Qué se cifra | **Todo** junto: nombres de los sitios, usuarios, contraseñas y notas. | Quien tenga el archivo no sabe ni qué sitios hay ni cuántos. |
| Memoria | La llave y los textos se **borran de la RAM** al cerrar (`zeroize`). La maestra viaja de Java a Rust como `byte[]` y se llena de ceros, sin pasar por un `String`. | Menos tiempo con secretos en memoria. |
| Disco | Se escribe en un `.tmp` y se reemplaza el original con un *rename* atómico. | Si se apaga el celular a la mitad, no queda una bóveda rota. |
| Huella | La maestra se guarda cifrada con una llave del **Android Keystore** que exige huella en cada uso y se invalida si se agrega una huella nueva. | Ni con root se puede sacar esa llave del chip. |
| Generador | Usa el azar del sistema operativo con **muestreo por rechazo** y mezcla Fisher-Yates. | `byte % n` haría que algunos caracteres salgan más que otros. |

### ¿Y las computadoras cuánticas?

Este diseño ya resiste lo que se sabe de ellas:

- El **algoritmo de Shor** rompe RSA y las curvas elípticas, que se usan para *intercambiar* llaves
  entre dos aparatos. Bóveda no intercambia llaves con nadie: no sincroniza ni se conecta a internet.
- Contra el cifrado simétrico, lo mejor que hay es el **algoritmo de Grover**, que solo reduce la
  seguridad a la mitad: AES-256 queda en unos 128 bits, que sigue siendo inalcanzable.
- Si algún día se agrega sincronización entre aparatos, ahí sí haría falta un intercambio de llaves
  poscuántico, como **ML-KEM (FIPS 203)**.

## Estructura

```
nucleo/     Rust — cifrado, formato del archivo, generador, importación de notas, revisión
            de contraseñas débiles y sugerencias del autocompletar (con pruebas)
android/
  src/      Rust — puente JNI: libboveda.so
  app/      Java — pantallas, huella, portapapeles, respaldos y el servicio de autocompletar
            (Autocompletar.java), sin Gradle ni librerías;
            los íconos se dibujan con líneas en Icono.java, sin imágenes
  armar.sh  compila Rust para arm64, Java y arma el APK firmado
```

La app no tiene nada de criptografía propia: todo pasa por el núcleo, que se prueba aparte.

## Cómo armarlo

Hace falta Rust, el SDK de Android con el NDK 27 y Java.

```bash
rustup target add aarch64-linux-android
cargo test                      # pruebas del núcleo
bash android/armar.sh           # → android/build/Boveda.apk
bash android/armar.sh instalar  # además lo instala por adb
bash android/armar.sh prueba    # copia aparte con capturas permitidas, para revisar el diseño
```

## Pruebas

- **38 pruebas** del núcleo. Entre otras:
  - el archivo no deja ver ningún nombre ni contraseña;
  - una maestra incorrecta o un solo bit alterado impiden abrirlo;
  - no se pisa una bóveda que ya existe ni se repiten nombres;
  - al cambiar la maestra, la vieja deja de funcionar;
  - los PIN salen solo con números;
  - la importación reconoce distintos formatos de nota y no pierde ninguna línea;
  - la revisión marca las contraseñas débiles y deja pasar las buenas y los PIN de banco;
  - el autocompletar sugiere primero la cuenta ya usada en esa app, y editar la cuenta no la olvida.
- Prueba de punta a punta en un celular real, por `adb`: crear, agregar, buscar, copiar y borrar el
  portapapeles, bloqueo, editar, borrar, cambiar la maestra, respaldar y restaurar, y autocompletar
  en una app de inicio de sesión de prueba. La importación
  de notas se usó de verdad para pasar las contraseñas de las notas del celular a la app.

## Límites (para ser honesto)

- Es un proyecto personal: **no tiene una auditoría de seguridad independiente**.
- Java no permite borrar sus `String` de la memoria, así que lo que se muestra en pantalla vive ahí un
  rato hasta que lo limpia el recolector de basura.
- Si olvidas la contraseña maestra, la bóveda no se puede recuperar. Es a propósito.

## Licencia

[MIT](LICENSE): puedes usar, copiar y cambiar el código libremente, citando al autor.
