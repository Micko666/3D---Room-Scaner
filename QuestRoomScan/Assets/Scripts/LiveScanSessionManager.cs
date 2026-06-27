using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Text;
using System.Threading.Tasks;
using Meta.XR;
using Meta.XR.EnvironmentDepth;
using Meta.XR.MRUtilityKit;
using Unity.Collections;
using UnityEngine;
using UnityEngine.Android;
using UnityEngine.Rendering;

/// <summary>
/// Live VR space scanner (Polycam-style) on Quest 3 Environment Depth — CHUNKED / hashed TSDF for
/// UNBOUNDED scanning. Space is split into 32^3-voxel chunks allocated on demand from a slot pool as
/// the user walks, so there is no fixed room-size limit. Depth is integrated on the GPU over the
/// active (near-head) chunks; a seamless mesh is extracted with Surface Nets on a worker thread.
///
/// A = Start / Stop toggle, B = clear. Untextured for now (RGB keyframes + texture baking are next).
/// </summary>
public class LiveScanSessionManager : MonoBehaviour
{
    const int CR = 32;                 // voxels per chunk side
    const int CV = CR * CR * CR;       // voxels per chunk (32768)

    [Header("Volume")]
    public float voxelSize = 0.04f;            // 4 cm
    public int maxChunks = 640;               // pool size (~ several rooms)
    public float allocRadius = 4.0f;          // allocate/integrate chunks within this of the head (m)
    public float maxScanDistance = 3.5f;      // ignore depth past this (cuts far mirror reflections / through-door junk)
    public float truncation = 0.12f;
    public float maxWeight = 64f;
    public float minWeight = 1.5f;

    [Header("Paint mode")]
    public bool paintToScan = true;           // integrate only while a trigger is held (focus + saves GPU)

    [Header("Preview")]
    public float transparentAlpha = 0.72f;    // X button toggles solid <-> transparent

    [Header("Keyframe spacing")]
    public float kfMinMove = 0.18f;           // capture after this much head translation (m)
    public float kfMinDeg = 12f;              // ...or this much rotation (deg)
    public float kfInterval = 0.4f;           // min seconds between keyframes
    public int kfGoalCount = 200;             // "good scan" target

    [Header("Cadence")]
    public float integrateInterval = 0.08f;
    public float extractInterval = 0.8f;

    private EnvironmentDepthManager _depth;
    private ComputeShader _cs;
    private int _kInteg, _kClear;
    private ComputeBuffer _tsdfBuf, _weightBuf, _activeBuf, _slotChunkBuf, _clearBuf;

    // chunk bookkeeping (main thread)
    private readonly Dictionary<Vector3Int, int> _slotOf = new Dictionary<Vector3Int, int>();
    private readonly List<Vector3Int> _slotChunk = new List<Vector3Int>();
    private int _nChunks;
    private int[] _slotChunkFlat, _activeArr, _clearArr;
    private int[] _chunkCover;                 // how many accepted keyframes saw each chunk (red->green coverage)

    // GPU->CPU mirror for extraction
    private NativeArray<float> _naTSDF, _naW;
    private float _chunkPhys;

    [Header("Capture quality gates")]
    public float kfMinBlur = 15f;             // Laplacian sharpness; passthrough scores ~18-46 (calibrated from logs)
    public float kfMinBright = 0.07f;         // reject if too dark
    public float kfMaxBright = 0.98f;         // reject if blown out
    public float kfMaxHeadSpeed = 1.6f;       // m/s — allow normal walking, reject running (motion blur)
    public float kfMaxHeadTurn = 160f;        // deg/s — reject only fast whip turns
    public float kfMinDepthValid = 0.12f;     // require this fraction of valid depth in view

    private MeshFilter _previewMF;
    private Mesh _previewMesh;
    private Material _previewMat;
    private bool _solid;
    private TextMesh _tm;

    // capture / passthrough (the product: posed RGB keyframes + depth + metadata)
    const string CAM_PERM = "horizonos.permission.HEADSET_CAMERA";
    private PassthroughCameraAccess _pca;
    private string _sessionDir;
    private List<string> _camEntries, _poseEntries;
    private int _kfCount, _kfRejected;
    private Vector3 _lastKfPos; private Quaternion _lastKfRot; private bool _kfBusy; private float _tKf;
    private Vector3 _prevHeadPos; private Quaternion _prevHeadRot; private float _headSpeed, _headTurn;
    private string _intrinsicsJson; private StringBuilder _log;
    private string _warn = ""; private float _warnUntil;
    private readonly HashSet<int> _coverBins = new HashSet<int>();   // viewpoint direction bins seen
    private RenderTexture _depthCopyRT; private Material _depthLinMat; private bool _depthRes2;
    private struct PendingKf { public Pose pose; public PassthroughCameraAccess.CameraIntrinsics intr; public Vector2Int res; public Matrix4x4 reproj; }

    private bool _scanning, _readbackBusy, _snDone, _gotTsdf, _gotW;
    private float _tInteg, _tExtract, _scanStart, _appStart;
    private int _integrations, _lastV, _lastT;

    // extraction snapshot + output
    private int _snN; private Vector3Int[] _snSlotChunk;
    private Vector3[] _vOut, _nOut; private int[] _triOut;

    private static readonly int IdDepthTex = Shader.PropertyToID("_EnvironmentDepthTexture");
    private static readonly int IdReproj = Shader.PropertyToID("_EnvironmentDepthReprojectionMatrices");
    private static readonly int IdZParams = Shader.PropertyToID("_EnvironmentDepthZBufferParams");
    private bool _warnedGlobals;

