package com.mek.carmusic

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Cover rows for the native add-to-playlist dialog, followed by its create action. */
internal class PlaylistPickerAdapter(
    private val context: Context,
    private val theme: MusicTheme,
    private val scale: Float,
    playlists: List<UserPlaylist>,
) : BaseAdapter() {
    private val playlists = playlists.toList()

    private fun dp(value: Int) = (value * scale * context.resources.displayMetrics.density).toInt()

    override fun getCount() = playlists.size + 1
    override fun getItem(position: Int): UserPlaylist? = playlists.getOrNull(position)
    override fun getItemId(position: Int) = getItem(position)?.id ?: Long.MIN_VALUE
    override fun hasStableIds() = true

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val row = convertView as? PlaylistRow ?: PlaylistRow()
        row.bind(getItem(position))
        return row
    }

    private inner class PlaylistRow : LinearLayout(context) {
        private val cover = CoverView(context, theme).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val createIcon = IconView(context, "playlist-add", theme.accent).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                setColor(blend(theme.panel, theme.accent, .16f))
                cornerRadius = dp(8).toFloat()
            }
        }
        private val name = TextView(context).apply {
            textSize = 20f * scale
            setTextColor(theme.text)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        private val count = TextView(context).apply {
            textSize = 14f * scale
            setTextColor(theme.muted)
            setPadding(0, dp(4), 0, 0)
        }
        private var coverBound = false
        private var boundPlaylist: UserPlaylist? = null

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(80)
            setPaddingRelative(dp(16), dp(10), dp(16), dp(10))
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(FrameLayout(context).apply {
                addView(cover, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
                addView(createIcon, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
            }, LayoutParams(dp(56), dp(56)))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(dp(16), 0, 0, 0)
                addView(name, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(count, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        fun bind(playlist: UserPlaylist?) {
            if (playlist == null) {
                tag = "playlist_choice_new"
                name.tag = "playlist_choice_name_new"
                cover.tag = null
                name.text = "＋ 新建歌单"
                count.text = ""
                count.visibility = View.GONE
                cover.visibility = View.GONE
                createIcon.visibility = View.VISIBLE
                bindCover(null)
            } else {
                tag = "playlist_choice_${playlist.id}"
                cover.tag = "playlist_choice_cover_${playlist.id}"
                name.tag = "playlist_choice_name_${playlist.id}"
                name.text = playlist.name
                count.text = "${playlist.count} 首"
                count.visibility = View.VISIBLE
                cover.visibility = View.VISIBLE
                createIcon.visibility = View.GONE
                bindCover(playlist)
            }
        }

        private fun bindCover(playlist: UserPlaylist?) {
            if (!coverBound || boundPlaylist != playlist) {
                coverBound = true
                boundPlaylist = playlist
                cover.bindPlaylistArt(playlist)
            }
        }
    }
}
