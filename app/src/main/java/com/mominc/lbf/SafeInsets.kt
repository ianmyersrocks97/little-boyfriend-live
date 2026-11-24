package com.mominc.lbf

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Build F: keep a full-screen overlay's content out of the status/nav bars and display cutout (background still fills the screen). */
object SafeInsets {
  fun union(wi: WindowInsetsCompat) = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())

  /** Pads [v] by the live system-bar + cutout insets (no hardcoded px). Do not also pad a parent that already consumes them. */
  fun pad(v: View) {
    ViewCompat.setOnApplyWindowInsetsListener(v) { view, wi ->
      val i = union(wi); view.setPadding(i.left, i.top, i.right, i.bottom); wi
    }
    ViewCompat.requestApplyInsets(v)
  }
}
