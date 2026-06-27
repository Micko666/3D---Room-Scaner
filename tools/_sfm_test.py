import pycolmap, os, sys, shutil
d = sys.argv[1]
img = os.path.join(d, "images")
work = os.path.join(d, "colmap"); 
if os.path.exists(work): shutil.rmtree(work)
os.makedirs(work)
db = os.path.join(work, "database.db")
sparse = os.path.join(work, "sparse"); os.makedirs(sparse)
print("[sfm] extracting SIFT features (CPU)...", flush=True)
pycolmap.extract_features(db, img, camera_mode=pycolmap.CameraMode.SINGLE)
print("[sfm] matching (exhaustive)...", flush=True)
pycolmap.match_exhaustive(db)
print("[sfm] incremental mapping...", flush=True)
recs = pycolmap.incremental_mapping(db, img, sparse)
if not recs:
    print("[sfm] FAILED — no reconstruction (images lack overlap/features)"); sys.exit(1)
rec = recs[0]
n_reg = rec.num_reg_images(); n_pts = len(rec.points3D)
import glob
n_img = len(glob.glob(os.path.join(img, "*.jpg")))
print(f"[sfm] RESULT: registered {n_reg}/{n_img} cameras, {n_pts} 3D points")
rec.write(sparse)
print(f"[sfm] {'PASS - cameras aligned' if n_reg >= max(8, n_img*0.6) else 'PARTIAL'} -> {sparse}")
