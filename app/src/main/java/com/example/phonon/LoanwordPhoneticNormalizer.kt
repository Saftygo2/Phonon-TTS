package com.example.phonon

/**
 * Rozbudowany normalizator fonetyczny zapożyczeń angielskich, nazw marek, produktów
 * oraz nieznanych wyrazów o pisowni angielskiej wplecionych w tekst polski.
 *
 * Składa się z dwóch warstw:
 * 1. Słownik fonetyczny (220+ haseł wielo- i jednowyrazowych) z obsługą polskich końcówek
 *    fleksyjnych po apostrofie, dywizie oraz łączonych bezpośrednio z tematem (np. `update'u`,
 *    `streamingu`, `newslettera`, `iPhone'a`, `Black Friday`).
 * 2. [EnglishHeuristicTranscriber] — algorytmiczny transkryber fonetyczny dla nieznanych słów
 *    ASCII o wyraźnych cechach pisowni angielskiej, z białą listą ochronną dla rodzimych
 *    polskich wyrazów (m.in. zawierających `ch` lub `sz`).
 */
object LoanwordPhoneticNormalizer {
    private const val MARK_START = "\uE000"
    private const val MARK_END = "\uE001"

    private data class PhraseRule(
        val regex: Regex,
        val replacement: String,
        val isUrlSensitiveBrand: Boolean = false,
        val forceExactReplacement: Boolean = false,
        val allowDirectPolishSuffix: Boolean = false,
    )

    private data class WordEntry(
        val phonetic: String,
        val isUrlSensitiveBrand: Boolean = false,
        val forceExactReplacement: Boolean = false,
        val allowDirectPolishSuffix: Boolean = true,
    )

    private val ADJACENT_WEB_TOKEN = setOf("kropka", "ukośnik", "małpa")
    private val STRAY_MARKERS_REGEX = Regex("[\uE000\uE001]")
    private val TOKEN_WITH_OPTIONAL_INFLECTION_REGEX = Regex(
        """(?<![\p{L}\uE000\uE001-])([A-Za-z]+)(?:['’\-]([a-ząćęłńóśźżA-Z]{1,14}))?(?![\p{L}\uE000\uE001-])""",
    )
    private val PROTECTED_SPAN_REGEX = Regex("""\uE000[^\uE001]*\uE001""")

    // Polskie końcówki fleksyjne (posortowane od najdłuższych) do odcinania od wyrazów bez apostrofu
    private val POLISH_DIRECT_SUFFIXES = listOf(
        "owskiego", "owskiemu", "owskiej", "owskich", "owskimi",
        "owaniem", "owania", "owaniu", "owanie",
        "ującego", "ującej", "ujących", "ującym",
        "owali", "owała", "owało", "ować",
        "ujemy", "ujecie", "ujesz", "ujący", "ującą", "ujące",
        "owcom", "owcami", "owców", "owcy", "owiec",
        "owych", "owymi", "owego", "owemu", "owej", "owym",
        "owe", "owa", "owy",
        "ami", "ach", "owi", "iem",
        "cie", "rze", "zie",
        "ów", "om", "em", "ie", "ze",
        "ą", "ę", "e", "i", "y", "u", "a",
    )

    // -------------------------------------------------------------------------
    // 1a. Frazy wielowyrazowe oraz złożenia z dywizem (uruchamiane przed słowami pojedynczymi)
    // -------------------------------------------------------------------------
    private val PHRASE_RULES: List<PhraseRule> = listOf(
        phraseRule("artificial intelligence", "artifiszal intelidżens"),
        phraseRule("hugging face", "Haging Fejs", isUrlSensitiveBrand = true, forceExactReplacement = true),
        phraseRule("machine learning", "maszin lerning"),
        phraseRule("deep learning", "dip lerning"),
        phraseRule("user experience", "juzer ikspirjens"),
        phraseRule("user interface", "juzer interfejs"),
        phraseRule("push notification", "pusz notyfikejszyn"),
        phraseRule("work-life balance", "łork-lajf balans"),
        phraseRule("plug and play", "plag end plej"),
        phraseRule("drag and drop", "drag end drop"),
        phraseRule("android studio", "Android Studio", isUrlSensitiveBrand = true, forceExactReplacement = true),
        phraseRule("apple watch", "Epl Łocz", isUrlSensitiveBrand = true, forceExactReplacement = true),
        phraseRule("reality show", "rialiti szoł"),
        phraseRule("cyber monday", "Sajber Mandej"),
        phraseRule("black friday", "Blek Frajdej"),
        phraseRule("landing page", "lending pejdż"),
        phraseRule("fact-checking", "fakt-czeking"),
        phraseRule("fact checking", "fakt czeking"),
        phraseRule("closed source", "klołzd sors"),
        phraseRule("social mediach", "sołszal midiach"),
        phraseRule("social mediami", "sołszal midiami"),
        phraseRule("social mediów", "sołszal midiów"),
        phraseRule("social mediom", "sołszal midiom"),
        phraseRule("social media", "sołszal midia"),
        phraseRule("open source", "ołpen sors", allowDirectPolishSuffix = true),
        phraseRule("prime time", "prajm tajm"),
        phraseRule("fake news", "fejk njus", allowDirectPolishSuffix = true),
        phraseRule("plot twist", "plot tłist", allowDirectPolishSuffix = true),
        phraseRule("call center", "kol senter"),
        phraseRule("full-stack", "ful-stak"),
        phraseRule("full stack", "ful stak"),
        phraseRule("front-end", "front-end"),
        phraseRule("front end", "front end"),
        phraseRule("back-end", "bak-end"),
        phraseRule("back end", "bak end"),
        phraseRule("dark mode", "dark mołd"),
        phraseRule("real-time", "ril-tajm"),
        phraseRule("real time", "ril tajm"),
        phraseRule("home office", "hołm ofis"),
        phraseRule("green deal", "grin dil"),
        phraseRule("housewarming", "hałsłorming"),
        phraseRule("baby shower", "bejbi szałer"),
        phraseRule("dress code", "dres kołd"),
        phraseRule("city break", "siti brejk"),
        phraseRule("afterparty", "afterparti"),
        phraseRule("after party", "after parti"),
        phraseRule("after-party", "after-parti"),
        phraseRule("flash sale", "flasz sejl"),
        phraseRule("soft skills", "soft skils"),
        phraseRule("hard skills", "hard skils"),
        phraseRule("zero waste", "ziro łejst"),
        phraseRule("slow life", "sloł lajf"),
        phraseRule("fast food", "fast fud"),
        phraseRule("street food", "strit fud"),
        phraseRule("food truck", "fud trak"),
        phraseRule("anti-aging", "anti-ejdżing"),
        phraseRule("e-commerce", "i-komers"),
        phraseRule("copy-paste", "kopi-pejst"),
        phraseRule("follow-up", "foloł-ap"),
        phraseRule("stand-up", "stend-ap", allowDirectPolishSuffix = true),
        phraseRule("talk-show", "tok-szoł"),
        phraseRule("talk show", "tok szoł"),
        phraseRule("check-in", "czek-in"),
        phraseRule("check-out", "czek-ałt"),
        phraseRule("spin-off", "spin-of", allowDirectPolishSuffix = true),
        phraseRule("start-up", "startap", allowDirectPolishSuffix = true),
        phraseRule("make-up", "mejkap", allowDirectPolishSuffix = true),
        phraseRule("know-how", "noł-hał"),
        phraseRule("no-code", "noł-kołd"),
        phraseRule("low-code", "loł-kołd"),
        phraseRule("drive-thru", "drajw-tru"),
        phraseRule("pull request", "pul rikłest"),
        phraseRule("peer-to-peer", "pir-tu-pir"),
        phraseRule("peer to peer", "pir tu pir"),
        phraseRule("end-to-end", "end-tu-end"),
        phraseRule("end to end", "end tu end"),
        phraseRule("big data", "big dejta"),
        phraseRule("pop-up", "pop-ap", allowDirectPolishSuffix = true),
        phraseRule("add-on", "ad-on", allowDirectPolishSuffix = true),
        phraseRule("e-mail", "imejl", allowDirectPolishSuffix = true),
        phraseRule("wi-fi", "Łaj-Faj"),
    )