    private void Start()
    {
        _cs = Resources.Load<ComputeShader>("TSDFChunkIntegrate");
        if (_cs == null) { SetStatus("Missing TSDFChunkIntegrate.compute"); enabled = false; return; }
        _kInteg = _cs.FindKernel("Integrate");
        _kClear = _cs.FindKernel("Clear");
        _chunkPhys = CR * voxelSize;

        _tsdfBuf = new ComputeBuffer(maxChunks * CV, sizeof(float));
        _weightBuf = new ComputeBuffer(maxChunks * CV, sizeof(float));
        _activeBuf = new ComputeBuffer(maxChunks, sizeof(int));
        _clearBuf = new ComputeBuffer(maxChunks, sizeof(int));
        _slotChunkBuf = new ComputeBuffer(maxChunks * 3, sizeof(int));
        _slotChunkFlat = new int[maxChunks * 3];
        _activeArr = new int[maxChunks];
        _clearArr = new int[maxChunks];
        _chunkCover = new int[maxChunks];
        _naTSDF = new NativeArray<float>(maxChunks * CV, Allocator.Persistent, NativeArrayOptions.UninitializedMemory);
        _naW = new NativeArray<float>(maxChunks * CV, Allocator.Persistent, NativeArrayOptions.UninitializedMemory);

        _previewMesh = new Mesh { indexFormat = IndexFormat.UInt32 };
        var go = new GameObject("LiveScanPreview", typeof(MeshFilter), typeof(MeshRenderer));
        _previewMF = go.GetComponent<MeshFilter>();
        _previewMF.sharedMesh = _previewMesh;
        var sh = Resources.Load<Shader>("TSDFLit") ?? Shader.Find("Diffuse");
        _previewMat = new Material(sh);
        _previewMat.SetFloat("_Alpha", transparentAlpha);
        go.GetComponent<MeshRenderer>().sharedMaterial = _previewMat;

        if (!EnvironmentDepthManager.IsSupported) SetStatus("Environment Depth not supported.");
        _depth = gameObject.AddComponent<EnvironmentDepthManager>();
        _depth.enabled = true;

        // passthrough camera = posed RGB keyframes (the actual product)
        if (!Permission.HasUserAuthorizedPermission(CAM_PERM)) Permission.RequestUserPermission(CAM_PERM);
        _pca = gameObject.AddComponent<PassthroughCameraAccess>();
        _pca.RequestedResolution = new Vector2Int(1280, 960);
        _pca.enabled = true;

        // per-keyframe metric depth export
        var dsh = Resources.Load<Shader>("DepthLinear");
        if (dsh != null)
        {
            _depthLinMat = new Material(dsh);
            _depthCopyRT = new RenderTexture(256, 256, 0, RenderTextureFormat.RFloat) { filterMode = FilterMode.Point };
            _depthCopyRT.Create();
        }

        _appStart = Time.time;
        if (MRUK.Instance != null) MRUK.Instance.SceneLoadedEvent.AddListener(HideRoomSetup);
        SetStatus("Hold a TRIGGER + look around\nto SCAN");
    }

    // Hide the MRUK Room-Setup mesh so the user sees only their own raw live scan.
    private void HideRoomSetup()
    {
        foreach (var em in FindObjectsByType<EffectMesh>(FindObjectsInactive.Include, FindObjectsSortMode.None))
            if (em != null && !em.HideMesh) em.HideMesh = true;
    }

    private void Update()
    {
        if (Time.time - _appStart < 12f) HideRoomSetup();
        if (OVRInput.GetDown(OVRInput.Button.One)) SaveScan();      // A = Stop scan & export dataset package
        if (OVRInput.GetDown(OVRInput.Button.Two)) ClearScan();     // B = discard / new
        if (OVRInput.GetDown(OVRInput.Button.Three) && _previewMat != null)   // X = solid <-> transparent preview
        { _solid = !_solid; _previewMat.SetFloat("_Alpha", _solid ? 1f : transparentAlpha); }

        if (_snDone)
        {
            _snDone = false; _readbackBusy = false;
            _previewMesh.Clear();
            _previewMesh.SetVertices(_vOut);
            _previewMesh.SetNormals(_nOut);
            // color each vertex by how well its chunk is covered by keyframes (red -> green)
            var cols = new Color32[_vOut.Length];
            for (int i = 0; i < _vOut.Length; i++)
            {
                var v = _vOut[i];
                var cc = new Vector3Int(FloorDiv(Mathf.FloorToInt(v.x / voxelSize), CR),
                                        FloorDiv(Mathf.FloorToInt(v.y / voxelSize), CR),
                                        FloorDiv(Mathf.FloorToInt(v.z / voxelSize), CR));
                int cov = _slotOf.TryGetValue(cc, out int slot) ? _chunkCover[slot] : 0;
                cols[i] = CoverColor(cov);
            }
            _previewMesh.SetColors(cols);
            _previewMesh.SetTriangles(_triOut, 0, true);
            _lastV = _vOut.Length; _lastT = _triOut.Length / 3;
        }

        // track head speed / turn rate (motion-blur gate + "too fast" warning)
        var cam = Camera.main;
        if (cam != null)
        {
            Vector3 hp = cam.transform.position; Quaternion hr = cam.transform.rotation;
            float dt = Mathf.Max(Time.deltaTime, 1e-3f);
            _headSpeed = Mathf.Lerp(_headSpeed, (hp - _prevHeadPos).magnitude / dt, 0.4f);
            _headTurn = Mathf.Lerp(_headTurn, Quaternion.Angle(hr, _prevHeadRot) / dt, 0.4f);
            _prevHeadPos = hp; _prevHeadRot = hr;
        }

        bool depthOK = _depth != null && _depth.IsDepthAvailable;
        bool trigger = OVRInput.Get(OVRInput.Button.PrimaryIndexTrigger) || OVRInput.Get(OVRInput.Button.SecondaryIndexTrigger);
        if (trigger && !_scanning && depthOK) StartSession();

        UpdateDebugUI(depthOK, trigger);

        if (!_scanning || !depthOK) return;
        if (trigger && Time.time - _tInteg >= integrateInterval) { _tInteg = Time.time; IntegrateChunks(); }
        if (trigger) TryCaptureKeyframe();
        if (!_readbackBusy && Time.time - _tExtract >= extractInterval) { _tExtract = Time.time; BeginExtract(); }
    }

