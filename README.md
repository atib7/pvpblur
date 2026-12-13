# PvP Blur

A client-side Fabric mod that adds **camera-turn motion blur** and optional **soft frame blending**, tuned for PvP:
sharp when you aim, smooth when you flick. Works on desktop and on Android launchers (Pojav/Zalith).

> Status: built against **Minecraft 1.21.11**. Other 1.21.x versions are untested. Reports welcome.

## Install
1. Install [Fabric Loader](https://fabricmc.net/use/) (0.20.1+) and the matching [Fabric API](https://modrinth.com/mod/fabric-api).
2. Drop `pvpblur-<version>.jar` into your `mods` folder.
3. In game, type `/pvpblur` to open the settings.

## Commands
| Command | What it does |
|---|---|
| `/pvpblur` | Open the settings screen |
| `/pvpblur debug` | Print the status line (shader, quality level, FPS, color fix). Include this in bug reports |

## Settings (hover any option in game for help)
| Option | What it does |
|---|---|
| **Motion Blur** | Master on/off switch. |
| **Always-on blend** | Blends each frame with the previous one so moving players and sword swings leave a light trail even while your camera is still. Costs some FPS. |
| **Strength** | How long and strong the blur streaks are when you turn. |
| **Linger** | How long the blur stays after you stop turning (20 to 180 ms). Low = snaps back to sharp instantly, good for tracking. High = smoother trail. |
| **Min turn speed** | Turning slower than this doesn't blur. Raise it so tiny aim corrections stay sharp and only fast flicks blur. 0 = blur on every movement. |
| **Sharp center** | Keeps the middle of the screen (your crosshair) sharp while the edges blur. |
| **Performance mode** | Forces cheaper, lower-quality blur. |
| **Auto quality** | Lowers quality automatically when FPS drops and raises it again when there is headroom. |
| **Color fix** | Fixes swapped red/blue on some Android renderers. `AUTO` detects it itself. |

Settings are saved to `config/pvpblur.json`.

### Suggested presets
- **Competitive:** Strength 50, Linger 10, Min turn speed 25, Sharp center 60, Always-on off.
- **Cinematic:** Strength 85, Linger 60, Min turn speed 0, Sharp center 0, Always-on on.

## Known limitations
- Blur uses the FOV the game actually renders with (sprint, speed, bow are handled). If the game's internal method is renamed in a future version, it falls back to the FOV setting.
- Blur follows camera rotation only. Strafing and moving don't create a trail (the optional frame blend covers moving entities).
- Only tested by the author on 1.21.11.

## Building
Requires JDK 21.
```
./gradlew build
```
The jar is written to `build/libs/` (use the one without `-sources`).

Building on Android with Termux:
```
pkg install openjdk-21 gradle
./gradlew build --no-daemon
```

## License
MIT. See [LICENSE](LICENSE).
