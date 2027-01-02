# 协议

服务端有两组接口：**手机接口**给安卓 agent，**应用接口**给 Mini App。改动任何一边时，两边和测试一起改。

## 手机接口

继承自 AirSIM Relay，字段名用 `snake_case`。除配对外，每个请求都要带 `device_id` 和 `device_secret`；WebSocket 用请求头 `Authorization: Bearer <device_secret>`。身份不对返回 401。

一台手机对应一个 `device_id`，配对时由服务端生成。

### 配对

```http
POST /v1/pair
{"code":"12345678","agent_id":"…","device_name":"…","manufacturer":"motorola","model":"moto g power"}

200 {"device_id":"…","device_secret":"…","bot_username":"my_sim_bot"}
404 {"error":"invalid_code"}
429 {"error":"too_many_attempts"}
```

配对码 8 位数字，10 分钟内有效，只能用一次。同一台手机（`agent_id` 相同）重新配对会换掉旧凭据，保留历史记录。`agent_id` 在重装、升级和 App 改名后都不变，恢复出厂设置或换签名才会变。

打开 `telesim://pair?server=<https 地址>&code=<配对码>` 时，安卓 App 只预填表单，必须由用户点“绑定”。

### 上报

| 接口 | 用途 | 成功 |
| --- | --- | --- |
| `POST /v1/devices/register` | 启动时确认凭据仍有效 | `200 {"registered":true}` |
| `POST /v1/events/heartbeat` | 亮屏时每 120 秒一次，息屏时每 60 秒一次：型号、电量、SIM 卡列表 | `202` |
| `POST /v1/events/sms` | 收到短信 | `202`，重复的也是 `202` |
| `POST /v2/events/call` | 有来电 | `202` |
| `POST /v2/events/call-state` | 通话状态：`ringing`、`connecting`、`active`、`ended` | `202` |

短信字段：`delivery_id`（去重用）、`sender`、`content`、`sim_slot`（如 `SIM 1`）、`timestamp`、`received_at_ms`，可选 `sender_name`。格式不对返回 `400 {"error":"invalid incoming SMS"}`，手机会丢弃这条，所以这句文字不能改。

手机时间不准也不丢短信：晚于服务器当前时间的按收到时算。

心跳里的 SIM 卡列表 `sim_slots`：`id`（跟着卡走，换卡槽不变）、`slot_index`、`label`、`custom_name`、`number`、`carrier_name`、`signal`、`is_default_voice`、`is_default_sms`。用户在 App 里给卡起了名称或填了号码时，`label`、`carrier_name` 和 `number` 就是用户填的。`custom_name` 只放用户起的名称，没起就是空的；0.6.1 及更早的版本没有这个字段，分不出 `carrier_name` 是不是用户起的。换卡或改名后几秒内会补报一次，不等下一次心跳。

来电字段：`call_id`、`call_uuid`、`generation`、`call_secret`、`number`、`caller_name`、`slot_index`。通话状态字段：`call_uuid`、`phase`。

多出来的字段一律忽略，旧版安卓 App 会多发几个。

未知通话返回 404，已结束的通话返回 410，手机据此停止重试。`ended` 可能上报两次。未接来电由服务端根据状态判断，手机不单独上报。

服务端必须在域名根路径上，手机的命令连接不带额外路径。

服务端每 10 秒 ping 一次所有 WebSocket，30 秒什么都没收到就断开。手机的命令连接 50 秒什么都没收到、换了网络，或者网络刚恢复时，会马上重连。

### 命令

手机保持一条 `GET /v2/devices/:deviceID/commands/connect?agent_id=…` 连接，服务端下发 JSON，手机回结果：

```json
{"command_id":"<uuid>","type":"dial","target_agent_id":"…","expires_at":"…","number":"10086"}
{"command_id":"<uuid>","status":"completed","result":{}}
{"command_id":"<uuid>","status":"failed","error":"…"}
```

| `type` | 附加字段 |
| --- | --- |
| `dial` | `number`、可选 `sim_account`、`call`（通话身份，含 `call_secret` 和 `relay_url`） |
| `send_sms` | `number`、`message`、可选 `sim_account` |
| `dtmf` | `number`（一位按键）、`call` |
| `call_control` | `action`：`reject` 或 `end`、`call` |

连接断开期间手机改用 `POST /v2/commands/pull` 和 `/v2/commands/complete`。同一个 `command_id` 重复下发时，手机返回缓存的结果，不会执行两次。拨号和发短信的 ID 在执行前先写入磁盘，App 重启后也不会再执行。

