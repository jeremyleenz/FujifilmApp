#!/usr/bin/env python3
"""Exercise the same LibRaw and rendering code used in the APK with a generated CFA DNG."""
from hashlib import sha256
from pathlib import Path
import struct
import subprocess
import sys
import tempfile


def fixture(path, orientation, width=640, height=480, shading=None):
    tags = {}

    def tag(number, kind, *values):
        codes = {1: "B", 2: "s", 3: "H", 4: "I", 5: "II", 10: "ii"}
        if kind == 2:
            data = values[0].encode("ascii") + b"\0"
            count = len(data)
        else:
            data = b"".join(struct.pack("<" + codes[kind], *(v if isinstance(v, tuple) else (v,))) for v in values)
            count = len(values)
        tags[number] = (kind, count, data)

    for key, value in ((256, width), (257, height), (273, 0), (278, height), (279, 2 * width * height)):
        tag(key, 4, value)
    for key, value in ((258, 16), (259, 1), (262, 32803), (274, orientation), (277, 1), (284, 1)):
        tag(key, 3, value)
    tag(271, 2, "Field Camera")
    tag(272, 2, "Synthetic CFA fixture")
    tag(33421, 3, 2, 2)
    tag(33422, 1, 0, 1, 1, 2)
    tag(50706, 1, 1, 4, 0, 0)
    tag(50707, 1, 1, 1, 0, 0)
    tag(50708, 2, "Field Camera Synthetic CFA")
    tag(50710, 1, 0, 1, 2)
    tag(50711, 3, 1)
    tag(50713, 3, 1, 1)
    tag(50714, 5, (64, 1))
    tag(50717, 4, 4095)
    tag(50718, 5, (1, 1), (1, 1))
    tag(50719, 4, 0, 0)
    tag(50720, 4, width, height)
    tag(50721, 10, *((round(v * 10000), 10000) for v in (
        3.2405, -1.5371, -0.4985, -0.9693, 1.8760, 0.0416, 0.0556, -0.2040, 1.0572
    )))
    tag(50728, 5, (1, 1), (1, 1), (1, 1))
    tag(50778, 3, 21)
    tag(50829, 4, 0, 0, height, width)

    if shading is not None:
        # Two-by-two gain grid for the red CFA sites. DNG opcodes are big endian.
        gain_map = struct.pack(">10I4dI4f", 0, 0, height, width, 0, 1, 2, 2, 2, 2,
                               1.0, 1.0, 0.0, 0.0, 1, *shading)
        opcode = struct.pack(">5I", 1, 9, 0x01030000, 1, len(gain_map)) + gain_map
        tags[51009] = (7, len(opcode), opcode)

    payload = bytearray()
    end_ifd = 8 + 2 + len(tags) * 12 + 4
    for number in sorted(tags):
        kind, count, data = tags[number]
        if len(data) > 4:
            address = struct.pack("<I", end_ifd + len(payload))
            payload.extend(data)
            if len(payload) % 2:
                payload.append(0)
            tags[number] = (kind, count, address)
    tag(273, 4, end_ifd + len(payload))
    header = b"II" + struct.pack("<HIH", 42, 8, len(tags))
    table = b"".join(struct.pack("<HHI", number, kind, count) + value.ljust(4, b"\0")
                     for number, (kind, count, value) in sorted(tags.items()))
    patches = [(0.03, 0.03, 0.03), (0.18, 0.18, 0.18), (0.8, 0.8, 0.8),
               (0.57, 0.28, 0.15), (0.10, 0.37, 0.12), (0.10, 0.25, 0.56)]
    pixels = bytearray(2 * width * height)
    for y in range(height):
        for x in range(width):
            channel = ((0, 1), (1, 2))[y % 2][x % 2]
            level = patches[min(5, x * 6 // width)][channel] * (0.55 + 0.65 * y / height)
            struct.pack_into("<H", pixels, 2 * (y * width + x), min(4095, 64 + round(level * 4031)))
    path.write_bytes(header + table + b"\0" * 4 + payload + pixels)


def jpeg_size(path):
    data = path.read_bytes()
    assert data[:2] == b"\xff\xd8" and data[-2:] == b"\xff\xd9"
    pos = 2
    while pos + 4 < len(data):
        assert data[pos] == 255
        marker = data[pos + 1]
        length = int.from_bytes(data[pos + 2:pos + 4], "big")
        if marker in (192, 193, 194):
            height, width = struct.unpack_from(">HH", data, pos + 5)
            return width, height
        pos += length + 2
    raise AssertionError("JPEG dimensions missing")


def main():
    tool = Path(sys.argv[1]).resolve()
    with tempfile.TemporaryDirectory() as directory:
        folder = Path(directory)
        source = folder / "fixture.dng"
        fixture(source, orientation=1)
        original = sha256(source.read_bytes()).hexdigest()

        def render(name, look=0, strength=1, edge=0, input_file=source, colour=0, tone=0, ev=0, version=1, light=(), crop=()):
            output = folder / f"{name}.jpg"
            result = subprocess.check_output([
                tool, input_file, output, str(look), str(colour), str(tone), str(strength), str(ev), str(edge), str(version),
                *map(str, light), *map(str, crop),
            ], text=True).split()
            width, height, elapsed = map(int, result)
            assert jpeg_size(output) == (width, height)
            print(f"{name}: {width}x{height}, {elapsed} ms")
            return output

        a = render("natural")
        b = render("muted", look=1)
        c = render("natural-reopened")
        assert jpeg_size(a) == (640, 480)
        assert a.read_bytes() == c.read_bytes() != b.read_bytes()
        adjusted = render("edited", colour=.55, tone=.45, ev=.6)
        assert a.read_bytes() != adjusted.read_bytes()
        zero_a = render("natural-zero", strength=0)
        zero_b = render("muted-zero", look=1, strength=0)
        assert zero_a.read_bytes() == zero_b.read_bytes()
        natural_v2 = render("natural-v2", version=2)
        assert natural_v2.read_bytes() == a.read_bytes()
        natural_half = render("natural-v2-half", strength=0.5, version=2)
        assert natural_half.read_bytes() != a.read_bytes()
        natural_v3 = render("natural-v3", version=3)
        assert natural_v3.read_bytes() == a.read_bytes()
        neutral_v3 = render("neutral-v3", strength=0, version=3)
        assert neutral_v3.read_bytes() == zero_a.read_bytes()
        muted_half_v3 = render("muted-v3-half", look=1, strength=0.5, version=3)
        assert muted_half_v3.read_bytes() not in (zero_a.read_bytes(), b.read_bytes())
        base = render("base-exposure", strength=0, ev=1.6, version=4).read_bytes()
        muted_zero = render("muted-v4-zero", look=1, strength=0, colour=-1, tone=1, ev=1.6, version=4)
        muted_half = render("muted-v4-half", look=1, strength=0.5, colour=-1, tone=1, ev=1.6, version=4)
        muted_full = render("muted-v4-full", look=1, colour=-1, tone=1, ev=1.6, version=4)
        muted_legacy = render("muted-v3-full", look=1, colour=-1, tone=1, ev=1.6, version=3)
        assert muted_zero.read_bytes() == base != zero_a.read_bytes()
        assert muted_half.read_bytes() not in (base, muted_full.read_bytes())
        assert muted_full.read_bytes() == muted_legacy.read_bytes()
        base_v5 = render("base-v5", version=5, strength=0, ev=-0.7).read_bytes()
        outputs = set()
        for look, name in enumerate(("natural", "muted", "warm", "mono")):
            full = render(name + "-v5", look=look, version=5).read_bytes()
            assert full == render(name + "-v5-reopened", look=look, version=5).read_bytes()
            assert full not in outputs
            outputs.add(full)
            zero = render(name + "-zero-v5", look=look, version=5, strength=0, ev=-0.7, colour=1, tone=-1)
            assert zero.read_bytes() == base_v5
        light = (3, 75, 96, 116, 135, 154, 173, 193, 215, 237)
        matched = render("matched", look=3, version=5, light=light).read_bytes()
        assert matched != full
        assert matched == render("matched-reopen", look=3, version=5, light=light).read_bytes()
        assert full == render("invalid-meter", look=3, version=5, light=(3,) + (0,) * 9).read_bytes()
        uncorrected = render("unshaded", version=5).read_bytes()
        for name, gains in (
            ("unity", (1., 1., 1., 1.)),
            ("shaded", (1., 1.5, 1., 1.5)),
            ("invalid-shading", (1., 1., float("nan"), 1.)),
        ):
            shaded = folder / (name + ".dng")
            fixture(shaded, orientation=1, shading=gains)
            rendered = render(name, input_file=shaded, version=5).read_bytes()
            assert (rendered != uncorrected) == (name == "shaded")
            assert rendered == render(name + "-reopen", input_file=shaded, version=5).read_bytes()
        warm = render("warm-v6", look=2, version=6, light=light).read_bytes()
        assert warm == render("warm-v6-reopened", look=2, version=6, light=light).read_bytes()
        assert warm != render("natural-v6", version=6, light=light).read_bytes()
        crop = (100000, 100000, 900000, 900000)
        framed = render("framed", look=2, version=6, light=light, crop=crop)
        assert jpeg_size(framed) == (512, 384)
        assert jpeg_size(render("framed-editor", look=2, version=6, light=light, crop=crop, edge=256)) == (256, 192)
        channels = (12, 21, 33, 42, 60, 88, 105, 126, 138, 151, 179, 201, 217, 233, 249) * 3
        reference = (0, 0, 1000000, 1000000) + channels
        calibrated = render("matched-v7", version=7, light=light, crop=reference).read_bytes()
        assert calibrated == render("matched-v7-reopen", version=7, light=light, crop=reference).read_bytes()
        assert calibrated != render("matched-v7-warm", look=2, version=7, light=light, crop=reference).read_bytes()
        fallback = render("v7-fallback", version=7, light=light).read_bytes()
        assert calibrated != fallback
        assert fallback == render("v7-invalid", version=7, light=light, crop=reference[:-1] + (511,)).read_bytes()
        collection = ("daylight", "marigold", "linen", "postcard", "slate", "alpine", "silver")
        outputs = set()
        for look, name in enumerate(collection, start=4):
            params = dict(look=look, version=9, light=(look,) + light[1:], crop=reference)
            full = render(name, **params).read_bytes()
            assert full == render(name + "-reopen", **params).read_bytes()
            assert full not in outputs
            outputs.add(full)
            zero = render(name + "-base", strength=0, colour=1, tone=-1, **params).read_bytes()
            assert zero == render("daylight-base-check-" + name, look=4, version=9, light=light,
                                  crop=reference, strength=0).read_bytes()
            assert render(name + "-half", strength=.5, **params).read_bytes() not in (full, zero)
            # The brightness-only fallback must accept every capture ID.
            assert render(name + "-meter", look=look, version=9, light=(look,) + light[1:]).read_bytes() == (
                render(name + "-same-meter", look=look, version=9, light=light).read_bytes())
        preview = render("preview", edge=180)
        assert jpeg_size(preview) == (180, 135)
        portrait = folder / "portrait.dng"
        fixture(portrait, orientation=6)
        assert jpeg_size(render("portrait", input_file=portrait)) == (480, 640)
        assert jpeg_size(render("framed-portrait", input_file=portrait, version=6, light=light, crop=crop)) == (384, 512)
        bad = folder / "missing.jpg"
        args = [tool, a, bad, "0", "0", "0", "1", "0", "0"]
        assert subprocess.run(args, capture_output=True).returncode != 0 and not bad.exists()
        overwrite = [tool, source, source, "0", "0", "0", "1", "0", "0"]
        assert subprocess.run(overwrite, capture_output=True).returncode != 0
        subprocess.run([tool.with_name("editor_preview_test"), source], check=True)
        assert sha256(source.read_bytes()).hexdigest() == original
        print("Verified deterministic renders, distinct looks, recipe edits, RAW-only input, rotation and unchanged DNG.")


if __name__ == "__main__":
    main()
