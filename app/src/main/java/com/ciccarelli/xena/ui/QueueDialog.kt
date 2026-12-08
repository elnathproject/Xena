/*
 * Xena: Android music player for S3 and WebDAV.
 * Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
 */
package com.ciccarelli.xena.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ciccarelli.xena.R

/**
 * The queue, in the order it will be played: tap a track to play it, drag it by its handle to
 * move it, swipe it sideways to take it out. With shuffle on, the list follows the shuffled order
 * and tracks cannot be moved (the shuffled order is the player's own). Every change goes to the
 * player at once, so the playback service saves it like any other.
 */
class QueueDialog(private val activity: Activity, private val player: Player) {
    /** Indices in the player's list, in the order of play. */
    private val rows = mutableListOf<Int>()
    private val adapter = Adapter()
    private var dragging = false
    private var dragFrom = -1
    private var dragTo = -1
    private lateinit var dialog: AlertDialog
    private lateinit var hint: TextView
    private lateinit var touch: ItemTouchHelper

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (!dragging) refresh()
        }
    }

    fun show() {
        val list = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = this@QueueDialog.adapter
        }
        touch = ItemTouchHelper(Moves())
        touch.attachToRecyclerView(list)
        hint = TextView(activity).apply {
            setTextColor(activity.getColor(R.color.xena_muted))
            textSize = 12f
            setPadding(dp(22), dp(4), dp(22), dp(8))
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(hint)
            // as tall as the tracks; the dialog keeps a long queue within the screen, scrolling
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.queue)
            .setView(layout)
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.setOnDismissListener { player.removeListener(listener) }
        player.addListener(listener)
        refresh()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_card)
        dialog.show()
        val current = rows.indexOf(player.currentMediaItemIndex)
        if (current > 2) (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(current - 2, 0)
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun refresh() {
        rows.clear()
        val t = player.currentTimeline
        val shuffle = player.shuffleModeEnabled
        if (!t.isEmpty) {
            var i = t.getFirstWindowIndex(shuffle)
            while (i != C.INDEX_UNSET && rows.size < t.windowCount) {
                rows += i
                i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle)
            }
        }
        if (rows.isEmpty()) {
            dialog.dismiss()
            return
        }
        dialog.setTitle(activity.resources.getQuantityString(R.plurals.queue_title, rows.size, rows.size))
        hint.text = activity.getString(if (shuffle) R.string.queue_hint_shuffle else R.string.queue_hint)
        adapter.notifyDataSetChanged()
    }

    private fun play(index: Int) {
        player.seekTo(index, 0L)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    private inner class Moves : ItemTouchHelper.Callback() {
        override fun getMovementFlags(recyclerView: RecyclerView, holder: RecyclerView.ViewHolder): Int {
            val drag = if (player.shuffleModeEnabled) 0 else ItemTouchHelper.UP or ItemTouchHelper.DOWN
            return makeMovementFlags(drag, ItemTouchHelper.START or ItemTouchHelper.END)
        }

        override fun isLongPressDragEnabled() = false // only by the handle: a long press does nothing

        override fun onMove(recyclerView: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
            val a = from.bindingAdapterPosition
            val b = to.bindingAdapterPosition
            if (a < 0 || b < 0) return false
            rows.add(b, rows.removeAt(a))
            adapter.notifyItemMoved(a, b)
            dragTo = b
            return true
        }

        override fun onSelectedChanged(holder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(holder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && holder != null) {
                dragging = true
                dragFrom = holder.bindingAdapterPosition
                dragTo = dragFrom
            }
        }

        override fun clearView(recyclerView: RecyclerView, holder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, holder)
            if (!dragging) return
            dragging = false
            // without shuffle the rows are the player's list, in order: positions are indices
            if (dragFrom >= 0 && dragTo >= 0 && dragFrom != dragTo) player.moveMediaItem(dragFrom, dragTo)
            dragFrom = -1
            dragTo = -1
            refresh()
        }

        override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {
            val index = rows.getOrNull(holder.bindingAdapterPosition) ?: return
            player.removeMediaItem(index)
            refresh()
        }
    }

    private inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val marker: TextView = view.findViewById(R.id.marker)
        val name: TextView = view.findViewById(R.id.queue_name)
        val album: TextView = view.findViewById(R.id.album)
        val handle: ImageView = view.findViewById(R.id.handle)
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size

        @SuppressLint("ClickableViewAccessibility")
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val h = Holder(activity.layoutInflater.inflate(R.layout.row_queue, parent, false))
            h.itemView.setOnClickListener {
                rows.getOrNull(h.bindingAdapterPosition)?.let { play(it) }
            }
            h.handle.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN && !player.shuffleModeEnabled) touch.startDrag(h)
                false
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val index = rows[position]
            val item = player.getMediaItemAt(index)
            val playing = index == player.currentMediaItemIndex
            h.marker.text = if (playing) "♪" else (position + 1).toString()
            h.marker.setTextColor(activity.getColor(if (playing) R.color.xena_accent else R.color.xena_faint))
            h.name.text = item.mediaMetadata.title ?: ""
            h.name.setTextColor(activity.getColor(if (playing) R.color.xena_accent_light else R.color.xena_text))
            val album = item.mediaMetadata.albumTitle?.toString().orEmpty()
            h.album.text = album
            h.album.visibility = if (album.isEmpty()) View.GONE else View.VISIBLE
            h.handle.visibility = if (player.shuffleModeEnabled) View.INVISIBLE else View.VISIBLE
            h.itemView.setBackgroundColor(if (playing) activity.getColor(R.color.xena_selected) else Color.TRANSPARENT)
        }
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
}
