using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Text;
using Meta.XR;
using Meta.XR.EnvironmentDepth;
using Unity.Collections;
using UnityEngine;
using UnityEngine.Android;
using UnityEngine.Rendering;

/// <summary>
/// Dense colored-surface layer ("surfels"), the user's idea: each frame, unproject the depth into 3D
/// points and color them from the SAME passthrough frame (co-registered -> sharp, no cross-frame
/// smear), then snap them onto a fine ~1 cm voxel grid that hugs the scanned surface. Runs alongside
/// the TSDF mesh (which gives structure). Live splat preview; exports a dense colored point cloud that
/// PC `tools/reconstruct.py` (Poisson) turns into a watertight, hole-filled textured surface.
/// Added at runtime by <see cref="LiveScanSessionManager"/>; it reads the same trigger.
/// </summary>
public class SurfelColorLayer : MonoBehaviour
{
    const string CAM_PERM = "horizonos.permission.HEADSET_CAMERA";
    public float voxelSize = 0.015f;         // 1.5 cm color cells
    public float maxDistance = 4.0f;
    public float tick = 0.12f;
    public float previewInterval = 1.8f;
    public float pointSize = 11f;
    public int maxSurfels = 800000;          // cap so export/preview never freeze
    public int maxPreview = 300000;          // cap live preview point upload

    private PassthroughCameraAccess _pca;
    private EnvironmentDepthManager _depth;
    private Material _depthMat;
    private RenderTexture _worldRT;
    private int _res = 256;

    private struct Surfel { public float px, py, pz, sr, sg, sb; public int n; }
    private readonly Dictionary<long, Surfel> _vox = new Dictionary<long, Surfel>(1 << 18);
    private bool _dirty;

    private Mesh _mesh; private MeshRenderer _mr;
    private bool _worldBusy, _ptBusy, _ptReady;
    private Color32[] _ptData; private ProjParams _ptParams;
    private float _tTick, _tPrev;

    private void Start()
    {
        _pca = GetComponent<PassthroughCameraAccess>();
        _depth = GetComponent<EnvironmentDepthManager>();
        var sh = Resources.Load<Shader>("DepthToWorld");
        if (sh == null) { Debug.LogWarning("[Surfel] missing DepthToWorld"); enabled = false; return; }
        _depthMat = new Material(sh);
        _worldRT = new RenderTexture(_res, _res, 0, RenderTextureFormat.ARGBFloat)
        { useMipMap = false, filterMode = FilterMode.Point };
        _worldRT.Create();

        _mesh = new Mesh { indexFormat = IndexFormat.UInt32 };
        var go = new GameObject("SurfelPreview", typeof(MeshFilter), typeof(MeshRenderer));
        go.GetComponent<MeshFilter>().sharedMesh = _mesh;
        var psh = Resources.Load<Shader>("SurfelPoint") ?? Resources.Load<Shader>("VertexColorUnlit");
        _mr = go.GetComponent<MeshRenderer>();
        _mr.sharedMaterial = new Material(psh);
        _mr.sharedMaterial.SetFloat("_Size", pointSize);
    }

    private void Update()
    {
        if (_dirty && Time.time - _tPrev > previewInterval) { RebuildPreview(); _tPrev = Time.time; }
        bool trigger = OVRInput.Get(OVRInput.Button.PrimaryIndexTrigger) || OVRInput.Get(OVRInput.Button.SecondaryIndexTrigger);
        if (!trigger || _depth == null || !_depth.IsDepthAvailable || _pca == null || !_pca.IsPlaying) return;
        if (Time.time - _tTick < tick) return;
        _tTick = Time.time;
        GrabColor();
        GrabDepthWorld();
    }

    private void GrabColor()
    {
        if (_ptBusy) return;
        if (!Permission.HasUserAuthorizedPermission(CAM_PERM)) return;
        var tex = _pca.GetTexture(); if (tex == null) return;
        Vector2Int res = _pca.CurrentResolution; if (res.x <= 0 || res.y <= 0) return;
        Pose pose; try { pose = _pca.GetCameraPose(); } catch { return; }
        var snap = new ProjParams(pose, _pca.Intrinsics, res);
        _ptBusy = true;
        AsyncGPUReadback.Request(tex, 0, TextureFormat.RGBA32, r =>
        {
            _ptBusy = false;
            if (r.hasError) return;
            var data = r.GetData<Color32>();
            if (data.Length < snap.w * snap.h) return;
            if (_ptData == null || _ptData.Length != data.Length) _ptData = new Color32[data.Length];
            data.CopyTo(_ptData); _ptParams = snap; _ptReady = true;
        });
    }

    private void GrabDepthWorld()
    {
        if (_worldBusy) return;
        Graphics.Blit(Texture2D.whiteTexture, _worldRT, _depthMat);
        _worldBusy = true;
        AsyncGPUReadback.Request(_worldRT, 0, TextureFormat.RGBAFloat, OnWorld);
    }

