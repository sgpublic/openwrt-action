package openwrt

import org.gradle.api.GradleException
import org.gradle.api.provider.ProviderFactory
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader

class Console {
    private val input = BufferedReader(InputStreamReader(System.`in`))

    private fun ask(prompt: String): String {
        print("$prompt ")
        System.out.flush()
        try {
            return input.readLine()?.trim()
                ?: throw GradleException("No input. Use :<flavor>:firmware for non-interactive builds.")
        } catch (e: IOException) {
            throw GradleException("Cannot read build options", e)
        }
    }

    fun select(flavors: List<String>): String {
        flavors.forEachIndexed { index, name -> println("${index + 1}. $name") }
        while (true) {
            val value = ask("选择设备（编号或名称）:")
            if (value in flavors) return value
            if (value.matches(Regex("[1-9][0-9]{0,3}"))) {
                val index = value.toInt()
                if (index <= flavors.size) return flavors[index - 1]
            }
        }
    }

    fun configure(config: OpenWrt, properties: ProviderFactory) {
        config.options.forEach { (key, opt) ->
            if (properties.gradleProperty(key).isPresent) return@forEach
            val fallback = properties.gradleProperty("openwrt.$key").getOrElse(opt.defaultValue)
            val choices = if (opt.choices.isEmpty()) "" else " ${opt.choices}"
            while (true) {
                var value = ask("${opt.prompt}$choices ($fallback):")
                if (value.isEmpty()) break
                if (opt.choices == listOf("true", "false")) {
                    if (value.matches(Regex("(?i)y(es)?"))) value = "true"
                    if (value.matches(Regex("(?i)n(o)?"))) value = "false"
                }
                if (opt.choices.isNotEmpty() && value !in opt.choices) continue
                config.answers[key] = value
                break
            }
        }
    }
}
