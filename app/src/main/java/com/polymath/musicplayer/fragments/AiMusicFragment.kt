package com.polymath.musicplayer.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.polymath.musicplayer.PlayerState
import com.polymath.musicplayer.R
import com.polymath.musicplayer.PlaylistManager
import com.polymath.musicplayer.model.OnlineSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * AI DJ chat - describe a vibe, get a real playable playlist.
 * Backed by /ai/music-ask on the music server -> local GPU assistant.
 */
class AiMusicFragment : Fragment() {

    private sealed class Item
    private data class Text(val msg: String, val fromUser: Boolean) : Item()
    private data class Track(val song: OnlineSong) : Item()
    private data class Action(val label: String, val kind: String) : Item()

    private lateinit var recycler: RecyclerView
    private lateinit var input: EditText
    private lateinit var sendBtn: ImageButton
    private lateinit var quickRow: LinearLayout

    private val items = mutableListOf<Item>()
    private val history = mutableListOf<Pair<String, String>>() // (user, bot)
    private var lastTracks: List<OnlineSong> = emptyList()
    private var lastQuestion = ""
    private var djBlendMs = 12000 // beat-matched blend window
    private var djPending = false
    private var busy = false

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(150, TimeUnit.SECONDS)
        .build()

    private val quickPrompts = listOf(
        "\uD83C\uDFAF Made for you",
        "Afrobeats workout",
        "Chill highlife sunday morning",
        "Lo-fi for studying",
        "Naija pop road trip",
        "R&B slow jams tonight"
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_ai_music, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        recycler = view.findViewById(R.id.aiChatRecycler)
        input = view.findViewById(R.id.aiChatInput)
        sendBtn = view.findViewById(R.id.aiChatSend)
        quickRow = view.findViewById(R.id.aiQuickRow)

        recycler.layoutManager = LinearLayoutManager(requireContext())
        recycler.adapter = adapter

        for (p in quickPrompts) {
            val chip = TextView(requireContext()).apply {
                text = p
                textSize = 12f
                setPadding(22, 10, 22, 10)
                setBackgroundResource(R.drawable.bg_genre_chip)
                setTextColor(resources.getColor(R.color.text_primary, null))
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = 12
                layoutParams = lp
                setOnClickListener { if (p.contains("Made for you")) forYou() else ask(p) }
            }
            quickRow.addView(chip)
        }

        sendBtn.setOnClickListener { go() }
        input.setOnEditorActionListener { _, _, _ -> go(); true }

        items.add(Text("Tell me a vibe and I'll build it from real songs. Try a chip below!", false))
        redraw()
    }

    private fun go(): Boolean {
        val q = input.text.toString().trim()
        if (q.isEmpty() || busy) return true
        input.setText("")
        ask(q)
        return true
    }

