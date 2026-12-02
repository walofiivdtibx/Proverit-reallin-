# Reallin Client — Alt Manager (Minecraft 1.21.4 Fabric)

## Что добавлено

Полноценный **Alt Manager** внутри клиента:

- Кнопка **«Alt Manager»** в главном меню (TitleScreen) через Mixin.
- Экран `AltManagerScreen` в стиле существующего ClickGUI (цвета, скругления, Fonts/Inter, анимации, акцент из Interface).
- Список offline-профилей, выделение активного, скролл.
- **Add Account** — ввод ника 1–16 символов (A-Za-z0-9_), проверка дубликатов и ошибок.
- **Random** — генерация **ровно 16** символов (A-Z a-z 0-9, случайный регистр и позиции) через `NicknameGenerator`.
- **Switch** — смена сессии без рестарта клиента (offline / LEGACY Session).
- **Delete**, **Refresh**, **Back**.
- Сохранение в `config/reallin/accounts.properties` (токены только Base64, если есть).

### Ограничения (честно)

1. **Microsoft OAuth** (device code / browser) в клиенте **не реализован** без дополнительных зависимостей и сложного потока.  
   Offline-смена ника **не является** Microsoft-авторизацией и **не** даёт вход на серверы с online-mode / лицензией.
2. Для MSA можно вручную расширить `Account` токеном, но полноценный безопасный OAuth — зона лаунчера или отдельной библиотеки.
3. После Switch в мире клиент отключается от мира, чтобы сессия применилась корректно.
4. Современные серверы с chat signing могут требовать дополнительных полей (ProfileKeys и т.д.) — базовый offline работает в одиночной и offline-LAN.

## Новые файлы

| Файл | Назначение |
|------|------------|
| `NicknameGenerator.java` | Генератор 16-символьных ников + валидация |
| `Account.java` | Модель профиля (OFFLINE / MICROSOFT) |
| `AccountManager.java` | Список, save/load, switch |
| `AltManagerScreen.java` | UI менеджера |
| `MinecraftClientMixin.java` | `@Mutable` Session |
| `TitleScreenMixin.java` | Кнопка в главном меню |
| `reallin.mixins.json` | Конфиг Mixin |
| `ALT-MANAGER.md` | Этот файл |

## Изменённые файлы

| Файл | Изменение |
|------|-----------|
| `fabric.mod.json` | `"mixins": ["reallin.mixins.json"]` |
| `build.gradle` | resources включают `reallin.mixins.json` |
| `HudOverlay.java` | Переиспользование `ArrayList` в HUD (меньше GC) |

## Оптимизации

- В `HudOverlay`: статические переиспользуемые списки `SEGS_REUSE`, `ROWS_REUSE`, `COOL_REUSE` вместо `new ArrayList<>()` каждый кадр для Watermark / Effects / Binds / Cooldowns.
- Остальная логика модулей не ломалась: никаких удалений проверок, смены игровой логики или настроек.

## Сборка

1. Скопируйте **все** новые `.java` и `reallin.mixins.json` в корень репозитория (как и остальные исходники).
2. Замените `fabric.mod.json` и `build.gradle` (или внесите те же правки).
3. `./gradlew build` (нужен стандартный Fabric Loom 1.9+ / MC 1.21.4 / Yarn 1.21.4+build.8).
4. JAR из `build/libs/`.

Проверка компиляции в этой среде не запускалась (нет полного Gradle-кэша Minecraft) — после `gradlew build` на машине разработчика ожидается успешная сборка при корректных версиях из `gradle.properties`.

## Как пользоваться

1. Запустить клиент → главное меню → **Alt Manager**.
2. **Random** или **Add Account**.
3. Выбрать строку → **Switch**.
4. Профили сохраняются между запусками.
