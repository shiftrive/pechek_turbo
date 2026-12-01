package pechek.turbo.printer

import android.content.Context
import com.sunmi.peripheral.printer.InnerPrinterCallback
import com.sunmi.peripheral.printer.InnerPrinterManager
import com.sunmi.peripheral.printer.InnerResultCallback
import com.sunmi.peripheral.printer.SunmiPrinterService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

internal class SunmiDriver(private val context: Context) : PrinterDriver {
    override val id = "sunmi"

    override suspend fun probe(profile: PrinterProfile) {
        withService { it.checkStatus() }
    }

    override suspend fun print(
        profile: PrinterProfile, raster: PackedRaster, beforeTransfer: suspend () -> Unit,
    ): PrintCompletion = withService { service ->
        require(raster.width == profile.dotWidth)
        for (index in 0 until profile.copies) {
            service.checkStatus()
            val result = CompletableDeferred<Unit>()
            val callback = object : InnerResultCallback() {
                override fun onRunResult(success: Boolean) {
                    if (!success) result.completeExceptionally(PrinterException(PrinterIssue.CONNECTION, "SUNMI did not accept command"))
                }
                override fun onReturnString(value: String?) = Unit
                override fun onRaiseException(code: Int, message: String?) {
                    result.completeExceptionally(PrinterException(PrinterIssue.CONNECTION, "SUNMI error $code: $message"))
                }
                override fun onPrintResult(code: Int, message: String?) {
                    if (code == 0) result.complete(Unit) else {
                        result.completeExceptionally(PrinterException(PrinterIssue.UNKNOWN, "SUNMI transaction $code: $message"))
                    }
                }
            }
            if (index == 0) beforeTransfer()
            service.enterPrinterBuffer(true)
            var committed = false
            try {
                val command = ByteArrayOutputStream()
                for (band in imageCommands(raster, PrinterCapabilities())) command.write(band)
                var feed = profile.dots(profile.feedMm)
                while (feed > 0) {
                    val dots = minOf(255, feed)
                    command.write(byteArrayOf(0x1b, 0x4a, dots.toByte()))
                    feed -= dots
                }
                if (profile.autoCut && profile.capabilities.cutter == Cutter.PARTIAL) {
                    // The built-in SUNMI ESC/POS emulation uses 65 for partial cut.
                    command.write(byteArrayOf(0x1d, 0x56, 65, 0))
                }
                service.sendRAWData(command.toByteArray(), callback)
                service.exitPrinterBufferWithCallback(true, callback)
                committed = true
                withTimeoutOrNull(45_000) { result.await() }
                    ?: throw PrinterException(PrinterIssue.UNKNOWN, "SUNMI transaction callback timeout")
            } finally {
                if (!committed) runCatching { service.exitPrinterBuffer(false) }
            }
        }
        PrintCompletion.PRINTED
    }

    private fun SunmiPrinterService.checkStatus() {
        val status = updatePrinterState()
        val issue = when (status) {
            1, 8 -> return
            4 -> PrinterIssue.PAPER
            5 -> PrinterIssue.OVERHEAT
            6 -> PrinterIssue.COVER
            505 -> PrinterIssue.NO_PRINTER
            else -> PrinterIssue.OFFLINE
        }
        throw PrinterException(issue, "SUNMI status $status")
    }

    private suspend fun <T> withService(block: suspend (SunmiPrinterService) -> T): T {
        val ready = CompletableDeferred<SunmiPrinterService>()
        val manager = InnerPrinterManager.getInstance()
        val callback = object : InnerPrinterCallback() {
            override fun onConnected(service: SunmiPrinterService) {
                ready.complete(service)
            }
            override fun onDisconnected() {
                ready.completeExceptionally(PrinterException(PrinterIssue.CONNECTION, "SUNMI service disconnected"))
            }
        }
        if (!manager.bindService(context, callback)) throw PrinterException(PrinterIssue.NO_PRINTER, "SUNMI service unavailable")
        try {
            val printer = withTimeoutOrNull(5000) { ready.await() }
                ?: throw PrinterException(PrinterIssue.CONNECTION, "SUNMI service connection timeout")
            if (!manager.hasPrinter(printer)) throw PrinterException(PrinterIssue.NO_PRINTER, "SUNMI built-in printer not detected")
            return block(printer)
        } finally {
            runCatching { manager.unBindService(context, callback) }
        }
    }
}
