# Универсальный автозапуск через API (`com.redautostart`)

Документ для будущих проектов: как из **любого своего приложения** одной строкой
зарегистрироваться в автозапуск на головном устройстве **ALSK-G318** (HarmonyOS / Android 12,
user `11`).

Проверено на устройстве `R3267H453187` (2026-12-25). Все `adb ...` команды ниже выполняются
**в терминале ПК**, не внутри `adb shell`.

---

## 1. Зачем это

На этой машине `RECEIVE_BOOT_COMPLETED` / `BOOT_COMPLETED` для обычных приложений не работает —
Huawei их режет. Автозапуск уже решён на уровне прошивки:

```
CarDispCtrlSvc (uid 10126)
  └─ при загрузке дёргает content://com.avatr.ivi.noticecenter.provider → "startProc"
       └─ noticecenter → PendingIntent → com.redautostart/.AutostartService
            └─ запускает ВСЕ зарегистрированные приложения и сервисы
```

`com.redautostart` — **хаб**. Он отдаёт `ContentProvider` (как внешний `BootReceiver`), через который
любое приложение регистрируется один раз и потом поднимается при каждой загрузке.

Ни root, ни ADB, ни `BOOT_COMPLETED` не нужны.

---

## 2. Архитектура

```
Твоё приложение ──register()──► com.redautostart (RedProvider, exported=true)
                                      │ SharedPreferences "autostart"
                                      │  • packages: List<String>   → startActivity()
                                      │  • services: List<String>   → сервисы
                                      ▼
Загрузка → noticecenter → AutostartService
              ├─ showBadge() 40×40dp        (обход Huawei AwareAppStartupPolicy / BAL)
              ├─ apps по очереди, интервал 2с (настраивается)
              └─ сервисы через PendingIntent.getForegroundService()
                 (backgroundActivityAllowed=1 — обход iaware / trustsbase)
```

---

## 3. Обязательные требования к приложению-клиенту

### 3.1 `<queries>` — БЕЗ ЭТОГО НЕ РАБОТАЕТ

На Android 11+ (API 30+) действует фильтрация видимости пакетов. Даже если провайдер
`exported="true"`, `contentResolver.call()` упадёт с `Unknown authority`, если не объявить:

```xml
<!-- AndroidManifest.xml твоего приложения -->
<manifest ...>
    <queries>
        <provider android:authorities="com.redautostart.provider" />
    </queries>

    <application ...>...</application>
</manifest>
```

### 3.2 Что ещё

| Требование | Значение |
|---|---|
| `com.redautostart` установлен | на user `11` |
| `SYSTEM_ALERT_WINDOW` у хаба | `cmd appops set --user 11 com.redautostart SYSTEM_ALERT_WINDOW allow` (один раз, сохраняется после перезагрузки) |
| Разрешений у клиента | **не нужно** (провайдер экспортирован) |
| Зависимостей | **ноль** — чистый Android SDK, без AndroidX |
| Подпись | любая, своя |

---

## 4. Константы

| | |
|---|---|
| Authority | `com.redautostart.provider` |
| URI | `content://com.redautostart.provider` |
| Пакет хаба | `com.redautostart` |
| Пользователь | `11` |
| boot-триггер (для тестов) | `content://com.avatr.ivi.noticecenter.provider` метод `startProc` |

---

## 5. Готовый клиент (copy-paste, Kotlin, без зависимостей)

```kotlin
package com.myapp

import android.content.Context
import android.net.Uri
import android.os.Bundle

object AutostartClient {
    private val URI = Uri.parse("content://com.redautostart.provider")

    private fun call(ctx: Context, method: String, extras: Bundle = Bundle()): Bundle? =
        runCatching { ctx.contentResolver.call(URI, method, null, extras) }
            .getOrNull()   // null = хаб не установлен / не виден (проверь <queries>)

    /** Обычное приложение: при загрузке откроется его launcher-активити. */
    fun registerActivity(ctx: Context, pkg: String = ctx.packageName): Bundle? =
        call(ctx, "register", Bundle().apply {
            putString("pkg", pkg)
            putString("type", "activity")
        })

    /** Foreground-сервис: при загрузке поднимется startForegroundService. */
    fun registerService(ctx: Context, component: String, pkg: String = ctx.packageName): Bundle? =
        call(ctx, "register", Bundle().apply {
            putString("pkg", pkg)
            putString("type", "service")
            putString("component", component)   // "com.myapp/.MyForegroundService"
        })

    fun unregister(ctx: Context, pkgOrComponent: String): Bundle? =
        call(ctx, "unregister", Bundle().apply { putString("pkg", pkgOrComponent) })

    fun isRegistered(ctx: Context, pkgOrComponent: String): Boolean =
        call(ctx, "isRegistered", Bundle().apply { putString("pkg", pkgOrComponent) })
            ?.getBoolean("registered", false) ?: false

    fun list(ctx: Context): Bundle? = call(ctx, "list")
    fun triggerNow(ctx: Context): Bundle? = call(ctx, "autostart")
    fun state(ctx: Context): Bundle? = call(ctx, "getState")
}
```

