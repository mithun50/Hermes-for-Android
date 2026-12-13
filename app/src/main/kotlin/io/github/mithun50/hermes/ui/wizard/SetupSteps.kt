package io.github.mithun50.hermes.ui.wizard

import java.time.ZoneId

/**
 * Everything `hermes setup` asks (hermes_cli/setup*.py), adapted for a phone:
 * the terminal backend is always local, the gateway runs as an Android foreground service
 * instead of systemd, and local installs (Chromium, Piper, faster-whisper) are offered as
 * cloud options. Model & provider is handled by the dedicated model screen before this.
 */
object SetupSteps {
    private val TELEGRAM_TOKEN = Regex("^\\d+:[A-Za-z0-9_-]{30,}$")
    private fun optional(v: String, check: (String) -> String?) = if (v.isBlank()) null else check(v)

    private fun platformToggle(id: String, label: String, help: String) = Field.Toggle(id, label, help = help)
    private fun on(id: String) = Condition(id, setOf("true"))
    private fun secret(id: String, label: String, env: String, whenOn: String, help: String? = null, validate: ((String) -> String?)? = null) =
        Field.Text(id, label, secret = true, target = Target.Env(env), visibleWhen = on(whenOn), help = help, validate = validate)
    private fun envText(id: String, label: String, env: String, whenOn: String, help: String? = null, placeholder: String? = null) =
        Field.Text(id, label, target = Target.Env(env), visibleWhen = on(whenOn), help = help, placeholder = placeholder)

    val reasoning = Step(
        "reasoning", "Thinking effort",
        "How hard the model should think before answering, for models that support it. Higher is smarter but slower and costs more.",
        listOf(
            Field.Choice(
                "reasoning_effort", "Reasoning effort",
                listOf(
                    Option("none", "Off"), Option("minimal", "Minimal"), Option("low", "Low"),
                    Option("medium", "Medium", "A good default"), Option("high", "High"),
                    Option("xhigh", "Extra high"), Option("max", "Max"),
                ),
                default = "medium", target = Target.Config("agent.reasoning_effort"),
            ),
        ),
    )

