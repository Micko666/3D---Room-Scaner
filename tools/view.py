#!/usr/bin/env python3
"""
RoomScan viewer — open any scan (.obj / .ply, mesh or point cloud) in an interactive
3D window. Orbit = left-drag, zoom = scroll, pan = right/ctrl-drag.  (Like the in-app
viewer on the phone, but on the PC.)  Works for both Quest meshes and phone point clouds.

Usage:
    python view.py scan.obj
    python view.py roomscan_20260625.ply
    python view.py            # opens the newest scan in ../quest_scans or current dir

Requires:  pip install open3d numpy
"""
import glob
import os
import sys

try:
    import open3d as o3d
except ImportError:
    sys.exit("Open3D not installed. Run:  pip install open3d numpy")


def newest_scan():
    candidates = []
    for root in ("quest_scans", "../quest_scans", "scans", "../scans", "."):
        candidates += glob.glob(os.path.join(root, "**", "*.obj"), recursive=True)
        candidates += glob.glob(os.path.join(root, "**", "*.ply"), recursive=True)
    return max(candidates, key=os.path.getmtime) if candidates else None


def load(path):
    """Return a geometry: a triangle mesh if the file has faces, else a point cloud."""
    mesh = o3d.io.read_triangle_mesh(path)
    if len(mesh.triangles) > 0:
        mesh.compute_vertex_normals()
        if not mesh.has_vertex_colors():
            mesh.paint_uniform_color([0.75, 0.78, 0.82])
        return mesh, "mesh", len(mesh.vertices), len(mesh.triangles)
    pcd = o3d.io.read_point_cloud(path)
    return pcd, "point cloud", len(pcd.points), 0


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else newest_scan()
    if not path or not os.path.exists(path):
        sys.exit("No scan found. Pass a .obj/.ply path, e.g.  python view.py scan.obj")

    geom, kind, n, tris = load(path)
    print(f"[view] {path}")
    print(f"[view] {kind}: {n:,} vertices" + (f", {tris:,} triangles" if tris else ""))

    axes = o3d.geometry.TriangleMesh.create_coordinate_frame(size=0.5)
    o3d.visualization.draw_geometries(
        [geom, axes],
        window_name=f"RoomScan — {os.path.basename(path)}",
        width=1280, height=800, mesh_show_back_face=True,
    )


if __name__ == "__main__":
    main()
