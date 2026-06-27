#!/usr/bin/env python3
"""
Gaussian Splatting from a Quest scan package via Nerfstudio (Splatfacto).

Default path (robust): run COLMAP through `ns-process-data` to recover poses from the images, then
`ns-train splatfacto`. Convention-independent — does not rely on Quest pose accuracy.

Experimental fast path (--from-poses): build a nerfstudio transforms.json directly from our
cameras.json (Quest poses), skipping COLMAP. Faster but depends on the pose/convention being right.

Usage:
    python tools/run_splatfacto.py quest_scans/scan_XXXX            # COLMAP + splatfacto (recommended)
    python tools/run_splatfacto.py quest_scans/scan_XXXX --from-poses
Needs Nerfstudio installed (https://docs.nerf.studio) + CUDA GPU. Export the splat with:
    ns-export gaussian-splat --load-config <config.yml> --output-dir <out>
"""
import argparse, json, os, shutil, subprocess, sys

def run(cmd):
    print("  $", " ".join(str(c) for c in cmd))
    if subprocess.run(cmd).returncode != 0: sys.exit(f"command failed: {cmd[0]}")

def from_poses(d, out):
    import numpy as np
    os.makedirs(os.path.join(out, "images"), exist_ok=True)
    intr = json.load(open(os.path.join(d, "intrinsics.json")))
    cam = json.load(open(os.path.join(d, "cameras.json"))); frames = cam.get("frames", [])
    # Unity cam-to-world (LH, X-right Y-up Z-forward) -> nerfstudio/OpenGL (RH, X-right Y-up Z-back).
    # Flip camera Y & Z, and world Z. If the splat comes out mirrored/upside down, flip the signs below.
    flipC = np.diag([1.0, -1.0, -1.0, 1.0])
    flipW = np.diag([1.0, 1.0, -1.0, 1.0])
    out_frames = []
    for fr in frames:
        m = np.array(fr["transform"], dtype=float).reshape(4, 4)
        c2w = flipW @ m @ flipC
        shutil.copy(os.path.join(d, fr["file"]), os.path.join(out, "images", os.path.basename(fr["file"])))
        out_frames.append({"file_path": "images/" + os.path.basename(fr["file"]),
                           "transform_matrix": c2w.tolist()})
    tj = {"camera_model": "OPENCV", "fl_x": intr["fx"], "fl_y": intr["fy"],
          "cx": intr["cx"], "cy": intr["cy"], "w": intr["width"], "h": intr["height"],
          "k1": 0, "k2": 0, "p1": 0, "p2": 0, "frames": out_frames}
    json.dump(tj, open(os.path.join(out, "transforms.json"), "w"), indent=1)
    print(f"[splat] wrote {out}/transforms.json ({len(out_frames)} frames)  [experimental convention]")

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("scan_dir"); ap.add_argument("--from-poses", action="store_true")
    args = ap.parse_args()
    d = os.path.abspath(args.scan_dir)
    nerf = os.path.join(d, "nerf")
    if not shutil.which("ns-train"):
        print("Nerfstudio not found (ns-train). Install: https://docs.nerf.studio")
    if args.from_poses:
        from_poses(d, nerf)
    else:
        if not shutil.which("ns-process-data"): sys.exit("ns-process-data not found — install Nerfstudio.")
        run(["ns-process-data", "images", "--data", os.path.join(d, "images"), "--output-dir", nerf])
    run(["ns-train", "splatfacto", "--data", nerf])
    print("[splat] training started. After it converges, export:")
    print("        ns-export gaussian-splat --load-config outputs/.../config.yml --output-dir", os.path.join(d, "splat"))

if __name__ == "__main__":
    main()
