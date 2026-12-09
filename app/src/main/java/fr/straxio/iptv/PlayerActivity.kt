package fr.straxio.iptv

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.dispose
import coil.load

@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {

    private lateinit var playerView: PlayerView
    private lateinit var infoBar: View
    private lateinit var infoLogo: ImageView
    private lateinit var infoName: TextView
    private lateinit var infoDetail: TextView
    private lateinit var errorText: TextView

    private var player: ExoPlayer? = null
    private var index = 0
    private var attempt = 0 // 0 = URL d'origine, 1 = variante HLS
    private val handler = Handler(Looper.getMainLooper())
    private val hideInfo = Runnable { infoBar.visibility = View.GONE }
    private var digits = ""
    private val applyDigits = Runnable { jumpToNumber() }

    private val list get() = ChannelRepo.playlist

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.playerView)
        infoBar = findViewById(R.id.infoBar)
        infoLogo = findViewById(R.id.infoLogo)
        infoName = findViewById(R.id.infoName)
        infoDetail = findViewById(R.id.infoDetail)
        errorText = findViewById(R.id.errorText)
        playerView.keepScreenOn = true

        index = savedInstanceState?.getInt(EXTRA_INDEX) ?: intent.getIntExtra(EXTRA_INDEX, 0)
        if (list.isEmpty()) { finish(); return }
        index = index.coerceIn(0, list.size - 1)
    }

    override fun onStart() {
        super.onStart()
        if (list.isEmpty()) return
        createPlayer()
        playCurrent(showInfo = true)
    }

    override fun onStop() {
        super.onStop()
        player?.release()
        player = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(EXTRA_INDEX, index)
    }

    private fun createPlayer() {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (attempt == 0) {
                    attempt = 1
                    startMedia()
                } else {
                    errorText.text = "Impossible de lire « ${list[index].name} »\n(${error.errorCodeName})"
                    errorText.visibility = View.VISIBLE
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) errorText.visibility = View.GONE
            }
        })
        playerView.player = p
        player = p
    }

    private fun playCurrent(showInfo: Boolean) {
        attempt = 0
        errorText.visibility = View.GONE
        startMedia()
        if (showInfo) showInfoBar()
    }

    private fun startMedia() {
        val p = player ?: return
        val ch = list[index]
        val item = if (attempt == 0) {
            val b = MediaItem.Builder().setUri(ch.url)
            if (ch.url.contains(".m3u8", ignoreCase = true)) b.setMimeType(MimeTypes.APPLICATION_M3U8)
            b.build()
        } else {
            // Deuxième essai : beaucoup de serveurs Xtream servent aussi le flux en HLS.
            val url = if (ch.url.endsWith(".ts", ignoreCase = true)) ch.url.dropLast(3) + ".m3u8" else ch.url
            MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
        }
        p.setMediaItem(item)
        p.prepare()
        p.playWhenReady = true
    }

    private fun showInfoBar() {
        val ch = list[index]
        infoName.text = "${index + 1}.  ${ch.name}"
        infoDetail.text = ch.group
        if (ch.logo != null) infoLogo.load(ch.logo) else { infoLogo.dispose(); infoLogo.setImageDrawable(null) }
        infoBar.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, 4000)
    }

    private fun zap(delta: Int) {
        if (list.isEmpty()) return
        index = (index + delta + list.size) % list.size
        playCurrent(showInfo = true)
    }

    private fun jumpToNumber() {
        val n = digits.toIntOrNull()
        digits = ""
        if (n != null && n in 1..list.size) {
            index = n - 1
            playCurrent(showInfo = true)
        } else {
            infoBar.visibility = View.GONE
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                zap(+1); return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                zap(-1); return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                showInfoBar(); return true
            }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                if (digits.length < 5) digits += (keyCode - KeyEvent.KEYCODE_0).toString()
                infoName.text = digits
                infoDetail.text = "Aller à la chaîne…"
                infoLogo.setImageDrawable(null)
                infoBar.visibility = View.VISIBLE
                handler.removeCallbacks(hideInfo)
                handler.removeCallbacks(applyDigits)
                handler.postDelayed(applyDigits, 1800)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }

    companion object {
        const val EXTRA_INDEX = "index"
    }
}
