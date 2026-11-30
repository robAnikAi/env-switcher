package dev.veux.envswitcher.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import dev.veux.envswitcher.service.SessionBus

/**
 * Host surface that a guest compositor must render into.
 *
 * This is the exact attachment point for the native bridge (libguestbridge.so):
 * the probe below proves the Surface is valid and reports its buffer geometry,
 * which is what the guest-side compositor needs to configure a virtual display.
 * Wiring the dmabuf handoff is described in docs/ARCHITECTURE.md §5 and is not
 * part of this MVP.
 */
@Composable
fun GuestSurface(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            SurfaceView(context).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        SessionBus.log(
                            "[display] surface created ${holder.surfaceFrame.width()}x${holder.surfaceFrame.height()}",
                        )
                    }

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        SessionBus.log("[display] surface ${width}x$height format=$format")
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        SessionBus.log("[display] surface destroyed")
                    }
                })
            }
        },
    )
}