    private fun phraseRule(
        phrase: String,
        replacement: String,
        isUrlSensitiveBrand: Boolean = false,
        forceExactReplacement: Boolean = false,
        allowDirectPolishSuffix: Boolean = false,
    ): PhraseRule {
        val parts = phrase.trim().split(Regex("""\s+""")).joinToString("""\s+""") { Regex.escape(it) }
        val suffixGroup = if (allowDirectPolishSuffix) {
            """(?:['’\-]([a-ząćęłńóśźżA-Z]{1,12})|([a-ząćęłńóśźż]{1,8}))?"""
        } else {
            """(?:['’\-]([a-ząćęłńóśźżA-Z]{1,12}))?"""
        }
        val regex = Regex("""(?<![\p{L}\uE000\uE001-])($parts)$suffixGroup(?![\p{L}\uE000\uE001-])""", RegexOption.IGNORE_CASE)
        return PhraseRule(
            regex = regex,
            replacement = replacement,
            isUrlSensitiveBrand = isUrlSensitiveBrand,
            forceExactReplacement = forceExactReplacement,
            allowDirectPolishSuffix = allowDirectPolishSuffix,
        )
    }

    // -------------------------------------------------------------------------
    // 1b. Rozbudowany słownik jednowyrazowych anglicyzmów i nazw własnych (220+ haseł)
    // -------------------------------------------------------------------------
    private val WORD_DICTIONARY: Map<String, WordEntry> = mapOf(
        // Marki, platformy i produkty technologiczne
        "google" to WordEntry("Gugl", isUrlSensitiveBrand = true),
        "apple" to WordEntry("Epl", isUrlSensitiveBrand = true),
        "microsoft" to WordEntry("Majkrosoft", isUrlSensitiveBrand = true),
        "facebook" to WordEntry("Fejsbuk", isUrlSensitiveBrand = true),
        "youtube" to WordEntry("Jutjub", isUrlSensitiveBrand = true),
        "iphone" to WordEntry("Ajfon", isUrlSensitiveBrand = true, forceExactReplacement = true),
        "ipad" to WordEntry("Ajpad", isUrlSensitiveBrand = true, forceExactReplacement = true),
        "imac" to WordEntry("Ajmak", isUrlSensitiveBrand = true, forceExactReplacement = true),
        "macbook" to WordEntry("Makbuk", isUrlSensitiveBrand = true),
        "airpods" to WordEntry("Erpods", isUrlSensitiveBrand = true),
        "android" to WordEntry("Android", isUrlSensitiveBrand = true),
        "windows" to WordEntry("Łindołs", isUrlSensitiveBrand = true),
        "linux" to WordEntry("Linuks", isUrlSensitiveBrand = true),
        "chatgpt" to WordEntry("Czat Dżi-Pi-Ti", isUrlSensitiveBrand = true, forceExactReplacement = true),
        "openai" to WordEntry("Ołpen Ej-Aj", isUrlSensitiveBrand = true, forceExactReplacement = true),
        "claude" to WordEntry("Klod", isUrlSensitiveBrand = true),
        "gemini" to WordEntry("Dżeminaj", isUrlSensitiveBrand = true),
        "github" to WordEntry("Git-Hab", isUrlSensitiveBrand = true),
        "gitlab" to WordEntry("Git-Lab", isUrlSensitiveBrand = true),
        "linkedin" to WordEntry("Linked-In", isUrlSensitiveBrand = true),
        "instagram" to WordEntry("Instagram", isUrlSensitiveBrand = true),
        "whatsapp" to WordEntry("Łotsap", isUrlSensitiveBrand = true),
        "snapchat" to WordEntry("Snapczat", isUrlSensitiveBrand = true),
        "pinterest" to WordEntry("Pinterest", isUrlSensitiveBrand = true),
        "discord" to WordEntry("Diskord", isUrlSensitiveBrand = true),
        "twitch" to WordEntry("Tłicz", isUrlSensitiveBrand = true),
        "spotify" to WordEntry("Spotifaj", isUrlSensitiveBrand = true),
        "netflix" to WordEntry("Netfliks", isUrlSensitiveBrand = true),
        "paypal" to WordEntry("Pejpal", isUrlSensitiveBrand = true),
        "stripe" to WordEntry("Strajp", isUrlSensitiveBrand = true),
        "nvidia" to WordEntry("Enwidia", isUrlSensitiveBrand = true),
        "qualcomm" to WordEntry("Kłalkom", isUrlSensitiveBrand = true),
        "spacex" to WordEntry("Spejs-Eks", isUrlSensitiveBrand = true, forceExactReplacement = true),
        "starlink" to WordEntry("Starlink", isUrlSensitiveBrand = true),
        "xiaomi" to WordEntry("Siaomi", isUrlSensitiveBrand = true),
        "huawei" to WordEntry("Huałej", isUrlSensitiveBrand = true),
        "playstation" to WordEntry("Plejstejszyn", isUrlSensitiveBrand = true),
        "xbox" to WordEntry("Iksboks", isUrlSensitiveBrand = true),
        "chrome" to WordEntry("Krom", isUrlSensitiveBrand = true),
        "firefox" to WordEntry("Fajerfoks", isUrlSensitiveBrand = true),
        "safari" to WordEntry("Safari", isUrlSensitiveBrand = true),
        "python" to WordEntry("Pajton", isUrlSensitiveBrand = true),
        "javascript" to WordEntry("Dżawaskript", isUrlSensitiveBrand = true),
        "typescript" to WordEntry("Tajpskript", isUrlSensitiveBrand = true),
        "kubernetes" to WordEntry("Kubernetis", isUrlSensitiveBrand = true),
        "elevenlabs" to WordEntry("Ilewen-Labs", isUrlSensitiveBrand = true),
        "bluetooth" to WordEntry("Blutuf"),
        "wifi" to WordEntry("Łaj-Faj"),
        "smartfon" to WordEntry("smartfon"),
        "smartphone" to WordEntry("smartfon"),

        // Technologia, IT, oprogramowanie i sprzęt
        "update" to WordEntry("apdejt"),
        "upgrade" to WordEntry("apgrejd"),
        "release" to WordEntry("rilis"),
        "cloud" to WordEntry("klałd"),
        "backup" to WordEntry("bekap"),
        "dashboard" to WordEntry("daszbord"),
        "feature" to WordEntry("ficzer"),
        "bug" to WordEntry("bag"),
        "deploy" to WordEntry("diploj"),
        "deployment" to WordEntry("diplojment"),
        "browser" to WordEntry("brałzer"),
        "cookie" to WordEntry("kuki", allowDirectPolishSuffix = false),
        "cookies" to WordEntry("kukis"),
        "login" to WordEntry("login"),
        "logout" to WordEntry("logałt"),
        "password" to WordEntry("pasłord"),
        "username" to WordEntry("juzernejm"),
        "account" to WordEntry("akałnt"),
        "touchpad" to WordEntry("taczpad"),
        "trackpad" to WordEntry("trakpad"),
        "touchscreen" to WordEntry("taczskrin"),
        "smartwatch" to WordEntry("smartłocz"),
        "headset" to WordEntry("hedset"),
        "earbuds" to WordEntry("irbats"),
        "wireless" to WordEntry("łajerles"),
        "firmware" to WordEntry("firmłer"),
        "software" to WordEntry("softłer"),
        "hardware" to WordEntry("hardłer"),
        "malware" to WordEntry("malłer"),
        "ransomware" to WordEntry("ransomłer"),
        "spyware" to WordEntry("spajłer"),
        "phishing" to WordEntry("fiszing"),
        "firewall" to WordEntry("fajerłol"),
        "router" to WordEntry("ruter"),
        "server" to WordEntry("serwer"),
        "cache" to WordEntry("kesz"),
        "rollback" to WordEntry("rolbek"),
        "hotfix" to WordEntry("hotfiks"),
        "patch" to WordEntry("pacz"),
        "commit" to WordEntry("komit"),
        "branch" to WordEntry("brancz"),
        "merge" to WordEntry("merdż"),
        "checkout" to WordEntry("czekałt"),
        "framework" to WordEntry("frejmłork"),
        "backend" to WordEntry("bakend"),
        "frontend" to WordEntry("frontend"),
        "fullstack" to WordEntry("fulstak"),
        "deepfake" to WordEntry("dipfejk"),
        "benchmark" to WordEntry("benczmark"),
        "chatbot" to WordEntry("czatbot"),
        "dataset" to WordEntry("dejtaset"),
        "pipeline" to WordEntry("pajplajn"),
        "throughput" to WordEntry("truput"),
        "latency" to WordEntry("lejtensi"),
        "thread" to WordEntry("tred"),
        "widget" to WordEntry("łidżet"),
        "plugin" to WordEntry("plagin"),
        "screenshot" to WordEntry("skrinszot"),
        "screencast" to WordEntry("skrinkast"),
        "livestream" to WordEntry("lajwstrim"),
        "newsletter" to WordEntry("njusleter"),
        "homepage" to WordEntry("hołmpejdż"),
        "paywall" to WordEntry("pejłol"),
        "clickbait" to WordEntry("klikbejt"),
        "cyberbullying" to WordEntry("sajberbuling"),
        "hashtag" to WordEntry("hasztag"),
        "selfie" to WordEntry("selfi", allowDirectPolishSuffix = false),
        "display" to WordEntry("displej"),
        "charging" to WordEntry("czardżing"),
        "database" to WordEntry("dejtabejs"),
        "developer" to WordEntry("deweloper"),
        "debug" to WordEntry("dibag"),
        "debugging" to WordEntry("dibaging"),
        "refactor" to WordEntry("rifaktor"),
        "refactoring" to WordEntry("rifaktoring"),
        "launcher" to WordEntry("lancer"),
        "scroll" to WordEntry("skrol"),
        "scrolling" to WordEntry("skroling"),
        "swipe" to WordEntry("słajp"),
        "mute" to WordEntry("mjut", allowDirectPolishSuffix = false),
        "unmute" to WordEntry("anmjut", allowDirectPolishSuffix = false),
        "subscribe" to WordEntry("sabskrajb", allowDirectPolishSuffix = false),
        "offline" to WordEntry("oflajn"),
        "online" to WordEntry("onlajn"),
        "streaming" to WordEntry("striming"),
        "streamer" to WordEntry("strimer"),
        "podcast" to WordEntry("podkast"),
        "podcaster" to WordEntry("podkaster"),
        "gaming" to WordEntry("gejming"),
        "gamer" to WordEntry("gejmer"),
        "influencer" to WordEntry("influenser"),
        "youtuber" to WordEntry("jutjuber"),
        "tiktoker" to WordEntry("tiktoker"),
        "vlogger" to WordEntry("wloger"),
        "blogger" to WordEntry("bloger"),
        "content" to WordEntry("kontent"),
        "creator" to WordEntry("kriejtor"),
        "follower" to WordEntry("folołer"),
        "followers" to WordEntry("folołers"),
        "likes" to WordEntry("lajks"),
        "like" to WordEntry("lajk", allowDirectPolishSuffix = false),
        "share" to WordEntry("szer", allowDirectPolishSuffix = false),

        // Biznes, praca, marketing, finanse
        "startup" to WordEntry("startap"),
        "feedback" to WordEntry("fidbek"),
        "briefing" to WordEntry("brifing"),
        "design" to WordEntry("dizajn"),
        "designer" to WordEntry("dizajner"),
        "deadline" to WordEntry("dedlajn"),
        "meeting" to WordEntry("miting"),
        "brainstorming" to WordEntry("brejnstorming"),
        "mindset" to WordEntry("majndset"),
        "workflow" to WordEntry("łorkfloł"),
        "outsourcing" to WordEntry("ałtsorsing"),
        "insourcing" to WordEntry("insorsing"),
        "outsource" to WordEntry("ałtsors", allowDirectPolishSuffix = false),
        "freelance" to WordEntry("frilans"),
        "freelancer" to WordEntry("frilanser"),
        "coworking" to WordEntry("kołorking"),
        "burnout" to WordEntry("bernałt"),
        "onboarding" to WordEntry("onbording"),
        "offboarding" to WordEntry("ofbording"),
        "pitch" to WordEntry("picz"),
        "pitching" to WordEntry("piczing"),
        "networking" to WordEntry("netłorking"),
        "headhunter" to WordEntry("hedhanter"),
        "recruiter" to WordEntry("rikruter"),
        "workshop" to WordEntry("łorkszop"),
        "webinar" to WordEntry("łebinar"),
        "roadmap" to WordEntry("rołdmap"),
        "milestone" to WordEntry("majlstołn"),
        "revenue" to WordEntry("rewenju", allowDirectPolishSuffix = false),
        "cashflow" to WordEntry("keszfloł"),
        "cashback" to WordEntry("keszbek"),
        "voucher" to WordEntry("wauczer"),
        "leasing" to WordEntry("lizing"),
        "factoring" to WordEntry("faktoring"),
        "crowdfunding" to WordEntry("krałdfanding"),
        "fintech" to WordEntry("fintek"),
        "ecommerce" to WordEntry("ikomers"),
        "dropshipping" to WordEntry("dropsziping"),
        "retail" to WordEntry("ritejl"),
        "unicorn" to WordEntry("junikorn"),
        "venture" to WordEntry("wenczer", allowDirectPolishSuffix = false),
        "coach" to WordEntry("koucz"),
        "coaching" to WordEntry("kouczing"),
        "mentor" to WordEntry("mentor"),
        "mentoring" to WordEntry("mentoring"),
        "team" to WordEntry("tim"),
        "teamwork" to WordEntry("timłork"),
        "leader" to WordEntry("lider"),
        "leadership" to WordEntry("liderszip"),
        "manager" to WordEntry("menedżer"),
        "management" to WordEntry("menedżment"),
        "stakeholder" to WordEntry("stejkholder"),
        "shareholder" to WordEntry("szerholder"),
        "disclaimer" to WordEntry("disklejmer"),
        "copyright" to WordEntry("kopirajt"),
        "trademark" to WordEntry("trejdmark"),
        "compliance" to WordEntry("komplajans", allowDirectPolishSuffix = false),
        "catering" to WordEntry("kejtering"),
        "delivery" to WordEntry("deliweri", allowDirectPolishSuffix = false),
        "takeaway" to WordEntry("tejkałej", allowDirectPolishSuffix = false),

        // Kultura, media, prasa, styl życia
        "mainstream" to WordEntry("mejnstrim"),
        "underground" to WordEntry("andergrałnd"),
        "soundtrack" to WordEntry("sałndtrak"),
        "trailer" to WordEntry("trajler"),
        "teaser" to WordEntry("tizer"),
        "spoiler" to WordEntry("spojler"),
        "bestseller" to WordEntry("bestseler"),
        "thriller" to WordEntry("triler"),
        "cliffhanger" to WordEntry("klifhenger"),
        "remake" to WordEntry("rimejk"),
        "reboot" to WordEntry("ribut"),
        "sequel" to WordEntry("sikłel"),
        "prequel" to WordEntry("prikłel"),
        "spinoff" to WordEntry("spin-of"),
        "crossover" to WordEntry("krosołwer"),
        "blockbuster" to WordEntry("blokbaster"),
        "sitcom" to WordEntry("sitkom"),
        "lifestyle" to WordEntry("lajfstajl"),
        "wellness" to WordEntry("łelnes"),
        "fitness" to WordEntry("fitnes"),
        "workout" to WordEntry("łorkałt"),
        "mindfulness" to WordEntry("majndfulnes"),
        "outfit" to WordEntry("ałtfit"),
        "makeup" to WordEntry("mejkap"),
        "skincare" to WordEntry("skinker", allowDirectPolishSuffix = false),
        "streetwear" to WordEntry("stritłer"),
        "vintage" to WordEntry("wintydż", allowDirectPolishSuffix = false),
        "oversize" to WordEntry("ołwersajz"),
        "unisex" to WordEntry("juniseks"),
        "weekend" to WordEntry("łikend"),
        "cringe" to WordEntry("krindż", allowDirectPolishSuffix = false),
        "chillout" to WordEntry("czilałt"),
        "chill" to WordEntry("czil"),
        "vibe" to WordEntry("wajb", allowDirectPolishSuffix = false),
        "live" to WordEntry("lajw", allowDirectPolishSuffix = false),
        "show" to WordEntry("szoł", allowDirectPolishSuffix = false),
        "quiz" to WordEntry("kłiz"),

        // Popularne angielskie słowa interfejsowe i opisowe (bez kolizji z polskimi wyrazami)
        "voice" to WordEntry("wojs", allowDirectPolishSuffix = false),
        "space" to WordEntry("spejs", allowDirectPolishSuffix = false),
        "power" to WordEntry("pałer"),
        "smart" to WordEntry("smart", allowDirectPolishSuffix = false),
        "future" to WordEntry("fjuczer", allowDirectPolishSuffix = false),
        "story" to WordEntry("stori", allowDirectPolishSuffix = false),
        "news" to WordEntry("njus"),
        "view" to WordEntry("wju", allowDirectPolishSuffix = false),
        "review" to WordEntry("riwju", allowDirectPolishSuffix = false),
        "preview" to WordEntry("priwju", allowDirectPolishSuffix = false),
        "setting" to WordEntry("seting", allowDirectPolishSuffix = false),
        "settings" to WordEntry("setings", allowDirectPolishSuffix = false),
        "download" to WordEntry("dałnlołd"),
        "upload" to WordEntry("aplołd"),
        "default" to WordEntry("difolt"),
        "error" to WordEntry("eror"),
        "warning" to WordEntry("łorning"),
        "cancel" to WordEntry("kansel", allowDirectPolishSuffix = false),
        "save" to WordEntry("sejw", allowDirectPolishSuffix = false),
        "load" to WordEntry("lołd", allowDirectPolishSuffix = false),
        "play" to WordEntry("plej", allowDirectPolishSuffix = false),
        "pause" to WordEntry("połz", allowDirectPolishSuffix = false),
        "stop" to WordEntry("stop", allowDirectPolishSuffix = false),
        "next" to WordEntry("nekst", allowDirectPolishSuffix = false),
        "previous" to WordEntry("priwius", allowDirectPolishSuffix = false),
        "home" to WordEntry("hołm", allowDirectPolishSuffix = false),
        "search" to WordEntry("sercz", allowDirectPolishSuffix = false),
        "refresh" to WordEntry("rifresz", allowDirectPolishSuffix = false),
        "retry" to WordEntry("ritraj", allowDirectPolishSuffix = false),
        "skip" to WordEntry("skip", allowDirectPolishSuffix = false),
        "close" to WordEntry("klołz", allowDirectPolishSuffix = false),
        "open" to WordEntry("ołpen", allowDirectPolishSuffix = false),
        "help" to WordEntry("help", allowDirectPolishSuffix = false),
        "about" to WordEntry("abałt", allowDirectPolishSuffix = false),
        "privacy" to WordEntry("prajwesi", allowDirectPolishSuffix = false),
        "terms" to WordEntry("terms", allowDirectPolishSuffix = false),
        "ready" to WordEntry("redi", allowDirectPolishSuffix = false),
        "loading" to WordEntry("lołding", allowDirectPolishSuffix = false),
        "success" to WordEntry("sakses", allowDirectPolishSuffix = false),
        "failed" to WordEntry("fejld", allowDirectPolishSuffix = false),
        "true" to WordEntry("tru", allowDirectPolishSuffix = false),
        "false" to WordEntry("fols", allowDirectPolishSuffix = false),
        "high" to WordEntry("haj", allowDirectPolishSuffix = false),
        "low" to WordEntry("loł", allowDirectPolishSuffix = false),
        "slow" to WordEntry("sloł", allowDirectPolishSuffix = false),
        "custom" to WordEntry("kastom", allowDirectPolishSuffix = false),
        "basic" to WordEntry("bejsik", allowDirectPolishSuffix = false),
        "restore" to WordEntry("ristor", allowDirectPolishSuffix = false),
        "device" to WordEntry("diwajs", allowDirectPolishSuffix = false),
        "screen" to WordEntry("skrin"),
        "button" to WordEntry("baton", allowDirectPolishSuffix = false),
        "switch" to WordEntry("słicz"),
        "slider" to WordEntry("slajder"),
        "player" to WordEntry("plejer"),
        "speaker" to WordEntry("spiker"),
        "engine" to WordEntry("endżin"),
        "night" to WordEntry("najt", allowDirectPolishSuffix = false),
        "light" to WordEntry("lajt", allowDirectPolishSuffix = false),
        "gate" to WordEntry("gejt", allowDirectPolishSuffix = false),
        "line" to WordEntry("lajn", allowDirectPolishSuffix = false),
        "mode" to WordEntry("mołd", allowDirectPolishSuffix = false),
        "cube" to WordEntry("kjub", allowDirectPolishSuffix = false),
        "iphona" to WordEntry("Ajfona", isUrlSensitiveBrand = true, forceExactReplacement = true, allowDirectPolishSuffix = false),
        "iphonie" to WordEntry("Ajfonie", isUrlSensitiveBrand = true, forceExactReplacement = true, allowDirectPolishSuffix = false),
        "iphonem" to WordEntry("Ajfonem", isUrlSensitiveBrand = true, forceExactReplacement = true, allowDirectPolishSuffix = false),
        "iphony" to WordEntry("Ajfony", isUrlSensitiveBrand = true, forceExactReplacement = true, allowDirectPolishSuffix = false),
        "iphonów" to WordEntry("Ajfonów", isUrlSensitiveBrand = true, forceExactReplacement = true, allowDirectPolishSuffix = false),
    )

