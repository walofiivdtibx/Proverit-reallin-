# Reallin Client — Alt Manager + оптимизация

## Alt Manager
Главное меню → кнопка **Alt Manager** (под Multiplayer/Realms, нижний ряд сдвинут вниз; в углу показан текущий аккаунт).

- **Add Account** — свой ник (3–16: A-Z a-z 0-9 _), проверка в реальном времени, защита от дублей, отмена.
- **Random** — ник ровно 16 символов `[A-Za-z0-9]`, всегда есть заглавная, строчная и цифра, позиции случайны (`NickGenerator.generate()` — отдельный класс, можно вызывать откуда угодно).
- **Войти** (или двойной клик / Enter) — подмена сессии на лету, без перезапуска. **Удалить** (Del) — с подтверждением. **Обновить** — перечитать файл. Поиск (просто печатайте), ↑/↓, колесо — удобно при сотнях аккаунтов.
- **Microsoft** — вход через официальный OAuth Device Code (пароль вводится только на сайте Microsoft) → Xbox Live → XSTS → Minecraft Services.
- Файлы: `config/reallin_alts.json` (список), `config/reallin_alts.key` (ключ шифрования). Refresh-токен Microsoft хранится зашифрованным (AES-256-GCM); пароли и access-токены на диск не пишутся.

### Ограничения (честно)
1. **Offline-ник — не лицензия.** Он не пройдёт на серверы с проверкой лицензии (online-mode). UUID считается как у ванильного offline-режима (`OfflinePlayer:<ник>`), поэтому подходит для offline-серверов.
2. **Смена сессии вступает в силу при следующем подключении** к серверу (текущее соединение остаётся со старым ником).
3. **Microsoft требует собственный Client ID.** Нужно создать приложение в Azure (portal.azure.com → App registrations → New registration, *Personal Microsoft accounts*, Authentication → *Allow public client flows = Yes*). Mojang дополнительно требует **одобрения приложения** (https://aka.ms/AppRegInfo), иначе Minecraft Services ответит `Invalid app registration` — клиент покажет это понятным сообщением. Client ID вводится один раз в окне Microsoft (хранится в `reallin_alts.json`, это не секрет). Чужие Client ID намеренно не используются.
4. Ключ шифрования лежит рядом на диске: это защита от случайной утечки json-файла, но не от вредоносной программы с доступом к вашему профилю ОС.
5. После смены аккаунта сбрасываются ключи подписи чата (best effort); на серверах с обязательной подписью чата это может мешать.
6. Подмена сессии сделана через рефлексию по типу поля (без миксинов, как NoDelay) и проверяется после записи; при несовпадении версии игры изменения откатываются и показывается ошибка.

## Что нужно залить в GitHub
Структура плоская — всё в корень репозитория (рядом с `build.gradle`). `build.gradle`, `fabric.mod.json`, workflow не менялись.

**Добавить (новые):** `NickGenerator.java`, `AltAccount.java`, `AltCrypto.java`, `AltStorage.java`, `MicrosoftAuth.java`, `SessionSwitcher.java`, `AltManager.java`, `AltManagerScreen.java`, `AltMenuHook.java`, `README-ALTMANAGER-RU.md`
**Заменить (изменённые):** `ReallinClient.java`, `Module.java`, `ModuleManager.java`, `Draw.java`, `Fonts.java`, `HudOverlay.java`, `ClickGuiScreen.java`, `NoLeave.java`, `TriggerBot.java`, `AimAssist.java`

## Оптимизации (каждая — с причиной)
| Файл | Что | Почему |
|---|---|---|
| Draw.rrectV | прямая часть — один `fillGradient` вместо `fill` на каждую строку | панель GUI = 600+ вызовов за кадр, карточки HUD — десятки; картинка та же |
| Draw.inset | таблицы отступов по радиусу | `sqrt` на каждую строку каждой фигуры каждый кадр |
| Fonts.pick | `ln(EMS)` посчитаны один раз | 8 вызовов `Math.log` на каждую строку текста |
| ModuleManager.save | запись конфигов в фоновом потоке, склейка записей, tmp+move | клики в GUI блокировали главный поток записью на диск; сбой записи оставлял битый файл |
| ModuleManager.listProfiles | кэш | `Files.list` вызывался каждый кадр на вкладке Profiles |
| ModuleManager.byCategory | кэш (read-only) | новый список на каждый вызов каждый кадр |
| ModuleManager.loadFrom | ловит `IllegalArgumentException` | битый `.properties` (`\uZZ`) ронял клиент на старте |
| ClickGuiScreen.anim | `float[]` вместо `Float`, ключи строятся один раз | конкатенация строк и boxing на каждую карточку каждый кадр |
| HudOverlay | кэш строки времени, без `String.format` для таймера эффектов | объекты форматтера каждый кадр |
| NoLeave | предкомпилированный regex; `getString()` только при включённом модуле | regex и разворачивание Text на каждое сообщение сервера |
| AimAssist / TriggerBot | отпускают цель при выходе с сервера (`onWorldLeave`) | `onTick` без игрока не вызывается → сущность держала весь `ClientWorld` в памяти |

Не трогалось (осознанно): `Draw.rectH` (нет горизонтального градиента в API без миксинов), `HudOverlay.save()` (вызывается только при отпускании мыши), игровая логика модулей.
