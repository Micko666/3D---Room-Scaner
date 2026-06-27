"""Analyze a colored scan + render offscreen PNGs so we can actually see it.
Usage: python tools/inspect_scan.py quest_scans/roomscan_XXXX.ply
"""
import sys, os
import numpy as np
import open3d as o3d

path = sys.argv[1] if len(sys.argv) > 1 else "quest_scans/roomscan_20260626_092223.ply"
mesh = o3d.io.read_triangle_mesh(path)
mesh.compute_vertex_normals()
v = np.asarray(mesh.vertices)
c = np.asarray(mesh.vertex_colors)
print(f"file: {path}")
print(f"verts: {len(v)}  tris: {len(np.asarray(mesh.triangles))}")
print(f"bbox min: {v.min(0)}")
print(f"bbox max: {v.max(0)}")
print(f"size (m): {v.max(0)-v.min(0)}")
if len(c):
    print(f"color mean: {c.mean(0)}  std: {c.std(0)}")
    # how many verts are basically gray/unpainted (very low saturation) vs colored
    mx = c.max(1); mn = c.min(1)
    sat = np.where(mx > 0, (mx-mn)/np.maximum(mx,1e-6), 0)
    print(f"mean brightness: {c.mean():.3f}  mean saturation: {sat.mean():.3f}")
    painted = (c.sum(1) > 0.02)
    print(f"painted verts (non-black): {painted.sum()}/{len(c)} = {100*painted.mean():.1f}%")

# offscreen render from a few angles
os.makedirs("quest_scans/renders", exist_ok=True)
try:
    renderer = o3d.visualization.rendering.OffscreenRenderer(900, 700)
    mat = o3d.visualization.rendering.MaterialRecord()
    mat.shader = "defaultLit"
    renderer.scene.add_geometry("m", mesh, mat)
    renderer.scene.set_background([0.1,0.1,0.12,1])
    bounds = mesh.get_axis_aligned_bounding_box()
    center = bounds.get_center()
    ext = bounds.get_extent()
    r = np.linalg.norm(ext)
    for i,(dx,dy,dz) in enumerate([(0,0.3,1),(1,0.3,0.2),(0,1,0.05),(-1,0.4,-1)]):
        eye = center + np.array([dx,dy,dz])/np.linalg.norm([dx,dy,dz]) * r
        renderer.scene.camera.look_at(center, eye, [0,1,0])
        img = renderer.render_to_image()
        out = f"quest_scans/renders/view_{i}.png"
        o3d.io.write_image(out, img)
        print("wrote", out)
except Exception as e:
    print("offscreen render failed:", e)
