using UnityEngine;

/// <summary>
/// Thin bootstrapper kept on the scene object so no GUI scene editing is needed.
/// It just spins up the live TSDF scanner (see <see cref="LiveScanSessionManager"/>),
/// which is the real Milestone-1 scanner that replaced the old MRUK-mesh / point-cloud exporters.
/// </summary>
public class RoomMeshExporter : MonoBehaviour
{
    private void Start()
    {
        if (GetComponent<LiveScanSessionManager>() == null)
            gameObject.AddComponent<LiveScanSessionManager>();
    }
}
