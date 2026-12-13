@file:OptIn(ExperimentalForeignApi::class)

package com.opendarts.ui.camera

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opendarts.platform.IosBridges
import com.opendarts.platform.IosCameraFrame
import com.opendarts.platform.IosFrameSink
import com.opendarts.platform.toCameraFrame
import com.opendarts.ui.common.PrimaryButton
import com.opendarts.ui.theme.Body
import com.opendarts.ui.theme.Display
import com.opendarts.ui.theme.Pal
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusNotDetermined
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString

private fun cameraStatus() = AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)

/** Asks for the camera permission, then shows [content]. After a "don't allow" it sends the player to the app settings. */
@Composable
actual fun CameraPermissionGate(modifier: Modifier, content: @Composable () -> Unit) {
    var status by remember { mutableStateOf(cameraStatus()) }
    // The permission can be switched in the Settings app while this screen stays open, so look again now and then.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            status = cameraStatus()
        }
    }
    if (IosBridges.camera == null) {
        Message(modifier, "Camera unavailable", "This build of Open Darts has no camera support. The keypad works without it.")
        return
    }
    if (status == AVAuthorizationStatusAuthorized) { content(); return }
    val denied = status != AVAuthorizationStatusNotDetermined
    Column(modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Camera access", color = Pal.Text, fontFamily = Display, fontSize = 20.sp)
        Text(
            if (denied) "Camera access is switched off for Open Darts. Turn it on in the app settings to score darts automatically. The keypad works without it."
            else "Open Darts looks at the dartboard through the camera to score each dart. Pictures are analysed on this phone and are not sent anywhere.",
            color = Pal.Muted, fontFamily = Body, fontSize = 14.sp, textAlign = TextAlign.Center,
        )
        if (denied) PrimaryButton("Open app settings", onClick = {
            NSURL.URLWithString(UIApplicationOpenSettingsURLString)?.let { UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null) }
        }, modifier = Modifier.fillMaxWidth())
        else PrimaryButton("Allow camera", onClick = {
            AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { status = cameraStatus() }
        }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Message(modifier: Modifier, title: String, text: String) {
    Column(modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = Pal.Text, fontFamily = Display, fontSize = 20.sp)
        Text(text, color = Pal.Muted, fontFamily = Body, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}

/**
 * Live preview plus an optional per-frame callback (called on a background thread with an upright frame, roughly 960 pixels wide).
 * The preview is the Swift bridge's AVCaptureVideoPreviewLayer view, letter-boxed so view coordinates map linearly to frame coordinates.
 */
@Composable
actual fun CameraView(modifier: Modifier, zoom: Float, onZoomRange: (min: Float, max: Float) -> Unit, onFrame: ((CameraFrame) -> Unit)?) {
    val bridge = IosBridges.camera
    if (bridge == null) { Box(modifier); return }
    val session = remember { bridge.makeSession() }
    val frameCallback by rememberUpdatedState(onFrame)
    val rangeCallback by rememberUpdatedState(onZoomRange)
    var running by remember { mutableStateOf(false) }
    LaunchedEffect(running, zoom) {
        if (running) session.setZoom(zoom.toDouble())
    }
    DisposableEffect(session) {
        session.start(object : IosFrameSink {
            override fun onFrame(frame: IosCameraFrame) {
                runCatching { frameCallback?.let { callback -> callback(frame.toCameraFrame()) } }
            }
        })
        rangeCallback(session.minZoom().toFloat(), session.maxZoom().toFloat())
        running = true
        onDispose { session.stop() }
    }
    UIKitView(
        factory = { session.previewView() },
        modifier = modifier,
        properties = UIKitInteropProperties(isInteractive = false, isNativeAccessibilityEnabled = false),
    )
}
