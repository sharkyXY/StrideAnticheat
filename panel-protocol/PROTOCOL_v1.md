# Stride Anticheat — Web Panel Protocol Specification (`v1`)

Версия протокола: **1** (`PROTOCOL_v1`)  
Транспорт: **WebSocket** (`wss://` обязательно в продакшене; `ws://` допускается только для локальной отладки)  
Инициатор подключения: **Плагин Stride** (исходящее подключение к серверу веб-панели; открывать входящие порты на хостинге Minecraft не требуется).

---

## 1. Модель подключений и безопасности

1. **Velocity-сеть:** каждый сервер Minecraft открывает своё WS-соединение к общему WebSocket Gateway панели под уникальным `network.server-id` (`hub`, `survival-1`, `anarchy-1`). Панель адресует команды конкретному `serverId` или всем серверам (`serverId: "*"`).
2. **Аутентификация агента (сервера):**
   - Каждый сервер имеет свой секретный `panel.server-token` в `config.yml`.
   - Первым кадром после открытия WS-канала плагин отправляет сообщение `auth`.
   - При неверном токене панель отвечает `auth_error` (`INVALID_TOKEN`) и закрывает сокет с кодом `4001`.
3. **Изоляция секретов:**
   - Плагин **никогда** не передаёт в панель `database.password`, `database.username`, `redis.uri`, `discord.webhook-url` и `panel.server-token`.
   - Снимок настроек (`get_settings`) отдаёт только безопасные поля конфигурации и проверки.
4. **Автономность и реконнект:**
   - При недоступности панели плагин продолжает работу с последними сохранёнными настройками.
   - При обрыве соединения используется экспоненциальный backoff (`reconnect-min-ms` .. `reconnect-max-ms`, по умолчанию 2 с – 60 с) с джиттером.
5. **Безопасность веб-пользователей (реализуется на сервере панели):**
   - Аутентификация: логин + пароль (`Argon2id`) + обязательная **2FA (TOTP)**.
   - Транспорт: только **HTTPS / WSS**.
   - Роли:
     - `admin`: полный доступ (включая `toggle_*`, `set_thresholds`, `reload`, `rollback`, `banwave_execute`).
     - `moderator`: просмотр алертов/профилей/реплеев/статов, `ban`, `unban`, `kick`, `banwave_list`, `banwave_cancel`.
     - `view_only`: только чтение (`get_*`, `alert`, `punish`, `stats_heartbeat`).

---

## 2. Базовый конверт сообщений (Envelope v1)

Все сообщения передаются в формате UTF-8 JSON:

```json
{
  "v": 1,
  "type": "toggle_module",
  "id": "req-1042",
  "serverId": "survival-1",
  "ts": 1797619200000,
  "payload": {}
}
```

| Поле | Тип | Описание |
|---|---|---|
| `v` | `int` | Версия протокола (`1`). |
| `type` | `string` | Идентификатор команды, ответа или события. |
| `id` | `string \| null` | Корреляционный ID запроса (`request` -> `command_result`). Для потоковых событий может быть `null`. |
| `serverId` | `string` | ID целевого сервера Minecraft (или `"*"` от панели для рассылки всем серверам). |
| `ts` | `long` | Unix epoch millis. |
| `payload` | `object` | Полезная нагрузка (схемы ниже). |

---

## 3. Жизненный цикл соединения (Handshake)

### 3.1. `auth` (Плагин → Панель)
```json
{
  "serverId": "survival-1",
  "pluginVersion": "0.2.0-SNAPSHOT",
  "token": "<server-token>",
  "velocityNetworkMode": true,
  "locale": "ru"
}
```

### 3.2. `auth_ok` (Панель → Плагин)
```json
{
  "sessionId": "ws-883a2",
  "acceptedProtocol": 1
}
```

### 3.3. `auth_error` (Панель → Плагин, затем Close `4001`)
```json
{
  "code": "INVALID_TOKEN",
  "message": "Server token rejected"
}
```

---

## 4. Команды панели → плагин (и ответ `command_result`)

Любая команда от панели возвращает ответ `type: "command_result"` с тем же `id` и базовым телом:
```json
{
  "requestType": "toggle_module",
  "success": true,
  "message": "Updated module.combat -> false",
  "data": { ... }
}
```

Ниже перечислены все команды `v1`, покрывающие все действия из `/ac` и GUI:

