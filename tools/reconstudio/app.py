import os, sys, glob, json, subprocess
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import streamlit as st
import pipeline as P

st.set_page_config(page_title="ReconStudio", layout="wide")
st.title("🛰️ ReconStudio — Quest → Gaussian Splat")
st.caption("Capture on Quest 3 → pull → validate → COLMAP → Brush Gaussian Splat. One click each.")

ss = st.session_state
for k, v in dict(devices=[], device=None, scans=[], pulled=None, vlog=None, vok=None, ply=None).items():
    ss.setdefault(k, v)

# ---------------- 1. Connect ----------------
st.header("1 · Connect Quest")
c1, c2 = st.columns([1, 3])
if c1.button("🔌 Detect Quest", use_container_width=True):
    ss.devices = P.adb_devices(); ss.scans = []
if ss.devices:
    ss.device = c2.selectbox("Device", [f"{d['serial']}  ({d['kind']})" for d in ss.devices]).split()[0]
    c2.success(f"Connected: {ss.device}")
else:
    c2.info("Connect Quest (USB cable, or WiFi via `adb connect <ip>:5555`), then Detect.")

# ---------------- 2. Scans ----------------
if ss.device:
    st.header("2 · Scans on device")
    if st.button("📂 Refresh scan list") or not ss.scans:
        ss.scans = P.list_scans(ss.device)
    if ss.scans:
        st.dataframe([{"scan": s["name"], "images": s["images"], "coverage%": s["coverage"],
                       "rejected": s["rejected"], "dur(s)": s["duration"]} for s in ss.scans],
                     use_container_width=True, hide_index=True)
        names = [s["name"] for s in ss.scans]
        pick = st.radio("Pick a scan", names, index=0, horizontal=True)   # newest first
        if st.button(f"⬇️ Pull  {pick}", type="primary"):
            box = st.empty(); buf = []
            def cb(m): buf.append(str(m)); box.code("\n".join(buf[-15:]))
            ss.pulled = P.pull_scan(ss.device, pick, cb)
            ss.vlog = None; ss.ply = None
            st.success(f"Pulled → {ss.pulled}")
    else:
        st.warning("No scans found on device.")

# ---------------- 3. Dataset ----------------
if ss.pulled and os.path.isdir(ss.pulled):
    st.header("3 · Dataset")
    imgs = sorted(glob.glob(os.path.join(ss.pulled, "images", "*.jpg")))
    dep = glob.glob(os.path.join(ss.pulled, "depth", "*.exr"))
    meta = {}
    try: meta = json.load(open(os.path.join(ss.pulled, "scan_metadata.json")))
    except Exception: pass
    m = st.columns(4)
    m[0].metric("Images", len(imgs)); m[1].metric("Depth frames", len(dep))
    m[2].metric("Coverage est.", f"{meta.get('coverage_pct_est', '?')}%")
    m[3].metric("Rejected", meta.get("rejected", "?"))
    if ss.vlog is None:
        v = []; ss.vok = P.validate(ss.pulled, v.append); ss.vlog = "\n".join(v)
    (st.success if ss.vok else st.error)("Validation: " + ("PASS — ready for reconstruction" if ss.vok else "FAILED"))
    with st.expander("validation detail"): st.code(ss.vlog)
    if imgs:
        cols = st.columns(4)
        for i, idx in enumerate(range(0, len(imgs), max(1, len(imgs) // 4))[:4]):
            cols[i].image(imgs[idx], caption=os.path.basename(imgs[idx]), use_container_width=True)

    # ---------------- 4. Reconstruct ----------------
    st.header("4 · Reconstruction")
    cc = st.columns(3)
    steps = cc[0].slider("Training steps", 2000, 30000, 6000, 1000)
    res = cc[1].select_slider("Max image res (px)", [480, 640, 720, 900, 1080], 720,
                              help="GTX 1650 / 4 GB: keep ≤720. Higher needs more VRAM/cloud.")
    msplat = cc[2].select_slider("Max splats", [300000, 600000, 1000000, 2000000], 600000)
    if st.button("🚀 Run Reconstruction  (validate → COLMAP → Brush)", type="primary", disabled=not ss.vok):
        box = st.empty(); buf = []
        proc = subprocess.Popen([sys.executable, os.path.join(P.HERE, "pipeline.py"), "reconstruct",
                                 "--dir", ss.pulled, "--steps", str(steps), "--res", str(res),
                                 "--max-splats", str(msplat)],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
        for ln in proc.stdout:
            buf.append(ln.rstrip()); box.code("\n".join(buf[-35:]))
        proc.wait()
        plys = sorted(glob.glob(os.path.join(ss.pulled, "splat", "splat_*.ply")), key=os.path.getmtime)
        ss.ply = plys[-1] if plys else None

# ---------------- 5. Output ----------------
if ss.ply and os.path.exists(ss.ply):
    st.header("5 · Output")
    sz = os.path.getsize(ss.ply) / 1e6
    st.success(f"✅ Gaussian Splat ready: `{ss.ply}`  ({sz:.1f} MB)")
    a, b = st.columns([1, 3])
    if a.button("👁️ Open in Brush Viewer", type="primary"): P.open_viewer(ss.ply)
    b.caption("…or drag the .ply into superspl.at / PlayCanvas SuperSplat in a browser.")
