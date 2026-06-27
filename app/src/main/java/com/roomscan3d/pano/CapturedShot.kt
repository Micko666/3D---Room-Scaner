package com.roomscan3d.pano

/**
 * One captured panorama frame: RGB pixels plus the camera->world rotation and intrinsics
 * needed to project it onto the equirectangular canvas.
 *
 * @param rot 9 floats = camera basis columns in world space:
 *            [Xx,Xy,Xz, Yx,Yy,Yz, Zx,Zy,Zz]. Camera looks along -Z.
 */
class CapturedShot(
    val rgb: ByteArray,      // w*h*3
    val w: Int,
    val h: Int,
    val fx: Float, val fy: Float, val cx: Float, val cy: Float,
    val rot: FloatArray
)