    private void UpdateDebugUI(bool depthOK, bool trigger)
    {
        if (_tm == null) return;
        bool camOK = _pca != null && _pca.IsPlaying && Permission.HasUserAuthorizedPermission(CAM_PERM);
        int cover = _coverBins.Count;                 // viewpoint bins seen (target ~40 for a room)
        int coverPct = Mathf.Min(100, cover * 100 / 40);
        if (Time.time > _warnUntil) _warn = "";
        if (_scanning && trigger)
        {
            if (_headSpeed > kfMaxHeadSpeed || _headTurn > kfMaxHeadTurn) Warn("⚠ slow down — moving too fast");
        }

        var sb = new StringBuilder();
        if (!_scanning) { _tm.text = $"CAPTURE MODE\ndepth:{(depthOK ? "OK" : "…")}  cam:{(camOK ? "OK" : "…")}\nHold a TRIGGER + look around to scan"; return; }

        bool good = _kfCount >= kfGoalCount;
        sb.Append(trigger ? "● CAPTURING\n" : "paused — hold trigger\n");
        sb.Append($"depth:{(depthOK ? "OK" : "—")}  cam:{(camOK ? "OK" : "—")}\n");
        sb.Append(good ? $"✓ GOOD SCAN: {_kfCount} frames\n" : $"frames: {_kfCount} / {kfGoalCount}   (rej {_kfRejected})\n");
        sb.Append($"coverage ~{coverPct}%\n");
        // guidance
        if (good) sb.Append("Looks good — press A to finish (or keep adding angles)\n");
        else if (_kfCount < 15) sb.Append("→ walk slowly around the room, look at everything\n");
        else sb.Append("→ fill the RED surfaces — get closer & change angle\n");
        sb.Append("A = finish & export   B = discard");
        if (_warn != "") sb.Append("\n" + _warn);
        _tm.text = sb.ToString();
    }

    private void Warn(string w) { _warn = w; _warnUntil = Time.time + 1.5f; }

    private void StartSession()
    {
        _slotOf.Clear(); _slotChunk.Clear(); _nChunks = 0;
        if (_chunkCover != null) Array.Clear(_chunkCover, 0, _chunkCover.Length);
        _previewMesh.Clear(); _vOut = null; _nOut = null; _triOut = null;
        _integrations = 0; _scanStart = Time.time; _scanning = true; _lastV = 0; _lastT = 0;

        string stamp = DateTime.Now.ToString("yyyyMMdd_HHmmss");
        _sessionDir = Path.Combine(Application.persistentDataPath, $"scan_{stamp}");
        try
        {
            Directory.CreateDirectory(Path.Combine(_sessionDir, "images"));
            Directory.CreateDirectory(Path.Combine(_sessionDir, "depth"));
        }
        catch (Exception e) { Debug.LogException(e); }
        _camEntries = new List<string>(); _poseEntries = new List<string>();
        _kfCount = 0; _kfRejected = 0; _lastKfPos = new Vector3(99999, 0, 0); _lastKfRot = Quaternion.identity; _kfBusy = false;
        _coverBins.Clear();
        _log = new StringBuilder();
        _log.Append($"# RoomScan capture log  {DateTime.Now:o}\n# format: frame, accepted/REJECT(reason), blur, brightness, headSpeed, depthValid\n");
        Debug.Log("[LiveScan] capture session started " + stamp);
    }

    // Quantize the head's view direction into a coarse bin (12 yaw x 6 pitch) for coverage feedback.
    private int ViewBin()
    {
        var cam = Camera.main; if (cam == null) return 0;
        Vector3 f = cam.transform.forward;
        int yaw = Mathf.Clamp((int)((Mathf.Atan2(f.x, f.z) * Mathf.Rad2Deg + 180f) / 30f), 0, 11);
        int pitch = Mathf.Clamp((int)((Mathf.Asin(Mathf.Clamp(f.y, -1, 1)) * Mathf.Rad2Deg + 90f) / 30f), 0, 5);
        return yaw * 6 + pitch;
    }

    // Increment per-chunk coverage for chunks this keyframe actually saw (in front, within range).
    private void MarkCoverage(Vector3 camPos, Vector3 camFwd)
    {
        if (_chunkCover == null) return;
        Vector3Int hc = new Vector3Int(FloorDiv(Mathf.FloorToInt(camPos.x / voxelSize), CR),
                                       FloorDiv(Mathf.FloorToInt(camPos.y / voxelSize), CR),
                                       FloorDiv(Mathf.FloorToInt(camPos.z / voxelSize), CR));
        int R = Mathf.CeilToInt(maxScanDistance / _chunkPhys);
        float r2 = maxScanDistance * maxScanDistance;
        for (int dz = -R; dz <= R; dz++)
        for (int dy = -R; dy <= R; dy++)
        for (int dx = -R; dx <= R; dx++)
        {
            Vector3Int cc = new Vector3Int(hc.x + dx, hc.y + dy, hc.z + dz);
            Vector3 center = new Vector3((cc.x + 0.5f) * _chunkPhys, (cc.y + 0.5f) * _chunkPhys, (cc.z + 0.5f) * _chunkPhys);
            Vector3 to = center - camPos;
            float d2 = to.sqrMagnitude;
            if (d2 > r2 || d2 < 1e-4f) continue;
            if (Vector3.Dot(to / Mathf.Sqrt(d2), camFwd) < 0.35f) continue;     // roughly in the camera's view cone
            if (_slotOf.TryGetValue(cc, out int slot)) _chunkCover[slot]++;
        }
    }

    // red (unseen) -> orange -> green (well covered) by keyframe count
    private static Color32 CoverColor(int n)
    {
        if (n <= 0) return new Color32(220, 40, 40, 255);     // red - not captured
        if (n == 1) return new Color32(235, 120, 30, 255);    // orange
        if (n == 2) return new Color32(235, 200, 40, 255);    // yellow
        if (n <= 4) return new Color32(150, 210, 50, 255);    // light green
        return new Color32(40, 200, 70, 255);                 // green - well covered
    }

    private static int FloorDiv(int a, int b) { int q = a / b; if (a % b != 0 && (a < 0) != (b < 0)) q--; return q; }

