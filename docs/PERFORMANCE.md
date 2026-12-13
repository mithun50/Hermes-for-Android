# Performance notes (measured on device)

Device: Nothing A001, Android 15, arm64. Model: OpenRouter `nvidia/nemotron-3-ultra-550b-a55b:free`.

## Where a reply's time goes
Telegram "what is my battery level?" (from `agent.log`):

| Step | Cold (first msg after start) | Warm |
|---|---|---|
| Inbound → agent turn starts | **~30 s** | 1.8 s |
| Model call (≈13K prompt tokens) | 9.0 s + 4.7 s (tool round) | 11.0 s |
| Tool (`phone_status`) | 0.2 s | n/a |
| Total | 49 s | 13.4 s |

Same model with a 2-token prompt answers in ~2 s: the per-call cost is the ~13K-token prompt
(system prompt + tool schemas; `tools.deferral` already defers 17 tools) on a free, shared queue.

## Experiments
- `import run_agent` cold under proot: 11 to 13 s with `PROOT_NO_SECCOMP=1`, ~10.3 s with seccomp.
- **Seccomp acceleration, adopted:** Hermes' start-up "turn machinery" warm-up went from 9.9 to 13.3 s
  down to **4.0 s**. It's on by default; if Hermes never becomes healthy with it, the app creates
  `files/no-seccomp` and restarts without it for good on that phone (some vendor kernels break it).
- Precompiling `/opt/hermes/src` (`compileall --invalidation-mode unchecked-hash`): no measurable
  change (10.9 s), +92 MB. Not adopted. (`PYTHONDONTWRITEBYTECODE=1` stays.)

## Levers, biggest first
1. Faster model / provider (paid or local): dominates warm latency.
2. Fewer enabled toolsets → smaller prompt every call (Agent → Tools).
3. Avoid cold turns: keep Hermes running (foreground service). Restarts cost ~30 s on the next message.
4. Seccomp acceleration (done, with automatic fallback).