**Типичный вызов — один раз при первом запуске:**

```kotlin
class MainActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (!AutostartClient.isRegistered(this, packageName)) {
            AutostartClient.registerActivity(this)
        }
    }
}
```

Для плавающего окна / фонового сервиса вместо этого:

```kotlin
AutostartClient.registerService(this, "$packageName/.MyOverlayService")
```

Регистрация **персистентна** (SharedPreferences хаба), повторять после перезагрузки не нужно.
Повторный `register` вернёт `{"result":"already_registered"}` — это нормально.

---

## 6. Справочник методов

Все методы — `ContentResolver.call(uri, method, arg=null, extras=Bundle)`. Возвращается `Bundle`.

| Метод | `extras` | Результат |
|---|---|---|
| `register` | `pkg` (String, **обяз.**), `type` (`activity`\|`service`, по умолч. `activity`), `component` (обяз. для `service`) | `{result=registered, type=..., pkg=...}` / `{result=already_registered}` / `{error=...}` |
| `unregister` | `pkg` **или** `component` | `{result=unregistered}` / `{result=was_not_registered}` |
| `isRegistered` | `pkg` **или** `component` | `{registered=bool, activityIndex=int, serviceIndex=int}` |
| `list` | — | `{packages=String[], services=String[]}` |
| `autostart` | — | `{result=autostart_sent}` — запустить цепочку прямо сейчас |
| `getState` | — | `{packages, services, intervalSeconds}` |

Ошибки приходят как `{error=...}`:
- `missing 'pkg'`
- `package not installed: ...`
- `missing 'component' for type=service`
- `unknown method: ...`

---

## 7. `activity` vs `service` — что выбрать

### `type=activity` (по умолчанию)
Кладёт `pkg` в список `packages`. При загрузке хаб делает:
```kotlin
packageManager.getLaunchIntentForPackage(pkg)
startActivity(intent.addFlags(FLAG_ACTIVITY_NEW_TASK))
```
Подходит для обычных приложений с launcher-активити.

### `type=service`
Кладёт `component` в список `services`. При загрузке хаб делает
`PendingIntent.getForegroundService(...).send(..., backgroundActivityAllowed=1)`.

**Требования к сервису в твоём приложении:**

```xml
<service
    android:name=".MyOverlayService"
    android:exported="true"                       <!-- ОБЯЗАТЕЛЬНО -->
    android:foregroundServiceType="specialUse">
    <property
        android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
        android:value="..." />
</service>
```
```kotlin
override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
    startForeground(1, notification())   // обязательно, иначе система убьёт через ~5с
    // добавить окно / логику
    return START_STICKY
}
```
И у приложения должно быть `SYSTEM_ALERT_WINDOW`, если сервис рисует оверлей.

> `exported="false"` → `SecurityException: not exported`.
> Прямой `startForegroundService` из фона → молча блокируется Huawei iaware
> (`AppStart: req:S, alw:0[SF]`). Хаб уже использует PendingIntent — об этом думать не надо.

---

## 8. Проверка через ADB (команды для терминала ПК)

```bash
# Зарегистрировать приложение
adb shell content call --user 11 --uri content://com.redautostart.provider --method register --extra pkg:s:com.myapp --extra type:s:activity

# Зарегистрировать сервис
adb shell content call --user 11 --uri content://com.redautostart.provider --method register --extra pkg:s:com.myapp --extra type:s:service --extra component:s:com.myapp/.MyOverlayService

# Список / проверка / состояние
adb shell content call --user 11 --uri content://com.redautostart.provider --method list
adb shell content call --user 11 --uri content://com.redautostart.provider --method isRegistered --extra pkg:s:com.myapp
adb shell content call --user 11 --uri content://com.redautostart.provider --method getState

# Убрать
adb shell content call --user 11 --uri content://com.redautostart.provider --method unregister --extra pkg:s:com.myapp

# Симулировать загрузку (реальный boot-путь)
adb shell content call --user 11 --uri content://com.avatr.ivi.noticecenter.provider --method startProc --extra reason:s:start_user_unlock
```

