# AutoStart

Автозапуск приложений для магнитолы Huawei (Android 12). Пакет: `com.redautostart`.

- Один список приложений (без системных и китайских): выбранные стоят первыми, в порядке запуска.
- Включённое приложение встаёт в конец очереди. Порядок меняется удержанием и перетаскиванием.
- Интервал: удерживать надпись «AutoStart» вверху, откроется скрытая карточка (1–15 с, по умолчанию 2).
- Выбор хранится в SharedPreferences (`autostart`).

## Вызов из другого приложения

```kotlin
val intent = Intent("com.redautostart.action.START")
    .setClassName("com.redautostart", "com.redautostart.AutostartService")
context.startForegroundService(intent)
```

Повторный вызов во время работы игнорируется. Сервис сам останавливается после последнего приложения.

Пока идёт запуск, в правом верхнем углу виден синий значок. Он обязателен: политика Huawei
(`AwareAppStartupPolicy`) отменяет запуск из фона, если у приложения нет видимого окна
(в logcat `AppStart: req:A,alw:0`, `result = 102`). Окна 1 px и прозрачные не считаются.

## Проверка через ADB (на ПК)

```
adb shell am start-foreground-service --user current -n com.redautostart/.AutostartService
adb logcat -s AutoStart
```

## Разрешение «Поверх других приложений»

Без него Android не даёт сервису открывать приложения из фона. Выдать один раз:

```
adb shell appops set --user current com.redautostart SYSTEM_ALERT_WINDOW allow
```

## Сборка

JDK 17: `gradlew.bat :app:assembleRelease`, готовый файл — `apk/AutoStart.apk`.
Подписан debug-ключом этого ПК.

Китайские приложения без иероглифов в названии отсеиваются по списку `CHINESE_PREFIXES` в `AppCatalog.kt`.
