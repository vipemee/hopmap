package io.github.vipemee.hopmap.trace

import io.github.vipemee.hopmap.util.Tr
import io.github.vipemee.hopmap.R
import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore

/** F4-5: size estimates shown next to the trace boxes of the export dialog. Counts and a sample only. */
object TraceExportEstimate {

    class Estimate(val filteredLabel: String, val rawLabel: String)

    /** Share of the filtered points that survive a 10 m simplification (measured on the owner's 3-day export: 29 percent). */
    private const val SIMPLIFIED_SHARE = 0.35

    fun estimate(context: Context): Estimate {
        val (nF, sF) = SecureStore.traceCountAndSample(context, raw = false, sampleSize = 40)
        val (nR, sR) = SecureStore.traceCountAndSample(context, raw = true, sampleSize = 40)
        val simplified = SecureStore.loadExportSimplifyM(context) > 0f
        val filteredBytes = TraceExport.estimateBytes(nF, TraceExport.averageBytes(sF)).let { if (simplified) (it * SIMPLIFIED_SHARE).toLong() else it }
        val rawBytes = TraceExport.estimateBytes(nR, TraceExport.averageBytes(sR))
        return Estimate(label(filteredBytes), label(rawBytes))
    }

    fun label(bytes: Long): String = when {
        bytes < 1_000 -> Tr.s(R.string.size_bytes, bytes)
        bytes < 1_000_000 -> Tr.s(R.string.size_kb, bytes / 1000)
        else -> Tr.s(R.string.size_mb, bytes / 1_000_000.0)
    }
}
