# Talking to the Hermes gateway

Verified against hermes-agent v1.0.3 running on a phone.

## Connect
`ws://127.0.0.1:9119/api/ws?token=<HERMES_DASHBOARD_SESSION_TOKEN>` (no Origin header).
The server sends `event gateway.ready`; the client calls
`client.hello {capabilities:{client:{name:"hermes-android",version}}}`.
The first upgrade can take ~6 s and may answer **HTTP 403 while warming up**: retry.
Close codes: 4401 bad token, 4403 refused, 1013 restarting (retry), 1011 stall (retry).

## Chat
| Step | Method |
|---|---|
| List | `session.list {scope:"stored"}` **and** `{scope:"live"}` (a chat is only stored after a reply) |
| New | `session.create {request_id, source:"gui"}` (also subscribes) |
| Open | `session.resume {session_id, display_projection:true}` (must re-do after reconnect) |
| Send | `prompt.submit {session_id, text, input_id}` |
| Stop | `session.interrupt {session_id, execution_generation}` |
| Steer | `session.steer {session_id, execution_generation, text}` |
| Approve | `approval.respond {session_id, execution_generation, prompt_id, choice}` |
| Clarify | `clarify.respond {…, prompt_id, answer}` |

Events arrive as `method:"event"` with `{type, session_id, seq, payload}`.
`message.complete` carries the final text in **`content`** (the contract says `text`).

## Setup
* `setup.status` → `provider_configured`
* `model.options {include_unconfigured:true}` → provider rows
* `model.save_key {slug, api_key}`: **does not accept `openrouter`**; the app writes
  `OPENROUTER_API_KEY` itself and sets `model.base_url`/`model.api_mode`.
* Default model: `model.provider`, `model.default` (+ `model.base_url`) via config, then
  restart the gateway.

## Methods refused on this socket
Legacy `session.*`/`prompt.*` verbs (title, delete, branch, compress, usage): use
`session.mutate`. Legacy methods that take `session_id` fail with "session not found".

## Skills & cron
* Skills (REST, header `X-Hermes-Session-Token`): `GET /api/skills` → `[{name, description, category, enabled, provenance}]`;
  `PUT /api/skills/toggle {name, enabled}`. First REST call after start mounts the dashboard (~20 s on a phone).
* Cron (WS `cron.manage`): `{action:"list", include_disabled:true}`, `{action:"add", name, schedule, prompt, deliver}`,
  `{action:"pause"|"resume"|"remove", name:<job_id>}`. Run now is REST only: `POST /api/cron/jobs/{id}/trigger`.
* Times are UTC ISO-8601; schedules are normalised (`every 6h` → `every 360m`).
* Android blocks cleartext HTTP by default: the app allows it for `127.0.0.1`/`localhost` only.

## Images
`image.attach_bytes {session_id, content_base64, filename}` → `{path, mime, …}` (session must be
resumed on this socket; ≤25 MiB, ≤10 queued), then `prompt.submit {…, attachments:[{path, mime}]}`.
History stores the message as `text\n@image:<path>`. A text-only main model needs
`auxiliary.vision.provider/model` for Hermes to read images.

## Rename / delete
`session.mutate {session_id, request_id, expected_revision, expected_generation, operation, payload}`
with `operation:"rename", payload:{title}` or `operation:"delete", payload:{}`. Take
`revision`/`execution_generation` from `session.resume {session_id, omit_messages:true}` right
before; the legacy `session.title` / `session.delete` are refused on this socket.

## MCP servers
`mcp.servers.list` (config: name, url|command+args, enabled, transport), `mcp.servers.status`
(cached: status, tools; never connects), `mcp.servers.add {name, config:{url | command, args},
bearer_token?}`, `mcp.servers.remove {name}`, `mcp.servers.test {name, refresh}` → `{ok, tools[], error,
oauth_needed}`. All work on the token socket (legacy dispatch).

## Messaging platforms (REST)
`GET /api/messaging/platforms` → `{platforms:[{id, name, description, enabled, configured, state,
error_message, env_vars:[{key, prompt, description, required, is_set, redacted_value, is_password,
url, advanced}]}]}`. `PUT /api/messaging/platforms/{id} {enabled, env:{K:V}, clear_env:[K]}` →
`{live:{applied, state, detail}}` (hot reload; `applied:false` = restart needed).
`POST /api/messaging/platforms/{id}/test`. `api_server` is how the app reaches Hermes, so it's hidden.

## Toolsets (REST)
`GET /api/tools/toolsets` → `[{name, label, description, platform, enabled, available, configured, tools[]}]`.
`PUT /api/tools/toolsets/{name} {enabled}` writes `platform_toolsets.<platform>` the same way
`hermes tools` does. New sessions pick it up; running ones keep their tool list.

## Usage (REST)
`GET /api/analytics/usage?days=N` → `{totals:{total_input,total_output,total_cache_read,
total_reasoning,total_estimated_cost,total_actual_cost,total_sessions,total_api_calls},
daily:[{day,input_tokens,output_tokens,sessions,…}], by_model:[…], by_task:[…], tools:[{tool,count}]}`.
Only days with activity appear in `daily`; the app fills the gaps.

## Pairing (REST)
`GET /api/pairing` → `{pending:[{platform, request_id, user_id, user_name, age_minutes}], approved:[…]}`.
`POST /api/pairing/approve {platform, request_id}` (or `code`), `POST /api/pairing/revoke {platform, user_id}`.
A bot with no `*_ALLOWED_USERS` answers strangers with a pairing code and waits for approval.

## Startup
While starting, REST returns `503 {"error":"gateway_not_ready"}`; the client retries those
(and refused connections) for up to 90 s.
