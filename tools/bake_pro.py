#!/usr/bin/env python3
"""
High-quality texture baking (Polycam-grade) for a Quest depth scan + RGB keyframes.

Pipeline:
  1. Smooth (Taubin) + decimate the noisy voxel mesh   -> flat walls, clean UV charts
  2. UV-unwrap with xatlas                              -> single atlas, geometry-bound (no mirror)
  3. Per-keyframe OCCLUSION via raycasting             -> no bleed through walls
  4. Multi-view weighted BLEND per texel               -> sharp, seamless
  5. Dilate + export  textured_pro.obj + atlas.png (+ .glb)

Usage: python tools/bake_pro.py quest_scans/scan_XXXX [--res 4096] [--decimate 0.5] [--smooth 40]
Requires: open3d numpy pillow xatlas
"""
import argparse, json, os, sys
import numpy as np

try:
    import open3d as o3d, xatlas
    from PIL import Image
except ImportError as e:
    sys.exit(f"missing dep ({e}); pip install open3d numpy pillow xatlas")


def conj(q): return np.array([-q[0], -q[1], -q[2], q[3]])
def qrot(q, V):
    u = q[:3]; w = q[3]
    return 2.0 * (V @ u)[:, None] * u + (w * w - u @ u) * V + 2.0 * w * np.cross(u, V)