    val messaging = Step(
        "messaging", "Messaging apps",
        "Talk to Hermes from other apps. The phone stays the brain: Hermes runs here in the background and answers there. " +
            "Always set an allowlist so only you can use it.",
        listOf(
            platformToggle("tg", "Telegram", "Create a bot with @BotFather and paste its token."),
            Field.Link("tg_link", "Open @BotFather", "https://t.me/BotFather", visibleWhen = on("tg")),
            secret("tg_token", "Bot token", "TELEGRAM_BOT_TOKEN", "tg", validate = { v ->
                optional(v) { if (TELEGRAM_TOKEN.matches(it.trim())) null else "doesn't look like a bot token (123456:ABC…)" }
            }),
            envText("tg_users", "Allowed user IDs", "TELEGRAM_ALLOWED_USERS", "tg",
                help = "Comma-separated numeric IDs (ask @userinfobot). Empty = anyone who finds the bot can use it.", placeholder = "123456789"),
            envText("tg_home", "Home chat ID (optional)", "TELEGRAM_HOME_CHANNEL", "tg",
                help = "Where scheduled-task results and notifications go. Usually your own user ID."),

            platformToggle("dc", "Discord", "Create an application + bot at the Discord developer portal; enable the Message Content intent."),
            Field.Link("dc_link", "Open Discord developer portal", "https://discord.com/developers/applications", visibleWhen = on("dc")),
            secret("dc_token", "Bot token", "DISCORD_BOT_TOKEN", "dc"),
            envText("dc_users", "Allowed user IDs", "DISCORD_ALLOWED_USERS", "dc", help = "Comma-separated Discord user IDs."),
            envText("dc_home", "Home channel ID (optional)", "DISCORD_HOME_CHANNEL", "dc"),

            platformToggle("sl", "Slack", "Needs a Slack app with Socket Mode: a bot token (xoxb-) and an app token (xapp-)."),
            secret("sl_bot", "Bot token (xoxb-…)", "SLACK_BOT_TOKEN", "sl", validate = { v -> optional(v) { if (it.startsWith("xoxb-")) null else "should start with xoxb-" } }),
            secret("sl_app", "App token (xapp-…)", "SLACK_APP_TOKEN", "sl", validate = { v -> optional(v) { if (it.startsWith("xapp-")) null else "should start with xapp-" } }),
            envText("sl_users", "Allowed user IDs", "SLACK_ALLOWED_USERS", "sl"),
            envText("sl_home", "Home channel (optional)", "SLACK_HOME_CHANNEL", "sl"),

            platformToggle("mx", "Matrix", "Any homeserver. Use an access token, or user ID + password."),
            envText("mx_hs", "Homeserver URL", "MATRIX_HOMESERVER", "mx", placeholder = "https://matrix.org"),
            secret("mx_token", "Access token", "MATRIX_ACCESS_TOKEN", "mx", help = "Or leave empty and fill user ID + password below."),
            envText("mx_user", "User ID (optional)", "MATRIX_USER_ID", "mx", placeholder = "@hermes:matrix.org"),
            secret("mx_pass", "Password (optional)", "MATRIX_PASSWORD", "mx"),
            envText("mx_users", "Allowed users", "MATRIX_ALLOWED_USERS", "mx"),
            envText("mx_home", "Home room (optional)", "MATRIX_HOME_ROOM", "mx"),

            platformToggle("mm", "Mattermost", "Your Mattermost server URL and a bot access token."),
            envText("mm_url", "Server URL", "MATTERMOST_URL", "mm"),
            secret("mm_token", "Bot token", "MATTERMOST_TOKEN", "mm"),
            envText("mm_users", "Allowed users", "MATTERMOST_ALLOWED_USERS", "mm"),
            envText("mm_home", "Home channel (optional)", "MATTERMOST_HOME_CHANNEL", "mm"),

            platformToggle("em", "Email", "Hermes reads and replies to mail over IMAP/SMTP. Use an app password."),
            envText("em_addr", "Email address", "EMAIL_ADDRESS", "em"),
            secret("em_pass", "App password", "EMAIL_PASSWORD", "em"),
            envText("em_imap", "IMAP host", "EMAIL_IMAP_HOST", "em", placeholder = "imap.gmail.com"),
            envText("em_smtp", "SMTP host", "EMAIL_SMTP_HOST", "em", placeholder = "smtp.gmail.com"),
        ),
    )

    val web = Step(
        "web", "Web search",
        "Lets Hermes search and read the web. DuckDuckGo works with no key; the others are faster or better and need a key.",
        listOf(
            Field.Choice(
                "web_backend", "Search provider",
                listOf(
                    Option("ddgs", "DuckDuckGo", "Free, no key"),
                    Option("brave_free", "Brave Search", "Free tier, needs a key"),
                    Option("tavily", "Tavily"), Option("exa", "Exa"), Option("firecrawl", "Firecrawl"),
                    Option("perplexity", "Perplexity"), Option("searxng", "SearXNG", "Your own instance"),
                ),
                default = "ddgs", target = Target.Config("web.backend"),
            ),
            Field.Text("brave_key", "Brave Search API key", secret = true, target = Target.Env("BRAVE_SEARCH_API_KEY"), visibleWhen = Condition("web_backend", setOf("brave_free"))),
            Field.Text("tavily_key", "Tavily API key", secret = true, target = Target.Env("TAVILY_API_KEY"), visibleWhen = Condition("web_backend", setOf("tavily"))),
            Field.Text("exa_key", "Exa API key", secret = true, target = Target.Env("EXA_API_KEY"), visibleWhen = Condition("web_backend", setOf("exa"))),
            Field.Text("fc_key", "Firecrawl API key", secret = true, target = Target.Env("FIRECRAWL_API_KEY"), visibleWhen = Condition("web_backend", setOf("firecrawl"))),
            Field.Text("pplx_key", "Perplexity API key", secret = true, target = Target.Env("PERPLEXITY_API_KEY"), visibleWhen = Condition("web_backend", setOf("perplexity"))),
            Field.Text("searx_url", "SearXNG URL", target = Target.Env("SEARXNG_URL"), visibleWhen = Condition("web_backend", setOf("searxng")), placeholder = "https://searx.example.org"),
        ),
    )

