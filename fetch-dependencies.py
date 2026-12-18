"""Download and verify public compile-only dependencies."""
from pathlib import Path
from urllib.request import urlopen
import hashlib
ROOT = Path(__file__).resolve().parent / ".verified-create-deps"
ROOT.mkdir(exist_ok=True)
PINS = [('create-1.21.1-6.0.10.jar', 'https://cdn.modrinth.com/data/LNytGWDc/versions/UjX6dr61/create-1.21.1-6.0.10.jar', '11cc8fc049d2f67f6548c7abfada6b82a3adb5c7ca410a742de04bbca76e03862c518721b88d806f6e6d768a4d68531fdb903a85859b25d1484d550cc7bafd4b'), ('ponder-neoforge-1.0.82+mc1.21.1.jar', 'https://maven.createmod.net/net/createmod/ponder/ponder-neoforge/1.0.82+mc1.21.1/ponder-neoforge-1.0.82+mc1.21.1.jar', 'd335337031fcef2b2d87f5d2d54b1dfecd024851c9d9892dd52060172186b2fc98703e8bd20df5c18dadb2b634a74578302b618d104b817279f50c6ae2575546'), ('flywheel-neoforge-api-1.21.1-1.0.6.jar', 'https://maven.createmod.net/dev/engine-room/flywheel/flywheel-neoforge-api-1.21.1/1.0.6/flywheel-neoforge-api-1.21.1-1.0.6.jar', '6b46d3cafe53977d81756927bbba0d2df01849ac817d31112963998df493ba213974067c25b2576b22effd9724485e024597bc587a84404e78dab41914079550'), ('Registrate-MC1.21-1.3.0+67.jar', 'https://maven.ithundxr.dev/snapshots/com/tterrag/registrate/Registrate/MC1.21-1.3.0+67/Registrate-MC1.21-1.3.0+67.jar', 'f6916f59065297b86684f67a573b3fabff07034ec5f1ea260f211423f9e0c5f370bc25a67b52b6cfe0ba4698ddc4ab569e7e4c9533e1e71f7189b38892e348bb')]
for name, url, expected in PINS:
    target = ROOT / name
    if target.exists() and hashlib.sha512(target.read_bytes()).hexdigest() == expected:
        continue
    with urlopen(url, timeout=120) as response:
        data = response.read()
    if hashlib.sha512(data).hexdigest() != expected:
        raise SystemExit("Checksum mismatch: " + name)
    target.write_bytes(data)
    print("Verified", name)
