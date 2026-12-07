# Far Cry 2 — Android-Port (`arm64-v8a`)

*[English Version](README.md)*

Unabhängiger Clean-Room-**Dual-Mode**-Android-Port (`arm64-v8a`) von **Far Cry 2** (PC Fortune's Edition v1.03, Dunia Engine): **vorgefertigte Clean-Room-Lazy-JIT-APK** + **reproduzierbarer Self-Build-ARM64-AOT-Pfad (mit Lazy-JIT-Fallback)**.

- **Keine urheberrechtlich geschützten Spieldateien in APK oder Repository:** Du nutzt deine eigene PC-Installation von Far Cry 2 (`bin/` + `Data_Win32/`, ca. 3,5 GB) und importierst sie direkt über den integrierten Ordner- oder ZIP-Picker.
- **Dual-Mode-Ausführung (Lazy JIT + Self-Build AOT):**
  - **Vorgefertigte Clean-Room Lazy JIT (`./build.sh --lazy`):** Kompiliert x86-32-Funktionen aus `FarCry2.exe`, `Dunia.dll`, `binkw32.dll` und `systemdetection.dll` bei Bedarf direkt auf dem Gerät via Cranelift (`jit/`) zu nativem ARM64-Code mit persistentem ASLR-sicherem Disk-Cache (`user/jit-cache/`). Null gelifteter Spielcode in der APK.
  - **Self-Build AOT (`./build.sh "/pfad/zu/Far Cry 2"`):** Kreuzkompiliert alle vier PC-PE32-Module vorab am PC per Cranelift (`fc2-aot`) zu nativem ARM64-Maschinencode in `libfc2recomp.so` — ohne Erststart-JIT-Ruckler und mit automatischem **Lazy-JIT-Fallback** für nicht erfasste oder dynamische Ziele.
- **Direct3D 9 → Vulkan:** DXVK Native 1.9.2b (`gfx/dxvk9/`, `gfx/d3d9/`) inkl. gebündeltem Mesa Turnip und Custom-Vulkan-Treiber-Import (`.zip`/`.so`).
- **DirectSound 8 → AAudio:** Vollständiges DARE-Multi-Voice-3D-Audio + Bink-Videowiedergabe.
- **Steuerung:** Hardware-XInput-/Bluetooth-Gamepads, Tastatur/Maus und integriertes FPS-Touch-Gamepad-Overlay.

## Screenshots

| Hauptmenü (`V 1.03`) | Charakterauswahl |
|---|---|
| ![Hauptmenü](docs/images/menu.jpg) | ![Charakterauswahl](docs/images/charselect.jpg) |

| Echtzeit-3D-Intro (Afrika-Jeepfahrt) | Echtzeit-3D-Intro (Fahrt nach Pala) |
|---|---|
| ![3D-Gameplay 1](docs/images/jeep-3d-1.jpg) | ![3D-Gameplay 2](docs/images/jeep-3d-2.jpg) |

## APK selbst bauen (Dual-Mode)

Benötigt Docker (Linux, macOS oder Windows mit WSL2 / Git Bash).

### Option A: Clean-Room Lazy-JIT-APK (keine Spieldateien beim Build nötig)

```sh
./build.sh --lazy
```

Erzeugt `out/FarCry2-Android-<version>-lazy.apk` + `out/SHA256SUMS.txt` (`0` spielabgeleitete Symbole oder Bytes).

### Option B: Self-Build AOT-APK (mit Lazy-JIT-Fallback, aus deiner eigenen PC-Kopie)

Übergib deinen PC-Ordner von Far Cry 2 (mit `bin/FarCry2.exe`, `Dunia.dll`, `binkw32.dll`, `systemdetection.dll`) oder ein ZIP-Archiv davon. Deine Spieldateien werden im Docker-Container ausschließlich lesend (`:ro`) eingebunden und niemals verändert oder ins Repository übernommen:

```sh
./build.sh "/pfad/zu/Far Cry 2"
# oder aus einem ZIP-Archiv:
./build.sh "/pfad/zu/FarCry2.zip"
```

Unter Windows (WSL2) gib den `/mnt/c/...`-Pfad in der WSL2-Shell an (z. B. `./build.sh "/mnt/c/GOG Games/Far Cry 2"`).

`tools/build_all.sh` baut `fc2-aot`, kreuzkompiliert die x86-32-Module zu nativem ARM64-Code (`work/aot/fc2_aot_arm64.bin`), linkt das AOT-Bundle zusammen mit dem Lazy-JIT-Fallback in `libfc2recomp.so` und erzeugt `out/FarCry2-Android-<version>-aot.apk` sowie `out/SHA256SUMS.txt`. Weniger RAM? Nutze `JOBS=4 ./build.sh ...`.

## PC-Spieldaten importieren

1. Installiere die APK auf deinem Android-Gerät (`arm64-v8a`, Android 10+ / Vulkan 1.1+).
2. Tippe auf **Spieldaten importieren** und wähle deinen PC-Ordner `Far Cry 2` (mit `bin/FarCry2.exe` und `Data_Win32/`) oder ein ZIP-Archiv.
3. Tippe auf **Spielen** — im Lazy-JIT-Modus wärmt der erste Start den Geräte-Cache auf; im Self-Build-AOT-Modus stehen die vorkompilierten ARM64-Funktionen direkt beim Start bereit (inkl. Lazy-JIT-Fallback).

## Lizenz

Siehe [LICENSE](LICENSE) und [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
