# Debug badge reader

Run from the repository root with [uv](https://docs.astral.sh/uv/).

```sh
uv run tools/ci_watermark.py screenshot.png
```

Pass one or more upright screenshots or title crops. Keep the full circular β
badge and a small margin. The first run downloads NumPy and headless OpenCV.
Decoding runs locally. With both packages installed, plain Python also works.

The tool prints the Git commit count used as Android `versionCode` and the
number of corrected sectors. Different branches can share a count. Treat the
result as a diagnostic hint, not proof of origin. An unreadable image, a
missing badge or conflicting codes produce `unknown` and exit status 1.
The reader continues with the remaining images after an error.
Prefer original images. The detector expects a 26–180 px badge and
accepts badges below 30 px only when no sector needs correction.

All Debug builds show the β badge, including builds from stable tags.
It encodes version codes from 0 to 65535. Release builds have no watermark.
The 31 sectors start at the top and run clockwise, least significant bit
first. The encoder uses BCH(31,16,7) with generator `0x8FAF`, mask
`0x4DA59CD3` and a ±12 grayscale shift. No device or user identifier is used.

Run the decoder tests with `uv run --with numpy --with opencv-python-headless python tools/test_ci_watermark.py`.