def rasterize_atlas(V, F, UV, S):
    """Return per-texel 3D position (export coords), normal, and filled mask for an SxS atlas."""
    pos = np.zeros((S, S, 3), np.float32); nrm = np.zeros((S, S, 3), np.float32)
    filled = np.zeros((S, S), bool)
    P = UV * (S - 1)
    Vn = V[F]; FN = np.cross(Vn[:, 1] - Vn[:, 0], Vn[:, 2] - Vn[:, 0])
    FN /= (np.linalg.norm(FN, axis=1, keepdims=True) + 1e-12)
    for ti, tri in enumerate(F):
        p0, p1, p2 = P[tri]; a0, a1, a2 = V[tri]
        minx = max(int(np.floor(min(p0[0], p1[0], p2[0]))), 0); maxx = min(int(np.ceil(max(p0[0], p1[0], p2[0]))), S - 1)
        miny = max(int(np.floor(min(p0[1], p1[1], p2[1]))), 0); maxy = min(int(np.ceil(max(p0[1], p1[1], p2[1]))), S - 1)
        if maxx < minx or maxy < miny: continue
        xs, ys = np.meshgrid(np.arange(minx, maxx + 1), np.arange(miny, maxy + 1))
        v0 = p1 - p0; v1 = p2 - p0; d00 = v0 @ v0; d01 = v0 @ v1; d11 = v1 @ v1
        den = d00 * d11 - d01 * d01
        if abs(den) < 1e-9: continue
        wx = xs + 0.5 - p0[0]; wy = ys + 0.5 - p0[1]
        d20 = wx * v0[0] + wy * v0[1]; d21 = wx * v1[0] + wy * v1[1]
        vb = (d11 * d20 - d01 * d21) / den; wb = (d00 * d21 - d01 * d20) / den; ub = 1 - vb - wb
        ins = (ub >= -0.001) & (vb >= -0.001) & (wb >= -0.001)
        if not ins.any(): continue
        px = xs[ins]; py = ys[ins]
        pos[py, px] = ub[ins, None] * a0 + vb[ins, None] * a1 + wb[ins, None] * a2
        nrm[py, px] = FN[ti]; filled[py, px] = True
    return pos, nrm, filled


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("scan_dir"); ap.add_argument("--res", type=int, default=4096)
    ap.add_argument("--decimate", type=float, default=0.5, help="keep this fraction of triangles (0=off)")
    ap.add_argument("--smooth", type=int, default=40)
    ap.add_argument("--maxdist", type=float, default=4.0); ap.add_argument("--margin", type=float, default=0.015)
    args = ap.parse_args(); d, S = args.scan_dir, args.res

    mesh = o3d.io.read_triangle_mesh(os.path.join(d, "mesh.ply"))
    n0 = len(mesh.triangles)
    if args.smooth > 0:
        mesh = mesh.filter_smooth_taubin(number_of_iterations=args.smooth)
    if 0 < args.decimate < 1:
        mesh = mesh.simplify_quadric_decimation(int(n0 * args.decimate))
    mesh.remove_degenerate_triangles(); mesh.remove_unreferenced_vertices(); mesh.compute_vertex_normals()
    V0 = np.asarray(mesh.vertices); F0 = np.asarray(mesh.triangles)
    print(f"[pro] mesh {n0:,} -> {len(F0):,} tris (smooth {args.smooth}, decimate {args.decimate})")

    vmapping, indices, uvs = xatlas.parametrize(V0, F0)
    V = V0[vmapping]; F = indices.astype(np.int64); UV = uvs
    print(f"[pro] UV unwrap -> {len(V):,}v / {len(F):,}f, atlas {S}x{S}")

    # raycasting scene in UNITY space (cameras are in Unity space)
    Vu = V.copy(); Vu[:, 2] *= -1
    legacy = o3d.geometry.TriangleMesh(o3d.utility.Vector3dVector(Vu), o3d.utility.Vector3iVector(F))
    scene = o3d.t.geometry.RaycastingScene()
    scene.add_triangles(o3d.t.geometry.TriangleMesh.from_legacy(legacy))

    cams = json.load(open(os.path.join(d, "cameras.json"))); C = []
    for c in cams:
        p = os.path.join(d, c["file"])
        if not os.path.exists(p): continue
        C.append(dict(pos=np.array(c["pos"], float), iq=conj(np.array(c["rot"], float)),
                      f=np.array(c["focal"], float), pp=np.array(c["principal"], float),
                      crop=np.array(c["crop"], float), path=p))   # load image lazily to avoid OOM
    print(f"[pro] {len(C)} keyframes")

    pos, nrm, filled = rasterize_atlas(V, F, UV, S)
    idx = np.where(filled); M = len(idx[0]); print(f"[pro] {M:,} texels")
    Pe = pos[idx]; Pu = Pe.copy(); Pu[:, 2] *= -1
    Nu = nrm[idx].copy(); Nu[:, 2] *= -1; Nu /= (np.linalg.norm(Nu, axis=1, keepdims=True) + 1e-9)

    best_w = np.zeros(M, np.float32); best_col = np.full((M, 3), 0.5, np.float32); m = args.margin
    for ci, cam in enumerate(C):
        cc = qrot(cam["iq"], Pu - cam["pos"]); z = cc[:, 2]
        with np.errstate(divide="ignore", invalid="ignore"):
            u = (cc[:, 0] / z * cam["f"][0] + cam["pp"][0] - cam["crop"][0]) / cam["crop"][2]
            v = (cc[:, 1] / z * cam["f"][1] + cam["pp"][1] - cam["crop"][1]) / cam["crop"][3]
        viewdir = cam["pos"] - Pu; dist = np.linalg.norm(viewdir, axis=1)
        front = np.abs(np.einsum("ij,ij->i", Nu, viewdir / (dist[:, None] + 1e-9)))
        cand = (z > 0.05) & (u > m) & (u < 1 - m) & (v > m) & (v < 1 - m) & (dist < args.maxdist) & (front > 0.2)
        if not cand.any(): continue
        ci_idx = np.where(cand)[0]
        # occlusion: ray from camera toward texel; if it hits something closer, skip
        org = np.broadcast_to(cam["pos"].astype(np.float32), (len(ci_idx), 3))
        dirn = (Pu[ci_idx] - cam["pos"]).astype(np.float32)
        dn = np.linalg.norm(dirn, axis=1, keepdims=True); dirn /= (dn + 1e-9)
        rays = o3d.core.Tensor(np.hstack([org, dirn]), dtype=o3d.core.Dtype.Float32)
        thit = scene.cast_rays(rays)["t_hit"].numpy()
        vis = thit > (dn[:, 0] - 0.05)                       # not occluded (allow 5cm self tolerance)
        keep = ci_idx[vis]
        if len(keep) == 0: continue
        img = np.asarray(Image.open(cam["path"]).convert("RGB"), np.float32) / 255.0
        H, W = img.shape[:2]
        px = np.clip((u[keep] * W).astype(int), 0, W - 1); py = np.clip((v[keep] * H).astype(int), 0, H - 1)
        # sharp soft-winner weights: best view dominates (less blur) but transitions stay smooth
        cu = 1 - np.abs(u[keep] - 0.5) * 2; cv = 1 - np.abs(v[keep] - 0.5) * 2
        wgt = front[keep] * np.clip(cu * cv, 0.02, 1) / (dist[keep] + 0.2)
        col = img[py, px]
        # winner-take-all: each texel keeps the single best view -> sharp, no blur from misaligned poses
        better = wgt > best_w[keep]
        upd = keep[better]
        best_w[upd] = wgt[better]; best_col[upd] = col[better]
        if (ci + 1) % 25 == 0: print(f"[pro]   kf {ci+1}/{len(C)}", flush=True)

    out = best_col; good = best_w > 1e-6
    atlas = np.zeros((S, S, 3), np.float32); atlas[idx] = out
    cov = np.zeros((S, S), bool); cov[idx[0][good], idx[1][good]] = True
    print(f"[pro] textured {good.sum():,}/{M:,} texels ({100*good.mean():.1f}%)")

    # dilate to fill seams
    a = (np.clip(atlas, 0, 1) * 255).astype(np.uint8); mm = cov.copy()
    for _ in range(6):
        for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1), (1, 1), (-1, -1)):
            sh = np.roll(mm, (dy, dx), (0, 1)); shc = np.roll(a, (dy, dx), (0, 1)); take = sh & ~mm
            a[take] = shc[take]; mm |= take
    Image.fromarray(np.flipud(a)).save(os.path.join(d, "atlas.png"))   # flipud: OBJ v-origin bottom

    base = os.path.join(d, "textured_pro")
    with open(base + ".mtl", "w") as mt:
        mt.write("newmtl atlas\nKd 1 1 1\nmap_Kd atlas.png\n")
    with open(base + ".obj", "w") as ob:
        ob.write("mtllib textured_pro.mtl\nusemtl atlas\n")
        for p in V: ob.write(f"v {p[0]:.4f} {p[1]:.4f} {p[2]:.4f}\n")
        for t in UV: ob.write(f"vt {t[0]:.5f} {t[1]:.5f}\n")
        for f in F: ob.write(f"f {f[0]+1}/{f[0]+1} {f[1]+1}/{f[1]+1} {f[2]+1}/{f[2]+1}\n")
    print(f"[pro] wrote {base}.obj + atlas.png")


if __name__ == "__main__":
    main()
