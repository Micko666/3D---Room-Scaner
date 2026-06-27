#!/usr/bin/env python3
"""
ReconStudio backend: Quest <-> PC reconstruction pipeline.
Fast ops (devices/list/validate/pull) are importable; heavy ops (sfm/brush) also run as a CLI
subprocess so the UI can stream their logs.  Workspace is a NO-SPACE path (Brush/COLMAP require it).
"""
import argparse, glob, json, os, shutil, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
PROJECT = os.path.abspath(os.path.join(HERE, "..", ".."))
PKG = "com.DefaultCompany.QuestRoomScan"
REMOTE = f"/sdcard/Android/data/{PKG}/files"
WORK = r"C:\reconstudio"                                   # no-space workspace
BRUSH = os.path.join(PROJECT, "tools", "brush", "brush_app.exe")

def find_adb():
    for c in (r"C:\Users\djuro\AppData\Local\Android\Sdk\platform-tools\adb.exe", shutil.which("adb")):
        if c and os.path.exists(c): return c
    return "adb"
ADB = find_adb()

def _run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, text=True, **kw)

def _fresh(path):
    """Make an empty dir, robust to Windows' async deletion + locked files."""
    shutil.rmtree(path, ignore_errors=True)
    for _ in range(30):
        if not os.path.exists(path): break
        time.sleep(0.1)
    os.makedirs(path, exist_ok=True)

# ---------- device + scan listing ----------
def adb_devices():
    r = _run([ADB, "devices"])
    out = []
    for ln in r.stdout.splitlines()[1:]:
        ln = ln.strip()
        if ln.endswith("\tdevice"):
            s = ln.split("\t")[0]
            out.append({"serial": s, "kind": "wifi" if ":" in s else "usb"})
    return out

def _sh(device, *args):
    return _run([ADB, "-s", device, "shell", *args]).stdout

def list_scans(device, limit=15):
    names = [l.strip().replace("\r", "") for l in _sh(device, "ls", "-t", REMOTE).splitlines()
             if l.strip().startswith("scan_")]
    scans = []
    for n in names[:limit]:
        meta = {}
        try:
            txt = _sh(device, "cat", f"{REMOTE}/{n}/scan_metadata.json")
            meta = json.loads(txt) if txt.strip().startswith("{") else {}
        except Exception:
            pass
        imgs = meta.get("images")
        if imgs is None:
            imgs = len([x for x in _sh(device, "ls", f"{REMOTE}/{n}/images").splitlines() if x.strip().endswith(".jpg")])
        scans.append({"name": n, "images": imgs, "rejected": meta.get("rejected", "?"),
                      "coverage": meta.get("coverage_pct_est", "?"), "duration": meta.get("duration_s", "?")})
    return scans

