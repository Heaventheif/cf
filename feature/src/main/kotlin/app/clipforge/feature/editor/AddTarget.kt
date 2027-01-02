package app.clipforge.feature.editor

import app.clipforge.feature.R

/** What the single add button puts into the project. */
internal enum class AddTarget(val label: Int) {
    VIDEO(R.string.track_video),
    IMAGE(R.string.kind_photo),
    TEXT(R.string.text),
    SUBTITLE_FILE(R.string.add_subtitle_file),
    MUSIC(R.string.track_music),
    OVERLAY(R.string.add_overlay),
    STICKERS(R.string.stickers),
    DRAW(R.string.draw),
    CUTOUT(R.string.remove_background),
    AUDIO_FROM_VIDEO(R.string.extract_audio_from_video),
}