    private void IntegrateChunks()
    {
        var depthTex = Shader.GetGlobalTexture(IdDepthTex);
        var mats = Shader.GetGlobalMatrixArray(IdReproj);
        var zb = Shader.GetGlobalVector(IdZParams);
        if (depthTex == null || mats == null || mats.Length < 1)
        {
            if (!_warnedGlobals) { Debug.LogWarning("[LiveScan] depth globals not bound yet"); _warnedGlobals = true; }
            return;
        }

        var cam = Camera.main; if (cam == null) return;
        Vector3 head = cam.transform.position, fwd = cam.transform.forward;
        Vector3Int hc = new Vector3Int(FloorDiv(Mathf.FloorToInt(head.x / voxelSize), CR),
                                       FloorDiv(Mathf.FloorToInt(head.y / voxelSize), CR),
                                       FloorDiv(Mathf.FloorToInt(head.z / voxelSize), CR));
        int R = Mathf.CeilToInt(allocRadius / _chunkPhys);
        float r2 = allocRadius * allocRadius;
        int activeCount = 0, clearCount = 0;

        for (int dz = -R; dz <= R; dz++)
        for (int dy = -R; dy <= R; dy++)
        for (int dx = -R; dx <= R; dx++)
        {
            Vector3Int cc = new Vector3Int(hc.x + dx, hc.y + dy, hc.z + dz);
            Vector3 center = new Vector3((cc.x + 0.5f) * _chunkPhys, (cc.y + 0.5f) * _chunkPhys, (cc.z + 0.5f) * _chunkPhys);
            Vector3 to = center - head;
            if (to.sqrMagnitude > r2) continue;
            if (Vector3.Dot(to, fwd) < -_chunkPhys) continue;     // skip chunks clearly behind

            if (!_slotOf.TryGetValue(cc, out int slot))
            {
                if (_nChunks >= maxChunks) continue;
                slot = _nChunks++;
                _slotOf[cc] = slot; _slotChunk.Add(cc);
                _slotChunkFlat[slot * 3] = cc.x; _slotChunkFlat[slot * 3 + 1] = cc.y; _slotChunkFlat[slot * 3 + 2] = cc.z;
                _clearArr[clearCount++] = slot;
            }
            _activeArr[activeCount++] = slot;
        }
        if (activeCount == 0) return;

        _slotChunkBuf.SetData(_slotChunkFlat);
        int sub = CR / 8;

        if (clearCount > 0)
        {
            _clearBuf.SetData(_clearArr);
            _cs.SetInt("_ChunkRes", CR);
            _cs.SetBuffer(_kClear, "_ChunkTSDF", _tsdfBuf);
            _cs.SetBuffer(_kClear, "_ChunkWeight", _weightBuf);
            _cs.SetBuffer(_kClear, "_ClearSlots", _clearBuf);
            _cs.Dispatch(_kClear, clearCount * sub, sub, sub);
        }

        _activeBuf.SetData(_activeArr);
        _cs.SetInt("_ChunkRes", CR);
        _cs.SetFloat("_VoxelSize", voxelSize);
        _cs.SetFloat("_Trunc", truncation);
        _cs.SetFloat("_MaxDist", maxScanDistance);
        _cs.SetFloat("_MaxWeight", maxWeight);
        _cs.SetMatrix("_ReprojMatrix", mats[0]);
        _cs.SetVector("_ZParams", zb);
        _cs.SetBuffer(_kInteg, "_ChunkTSDF", _tsdfBuf);
        _cs.SetBuffer(_kInteg, "_ChunkWeight", _weightBuf);
        _cs.SetBuffer(_kInteg, "_ActiveSlots", _activeBuf);
        _cs.SetBuffer(_kInteg, "_SlotChunkFlat", _slotChunkBuf);
        _cs.SetTexture(_kInteg, "_DepthTex", depthTex);
        _cs.Dispatch(_kInteg, activeCount * sub, sub, sub);
        _integrations++;
    }

    private void BeginExtract()
    {
        if (_nChunks == 0) return;
        _readbackBusy = true; _gotTsdf = false; _gotW = false;
        _snN = _nChunks;
        _snSlotChunk = _slotChunk.GetRange(0, _snN).ToArray();
        int bytes = _snN * CV * sizeof(float);
        AsyncGPUReadback.RequestIntoNativeArray(ref _naTSDF, _tsdfBuf, bytes, 0, r =>
        {
            if (r.hasError) { _readbackBusy = false; return; }
            _gotTsdf = true; MaybeLaunchSN();
        });
        AsyncGPUReadback.RequestIntoNativeArray(ref _naW, _weightBuf, bytes, 0, r =>
        {
            if (r.hasError) { _readbackBusy = false; return; }
            _gotW = true; MaybeLaunchSN();
        });
    }

    private void MaybeLaunchSN()
    {
        if (!_gotTsdf || !_gotW) return;
        int n = _snN; var slots = _snSlotChunk;
        Task.Run(() => SurfaceNetsChunks(n, slots));
    }

    // ---- seamless Surface Nets across chunks (worker thread) -----------------------------------
    private static readonly int[,] EDGES =
    { {0,1},{2,3},{4,5},{6,7}, {0,2},{1,3},{4,6},{5,7}, {0,4},{1,5},{2,6},{3,7} };

