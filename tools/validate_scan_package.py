#!/usr/bin/env python3
"""
Validate a Quest scan package before offline reconstruction.
Checks structure, that every camera frame has an existing image + a finite pose, and that
intrinsics are sane. Exits non-zero on hard failures.

Usage: python tools/validate_scan_package.py quest_scans/scan_YYYYMMDD_HHMMSS
"""
import json, os, sys, math

def fail(msg): print(f"  [X]  {msg}"); return False
def ok(msg):   print(f"  [OK] {msg}"); return True

def main():
    if len(sys.argv) < 2: sys.exit("usage: validate_scan_package.py <scan_dir>")
    d = sys.argv[1]
    print(f"[validate] {d}")
    hard_ok = True

    # required files
    for f in ("cameras.json", "intrinsics.json", "poses.json", "scan_metadata.json"):
        if os.path.exists(os.path.join(d, f)):
            ok(f"{f} present")
        else:
            fail(f"{f} present"); hard_ok = False
    img_dir = os.path.join(d, "images")
    if not os.path.isdir(img_dir): hard_ok = fail("images/ folder missing") and hard_ok
    imgs = sorted(f for f in os.listdir(img_dir)) if os.path.isdir(img_dir) else []
    jpgs = [f for f in imgs if f.lower().endswith((".jpg", ".jpeg", ".png"))]
    (ok if len(jpgs) >= 20 else fail)(f"{len(jpgs)} images (>=20 recommended for SfM)")
    if len(jpgs) < 8: hard_ok = False

    # intrinsics
    try:
        intr = json.load(open(os.path.join(d, "intrinsics.json")))
        for k in ("width", "height", "fx", "fy", "cx", "cy"):
            if k not in intr: raise KeyError(k)
        ok(f"intrinsics: {intr['width']}x{intr['height']} fx={intr['fx']:.1f} cx={intr['cx']:.1f}")
        if not (0 < intr["cx"] < intr["width"] and 0 < intr["cy"] < intr["height"]):
            hard_ok = fail("principal point outside image") and hard_ok
    except Exception as e:
        hard_ok = fail(f"intrinsics.json invalid: {e}") and hard_ok

    # cameras.json: a finite pose + existing image for every frame
    try:
        cam = json.load(open(os.path.join(d, "cameras.json")))
        frames = cam.get("frames", cam if isinstance(cam, list) else [])
        ok(f"cameras.json: {len(frames)} frames")
        miss_img = miss_pose = bad_pose = 0
        for fr in frames:
            ip = os.path.join(d, fr["file"])
            if not os.path.exists(ip): miss_img += 1
            t = fr.get("transform") or fr.get("pos")
            if t is None: miss_pose += 1; continue
            vals = fr["transform"] if "transform" in fr else (fr["pos"] + fr.get("quat_xyzw", []))
            if any((v is None or math.isnan(v) or math.isinf(v)) for v in vals): bad_pose += 1
        (ok if miss_img == 0 else fail)(f"{len(frames)-miss_img}/{len(frames)} images exist on disk")
        (ok if miss_pose == 0 else fail)(f"{len(frames)-miss_pose}/{len(frames)} frames have a pose")
        (ok if bad_pose == 0 else fail)(f"{len(frames)-bad_pose}/{len(frames)} poses finite")
        if miss_img or miss_pose or bad_pose or len(frames) != len(jpgs): hard_ok = False
        if len(frames) != len(jpgs):
            fail(f"frame count {len(frames)} != image count {len(jpgs)}")
    except Exception as e:
        hard_ok = fail(f"cameras.json invalid: {e}") and hard_ok

    # depth (optional)
    dep = os.path.join(d, "depth")
    n_dep = len([f for f in os.listdir(dep)]) if os.path.isdir(dep) else 0
    ok(f"depth frames: {n_dep} (optional)")

    print("[validate] RESULT:", "PASS - ready for COLMAP / RealityCapture / Nerfstudio" if hard_ok else "FAIL")
    sys.exit(0 if hard_ok else 1)

if __name__ == "__main__":
    main()