`error` 通常是给用户看的文字，下面几个是服务端要区别对待的代码：

| `error` | 含义 | 服务端的处理 |
| --- | --- | --- |
| `call_ended` | 认得这通电话，已经结束了 | 算挂断成功 |
| `call_mismatch` | 认不出是哪通电话 | 不算成功：重试几次后提醒用户 |
| `answered_on_phone` | 有人在手机上接了，不是服务端接的 | 放手，不挂断 |
| `result_unknown` | 拨号或短信可能已经执行，结果丢了 | 告诉用户不确定；拨号还要再挂断一次 |

### 通话音频

`GET /v1/calls/:callUUID/connect?role=agent&token=<call_secret>`

服务端确认手机已挂断之前，这条连接一直能连上，之后返回 410。手机收到 410 会忘掉这通电话，就没法再挂断它了。

- **二进制帧**：PCM，8 kHz、单声道、16 位小端，每 20 ms 一帧共 320 字节，可以多帧合并。
- **文本帧，服务端发**：`{"action":"answer", …}`。来电时表示接听；拨出时表示“可以开始准备音频”；已接通时用来问是谁接的，回 `answer_ok` 表示是服务端接的。
- **文本帧，手机发**：`{"status": …}`。

| `status` | 含义 |
| --- | --- |
| `agent_ready` | 音频连接已建立 |
| `answer_ok` | 已接听，或音频准备完成 |
| `active` | 运营商已接通 |
| `early_media_ready_v1` | 接通前的回铃音已可播放 |
| `answer_unavailable` | 音频桥不可用，没有接听 |
| `action_error` | 其他失败，`message` 是原因。`call_not_ready` 可以稍后重试，`answered_on_phone` 见上表 |

## 应用接口

字段名用 `camelCase`。HTTP 请求带 `Authorization: tma <Telegram initData>`，服务端校验签名、24 小时有效期和账号 ID。类型以 `apps/server/src/types.ts` 为准，路由类型由 Elysia 导出，页面用 Eden 调用，不手写。

| 接口 | 用途 |
| --- | --- |
| `GET /api/session` | 机器人用户名和手机列表 |
| `POST /api/pairings` | 生成配对码 |
| `DELETE /api/phones/:id` | 解绑手机，通话中返回 409 |
| `GET /api/threads` | 短信会话列表 |
| `GET /api/messages?phoneId&peer&before` | 一个会话的短信，新的在前 |
| `POST /api/messages` | 发短信，`id` 由页面生成 |
| `POST /api/threads/read` | 标为已读 |
| `GET /api/calls?before` | 通话记录 |
| `GET /api/calls/:id` | 一通电话的当前状态 |
| `POST /api/calls` | 拨出，`id` 由页面生成 |

出错时返回 `{"code":"<代码>","message":"<给用户看的中文>"}`。

### 实时连接

`GET /api/ws` 一条连接同时承载事件和通话声音。第一帧必须是 `{"type":"auth","initData":"…","page":"…"}`，通过后收到 `{"type":"ready"}`。`page` 是页面打开时生成的 ID，重连时不变。身份不对以 4401 关闭；10 秒内没发来以 4408 关闭，可以重连。

页面发送：

| 消息 | 含义 |
| --- | --- |
| `call.join` | 接管这通电话的声音 |
| `call.answer` | 接听。**先拿到麦克风权限再发**，避免接起来没声音 |
| `call.hangup` | 拒接或挂断 |
| `call.dtmf` | 按键音，带 `digit`。声音不在这个页面时也能发 |
| 二进制帧 | 麦克风声音，格式同上；静音时发全零，不要停发 |

服务端发送：

| 消息 | 含义 |
| --- | --- |
| `phone`、`phone.removed`、`message`、`call` | 数据变化，带完整对象 |
| `call.media` | 声音通道状态：`waiting`、`early`、`live` |
| `call.error` | 操作失败，带 `message` |
| `call.taken` | 声音被另一个页面或小号的 Telegram 通话接管 |
| 二进制帧 | 对方的声音 |

重连后页面自己重发 `call.join` 或 `call.answer` 时要带 `"resume":true`。期间用户已经换到别的页面接听的话，会收到 `call.taken`，不会把声音抢回来。

从接听或拨出开始，页面要一直发麦克风声音。连续 20 秒收不到，服务端就挂断它控制的通话，不管连接看起来是否正常。

接听 15 秒没得到手机确认时，页面收到 `call.error`，电话继续响。手机之后才接起来的话，通话会变成 `active` 且 `answeredOn` 为 `app`，页面有 20 秒时间回来。
