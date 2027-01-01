#!/usr/bin/env python3
"""Runs the look shader on Mesa's software renderer and compares it with the CPU reference.

Needs no Android SDK or phone. `expected` comes from the Kotlin reference:
    ./gradlew :core:run --args=/tmp/look.txt
    python3 tools/check_shader.py /tmp/look.txt
Requires: pip install moderngl numpy, and Mesa's EGL driver.
"""
import os
import pathlib
import sys

os.environ.setdefault("EGL_PLATFORM", "surfaceless")
import moderngl  # noqa: E402
import numpy as np  # noqa: E402

TOLERANCE = 1  # out of 255: rounding only
SHADERS = pathlib.Path(__file__).parent.parent / "core/src/main/resources/shaders"


def main(path: str) -> int:
    header, _, body = pathlib.Path(path).read_text().partition("\n\n")
    stages = [[float(v) for v in line.split()] for line in header.splitlines()]
    rows = [line.split() for line in body.splitlines()]
    source = np.array([[int(h[i:i + 2], 16) for i in (0, 2, 4)] for h, _ in rows], np.uint8)
    expected = np.array([[int(h[i:i + 2], 16) for i in (0, 2, 4)] for _, h in rows], int)

    gl = moderngl.create_context(standalone=True, backend="egl", require=300)
    program = gl.program(
        vertex_shader=(SHADERS / "look.vert").read_text(),
        fragment_shader="#version 300 es\n#define SOURCE sampler2D\n" + (SHADERS / "look.glsl").read_text(),
    )
    count = len(rows)
    rgba = np.concatenate([source, np.full((count, 1), 255, np.uint8)], axis=1)
    texture = gl.texture((count, 1), 4, rgba.tobytes())
    texture.filter = (moderngl.NEAREST, moderngl.NEAREST)
    target = gl.framebuffer([gl.texture((count, 1), 4)])
    target.use()
    texture.use(0)
    program["uTexMatrix"].write(np.eye(4, dtype="f4").tobytes())
    program["uStages"].value = len(stages)
    stages += [[0.0] * len(stages[0])] * (2 - len(stages))
    write = lambda name, start, end: program[name].write(np.array([s[start:end] for s in stages], "f4").tobytes())
    write("uGain", 0, 3)
    for i, name in enumerate(["uContrast", "uSaturation", "uStrength", "uHighlights", "uShadows", "uVibrance"]):
        write(name, 3 + i, 4 + i)
    curves = np.array([s[9:] for s in stages], "f4")
    curve_texture = gl.texture((curves.shape[1] // 3, len(stages)), 3, curves.tobytes(), dtype="f4")
    curve_texture.filter = (moderngl.NEAREST, moderngl.NEAREST)
    curve_texture.use(1)
    program["uCurve"].value = 1
    quad = gl.buffer(np.array([-1, -1, 1, -1, -1, 1, 1, 1], "f4").tobytes())
    gl.vertex_array(program, [(quad, "2f", "aPosition")]).render(moderngl.TRIANGLE_STRIP)
    actual = np.frombuffer(target.read(components=4), np.uint8).reshape(-1, 4)[:, :3].astype(int)

    worst = int(np.abs(actual - expected).max())
    print(f"{count} colours, worst difference {worst}/255 on {gl.info['GL_RENDERER']}")
    return 0 if worst <= TOLERANCE else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
