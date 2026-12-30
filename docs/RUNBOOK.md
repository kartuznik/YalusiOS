# Runbook YalusiOS

Операции для нативного Android-приложения v1.7.4 (`versionCode` 41). Серийный номер устройства, ключи и пароли сюда не записываются.

Нужны JDK 17, Android SDK с платформой 34 и `adb`. На Windows-машине разработки JDK лежит в `C:\Users\admin\Android\jdk17`, `adb` — в `C:\Users\admin\Android\Sdk\platform-tools\adb.exe`. Это пример путей, не требование для другой машины.

## Сборка

1. Клонировать репозиторий и перейти в его корень.
2. Убедиться, что `JAVA_HOME` указывает на JDK 17.
3. Создать локальный `local.properties` с путём к Android SDK. Файл в git не входит.
4. Положить локальные файлы подписи: `signing/padoslauncher.jks` и `signing/keystore.properties` с полями `storePassword`, `keyAlias`, `keyPassword`. Значения хранятся отдельно и в git не попадают.
5. Собрать релиз:

```
.\gradlew.bat assembleRelease
```

На macOS и Linux: `./gradlew assembleRelease`.

Готовый APK: `app/build/outputs/apk/release/app-release.apk`.

`applicationId` всегда `ru.efim.padoslauncher`. Менять его нельзя: иначе обновление не сохранит раскладку и разрешения.

## Установка и обновление

Устанавливать только поверх:

```
adb install -r app/build/outputs/apk/release/app-release.apk
```

Флаг `-r` обновляет приложение и сохраняет данные и раскладку. Приложение не удалять: удаление стирает раскладку.

После установки выбрать YalusiOS домашним приложением, если система спросит. Niagara (`bitpit.launcher`) оставлять запасным лаунчером.

## Разрешения после первой установки

Без этих разрешений часть экранов работает в урезанном виде:

- доступ к уведомлениям для бейджей, центра уведомлений, плеера и «Не беспокоить»:

```
adb shell cmd notification allow_listener ru.efim.padoslauncher/ru.efim.padoslauncher.NotifyListener
```

- изменение системных настроек для яркости и автоповорота в центре управления:

```
adb shell appops set ru.efim.padoslauncher WRITE_SETTINGS allow
```

- статистика использования для «Недавних» в доке:

```
adb shell appops set ru.efim.padoslauncher GET_USAGE_STATS allow
```

- ночной режим в центре управления, если плитка должна переключаться сама:

```
adb shell pm grant ru.efim.padoslauncher android.permission.WRITE_SECURE_SETTINGS
```

- чтение обоев для стекла на Android 8.1:

```
adb shell pm grant ru.efim.padoslauncher android.permission.READ_EXTERNAL_STORAGE
```

- права администратора устройства: нужны, чтобы гасить экран. Запрос открывается из приложения, данные при этом не стираются.

## Бэкап APK и SHA-256

Перед обновлением сохранить текущий установленный или только что собранный APK вне репозитория.

Скопировать файл:

```
copy app\build\outputs\apk\release\app-release.apk C:\path\to\backup\YalusiOS-release.apk
```

Посчитать SHA-256:

```
Get-FileHash -Algorithm SHA256 C:\path\to\backup\YalusiOS-release.apk
```

На macOS и Linux: `shasum -a 256 файл.apk`.

Хеш записать рядом с копией. При откате сверить хеш до установки.

Откат на сохранённый APK тоже делается через `adb install -r`. Если система откажет из-за более высокого `versionCode` на устройстве, сначала нужна отдельная договорённость: обычное обновление поверх более новой сборки старым APK Android не принимает.

## Экран блокировки: включение и откат

Свой экран блокировки включён всегда. Отдельного тумблера в настройках нет.

На Android 8.1 системная блокировка отключается так:

```
adb shell locksettings set-disabled true
```

Запись `lockscreen.disabled` на этой версии систему не выключает, её оставляют `0`.

Проверка:

```
adb shell locksettings get-disabled
adb shell settings get secure lockscreen.disabled
adb shell settings get secure yalusi_lock_off
```

Ожидаемо при рабочем нашем экране: `true`, `0`, `0` или пусто для `yalusi_lock_off`.

### Откат к системной блокировке

Скрытый флаг `yalusi_lock_off` обычное приложение записать не может. Его ставит только `adb`.

```
adb shell settings put secure yalusi_lock_off 1
adb shell locksettings set-disabled false
adb shell settings put secure lockscreen.disabled 0
adb shell am force-stop ru.efim.padoslauncher
```

Приложение, раскладка и данные остаются. Администратор устройства не снимается.

На машине разработки те же команды выполняет локальный скрипт `agent_report/v172_rollback.ps1`. Каталог `agent_report/` в git не входит.

### Возврат нашего экрана

```
adb shell settings put secure yalusi_lock_off 0
adb shell settings put secure lockscreen.disabled 0
adb shell locksettings set-disabled true
```

На машине разработки: `agent_report/v172_rollback.ps1 -Restore`.

После отката или возврата погасить и включить экран и убедиться, что сверху нужная блокировка.

## Память TOTAL PSS

Лимит: 75 МБ TOTAL PSS.

Замер в свежем процессе после запуска домашнего экрана:

```
adb shell dumpsys meminfo ru.efim.padoslauncher
```

Смотреть строку `TOTAL PSS`. Значение в килобайтах: 75 МБ = 76800 КБ.

Повторный замер нужен, если есть жалоба на долгую работу: открыть библиотеку, центр управления, блокировку или ночные часы, закрыть их и снова снять `dumpsys meminfo`.

## Базовый траблшутинг

**Устройство не видно в `adb devices`.** Проверить кабель, режим передачи файлов и что отладка по USB разрешена. Серийный номер в отчёты и в git не копировать. В командах достаточно `adb` без `-s`, если подключено одно устройство.

**`adb install -r` отказывает из-за подписи.** На устройстве стоит сборка с другим ключом. Нужен APK, подписанный тем же `signing/padoslauncher.jks`. Удалять приложение нельзя: пропадёт раскладка.

**Сборка падает на подписи.** Нет `signing/keystore.properties` или `signing/padoslauncher.jks`. Положить локальные файлы и повторить `assembleRelease`.

**Системная блокировка снова сверху.** Проверить `locksettings get-disabled` и `yalusi_lock_off`. Если флаг отката равен `1`, выполнить возврат нашего экрана. Если системная блокировка снова включена, повторить `locksettings set-disabled true`.

**Погода не обновляется.** Нужны сеть и разрешение `INTERNET`. При ошибке запроса на экране остаётся последний кэш. Принудительное обновление есть в шторке погоды. Если кэша ещё не было, плашка остаётся без новых данных.

**Память выше 75 МБ.** Закрыть тяжёлые окна, подождать 30 секунд после ухода в другое приложение и повторить замер в свежем процессе. Если лимит снова превышен, это отдельная задача на код, не на документацию.

**Ночные часы не будят экран после гашения.** Пробуждение с чёрного экрана зависит от прошивки и железа. На части устройств экран остаётся выключенным, пока его не включат кнопкой или касанием, которое устройство принимает.