    fun normalize(
        text: String,
        autoEnglishEnabled: Boolean = true,
        protectedWords: Set<String> = emptySet(),
    ): String {
        if (!autoEnglishEnabled || text.isBlank()) return text

        var res = STRAY_MARKERS_REGEX.replace(text, "")

        // 1. Frazy wielowyrazowe i złożenia z dywizem
        for (rule in PHRASE_RULES) {
            res = rule.regex.replace(res) { match ->
                if (rule.isUrlSensitiveBrand && isInsideNormalizedWebAddress(res, match.range)) {
                    return@replace match.value
                }
                val rawBase = match.groupValues[1]
                val sepSuffix = match.groupValues.getOrNull(2).orEmpty()
                val directSuffix = if (rule.allowDirectPolishSuffix) match.groupValues.getOrNull(3).orEmpty() else ""
                val suffix = sepSuffix.ifEmpty { directSuffix }

                val baseReplacement = applyCase(
                    rawInput = rawBase,
                    replacement = rule.replacement,
                    forceExact = rule.forceExactReplacement,
                )
                val full = if (suffix.isNotEmpty()) {
                    appendPolishSuffix(baseReplacement, suffix)
                } else {
                    baseReplacement
                }
                "$MARK_START$full$MARK_END"
            }
        }

        // 2. Słownik jednowyrazowych anglicyzmów z obsługą apostrofu, dywizu i polskich końcówek
        //    (wykonywany wyłącznie na niechronionych fragmentach poza dopasowaniami z kroku 1)
        res = transformUnprotectedGaps(res) { gap, markedText, gapOffset ->
            TOKEN_WITH_OPTIONAL_INFLECTION_REGEX.replace(gap) { match ->
                val globalRange = (gapOffset + match.range.first)..(gapOffset + match.range.last)
                if (isInsideNormalizedWebAddress(markedText, globalRange)) {
                    return@replace match.value
                }
                val rawFull = match.value
                val rawStem = match.groupValues[1]
                val explicitSuffix = match.groupValues[2]
                if (rawStem.lowercase() in protectedWords || rawFull.lowercase() in protectedWords) {
                    return@replace match.value
                }

                val resolved = resolveDictionaryToken(rawFull, rawStem, explicitSuffix)
                    ?: return@replace match.value
                "$MARK_START$resolved$MARK_END"
            }
        }

        // 3. Algorytmiczny transkryber fonetyczny dla nieznanych słów o pisowni angielskiej
        val out = StringBuilder(res.length + 32)
        var cursor = 0
        for (protectedMatch in PROTECTED_SPAN_REGEX.findAll(res)) {
            if (protectedMatch.range.first > cursor) {
                val gap = res.substring(cursor, protectedMatch.range.first)
                out.append(transcribeUnprotectedGap(gap, res, cursor, protectedWords))
            }
            out.append(protectedMatch.value.removePrefix(MARK_START).removeSuffix(MARK_END))
            cursor = protectedMatch.range.last + 1
        }
        if (cursor < res.length) {
            val tail = res.substring(cursor)
            out.append(transcribeUnprotectedGap(tail, res, cursor, protectedWords))
        }
        return out.toString()
    }

