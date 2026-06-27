"""
Convert an OBJ/GLB mesh to FBX using Blender (free).

FBX is Autodesk's format and has no free Python writer, but Blender ships one.

Run headless:
    blender -b -P to_fbx_blender.py -- input.obj output.fbx

If output is omitted, writes alongside the input with .fbx extension.
"""

import bpy
import os
import sys


def arg_after_dashes():
    argv = sys.argv
    return argv[argv.index("--") + 1:] if "--" in argv else []


def main():
    args = arg_after_dashes()
    if not args:
        print("Usage: blender -b -P to_fbx_blender.py -- input.obj [output.fbx]")
        return
    inp = args[0]
    out = args[1] if len(args) > 1 else os.path.splitext(inp)[0] + ".fbx"

    bpy.ops.wm.read_factory_settings(use_empty=True)

    ext = os.path.splitext(inp)[1].lower()
    if ext == ".obj":
        bpy.ops.wm.obj_import(filepath=inp)
    elif ext in (".glb", ".gltf"):
        bpy.ops.import_scene.gltf(filepath=inp)
    elif ext == ".ply":
        bpy.ops.wm.ply_import(filepath=inp)
    else:
        print(f"Unsupported input: {ext}")
        return

    bpy.ops.export_scene.fbx(filepath=out, path_mode="COPY", embed_textures=True)
    print(f"Wrote {out}")


if __name__ == "__main__":
    main()
