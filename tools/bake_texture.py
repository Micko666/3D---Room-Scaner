#!/usr/bin/env python3
"""
M4 — texture baking. Projects the captured RGB keyframes onto the scanned mesh so real photo
detail (a poster, a picture on the wall) ends up on the polygons — Polycam-style.

Method (v1): per-face projective texturing. For each triangle, pick the best keyframe that sees it
(all 3 corners in view, most front-facing & closest), and give that triangle UVs into that keyframe.
The result is a multi-material OBJ that references the keyframe JPGs directly = full camera resolution,
no atlas resampling, text stays readable. Import the .obj into Blender/Unreal.

Usage:
    python tools/bake_texture.py quest_scans/scan_YYYYMMDD_HHMMSS
    python tools/bake_texture.py quest_scans/scan_... --flip-v 0   # if textures look upside down

Requires: open3d, numpy, pillow   (pip install open3d numpy pillow)
"""
import argparse, json, os, sys, shutil
import numpy as np

try:
    import open3d as o3d
except ImportError:
    sys.exit("Open3D not installed: pip install open3d")
try:
    from PIL import Image
except ImportError:
    sys.exit("Pillow not installed: pip install pillow")


def quat_conj(q):          # q = [x,y,z,w]
    return np.array([-q[0], -q[1], -q[2], q[3]])


def quat_rot(q, v):        # rotate vector v by quaternion q (Unity convention)
    x, y, z, w = q
    u = np.array([x, y, z])
    return 2.0 * np.dot(u, v) * u + (w * w - np.dot(u, u)) * v + 2.0 * w * np.cross(u, v)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("scan_dir")
    ap.add_argument("--out", default=None, help="output base name (default: <scan>/textured)")
    ap.add_argument("--flip-v", type=int, default=1, help="flip texture V (1=yes default, 0=no)")
    ap.add_argument("--margin", type=float, default=0.01, help="reject projections within this of image edge")
    args = ap.parse_args()

    d = args.scan_dir
    mesh = o3d.io.read_triangle_mesh(os.path.join(d, "mesh.ply"))
    mesh = mesh.filter_smooth_taubin(number_of_iterations=30)   # flatten voxel noise
    mesh.compute_triangle_normals()
    V = np.asarray(mesh.vertices).copy()            # exported (Z-flipped) space
    F = np.asarray(mesh.triangles)
    FN = np.asarray(mesh.triangle_normals)
    # back to Unity space for projection (export negated Z)
    Vu = V.copy(); Vu[:, 2] *= -1.0
    FNu = FN.copy(); FNu[:, 2] *= -1.0
    print(f"[bake] mesh: {len(V):,} verts / {len(F):,} tris")

    cams = json.load(open(os.path.join(d, "cameras.json")))
    if not cams:
        sys.exit("cameras.json is empty — no keyframes captured. Re-scan holding the trigger while moving.")
    print(f"[bake] {len(cams)} keyframes")

    # preload camera data + images
    C = []
    for c in cams:
        path = os.path.join(d, c["file"])
        if not os.path.exists(path):
            continue
        img = np.asarray(Image.open(path).convert("RGB"))
        C.append(dict(
            pos=np.array(c["pos"], float), iq=quat_conj(np.array(c["rot"], float)),
            f=np.array(c["focal"], float), pp=np.array(c["principal"], float),
            crop=np.array(c["crop"], float), w=int(c["w"]), h=int(c["h"]),
            img=img, file=c["file"]))
    if not C:
        sys.exit("No keyframe images found on disk.")

    fc = Vu[F].mean(axis=1)                          # face centers (unity)

    def project(cam, P):
        """world (unity) point -> (u,v in [0,1], depth) for this camera, or None."""
        cc = quat_rot(cam["iq"], P - cam["pos"])
        if cc[2] <= 0.05:
            return None
        sx = (cc[0] / cc[2]) * cam["f"][0] + cam["pp"][0]
        sy = (cc[1] / cc[2]) * cam["f"][1] + cam["pp"][1]
        u = (sx - cam["crop"][0]) / cam["crop"][2]
        v = (sy - cam["crop"][1]) / cam["crop"][3]
        return u, v, cc[2]

    m = args.margin
    best_cam = np.full(len(F), -1, int)
    best_uv = np.zeros((len(F), 3, 2), float)
    best_score = np.full(len(F), -1e9, float)

    for ci, cam in enumerate(C):
        for fi in range(len(F)):
            uvs = []
            ok = True
            for vi in F[fi]:
                pr = project(cam, Vu[vi])
                if pr is None or not (m <= pr[0] <= 1 - m and m <= pr[1] <= 1 - m):
                    ok = False; break
                uvs.append((pr[0], pr[1], pr[2]))
            if not ok:
                continue
            depth = np.mean([u[2] for u in uvs])
            viewdir = cam["pos"] - fc[fi]
            nrm = np.linalg.norm(viewdir)
            front = abs(np.dot(FNu[fi], viewdir / (nrm + 1e-9)))
            score = front / (depth + 0.2)            # front-facing & close wins
            if score > best_score[fi]:
                best_score[fi] = score
                best_cam[fi] = ci
                best_uv[fi] = [(u[0], u[1]) for u in uvs]

    textured = int((best_cam >= 0).sum())
    print(f"[bake] textured {textured:,}/{len(F):,} faces ({100*textured/max(1,len(F)):.1f}%)")

    # ---- write multi-material OBJ ----
    out = args.out or os.path.join(d, "textured")
    obj_path, mtl_path = out + ".obj", out + ".mtl"
    used = sorted(set(best_cam[best_cam >= 0].tolist()))
    flip = args.flip_v == 1

    with open(mtl_path, "w") as mt:
        mt.write("newmtl untextured\nKd 0.6 0.62 0.66\n\n")
        for ci in used:
            mt.write(f"newmtl kf{ci}\nKd 1 1 1\nmap_Kd {C[ci]['file']}\n\n")

    with open(obj_path, "w") as ob:
        ob.write(f"mtllib {os.path.basename(mtl_path)}\n")
        for v in V:
            ob.write(f"v {v[0]:.4f} {v[1]:.4f} {v[2]:.4f}\n")
        # UV + face writing grouped by material
        vt_count = 0
        # untextured faces first
        order = sorted(range(len(F)), key=lambda i: (best_cam[i]))
        cur = None
        for fi in order:
            ci = best_cam[fi]
            if ci != cur:
                ob.write(f"usemtl {'untextured' if ci < 0 else f'kf{ci}'}\n")
                cur = ci
            if ci < 0:
                a, b, c = F[fi] + 1
                ob.write(f"f {a} {b} {c}\n")
            else:
                idx = []
                for k in range(3):
                    u, v = best_uv[fi, k]
                    if flip:
                        v = 1.0 - v
                    ob.write(f"vt {u:.5f} {v:.5f}\n")
                    vt_count += 1
                    idx.append(vt_count)
                a, b, c = F[fi] + 1
                ob.write(f"f {a}/{idx[0]} {b}/{idx[1]} {c}/{idx[2]}\n")

    print(f"[bake] wrote {obj_path}")
    print(f"[bake] wrote {mtl_path}  (+ keyframes referenced in place)")
    print("[bake] open the .obj in Blender/Unreal — textured faces show real photo pixels.")


if __name__ == "__main__":
    main()
