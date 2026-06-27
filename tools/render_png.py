"""Render colored mesh vertices to PNGs via matplotlib (works headless)."""
import sys, os, numpy as np
import open3d as o3d
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

path = sys.argv[1] if len(sys.argv) > 1 else "quest_scans/roomscan_20260626_092223.ply"
mesh = o3d.io.read_triangle_mesh(path)
v = np.asarray(mesh.vertices); c = np.asarray(mesh.vertex_colors)
c = np.clip(c, 0, 1)
os.makedirs("quest_scans/renders", exist_ok=True)

def shot(elev, azim, name):
    fig = plt.figure(figsize=(8,7)); ax = fig.add_subplot(111, projection="3d")
    ax.scatter(v[:,0], v[:,2], v[:,1], c=c, s=3, depthshade=False)
    ax.view_init(elev=elev, azim=azim)
    ax.set_box_aspect((np.ptp(v[:,0]), np.ptp(v[:,2]), np.ptp(v[:,1])))
    ax.set_axis_off(); fig.patch.set_facecolor("#1a1a20")
    out=f"quest_scans/renders/{name}.png"; plt.savefig(out, dpi=90, facecolor="#1a1a20", bbox_inches="tight"); plt.close()
    print("wrote", out)

shot(20, 45, "persp")
shot(85, 0, "top")
shot(5, 0, "front")