    private inline fun transformUnprotectedGaps(
        markedText: String,
        transform: (gap: String, fullText: String, gapOffset: Int) -> String,
    ): String {
        val out = StringBuilder(markedText.length + 32)
        var cursor = 0
        for (protectedMatch in PROTECTED_SPAN_REGEX.findAll(markedText)) {
            if (protectedMatch.range.first > cursor) {
                val gap = markedText.substring(cursor, protectedMatch.range.first)
                out.append(transform(gap, markedText, cursor))
            }
            out.append(protectedMatch.value)
            cursor = protectedMatch.range.last + 1
        }
        if (cursor < markedText.length) {
            out.append(transform(markedText.substring(cursor), markedText, cursor))
        }
        return out.toString()
    }

    private fun resolveDictionaryToken(
        rawFull: String,
        rawStem: String,
        explicitSuffix: String,
    ): String? {
        if (explicitSuffix.isEmpty()) {
            val lower = rawStem.lowercase()
            WORD_DICTIONARY[lower]?.let { entry ->
                if (!isWebSafeContext(rawStem)) return null
                return applyCase(rawStem, entry.phonetic, entry.forceExactReplacement)
            }
            return tryMatchDirectPolishInflection(rawStem)
        }

        // Wyraz z apostrofem lub łącznikiem (np. update'u, iPhone'a, Apple'a, cloud-em)
        val stemLower = rawStem.lowercase()
        val entry = WORD_DICTIONARY[stemLower] ?: return null
        val base = applyCase(rawStem, entry.phonetic, entry.forceExactReplacement)
        return appendPolishSuffix(base, explicitSuffix)
    }

