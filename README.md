# Player Bypass

Fabric 1.21.1 mod — detects hidden players underground using chunk-load analysis.

## How it works
Servers load chunks around every player, even ones hidden by plugins. This mod scans for chunks loaded outside your render distance, clusters them, and triangulates the hidden player's position as you walk around.

## Features
- **Chunk-load detection** — finds hidden players by spotting "extra" loaded chunks
- **Triangulation** — walk around to narrow down position, confidence goes from 0% → 100%
- **Guidance arrows** — green arrow shows which direction to walk for fastest triangulation
- **Notifications** — chat alerts + sound when a player is detected or pinpointed
- **Pink tracers** — line from your crosshair to the estimated position

## Controls
- **Right Shift** — toggle on/off
- **K** — clear all detections

## Building
Requires JDK 21.

```bash
git clone https://github.com/markopaulinin130-jpg/Player-bypass.git
cd Player-bypass
./gradlew build
```

JAR will be at `build/libs/playermod-1.0.0.jar`. Drop it in `.minecraft/mods/` with Fabric Loader + Fabric API for 1.21.1.