    private void OnWorld(AsyncGPUReadbackRequest req)
    {
        _worldBusy = false;
        if (req.hasError || !_ptReady) return;
        var pts = req.GetData<Vector4>();
        var p = _ptParams; var col = _ptData;
        Vector3 head = Camera.main != null ? Camera.main.transform.position : Vector3.zero;
        float maxSqr = maxDistance * maxDistance, inv = 1f / voxelSize;

        for (int i = 0; i < pts.Length; i++)
        {
            Vector4 w = pts[i];
            if (w.w < 0.5f) continue;
            Vector3 world = new Vector3(w.x, w.y, w.z);
            if ((world - head).sqrMagnitude > maxSqr) continue;
            // color from the SAME-frame passthrough image (co-registered)
            Vector3 c = p.invRot * (world - p.camPos);
            if (c.z <= 0.05f) continue;
            float sx = (c.x / c.z) * p.focal.x + p.principal.x;
            float sy = (c.y / c.z) * p.focal.y + p.principal.y;
            float vx = (sx - p.crop.x) / p.crop.width, vy = (sy - p.crop.y) / p.crop.height;
            if (vx < 0f || vx > 1f || vy < 0f || vy > 1f) continue;
            int px = Mathf.Clamp((int)(vx * p.w), 0, p.w - 1);
            int py = Mathf.Clamp((int)(vy * p.h), 0, p.h - 1);
            Color32 cc = col[py * p.w + px];

            int ix = Mathf.FloorToInt(world.x * inv), iy = Mathf.FloorToInt(world.y * inv), iz = Mathf.FloorToInt(world.z * inv);
            long key = ((long)(ix & 0x1FFFFF)) | ((long)(iy & 0x1FFFFF) << 21) | ((long)(iz & 0x1FFFFF) << 42);
            bool exists = _vox.TryGetValue(key, out var s);
            if (!exists && _vox.Count >= maxSurfels) continue;   // cap: stop adding new cells, keep refining existing
            s.px += world.x; s.py += world.y; s.pz += world.z; s.sr += cc.r; s.sg += cc.g; s.sb += cc.b; s.n++;
            _vox[key] = s;
        }
        _dirty = true;
    }

    private readonly List<Vector3> _pv = new List<Vector3>();
    private readonly List<Color32> _pc = new List<Color32>();
    private int[] _pi;

    private void RebuildPreview()
    {
        _dirty = false; _pv.Clear(); _pc.Clear();
        int stride = Mathf.Max(1, Mathf.CeilToInt(_vox.Count / (float)maxPreview));
        int k = 0;
        foreach (var s in _vox.Values)
        {
            if ((k++ % stride) != 0) continue;          // sample down so preview upload stays light
            float n = s.n;
            _pv.Add(new Vector3(s.px / n, s.py / n, s.pz / n));
            _pc.Add(new Color32((byte)(s.sr / n), (byte)(s.sg / n), (byte)(s.sb / n), 255));
        }
        int cnt = _pv.Count; if (cnt == 0) return;
        if (_pi == null || _pi.Length != cnt) { _pi = new int[cnt]; for (int i = 0; i < cnt; i++) _pi[i] = i; }
        _mesh.Clear(); _mesh.SetVertices(_pv); _mesh.SetColors(_pc); _mesh.SetIndices(_pi, MeshTopology.Points, 0);
    }

    public int Count => _vox.Count;

    public void Clear() { _vox.Clear(); _mesh?.Clear(); _ptReady = false; }

    public void Export(string dir)
    {
        if (_vox.Count == 0) return;
        try
        {
            var ci = CultureInfo.InvariantCulture; var sb = new StringBuilder(1 << 22);
            sb.Append("ply\nformat ascii 1.0\ncomment RoomScan dense colored surfels\n");
            sb.Append("element vertex ").Append(_vox.Count).Append('\n');
            sb.Append("property float x\nproperty float y\nproperty float z\n");
            sb.Append("property uchar red\nproperty uchar green\nproperty uchar blue\nend_header\n");
            foreach (var s in _vox.Values)
            {
                float n = s.n;
                sb.Append((s.px / n).ToString("F4", ci)).Append(' ').Append((s.py / n).ToString("F4", ci)).Append(' ')
                  .Append((-s.pz / n).ToString("F4", ci)).Append(' ')
                  .Append((int)(s.sr / n)).Append(' ').Append((int)(s.sg / n)).Append(' ').Append((int)(s.sb / n)).Append('\n');
            }
            File.WriteAllText(Path.Combine(dir, "surfels.ply"), sb.ToString());
            Debug.Log($"[Surfel] exported {_vox.Count} surfels");
        }
        catch (Exception e) { Debug.LogException(e); }
    }

    private struct ProjParams
    {
        public Quaternion invRot; public Vector3 camPos; public Vector2 focal, principal; public Rect crop; public int w, h;
        public ProjParams(Pose pose, PassthroughCameraAccess.CameraIntrinsics intr, Vector2Int res)
        {
            invRot = Quaternion.Inverse(pose.rotation); camPos = pose.position;
            focal = intr.FocalLength; principal = intr.PrincipalPoint;
            Vector2 sr = intr.SensorResolution; Vector2 cur = res;
            Vector2 sc = new Vector2(cur.x / sr.x, cur.y / sr.y); sc /= Mathf.Max(sc.x, sc.y);
            crop = new Rect(sr.x * (1 - sc.x) * 0.5f, sr.y * (1 - sc.y) * 0.5f, sr.x * sc.x, sr.y * sc.y);
            w = res.x; h = res.y;
        }
    }

    private void OnDestroy() { if (_worldRT != null) _worldRT.Release(); }
}