Диагностика:
```bash
adb logcat -d -b all | grep -iE "AutoStart|RedProvider|AppStart"
adb shell dumpsys activity services --user 11 | grep -A6 MyOverlayService
adb shell dumpsys window | grep -i com.myapp
```

Ожидаемый лог удачного запуска:
```
AutoStart: start: [com.myapp], delay 2s
AutoStart: launched com.myapp
AutoStart: apps done
AutoStart: service started via PendingIntent: com.myapp/.MyOverlayService
```

---

## 9. Жизненный цикл и важные нюансы

1. **Регистрация хранится в `com.redautostart`**, не в твоём приложении. Если хаб переустановлен
   **с другой подписью** — данные сбрасываются, приложение должно зарегистрироваться заново.
   При обычном обновлении (`install -r`, та же подпись) список сохраняется.
2. **Порядок:** сначала все `packages` по очереди с интервалом `intervalSeconds` (по умолчанию 2,
   меняется в UI AutoStart), затем все `services`.
3. **BAL-обход:** хаб показывает настоящий 40×40dp бейдж и ждёт 700 мс перед запуском —
   иначе Huawei `AwareAppStartupPolicy` блокирует `startActivity` (`result=102`).
4. **Разрешение `SYSTEM_ALERT_WINDOW`** у `com.redautostart` и у твоего оверлей-приложения
   выдаётся один раз и живёт после перезагрузки:
   ```bash
   adb shell cmd appops set --user 11 com.redautostart SYSTEM_ALERT_WINDOW allow
   adb shell cmd appops set --user 11 com.myapp SYSTEM_ALERT_WINDOW allow
   ```
5. **Пользователь `11`** — всегда добавляй `--user 11` к `pm` / `content call`.
6. **Несколько триггеров загрузки** у `CarDispCtrlSvc` (`start_frist`, `start_str`,
   `start_user_unlock`, `start_user_switch`) — `AutostartService` дедуплицирует повторные вызовы
   (`START_NOT_STICKY` + флаг `running`), приложения не запустятся дважды.

---

## 10. Чек-лист для нового приложения

- [ ] В `AndroidManifest.xml` добавлен `<queries><provider android:authorities="com.redautostart.provider" /></queries>`
- [ ] При первом запуске вызывается `AutostartClient.registerActivity(this)` (или `registerService`)
- [ ] Для сервиса: `android:exported="true"`, `foregroundServiceType`, `startForeground()` в `onStartCommand`
- [ ] Для оверлея: `SYSTEM_ALERT_WINDOW` + `Settings.canDrawOverlays()` проверка
- [ ] Проверено: `adb shell content call --user 11 --uri content://com.redautostart.provider --method list`
- [ ] Проверено: `startProc` → нужная активити/сервис поднялись, в logcat нет `SecurityException` / `AppStart: req:S`

---

## 11. Трабшутинг

| Симптом | Причина | Лечение |
|---|---|---|
| `Unknown authority com.redautostart.provider` | нет `<queries>` | добавить `<provider>` в `<queries>` |
| `{error=package not installed}` | пакет не установлен на user 11 | `adb install --user 11` / проверить `pm list packages --user 11` |
| `Service ... not exported` | `exported="false"` | `android:exported="true"` |
| `AppStart: req:S, alw:0[SF]` / `prevented by iaware` | прямой старт сервиса из фона | использовать хаб (он уже через PendingIntent) |
| Сервис поднялся и сразу умер | нет `startForeground()` | вызвать в `onStartCommand` |
| Оверлей не виден | нет appop | `cmd appops set --user 11 <pkg> SYSTEM_ALERT_WINDOW allow` |
| Список пуст после обновления | сменилась подпись хаба | зарегистрироваться заново |
| Активити не открывается | нет launcher-активити / BAL | проверить `getLaunchIntentForPackage`, разрешение хабу |
