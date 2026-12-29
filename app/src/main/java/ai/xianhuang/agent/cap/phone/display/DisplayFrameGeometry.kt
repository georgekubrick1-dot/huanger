package ai.xianhuang.agent.cap.phone.display

/** ROTATION_0/90/180/270 分别为 0/1/2/3。物理缓冲不变,逻辑屏在四分之一圈时交换宽高。 */
internal data class DisplayFrameGeometry(val bufferWidth: Int, val bufferHeight: Int, val rotation: Int) {
    private val sideways get() = rotation == 1 || rotation == 3
    val width: Int get() = if (sideways) bufferHeight else bufferWidth
    val height: Int get() = if (sideways) bufferWidth else bufferHeight

    /** 按短边限制预览:横竖屏保持相近的像素量,避免横屏只剩一条低分辨率画面。 */
    fun previewWidth(shortSide: Int): Int =
        if (width > height) maxOf(1, (width.toLong() * shortSide / height).toInt()) else shortSide

    /**
     * 预览的短边:平时 [PREVIEW_SHORT_SIDE](小窗看着够,省内存);要高清(小画面拉满)时用 [HD_SHORT_SIDE] 和屏幕实际短边里小的那个,
     * 不放大超过屏幕本身。
     */
    fun previewShortSide(highRes: Boolean): Int =
        if (highRes) minOf(HD_SHORT_SIDE, minOf(bufferWidth, bufferHeight)) else PREVIEW_SHORT_SIDE

    fun previewSize(maxWidth: Int): Pair<Int, Int> {
        val w = minOf(maxWidth, width)
        return w to maxOf(1, (height.toLong() * w / width).toInt())
    }

    companion object {
        const val PREVIEW_SHORT_SIDE = 360
        const val HD_SHORT_SIDE = 1080
    }
}
