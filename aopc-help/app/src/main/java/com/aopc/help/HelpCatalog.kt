package com.aopc.help

/*
 * The guide's table of contents.
 *
 * One table, in one place: what the guide has, in what order, and which file carries
 * each article. The articles themselves are Markdown files under the assets folder,
 * and this table names them.
 *
 * The table is the app's own index, not a generated one. A generated index would mean
 * aapt2 giving every file an id and the list naming ids that change when a file is
 * renamed; this way a rename is a rename, and the article's file name is the same
 * thing as its id.
 */

/** Where the articles live inside the APK. */
private const val ASSET_DIR = "help"

/**
 * The file an article lives in.
 *
 * The article's id IS the file's name: one name, not two that can disagree. A
 * catalog that carried both would need a rule to keep them equal, and that rule
 * is the kind that is checked once and then breaks.
 */
val Article.asset: String get() = "$ASSET_DIR/$id.md"

/** One article. */
data class Article(
    val id: String,
    val title: String,
    val summary: String,
)

/** One section of the guide: a group of articles under a heading. */
data class Section(
    val id: String,
    val title: String,
    val blurb: String,
    val articles: List<Article>,
)

object HelpCatalog {

    /** The guide, in order. */
    val sections: List<Section> = listOf(
        Section(
            id = "start",
            title = "Getting started",
            blurb = "What this system is, and what it does when it starts.",
            articles = listOf(
                Article(
                    id = "what-is-aopc",
                    title = "What AOPC is",
                    summary = "Android 17 running natively on a PC, and what it is not.",
                ),
                Article(
                    id = "first-boot",
                    title = "Your first boot",
                    summary = "What the machine does when it starts, and what you will see.",
                ),
            ),
        ),
        Section(
            id = "desktop",
            title = "The desktop",
            blurb = "The taskbar, the windows, the widgets and a second screen.",
            articles = listOf(
                Article(
                    id = "desktop-and-windows",
                    title = "The desktop and its windows",
                    summary = "The taskbar, the app drawer, and how a window behaves.",
                ),
                Article(
                    id = "widgets",
                    title = "Widgets",
                    summary = "The four wallpaper widgets, and what each one needs.",
                ),
                Article(
                    id = "multiple-monitors",
                    title = "A second monitor",
                    summary = "Attaching another screen, and what the system does with it.",
                ),
            ),
        ),
        Section(
            id = "input",
            title = "Keyboard and mouse",
            blurb = "How the pointer and the keys behave, and the mouse model this port adds.",
            articles = listOf(
                Article(
                    id = "keyboard-and-mouse",
                    title = "Keyboard and mouse",
                    summary = "How the pointer and the keys reach an app, and what is different here.",
                ),
                Article(
                    id = "mouse-model",
                    title = "The mouse model",
                    summary = "The sight, the fire, the wheel and the zoom: the mouse model the port adds.",
                ),
            ),
        ),
        Section(
            id = "apps",
            title = "Apps and files",
            blurb = "What comes with the system, how to add more, and where your files live.",
            articles = listOf(
                Article(
                    id = "installing-apps",
                    title = "Installing and updating apps",
                    summary = "What comes with the system, and how to add more.",
                ),
                Article(
                    id = "storage-and-files",
                    title = "Storage and files",
                    summary = "Where your files live, and how to back them up.",
                ),
            ),
        ),
        Section(
            id = "manager",
            title = "The Game Manager",
            blurb = "The app that maps the keys, starts the games, and changes what the port says it is.",
            articles = listOf(
                Article(
                    id = "game-manager",
                    title = "The Game Manager",
                    summary = "The app itself: the library, the game's page, the overlay, and the launch.",
                ),
                Article(
                    id = "game-key-mapper",
                    title = "Mapping the keys for a game",
                    summary = "The two input profiles, the editor, and the controls over a game.",
                ),
                Article(
                    id = "keymaps-and-profiles",
                    title = "Keymaps, profiles and backups",
                    summary = "Where the layouts live, and how to import, export and put one back.",
                ),
                Article(
                    id = "identities",
                    title = "The identity and the Device Manager",
                    summary = "What the port says it is, and how to wear another identity.",
                ),
            ),
        ),
        Section(
            id = "games",
            title = "Games and ARM apps",
            blurb = "Running a game full screen, and what an ARM app needs.",
            articles = listOf(
                Article(
                    id = "running-games",
                    title = "Running games",
                    summary = "Full screen, the translator and the anti-cheat: what to expect.",
                ),
                Article(
                    id = "arm-app-compatibility",
                    title = "ARM apps on an x86 PC",
                    summary = "The translator, and what it does and what it does not do.",
                ),
            ),
        ),
        Section(
            id = "display",
            title = "Screen and graphics",
            blurb = "Which drivers run, how to see which one is in use, and the brightness slider.",
            articles = listOf(
                Article(
                    id = "display-and-graphics",
                    title = "Display and graphics",
                    summary = "Which drivers run, and how to see which one is in use.",
                ),
                Article(
                    id = "brightness",
                    title = "Screen brightness",
                    summary = "The brightness slider, and the floor the panel really has.",
                ),
            ),
        ),
        Section(
            id = "hardware",
            title = "Your hardware",
            blurb = "What the system does with the WiFi, the network, the sound and the touchpad.",
            articles = listOf(
                Article(
                    id = "hardware-support",
                    title = "Hardware support",
                    summary = "What this port expects from your PC, and what to do when a device does not appear.",
                ),
            ),
        ),
        Section(
            id = "system",
            title = "Root and updates",
            blurb = "System access, how the system is updated, and what comes next.",
            articles = listOf(
                Article(
                    id = "root-and-system-access",
                    title = "Root and system access",
                    summary = "KernelSU, what root gives you, and what it does not do.",
                ),
                Article(
                    id = "updates-and-whats-next",
                    title = "Updates and what comes next",
                    summary = "How the system is updated, and what is still missing.",
                ),
            ),
        ),
        Section(
            id = "terminal",
            title = "The terminal",
            blurb = "Termux, the commands that read the system, and the files they work on.",
            articles = listOf(
                Article(
                    id = "terminal",
                    title = "Termux, the terminal",
                    summary = "Opening it, root in it, and the commands you will use every day.",
                ),
                Article(
                    id = "terminal-logs",
                    title = "Logs and crashes from the terminal",
                    summary = "logcat, the tombstones, and the greps that find the one line you want.",
                ),
                Article(
                    id = "terminal-identity",
                    title = "The identity from the terminal",
                    summary = "Reading the identity, arming a game, and installing a table of your own.",
                ),
                Article(
                    id = "port-files",
                    title = "Where the port keeps its files",
                    summary = "A map of the port's own directories, and which of them are yours.",
                ),
            ),
        ),
        Section(
            id = "diagnostics",
            title = "Logs and crashes",
            blurb = "How to read what the system is telling you, and what a game's crash means.",
            articles = listOf(
                Article(
                    id = "collecting-logs",
                    title = "Collecting logs",
                    summary = "Two ways to get logs off the port, and what to send when something is wrong.",
                ),
                Article(
                    id = "games-and-crashes",
                    title = "When a game crashes",
                    summary = "Which crash belongs to whom, where the anti-cheat's verdict is, and what is already ruled out.",
                ),
            ),
        ),
        Section(
            id = "support",
            title = "When something goes wrong",
            blurb = "The symptoms you can see, and what to do about each of them.",
            articles = listOf(
                Article(
                    id = "troubleshooting",
                    title = "Troubleshooting",
                    summary = "What a stuck boot, a frozen screen and a refused install mean.",
                ),
                Article(
                    id = "acpi-and-the-fan",
                    title = "The fan and the ACPI errors",
                    summary = "Laptops whose firmware trips the ACPI interpreter, and the kernel that fixes it.",
                ),
            ),
        ),
        Section(
            id = "appendix",
            title = "Technical appendix",
            blurb = "For the curious: how the port is built, and what it changes.",
            articles = listOf(
                Article(
                    id = "technical-appendix",
                    title = "Building and running the port",
                    summary = "The tree, the build order, and the commands that build the image.",
                ),
                Article(
                    id = "system-internals",
                    title = "What the port changes",
                    summary = "The kernel patches, the graphics stack, the translator and the identity.",
                ),
            ),
        ),
    )

    /** Every article, in the order the guide reads. */
    val articles: List<Article> = sections.flatMap { it.articles }

    /**
     * The article before or after this one in the guide, or null at the ends.
     *
     * The guide is one list, so "the next article" has one answer: the one that
     * comes next in the order the guide reads. The first article has no previous
     * and the last has no next.
     */
    fun neighbour(article: Article, step: Int): Article? {
        val at = articles.indexOfFirst { it.id == article.id }
        val to = at + step
        return if (at >= 0 && to in articles.indices) articles[to] else null
    }

    /** The article with this id, or null. */
    fun article(id: String): Article? = articles.firstOrNull { it.id == id }

    /** The section with this id, or null. */
    fun section(id: String): Section? = sections.firstOrNull { it.id == id }
}
