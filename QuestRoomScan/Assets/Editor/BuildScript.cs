using System.IO;
using UnityEditor;
using UnityEditor.Build.Reporting;
using UnityEditor.PackageManager;
using UnityEditor.PackageManager.Requests;
using UnityEngine;
using UnityEngine.XR.OpenXR;
using UnityEditor.XR.OpenXR.Features;

/// <summary>CLI build entry point: `Unity -batchmode -buildTarget Android -executeMethod BuildScript.BuildQuest -quit`</summary>
public static class BuildScript
{
    // --- Phase 1: add the Meta OpenXR package that provides the depth/occlusion subsystem. ---
    // Run WITHOUT -quit:  Unity -batchmode -executeMethod BuildScript.AddDepthPackage
    private static AddRequest _addReq;
    public static void AddDepthPackage()
    {
        Debug.Log("[BuildScript] Adding com.unity.xr.meta-openxr (latest compatible)…");
        _addReq = Client.Add("com.unity.xr.meta-openxr");
        EditorApplication.update += PollAdd;
    }

    private static void PollAdd()
    {
        if (_addReq == null || !_addReq.IsCompleted) return;
        EditorApplication.update -= PollAdd;
        if (_addReq.Status == StatusCode.Success)
        { Debug.Log("PKG_OK " + _addReq.Result.packageId); EditorApplication.Exit(0); }
        else
        { Debug.LogError("PKG_FAIL " + (_addReq.Error != null ? _addReq.Error.message : "unknown")); EditorApplication.Exit(1); }
    }

    public static void BuildQuest()
    {
        EnablePassthroughCamera();
        EnableMetaOcclusion();

        string[] scenes = { "Assets/RoomScan.unity" };
        string outDir = Path.Combine(Directory.GetCurrentDirectory(), "Build");
        Directory.CreateDirectory(outDir);
        string apk = Path.Combine(outDir, "QuestRoomScan.apk");

        var opts = new BuildPlayerOptions
        {
            scenes = scenes,
            locationPathName = apk,
            target = BuildTarget.Android,
            targetGroup = BuildTargetGroup.Android,
            options = BuildOptions.None
        };

        BuildReport report = BuildPipeline.BuildPlayer(opts);
        ReportDone(report, apk);
    }

    /// <summary>Enables Passthrough Camera Access so OVRManifestPreprocessor adds the
    /// horizonos.permission.HEADSET_CAMERA permission to the built manifest.</summary>
    private static void EnablePassthroughCamera()
    {
        var cfg = OVRProjectConfig.CachedProjectConfig;
        if (cfg == null) { Debug.LogWarning("No OVRProjectConfig"); return; }
        if (cfg.insightPassthroughSupport == OVRProjectConfig.FeatureSupport.None)
            cfg.insightPassthroughSupport = OVRProjectConfig.FeatureSupport.Supported;
        cfg.isPassthroughCameraAccessEnabled = true;
        OVRProjectConfig.CommitProjectConfig(cfg);
        Debug.Log("[BuildScript] Passthrough Camera Access enabled in project config.");
    }

    /// <summary>Enables the Meta "Occlusion" (Environment Depth) OpenXR feature for Android so
    /// EnvironmentDepthManager.IsSupported becomes true. Uses the base OpenXRFeature API (no hard
    /// dependency on the meta-openxr assembly) and matches by feature name.</summary>
    private static void EnableMetaOcclusion()
    {
        // Register features from newly-installed packages (meta-openxr, composition layers) into settings.
        FeatureHelpers.RefreshFeatures(BuildTargetGroup.Android);

        var settings = OpenXRSettings.GetSettingsForBuildTargetGroup(BuildTargetGroup.Android);
        if (settings == null) { Debug.LogWarning("[BuildScript] No Android OpenXR settings."); return; }
        // Enable exactly: Meta Quest Session + Occlusion (depth) and Composition Layers (its validation
        // rule blocks the build because meta-openxr pulls that package in).
        var want = new System.Collections.Generic.HashSet<string>
        { "ARSessionFeature", "AROcclusionFeature", "OpenXRCompositionLayersFeature" };
        var features = settings.GetFeatures();
        int enabled = 0;
        foreach (var f in features)
        {
            if (f == null) continue;
            if (want.Contains(f.GetType().Name))
            {
                if (!f.enabled) { f.enabled = true; enabled++; }
                Debug.Log($"[BuildScript] -> OpenXR feature ENABLED: {f.name} ({f.GetType().Name})");
            }
        }
        if (enabled == 0) Debug.LogWarning("[BuildScript] No target OpenXR features found to enable.");
        EditorUtility.SetDirty(settings);
        AssetDatabase.SaveAssets();
    }

    private static void ReportDone(BuildReport report, string apk)
    {
        var s = report.summary;
        if (s.result == BuildResult.Succeeded)
            Debug.Log($"BUILD_OK path={apk} sizeBytes={s.totalSize}");
        else
            Debug.LogError($"BUILD_FAILED result={s.result} errors={s.totalErrors}");
    }
}