    private fun tryMatchDirectPolishInflection(rawWord: String): String? {
        val lower = rawWord.lowercase()
        for (suffix in POLISH_DIRECT_SUFFIXES) {
            if (lower.length <= suffix.length + 2) continue
            if (!lower.endsWith(suffix)) continue
            val stemLower = lower.substring(0, lower.length - suffix.length)
            val entry = WORD_DICTIONARY[stemLower] ?: continue
            if (!entry.allowDirectPolishSuffix) continue
            // Końcówka "ze" dotyczy wyłącznie polskich form miejscownika po "r" (np. browserze, routerze, spoilerze)
            if (suffix == "ze" && !stemLower.endsWith("r")) continue
            // Ochrona rzeki Bug ("nad Bugiem", "za Buga", "do Bugu") przy wielkiej literze
            if (stemLower == "bug" && rawWord.first().isUpperCase()) continue

            val rawStemPart = rawWord.substring(0, rawStemPartLength(rawWord, suffix.length))
            val base = applyCase(rawStemPart, entry.phonetic, entry.forceExactReplacement)
            return appendPolishSuffix(base, suffix)
        }
        return null
    }

    private fun rawStemPartLength(rawWord: String, suffixLen: Int): Int =
        (rawWord.length - suffixLen).coerceAtLeast(1)

