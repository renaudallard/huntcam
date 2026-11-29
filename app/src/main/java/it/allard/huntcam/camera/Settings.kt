/*
 * Copyright (c) 2026, Renaud Allard <renaud@allard.it>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF
 * THE POSSIBILITY OF SUCH DAMAGES.
 */


package it.allard.huntcam.camera

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/** Text for the user: a string resource with its arguments, or words the camera sent. */
sealed interface Label {
    data class Res(@param:StringRes val id: Int, val args: List<Any> = emptyList()) : Label

    data class Plural(@param:PluralsRes val id: Int, val count: Int) : Label

    data class Raw(val text: String) : Label
}

fun res(@StringRes id: Int, vararg args: Any): Label = Label.Res(id, args.toList())

/**
 * One camera setting, as a camera driver describes it. Values travel as
 * strings, the driver knows how its camera wants them; [enabled] is false
 * while another setting makes this one meaningless.
 */
sealed interface Setting {
    val key: String
    val label: Label
    val enabled: Boolean

    /** One value out of a list. */
    data class Choice(
        override val key: String,
        override val label: Label,
        val options: List<Option>,
        val value: String?,
        override val enabled: Boolean = true,
    ) : Setting

    /** A duration in seconds, or with [timeOfDay] minutes since midnight. */
    data class Time(
        override val key: String,
        override val label: Label,
        val value: Int?,
        val style: TimeStyle,
        val min: Int = 0,
        val max: Int = Int.MAX_VALUE,
        override val enabled: Boolean = true,
    ) : Setting

    /** A whole number from [min] to [max], like a volume. */
    data class Number(
        override val key: String,
        override val label: Label,
        val value: Int?,
        val min: Int,
        val max: Int,
        override val enabled: Boolean = true,
    ) : Setting

    /** Free text matching [pattern]. */
    data class Text(
        override val key: String,
        override val label: Label,
        val value: String,
        val pattern: Regex,
        val hint: Label? = null,
        override val enabled: Boolean = true,
    ) : Setting

    /**
     * A code or password that is never shown: typed twice to set it, or
     * turned off, which sends an empty value. [pattern] is what it may be,
     * [warning] what a forgotten one costs.
     */
    data class Secret(
        override val key: String,
        override val label: Label,
        val on: Boolean,
        val pattern: Regex,
        val hint: Label,
        val warning: Label,
        override val enabled: Boolean = true,
    ) : Setting

    /** Something done once, like formatting the card, after the user confirms [question]. */
    data class Action(
        override val key: String,
        override val label: Label,
        val question: Label,
        override val enabled: Boolean = true,
    ) : Setting
}

data class Option(val value: String, val label: Label)

/** How a time is picked and shown. */
enum class TimeStyle {
    /** Seconds, as minutes and seconds. */
    MIN_SEC,

    /** Seconds, as hours, minutes and seconds. */
    HOUR_MIN_SEC,

    /** Minutes since midnight, as a time of day. */
    TIME_OF_DAY,
}
