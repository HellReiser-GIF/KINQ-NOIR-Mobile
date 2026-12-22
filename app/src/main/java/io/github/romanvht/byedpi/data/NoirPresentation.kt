package io.github.romanvht.byedpi.data

enum class NoirPresentation(val key: String) {
    PHONE("phone"), TV("tv");
    companion object {
        fun stored(value: String?): NoirPresentation? = entries.firstOrNull { it.key == value }
        fun recommended(television: Boolean): NoirPresentation = if (television) TV else PHONE
        fun resolve(value: String?, television: Boolean): NoirPresentation = stored(value) ?: recommended(television)
    }
}
