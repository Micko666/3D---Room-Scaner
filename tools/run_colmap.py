#!/usr/bin/env python3
"""
Photogrammetry from a Quest scan package using COLMAP (+ optional OpenMVS for a textured mesh).
COLMAP recovers camera poses from the images themselves (SfM), seeded with our PINHOLE intrinsics —
this is convention-independent and robust, so it does not depend on the Quest pose accuracy.

Usage:
    python tools/run_colmap.py quest_scans/scan_XXXX [--dense] [--matcher sequential|exhaustive]

Needs COLMAP on PATH (https://colmap.github.io). --dense also needs CUDA. For a textured mesh,
feed the COLMAP sparse model to OpenMVS (see README_PROCESSING.md).
"""
import argparse, json, os, shutil, subprocess, sys

def run(cmd):
    print("  $", " ".join(cmd));
    r = subprocess.run(cmd)
    if r.returncode != 0: sys.exit(f"command failed: {cmd[0]}")

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("scan_dir")
    ap.add_argument("--dense", action="store_true")
    ap.add_argument("--matcher", default="sequential", choices=["sequential", "exhaustive"])
    args = ap.parse_args()
    d = os.path.abspath(args.scan_dir)
    colmap = shutil.which("colmap")
    if not colmap:
        sys.exit("COLMAP not found on PATH. Install from https://colmap.github.io and re-run.")

    images = os.path.join(d, "images")
    work = os.path.join(d, "colmap")
    os.makedirs(work, exist_ok=True)
    db = os.path.join(work, "database.db")
    sparse = os.path.join(work, "sparse"); os.makedirs(sparse, exist_ok=True)

    intr = json.load(open(os.path.join(d, "intrinsics.json")))
    cam_params = f"{intr['fx']},{intr['fy']},{intr['cx']},{intr['cy']}"
    print(f"[colmap] PINHOLE prior {intr['width']}x{intr['height']}  {cam_params}")

    run([colmap, "feature_extractor", "--database_path", db, "--image_path", images,
         "--ImageReader.camera_model", "PINHOLE",
         "--ImageReader.single_camera", "1",
         "--ImageReader.camera_params", cam_params])
    matcher = "sequential_matcher" if args.matcher == "sequential" else "exhaustive_matcher"
    run([colmap, matcher, "--database_path", db])
    run([colmap, "mapper", "--database_path", db, "--image_path", images, "--output_path", sparse])

    model0 = os.path.join(sparse, "0")
    if not os.path.isdir(model0):
        sys.exit("[colmap] mapping produced no model — likely too few/poor images. Capture more overlap & angles.")
    # report registered cameras
    run([colmap, "model_converter", "--input_path", model0, "--output_path", model0, "--output_type", "TXT"])
    try:
        n = sum(1 for ln in open(os.path.join(model0, "images.txt")) if ln.strip() and not ln.startswith("#")) // 2
        print(f"[colmap] ✅ registered {n} cameras  ->  {model0}")
    except Exception:
        pass

    if args.dense:
        dense = os.path.join(work, "dense"); os.makedirs(dense, exist_ok=True)
        run([colmap, "image_undistorter", "--image_path", images, "--input_path", model0,
             "--output_path", dense, "--output_type", "COLMAP"])
        run([colmap, "patch_match_stereo", "--workspace_path", dense])
        run([colmap, "stereo_fusion", "--workspace_path", dense,
             "--output_path", os.path.join(dense, "fused.ply")])
        print(f"[colmap] ✅ dense cloud -> {os.path.join(dense, 'fused.ply')}")
        print("[colmap] for a textured mesh, run OpenMVS on the dense workspace (see README_PROCESSING.md)")
    else:
        print("[colmap] sparse done. Re-run with --dense for a dense point cloud, or load the sparse model in RealityCapture/OpenMVS.")

if __name__ == "__main__":
    main()
