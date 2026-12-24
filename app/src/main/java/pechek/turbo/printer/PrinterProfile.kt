package pechek.turbo.printer

import org.json.JSONObject
import pechek.turbo.printer.ethernet.ipv4
import pechek.turbo.printer.ethernet.SAM4S_ADDRESS
import pechek.turbo.printer.ethernet.SAM4S_PORT
import java.util.UUID

enum class Transport {
    TCP, SPP, BLE, USB, USB_SERIAL, SUNMI, DIRECT_ETHERNET, USB_RNDIS;

    val usesUsb get() = this == USB || this == USB_SERIAL || this == DIRECT_ETHERNET || this == USB_RNDIS
}
enum class RasterMode(val label: String) {
    RASTER("GS v 0"), GRAPHICS("GS ( L"), COLUMN("ESC *")
}
enum class Cutter(val label: String) { NONE("—"), PARTIAL("GS V 66") }
// A Shtrih cutter uses authenticated command 25h, never the ESC/POS GS V mode.
enum class RegisterCut { OFF, FULL, PARTIAL }
enum class StatusProtocol { NONE, DLE_EOT, AURA }

data class PrinterCapabilities(
    val raster: RasterMode = RasterMode.RASTER,
    val cutter: Cutter = Cutter.NONE,
    val status: StatusProtocol = StatusProtocol.NONE,
    val blockBytes: Int = 4096,
    val pauseMs: Int = 50,
    val densityControl: Boolean = false,
    val speedControl: Boolean = false,
) {
    init {
        require(blockBytes in 1024..16384)
        require(pauseMs in 0..1000)
    }
}