    private void SurfaceNetsChunks(int n, Vector3Int[] slotChunk)
    {
        try
        {
            float mw = minWeight, vs = voxelSize;
            var dict = new Dictionary<Vector3Int, int>(n);
            for (int s = 0; s < n; s++) dict[slotChunk[s]] = s;

            // sample a voxel by GLOBAL voxel coord (handles chunk borders / unallocated -> weight 0)
            bool Sample(int gx, int gy, int gz, out float t, out float w)
            {
                int ccx = FloorDiv(gx, CR), ccy = FloorDiv(gy, CR), ccz = FloorDiv(gz, CR);
                if (dict.TryGetValue(new Vector3Int(ccx, ccy, ccz), out int slot))
                {
                    int lx = gx - ccx * CR, ly = gy - ccy * CR, lz = gz - ccz * CR;
                    int idx = slot * CV + lx + CR * (ly + CR * lz);
                    t = _naTSDF[idx]; w = _naW[idx]; return w >= mw;
                }
                t = 0f; w = 0f; return false;
            }

            var verts = new List<Vector3>(1 << 16);
            var norms = new List<Vector3>(1 << 16);
            var tris = new List<int>(1 << 17);
            var cellVert = new Dictionary<long, int>(1 << 16);
            long Key(int gx, int gy, int gz) =>
                ((long)(gx & 0x1FFFFF)) | ((long)(gy & 0x1FFFFF) << 21) | ((long)(gz & 0x1FFFFF) << 42);

            float[] d = new float[8];

            // Pass 1: a vertex per surface cell
            for (int s = 0; s < n; s++)
            {
                Vector3Int c = slotChunk[s];
                int bx = c.x * CR, by = c.y * CR, bz = c.z * CR;
                for (int lz = 0; lz < CR; lz++)
                for (int ly = 0; ly < CR; ly++)
                for (int lx = 0; lx < CR; lx++)
                {
                    int gx = bx + lx, gy = by + ly, gz = bz + lz;
                    bool ok = true, neg = false, pos = false;
                    for (int k = 0; k < 8; k++)
                    {
                        int ox = k & 1, oy = (k >> 1) & 1, oz = (k >> 2) & 1;
                        float t, w;
                        if (lx + ox < CR && ly + oy < CR && lz + oz < CR)
                        {
                            int idx = s * CV + (lx + ox) + CR * ((ly + oy) + CR * (lz + oz));
                            t = _naTSDF[idx]; w = _naW[idx];
                            if (w < mw) { ok = false; break; }
                        }
                        else if (!Sample(gx + ox, gy + oy, gz + oz, out t, out w)) { ok = false; break; }
                        d[k] = t; if (t < 0f) neg = true; else pos = true;
                    }
                    if (!ok || !(neg && pos)) continue;

                    Vector3 sum = Vector3.zero; int cnt = 0;
                    for (int e = 0; e < 12; e++)
                    {
                        int a = EDGES[e, 0], b = EDGES[e, 1];
                        if ((d[a] < 0f) == (d[b] < 0f)) continue;
                        float den = d[a] - d[b];
                        float tt = Mathf.Abs(den) > 1e-6f ? d[a] / den : 0.5f;
                        Vector3 pa = new Vector3(a & 1, (a >> 1) & 1, (a >> 2) & 1);
                        Vector3 pb = new Vector3(b & 1, (b >> 1) & 1, (b >> 2) & 1);
                        sum += Vector3.Lerp(pa, pb, tt); cnt++;
                    }
                    Vector3 loc = cnt > 0 ? sum / cnt : new Vector3(0.5f, 0.5f, 0.5f);
                    Vector3 world = new Vector3((gx + loc.x) * vs, (gy + loc.y) * vs, (gz + loc.z) * vs);
                    float gxn = (d[1] + d[3] + d[5] + d[7]) - (d[0] + d[2] + d[4] + d[6]);
                    float gyn = (d[2] + d[3] + d[6] + d[7]) - (d[0] + d[1] + d[4] + d[5]);
                    float gzn = (d[4] + d[5] + d[6] + d[7]) - (d[0] + d[1] + d[2] + d[3]);
                    Vector3 nrm = new Vector3(gxn, gyn, gzn);
                    nrm = nrm.sqrMagnitude > 1e-12f ? nrm.normalized : Vector3.up;

                    cellVert[Key(gx, gy, gz)] = verts.Count;
                    verts.Add(world); norms.Add(nrm);
                }
            }

            int Cell(int gx, int gy, int gz) => cellVert.TryGetValue(Key(gx, gy, gz), out int v) ? v : -1;
            void Quad(int a, int b, int c2, int e, bool flip)
            {
                if (a < 0 || b < 0 || c2 < 0 || e < 0) return;
                if (!flip) { tris.Add(a); tris.Add(b); tris.Add(c2); tris.Add(a); tris.Add(c2); tris.Add(e); }
                else { tris.Add(a); tris.Add(c2); tris.Add(b); tris.Add(a); tris.Add(e); tris.Add(c2); }
            }

            // Pass 2: dual quads across sign-changing grid edges (in-chunk reads fast-pathed)
            for (int s = 0; s < n; s++)
            {
                Vector3Int c = slotChunk[s];
                int bx = c.x * CR, by = c.y * CR, bz = c.z * CR;
                for (int lz = 0; lz < CR; lz++)
                for (int ly = 0; ly < CR; ly++)
                for (int lx = 0; lx < CR; lx++)
                {
                    int baseIdx = s * CV + lx + CR * (ly + CR * lz);
                    if (_naW[baseIdx] < mw) continue;
                    int gx = bx + lx, gy = by + ly, gz = bz + lz;
                    bool sBase = _naTSDF[baseIdx] < 0f;

                    float dN, wN;
                    if (lx + 1 < CR) { dN = _naTSDF[baseIdx + 1]; wN = _naW[baseIdx + 1]; } else Sample(gx + 1, gy, gz, out dN, out wN);
                    if (wN >= mw && (dN < 0f) != sBase)
                        Quad(Cell(gx, gy - 1, gz - 1), Cell(gx, gy, gz - 1), Cell(gx, gy, gz), Cell(gx, gy - 1, gz), !sBase);

                    if (ly + 1 < CR) { dN = _naTSDF[baseIdx + CR]; wN = _naW[baseIdx + CR]; } else Sample(gx, gy + 1, gz, out dN, out wN);
                    if (wN >= mw && (dN < 0f) != sBase)
                        Quad(Cell(gx - 1, gy, gz - 1), Cell(gx - 1, gy, gz), Cell(gx, gy, gz), Cell(gx, gy, gz - 1), sBase);

                    if (lz + 1 < CR) { dN = _naTSDF[baseIdx + CR * CR]; wN = _naW[baseIdx + CR * CR]; } else Sample(gx, gy, gz + 1, out dN, out wN);
                    if (wN >= mw && (dN < 0f) != sBase)
                        Quad(Cell(gx - 1, gy - 1, gz), Cell(gx, gy - 1, gz), Cell(gx, gy, gz), Cell(gx - 1, gy, gz), !sBase);
                }
            }

            _vOut = verts.ToArray(); _nOut = norms.ToArray(); _triOut = tris.ToArray();
            _snDone = true;
        }
        catch (Exception ex) { Debug.LogException(ex); _readbackBusy = false; }
    }

