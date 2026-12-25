# Сборка с pechek-core

Turbo использует Android-библиотеку `:styles` из приватного [pechek-core](https://github.com/shiftrive/pechek-core). Версия задаётся полным Git SHA в [gradle/pechek-core.rev](../gradle/pechek-core.rev). Gradle проверяет HEAD и чистоту рабочего дерева перед подключением composite build. Для обновления сначала проверьте ядро в его репозитории, затем измените SHA отдельным коммитом в Turbo. При слиянии через squash укажите SHA итогового коммита и повторите сравнение.

## Рабочее место

Требуются Git с доступом на чтение ядра, JDK 17 или 21, Android SDK 36, Build Tools 36.0.0 и NDK 27.3.13750724. Из корня Turbo для первого запуска выполните следующие команды.

```sh
git clone https://github.com/shiftrive/pechek-core.git ../pechek-core
git -C ../pechek-core switch --detach "$(cat gradle/pechek-core.rev)"
./gradlew -PsideBySide :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

Для другого каталога передайте `-PpechekCoreDir=/path/to/pechek-core`. Держите checkout вне Turbo. Для параллельной разработки пригодится отдельный `git worktree` на закреплённой ревизии. Параметр `-PsideBySide` сохраняет идентификатор `pechek.turbo.preview`. Для установки поверх 1.13.1 нужен тот же ключ подписи. Новый отладочный ключ на другой машине или в Actions не подойдёт для обновления.

В первой сборке Gradle скачивает зависимости, а ядро получает модель selfie.tflite из закреплённого снимка Turbo и проверяет SHA-256. Для автономной сборки с заполненным кэшем Gradle можно подготовить модель из локальной истории Turbo.

```sh
mkdir -p ../pechek-core/styles/src/main/model-source
git show 717d07c2079bae9aa53715dd463aa89ea333c9de:app/src/main/assets/selfie.tflite > ../pechek-core/styles/src/main/model-source/selfie.tflite
./gradlew --offline -PsideBySide :app:assembleDebug
```

Модели, шрифты и каталог входят в APK. Рендер не обращается к сети. Turbo собирает чек из готового растра, логотипа и предсказания. Очередь хранит выбранные настройки, seed, зафиксированный заголовок и готовый растр по тем же правилам, что в 1.13.1. Маски кэшируются только у встроенного примера.

## GitHub Actions

В репозитории Turbo добавьте Actions secret `PECHEK_CORE_READ_TOKEN` с доступом только к `shiftrive/pechek-core` и разрешением Contents — Read-only. Для сборки нужны отдельные права чтения приватного репозитория. Секрет используется только на шаге checkout с `persist-credentials: false`. Gradle и приложение не получают его. Workflow ограничен доверенными ветками с правом записи. Не подключайте этот секрет к произвольным PR и не размещайте архив рабочего каталога или приватный AAR в публичных артефактах.

## Регрессия

`LegacyCoreMigrationTest` читает синтетические настройки и журнал версии 1.13.1, проверяет все ID, слоты, импорт, параметры принтера и повтор. `LegacyToneTest` сверяет 540 вариантов с контрольными суммами из версии 1.13.1.

Для сравнения полных композиций на одном чистом эмуляторе с доступным adb, Android SDK и локальным коммитом Turbo `a80d163` выполните команду.

```sh
ANDROID_SERIAL=emulator-5554 tools/check-style-parity.sh
```

Скрипт собирает исходную версию во временной папке, запускает один и тот же инструментальный тест до и после обновления, затем сравнивает 108 хешей растров. В наборе 9 стилей, ширины 384 и 512, seed 42 и −85, настройки по умолчанию и вариант с инверсией. Для каждого варианта сравниваются тоновый просмотр, полная композиция на тестовом портрете и чек с логотипом и текстом. Шрифты и модели зависят от устройства, поэтому хеши сравниваются на одном образе Android. Принтер не нужен.