| Команда (`type`) | Роль | Поля `payload` | Поля `command_result.data` |
|---|---|---|---|
| `get_settings` | `view_only+` | `{}` | `{ revision, serverId, velocityNetworkMode, locale, modules, checks, worldOverrides }` (без паролей/токенов!) |
| `toggle_module` | `admin` | `{ module, enabled, world?, actor }` | `{ revision, module, enabled, affectedDependents[] }` |
| `toggle_check` | `admin` | `{ checkId, mode ("off"\|"alerts_only"\|"alerts_and_punish"), world?, actor }` | `{ revision, checkId, mode }` |
| `set_thresholds` | `admin` | `{ checkId, maxVl?, bufferThreshold?, bufferDecay?, vlDecayPerSecond?, world?, actor }` | `{ revision, checkId, maxVl, bufferThreshold, bufferDecay, vlDecayPerSecond }` |
| `reload` | `admin` | `{ actor }` | `{ revision }` |
| `rollback` | `admin` | `{ revision, actor }` | `{ revision, restoredFromRevision }` |
| `get_audit_log` | `view_only+` | `{ limit? }` | `{ entries: [{ revision, timestampMs, actorName, actorSource, targetKey, worldName, oldValue, newValue }] }` |
| `get_players` | `view_only+` | `{}` | `{ players: [{ uuid, name, world, brand, smoothedPingMs, lastPingMs, jitterMs, totalVl, exempt }] }` |
| `get_player_profile` | `view_only+` | `{ player, uuid?, violationLimit? }` | `{ telemetry, violations[], xrayReport, replayIds[] }` |
| `get_replay` | `moderator+` | `{ replayId }` | `{ replay: { replayId, playerUuid, playerName, worldName, triggerCheckId, createdMillis, frames[] } }` |
| `ban` | `moderator+` | `{ player, reason, duration?, actor }` | `{ executedCommand }` |
| `unban` | `moderator+` | `{ player, actor }` | `{ executedCommand }` |
| `kick` | `moderator+` | `{ player, reason, actor }` | `{ executedCommand }` |
| `banwave_list` | `moderator+` | `{}` | `{ pending: [{ id, createdMillis, serverId, playerUuid, playerName, checkId, reason, command, status }] }` |
| `banwave_cancel` | `moderator+` | `{ id?, player?, actor }` | `{ cancelled }` |
| `banwave_execute` | `admin` | `{ actor }` | `{ executedCount }` |
| `get_stats` | `view_only+` | `{}` | `{ serverId, tps, mspt, usedMemoryMb, maxMemoryMb, onlinePlayers, activeModules[], flagsByCheck, mlMetrics }` |

---

## 5. Потоковые события (Плагин → Панель)

### 5.1. `alert`
Отправляется в реальном времени при срабатывании `FlagService` (после фильтров `OFF` и `StrideFlagEvent`):
```json
{
  "playerId": "uuid",
  "playerName": "Suspect",
  "worldName": "world",
  "module": "COMBAT",
  "checkId": "combat.reach",
  "checkDisplayName": "Combat (Reach)",
  "checkMode": "alerts_and_punish",
  "vl": 3.5,
  "addedVl": 1.0,
  "maxVl": 10.0,
  "buffer": 2.5,
  "pingMs": 142,
  "details": "dist=3.340 > 3.080"
}
```

### 5.2. `punish`
Отправляется при исполнении `SETBACK`, `KICK`, `BAN`, `BAN_WAVE` (после `StridePunishEvent`):
```json
{
  "playerId": "uuid",
  "playerName": "Suspect",
  "worldName": "world",
  "module": "COMBAT",
  "checkId": "combat.reach",
  "actionType": "KICK",
  "vl": 10.0,
  "reason": "Unfair advantage"
}
```

### 5.3. `audit_entry`
Отправляется при любом изменении настроек (команда `/ac`, GUI, Redis-синк или веб-панель):
```json
{
  "revision": 12,
  "timestampMs": 1797619205000,
  "actorName": "Admin",
  "actorSource": "COMMAND",
  "targetKey": "module.combat",
  "worldName": null,
  "oldValue": "true",
  "newValue": "false"
}
```

### 5.4. `stats_heartbeat`
Периодическая телеметрия (по умолчанию каждые 10 секунд):
```json
{
  "serverId": "survival-1",
  "tps": 20.0,
  "mspt": 9.4,
  "usedMemoryMb": 1420,
  "maxMemoryMb": 4096,
  "onlinePlayers": 42,
  "flagsByCheck": { "movement.fly": 3, "combat.reach": 1 },
  "mlMetrics": {
    "modelLoaded": true,
    "modelName": "LightGBM_GBDT",
    "rocAuc": 1.0,
    "fpPerHour": 0.0,
    "totalInferences": 184,
    "avgInferenceMicros": 42.5
  }
}
```