    // ---- Stop scan -> export the offline-reconstruction dataset package -------------------------
    private void SaveScan()
    {
        if (!_scanning) { SetStatus("Not scanning.\nHold a TRIGGER to start a scan."); return; }
        _scanning = false;
        try
        {
            string dir = _sessionDir ?? Path.Combine(Application.persistentDataPath, $"scan_{DateTime.Now:yyyyMMdd_HHmmss}");
            Directory.CreateDirectory(dir);
            if (_vOut != null && _vOut.Length > 0)
            {
                WritePly(Path.Combine(dir, "preview_mesh.ply"));
                WriteObj(Path.Combine(dir, "preview_mesh.obj"));
            }
            File.WriteAllText(Path.Combine(dir, "cameras.json"),
                "{\n  \"convention\": \"Unity left-handed (X-right, Y-up, Z-forward), meters; 'transform' = camera-to-world\",\n" +
                "  \"frames\": [\n" + (_camEntries != null ? string.Join(",\n", _camEntries) : "") + "\n  ]\n}\n");
            File.WriteAllText(Path.Combine(dir, "poses.json"),
                "[\n" + (_poseEntries != null ? string.Join(",\n", _poseEntries) : "") + "\n]\n");
            File.WriteAllText(Path.Combine(dir, "intrinsics.json"), _intrinsicsJson ?? "{}");
            WriteMetadata(Path.Combine(dir, "scan_metadata.json"), Path.GetFileName(dir));
            if (_log != null) File.WriteAllText(Path.Combine(dir, "log.txt"), _log.ToString());
            SetStatus($"DATASET SAVED ✓\n{_kfCount} images · {_kfRejected} rejected\npreview {_lastV:n0}v · {Path.GetFileName(dir)}\nB = new scan");
            Debug.Log($"[Capture] dataset exported {dir}: {_kfCount} accepted, {_kfRejected} rejected");
        }
        catch (Exception e) { SetStatus("Export failed:\n" + e.Message); Debug.LogException(e); }
    }

    // ---- quality-gated posed RGB keyframe capture (the dataset) ---------------------------------
    private void TryCaptureKeyframe()
    {
        if (_kfBusy || _pca == null || !_pca.IsPlaying || _sessionDir == null) return;
        if (!Permission.HasUserAuthorizedPermission(CAM_PERM)) return;
        if (Time.time - _tKf < kfInterval) return;
        Pose pose; try { pose = _pca.GetCameraPose(); } catch { return; }
        bool newView = (pose.position - _lastKfPos).magnitude >= kfMinMove || Quaternion.Angle(pose.rotation, _lastKfRot) >= kfMinDeg;
        if (!newView) return;                                  // duplicate viewpoint — not useful, skip silently
        _tKf = Time.time;
        if (_headSpeed > kfMaxHeadSpeed || _headTurn > kfMaxHeadTurn) { Reject("fast-motion", "⚠ slow down"); return; }
        var tex = _pca.GetTexture(); if (tex == null) return;
        Vector2Int res = _pca.CurrentResolution; if (res.x <= 0 || res.y <= 0) return;
        var mats = Shader.GetGlobalMatrixArray(IdReproj);
        var pk = new PendingKf { pose = pose, intr = _pca.Intrinsics, res = res,
                                 reproj = (mats != null && mats.Length > 0) ? mats[0] : Matrix4x4.identity };
        _kfBusy = true;
        AsyncGPUReadback.Request(tex, 0, TextureFormat.RGBA32, req => OnKfColor(req, pk));
    }

    private float _pkBlur, _pkBright;
    private void OnKfColor(AsyncGPUReadbackRequest req, PendingKf pk)
    {
        if (req.hasError) { _kfBusy = false; return; }
        var data = req.GetData<byte>();
        if (data.Length < pk.res.x * pk.res.y * 4) { _kfBusy = false; return; }
        ComputeQuality(data, pk.res.x, pk.res.y, out _pkBlur, out _pkBright);
        if (_pkBlur < kfMinBlur) { Reject($"blurry({_pkBlur:F0})", "⚠ blurry — hold steady"); _kfBusy = false; return; }
        if (_pkBright < kfMinBright) { Reject("too-dark", "⚠ too dark"); _kfBusy = false; return; }
        if (_pkBright > kfMaxBright) { Reject("overexposed", "⚠ too bright"); _kfBusy = false; return; }
        var colorBytes = data.ToArray();
        if (_depthLinMat != null && _depthCopyRT != null)
        {
            Graphics.Blit(Texture2D.whiteTexture, _depthCopyRT, _depthLinMat);
            AsyncGPUReadback.Request(_depthCopyRT, 0, TextureFormat.RFloat, req2 => OnKfDepth(req2, pk, colorBytes));
        }
        else OnKfDepth(default, pk, colorBytes);                // depth unavailable -> commit without depth gate
    }

    private void OnKfDepth(AsyncGPUReadbackRequest req2, PendingKf pk, byte[] colorBytes)
    {
        _kfBusy = false;
        float vf = 1f; bool haveDepth = _depthLinMat != null && !req2.hasError;
        NativeArray<float> depth = default;
        if (haveDepth)
        {
            depth = req2.GetData<float>();
            int valid = 0; for (int i = 0; i < depth.Length; i++) if (depth[i] > 0.05f) valid++;
            vf = (float)valid / Mathf.Max(1, depth.Length);
            if (vf < kfMinDepthValid) { Reject($"low-depth({vf:P0})", "⚠ get a clearer surface"); return; }
        }
        int idx = ++_kfCount;
        string img = $"images/frame_{idx:D6}.jpg";
        string dep = $"depth/depth_{idx:D6}.exr";
        try
        {
            var jpg = ImageConversion.EncodeArrayToJPG(colorBytes,
                UnityEngine.Experimental.Rendering.GraphicsFormat.R8G8B8A8_UNorm, (uint)pk.res.x, (uint)pk.res.y, 0, 88);
            File.WriteAllBytes(Path.Combine(_sessionDir, img), jpg);
            if (haveDepth)
            {
                var exr = ImageConversion.EncodeNativeArrayToEXR(depth,
                    UnityEngine.Experimental.Rendering.GraphicsFormat.R32_SFloat, (uint)_depthCopyRT.width, (uint)_depthCopyRT.height);
                File.WriteAllBytes(Path.Combine(_sessionDir, dep), exr.ToArray()); exr.Dispose();
            }
        }
        catch (Exception e) { Debug.LogException(e); }

        if (_intrinsicsJson == null) _intrinsicsJson = BuildIntrinsics(pk);
        _camEntries.Add(BuildCamEntry(idx, img, haveDepth ? dep : null, pk, _pkBlur, _pkBright, vf));
        _poseEntries.Add(BuildPoseEntry(img, pk));
        _coverBins.Add(ViewBin());
        MarkCoverage(pk.pose.position, pk.pose.rotation * Vector3.forward);
        _lastKfPos = pk.pose.position; _lastKfRot = pk.pose.rotation;
        _log.Append($"{img}  ACCEPT  blur={_pkBlur:F0} bright={_pkBright:F2} headSpd={_headSpeed:F2} depthValid={vf:F2}\n");
    }