    private fun ask(q: String) {
        if (busy || !isAdded) return
        busy = true
        lastQuestion = q
        items.add(Text(q, true))
        val typingIdx = items.size
        items.add(Text("Finding songs...", false))
        redraw()

        lifecycleScope.launch {
            try {
                // Render's deployed image lacks /ai/* — divert AI traffic to the tunnel
                val base = com.polymath.musicplayer.ServerConfig.aiBaseUrl(requireContext()).removeSuffix("/")
                val body = JSONObject().apply {
                    put("question", q)
                    put("history", org.json.JSONArray().apply {
                        history.forEach { (u, b) ->
                            put(JSONObject().put("role", "user").put("content", u))
                            put(JSONObject().put("role", "bot").put("content", b))
                        }
                    })
                    put("recent_artists", org.json.JSONArray(recentArtists()))
                    if (djPending) put("mode", "dj")
                }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())

                val req = Request.Builder()
                    .url("$base/ai/music-ask")
                    .header("ngrok-skip-browser-warning", "true")
                    .post(body)
                    .build()

                val resp = withContext(Dispatchers.IO) { client.newCall(req).execute() }
                resp.use { r ->
                    val json = JSONObject(r.body?.string() ?: "{}")
                    if (!r.isSuccessful) throw Exception(json.optString("error", "HTTP ${r.code}"))

                    val intro = json.optString("answer", "")
                    val tracks = json.optJSONArray("tracks")

                    // replace typing bubble
                    items[typingIdx] = Text(intro.ifBlank { "Here's your mix" }, false)

                    for (i in 0 until (tracks?.length() ?: 0)) {
                        val t = tracks!!.getJSONObject(i)
                        val vid = t.optString("videoId")
                        val title = t.optString("title")
                        if (vid.isBlank() || title.isBlank()) continue
                        items.add(Track(OnlineSong(
                            id = vid,
                            title = title,
                            artist = t.optString("artist"),
                            artworkUrl = t.optString("thumbnail").ifBlank { null },
                            audioUrl = "",
                            durationMs = t.optLong("duration_s") * 1000L,
                            source = "ai",
                            videoId = vid
                        )))
                    }

                    // collect shown tracks for Play-all / follow-ups
                    val shown = mutableListOf<OnlineSong>()
                    for (it2 in items) if (it2 is Track) shown.add(it2.song)
                    if (shown.size >= 3 && !items.any { it is Action && it.kind == "playall" }) {
                        items.add(Action("\u25B6  Play all", "playall"))
                        items.add(Action("\uD83C\uDFA7  DJ mix", "dj"))
                        items.add(Action("\u2B07  Download all", "downloadall"))
                        items.add(Action("\uD83D\uDCBE  Save as playlist", "savepl"))
                        items.add(Action("More like this", "more"))
                    }
                    if (shown.isNotEmpty()) lastTracks = shown

                    // register tempos so crossfades pitch-match
                    for (i3 in 0 until (tracks?.length() ?: 0)) {
                        val t = tracks!!.getJSONObject(i3)
                        val b = t.optDouble("bpm", 0.0)
                        if (b > 0) PlayerState.registerBpm(t.optString("videoId"), b.toFloat())
                    }

                    if (djPending) {
                        djPending = false
                        if (shown.isNotEmpty()) {
                            PlayerState.setQueue(shown.map { (it.videoId ?: it.id) to it }, 0)
                            val first2 = shown.first()
                            PlayerState.playFromVideoId(first2.videoId ?: first2.id, first2)
                            Toast.makeText(context,
                                "DJ set live — beat-matched, ${djBlendMs / 1000}s blends",
                                Toast.LENGTH_LONG).show()
                            startActivity(android.content.Intent(requireContext(),
                                com.polymath.musicplayer.NowPlayingActivity::class.java))
                        }
                    }

                    history.add(q to intro)
                    if (history.size > 3) history.removeAt(0)
                }
            } catch (e: Exception) {
                if (typingIdx < items.size) items[typingIdx] =
                    Text("Couldn't reach the AI DJ (${e.message}). Check your connection and try again.", false)
            } finally {
                busy = false
                if (isAdded) redraw()
            }
        }
    }

    private fun forYou() {
        if (busy || !isAdded) return
        busy = true
        val deviceId = com.polymath.musicplayer.SyncManager.deviceId(requireContext())
        items.add(Text("\uD83C\uDFAF Make me something I\u2019ll like", true))
        val typingIdx = items.size
        items.add(Text("Reading your listening habits...", false))
        redraw()

        lifecycleScope.launch {
            try {
                // Render's deployed image lacks /ai/* — divert AI traffic to the tunnel
                val base = com.polymath.musicplayer.ServerConfig.aiBaseUrl(requireContext()).removeSuffix("/")
                val body = JSONObject().apply {
                    put("deviceId", deviceId)
                    put("limit", 8)
                }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
                val req = Request.Builder()
                    .url("$base/ai/recommend")
                    .header("ngrok-skip-browser-warning", "true")
                    .post(body).build()
                client.newCall(req).execute().use { r ->
                    val json = JSONObject(r.body?.string() ?: "{}")
                    if (!r.isSuccessful) throw Exception(json.optString("error", "HTTP ${r.code}"))
                    items[typingIdx] = Text(json.optString("answer", "Your mix"), false)
                    val tracks = json.optJSONArray("tracks")
                    for (i in 0 until (tracks?.length() ?: 0)) {
                        val t = tracks!!.getJSONObject(i)
                        val vid = t.optString("videoId"); val title = t.optString("title")
                        if (vid.isBlank() || title.isBlank()) continue
                        val reason = t.optString("reason", "")
                        val song = OnlineSong(
                            id = vid, title = title,
                            artist = t.optString("artist"),
                            artworkUrl = t.optString("thumbnail").ifBlank { null },
                            audioUrl = "", durationMs = t.optLong("duration_s") * 1000L,
                            source = "ai", videoId = vid
                        )
                        items.add(Track(song))
                        if (reason.isNotBlank()) items.add(Text("\u2192 $reason", false))
                    }
                }
            } catch (e: Exception) {
                if (typingIdx < items.size) items[typingIdx] =
                    Text("Couldn't reach the AI DJ (${e.message}).", false)
            } finally {
                busy = false
                if (isAdded) redraw()
            }
        }
    }

    private fun redraw() { adapter.notifyDataSetChanged() }

    private fun recentArtists(): List<String> {
        return try {
            val prefs = requireContext().getSharedPreferences("play_history", android.content.Context.MODE_PRIVATE)
            val raw = prefs.getString("history_json", "") ?: ""
            raw.split("|||").filter { it.isNotBlank() }
                .mapNotNull { it.split(":::").getOrNull(2)?.takeIf { a -> a.isNotBlank() } }
                .distinct().take(5)
        } catch (_: Exception) { emptyList() }
    }

    private fun onAction(kind: String) {
        when (kind) {
            "playall" -> {
                if (lastTracks.isEmpty()) return
                PlayerState.setQueue(lastTracks.map { (it.videoId ?: it.id) to it }, 0)
                val first = lastTracks.first()
                PlayerState.playFromVideoId(first.videoId ?: first.id, first)
                Toast.makeText(context, "Playing all ${lastTracks.size} songs", Toast.LENGTH_SHORT).show()
                startActivity(android.content.Intent(requireContext(), com.polymath.musicplayer.NowPlayingActivity::class.java))
            }
            "dj" -> {
                // Analyze BPMs server-side, order a tempo-flowing set,
                // then launch it with long beat-matched blends.
                PlayerState.setCrossfade(djBlendMs)
                djPending = true
                Toast.makeText(context, "Building beat-matched set...", Toast.LENGTH_SHORT).show()
                ask(lastQuestion.ifBlank { "party mix" })
            }
            "downloadall" -> {
                val ctx = context ?: return
                if (lastTracks.isEmpty()) return
                var queued = 0
                for (t in lastTracks) {
                    if (!com.polymath.musicplayer.OfflineDownloadManager.isDownloaded(
                            ctx, t.videoId ?: t.id)) {
                        com.polymath.musicplayer.OfflineDownloadManager.downloadSong(ctx, t)
                        queued++
                    }
                }
                Toast.makeText(ctx,
                    if (queued == 0) "All already downloaded" else "Downloading $queued songs...",
                    Toast.LENGTH_LONG).show()
            }
            "savepl" -> {
                val ctx = context ?: return
                if (lastTracks.isEmpty()) return
                val input = EditText(ctx).apply { hint = "Playlist name" }
                androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle("Save ${lastTracks.size} tracks as playlist")
                    .setView(input)
                    .setPositiveButton("Save") { _, _ ->
                        val pl = PlaylistManager.save(ctx, null,
                            input.text.toString().trim().ifBlank { "AI mix" }, lastTracks)
                        Toast.makeText(ctx, "Saved \"${pl.name}\" (${pl.songs.size} songs)",
                            Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null).show()
            }
            "more" -> ask("more songs like these")
        }
    }

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is Track -> 1
            is Action -> 2
            else -> 0
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            return when (viewType) {
                1 -> TrackVH(inf.inflate(R.layout.item_ai_chat_track, parent, false))
                2 -> TextVH(inf.inflate(R.layout.item_ai_chat_action, parent, false))
                else -> TextVH(inf.inflate(R.layout.item_ai_chat_text, parent, false))
            }
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is Action -> {
                    val vh = holder as TextVH
                    vh.text.text = item.label
                    vh.text.setBackgroundResource(R.drawable.bg_genre_chip)
                    vh.text.setTextColor(resources.getColor(R.color.green_accent, null))
                    vh.text.textSize = 13f
                    val lp = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.WRAP_CONTENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT
                    )
                    lp.marginEnd = 12; lp.marginStart = 0; lp.topMargin = 4
                    vh.itemView.layoutParams = lp
                    vh.itemView.setOnClickListener { onAction(item.kind) }
                }
                is Text -> {
                    val vh = holder as TextVH
                    vh.text.text = item.msg
                    // user bubbles align right via layout params
                    val lp = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.WRAP_CONTENT,
                        RecyclerView.LayoutParams.WRAP_CONTENT
                    )
                    lp.marginStart = if (item.fromUser) 120 else 0
                    lp.marginEnd = if (item.fromUser) 0 else 120
                    lp.topMargin = 6
                    vh.itemView.layoutParams = lp
                    vh.text.alpha = if (item.fromUser) 0.85f else 1f
                }
                is Track -> {
                    val vh = holder as TrackVH
                    vh.title.text = item.song.title
                    vh.artist.text = item.song.artist
                    val secs = item.song.durationMs / 1000
                    vh.duration.text = if (secs > 0) "%d:%02d".format(secs / 60, secs % 60) else ""
                    Glide.with(vh.thumb)
                        .load(item.song.artworkUrl)
                        .placeholder(R.drawable.ic_music_note)
                        .into(vh.thumb)
                    vh.row.setOnClickListener {
                        PlayerState.playFromVideoId(item.song.videoId ?: item.song.id, item.song)
                        Toast.makeText(vh.row.context, "Playing ${item.song.title}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    class TextVH(v: View) : RecyclerView.ViewHolder(v) {
        val text: TextView = v.findViewById(R.id.chatText)
    }

    class TrackVH(v: View) : RecyclerView.ViewHolder(v) {
        val row: View = v
        val thumb: android.widget.ImageView = v.findViewById(R.id.trackThumb)
        val title: TextView = v.findViewById(R.id.trackTitle)
        val artist: TextView = v.findViewById(R.id.trackArtist)
        val duration: TextView = v.findViewById(R.id.trackDuration)
    }
}
