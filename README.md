# Sayo Button for Geometry Dash (Geode v6)

A one-button "Sayo"-style controller for Geometry Dash on an Android tablet:
**Arduino Nano + HC-05 + a button** (direct wiring, no resistors).

```
[Button] → Arduino Nano → HC-05 ))) Bluetooth LE ))) Sayo Bridge app ─UDP 127.0.0.1:47800→ Sayo Button mod → jump
```

The Geode launcher can't use Bluetooth itself, so the small **Sayo Bridge** app
holds the Bluetooth connection and hands each press to the mod on the same tablet.
The mod presses jump inside the game directly (`handleButton`), with no fake screen tap.

Target: **Geode v6.0.0+, Geometry Dash 2.2091, Android**.

## Folders

| Folder | What it is |
|---|---|
| `arduino/SayoButton_HC05` | Sketch for the Nano |
| `mod/` | Geode mod (C++) → `.geode` |
| `bridge-app/` | Android app (Java) → `.apk` |
| `.github/workflows/build.yml` | Builds both on every push |

## Build

Push this repo to GitHub, then open **Actions** → latest run → **Artifacts**:
- `sayo-button-geode-mod` → contains `myriam.sayo-button.geode`
- `sayo-bridge-apk` → contains `app-debug.apk`

## Set up

1. Upload the sketch to the Nano and wire it (see top of the `.ino`).
2. Install `app-debug.apk`, open **Sayo Bridge**, allow Nearby devices + notifications.
3. Tap **SCAN**, pick **HC-05**, tap **START** (this module is Bluetooth LE: no pairing needed).
   "Link: ♥ Arduino data arriving" should appear; press the button → "BUTTON: DOWN".
4. Put `myriam.sayo-button.geode` in Geode's mods folder (or install it from file in Geode), restart GD.
5. Play a level: the button now jumps. A "Sayo button connected" notification appears in-game when the bridge connects.

The port (default `47800`) must be the same in the app and in the mod settings.