    private void Reject(string reason, string warn = null)
    {
        _kfRejected++;
        if (warn != null) Warn(warn);
        _log?.Append($"(skip)  REJECT({reason})  headSpd={_headSpeed:F2} turn={_headTurn:F0}\n");
    }

    // Laplacian-variance sharpness (blur) + mean brightness from a strided luminance grid.
    private static void ComputeQuality(NativeArray<byte> rgba, int w, int h, out float blur, out float bright)
    {
        int stride = 8, gw = w / stride, gh = h / stride;
        var g = new float[gw * gh];
        double sum = 0;
        for (int y = 0; y < gh; y++)
        for (int x = 0; x < gw; x++)
        {
            int o = ((y * stride) * w + x * stride) * 4;
            float lum = rgba[o] * 0.299f + rgba[o + 1] * 0.587f + rgba[o + 2] * 0.114f;   // 0..255
            g[y * gw + x] = lum; sum += lum;
        }
        bright = (float)(sum / (gw * gh)) / 255f;
        double m = 0, m2 = 0; int n = 0;
        for (int y = 1; y < gh - 1; y++)
        for (int x = 1; x < gw - 1; x++)
        {
            float lap = 4f * g[y * gw + x] - g[(y - 1) * gw + x] - g[(y + 1) * gw + x] - g[y * gw + x - 1] - g[y * gw + x + 1];
            m += lap; m2 += lap * lap; n++;
        }
        double mean = m / Mathf.Max(1, n);
        blur = (float)Math.Sqrt(Math.Max(0, m2 / Mathf.Max(1, n) - mean * mean));         // std-dev of Laplacian
    }

    private string BuildIntrinsics(PendingKf pk)
    {
        var ci = CultureInfo.InvariantCulture;
        var intr = pk.intr; Vector2 sr = intr.SensorResolution; Vector2 cur = pk.res;
        Vector2 sc = new Vector2(cur.x / sr.x, cur.y / sr.y); sc /= Mathf.Max(sc.x, sc.y);
        float cropX = sr.x * (1 - sc.x) * 0.5f, cropY = sr.y * (1 - sc.y) * 0.5f;
        float fx = intr.FocalLength.x, fy = intr.FocalLength.y;
        float cx = intr.PrincipalPoint.x - cropX, cy = intr.PrincipalPoint.y - cropY;
        return "{\n" +
            "  \"model\": \"PINHOLE\",\n" +
            $"  \"width\": {pk.res.x},\n  \"height\": {pk.res.y},\n" +
            $"  \"fx\": {fx.ToString("F3", ci)},\n  \"fy\": {fy.ToString("F3", ci)},\n" +
            $"  \"cx\": {cx.ToString("F3", ci)},\n  \"cy\": {cy.ToString("F3", ci)},\n" +
            "  \"note\": \"Quest passthrough RGB after center-crop; pixel coords match images/*.jpg. No distortion (rectified).\"\n}\n";
    }

    private string BuildCamEntry(int idx, string img, string depthFile, PendingKf pk, float blur, float bright, float depthValid)
    {
        var ci = CultureInfo.InvariantCulture;
        var p = pk.pose.position; var q = pk.pose.rotation;
        var head = Camera.main != null ? Camera.main.transform : null;
        Vector3 hp = head ? head.position : p; Quaternion hq = head ? head.rotation : q;
        string M(Matrix4x4 m) { var s = new StringBuilder("["); for (int r = 0; r < 4; r++) { for (int c = 0; c < 4; c++) { s.Append(m[r, c].ToString("F5", ci)); if (!(r == 3 && c == 3)) s.Append(','); } } return s.Append(']').ToString(); }
        Matrix4x4 c2w = Matrix4x4.TRS(p, q, Vector3.one);
        return "    {" +
            $"\"id\":{idx},\"file\":\"{img}\",\"timestamp\":{(Time.time - _scanStart).ToString("F3", ci)}," +
            (depthFile != null ? $"\"depth\":\"{depthFile}\"," : "") +
            $"\"transform\":{M(c2w)}," +
            $"\"pos\":[{p.x.ToString("F4", ci)},{p.y.ToString("F4", ci)},{p.z.ToString("F4", ci)}]," +
            $"\"quat_xyzw\":[{q.x.ToString("F5", ci)},{q.y.ToString("F5", ci)},{q.z.ToString("F5", ci)},{q.w.ToString("F5", ci)}]," +
            $"\"headset_pos\":[{hp.x.ToString("F4", ci)},{hp.y.ToString("F4", ci)},{hp.z.ToString("F4", ci)}]," +
            $"\"headset_quat_xyzw\":[{hq.x.ToString("F5", ci)},{hq.y.ToString("F5", ci)},{hq.z.ToString("F5", ci)},{hq.w.ToString("F5", ci)}]," +
            $"\"depth_reproj\":{M(pk.reproj)}," +
            $"\"quality\":{{\"blur\":{blur.ToString("F1", ci)},\"brightness\":{bright.ToString("F3", ci)},\"depth_valid\":{depthValid.ToString("F2", ci)},\"head_speed\":{_headSpeed.ToString("F2", ci)},\"head_turn\":{_headTurn.ToString("F0", ci)}}}," +
            "\"accepted\":true}";
    }

