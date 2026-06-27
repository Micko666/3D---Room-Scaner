#!/usr/bin/env python3
"""
Proper texture-atlas baking (Polycam-style): UV-unwrap the scanned mesh, then for every texel
project it into the captured keyframes and blend the ones that see it best -> ONE clean texture.
No per-face patchwork, no mirror. Output: textured_atlas.obj + atlas.png + .mtl (single texture).

Usage:  python tools/bake_atlas.py quest_scans/scan_YYYYMMDD_HHMMSS [--res 2048] [--maxdist 4.0]
Requires: open3d numpy pillow xatlas
"""
import argparse, json, os, sys
import numpy as np

try:
    import open3d as o3d, xatlas
    from PIL import Image
except ImportError as e:
    sys.exit(f"missing dep ({e}); pip install open3d numpy pillow xatlas")


def quat_conj(q): return np.array([-q[0], -q[1], -q[2], q[3]])

def quat_rot_batch(q, V):                       # rotate (M,3) by quaternion q (Unity)
    u = q[:3]; w = q[3]
    return 2.0 * (V @ u)[:, None] * u + (w * w - u @ u) * V + 2.0 * w * np.cross(u, V)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("scan_dir")
    ap.add_argument("--res", type=int, default=2048)
    ap.add_argument("--maxdist", type=float, default=4.0)
    ap.add_argument("--margin", type=float, default=0.012)
    args = ap.parse_args()
    d, S = args.scan_dir, args.res

    mesh = o3d.io.read_triangle_mesh(os.path.join(d, "mesh.ply"))
    # smooth bumpy voxel noise so flat walls become flat -> texture reads cleanly
    mesh = mesh.filter_smooth_taubin(number_of_iterations=30)
    mesh.compute_vertex_normals()
    V0 = np.asarray(mesh.vertices); F0 = np.asarray(mesh.triangles); N0 = np.asarray(mesh.vertex_normals)
    print(f"[atlas] mesh {len(V0):,}v / {len(F0):,}f (smoothed) -> UV unwrap…")

    vmapping, indices, uvs = xatlas.parametrize(V0, F0)
    V = V0[vmapping]; N = N0[vmapping]; F = indices.astype(np.int64); UV = uvs        # UV in [0,1]
    print(f"[atlas] unwrapped -> {len(V):,}v / {len(F):,}f, atlas {S}x{S}")

    cams = json.load(open(os.path.join(d, "cameras.json")))
    C = []
    for c in cams:
        p = os.path.join(d, c["file"])
        if not os.path.exists(p): continue
        C.append(dict(pos=np.array(c["pos"], float), iq=quat_conj(np.array(c["rot"], float)),
                      f=np.array(c["focal"], float), pp=np.array(c["principal"], float),
                      crop=np.array(c["crop"], float),
                      img=np.asarray(Image.open(p).convert("RGB"), dtype=np.float32) / 255.0))
    if not C: sys.exit("no keyframes")
    print(f"[atlas] {len(C)} keyframes")

    # ---- rasterize every face into the atlas: per-texel 3D pos + normal ----
    pos = np.zeros((S, S, 3), np.float32); nrm = np.zeros((S, S, 3), np.float32)
    filled = np.zeros((S, S), bool)
    P = UV * (S - 1)                                   # vertex atlas-pixel coords (x=u, y=v)
    for tri in F:
        p0, p1, p2 = P[tri]
        a0, a1, a2 = V[tri]; n0, n1, n2 = N[tri]
        minx = max(int(np.floor(min(p0[0], p1[0], p2[0]))), 0)
        maxx = min(int(np.ceil(max(p0[0], p1[0], p2[0]))), S - 1)
        miny = max(int(np.floor(min(p0[1], p1[1], p2[1]))), 0)
        maxy = min(int(np.ceil(max(p0[1], p1[1], p2[1]))), S - 1)
        if maxx < minx or maxy < miny: continue
        xs, ys = np.meshgrid(np.arange(minx, maxx + 1), np.arange(miny, maxy + 1))
        qx = xs + 0.5; qy = ys + 0.5
        v0 = p1 - p0; v1 = p2 - p0
        d00 = v0 @ v0; d01 = v0 @ v1; d11 = v1 @ v1
        den = d00 * d11 - d01 * d01
        if abs(den) < 1e-9: continue
        wx = qx - p0[0]; wy = qy - p0[1]
        d20 = wx * v0[0] + wy * v0[1]; d21 = wx * v1[0] + wy * v1[1]
        v = (d11 * d20 - d01 * d21) / den
        w = (d00 * d21 - d01 * d20) / den
        u = 1.0 - v - w
        inside = (u >= -0.001) & (v >= -0.001) & (w >= -0.001)
        if not inside.any(): continue
        uu, vv, ww = u[inside], v[inside], w[inside]
        px = xs[inside]; py = ys[inside]
        pos[py, px] = uu[:, None] * a0 + vv[:, None] * a1 + ww[:, None] * a2
        nrm[py, px] = uu[:, None] * n0 + vv[:, None] * n1 + ww[:, None] * n2
        filled[py, px] = True

    idx = np.where(filled)
    M = len(idx[0]); print(f"[atlas] {M:,} texels to bake")
    Pe = pos[idx]                                       # export coords
    Ne = nrm[idx]
    Pu = Pe.copy(); Pu[:, 2] *= -1                      # -> Unity space for projection
    Nu = Ne.copy(); Nu[:, 2] *= -1
    Nu /= (np.linalg.norm(Nu, axis=1, keepdims=True) + 1e-9)

    acc = np.zeros((M, 3), np.float32); wsum = np.zeros(M, np.float32)
    m = args.margin
    for cam in C:
        cc = quat_rot_batch(cam["iq"], Pu - cam["pos"])
        z = cc[:, 2]
        with np.errstate(divide="ignore", invalid="ignore"):
            u = (cc[:, 0] / z * cam["f"][0] + cam["pp"][0] - cam["crop"][0]) / cam["crop"][2]
            v = (cc[:, 1] / z * cam["f"][1] + cam["pp"][1] - cam["crop"][1]) / cam["crop"][3]
        viewdir = cam["pos"] - Pu
        dist = np.linalg.norm(viewdir, axis=1)
        # abs(): Surface Nets normals aren't consistently oriented, so don't reject by sign
        front = np.abs(np.einsum("ij,ij->i", Nu, viewdir / (dist[:, None] + 1e-9)))
        ok = (z > 0.05) & (u > m) & (u < 1 - m) & (v > m) & (v < 1 - m) & (dist < args.maxdist) & (front > 0.15)
        if not ok.any(): continue
        H, W = cam["img"].shape[:2]
        px = np.clip((u * W).astype(int), 0, W - 1)
        py = np.clip((v * H).astype(int), 0, H - 1)
        wgt = np.where(ok, front ** 2 / (dist + 0.3), 0.0).astype(np.float32)
        col = cam["img"][py, px]
        acc += col * wgt[:, None]; wsum += wgt

    out = np.full((M, 3), 0.5, np.float32)
    good = wsum > 1e-6
    out[good] = acc[good] / wsum[good, None]
    atlas = np.zeros((S, S, 3), np.float32); atlas[idx] = out
    cov = np.zeros((S, S), bool); cov[idx[0][good], idx[1][good]] = True
    print(f"[atlas] textured {good.sum():,}/{M:,} texels ({100*good.mean():.1f}%)")

    # dilate to kill black seams at chart edges (a few passes of nearest fill)
    a = (atlas * 255).astype(np.uint8); m2 = cov.copy()
    for _ in range(4):
        for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            sh = np.roll(m2, (dy, dx), (0, 1)); shc = np.roll(a, (dy, dx), (0, 1))
            take = sh & ~m2
            a[take] = shc[take]; m2 = m2 | take
    Image.fromarray(a).save(os.path.join(d, "atlas.png"))

    base = os.path.join(d, "textured_atlas")
    with open(base + ".mtl", "w") as mt:
        mt.write("newmtl atlas\nKd 1 1 1\nmap_Kd atlas.png\n")
    with open(base + ".obj", "w") as ob:
        ob.write("mtllib textured_atlas.mtl\nusemtl atlas\n")
        for p in V: ob.write(f"v {p[0]:.4f} {p[1]:.4f} {p[2]:.4f}\n")
        for t in UV: ob.write(f"vt {t[0]:.5f} {t[1]:.5f}\n")
        for f in F: ob.write(f"f {f[0]+1}/{f[0]+1} {f[1]+1}/{f[1]+1} {f[2]+1}/{f[2]+1}\n")
    print(f"[atlas] wrote {base}.obj + atlas.png  (single clean texture)")


if __name__ == "__main__":
    main()
