# Принтеры и протоколы

Подключение к интерфейсу проверяет транспорт. Совместимость печати зависит от прошивки, выбранного языка принтера, поддержки растровой команды и ширины печатающей головки. Название найденного устройства служит подсказкой для профиля. При смене прошивки, интерфейса или ширины бумаги повторите тестовую печать.

## Интерфейсы

| Интерфейс | Реализация |
| --- | --- |
| Bluetooth Classic | RFCOMM/SPP из Android. Поиск показывает найденные и сопряжённые устройства. Сопряжение выполняется в Android. |
| BLE | Android GATT. Поддерживаются каналы записи FF00/FF02 и ISSC, встречающиеся на GOOJPRT PT-210 с ESC/POS. Сканирование фильтрует по сервису, который сам по себе не подтверждает протокол печати. |
| USB OTG | Android USB Host. Профиль Printer Class использует bulk OUT и при наличии bulk IN. Для USB Serial применяется драйвер поддерживаемого чипсета. Разрешение выдаётся при подключении. При нескольких устройствах с одним VID:PID используйте их серийные номера. |
| Wi-Fi и Ethernet | RAW TCP по локальному адресу и порту, обычно 9100. Поиск использует mDNS `_pdl-datastream._tcp`. Модели без этой публикации добавляются вручную. |
| Встроенный SUNMI | Локальный сервис через SUNMI Printer Library. Профиль применим к терминалам с доступным транзакционным режимом сервиса. |

## Профили моделей

- **POSIFLEX Aura PP-8800, PP-8800E и PP-9000.** Есть шаблоны на 80 мм, 512 точек, 203 DPI. У модификаций с более широкой областью укажите 576 точек, если эта ширина включена в конфигурации принтера. Для True USB используется профиль Printer Class, если устройство объявляет соответствующий интерфейс. В USB Serial поддержка зависит от чипсета. Для сетевой модификации проверьте порт RAW по настройкам принтера. Шаблоны используют GS v 0. Частичная обрезка GS V 66 доступна после включения в профиле. Для интерфейсов с двусторонней связью вручную включается статус Aura. [PP-8800U](https://www.posiflexindia.com/wp-content/uploads/2022/01/AURA-PP-8800U.pdf) · [PP-9000](https://download.posiflex.com/ja-JP/product/index/POS-Printer/POS_Printer/AURA-PP-9000) · [Руководство команд Aura](https://manualzz.com/doc/29681693/posiflex-aura-printer-series-aura-printer-command-manual)
- **Epson TM-T88VII.** Шаблон на 80 мм, 512 точек, 180 DPI с растровой командой GS ( L. Для 58 мм у этой модели печатаемая ширина 360 точек. Для моделей Epson с GS ( K доступны отдельно подтверждаемые параметры скорости и плотности. Например, для TM-T88VII документирована функция скорости 50, для TM-L90 и TM-T90 — функция плотности 49. [Спецификация TM-T88VII](https://download4.epson.biz/sec_pubs/bs/pdf/TM-T88VII_trg_en_revG.pdf#page=117) · [Команды TM-T88VII](https://download4.epson.biz/sec_pubs/pos/reference_en/escpos/tmt88vii.html) · [Команды TM-L90](https://download4.epson.biz/sec_pubs/pos/reference_en/escpos/tml90.html)
- **Xprinter XP-P300, Rongta RP58E и HPRT TP805/TP805L.** Производители указывают ESC/POS. Начните с шаблона формата бумаги, затем проверьте соединение и растровую команду выбранной модификации. [Xprinter](https://www.xprintertech.com/download/xp-p300) · [Rongta](https://www.rongtatech.com/rp58e-2inch-pos-printer-thermal-android_p23.html) · [HPRT](https://www.hprt.com/Product/3-inch-Thermal-POS-Printer-TP805.html)
- **GOOJPRT PT-210.** Шаблон на 58 мм с шириной 384 точки. Каналы BLE известны для ряда прошивок PT-210. SPP требует сопряжения. Для других ревизий проверьте протокол. [Документация наблюдаемого BLE-транспорта PT-210](https://goojprt-pt210-sdk.readthedocs.io/en/latest/api/transport.html)
- **SUNMI.** Используется официальный локальный SDK и результат транзакции печати. Поддержка датчиков зависит от модели. Для портативных терминалов доступен шаблон 58 мм и 384 точки. [Документация SUNMI](https://cdn.sunmi.com/public/generalfile/mgt-document/841c6680d673447ba9c5d9b1e1131d01.pdf)
- **BIXOLON и Star Micronics.** У BIXOLON доступность RAW ESC/POS зависит от модели и её эмуляции. Для StarPRNT нужен отдельный драйвер. StarXpand не включён из-за документированной отправки диагностики вендору некоторыми API. [SDK BIXOLON](https://www.bixolon.com/download_view.php?idx=24&s_key=SDK) · [StarXpand для Android](https://github.com/star-micronics/StarXpand-SDK-Android#about-collection-and-transmission-of-diagnostic-information-by-stario10-library)

## Выбор библиотек

| Библиотека | Статус, лицензия и ограничения |
| --- | --- |
| [DantSu 3.4.0](https://github.com/DantSu/ESCPOS-ThermalPrinter-Android/releases/tag/3.4.0) | MIT, выпуск октября 2023, базовый SDK 16+. Библиотека поддерживает растры GS v 0 и ESC *, Bluetooth Classic, TCP и USB. Turbo переиспользует растровые команды и преобразование в ESC *, сохраняя собственные транспорты с контролем времени ожидания, частичной передачи и статуса. |
| [usb-serial-for-android 3.10.0](https://github.com/mik3y/usb-serial-for-android/releases/tag/v3.10.0) | MIT, версия семейства поддерживаемых выпусков. Библиотека управляет USB Serial, включая CDC/ACM и распространённые мосты. Протокол и растры передаются через существующий драйвер ESC/POS. |
| [SUNMI Printer Library 1.0.24](https://central.sonatype.com/artifact/com.sunmi/printerlibrary/1.0.24) | Apache 2.0. Опубликованный Android AAR подключается к локальному сервису SUNMI, передаёт растр и обрабатывает физический результат транзакции на поддерживаемых прошивках. |
| Нативные Android API | RFCOMM, Bluetooth GATT, USB Host, DNS-SD и TCP доступны при minSdk 26. Нужны штатные разрешения Android. Для сети используется DNS-SD и RAW TCP без LPR или IPP. |
| Другие SDK | Epson ePOS, BIXOLON, Rongta и HPRT предлагают SDK для собственных моделей. Дополнительные пакеты для ESC/POS уже покрываемых интерфейсов не включены в приложение. Для фирменных протоколов интерфейс драйвера предусматривает отдельную интеграцию. [SDK Rongta](https://www.rongtatech.com/sdk/) · [HPRT](https://www.hprt.com/Product/3-inch-Thermal-POS-Printer-TP805.html) |

Печать отправляется полосами из единого бинарного растра. Возможности профиля ограничивают выбор растровой команды, размер передачи, задержку, опрос статуса, обрезку и временные настройки головки. GS v 0 и GS ( L передают полосы без дополнительных переводов строки. ESC * использует режим 24-точечных колонок и добавляет до 23 пустых точек только в конце последней полосы. Для ESC * проверьте геометрию на тестовом снимке в соответствии с плотностью и шагом протяжки конкретного устройства. Команды резака, опроса, плотности и скорости включайте по руководству модели. [Справочник Epson ESC/POS](https://download4.epson.biz/sec_pubs/pos/reference_en/escpos/commands.html)
