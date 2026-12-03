package com.bloodpressure.diary

import androidx.activity.compose.BackHandler
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import java.time.OffsetDateTime
import kotlinx.coroutines.launch

@Composable
internal fun <T> CameraScreen(
    kind: DiaryKind,
    recognize: suspend (InputImage) -> T,
    emptyReading: T,
    onCancel: () -> Unit,
    onManual: () -> Unit,
    onResult: (OffsetDateTime, T) -> Unit
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val executor = remember(context) { ContextCompat.getMainExecutor(context) }
    val previewView = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val currentOnResult by rememberUpdatedState(onResult)
    val active = remember { mutableStateOf(false) }
    val capture = remember { ImageCapture.Builder().build() }

    DisposableEffect(owner, previewView) {
        active.value = true
        ready = false
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        val preview = Preview.Builder().build()
        future.addListener({
            if (active.value) {
                try {
                    provider = future.get().also {
                        preview.surfaceProvider = previewView.surfaceProvider
                        it.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                    }
                    ready = true
                } catch (_: Exception) {
                    error = "無法啟動相機，可改用手動輸入。"
                }
            }
        }, executor)
        onDispose {
            active.value = false
            provider?.unbind(preview, capture)
        }
    }

    BackHandler { onCancel() }
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(kind.cameraLabel, Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
            TextButton(onClick = onCancel) { Text("取消") }
        }
        Text(
            error ?: if (kind == DiaryKind.Weight) "將體重計螢幕放在畫面中央，讓數字和小數點清楚入鏡。"
            else "讓三組數字及旁邊的標籤完整入鏡，並避開反光。",
            color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium
        )
        Box(Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(Color(0xFF11141D))) {
            AndroidView(factory = { previewView }, modifier = Modifier.matchParentSize())
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = ready && !busy,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                shape = MaterialTheme.shapes.medium,
                onClick = {
                    busy = true
                    error = null
                    val takenAt = OffsetDateTime.now()
                    previewView.display?.let { capture.targetRotation = it.rotation }
                    capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            if (!active.value) {
                                image.close()
                                return
                            }
                            val rotation = image.imageInfo.rotationDegrees
                            val bitmap = try {
                                image.toBitmap()
                            } catch (_: Exception) {
                                null
                            } finally {
                                // 複製像素後立即歸還相機緩衝區。
                                image.close()
                            }
                            scope.launch {
                                val readings = if (bitmap == null) emptyReading else try {
                                    recognize(InputImage.fromBitmap(bitmap, rotation))
                                } finally {
                                    bitmap.recycle()
                                }
                                if (active.value) currentOnResult(takenAt, readings)
                            }
                        }

                        override fun onError(exception: ImageCaptureException) {
                            if (active.value) {
                                busy = false
                                error = "拍攝失敗，請重拍或手動輸入。"
                            }
                        }
                    })
                }
            ) {
                DiaryIcon(DiaryGlyph.Camera, LocalContentColor.current)
                Spacer(Modifier.width(8.dp))
                Text(if (busy) "辨識中…" else "拍照辨識")
            }
            TextButton(onClick = onManual) { Text("手動輸入") }
        }
    }
}