    private fun applyCase(rawInput: String, replacement: String, forceExact: Boolean): String = when {
        forceExact -> replacement
        rawInput.firstOrNull()?.isUpperCase() == true -> replacement.replaceFirstChar { it.uppercaseChar() }
        else -> replacement.lowercase()
    }

    private fun appendPolishSuffix(base: String, rawSuffix: String): String {
        val suffix = rawSuffix.lowercase()
        if (suffix.isEmpty()) return base
        // Angielski dopełniacz 's (np. Apple's -> Epls)
        if (suffix == "s") return "${base}s"
        // Wygładzenie po samogłosce lub miękkiej końcówce nie jest potrzebne przy i->j itp.,
        // ale unikamy podwojenia samogłoski końcowej przy identycznym sufiksie (np. kuki + i -> kuki)
        if (base.lastOrNull()?.lowercaseChar() == suffix.first() && suffix.length == 1 && suffix in setOf("i", "e", "a")) {
            return base
        }
        return "$base$suffix"
    }

    private fun isWebSafeContext(rawStem: String): Boolean = rawStem.isNotEmpty()

    private fun transcribeUnprotectedGap(
        gap: String,
        fullMarkedText: String,
        gapOffsetInMarked: Int,
        protectedWords: Set<String>,
    ): String {
        return TOKEN_WITH_OPTIONAL_INFLECTION_REGEX.replace(gap) { match ->
            val globalRange = (gapOffsetInMarked + match.range.first)..(gapOffsetInMarked + match.range.last)
            if (isInsideNormalizedWebAddress(fullMarkedText, globalRange)) {
                return@replace match.value
            }
            // Nie dotykaj członów złączonych dywizem z cyframi lub adresem (np. gradium-ai, xn-ptts, arm64-v8a)
            val prevChar = fullMarkedText.getOrNull(globalRange.first - 1)
            val nextChar = fullMarkedText.getOrNull(globalRange.last + 1)
            if (prevChar == '-' || nextChar == '-') {
                return@replace match.value
            }

            val rawStem = match.groupValues[1]
            val explicitSuffix = match.groupValues[2]
            if (rawStem.lowercase() in protectedWords || match.value.lowercase() in protectedWords) {
                return@replace match.value
            }
            if (!EnglishHeuristicTranscriber.shouldTranscribe(rawStem)) {
                return@replace match.value
            }
            val transcribed = EnglishHeuristicTranscriber.transcribeWord(rawStem)
            if (explicitSuffix.isNotEmpty()) {
                appendPolishSuffix(transcribed, explicitSuffix)
            } else {
                transcribed
            }
        }
    }

    private fun isInsideNormalizedWebAddress(text: String, range: IntRange): Boolean {
        val before = text.substring(0, range.first)
            .replace(MARK_START, "")
            .replace(MARK_END, "")
            .trimEnd()
        val prevWord = before.substringAfterLast(' ').lowercase()
        if (prevWord in ADJACENT_WEB_TOKEN) return true

        val after = text.substring(range.last + 1)
            .replace(MARK_START, "")
            .replace(MARK_END, "")
            .trimStart()
        val nextWord = after.substringBefore(' ').trimEnd('.', ',', ';', ':', '!', '?').lowercase()
        return nextWord in ADJACENT_WEB_TOKEN
    }
}

