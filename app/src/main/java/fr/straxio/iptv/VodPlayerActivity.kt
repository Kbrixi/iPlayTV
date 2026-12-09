package fr.straxio.iptv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

/** Lecture d'un film ou d'épisodes de série, avec avance/retour et reprise. */
@OptIn(UnstableApi::class)
class VodPlayerActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var playerView: PlayerView
    private lateinit var titleBar: View
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var error: TextView
    private var player: ExoPlayer? = null

    private lateinit var urls: Array<String>
    private lateinit var titles: Array<String>
    private var subtitleText = ""
    private var poster: String? = null
    private var index = 0
    private var resumeMs = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_vod_player)
        prefs = Prefs(this)
        playerView = findViewById(R.id.vodPlayerView)
        titleBar = findViewById(R.id.vodTitleBar)
        title = findViewById(R.id.vodTitle)
        subtitle = findViewById(R.id.vodSubtitle)
        error = findViewById(R.id.vodError)
        playerView.keepScreenOn = true
        playerView.setControllerShowTimeoutMs(4000)
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            titleBar.visibility = v
        })

        urls = intent.getStringArrayExtra(EXTRA_URLS) ?: emptyArray()
        titles = intent.getStringArrayExtra(EXTRA_TITLES) ?: emptyArray()
        subtitleText = intent.getStringExtra(EXTRA_SUBTITLE) ?: ""
        poster = intent.getStringExtra(EXTRA_POSTER)
        index = savedInstanceState?.getInt(EXTRA_INDEX) ?: intent.getIntExtra(EXTRA_INDEX, 0)
        resumeMs = savedInstanceState?.getLong(KEY_POS, -1L) ?: -1L
        if (urls.isEmpty()) finish()
    }

    override fun onStart() {
        super.onStart()
        if (urls.isEmpty()) return
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(30000)
        val p = ExoPlayer.Builder(this, Players.renderers(this))
            .setTrackSelector(Players.trackSelector(this))
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        val items = urls.mapIndexed { i, u ->
            MediaItem.Builder().setUri(u).setMediaId(u)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(titles.getOrNull(i) ?: "").build())
                .build()
        }
        val start = if (resumeMs >= 0) resumeMs else prefs.resumePosition(urls[index])
        p.setMediaItems(items, index, start.coerceAtLeast(0))
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                index = p.currentMediaItemIndex
                showTitle()
            }

            override fun onPlayerError(e: PlaybackException) {
                error.text = "Lecture impossible\n(${e.errorCodeName})"
                error.visibility = View.VISIBLE
                playerView.showController()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) error.visibility = View.GONE
                if (state == Player.STATE_ENDED) {
                    prefs.saveResumePosition(urls[index], 0, 0)
                    finish()
                }
            }
        })
        p.prepare()
        p.playWhenReady = true
        playerView.player = p
        player = p
        showTitle()
        playerView.requestFocus()
        playerView.showController()
    }

    private fun showTitle() {
        title.text = titles.getOrNull(index) ?: ""
        subtitle.text = subtitleText
    }

    private fun savePosition() {
        val p = player ?: return
        val i = p.currentMediaItemIndex
        if (i in urls.indices) prefs.saveResumePosition(
            urls[i], p.currentPosition, p.duration, titles.getOrNull(i), poster, subtitleText
        )
        index = i
        resumeMs = p.currentPosition
    }

    override fun onStop() {
        super.onStop()
        savePosition()
        player?.release()
        player = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(EXTRA_INDEX, index)
        outState.putLong(KEY_POS, player?.currentPosition ?: resumeMs)
    }

    companion object {
        const val EXTRA_URLS = "urls"
        const val EXTRA_TITLES = "titles"
        const val EXTRA_SUBTITLE = "subtitle"
        const val EXTRA_INDEX = "index"
        const val EXTRA_POSTER = "poster"
        private const val KEY_POS = "pos"

        fun start(ctx: Context, urls: List<String>, titles: List<String>, index: Int, subtitle: String, poster: String? = null) {
            ctx.startActivity(
                Intent(ctx, VodPlayerActivity::class.java)
                    .putExtra(EXTRA_URLS, urls.toTypedArray())
                    .putExtra(EXTRA_TITLES, titles.toTypedArray())
                    .putExtra(EXTRA_INDEX, index)
                    .putExtra(EXTRA_SUBTITLE, subtitle)
                    .putExtra(EXTRA_POSTER, poster)
            )
        }
    }
}