    val browser = Step(
        "browser", "Web browser",
        "For pages that need a real browser (logins, clicking, JavaScript). A cloud browser works on any phone; " +
            "an on-phone Chromium can be added later from Settings.",
        listOf(
            Field.Choice(
                "browser_cloud", "Browser",
                listOf(
                    Option("", "None for now"),
                    Option("browserbase", "Browserbase", "Cloud browser, needs key + project ID"),
                    Option("browser-use", "Browser Use", "Cloud browser, needs key"),
                ),
                default = "", target = Target.Config("browser.cloud_provider"),
            ),
            Field.Text("bb_key", "Browserbase API key", secret = true, target = Target.Env("BROWSERBASE_API_KEY"), visibleWhen = Condition("browser_cloud", setOf("browserbase"))),
            Field.Text("bb_proj", "Browserbase project ID", target = Target.Env("BROWSERBASE_PROJECT_ID"), visibleWhen = Condition("browser_cloud", setOf("browserbase"))),
            Field.Text("bu_key", "Browser Use API key", secret = true, target = Target.Env("BROWSER_USE_API_KEY"), visibleWhen = Condition("browser_cloud", setOf("browser-use"))),
        ),
    )

    val voice = Step(
        "voice", "Voice",
        "How Hermes speaks (text-to-speech) and understands voice notes (speech-to-text), e.g. on Telegram.",
        listOf(
            Field.Choice(
                "tts", "Speaking voice",
                listOf(
                    Option("edge", "Edge voices", "Free, no key"),
                    Option("openai", "OpenAI"), Option("elevenlabs", "ElevenLabs"),
                    Option("gemini", "Gemini"), Option("mistral", "Mistral"), Option("minimax", "MiniMax"),
                ),
                default = "edge", target = Target.Config("tts.provider"),
            ),
            Field.Choice(
                "edge_voice", "Edge voice",
                listOf(
                    Option("en-US-AriaNeural", "English (US) — Aria"), Option("en-GB-SoniaNeural", "English (UK) — Sonia"),
                    Option("en-IN-NeerjaNeural", "English (India) — Neerja"), Option("hi-IN-SwaraNeural", "Hindi — Swara"),
                    Option("kn-IN-SapnaNeural", "Kannada — Sapna"), Option("zh-CN-XiaoxiaoNeural", "Chinese — Xiaoxiao"),
                ),
                default = "en-US-AriaNeural", target = Target.Config("tts.edge.voice"), visibleWhen = Condition("tts", setOf("edge")),
            ),
            Field.Text("tts_openai", "OpenAI key for voice", secret = true, target = Target.Env("VOICE_TOOLS_OPENAI_KEY"), visibleWhen = Condition("tts", setOf("openai")), help = "Not needed if OPENAI_API_KEY is already set."),
            Field.Text("tts_11", "ElevenLabs API key", secret = true, target = Target.Env("ELEVENLABS_API_KEY"), visibleWhen = Condition("tts", setOf("elevenlabs"))),
            Field.Text("tts_gem", "Gemini API key", secret = true, target = Target.Env("GEMINI_API_KEY"), visibleWhen = Condition("tts", setOf("gemini"))),
            Field.Text("tts_mis", "Mistral API key", secret = true, target = Target.Env("MISTRAL_API_KEY"), visibleWhen = Condition("tts", setOf("mistral"))),
            Field.Text("tts_mm", "MiniMax API key", secret = true, target = Target.Env("MINIMAX_API_KEY"), visibleWhen = Condition("tts", setOf("minimax"))),
            Field.Choice(
                "stt", "Understanding voice notes",
                listOf(
                    Option("groq", "Groq Whisper", "Fast, generous free tier"), Option("openai", "OpenAI"),
                    Option("gemini", "Gemini"), Option("elevenlabs", "ElevenLabs"), Option("mistral", "Mistral"),
                ),
                default = "groq", target = Target.Config("stt.provider"),
            ),
            Field.Text("stt_groq", "Groq API key", secret = true, target = Target.Env("GROQ_API_KEY"), visibleWhen = Condition("stt", setOf("groq"))),
        ),
    )

