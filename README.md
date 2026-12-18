# Resource Exchange for Create (UNOFFICIAL)

An independent NeoForge 1.21.1 Alpha port of [Create: Amazing Trading](https://www.curseforge.com/minecraft/mc-mods/create-amazing-trading) by Robocraft999. A powered Resource Shredder accepts eligible items for resource points. A Trade Kiosk lets players buy from shared stock. Hoppers can feed the shredder. When the owner is offline, items enter stock without crediting points.

## Requirements

Minecraft Java 1.21.1, NeoForge 21.1.268, Java 21 and Create 6.0.10. The blocks are available in creative inventory. This alpha has no built-in crafting recipes or legacy world migration. Dedicated servers and multiple connected clients remain unverified. An isolated integrated world verified deposits, offline-owner behavior, save/reopen and a kiosk purchase.

## Build

Run `python fetch-dependencies.py` to fetch and verify pinned public compile-time artifacts, then run `gradle build` with Gradle 8.14.3 and Java 21. The release is in `build/libs`. No dependency binaries or private test fixtures are distributed.

## Credits and license

Original [MIT source](https://github.com/Robocraft999/TraidingNetwork/tree/4406192e6da2100e917f03aee56b3b0d4dff9a15). See [license](LICENSE-AMAZINGTRADING.txt), [notice](NOTICE-ORIGINAL-AND-PORT.txt) and [additional notices](ingested-source-notices). Artwork was created for this port. This port is not endorsed by the original author or Create team.

AI assistance was used in the port and release materials.
