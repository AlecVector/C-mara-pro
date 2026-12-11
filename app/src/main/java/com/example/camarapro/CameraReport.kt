package com.example.camarapro

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata as M
import java.util.Locale

/** Lee las especificaciones que el fabricante expone de cada cámara. */
object CameraReport {
    fun build(context: Context): String {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        return manager.cameraIdList.joinToString("\n\n") { id ->
            describe(id, manager.getCameraCharacteristics(id))
        }
    }

    private fun describe(id: String, c: C): String {
        val facing = when (c.get(C.LENS_FACING)) {
            C.LENS_FACING_BACK -> "trasera"
            C.LENS_FACING_FRONT -> "frontal"
            else -> "externa"
        }
        val level = when (c.get(C.INFO_SUPPORTED_HARDWARE_LEVEL)) {
            M.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "Nivel 3 (excelente)"
            M.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "Completo"
            M.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "Limitado"
            M.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "Básico"
            else -> "Externo"
        }
        val caps = c.get(C.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val size = c.get(C.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG)
            ?.maxByOrNull { it.width.toLong() * it.height }
        val iso = c.get(C.SENSOR_INFO_SENSITIVITY_RANGE)
        val exposure = c.get(C.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val focus = c.get(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val ois = c.get(C.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(M.LENS_OPTICAL_STABILIZATION_MODE_ON) == true

        return buildString {
            appendLine("CÁMARA $id ($facing)")
            appendLine("Nivel de control: $level")
            size?.let {
                val mp = it.width * it.height / 1_000_000.0
                appendLine("Foto máxima: ${it.width}x${it.height} (${String.format(Locale.US, "%.1f", mp)} MP)")
            }
            c.get(C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.let { appendLine("Focales (mm): ${it.joinToString()}") }
            c.get(C.LENS_INFO_AVAILABLE_APERTURES)?.let { a -> appendLine("Apertura: ${a.joinToString { "f/$it" }}") }
            iso?.let { appendLine("ISO: ${it.lower} a ${it.upper}") }
            exposure?.let { appendLine("Obturación: ${shutter(it.lower)} a ${shutter(it.upper)}") }
            appendLine("Enfoque manual: ${yesNo(focus > 0f)}")
            appendLine("Estabilización óptica: ${yesNo(ois)}")
            appendLine("Control manual del sensor: ${yesNo(M.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps)}")
            appendLine("El sensor admite RAW: ${yesNo(M.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps)}")
            if (c.physicalCameraIds.isNotEmpty()) append("Lentes físicos combinados: ${c.physicalCameraIds.joinToString()}")
        }.trim()
    }

    private fun yesNo(value: Boolean) = if (value) "sí" else "no"

    fun shutter(ns: Long): String {
        val seconds = ns / 1_000_000_000.0
        return if (seconds >= 0.5) String.format(Locale.US, "%.1f s", seconds)
        else "1/${Math.round(1 / seconds)} s"
    }
}
