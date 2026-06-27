# Quest 3 scan → offline reconstruction

The Quest app is a **capture device**: it records posed RGB keyframes (+ depth + metadata) and a
rough TSDF preview mesh. Final Polycam/Google-Earth-quality geometry, texture, and Gaussian splats
are produced **offline on PC/cloud** from the scan package.

## Scan package layout
```
scan_YYYYMMDD_HHMMSS/
  images/      frame_000001.jpg ...     # quality-gated RGB keyframes (the dataset)
  depth/       depth_000001.exr ...     # linear metric depth (R32F), depth-camera frame (optional)
  cameras.json                          # per-frame: file, transform(cam→world), intrinsics, depth_reproj, quality, accepted
  intrinsics.json                       # PINHOLE fx,fy,cx,cy,w,h matching images/*.jpg
  poses.json                            # per-frame pos + quat (xyzw)
  preview_mesh.ply / .obj               # TSDF capture aid — NOT the final model
  scan_metadata.json                    # counts, coverage, conventions
  log.txt                               # every accepted/rejected keyframe + reason
```

## Coordinate conventions (read before using poses)
- Poses are **Unity world space**: left-handed, **X-right, Y-up, Z-forward**, **meters**.
- `transform` is **camera-to-world**. `quat_xyzw` is the same rotation.
- `depth_reproj` maps **world → depth-clip** for that frame (invert to unproject the EXR to world).
- COLMAP/OpenCV want world→camera, RH, Y-down. Nerfstudio wants OpenGL (Y-up, Z-back).
  The provided scripts handle conversion; if a result looks mirrored, the flip is documented in `run_splatfacto.py`.

> **Recommended:** let COLMAP recover poses from the images (convention-independent). The Quest poses
> are exported for validation and as an optional fast path.

## 0. Validate
```
python tools/validate_scan_package.py quest_scans/scan_XXXX
```

## 1. RealityCapture / RealityScan (easiest, best texture)
Just point it at `images/`. RealityCapture does SfM + dense mesh + texture itself.
- New project → Add Imagery → select `scan_XXXX/images/` → Align Images → Reconstruct (Normal/High) → Texture → Export (.obj/.fbx/.glb).
- Optional: import `intrinsics.json` values as a fixed camera prior for faster alignment.

## 2. COLMAP (+ OpenMVS) — open source photogrammetry
```
python tools/run_colmap.py quest_scans/scan_XXXX --matcher sequential        # sparse poses
python tools/run_colmap.py quest_scans/scan_XXXX --dense                      # + dense cloud (needs CUDA)
```
For a textured mesh, feed the sparse model to **OpenMVS**:
```
InterfaceCOLMAP  -i scan_XXXX/colmap/dense -o scene.mvs
DensifyPointCloud scene.mvs
ReconstructMesh   scene.mvs
RefineMesh        scene_mesh.mvs
TextureMesh       scene_mesh.mvs            # -> scene_mesh_texture.obj/.png
```

## 3. Nerfstudio Splatfacto — Gaussian Splat
```
python tools/run_splatfacto.py quest_scans/scan_XXXX            # ns-process-data (COLMAP) + ns-train splatfacto
# fast/experimental, uses Quest poses directly:
python tools/run_splatfacto.py quest_scans/scan_XXXX --from-poses
```
Export the splat:
```
ns-export gaussian-splat --load-config outputs/.../config.yml --output-dir scan_XXXX/splat
```

## Capturing a good dataset (in-headset)
Hold a trigger and **move slowly**; the app only keeps sharp, well-lit, non-duplicate frames and
warns you (too fast / too dark / need more angles). For a small room aim for **60–150 images**,
orbit each object, overlap ~70%, and cover every wall. Watch the coverage % and keyframe count.

## Acceptance pipeline
validate → COLMAP aligns cameras → dense/OpenMVS textured mesh **or** Splatfacto splat → import back into the app/viewer.
```
