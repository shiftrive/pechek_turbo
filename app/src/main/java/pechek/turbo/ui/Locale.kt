package pechek.turbo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import pechek.turbo.imageprocessing.PrintPreset
import pechek.turbo.printer.JobState
import pechek.turbo.printer.PrinterIssue

internal val LocalRussian = staticCompositionLocalOf { true }

@Composable
internal fun tr(ru: String, en: String) = if (LocalRussian.current) ru else en

@Composable
internal fun PrintPreset.localizedLabel(): String = if (LocalRussian.current) label else when (this) {
    PrintPreset.RECEIPT -> "Receipt"
    PrintPreset.SOFT -> "Soft"
    PrintPreset.RETRO -> "Retro"
    PrintPreset.RASTER -> "Raster"
    PrintPreset.COARSE -> "Coarse"
    PrintPreset.NEWSPAPER -> "Newspaper"
    PrintPreset.POSTER -> "Poster"
    PrintPreset.ASCII -> "ASCII"
    PrintPreset.GRAPHIC -> "Graphic"
}

@Composable
internal fun JobState.label(): String = when (this) {
    JobState.WAITING -> tr("Ожидание", "Waiting")
    JobState.PREPARING -> tr("Подготовка снимка", "Preparing photo")
    JobState.CONNECTING -> tr("Подключение к принтеру", "Connecting to printer")
    JobState.SENDING -> tr("Передача снимка", "Sending photo")
    JobState.TRANSFERRED -> tr("Снимок передан", "Photo sent")
    JobState.PRINTED -> tr("Снимок напечатан", "Photo printed")
    JobState.ERROR -> tr("Ошибка печати", "Print error")
    JobState.UNKNOWN -> tr("Результат печати неизвестен", "Print outcome unknown")
}

@Composable
internal fun PrinterIssue.label(): String = when (this) {
    PrinterIssue.NO_PRINTER -> tr("Принтер не выбран", "No printer selected")
    PrinterIssue.BLUETOOTH_OFF -> tr("Bluetooth выключен", "Bluetooth is off")
    PrinterIssue.REGISTER_PASSWORD -> tr("Касса отклонила пароль оператора", "Register rejected the operator password")
    PrinterIssue.REGISTER_LOGIN -> tr("Требуется вход оператора ККТ", "Register operator sign-in required")
    PrinterIssue.PERMISSION -> tr("Требуется доступ к принтеру", "Printer permission required")
    PrinterIssue.USB_MISSING -> tr("USB-принтер отключён или не определён", "USB printer disconnected or ambiguous")
    PrinterIssue.NETWORK -> tr("Сетевой принтер недоступен", "Network printer unavailable")
    PrinterIssue.CONNECTION -> tr("Связь с принтером прервалась", "Printer connection failed")
    PrinterIssue.PAPER -> tr("В принтере закончилась бумага", "Printer is out of paper")
    PrinterIssue.REGISTER_CUTTER -> tr("Проверьте чек и резак ККТ перед повтором", "Check the receipt and cutter before retrying")
    PrinterIssue.COVER -> tr("Крышка принтера открыта", "Printer cover is open")
    PrinterIssue.OVERHEAT -> tr("Принтеру нужно остыть", "Printer needs to cool down")
    PrinterIssue.OFFLINE -> tr("Принтер временно недоступен", "Printer is temporarily unavailable")
    PrinterIssue.UNREACHABLE -> tr("Проверьте настройки принтера", "Check printer settings")
    PrinterIssue.NO_FACE -> tr("Лиц не видно. Переснимите фото", "No faces found. Retake photo")
    PrinterIssue.IMAGE -> tr("Не удалось подготовить снимок", "Could not prepare photo")
    PrinterIssue.STORAGE -> tr("Проверьте свободное место и очередь", "Check storage and print queue")
    PrinterIssue.OUT_OF_MEMORY -> tr("Недостаточно памяти. Попробуйте ещё раз", "Memory is low. Try again")
    PrinterIssue.INVALID_SETTINGS -> tr("Проверьте ширину, разрешение и поля принтера", "Check printer width, resolution and margins")
    PrinterIssue.INTERRUPTED -> tr("Задание прервано. Проверьте перед повтором", "Job interrupted. Check before retrying")
    PrinterIssue.UNKNOWN -> tr("Проверьте, вышел ли снимок", "Check whether the photo printed")
}
