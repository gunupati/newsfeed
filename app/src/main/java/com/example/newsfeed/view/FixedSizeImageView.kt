package com.example.newsfeed.view

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView

/**
 * ImageView for fixed-dimension slots (e.g. centerCrop feed images, thumbnails, and link previews).
 *
 * Prevents AOSP ImageView.setImageDrawable() from triggering a cascading requestLayout() up through
 * ConstraintLayout and nested RecyclerViews whenever an async bitmap finishes loading or swaps
 * with a placeholder of different intrinsic dimensions.
 */
class FixedSizeImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private var suppressLayoutRequest = false

    override fun setImageDrawable(drawable: Drawable?) {
        val canSuppress = width > 0 && height > 0 && !adjustViewBounds
        suppressLayoutRequest = canSuppress
        try {
            super.setImageDrawable(drawable)
        } finally {
            suppressLayoutRequest = false
        }
    }

    override fun requestLayout() {
        if (!suppressLayoutRequest) {
            super.requestLayout()
        }
    }
}
