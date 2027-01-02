package com.nuvio.tv.ui.screens.player

/**
 * The streams the stream screen found for the content that is about to play, so the dubbing
 * picker in the player can offer their audio tracks without searching the plugins again.
 * One-shot and keyed by playback URL, like [StreamSidecarSubtitles], so a leftover entry cannot
 * attach to another playback.
 */
object DubbingSourceHandoff {
    /** One alternative stream of the same content: where to read it and what to show. */
    data class Source(
        val url: String,
        val label: String,
        val addonName: String?,
        val headers: Map<String, String>,
        /** Stream-screen group this source belongs to (addon or plugin repository name). */
        val groupName: String = addonName.orEmpty(),
    )

    @Volatile
    private var playbackUrl: String? = null

    @Volatile
    private var sources: List<Source> = emptyList()

    fun set(url: String?, sources: List<Source>) {
        val playbackUrl = url?.takeIf { it.isNotBlank() }
        this.playbackUrl = playbackUrl
        this.sources = if (playbackUrl == null) emptyList() else sources
    }

    fun forUrl(url: String): List<Source> {
        val storedUrl = playbackUrl ?: return emptyList()
        return if (storedUrl == url) sources else emptyList()
    }
}