    val images = Step(
        "images", "Image generation",
        "Let Hermes create images.",
        listOf(
            Field.Choice(
                "img", "Image provider",
                listOf(Option("", "Off"), Option("openai", "OpenAI"), Option("fal", "fal.ai"), Option("openrouter", "OpenRouter"), Option("krea", "Krea")),
                default = "", target = Target.Config("image_gen.provider"),
            ),
            Field.Text("fal_key", "fal.ai key", secret = true, target = Target.Env("FAL_KEY"), visibleWhen = Condition("img", setOf("fal"))),
            Field.Text("krea_key", "Krea API key", secret = true, target = Target.Env("KREA_API_KEY"), visibleWhen = Condition("img", setOf("krea"))),
        ),
    )

    val agent = Step(
        "agent", "Agent behaviour",
        "How long Hermes may work on one request, and how it handles long conversations.",
        listOf(
            Field.Text("max_turns", "Max steps per request", default = "150", target = Target.Config("agent.max_turns"),
                help = "Tool calls Hermes may make before stopping to check in.",
                validate = { v -> if ((v.toIntOrNull() ?: 0) > 0) null else "must be a positive number" }),
            Field.Choice(
                "tool_progress", "Show tool progress in chats",
                listOf(Option("new", "New tools only"), Option("all", "Every step"), Option("off", "Off"), Option("verbose", "Verbose")),
                default = "new", target = Target.Config("display.tool_progress"),
            ),
            Field.Toggle("compress", "Summarise long conversations automatically", default = true, target = Target.Config("compression.enabled")),
            Field.Choice(
                "compress_at", "Summarise when the context is",
                listOf(Option("0.5", "50% full"), Option("0.7", "70% full"), Option("0.85", "85% full")),
                default = "0.5", target = Target.Config("compression.threshold"), visibleWhen = Condition("compress", setOf("true")),
            ),
            Field.Choice(
                "approvals", "Ask before risky commands",
                listOf(Option("smart", "Smart", "Ask only for dangerous ones"), Option("manual", "Always ask"), Option("off", "Never ask")),
                default = "smart", target = Target.Config("approvals.mode"),
            ),
        ),
    )

    val personality = Step(
        "personality", "Personality",
        "Hermes' tone. SOUL.md is its core identity — write anything you want it to always know about how to behave.",
        listOf(
            Field.Choice(
                "persona", "Style",
                listOf(
                    Option("", "Default"), Option("helpful", "Helpful"), Option("concise", "Concise"), Option("technical", "Technical"),
                    Option("teacher", "Teacher"), Option("creative", "Creative"), Option("philosopher", "Philosopher"),
                    Option("pirate", "Pirate"), Option("shakespeare", "Shakespeare"), Option("noir", "Noir"),
                ),
                default = "", target = Target.Config("display.personality"),
            ),
            Field.Text("soul", "SOUL.md", multiline = true, target = Target.File("SOUL.md"), help = "Optional. Leave as is to keep the current one."),
        ),
    )

    val memory = Step(
        "memory", "Memory & time",
        "Hermes can remember facts about you and its own notes across chats. Everything stays on this phone.",
        listOf(
            Field.Toggle("mem", "Remember things across chats", default = true, target = Target.Config("memory.memory_enabled")),
            Field.Toggle("mem_user", "Keep a profile of you (preferences, context)", default = true, target = Target.Config("memory.user_profile_enabled")),
            Field.Text("tz", "Timezone", default = ZoneId.systemDefault().id, target = Target.Config("timezone"),
                help = "Taken from your phone. Used for reminders and scheduled tasks."),
        ),
        autoWrite = setOf("tz"),
    )

    /** The full wizard after the model is connected. */
    val full: List<Step> = listOf(reasoning, messaging, web, browser, voice, images, agent, personality, memory)
}