/**
 * Algorytmiczny transkryber fonetyczny dla nieznanych wyrazów ASCII o wyraźnych cechach
 * pisowni angielskiej (np. `phishing`, `shadow`, `refactoring`, `bright`, `clickable`, `gate`).
 */
object EnglishHeuristicTranscriber {
    private val ASCII_LETTERS_ONLY_REGEX = Regex("^[A-Za-z]+$")
    private val POLISH_CHARS_REGEX = Regex("[ąćęłńóśźżĄĆĘŁŃÓŚŹŻ]")

    private val STRONG_ENGLISH_MARKERS_REGEX = Regex(
        "(q|v|x|sh|th|wh|ph|oo|ee|ea|ou|igh|tion|sion|ture|ness|able)",
        RegexOption.IGNORE_CASE,
    )
    private val ENGLISH_SUFFIX_TRIGGER_REGEX = Regex(
        "^(?:[a-z]{3,})(?:ing|ed|er)$",
        RegexOption.IGNORE_CASE,
    )
    private val ENGLISH_STEM_TRAITS_REGEX = Regex(
        "(q|v|x|w|y|sh|th|wh|ph|ck|tch|dge|oo|ee|ea|ou|ow|ai|ay|oa|au|aw|igh|qu|bb|dd|ff|gg|ll|mm|nn|pp|rr|ss|tt|[aiou][bcdfghjklmnpqrstvwxz]e)",
        RegexOption.IGNORE_CASE,
    )

    // Biała lista polskich słów ochronnych (szczególnie zawierających ch, sz, cz, rz, ea, -er, -ed, -ing)
    private val POLISH_PROTECTIVE_WHITELIST: Set<String> = setOf(
        // Wyrazy z przykładu i najczęstsze polskie słowa z ch / sz / cz / rz (z i bez ogonków)
        "chleb", "chleba", "chlebie", "chlebem", "szkola", "szkoła", "szkoly", "szkole", "szkolny",
        "czas", "czasu", "czasem", "czasy", "czasie", "rzecz", "rzeczy", "rzecza", "rzeczą",
        "wszystko", "wszystkie", "wszystkich", "wszystkim", "wszystkimi", "jeszcze", "moze", "może",
        "wszedzie", "szczescie", "szuka", "szukac", "szybko", "szyba", "szafa", "szansa", "szef",
        "szereg", "szeroko", "szkoda", "szklanka", "szpital", "sztuka", "szum", "szczyt", "szczegol",
        "szczery", "chce", "chcial", "chcemy", "chetnie", "chwila", "chwile", "chodzic", "chodzi",
        "choroba", "chory", "chroni", "chyba", "echo", "kuchnia", "dach", "ruch", "duch", "sluch",
        "strach", "smiech", "zapach", "grzech", "pech", "wiersz", "marsz", "kosz", "tusz", "mysz",
        "plusz", "kapelusz", "uszy", "dusza", "cisza", "kasza", "nisza", "grusza", "puszka", "muszka",
        "poduszka", "koszula", "koszyk", "pisze", "piszesz", "slusznie", "proszek", "prosze",
        "przepraszam", "przeciez", "rzeczywiscie", "przeszlo", "przeszedl", "wszedl", "szedl",
        "zniszczy", "wykorzysta", "korzysta", "towarzystwo", "panstwo", "mieszkanie", "mieszkaniec",
        "czlowiek", "czym", "czemu", "czesto", "czesci", "czesc", "cztery", "czwartek", "czeka",
        "czekac", "czuje", "czysty", "czytanie", "czytac", "czytelnik", "schody", "schemat",
        "szwed", "szweda", "szwedzi", "szuler", "szlager", "szpaler", "szkuner", "szyper", "cheder", "chaber",
        // Polskie słowa z ea / oo / ch / -er / -ed / -ing / v / q / x
        "teatr", "teatru", "teatrze", "teatralny", "ocean", "oceanu", "oceanie", "oceanow",
        "ideal", "idealu", "real", "realny", "realnie", "realizacja", "idea", "kreator",
        "reakcja", "reakcje", "reakcji", "kooperacja", "koordynacja", "koordynator", "zoologia",
        "chemia", "mechanik", "mechanika", "technikum", "technika", "chirurg", "chaos", "charakter",
        "psychologia", "architekt", "archiwum", "rower", "numer", "ser", "papier", "premier", "kurier",
        "lakier", "bankier", "oficer", "trener", "kelner", "partner", "reporter", "monter", "skuter",
        "komputer", "serwer", "laser", "mikser", "toster", "kater", "liter", "krater", "plaster",
        "sweter", "minister", "kanclerz", "fryzjer", "skaner", "klaster", "poster", "lider", "bajer",
        "przed", "obed", "siedem", "kiedy", "wiedza", "bieda", "niebo", "wiosna", "wieczor",
        "trening", "parking", "doping", "ranking", "monitoring", "smoking", "ring", "king",
        "szoping", "bowling", "curling", "sparring", "carving", "rafting", "peeling", "trolling",
        "katering", "controlling", "video", "audio", "radio", "studio", "taxi", "max", "mix", "lux",
        "extra", "ekstra", "index", "indeks", "lex", "rex", "vox", "quorum", "quasi", "status", "quo",
        "via", "vice", "versus", "veto", "weto", "viola", "willa", "visa", "wiza",
        "eee", "eeee", "hmm", "mmm", "aaa", "ooo", "uuu",
    )

    private val POLISH_DIGRAPH_REJECT_REGEX = Regex("(sz|cz|rz|dz)", RegexOption.IGNORE_CASE)

