package io.github.lsdconsulting.lsd.mono.cucumber

import io.github.lsdconsulting.lsd.mono.jvm.properties.LsdLookup

/** The Cucumber plugin's own properties. */
internal object CucumberProperties {
    /** `true` makes the Cucumber plugin start a section at each step. Default `false`. */
    const val SPLIT_BY_STEPS: String = "lsd.mono.cucumber.splitBySteps"

    /** Whether the Cucumber plugin starts a section at each step ([SPLIT_BY_STEPS]). */
    fun splitBySteps(): Boolean = LsdLookup.boolean(SPLIT_BY_STEPS, default = false)
}
