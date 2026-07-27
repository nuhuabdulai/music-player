package com.polymath.musicplayer.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.polymath.musicplayer.R
import com.polymath.musicplayer.model.LastFmArtist

class SimilarArtistAdapter(
    private val artists: MutableList<LastFmArtist>,
    private val onClick: (String) -> Unit
) : RecyclerView.Adapter<SimilarArtistAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val art: ImageView = view.findViewById(R.id.similarArtistArt)
        val name: TextView = view.findViewById(R.id.similarArtistName)
        val listeners: TextView = view.findViewById(R.id.similarArtistListeners)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_similar_artist, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val artist = artists[position]
        holder.name.text = artist.name
        val listeners = artist.listeners?.toLongOrNull()
        holder.listeners.text = if (listeners != null) "${String.format("%,d", listeners)} listeners" else ""

        val imgUrl = artist.image?.lastOrNull { it.size == "large" || it.size == "extralarge" }?.url
        if (!imgUrl.isNullOrBlank() && imgUrl != "") {
            Glide.with(holder.itemView.context).load(imgUrl).circleCrop()
                .placeholder(R.drawable.ic_music_note).into(holder.art)
        } else {
            holder.art.setImageResource(R.drawable.ic_music_note)
        }

        holder.itemView.setOnClickListener { onClick(artist.name) }
    }

    override fun getItemCount() = artists.size

    fun updateArtists(newArtists: List<LastFmArtist>) {
        artists.clear()
        artists.addAll(newArtists)
        notifyDataSetChanged()
    }
}
