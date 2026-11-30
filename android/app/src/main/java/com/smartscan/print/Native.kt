package com.smartscan.print

/** Bridge to the shared C++/OpenCV engine (engine/src). */
object Native {
    const val MODE_AUTO = 0
    const val MODE_ORIGINAL = 1
    const val MODE_BW = 2
    const val MODE_SAVER = 3
    const val MODE_MAGIC = 4
    const val MODE_GRAY = 5

    init {
        System.loadLibrary("smartscan_jni")
    }

    /**
     * Returns a page handle (0 when the data cannot be decoded). info = [recommended, applied, w, h].
     * quad = null (detect automatically when crop != 0) or 8 numbers x0,y0..x3,y3 normalised 0..1 in the
     * image after rotation: exactly that area is kept.
     */
    @JvmStatic external fun process(data: ByteArray, mode: Int, crop: Int, rotate: Int, quad: FloatArray?, info: IntArray): Long

    /**
     * Live preview: finds the page in a camera Y plane. out = 11 floats: 8 corner coordinates of the upright
     * frame (0..1), sharpness, brightness, frame aspect. Returns true when a page outline was found.
     */
    @JvmStatic external fun detectGray(y: ByteArray, w: Int, h: Int, stride: Int, rotate: Int, out: FloatArray): Boolean

    /** Suggested page corners for a still image (8 floats, normalised, after rotation). */
    @JvmStatic external fun detectImage(data: ByteArray, rotate: Int, out: FloatArray): Boolean

    /** fmt: 0 = PNG, 1 = JPEG. maxSide 0 = full size. */
    @JvmStatic external fun encode(handle: Long, fmt: Int, quality: Int, maxSide: Int): ByteArray?

    @JvmStatic external fun free(handle: Long)

    /** Plain picture to page (no processing), for the PDF tools. Returns 0 on failure. */
    @JvmStatic external fun fromImage(data: ByteArray, maxSide: Int): Long

    /** Brightness / contrast (-100..100) on a colour or gray page; black & white pages are unchanged. */
    @JvmStatic external fun adjust(handle: Long, brightness: Int, contrast: Int)

    @JvmStatic external fun buildPdf(
        handles: LongArray, paperW: Double, paperH: Double, margin: Double, quality: Int
    ): ByteArray?
}