def pull_scan(device, scan, log=print):
    dest = os.path.join(WORK, scan)
    os.makedirs(WORK, exist_ok=True)
    if os.path.exists(dest): shutil.rmtree(dest, ignore_errors=True)
    log(f"[pull] {scan} -> {dest}")
    p = subprocess.Popen([ADB, "-s", device, "pull", f"{REMOTE}/{scan}", WORK],
                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    for ln in p.stdout: log(ln.rstrip())
    p.wait()
    return dest

# ---------- validate ----------
def validate(scan_dir, log=print):
    r = _run([sys.executable, os.path.join(PROJECT, "tools", "validate_scan_package.py"), scan_dir])
    for ln in (r.stdout + r.stderr).splitlines(): log(ln)
    return r.returncode == 0

# ---------- SfM (pycolmap) ----------
def run_sfm(scan_dir, log=print):
    import pycolmap
    img = os.path.join(scan_dir, "images")
    work = os.path.join(scan_dir, "colmap"); _fresh(work)
    db = os.path.join(work, "database.db"); sparse = os.path.join(work, "sparse"); os.makedirs(sparse, exist_ok=True)
    n_img = len(glob.glob(os.path.join(img, "*.jpg")))
    log(f"[sfm] {n_img} images — extracting features (CPU)…")
    pycolmap.extract_features(db, img, camera_mode=pycolmap.CameraMode.SINGLE)
    if n_img > 150:
        log("[sfm] sequential matching…"); pycolmap.match_sequential(db)
    else:
        log("[sfm] exhaustive matching…"); pycolmap.match_exhaustive(db)
    log("[sfm] incremental mapping…")
    recs = pycolmap.incremental_mapping(db, img, sparse)
    if not recs:
        log("[sfm] FAILED — no model (too little overlap). Capture more angles/overlap."); return None
    models = list(recs.values()) if hasattr(recs, "values") else list(recs)
    rec = max(models, key=lambda r: r.num_reg_images())          # mapping can split the scene — keep the LARGEST model
    rec.write(os.path.join(sparse, "0"))                          # make Brush use the largest model
    log(f"[sfm] {len(models)} model(s); using largest: {rec.num_reg_images()}/{n_img} cameras, {len(rec.points3D)} points")
    return rec.num_reg_images()

# ---------- Brush gaussian-splat ----------
def run_brush(scan_dir, steps=6000, res=720, max_splats=600000, log=print):
    sp = os.path.join(scan_dir, "splat_data"); _fresh(sp)
    os.makedirs(os.path.join(sp, "images"), exist_ok=True); os.makedirs(os.path.join(sp, "sparse", "0"), exist_ok=True)
    for f in glob.glob(os.path.join(scan_dir, "images", "*.jpg")): shutil.copy(f, os.path.join(sp, "images"))
    src0 = os.path.join(scan_dir, "colmap", "sparse", "0")
    if not os.path.isdir(src0): src0 = os.path.join(scan_dir, "colmap", "sparse")
    for f in glob.glob(os.path.join(src0, "*.bin")): shutil.copy(f, os.path.join(sp, "sparse", "0"))
    out = os.path.join(scan_dir, "splat"); os.makedirs(out, exist_ok=True)
    log(f"[brush] training {steps} steps @ {res}px, max {max_splats} splats…")
    p = subprocess.Popen([BRUSH, sp, "--max-resolution", str(res), "--max-splats", str(max_splats),
                          "--total-steps", str(steps), "--export-every", str(max(2000, steps // 3)),
                          "--export-path", out, "--export-name", "splat_{iter}.ply"],
                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    for ln in p.stdout: log(ln.rstrip())
    p.wait()
    plys = sorted(glob.glob(os.path.join(out, "splat_*.ply")), key=os.path.getmtime)
    return plys[-1] if plys else None

def open_viewer(ply):
    subprocess.Popen([BRUSH, ply, "--with-viewer"])

def reconstruct(scan_dir, steps, res, max_splats, log=print):
    log("=== VALIDATE ===");
    if not validate(scan_dir, log): log("validation FAILED — aborting"); return None
    log("=== COLMAP SfM ===")
    if run_sfm(scan_dir, log) is None: return None
    log("=== BRUSH GAUSSIAN SPLAT ===")
    ply = run_brush(scan_dir, steps, res, max_splats, log)
    log(f"=== DONE === splat: {ply}")
    return ply

# ---------- CLI (used by the UI to stream heavy steps) ----------
def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd")
    sub.add_parser("devices")
    p = sub.add_parser("list"); p.add_argument("--device", required=True)
    p = sub.add_parser("reconstruct"); p.add_argument("--dir", required=True)
    p.add_argument("--steps", type=int, default=6000); p.add_argument("--res", type=int, default=720)
    p.add_argument("--max-splats", type=int, default=600000)
    a = ap.parse_args()
    if a.cmd == "devices": print(json.dumps(adb_devices()))
    elif a.cmd == "list": print(json.dumps(list_scans(a.device)))
    elif a.cmd == "reconstruct":
        def log(m): print(m, flush=True)
        reconstruct(a.dir, a.steps, a.res, a.max_splats, log)
    else: ap.print_help()

if __name__ == "__main__":
    main()
