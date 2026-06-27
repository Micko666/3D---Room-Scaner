#!/usr/bin/env python3
"""
RoomScan 3D — point cloud -> watertight textured mesh.

Takes the colored .ply the phone produced and reconstructs a surface mesh using
Poisson reconstruction (the same family of algorithm Polycam uses server-side),
then writes engine-ready files: .ply, .obj (+ .mtl) and .glb.

Usage:
    python reconstruct.py scan.ply
    python reconstruct.py scan.ply --out room --depth 10 --voxel 0.01
    python reconstruct.py scan.ply --engine unreal      # Z-up, centimeters
    python reconstruct.py scan.ply --engine unity       # Y-up, meters (default)

Requires:  pip install -r requirements.txt   (Open3D + NumPy)
Open3D installs cleanly on Python 3.10/3.11; on 3.12 use a 3.11 venv if pip fails.
"""

import argparse
import os
import sys

import numpy as np

try:
    import open3d as o3d
except ImportError:
    sys.exit("Open3D is not installed. Run:  pip install -r requirements.txt")


def log(msg):
    print(f"[reconstruct] {msg}", flush=True)


def load_cloud(path):
    log(f"Loading {path}")
    pcd = o3d.io.read_point_cloud(path)
    if len(pcd.points) == 0:
        sys.exit("Point cloud is empty.")
    log(f"  {len(pcd.points):,} points")
    return pcd


def clean(pcd, voxel):
    if voxel and voxel > 0:
        pcd = pcd.voxel_down_sample(voxel)
        log(f"Voxel downsample @ {voxel} m -> {len(pcd.points):,} points")
    # Drop sparse noise floating in the air.
    pcd, _ = pcd.remove_statistical_outlier(nb_neighbors=20, std_ratio=2.0)
    log(f"Outlier removal -> {len(pcd.points):,} points")
    return pcd


def estimate_normals(pcd, radius):
    log("Estimating normals")
    pcd.estimate_normals(
        search_param=o3d.geometry.KDTreeSearchParamHybrid(radius=radius, max_nn=30)
    )
    pcd.orient_normals_consistent_tangent_plane(k=30)
    return pcd


def poisson(pcd, depth, density_quantile):
    log(f"Poisson reconstruction (depth={depth})")
    mesh, densities = o3d.geometry.TriangleMesh.create_from_point_cloud_poisson(
        pcd, depth=depth, linear_fit=True
    )
    # Poisson invents geometry in unobserved regions; trim the lowest-density slice.
    densities = np.asarray(densities)
    if density_quantile > 0:
        thresh = np.quantile(densities, density_quantile)
        keep = densities > thresh
        mesh.remove_vertices_by_mask(~keep)
        log(f"Trimmed low-density vertices (<q{density_quantile}) -> "
            f"{len(mesh.vertices):,} vertices")
    mesh.remove_degenerate_triangles()
    mesh.remove_duplicated_triangles()
    mesh.remove_duplicated_vertices()
    mesh.remove_non_manifold_edges()
    mesh.compute_vertex_normals()
    return mesh


def to_engine(mesh, engine):
    """Convert ARCore's Y-up / meter space into the target engine's convention."""
    if engine == "unreal":
        # Y-up meters -> Z-up centimeters.
        v = np.asarray(mesh.vertices)
        v = v[:, [0, 2, 1]] * 100.0   # swap Y/Z, m -> cm
        mesh.vertices = o3d.utility.Vector3dVector(v)
        mesh.compute_vertex_normals()
        log("Converted to Unreal space (Z-up, cm)")
    else:
        log("Kept Unity/Blender space (Y-up, m)")
    return mesh


def save(mesh, out_base):
    outputs = []
    ply = out_base + ".ply"
    o3d.io.write_triangle_mesh(ply, mesh, write_vertex_colors=True)
    outputs.append(ply)

    obj = out_base + ".obj"
    o3d.io.write_triangle_mesh(obj, mesh, write_vertex_colors=True)
    outputs.append(obj)

    glb = out_base + ".glb"
    try:
        o3d.io.write_triangle_mesh(glb, mesh)
        outputs.append(glb)
    except Exception as e:  # some Open3D builds lack glTF writer
        log(f"GLB export skipped ({e})")

    for o in outputs:
        size = os.path.getsize(o) / 1024.0
        log(f"  wrote {o}  ({size:,.0f} KB)")
    return outputs


def main():
    ap = argparse.ArgumentParser(description="Point cloud -> textured mesh")
    ap.add_argument("input", help="input .ply point cloud from the phone")
    ap.add_argument("--out", default=None, help="output base name (no extension)")
    ap.add_argument("--depth", type=int, default=10,
                    help="Poisson octree depth; higher = more detail (8-12). Default 10")
    ap.add_argument("--voxel", type=float, default=0.0,
                    help="optional pre-downsample voxel size in meters (e.g. 0.01)")
    ap.add_argument("--normal-radius", type=float, default=0.1,
                    help="normal estimation radius in meters. Default 0.1")
    ap.add_argument("--trim", type=float, default=0.04,
                    help="density quantile to trim (0-1). Default 0.04")
    ap.add_argument("--engine", choices=["unity", "unreal"], default="unity",
                    help="target coordinate system. Default unity (Y-up, m)")
    args = ap.parse_args()

    out_base = args.out or os.path.splitext(args.input)[0] + "_mesh"

    pcd = load_cloud(args.input)
    pcd = clean(pcd, args.voxel)
    pcd = estimate_normals(pcd, args.normal_radius)
    mesh = poisson(pcd, args.depth, args.trim)
    mesh = to_engine(mesh, args.engine)
    save(mesh, out_base)
    log("Done. Import the .obj or .glb into Unity/Unreal.")


if __name__ == "__main__":
    main()