data class PrinterProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val manufacturer: String = "",
    val model: String = "",
    val transport: Transport = Transport.TCP,
    val address: String = "",
    val port: Int = 9100,
    val driver: String = "escpos",
    val paperMm: Int = 58,
    val dotWidth: Int = 384,
    val dpi: Int = 203,
    val sideMm: Int = 0,
    val topMm: Int = 3,
    val bottomMm: Int = 5,
    val feedMm: Int = 3,
    val copies: Int = 1,
    val autoCut: Boolean = false,
    val baudRate: Int = 9600,
    val densityStep: Int = 0,
    val speedLevel: Int = 0,
    val peerMac: String = "",
    val capabilities: PrinterCapabilities = PrinterCapabilities(),
    val registerIp: String = "",
    val useGraphics512: Boolean = false,
    val reverseBits: Boolean = false,
    val registerCut: RegisterCut = if (transport == Transport.USB_RNDIS) RegisterCut.FULL else RegisterCut.OFF,
    val registerCutFeedLines: Int = 5,
    val confirmedSample: String = "",
    val rightMm: Int? = null, // absent in legacy profiles, follows the left margin
) {
    fun samePrintSetup(other: PrinterProfile) =
        copy(confirmedSample = "", copies = 1) == other.copy(confirmedSample = "", copies = 1)

    fun dots(mm: Int): Int = (mm * dpi / 25.4 + 0.5).toInt()
    val rightMargin get() = rightMm ?: sideMm
    val imageWidth get() = dotWidth - dots(sideMm) - dots(rightMargin)

    fun asDirectEthernet(): PrinterProfile {
        val keepIp = transport == Transport.TCP && ipv4(address) != null
        return copy(transport = Transport.DIRECT_ETHERNET, driver = "escpos", peerMac = "",
            address = if (keepIp) address else SAM4S_ADDRESS,
            port = if (keepIp) port else SAM4S_PORT)
    }

    fun validate() {
        require(name.isNotBlank() && address.isNotBlank())
        require(registerCutFeedLines in 0..8)
        require(registerCut == RegisterCut.OFF || transport == Transport.USB_RNDIS)
        require(!useGraphics512 || transport == Transport.USB_RNDIS && dotWidth == 512)
        require(port in 1..65535 && paperMm in 20..120 && dpi in 100..600)
        require(dotWidth in 128..1024 && dotWidth % 8 == 0 && dotWidth <= dots(paperMm))
        require(sideMm in 0..12 && rightMargin in 0..12 && imageWidth >= 48)
        require(topMm in 0..20 && bottomMm in 0..20 && feedMm in 0..30 && copies in 1..3)
        require(densityStep in -1..1 && speedLevel in 0..5)
        require(!capabilities.densityControl || driver == "escpos")
        require(!capabilities.speedControl || driver == "escpos")
        require(driver == when (transport) {
            Transport.SUNMI -> "sunmi"
            Transport.USB_RNDIS -> "shtrih"
            else -> "escpos"
        })
        require(baudRate in listOf(9600, 19200, 38400, 57600, 115200))
        require(!autoCut || capabilities.cutter != Cutter.NONE)
        require(capabilities.status == StatusProtocol.NONE || transport != Transport.BLE)
        when (transport) {
            Transport.SPP, Transport.BLE -> require(address.matches(Regex("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")))
            Transport.USB, Transport.USB_SERIAL -> require(address.matches(Regex("(?i)[0-9a-f]{4}:[0-9a-f]{4}(/[^/]+)?")))
            Transport.USB_RNDIS -> {
                require(address.matches(Regex("(?i)[0-9a-f]{4}:[0-9a-f]{4}(/[^/]+)?")))
                require(ipv4(registerIp) != null && peerMac.matches(Regex("([0-9a-f]{2}:){5}[0-9a-f]{2}")))
                require(model.isNotBlank() && !autoCut && capabilities == PrinterCapabilities())
            }
            Transport.SUNMI -> require(address == "internal")
            Transport.DIRECT_ETHERNET -> require(ipv4(address) != null && (peerMac.isEmpty() || peerMac.matches(Regex("([0-9a-f]{2}:){5}[0-9a-f]{2}"))))
            Transport.TCP -> require(address.length <= 253 && address.matches(Regex("[A-Za-z0-9.:%_-]+")))
        }
    }

    fun toJson() = JSONObject().apply {
        put("id", id); put("name", name); put("manufacturer", manufacturer); put("model", model)
        put("peerMac", peerMac); put("transport", transport.name); put("address", address); put("port", port); put("driver", driver)
        put("useGraphics512", useGraphics512)
        put("registerCut", registerCut.name)
        put("registerCutFeedLines", registerCutFeedLines)
        put("registerIp", registerIp); put("reverseBits", reverseBits)
        put("confirmedSample", confirmedSample)
        put("paper", paperMm); put("width", dotWidth); put("dpi", dpi)
        put("rightMm", rightMm); put("side", sideMm); put("top", topMm); put("bottom", bottomMm); put("feed", feedMm)
        put("copies", copies); put("cut", autoCut); put("baud", baudRate)
        put("raster", capabilities.raster.name); put("cutter", capabilities.cutter.name)
        put("density", densityStep); put("speed", speedLevel)
        put("densityControl", capabilities.densityControl); put("speedControl", capabilities.speedControl)
        put("status", capabilities.status.name); put("block", capabilities.blockBytes); put("pause", capabilities.pauseMs)
    }

    companion object {
        fun fromJson(json: JSONObject) = with(json) {
            PrinterProfile(
                id = getString("id"), name = getString("name"),
                manufacturer = optString("manufacturer"), model = optString("model"),
                peerMac = optString("peerMac"), transport = Transport.valueOf(getString("transport")), address = getString("address"),
                port = optInt("port", 9100), driver = optString("driver", "escpos"),
                useGraphics512 = optBoolean("useGraphics512"),
                registerCut = RegisterCut.valueOf(optString("registerCut",
                    if (getString("transport") == Transport.USB_RNDIS.name) "FULL" else "OFF")),
                registerCutFeedLines = optInt("registerCutFeedLines", 5),
                registerIp = optString("registerIp"), reverseBits = optBoolean("reverseBits"),
                confirmedSample = optString("confirmedSample"),
                paperMm = optInt("paper", 58), dotWidth = optInt("width", 384), dpi = optInt("dpi", 203),
                rightMm = if (has("rightMm")) getInt("rightMm") else null,
                sideMm = optInt("side", 0), topMm = optInt("top", 3), bottomMm = optInt("bottom", 5),
                feedMm = optInt("feed", 3), copies = optInt("copies", 1), autoCut = optBoolean("cut"),
                baudRate = optInt("baud", 9600),
                densityStep = optInt("density"), speedLevel = optInt("speed"),
                capabilities = PrinterCapabilities(
                    RasterMode.valueOf(optString("raster", "RASTER")),
                    Cutter.valueOf(optString("cutter", "NONE")),
                    StatusProtocol.valueOf(optString("status", "NONE")),
                    optInt("block", 4096), optInt("pause", 50),
                    optBoolean("densityControl"), optBoolean("speedControl"),
                ),
            ).also { it.validate() }
        }

        fun sam4sDirect(id: String = "sam4s-ellix-50d-direct") = PrinterProfile(
            id = id,
            name = "SAM4S ELLIX 50D",
            manufacturer = "SAM4S",
            model = "ELLIX 50D",
            paperMm = 80, dotWidth = 512,
            transport = Transport.DIRECT_ETHERNET,
            address = SAM4S_ADDRESS,
            port = SAM4S_PORT,
        )

        fun preview() = PrinterProfile(name = "58 mm", address = "localhost")
    }
}
