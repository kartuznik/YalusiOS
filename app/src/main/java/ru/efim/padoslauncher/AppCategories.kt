package ru.efim.padoslauncher

import android.content.pm.ApplicationInfo

/** Library groups. The built-in package list wins over [ApplicationInfo.category]; anything else is «Другое». */
enum class AppCategory(val title: Int) {
    FUN(R.string.cat_fun),
    TALK(R.string.cat_talk),
    NET(R.string.cat_net),
    WORK(R.string.cat_work),
    READ(R.string.cat_read),
    PHOTO(R.string.cat_photo),
    TOOLS(R.string.cat_tools),
    OTHER(R.string.cat_other),
}

object AppCategories {

    fun of(app: AppInfo): AppCategory = KNOWN[app.pkg] ?: fromSystem(app.category)

    fun grouped(apps: List<AppInfo>): List<Pair<AppCategory, List<AppInfo>>> {
        val buckets = AppCategory.entries.associateWith { ArrayList<AppInfo>() }
        for (app in apps) buckets.getValue(of(app)).add(app)
        return AppCategory.entries.mapNotNull { cat ->
            val list = buckets.getValue(cat)
            if (list.isEmpty()) null else cat to list
        }
    }

    /** Recently used apps first, the rest in the order they already have (Russian alphabet). */
    fun previewOrder(apps: List<AppInfo>, recent: List<String>): List<AppInfo> {
        if (recent.isEmpty()) return apps
        val rank = recent.withIndex().associate { it.value to it.index }
        return apps.sortedBy { rank[it.pkg] ?: (recent.size + 1) }
    }

    private fun fromSystem(category: Int): AppCategory = when (category) {
        ApplicationInfo.CATEGORY_GAME,
        ApplicationInfo.CATEGORY_AUDIO,
        ApplicationInfo.CATEGORY_VIDEO,
        -> AppCategory.FUN
        ApplicationInfo.CATEGORY_SOCIAL -> AppCategory.TALK
        ApplicationInfo.CATEGORY_MAPS -> AppCategory.NET
        ApplicationInfo.CATEGORY_IMAGE -> AppCategory.PHOTO
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> AppCategory.WORK
        ApplicationInfo.CATEGORY_NEWS -> AppCategory.READ
        else -> AppCategory.OTHER
    }

    private val KNOWN: Map<String, AppCategory> = buildMap {
        fun put(cat: AppCategory, vararg pkgs: String) = pkgs.forEach { put(it, cat) }
        put(
            AppCategory.FUN,
            "com.google.android.youtube", "com.google.android.apps.youtube.music", "ru.yandex.music",
            "com.spotify.music", "com.uma.musicvk", "com.zvooq.openplay", "com.netflix.mediaclient",
            "ru.okko.android", "ru.kinopoisk", "ru.ivi.client", "ru.rt.video.app.mobile", "ru.mts.mtstv",
            "rtb.mobile.android", "tv.twitch.android.app", "com.vk.vkvideo", "org.videolan.vlc",
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.android.music", "com.android.fmradio",
        )
        put(
            AppCategory.TALK,
            "org.telegram.messenger", "com.whatsapp", "com.viber.voip", "com.vkontakte.android",
            "ru.ok.android", "com.discord", "org.thoughtcrime.securesms", "com.snapchat.android",
            "com.google.android.gm", "com.microsoft.office.outlook", "ru.mail.mailapp",
            "us.zoom.videomeetings", "com.google.android.apps.tachyon", "com.google.android.apps.meetings",
            "com.android.contacts", "com.android.dialer", "com.android.mms", "com.android.email",
            "com.instagram.android", "com.pinterest", "com.skype.raider", "com.facebook.orca",
            "com.facebook.katana",
        )
        put(
            AppCategory.NET,
            "com.android.chrome", "org.mozilla.firefox", "com.opera.browser", "com.microsoft.emmx",
            "com.brave.browser", "com.yandex.browser", "com.android.browser",
            "com.google.android.googlequicksearchbox", "com.google.android.apps.maps",
            "ru.yandex.yandexmaps", "ru.dublgis.dgismobile", "com.android.vending", "ru.vk.store",
            "ru.ozon.app.android", "com.wildberries.ru", "com.avito.android", "com.yandex.market",
            "com.alibaba.aliexpresshd",
        )
        put(
            AppCategory.WORK,
            "com.google.android.apps.docs.editors.docs", "com.google.android.apps.docs.editors.sheets",
            "com.google.android.apps.docs.editors.slides", "com.google.android.apps.docs",
            "com.microsoft.office.word", "com.microsoft.office.excel", "com.microsoft.office.officehubrow",
            "com.android.calendar", "com.google.android.calendar", "com.google.android.keep",
            "com.todoist", "com.adobe.reader", "ru.yandex.disk", "ru.rostel",
            "com.google.android.apps.classroom",
        )
        put(
            AppCategory.READ,
            "ru.litres.android", "ru.plus.bookmate", "com.reader.books", "com.google.android.apps.books",
            "org.readera", "com.flyersoft.moonreader", "com.amazon.kindle",
        )
        put(
            AppCategory.PHOTO,
            "com.google.android.apps.photos", "com.niksoftware.snapseed", "com.adobe.lrmobile",
            "com.vsco.cam", "com.android.gallery3d", "com.mediatek.camera",
            "com.tony.usbcamera.molink.xjy",
        )
        put(
            AppCategory.TOOLS,
            "com.google.android.apps.nbu.files", "com.mediatek.filemanager",
            "com.google.android.apps.translate", "com.android.calculator2", "com.google.android.calculator",
            "com.android.deskclock", "com.google.android.deskclock", "com.google.android.inputmethod.latin",
            "ru.yandex.androidkeyboard", "com.google.android.apps.authenticator2", "com.android.settings",
            "com.android.soundrecorder", "com.happproxy", "bitpit.launcher", "com.android.stk",
        )
    }
}
