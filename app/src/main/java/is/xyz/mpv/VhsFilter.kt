package `is`.xyz.mpv

/**
 * Makes videos look like a video cassette. The values are those of "VHS Classic" from a script that the
 * user had before, so don't tune them.
 */
internal class VhsFilter {
    var isOn = false
        private set

    private var isApplied = false

    /** What `hwdec` was before, null if it didn't have to be changed */
    private var previousDecoder: String? = null

    fun setOn(on: Boolean) {
        if (on == isOn)
            return
        isOn = on
        if (on) {
            // The filters need the pictures in memory, "mediacodec" draws them right to a surface.
            val decoder = MPVLib.getPropertyString("hwdec") ?: ""
            if (DIRECT_DECODER in decoder.split(',')) {
                previousDecoder = decoder
                MPVLib.setPropertyString("hwdec", "mediacodec-copy")
            }
            update()
        } else {
            if (isApplied)
                MPVLib.command(arrayOf("vf", "remove", "@$LABEL"))
            isApplied = false
            previousDecoder?.let { MPVLib.setPropertyString("hwdec", it) }
            previousDecoder = null
        }
    }

    /**
     * Adds the filters as soon as the pictures are in memory. mpv gives up on a filter for good when it
     * gets a single picture from the old decoder.
     * To be called when [FORMAT_PROPERTY] changes.
     */
    fun update() {
        // there is no format before the first picture, the decoder is the right one from the start then
        if (!isOn || isApplied || MPVLib.getPropertyString(FORMAT_PROPERTY) == DIRECT_DECODER)
            return
        isApplied = true
        MPVLib.command(arrayOf("vf", "add", "@$LABEL:lavfi=[$FILTERS]"))
    }

    /** To be called before the user's choice of a decoder is applied, which is the one to keep then */
    fun onDecoderChosen(decoder: String) {
        previousDecoder = null
        if (decoder == DIRECT_DECODER)
            setOn(false)
    }

    companion object {
        /** Format of the pictures that come from the decoder */
        const val FORMAT_PROPERTY = "video-params/pixelformat"

        private const val LABEL = "vhs"
        private const val DIRECT_DECODER = "mediacodec"
        private const val FILTERS = "scale=-2:360:flags=fast_bilinear,boxblur=1:1,eq=saturation=0.72," +
                "chromashift=cbh=3:crh=-3,noise=alls=14:allf=t"
    }
}
