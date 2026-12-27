ПАКЕТ ИСПРАВЛЕНИЙ v32 — СНТ Счётчик
====================================

Что в пакете (3 файла):
  1. OcrEngine.kt        — исправленный движок распознавания (заменяет старый)
  2. gradle.properties   — настройки сборки AndroidX (создать в корне)
  3. build.yml           — workflow сборки GitHub Actions (заменить, если ещё не заменён)

ИСПРАВЛЕНО В OcrEngine.kt:
  - строка ~402: coerceAtMost(0.25) -> coerceAtMost(0.25f) — тип Float
  - строки ~440-443: it.key -> it.first (entries — список Pair)
  - строка ~448: убрано задвоенное объявление класса DigitLine

ПОРЯДОК ЗАГРУЗКИ В РЕПОЗИТОРИЙ (3 шага + правка версии):

ШАГ 1. OcrEngine.kt
  GitHub -> Code -> app -> src -> main -> java -> ru -> snt -> meter
  -> Add file -> Upload files -> выбрать OcrEngine.kt из пакета
  -> подтверждать замену -> Commit changes (directly to the main branch)
  ВАЖНО: загружать, находясь именно в папке meter, иначе файл уйдёт не туда.

ШАГ 2. gradle.properties
  Вернуться в корень репозитория (Code) -> Add file -> Create new file
  Имя файла: gradle.properties (без путей, маленькими буквами)
  Вставить содержимое из файла gradle.properties пакета
  -> Commit changes.

ШАГ 3. build.yml (проверить)
  Откройте .github/workflows/build.yml. Если там уже версия с блоком
  "if [ -f gradlew ]" — ничего делать не нужно, она рабочая.
  Если другая — замените содержимое содержимым build.yml из пакета
  (карандаш -> вставить -> Commit changes).

ШАГ 4. Поднять версию в app/build.gradle.kts
  Откройте app/build.gradle.kts -> карандаш, две строки:
      versionCode = 32
      versionName = "1.32"
  -> Commit changes.
  (versionCode должен РАСТИ — так телефон предложит «Обновить», а не «Установить»)

ПОСЛЕ ПОСЛЕДНЕГО КОММИТА:
  1. Actions -> верхний run -> ждать зелёную галочку (3-5 минут).
  2. Run -> Artifacts -> app-debug -> скачать zip, распаковать.
  3. В «Загрузках» телефона удалить ВСЕ старые app-debug.apk.
  4. Установить новый APK -> «Обновить».
  5. Проверка: Настройки -> Приложения -> СНТ Счётчик -> Версия 1.32.

Если сборка упадёт:
  Раскройте шаг Build APK, найдите блок
      FAILURE: Build failed with an exception.
      * What went wrong:
  Пришлите эти строки (файл и номер ошибки) — правка будет точечной.

ЧЕК-ЛИСТ КОРНЯ РЕПОЗИТОРИЯ (должно быть всё):
  [x] build.gradle.kts          (корневой, с версиями плагинов)
  [x] settings.gradle.kts
  [x] gradle.properties         (из этого пакета)
  [x] app/                      (внутри build.gradle.kts с versionCode = 32)
  [x] .github/workflows/build.yml