    // Wzorce kaskady transkrypcji angielsko -> polskiej
    private val OUGH_REGEX = Regex("ough")
    private val IGH_REGEX = Regex("igh")
    private val TION_SION_REGEX = Regex("(?:tion|sion)")
    private val TURE_REGEX = Regex("ture")
    private val ABLE_END_REGEX = Regex("able$")
    private val NESS_END_REGEX = Regex("ness$")
    private val DGE_REGEX = Regex("dge")
    private val TCH_REGEX = Regex("tch")
    private val PH_REGEX = Regex("ph")
    private val SH_REGEX = Regex("sh")
    private val WH_REGEX = Regex("wh")
    private val QU_REGEX = Regex("qu")
    private val CH_REGEX = Regex("ch")
    private val TH_REGEX = Regex("th")
    private val CK_REGEX = Regex("ck")
    private val CC_SOFT_REGEX = Regex("cc(?=[eiy])")
    private val C_SOFT_REGEX = Regex("c(?=[eiy])")
    private val C_HARD_REGEX = Regex("c")
    private val SILENT_E_REGEX = Regex("""([aeoiu])([bcdfghjklmnpqrstvwxz]|sz|cz)e$""")
    private val EE_EA_REGEX = Regex("(?:ee|ea)")
    private val OO_REGEX = Regex("oo")
    private val OU_REGEX = Regex("ou")
    private val OW_SOFT_FINAL_REGEX = Regex("ow(?=$|ing$|ed$)")
    private val OW_REGEX = Regex("ow")
    private val AI_AY_REGEX = Regex("(?:ai|ay)")
    private val OA_REGEX = Regex("oa")
    private val AU_AW_REGEX = Regex("(?:au|aw)")
    private val OI_OY_REGEX = Regex("(?:oi|oy)")
    private val EY_END_REGEX = Regex("ey$")
    private val W_BEFORE_VOWEL_REGEX = Regex("w(?=[aeiouy])")
    private val FINAL_FY_REGEX = Regex("fy$")
    private val FINAL_Y_POLYSYLLABLE_REGEX = Regex("([bcdfghjklmnpqrstvwxzłż])y$")
    private val DOUBLE_CONSONANT_REGEX = Regex("([bdfglmnprstz])\\1")

    fun shouldTranscribe(rawWord: String): Boolean {
        if (rawWord.length < 3) return false
        if (POLISH_CHARS_REGEX.containsMatchIn(rawWord)) return false
        if (!ASCII_LETTERS_ONLY_REGEX.matches(rawWord)) return false
        // Nie przetwarzaj wielkoliterowych skrótowców (np. POSIX, NVIDIA, GGUF)
        if (rawWord.all { it.isUpperCase() }) return false

        val lower = rawWord.lowercase()
        // Wykrzykniki i pauzy wahania złożone z powtórzenia jednej litery (np. Eee, Mmm, Ooo)
        if (lower.toSet().size <= 1) return false
        if (lower in POLISH_PROTECTIVE_WHITELIST) return false
        // Wyklucz rodzime polskie słowa zawierające cz/sz/rz/dz lub polskie ch (np. chleb, szkoła, rzecz)
        if (POLISH_DIGRAPH_REJECT_REGEX.containsMatchIn(lower) && !lower.contains("sh") && !lower.contains("tch")) {
            return false
        }
        if (lower.startsWith("ch") && (lower.contains("l") || lower.contains("w") || lower.contains("y"))) {
            return false
        }

        if (STRONG_ENGLISH_MARKERS_REGEX.containsMatchIn(lower)) return true

        val suffixMatch = ENGLISH_SUFFIX_TRIGGER_REGEX.matchEntire(lower)
        if (suffixMatch != null) {
            val stem = lower.removeSuffix("ing").removeSuffix("ed").removeSuffix("er")
            return ENGLISH_STEM_TRAITS_REGEX.containsMatchIn(stem) || stem.endsWith("g") || stem.endsWith("k")
        }
        return false
    }

    fun transcribeWord(rawWord: String): String {
        if (rawWord.isBlank()) return rawWord
        val startsUpper = rawWord.first().isUpperCase()
        var w = rawWord.lowercase()

        // 1. Wieloznakowe sufiksy i zbitki spółgłoskowe
        w = OUGH_REGEX.replace(w, "of")
        w = IGH_REGEX.replace(w, "aj")
        w = TION_SION_REGEX.replace(w, "szyn")
        w = TURE_REGEX.replace(w, "czer")
        w = ABLE_END_REGEX.replace(w, "abl")
        w = NESS_END_REGEX.replace(w, "nes")
        w = DGE_REGEX.replace(w, "dż")
        w = TCH_REGEX.replace(w, "cz")
        w = PH_REGEX.replace(w, "f")
        w = SH_REGEX.replace(w, "sz")
        w = WH_REGEX.replace(w, "ł")
        w = QU_REGEX.replace(w, "kł")
        w = CH_REGEX.replace(w, "cz")
        w = TH_REGEX.replace(w) { match ->
            val idx = match.range.first
            val next = w.getOrNull(idx + 2)
            if (idx == 0 || next == 'r' || w.endsWith("thon")) "t" else "f"
        }
        w = CK_REGEX.replace(w, "k")

        // 2. Litera 'c' przed samogłoskami przednimi (zanim nieme 'e' na końcu zostanie usunięte)
        w = CC_SOFT_REGEX.replace(w, "ks")
        w = C_SOFT_REGEX.replace(w, "s")
        w = C_HARD_REGEX.replace(w, "k")

        // 3. Nieme 'e' na końcu wyrazu po spółgłosce z długą samogłoską w środku
        w = SILENT_E_REGEX.replace(w) { match ->
            val vowel = match.groupValues[1]
            val consonant = match.groupValues[2]
            val longVowel = when (vowel) {
                "a" -> "ej"
                "i" -> "aj"
                "o" -> "oł"
                "u" -> "ju"
                "e" -> "i"
                else -> vowel
            }
            "$longVowel$consonant"
        }

        // 4. Dwuznaki samogłoskowe i dwugłoski
        w = EE_EA_REGEX.replace(w, "i")
        w = OO_REGEX.replace(w, "u")
        w = OU_REGEX.replace(w, "ał")
        if (w.length >= 5) {
            w = OW_SOFT_FINAL_REGEX.replace(w, "oł")
        }
        w = OW_REGEX.replace(w, "ał")
        w = AI_AY_REGEX.replace(w, "ej")
        w = OA_REGEX.replace(w, "oł")
        w = AU_AW_REGEX.replace(w, "o")
        w = OI_OY_REGEX.replace(w, "oj")
        w = EY_END_REGEX.replace(w, "ej")

        // 5. Pojedyncze spółgłoski angielskie i końcowe -y
        w = w.replace("v", "w").replace("x", "ks").replace("q", "k")
        w = W_BEFORE_VOWEL_REGEX.replace(w, "ł")
        w = DOUBLE_CONSONANT_REGEX.replace(w, "$1")
        w = FINAL_FY_REGEX.replace(w, "faj")
        if (w.count { it in "aeiouy" } >= 2) {
            w = FINAL_Y_POLYSYLLABLE_REGEX.replace(w, "$1i")
        }

        return if (startsUpper && w.isNotEmpty()) {
            w.replaceFirstChar { it.uppercaseChar() }
        } else {
            w
        }
    }
}
