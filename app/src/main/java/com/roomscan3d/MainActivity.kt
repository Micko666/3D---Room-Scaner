package com.roomscan3d

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.ar.core.ArCoreApk
import com.roomscan3d.data.ScanItem
import com.roomscan3d.data.ScanRepository
import com.roomscan3d.data.ScanType
import com.roomscan3d.databinding.ActivityMainBinding
import com.roomscan3d.ui.ScanAdapter
import java.util.ArrayList

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: ScanRepository
    private lateinit var adapter: ScanAdapter
    private val handler = Handler(Looper.getMainLooper())

    private var pendingMode = Mode.SCAN

    private enum class Mode { SCAN, PANO }

    private val requestCamera =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchFor(pendingMode)
            else binding.supportChip.text = "Camera permission is required to scan."
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repo = ScanRepository(this)
        adapter = ScanAdapter(onOpen = ::openScan, onShare = ::shareScan, onDelete = ::confirmDelete)
        binding.scansList.layoutManager = LinearLayoutManager(this)
        binding.scansList.adapter = adapter

        binding.startButton.setOnClickListener { ensurePermissionAndStart(Mode.SCAN) }
        binding.panoButton.setOnClickListener { ensurePermissionAndStart(Mode.PANO) }
    }

    override fun onResume() {
        super.onResume()
        checkArCoreSupport()
        refreshScans()
    }

    private fun refreshScans() {
        val scans = repo.listScans()
        adapter.submit(scans)
        binding.emptyState.visibility = if (scans.isEmpty()) android.view.View.VISIBLE
            else android.view.View.GONE
        binding.sectionLabel.text = if (scans.isEmpty()) "MY SCANS" else "MY SCANS · ${scans.size}"
    }

    private fun checkArCoreSupport() {
        val availability = ArCoreApk.getInstance().checkAvailability(this)
        if (availability.isTransient) {
            handler.postDelayed({ checkArCoreSupport() }, 200)
            return
        }
        if (availability.isSupported) {
            binding.supportChip.text = "ARCore Depth ready ✓"
            binding.startButton.isEnabled = true
            binding.panoButton.isEnabled = true
        } else {
            binding.supportChip.text = "Device not supported by ARCore"
            binding.startButton.isEnabled = false
            binding.panoButton.isEnabled = false
        }
    }

    private fun ensurePermissionAndStart(mode: Mode) {
        pendingMode = mode
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            launchFor(mode)
        } else {
            requestCamera.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchFor(mode: Mode) {
        when (mode) {
            Mode.SCAN -> startActivity(Intent(this, ScanActivity::class.java))
            Mode.PANO -> startActivity(Intent(this, com.roomscan3d.pano.PanoActivity::class.java))
        }
    }

    private fun openScan(item: ScanItem) {
        when (item.type) {
            ScanType.SCAN -> startActivity(com.roomscan3d.viewer.ViewerActivity.intent(this, item.file))
            ScanType.PANO -> startActivity(com.roomscan3d.pano.PanoViewerActivity.intent(this, item.file))
        }
    }

    private fun shareScan(item: ScanItem) {
        if (item.type == ScanType.PANO) {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uriFor(item.file.absoluteFile))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(share, "Share 360° photo"))
            return
        }
        val uris = ArrayList<Uri>()
        uris.add(uriFor(item.file.absoluteFile))
        if (item.obj.exists()) uris.add(uriFor(item.obj.absoluteFile))
        val share = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/octet-stream"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_TEXT, "RoomScan 3D: ${item.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(share, "Share scan"))
    }

    private fun confirmDelete(item: ScanItem) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete scan?")
            .setMessage("This permanently removes ${item.name} (.ply and .obj).")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                repo.delete(item)
                refreshScans()
            }
            .show()
    }

    private fun uriFor(file: java.io.File): Uri =
        FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
}