    private string BuildPoseEntry(string img, PendingKf pk)
    {
        var ci = CultureInfo.InvariantCulture; var p = pk.pose.position; var q = pk.pose.rotation;
        return $"  {{\"file\":\"{img}\",\"pos\":[{p.x.ToString("F4", ci)},{p.y.ToString("F4", ci)},{p.z.ToString("F4", ci)}]," +
               $"\"quat_xyzw\":[{q.x.ToString("F5", ci)},{q.y.ToString("F5", ci)},{q.z.ToString("F5", ci)},{q.w.ToString("F5", ci)}]}}";
    }

    private void ClearScan()
    {
        _scanning = false; _previewMesh.Clear();
        _slotOf.Clear(); _slotChunk.Clear(); _nChunks = 0;
        _vOut = null; _nOut = null; _triOut = null;
        SetStatus("Cleared.\nHold a TRIGGER to scan");
    }

    private void WritePly(string path)
    {
        var ci = CultureInfo.InvariantCulture; var sb = new StringBuilder(1 << 20);
        int nv = _vOut.Length, nf = _triOut.Length / 3;
        sb.Append("ply\nformat ascii 1.0\ncomment RoomScan live chunked TSDF mesh\n");
        sb.Append("element vertex ").Append(nv).Append('\n');
        sb.Append("property float x\nproperty float y\nproperty float z\n");
        sb.Append("property float nx\nproperty float ny\nproperty float nz\n");
        sb.Append("element face ").Append(nf).Append('\n');
        sb.Append("property list uchar int vertex_index\nend_header\n");
        for (int i = 0; i < nv; i++)
        {
            var v = _vOut[i]; var nn = _nOut[i];
            sb.Append(v.x.ToString("F4", ci)).Append(' ').Append(v.y.ToString("F4", ci)).Append(' ').Append((-v.z).ToString("F4", ci)).Append(' ')
              .Append(nn.x.ToString("F3", ci)).Append(' ').Append(nn.y.ToString("F3", ci)).Append(' ').Append((-nn.z).ToString("F3", ci)).Append('\n');
        }
        for (int i = 0; i < _triOut.Length; i += 3)
            sb.Append("3 ").Append(_triOut[i]).Append(' ').Append(_triOut[i + 2]).Append(' ').Append(_triOut[i + 1]).Append('\n');
        File.WriteAllText(path, sb.ToString());
    }

    private void WriteObj(string path)
    {
        var ci = CultureInfo.InvariantCulture; var sb = new StringBuilder(1 << 20);
        sb.Append("# RoomScan live chunked TSDF mesh\n");
        for (int i = 0; i < _vOut.Length; i++)
        { var v = _vOut[i]; sb.Append("v ").Append(v.x.ToString("F4", ci)).Append(' ').Append(v.y.ToString("F4", ci)).Append(' ').Append((-v.z).ToString("F4", ci)).Append('\n'); }
        for (int i = 0; i < _nOut.Length; i++)
        { var nn = _nOut[i]; sb.Append("vn ").Append(nn.x.ToString("F3", ci)).Append(' ').Append(nn.y.ToString("F3", ci)).Append(' ').Append((-nn.z).ToString("F3", ci)).Append('\n'); }
        for (int i = 0; i < _triOut.Length; i += 3)
        { int a = _triOut[i] + 1, b = _triOut[i + 1] + 1, cc = _triOut[i + 2] + 1; sb.Append("f ").Append(a).Append("//").Append(a).Append(' ').Append(cc).Append("//").Append(cc).Append(' ').Append(b).Append("//").Append(b).Append('\n'); }
        File.WriteAllText(path, sb.ToString());
    }

    private void WriteMetadata(string path, string stamp)
    {
        var ci = CultureInfo.InvariantCulture;
        int verts = _vOut != null ? _vOut.Length : 0;
        int tris = _triOut != null ? _triOut.Length / 3 : 0;
        int coverPct = Mathf.Min(100, _coverBins.Count * 100 / 40);
        string j = "{\n" +
            $"  \"name\": \"{stamp}\",\n" +
            "  \"device\": \"Meta Quest 3\",\n" +
            "  \"purpose\": \"offline photogrammetry / Gaussian-splat dataset (Quest = capture device)\",\n" +
            $"  \"images\": {_kfCount},\n  \"rejected\": {_kfRejected},\n" +
            $"  \"coverage_bins\": {_coverBins.Count},\n  \"coverage_pct_est\": {coverPct},\n" +
            $"  \"duration_s\": {(Time.time - _scanStart).ToString("F1", ci)},\n" +
            "  \"world_units\": \"meters\",\n" +
            "  \"coordinate_space\": \"Unity left-handed (X-right, Y-up, Z-forward)\",\n" +
            "  \"files\": { \"images\": \"images/frame_*.jpg\", \"depth\": \"depth/depth_*.exr (linear meters, depth-cam frame)\", \"cameras\": \"cameras.json\", \"intrinsics\": \"intrinsics.json\", \"poses\": \"poses.json\", \"preview\": \"preview_mesh.ply (TSDF aid, NOT final)\" },\n" +
            $"  \"preview_mesh\": {{ \"vertices\": {verts}, \"triangles\": {tris}, \"note\": \"capture aid / fallback only\" }}\n" +
            "}\n";
        File.WriteAllText(path, j);
    }

    private void EnsureStatus()
    {
        if (_tm != null) return;
        var go = new GameObject("LiveScanStatus");
        _tm = go.AddComponent<TextMesh>();
        _tm.characterSize = 0.02f; _tm.fontSize = 72; _tm.anchor = TextAnchor.MiddleCenter;
        _tm.alignment = TextAlignment.Center; _tm.color = Color.white;
        var cam = Camera.main;
        if (cam != null) { go.transform.SetParent(cam.transform, false); go.transform.localPosition = new Vector3(0f, -0.32f, 1.5f); }
    }

    private void SetStatus(string s) { EnsureStatus(); if (_tm != null) _tm.text = s; Debug.Log("[LiveScan] " + s); }

    private void OnDestroy()
    {
        _tsdfBuf?.Release(); _weightBuf?.Release(); _activeBuf?.Release(); _clearBuf?.Release(); _slotChunkBuf?.Release();
        if (_depthCopyRT != null) _depthCopyRT.Release();
        if (_naTSDF.IsCreated) _naTSDF.Dispose();
        if (_naW.IsCreated) _naW.Dispose();
    }
}
